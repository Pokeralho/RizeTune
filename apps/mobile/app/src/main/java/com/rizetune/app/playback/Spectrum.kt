package com.rizetune.app.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

/**
 * The live sound straight from the player's PCM (TeeAudioProcessor), handed to [Rhythm]: no RECORD_AUDIO permission needed.
 *
 * ExoPlayer hands PCM to the sink a few hundred ms before it is audible. Every sample gets its media time (from the sink's
 * input buffers, see [SyncedSink]) and [tick] shows only what the sink's own audible position has reached: the visuals land
 * on the sound, through pauses, seeks and speed changes.
 */
@OptIn(UnstableApi::class)
object Spectrum : TeeAudioProcessor.AudioBufferSink {
    @Volatile var rhythm = Rhythm(); private set

    // ---- audible clock, written by the sink on the playback thread
    @Volatile var pendingPtsUs = Long.MIN_VALUE      // media time of the buffer being fed to the processors
    @Volatile var audibleUs = Long.MIN_VALUE         // sink's audible position
    @Volatile var audibleAtNs = 0L
    @Volatile var speed = 1f

    // ---- audio thread
    private var channels = 2
    private var encoding = C.ENCODING_PCM_16BIT
    private var rate = 48_000
    private var lastPts = Long.MIN_VALUE
    private var baseUs = Long.MIN_VALUE
    private var count = 0L
    // ---- the thread that draws
    private var lastTick = 0L

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        channels = max(1, channelCount); this.encoding = encoding
        val r = max(8000, sampleRateHz)
        if (r != rate) { rate = r; rhythm = Rhythm(r) } else rhythm.reset(keepTempo = true)
        lastPts = Long.MIN_VALUE; baseUs = Long.MIN_VALUE; count = 0
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        val b = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val float = encoding == C.ENCODING_PCM_FLOAT
        val frameBytes = channels * (if (float) 4 else 2)
        val pts = pendingPtsUs; val out = rhythm
        if (pts != lastPts) { lastPts = pts; baseUs = pts; count = 0 }
        if (baseUs == Long.MIN_VALUE) return
        while (b.remaining() >= frameBytes) {
            count++
            var s = 0f
            for (c in 0 until channels) s += if (float) b.float else b.short / 32768f
            out.push(s / channels, baseUs / 1e6 + count.toDouble() / rate)
        }
    }

    /** Another song plays: its tempo starts from nothing. */
    fun newSong() = rhythm.forgetSong()

    /** Advance to [nowNs] (call once per rendered frame, always from one thread). [playing] = false lets everything fall to rest. */
    fun tick(nowNs: Long, playing: Boolean): Rhythm {
        val dt = if (lastTick == 0L) 0.016f else ((nowNs - lastTick) / 1e9f).coerceIn(0.001f, 0.1f)
        lastTick = nowNs
        // the audible media clock: the sink's position, carried on between its updates
        val at = audibleAtNs; val us = audibleUs
        val known = at != 0L && us != Long.MIN_VALUE && nowNs - at < 2_000_000_000L
        val now = if (known) us / 1e6 + (if (playing) min(nowNs - at, 250_000_000L) / 1e9 * speed else 0.0) else null
        return rhythm.also { it.tick(now, dt, playing) }
    }
}
