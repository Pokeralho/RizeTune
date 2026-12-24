package com.rizetune.app.data

import org.json.JSONObject

// What a video brings besides sound and picture: chapters, small frames for the seek bar, subtitles.

data class Chapter(val at: Long, val title: String)

/** Sheets of small frames, one every [every] ms, [cols] × [rows] to a sheet. */
data class Frames(val sheets: List<String>, val width: Int, val height: Int, val count: Int, val every: Long, val cols: Int, val rows: Int) {
    class Spot(val sheet: String, val x: Int, val y: Int)
    fun at(ms: Long): Spot? {
        if (every <= 0 || cols <= 0 || rows <= 0 || count <= 0) return null
        val i = (ms / every).coerceIn(0, count - 1L).toInt(); val page = cols * rows
        return sheets.getOrNull(i / page)?.let { Spot(it, i % page % cols * width, i % page / cols * height) }
    }
}

/** [sizes]: the pictures it can be seen in, by lines, sharpest first. */
data class VideoInfo(val chapters: List<Chapter> = emptyList(), val frames: Frames? = null, val sizes: List<Int> = emptyList())

/** In order, each once, and only when they really divide the video. */
fun tidyChapters(l: List<Chapter>): List<Chapter> =
    l.filter { it.title.isNotBlank() && it.at >= 0 }.sortedBy { it.at }.distinctBy { it.at }.takeIf { it.size > 1 }.orEmpty()
/** The one being played at [ms]: its place in the list, or -1. */
fun chapterAt(l: List<Chapter>, ms: Long) = l.indexOfLast { it.at <= ms }

data class Subtitle(val from: Long, val to: Long, val text: String)

/** json3 captions → lines to read. Automatic captions roll: each line gives way to the next one. */
fun parseSubtitles(json: String): List<Subtitle> {
    val events = JSONObject(json).optJSONArray("events") ?: return emptyList()
    val out = mutableListOf<Subtitle>()
    for (i in 0 until events.length()) {
        val e = events.optJSONObject(i) ?: continue; val segs = e.optJSONArray("segs") ?: continue
        val text = (0 until segs.length()).joinToString("") { segs.optJSONObject(it)?.optString("utf8").orEmpty() }.trim()
        val from = e.optLong("tStartMs"); val lasts = e.optLong("dDurationMs")
        if (text.isEmpty() || lasts <= 0 || out.size >= 20_000) continue
        out += Subtitle(from, from + lasts, text.take(300))
    }
    out.sortBy { it.from }
    return out.mapIndexed { i, s -> val next = out.getOrNull(i + 1)?.from; if (next != null && next > s.from && next < s.to) s.copy(to = next) else s }
}

/** What to read at [ms]. */
fun subtitleAt(l: List<Subtitle>, ms: Long): String? {
    var lo = 0; var hi = l.size - 1
    while (lo <= hi) { val m = (lo + hi) / 2; if (l[m].from <= ms) lo = m + 1 else hi = m - 1 }
    return l.getOrNull(hi)?.takeIf { ms < it.to }?.text
}
