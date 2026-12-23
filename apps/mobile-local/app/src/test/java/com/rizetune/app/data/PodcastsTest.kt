package com.rizetune.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Telling music from podcasts and from everything else. */
class PodcastsTest {
    private var n = 0
    private fun y(title: String, channel: String, minutes: Double) = YtItem("https://www.youtube.com/watch?v=" + "%011d".format(++n), title, channel, (minutes * 60_000).toLong(), null)
    private fun song(i: Int) = y("Banda $i - Canção $i (Official Video)", "Banda $i", 3.5)

    @Test fun `an episode is long and says so`() {
        assertTrue(isEpisode(y("Conversa sobre ciência", "Exemplo Podcast", 90.0)))
        assertTrue(isEpisode(y("FULANO DE TAL - Conversa #123", "Conversa", 120.0)))
        assertTrue(isEpisode(y("Episódio 12: o começo", "Canal", 40.0)))
        assertFalse("a cut", isEpisode(y("Melhor corte do podcast", "Exemplo Podcast", 4.0)))
        assertFalse("a DJ set", isEpisode(y("Techno Mix #12", "DJ Exemplo", 60.0)))
        assertFalse("a full album", isEpisode(y("Banda - Disco (Full Album)", "Banda", 45.0)))
        assertFalse("a song", isEpisode(song(1)))
    }

    @Test fun `a playlist is what its videos are`() {
        assertEquals(ListKind.MUSIC, listKind("Treino", List(10, ::song)))
        assertEquals(ListKind.MUSIC, listKind("Favoritas", List(4, ::song) + List(6) { y("Canção solta $it", "Alguém", 3.0) }))
        assertEquals(ListKind.PODCAST, listKind("Para ouvir", List(6) { y("Convidado $it", "Exemplo Podcast", 80.0) }))
        assertEquals(ListKind.OTHER, listKind("Receitas", List(10) { y("Bolo de cenoura $it", "Cozinha", 8.0) }))
        assertEquals(ListKind.OTHER, listKind("Jogos", List(10) { y("Gameplay parte $it", "Canal de jogos", 25.0) }))
        assertEquals("a few songs among videos", ListKind.OTHER, listKind("Salvos", listOf(song(1)) + List(9) { y("Aula $it", "Escola", 50.0) }))
    }

    @Test fun `a playlist nobody could read goes by its name`() {
        assertEquals(ListKind.MUSIC, listKind("Rock", emptyList()))
        assertEquals(ListKind.PODCAST, listKind("Meus podcasts", emptyList()))
        assertEquals(ListKind.OTHER, listKind("Tutorial de violão", emptyList()))
    }

    @Test fun `a song is never dropped for a doubtful name`() {
        assertFalse(notSong(y("Muro, Part 2", "Banda", 6.0)))
        assertFalse(notSong(y("News", "Banda", 3.0)))
        assertTrue(notSong(y("Gameplay do dia", "Canal", 5.0)))
        assertTrue(notSong(y("Convidado", "Exemplo Podcast", 90.0)))
    }

    @Test fun `podcast files`() {
        assertTrue(podcastFile(true, "/storage/emulated/0/Music/a.mp3", null, null, "a", 1000))
        assertTrue(podcastFile(false, "/storage/emulated/0/Podcasts/Programa/a.mp3", null, null, "a", 1000))
        assertTrue(podcastFile(false, "/storage/emulated/0/Music/a.mp3", "Podcast", null, "a", 1000))
        assertFalse("a song about one", podcastFile(false, "/storage/emulated/0/Music/podcasts.mp3", "Rock", "Podcast", "Podcast", 200_000))
        assertFalse(podcastFile(false, "/storage/emulated/0/Music/a.mp3", "Rock", "Disco", "Canção", 900_000))
    }

    @Test fun `old playlists read from a link are still recognized`() {
        assertTrue(importedByLink("Importada do YouTube"))
        assertTrue(importedByLink(importedFrom("link")))
        assertFalse(importedByLink("Importada do Spotify"))
        assertEquals("Importada por link", aboutLabel("Importada do YouTube"))
        assertEquals("Importada do Spotify", aboutLabel("Importada do Spotify"))
        assertEquals("minhas do verão", aboutLabel("minhas do verão"))
    }
}
