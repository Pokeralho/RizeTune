package com.rizetune.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** The same cases as infra/tests/cut.test.mjs. */
class LyricCutTest {
    private val pool = "river window copper lantern morning engine paper silver harbor winter signal garden mirror thunder velvet candle meadow anchor cinder marble".split(" ")
    private fun verse(i: Int) = (0..3).joinToString(" ") { pool[(i * 7 + it * 3) % 20] }
    private val song = List(24) { LyricLine(4000L + it * 5000, verse(when (it) { 16 -> 4; 17 -> 5; else -> it }), null) } // a chorus that comes back
    private fun caps(by: (Int) -> Long) = song.mapIndexed { i, l -> Cue(l.t + by(i) + (i * 37) % 7 * 90 - 270, l.text) }

    @Test fun `a video with an intro moves every line by the same amount`() {
        val s = cutOf(song, caps { 21_000 })!!
        assertEquals(1, s.size); assertTrue("$s", abs(s[0].by - 21_000) < 300)
        assertTrue(applyCut(song, s).zip(song).all { (a, b) -> abs(a.t - b.t - 21_000) < 300 })
    }
    @Test fun `a scene in the middle moves only what comes after it`() {
        val s = cutOf(song, caps { if (it < 10) 0 else 30_000 })!!
        assertEquals(2, s.size); assertEquals(0L, s[0].by); assertEquals(song[10].t, s[1].from); assertTrue("$s", abs(s[1].by - 30_000) < 300)
    }
    @Test fun `lyrics that are on time keep their own times`() = assertEquals(emptyList<CutStep>(), cutOf(song, caps { 0 }))
    @Test fun `word by word captions with mistakes and missing lines still tell`() {
        val cues = caps { 12_000 }.filterIndexed { i, _ -> i % 4 != 1 }.flatMapIndexed { i, c -> c.text.split(" ").mapIndexed { k, w -> Cue(c.t + k * 350, if (i % 5 == 2 && k == 1) "uh" else w) } }
        val s = cutOf(song, cues)!!
        assertEquals(1, s.size); assertTrue("$s", abs(s[0].by - 12_000) < 400)
    }
    @Test fun `captions with other words, or none, change nothing`() {
        assertNull(cutOf(song, song.mapIndexed { i, l -> Cue(l.t, "completely different sentence $i") }))
        assertNull(cutOf(song, emptyList())); assertNull(cutOf(emptyList(), caps { 0 }))
    }
    @Test fun `word timings move with their line, and nothing goes back in time`() {
        val lines = listOf(LyricLine(1000, "a", listOf(1000L to "a")), LyricLine(2000, "", null), LyricLine(9000, "b", null))
        val m = applyCut(lines, listOf(CutStep(0, 5000), CutStep(9000, -4000)))
        assertEquals(listOf(6000L, 7000L, 7000L), m.map { it.t }); assertEquals(6000L, m[0].words!![0].first)
        assertSame(lines, applyCut(lines, emptyList()))
    }
    @Test fun `captions become timed words`() {
        val j = """{"events":[{"tStartMs":100,"wWinId":1},{"tStartMs":1000,"segs":[{"utf8":"one"},{"utf8":" two","tOffsetMs":300},{"utf8":"\n"}]}]}"""
        assertEquals(listOf(Cue(1000, "one"), Cue(1300, "two")), parseCues(j)); assertEquals(emptyList<Cue>(), parseCues("{}"))
    }
    @Test fun `Japanese lines match by character`() {
        val ja = listOf("夜の川を渡る", "窓に銀の光", "紙の船が行く", "冬の庭で待つ", "遠い灯を見る").mapIndexed { i, s -> LyricLine(i * 6000L, s, null) }
        assertEquals(15_000L, cutOf(ja, ja.map { Cue(it.t + 15_000, it.text) })!![0].by)
    }
}
