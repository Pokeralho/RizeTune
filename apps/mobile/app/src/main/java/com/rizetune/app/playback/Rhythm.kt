package com.rizetune.app.playback

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.ln1p
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The rhythm of what is playing, for everything that moves with it. The same engine as apps/web/js/rhythm.js, where the
 * method is explained step by step: per-register jumps of the spectrum give the hits (kick, snare, hat); autocorrelation,
 * checked against those hits, the tempo; a cumulative score, the beats. Every result carries the time of its sound and is
 * let out by [tick] only when that moment is audible.
 *
 * No Android here: RhythmTest feeds it made-up songs. [push] runs on the audio thread and [tick] on the one that draws.
 */
class Rhythm(private val sampleRate: Int = 48_000) {
    // ---- what the visuals read, always at the audible moment
    val bands = FloatArray(BANDS)                 // 0..1, up at once, down softly
    val peaks = FloatArray(BANDS)
    var level = 0f; private set
    var energy = 0f; private set                  // loudness of the last seconds
    var bass = 0f; private set
    var mid = 0f; private set
    var high = 0f; private set
    var kick = 0f; private set                    // 1 on the hit, then falls
    var snare = 0f; private set
    var hat = 0f; private set
    var beat = 0f; private set
    var drop = 0f; private set                    // the lows are back after a thin passage
    var kicks = 0L; private set                   // how many so far
    var snares = 0L; private set
    var hats = 0L; private set
    var beats = 0L; private set
    var drops = 0L; private set
    var phase = 0f; private set                   // 0..1 inside the current beat
    var bar = 0; private set                      // 0..3
    var bpm = 0f; private set
    var locked = false; private set               // the tempo is certain
    /** Beats and the part of the current one: a clock for anything that should move in time. */
    val clock get() = beats + phase.toDouble()

    private class Beat(val t: Double, val period: Double, val sure: Double, val one: Boolean)
    private class Hit(val t: Double, val w: Double, val snare: Boolean)
    private class Frame { val v = FloatArray(BANDS); var t = 0.0; var kick = 0f; var snare = 0f; var hat = 0f; var drop = false; var beat: Beat? = null }

    /** Hits of one register: a jump that stands out from the last half second, at most one per [rest] seconds. */
    private class Hits(val k: Double, val floor: Double, val rest: Double) {
        private var mean = 0.0; private var dev = 0.02; private var top = 0.0; private var a = 0.0; private var b = 0.0; private var last = -9.0
        fun reset() { mean = 0.0; dev = 0.02; top = 0.0; a = 0.0; b = 0.0; last = -9.0 }
        fun step(v: Double, t: Double, dt: Double): Float {
            var hit = 0.0
            val over = b - mean
            top *= exp(-dt / 4)
            if (b >= a && b > v && over > k * dev && b > floor && over > top * 0.45 && t - last > rest) { top = max(top, over); hit = (over / top).coerceIn(0.0, 1.0).pow(0.7); last = t }
            val e = 1 - exp(-dt / 0.5)
            mean += (b - mean) * e; dev += (abs(b - mean) - dev) * e
            a = b; b = v
            return hit.toFloat()
        }
    }

    private class Fft(val n: Int) {
        private val c = FloatArray(n / 2) { cos(-2 * PI * it / n).toFloat() }
        private val s = FloatArray(n / 2) { sin(-2 * PI * it / n).toFloat() }
        private val rev = IntArray(n).also { r -> for (i in 1 until n) r[i] = (r[i shr 1] shr 1) or (if (i and 1 == 1) n shr 1 else 0) }
        private val win = FloatArray(n) { (0.5 - 0.5 * cos(2 * PI * it / n)).toFloat() }
        private val re = FloatArray(n); private val im = FloatArray(n); private val mag = FloatArray(n / 2)
        /** Magnitudes (a full-scale sine reads ~1) of the last n samples of a ring that ends at [w]. */
        fun of(ring: FloatArray, w: Int): FloatArray {
            val mask = ring.size - 1
            for (i in 0 until n) { re[rev[i]] = ring[(w - n + i) and mask] * win[i]; im[i] = 0f }
            var len = 2
            while (len <= n) {
                val half = len shr 1; val step = n / len; var i = 0
                while (i < n) {
                    for (k in 0 until half) {
                        val a = i + k; val b = a + half; val wc = c[k * step]; val ws = s[k * step]
                        val x = re[b] * wc - im[b] * ws; val y = re[b] * ws + im[b] * wc
                        re[b] = re[a] - x; im[b] = im[a] - y; re[a] += x; im[a] += y
                    }
                    i += len
                }
                len = len shl 1
            }
            for (i in 0 until n / 2) mag[i] = sqrt(re[i] * re[i] + im[i] * im[i]) * 4 / n
            return mag
        }
    }

    // ---- the audio thread's side
    private val lock = Any()
    private val dt = HOP.toDouble() / sampleRate
    private val ring = FloatArray(4096); private var w = 0; private var since = 0
    private val fft = Fft(N); private val fftBig = Fft(BIG)
    private val edge = DoubleArray(BANDS + 1).also { val lo = ln(35.0); val hi = ln(min(15000.0, sampleRate / 2.2)); for (i in it.indices) it[i] = exp(lo + (hi - lo) * i / BANDS) / (sampleRate.toDouble() / BIG) }
    private val prev = FloatArray(N / 2)
    private fun bin(f: Double) = max(1, round(f * N / sampleRate).toInt())
    private val c0 = bin(150.0); private val c1 = bin(2200.0); private val c2 = min(N / 2 - 1, bin(11000.0)); private val snareLo = bin(1200.0)
    private val kickHits = Hits(2.6, 0.1, 0.13); private val snareHits = Hits(3.0, 0.06, 0.13); private val hatHits = Hits(2.2, 0.04, 0.07)
    private val odf = DoubleArray(ODF); private val score = DoubleArray(ODF); private val x = DoubleArray(ODF); private val fut = DoubleArray(ODF)
    private var first = true; private var ref = 0.02; private var n = 0; private var odfMean = 0.0
    private var period = 0.0; private var cand = 0.0; private var candHits = 0; private var nextTempo = 0; private var nextAt = 0; private var sure = 0.0
    private var hits = ArrayDeque<Hit>(); private var anchor: Double? = null; private var astray = 0
    private val barScore = DoubleArray(4); private var barN = 0; private var one = 0
    private var lowFast = 0.0; private var lowSlow = 0.0; private var thin = 0.0
    // ---- shared
    private val pool = ArrayDeque<Frame>(); private val queue = ArrayDeque<Frame>()
    // ---- the drawing side
    private val grid = ArrayDeque<Beat>()
    private var cur: Beat? = null; private var lastBeat = -9.0

    init { forgetSong() }

    /** Another song: nothing heard before says anything about its tempo. What is on its way to the speakers stays. */
    fun forgetSong(keepTempo: Boolean = false) = synchronized(lock) {
        val p = period
        kickHits.reset(); snareHits.reset(); hatHits.reset()
        n = 0; odf.fill(0.0); score.fill(0.0); odfMean = 0.0
        period = 0.0; cand = 0.0; candHits = 0; nextTempo = round(2.2 / dt).toInt(); nextAt = 0; sure = 0.0
        hits.clear(); anchor = null; astray = 0; barScore.fill(0.0); barN = 0; one = 0
        lowFast = 0.0; lowSlow = 0.0; thin = 0.0
        if (keepTempo && p > 0) { period = p; sure = 0.3; nextAt = round(0.8 / dt).toInt() }
    }

    /** A jump in time (seek, stop): what was queued will never be heard. After a seek the tempo stays. */
    fun reset(keepTempo: Boolean = false) = synchronized(lock) {
        forgetSong(keepTempo)
        prev.fill(0f); first = true; ref = 0.02; since = 0
        pool.addAll(queue); queue.clear(); grid.clear(); cur = null; lastBeat = -9.0; phase = 0f; locked = false
    }

    // ---------------------------------------------------------------- listening
    /** One mono sample; [t] is the time (s) right after it. */
    fun push(s: Float, t: Double) {
        ring[w] = s; w = (w + 1) and 4095
        if (++since == HOP) { since = 0; synchronized(lock) { hop(t) } }
    }

    private fun hop(end: Double) {
        val f = pool.removeFirstOrNull() ?: Frame()
        val big = fftBig.of(ring, w)
        var top = 0f
        for (k in 0 until BANDS) {
            val a = max(1.0, edge[k]); val b = max(a, edge[k + 1]); val i0 = floor(a).toInt(); val i1 = max(i0 + 1, ceil(b).toInt())
            var m = 0f
            if (i1 - i0 < 2) m = big[i0] + (big[i0 + 1] - big[i0]) * ((a + b) / 2 - i0).toFloat() else for (i in i0 until i1) m = max(m, big[i])
            m *= (0.55 + 1.9 * (k.toDouble() / BANDS).pow(1.3) * 2).toFloat()
            f.v[k] = m; if (m > top) top = m
        }
        ref = max(max(top.toDouble(), ref * exp(-dt / 7)), 0.004)
        for (k in 0 until BANDS) f.v[k] = (1 + 20 * log10(f.v[k] / ref + 1e-7) / 45).coerceIn(0.0, 1.0).pow(1.5).toFloat()

        val mag = fft.of(ring, w); val g = (24 / ref).toFloat()
        var low = 0.0; var md = 0.0; var hi = 0.0; var sn = 0.0
        for (i in 1..c2) {
            val m = ln1p(mag[i] * g); val d = (m - prev[i]).toDouble(); prev[i] = m
            if (d <= 0 || first) continue
            if (i <= c0) low += d else if (i <= c1) { md += d; if (i > snareLo) sn += d } else hi += d
        }
        first = false
        low /= c0; md /= c1 - c0; hi /= c2 - c1; sn /= c1 - snareLo
        val t = end - N / 2.0 / sampleRate - LAG
        f.t = t; f.kick = kickHits.step(low, t, dt); f.hat = hatHits.step(hi, t, dt)
        f.snare = snareHits.step(min(sn, hi * 1.6), t, dt); f.beat = null; f.drop = false
        if (f.kick > 0 || f.snare > 0) { hits.addLast(Hit(t, (f.kick + f.snare).toDouble(), f.snare > 0)); while (hits.first().t < t - 8) hits.removeFirst() }

        var lows = 0.0; for (k in 0 until 9) lows += f.v[k]; lows /= 9
        lowFast += (lows - lowFast) * (1 - exp(-dt / 0.25)); lowSlow += (lows - lowSlow) * (1 - exp(-dt / 5))
        thin = if (lowFast < lowSlow * 0.62) thin + dt else max(0.0, thin - dt * 2)
        if (f.kick > 0 && thin > 1.2 && n > 6 / dt) { f.drop = true; thin = 0.0 }

        track(0.42 * low + 0.2 * md + 0.08 * hi + 0.6 * min(sn, hi * 1.6), t, f)
        queue.addLast(f)
        if (queue.size > 400) pool.addLast(queue.removeFirst())
    }

    private fun at(i: Int) = ((i % ODF) + ODF) % ODF

    private fun track(o: Double, t: Double, f: Frame) {
        val n = this.n++
        odfMean += (o - odfMean) * (if (n < 40) 0.2 else 0.012)
        val v = max(0.0, o - odfMean)
        odf[n % ODF] = v
        val pp = if (period > 0) period else 0.5 / dt
        var best = 0.0
        for (d in round(pp / 2).toInt()..min(n, round(pp * 2).toInt())) { val l = ln(d / pp) * 7; best = max(best, score[at(n - d)] * exp(-0.5 * l * l)) }
        var pull = 1.0
        anchor?.let { if (period > 0) { val q = (t - it) / (period * dt); val d = (q - round(q)) / 0.12; pull = 0.3 + 0.9 * exp(-0.5 * d * d) } }
        score[n % ODF] = v * 0.12 * pull + best * 0.88
        if (n >= nextTempo) { nextTempo = n + round(0.5 / dt).toInt(); tempo() }
        if (period <= 0) return
        if (nextAt == 0) nextAt = n + 1
        if (n < nextAt) return
        // half a beat after the last one: run the score ahead without new hits and take its best moment as the next beat
        val p = period; val len = round(p * 1.5).toInt(); val from = round(p / 2).toInt(); val past = round(p * 2).toInt()
        val near = DoubleArray(past + 1); for (d in from..past) { val l = ln(d / p) * 7; near[d] = exp(-0.5 * l * l) }
        var bi = 1; var bv = -1.0
        for (k in 1..len) {
            var m = 0.0
            for (d in from..past) m = max(m, (if (d < k) fut[k - d] else score[at(n + k - d)]) * near[d])
            fut[k] = m
            val z = (k - p / 2) / (p * 0.28); val e = m * exp(-0.5 * z * z)
            if (k <= p * 1.05 && e > bv) { bv = e; bi = k }
        }
        val y0 = if (bi > 1) fut[bi - 1] else 0.0; val y1 = fut[bi]; val y2 = fut[bi + 1]; val den = y0 - 2 * y1 + y2
        val frac = if (bi > 1 && den < 0) (0.5 * (y0 - y2) / den).coerceIn(-0.5, 0.5) else 0.0
        val back = round(p / 2).toInt(); var w = 0.0
        for (k in -3..3) w = max(w, odf[at(n - back + k)])
        // a snare marks the 2 and the 4, however loud it is
        val was = t - back * dt
        if (hits.any { it.snare && abs(it.t - was) < 0.06 }) w *= 0.3
        val b = barN++ % 4
        barScore[b] = barScore[b] * 0.85 + w
        var top = 0; for (k in 1..3) if (barScore[k] > barScore[top]) top = k
        if (barScore[one] * 1.15 < barScore[top]) one = top // only a clear winner takes the place
        val next = Beat(t + (bi + frac) * dt, p * dt, sure, (b + 1) % 4 == one)
        f.beat = next
        nextAt = n + bi + max(1, round(p / 2).toInt())
        anchor?.let {
            val per = p * dt; val q = (next.t - it) / per; val d = q - round(q)
            if (abs(d) > 0.2) { if (++astray >= 2) { nextAt += round((if (d > 0) 1 - d else -d) * p).toInt(); astray = 0; lean(n, t, per, it) } } else astray = 0
        }
    }

    /** Rewrite the memory of the score so that it peaks on the beats of the anchor. */
    private fun lean(n: Int, t: Double, per: Double, anchor: Double) {
        val len = round(period * 2).toInt() + 1; var top = 0.0
        for (k in 0 until len) top = max(top, score[at(n - k)])
        for (k in 0 until len) { val q = (t - k * dt - anchor) / per; val d = (q - round(q)) / 0.07; score[at(n - k)] = top * exp(-0.5 * d * d) }
    }

    /** How well a beat of length [p] (s) explains the last hits, −1..1, and where its beats fall. */
    private fun fits(p: Double): Pair<Double, Double?> {
        val now = hits.lastOrNull()?.t ?: 0.0; val list = hits.filter { it.t > now - max(8 * p, 5.0) }
        if (list.size < 4) return 0.0 to null
        var best = 0.0; var phase: Double? = null
        for (a in list) {
            var sum = 0.0; var w = 0.0; var off = 0.0; var ow = 0.0
            for (h in list) {
                val q = (h.t - a.t) / p; val d = q - round(q); val e = abs(d)
                sum += h.w * (if (h.snare) (if (e < 0.11) 1.0 else if (e > 0.39) -0.5 else -0.9) else if (e < 0.11) 0.6 else if (e > 0.39) 0.0 else -0.35); w += h.w
                if (e < 0.11) { off += d * h.w; ow += h.w }
            }
            anchor?.let { val q = (a.t - it) / p; if (abs(q - round(q)) < 0.12) sum += 0.15 * w }
            if (phase == null || sum / w > best) { best = sum / w; phase = a.t + off / ow * p }
        }
        return best to phase
    }

    private fun tempo() {
        val L = min(min(n, round(6.5 / dt).toInt()), ODF)
        var e0 = 0.0
        for (i in 0 until L) { x[i] = odf[at(n - L + i)]; e0 += x[i] * x[i] }
        if (e0 < 1e-4) { sure *= 0.7; return }
        val lo = floor(60.0 / 200 / dt).toInt(); val hi = min(ceil(60.0 / 60 / dt).toInt(), floor(L / 2.2).toInt()); val top = min(hi * 4 + 4, floor(L * 0.8).toInt())
        val r = DoubleArray(top + 6)
        for (l in lo - 1..top) { var s = 0.0; for (i in l until L) s += x[i] * x[i - l]; r[l] = s / (L - l) }
        val s = DoubleArray(hi + 2)
        for (l in lo..hi) {
            var num = r[l] * 0.5; var den = 0.5
            for ((m, w) in COMB) { val c = m * l; if (c + 2 > top) break; var q = 0.0; for (k in -2..2) q = max(q, r[c + k]); num += q * w; den += w }
            val oct = log2(60 / (l * dt) / 118) / 0.62
            var k = num / den * exp(-0.5 * oct * oct)
            if (period > 0) { val z = log2(l / period) / 0.06; k *= 1 + 0.35 * exp(-0.5 * z * z) }
            s[l] = k
        }
        fun fine(l: Int): Double {
            var p = l.toDouble()
            for ((m, _) in COMB) {
                val c = round(p * m).toInt(); if (c + 3 > top) break
                var q = c; for (k in -2..2) if (r[c + k] > r[q]) q = c + k
                val y0 = r[q - 1]; val y1 = r[q]; val y2 = r[q + 1]; val den = y0 - 2 * y1 + y2
                val v = (q + (if (den < 0) (0.5 * (y0 - y2) / den).coerceIn(-0.5, 0.5) else 0.0)) / m
                if (abs(v / p - 1) < 0.06) p = v
            }
            return p
        }
        var best = 0; var bs = 0.0; var p = 0.0; var where: Double? = null
        for (l in (lo..hi).filter { s[it] > 0 && s[it] >= s[it - 1] && s[it] >= s[it + 1] }.sortedByDescending { s[it] }.take(8)) {
            val q = fine(l); val (fit, ph) = fits(q * dt); val v = s[l] * exp(1.6 * fit)
            if (v > bs) { bs = v; best = l; p = q; where = ph }
        }
        if (best == 0) return
        var rep = r[best]
        for (m in intArrayOf(2, 4)) for (k in -2..2) if (best * m + k <= top) rep = max(rep, r[best * m + k])
        sure += ((rep / (e0 / L) * 2.2 - 0.25).coerceIn(0.0, 1.0) - sure) * 0.4
        anchor = where
        if (period <= 0) period = p
        else if (abs(p / period - 1) < 0.04) { period += (p - period) * 0.4; candHits = 0 }
        else if (cand > 0 && abs(p / cand - 1) < 0.04) { if (++candHits >= 3) { period = p; candHits = 0 } }
        else { cand = p; candHits = 1 }
    }

    // ---------------------------------------------------------------- showing
    /** Move to the audible moment [now] (same clock as [push]), [dt] seconds after the last frame. `null`: not known yet. */
    fun tick(now: Double?, dt: Float, playing: Boolean = true) = synchronized(lock) {
        kick *= exp(-dt * 7); snare *= exp(-dt * 8); hat *= exp(-dt * 14); beat *= exp(-dt * 5.5f); drop *= exp(-dt * 0.9f)
        var f: Frame? = null
        while (playing && now != null && queue.isNotEmpty() && queue.first().t <= now) {
            f?.let { pool.addLast(it) }
            f = queue.removeFirst()
            val late = max(0.0, now - f.t).toFloat()
            if (f.kick > 0) { kick = max(kick, f.kick * exp(-late * 7)); kicks++ }
            if (f.snare > 0) { snare = max(snare, f.snare * exp(-late * 8)); snares++ }
            if (f.hat > 0) { hat = max(hat, f.hat * exp(-late * 14)); hats++ }
            if (f.drop) { drop = 1f; drops++ }
            f.beat?.let { grid.addLast(it) }
        }
        val down = 1 - exp(-dt * (if (playing) 9f else 5f)); val up = 1 - exp(-dt * 60)
        for (k in 0 until BANDS) {
            val v = f?.v?.get(k) ?: if (playing) bands[k] else 0f
            bands[k] += (v - bands[k]) * (if (v > bands[k]) up else down)
            peaks[k] = max(bands[k], peaks[k] - dt * 0.4f)
        }
        f?.let { pool.addLast(it) }
        level = mean(0, BANDS); bass = mean(0, 10); mid = mean(14, 30); high = mean(34, BANDS)
        energy += (level - energy) * (1 - exp(-dt * 0.9f))
        if (!playing || now == null) return@synchronized
        while (grid.isNotEmpty() && grid.first().t <= now) {
            val b = grid.removeFirst()
            if (now - b.t > 1) continue
            cur = b; lastBeat = b.t; beats++; bar = if (b.one) 0 else (bar + 1) % 4
            locked = b.sure > 0.12; bpm = (60 / b.period).toFloat()
            if (locked) beat = exp(-(now - b.t) * 5.5).toFloat()
        }
        val c = cur
        if (c != null && now - lastBeat < 2) {
            val next = grid.firstOrNull()?.t ?: (lastBeat + c.period)
            phase = ((now - lastBeat) / max(0.1, next - lastBeat)).coerceIn(0.0, 0.999).toFloat()
        } else locked = false
    }
    private fun mean(a: Int, b: Int): Float { var s = 0f; for (i in a until b) s += bands[i]; return s / (b - a) }

    companion object {
        const val BANDS = 48
        private const val N = 1024
        private const val BIG = 2048
        private const val HOP = 512
        private const val LAG = 0.0065
        private const val ODF = 768
        private val COMB = arrayOf(2 to 1.2, 4 to 2.0)
    }
}
