package com.rizetune.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
import org.schabi.newpipe.extractor.exceptions.ParsingException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.coroutines.cancellation.CancellationException

class OnlineLogicTest {
    private val url = "https://rr1---sn-abc.googlevideo.com/videoplayback?expire=1765000000&ei=x&itag=140&clen=3456789&mime=audio%2Fmp4"

    @Test fun expiryAndLengthComeFromTheUrl() {
        assertEquals(1_765_000_000_000L, urlExpiryMs(url))
        assertEquals(3_456_789L, urlContentLength(url))
        assertNull(urlExpiryMs("https://example.com/a.m4a"))
        assertNull(urlContentLength("https://example.com/a.m4a?clen=0"))
    }

    @Test fun urlValidityKeepsTenMinutesOfMargin() {
        val exp = 1_765_000_000_000L
        assertTrue(urlStillValid(url, 0, exp - 11 * 60_000L))
        assertFalse(urlStillValid(url, 0, exp - 9 * 60_000L))
        assertFalse(urlStillValid(url, 0, exp + 1))
        // no deadline in the URL: trusted for 3 h after it was resolved
        assertTrue(urlStillValid("https://x/y", 1_000L, 1_000L + 2 * 3_600_000L))
        assertFalse(urlStillValid("https://x/y", 1_000L, 1_000L + 3 * 3_600_000L))
    }

    @Test fun fileTypeMatchesTheContainer() {
        assertEquals("m4a" to "audio/mp4", audioFileType(MediaFormat.M4A))
        assertEquals("webm" to "audio/webm", audioFileType(MediaFormat.WEBMA_OPUS))
        assertEquals("webm" to "audio/webm", audioFileType(MediaFormat.WEBMA))
        assertEquals("webm" to "audio/webm", audioFileType(null))
        assertEquals("opus" to "audio/ogg", audioFileType(MediaFormat.OPUS))
        assertEquals("mp3" to "audio/mpeg", audioFileType(MediaFormat.MP3))
    }

    @Test fun fileNamesAreSafe() {
        assertEquals("AC_DC - Back In Black.m4a", safeFileName("AC/DC", "Back In Black", "m4a"))
        assertEquals("A - B_ C_ D.webm", safeFileName("A", "B: C?  D", "webm"))
        assertEquals("hidden - x.m4a", safeFileName("..hidden", "x", "m4a"))
        assertEquals("musica.m4a", safeFileName("", " ", "m4a"))
        assertEquals("Só o título.m4a", safeFileName("", "Só o título", "m4a"))
        val long = safeFileName("A".repeat(300), "B", "m4a")
        assertTrue(long.length <= 124)
        assertTrue(long.endsWith(".m4a"))
    }

    @Test fun lyricsKeyIsStable() {
        assertEquals(lyricsKey("Björk", "Jóga", 305_400), lyricsKey("bjork", "joga", 305_999))
        assertFalse(lyricsKey("A", "B", 100_000) == lyricsKey("A", "B", 101_000))
        assertEquals(32, md5("x").length)
    }

    @Test fun lruEvictsTheLeastRecentlyUsed() {
        val l = Lru<String, Int>(2)
        l.put("a", 1); l.put("b", 2)
        l.get("a")
        l.put("c", 3)
        assertEquals(1, l.get("a"))
        assertNull(l.get("b"))
        assertEquals(2, l.size())
    }

    @Test fun errorsReadInPortuguese() {
        assertEquals("Sem internet", friendlyError(UnknownHostException("youtube.com")))
        assertEquals("A conexão caiu, tente de novo", friendlyError(SocketTimeoutException()))
        assertEquals("O servidor de áudio pediu verificação, tente mais tarde", friendlyError(ReCaptchaException("reCaptcha", "u")))
        assertEquals("Vídeo indisponível", friendlyError(AgeRestrictedContentException("age")))
        assertEquals("Vídeo indisponível", friendlyError(NoAudioException()))
        assertEquals("O servidor de áudio mudou algo, atualize o app", friendlyError(ParsingException("x")))
        assertEquals("Não achei uma versão confiável dessa música", friendlyError(NoMatchException()))
        assertEquals("Sem internet", friendlyError(StreamResolveException("Sem internet", UnknownHostException())))
        assertEquals("Sem internet", friendlyError(IOException("wrapper", UnknownHostException())))
        assertEquals("Algo deu errado, tente de novo", friendlyError(IllegalStateException("boom")))
    }

    @Test fun catchingLetsCancellationThrough() {
        assertTrue(catching { error("x") }.isFailure)
        assertEquals(2, catching { 1 + 1 }.getOrNull())
        var rethrown = false
        try { catching { throw CancellationException("gone") } } catch (e: CancellationException) { rethrown = true }
        assertTrue(rethrown)
    }
}
