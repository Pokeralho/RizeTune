package com.rizetune.app.data

import android.content.Context
import android.webkit.CookieManager
import com.rizetune.app.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** What the account brings to Início. */
data class YtHome(val at: Long, val recent: List<YtItem>, val liked: List<YtItem>, val discover: List<YtItem>, val lists: List<YtList>, val episodes: List<YtItem> = emptyList()) {
    /** Playlists whose videos were looked at and are songs; the ones not looked at yet wait. */
    val musicLists get() = lists.filter { it.kind == ListKind.MUSIC }
    val podcastLists get() = lists.filter { it.kind == ListKind.PODCAST }
    val otherLists get() = lists.count { it.kind == ListKind.OTHER }
}
class SignedOutException : IOException(tr("a sessão da sua conta terminou, entre de novo", "your account session ended, sign in again"))

/**
 * The user's own YouTube, signed in on Google's page inside the app (ui/YtLogin.kt). The app never sees the password:
 * the session is the cookies the web view keeps in the app's private storage, sent only to www.youtube.com and only to
 * read the account's pages (history, likes, playlists). Signing out deletes them.
 */
class YouTubeAccount(ctx: Context, http: OkHttpClient) {
    enum class State { OUT, IN, ENDED }
    private val prefs = ctx.getSharedPreferences("youtube", Context.MODE_PRIVATE)
    private val cache = File(ctx.filesDir, "youtube-home.json")
    // redirects are not followed: a signed-out page redirects to Google, and our cookies must not travel to another host
    private val web = http.newBuilder().followRedirects(false).readTimeout(20, TimeUnit.SECONDS).callTimeout(30, TimeUnit.SECONDS).build()
    val state = MutableStateFlow(when (prefs.getString("state", null)) { "in" -> State.IN; "ended" -> State.ENDED; else -> State.OUT })
    /** The last thing read from the account, kept between starts, also after YouTube ends the session (the songs still play). */
    val home = MutableStateFlow(if (state.value != State.OUT) runCatching { read(JSONObject(cache.readText())) }.getOrNull() else null)
    private val mutex = Mutex()
    @Volatile private var failedAt = 0L
    /** The last reading failed (no internet, a page we could not read) and there is nothing older to show. */
    val failed = MutableStateFlow(false)

    /** The user wants the playlists that don't look like music too. */
    val showOther = MutableStateFlow(prefs.getBoolean("showOther", false))
    fun setShowOther(v: Boolean) { prefs.edit().putBoolean("showOther", v).apply(); showOther.value = v }

    private fun set(s: State) { prefs.edit().putString("state", when (s) { State.IN -> "in"; State.ENDED -> "ended"; State.OUT -> null }).apply(); state.value = s }

    fun cookies(): String? = CookieManager.getInstance().getCookie(SITE)
    /** The login window has the account: from here on its pages can be read. */
    fun captured() {
        CookieManager.getInstance().flush()
        failedAt = 0; failed.value = false; set(State.IN)
    }
    fun signOut() {
        set(State.OUT); home.value = null; cache.delete()
        CookieManager.getInstance().run { removeAllCookies(null); flush() }
        runCatching { android.webkit.WebStorage.getInstance().deleteAllData() }
    }

    private fun page(path: String): JSONObject {
        val jar = CookieManager.getInstance()
        val cookies = jar.getCookie(SITE)
        if (!signedIn(cookies)) throw SignedOutException()
        val req = Request.Builder().url(SITE + path).header("User-Agent", Online.UA).header("Accept-Language", tr("pt-BR,pt;q=0.9", "en-US,en;q=0.9")).header("Cookie", cookies).build()
        return web.newCall(req).execute().use { r ->
            if (r.isRedirect) { if (r.header("Location").orEmpty().contains("ServiceLogin")) throw SignedOutException() else throw IOException("HTTP ${r.code}") }
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            val html = r.body.string()
            if (!pageSignedIn(html)) throw SignedOutException()
            if (state.value == State.IN) r.headers("Set-Cookie").forEach { jar.setCookie(SITE, it) } // YouTube renews the session as it goes
            pageData(html) ?: throw IOException(tr("a página da conta mudou, atualize o app", "the account page changed, update the app"))
        }
    }

    /** A playlist of the account, private ones included: its first hundred videos. */
    suspend fun playlist(url: String): List<YtItem> = withContext(Dispatchers.IO) {
        val id = Regex("[?&]list=([A-Za-z0-9_-]+)").find(url)?.groupValues?.get(1) ?: throw IOException("list")
        pageVideos(page("/playlist?list=$id"))
    }

    /** Re-reads the account when what we have is older than 12 h ([force]: now). [mix] = songs related to a video, for "Para conhecer". */
    suspend fun refresh(force: Boolean = false, mix: suspend (YtItem) -> List<YtItem>) = mutex.withLock {
        val now = System.currentTimeMillis()
        if (state.value != State.IN || !force && (now - (home.value?.at ?: 0) < 12 * 3_600_000L || now - failedAt < 30 * 60_000L)) return@withLock
        val got = withContext(Dispatchers.IO) {
            coroutineScope {
                val h = async { catching { pageVideos(page("/feed/history")) } }
                val l = async { catching { pageVideos(page("/playlist?list=LL")) } }
                val p = async { catching { pagePlaylists(page("/feed/playlists")) } }
                val all = listOf(h.await(), l.await(), p.await())
                if (all.any { it.exceptionOrNull() is SignedOutException }) { if (state.value == State.IN) set(State.ENDED); return@coroutineScope null }
                if (all.all { it.isFailure }) { failedAt = now; failed.value = home.value == null; return@coroutineScope null }
                val history = h.await().getOrDefault(emptyList()); val liked = l.await().getOrDefault(emptyList())
                val known = (history + liked).mapTo(HashSet()) { it.url }
                val seed = favouriteSongs(history, liked).take(8).randomOrNull()
                val new = seed?.let { s -> catching { mix(s) }.getOrNull() }.orEmpty().filter { it.url !in known }
                // a playlist already looked at keeps its answer while its size is the same
                val before = home.value?.lists.orEmpty().associateBy { it.url }
                val lists = p.await().getOrNull()?.map { n -> n.copy(kind = before[n.url]?.takeIf { it.count == n.count }?.kind) } ?: home.value?.lists.orEmpty()
                YtHome(now, history.filter { songness(it) > 0 }.take(30), liked.filter { songness(it) > 0 }.take(100), new.filterNot(::notSong).take(30), lists,
                    (history + liked).filter(::isEpisode).distinctBy { it.url }.take(20))
            }
        } ?: return@withLock
        if (state.value != State.IN) return@withLock // signed out meanwhile
        home.value = got; failed.value = false
        save(got)
        sortLists()
    }
    private suspend fun save(h: YtHome) = withContext(Dispatchers.IO) { catching { writeAtomic(cache, write(h).toString()) } }

    /** Looks inside the playlists nobody looked at yet (a few at a time) to tell music from podcasts and the rest. */
    private suspend fun sortLists() {
        for (some in home.value?.lists.orEmpty().filter { it.kind == null }.take(60).chunked(3)) {
            val kinds = coroutineScope { some.map { l -> async { l.url to listKind(l.title, catching { playlist(l.url) }.getOrDefault(emptyList())) } }.map { it.await() } }.toMap()
            if (state.value != State.IN) return
            home.value = home.value?.let { h -> h.copy(lists = h.lists.map { l -> kinds[l.url]?.let { l.copy(kind = it) } ?: l }) } ?: return
        }
        home.value?.let { save(it) }
    }
    /** The lists read by an older version have no kind yet. */
    suspend fun sortOldLists() = mutex.withLock { if (state.value == State.IN && home.value?.lists?.any { it.kind == null } == true) sortLists() }

    private fun write(h: YtHome) = JSONObject().put("at", h.at).put("recent", songs(h.recent)).put("liked", songs(h.liked)).put("discover", songs(h.discover))
        .put("lists", JSONArray().apply { h.lists.forEach { put(JSONObject().put("u", it.url).put("t", it.title).put("c", it.channel).put("n", it.count).put("i", it.thumb ?: "").put("k", it.kind?.name ?: "")) } }).put("episodes", songs(h.episodes))
    private fun songs(l: List<YtItem>) = JSONArray().apply { l.forEach { put(JSONObject().put("u", it.url).put("t", it.title).put("c", it.channel).put("d", it.durationMs).put("i", it.thumb ?: "")) } }
    private fun read(j: JSONObject): YtHome {
        fun each(k: String) = j.getJSONArray(k).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        fun items(k: String) = if (!j.has(k)) emptyList() else each(k).map { YtItem(it.getString("u"), it.getString("t"), it.getString("c"), it.getLong("d"), it.getString("i").ifEmpty { null }) }
        return YtHome(j.getLong("at"), items("recent"), items("liked"), items("discover"), each("lists").map { YtList(it.getString("u"), it.getString("t"), it.getString("c"), it.getLong("n"), it.getString("i").ifEmpty { null },
            ListKind.entries.firstOrNull { e -> e.name == it.optString("k") }) }, items("episodes"))
    }

    companion object { const val SITE = "https://www.youtube.com" }
}
