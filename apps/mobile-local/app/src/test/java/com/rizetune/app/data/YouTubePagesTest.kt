package com.rizetune.app.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubePagesTest {
    private fun y(title: String, channel: String, sec: Long = 200, id: String = title) = YtItem("u:$id", title, channel, sec * 1000, null)

    @Test fun theSessionNeedsTheAccountCookies() {
        assertFalse(signedIn(null))
        assertFalse(signedIn("VISITOR_INFO1_LIVE=a; LOGIN_INFO=x"))
        assertTrue(signedIn("VISITOR_INFO1_LIVE=a; SAPISID=b"))
        assertFalse(sessionComplete("VISITOR_INFO1_LIVE=a; SAPISID=b"))
        assertTrue(sessionComplete("LOGIN_INFO=x=y; __Secure-3PAPISID=b"))
        assertEquals("G1 Y0", sessionCode("SAPISID=secret"))
    }

    @Test fun theLoginWindowNeverWaitsForever() {
        val google = "SAPISID=b"; val full = "SAPISID=b; LOGIN_INFO=x"
        assertEquals(LoginStep.WAIT, loginStep(full, null, false))                  // still on Google's page
        assertEquals(LoginStep.READ, loginStep(full, 0, false))
        assertEquals(LoginStep.WAIT, loginStep(google, 1_000, false))
        assertEquals(LoginStep.SIGN_IN_AGAIN, loginStep(google, 3_000, false))      // Google's half only: go through /signin
        assertEquals(LoginStep.READ, loginStep(google, 3_000, true))                // still half: let the account page decide
        assertEquals(LoginStep.WAIT, loginStep(null, 4_000, false))
        assertEquals(LoginStep.NO_ACCOUNT, loginStep(null, 6_000, false))
    }

    @Test fun pageDataIsFoundInTheHtml() {
        assertEquals(1, pageData("""<script nonce="x">var ytInitialData = {"a":1};</script><script>y</script>""")!!.getInt("a"))
        assertEquals("};", pageData("""<script>window["ytInitialData"] = {"a":"};"};</script>""")!!.getString("a"))
        assertNull(pageData("<html></html>"))
        assertTrue(pageSignedIn("""ytcfg.set({"LOGGED_IN":true})"""))
        assertFalse(pageSignedIn("""ytcfg.set({"LOGGED_IN":false})"""))
    }

    @Test fun videosFromBothLayouts() {
        val v = pageVideos(JSONObject("""{"c":[
          {"playlistVideoRenderer":{"videoId":"aaaaaaaaaaa","title":{"runs":[{"text":"One"}]},"shortBylineText":{"runs":[{"text":"Ana - Topic"}]},"lengthText":{"simpleText":"3:05"},"thumbnail":{"thumbnails":[{"url":"s","width":1},{"url":"//b","width":9}]}}},
          {"videoRenderer":{"videoId":"bbbbbbbbbbb","title":{"runs":[{"text":"Live now"}]}}},
          {"lockupViewModel":{"contentId":"ccccccccccc","contentType":"LOCKUP_CONTENT_TYPE_VIDEO","contentImage":{"thumbnailViewModel":{"image":{"sources":[{"url":"t","width":5}]},"overlays":[{"x":{"badges":[{"thumbnailBadgeViewModel":{"text":"1:02:03"}}]}}]}},
            "metadata":{"lockupMetadataViewModel":{"title":{"content":"Two"},"metadata":{"contentMetadataViewModel":{"metadataRows":[{"metadataParts":[{"text":{"content":"Beto"}},{"text":{"content":"1 mi"}}]}]}}}}}},
          {"playlistVideoRenderer":{"videoId":"aaaaaaaaaaa","title":{"simpleText":"One again"},"lengthText":{"simpleText":"3:05"}}}]}"""))
        assertEquals(listOf("One", "Two"), v.map { it.title })
        assertEquals(listOf("Ana - Topic", "Beto"), v.map { it.channel })
        assertEquals(listOf(185_000L, 3_723_000L), v.map { it.durationMs })
        assertEquals(listOf<String?>("https://b", "t"), v.map { it.thumb })
    }

    @Test fun playlistsWithoutTheAutomaticOnes() {
        fun lock(id: String, t: String) = """{"lockupViewModel":{"contentId":"$id","contentType":"LOCKUP_CONTENT_TYPE_PLAYLIST","contentImage":{"b":{"text":"1.234 vídeos"}},"metadata":{"lockupMetadataViewModel":{"title":{"content":"$t"}}}}}"""
        val p = pagePlaylists(JSONObject("""{"c":[${lock("WL", "Assistir mais tarde")},${lock("LL", "Curtidos")},${lock("RDabc", "Mix")},${lock("PL1", "Treino")}]}"""))
        assertEquals(listOf("Treino"), p.map { it.title })
        assertEquals(1234L, p[0].count)
        assertEquals("https://www.youtube.com/playlist?list=PL1", p[0].url)
    }

    @Test fun onlySongsCount() {
        assertTrue(songness(y("Song", "Band - Topic")) == 1.0)
        assertTrue(songness(y("Band - Song (Official Video)", "Some Label")) > 0)
        assertTrue(songness(y("Band - Song", "Band")) > 0)
        assertEquals(0.0, songness(y("Jogo - gameplay ep 3", "Jogo")), 0.0)
        assertEquals(0.0, songness(y("Uma receita de bolo", "Cozinha")), 0.0)
        assertEquals(0.0, songness(y("Band - Song", "Band", sec = 3600)), 0.0)
    }

    @Test fun artistAndTitleOfAVideo() {
        assertEquals("Band" to "Song", artistAndTitle(y("Band - Song (Official Video)", "Label")))
        assertEquals("Band, Other" to "SONG", artistAndTitle(y("SONG (Video Oficial) - Band, Other", "Band")))
        assertEquals("Band" to "Song (Live)", artistAndTitle(y("Song (Live)", "Band - Topic")))
        assertEquals("Band" to "Song (Acústico)", artistAndTitle(y("Acústico Band - Song", "B a n d")))
        assertEquals("Live Band" to "Song", artistAndTitle(y("Live Band - Song", "Live Band")))   // the word is part of the name
        assertEquals("Band" to "FN ft. X", artistAndTitle(y("Band - FN ( Video Lyric ) ft. X", "Band")))
    }

    @Test fun favouritesPutRepeatedAndRecentFirst() {
        val a = y("A", "X - Topic"); val b = y("B", "X - Topic"); val c = y("Vlog", "Z")
        assertEquals(listOf(b, a), favouriteSongs(listOf(a, c, b), listOf(b)))
    }

    @Test fun loginStaysOnGoogle() {
        assertTrue(com.rizetune.app.ui.loginPageOk("https", "accounts.google.com"))
        assertTrue(com.rizetune.app.ui.loginPageOk("https", "accounts.google.com.br"))
        assertTrue(com.rizetune.app.ui.loginPageOk("https", "www.youtube.com"))
        assertFalse(com.rizetune.app.ui.loginPageOk("http", "accounts.google.com"))
        assertFalse(com.rizetune.app.ui.loginPageOk("https", "google.com.evil.net"))
        assertFalse(com.rizetune.app.ui.loginPageOk("https", "evilgoogle.com"))
        assertFalse(com.rizetune.app.ui.loginPageOk("intent", null))
    }
}
