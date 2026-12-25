package com.rizetune.app.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.rizetune.app.App
import com.rizetune.app.Lang
import com.rizetune.app.data.Frames
import com.rizetune.app.data.Track
import com.rizetune.app.data.chapterAt
import com.rizetune.app.data.label
import com.rizetune.app.tr
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

// The controls of the big video player: in the player page and in full screen.

private val PACES = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
fun paceLabel(v: Float): String = java.text.DecimalFormat("0.##", java.text.DecimalFormatSymbols(Lang.locale)).format(v.toDouble()) + "×"

// ---------------------------------------------------------------- touch
/** Skips that add up: four quick taps are 40 seconds, counted from where the first one was. */
private class Skips {
    var total by mutableIntStateOf(0); private set
    var count by mutableIntStateOf(0); private set
    private var goal = 0L; private var last = 0L
    fun recent() = SystemClock.uptimeMillis() - last < 800
    fun by(seconds: Int) {
        val hub = App.instance.hub
        if (!recent()) goal = hub.positionMs()
        if (!recent() || total > 0 != seconds > 0) total = 0
        goal = (goal + seconds * 1000L).coerceIn(0, hub.durationMs().coerceAtLeast(1) - 1); last = SystemClock.uptimeMillis()
        total += seconds; count++; hub.seekTo(goal)
    }
}

private enum class Side { LEFT, RIGHT }

/** The video under the finger. Tap: controls. Two taps on a side: 10 seconds, and more with each tap. Hold: twice as fast.
 *  In full screen, sliding up or down changes the brightness (left) or the volume (right). */
@Composable
private fun VideoTouch(full: Boolean, locked: Boolean, skips: Skips, onTap: () -> Unit, modifier: Modifier, content: @Composable BoxScope.() -> Unit) {
    val hub = App.instance.hub
    val ctx = LocalContext.current
    val haptic = rememberHaptic()
    val tap by rememberUpdatedState(onTap)
    var fast by remember { mutableStateOf(false) }
    var level by remember { mutableStateOf<Pair<Side, Float>?>(null) }
    var said by remember { mutableIntStateOf(0) }
    LaunchedEffect(level, said) { if (level != null) { delay(700); level = null } }
    DisposableEffect(Unit) { onDispose { hub.rush(false) } }
    val audio = remember { ctx.getSystemService(AudioManager::class.java) }
    val window = (LocalView.current.context as? Activity)?.window
    if (full) DisposableEffect(Unit) { onDispose { window?.let { w -> w.attributes = w.attributes.also { it.screenBrightness = -1f } } } }
    Box(modifier.pointerInput(locked) {
        if (locked) { detectTapGestures(onTap = { tap() }); return@pointerInput }
        fun side(o: Offset) = if (o.x < size.width / 2) -10 else 10
        detectTapGestures(
            onTap = { o -> if (skips.recent()) { haptic(Haptic.Light); skips.by(side(o)) } else tap() },
            onDoubleTap = { o -> haptic(Haptic.Light); skips.by(side(o)) },
            onLongPress = { if (hub.ui.value.playing) { haptic(Haptic.Success); fast = true; hub.rush(true) } },
            onPress = { tryAwaitRelease(); if (fast) { fast = false; hub.rush(false) } })
    }.then(if (!full || locked) Modifier else Modifier.pointerInput(Unit) {
        var at = 0f; var side: Side? = null; val edge = 40.dp.toPx()
        val top = audio?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15
        detectVerticalDragGestures(onDragStart = { o ->
            // the edges belong to Android's own bars
            side = if (o.y < edge || o.y > size.height - edge) null else if (o.x < size.width / 2) Side.LEFT else Side.RIGHT
            at = if (side == Side.RIGHT) (audio?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0).toFloat() / top
                else window?.attributes?.screenBrightness?.takeIf { it >= 0 } ?: runCatching { android.provider.Settings.System.getInt(ctx.contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS) / 255f }.getOrDefault(0.5f)
        }) { c, dy ->
            val s = side ?: return@detectVerticalDragGestures
            c.consume(); at = (at - dy / (size.height * 0.75f)).coerceIn(0f, 1f); level = s to at; said++
            if (s == Side.RIGHT) audio?.setStreamVolume(AudioManager.STREAM_MUSIC, (at * top).roundToInt(), 0)
            else window?.let { w -> w.attributes = w.attributes.also { it.screenBrightness = at.coerceAtLeast(0.01f) } }
        }
    }), contentAlignment = Alignment.Center) {
        content()
        // how far the taps went, on the side they were made
        var show by remember { mutableStateOf(false) }
        LaunchedEffect(skips.count) { if (skips.count > 0) { show = true; delay(750); show = false } }
        for (dir in listOf(-1, 1)) AnimatedVisibility(show && skips.total * dir > 0, Modifier.align(if (dir < 0) Alignment.CenterStart else Alignment.CenterEnd).padding(horizontal = if (full) 90.dp else 22.dp), enter = fadeIn(RizeMotion.tween(90)), exit = fadeOut(RizeMotion.tween(200))) {
            Bubble { Text((if (dir < 0) "− " else "+ ") + kotlin.math.abs(skips.total) + " s", style = Type.h2.copy(color = Bone)) }
        }
        AnimatedVisibility(fast, Modifier.align(Alignment.TopCenter).padding(top = 14.dp), enter = fadeIn(RizeMotion.tween(90)), exit = fadeOut(RizeMotion.tween(120))) { Bubble { Text("2×  ▸▸", style = Type.title.copy(color = Bone)) } }
        level?.let { (s, v) ->
            Row(Modifier.align(Alignment.TopCenter).padding(top = 18.dp).clip(Corner).background(Color.Black.copy(alpha = 0.7f)).padding(horizontal = 14.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(if (s == Side.LEFT) Ico.Sun else Ico.Volume, if (s == Side.LEFT) tr("Brilho", "Brightness") else "Volume", Modifier.size(20.dp), tint = Bone)
                Box(Modifier.width(140.dp).height(4.dp).clip(Corner).background(Bone.copy(alpha = 0.25f))) { Box(Modifier.fillMaxHeight().fillMaxWidth(v).background(Rize.Kakugan)) }
                Text("${(v * 100).roundToInt()}%", style = Type.tech.copy(color = Bone), modifier = Modifier.width(44.dp))
            }
        }
    }
}

@Composable
private fun Bubble(content: @Composable () -> Unit) = Box(Modifier.clip(Corner).background(Color.Black.copy(alpha = 0.62f)).padding(horizontal = 16.dp, vertical = 8.dp)) { content() }

// ---------------------------------------------------------------- the seek bar
/** One small frame of the video, cut from its sheet. */
@Composable
private fun FrameAt(frames: Frames, ms: Long, modifier: Modifier) {
    val ctx = LocalContext.current
    val spot = frames.at(ms)
    var sheet by remember { mutableStateOf<Pair<String, ImageBitmap>?>(null) }
    LaunchedEffect(spot?.sheet) {
        val url = spot?.sheet ?: return@LaunchedEffect
        if (sheet?.first == url) return@LaunchedEffect
        delay(60)   // a quick slide goes past many sheets
        val r = ctx.imageLoader.execute(ImageRequest.Builder(ctx).data(url).size(coil3.size.Size.ORIGINAL).allowHardware(false).build())
        (r as? SuccessResult)?.image?.toBitmap()?.let { sheet = url to it.asImageBitmap() }
    }
    Canvas(modifier.background(Color.Black)) {
        val img = sheet?.takeIf { it.first == spot?.sheet }?.second ?: return@Canvas
        if (spot!!.x + frames.width <= img.width && spot.y + frames.height <= img.height)
            drawImage(img, IntOffset(spot.x, spot.y), IntSize(frames.width, frames.height), dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()))
    }
}

/** Drag anywhere on it: a small frame shows what is there. Chapters cut the bar. */
@Composable
private fun VideoSeek(onTouch: (Boolean) -> Unit) {
    val hub = App.instance.hub
    val video by hub.video.collectAsState()
    val haptic = rememberHaptic()
    val chapters = video?.chapters.orEmpty()
    var pos by remember { mutableLongStateOf(hub.positionMs()) }
    var ready by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(hub.durationMs().coerceAtLeast(1)) }
    var drag by remember { mutableStateOf<Float?>(null) }
    var width by remember { mutableIntStateOf(1) }
    var goal by remember { mutableLongStateOf(-1L) }   // where the finger let go, until the player is there
    LaunchedEffect(Unit) { while (true) {
        val p = hub.positionMs(); if (goal >= 0 && kotlin.math.abs(p - goal) < 1500) goal = -1
        pos = if (goal >= 0) goal else p; ready = hub.exo.bufferedPosition; dur = hub.durationMs().coerceAtLeast(1); delay(200)
    } }
    LaunchedEffect(goal) { if (goal >= 0) { delay(2500); goal = -1 } }
    val at = drag?.let { (it * dur).toLong() } ?: pos
    val now = chapterAt(chapters, at)
    LaunchedEffect(now) { if (drag != null) haptic(Haptic.Tick) }
    val thick by animateDpAsState(if (drag != null) 7.dp else 4.dp, RizeMotion.tween(120), label = "seek")
    val touch by rememberUpdatedState(onTouch)
    Column {
        Box(Modifier.fillMaxWidth()) {
            Canvas(Modifier.fillMaxWidth().height(36.dp).semantics {
                contentDescription = tr("Posição no vídeo", "Position in the video"); stateDescription = "${fmt(at)} / ${fmt(dur)}"
                progressBarRangeInfo = ProgressBarRangeInfo(at.toFloat() / dur, 0f..1f); setProgress { hub.seekTo((it.coerceIn(0f, 1f) * dur).toLong()); true }
            }.pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(); down.consume(); width = size.width
                    drag = (down.position.x / size.width).coerceIn(0f, 1f); touch(true)
                    var lost = false
                    while (true) {
                        val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: run { lost = true; null } ?: break
                        c.consume(); if (!c.pressed) break
                        drag = (c.position.x / size.width).coerceIn(0f, 1f)
                    }
                    if (!lost) drag?.let { goal = (it * dur).toLong().coerceAtMost(dur - 1); pos = goal; hub.seekTo(goal) }
                    drag = null; touch(false)
                }
            }) {
                val h = thick.toPx(); val y = (size.height - h) / 2; val r = CornerRadius(h / 2)
                fun bar(to: Float, c: Color) { if (to > 0) drawRoundRect(c, Offset(0f, y), Size(size.width * to.coerceIn(0f, 1f), h), r) }
                bar(1f, Bone.copy(alpha = 0.22f)); bar(ready.toFloat() / dur, Bone.copy(alpha = 0.3f)); bar(at.toFloat() / dur, Rize.Kakugan)
                chapters.forEach { if (it.at in 1 until dur) drawRect(Color.Black, Offset(size.width * it.at / dur - 1.dp.toPx(), y), Size(2.dp.toPx(), h)) }
                drawCircle(if (drag != null) Bone else Rize.Kakugan, if (drag != null) 9.dp.toPx() else 6.dp.toPx(), Offset(size.width * at / dur, size.height / 2))
            }
            drag?.let { d ->
                val frames = video?.frames
                val w = 168.dp; val half = with(LocalDensity.current) { (w / 2).toPx() }
                Column(Modifier.align(Alignment.TopStart).width(w)
                    .layoutAbove { (d * width - half).coerceIn(0f, (width - 2 * half).coerceAtLeast(0f)).roundToInt() },
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (frames != null) FrameAt(frames, at, Modifier.fillMaxWidth().aspectRatio(frames.width.toFloat() / frames.height.coerceAtLeast(1)).clip(Corner))
                    Text(fmt(at), style = Type.tech.copy(color = Bone), maxLines = 1,
                        modifier = Modifier.clip(Corner).background(Color.Black.copy(alpha = 0.75f)).padding(horizontal = 8.dp, vertical = 3.dp))
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("${fmt(at)} / ${fmt(dur)}", style = Type.tech.copy(color = Bone.copy(alpha = 0.85f)))
            Text(chapters.getOrNull(now)?.title.orEmpty(), style = Type.tech.copy(color = Bone.copy(alpha = 0.7f)), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Over the bar, wherever the finger is, without taking room. */
private fun Modifier.layoutAbove(x: () -> Int) = layout { m, c ->
    val p = m.measure(c.copy(minWidth = 0, minHeight = 0, maxHeight = androidx.compose.ui.unit.Constraints.Infinity))
    layout(0, 0) { p.place(x(), -p.height - 4) }
}

// ---------------------------------------------------------------- choices: speed, sharpness, chapters
private class Choice(val label: String, val on: Boolean, val pick: () -> Unit)
@Composable
private fun paceChoices(): List<Choice> { val hub = App.instance.hub; val p by hub.pace.collectAsState(); return PACES.map { v -> Choice(if (v == 1f) "Normal" else paceLabel(v), p == v) { hub.setPace(v) } } }
@Composable
private fun sizeChoices(): List<Choice> {
    val app = App.instance; val now by app.hub.lines.collectAsState(); val video by app.hub.video.collectAsState()
    return listOf(Choice(tr("Automática (${app.api.online.autoLines()}p)", "Automatic (${app.api.online.autoLines()}p)"), now == 0) { app.hub.pickLines(0) }) +
        video?.sizes.orEmpty().filter { it >= 240 }.map { n -> Choice("${n}p", now == n) { app.hub.pickLines(n) } }
}
@Composable
private fun sizeLabel(): String { val n by App.instance.hub.lines.collectAsState(); return if (n == 0) tr("Qualidade", "Quality") else "${n}p" }

@Composable
private fun ChoiceRow(c: Choice, after: () -> Unit) = Row(Modifier.fillMaxWidth().semantics { role = Role.RadioButton; selected = c.on }.clickable { c.pick(); after() }.heightIn(min = 46.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    Mark(if (c.on) Rize.Kakugan else Color.Transparent, 8.dp); Text(c.label, style = Type.title.copy(color = if (c.on) Rize.Text else Rize.TextSecondary))
}

/** The chapters, each with a small frame of its beginning; the one playing is marked and kept in sight. */
@Composable
fun Chapters(modifier: Modifier = Modifier, after: () -> Unit = {}) {
    val hub = App.instance.hub
    val video by hub.video.collectAsState()
    val v = video ?: return
    var now by remember { mutableIntStateOf(chapterAt(v.chapters, hub.positionMs())) }
    LaunchedEffect(v) { while (true) { now = chapterAt(v.chapters, hub.positionMs()); delay(400) } }
    val list = rememberLazyListState((now - 1).coerceAtLeast(0))
    LaunchedEffect(now) { if (now >= 0 && !list.isScrollInProgress && list.layoutInfo.visibleItemsInfo.none { it.index == now }) list.animateScrollToItem((now - 1).coerceAtLeast(0)) }
    LazyColumn(modifier, list) {
        itemsIndexed(v.chapters) { i, c ->
            Row(Modifier.fillMaxWidth().clip(Corner).clickable { hub.seekTo(c.at); hub.play(); now = i; after() }.padding(vertical = 6.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                v.frames?.let { FrameAt(it, c.at + 1500, Modifier.width(84.dp).aspectRatio(it.width.toFloat() / it.height.coerceAtLeast(1)).clip(Corner)) }
                Column(Modifier.weight(1f)) {
                    Text(c.title, style = Type.title.copy(color = if (i == now) Rize.Kakugan else Rize.Text), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(fmt(c.at), style = Type.tech.copy(color = Rize.TextMuted))
                }
            }
        }
    }
}

// ---------------------------------------------------------------- in the player page
@Composable
private fun MenuChip(label: String, on: Boolean, choices: List<Choice>) {
    var open by remember { mutableStateOf(false) }
    Box { MChip(label, on) { open = true }
        DropdownMenu(open, { open = false }, containerColor = Rize.Elevated, shape = Corner) { choices.forEach { c -> ChoiceRow(c) { open = false } } } }
}

/** The video in the player page, with what can be changed about it under the picture. */
@Composable
fun VideoStage(t: Track, land: Boolean) {
    val hub = App.instance.hub
    val pic by hub.picture.collectAsState()
    val ui by hub.ui.collectAsState()
    val video by hub.video.collectAsState()
    val pace by hub.pace.collectAsState()
    val act = LocalView.current.context as? Activity
    val here = seat() == Seat.PLAYER
    val skips = remember { Skips() }
    var controls by remember { mutableStateOf(false) }
    LaunchedEffect(controls, ui.playing, skips.count) { if (controls && ui.playing) { delay(3000); controls = false } }
    val some = video?.chapters.orEmpty().isNotEmpty() && !land
    Column(Modifier.fillMaxSize(), verticalArrangement = if (some) Arrangement.Top else Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Box((if (some && pic.ratio >= 1f) Modifier.fillMaxWidth() else Modifier.weight(1f, fill = false)).aspectRatio(pic.ratio, matchHeightConstraintsFirst = pic.ratio < 1f).clip(Corner)) {
            // the picture is somewhere else while this page slides away or the video fills the screen
            if (!here) Cover(null, 512, Modifier.fillMaxSize(), art = t.localArt)
            else VideoTouch(false, false, skips, { controls = !controls }, Modifier.fillMaxSize()) {
                VideoPicture(t, Modifier.fillMaxSize())
                Subtitles(t, Modifier.align(Alignment.BottomCenter).padding(horizontal = 12.dp, vertical = 8.dp), 13)
                androidx.compose.animation.AnimatedVisibility(controls, Modifier.fillMaxSize(), enter = fadeIn(RizeMotion.tween(120)), exit = fadeOut(RizeMotion.tween(180))) {
                    Row(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.4f)), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterHorizontally)) {
                        Skip("−10", tr("Voltar 10 segundos", "Back 10 seconds")) { skips.by(-10) }
                        PlayButton(ui.playing, 60.dp) { hub.toggle() }
                        Skip("+10", tr("Avançar 10 segundos", "Forward 10 seconds")) { skips.by(10) }
                    }
                }
                Box(Modifier.align(Alignment.TopEnd).padding(6.dp).clip(Corner).background(Color.Black.copy(alpha = 0.6f))) { IconBtn(Ico.Full, tr("Tela cheia", "Full screen"), tint = Bone) { WatchState.full = true } }
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
            MenuChip(if (pace == 1f) tr("Velocidade", "Speed") else paceLabel(pace), pace != 1f, paceChoices())
            MChip(tr("Legendas", "Subtitles"), VideoPrefs.subtitles) { VideoPrefs.subtitles = !VideoPrefs.subtitles }
            val lines by hub.lines.collectAsState()
            MenuChip(sizeLabel(), lines != 0, sizeChoices())
            MChip(tr("Janela", "Window"), false) { openPip(act) }
        }
        if (some) Chapters(Modifier.weight(1f, fill = false).padding(top = 8.dp))
    }
}

// ---------------------------------------------------------------- full screen
/** The video alone on the screen, sideways when it is wide. */
@Composable
fun FullscreenVideo() {
    if (!WatchState.full || WatchState.pip) return
    val hub = App.instance.hub
    val ui by hub.ui.collectAsState()
    val pic by hub.picture.collectAsState()
    val video by hub.video.collectAsState()
    val pace by hub.pace.collectAsState()
    val t = ui.track?.takeIf { it.watchable } ?: run { LaunchedEffect(Unit) { WatchState.full = false }; return }
    val view = LocalView.current
    val act = view.context as? Activity
    val wide = pic.ratio > 1f
    DisposableEffect(wide) {
        act?.requestedOrientation = if (wide) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        onDispose { act?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    }
    DisposableEffect(Unit) {
        val ctl = act?.window?.let { WindowCompat.getInsetsController(it, view) }
        ctl?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        ctl?.hide(WindowInsetsCompat.Type.systemBars())
        Rize.masked++
        onDispose { Rize.masked--; ctl?.show(WindowInsetsCompat.Type.systemBars()) }
    }
    val skips = remember { Skips() }
    var controls by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }   // a finger is on the bar
    var poke by remember { mutableIntStateOf(0) }
    var locked by remember { mutableStateOf(false) }
    var panel by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(controls, poke, ui.playing, busy, panel, skips.count) { if (controls && !busy && panel == null && (ui.playing || locked)) { delay(3500); controls = false } }
    BackHandler { when { panel != null -> panel = null; locked -> { locked = false; controls = true }; else -> WatchState.full = false } }
    VideoTouch(true, locked, skips, { if (panel != null) panel = null else { controls = !controls; poke++ } }, Modifier.fillMaxSize().background(Color.Black)) {
        BoxWithConstraints(Modifier.fillMaxSize().clipToBounds(), contentAlignment = Alignment.Center) {
            val screen = maxWidth / maxHeight
            val byWidth = (pic.ratio > screen) != VideoPrefs.fill
            val w by animateDpAsState(if (byWidth) maxWidth else maxHeight * pic.ratio, RizeMotion.tween(220), label = "fill")
            VideoPicture(t, Modifier.requiredSize(w, w / pic.ratio))
        }
        val lift by animateDpAsState(if (controls && !locked) 84.dp else 18.dp, RizeMotion.tween(180), label = "lift")
        if (!busy) Subtitles(t, Modifier.align(Alignment.BottomCenter).padding(horizontal = 40.dp).padding(bottom = lift), 18)
        androidx.compose.animation.AnimatedVisibility(controls, Modifier.fillMaxSize(), enter = fadeIn(RizeMotion.tween(150)), exit = fadeOut(RizeMotion.tween(220))) {
            if (locked) Box(Modifier.fillMaxSize().displayCutoutPadding().padding(18.dp)) {
                Row(Modifier.align(Alignment.CenterEnd).clip(Corner).background(Color.Black.copy(alpha = 0.7f)).clickable { locked = false; poke++ }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Ico.Lock, null, Modifier.size(20.dp), tint = Bone); Text(tr("Desbloquear", "Unlock"), style = Type.title.copy(color = Bone))
                }
            }
            else Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.8f), 0.3f to Color.Black.copy(alpha = 0.4f), 0.65f to Color.Black.copy(alpha = 0.4f), 1f to Color.Black.copy(alpha = 0.8f))).displayCutoutPadding().padding(horizontal = 20.dp, vertical = 10.dp)) {
                Row(Modifier.align(Alignment.TopStart).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconBtn(Ico.Down, tr("Sair da tela cheia", "Leave full screen"), tint = Bone, size = 48.dp) { WatchState.full = false }
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(t.title, style = Type.title.copy(color = Bone), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(t.artist.label, style = Type.sub.copy(color = Bone.copy(alpha = 0.75f)), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (video?.chapters.orEmpty().isNotEmpty()) Tool(tr("Capítulos", "Chapters"), false) { panel = "chapters" }
                    Tool(if (pace == 1f) "1×" else paceLabel(pace), pace != 1f, tr("Velocidade", "Speed")) { panel = "pace" }
                    Tool(sizeLabel(), false) { panel = "size" }
                    IconBtn(Ico.Subs, tr("Legendas", "Subtitles"), tint = if (VideoPrefs.subtitles) Rize.Kakugan else Bone, size = 46.dp) { VideoPrefs.subtitles = !VideoPrefs.subtitles; poke++ }
                    IconBtn(Ico.Lock, tr("Bloquear a tela", "Lock the screen"), tint = Bone, size = 46.dp) { locked = true; controls = false }
                }
                if (!busy) Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    IconBtn(Ico.Prev, tr("Anterior", "Previous"), tint = Bone, size = 56.dp, iconSize = 28.dp) { hub.prev(); poke++ }
                    Skip("−10", tr("Voltar 10 segundos", "Back 10 seconds")) { skips.by(-10) }
                    PlayButton(ui.playing, 72.dp) { hub.toggle(); poke++ }
                    Skip("+10", tr("Avançar 10 segundos", "Forward 10 seconds")) { skips.by(10) }
                    IconBtn(Ico.Next, tr("Próxima", "Next"), tint = Bone, size = 56.dp, iconSize = 28.dp) { hub.next(); poke++ }
                }
                Row(Modifier.align(Alignment.BottomCenter), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.weight(1f).padding(end = 10.dp)) { VideoSeek { busy = it; poke++ } }
                    IconBtn(Ico.Window, tr("Janela flutuante", "Floating window"), tint = Bone, size = 46.dp) { openPip(act) }
                    IconBtn(Ico.Fill, if (VideoPrefs.fill) tr("Mostrar o vídeo inteiro", "Show the whole picture") else tr("Preencher a tela", "Fill the screen"), tint = if (VideoPrefs.fill) Rize.Kakugan else Bone, size = 46.dp) { VideoPrefs.fill = !VideoPrefs.fill; poke++ }
                    IconBtn(Ico.Shrink, tr("Sair da tela cheia", "Leave full screen"), tint = Bone, size = 46.dp) { WatchState.full = false }
                }
            }
        }
        androidx.compose.animation.AnimatedVisibility(panel != null, Modifier.align(Alignment.CenterEnd), enter = slideInHorizontally(RizeMotion.sheet()) { it } + fadeIn(RizeMotion.tween(120)), exit = slideOutHorizontally(RizeMotion.sheet()) { it } + fadeOut(RizeMotion.tween(120))) {
            var shown by remember { mutableStateOf(panel) }; if (panel != null) shown = panel   // keeps its content while it leaves
            val room = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp
            Column(Modifier.fillMaxHeight().width(minOf(360, room * 85 / 100).dp).background(Rize.Surface).pointerInput(Unit) { detectTapGestures { } }
                .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.End + WindowInsetsSides.Top)).padding(top = 14.dp)) {
                Row(Modifier.padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { CardTitle(when (shown) { "chapters" -> tr("Capítulos", "Chapters"); "pace" -> tr("Velocidade", "Speed"); else -> tr("Qualidade", "Quality") }) }
                    IconBtn(Ico.Close, tr("Fechar", "Close"), tint = Rize.Text) { panel = null }
                }
                if (shown == "chapters") Chapters(Modifier.padding(horizontal = 12.dp)) { panel = null }
                else Column(Modifier.verticalScroll(rememberScrollState())) { (if (shown == "pace") paceChoices() else sizeChoices()).forEach { c -> ChoiceRow(c) { panel = null } } }
            }
        }
    }
}

@Composable
private fun Tool(text: String, on: Boolean, label: String = text, go: () -> Unit) = Box(Modifier.heightIn(min = 46.dp).widthIn(min = 46.dp).semantics { contentDescription = label; role = Role.Button }.tapCard { go() }.padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
    Text(text, style = Type.title.copy(color = if (on) Rize.Kakugan else Bone), maxLines = 1)
}

@Composable
private fun Skip(text: String, label: String, go: () -> Unit) = Box(Modifier.size(60.dp).semantics { contentDescription = label; role = Role.Button }.tapCard { go() }, contentAlignment = Alignment.Center) {
    Text(text, style = Type.h2.copy(color = Bone))
}
