package com.rizetune.app.ui

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import com.rizetune.app.App
import com.rizetune.app.BuildConfig
import com.rizetune.app.playback.OfficialDeck
import com.rizetune.app.tr
import org.json.JSONObject
import java.util.UUID
import kotlin.math.roundToInt

// YouTube's official player on the screen, when this network is refused the sound of a song (playback/OfficialDeck.kt).
// YouTube's rules for an embedded player decide the layout: at least 200 × 200, all of it visible, nothing in front of it.
// So there is one view, over the whole app: it sits where the cover would be in the player page, and above the dock elsewhere
// (the screens make room for it).

/** YouTube's smallest embedded player. */
internal val LEAST = 200.dp

/** Where the player page left room for it, in the root's pixels. */
private var slot by mutableStateOf<Rect?>(null)

@Composable
fun officialOn(): Boolean = App.instance.hub.official.collectAsState().value

/** Size of the player outside of the player page. */
@Composable
private fun smallSize(): DpSize {
    val c = LocalConfiguration.current
    if (c.screenWidthDp > c.screenHeightDp) return DpSize(LEAST * 16 / 9, LEAST)
    val w = (c.screenWidthDp.dp - 16.dp).coerceIn(LEAST, 480.dp)
    return DpSize(w, (w * 9 / 16).coerceAtLeast(LEAST))
}
/** What the screens leave free while it floats above the dock. */
@Composable
fun officialRoom(nav: Nav): PaddingValues {
    if (!officialOn() || nav.nowPlaying) return PaddingValues()
    val s = smallSize(); val c = LocalConfiguration.current
    return if (c.screenWidthDp > c.screenHeightDp) PaddingValues(end = s.width + 16.dp) else PaddingValues(bottom = s.height + 8.dp)
}

/** The place of the player in the player page. */
@Composable
fun OfficialSlot(modifier: Modifier = Modifier) {
    DisposableEffect(Unit) { onDispose { slot = null } }
    BoxWithConstraints(modifier) {
        val h = (maxWidth * 9 / 16).let { if (constraints.hasBoundedHeight) minOf(it, maxHeight) else it }.coerceAtLeast(LEAST)
        Box(Modifier.fillMaxWidth().height(h).onGloballyPositioned { slot = Rect(it.positionInRoot(), Size(it.size.width.toFloat(), it.size.height.toFloat())) })
    }
}

@Composable
fun officialNote() = tr("O servidor de áudio recusou esta internet, então a música toca pelo player oficial do YouTube. Ele para quando o app sai da tela.",
    "The audio server refused this connection, so the song plays in YouTube's official player. It stops when the app leaves the screen.")

@Composable
fun OfficialVideo(nav: Nav, dock: androidx.compose.ui.unit.Dp) {
    val deck = App.instance.hub.deck
    // a full screen over it: it may not go on playing behind
    val covered = WatchState.pip || YtLoginState.open || Tutorial.show || VisualState.open
    var started by remember { mutableStateOf(false) }
    LifecycleStartEffect(Unit) { started = true; onStopOrDispose { started = false; App.instance.hub.onScreen = false; deck.seen(false) } }   // told at once: nothing is drawn any more by then
    LaunchedEffect(started, covered, WatchState.pip) { App.instance.hub.onScreen = started && !WatchState.pip; deck.seen(started && !covered) }

    if (!officialOn()) return
    LaunchedEffect(Unit) { VisualState.open = false; WatchState.full = false }   // neither has anything to show now
    val ctx = LocalContext.current
    DisposableEffect(Unit) {   // headphones pulled out
        val r = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = App.instance.hub.pause() }
        androidx.core.content.ContextCompat.registerReceiver(ctx, r, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { ctx.unregisterReceiver(r) }
    }
    val ui by App.instance.hub.ui.collectAsState()
    var build by remember { mutableIntStateOf(0) }
    val small = smallSize()
    val land = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val at = slot?.takeIf { nav.nowPlaying }
        val size = if (at != null) with(density) { DpSize(at.width.toDp(), at.height.toDp()) } else small
        val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val side = WindowInsets.displayCutout.asPaddingValues().calculateRightPadding(androidx.compose.ui.unit.LayoutDirection.Ltr)
        val place = if (at != null) IntOffset(at.left.roundToInt(), at.top.roundToInt()) else with(density) {
            IntOffset((if (land) maxWidth - size.width - 8.dp - side else (maxWidth - size.width) / 2).roundToPx(), (maxHeight - dock - size.height).coerceAtLeast(top).roundToPx())
        }
        Box(Modifier.align(Alignment.TopStart).offset { place }.requiredSize(size).semantics { contentDescription = tr("Player oficial do YouTube", "YouTube's official player") }) {
            key(build) {
                AndroidView({ OfficialView(it, deck) { build++ } }, Modifier.fillMaxSize(), onRelease = { it.leave() }, update = { it.keepScreenOn = ui.playing })
            }
        }
    }
}

/** The page with the player. It names the app to YouTube the way it asks for: the address it comes from is https://<application id>. */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
private class OfficialView(ctx: Context, private val deck: OfficialDeck, private val gone: () -> Unit) : WebView(ctx), OfficialDeck.Screen {
    private val main = Handler(Looper.getMainLooper())
    private var left = false

    init {
        val key = UUID.randomUUID().toString()
        layoutParams = android.view.ViewGroup.LayoutParams(-1, -1)   // otherwise the page thinks it has no height
        setBackgroundColor(android.graphics.Color.BLACK)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false   // the user pressed ▶ in the app
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        addJavascriptInterface(object {
            @JavascriptInterface fun say(k: String, json: String) {
                if (k != key || json.length > 2000) return
                val m = runCatching { JSONObject(json) }.getOrNull() ?: return
                main.post { if (!left) deck.hear(m) }
            }
        }, "RizeBridge")
        webViewClient = object : WebViewClient() {
            // a tap on the title or on the logo: YouTube itself, outside of the app
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                if (!req.isForMainFrame) return false
                val u = req.url
                if (u.scheme == "https" && req.hasGesture()) runCatching { view.context.startActivity(Intent(Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                return true
            }
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean { main.post(gone); return true }   // another one takes its place
        }
        val page = ctx.assets.open("official.html").bufferedReader().use { it.readText() }.replace("__KEY__", key)
        loadDataWithBaseURL("https://${BuildConfig.APPLICATION_ID}/", page, "text/html", "utf-8", null)
        deck.attach(this)
    }
    override fun send(m: JSONObject) { if (!left) evaluateJavascript("app($m)", null) }
    fun leave() { left = true; deck.detach(this); destroy() }
}
