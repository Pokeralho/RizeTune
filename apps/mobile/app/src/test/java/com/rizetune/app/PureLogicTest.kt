package com.rizetune.app

import com.rizetune.app.data.SpotifyReader
import com.rizetune.app.data.clip
import com.rizetune.app.data.endsSession
import com.rizetune.app.data.errorText
import com.rizetune.app.live.throttleWait
import com.rizetune.app.offline.dropSent
import com.rizetune.app.offline.isPermanentRejection
import com.rizetune.app.playback.jamSpeed
import com.rizetune.app.playback.mixVolume
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionExpiryTest {
    @Test fun `401 to the current token ends the session`() = assertTrue(endsSession(401, "/api/likes", "a", "a"))
    @Test fun `401 to an older token is ignored`() = assertFalse(endsSession(401, "/api/likes", "old", "new"))
    @Test fun `401 without a token is ignored`() = assertFalse(endsSession(401, "/api/likes", null, null))
    @Test fun `wrong password on login is not an expiry`() = assertFalse(endsSession(401, "/api/auth/login", "a", "a"))
    @Test fun `other errors never end the session`() = assertFalse(endsSession(403, "/api/likes", "a", "a"))
    @Test fun `server error text or code`() {
        assertEquals("nope", errorText("""{"error":"nope"}""", 400))
        assertEquals("HTTP 502", errorText("<html>", 502))
        assertEquals("HTTP 500", errorText("""{"error":""}""", 500))
    }
}

class ScrobbleQueueTest {
    @Test fun `only sent events leave the queue, late appends stay`() {
        val queue = listOf("a", "b", "c", "d")
        assertEquals(listOf("c", "d"), dropSent(queue, setOf("a", "b")) { it })
    }
    @Test fun `a second flush of the same batch removes nothing new`() {
        // the old count-based trim dropped "c" here: two overlapping flushes both removed 2 items
        val afterFirst = dropSent(listOf("a", "b", "c"), setOf("a", "b")) { it }
        assertEquals(listOf("c"), dropSent(afterFirst, setOf("a", "b")) { it })
    }
    @Test fun `malformed batches are dropped, transient failures kept`() {
        assertTrue(isPermanentRejection(400)); assertTrue(isPermanentRejection(422)); assertTrue(isPermanentRejection(413))
        assertFalse(isPermanentRejection(null)); assertFalse(isPermanentRejection(401)); assertFalse(isPermanentRejection(500)); assertFalse(isPermanentRejection(429))
    }
}

class JamSyncTest {
    @Test fun `dead zone plays at normal speed`() = assertEquals(1f, jamSpeed(30, false))
    @Test fun `ahead slows down, behind speeds up`() {
        assertEquals(0.98f, jamSpeed(100, false))
        assertEquals(1.02f, jamSpeed(-100, false))
    }
    @Test fun `large drift or a fresh state seeks`() {
        assertNull(jamSpeed(500, false)); assertNull(jamSpeed(-181, false)); assertNull(jamSpeed(0, true))
    }
    @Test fun `ducking multiplies instead of overwriting`() {
        assertEquals(0.15f, mixVolume(1f, 1f, 0.15f, 1f), 1e-6f)
        assertEquals(0.5f * 0.15f, mixVolume(0.5f, 1f, 0.15f, 1f), 1e-6f)
        assertEquals(1f, mixVolume(2f, 1f, 1f, 1f), 0f)
        assertEquals(0f, mixVolume(1f, 0f, 1f, 1f), 0f)
    }
}

class ThrottleTest {
    @Test fun `first report goes out now`() = assertEquals(0L, throttleWait(0, 10_000, 300))
    @Test fun `a report inside the window waits for its end`() = assertEquals(200L, throttleWait(1_000, 1_100, 300))
    @Test fun `after the window it goes out now`() = assertEquals(0L, throttleWait(1_000, 1_400, 300))
}

class SpotifySanitizeTest {
    @Test fun `clip trims, strips control chars and bounds length`() {
        assertEquals("ab", clip("  a\u0000b \n", 10))
        assertEquals("abc", clip("abcdef", 3))
        assertNull(clip("   ", 5)); assertNull(clip(null, 5))
    }
    @Test fun `items keep known fields only`() {
        val raw = JSONArray()
            .put(JSONObject().put("id", "4uLU6hMCjMI75M1A2tKUQC").put("title", " Song ").put("artist", "A, B").put("durationMs", 200_000).put("evil", "x"))
            .put(JSONObject().put("title", ""))                                  // no title → dropped
            .put(JSONObject().put("title", "T").put("id", "../../x").put("durationMs", -5))
            .put("not an object")
        val out = SpotifyReader.sanitizeItems(raw)
        assertEquals(2, out.length())
        val a = out.getJSONObject(0)
        assertEquals("Song", a.getString("title")); assertEquals("4uLU6hMCjMI75M1A2tKUQC", a.getString("id")); assertEquals(200_000L, a.getLong("durationMs"))
        assertFalse(a.has("evil"))
        val b = out.getJSONObject(1)
        assertFalse(b.has("id")); assertFalse(b.has("durationMs"))
    }
}
