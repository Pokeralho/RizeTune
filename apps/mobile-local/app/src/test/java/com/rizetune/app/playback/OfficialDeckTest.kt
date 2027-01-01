package com.rizetune.app.playback

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OfficialDeckTest {
    private var now = 10_000L
    private val sent = mutableListOf<JSONObject>()
    private val needs = mutableListOf<Int>()
    private var starts = 0
    private var ends = 0
    private val gave = mutableListOf<String>()
    private val page = OfficialDeck.Screen { sent += it }
    private val deck: OfficialDeck = OfficialDeck({ now }, object : OfficialDeck.Listener {
        override fun changed() {}
        override fun started() { starts++ }
        override fun ended() { ends++ }
        override fun need(round: Int, session: Int) { needs += round }
        override fun gaveUp(message: String) { gave += message; deck.close() }
    })

    private val a = "aaaaaaaaaaa"; private val b = "bbbbbbbbbbb"; private val c = "ccccccccccc"
    private fun last(what: String) = sent.last { it.getString("do") == what }
    private fun orders() = sent.map { it.getString("do") }
    private fun say(id: String, ev: String, state: Int = -9, t: Double = 0.0, dur: Double = 0.0, code: Int = 0, refused: Boolean = false) =
        deck.hear(JSONObject().put("ev", ev).put("id", id).put("state", state).put("t", t).put("dur", dur).put("code", code).put("refused", refused))
    /** A song on the screen, its page ready. */
    private fun start(vararg ids: String, at: Long = 0, play: Boolean = true) {
        deck.seen(true); deck.open(at, play); deck.attach(page); deck.hear(JSONObject().put("ev", "ready")); deck.give(ids.toList(), deck.session)
    }

    @Test fun playsPausesSeeksAndEnds() {
        start(a, at = 5_000)
        assertEquals(a, last("load").getString("id")); assertEquals(5.0, last("load").getDouble("at"), 0.0); assertFalse(last("load").getBoolean("paused"))
        assertTrue(deck.waiting)
        say(a, "state", 1, 5.0, 200.0)
        assertEquals(1, starts); assertTrue(deck.wantsPlay); assertFalse(deck.waiting); assertEquals(200_000, deck.durationMs)
        now += 1_000; assertEquals(6_000, deck.positionMs())
        deck.pause(); assertEquals("pause", orders().last()); now += 5_000; assertEquals(6_000, deck.positionMs()); assertFalse(deck.wantsPlay)
        deck.play(); assertEquals("play", orders().last()); say(a, "state", 1, 6.0, 200.0); assertEquals(1, starts)
        deck.seek(100_000); assertEquals(100.0, last("seek").getDouble("t"), 0.0)
        say(a, "time", t = 6.2, dur = 200.0); assertEquals(100_000, deck.positionMs())   // not there yet
        now += 400; say(a, "time", t = 100.2, dur = 200.0); assertEquals(100_200, deck.positionMs())
        say(a, "state", 0, 200.0, 200.0)
        assertEquals(1, ends); assertFalse(deck.wantsPlay); assertTrue(gave.isEmpty())
        deck.play(); assertEquals(a, last("load").getString("id")); assertEquals(0.0, last("load").getDouble("at"), 0.0)
    }

    @Test fun triesTheOtherUploadsAndThenSaysWhy() {
        start(a, b)
        say(a, "error", code = 150); assertEquals(b, last("load").getString("id"))
        say(a, "state", 1); assertEquals(0, starts)   // late news of the one before
        say(b, "error", code = 150); assertEquals(listOf(0, 1), needs)
        deck.give(listOf(a, c), deck.session); assertEquals(c, last("load").getString("id"))   // the ones already tried don't come back
        say(c, "error", code = 101)
        assertEquals("O servidor de áudio está recusando esta internet, e o dono do vídeo não deixa tocar no player oficial", gave.single())
    }

    @Test fun nothingToTry() {
        start(); assertEquals(listOf(0, 1), needs)
        deck.give(emptyList(), deck.session); assertEquals(1, gave.size)
    }

    @Test fun givesUpOnWhatNeverStarts() {
        start(a, b)
        now += 20_000; deck.tick(); assertEquals(a, last("load").getString("id"))
        now += 30_000; deck.tick(); assertEquals(b, last("load").getString("id"))
        now += 2_000; say(b, "time", refused = true); assertTrue(needs == listOf(0))
        now += 3_000; say(b, "time", refused = true); assertEquals(listOf(0, 1), needs)
    }

    @Test fun withoutInternet() {
        start(a); deck.hear(JSONObject().put("ev", "net")); assertEquals("Sem internet", gave.single())
        deck.open(0, true); deck.attach(page); deck.give(listOf(a), deck.session)
        now += 46_000; deck.tick(); assertEquals(2, gave.size)   // the page never answered
    }

    @Test fun stopsOffTheScreenAndGoesOnAfter() {
        start(a); say(a, "state", 1, 0.0, 200.0); now += 3_000
        deck.seen(false); assertEquals("pause", orders().last()); say(a, "state", 2, 3.0, 200.0)
        assertFalse(deck.wantsPlay); now += 60_000; deck.tick(); assertEquals(3_000, deck.positionMs())
        deck.seen(true); assertEquals("play", orders().last()); assertTrue(deck.wantsPlay)
        // paused by the user: coming back doesn't start it
        say(a, "state", 1, 3.0, 200.0); deck.pause(); val n = sent.size
        deck.seen(false); deck.seen(true); assertFalse(orders().drop(n).contains("play")); assertFalse(deck.wantsPlay)
    }

    @Test fun neverStartsOffTheScreen() {
        deck.open(0, true); deck.attach(page); deck.hear(JSONObject().put("ev", "ready")); deck.give(listOf(a), deck.session)
        assertTrue(sent.isEmpty()); now += 100_000; deck.tick(); assertTrue(gave.isEmpty())
        deck.seen(true); assertEquals(a, last("load").getString("id"))
        say(a, "state", 1); deck.seen(false); say(a, "state", 1); assertEquals("pause", orders().last())   // it started late
    }

    @Test fun pausedBeforeItOpens() {
        start(a, play = false); assertTrue(last("load").getBoolean("paused"))
        now += 100_000; deck.tick(); assertTrue(gave.isEmpty())   // it waits as long as the user wants
        deck.seek(30_000); assertEquals("load", orders().last()); assertEquals(30.0, last("load").getDouble("at"), 0.0)
        deck.play(); assertEquals("play", orders().last()); now += 20_000; deck.tick(); assertTrue(gave.isEmpty())
    }

    @Test fun pausedOffTheScreenItStaysPaused() {
        start(a); say(a, "state", 1); deck.seen(false)
        assertTrue(deck.wanted); assertFalse(deck.wantsPlay)   // it would go on
        deck.pause(); deck.seen(true); assertFalse(deck.wantsPlay); assertNotEquals("play", orders().last())
    }

    @Test fun theUsersTouchInThePlayerCounts() {
        start(a); say(a, "state", 1, 0.0, 200.0)
        say(a, "state", 2, 9.0, 200.0); assertFalse(deck.wantsPlay); assertEquals(9_000, deck.positionMs())
        say(a, "state", 1, 9.0, 200.0); assertTrue(deck.wantsPlay)
    }

    @Test fun aNewPageGoesOnFromTheSamePlace() {
        start(a); say(a, "state", 1, 0.0, 200.0); now += 7_000
        deck.detach(page); now += 5_000; deck.attach(page); deck.hear(JSONObject().put("ev", "ready"))
        assertEquals(7.0, last("load").getDouble("at"), 0.0); assertFalse(last("load").getBoolean("paused"))
    }

    @Test fun answersForAnotherSongAreThrownAway() {
        start(a); val old = deck.session
        deck.open(0, true); deck.give(listOf(b), old)
        deck.hear(JSONObject().put("ev", "ready")); assertFalse(sent.any { it.optString("id") == b })
        deck.close(); val n = sent.size; deck.give(listOf(c), deck.session); deck.play(); deck.seek(5); assertEquals(n, sent.size)
    }
}
