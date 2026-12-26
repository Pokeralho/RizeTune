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
    @Test fun `a chorus taken for its repetition does not pull a few lines away and back`() {
        val twice = song.mapIndexed { i, l -> LyricLine(l.t, verse(if (i in 13..15) i - 3 else i), null) } // 10-12 come back as 13-15, and the captions missed them the first time
        val s = cutOf(twice, twice.filterIndexed { i, _ -> i !in 10..12 }.map { Cue(it.t + 3000, it.text) })!!; assertEquals(listOf(3000L), s.map { it.by })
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
        val j = """{"events":[{"tStartMs":100,"wWinId":1},{"tStartMs":900,"segs":[{"utf8":"\n"}]},{"tStartMs":1000,"dDurationMs":700,"segs":[{"utf8":"one"},{"utf8":" two","tOffsetMs":300}]}]}"""
        assertEquals(listOf(Cue(1000, "one"), Cue(1300, "two")), captionCues(Captions(heard = parseCaptions(j)))); assertEquals(emptyList<Caption>(), parseCaptions("{}"))
    }

    private val heard = song.map { l -> Caption(l.t, 4000, l.text.split(" ").mapIndexed { k, w -> k * 350L to (if (k > 0) " $w" else w) }) } // as a machine hears it: a time for each word
    private val plain = song.map { it.copy(t = -1) }
    @Test fun `lyrics without times get them from the captions, line by line`() {
        val t = timesOf(plain, captionCues(Captions(heard = heard.filterIndexed { i, _ -> i % 4 != 1 })))!!
        assertEquals(song.size, t.size); assertTrue("$t", t.withIndex().all { (i, l) -> abs(l.t - song[i].t) < (if (i % 4 == 1) 4000 else 400) })
        assertTrue(t.zipWithNext().all { (a, b) -> b.t >= a.t })
        assertNull(timesOf(plain, captionCues(Captions(heard = heard.take(5))))) // too little to tell
    }
    @Test fun `a recording sung at another pace is no whole stretch, but each line still finds its time`() {
        val slow = song.map { Cue(it.t * 13 / 10, it.text) }
        assertTrue(timesOf(song, slow)!!.zip(slow).all { (a, b) -> abs(a.t - b.t) < 400 })
    }
    @Test fun `lines are only moved in pieces when that puts many of them in place`() {
        assertEquals(1.0, fitOf(song, caps { 0 }), 0.0); assertEquals(0.0, fitOf(song, caps { 9000 }), 0.0); assertEquals(0.0, fitOf(song, emptyList()), 0.0)
        assertTrue(worth(0.6, 0.95, false) && !worth(0.9, 0.95, false) && !worth(0.6, 0.8, false)) // a scene in the middle, a detail, a guess
        assertTrue(worth(0.2, 0.7, true) && !worth(0.65, 1.0, true)) // most lines out of place, most of them fine
    }
    @Test fun `a part the video sings again is shown again, and a song that has everything stays as it is`() {
        val cues = song.take(16).map { Cue(it.t, it.text) } + song.subList(8, 16).map { Cue(it.t + 40_000, it.text) } + song.drop(16).map { Cue(it.t + 40_000, it.text) }
        val all = againOf(applyCut(song, cutOf(song, cues)!!), cues)!!; assertEquals(32, all.size)
        assertTrue("${all.zip(cues) { a, b -> a.t - b.t }}", all.zip(cues).all { (a, b) -> a.text == b.text && abs(a.t - b.t) < 700 })
        assertNull(againOf(song, caps { 0 })); assertNull(againOf(song, emptyList())); assertNull(againOf(emptyList(), cues))
    }
    @Test fun `lines the captions missed, or matched in the wrong place, move as their neighbours do`() {
        val live = song.mapIndexed { i, l -> Cue(l.t * 112 / 100 + (if (i < 14) 9000 else 24_000), l.text) } // slower, with a scene in the middle
        val cues = live.filterIndexed { i, _ -> i % 5 != 2 }; assertNull(cutOf(song, cues))
        val f = followOf(song, cues)!!; assertEquals(song.size, f.size)
        assertTrue("${f.zip(live) { a, b -> a.t - b.t }}", f.zip(live).all { (a, b) -> abs(a.t - b.t) < 700 })
        assertNull(followOf(song, cues.take(5))); assertNull(followOf(song, emptyList()))
    }
    @Test fun `automatic captions become lyrics with a time for each word`() {
        val cap = Captions(heard = listOf(Caption(0, 3000, listOf(0L to "[Music]"))) + heard); val l = captionLines(cap)
        assertEquals(song.map { it.text }, l.map { it.text }); assertEquals(4000L, l[0].t); assertEquals(4350L, l[0].words!![1].first)
        val lrc = captionLrc(cap)!!; assertTrue(lrc, lrc.startsWith("[00:04.00]<00:04.00>river <00:04.35>"))
        val back = parseLrc(lrc); assertTrue(back.synced); assertEquals(song.map { it.text }, back.lines.map { it.text }); assertEquals(4350L, back.lines[0].words!![1].first)
        assertNull(captionLrc(Captions(heard = heard.map { Caption(it.t * 4, it.lasts, it.segs.take(2)) }))) // a word here and there
        assertNull(captionLrc(Captions()))
    }
    @Test fun `written captions - two lines at once are told apart, by the heard ones when there are any`() {
        val written = List(12) { Caption(song[it * 2].t, 10_000, listOf(0L to "${song[it * 2].text}\n- ${song[it * 2 + 1].text}\u00a0")) }
        val alone = captionLines(Captions(written)); val both = captionLines(Captions(written, heard.mapIndexed { i, c -> Caption(c.t + (if (i % 2 == 1) 1500 else 0), c.lasts, c.segs) }))
        assertEquals(song.map { it.text }, alone.map { it.text }); assertTrue(alone[1].t > alone[0].t && alone[1].t < alone[2].t)
        assertTrue("$both", both.withIndex().all { (i, l) -> abs(l.t - song[i].t - (if (i % 2 == 1) 1500 else 0)) < 400 })
    }
    @Test fun `animated captions - the same line again for every frame is one line`() {
        val written = song.flatMap { l -> List(40) { k -> Caption(l.t + k * 60, 60, listOf(0L to "\u200b" + l.text.take(4 + k * 2) + "\u200b")) }.flatMap { listOf(it, it) } }
        val l = captionLines(Captions(written))
        assertEquals(song.map { it.t to it.text }, l.map { it.t to it.text }); assertEquals(4000L + 40 * 60, l[0].end)
    }
    @Test fun `Japanese lines match by character`() {
        val ja = listOf("夜の川を渡る", "窓に銀の光", "紙の船が行く", "冬の庭で待つ", "遠い灯を見る").mapIndexed { i, s -> LyricLine(i * 6000L, s, null) }
        assertEquals(15_000L, cutOf(ja, ja.map { Cue(it.t + 15_000, it.text) })!![0].by)
    }
}
