package com.rizetune.app.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Live spectrum straight from the player's PCM (TeeAudioProcessor) — no RECORD_AUDIO permission needed.
 *
 * ExoPlayer hands PCM to the sink a few hundred ms before it is audible. Every analysed hop is tagged with its
 * media timestamp (from the sink's input buffers, see [SyncedSink]) and released by [tick] only when the sink's
 * own audible position reaches it — the visuals land exactly on the sound, through pauses, seeks and speed changes.
 *
 * Rhythm: a spectral-flux onset envelope (kick-weighted) feeds an autocorrelation tempo estimate and a
 * phase-locked beat grid. [beats] / [phase] tick on that grid, so dances stay on tempo even when a kick is
 * soft or missing, and snap back onto the real kicks within a couple of beats.
 */
@OptIn(UnstableApi::class)
object Spectrum : TeeAudioProcessor.AudioBufferSink {
    const val BANDS = 48
    private const val N = 1024
    private const val HOP = 512

    // ---- render-side state (main thread): read by the visualizers
    val bands = FloatArray(BANDS)          // 0..1, smoothed (fast attack, soft decay)
    val peaks = FloatArray(BANDS)          // falling peak markers
    var level = 0f; private set            // overall loudness 0..1
    var bass = 0f; private set             // low-end energy 0..1
    var mid = 0f; private set
    var high = 0f; private set
    var beat = 0f; private set             // 1 on a detected kick, decays
    var beats = 0L; private set            // kick counter (drives deterministic choreography)
    var energy = 0f; private set           // slow-moving loudness (sections: calm ↔ heavy)
    var sinceBeat = 9f; private set        // seconds since the last kick
    var bpm = 120f; private set            // tempo (autocorrelation of the onset envelope, folded to 80..160)
    var phase = 0f; private set            // 0..1 position inside the current beat (continuous)
    /** beats + phase: a continuous musical clock for tempo-locked animation. */
    val beatClock get() = beats + phase
    var locked = false; private set        // a tempo has been estimated

    // ---- audible clock, written by the sink on the playback thread
    @Volatile var pendingPtsUs = Long.MIN_VALUE      // media time of the buffer being fed to the processors
    @Volatile var audibleUs = Long.MIN_VALUE         // sink's audible position
    @Volatile var audibleAtNs = 0L
    @Volatile var speed = 1f

    // ---- audio-side state (audio thread)
    private var channels = 2
    private var encoding = C.ENCODING_PCM_16BIT
    @Volatile private var sampleRate = 44_100
    private val ring = FloatArray(N)
    private var w = 0                      // ring write index
    private var sinceHop = 0
    private val re = FloatArray(N); private val im = FloatArray(N)
    private val window = FloatArray(N) { (0.5 - 0.5 * cos(2 * PI * it / (N - 1))).toFloat() }
    private val twr = FloatArray(N / 2) { cos(-2 * PI * it / N).toFloat() }
    private val twi = FloatArray(N / 2) { sin(-2 * PI * it / N).toFloat() }
    private val lo = IntArray(BANDS) { k -> (2 * 1.13.pow(k.toDouble())).toInt().coerceIn(1, N / 2 - 1) }
    private val hi = IntArray(BANDS) { k -> (2 * 1.13.pow(k + 1.0)).toInt().coerceIn(lo[k] + 1, N / 2) }
    private const val FLUX_BINS = 190                    // up to ~8 kHz
    private val prevMag = FloatArray(FLUX_BINS)
    private var lastPts = Long.MIN_VALUE
    private var baseUs = Long.MIN_VALUE
    private var baseCount = 0L

    // ---- jitter buffer between the two
    private class Frame(val v: FloatArray = FloatArray(BANDS)) { var at = 0L; var mediaUs = Long.MIN_VALUE; var onset = 0f }
    private val pool = ArrayDeque<Frame>()
    private val queue = ArrayDeque<Frame>()
    private val lock = Any()
    private var nextAt = 0L
    private var lastTick = 0L
    private var bassAvg = 0f

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        channels = max(1, channelCount); this.encoding = encoding; sampleRate = max(8000, sampleRateHz)
        w = 0; sinceHop = 0
        lastPts = Long.MIN_VALUE; baseUs = Long.MIN_VALUE; baseCount = 0; prevMag.fill(0f)
        synchronized(lock) { pool.addAll(queue); queue.clear(); nextAt = 0L }
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        val b = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val float = encoding == C.ENCODING_PCM_FLOAT
        val frameBytes = channels * (if (float) 4 else 2)
        val pts = pendingPtsUs
        if (pts != lastPts) { lastPts = pts; baseUs = pts; baseCount = 0 }
        while (b.remaining() >= frameBytes) {
            baseCount++
            var s = 0f
            for (c in 0 until channels) s += if (float) b.float else b.short / 32768f
            ring[w] = s / channels; w = (w + 1) and (N - 1)
            if (++sinceHop == HOP) { sinceHop = 0; analyze() }
        }
    }

    private fun analyze() {
        for (i in 0 until N) { re[i] = ring[(w + i) and (N - 1)] * window[i]; im[i] = 0f }
        fft()
        val f = synchronized(lock) { pool.removeFirstOrNull() } ?: Frame()
        for (k in 0 until BANDS) {
            var m = 0f
            for (j in lo[k] until hi[k]) m = max(m, re[j] * re[j] + im[j] * im[j])
            // gentle tilt so highs aren't always flat, then log-compress
            f.v[k] = (ln(1f + sqrt(m) * (4f + k * 0.12f)) / 4.2f).coerceIn(0f, 1f)
        }
        // onset strength: positive log-magnitude change, averaged per band so broadband hats can't drown the kick
        var fLow = 0f; var fMid = 0f; var fHigh = 0f
        for (j in 1 until FLUX_BINS) {
            val m = ln(1f + 10f * sqrt(re[j] * re[j] + im[j] * im[j]))
            val d = m - prevMag[j]
            if (d > 0) when { j <= 5 -> fLow += d; j <= 40 -> fMid += d; else -> fHigh += d }
            prevMag[j] = m
        }
        f.onset = 0.55f * fLow / 5f + 0.25f * fMid / 35f + 0.20f * fHigh / (FLUX_BINS - 41)
        // the window's centre is N/2 samples behind the newest one
        f.mediaUs = if (baseUs == Long.MIN_VALUE) Long.MIN_VALUE else baseUs + (baseCount - N / 2) * 1_000_000L / sampleRate
        val now = System.nanoTime()
        val hopNs = HOP * 1_000_000_000L / sampleRate
        synchronized(lock) {
            nextAt = if (nextAt == 0L || now > nextAt + 400_000_000L) now else max(nextAt + hopNs, now)
            f.at = nextAt
            queue.addLast(f)
            while (queue.size > 256) pool.addLast(queue.removeFirst())   // > ~3 s behind: resync
        }
    }

    /** Advance to [nowNs] (call once per rendered frame). [playing] = false lets everything fall to rest. */
    fun tick(nowNs: Long, playing: Boolean) {
        val dt = if (lastTick == 0L) 0.016f else ((nowNs - lastTick) / 1e9f).coerceIn(0.001f, 0.1f)
        lastTick = nowNs
        // the audible media clock (sink position, extrapolated between its updates)
        val aAt = audibleAtNs; val aUs = audibleUs
        val clockOk = aAt != 0L && aUs != Long.MIN_VALUE && nowNs - aAt < 2_000_000_000L
        val nowUs = if (clockOk) aUs + (if (playing) (min(nowNs - aAt, 250_000_000L) / 1000 * speed).toLong() else 0L) else nowNs / 1000
        var got: Frame? = null
        due.clear()
        synchronized(lock) {
            while (playing && queue.isNotEmpty()) {
                val f = queue.first()
                val ready = if (clockOk && f.mediaUs != Long.MIN_VALUE) f.mediaUs <= nowUs else f.at <= nowNs
                if (!ready) break
                queue.removeFirst()
                due.add(f)
            }
        }
        for (f in due) {
            onsetFrame(f.onset, if (clockOk && f.mediaUs != Long.MIN_VALUE) f.mediaUs else f.at / 1000)
            got?.let { synchronized(lock) { pool.addLast(it) } }
            got = f
        }
        val attack = 1f - exp(-dt * 38f); val release = 1f - exp(-dt * 7f)
        var total = 0f
        for (k in 0 until BANDS) {
            val target = got?.v?.get(k) ?: (bands[k] * (if (playing) 0.8f else 0.5f))
            bands[k] += (target - bands[k]) * (if (target > bands[k]) attack else release)
            peaks[k] = if (bands[k] > peaks[k]) bands[k] else max(0f, peaks[k] - dt * 0.35f)
            total += bands[k]
        }
        got?.let { synchronized(lock) { pool.addLast(it) } }
        level = total / BANDS
        bass = (bands[0] + bands[1] + bands[2] + bands[3] + bands[4]) / 5f
        mid = (14 until 30).sumOf { bands[it].toDouble() }.toFloat() / 16f
        high = (34 until BANDS).sumOf { bands[it].toDouble() }.toFloat() / (BANDS - 34)
        energy += (level - energy) * (1f - exp(-dt * 0.8f))
        // ---- beat grid
        beat = max(0f, beat - dt * 4.5f)
        if (gridUs != Long.MIN_VALUE) {
            val p = (period * 1e6).toLong()
            if (nowUs - gridUs > 4 * p || gridUs - nowUs > 4 * p) gridUs = nowUs        // seek / long gap: re-anchor, the PLL re-locks
            while (nowUs >= gridUs + p) { gridUs += p; beat = 1f; beats++; lastBeatUs = gridUs }
            phase = ((nowUs - gridUs).toFloat() / p).coerceIn(0f, 0.999f)
        }
        sinceBeat = if (lastBeatUs == Long.MIN_VALUE) 9f else ((nowUs - lastBeatUs) / 1e6f / speed).coerceAtLeast(0f)
    }
    private val due = ArrayList<Frame>()
    private var lastBeatUs = Long.MIN_VALUE

    // ---------------------------------------------------------------- onset → tempo + phase
    private const val ENV = 640                          // ~7.4 s of hops at 44.1 kHz
    private val env = FloatArray(ENV)
    private val envAt = LongArray(ENV)
    private var envN = 0L
    private var oMean = 0f; private var oVar = 0f
    private var period = 0.5                             // seconds per beat (media time)
    private var gridUs = Long.MIN_VALUE                  // media time of the latest beat on the grid
    private var acfCountdown = 0
    private var candidate = 0.0; private var candidateHits = 0

    private fun onsetFrame(o: Float, atUs: Long) {
        val i = (envN % ENV).toInt()
        env[i] = o; envAt[i] = atUs; envN++
        // peak picking, 2 hops of look-ahead (timing uses the onset's own timestamp)
        if (envN >= 5) {
            val k = envN - 3
            val v = env[(k % ENV).toInt()]
            var isMax = true
            for (j in k - 2..k + 2) if (j != k && env[(j % ENV).toInt()] > v) { isMax = false; break }
            val sd = sqrt(oVar)
            if (isMax && v > oMean + 1.3f * sd && sd > 1e-4f) onOnset(envAt[(k % ENV).toInt()], (v - oMean) / sd)
        }
        val a = 0.025f
        val d = o - oMean
        oMean += a * d
        oVar = (1 - a) * (oVar + a * d * d)
        if (--acfCountdown <= 0) { acfCountdown = 40; estimateTempo(); if (locked && gridUs != Long.MIN_VALUE && envN >= 200) fixPhase() }
    }

    private fun onOnset(atUs: Long, strength: Float) {
        if (gridUs == Long.MIN_VALUE) { gridUs = atUs; lastBeatUs = atUs; return }
        val p = period * 1e6
        val e = (atUs - gridUs) / p
        val frac = e - kotlin.math.round(e)                  // -0.5..0.5 of a beat off the grid
        if (kotlin.math.abs(frac) < 0.2) {
            val gain = (if (locked) 0.22 else 0.5) * min(1.0, strength / 3.0)
            gridUs += (frac * p * gain).toLong()
        } else if (!locked && strength > 3f) gridUs = atUs  // before a tempo exists: just follow strong hits
    }

    /** Which offset inside the beat do the hits keep landing on? Comb over the last ~4.5 s; move the grid if it's clearly elsewhere. */
    private fun fixPhase() {
        val hop = HOP.toDouble() / sampleRate
        val L = period / hop
        val li = L.toInt().coerceAtLeast(2)
        val n = minOf(envN, ENV.toLong(), (4.5 / hop).toLong()).toInt()
        val last = envN - 1
        val vals = DoubleArray(li)
        var best = 0
        for (o in 0 until li) {
            var v = 0.0; var k = 0
            while (true) {
                val idx = last - o - kotlin.math.round(k * L).toLong()
                if (idx <= envN - n) break
                v += max(0f, env[(idx % ENV).toInt()] - oMean); k++
            }
            vals[o] = v
            if (v > vals[best]) best = o
        }
        val p = period * 1e6
        val tBest = envAt[((last - best) % ENV).toInt()]
        var e = (tBest - gridUs) / p; e -= kotlin.math.round(e)
        val lastAt = envAt[(last % ENV).toInt()]
        val cur = ((((lastAt - gridUs) / p) % 1.0 + 1.0) % 1.0 * L).roundToIntSafe() % li
        val cv = maxOf(vals[(cur - 1 + li) % li], vals[cur], vals[(cur + 1) % li])
        if (kotlin.math.abs(e) > 0.12 && vals[best] > 1.25 * cv) gridUs += (e * p).toLong()
    }
    private fun Double.roundToIntSafe() = kotlin.math.round(this).toInt()

    private val x = FloatArray(ENV)
    private fun estimateTempo() {
        val n = min(envN, ENV.toLong()).toInt()
        if (n < 260) return                                  // ~3 s of music first
        val start = envN - n
        var mean = 0f
        for (i in 0 until n) { x[i] = env[((start + i) % ENV).toInt()]; mean += x[i] }
        mean /= n
        for (i in 0 until n) x[i] = max(0f, x[i] - mean)     // half-wave: only the hits
        val hop = HOP.toDouble() / sampleRate
        val lagMin = (60.0 / 190 / hop).toInt().coerceAtLeast(2)
        val lagMax = min((60.0 / 75 / hop).toInt(), n / 3)
        fun acf(l: Int): Double { var sum = 0.0; for (i in l until n) sum += x[i] * x[i - l]; return sum / (n - l) }
        var best = -1; var bestScore = 0.0
        val scores = DoubleArray(lagMax + 2)
        for (l in lagMin..lagMax) scores[l] = acf(l)
        for (l in lagMin..lagMax) {
            val b = 60.0 / (l * hop)
            val w = exp(-0.5 * (ln(b / 120.0) / ln(2.0) / 1.0).let { it * it })   // prefer ~120 BPM, one-octave spread
            // a real beat also repeats at 2, 3, 4 beats: normalised harmonic comb
            var num = scores[l]; var den = 1.0
            for (m in 2..4) if (m * l <= n / 2) { num += acf(m * l) / m; den += 1.0 / m }
            val sc = num / den * w
            if (sc > bestScore) { bestScore = sc; best = l }
        }
        if (best < 0 || bestScore <= 0) return
        // parabolic refinement between neighbouring lags
        val y0 = scores.getOrElse(best - 1) { 0.0 }; val y1 = scores[best]; val y2 = scores.getOrElse(best + 1) { 0.0 }
        val den = y0 - 2 * y1 + y2
        val lag = best + if (den < 0) (0.5 * (y0 - y2) / den).coerceIn(-0.5, 0.5) else 0.0
        var b = 60.0 / (lag * hop)
        while (b < 80) b *= 2; while (b > 160) b /= 2
        val np = 60.0 / b
        when {
            !locked -> { period = np; locked = true }
            kotlin.math.abs(np - period) / period < 0.05 -> { period += (np - period) * 0.3; candidateHits = 0 }
            kotlin.math.abs(np - candidate) / candidate < 0.05 -> { if (++candidateHits >= 2) { period = np; candidateHits = 0 } }
            else -> { candidate = np; candidateHits = 1 }
        }
        bpm = (60.0 / period).toFloat()
    }

    private fun fft() {
        var j = 0
        for (i in 1 until N) {
            var bit = N shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
        }
        var len = 2
        while (len <= N) {
            val half = len / 2; val step = N / len
            var i = 0
            while (i < N) {
                for (k in 0 until half) {
                    val wr = twr[k * step]; val wi = twi[k * step]
                    val a = i + k; val b = a + half
                    val vr = re[b] * wr - im[b] * wi
                    val vi = re[b] * wi + im[b] * wr
                    re[b] = re[a] - vr; im[b] = im[a] - vi
                    re[a] += vr; im[a] += vi
                }
                i += len
            }
            len = len shl 1
        }
    }
}
