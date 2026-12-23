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
data class YtHome(val at: Long, val recent: List<YtItem>, val liked: List<YtItem>, val discover: List<YtItem>, val lists: List<YtList>) {
    val empty get() = recent.isEmpty() && liked.isEmpty() && lists.isEmpty()
}
class SignedOutException : IOException(tr("o YouTube encerrou a sessão, entre de novo", "YouTube ended the session, sign in again"))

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

    private fun set(s: State) { prefs.edit().putString("state", when (s) { State.IN -> "in"; State.ENDED -> "ended"; State.OUT -> null }).apply(); state.value = s }

    /** Called when the login page reached YouTube: true once the account is really there. */
    fun captured(): Boolean {
        if (!signedIn(CookieManager.getInstance().getCookie(SITE))) return false
        CookieManager.getInstance().flush()
        failedAt = 0; failed.value = false; set(State.IN)
        return true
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
            pageData(html) ?: throw IOException(tr("o YouTube mudou algo, atualize o app", "something changed on YouTube, update the app"))
        }
    }

    /** A playlist of the account, private ones included: the first hundred songs. */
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
                YtHome(now, history.filter { songness(it) > 0 }.take(30), liked.filter { songness(it) > 0 }.take(100), new.take(30), p.await().getOrDefault(emptyList()))
            }
        } ?: return@withLock
        if (state.value != State.IN) return@withLock // signed out meanwhile
        home.value = got; failed.value = false
        withContext(Dispatchers.IO) { catching { writeAtomic(cache, write(got).toString()) } }
    }

    private fun write(h: YtHome) = JSONObject().put("at", h.at).put("recent", songs(h.recent)).put("liked", songs(h.liked)).put("discover", songs(h.discover))
        .put("lists", JSONArray().apply { h.lists.forEach { put(JSONObject().put("u", it.url).put("t", it.title).put("c", it.channel).put("n", it.count).put("i", it.thumb ?: "")) } })
    private fun songs(l: List<YtItem>) = JSONArray().apply { l.forEach { put(JSONObject().put("u", it.url).put("t", it.title).put("c", it.channel).put("d", it.durationMs).put("i", it.thumb ?: "")) } }
    private fun read(j: JSONObject): YtHome {
        fun each(k: String) = j.getJSONArray(k).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        fun items(k: String) = each(k).map { YtItem(it.getString("u"), it.getString("t"), it.getString("c"), it.getLong("d"), it.getString("i").ifEmpty { null }) }
        return YtHome(j.getLong("at"), items("recent"), items("liked"), items("discover"), each("lists").map { YtList(it.getString("u"), it.getString("t"), it.getString("c"), it.getLong("n"), it.getString("i").ifEmpty { null }) })
    }

    companion object { const val SITE = "https://www.youtube.com" }
}
