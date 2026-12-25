package com.rizetune.app.data

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Process
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

/** The sound of a song for [hearVoice]: decoded by the phone's own codec and made small on the way. */
internal class Ear(private val ctx: Context) {
    private val net by lazy { VoiceNet(ctx.assets.open("voice.bin").use { it.readBytes() }) }

    /** null when this can't be decoded, or is too long to be a song. [alive] throws when nobody waits any more. */
    fun hear(alive: () -> Unit, source: (MediaExtractor) -> Unit): Heard? {
        val ex = MediaExtractor(); var codec: MediaCodec? = null; val me = Process.myTid(); val usual = Process.getThreadPriority(me)
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT + 4 * Process.THREAD_PRIORITY_LESS_FAVORABLE) // the music and the screen come first
            source(ex)
            val i = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/") } ?: return null
            val f = ex.getTrackFormat(i); ex.selectTrack(i)
            val us = if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) else 0
            if (us > LONGEST * 1_000_000L) return null
            f.setInteger(MediaFormat.KEY_PRIORITY, 1) // the player's codec is the one that can't wait
            val c = MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME)!!).also { codec = it }; c.configure(f, null, null, 0); c.start()
            var small: Small? = null; var float = false; var channels = 2; val info = MediaCodec.BufferInfo(); var fed = false; var free = true; var turns = 0; var idle = 0
            while (true) {
                if (turns++ % 64 == 0) alive()
                while (!fed && free) { // each call costs a trip to the codec and back: asked again only once something came out
                    val k = c.dequeueInputBuffer(0); if (k < 0) { free = false; break }
                    if (turns > 1) free = false
                    val n = ex.readSampleData(c.getInputBuffer(k)!!, 0)
                    if (n < 0) { c.queueInputBuffer(k, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); fed = true } else { c.queueInputBuffer(k, 0, n, ex.sampleTime, 0); ex.advance() }
                }
                val k = c.dequeueOutputBuffer(info, 5000)
                if (k == MediaCodec.INFO_TRY_AGAIN_LATER) { free = true; if (++idle > 2000) return null; continue }
                idle = 0; free = true
                if (k == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
                if (k < 0) continue
                if (info.size > 0) {
                    val s = small ?: c.outputFormat.let { o ->
                        channels = o.getInteger(MediaFormat.KEY_CHANNEL_COUNT); float = o.containsKey(MediaFormat.KEY_PCM_ENCODING) && o.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                        Small(o.getInteger(MediaFormat.KEY_SAMPLE_RATE), if (us > 0) us / 1e6 else 240.0).also { small = it }
                    }
                    val b = c.getOutputBuffer(k)!!.order(ByteOrder.nativeOrder()); b.position(info.offset); b.limit(info.offset + info.size)
                    if (float) { val p = b.asFloatBuffer(); val v = FloatArray(p.remaining()); p.get(v); s.take(v, channels) }
                    else { val p = b.asShortBuffer(); val v = ShortArray(p.remaining()); p.get(v); s.take(FloatArray(v.size) { v[it] / 32768f }, channels) }
                }
                c.releaseOutputBuffer(k, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0 || (small?.size ?: 0) > LONGEST * HEAR_RATE) break
            }
            val s = small ?: return null; if (s.size > LONGEST * HEAR_RATE) return null
            return hearVoice(net, s.left, s.right, s.size, alive)
        } finally { Process.setThreadPriority(usual); runCatching { codec?.stop() }; runCatching { codec?.release() }; runCatching { ex.release() } }
    }
    companion object { const val LONGEST = 9 * 60 }
}

/** Two channels at any rate → [HEAR_RATE], with what is too high for it taken out first. */
internal class Small(from: Int, secs: Double) {
    private val g = gcd(from, HEAR_RATE); private val up = HEAR_RATE / g; private val down = from / g
    private val ratio = from.toDouble() / HEAR_RATE; private val half = ceil(8 * maxOf(1.0, ratio)).toInt(); private val taps = 2 * half
    private val table = Array(up) { p -> // one filter per place an output sample can fall between two input ones
        val frac = p.toDouble() / up; val cut = 0.94 / maxOf(1.0, ratio); val w = DoubleArray(taps) { k -> val d = k - half + 1 - frac; val x = PI * d * cut; (if (d == 0.0) 1.0 else sin(x) / x) * (0.5 + 0.5 * cos(PI * d / half)) }
        val sum = w.sum(); FloatArray(taps) { (w[it] / sum).toFloat() }
    }
    var left = FloatArray((secs * HEAR_RATE).toInt() + HEAR_RATE); private set
    var right = FloatArray(left.size); private set
    var size = 0; private set
    private var l = FloatArray(1 shl 14); private var r = FloatArray(1 shl 14); private var held = half - 1 // what may still be needed, after the silence before the first sample
    private var at = half - 1; private var phase = 0 // in there, the input sample at or before the next output one, and the part after it
    /** [v]: the next samples, the channels side by side (only the first two count). */
    fun take(v: FloatArray, channels: Int) {
        val n = v.size / channels; val second = if (channels > 1) 1 else 0
        if (held + n > l.size) { l = l.copyOf(held + n); r = r.copyOf(held + n) }
        for (t in 0 until n) { l[held + t] = v[t * channels]; r[held + t] = v[t * channels + second] }
        held += n
        val l = l; val r = r
        while (at + half < held) {
            val w = table[phase]; var a = 0f; var b = 0f; val first = at - half + 1
            for (k in 0 until taps) { a += l[first + k] * w[k]; b += r[first + k] * w[k] }
            if (size == left.size) { left = left.copyOf(size * 3 / 2); right = right.copyOf(size * 3 / 2) }
            left[size] = a; right[size++] = b
            phase += down; at += phase / up; phase %= up
        }
        val gone = minOf(at - half + 1, held); l.copyInto(l, 0, gone, held); r.copyInto(r, 0, gone, held); held -= gone; at -= gone
    }
    private fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)
}
