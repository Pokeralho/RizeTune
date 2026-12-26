package com.rizetune.app.data

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

// Lyrics on the video's own time. A music video is often another cut of the song: an intro, a scene in the middle.
// Lyrics databases carry the album's times, sometimes filed under the video's length, so the length alone can't tell.
// The video's captions say when each line is sung: the lyrics keep their words and their own fine timing, and move in
// whole stretches to where the captions put them. The web has the same rules in local/cut.js; change both.

/** What the captions say, and when (ms). */
data class Cue(val t: Long, val text: String)
/** From the line at [from] on, the lyrics come [by] ms later. */
data class CutStep(val from: Long, val by: Long)

/** One caption: its pieces, each with how long after [t] it comes. */
class Caption(val t: Long, val lasts: Long, val segs: List<Pair<Long, String>>)
/** A video's captions: what people wrote and what was heard automatically. */
class Captions(val written: List<Caption> = emptyList(), val heard: List<Caption> = emptyList())
/** A line the captions have. [block]: from when to when it was shown together with the lines before it. */
data class CapLine(val t: Long, val end: Long, val text: String, val words: List<Pair<Long, String>>? = null, val block: LongRange? = null)

/** json3 captions, as they come. */
fun parseCaptions(json: String): List<Caption> {
    val events = org.json.JSONObject(json).optJSONArray("events") ?: return emptyList()
    val out = mutableListOf<Caption>()
    for (i in 0 until events.length()) {
        val e = events.optJSONObject(i) ?: continue; val segs = e.optJSONArray("segs") ?: continue
        val said = (0 until min(200, segs.length())).mapNotNull { k -> segs.optJSONObject(k)?.let { it.optLong("tOffsetMs") to it.optString("utf8").take(400) } }
        if (said.any { it.second.isNotBlank() } && out.size < 20_000) out += Caption(e.optLong("tStartMs"), e.optLong("dDurationMs"), said)
    }
    return out
}

private const val NEAR = 1200L   // a line agrees with a stretch when it is this close: captions come a little early or late
private const val ON_TIME = 700L // closer than this the lyrics' own times are the better ones
private val CJK = Regex("[\\u3040-\\u30ff\\u3400-\\u9fff]")
private fun tokens(s: String) = words(s).flatMap { w -> if (CJK.containsMatchIn(w)) w.map { it.toString() } else listOf(w) }
private fun median(a: List<Long>): Long { val s = a.sorted(); val m = s.size / 2; return if (s.size % 2 == 1) s[m] else ((s[m - 1] + s[m]) / 2.0).roundToLong() }

/** Per line: how much later the captions have it, or null when they don't say. */
private fun lags(lines: List<LyricLine>, cues: List<Cue>): List<Long?> {
    class A(val w: String, val i: Int, val k: Int); class B(val w: String, val t: Long)
    val split = lines.map { tokens(it.text) }
    val a = split.flatMapIndexed { i, ws -> ws.mapIndexed { k, w -> A(w, i, k) } }
    val b = cues.flatMapIndexed { i, c ->
        val ws = tokens(c.text); val step = min(400L, max(0L, (cues.getOrNull(i + 1)?.t ?: (c.t + 4000)) - c.t) / max(1, ws.size))
        ws.mapIndexed { k, w -> B(w, c.t + k * step) }
    }
    val n = a.size; val m = b.size; val out = arrayOfNulls<Long>(lines.size)
    if (n == 0 || m == 0 || n.toLong() * m > 6_000_000) return out.toList()
    // the longest common run of words, in order; neighbours that match together count more than scattered ones
    val w = m + 1; var up = IntArray(w); var row = IntArray(w); val d = ByteArray((n + 1) * w)
    for (i in 1..n) {
        row[0] = 0
        for (j in 1..m) {
            var best = up[j]; var dir: Byte = 1
            if (row[j - 1] > best) { best = row[j - 1]; dir = 2 }
            if (a[i - 1].w == b[j - 1].w) { val s = up[j - 1] + 2 + (if (d[(i - 1) * w + j - 1] == 3.toByte()) 1 else 0); if (s >= best) { best = s; dir = 3 } }
            row[j] = best; d[i * w + j] = dir
        }
        val x = up; up = row; row = x
    }
    val hits = List(lines.size) { ArrayDeque<Pair<Int, Long>>() }
    var i = n; var j = m
    while (i > 0 && j > 0) when (d[i * w + j].toInt()) { 3 -> { i--; j--; hits[a[i].i].addFirst(a[i].k to b[j].t) }; 1 -> i--; else -> j-- }
    for (l in lines.indices) if (hits[l].isNotEmpty()) {
        val mid = median(hits[l].map { it.second }); val near = hits[l].filter { abs(it.second - mid) <= 1500 + split[l].size * 500 } // a word far from the others was matched by chance
        near.firstOrNull()?.let { (k, t) -> if (near.size * 2 >= split[l].size && k <= 2) out[l] = t - k * 300 - lines[l].t }
    }
    return out.toList()
}

/**
 * Where the lyrics have to move to follow this video (a line belongs to the last step at or before it). Empty = they
 * are on time already. null = the captions don't tell (other words, too few lines).
 */
fun cutOf(lines: List<LyricLine>, cues: List<Cue>): List<CutStep>? {
    val sung = lines.filter { it.text.isNotBlank() }; val lag = lags(sung, cues); val known = lag.filterNotNull()
    if (known.size < 4) return null
    val ways = mutableListOf<Long>() // the shifts several lines agree on
    for (x in known.sorted()) {
        val near = known.filter { abs(it - x) <= NEAR / 2 }
        if (near.size >= 3 && !(ways.isNotEmpty() && x - ways.last() < NEAR / 2)) ways += median(near)
    }
    if (ways.isEmpty()) return null
    // one shift per line: agree with the captions, and change as seldom as possible
    var cost = DoubleArray(ways.size)
    val back = lag.map { x ->
        val from = cost.indices.minBy { cost[it] }; val old = cost
        cost = DoubleArray(ways.size) { min(old[it], old[from] + 3) + (if (x == null) 0.0 else min(1.0, abs(x - ways[it]) / NEAR.toDouble())) }
        IntArray(ways.size) { if (old[it] <= old[from] + 3) it else from }
    }
    val way = IntArray(lag.size); var at = cost.indices.minBy { cost[it] }
    for (i in lag.indices.reversed()) { way[i] = at; at = back[i][at] }
    val steps = mutableListOf<CutStep>(); var agree = 0; var i = 0
    while (i < sung.size) {
        var j = i; while (j < sung.size && way[j] == way[i]) j++
        val near = lag.subList(i, j).filterNotNull().filter { abs(it - ways[way[i]]) <= NEAR }
        agree += near.size
        val by = if (near.isEmpty()) ways[way[i]] else median(near)
        steps += CutStep(if (i == 0) 0 else sung[i].t, if (abs(by) < ON_TIME) 0 else by)
        i = j
    }
    // there and back again: no video does that, a chorus was taken for its repetition
    var s = 1; while (s + 1 < steps.size) if (abs(steps[s + 1].by - steps[s - 1].by) <= NEAR) { steps.removeAt(s); steps.removeAt(s) } else s++
    if (agree < maxOf(4.0, known.size * 0.8, sung.size * 0.3)) return null
    return if (steps.all { it.by == 0L }) emptyList() else steps
}

/** How many of the lines the captions know are where the captions have them (0 … 1). */
fun fitOf(lines: List<LyricLine>, cues: List<Cue>): Double {
    val known = lags(lines.filter { it.text.isNotBlank() }, cues).filterNotNull()
    return if (known.isEmpty()) 0.0 else known.count { abs(it) <= NEAR }.toDouble() / known.size
}
/**
 * Moving the lines in stretches, or one by one, brings the captions' own mistakes along. Worth it? [now] and [then]: [fitOf] before
 * and after. Stretches: when they put many more lines in place. One by one: only when most lines are out of place.
 */
fun worth(now: Double, then: Double, each: Boolean) = then >= now + 0.15 && (if (each) now < 0.5 else then >= 0.85)

/**
 * Lyrics of a recording sung at another pace: no stretch moves as a whole, so each line moves as much as the lines around it
 * do in the captions. Returns the lines, or null when the captions don't tell.
 */
fun followOf(lines: List<LyricLine>, cues: List<Cue>): List<LyricLine>? {
    val lag = lags(lines, cues); val known = lag.indices.filter { lag[it] != null }
    if (known.size < max(6.0, lines.count { it.text.isNotBlank() } * 0.45)) return null
    // a line that moves in another way than its neighbours was matched to the wrong place
    val sure = known.filterIndexed { n, k ->
        val near = known.subList(max(0, min(n - 2, known.size - 5)), min(known.size, max(5, n + 3)))
        abs(lag[k]!! - median(near.map { lag[it]!! })) <= 2500
    }
    if (sure.size < 5) return null
    var last = 0L
    return lines.mapIndexed { i, l ->
        // between two that are sure: on the way from one to the other, or with the nearer one when a scene lies between
        val n = sure.indexOfFirst { it >= i }; val z = if (n < 0) sure.last() else sure[n]; val a = if (n < 1) z else sure[n - 1]; val d = lag[z]!! - lag[a]!!
        val f = if (z > a) (l.t - lines[a].t).toDouble() / max(1L, lines[z].t - lines[a].t) else 0.0
        val by = (lag[a]!! + d * (if (abs(d) > 4000) f.roundToLong().toDouble() else f)).roundToLong()
        last = max(last, l.t + by)
        l.copy(t = last, words = l.words?.map { (t, w) -> max(0L, t + by) to w })
    }
}

private const val PACE = 400.0 // ms a word takes, about
/**
 * A time for every line of lyrics that have none: from the captions, line by line. Lines the captions missed go between
 * their neighbours. null = the captions don't tell.
 */
fun timesOf(lines: List<LyricLine>, cues: List<Cue>, least: Int = 6): List<LyricLine>? {
    val sung = lines.filter { it.text.isNotBlank() }; val at = lags(sung.map { LyricLine(0, it.text, null) }, cues).toMutableList()
    var last = -1L; for (i in at.indices) at[i]?.let { if (it < last) at[i] = null else last = it }
    val known = at.indices.filter { at[it] != null }
    if (known.size < max(least.toDouble(), sung.size * 0.45)) return null
    val size = sung.map { max(1, tokens(it.text).size) }; val out = DoubleArray(sung.size) { (at[it] ?: 0L).toDouble() }
    for (i in known[0] - 1 downTo 0) out[i] = max(0.0, out[i + 1] - size[i] * PACE)
    known.forEachIndexed { k, a ->
        val b = known.getOrNull(k + 1) ?: sung.size; val room = if (b < sung.size) (at[b]!! - at[a]!!).toDouble() else Double.MAX_VALUE
        val pace = min(PACE, room / size.subList(a, b).sum())
        for (i in a + 1 until b) out[i] = out[i - 1] + size[i - 1] * pace
    }
    return sung.mapIndexed { i, l -> LyricLine(max(0L, out[i].roundToLong()), l.text, null, l.translation) }
}

/**
 * A video may sing a part again that the lyrics have only once. Where nothing is shown for long while the captions have
 * lines of the song, those are shown there too. Returns all the lines, or null when nothing is missing.
 */
fun againOf(lines: List<LyricLine>, cues: List<Cue>): List<LyricLine>? {
    val sung = lines.filter { it.text.isNotBlank() }; val plain = sung.map { LyricLine(0, it.text, null, it.translation) }
    if (sung.isEmpty()) return null
    val more = (-1 until sung.size).flatMap { i ->
        val from = if (i < 0) 0L else sung[i].t + 1500 + PACE.toLong() * tokens(sung[i].text).size; val to = sung.getOrNull(i + 1)?.t ?: Long.MAX_VALUE
        val gap = if (to - from < 12_000) emptyList() else cues.filter { it.t > from && it.t < to - 500 }
        if (gap.sumOf { tokens(it.text).size } < 10) return@flatMap emptyList()
        val at = lags(plain, gap); val runs = mutableListOf<MutableList<Int>>() // lines that follow each other, in the lyrics and in time
        at.forEachIndexed { k, t ->
            if (t == null) return@forEachIndexed
            val r = runs.lastOrNull(); val z = r?.last()
            if (z != null && k - z <= 3 && t >= at[z]!! && t - at[z]!! < 20_000) r += k else runs += mutableListOf(k)
        }
        runs.filter { it.size >= 3 }.mapNotNull { r ->
            val near = gap.filter { it.t >= at[r.first()]!! - 1500 && it.t < at[r.last()]!! + 5000 }
            timesOf(plain.subList(r.first(), r.last() + 1), near, 3)?.filter { it.t > from && it.t < to - 500 }?.takeIf { it.size >= 3 }
        }
    }
    if (more.isEmpty()) return null
    fun inside(l: LyricLine) = l.text.isBlank() && more.any { l.t >= it.first().t && l.t <= it.last().t } // a pause that is none here
    return (lines.filterNot(::inside) + more.flatten()).sortedBy { it.t }
}

// ---------------------------------------------------------------- the captions themselves
private val HIDDEN = Regex("[\\u200b-\\u200f\\u202a-\\u202e\\u2060-\\u2064\\ufeff]")
private val NOTES = Regex("""\[[^\]]*]|\((?:m[uú]sica|music|aplausos|applause|risos|laughter)\)|[♪♫♬]|^\s*(?:>>+|-)\s*""", RegexOption.IGNORE_CASE) // "[Music]": what is heard, not sung
private val GAPS = Regex("[\\s\\u00a0]+")
private fun said(s: String) = s.replace(HIDDEN, "").replace(NOTES, " ").replace(GAPS, " ").trim()

/**
 * The captions as lines to sing. The heard ones know when each word comes; the written ones know the words, but may show
 * several lines at once: inside such a block the heard ones say when each line comes.
 */
fun captionLines(cap: Captions): List<CapLine> {
    if (cap.written.isEmpty()) return heardLines(cap.heard)
    val lines = writtenLines(cap.written)
    val by = if (cap.heard.isEmpty()) null else timesOf(lines.map { LyricLine(it.t, it.text, null) }, captionCues(Captions(heard = cap.heard)))
    val out = mutableListOf<CapLine>()
    lines.forEachIndexed { i, l ->
        val b = l.block; val t = by?.get(i)?.t
        val at = if (b != null && t != null && t > b.first - 500 && t < b.last) max(t, out.lastOrNull()?.t ?: 0) else l.t
        out += if (b == null) l else CapLine(at, min(b.last, max(l.end, at + 1000)), l.text)
    }
    return out
}
private fun heardLines(ev: List<Caption>) = ev.mapNotNull { e ->
    val words = e.segs.map { (after, s) -> e.t + after to said(s) }.filter { it.second.isNotEmpty() }
    if (words.isEmpty()) null else CapLine(words[0].first, min(e.t + (if (e.lasts > 0) e.lasts else 4000), words.last().first + 1500), words.joinToString(" ") { it.second }, words)
}
/** Written captions may be animated: the same line again for every frame. */
private fun writtenLines(ev: List<Caption>): List<CapLine> {
    class Open(val t: Long, var end: Long, var text: String, val block: LongRange?)
    val out = mutableListOf<Open>(); val animated = ev.size > 20 && median(ev.map { it.lasts }) < 500; var open = listOf<Open>()
    for (e in ev) {
        val parts = e.segs.joinToString("") { it.second }.split('\n').map(::said).filter { it.isNotEmpty() }; val all = parts.sumOf { it.length + 1 }.toDouble(); var from = 0
        open = open.filter { if (animated) it.end + 200 >= e.t else it.t + 50 >= e.t }
        parts.forEachIndexed { i, text ->
            val at = if (animated) e.t else (e.t + e.lasts * from / all).roundToLong(); from += text.length + 1
            val o = open.find { it.text == text || animated && (it.text.startsWith(text) || text.startsWith(it.text) && e.t - it.t < 3000) } // still there, fading out, or still being written
            if (o != null) { o.end = max(o.end, e.t + e.lasts); if (text.length > o.text.length) o.text = text; return@forEachIndexed }
            val line = Open(at, if (animated) e.t + e.lasts else (e.t + e.lasts * from / all).roundToLong(), text, if (!animated && i > 0) e.t..e.t + e.lasts else null)
            out += line; open = open + line
        }
    }
    return out.sortedBy { it.t }.map { CapLine(it.t, it.end, it.text, null, it.block) }
}
/** What the captions say and when, a word at a time when they have it. */
fun captionCues(cap: Captions): List<Cue> = captionLines(cap).flatMap { l -> l.words?.map { (t, w) -> Cue(t, w) } ?: listOf(Cue(l.t, l.text)) }

private fun stamp(t: Long) = String.format(java.util.Locale.ROOT, "%02d:%02d.%02d", t / 60_000, t / 1000 % 60, t % 1000 / 10)
/** Timed lines → LRC. */
fun toLrc(lines: List<LyricLine>) = lines.joinToString("\n") { l -> "[${stamp(l.t)}]${l.text}" + l.translation?.let { "\n[${stamp(l.t)}]$it" }.orEmpty() }
/** The captions as lyrics (LRC, with a blank line where nobody sings for a while), or null when they say too little to be the words of a song. */
fun captionLrc(cap: Captions): String? {
    val l = captionLines(cap); val n = l.sumOf { tokens(it.text).size }
    if (l.size < 6 || n < 30 || cap.written.isEmpty() && n <= l.last().end / 1000 * 0.45) return null // an automatic one that caught a word here and there is no lyrics
    return l.withIndex().joinToString("\n") { (i, x) ->
        val body = x.words?.joinToString(" ") { (t, w) -> "<${stamp(t)}>$w" } ?: x.text; val next = l.getOrNull(i + 1)?.t
        "[${stamp(x.t)}]$body" + if (next != null && next - x.end > 5000) "\n[${stamp(x.end)}]" else ""
    }
}

/** The lines moved by [cutOf]'s answer. */
fun applyCut(lines: List<LyricLine>, steps: List<CutStep>): List<LyricLine> {
    if (steps.isEmpty()) return lines
    var last = 0L
    return lines.map { l ->
        val by = steps.lastOrNull { it.from <= l.t }?.by ?: 0
        last = max(last, l.t + by)
        l.copy(t = last, words = l.words?.map { (t, w) -> max(0L, t + by) to w })
    }
}
