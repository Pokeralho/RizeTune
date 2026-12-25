package com.rizetune.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Lyrics put on the time of the sound, with an invented singer: the same cases as infra/tests/hear.test.mjs. */
class HearTest {
    private val fps = HEAR_RATE / 441.0
    private fun song(seed: Long): List<LyricLine> {
        val r = Random(seed * 7919); val verse = 5 + r.nextInt(6); var t = 4000 + r.nextDouble() * 12000
        return List(40) { i -> val len = 14 + r.nextInt(26); LyricLine(t.toLong(), "la ".repeat(len / 3), null).also { t += 1800 + len * 70 + r.nextInt(1500) + if (i % verse == verse - 1) 5000 + r.nextDouble() * 9000 else 0.0 } }
    }
    private fun sung(l: List<LyricLine>, by: (Int) -> Long): Heard {
        val n = (260 * fps).roundToInt(); val r = Random(99); val v = FloatArray(n) { -1f }; val s = FloatArray(n) { -4f }
        l.forEachIndexed { i, x -> val a = ((x.t + by(i)) / 1000.0 * fps).roundToInt(); val b = a + ((0.6 + 0.09 * x.text.length) * fps).roundToInt(); for (k in a until b) if (k in 0 until n) v[k] = 1f; for (k in a - 2..a + 2) if (k in 0 until n) s[k] = -1f }
        for (t in 0 until n) { v[t] += (r.nextFloat() - 0.5f) * 3; s[t] += (r.nextFloat() - 0.5f) * 1.5f }
        return Heard(v, s)
    }

    @Test fun `lyrics that come early or late move to the voice`() {
        val l = song(3); for (by in listOf(-6400L, -900L, 700L, 2300L, 21000L)) { val p = placeLyrics(sung(l) { by }, l)!!; assertTrue("$by ${p.steps}", abs(p.steps.single().by - by) < 120) }
    }
    @Test fun `on time or another song, nothing moves`() {
        val l = song(3); assertTrue(placeLyrics(sung(l) { 60 }, l)!!.steps.isEmpty())
        for (s in listOf(5L, 11L, 23L, 42L)) assertNull("$s", placeLyrics(sung(song(s)) { 0 }, l))
        assertNull(placeLyrics(sung(l) { 0 }, l.take(4)))
    }
    @Test fun `the stretches the captions gave are fine-tuned one by one`() {
        val l = song(3); val p = placeLyrics(sung(l) { if (it < 20) 3000 else 11000 }, l, said = listOf(CutStep(0, 2500), CutStep(l[20].t, 11600)))!!
        assertTrue("${p.steps}", abs(p.steps[0].by - 3000) < 150 && abs(p.steps[1].by - 11000) < 150)
    }
    @Test fun `the network is the web's and gives the same answers`() {
        val here = File("src/main/assets/voice.bin").readBytes(); assertTrue(here.contentEquals(File("../../web/local/voice.bin").readBytes()))
        val net = VoiceNet(here); assertEquals(listOf(630 to 48, 48 to 24, 24 to 2), net.layers.map { it.ni to it.no })
        // two tones that come and go, one of them only on the left: the numbers are what the web gives for the same samples
        val n = HEAR_RATE * 8; val a = FloatArray(n) { (sin(2 * PI * 440 * it / HEAR_RATE) * (if (it / HEAR_RATE % 2 == 0) 0.3 else 0.02)).toFloat() }; val b = FloatArray(n) { a[it] + (sin(2 * PI * 1870 * it / HEAR_RATE) * 0.1).toFloat() }
        val h = hearVoice(net, b, a); assertEquals(1 + (n - 1024) / 441, h.voice.size)
        val want = File("src/test/resources/hear.txt").readLines().map { l -> l.split(' ').map { it.toFloat() } }
        want.forEach { (t, v, s) -> assertEquals("voice $t", v, h.voice[t.toInt()], 0.02f); assertEquals("start $t", s, h.start[t.toInt()], 0.02f) }
    }
    @Test fun `any rate becomes the one the network knows`() {
        for (rate in listOf(8000, 22050, 44100, 48000)) {
            val s = Small(rate, 1.0); val all = FloatArray(rate * 6) { i -> val t = i / 2; (if (i % 2 == 0) sin(2 * PI * 1000 * t / rate) else sin(2 * PI * 3500 * t / rate)).toFloat() }
            all.asList().chunked(2 * 1152).forEach { s.take(it.toFloatArray(), 2) } // as a decoder hands it over
            assertTrue("$rate ${s.size}", abs(s.size - HEAR_RATE * 3) < 60)
            var off = 0.0; for (i in 200 until s.size - 200) off = maxOf(off, abs(s.left[i] - sin(2 * PI * 1000 * i / HEAR_RATE))); assertTrue("$rate $off", off < 0.02)
        }
        // what is too high for the new rate is gone, not folded into the voice
        val s = Small(48000, 1.0); s.take(FloatArray(48000) { t -> sin(2 * PI * 9000 * t / 48000).toFloat() }, 1)
        assertTrue(sqrt((300 until s.size - 300).sumOf { (s.left[it] * s.left[it]).toDouble() } / s.size) < 0.01)
    }
    @Test fun `every timed version of a song is worth trying once`() {
        fun lrc(d: Int) = (0 until 9).joinToString("\n") { "[00:%02d.00]line %d".format(it * 4 + d, it) }
        fun hit(d: Int, secs: Double, title: String = "Rio de Cobre") = LyricHit(title, "Test Band", secs, lrc(d), null)
        val v = timedVersions(listOf(hit(1, 200.0), hit(1, 214.0), hit(5, 260.0), hit(9, 215.0, "Another Song"), LyricHit("Rio de Cobre", "Test Band", 0.0, null, "x")), "Rio de Cobre (Official Video)", "Test Band", 215.0)
        assertEquals(listOf(214.0, 260.0), v.map { it.secs })
    }
}
