package com.rizetune.app.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.rizetune.app.App
import com.rizetune.app.playback.Spectrum
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

val VIZ_MODES = listOf("kagune" to "Kagune", "spectrum" to "Espectro", "radial" to "Vinil", "galaxy" to "Warp")

/** Ids of styles that no longer exist (removed sprite visualizers) → the default style. */
private fun migrateVizMode(m: String?): String = m?.takeIf { id -> VIZ_MODES.any { it.first == id } } ?: "kagune"

/** Full-screen visualizer state (opened from Now Playing → Visual). */
object VisualState {
    private val prefs get() = App.instance.getSharedPreferences("settings", 0)
    var open by mutableStateOf(false)
    var mode by mutableStateOf(migrateVizMode(prefs.getString("vizMode", null)).also { m ->
        if (prefs.getString("vizMode", null).let { it != null && it != m }) prefs.edit().putString("vizMode", m).apply()
    })
    fun choose(m: String) { mode = m; prefs.edit().putString("vizMode", m).apply() }
    fun cycle(d: Int) { val i = VIZ_MODES.indexOfFirst { it.first == mode }; choose(VIZ_MODES[(i + d + VIZ_MODES.size) % VIZ_MODES.size].first) }
}


// ===================================================================================== full-screen stage
/** Immersive: system bars hidden, screen kept on, only the visual. Tap → controls fade in (auto-hide), swipe ←/→ → next style. */
@Composable
fun FullscreenVisualizer() {
    if (!VisualState.open) return
    val app = App.instance
    val ui by app.hub.ui.collectAsState()
    val t = ui.track ?: run { VisualState.open = false; return }
    val view = LocalView.current
    DisposableEffect(Unit) {
        val win = (view.context as? Activity)?.window
        val ctl = win?.let { WindowCompat.getInsetsController(it, view) }
        ctl?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        ctl?.hide(WindowInsetsCompat.Type.systemBars())
        view.keepScreenOn = true
        Rize.masked++   // the visualizer is always on the ink side
        onDispose { Rize.masked--; ctl?.show(WindowInsetsCompat.Type.systemBars()); view.keepScreenOn = false }
    }
    BackHandler { VisualState.open = false }
    val haptic = rememberHaptic()
    var controls by remember { mutableStateOf(false) }
    var poke by remember { mutableIntStateOf(0) }
    LaunchedEffect(controls, poke) { if (controls) { delay(3800); controls = false } }
    val (m1, m2) = rememberMood(t.album.coverHash)

    Box(Modifier.fillMaxSize().background(Color.Black)
        .pointerInput(Unit) { detectTapGestures(onTap = { controls = !controls; poke++ }, onDoubleTap = { haptic(Haptic.Light); VisualState.cycle(1) }) }
        .pointerInput(Unit) {
            var dx = 0f
            detectHorizontalDragGestures(onDragStart = { dx = 0f }, onDragEnd = { if (abs(dx) > 120) { haptic(Haptic.Tick); VisualState.cycle(if (dx < 0) 1 else -1) } }) { _, d -> dx += d }
        }) {
        VisualizerCanvas(VisualState.mode, m1, m2, Modifier.fillMaxSize())
        AnimatedVisibility(controls, Modifier.fillMaxSize(), enter = fadeIn(tween(220)), exit = fadeOut(tween(380))) {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxWidth().height(160.dp).align(Alignment.TopCenter).background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent))))
                Box(Modifier.fillMaxWidth().height(260.dp).align(Alignment.BottomCenter).background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000)))))
                Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding().padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconBtn(Ico.Down, "Sair da tela cheia", tint = Bone) { VisualState.open = false }
                        Spacer(Modifier.weight(1f))
                        Text("TOQUE DUPLO OU DESLIZE PARA TROCAR", style = Type.tech.copy(color = Bone.copy(alpha = 0.6f)))
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(top = 6.dp)) {
                        items(VIZ_MODES) { (k, l) -> MChip(l, VisualState.mode == k, Rize.Kakugan) { haptic(Haptic.Light); VisualState.choose(k); poke++ } }
                    }
                }
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(horizontal = 22.dp, vertical = 18.dp)) {
                    Text(t.title, style = Type.display.copy(fontSize = 24.sp, color = Bone), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(t.artist.name, style = Type.body.copy(color = Bone.copy(alpha = 0.75f)), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(14.dp))
                    MiniSeek { poke++ }
                    Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                        IconBtn(Ico.Prev, "Anterior", tint = Bone, size = 56.dp, iconSize = 30.dp) { haptic(Haptic.Light); app.hub.prev(); poke++ }
                        KakuganIris(ui.playing, 76.dp) { app.hub.toggle(); poke++ }
                        IconBtn(Ico.Next, "Próxima", tint = Bone, size = 56.dp, iconSize = 30.dp) { haptic(Haptic.Light); app.hub.next(); poke++ }
                    }
                }
            }
        }
    }
}

@Composable
private fun MiniSeek(onTouch: () -> Unit) {
    val app = App.instance
    var p by remember { mutableFloatStateOf(0f) }
    var pos by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(1L) }
    LaunchedEffect(Unit) { while (true) { pos = app.hub.positionMs(); dur = app.hub.durationMs().coerceAtLeast(1); p = (pos.toFloat() / dur).coerceIn(0f, 1f); delay(200) } }
    Column {
        Box(Modifier.fillMaxWidth().height(28.dp).pointerInput(Unit) {
            detectTapGestures { o -> onTouch(); app.hub.seekTo(((o.x / size.width).coerceIn(0f, 1f) * app.hub.durationMs()).toLong()) }
        }, contentAlignment = Alignment.CenterStart) {
            Box(Modifier.fillMaxWidth().height(3.dp).clip(androidx.compose.ui.graphics.RectangleShape).background(Bone.copy(alpha = 0.25f)))
            Box(Modifier.fillMaxWidth(p).height(3.dp).clip(androidx.compose.ui.graphics.RectangleShape).background(Rize.AccentGradient))
        }
        Row { Text(fmt(pos), style = Type.tech.copy(color = Bone.copy(alpha = 0.7f))); Spacer(Modifier.weight(1f)); Text(fmt(dur), style = Type.tech.copy(color = Bone.copy(alpha = 0.7f))) }
    }
}


// ===================================================================================== canvas
private class Motion {
    var spin = 0f
    var lastNs = 0L
    var lastBeats = -1L
    var flash = 0f
    /** spark pool: x, y, vx, vy, life (0 = dead) */
    val sparks = Array(40) { FloatArray(5) }
    var nextSpark = 0
}

/** One canvas, redrawn every display frame; all motion is driven by [Spectrum]. */
@Composable
fun VisualizerCanvas(mode: String, c1: Color, c2: Color, modifier: Modifier = Modifier) {
    val app = App.instance
    val ctx = LocalContext.current
    val ui by app.hub.ui.collectAsState()
    val t = ui.track
    var frameNs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) withFrameNanos { Spectrum.tick(it, app.hub.exo.isPlaying); frameNs = it } }
    // cover art as a bitmap (Kagune core / vinyl label)
    var cover by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(t?.album?.coverHash, t?.localArt) {
        val data: Any? = t?.localArt ?: t?.album?.coverHash?.let { app.api.coverUrl(it, 512) }
        cover = data?.let { d ->
            val r = ctx.imageLoader.execute(ImageRequest.Builder(ctx).data(d).allowHardware(false).build())
            (r as? SuccessResult)?.image?.toBitmap()?.asImageBitmap()
        }
    }
    val m = remember { Motion() }

    androidx.compose.foundation.layout.Spacer(modifier.drawWithCache {
        // ---------- built once per size: star field
        val rnd = Random(1987)
        val stars = List(260) { floatArrayOf(rnd.nextFloat() * 2 - 1, rnd.nextFloat() * 2 - 1, rnd.nextFloat()) }
        onDrawBehind {
            val now = frameNs; val sec = now / 1e9f
            when (mode) {
                "spectrum" -> spectrum(c1, c2)
                "radial" -> vinyl(c1, c2, sec, cover, m)
                "galaxy" -> warp(c1, c2, stars)
                else -> kagune(now, m, cover, c2)
            }
        }
    })
}

// ===================================================================================== Kagune
/** Spectrum slices feeding the four tendrils: lows, low-mids, high-mids, highs (with gain so the quieter top end still moves). */
private val KAGUNE_BANDS = arrayOf(0 until 6, 6 until 16, 16 until 30, 30 until Spectrum.BANDS)
private val KAGUNE_GAIN = floatArrayOf(1f, 1.15f, 1.4f, 1.8f)
/** Base angles (degrees, screen coords): the tendrils fan out from behind the cover, two up, two down. */
private val KAGUNE_ANGLES = floatArrayOf(-140f, -40f, 40f, 140f)

private fun bandAvg(r: IntRange): Float { var s = 0f; for (i in r) s += Spectrum.bands[i]; return s / (r.last - r.first + 1) }

private fun cubic(p0: Offset, p1: Offset, p2: Offset, p3: Offset, t: Float): Offset {
    val u = 1 - t
    return p0 * (u * u * u) + p1 * (3 * u * u * t) + p2 * (3 * u * t * t) + p3 * (t * t * t)
}

/**
 * Kagune: the album cover as a pulsing core with four bezier tendrils sweeping out from behind it.
 * Each tendril follows one slice of the spectrum (length, sweep and curl), strokes run cyan → magenta and
 * flash kakugan-crimson on kicks; sparks fly off the tips on the hardest hits.
 */
private fun DrawScope.kagune(nowNs: Long, m: Motion, cover: ImageBitmap?, mood: Color) {
    val S = Spectrum
    val sec = nowNs / 1e9f
    val dt = if (m.lastNs == 0L) 0.016f else ((nowNs - m.lastNs) / 1e9f).coerceIn(0f, 0.1f)
    m.lastNs = nowNs
    val W = size.width; val H = size.height; val md = min(W, H)
    val c = Offset(W / 2, H * (if (W > H) 0.5f else 0.46f))
    val kick = S.beats != m.lastBeats
    if (kick) { m.lastBeats = S.beats; if (S.bass > 0.35f) m.flash = 1f }
    m.flash = max(0f, m.flash - dt * 3.2f)
    val crimson = (m.flash * (0.4f + 0.6f * S.bass)).coerceIn(0f, 1f)
    val cyan = Color(0xFF5C0915); val magenta = Bone; val red = Color(0xFFE0142F)   // crimson roots, bone tips; kicks flush everything crimson

    // 1. backdrop: the void, a faint mood tint around the core, a crimson bloom on kicks
    drawRect(Rize.Void)
    drawRect(Brush.radialGradient(listOf(lerp(mood, Color.Black, 0.55f).copy(alpha = 0.55f), Color.Transparent), c, md * 0.9f))
    if (crimson > 0.01f) drawRect(Brush.radialGradient(listOf(red.copy(alpha = 0.28f * crimson), Color.Transparent), c, md * 0.75f))

    val r0 = md * 0.19f * (1f + 0.09f * S.bass + 0.04f * S.beat)

    // 2. tendrils (behind the core)
    val tips = arrayOfNulls<Offset>(4)
    val tipDirs = arrayOfNulls<Offset>(4)
    for (i in 0 until 4) {
        val e = (bandAvg(KAGUNE_BANDS[i]) * KAGUNE_GAIN[i]).coerceIn(0f, 1f)
        val side = if (i == 0 || i == 3) -1f else 1f                       // left tendrils curl one way, right ones the other
        val sweep = sin(sec * (0.7f + 0.15f * i) + i * 1.9f) * (10f + 22f * e) + S.beat * 6f * side
        val a = Math.toRadians((KAGUNE_ANGLES[i] + sweep + sin(sec * 0.25f) * 6f).toDouble()).toFloat()
        val dir = Offset(cos(a), sin(a)); val perp = Offset(-dir.y, dir.x) * side
        val len = md * (0.20f + 0.30f * e + 0.04f * S.level)
        val curl = (0.35f + 0.6f * e) * (0.75f + 0.25f * sin(sec * 1.3f + i * 2.4f))
        val p0 = c + dir * (r0 * 0.55f)
        val p3 = c + dir * (r0 + len) + perp * (len * 0.35f * curl)
        val p1 = c + dir * (r0 + len * 0.30f) - perp * (len * 0.18f * curl)
        val p2 = p3 - dir * (len * 0.25f) + perp * (len * 0.30f * curl)  // hook back near the tip
        // tapered ribbon: sample the centreline, offset by the normal with a width that thins toward the tip
        val n = 32
        val pts = Array(n + 1) { cubic(p0, p1, p2, p3, it / n.toFloat()) }
        val w0 = md * (0.034f + 0.016f * e)
        val left = Path(); val right = ArrayList<Offset>(n + 1)
        for (k in 0..n) {
            val tt = k / n.toFloat()
            val prev = pts[max(0, k - 1)]; val next = pts[min(n, k + 1)]
            val d = next - prev; val dl = d.getDistance().coerceAtLeast(0.001f)
            val nrm = Offset(-d.y / dl, d.x / dl)
            // segmented look: a slight swell every few samples, like vertebrae
            val w = w0 * (1f - tt).let { it * it * 0.85f + 0.15f * (1f - tt) } * (1f + 0.18f * max(0f, sin(tt * 22f - sec * 6f)))
            val l = pts[k] + nrm * w; val r = pts[k] - nrm * w
            if (k == 0) left.moveTo(l.x, l.y) else left.lineTo(l.x, l.y)
            right.add(r)
        }
        for (k in n downTo 0) left.lineTo(right[k].x, right[k].y)
        left.close()
        val base = lerp(cyan, red, crimson); val tip = lerp(magenta, red, crimson * 0.8f)
        val brush = Brush.linearGradient(listOf(base, tip), p0, p3)
        drawPath(left, brush, alpha = 0.10f + 0.10f * e, style = Stroke(w0 * 0.7f, join = StrokeJoin.Round))  // soft outer glow
        drawPath(left, brush, alpha = 0.92f)
        // bright spine
        val spine = Path().apply { moveTo(p0.x, p0.y); cubicTo(p1.x, p1.y, p2.x, p2.y, p3.x, p3.y) }
        drawPath(spine, Bone.copy(alpha = 0.35f + 0.35f * e), style = Stroke(max(1.5f, w0 * 0.12f), cap = StrokeCap.Round))
        tips[i] = p3; tipDirs[i] = (p3 - p2).let { v -> v / v.getDistance().coerceAtLeast(0.001f) }
    }

    // 3. sparks: born at the tips on the kicks, drift outward and fade
    if (kick && S.bass > 0.3f) for (i in 0 until 4) repeat(2) { j ->
        val s = m.sparks[m.nextSpark]; m.nextSpark = (m.nextSpark + 1) % m.sparks.size
        val tp = tips[i]!!; val td = tipDirs[i]!!
        val spread = (j - 0.5f) * 0.9f + sin(sec * 13f + i) * 0.3f
        val v = md * (0.35f + 0.5f * S.bass)
        s[0] = tp.x; s[1] = tp.y
        s[2] = (td.x * cos(spread) - td.y * sin(spread)) * v; s[3] = (td.x * sin(spread) + td.y * cos(spread)) * v
        s[4] = 1f
    }
    for (s in m.sparks) {
        if (s[4] <= 0f) continue
        s[0] += s[2] * dt; s[1] += s[3] * dt; s[2] *= 0.93f; s[3] *= 0.93f; s[4] -= dt * 1.6f
        val life = s[4].coerceIn(0f, 1f)
        drawCircle(lerp(magenta, red, crimson), md * 0.006f * (0.5f + life), Offset(s[0], s[1]), alpha = life)
    }

    // 4. the core: the cover, clipped round, breathing with the bass
    drawCircle(Color.Black.copy(alpha = 0.55f), r0 * 1.08f, c)
    clipPath(Path().apply { addOval(androidx.compose.ui.geometry.Rect(c, r0)) }) {
        if (cover != null) drawImage(cover, IntOffset.Zero, IntSize(cover.width, cover.height), IntOffset((c.x - r0).toInt(), (c.y - r0).toInt()), IntSize((r0 * 2).toInt(), (r0 * 2).toInt()), filterQuality = FilterQuality.Medium)
        else {
            drawCircle(Brush.linearGradient(listOf(Rize.Elevated, Rize.Surface), c - Offset(r0, r0), c + Offset(r0, r0)), r0, c)
            drawRoundRect(red, Offset(c.x - r0 * 0.05f, c.y - r0 * 0.3f), Size(r0 * 0.1f, r0 * 0.6f), androidx.compose.ui.geometry.CornerRadius(r0 * 0.05f))
        }
    }
    // ring: cyan ↔ magenta sweep, turning crimson on the kick; plus a shockwave ring expanding from each kick
    rotate(sec * 40f, c) {
        drawCircle(Brush.sweepGradient(listOf(lerp(cyan, red, crimson), lerp(magenta, red, crimson), lerp(cyan, red, crimson)), c), r0 + 3.dp.toPx(), c, style = Stroke(2.5.dp.toPx()))
    }
    val since = S.sinceBeat
    if (since < 0.6f) drawCircle(red, r0 * (1.05f + since * 1.4f), c, alpha = (1f - since / 0.6f) * 0.5f * (0.3f + S.bass), style = Stroke(2.dp.toPx()))
}

// ===================================================================================== other styles
private fun DrawScope.spectrum(c1: Color, c2: Color) {
    val S = Spectrum
    drawRect(Brush.verticalGradient(listOf(Color(0xFF07060C), lerp(c2, Color.Black, 0.55f))))
    val n = Spectrum.BANDS; val gap = size.width * 0.004f
    val w = size.width / (n * 2); val mid = size.height * 0.55f
    val brush = Brush.verticalGradient(listOf(Rize.AccentHi, Rize.Accent, c1), mid - size.height * 0.42f, mid)
    // mirrored around the centre: bass in the middle, highs to the edges
    for (side in 0..1) for (i in 0 until n) {
        val v = S.bands[i]; val h = 4f + v * size.height * 0.42f
        val x = if (side == 0) size.width / 2 + i * w else size.width / 2 - (i + 1) * w
        drawRoundRect(brush, Offset(x + gap, mid - h), Size(w - gap * 2, h), androidx.compose.ui.geometry.CornerRadius(w / 2))
        drawRoundRect(c1.copy(alpha = 0.22f), Offset(x + gap, mid + 6f), Size(w - gap * 2, h * 0.4f), androidx.compose.ui.geometry.CornerRadius(w / 2))
        val py = mid - 4f - S.peaks[i] * size.height * 0.42f - 10f
        drawRect(Bone.copy(alpha = 0.85f), Offset(x + gap, py), Size(w - gap * 2, 3f))
    }
    drawRect(Brush.radialGradient(listOf(c1.copy(alpha = 0.25f * S.beat), Color.Transparent), Offset(size.width / 2, mid), size.width * 0.6f))
}

private fun DrawScope.vinyl(c1: Color, c2: Color, sec: Float, cover: ImageBitmap?, m: Motion) {
    val S = Spectrum
    drawRect(Brush.radialGradient(listOf(lerp(c2, Color.Black, 0.3f), Color(0xFF050409)), center, size.maxDimension * 0.7f))
    val ctr = Offset(size.width / 2, size.height * 0.45f)
    val r0 = min(size.width, size.height) * 0.30f * (1f + S.bass * 0.06f)
    m.spin += 0.55f + S.level * 2.4f                         // 33⅓ feel, faster when loud
    // spectrum rays around the record (mirrored, smooth)
    val n = Spectrum.BANDS * 2
    for (i in 0 until n) {
        val v = S.bands[if (i < Spectrum.BANDS) i else n - 1 - i]
        val a = i / n.toFloat() * 2 * PI.toFloat() - PI.toFloat() / 2
        val len = 6f + v * min(size.width, size.height) * 0.26f
        val s = Offset(ctr.x + cos(a) * (r0 + 10f), ctr.y + sin(a) * (r0 + 10f))
        val e = Offset(ctr.x + cos(a) * (r0 + 10f + len), ctr.y + sin(a) * (r0 + 10f + len))
        drawLine(lerp(Rize.Accent, c1, i % 2 * 0.6f), s, e, strokeWidth = 6f, cap = StrokeCap.Round)
    }
    rotate(m.spin, ctr) {
        drawCircle(Color(0xFF0B0B0E), r0, ctr)
        for (g in 1..9) drawCircle(Bone.copy(alpha = 0.045f), r0 * (0.42f + g * 0.062f), ctr, style = Stroke(1.5f))
        drawArc(Bone.copy(alpha = 0.10f), -40f, 50f, false, ctr - Offset(r0 * 0.94f, r0 * 0.94f), Size(r0 * 1.88f, r0 * 1.88f), style = Stroke(r0 * 0.5f))
        val lr = r0 * 0.40f
        clipPath(Path().apply { addOval(androidx.compose.ui.geometry.Rect(ctr, lr)) }) {
            if (cover != null) drawImage(cover, IntOffset.Zero, IntSize(cover.width, cover.height), IntOffset((ctr.x - lr).toInt(), (ctr.y - lr).toInt()), IntSize((lr * 2).toInt(), (lr * 2).toInt()))
            else drawCircle(Rize.Accent, lr, ctr)
        }
        drawCircle(Color.Black, lr * 0.08f, ctr)
    }
    drawCircle(Rize.Accent.copy(alpha = 0.5f + 0.5f * S.beat), r0 + 4f, ctr, style = Stroke(3f))
}

private fun DrawScope.warp(c1: Color, c2: Color, stars: List<FloatArray>) {
    val S = Spectrum
    drawRect(Color(0xFF03020A))
    drawRect(Brush.radialGradient(listOf(c2.copy(alpha = 0.35f + 0.3f * S.bass), Color.Transparent), center, size.maxDimension * 0.6f))
    val speed = 0.004f + S.level * 0.03f + S.beat * 0.02f
    val fov = min(size.width, size.height) * 0.5f
    for (st in stars) {
        val zPrev = st[2]
        st[2] -= speed; if (st[2] <= 0.02f) st[2] += 1f
        val z = st[2]
        val p = Offset(center.x + st[0] / z * fov * 0.5f, center.y + st[1] / z * fov * 0.5f)
        val q = Offset(center.x + st[0] / min(1f, zPrev + speed * 3f) * fov * 0.5f, center.y + st[1] / min(1f, zPrev + speed * 3f) * fov * 0.5f)
        val near = 1f - z
        drawLine(if (abs(st[0]) < 0.3f) Rize.Accent else c1, q, p, strokeWidth = 1f + near * 4f, alpha = near.coerceIn(0.1f, 1f), cap = StrokeCap.Round)
    }
}
