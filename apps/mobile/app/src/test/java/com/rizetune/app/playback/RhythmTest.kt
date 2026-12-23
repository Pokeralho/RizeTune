package com.rizetune.app.playback

import com.rizetune.app.ui.KaguneBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

/** [Rhythm] on made-up songs whose beats are known. The full set of styles runs on the web's twin (infra/tests/rhythm.test.mjs). */
class RhythmTest {
    private val sr = 48_000

    private class Song(val x: FloatArray, val beats: List<Double>, val kicks: List<Double>)

    /** 16 steps to the bar: k, s and h say where kick, snare and hat fall; bars in [thin] have no drums and no bass. */
    private fun song(bpm: Double, bars: Int, k: String, s: String, h: String = "x.x.x.x.x.x.x.x.", thin: IntRange = IntRange.EMPTY): Song {
        val rnd = Random(7); val beat = 60 / bpm; val start = 0.31; val x = FloatArray(((start + bars * 4 * beat + 0.5) * sr).toInt())
        fun add(t: Double, sec: Double, f: (Double) -> Double) { val i0 = (t * sr).toInt(); for (i in 0 until (sec * sr).toInt()) if (i0 + i < x.size) x[i0 + i] += f(i.toDouble() / sr).toFloat() }
        val kicks = ArrayList<Double>(); val notes = doubleArrayOf(55.0, 65.4, 49.0, 58.3)
        for (b in 0 until bars) for (i in 0 until 16) {
            val t = start + (b * 4 + i / 4.0) * beat; val drums = b !in thin
            if (drums && k[i] == 'x') { kicks += t; add(t, 0.3) { 0.8 * exp(-it * 14) * sin(2 * PI * (48 * it + 110 / 30.0 * (1 - exp(-it * 30)))) } }
            if (drums && s[i] == 'x') add(t, 0.2) { exp(-it * 22) * (0.45 * (rnd.nextDouble() * 2 - 1) + 0.25 * sin(2 * PI * 190 * it)) }
            if (drums && h[i] == 'x') { var last = 0.0; add(t, 0.06) { val n = rnd.nextDouble() * 2 - 1; (n - last).also { last = n } * 0.12 * exp(-it * 70) } }
            if (drums && i % 2 == 0) add(t, beat / 2) { 0.16 * exp(-it * 5) * sin(2 * PI * notes[b % 4] * it) }
        }
        for (b in 0 until bars) for (f in doubleArrayOf(220.0, 277.2, 329.6)) add(start + b * 4 * beat, 4 * beat) { 0.03 * sin(2 * PI * f * it) }
        for (i in x.indices) x[i] += ((rnd.nextDouble() * 2 - 1) * 0.004).toFloat()
        return Song(x, List(bars * 4) { start + it * beat }, kicks)
    }

    /** Plays it at 60 frames a second, heard 50 ms after it was pushed; [each] gets the audible time. */
    private fun play(s: Song, r: Rhythm = Rhythm(sr), each: (Double, Rhythm) -> Unit) {
        var a = 0
        for (f in 1..((s.x.size.toDouble() / sr - 0.7) * 60).toInt()) {
            val now = f / 60.0; val e = (now * sr).toInt(); while (a < e) { r.push(s.x[a], (a + 1).toDouble() / sr); a++ }
            r.tick(now - 0.05, 1 / 60f); each(now - 0.05, r)
        }
    }

    private fun beatsOf(name: String, bpm: Double, k: String, s: String) {
        val song = song(bpm, 12, k, s); val seen = ArrayList<Double>(); var beats = 0L; var end = 0.0
        play(song) { t, r -> if (r.beats != beats) { beats = r.beats; if (r.locked) seen += t }; end = t }
        val due = song.beats.filter { it > 6 && it < end - 0.1 }; val late = seen.filter { it > 6 }
        val hit = due.count { b -> late.any { it - b in -0.05..0.067 } }; val ok = late.count { t -> song.beats.any { t - it in -0.05..0.067 } }
        assertTrue("$name: $hit of ${due.size} beats", hit >= due.size * 0.9); assertTrue("$name: $ok of ${late.size} on a beat", ok >= late.size * 0.9)
    }

    @Test fun `house, rock and a syncopated groove keep their beat`() {
        beatsOf("house", 126.0, "x...x...x...x...", "....x.......x...")
        beatsOf("rock", 104.0, "x.......x.x.....", "....x.......x...")
        beatsOf("syncopated", 96.0, "x..x..x...x.....", "....x.......x...")
    }

    @Test fun `kicks show when they are heard, and only then`() {
        val song = song(126.0, 8, "x...x...x...x...", "....x.......x..."); val seen = ArrayList<Double>(); var n = 0L; var end = 0.0
        play(song) { t, r -> if (r.kicks != n) { n = r.kicks; seen += t }; end = t }
        val due = song.kicks.filter { it > 1 && it < end - 0.1 }
        assertTrue(due.count { k -> seen.any { it - k in -0.03..0.05 } } >= due.size * 0.9)
    }

    @Test fun `a drop is seen once, when the lows come back`() {
        val song = song(126.0, 13, "x...x...x...x...", "....x.......x...", thin = 6..8); var drops = 0L; var at = 0.0
        play(song) { t, r -> if (r.drops != drops) { drops = r.drops; at = t } }
        assertEquals(1L, drops); assertEquals(song.beats[36], at, 0.08)
    }

    @Test fun `silence and pause are still`() {
        val r = Rhythm(sr); play(Song(FloatArray(sr * 4), emptyList(), emptyList()), r) { _, _ -> }
        assertEquals(0L, r.kicks + r.snares + r.hats + r.beats); assertEquals(0f, r.level, 0.001f)
        val q = Rhythm(sr); play(song(126.0, 6, "x...x...x...x...", "....x.......x..."), q) { _, _ -> }
        repeat(180) { q.tick(null, 1 / 60f, false) }
        assertTrue(q.level < 0.01f && q.kick < 0.01f)
    }

    @Test fun `the kagune stays whole and in front of the camera, and reaches further with music`() {
        val loud = KaguneBody(); val quiet = KaguneBody(); val rest = Rhythm(sr)
        play(song(126.0, 6, "x...x...x...x...", "....x.......x...")) { _, r ->
            loud.step(r, 1 / 60f, 9 / 19.5f); quiet.step(rest, 1 / 60f, 9 / 19.5f)
            for (p in loud.p) for (v in p.indices step 4) assertTrue(p[v].isFinite() && abs(p[v]) < 6 && p[v + 2] < 2.5f && p[v + 3] > 0)
        }
        fun reach(b: KaguneBody) = b.p.sumOf { hypot(it[KaguneBody.SEG * 4], it[KaguneBody.SEG * 4 + 1]).toDouble() } / b.p.size
        assertTrue("${reach(loud)} ${reach(quiet)}", reach(loud) > reach(quiet) * 1.1)
    }
}
