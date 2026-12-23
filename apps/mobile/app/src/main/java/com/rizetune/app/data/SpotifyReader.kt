package com.rizetune.app.data

import com.rizetune.app.tr
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Reads a whole public Spotify playlist with no API key: the public page only renders the rows
 * on screen, so we load it in an off-screen WebView, scroll it with a small script and collect
 * every row (title, artists, duration). The embed the server can reach stops at 100 tracks.
 */
object SpotifyReader {
    private val PLAYLIST = Regex("""open\.spotify\.com/(?:intl-[a-z-]+/)?playlist/([A-Za-z0-9]+)|spotify:playlist:([A-Za-z0-9]+)""")
    fun playlistId(text: String): String? = PLAYLIST.find(text)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }

    class Result(val name: String?, val total: Int, val items: JSONArray)

    private const val HOST = "open.spotify.com"
    private const val MAX_ITEMS = 20_000
    private fun hostOf(url: String?) = url?.let { android.net.Uri.parse(it).host }

    /** Page text goes to our server as import items: keep only the known fields, trimmed and bounded. */
    internal fun sanitizeItems(a: JSONArray): JSONArray {
        val out = JSONArray()
        for (i in 0 until minOf(a.length(), MAX_ITEMS)) {
            val o = a.optJSONObject(i) ?: continue
            val title = clip(o.optString("title"), 300) ?: continue
            out.put(JSONObject().put("title", title).apply {
                clip(o.optString("id"), 64)?.takeIf { id -> id.all { it.isLetterOrDigit() } }?.let { put("id", it) }
                clip(o.optString("artist"), 300)?.let { put("artist", it) }
                clip(o.optString("album"), 300)?.let { put("album", it) }
                o.optLong("durationMs").takeIf { it in 1..86_400_000L }?.let { put("durationMs", it) }
            })
        }
        return out
    }

    tailrec fun Context.activity(): Activity? = when (this) { is Activity -> this; is ContextWrapper -> baseContext.activity(); else -> null }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    suspend fun read(ctx: Context, link: String, onProgress: (Int, Int) -> Unit): Result {
        val id = playlistId(link) ?: error(tr("não é uma playlist do Spotify", "this is not a Spotify playlist"))
        val act = ctx.activity() ?: error(tr("sem tela", "no screen"))
        // RM is visible to every frame of the page (ads, embeds): calls must carry this key, which only our script holds
        val key = java.util.UUID.randomUUID().toString()
        val script = act.assets.open("spotify_scrape.js").bufferedReader().use { it.readText() }.replace("__RM_KEY__", key)
        return withTimeout(300_000) {
            suspendCancellableCoroutine { cont ->
                val root = act.window.decorView as ViewGroup
                val web = WebView(act)
                fun cleanup() = act.runOnUiThread { runCatching { root.removeView(web); web.destroy() } }
                web.settings.javaScriptEnabled = true
                web.settings.domStorageEnabled = true
                web.settings.userAgentString = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
                // page host as last reported on the main thread; bridge calls arrive on a background thread
                val host = java.util.concurrent.atomic.AtomicReference<String?>(null)
                fun trusted(k: String?) = k == key && host.get() == HOST
                web.addJavascriptInterface(object {
                    @JavascriptInterface fun progress(k: String?, n: Int, total: Int) { if (trusted(k)) act.runOnUiThread { onProgress(n.coerceAtLeast(0), total.coerceAtLeast(0)) } }
                    @JavascriptInterface fun done(k: String?, json: String?) {
                        if (!trusted(k)) return
                        cleanup()
                        if (!cont.isActive) return
                        runCatching { JSONObject(json ?: "") }.onSuccess { j ->
                            cont.resume(Result(clip(j.optString("name"), 200), j.optInt("total").coerceIn(0, MAX_ITEMS), sanitizeItems(j.optJSONArray("items") ?: JSONArray())))
                        }.onFailure { cont.resumeWithException(it) }
                    }
                    @JavascriptInterface fun fail(k: String?, msg: String?) {
                        if (!trusted(k)) return
                        cleanup(); if (cont.isActive) cont.resumeWithException(IllegalStateException(clip(msg, 200) ?: tr("falhou", "failed")))
                    }
                }, "RM")
                var injected = false
                web.webViewClient = object : WebViewClient() {
                    // stay on the playlist: Spotify sometimes sends logged-out visitors to its Premium ad, which ended the reading
                    override fun shouldOverrideUrlLoading(view: WebView, req: android.webkit.WebResourceRequest) = req.url.host != HOST
                    override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) { host.set(hostOf(view.url)) }
                    override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) { host.set(hostOf(view.url)) }
                    override fun onPageFinished(view: WebView, url: String) {
                        host.set(hostOf(view.url))
                        if (injected || !url.contains("/playlist/") || host.get() != HOST) return
                        injected = true
                        view.evaluateJavascript(script, null)
                    }
                }
                // behind the app's content: laid out at full screen size (the list virtualizes by viewport) but never seen
                val dm = act.resources.displayMetrics
                root.addView(web, 0, FrameLayout.LayoutParams(dm.widthPixels, dm.heightPixels))
                web.loadUrl("https://open.spotify.com/playlist/$id")
                cont.invokeOnCancellation { cleanup() }
            }
        }
    }
}

/** Trimmed, control characters removed, at most `max` chars; null when nothing is left. */
internal fun clip(s: String?, max: Int): String? =
    s?.filter { !it.isISOControl() }?.trim()?.take(max)?.trim()?.takeIf { it.isNotEmpty() }
