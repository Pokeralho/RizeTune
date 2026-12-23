package com.rizetune.app.playback

import android.media.AudioDeviceInfo
import com.rizetune.app.Phrase
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The queue kept between starts, and when a headphone may start it. */
class ResumeTest {
    @Test fun `a short queue is kept whole and a long one around the song`() {
        assertEquals(0 until 5, SavedQueue.window(5, 3))
        assertEquals(0 until 400, SavedQueue.window(1000, 10))
        assertEquals(420 until 820, SavedQueue.window(1000, 500))
        assertEquals(600 until 1000, SavedQueue.window(1000, 999))
        for (i in listOf(0, 79, 80, 500, 999)) assertTrue("$i", i in SavedQueue.window(1000, i))
    }

    @Test fun `it comes back as it was saved`() {
        val q = SavedQueue(3, Phrase("Fila", "Queue"), listOf(SavedQueue.Entry(12, null, false), SavedQueue.Entry(-7, JSONObject().put("key", "yt:x"), true)))
        val b = SavedQueue.parse(q.toJson())!!
        assertEquals(3, b.from); assertEquals("Fila", b.source.pt); assertEquals("Queue", b.source.en)
        assertEquals(listOf(12, -7), b.entries.map { it.id })
        assertNull(b.entries[0].online); assertEquals("yt:x", b.entries[1].online!!.getString("key")); assertTrue(b.entries[1].podcast)
        assertTrue(b.covers(4)); assertFalse(b.covers(5)); assertFalse(b.covers(2))
    }

    @Test fun `a broken or empty file is no queue`() {
        assertNull(SavedQueue.parse("")); assertNull(SavedQueue.parse("{\"from\":0"))
        assertNull(SavedQueue.parse(SavedQueue(0, Phrase("a", "a"), emptyList()).toJson()))
    }

    @Test fun `what counts as headphones`() {
        assertEquals(Phones.WIRED, phonesOf(AudioDeviceInfo.TYPE_WIRED_HEADPHONES))
        assertEquals(Phones.WIRED, phonesOf(AudioDeviceInfo.TYPE_USB_HEADSET))
        assertEquals(Phones.BLUETOOTH, phonesOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        assertNull(phonesOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)); assertNull(phonesOf(AudioDeviceInfo.TYPE_HDMI))
    }

    @Test fun `it never starts over something else`() {
        assertTrue(mayStart(on = true, playing = false, inCall = false, othersPlaying = false))
        assertFalse(mayStart(on = false, playing = false, inCall = false, othersPlaying = false))
        assertFalse(mayStart(on = true, playing = true, inCall = false, othersPlaying = false))
        assertFalse(mayStart(on = true, playing = false, inCall = true, othersPlaying = false))
        assertFalse(mayStart(on = true, playing = false, inCall = false, othersPlaying = true))
    }
}
