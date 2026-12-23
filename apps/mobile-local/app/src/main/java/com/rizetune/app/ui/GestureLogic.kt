package com.rizetune.app.ui

import androidx.compose.ui.geometry.Offset
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * Pure logic behind the gestures (no Android views): telling which saved drawing a stroke is, and how they are kept.
 * A stroke is compared by shape and direction, whatever its size and place on the screen.
 */

private const val POINTS = 40
/** How far apart two strokes may be and still be the same drawing (mean distance between points, 1 = the drawing's size). */
const val SAME = 0.16f

/** [POINTS] points evenly spread along the stroke, centred, its larger side = 1. Null when it is a dot. */
fun shapeOf(p: List<Offset>): List<Offset>? {
    val total = p.zipWithNext { a, b -> (b - a).getDistance() }.sum()
    if (p.size < 2 || total <= 0f) return null
    val step = total / (POINTS - 1)
    val out = ArrayList<Offset>(POINTS).apply { add(p[0]) }
    var walked = 0f
    for ((a, b) in p.zipWithNext()) {
        val d = (b - a).getDistance()
        if (d == 0f) continue
        while (out.size < POINTS && out.size * step <= walked + d + 1e-3f) out += a + (b - a) * ((out.size * step - walked) / d).coerceIn(0f, 1f)
        walked += d
    }
    while (out.size < POINTS) out += p.last()
    val w = out.maxOf { it.x } - out.minOf { it.x }; val h = out.maxOf { it.y } - out.minOf { it.y }
    val size = maxOf(w, h); if (size <= 0f) return null
    val c = Offset(out.map { it.x }.average().toFloat(), out.map { it.y }.average().toFloat())
    return out.map { (it - c) / size }
}

/** 0 = the same drawing in the same direction. */
fun strokeDistance(a: List<Offset>, b: List<Offset>): Float {
    val x = shapeOf(a) ?: return Float.MAX_VALUE; val y = shapeOf(b) ?: return Float.MAX_VALUE
    return x.zip(y) { p, q -> (p - q).getDistance() }.average().toFloat()
}

/** Length of a stroke, in the points' own unit. */
fun strokeLength(p: List<Offset>) = p.zipWithNext { a, b -> (b - a).getDistance() }.sum()

/** What a gesture does. [arg]: the playlist, for PLAYLIST. */
data class Doing(val act: Act, val arg: Int = 0) {
    override fun toString() = if (act == Act.PLAYLIST) "PLAYLIST:$arg" else act.name
    companion object {
        fun parse(s: String?): Doing? {
            val act = Act.entries.firstOrNull { it.name == s?.substringBefore(':') } ?: return null
            return Doing(act, s!!.substringAfter(':', "0").toIntOrNull() ?: 0)
        }
    }
}
enum class Act { NONE, LIKE, PLAY, NEXT, PREV, AHEAD, BACK, SHUFFLE, SHUFFLE_ALL, RADIO, PLAYLIST, ADD, DOWNLOAD, PLAYER, QUEUE, LYRICS, VISUALIZER, EQ, SLEEP, LOUDER, QUIETER, HOME, SEARCH, LIBRARY, PODCASTS }

/** The ready-made gestures: where they are and what they do until the user changes them. */
enum class Touch(val standard: Act) {
    COVER_TWICE(Act.VISUALIZER), COVER_HOLD(Act.ADD), COVER_LEFT(Act.NEXT), COVER_RIGHT(Act.PREV), PLAYER_UP(Act.QUEUE),
    MINI_LEFT(Act.NEXT), MINI_RIGHT(Act.PREV), MINI_HOLD(Act.VISUALIZER), TWO_FINGERS(Act.NONE), THREE_FINGERS(Act.NONE)
}

/** A drawing of the user's (or the L) and what it does. */
data class Drawn(val points: List<Offset>, val does: Doing)

data class Gestures(val drawn: List<Drawn> = listOf(Drawn(L, Doing(Act.LIKE))), val touches: Map<Touch, Doing> = emptyMap()) {
    fun of(t: Touch) = touches[t] ?: Doing(t.standard)

    /** The drawing [p] is, or null. An L is taken more loosely than the rest, as it always was. */
    fun match(p: List<Offset>, minDown: Float, minRight: Float): Drawn? {
        val best = drawn.minByOrNull { strokeDistance(it.points, p) }
        if (best != null && strokeDistance(best.points, p) <= SAME) return best
        return if (isL(p, minDown, minRight)) drawn.firstOrNull { it.points == L } else null
    }
    /** The one a new drawing would be mistaken for. */
    fun like(p: List<Offset>, except: Drawn? = null) = drawn.filter { it !== except }.firstOrNull { strokeDistance(it.points, p) <= SAME * 1.15f }

    fun toJson(): String = JSONObject()
        .put("drawn", JSONArray().apply { drawn.forEach { d -> put(JSONObject().put("does", "${d.does}").put("p", JSONArray().apply { d.points.forEach { put(it.x.roundToInt()); put(it.y.roundToInt()) } })) } })
        .put("touches", JSONObject().apply { touches.forEach { (t, d) -> put(t.name, "$d") } }).toString()

    companion object {
        /** Down, then right. */
        val L = listOf(Offset(0f, 0f), Offset(0f, 660f), Offset(540f, 660f))

        /** Saved points: at most [POINTS], in a 1000 × 1000 square. */
        fun tidy(p: List<Offset>): List<Offset>? = shapeOf(p)?.let { s ->
            val x = s.minOf { it.x }; val y = s.minOf { it.y }
            s.map { Offset(((it.x - x) * 1000).roundToInt().toFloat(), ((it.y - y) * 1000).roundToInt().toFloat()) }
        }

        fun parse(s: String?): Gestures? = s?.let {
            runCatching {
                val j = JSONObject(it); val d = j.getJSONArray("drawn"); val t = j.getJSONObject("touches")
                Gestures((0 until d.length()).map { i -> d.getJSONObject(i) }.mapNotNull { o ->
                    val a = o.getJSONArray("p"); val does = Doing.parse(o.getString("does")) ?: return@mapNotNull null
                    Drawn((0 until a.length() / 2).map { i -> Offset(a.getInt(2 * i).toFloat(), a.getInt(2 * i + 1).toFloat()) }, does)
                }, Touch.entries.mapNotNull { k -> if (t.has(k.name)) Doing.parse(t.getString(k.name))?.let { x -> k to x } else null }.toMap())
            }.getOrNull()
        }
    }
}

/** Down stroke then right stroke, each reasonably straight. */
fun isL(p: List<Offset>, minDown: Float, minRight: Float): Boolean {
    if (p.size < 6) return false
    val corner = p.indices.maxBy { p[it].y }
    val a = p.first(); val c = p[corner]; val e = p.last()
    val dy = c.y - a.y; val dx1 = abs(c.x - a.x)
    val dx = e.x - c.x; val dy2 = abs(e.y - c.y)
    return dy >= minDown && dx1 <= dy * 0.7f && dx >= minRight && dy2 <= dx * 0.8f
}
