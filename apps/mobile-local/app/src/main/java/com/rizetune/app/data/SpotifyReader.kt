package com.rizetune.app.data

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

    tailrec fun Context.activity(): Activity? = when (this) { is Activity -> this; is ContextWrapper -> baseContext.activity(); else -> null }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    suspend fun read(ctx: Context, link: String, onProgress: (Int, Int) -> Unit): Result {
        val id = playlistId(link) ?: error("não é uma playlist do Spotify")
        val act = ctx.activity() ?: error("sem tela")
        val script = act.assets.open("spotify_scrape.js").bufferedReader().use { it.readText() }
        return withTimeout(300_000) {
            suspendCancellableCoroutine { cont ->
                val root = act.window.decorView as ViewGroup
                val web = WebView(act)
                fun cleanup() = act.runOnUiThread { runCatching { root.removeView(web); web.destroy() } }
                web.settings.javaScriptEnabled = true
                web.settings.domStorageEnabled = true
                web.settings.userAgentString = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
                web.addJavascriptInterface(object {
                    @JavascriptInterface fun progress(n: Int, total: Int) = act.runOnUiThread { onProgress(n, total) }
                    @JavascriptInterface fun done(json: String) {
                        cleanup()
                        if (!cont.isActive) return
                        runCatching { JSONObject(json) }.onSuccess { j ->
                            cont.resume(Result(j.optString("name").ifBlank { null }, j.optInt("total"), j.getJSONArray("items")))
                        }.onFailure { cont.resumeWithException(it) }
                    }
                    @JavascriptInterface fun fail(msg: String) { cleanup(); if (cont.isActive) cont.resumeWithException(IllegalStateException(msg)) }
                }, "RM")
                var injected = false
                web.webViewClient = object : WebViewClient() {
                    // stay on the playlist: Spotify sometimes sends logged-out visitors to its Premium ad, which ended the reading
                    override fun shouldOverrideUrlLoading(view: WebView, req: android.webkit.WebResourceRequest) = req.url.host != "open.spotify.com"
                    override fun onPageFinished(view: WebView, url: String) {
                        if (injected || !url.contains("/playlist/")) return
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
