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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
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
import android.graphics.Bitmap
import com.rizetune.app.App
import com.rizetune.app.data.label
import com.rizetune.app.playback.Rhythm
import com.rizetune.app.playback.Spectrum
import com.rizetune.app.tr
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

val VIZ_MODES = listOf("kagune", "verse", "spectrum", "radial", "galaxy")
fun vizName(id: String) = when (id) { "verse" -> tr("Verso", "Verse"); "spectrum" -> tr("Espectro", "Spectrum"); "radial" -> tr("Vinil", "Vinyl"); "galaxy" -> "Warp"; else -> "Kagune" }

/** Ids of styles that no longer exist (removed sprite visualizers) → the default style. */
private fun migrateVizMode(m: String?): String = m?.takeIf { id -> id in VIZ_MODES } ?: "kagune"

/** Full-screen visualizer state (opened from Now Playing → Visual). */
object VisualState {
    private val prefs get() = App.instance.getSharedPreferences("settings", 0)
    var open by mutableStateOf(false)
    var mode by mutableStateOf(migrateVizMode(prefs.getString("vizMode", null)).also { m ->
        if (prefs.getString("vizMode", null).let { it != null && it != m }) prefs.edit().putString("vizMode", m).apply()
    })
    fun choose(m: String) { mode = m; prefs.edit().putString("vizMode", m).apply() }
    /** The verse being sung, over the styles that have none of their own. */
    var words by mutableStateOf(prefs.getBoolean("vizLyric", true))
    fun showWords(on: Boolean) { words = on; prefs.edit().putBoolean("vizLyric", on).apply() }
    fun cycle(d: Int) { choose(VIZ_MODES[(VIZ_MODES.indexOf(mode) + d + VIZ_MODES.size) % VIZ_MODES.size]) }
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
        Rize.masked++; Rize.blackout = true   // the visualizer always draws on black
        onDispose { Rize.masked--; Rize.blackout = false; ctl?.show(WindowInsetsCompat.Type.systemBars()); view.keepScreenOn = false }
    }
    BackHandler { VisualState.open = false }
    val haptic = rememberHaptic()
    var controls by remember { mutableStateOf(false) }
    var poke by remember { mutableIntStateOf(0) }
    LaunchedEffect(controls, poke) { if (controls) { delay(3800); controls = false } }
    val (m1, m2) = rememberMood(t.album.coverHash)
    val lyrics = rememberLyrics(t)

    Box(Modifier.fillMaxSize().background(Color.Black)
        .pointerInput(Unit) { detectTapGestures(onTap = { controls = !controls; poke++ }, onDoubleTap = { haptic(Haptic.Light); VisualState.cycle(1) }) }
        .pointerInput(Unit) {
            var dx = 0f
            detectHorizontalDragGestures(onDragStart = { dx = 0f }, onDragEnd = { if (abs(dx) > 120) { haptic(Haptic.Tick); VisualState.cycle(if (dx < 0) 1 else -1) } }) { _, d -> dx += d }
        }) {
        if (VisualState.mode == "verse") { LaunchedEffect(t.id) { Spectrum.newSong() }; VerseCanvas(lyrics, t.title, t.artist.label, m1, Modifier.fillMaxSize()) }
        else {
            VisualizerCanvas(VisualState.mode, m1, m2, Modifier.fillMaxSize())
            if (VisualState.words && !controls) VerseLine(lyrics, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(horizontal = 28.dp, vertical = 56.dp))
        }
        AnimatedVisibility(controls, Modifier.fillMaxSize(), enter = fadeIn(tween(220)), exit = fadeOut(tween(380))) {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxWidth().height(160.dp).align(Alignment.TopCenter).background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent))))
                Box(Modifier.fillMaxWidth().height(260.dp).align(Alignment.BottomCenter).background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000)))))
                Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding().padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconBtn(Ico.Down, tr("Sair da tela cheia", "Leave full screen"), tint = Bone) { VisualState.open = false }
                        Spacer(Modifier.weight(1f))
                        Text(tr("Toque duplo ou deslize para trocar", "Double tap or swipe to change"), style = Type.tech.copy(color = Bone.copy(alpha = 0.6f)))
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(top = 6.dp)) {
                        items(VIZ_MODES) { k -> MChip(vizName(k), VisualState.mode == k, Rize.Kakugan) { haptic(Haptic.Light); VisualState.choose(k); poke++ } }
                    }
                    if (VisualState.mode != "verse" && lyrics?.synced == true) Box(Modifier.padding(top = 8.dp)) { MChip(tr("Letra na tela", "Lyrics on screen"), VisualState.words, Rize.Kakugan) { haptic(Haptic.Light); VisualState.showWords(!VisualState.words); poke++ } }
                }
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(horizontal = 22.dp, vertical = 18.dp)) {
                    Text(t.title, style = Type.display.copy(fontSize = Type.big(24), color = Bone), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(t.artist.label, style = Type.body.copy(color = Bone.copy(alpha = 0.75f)), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(14.dp))
                    MiniSeek { poke++ }
                    Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                        IconBtn(Ico.Prev, tr("Anterior", "Previous"), tint = Bone, size = 56.dp, iconSize = 30.dp) { haptic(Haptic.Light); app.hub.prev(); poke++ }
                        PlayButton(ui.playing, 76.dp) { app.hub.toggle(); poke++ }
                        IconBtn(Ico.Next, tr("Próxima", "Next"), tint = Bone, size = 56.dp, iconSize = 30.dp) { haptic(Haptic.Light); app.hub.next(); poke++ }
                    }
                }
            }
        }
    }
}

@Composable
internal fun MiniSeek(onTouch: () -> Unit) {
    val app = App.instance
    var p by remember { mutableFloatStateOf(0f) }
    var pos by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(1L) }
    LaunchedEffect(Unit) { while (true) { pos = app.hub.positionMs(); dur = app.hub.durationMs().coerceAtLeast(1); p = (pos.toFloat() / dur).coerceIn(0f, 1f); delay(200) } }
    Column {
        Box(Modifier.fillMaxWidth().height(28.dp).pointerInput(Unit) {
            detectTapGestures { o -> onTouch(); app.hub.seekTo(((o.x / size.width).coerceIn(0f, 1f) * app.hub.durationMs()).toLong()) }
        }, contentAlignment = Alignment.CenterStart) {
            Box(Modifier.fillMaxWidth().height(3.dp).clip(Corner).background(Bone.copy(alpha = 0.25f)))
            Box(Modifier.fillMaxWidth(p).height(3.dp).clip(Corner).background(Rize.AccentGradient))
        }
        Row { Text(fmt(pos), style = Type.tech.copy(color = Bone.copy(alpha = 0.7f))); Spacer(Modifier.weight(1f)); Text(fmt(dur), style = Type.tech.copy(color = Bone.copy(alpha = 0.7f))) }
    }
}


// ===================================================================================== canvas
private class Motion {
    var spin = 0f
    var lastNs = 0L
    var kicks = 0L
    var since = 9f
    var flash = 0f
    /** 0 at a kick, then how far its ripple went */
    var ripple = 9f
    var power = 0f
    /** the tempo as an angle that never jumps */
    var clock = 0.0
    /** spark pool: x, y, vx, vy, life (0 = dead) */
    val sparks = Array(40) { FloatArray(5) }
    var nextSpark = 0

    /** For the flat styles: what every one of them needs per frame. Returns the seconds since the last. */
    fun step(r: Rhythm, nowNs: Long): Float {
        val dt = if (lastNs == 0L) 0.016f else ((nowNs - lastNs) / 1e9f).coerceIn(0f, 0.05f); lastNs = nowNs
        if (r.kicks != kicks) { kicks = r.kicks; ripple = 0f; power = 0.4f + 0.6f * r.kick }
        ripple += dt * 2.4f
        val live = (r.level * 5).coerceIn(0f, 1f)
        var rate = if (r.locked) r.bpm / 60.0 else 0.35 + 1.3 * live
        if (r.locked) { val d = r.clock - clock; rate *= 1 + (d - kotlin.math.round(d)).coerceIn(-0.4, 0.4) * 0.9 }
        clock += dt * rate * live
        return dt
    }
    /** How much band [i] stands out now: each hit in its own register, and the ripple that runs from the lows to the highs. */
    fun band(r: Rhythm, i: Int): Float {
        val u = i / (Rhythm.BANDS - 1f); val d = (u - ripple) / 0.06f; val v = r.bands[i]
        val hits = 1 + 0.35f * r.kick * exp(-u * u * 22) + 0.30f * r.snare * exp(-(u - 0.5f) * (u - 0.5f) * 16) + 0.45f * r.hat * exp(-(1 - u) * (1 - u) * 16) + 0.25f * r.drop
        return (v * hits + 0.18f * power * exp(-d * d) * max(0f, 1 - ripple) * min(1f, v * 6)).coerceIn(0f, 1f)
    }
}

private fun square(b: Bitmap): Bitmap { val n = min(b.width, b.height); return if (b.width == b.height) b else Bitmap.createBitmap(b, (b.width - n) / 2, (b.height - n) / 2, n, n) }

/** All motion is driven by [Spectrum]. The Kagune has its own surface and thread; the others share a canvas redrawn every frame. */
@Composable
fun VisualizerCanvas(mode: String, c1: Color, c2: Color, modifier: Modifier = Modifier) {
    val app = App.instance
    val ctx = LocalContext.current
    val ui by app.hub.ui.collectAsState()
    val t = ui.track
    // cover art as a bitmap (Kagune core / vinyl label)
    var art by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(t?.id) { Spectrum.newSong() }
    LaunchedEffect(t?.album?.coverHash, t?.localArt) {
        val data: Any? = t?.localArt ?: t?.album?.coverHash?.let { app.api.coverUrl(it, 512) }
        art = data?.let { d ->
            val r = ctx.imageLoader.execute(ImageRequest.Builder(ctx).data(d).allowHardware(false).build())
            (r as? SuccessResult)?.image?.toBitmap()?.let(::square)
        }
    }
    val space = remember { hasGles3(ctx) } && kaguneInSpace
    if (mode == "kagune" && space) {
        val input = remember { KaguneInput() }
        input.cover = art; input.mood = floatArrayOf(c2.red, c2.green, c2.blue)
        LaunchedEffect(Unit) { while (true) { input.playing = app.hub.exo.isPlaying; input.progress = (app.hub.positionMs().toFloat() / app.hub.durationMs().coerceAtLeast(1)).coerceIn(0f, 1f); delay(100) } }
        key(Look.reduceMotion) { KaguneSurface(input, Look.reduceMotion, modifier) }
        return
    }
    val cover = remember(art) { art?.asImageBitmap() }
    var frameNs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) withFrameNanos { Spectrum.tick(System.nanoTime(), app.hub.exo.isPlaying); frameNs = it } }
    val m = remember { Motion() }

    androidx.compose.foundation.layout.Spacer(modifier.drawWithCache {
        // ---------- built once per size: star field
        val rnd = Random(1987)
        val stars = List(320) { floatArrayOf(rnd.nextFloat() * 2 - 1, rnd.nextFloat() * 2 - 1, rnd.nextFloat(), rnd.nextFloat()) }
        onDrawBehind {
            val now = frameNs; val r = Spectrum.rhythm
            when (mode) {
                "spectrum" -> { m.step(r, now); spectrum(r, m, c1, c2) }
                "radial" -> { m.step(r, now); vinyl(r, m, c1, c2, cover) }
                "galaxy" -> warp(r, m.step(r, now), c1, c2, stars)
                else -> kagune(r, now, m, cover, c2)
            }
        }
    })
}

// ===================================================================================== Kagune, flat (phones without OpenGL ES 3)
/** Spectrum slices feeding the four tendrils: lows, low-mids, high-mids, highs (with gain so the quieter top end still moves). */
private val KAGUNE_BANDS = arrayOf(0 until 6, 6 until 16, 16 until 30, 30 until Rhythm.BANDS)
private val KAGUNE_GAIN = floatArrayOf(1f, 1.15f, 1.4f, 1.8f)
/** Base angles (degrees, screen coords): the tendrils fan out from behind the cover, two up, two down. */
private val KAGUNE_ANGLES = floatArrayOf(-140f, -40f, 40f, 140f)

private fun Rhythm.avg(r: IntRange): Float { var s = 0f; for (i in r) s += bands[i]; return s / (r.last - r.first + 1) }

private fun cubic(p0: Offset, p1: Offset, p2: Offset, p3: Offset, t: Float): Offset {
    val u = 1 - t
    return p0 * (u * u * u) + p1 * (3 * u * u * t) + p2 * (3 * u * t * t) + p3 * (t * t * t)
}

/**
 * Kagune: the album cover as a pulsing core with four bezier tendrils sweeping out from behind it.
 * Each tendril follows one slice of the spectrum (length, sweep and curl), strokes run cyan → magenta and
 * flash kakugan-crimson on kicks; sparks fly off the tips on the hardest hits.
 */
private fun DrawScope.kagune(S: Rhythm, nowNs: Long, m: Motion, cover: ImageBitmap?, mood: Color) {
    val sec = nowNs / 1e9f
    val dt = if (m.lastNs == 0L) 0.016f else ((nowNs - m.lastNs) / 1e9f).coerceIn(0f, 0.1f)
    m.lastNs = nowNs
    val W = size.width; val H = size.height; val md = min(W, H)
    val c = Offset(W / 2, H * (if (W > H) 0.5f else 0.46f))
    val kick = S.kicks != m.kicks
    if (kick) { m.kicks = S.kicks; m.flash = max(m.flash, S.kick); m.since = 0f }
    m.since += dt
    m.flash = max(0f, m.flash - dt * 3.2f)
    val crimson = (m.flash * (0.4f + 0.6f * S.bass)).coerceIn(0f, 1f)
    val cyan = Color(0xFF5C0915); val magenta = Bone; val red = Color(0xFFE0142F)   // crimson roots, bone tips; kicks flush everything crimson

    // 1. backdrop: the void, a faint mood tint around the core, a crimson bloom on kicks
    drawRect(Rize.Void)
    drawRect(Brush.radialGradient(listOf(lerp(mood, Color.Black, 0.55f).copy(alpha = 0.55f), Color.Transparent), c, md * 0.9f))
    if (crimson > 0.01f) drawRect(Brush.radialGradient(listOf(red.copy(alpha = 0.28f * crimson), Color.Transparent), c, md * 0.75f))

    val r0 = md * 0.19f * (1f + 0.09f * S.bass + 0.05f * S.kick)

    // 2. tendrils (behind the core)
    val tips = arrayOfNulls<Offset>(4)
    val tipDirs = arrayOfNulls<Offset>(4)
    for (i in 0 until 4) {
        val e = (S.avg(KAGUNE_BANDS[i]) * KAGUNE_GAIN[i]).coerceIn(0f, 1f)
        val side = if (i == 0 || i == 3) -1f else 1f                       // left tendrils curl one way, right ones the other
        val sweep = sin(sec * (0.7f + 0.15f * i) + i * 1.9f) * (10f + 22f * e) + S.kick * 6f * side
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
    if (kick && S.kick > 0.4f) for (i in 0 until 4) repeat(2) { j ->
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
    val since = m.since
    if (since < 0.6f) drawCircle(red, r0 * (1.05f + since * 1.4f), c, alpha = (1f - since / 0.6f) * 0.5f * (0.3f + S.bass), style = Stroke(2.dp.toPx()))
}

// ===================================================================================== other styles
/** The bar in four strokes: the one being played in the accent, fading until the next beat. */
private fun DrawScope.barStrokes(r: Rhythm, x: Float, y: Float, w: Float) {
    if (!r.locked) return
    val q = w / 4; val g = 4.dp.toPx()
    for (i in 0..3) drawRect(if (i == r.bar) Rize.AccentHi.copy(alpha = 1 - 0.75f * r.phase) else Bone.copy(alpha = 0.14f), Offset(x + i * q + g / 2, y), Size(q - g, 2.dp.toPx()))
}

private fun DrawScope.spectrum(r: Rhythm, m: Motion, c1: Color, c2: Color) {
    drawRect(Brush.verticalGradient(listOf(Color(0xFF07060C), lerp(c2, Color.Black, 0.55f))))
    val n = Rhythm.BANDS; val w = size.width / (n * 2); val gap = w * 0.18f; val mid = size.height * 0.56f; val top = size.height * 0.42f
    drawRect(Brush.radialGradient(listOf(lerp(Rize.Accent, c1, 0.4f).copy(alpha = 0.10f + 0.45f * r.kick), Color.Transparent), Offset(size.width / 2, mid), size.width * (0.55f + 0.25f * r.kick)))
    val brush = Brush.verticalGradient(listOf(Rize.AccentHi, Rize.Accent, c1), mid - top, mid)
    val below = Brush.verticalGradient(listOf(c1.copy(alpha = 0.30f), Color.Transparent), mid, mid + top * 0.45f)
    val round = androidx.compose.ui.geometry.CornerRadius(w / 2)
    // mirrored around the centre: bass in the middle, highs to the edges
    for (i in 0 until n) {
        val v = m.band(r, i); val h = 4f + v * top; val d = (i / (n - 1f) - m.ripple) / 0.06f; val lit = m.power * exp(-d * d) * max(0f, 1 - m.ripple)
        val py = mid - max(h, r.peaks[i] * top) - 9f
        for (x in floatArrayOf(size.width / 2 + i * w, size.width / 2 - (i + 1) * w)) {
            drawRoundRect(brush, Offset(x + gap, mid - h), Size(w - gap * 2, h), round)
            if (lit > 0.05f) drawRoundRect(Bone.copy(alpha = 0.7f * lit), Offset(x + gap, mid - h), Size(w - gap * 2, h), round)
            drawRoundRect(below, Offset(x + gap, mid + 6f), Size(w - gap * 2, h * 0.42f), round)
            drawRect(Bone.copy(alpha = 0.85f), Offset(x + gap, py), Size(w - gap * 2, 3f))
        }
    }
    barStrokes(r, size.width * 0.2f, mid + top * 0.62f, size.width * 0.6f)
}

private fun DrawScope.vinyl(r: Rhythm, m: Motion, c1: Color, c2: Color, cover: ImageBitmap?) {
    drawRect(Brush.radialGradient(listOf(lerp(c2, Color.Black, 0.3f), Color(0xFF050409)), center, size.maxDimension * 0.7f))
    val ctr = Offset(size.width / 2, size.height * (if (size.width > size.height) 0.5f else 0.45f)); val md = min(size.width, size.height)
    val r0 = md * 0.31f * (1 + 0.035f * r.kick + 0.03f * r.drop)
    drawCircle(Brush.radialGradient(listOf(Rize.Accent.copy(alpha = 0.18f + 0.5f * r.kick), Color.Transparent), ctr, r0 * 1.75f), r0 * 1.75f, ctr)
    // the spectrum around the record, mirrored: bass at the bottom, a ripple climbs both sides on every kick
    val n = Rhythm.BANDS
    for (i in 0 until n) {
        val len = 5f + m.band(r, i) * md * 0.17f; val d = (i / (n - 1f) - m.ripple) / 0.07f; val lit = (m.power * exp(-d * d) * max(0f, 1 - m.ripple)).coerceIn(0f, 1f)
        val col = lerp(lerp(Rize.AccentHi, c1, i / n.toFloat()), Bone, lit * 0.8f)
        for (side in intArrayOf(-1, 1)) {
            val a = PI.toFloat() / 2 + side * (i + 0.5f) / n * PI.toFloat(); val dir = Offset(cos(a), sin(a))
            drawLine(col, ctr + dir * (r0 + 12f), ctr + dir * (r0 + 12f + len), strokeWidth = md * 0.0085f, cap = StrokeCap.Round)
        }
    }
    // the record: one turn per bar
    val turn = (m.clock * 90 % 360).toFloat()
    drawCircle(Color(0xFF08080A), r0, ctr)
    for (g in 0 until 26) drawCircle(Bone.copy(alpha = if (g % 7 == 6) 0.10f else 0.035f + 0.05f * r.bands[g]), r0 * (0.44f + g * 0.0205f), ctr, style = Stroke(1.2f))
    // light on the grooves stays where the lamp is; it shivers with the hats
    val shine = Bone.copy(alpha = 0.13f + 0.10f * r.hat); val off = Color.Transparent
    rotate(-28f + 3f * r.snare, ctr) { drawCircle(Brush.sweepGradient(0f to off, 0.07f to shine, 0.14f to off, 0.5f to off, 0.57f to shine, 0.64f to off, 1f to off, center = ctr), r0 * 0.97f, ctr) }
    rotate(turn, ctr) {
        val lr = r0 * 0.41f
        clipPath(Path().apply { addOval(androidx.compose.ui.geometry.Rect(ctr, lr)) }) {
            if (cover != null) drawImage(cover, IntOffset.Zero, IntSize(cover.width, cover.height), IntOffset((ctr.x - lr).toInt(), (ctr.y - lr).toInt()), IntSize((lr * 2).toInt(), (lr * 2).toInt()), filterQuality = FilterQuality.Medium)
            else drawCircle(Rize.Accent, lr, ctr)
        }
        drawCircle(Color.Black.copy(alpha = 0.6f), lr, ctr, style = Stroke(3f))
        drawCircle(Color.Black, lr * 0.07f, ctr)
        // strobe dots on the rim: sixteen to the bar, one lap a bar
        for (i in 0 until 64) { val a = i / 64f * 2 * PI.toFloat(); drawCircle(if (i % 16 == 0) Rize.AccentHi else Bone.copy(alpha = 0.30f), if (i % 16 == 0) 3.2f else 1.8f, ctr + Offset(cos(a), sin(a)) * (r0 * 0.975f)) }
    }
    drawCircle(Rize.Accent.copy(alpha = 0.45f + 0.55f * r.kick), r0 + 4f, ctr, style = Stroke(2.5f + 3f * r.kick))
    barStrokes(r, ctr.x - r0, ctr.y + r0 + md * 0.24f, r0 * 2)
}

private fun DrawScope.warp(r: Rhythm, dt: Float, c1: Color, c2: Color, stars: List<FloatArray>) {
    drawRect(Color(0xFF03020A))
    drawRect(Brush.radialGradient(listOf(lerp(c2, Rize.Accent, 0.35f + 0.4f * r.kick).copy(alpha = 0.22f + 0.4f * r.kick + 0.3f * r.drop), Color.Transparent), center, size.maxDimension * (0.42f + 0.22f * r.kick)))
    // cruising with the loudness, a leap on every kick, light speed on a drop
    val speed = dt * (0.10f + 0.9f * r.level + 2.4f * r.kick * r.kick + 2.6f * r.drop); val trail = speed * (3f + 5f * r.kick + 6f * r.drop) + 0.004f
    val fov = min(size.width, size.height) * 0.25f; val twist = 0.10f * r.snare
    for (st in stars) {
        st[2] -= speed; if (st[2] <= 0.02f) st[2] += 0.98f
        val z = st[2]; val far = min(1f, z + trail); val near = 1 - z
        val a = twist * near; val ca = cos(a); val sa = sin(a); val x = st[0] * ca - st[1] * sa; val y = st[0] * sa + st[1] * ca
        val p = center + Offset(x, y) * (fov / z); val q = center + Offset(st[0], st[1]) * (fov / far)
        val col = when { st[3] < 0.22f -> Rize.AccentHi; st[3] < 0.62f -> c1; else -> Bone }
        val glint = if (st[3] > 0.62f) 0.5f * r.hat else 0f
        drawLine(col, q, p, strokeWidth = 0.8f + near * near * 5f, alpha = (near * near * 0.9f + 0.08f + glint).coerceIn(0f, 1f), cap = StrokeCap.Round)
    }
}
