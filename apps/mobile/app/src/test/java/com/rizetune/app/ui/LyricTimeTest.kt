package com.rizetune.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LyricTimeTest {
    @Test fun `one song and every song add up, and each is changed on its own`() {
        var t = LyricTimes().with(null, -250).with(7, 1000)
        assertEquals(750L, t.shift(7)); assertEquals(-250L, t.shift(8)); assertEquals(-250L, t.shift(null))
        t = t.with(7, 0)
        assertEquals(LyricTimes(-250), t)
    }
    @Test fun `what is stored survives a round trip, and broken values read as none`() {
        val t = LyricTimes().with(null, 500).with(-12, 9_999_999)
        assertEquals(LyricTimes.MAX, t.own(-12))
        assertEquals(t, LyricTimes.read(t.write()))
        for (bad in listOf(null, "", "x", ";;", "a;b:c,3", "0;4:")) assertEquals(LyricTimes(), LyricTimes.read(bad))
    }
    @Test fun `marking the line being sung puts it on the clock`() {
        val before = LyricTimes().with(null, 250).with(7, 1000)
        val t = before.tap(7, 40_450, 61_000 + before.shift(7))
        assertEquals(40_450L, 61_000 + t.shift(7)); assertEquals(250L, t.all); assertEquals(before, before.tap(null, 1, 2))
    }
    @Test fun `the list of songs does not grow for ever`() {
        val t = (0 until LyricTimes.CAP + 20).fold(LyricTimes()) { a, i -> a.with(i, 250) }
        assertEquals(LyricTimes.CAP, t.by.size); assertEquals(0L, t.own(0)); assertEquals(250L, t.own(LyricTimes.CAP + 19))
    }
    @Test fun `the correction as it is shown`() {
        assertEquals("0 s", showTime(0, true)); assertEquals("+1,25 s", showTime(1250, true)); assertEquals("−0.5 s", showTime(-500, false)); assertEquals("+10 s", showTime(10_000, true))
    }
}
