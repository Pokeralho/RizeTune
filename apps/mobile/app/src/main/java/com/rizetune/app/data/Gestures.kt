package com.rizetune.app.data

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import com.rizetune.app.App
import com.rizetune.app.ui.ProfileStore
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Two-finger letters → people. Each member binds a letter (or a shape they drew themselves) to a friend:
 * draw it anywhere in the app and the song playing goes to that person's chat.
 *
 * Recognition: template matching on the resampled, centred, uniformly scaled stroke (a $1-style recognizer without
 * rotation, since an M turned sideways is not an M). Only the bound gestures compete, which keeps it sharp —
 * in simulation ~99% hits on bound letters and <1% false triggers from other letters or scribbles at 0.17.
 */
object Gestures {
    private const val N = 48
    private const val THRESHOLD = 0.17f

    /** gesture key ("P", "L", "custom1") → user id */
    val bindings = mutableStateOf<Map<String, Int>>(emptyMap())
    /** user-drawn shapes, normalized */
    val custom = mutableStateOf<Map<String, List<Offset>>>(emptyMap())

    // ---------------------------------------------------------------- letter templates (unit box, y down, natural single stroke)
    private fun arc(cx: Float, cy: Float, rx: Float, ry: Float, a0: Float, a1: Float, n: Int = 10) =
        (0..n).map { i -> val a = (a0 + (a1 - a0) * i / n) * PI.toFloat() / 180f; Offset(cx + rx * cos(a), cy + ry * sin(a)) }
    private fun p(vararg xy: Float) = xy.toList().chunked(2).map { Offset(it[0], it[1]) }

    val LETTERS: Map<String, List<Offset>> = linkedMapOf(
        "A" to p(0f, 1f, .5f, 0f, 1f, 1f),
        "B" to p(0f, 1f, 0f, 0f, .55f, 0f) + arc(.55f, .24f, .25f, .24f, -90f, 90f, 6).drop(1) + arc(.55f, .74f, .3f, .26f, -90f, 90f, 6).drop(1) + p(0f, 1f),
        "C" to arc(.5f, .5f, .5f, .5f, -40f, -320f, 14),
        "D" to p(0f, 1f, 0f, 0f, .4f, 0f) + arc(.4f, .5f, .6f, .5f, -90f, 90f).drop(1) + p(0f, 1f),
        "E" to arc(.5f, .26f, .45f, .26f, -30f, -270f, 8) + arc(.5f, .74f, .5f, .26f, -90f, -330f, 8).drop(1),
        "F" to p(1f, 0f, 0f, 0f, 0f, 1f),
        "G" to arc(.5f, .5f, .5f, .5f, -40f, -360f, 14) + p(.55f, .5f),
        "H" to p(0f, 0f, 0f, 1f, 0f, .5f, 1f, .5f, 1f, 0f, 1f, 1f),
        "I" to p(.5f, 0f, .5f, 1f),
        "J" to p(1f, 0f, 1f, .7f) + arc(.5f, .7f, .5f, .3f, 0f, 180f, 8).drop(1),
        "K" to p(1f, 0f, 0f, .5f, 1f, 1f),
        "L" to p(0f, 0f, 0f, 1f, .75f, 1f),
        "M" to p(0f, 1f, 0f, 0f, .5f, .6f, 1f, 0f, 1f, 1f),
        "N" to p(0f, 1f, 0f, 0f, 1f, 1f, 1f, 0f),
        "O" to arc(.5f, .5f, .5f, .5f, -90f, -450f, 16),
        "P" to p(0f, 1f, 0f, 0f, .5f, 0f) + arc(.5f, .25f, .3f, .25f, -90f, 90f, 8).drop(1) + p(0f, .5f),
        "Q" to arc(.5f, .45f, .5f, .45f, -90f, -450f, 16) + p(1f, 1f),
        "R" to p(0f, 1f, 0f, 0f, .5f, 0f) + arc(.5f, .25f, .3f, .25f, -90f, 90f, 8).drop(1) + p(0f, .5f, .85f, 1f),
        "S" to arc(.5f, .25f, .45f, .25f, -20f, -270f, 8) + arc(.5f, .75f, .45f, .25f, -90f, 160f, 8).drop(1),
        "T" to p(0f, 0f, 1f, 0f, .5f, 0f, .5f, 1f),
        "U" to p(0f, 0f, 0f, .6f) + arc(.5f, .6f, .5f, .4f, 180f, 0f, 8).drop(1) + p(1f, 0f),
        "V" to p(0f, 0f, .5f, 1f, 1f, 0f),
        "W" to p(0f, 0f, .25f, 1f, .5f, .35f, .75f, 1f, 1f, 0f),
        "X" to p(0f, 0f, 1f, 1f, 0f, 1f, 1f, 0f),
        "Y" to p(0f, 0f, .5f, .5f, 1f, 0f, .5f, .5f, .5f, 1f),
        "Z" to p(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f),
    )
    private val normLetters by lazy { LETTERS.mapValues { normalize(it.value) } }

    fun shape(key: String): List<Offset>? = LETTERS[key] ?: custom.value[key]

    // ---------------------------------------------------------------- geometry
    private fun length(p: List<Offset>) = (1 until p.size).sumOf { (p[it] - p[it - 1]).getDistance().toDouble() }.toFloat()

    private fun resample(src: List<Offset>, n: Int = N): List<Offset> {
        val step = length(src) / (n - 1); if (step <= 0f) return List(n) { src.first() }
        val pts = src.toMutableList(); val out = mutableListOf(pts[0]); var acc = 0f; var i = 1
        while (i < pts.size) {
            val d = (pts[i] - pts[i - 1]).getDistance()
            if (d > 0f && acc + d >= step) {
                val t = (step - acc) / d; val q = pts[i - 1] + (pts[i] - pts[i - 1]) * t
                out.add(q); pts.add(i, q); acc = 0f
            } else acc += d
            i++
        }
        while (out.size < n) out.add(pts.last())
        return out.take(n)
    }

    /** Finger jitter adds fake path length on slow curves (B, D, P, Q, R); drop micro-moves (< 4 % of the size) and smooth lightly. */
    private fun clean(src: List<Offset>): List<Offset> {
        if (src.size < 3) return src
        var x0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        src.forEach { x0 = min(x0, it.x); x1 = max(x1, it.x); y0 = min(y0, it.y); y1 = max(y1, it.y) }
        val minStep = max(x1 - x0, y1 - y0) * 0.04f
        val keep = mutableListOf(src.first())
        for (q in src.drop(1)) if ((q - keep.last()).getDistance() >= minStep) keep += q
        if (keep.last() != src.last()) keep += src.last()
        if (keep.size < 3) return keep
        return listOf(keep.first()) + (1 until keep.size - 1).map { (keep[it - 1] + keep[it] * 2f + keep[it + 1]) / 4f } + keep.last()
    }

    fun normalize(src: List<Offset>): List<Offset> {
        val r = resample(src)
        var x0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        r.forEach { x0 = min(x0, it.x); x1 = max(x1, it.x); y0 = min(y0, it.y); y1 = max(y1, it.y) }
        val s = max(x1 - x0, y1 - y0).takeIf { it > 0f } ?: 1f
        val c = Offset(r.sumOf { it.x.toDouble() }.toFloat() / r.size, r.sumOf { it.y.toDouble() }.toFloat() / r.size)
        return r.map { (it - c) / s }
    }

    private fun distance(a: List<Offset>, b: List<Offset>): Float {
        fun d(bb: List<Offset>) = a.indices.sumOf { hypot((a[it].x - bb[it].x).toDouble(), (a[it].y - bb[it].y).toDouble()) }.toFloat() / a.size
        return min(d(b), d(b.asReversed()))
    }

    /** Best bound gesture for this stroke, or null when nothing is close enough. */
    fun match(stroke: List<Offset>, keys: Collection<String> = bindings.value.keys): Pair<String, Float>? {
        if (stroke.size < 6 || keys.isEmpty()) return null
        val q = normalize(clean(stroke))
        return keys.mapNotNull { k -> (normLetters[k] ?: custom.value[k]?.let { normalize(clean(it)) })?.let { k to distance(q, it) } }
            .minByOrNull { it.second }?.takeIf { it.second < THRESHOLD }
    }

    /** The default L (to whoever you talk to most) when nothing is bound to L. */
    fun isPlainL(stroke: List<Offset>) = match(stroke, listOf("L")) != null

    // ---------------------------------------------------------------- persistence (profile prefs on the server, so every device agrees)
    fun loadFrom(prefs: JSONObject) {
        prefs.optJSONObject("gestures")?.let { g -> bindings.value = g.keys().asSequence().associateWith { g.getInt(it) } }
        prefs.optJSONObject("gestureShapes")?.let { g ->
            custom.value = g.keys().asSequence().associateWith { k -> val a = g.getJSONArray(k); (0 until a.length() / 2).map { Offset(a.getDouble(it * 2).toFloat(), a.getDouble(it * 2 + 1).toFloat()) } }
        }
        App.instance.getSharedPreferences("gestures", 0).edit().putString("prefs", prefs.toString()).apply()
    }

    /** Sign-out: bindings point at the previous account's people. */
    fun reset() {
        bindings.value = emptyMap(); custom.value = emptyMap()
        App.instance.getSharedPreferences("gestures", 0).edit().clear().apply()
    }

    fun loadCached() = runCatching { App.instance.getSharedPreferences("gestures", 0).getString("prefs", null)?.let { loadFrom(JSONObject(it)) } }

    suspend fun bind(key: String, userId: Int?, drawn: List<Offset>? = null) {
        val b = bindings.value.filterValues { it != userId }.toMutableMap()   // one gesture per person
        if (userId == null) b.remove(key) else b[key] = userId
        val c = custom.value.toMutableMap()
        if (drawn != null) c[key] = normalize(drawn).let { n -> (0 until n.size step 2).map { n[it] } }   // 24 points is plenty to store
        c.keys.retainAll(b.keys)
        bindings.value = b; custom.value = c
        val shapes = JSONObject(); c.forEach { (k, v) -> shapes.put(k, JSONArray().apply { v.forEach { o -> put(round(o.x)); put(round(o.y)) } }) }
        ProfileStore.save(prefs = JSONObject().put("gestures", JSONObject(b as Map<*, *>)).put("gestureShapes", shapes))
    }
    private fun round(f: Float) = kotlin.math.round(f * 1000) / 1000.0

    fun keyFor(userId: Int) = bindings.value.entries.firstOrNull { it.value == userId }?.key
    fun nextCustomKey() = (1..99).map { "custom$it" }.first { it !in bindings.value }
}
