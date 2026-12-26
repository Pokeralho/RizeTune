package com.rizetune.app.data

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

// Lyrics on the time of the audio that plays, by listening to it. Timed lyrics come from somebody else's copy of the song:
// about one in six is off by more than half a second even when the length agrees. A small network (assets/voice.bin) says
// for every 40 ms how likely it is that somebody sings and that a line starts; the lyrics then slide to where their lines
// and pauses fit the voice best. When no place stands out, nothing moves. The web has the same rules in local/hear.js,
// where every step is explained; change both. Ear.kt gets the sound here.

const val HEAR_RATE = 11025
private const val N = 1024; private const val HOP = 441; private const val BANDS = 30; private const val F = BANDS * 3
private const val FPS = HEAR_RATE.toDouble() / HOP
private const val REACH = 30
private val NEAR_FRAMES = arrayOf(0 to 0, -2 to -1, 1 to 2, -8 to -3, 3 to 8, -30 to -9, 9 to 30)

/** What was heard, per frame, as log-odds: somebody sings, a line starts. */
class Heard(val voice: FloatArray, val start: FloatArray, val secs: Double = voice.size / FPS)

class VoiceNet(bytes: ByteArray) {
    class Layer(val ni: Int, val no: Int, val bias: FloatArray, val w: FloatArray)
    val layers: List<Layer>
    init {
        val d = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN); val sizes = List(4) { d.short.toInt() and 0xffff }
        layers = List(3) { l ->
            val ni = sizes[l]; val no = sizes[l + 1]; val scale = FloatArray(no) { d.float }; val bias = FloatArray(no) { d.float }
            Layer(ni, no, bias, FloatArray(ni * no).also { w -> for (o in 0 until no) for (i in 0 until ni) w[o * ni + i] = d.get() * scale[o] })
        }
    }
}

private class Band(val k: Int, val w: FloatArray)
private object Kit {
    val cos = FloatArray(N / 2) { cos(2 * PI * it / N).toFloat() }; val sin = FloatArray(N / 2) { -sin(2 * PI * it / N).toFloat() }
    val rev = IntArray(N) { Integer.reverse(it) ushr 22 }; val win = FloatArray(N) { (0.5 - 0.5 * cos(2 * PI * it / (N - 1))).toFloat() }
    val bands: List<Band>
    init {
        fun mel(f: Double) = 2595 * log10(1 + f / 700)
        fun hz(m: Double) = 700 * (10.0.pow(m / 2595) - 1)
        val lo = mel(80.0); val hi = mel(5400.0); val edge = List(BANDS + 2) { hz(lo + (hi - lo) * it / (BANDS + 1)) }
        bands = List(BANDS) { b ->
            var first = -1; val w = mutableListOf<Double>()
            for (k in 0..N / 2) { val f = k.toDouble() * HEAR_RATE / N; val v = min((f - edge[b]) / (edge[b + 1] - edge[b]), (edge[b + 2] - f) / (edge[b + 2] - edge[b + 1])); if (v > 0) { if (first < 0) first = k; w += v } }
            val sum = w.sum() + 1e-9; Band(max(0, first), FloatArray(w.size) { (w[it] / sum).toFloat() })
        }
    }
}

/** Loudness per band of the middle and of the sides (a singer is in the middle), 25 times a second, normalised over the song. */
private fun listen(left: FloatArray, right: FloatArray, size: Int, alive: () -> Unit): FloatArray {
    val n = if (size < N) 0 else 1 + (size - N) / HOP; val x = FloatArray(n * F)
    val re = FloatArray(N); val im = FloatArray(N); val mid = FloatArray(N / 2 + 1); val side = FloatArray(N / 2 + 1); val co = Kit.cos; val si = Kit.sin
    for (t in 0 until n) {
        if (t % 256 == 0) alive()
        for (i in 0 until N) { val a = left[t * HOP + i]; val b = right[t * HOP + i]; val j = Kit.rev[i]; re[j] = (a + b) / 2 * Kit.win[i]; im[j] = (a - b) / 2 * Kit.win[i] }
        var len = 2
        while (len <= N) {
            val half = len shr 1; val step = N / len; var i = 0
            while (i < N) {
                for (k in 0 until half) { val a = i + k; val b = a + half; val c = co[k * step]; val s = si[k * step]; val u = re[b] * c - im[b] * s; val v = re[b] * s + im[b] * c; re[b] = re[a] - u; im[b] = im[a] - v; re[a] += u; im[a] += v }
                i += len
            }
            len = len shl 1
        }
        for (k in 0..N / 2) { val j = (N - k) and (N - 1); val a = re[k] + re[j]; val b = im[k] - im[j]; val c = im[k] + im[j]; val d = re[j] - re[k]; mid[k] = sqrt(a * a + b * b) / 2; side[k] = sqrt(c * c + d * d) / 2 }
        for (q in 0 until BANDS) { val b = Kit.bands[q]; var m = 0f; var s = 0f; for (i in b.w.indices) { m += mid[b.k + i] * b.w[i]; s += side[b.k + i] * b.w[i] }; x[t * F + q] = ln(m + 1e-3f); x[t * F + BANDS + q] = ln(s + 1e-3f) }
    }
    for (q in 0 until 2 * BANDS) {
        var m = 0.0; for (t in 0 until n) m += x[t * F + q]; m /= max(1, n)
        var v = 0.0; for (t in 0 until n) v += (x[t * F + q] - m).let { it * it }; val d = sqrt(v / max(1, n)) + 0.3
        for (t in 0 until n) { val o = t * F; val raw = x[o + q]; if (q < BANDS) x[o + 2 * BANDS + q] += raw else x[o + BANDS + q] -= raw; x[o + q] = ((raw - m) / d).toFloat() }
    }
    for (t in 0 until n) for (q in 2 * BANDS until F) x[t * F + q] = x[t * F + q].coerceIn(0f, 6f) / 3 - 1
    return x
}

/** [alive] is called now and then, to stop when nobody waits for the answer any more. */
fun hearVoice(net: VoiceNet, left: FloatArray, right: FloatArray, size: Int = left.size, alive: () -> Unit = {}): Heard {
    val x = listen(left, right, size, alive); val n = x.size / F; val voice = FloatArray(n); val start = FloatArray(n); val (a, b, c) = net.layers
    val sum = DoubleArray((n + 1) * F); for (t in 0 until n) for (q in 0 until F) sum[(t + 1) * F + q] = sum[t * F + q] + x[t * F + q]
    val inp = FloatArray(a.ni); val h = FloatArray(a.no); val g = FloatArray(b.no)
    fun layer(l: VoiceNet.Layer, from: FloatArray, to: FloatArray) { val w = l.w; val ni = l.ni; for (o in 0 until l.no) { var s = l.bias[o]; val p = o * ni; for (i in 0 until ni) s += w[p + i] * from[i]; to[o] = if (s > 0) s else 0f } }
    for (t in 0 until n) {
        if (t % 256 == 0) alive()
        for (k in NEAR_FRAMES.indices) {
            val lo = (t + NEAR_FRAMES[k].first).coerceIn(0, n); val hi = (t + NEAR_FRAMES[k].second + 1).coerceIn(0, n); val d = 1.0 / max(1, hi - lo)
            for (q in 0 until F) inp[k * F + q] = ((sum[hi * F + q] - sum[lo * F + q]) * d).toFloat()
        }
        layer(a, inp, h); layer(b, h, g)
        for (o in 0..1) { var s = c.bias[o]; for (i in 0 until c.ni) s += c.w[o * c.ni + i] * g[i]; if (o == 0) voice[t] = s else start[t] = s }
    }
    return Heard(voice, start, size.toDouble() / HEAR_RATE)
}

// ---------------------------------------------------------------- the lyrics
private class Sung(val i: Int, val t: Double, val e: Double)
private fun sungLines(lines: List<LyricLine>) = lines.mapIndexedNotNull { i, l ->
    if (l.text.none { it.isLetterOrDigit() }) null else { val t = l.t / 1000.0; val next = lines.getOrNull(i + 1)?.let { it.t / 1000.0 } ?: (t + 5); Sung(i, t, min(next, t + max(1.2, 0.6 + 0.09 * l.text.length))) }
}
private val D = (REACH * FPS).roundToInt(); private val K = 2 * D + 1

/** For each line, how well every slide (−REACH … REACH, 40 ms apart) puts it on the voice. */
private fun fits(h: Heard, sung: List<Sung>): List<FloatArray> {
    val n = h.voice.size; val v = FloatArray(n) { h.voice[it].coerceIn(-3f, 3f) }; val s = FloatArray(n) { h.start[it].coerceIn(-6f, 2f) }
    val mv = v.average(); val ms = s.average()
    val sv = sqrt(v.sumOf { (it - mv) * (it - mv) } / n).let { if (it > 0) it else 1.0 }; val ss = sqrt(s.sumOf { (it - ms) * (it - ms) } / n).let { if (it > 0) it else 1.0 }
    val sum = DoubleArray(n + 1); for (t in 0 until n) sum[t + 1] = sum[t] + (v[t] - mv) / sv
    val len = sung.sumOf { (it.e - it.t) * FPS }; val wv = 1 / sqrt(len * max(0.05, 1 - len / n)); val ws = 2 / sqrt(sung.size.toDouble())
    return sung.map { l ->
        val a = (l.t * FPS).roundToInt(); val b = (l.e * FPS).roundToInt()
        FloatArray(K) { k -> val p = a + k - D; val q = b + k - D; (wv * (sum[q.coerceIn(0, n)] - sum[p.coerceIn(0, n)]) + ws * (if (p in 0 until n) (s[p] - ms) / ss else -1.0)).toFloat() }
    }
}
private class Slide(val by: Double, val top: Float, val lead: Float)
private fun slide(rows: List<FloatArray>, from: Int, to: Int): Slide {
    val all = FloatArray(K); for (r in rows) for (k in 0 until K) all[k] += r[k]
    var at = from; for (k in from..to) if (all[k] > all[at]) at = k
    var next = -1e9f; for (k in from..to) if (abs(k - at) > 40 && all[k] > next) next = all[k]
    val a = all.getOrElse(at - 1) { 0f }; val b = all[at]; val c = all.getOrElse(at + 1) { 0f }; val bend = a - 2 * b + c
    return Slide((at - D + (if (bend < 0) (0.5 * (a - c) / bend).coerceIn(-0.5, 0.5) else 0.0)) / FPS, b, b - next)
}
private const val SURE = 8f     // no lyrics of another song reached this lead in 99 % of the tries
private const val LIKELY = 4.5f // enough when the slide is also what the two lengths suggest
private const val STILL = 200L  // ms: closer than this the lyrics' own times are as good

/** Where the lyrics have to move, and how far that is above any other place. [text]: the lyrics with new times instead. */
class Placed(val steps: List<CutStep>, val lead: Float, val text: String? = null)

/**
 * Where these lyrics have to move to follow the voice, or null when the sound doesn't tell. [own]: the length (s) they were
 * made for, 0 = unknown; [said]: the stretches the captions gave, which are then only fine-tuned.
 */
fun placeLyrics(heard: Heard, lines: List<LyricLine>, own: Double = 0.0, said: List<CutStep> = emptyList()): Placed? {
    val sung = sungLines(lines); if (sung.size < 6 || heard.voice.size < FPS * 30) return null
    val rows = fits(heard, sung); fun at(s: Double) = ((s * FPS).roundToInt() + D).coerceIn(1, K - 2)
    if (said.size > 1) return Placed(said.mapIndexed { i, step ->
        val part = rows.filterIndexed { r, _ -> lines[sung[r].i].t.let { it >= step.from && it < (said.getOrNull(i + 1)?.from ?: Long.MAX_VALUE) } }
        if (part.size < 5) return@mapIndexed step
        val by = step.by / 1000.0; val s = slide(part, at(by - 1), at(by + 1)); val now = part.sumOf { it[at(by)].toDouble() }
        if (abs(s.by - by) > 0.95 || s.top - now < 1) step else CutStep(step.from, (s.by * 1000).roundToLong())
    }, SURE)
    val best = slide(rows, 1, K - 2); val extra = if (own > 0) heard.secs - own else null
    val fair = extra != null && best.by > min(0.0, extra) - 1.5 && best.by < max(0.0, extra) + 1.5
    if (best.lead < SURE && !(best.lead >= LIKELY && fair)) return null
    val ms = (best.by * 1000).roundToLong()
    return Placed(if (abs(ms) < STILL) emptyList() else listOf(CutStep(0, ms)), best.lead)
}
