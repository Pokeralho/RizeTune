package com.rizetune.app.ui

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.os.Build
import android.util.Rational
import android.view.TextureView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import com.rizetune.app.App
import com.rizetune.app.data.Subtitle
import com.rizetune.app.data.Track
import com.rizetune.app.data.subtitleAt
import com.rizetune.app.tr
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// Watching a video: where its picture is, the picture itself, the small floating player and the window over other apps.
// The controls of the big player are in WatchControls.kt.

/** Ajustes → Vídeo. */
object VideoPrefs {
    private val prefs get() = App.instance.getSharedPreferences("settings", 0)
    private fun flag(key: String, default: Boolean) = object {
        var value by mutableStateOf(runCatching { prefs.getBoolean(key, default) }.getOrDefault(default)); private set
        fun set(v: Boolean) { value = v; prefs.edit().putBoolean(key, v).apply() }
    }
    private val onFlag = flag("rt_video", true); private val miniFlag = flag("rt_video_mini", true); private val pipFlag = flag("rt_video_pip", true)
    private val readFlag = flag("rt_video_subs", false); private val fillFlag = flag("rt_video_fill", false)
    /** Off: the app plays only sound and shows no way into a video. */
    var on: Boolean get() = onFlag.value; set(v) { onFlag.set(v); if (!v) { WatchState.full = false; App.instance.hub.watch(false) } }
    /** Closing the player leaves the video floating over the app. */
    var mini: Boolean get() = miniFlag.value; set(v) = miniFlag.set(v)
    /** Leaving the app leaves the video floating over the others. */
    var pip: Boolean get() = pipFlag.value; set(v) = pipFlag.set(v)
    var subtitles: Boolean get() = readFlag.value; set(v) = readFlag.set(v)
    /** Full screen without black bars: the edges of the picture are cut. */
    var fill: Boolean get() = fillFlag.value; set(v) = fillFlag.set(v)
}

/** It has a video and the user wants videos. */
val Track.watchable: Boolean get() = video && VideoPrefs.on

/** Where the picture is: one player, one picture, one place at a time. */
enum class Seat { NONE, PLAYER, FULL, MINI, PIP }

object WatchState {
    var full by mutableStateOf(false)
    /** Android shows the app as a small window over the others. */
    var pip by mutableStateOf(false)
    /** The mini player keeps the corner it was left in. */
    var right = true
    var height = 1f
    /** The window over other apps can open now, from here on the screen. */
    var canPip = false
    var bounds: android.graphics.Rect? = null
    var ratio = 16f / 9
}

@Composable
fun seat(nav: Nav = LocalNav.current): Seat {
    val hub = App.instance.hub
    val watching by hub.watching.collectAsState()
    val ui by hub.ui.collectAsState()
    return when {
        officialOn() || !watching || ui.track?.watchable != true -> Seat.NONE
        WatchState.pip -> Seat.PIP
        WatchState.full -> Seat.FULL
        nav.nowPlaying -> Seat.PLAYER
        VideoPrefs.mini -> Seat.MINI
        else -> Seat.NONE
    }
}

/** Opens the player on the video of [t]. [play] starts it when something else is on. */
fun watchVideo(t: Track, nav: Nav, play: () -> Unit) {
    val hub = App.instance.hub
    if (hub.current()?.id == t.id) { hub.watch(true); hub.play() } else { hub.watching.value = true; play() }
    nav.nowPlaying = true
}

/** The picture of the video playing now; its cover until the first image arrives, or when there is none. */
@Composable
fun VideoPicture(t: Track, modifier: Modifier = Modifier, small: Boolean = false) {
    val hub = App.instance.hub
    val pic by hub.picture.collectAsState()
    val ui by hub.ui.collectAsState()
    LifecycleStartEffect(Unit) { hub.screen(true); onStopOrDispose { hub.screen(false) } }   // in the background only the sound goes on
    var slow by remember { mutableStateOf(false) }   // a short stop is not worth a sign
    LaunchedEffect(pic.waiting) { slow = false; if (pic.waiting) { delay(400); slow = true } }
    Box(modifier.background(Color.Black).onGloballyPositioned {
        val b = it.boundsInWindow(); WatchState.bounds = android.graphics.Rect(b.left.roundToInt(), b.top.roundToInt(), b.right.roundToInt(), b.bottom.roundToInt())
    }, contentAlignment = Alignment.Center) {
        if (!pic.ready) Cover(null, 1024, Modifier.matchParentSize().alpha(if (pic.failed) 1f else 0.45f), androidx.compose.ui.graphics.RectangleShape, art = t.localArt)
        AndroidView({ TextureView(it).also(hub.exo::setVideoTextureView) }, Modifier.matchParentSize().alpha(if (pic.ready) 1f else 0f),
            onRelease = hub.exo::clearVideoTextureView, update = { it.keepScreenOn = ui.playing })
        if (!pic.failed && (!pic.ready || slow)) Box(Modifier.clip(Corner).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 10.dp, vertical = 5.dp)) { Countdown(compact = true) }
        if (pic.failed && !small) Text(tr("Sem imagem agora, só o áudio", "No picture right now, only the sound"), style = Type.tech.copy(color = Bone),
            modifier = Modifier.align(Alignment.BottomCenter).padding(10.dp).clip(Corner).background(Color.Black.copy(alpha = 0.7f)).padding(horizontal = 10.dp, vertical = 5.dp))
    }
}

/** What is being said, over the bottom of the picture. */
@Composable
fun Subtitles(t: Track, modifier: Modifier = Modifier, size: Int = 14) {
    if (!VideoPrefs.subtitles) return
    val app = App.instance
    val pic by app.hub.picture.collectAsState()
    var lines by remember(t.id) { mutableStateOf<List<Subtitle>?>(null) }
    LaunchedEffect(t.id, pic.ready) {
        if (!pic.ready || lines != null) return@LaunchedEffect   // known only once the video was opened
        lines = app.api.online.subtitles(t)
        if (lines?.isEmpty() == true) app.store.toast.tryEmit(tr("Este vídeo não tem legendas", "This video has no subtitles"))
    }
    val l = lines?.takeIf { it.isNotEmpty() } ?: return
    var text by remember(t.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(l) { while (true) { text = subtitleAt(l, app.hub.positionMs()); delay(120) } }
    text?.let { Text(it, modifier.widthIn(max = 560.dp).clip(Corner).background(Color.Black.copy(alpha = 0.72f)).padding(horizontal = 10.dp, vertical = 4.dp),
        style = Type.body.copy(color = Color.White, fontSize = size.sp, lineHeight = (size * 1.3f).sp), textAlign = TextAlign.Center) }
}

// ---------------------------------------------------------------- the small player over the app
/** The video goes on in a corner while the user looks around. Tap: back to the player. Drag: another corner. Thrown off the side: only the sound stays. */
@Composable
fun MiniVideo(dock: androidx.compose.ui.unit.Dp) {
    val nav = LocalNav.current
    val hub = App.instance.hub
    val ui by hub.ui.collectAsState()
    if (seat() != Seat.MINI) return
    val t = ui.track ?: return
    val pic by hub.picture.collectAsState()
    val haptic = rememberHaptic()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().displayCutoutPadding().imePadding().padding(start = 10.dp, end = 10.dp, top = 10.dp, bottom = dock)) {
        val w = if (pic.ratio >= 1f) minOf(208.dp, maxWidth * 0.6f) else 200.dp * pic.ratio.coerceAtLeast(0.45f)
        val h = w / pic.ratio.coerceAtLeast(0.45f)
        val maxX = with(density) { (maxWidth - w).toPx() }.coerceAtLeast(0f); val maxY = with(density) { (maxHeight - h).toPx() }.coerceAtLeast(0f)
        val at = remember { Animatable(Offset(if (WatchState.right) maxX else 0f, maxY * WatchState.height), Offset.VectorConverter) }
        LaunchedEffect(maxX, maxY) { at.snapTo(Offset(if (WatchState.right) maxX else 0f, maxY * WatchState.height)) }   // turned sideways, keyboard, another shape
        val enter = remember { Animatable(0.9f) }
        LaunchedEffect(Unit) { enter.animateTo(1f, RizeMotion.sheet()) }
        val span by rememberUpdatedState(Offset(maxX, maxY)); val wide by rememberUpdatedState(with(density) { w.toPx() })
        Box(Modifier.offset { IntOffset(at.value.x.roundToInt(), at.value.y.roundToInt()) }.size(w, h)
            .graphicsLayer { scaleX = enter.value; scaleY = enter.value; alpha = ((enter.value - 0.9f) * 10).coerceIn(0f, 1f) * (1f - maxOf(-at.value.x, at.value.x - span.x, 0f) / wide).coerceIn(0f, 1f) }
            .shadow(14.dp, Corner).clip(Corner).border(1.dp, Rize.BorderFocus, Corner)
            .pointerInput(Unit) {
                val speed = VelocityTracker()
                fun settle() = scope.launch {
                    val v = speed.calculateVelocity(); val to = at.value + Offset(v.x, v.y) * 0.12f   // where the throw was going
                    if (to.x < -wide * 0.45f || to.x > span.x + wide * 0.45f) {
                        haptic(Haptic.Light); at.animateTo(at.value.copy(x = if (to.x < 0) -wide else span.x + wide), RizeMotion.tween(160)); hub.watch(false)
                    } else {
                        WatchState.right = to.x > span.x / 2; WatchState.height = if (span.y > 0) (to.y / span.y).coerceIn(0f, 1f) else 1f
                        at.animateTo(Offset(if (WatchState.right) span.x else 0f, span.y * WatchState.height), RizeMotion.vinyl())
                    }
                }
                detectDragGestures(onDragStart = { speed.resetTracking() }, onDragEnd = { settle() }, onDragCancel = { settle() }) { c, d ->
                    c.consume(); speed.addPosition(c.uptimeMillis, at.value + d)
                    scope.launch { at.snapTo((at.value + d).let { it.copy(y = it.y.coerceIn(0f, span.y)) }) }
                }
            }
            .semantics { contentDescription = tr("Vídeo em miniatura. Toque para abrir", "Small video. Tap to open"); role = Role.Button }
            .tapCard { nav.nowPlaying = true }) {
            VideoPicture(t, Modifier.fillMaxSize(), small = true)
            Box(Modifier.align(Alignment.TopEnd).padding(4.dp).clip(Corner).background(Color.Black.copy(alpha = 0.6f))) {
                IconBtn(Ico.Close, tr("Fechar o vídeo e continuar só com o áudio", "Close the video and keep only the sound"), tint = Bone, size = 34.dp, iconSize = 18.dp) { hub.watch(false) }
            }
        }
    }
}

// ---------------------------------------------------------------- the window over other apps
private fun Activity.hasPip() = packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

/** Android takes shapes between 1:2.39 and 2.39:1. The buttons come from the media session. */
private fun pipParams(auto: Boolean): PictureInPictureParams = PictureInPictureParams.Builder()
    .setAspectRatio(Rational((WatchState.ratio.coerceIn(0.42f, 2.38f) * 1000).roundToInt(), 1000))
    .setSourceRectHint(WatchState.bounds)
    .apply { if (Build.VERSION.SDK_INT >= 31) { setAutoEnterEnabled(auto); setSeamlessResizeEnabled(true) } }.build()

fun openPip(act: Activity?) {
    if (act == null || !act.hasPip() || !runCatching { act.enterPictureInPictureMode(pipParams(false)) }.onFailure { android.util.Log.w("RizeTune", "window", it) }.getOrDefault(false))
        App.instance.store.toast.tryEmit(tr("Este aparelho não permitiu a janela flutuante", "This device did not allow the floating window"))
}
/** The user is leaving the app: before Android 12 the app has to ask for the window itself. */
fun leavingApp(act: Activity) {
    if (Build.VERSION.SDK_INT < 31 && WatchState.canPip && act.hasPip()) runCatching { act.enterPictureInPictureMode(pipParams(false)) }
}

/** Tells Android when leaving the app should keep the video floating, and draws the video alone while it floats. Goes over everything else. */
@Composable
fun PipVideo() {
    val hub = App.instance.hub
    val act = LocalView.current.context as? Activity
    val ui by hub.ui.collectAsState()
    val pic by hub.picture.collectAsState()
    val s = seat()
    val can = VideoPrefs.pip && s != Seat.NONE && ui.playing && pic.ready && act?.hasPip() == true
    LaunchedEffect(can, pic.ratio, s) {
        WatchState.canPip = can; WatchState.ratio = pic.ratio
        if (can) delay(350)   // the picture has reached its place: the window grows out of it
        if (act?.hasPip() == true) runCatching { act.setPictureInPictureParams(pipParams(can)) }.onFailure { android.util.Log.w("RizeTune", "window", it) }
    }
    if (!WatchState.pip) return
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        ui.track?.let { t -> if (s == Seat.PIP) VideoPicture(t, Modifier.aspectRatio(pic.ratio), small = true) else Cover(null, 512, Modifier.fillMaxSize(), art = t.localArt) }
    }
}
