package com.rizetune.app.playback

import com.rizetune.app.playback.AbLoop.Check
import com.rizetune.app.playback.AbLoop.Range
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AbLoopTest {
    // ---------------------------------------------------------------- times
    @Test fun parsesClockTimes() {
        assertEquals(80_000L, AbLoop.parseClock("1:20"))
        assertEquals(80_500L, AbLoop.parseClock("01:20.5"))
        assertEquals(80_500L, AbLoop.parseClock(" 1:20,5 "))
        assertEquals(3_723_000L, AbLoop.parseClock("1:02:03"))
        assertEquals(80_000L, AbLoop.parseClock("80"))
        assertEquals(80_500L, AbLoop.parseClock("80,5"))
        assertEquals(0L, AbLoop.parseClock("0:00"))
        assertEquals(605_000L, AbLoop.parseClock("10:05"))
    }

    @Test fun rejectsWhatIsNotATime() {
        for (s in listOf(null, "", "  ", "abc", "1:60", "1:2:3:4", "-1:20", "1:", ":20", "1:60:00", "1::20", "1:20a")) assertNull(s, AbLoop.parseClock(s))
    }

    @Test fun formatsClockTimes() {
        assertEquals("0:00", AbLoop.clock(0))
        assertEquals("0:00", AbLoop.clock(-5))
        assertEquals("1:20", AbLoop.clock(80_999))
        assertEquals("1:20.5", AbLoop.clock(80_500, tenths = true))
        assertEquals("1:20", AbLoop.clock(80_000, tenths = true))
        assertEquals("1:21", AbLoop.clock(80_960, tenths = true))
        assertEquals("1:02:03", AbLoop.clock(3_723_000))
        assertEquals("12:05", AbLoop.clock(725_000))
    }

    @Test fun clockRoundTrips() {
        for (ms in listOf(0L, 5_000L, 80_500L, 599_900L, 3_723_400L)) assertEquals(ms, AbLoop.parseClock(AbLoop.clock(ms, tenths = true)))
    }

    // ---------------------------------------------------------------- validation
    @Test fun acceptsAGoodLoop() {
        assertEquals(Check.Ok(Range(80_000, 100_000)), AbLoop.check(80_000, 100_000, 200_000))
        assertEquals(Check.Ok(Range(80_000, 100_000)), AbLoop.check(80_000, 100_000, 0)) // length unknown
    }

    @Test fun refusesBNotMoreThanASecondAfterA() {
        assertEquals('b', (AbLoop.check(80_000, 80_000, 200_000) as Check.Bad).field)
        assertEquals('b', (AbLoop.check(80_000, 70_000, 200_000) as Check.Bad).field)
        assertTrue(AbLoop.check(80_000, 81_000, 200_000) is Check.Bad)
        assertTrue(AbLoop.check(80_000, 81_001, 200_000) is Check.Ok)
    }

    @Test fun refusesMissingOrOutsideTimes() {
        assertEquals('a', (AbLoop.check(null, 100_000, 200_000) as Check.Bad).field)
        assertEquals('b', (AbLoop.check(80_000, null, 200_000) as Check.Bad).field)
        assertEquals('a', (AbLoop.check(200_000, 210_000, 200_000) as Check.Bad).field)
        assertEquals('b', (AbLoop.check(80_000, 201_000, 200_000) as Check.Bad).field)
    }

    @Test fun bJustPastTheEndIsTheEnd() {
        assertEquals(Check.Ok(Range(80_000, 200_000)), AbLoop.check(80_000, 200_400, 200_000))
        assertTrue(AbLoop.check(199_500, 200_400, 200_000) is Check.Bad) // clamped to the end, then too short
    }

    // ---------------------------------------------------------------- the jump
    @Test fun jumpsBackAtBAndPastIt() {
        val l = Range(10_000, 20_000)
        assertEquals(-1L, AbLoop.jump(5_000, l))
        assertEquals(-1L, AbLoop.jump(15_000, l))
        assertEquals(-1L, AbLoop.jump(19_969, l))
        assertEquals(10_000L, AbLoop.jump(19_970, l))
        assertEquals(10_000L, AbLoop.jump(20_000, l))
        assertEquals(10_000L, AbLoop.jump(60_000, l)) // a seek past B goes back to A, like the web
        assertEquals(-1L, AbLoop.jump(60_000, null))
        assertEquals(19_970L, AbLoop.armAt(l))
        assertEquals(10_000L, AbLoop.armAt(Range(10_000, 10_010)))
    }

    @Test fun markerFractions() {
        assertEquals(0.5f, AbLoop.frac(50, 100), 0f)
        assertEquals(1f, AbLoop.frac(150, 100), 0f)
        assertEquals(0f, AbLoop.frac(50, 0), 0f)
    }

    // ---------------------------------------------------------------- remembered loops (LRU)
    @Test fun storeRoundTripsAndSkipsJunk() {
        val list = AbLoop.with(AbLoop.with(emptyList(), "1", Range(1_000, 5_000)), "-7", Range(0, 2_000))
        val back = AbLoop.read(AbLoop.write(list))
        assertEquals(list, back)
        assertEquals(Range(0, 2_000), AbLoop.find(back, "-7"))
        assertNull(AbLoop.find(back, "2"))
        assertEquals(emptyList<AbLoop.Saved>(), AbLoop.read(null))
        assertEquals(emptyList<AbLoop.Saved>(), AbLoop.read("not json"))
        assertEquals(listOf(AbLoop.Saved("3", 1, 9)), AbLoop.read("""[["3",1,9],["4",9,1],["5",1],{"x":1},["",1,9]]"""))
    }

    @Test fun setReplacesAndMovesToTheRecentEnd() {
        var l = AbLoop.with(emptyList(), "a", Range(0, 2_000))
        l = AbLoop.with(l, "b", Range(0, 3_000))
        l = AbLoop.with(l, "a", Range(1_000, 4_000))
        assertEquals(listOf("b", "a"), l.map { it.key })
        assertEquals(Range(1_000, 4_000), AbLoop.find(l, "a"))
        l = AbLoop.with(l, "b", null)
        assertEquals(listOf("a"), l.map { it.key })
    }

    @Test fun capDropsTheLeastRecentlyUsed() {
        var l = emptyList<AbLoop.Saved>()
        for (i in 0 until AbLoop.CAP + 5) l = AbLoop.with(l, "$i", Range(0, 2_000))
        assertEquals(AbLoop.CAP, l.size)
        assertNull(AbLoop.find(l, "0"))
        assertEquals("5", l.first().key)
        // playing song 5 again keeps it when a new one comes in; 6 goes instead
        l = AbLoop.touch(l, "5")
        l = AbLoop.with(l, "new", Range(0, 2_000))
        assertEquals(Range(0, 2_000), AbLoop.find(l, "5"))
        assertNull(AbLoop.find(l, "6"))
        assertEquals(l, AbLoop.touch(l, "missing"))
    }
}
