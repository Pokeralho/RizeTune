package com.rizetune.app.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import com.rizetune.app.App
import com.rizetune.app.data.LyricLine
import com.rizetune.app.data.Lyrics
import com.rizetune.app.playback.Rhythm
import com.rizetune.app.playback.Spectrum
import com.rizetune.app.tr
import com.rizetune.app.ui.theme.*
import kotlinx.coroutines.delay
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/*
 * Verso visualizer: the verse being sung fills the screen and its letters are the window the spectrum is seen through.
 * Words light up as they are sung (VerseLogic.kt), every kick pushes the one being sung. Songs without timed lyrics roll
 * their text with the song; songs without lyrics show their name in the same letters. Same picture as js/verse.js.
 */

private fun ease(x: Float): Float { val u = 1 - x.coerceIn(0f, 1f); return 1 - u * u * u * u }
/** A colour lifted until it reads on black. */
private fun lift(c: Color): Color { var x = c; repeat(12) { if (x.luminance() < 0.11f) x = Color((x.red * 1.12f + 0.035f).coerceAtMost(1f), (x.green * 1.12f + 0.035f).coerceAtMost(1f), (x.blue * 1.12f + 0.035f).coerceAtMost(1f)) }; return x }

/** A set text: every piece measured, with its place. */
private class Setting(val words: List<TextLayoutResult>, val at: List<Offset>, val size: Float, val w: Float, val h: Float)

private class Setter(val measure: TextMeasurer, val density: Density) {
    private val made = HashMap<String, Setting>()
    fun px(size: Float): TextUnit = with(density) { size.toSp() }
    fun one(text: String, size: Float, w: Int = Constraints.Infinity) = measure.measure(text, Type.display.copy(fontSize = px(size), lineHeight = TextUnit.Unspecified, color = Color.White), maxLines = 1, softWrap = false,
        overflow = TextOverflow.Ellipsis, constraints = Constraints(maxWidth = w))
    fun set(key: String, ps: List<Piece>, w: Float, h: Float, max: Float, most: Int = 7): Setting = made.getOrPut("$key|$w|$h|$max") {
        if (made.size > 40) made.clear()
        val unit = ps.map { one(it.text, 100f) }; val space = one("a a", 100f).size.width - one("aa", 100f).size.width
        val widths = FloatArray(ps.size) { unit[it].size.width / 100f }; val spaces = FloatArray(ps.size) { if (ps[it].space) space / 100f else 0f }
        val f = fit(widths, spaces, w, h, 1f, max, most)
        val at = arrayOfNulls<Offset>(ps.size); var wide = 0f
        val words = ps.map { one(it.text, f.size) }
        f.rows.forEachIndexed { r, row -> var x = 0f; for (k in row) { at[k] = Offset(x, r * f.size - (words[k].size.height - f.size) / 2); x += widths[k] * f.size; wide = max(wide, x); x += spaces[k] * f.size } }
        Setting(words, at.map { it!! }, f.size, wide, f.rows.size * f.size)
    }
}

private class Shown(val stage: Stage, val born: Long) { var pieces: List<Piece>? = null }
private class VerseState {
    var lyrics: Lyrics? = null; var shown: Shown? = null; var leaving: Shown? = null; var gone = 0L
    var push = 0f; var last = 0L
    var roll: List<Pair<Float, TextLayoutResult>>? = null; var rollKey = ""; var rollH = 0f
}

@Composable
fun VerseCanvas(lyrics: Lyrics?, title: String, artist: String, mood: Color, modifier: Modifier = Modifier) {
    val app = App.instance
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(64)
    val set = remember(measurer, density, Look.skin) { Setter(measurer, density) }
    val st = remember(title, artist) { VerseState() }
    var frame by remember { mutableLongStateOf(0L) }
    val still = Look.reduceMotion
    LaunchedEffect(still) {
        // reduced motion: the words still light up, nothing moves
        if (still) while (true) { frame = System.nanoTime(); delay(200) }
        else while (true) withFrameNanos { Spectrum.tick(System.nanoTime(), app.hub.exo.isPlaying); frame = it }
    }
    val quiet = remember { Rhythm() }
    val hot = Rize.Kakugan
    // Capa's accent is the ink itself: the cover's colour takes its place
    val accent = lift(if (max(hot.red, max(hot.green, hot.blue)) - min(hot.red, min(hot.green, hot.blue)) < 0.15f) mood else hot)
    val glow = lift(mood)
    val none = tr("Sem letra para esta música", "No lyrics for this song"); val noNet = tr("Sem conexão para buscar a letra", "No connection to look for the lyrics")
    Spacer(modifier.drawBehind {
        val now = frame; val r = if (still) quiet else Spectrum.rhythm
        val dt = if (st.last == 0L) 0.016f else ((now - st.last) / 1e9f).coerceIn(0f, 0.05f); st.last = now
        st.push = max(r.kick, st.push * exp(-dt * 9))
        val w = size.width; val h = size.height; val pos = app.hub.lyricMs()
        drawRect(Color(0xFF050404))
        val from = Offset(w * 0.2f, h * 1.02f)
        drawRect(Brush.radialGradient(listOf(glow.copy(alpha = (0.2f + 0.2f * st.push + 0.12f * r.drop).coerceAtMost(1f)), Color.Transparent), from, max(w, h) * (0.72f + 0.1f * st.push)))
        val x = w * 0.07f; val bw = w - 2 * x; val cap = 17.sp.toPx()
        val nameP = { pieces(LyricLine(0, title.ifBlank { "RizeTune" }, null), null) }
        val lines = lyrics?.lines.orEmpty()

        /** One verse (or name). [t] null: all of it lit. */
        fun verse(s: Setting, ps: List<Piece>, t: Long?, y: Float, alpha: Float, rise: Float, power: Float, born: Long) {
            val layer = Rect(0f, y + rise - s.size * 0.6f, w, y + rise + s.h + s.size * 0.6f)
            fun word(i: Int, a: Float, lit: Float?) {
                val e = if (still) 1f else ease((now - born) / 1e6f / 380f - min(i, 14) * 26f / 380f)
                val o = Offset(x + s.at[i].x, y + s.at[i].y + (1 - e) * s.size * 0.32f + rise); val lay = s.words[i]
                val on = lit != null && lit > 0f && lit < 1f
                scale(if (on) 1 + 0.07f * st.push else 1f, Offset(o.x + lay.size.width / 2f, o.y + lay.size.height * 0.75f)) {
                    if (on && a >= 1f) clipRect(o.x - s.size * 0.1f, o.y - s.size, o.x - s.size * 0.1f + (lay.size.width + s.size * 0.14f) * lit!!, o.y + s.size * 2.2f) { drawText(lay, Bone, o, alpha = e) }
                    else drawText(lay, Bone, o, alpha = a * e)
                }
            }
            val lit = ps.map { p -> if (t == null) 1f else ((t - p.t0) / max(1L, p.t1 - p.t0).toFloat()).coerceIn(0f, 1f) }
            for (i in ps.indices) if (lit[i] < 1f) word(i, 0.24f * alpha, lit[i])
            // the lit words on their own layer, so the spectrum lands only where letters are
            drawContext.canvas.saveLayer(layer, Paint().apply { this.alpha = alpha })
            for (i in ps.indices) if (lit[i] > 0f) word(i, 1f, lit[i])
            ink(r, accent, x - s.size * 0.12f, y + rise, s.w + s.size * 0.24f, s.h * 1.04f, power)
            drawContext.canvas.restore()
        }
        fun small(text: String, y: Float, size: Float, a: Float) { if (text.isNotBlank()) drawText(set.one(text, size, bw.toInt().coerceAtLeast(1)), Bone, Offset(x, y), alpha = a) }

        when {
            lyrics?.synced == true && lines.isNotEmpty() -> {
                val stage = stageAt(lines, pos)
                if (st.lyrics !== lyrics) { st.lyrics = lyrics; st.shown = null; st.leaving = null }
                if (st.shown?.stage != stage) { st.leaving = st.shown.takeUnless { still }; st.gone = now; st.shown = Shown(stage, now) }
                fun show(it: Shown, alpha: Float, rise: Float): Pair<Float, Setting> {
                    val v = it.stage as? Stage.Verse
                    val ps = it.pieces ?: (if (v != null) pieces(lines[v.i], lines.getOrNull(v.i + 1)?.t) else nameP()).also { p -> it.pieces = p }
                    val s = if (v != null) set.set("v" + lines[v.i].text, ps, bw, h * 0.56f, min(h * 0.23f, w * 0.34f)) else set.set("n$title", ps, bw, h * 0.42f, min(h * 0.24f, w * 0.3f), 5)
                    val y = (h - s.h) / 2 - h * 0.02f
                    verse(s, ps, if (v != null) pos + 60 else null, y, alpha, rise, if (v != null) 0f else 1f, it.born)
                    return y to s
                }
                st.leaving?.let { val k = (now - st.gone) / 200e6f; if (k >= 1f) st.leaving = null else show(it, 1 - k, -h * 0.05f * ease(k)) }
                val (y, s) = show(st.shown!!, 1f, 0f)
                when (stage) {
                    is Stage.Verse -> lines.drop(stage.i + 1).firstOrNull { it.text.isNotBlank() }?.let { small(it.text, y + s.h + cap * 1.4f, cap, 0.5f) }
                    is Stage.Break -> {
                        small(artist, y + s.h + cap * 0.9f, cap, 0.66f)
                        val to = if (stage.next >= 0) lines[stage.next].t - pos else 0   // the next verse is coming: a line that empties
                        if (to > 0) drawRect(accent, Offset(x, y + s.h + cap * 2.9f), Size(bw * min(1f, to / 12000f), 3f * density.density))
                    }
                }
            }
            lines.isNotEmpty() -> { // no times: the text rolls with the song, nothing claims to be the verse being sung
                val fs = min(w * 0.075f, h * 0.075f); val key = "$fs|$bw|${lines.size}|${lines[0].text}"
                if (st.rollKey != key) {
                    st.rollKey = key; var y = 0f
                    st.roll = lines.mapNotNull { l ->
                        if (l.text.isBlank()) { y += fs * 0.8f; null }
                        else { val lay = measurer.measure(l.text, Type.display.copy(fontSize = set.px(fs), color = Color.White), constraints = Constraints(maxWidth = bw.toInt().coerceAtLeast(1))); (y to lay).also { y += lay.size.height + fs * 0.34f } }
                    }
                    st.rollH = y
                }
                val top = h * 0.5f - (pos.toFloat() / app.hub.durationMs().coerceAtLeast(1)).coerceIn(0f, 1f) * st.rollH
                drawContext.canvas.saveLayer(Rect(0f, 0f, w, h), Paint())
                for ((dy, lay) in st.roll.orEmpty()) {
                    val y = top + dy; if (y + lay.size.height < 0 || y > h) continue
                    val far = (y + lay.size.height / 2f - h * 0.5f) / (h * 0.5f)
                    drawText(lay, Bone, Offset(x, y), alpha = ((1.05f - far * far) * 0.94f).coerceIn(0f, 1f))
                }
                ink(r, accent, x, h * 0.12f, bw, h * 0.76f, 0.4f)
                drawContext.canvas.restore()
            }
            else -> {
                val it = st.shown ?: Shown(Stage.Break(-1), now).also { s -> st.shown = s }
                val ps = it.pieces ?: nameP().also { p -> it.pieces = p }
                val s = set.set("n$title", ps, bw, h * 0.42f, min(h * 0.24f, w * 0.3f), 5); val y = (h - s.h) / 2 - h * 0.02f
                verse(s, ps, null, y, 1f, 0f, 1f, it.born)
                small(artist, y + s.h + cap * 0.9f, cap, 0.66f)
                if (lyrics != null && lyrics.status != "pending" && lyrics.status != "talk") small(if (lyrics.status == "error") noNet else none, y + s.h + cap * 2.5f, cap * 0.85f, 0.55f)
            }
        }
    })
}

/** The spectrum, only where letters already are. */
private fun DrawScope.ink(r: Rhythm, accent: Color, x: Float, y: Float, w: Float, h: Float, power: Float) {
    val n = 28; val bw = w / n
    val brush = Brush.verticalGradient(listOf(lerp(accent, Color.White, 0.16f), accent), y, y + h)
    for (i in 0 until n) {
        val u = i / (n - 1f)
        val lift = (r.bands[(u * 40).toInt()] * (0.85f + 0.25f * power) + 0.35f * r.kick * exp(-u * u * 9) + 0.25f * r.snare * exp(-(u - 0.5f) * (u - 0.5f) * 12) + 0.3f * r.hat * exp(-(1 - u) * (1 - u) * 12)).coerceIn(0f, 1f)
        drawRect(brush, Offset(x + i * bw, y + h * (1 - lift)), Size(bw + 0.6f, h * lift), blendMode = BlendMode.SrcAtop)
    }
}

/** The verse over the other visualizers: the one being sung, filling as it is sung; nothing in the breaks. */
@Composable
fun VerseLine(lyrics: Lyrics?, modifier: Modifier = Modifier) {
    if (lyrics?.synced != true) return
    val app = App.instance
    var pos by remember { mutableLongStateOf(app.hub.lyricMs()) }
    LaunchedEffect(lyrics) { while (true) withFrameMillis { pos = app.hub.lyricMs() } }
    val on by remember(lyrics) { derivedStateOf { (stageAt(lyrics.lines, pos) as? Stage.Verse)?.i } }
    val i = on ?: return
    val ps = remember(lyrics, i) { pieces(lyrics.lines[i], lyrics.lines.getOrNull(i + 1)?.t) }
    var lay by remember(i) { mutableStateOf<TextLayoutResult?>(null) }
    val text = lyrics.lines[i].text.trim()
    val style = Type.display.copy(fontSize = Type.big(30), color = Bone, textAlign = TextAlign.Center, shadow = Shadow(Color.Black, blurRadius = 22f))
    androidx.compose.foundation.layout.Box(modifier) {
        Text(text, style = style.copy(color = Bone.copy(alpha = 0.55f)), onTextLayout = { lay = it }, modifier = Modifier)
        Text(text, style = style, modifier = Modifier.drawWithContent {
            val l = lay ?: return@drawWithContent
            val t = pos + 60; val done = ps.firstOrNull { t < it.t1 }?.let { p -> val k = ps.indexOf(p); ps.take(k).sumOf { it.text.length + if (it.space) 1 else 0 } + p.text.length * ((t - p.t0).toFloat() / max(1L, p.t1 - p.t0)).coerceIn(0f, 1f) } ?: text.length.toFloat()
            val clip = Path()
            for (li in 0 until l.lineCount) {   // line by line, in reading order
                val a = l.getLineStart(li); val b = l.getLineEnd(li); if (done <= a) break
                val k = ((done - a) / max(1, b - a)).coerceIn(0f, 1f); val left = l.getLineLeft(li)
                clip.addRect(Rect(left - 4f, l.getLineTop(li) - 10f, left + (l.getLineRight(li) - left) * k + if (k >= 1f) 6f else 0f, l.getLineBottom(li) + 10f))
            }
            clipPath(clip) { this@drawWithContent.drawContent() }
        })
    }
}
