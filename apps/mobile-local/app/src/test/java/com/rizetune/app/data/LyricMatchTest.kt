package com.rizetune.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same cases as infra/tests/local.test.mjs. */
class LyricMatchTest {
    private fun hit(t: String, a: String, s: Int, synced: String? = null, plain: String? = null) = LyricHit(t, a, s.toDouble(), synced, plain)

    @Test fun theSameSongTimedFirstNeverADifferentOne() {
        val hits = listOf(hit("Other Song", "Adele", 295, "[00:01.00]x"), hit("Hello", "Adele", 296, plain = "hello"), hit("Hello", "Adele", 299, "[00:01.00]hello"),
            hit("Hello", "Lionel Richie", 295, "[00:01.00]wrong"), hit("Hello", "Adele", 367, "[00:09.00]video"))
        val want = LyricName("Hello", "Adele")
        assertEquals("[00:01.00]hello", pickLyrics(hits, want, 295.0)!!.text)
        assertNull(pickLyrics(listOf(hits[0], hits[3]), want, 295.0))
        assertEquals("video" to false, pickLyrics(listOf(hits[4]), want, 295.0)!!.let { it.text to it.synced }) // another cut: no wrong times
        assertTrue(pickLyrics(listOf(hits[2]), LyricName("Hello", null), 295.0)!!.synced)
        assertNull(pickLyrics(listOf(hits[4]), LyricName("Hello", null), 295.0))
    }
    @Test fun `an artist filed under a slightly longer name, when title and length are the same`() {
        fun pick(filed: String, secs: Int, title: String = "Rua de Papel", artist: String = "Fula") = pickLyrics(listOf(hit(title, filed, secs, "[00:01.00]x")), LyricName("Rua de Papel", artist), 200.0)
        assertTrue(pick("FulaB Dina", 201)!!.synced); assertTrue(pick("Fula", 200, artist = "FulaB")!!.synced)
        assertNull(pick("FulaB", 206)); assertNull(pick("Fulanito", 200)); assertNull(pick("Beto", 200)); assertNull(pick("FulaB", 200, "Rua de Papel e Tinta"))
    }

    @Test fun theSongBehindAnUploadTitle() {
        fun first(t: String, a: String) = lyricNames(t, a).first().let { "${it.artist} / ${it.title}" }
        fun has(t: String, a: String, artist: String, title: String) = assertTrue("$t: ${lyricNames(t, a)}", LyricName(title, artist) in lyricNames(t, a))
        assertEquals("VMZ / Redento", first("Redento", "VMZ"))
        has("VMZ - REDENTO (Ichigo) ft. Rodrigo Zin", "VMZ", "VMZ", "REDENTO")
        has("Redento (Ichigo) (part. Rodrigo Zin)", "VMZ", "VMZ", "Redento")
        assertEquals("VMZ / REDENTO", first("REDENTO | VMZ (Prod. WB)", "VMZ Oficial"))
        has("Banda Tal - Uma Música Pt. 2 (Clipe Oficial)", "Canal Qualquer", "Banda Tal", "Uma Música Pt. 2")
        assertEquals("Queen / Bohemian Rhapsody", first("Bohemian Rhapsody - Remastered 2011", "Queen"))
        assertEquals("Linkin Park / Numb", first("Numb [Official Music Video]", "Linkin Park - Topic"))
        assertEquals("Someone / Sequel (Part. 2)", first("Sequel (Part. 2)", "Someone"))
        assertEquals("VMZ REDENTO", searchWords("VMZ - REDENTO (Ichigo) ft. Rodrigo Zin", "VMZ"))
    }

    @Test fun looksOnWithTheOtherNames() {
        val db = listOf(hit("Redento", "VMZ, Rodrigo Zin", 276, plain = "letra")); var asked = 0
        val f = findLyrics("VMZ - REDENTO (Ichigo) ft. Rodrigo Zin", "VMZ", 290.0, { asked++; emptyList() }) { q -> asked++; if ((q["track_name"] ?: q["q"])!!.lowercase().endsWith("redento")) db else emptyList() }
        assertEquals("letra", f!!.text); assertTrue(asked <= 6)
        assertNull(findLyrics("Nada", "X", 100.0, { emptyList() }) { emptyList() })
    }

    @Test fun anArtistWrittenInAnotherWayDoesNotHideTheSong() {
        val db = listOf(hit("Botas de Vidro", "Fulano", 137, "[00:01.00]verso", "verso"), hit("Botas de Vidro", "Outra Pessoa", 166, plain = "errada"))
        // like LRCLIB: every word has to be there
        val search = { q: Map<String, String> -> db.filter { h -> words("${h.artist} ${h.title}").containsAll(words(q.values.joinToString(" "))) } }
        for (a in listOf("Acústico Fulano", "F u l a n o", "Fulano Ao Vivo - Topic")) {
            assertEquals(a, "verso", findLyrics("Botas de Vidro", a, 166.0, { emptyList() }, search)?.text)
            assertEquals(a, 137.0, findTimed("Botas de Vidro", a, 166.0, search).first().secs, 0.0)
            assertEquals(a, "Fulano", searchTyped("$a Botas de Vidro", "Botas de Vidro", a, search).first().artist)
        }
        assertEquals("Fulano Botas de Vidro", searchWords("Botas de Vidro", "F u l a n o"))
        assertNull(findLyrics("Botas de Vidro", "Beltrano", 137.0, { emptyList() }, search))   // someone else's song stays out
        assertTrue(searchTyped("outra coisa", "Botas de Vidro", "Fulano", search).isEmpty())
    }

    @Test fun theListToPickFrom() {
        val l = lyricChoices(listOf(hit("A", "B", 100, plain = "p"), hit("A", "B", 200, "[00:01.00]longe"), hit("A", "B", 101, "[00:01.00]t"), hit("vazia", "", 0)), 100.0)
        assertEquals(listOf(true to "[00:01.00]t", false to "p", false to "longe"), l.map { it.synced to it.text })
    }
}
