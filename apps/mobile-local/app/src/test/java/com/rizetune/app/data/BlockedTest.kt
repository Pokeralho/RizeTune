package com.rizetune.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException
import java.io.IOException
import java.net.UnknownHostException

class BlockedTest {
    private val min = 60_000L

    @Test fun restsLongerAfterEachRefusal() {
        val r = Rest(null) {}
        var now = 1_000_000L
        assertEquals(0, r.left(1, now))
        for (m in listOf(15, 30, 60, 120, 120)) {
            r.refused(1, now); assertEquals(m * min, r.left(1, now))
            now += m * min; assertEquals(0, r.left(1, now))
        }
        r.allowed(); r.refused(1, now)
        assertEquals(15 * min, r.left(1, now))
    }

    @Test fun songsRefusedTogetherCountOnce() {
        val r = Rest(null) {}
        r.refused(1, 0); r.refused(1, 500); r.refused(1, 900)
        assertEquals(15 * min, r.left(1, 0))
    }

    @Test fun anotherNetworkIsAskedAtOnce() {
        val r = Rest(null) {}
        r.refused(1, 0); r.refused(1, 15 * min)
        assertEquals(0, r.left(2, 15 * min))
        r.refused(2, 15 * min)
        assertEquals(15 * min, r.left(2, 15 * min))
    }

    @Test fun theRestOutlivesTheApp() {
        var kept = ""
        Rest(null) { kept = it }.apply { refused(7, 1000); }
        val again = Rest(kept) { kept = it }
        assertEquals(14 * min, again.left(7, 1000 + min))
        again.refused(7, 1000 + 15 * min)
        assertEquals(30 * min, again.left(7, 1000 + 15 * min))
        for (bad in listOf("", "x|y|z", "1|2", "99999999999999999999|1|1")) assertEquals(0, Rest(bad) {}.left(1, 5))
    }

    @Test fun aClockSetBackDoesNotRestForever() {
        val r = Rest(null) {}
        r.refused(1, 100 * 3_600_000L)
        assertEquals(0, r.left(1, 0))
    }

    @Test fun refusalsAreToldFromOtherErrors() {
        for (e in listOf(ReCaptchaException("x", "u"), SignInConfirmNotBotException("x"), RestingException())) {
            assertTrue(refusedByCheck(StreamResolveException("m", e)))
            assertEquals("O servidor de áudio pediu verificação, tente mais tarde", friendlyError(e))
        }
        assertFalse(refusedByCheck(NoMatchException())); assertFalse(refusedByCheck(UnknownHostException())); assertFalse(refusedByCheck(null))
        assertTrue(droppedConnection(UnknownHostException())); assertTrue(droppedConnection(RuntimeException(IOException("reset"))))
        assertFalse(droppedConnection(NoMatchException())); assertFalse(droppedConnection(IllegalStateException("no space")))
    }

    @Test fun waitingDownloadsSurviveTheFile() {
        val a = Want("yt:1", "Um", "A", null, 1000, null, ytUrl = "https://www.youtube.com/watch?v=abcdefghijk")
        val b = Want("dz:2", "Dois", "B", "Disco", 2000, "https://x/c.jpg", deezerId = 2)
        val back = waitingOf(waitingJson(listOf(a, b)))
        assertEquals(listOf("yt:1", "dz:2"), back.keys.toList())
        assertEquals(a, back["yt:1"]); assertEquals(b, back["dz:2"])
        assertEquals(1, waitingOf("""[{"title":"no key"}, 5, {"key":"k","title":"t"}]""").size)
        assertTrue(waitingOf("").isEmpty()); assertTrue(waitingOf("{}").isEmpty())
    }
}
