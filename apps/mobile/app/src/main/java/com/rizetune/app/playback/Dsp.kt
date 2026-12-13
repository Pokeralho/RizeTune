package com.rizetune.app.playback

import android.content.Context
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.ln
import kotlin.math.roundToInt

/** Device DSP on top of the ExoPlayer audio session: system Equalizer + LoudnessEnhancer (preamp). */
class Dsp(ctx: Context) {
    private val p = ctx.getSharedPreferences("dsp", Context.MODE_PRIVATE)
    private var eq: Equalizer? = null
    private var loud: LoudnessEnhancer? = null

    data class Band(val centerHz: Int, val levelDb: Float)
    data class State(
        val available: Boolean, val enabled: Boolean, val bands: List<Band>, val rangeDb: Pair<Float, Float>, val preampDb: Float,
        val replayGain: Boolean, val skipSilence: Boolean, val speed: Float, val pitch: Float, val preset: String?,
    )
    val state = MutableStateFlow(State(false, p.getBoolean("enabled", true), emptyList(), -12f to 12f, p.getFloat("preamp", 0f),
        p.getBoolean("rg", true), p.getBoolean("skipSilence", false), p.getFloat("speed", 1f), p.getFloat("pitch", 1f), p.getString("preset", null)))

    fun attach(sessionId: Int) {
        runCatching { eq?.release(); loud?.release() }
        eq = runCatching { Equalizer(0, sessionId) }.getOrNull()
        loud = runCatching { LoudnessEnhancer(sessionId) }.getOrNull()
        val e = eq ?: return state.value.let { state.value = it.copy(available = false) }
        val r = e.bandLevelRange
        val bands = (0 until e.numberOfBands).map { i ->
            Band(e.getCenterFreq(i.toShort()) / 1000, p.getFloat("band_$i", 0f))
        }
        state.value = state.value.copy(available = true, bands = bands, rangeDb = r[0] / 100f to r[1] / 100f)
        apply()
    }

    fun setBand(i: Int, db: Float) {
        val v = if (kotlin.math.abs(db) < 0.4f) 0f else db // magnetic detent at 0 dB
        p.edit().putFloat("band_$i", v).putString("preset", null).apply()
        state.value = state.value.copy(bands = state.value.bands.mapIndexed { k, b -> if (k == i) b.copy(levelDb = v) else b }, preset = null)
        apply()
    }

    fun applyPreset(name: String) {
        val curve = PRESETS[name] ?: return
        val bands = state.value.bands.map { b -> b.copy(levelDb = interp(curve, b.centerHz)) }
        p.edit().apply { bands.forEachIndexed { i, b -> putFloat("band_$i", b.levelDb) }; putString("preset", name); putBoolean("enabled", true) }.apply()
        state.value = state.value.copy(bands = bands, preset = name, enabled = true)
        apply()
    }

    fun update(enabled: Boolean? = null, preampDb: Float? = null, replayGain: Boolean? = null, skipSilence: Boolean? = null, speed: Float? = null, pitch: Float? = null) {
        var s = state.value
        enabled?.let { s = s.copy(enabled = it); p.edit().putBoolean("enabled", it).apply() }
        preampDb?.let { val v = if (kotlin.math.abs(it) < 0.4f) 0f else it; s = s.copy(preampDb = v); p.edit().putFloat("preamp", v).apply() }
        replayGain?.let { s = s.copy(replayGain = it); p.edit().putBoolean("rg", it).apply() }
        skipSilence?.let { s = s.copy(skipSilence = it); p.edit().putBoolean("skipSilence", it).apply() }
        speed?.let { val v = if (kotlin.math.abs(it - 1f) < 0.03f) 1f else it; s = s.copy(speed = v); p.edit().putFloat("speed", v).apply() }
        pitch?.let { val v = if (kotlin.math.abs(it - 1f) < 0.03f) 1f else it; s = s.copy(pitch = v); p.edit().putFloat("pitch", v).apply() }
        state.value = s
        apply()
    }

    private fun apply() {
        val s = state.value
        eq?.runCatching {
            enabled = s.enabled
            s.bands.forEachIndexed { i, b -> setBandLevel(i.toShort(), (b.levelDb * 100).roundToInt().coerceIn(-1500, 1500).toShort()) }
        }
        loud?.runCatching {
            setTargetGain(if (s.enabled) (s.preampDb.coerceAtLeast(0f) * 100).roundToInt() else 0)
            enabled = s.enabled && s.preampDb > 0f
        }
    }

    fun release() { runCatching { eq?.release(); loud?.release() }; eq = null; loud = null }

    companion object {
        private val FREQS = intArrayOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
        val PRESETS = linkedMapOf(
            "Flat" to floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
            "Anteiku Warm" to floatArrayOf(3f, 2.5f, 1.5f, 0.5f, 0f, -0.5f, 0f, 1f, 1.5f, 2f),
            "Bass Boost" to floatArrayOf(6f, 5f, 3.5f, 1.5f, 0f, 0f, 0f, 0f, 0f, 0f),
            "Vocal" to floatArrayOf(-2f, -1.5f, -0.5f, 1f, 2.5f, 3f, 2.5f, 1f, 0f, -0.5f),
            "Treble" to floatArrayOf(0f, 0f, 0f, 0f, 0f, 0.5f, 1.5f, 3f, 4.5f, 5.5f),
            "Loudness" to floatArrayOf(4.5f, 3.5f, 1f, 0f, -1f, -1f, 0f, 1f, 3f, 4f),
        )
        /** Map our 10-band curve onto however many bands the device EQ exposes (log-frequency interpolation). */
        fun interp(curve: FloatArray, hz: Int): Float {
            val x = ln(hz.coerceIn(31, 16000).toDouble())
            for (i in 0 until FREQS.size - 1) {
                val a = ln(FREQS[i].toDouble()); val b = ln(FREQS[i + 1].toDouble())
                if (x in a..b) return (curve[i] + (curve[i + 1] - curve[i]) * ((x - a) / (b - a))).toFloat()
            }
            return if (hz < 31) curve.first() else curve.last()
        }
    }
}
