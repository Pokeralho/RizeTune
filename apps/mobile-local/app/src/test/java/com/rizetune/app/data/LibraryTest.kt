package com.rizetune.app.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryTest {
    private val m = "/storage/emulated/0"

    // ---------------------------------------------------------------- folders
    @Test fun noRulesKeepsEverything() {
        assertTrue(folderIncluded("$m/Music", FolderRules()))
        assertTrue(folderIncluded("", FolderRules(exclude = setOf(m))))
    }

    @Test fun deepestRuleWins() {
        val r = FolderRules(include = setOf("$m/Music/Keep"), exclude = setOf("$m/Music"))
        assertFalse(folderIncluded("$m/Music", r))
        assertFalse(folderIncluded("$m/Music/Other", r))
        assertTrue(folderIncluded("$m/Music/Keep", r))
        assertTrue(folderIncluded("$m/Music/Keep/Album", r))
        assertTrue(folderIncluded("$m/Download", r))
    }

    @Test fun aFolderPrefixIsNotItsParent() {
        val r = FolderRules(exclude = setOf("$m/Music"))
        assertTrue(folderIncluded("$m/MusicVideos", r))
    }

    @Test fun toggleDropsRulesBelowAndRedundantOnes() {
        var r = FolderRules()
        r = toggleFolder(r, "$m/Music/Voice", false)
        assertEquals(setOf("$m/Music/Voice"), r.exclude)
        r = toggleFolder(r, "$m/Music", false)
        assertEquals(FolderRules(emptySet(), setOf("$m/Music")), r)
        r = toggleFolder(r, "$m/Music/Album", true)
        assertTrue(folderIncluded("$m/Music/Album", r))
        assertFalse(folderIncluded("$m/Music/Other", r))
        r = toggleFolder(r, "$m/Music", true)
        assertEquals(FolderRules(), r)
    }

    @Test fun suggestionLeavesOutMessengersRecordingsAndAppFolders() {
        val dirs = listOf(
            "$m/Music/Rock", "$m/Download",
            "$m/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Audio",
            "$m/WhatsApp/Media/WhatsApp Voice Notes/202401",
            "$m/Telegram/Telegram Audio", "$m/Recordings/Call", "$m/Music/Recordings",
            "/storage/1A2B-3C4D/Music",
        )
        val r = suggestedFolders(dirs)
        assertEquals(setOf("$m/Android", "$m/WhatsApp", "$m/Telegram", "$m/Recordings", "$m/Music/Recordings"), r.exclude)
        assertTrue(folderIncluded("$m/Music/Rock", r))
        assertTrue(folderIncluded("$m/Download", r))
        assertTrue(folderIncluded("/storage/1A2B-3C4D/Music", r))
        assertFalse(folderIncluded("$m/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Audio", r))
        assertFalse(folderIncluded("$m/WhatsApp/Media/WhatsApp Voice Notes/202401", r))
    }

    @Test fun rulesRoundTrip() {
        val r = FolderRules(setOf("$m/A"), setOf("$m/B", "$m/C/"))
        assertEquals(FolderRules(setOf("$m/A"), setOf("$m/B", "$m/C")), FolderRules.parse(r.toJson()))
        assertNull(FolderRules.parse(null))
        assertNull(FolderRules.parse("not json"))
    }

    @Test fun whatsAppFileNames() {
        assertTrue(whatsAppName("PTT-20240101-WA0001.opus"))
        assertTrue(whatsAppName("AUD-20231231-WA0042.m4a"))
        assertFalse(whatsAppName("Song - Artist.mp3"))
        assertFalse(whatsAppName("AUDIO-2024.mp3"))
    }

    @Test fun volumes() {
        assertEquals(m, volumeRoot("$m/Music/A"))
        assertEquals("/storage/1A2B-3C4D", volumeRoot("/storage/1A2B-3C4D/Music"))
        assertEquals("Memória interna", volumeLabel(m))
        assertEquals("Cartão SD", volumeLabel("/storage/1A2B-3C4D"))
    }

    @Test fun treeCountsAndCollapsesChains() {
        val t = folderTree(mapOf("$m/Music/A" to 3, "$m/Music/B" to 2, "$m/Music" to 1,
            "$m/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Audio" to 7))
        assertEquals(1, t.size)
        val root = t[0]
        assertEquals("Memória interna", root.label)
        assertEquals(13, root.count)
        val wa = root.children.first { it.path.contains("whatsapp") }
        assertEquals("Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Audio", wa.label)
        assertEquals(7, wa.count)
        val music = root.children.first { it.label == "Music" }
        assertEquals(6, music.count)
        assertEquals(listOf("A", "B"), music.children.map { it.label })
    }

    @Test fun rowStateIsMixedWhenSomethingBelowDiffers() {
        val t = folderTree(mapOf("$m/Music/A" to 3, "$m/Music/B" to 2))
        val music = t[0].children.first()
        assertEquals(true, folderState(music, FolderRules()))
        assertNull(folderState(music, FolderRules(exclude = setOf("$m/Music/B"))))
        assertEquals(false, folderState(music, FolderRules(exclude = setOf("$m/Music"))))
        assertNull(folderState(t[0], FolderRules(exclude = setOf("$m/Music"))))
    }

    @Test fun rootIsMixedWithTheSuggestion() {
        val counts = mapOf("$m/Download" to 2, "$m/Music/Disco Vermelho" to 2, "$m/Music/Disco Azul" to 1, "$m/Telegram/Telegram Audio" to 1)
        val r = suggestedFolders(counts.keys)
        val root = folderTree(counts)[0]
        assertEquals(setOf("$m/Telegram"), r.exclude)
        assertNull(folderState(root, r))
    }

    // ---------------------------------------------------------------- albums and covers
    private fun t(id: Int, title: String, artist: String, album: String, albumId: Int, dir: String, no: Int? = null, aa: String? = null, cover: String? = albumId.toString()) = Track(
        id = id, title = title, trackNo = no, durationMs = 200_000, artist = ArtistRef(id * 10, artist),
        album = AlbumRef(albumId, album, 2020, cover), audio = AudioInfo("MP3", "audio/mpeg", false, null, null, null, 1),
        replayGainDb = null, bpm = null, energy = null, genre = null, hasWaveform = false, lyrics = null, sha256 = null,
        raw = JSONObject().put("path", "$dir/$title.mp3").apply { aa?.let { put("albumArtist", it) } },
    )

    @Test fun downloadsFolderIsNotAnAlbum() {
        val ts = listOf(
            t(1, "One", "Ana", "Download", 50, "$m/Download"),
            t(2, "Two", "Beto", "Download", 50, "$m/Download"),
            t(3, "Three", "Ana", "Download", 50, "$m/Download"),
        )
        val g = groupAlbums(ts).associateBy { it.id }
        assertEquals("Sem álbum", g[1]!!.album.title)
        assertEquals(g[1]!!.album.id, g[3]!!.album.id)         // Ana's loose songs together
        assertTrue(g[1]!!.album.id != g[2]!!.album.id)          // not with Beto's
        assertEquals("t:1", g[1]!!.album.coverHash)              // only its own picture, never a stranger's
    }

    @Test fun aFolderNamedLikeItsAlbumStaysAnAlbum() {
        val ts = listOf(
            t(1, "Intro", "Banda", "Disco", 7, "$m/Music/Disco", 1),
            t(2, "Fim", "Banda", "Disco", 7, "$m/Music/Disco", 2),
        )
        val g = groupAlbums(ts)
        assertEquals(listOf("Disco", "Disco"), g.map { it.album.title })
        assertEquals(7, g[0].album.id)
        assertEquals("t:1.2", g[0].album.coverHash)
        assertEquals("t:2.1", g[1].album.coverHash)
    }

    @Test fun aCompilationWithAlbumArtistStaysTogether() {
        val ts = listOf(
            t(1, "A", "X", "OST", 9, "$m/Music/OST", aa = "Vários"),
            t(2, "B", "Y", "OST", 9, "$m/Music/OST", aa = "Vários"),
        )
        assertEquals(1, groupAlbums(ts).map { it.album.id }.distinct().size)
    }

    @Test fun oneAlbumInTwoFoldersIsOneAlbum() {
        val ts = listOf(
            t(1, "A", "Banda", "Disco", 7, "$m/Music/CD1", 1),
            t(2, "B", "Banda", "Disco", 8, "$m/Music/CD2", 2),
            t(3, "C", "Banda", "Disco", 8, "$m/Music/CD2", 3),
        )
        val ids = groupAlbums(ts).map { it.album.id }.distinct()
        assertEquals(listOf(8), ids) // the id most of its files have
    }

    @Test fun twoAlbumsNeverShareAnId() {
        val ts = listOf(
            t(1, "A", "Um", "Mesmo", 7, "$m/Music/X", 1),
            t(2, "B", "Dois", "Outro", 7, "$m/Music/Y", 1),
        )
        val g = groupAlbums(ts)
        assertTrue(g[0].album.id != g[1].album.id)
    }

    @Test fun downloadedCoverFileIsKept() {
        val ts = listOf(t(1, "A", "Banda", "Disco", -5, "$m/Music/RizeTune", cover = "/data/covers/1.jpg"))
        assertEquals("/data/covers/1.jpg", groupAlbums(ts)[0].album.coverHash)
    }

    @Test fun coverReferences() {
        assertEquals("t:5.1.2", trackCover(5, listOf(1, 5, 2, 3)))
        assertEquals(listOf(5L, 1L, 2L), coverIds("t:5.1.2"))
        assertNull(coverIds("123"))
        assertNull(coverIds("/x.jpg"))
        assertEquals("t:1.2.3.4", albumCover(listOf(1, 2, 3, 4, 5)))
    }

    @Test fun mosaicUsesOnePicturePerAlbum() {
        val g = groupAlbums(listOf(
            t(1, "A", "Banda", "Disco", 7, "$m/Music/D", 1), t(2, "B", "Banda", "Disco", 7, "$m/Music/D", 2),
            t(3, "C", "Outra", "LP", 8, "$m/Music/L", 1),
        ))
        assertEquals(2, mosaicCovers(g).size)
    }

    @Test fun aNameThatSaysNothingIsNotAnAlbum() {
        // what a downloader wrote as the album, in a folder with another name, even with track numbers
        val g = groupAlbums(listOf(
            t(1, "Uma", "Ana", "Músicas", 50, "$m/Baixadas", 1), t(2, "Duas", "Beto", "Músicas", 50, "$m/Baixadas", 2),
            t(3, "Três", "Ana", "Músicas", 50, "$m/Baixadas", 3), t(4, "Music", "Madonna", "Music", 60, "$m/Music/Madonna", 1),
        ))
        assertEquals(listOf("Sem álbum", "Sem álbum", "Sem álbum", "Music"), g.map { it.album.title })
        assertEquals(g[0].album.id, g[2].album.id)
    }

    @Test fun aNegativeAndroidIdIsStillChecked() {
        val g = groupAlbums(listOf(t(1, "Uma", "Ana", "Músicas", -99, "$m/Músicas"), t(2, "Duas", "Beto", "Músicas", -99, "$m/Músicas")))
        assertTrue(g.all { it.album.title == "Sem álbum" })
        assertEquals(-7, groupAlbums(listOf(t(1, "A", "Banda", "Disco", -7, "$m/Music/D", 1)))[0].album.id)
    }

    @Test fun aCompilationWithNoAlbumArtistIsOneAlbum() {
        val g = groupAlbums((1..5).map { t(it, "S$it", "Artista $it", "Verão 26", 70, "$m/Music/Colet", it) })
        assertEquals(1, g.map { it.album.id }.distinct().size)
        assertEquals("Vários artistas", g[0].raw.getString("albumArtist"))
        // three artists with a "Greatest Hits" each stay three albums
        val hits = groupAlbums((1..9).map { t(it, "S$it", "Artista ${it % 3}", "Greatest Hits", 70 + it % 3, "$m/Music/All", it) })
        assertEquals(3, hits.map { it.album.id }.distinct().size)
    }

    @Test fun artistFromTheFileName() {
        assertEquals("Revel" to "Still", splitTitle("Revel - Still (Official Mood Video)"))
        assertEquals("Ana" to "Hoje (ao vivo)", splitTitle("Ana – Hoje (ao vivo)"))
        assertNull(splitTitle("01 - Faixa"))
        assertNull(splitTitle("Sem traço"))
        assertNull(splitTitle("Pós-punk"))
    }

    @Test fun looseSongsAreCalledByTheirOwnName() {
        fun album(n: Int, artist: String = "Ana") = Album(1, NO_ALBUM.pt, null, null, ArtistRef(1, artist), n, groupAlbums((1..n).map { t(it, "S$it", artist, "", 5, "$m/Download") }))
        assertEquals("S1", album(1).heading.pt)
        assertEquals("Ana", album(3).heading.pt)
        assertEquals("Unknown artist", album(3, NO_ARTIST.pt).heading.en)
        assertEquals("Disco", album(3).copy(title = "Disco").heading.pt)
    }

    @Test fun youTubesEmptyPictureIsNotACover() {
        // the grey box: 204 around, 134 inside the rounded rectangle, three light dots in its middle
        fun empty(x: Float, y: Float) = when { x !in 0.2f..0.8f || y !in 0.3f..0.7f -> 204; y in 0.46f..0.54f && listOf(0.36f, 0.5f, 0.64f).any { kotlin.math.abs(it - x) < 0.04f } -> 204; else -> 134 }
        assertTrue(isEmptyThumb(::empty))
        assertTrue(isEmptyThumb { x, y -> empty(x, y) + 5 })          // compressed again
        assertFalse(isEmptyThumb { _, _ -> 204 })
        assertFalse(isEmptyThumb { x, y -> if (x < 0.5f) empty(x, y) else -1 })
        assertFalse(isEmptyThumb { x, y -> ((x + y) * 120).toInt() })
    }
}
