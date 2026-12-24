package com.rizetune.app.data

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

/** Artist pages from the public catalogue, and which picture of a video is shown. */
class WebArtistsTest {
    private val asked = mutableListOf<String>()
    private fun web(answers: (String) -> String) = WebArtists { url -> asked += url; JSONObject(answers(url)) }
    private fun artist(id: Int, name: String) = """{"id":$id,"name":"$name","picture_xl":"https://img.example/artist/abc/x.jpg"}"""

    @Test fun `a credit is looked up whole, then by its first name`() {
        assertEquals(listOf("Fulano, Beltrano & Cia", "Fulano"), artistNames("Fulano, Beltrano & Cia"))
        assertEquals(listOf("Fulano feat. Sicrano", "Fulano"), artistNames("Fulano feat. Sicrano"))
        assertEquals(listOf("BandaVEVO", "Banda"), artistNames("BandaVEVO"))
        assertEquals(listOf("Banda - Topic", "Banda"), artistNames("Banda - Topic"))
        assertEquals(listOf("Banda"), artistNames(" Banda "))
    }

    @Test fun `only the same name is the same artist`() {
        assertTrue(sameName("Águas Claras", "aguas claras"))
        assertTrue(sameName("A.B.C", "ABC"))
        assertFalse(sameName("Águas", "Águas Claras"))
        assertFalse(sameName("!!!", "???"))
        assertTrue(sameName("東京", "東京"))
        assertFalse(knownArtist(NO_ARTIST.pt)); assertFalse(knownArtist(VARIOUS.pt)); assertFalse(knownArtist(" "))
    }

    @Test fun `a similar name is not taken for the artist`() = runBlocking {
        val w = web { """{"data":[${artist(1, "Fulano de Tal")},${artist(2, "FULANO")}]}""" }
        assertEquals(2L, w.named("Fulano feat. Sicrano")?.id)
        val n = asked.size; w.named("Fulano feat. Sicrano"); assertEquals("remembered", n, asked.size)
        assertNull(w.named("Outra Pessoa"))
    }

    @Test fun `a page has songs, records and similar artists`() = runBlocking {
        val w = web { u -> when {
            "/top" in u -> """{"data":[{"id":10,"title":"Um","duration":200,"artist":{"name":"Banda"},"album":{"title":"Disco","cover_xl":"https://img.example/c.jpg"}}]}"""
            "/albums" in u -> """{"data":[{"id":20,"title":"Disco","release_date":"2019-01-02","record_type":"album"},{"id":21,"title":"Novo","release_date":"2024-01-02","record_type":"single"},{"id":22,"title":"disco","release_date":"2019-01-02","record_type":"album"}]}"""
            else -> """{"error":{"message":"Quota limit exceeded"}}"""
        } }
        val p = w.page(WebArtist(5, "Banda", null))
        assertEquals(listOf("Um"), p.top.map { it.title }); assertEquals(200_000L, p.top[0].durationMs)
        assertEquals("newest first, each once", listOf("Novo", "Disco"), p.albums.map { it.title })
        assertEquals(Release.SINGLE, p.albums[0].kind); assertEquals("Banda", p.albums[0].artist)
        assertTrue("the similar ones may be missing", p.similar.isEmpty())
    }

    @Test fun `a refusal is an error, not an empty page`() {
        assertThrows(IOException::class.java) { runBlocking { web { """{"error":{"message":"Quota limit exceeded"}}""" }.page(WebArtist(5, "Banda", null)) } }
    }

    @Test fun `songs of an album take its cover`() = runBlocking {
        val (a, songs) = web { """{"id":20,"title":"Disco","artist":{"name":"Banda"},"cover_xl":"https://img.example/c.jpg","release_date":"0000-00-00","record_type":"ep","tracks":{"data":[{"id":1,"title":"Um","duration":100,"artist":{"name":"Banda"}},{"id":2,"title":"Dois","duration":90}]}}""" }.album(20)
        assertEquals(Release.EP, a.kind); assertNull(a.year)
        assertEquals(listOf("Um", "Dois"), songs.map { it.title })
        assertTrue(songs.all { it.cover == "https://img.example/c.jpg" && it.album == "Disco" && it.artist == "Banda" })
    }

    @Test fun `an artist with no photo has no picture`() {
        assertNull(webArtist(JSONObject("""{"id":1,"name":"A","picture_xl":"https://img.example/images/artist//1000x1000.jpg"}"""))!!.picture)
    }

    @Test fun `the picture is the sharpest that fits`() {
        val l = listOf(Shot(360, true, true, false), Shot(720, false, false, true), Shot(720, true, true, true), Shot(1080, true, true, true), Shot(480, true, true, true))
        assertEquals(2, pickPicture(l, 720)); assertEquals(4, pickPicture(l, 480))
        assertEquals("nothing small enough", 0, pickPicture(listOf(Shot(1080, true, true, true)), 720))
        assertNull(pickPicture(emptyList(), 720))
    }

    @Test fun `a video by somebody else is left out`() {
        fun y(title: String, channel: String) = YtItem("https://www.youtube.com/watch?v=00000000001", title, channel, 200_000, null)
        assertTrue(byArtist(y("Banda Azul - Canção", "Qualquer"), "Banda Azul")); assertTrue(byArtist(y("Canção", "bandaazul"), "Banda Azul"))
        assertFalse(byArtist(y("Teste de som", "Outro canal"), "Banda Azul"))
    }

    @Test fun `long videos are not songs`() {
        fun y(min: Int) = YtItem("https://www.youtube.com/watch?v=00000000001", "Show completo", "Banda", min * 60_000L, null)
        assertFalse(longVideo(y(8))); assertTrue(longVideo(y(75)))
    }
}
