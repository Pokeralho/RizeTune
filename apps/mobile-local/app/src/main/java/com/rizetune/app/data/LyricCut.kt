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

/** json3 captions → what they say and when, a word at a time when they have it. */
fun parseCues(json: String): List<Cue> {
    val events = org.json.JSONObject(json).optJSONArray("events") ?: return emptyList()
    val out = mutableListOf<Cue>()
    for (i in 0 until events.length()) {
        val e = events.optJSONObject(i) ?: continue; val segs = e.optJSONArray("segs") ?: continue
        for (k in 0 until segs.length()) segs.optJSONObject(k)?.let { s ->
            val text = s.optString("utf8").trim()
            if (text.isNotEmpty() && out.size < 6000) out += Cue(e.optLong("tStartMs") + s.optLong("tOffsetMs"), text.take(400))
        }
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
    if (n == 0 || m == 0 || n.toLong() * m > 4_000_000) return out.toList()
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
    val hits = IntArray(lines.size); val first = arrayOfNulls<Pair<Int, Long>>(lines.size)
    var i = n; var j = m
    while (i > 0 && j > 0) when (d[i * w + j].toInt()) { 3 -> { i--; j--; hits[a[i].i]++; first[a[i].i] = a[i].k to b[j].t }; 1 -> i--; else -> j-- }
    for (l in lines.indices) first[l]?.let { (k, t) -> if (hits[l] * 2 >= split[l].size && k <= 2) out[l] = t - k * 300 - lines[l].t }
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
    if (agree < maxOf(4.0, known.size * 0.6, sung.size * 0.3)) return null
    return if (steps.all { it.by == 0L }) emptyList() else steps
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
