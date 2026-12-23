package com.rizetune.app

import android.app.Application
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** RizeTune — Edição Local: no server, no account. The library is the music already on the phone. */
class App : Application() {
    lateinit var session: Session; private set
    lateinit var api: Api; private set
    lateinit var offline: Offline; private set
    lateinit var scrobbler: Scrobbler; private set
    lateinit var hub: PlayerHub; private set
    lateinit var live: Live; private set
    lateinit var headset: com.rizetune.app.playback.Headset; private set
    val store = Store()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        instance = this
        session = Session(this)
        api = Api(session, this)
        offline = Offline(this, api)
        scrobbler = Scrobbler(this, api)
        hub = PlayerHub(this, api, offline, scrobbler)
        scope.launch { hub.toasts.collect { store.toast.tryEmit(it) } }
        live = Live(api, session, hub) // never started: Jam / Connect need the server
        api.online.onLibraryChanged = { scope.launch { rescan() } }
        scope.launch { api.online.events.collect { store.toast.tryEmit(it) } }
        com.rizetune.app.ui.ProfileStore.applyCached(this)
        com.rizetune.app.ui.ProfileStore.load()
        coil3.SingletonImageLoader.setSafe { ctx ->
            coil3.ImageLoader.Builder(ctx).components {
                add(com.rizetune.app.data.TrackArtFetcher.Factory(this@App))
                if (android.os.Build.VERSION.SDK_INT >= 28) add(coil3.gif.AnimatedImageDecoder.Factory()) else add(coil3.gif.GifDecoder.Factory())
            }.build()
        }
        refresh()
        scope.launch { runCatching { hub.restoreLast() } }
        headset = com.rizetune.app.playback.Headset(this, hub, scope).also { it.watch() }
        // new songs copied to the phone show up by themselves
        runCatching {
            contentResolver.registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) { rescanSoon() }
            })
        }
    }

    private var rescanJob: Job? = null
    private fun rescanSoon() {
        rescanJob?.cancel()
        rescanJob = scope.launch { delay(3000); rescan() }
    }
    /** Re-read MediaStore (after granting permission, or when files change). */
    fun rescan() { api.invalidate(); store.libraryVersion.update { it + 1 }; refresh() }

    fun refresh() = scope.launch {
        runCatching { store.likes.value = api.likeIds() }
        loadGrades()
        runCatching { store.playlists.value = api.playlists() }
    }

    /** Bumped by every grade change (main thread): a reload that started before a newer change is not applied over it. */
    private var gradeSeq = 0
    private suspend fun loadGrades(seq: Int = gradeSeq) {
        runCatching { api.grades() }.onSuccess { if (seq == gradeSeq) store.grades.value = it }
    }

    fun toggleLike(t: Track) = scope.launch {
        val on = t.id !in store.likes.value
        store.likes.update { if (on) it + t.id else it - t.id }
        runCatching { api.setLike(t, on) }
            // the same song may show under other ids (its stream / its downloaded file): reload them all
            .onSuccess { runCatching { store.likes.value = api.likeIds() } }
            .onFailure { store.likes.update { s -> if (on) s - t.id else s + t.id }; store.toast.tryEmit(it.message ?: tr("erro", "error")) }
    }

    /**
     * [g] null takes the grade off. Shown at once; if saving fails the old grade is put back, but only while the song
     * still shows this one (a newer change is never undone).
     */
    fun setGrade(t: Track, g: Int?) = scope.launch {
        val mine = ++gradeSeq
        val before = store.grades.value[t.id]
        store.grades.update { if (g == null) it - t.id else it + (t.id to g) }
        runCatching { api.setGrade(t, g) }
            .onSuccess {
                loadGrades(mine)
                if (g != null) store.toast.tryEmit("${t.title}: ${com.rizetune.app.ui.GradeScale.name(g)}")
            }
            .onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                store.grades.update { m -> if (m[t.id] != g) m else if (before == null) m - t.id else m + (t.id to before) }
                store.toast.tryEmit(e.message ?: tr("erro", "error"))
            }
    }

    companion object { lateinit var instance: App; private set }
}

/** App-wide UI state shared by screens. */
class Store {
    val likes = MutableStateFlow<Set<Int>>(emptySet())
    /** Track id (every id the song shows up as) → grade 1..6. */
    val grades = MutableStateFlow<Map<Int, Int>>(emptyMap())
    val playlists = MutableStateFlow<List<Playlist>>(emptyList())
    val toast = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val libraryVersion = MutableStateFlow(0)
}
