package com.rizetune.app.data

import com.rizetune.app.tr
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import kotlinx.coroutines.TimeoutCancellationException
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
        val id = playlistId(link) ?: error(tr("não é uma playlist do Spotify", "this is not a Spotify playlist"))
        val act = ctx.activity() ?: error(tr("sem tela", "no screen"))
        val script = act.assets.open("spotify_scrape.js").bufferedReader().use { it.readText() }
        return try { withTimeout(300_000) { load(act, id, script, onProgress) } }
            // a timeout is a failed reading, not a cancelled import (the caller keeps the first 100 songs)
            catch (e: TimeoutCancellationException) { throw IllegalStateException(tr("o Spotify demorou demais", "Spotify took too long")) }
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private suspend fun load(act: Activity, id: String, script: String, onProgress: (Int, Int) -> Unit): Result =
            suspendCancellableCoroutine { cont ->
                val root = act.window.decorView as ViewGroup
                val web = WebView(act)
                val main = Handler(Looper.getMainLooper())
                fun cleanup() = act.runOnUiThread { main.removeCallbacksAndMessages(null); runCatching { root.removeView(web); web.destroy() } }
                fun abort(msg: String) { cleanup(); if (cont.isActive) cont.resumeWithException(IllegalStateException(msg)) }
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
                    @JavascriptInterface fun fail(msg: String) = abort(msg)
                }, "RM")
                var injected = false
                web.webViewClient = object : WebViewClient() {
                    // stay on the playlist: Spotify sometimes sends logged-out visitors to its Premium ad, which ended the reading;
                    // a login / consent page instead means the list can't be read without an account: give up at once
                    override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                        if (req.isForMainFrame && isLoginPage(req.url)) { abort(tr("o Spotify pediu login para abrir essa playlist", "Spotify asked for a login to open this playlist")); return true }
                        return req.url.host != "open.spotify.com"
                    }
                    override fun onPageFinished(view: WebView, url: String) {
                        if (injected) return
                        if (!url.contains("/playlist/")) { if (isLoginPage(Uri.parse(url))) abort(tr("o Spotify pediu login para abrir essa playlist", "Spotify asked for a login to open this playlist")); return }
                        injected = true
                        view.evaluateJavascript(script, null)
                    }
                    override fun onReceivedError(view: WebView, req: WebResourceRequest, error: WebResourceError) {
                        if (req.isForMainFrame) abort(tr("não deu para abrir o Spotify (${error.description})", "couldn't open Spotify (${error.description})"))
                    }
                    override fun onReceivedHttpError(view: WebView, req: WebResourceRequest, res: WebResourceResponse) {
                        if (req.isForMainFrame && res.statusCode >= 400) abort(if (res.statusCode == 404) tr("playlist não encontrada (privada ou apagada?)", "playlist not found (private or deleted?)") else tr("o Spotify respondeu HTTP ${res.statusCode}", "Spotify answered HTTP ${res.statusCode}"))
                    }
                }
                // behind the app's content: laid out at full screen size (the list virtualizes by viewport) but never seen
                val dm = act.resources.displayMetrics
                root.addView(web, 0, FrameLayout.LayoutParams(dm.widthPixels, dm.heightPixels))
                web.loadUrl("https://open.spotify.com/playlist/$id")
                // the page never finished loading (stuck redirect, blocked network): no point waiting for the long timeout
                main.postDelayed({ if (!injected) abort(tr("o Spotify não abriu a playlist", "Spotify did not open the playlist")) }, 45_000)
                cont.invokeOnCancellation { cleanup() }
            }

    private fun isLoginPage(u: Uri): Boolean {
        val host = u.host ?: return false
        val path = u.path ?: ""
        return host.startsWith("accounts.") || host.startsWith("login.") || path.contains("/login") || path.contains("/consent")
    }
}
