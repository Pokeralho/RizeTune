package com.rizetune.app.ui

import com.rizetune.app.data.LyricLine
import kotlin.math.max
import kotlin.math.min

/*
 * The Verso visualizer without its drawing: which verse is on, when each of its words is sung and how it breaks into
 * lines. The web / PC app has the same rules in apps/web/js/verse-logic.js.
 */

private const val HOLD = 1600L   // a sung verse stays this long when nothing follows
private const val LONG = 4000L   // silence worth showing as a break
private const val EARLY = 150L   // a verse comes in this much before its first word

private fun cjk(c: Char) = c in '\u3040'..'\u30ff' || c in '\u3400'..'\u9fff' || c in '\uac00'..'\ud7af' || c in '\uff66'..'\uff9f'
/** Rough time to sing a text: a kana or kanji is a syllable, so it lasts longer than a Latin letter. */
fun singMs(s: String): Long = s.sumOf { if (cjk(it)) 360L else 160L }
private fun span(text: String, room: Long) = min(room, max(2500L, singMs(text))).coerceAtLeast(1)

/** A piece of a line and its time; [space]: a space follows. */
class Piece(val text: String, val space: Boolean, val t0: Long, val t1: Long)
sealed interface Stage { data class Verse(val i: Int) : Stage; /** before, between and after the verses; [next] or -1 */ data class Break(val next: Int) : Stage }

/** Japanese and Chinese go sign by sign. Without word times the line's time is shared by length. */
fun pieces(line: LyricLine, nextT: Long?): List<Piece> {
    val room = max(1L, (nextT ?: (line.t + 8000)) - line.t)
    line.words?.takeIf { it.isNotEmpty() }?.let { w ->
        return w.mapIndexed { i, (t, s) -> Piece(s, i < w.size - 1, t, w.getOrNull(i + 1)?.first ?: min(t + max(300L, singMs(s)), max(line.t + room, t + 300))) }
    }
    val raw = line.text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.flatMap { w ->
        if (w.none(::cjk)) listOf(w to true) else w.mapIndexed { i, c -> c.toString() to (i == w.length - 1) }
    }
    val all = raw.sumOf { it.first.length + 1 }.coerceAtLeast(1); val len = span(line.text, room)
    var at = 0
    return raw.mapIndexed { i, (s, sp) -> val a = line.t + len * at / all; at += s.length + 1; Piece(s, sp && i < raw.size - 1, a, line.t + len * at / all) }
}

/** What to show at [ms]. */
fun stageAt(lines: List<LyricLine>, ms: Long): Stage {
    fun wordy(from: Int): Int { for (k in from until lines.size) if (lines[k].text.isNotBlank()) return k; return -1 }
    var lo = 0; var hi = lines.size - 1; var i = -1
    while (lo <= hi) { val m = (lo + hi) / 2; if (lines[m].t <= ms + EARLY) { i = m; lo = m + 1 } else hi = m - 1 }
    if (i < 0) return Stage.Break(wordy(0))
    var v = i; while (v >= 0 && lines[v].text.isBlank()) v--   // a blank line ends the verse before it
    val next = wordy(i + 1)
    if (v < 0) return Stage.Break(next)
    val cut = lines.getOrNull(v + 1)?.t ?: Long.MAX_VALUE
    val last = lines[v].words?.lastOrNull()
    val end = if (last != null) last.first + max(300L, singMs(last.second)) else lines[v].t + span(lines[v].text, cut - lines[v].t)
    return if ((next < 0 || lines[next].t - end > LONG) && ms > end + HOLD) Stage.Break(next) else Stage.Verse(v)
}

class Fit(val size: Float, val rows: List<List<Int>>, val width: Float)
/** Breaks pieces into the lines that let the letters be largest in a box. [widths] and [spaces] are measured at size 1. */
fun fit(widths: FloatArray, spaces: FloatArray, boxW: Float, boxH: Float, lead: Float = 1f, max: Float = Float.MAX_VALUE, most: Int = 7): Fit {
    val n = widths.size; if (n == 0) return Fit(0f, emptyList(), 0f)
    fun wide(a: Int, b: Int): Float { var w = 0f; for (k in a until b) w += widths[k] + if (k < b - 1) spaces[k] else 0f; return w }
    fun pack(w: Float): List<List<Int>> {
        val rows = mutableListOf(mutableListOf<Int>()); var x = 0f
        for (k in 0 until n) {
            val row = rows.last(); val add = widths[k] + if (row.isEmpty()) 0f else spaces[k - 1]
            if (row.isNotEmpty() && x + add > w + 1e-4f) { rows += mutableListOf(k); x = widths[k] } else { row += k; x += add }
        }
        return rows
    }
    var best: Fit? = null
    for (r in 1..min(most, n)) {
        var lo = widths.max(); var hi = wide(0, n)   // the narrowest column that holds the text in r rows
        repeat(18) { val mid = (lo + hi) / 2; if (pack(mid).size <= r) hi = mid else lo = mid }
        val rows = pack(hi); val width = rows.maxOf { wide(it.first(), it.last() + 1) }
        val size = minOf(max, boxW / width, boxH / (rows.size * lead))
        if (best == null || size > best.size * 1.02f) best = Fit(size, rows, width * size)
    }
    return best!!
}
