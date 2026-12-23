package com.rizetune.app

import android.app.Application
import com.rizetune.app.data.Api
import com.rizetune.app.data.Playlist
import com.rizetune.app.data.Session
import com.rizetune.app.data.Track
import com.rizetune.app.live.Live
import com.rizetune.app.offline.Offline
import com.rizetune.app.offline.Scrobbler
import com.rizetune.app.playback.PlayerHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit

class App : Application() {
    lateinit var session: Session; private set
    lateinit var api: Api; private set
    lateinit var offline: Offline; private set
    lateinit var scrobbler: Scrobbler; private set
    lateinit var hub: PlayerHub; private set
    lateinit var live: Live; private set
    val store = Store()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        instance = this
        session = Session(this)
        api = Api(session)
        offline = Offline(this, api)
        scrobbler = Scrobbler(this, api, session)
        hub = PlayerHub(this, api, offline, scrobbler)
        scope.launch { hub.toasts.collect { store.toast.tryEmit(it) } }
        live = Live(api, session, hub)
        scope.launch { offline.entries.collect { hub.refreshSources() } }
        scope.launch { while (isActive) { scrobbler.flush(); delay(60_000) } }
        com.rizetune.app.ui.ProfileStore.applyCached(this)
        com.rizetune.app.data.Gestures.loadCached()
        // animated WebP/GIF (WhatsApp stickers) everywhere Coil draws
        coil3.SingletonImageLoader.setSafe { ctx ->
            coil3.ImageLoader.Builder(ctx).components {
                if (android.os.Build.VERSION.SDK_INT >= 28) add(coil3.gif.AnimatedImageDecoder.Factory()) else add(coil3.gif.GifDecoder.Factory())
            }.build()
        }
        com.rizetune.app.data.Chat.start()
        scope.launch { session.loggedIn.collect { if (it) { live.start(); scope.launch { api.refreshFeatures() }; refresh(); com.rizetune.app.ui.ProfileStore.load(); com.rizetune.app.data.Chat.refresh() } else resetUserState() } }
        scope.launch { live.toasts.collect { store.toast.tryEmit(it) } }
        scope.launch { offline.errors.collect { it?.let { e -> store.toast.tryEmit(tr("Download falhou: $e", "Download failed: $e")) } } }
    }

    private var signingOut = false
    /** "Sair": one last quick try to post this account's listens, then forget them and everything else it saw. */
    fun signOut() {
        if (signingOut) return
        signingOut = true
        if (hub.jam.value != null) live.leaveJam() // leave the room: a pause in a Jam would pause everyone in it
        live.stop()
        hub.pause()
        scope.launch {
            val quick = api.http.newBuilder().callTimeout(3, TimeUnit.SECONDS).build()
            withTimeoutOrNull(4_000) { scrobbler.flushNow(quick) }
            scrobbler.clear()
            api.logout() // loggedIn → false → resetUserState()
            signingOut = false
        }
    }

    /** Runs on sign-out and on an expired session: the next account must not inherit chats, likes, devices or prefs. */
    private fun resetUserState() {
        live.stop()
        store.likes.value = emptySet(); store.grades.value = emptyMap(); store.playlists.value = emptyList(); store.home.value = null
        com.rizetune.app.data.Chat.reset()
        com.rizetune.app.ui.ProfileStore.reset(this)
        com.rizetune.app.data.Gestures.reset()
    }

    fun refresh() = scope.launch {
        runCatching { store.likes.value = api.likeIds() }
        runCatching { store.grades.value = api.grades() }
        runCatching { store.playlists.value = api.playlists() }
    }

    fun toggleLike(t: Track) = scope.launch {
        val on = t.id !in store.likes.value
        store.likes.update { if (on) it + t.id else it - t.id } // optimistic
        runCatching { api.setLike(t.id, on) }.onFailure { store.likes.update { s -> if (on) s - t.id else s + t.id }; store.toast.tryEmit(it.message ?: tr("erro", "error")) }
    }

    /** Grade 1..6, or null to remove it. Optimistic, rolled back on failure. */
    fun setGrade(t: Track, grade: Int?) = scope.launch {
        if (t.id <= 0) return@launch
        val g = grade?.takeIf { com.rizetune.app.data.Grades.valid(it) }
        val before = store.grades.value[t.id]
        if (g == before) return@launch
        store.grades.update { if (g == null) it - t.id else it + (t.id to g) }
        runCatching { api.setGrade(t.id, g) }
            .onSuccess { if (g != null) com.rizetune.app.data.Grades.info(g, com.rizetune.app.ui.theme.Rize.side)?.let { store.toast.tryEmit("${t.title}: ${it.name}") } }
            .onFailure { store.grades.update { m -> if (before == null) m - t.id else m + (t.id to before) }; store.toast.tryEmit(it.message ?: tr("erro", "error")) }
    }

    companion object { lateinit var instance: App; private set }
}

/** App-wide UI state shared by screens. */
class Store {
    val likes = MutableStateFlow<Set<Int>>(emptySet())
    /** trackId → grade (1..6) of the signed-in account. */
    val grades = MutableStateFlow<Map<Int, Int>>(emptyMap())
    val playlists = MutableStateFlow<List<Playlist>>(emptyList())
    val toast = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val libraryVersion = MutableStateFlow(0)
    /** The last Início shelves: shown at once while fresh ones are ranked. Belongs to the signed-in account. */
    val home = MutableStateFlow<com.rizetune.app.data.HomeFeed?>(null)
    /** Playlist link shared into the app (Spotify / YouTube "Share → RizeTune"). */
    val sharedLink = MutableStateFlow<String?>(null)
    /** Single YouTube video shared/pasted → play it (and save it on the server). */
    val sharedVideo = MutableStateFlow<String?>(null)
}
