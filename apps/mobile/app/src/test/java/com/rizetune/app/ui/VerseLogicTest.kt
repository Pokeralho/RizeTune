package com.rizetune.app.ui

import com.rizetune.app.data.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same cases as infra/tests/verse.test.mjs. */
class VerseLogicTest {
    private val lines = listOf(LyricLine(10000, "um dois três", null), LyricLine(13000, "", null), LyricLine(13500, "quatro", null), LyricLine(40000, "cinco", null))

    @Test fun breaksAndVerses() {
        assertEquals(Stage.Break(0), stageAt(lines, 0)); assertEquals(Stage.Verse(0), stageAt(lines, 9900))
        assertEquals(Stage.Verse(0), stageAt(lines, 13200)); assertEquals(Stage.Verse(2), stageAt(lines, 14000))
        assertEquals(Stage.Break(3), stageAt(lines, 25000)); assertEquals(Stage.Verse(3), stageAt(lines, 41000))
        assertEquals(Stage.Break(-1), stageAt(lines, 60000)); assertEquals(Stage.Break(-1), stageAt(listOf(LyricLine(0, "", null)), 500))
    }

    @Test fun wordsShareTheLine() {
        val p = pieces(lines[0], lines[1].t)
        assertEquals(listOf("um", "dois", "três"), p.map { it.text }); assertEquals(10000L, p[0].t0); assertTrue(p.last().t1 <= 13000)
        p.forEachIndexed { i, x -> assertTrue(x.t1 > x.t0); if (i > 0) assertEquals(p[i - 1].t1, x.t0) }
        val w = pieces(LyricLine(1000, "a b", listOf(1000L to "a", 1800L to "b")), 5000)
        assertEquals(listOf(1000L, 1800L), w.map { it.t0 }); assertEquals(1800L, w[0].t1)
        assertEquals(listOf("東" to false, "京" to true, "love" to false), pieces(LyricLine(0, "東京 love", null), 4000).map { it.text to it.space })
    }

    @Test fun fitsTheBox() {
        val widths = floatArrayOf(2f, 1f, 3f, 2f, 1.5f, 2.5f); val spaces = FloatArray(6) { 0.25f }
        for ((w, h) in listOf(300f to 900f, 900f to 300f, 1600f to 700f)) {
            val f = fit(widths, spaces, w, h)
            assertEquals((0..5).toList(), f.rows.flatten()); assertTrue(f.width <= w + 0.5f && f.rows.size * f.size <= h + 0.5f)
        }
        assertTrue(fit(widths, spaces, 300f, 900f).rows.size > fit(widths, spaces, 900f, 300f).rows.size)
        assertEquals(50f, fit(floatArrayOf(1f), floatArrayOf(0f), 1000f, 1000f, max = 50f).size)
        assertEquals(0f, fit(FloatArray(0), FloatArray(0), 10f, 10f).size)
    }
}
