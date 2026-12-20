package com.rizetune.app.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.drawText
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

// "20区 · Ink & Kakugan" building blocks (docs/DESIGN.md §4). Every screen is drawn from these.

/** Cut-like motion curve: cubic-bezier(.2,.8,.2,1). */
val CutEasing = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)

/** Manga panel: square, 1.5 dp ink border at 22 %. While pressed (or [selected]) it steps up-left 3 dp and casts a
 *  hard crimson offset shadow (print misregistration — never a blur). Doesn't consume touches. */
fun Modifier.inkPanel(selected: Boolean = false, fill: Color? = null, borderColor: Color? = null): Modifier = composed {
    var pressed by remember { mutableStateOf(false) }
    val k by animateFloatAsState(if (pressed || selected) 1f else 0f, tween(140, easing = CutEasing), label = "panel")
    this
        .pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                pressed = true
                waitForUpOrCancellation(PointerEventPass.Initial)
                pressed = false
            }
        }
        .graphicsLayer { translationX = -3.dp.toPx() * k; translationY = -3.dp.toPx() * k }
        .drawBehind { if (k > 0f) { val o = 4.dp.toPx() * k; drawRect(Rize.Kakugan, Offset(o, o), size) } }
        .background(fill ?: Rize.Surface)
        .border(1.5.dp, borderColor ?: if (k > 0.5f) Rize.Text.copy(alpha = 0.6f) else Rize.Border)
}

/** Halftone screentone (5 dp grid). [fade] > 0 fades it out towards the bottom. Never behind body text. */
fun Modifier.screentone(color: Color? = null, alpha: Float = 0.08f, step: Dp = 5.dp, fade: Float = 0f): Modifier = drawWithCache {
    val s = step.toPx(); val r = s * 0.17f
    val rows = (size.height / s).toInt() + 1; val cols = (size.width / s).toInt() + 1
    val pts = List(rows) { y -> List(cols) { x -> Offset(x * s + s / 2 + if (y % 2 == 1) s / 2 else 0f, y * s + s / 2) } }
    onDrawBehind {
        val c = color ?: Rize.Text
        pts.forEachIndexed { i, row ->
            val a = if (fade > 0f) alpha * (1f - fade * i / rows.toFloat()).coerceIn(0f, 1f) else alpha
            if (a > 0.004f) drawPoints(row, PointMode.Points, c.copy(alpha = a), strokeWidth = r * 2, cap = StrokeCap.Round)
        }
    }
}

/** One crimson brush stroke (tapered, slightly slanted) — underlines active nav items and section titles. */
@Composable
fun InkStroke(modifier: Modifier = Modifier, width: Dp = 44.dp, height: Dp = 5.dp, color: Color = Rize.Kakugan) =
    Canvas(modifier.width(width).height(height)) {
        val w = size.width; val h = size.height
        val p = Path().apply {
            moveTo(0f, h * 0.62f)
            cubicTo(w * 0.18f, h * 0.05f, w * 0.55f, h * 0.18f, w, 0f)
            lineTo(w * 0.97f, h * 0.48f)
            cubicTo(w * 0.62f, h * 0.72f, w * 0.30f, h * 1.05f, w * 0.04f, h)
            close()
        }
        drawPath(p, color)
        drawCircle(color, h * 0.16f, Offset(w * 1.04f, h * 0.2f))   // a fleck where the brush lifted
    }

/** Decorative kanji set vertically (Mincho/serif), as in a tankōbon margin. */
@Composable
fun VerticalKanji(text: String, modifier: Modifier = Modifier, size: TextUnit = 96.sp, color: Color = Rize.Text, alpha: Float = 0.04f) =
    Text(text.toList().joinToString("\n"), modifier, style = TextStyle(fontFamily = Mincho, fontSize = size, lineHeight = 1.02.em, color = color.copy(alpha = alpha),
        fontWeight = FontWeight.Bold, textAlign = TextAlign.Center))

/** A view opens like a manga chapter: hollow numeral, title in Rajdhani Bold uppercase, a one-line subtitle, the view's
 *  kanji vertical at the right edge, screentone behind (docs/DESIGN.md §4.1). */
@Composable
fun ChapterHeader(no: String, title: String, sub: String? = null, kanji: String? = null, modifier: Modifier = Modifier,
                  titleSize: TextUnit = 48.sp, top: (@Composable () -> Unit)? = null) {
    val px = with(LocalDensity.current) { 1.5.dp.toPx() }
    Box(modifier.fillMaxWidth().screentone(alpha = 0.07f, fade = 1f)) {
        kanji?.let { VerticalKanji(it, Modifier.align(Alignment.TopEnd).padding(top = 4.dp), size = 92.sp, alpha = 0.05f) }
        Column(Modifier.padding(top = 10.dp, bottom = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("#$no", style = TextStyle(fontFamily = Rajdhani, fontWeight = FontWeight.Bold, fontSize = 46.sp, lineHeight = 1.em, color = Rize.Text,
                    drawStyle = Stroke(px)))
                Spacer(Modifier.weight(1f))
                top?.invoke()
            }
            Text(title.uppercase(), style = Type.display.copy(fontSize = titleSize, lineHeight = 0.9.em), maxLines = 3, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            InkStroke(Modifier.padding(top = 6.dp, bottom = 8.dp), width = 56.dp)
            sub?.let { Text(it.uppercase(), style = Type.tech.copy(color = Rize.TextSecondary)) }
        }
    }
}

/** "1000 − 7": loading counts down 1000 · 993 · 986 … one step every 90 ms. [compact] shows just the current number. */
@Composable
fun Countdown(modifier: Modifier = Modifier, compact: Boolean = false, color: Color = Rize.Kakugan) {
    var n by remember { mutableIntStateOf(1000) }
    LaunchedEffect(Unit) { while (true) { delay(90); n = if (n - 7 < 0) 1000 else n - 7 } }
    val style = Type.tech.copy(fontSize = if (compact) 11.sp else 14.sp)
    if (compact) Text("$n", modifier, style = style.copy(color = color))
    else Text(buildAnnotatedString {
        withStyle(SpanStyle(color = Rize.TextMuted)) { append(listOf(n + 14, n + 7).filter { it <= 1000 }.joinToString("") { "$it · " }) }
        withStyle(SpanStyle(color = color)) { append("$n") }
        withStyle(SpanStyle(color = Rize.TextMuted)) { append(" · …") }
    }, modifier, style = style)
}

/** Empty state: one large Mincho kanji, a one-line explanation, optionally one action. */
@Composable
fun KanjiEmpty(text: String, kanji: String = "空", action: String? = null, onAction: (() -> Unit)? = null) =
    Column(Modifier.fillMaxWidth().padding(vertical = 36.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(kanji, style = TextStyle(fontFamily = Mincho, fontSize = 96.sp, lineHeight = 1.em, color = Rize.TextMuted))
        Text(text, style = Type.sub.copy(color = Rize.TextSecondary, textAlign = TextAlign.Center))
        if (action != null && onAction != null) GhostButton(action, onClick = onAction)
    }

/** The play button is an eye: crimson iris, ink pupil ring. Paused = closed (iris .82, ▶); playing = open, ‖. */
@Composable
fun KakuganIris(playing: Boolean, size: Dp, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val haptic = rememberHaptic()
    val open by animateFloatAsState(if (playing) 1f else 0.82f, tween(160, easing = CutEasing), label = "iris")
    val tr = rememberInfiniteTransition(label = "iris")
    val pulse by tr.animateFloat(0f, 1f, infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Reverse), label = "pulse")
    val src = remember { MutableInteractionSource() }
    Box(modifier.size(size).clickable(src, null) { haptic(Haptic.Light); onClick() }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size)) {
            val r = this.size.minDimension / 2 * open
            val c = center
            drawCircle(Rize.Kakugan, r, c)
            // iris striations
            val deep = Color(0xFF5C0915)
            for (i in 0 until 28) {
                val a = (i / 28f) * 2 * PI.toFloat()
                val r0 = r * 0.5f; val r1 = r * (if (i % 2 == 0) 0.94f else 0.82f)
                drawLine(deep.copy(alpha = 0.55f), Offset(c.x + cos(a) * r0, c.y + sin(a) * r0), Offset(c.x + cos(a) * r1, c.y + sin(a) * r1), strokeWidth = 1.dp.toPx())
            }
            val pr = r * (0.44f + if (playing && !Look.reduceMotion) 0.03f * pulse else 0f)
            drawCircle(Color(0xFF0B0A0A), pr, c)                                       // pupil
            drawCircle(Color(0xFF0B0A0A), r, c, style = Stroke(r * 0.07f))             // limbal ring
            drawCircle(Bone.copy(alpha = 0.18f), pr * 0.9f, c, style = Stroke(1.dp.toPx()))
        }
        Icon(if (playing) Ico.Pause else Ico.Play, if (playing) "Pausar" else "Tocar", tint = Bone, modifier = Modifier.size(size * 0.3f))
    }
}

/** Kaneki's mask zipper as a seek bar: teeth every 6 dp, played teeth crimson, zipper-pull head. With [peaks] the
 *  waveform is drawn in tooth-like vertical bars. Tap/drag to seek. [abA] / [abB]: the A-B loop marks (ms), drawn as
 *  bone ticks with their letter, the stretch between them washed in crimson. */
@Composable
fun ZipperSeek(progress: () -> Float, durationMs: Long, onSeek: (Long) -> Unit, modifier: Modifier = Modifier, peaks: FloatArray? = null,
               height: Dp = 28.dp, showTimes: Boolean = true, palette: Palette = Rize, interactive: Boolean = true,
               abA: Long? = null, abB: Long? = null) {
    val haptic = rememberHaptic()
    val letters = androidx.compose.ui.text.rememberTextMeasurer()
    val letterStyle = Type.tech.copy(color = palette.Void, fontSize = 9.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Bold)
    var drag by remember { mutableStateOf<Float?>(null) }
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) { androidx.compose.runtime.withFrameMillis { tick = it } } }
    val p = drag ?: progress().also { tick }
    Column(modifier) {
        Canvas(Modifier.fillMaxWidth().height(height).then(if (!interactive) Modifier else Modifier
            .pointerInput(durationMs) { detectTapGestures { o -> haptic(Haptic.Tick); onSeek((o.x / size.width * durationMs).toLong()) } }
            .pointerInput(durationMs) {
                detectDragGestures(onDragStart = { o -> drag = (o.x / size.width).coerceIn(0f, 1f) },
                    onDragEnd = { drag?.let { onSeek((it * durationMs).toLong()) }; haptic(Haptic.Detent); drag = null },
                    onDragCancel = { drag = null }) { c, _ -> drag = (c.position.x / size.width).coerceIn(0f, 1f) }
            })) {
            val w = size.width; val h = size.height
            val pitch = 6.dp.toPx(); val tooth = 2.dp.toPx()
            val n = (w / pitch).toInt().coerceAtLeast(1)
            val x = w * p
            val cy = if (peaks == null) h * 0.32f else h / 2
            val xa = abA?.let { w * com.rizetune.app.playback.AbLoop.frac(it, durationMs) }
            val xb = abB?.let { w * com.rizetune.app.playback.AbLoop.frac(it, durationMs) }
            if (xa != null && xb != null && xb > xa) drawRect(palette.Kakugan.copy(alpha = 0.14f), Offset(xa, 0f), Size(xb - xa, h))
            for (i in 0 until n) {
                val tx = i * pitch + (pitch - tooth) / 2
                val played = tx + tooth / 2 <= x
                val col = if (played) palette.Kakugan else palette.Text.copy(alpha = 0.22f)
                if (peaks == null || peaks.isEmpty()) {
                    // interlocking teeth: alternate above/below the centre line
                    val th = 7.dp.toPx(); val y = if (i % 2 == 0) cy - th * 0.75f else cy - th * 0.25f
                    drawRect(col, Offset(tx, y), Size(tooth, th))
                } else {
                    val a = i * peaks.size / n; val b = ((i + 1) * peaks.size / n).coerceAtLeast(a + 1)
                    var m = 0f; for (j in a until b.coerceAtMost(peaks.size)) m = maxOf(m, peaks[j])
                    val bh = (m * (h - 4.dp.toPx())).coerceIn(3.dp.toPx(), h)
                    drawRect(col, Offset(tx, (h - bh) / 2), Size(tooth, bh))
                }
            }
            // A-B marks: a bone tick with a small tag (A to the right of its tick, B to the left: both face the stretch)
            for ((mx, l) in listOf(xa to "A", xb to "B")) {
                if (mx == null || durationMs <= 0) continue
                drawLine(palette.Text.copy(alpha = 0.85f), Offset(mx, 0f), Offset(mx, h), 1.5.dp.toPx())
                val lay = letters.measure(l, letterStyle)
                val tw = lay.size.width + 4.dp.toPx(); val tx = if (l == "A") mx else mx - tw
                drawRect(palette.Text, Offset(tx.coerceIn(0f, (w - tw).coerceAtLeast(0f)), 0f), Size(tw, lay.size.height.toFloat()))
                drawText(lay, topLeft = Offset(tx.coerceIn(0f, (w - tw).coerceAtLeast(0f)) + 2.dp.toPx(), 0f))
            }
            // zipper pull: slider block on the track + a hanging tab with a hole
            val sw = 10.dp.toPx(); val sh = 6.dp.toPx(); val tw = 8.dp.toPx(); val th = 16.dp.toPx()
            val sy = (cy - sh / 2).coerceAtLeast(0f)
            val big = if (drag != null) 1.15f else 1f
            drawRect(palette.Kakugan, Offset(x - sw / 2, sy), Size(sw, sh))
            val ty = sy + sh - 1.dp.toPx()
            val tH = minOf(th * big, h - ty)
            drawRect(palette.Kakugan, Offset(x - tw * big / 2, ty), Size(tw * big, tH))
            drawCircle(palette.Void, 1.5.dp.toPx() * big, Offset(x, ty + tH - 4.dp.toPx() * big))
        }
        if (showTimes) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(fmt((p * durationMs).toLong()), style = Type.tech.copy(color = if (drag != null) palette.Kakugan else palette.TextSecondary))
            val clock = com.rizetune.app.playback.AbLoop::clock
            when {
                abA != null && abB != null -> Text("A-B ${clock(abA, false)}–${clock(abB, false)}", style = Type.tech.copy(color = palette.Kakugan))
                abA != null -> Text("A ${clock(abA, false)}", style = Type.tech.copy(color = palette.TextMuted))
                abB != null -> Text("B ${clock(abB, false)}", style = Type.tech.copy(color = palette.TextMuted))
            }
            Text(fmt(durationMs), style = Type.tech.copy(color = palette.TextSecondary))
        }
    }
}

/** CCG threat rate from minutes listened (docs/DESIGN.md §4.9). */
fun ccgRate(minutes: Long) = when {
    minutes < 60 -> "C"; minutes < 300 -> "B"; minutes < 1000 -> "A"; minutes < 3000 -> "S"; minutes < 8000 -> "SS"; else -> "SSS"
}

/** Rotated crimson rubber stamp "RATE · S". */
@Composable
fun RateStamp(rate: String, modifier: Modifier = Modifier) =
    Column(modifier.rotate(-12f).border(3.dp, Rize.Kakugan).padding(horizontal = 12.dp, vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("RATE", style = Type.tech.copy(color = Rize.Kakugan, fontSize = 11.sp, letterSpacing = 0.3.em))
        Text(rate, style = TextStyle(fontFamily = Rajdhani, fontWeight = FontWeight.Bold, fontSize = 44.sp, lineHeight = 1.em, color = Rize.Kakugan))
    }

/** Ledger row: "Nº 001" index column (or the iris dot for the current row). */
@Composable
fun LedgerNo(n: Int, current: Boolean, modifier: Modifier = Modifier) = Box(modifier.width(42.dp), contentAlignment = Alignment.CenterStart) {
    if (current) Box(Modifier.padding(start = 10.dp).size(8.dp).background(Rize.Kakugan, androidx.compose.foundation.shape.CircleShape))
    else Text("Nº %03d".format(n), style = Type.tech.copy(color = Rize.TextMuted, fontSize = 11.sp, letterSpacing = 0.04.em), maxLines = 1)
}

/** The ink splatter behind the Now Playing cover (deterministic per [seed]). */
fun androidx.compose.ui.graphics.drawscope.DrawScope.inkSplatter(color: Color, seed: Int = 7) {
    val rnd = java.util.Random(seed.toLong())
    val c = center; val r = size.minDimension * 0.6f
    drawCircle(color, r * 0.9f, c)
    repeat(28) {
        val a = rnd.nextFloat() * 2 * PI.toFloat(); val d = r * (0.78f + rnd.nextFloat() * 0.5f); val s = r * (0.015f + rnd.nextFloat() * 0.08f)
        drawCircle(color, s, Offset(c.x + cos(a) * d, c.y + sin(a) * d))
    }
    repeat(7) {
        val a = rnd.nextFloat() * 2 * PI.toFloat(); val l = r * (1.05f + rnd.nextFloat() * 0.35f)
        drawLine(color, Offset(c.x + cos(a) * r * 0.8f, c.y + sin(a) * r * 0.8f), Offset(c.x + cos(a) * l, c.y + sin(a) * l), strokeWidth = r * (0.025f + rnd.nextFloat() * 0.04f), cap = StrokeCap.Round)
    }
}

/** Hairline `--rule` separator under a ledger line. */
fun Modifier.drawLedgerRule(): Modifier = drawBehind { drawLine(Rize.Rule, Offset(0f, size.height - 0.5f), Offset(size.width, size.height - 0.5f), 1.dp.toPx()) }

/** "1 faixa" / "2 faixas": count + the right noun (pt-BR). Use for every count shown in the UI. */
fun plural(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"
fun plural(n: Long, one: String, many: String) = "$n ${if (n == 1L) one else many}"

/** Ink slider: the zipper as a continuous control. Teeth every 6 dp; teeth between the origin (start, or the middle when
 *  [centered]) and the head turn crimson; the head is a crimson pull tab. Tap or drag horizontally. */
@Composable
fun InkSlider(value: Float, onValueChange: (Float) -> Unit, modifier: Modifier = Modifier, valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
              centered: Boolean = false, height: Dp = 26.dp, onValueChangeFinished: (() -> Unit)? = null) {
    val haptic = rememberHaptic()
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it != 0f } ?: 1f
    val frac = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    val change by androidx.compose.runtime.rememberUpdatedState(onValueChange)
    val finished by androidx.compose.runtime.rememberUpdatedState(onValueChangeFinished)
    fun at(x: Float, w: Int) = valueRange.start + (x / w.coerceAtLeast(1)).coerceIn(0f, 1f) * span
    Canvas(modifier.fillMaxWidth().height(height)
        .sliderSemantics(frac, valueRange) { change(it); finished?.invoke() }
        .pointerInput(valueRange) { detectTapGestures { o -> haptic(Haptic.Tick); change(at(o.x, size.width)); finished?.invoke() } }
        .pointerInput(valueRange) {
            detectHorizontalDragGestures(
                onDragEnd = { haptic(Haptic.Detent); finished?.invoke() }) { c, _ -> c.consume(); change(at(c.position.x, size.width)) }
        }) {
        val w = size.width; val h = size.height
        val pitch = 6.dp.toPx(); val tooth = 2.dp.toPx(); val th = 8.dp.toPx(); val cy = h / 2
        val n = (w / pitch).toInt().coerceAtLeast(1)
        val x = w * frac; val o = if (centered) w / 2 else 0f
        val lo = minOf(o, x); val hi = maxOf(o, x)
        for (i in 0 until n) {
            val tx = i * pitch + (pitch - tooth) / 2; val mid = tx + tooth / 2
            val on = mid in lo..hi
            val y = if (i % 2 == 0) cy - th * 0.75f else cy - th * 0.25f
            drawRect(if (on) Rize.Kakugan else Rize.Text.copy(alpha = 0.22f), Offset(tx, y), Size(tooth, th))
        }
        if (centered) drawRect(Rize.Text.copy(alpha = 0.5f), Offset(w / 2 - 0.5.dp.toPx(), 2.dp.toPx()), Size(1.dp.toPx(), h - 4.dp.toPx()))
        val tw = 8.dp.toPx(); val tabH = h - 4.dp.toPx()
        val hx = x.coerceIn(tw / 2, w - tw / 2)
        drawRect(Rize.Kakugan, Offset(hx - tw / 2, 2.dp.toPx()), Size(tw, tabH))
        drawCircle(Rize.Void, 1.5.dp.toPx(), Offset(hx, 2.dp.toPx() + tabH - 4.dp.toPx()))
    }
}

private fun Modifier.sliderSemantics(frac: Float, range: ClosedFloatingPointRange<Float>, set: (Float) -> Unit): Modifier =
    this.semantics {
        progressBarRangeInfo = androidx.compose.ui.semantics.ProgressBarRangeInfo(range.start + frac * (range.endInclusive - range.start), range)
        setProgress { v -> set(v.coerceIn(range.start, range.endInclusive)); true }
    }

/** Square ink switch: a 1.5 dp ink box with a sliding block; on = crimson block on the right on a deep fill. */
@Composable
fun InkSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val haptic = rememberHaptic()
    val k by animateFloatAsState(if (checked) 1f else 0f, tween(140, easing = CutEasing), label = "sw")
    Box(modifier.size(46.dp, 26.dp)
        .switchSemantics(checked, onCheckedChange)
        .clickable { haptic(Haptic.Tick); onCheckedChange(!checked) }
        .background(if (checked) Rize.KakuganDeep else Rize.Surface)
        .border(1.5.dp, if (checked) Rize.Kakugan else Rize.Border)
        .drawBehind {
            val pad = 4.dp.toPx(); val b = size.height - pad * 2
            drawRect(if (checked) Rize.Kakugan else Rize.TextMuted, Offset(pad + (size.width - pad * 2 - b) * k, pad), Size(b, b))
        })
}

private fun Modifier.switchSemantics(checked: Boolean, set: (Boolean) -> Unit): Modifier =
    this.semantics {
        role = androidx.compose.ui.semantics.Role.Switch
        toggleableState = androidx.compose.ui.state.ToggleableState(checked)
        onClick { set(!checked); true }
    }

/** Live marker: a solid crimson square + Rajdhani label ("AO VIVO"). No pulse — the only loops are the iris and Kagune. */
@Composable
fun LiveMark(text: String, modifier: Modifier = Modifier, color: Color = Rize.Kakugan) =
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(7.dp).background(color))
        Text(text.uppercase(), style = Type.tech.copy(color = color), maxLines = 1)
    }

/** A ledger key/value line: Rajdhani muted key on the left, value on the right, hairline rule below. */
@Composable
fun LedgerLine(key: String, value: String, modifier: Modifier = Modifier, valueColor: Color = Rize.Text) =
    Row(modifier.fillMaxWidth().drawLedgerRule().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(key.uppercase(), style = Type.tech.copy(color = Rize.TextMuted), modifier = Modifier.weight(1f), maxLines = 1)
        Text(value, style = Type.title.copy(color = valueColor), maxLines = 1)
    }

/** Ghoul ⇄ Humano, "the eye opens" (docs/DESIGN.md §1): a crimson iris grows from the toggle, the page swaps sides
 *  behind it, then the iris fades — 240 ms in all. Instant when the system animator scale is 0 (reduce motion). */
object SideFlip {
    internal var request by mutableStateOf<Pair<String, Offset>?>(null)
    /** [side]: "ghoul" | "human" | "ccg". [from]: the toggle's centre in root (window) coordinates. */
    fun to(side: String, from: Offset) {
        if (side == Rize.side || request != null) return
        val scale = runCatching { android.provider.Settings.Global.getFloat(com.rizetune.app.App.instance.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }.getOrDefault(1f)
        if (scale == 0f) Rize.pickSide(side) else request = side to from
    }
}

/** Drawn once above the whole app (MainActivity). */
@Composable
fun SideFlipOverlay() {
    val req = SideFlip.request ?: return
    val iris = remember(req) { androidx.compose.animation.core.Animatable(0f) }
    val fade = remember(req) { androidx.compose.animation.core.Animatable(1f) }
    LaunchedEffect(req) {
        iris.animateTo(1f, tween(150, easing = CutEasing))
        Rize.pickSide(req.first)
        fade.animateTo(0f, tween(90, easing = LinearEasing))
        SideFlip.request = null
    }
    Canvas(Modifier.fillMaxSize().pointerInput(Unit) { awaitEachGesture { awaitFirstDown().consume() } }) {
        val o = if (!req.second.x.isNaN() && req.second != Offset.Zero) req.second else center
        val far = listOf(Offset.Zero, Offset(size.width, 0f), Offset(0f, size.height), Offset(size.width, size.height)).maxOf { (it - o).getDistance() }
        val r = far * iris.value
        val a = fade.value
        val eye = if (req.first == "ccg") CCG_CASE else GHOUL   // CCG opens a quinque-blue eye
        drawCircle(eye.kakugan.copy(alpha = a), r, o)
        val deep = eye.kakuganDeep.copy(alpha = 0.55f * a)
        for (i in 0 until 36) {
            val ang = (i / 36f) * 2 * PI.toFloat()
            val r0 = r * 0.16f; val r1 = r * (if (i % 2 == 0) 0.5f else 0.38f)
            drawLine(deep, Offset(o.x + cos(ang) * r0, o.y + sin(ang) * r0), Offset(o.x + cos(ang) * r1, o.y + sin(ang) * r1), strokeWidth = 2.dp.toPx())
        }
        drawCircle(eye.page.copy(alpha = a), r * 0.12f, o)                                  // pupil
        drawCircle(eye.page.copy(alpha = a), r, o, style = Stroke(minOf(r * 0.03f, 6.dp.toPx())))   // limbal ring
    }
}
