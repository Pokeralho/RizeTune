package com.rizetune.app.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.abs
import kotlin.random.Random

class LocalLogicTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun track(id: Int, artist: Int, genre: String? = null) = Track(
        id = id, title = "t$id", trackNo = null, durationMs = 180_000, artist = ArtistRef(artist, "a$artist"), album = AlbumRef(artist, "al$artist", 2000, null),
        audio = AudioInfo(null, null, false, null, null, null, 0), replayGainDb = null, bpm = null, energy = null, genre = genre,
        hasWaveform = false, lyrics = null, sha256 = null, raw = JSONObject(),
    )

    // ---------------------------------------------------------------- stream ids
    @Test fun streamIdIsAlwaysNegative() {
        assertEquals(Int.MIN_VALUE, "polygenelubricants".hashCode())
        assertTrue(streamTrackId("polygenelubricants") < 0)
        for (k in listOf("", "dz:1", "yt:https://www.youtube.com/watch?v=abc", "sp:xyz", "q:a|b")) assertTrue(k, streamTrackId(k) < 0)
    }

    @Test fun streamIdsOfStoredSongsDoNotChange() {
        // likes / playlists saved by older versions keep these ids
        for (k in listOf("dz:3135556", "yt:https://youtu.be/x", "sp:4uLU6hMCjMI75M1A2tKUQC", "am:1440857781", "q:queen|bohemian rhapsody")) {
            assertEquals(k, -(abs(k.hashCode()) % 1_000_000_000 + 1), streamTrackId(k))
        }
    }

    // ---------------------------------------------------------------- likes: one song, several ids
    @Test fun aDownloadedSongIsTheSameAsItsStream() {
        val done = mapOf("dz:1" to 500, "yt:v" to 500, "dz:2" to 600)
        val (ids, keys) = songAliases(streamTrackId("dz:1"), "dz:1", done)
        assertEquals(setOf("dz:1", "yt:v"), keys)
        assertEquals(setOf(streamTrackId("dz:1"), 500, streamTrackId("yt:v")), ids)
        // from the file's side: the MediaStore id finds every key saved as it
        val (ids2, keys2) = songAliases(500, null, done)
        assertEquals(setOf("dz:1", "yt:v"), keys2)
        assertTrue(streamTrackId("dz:1") in ids2 && 500 in ids2 && 600 !in ids2)
    }

    @Test fun aSongNotDownloadedOnlyHasItsOwnIds() {
        val (ids, keys) = songAliases(streamTrackId("dz:9"), "dz:9", emptyMap())
        assertEquals(setOf(streamTrackId("dz:9")), ids)
        assertEquals(setOf("dz:9"), keys)
        assertEquals(setOf(42) to emptySet<String>(), songAliases(42, null, emptyMap()))
    }

    // ---------------------------------------------------------------- Smart Shuffle
    @Test fun smartOrderKeepsSongsTheLibraryDoesNotKnow() {
        val lib = (1..10).map { track(it, it % 3) }.associateBy { it.id }
        val online = listOf(-5, -6, -7)
        val ids = (1..10).toList() + online
        repeat(20) { seed ->
            val out = smartOrder(ids, lib, emptySet(), Random(seed))
            assertEquals(ids.sorted(), out.sorted())
        }
    }

    @Test fun smartOrderSpreadsUnknownSongs() {
        val lib = (1..6).map { track(it, it) }.associateBy { it.id }
        val out = smartOrder((1..6).toList() + listOf(-1, -2), lib, emptySet(), Random(1))
        val at = out.indices.filter { out[it] < 0 }
        assertEquals(2, at.size)
        assertTrue("not bunched at the end: $out", at.first() < 6)
    }

    @Test fun smartOrderOfOnlySongsFromTheInternetKeepsThemAll() {
        assertEquals(listOf(-3, -2, -1), smartOrder(listOf(-1, -2, -3), emptyMap(), emptySet(), Random(3)).sorted())
    }

    @Test fun smartOrderAvoidsTheSameArtistTwiceInARow() {
        val lib = (1..8).map { track(it, if (it <= 4) 1 else 2) }.associateBy { it.id }
        val out = smartOrder(lib.keys.toList(), lib, emptySet(), Random(7))
        for (i in 1 until out.size) assertTrue(out.toString(), lib.getValue(out[i]).artist.id != lib.getValue(out[i - 1]).artist.id)
    }

    @Test fun spreadInterleavesEvenly() {
        assertEquals(listOf(1, -1, 2, -2), spread(listOf(1, 2), listOf(-1, -2)))
        assertEquals(listOf(1, 2, -1, 3, 4), spread(listOf(1, 2, 3, 4), listOf(-1)))
        assertEquals(listOf(-1), spread(emptyList(), listOf(-1)))
        assertEquals(listOf(1), spread(listOf(1), emptyList()))
    }

    // ---------------------------------------------------------------- queue order helpers
    @Test fun reorderNeverDropsATrack() {
        val q = listOf(track(1, 1), track(-9, 0), track(2, 2), track(2, 2))
        val out = reorderById(q, listOf(2, 1)) { it.id }
        assertEquals(listOf(2, 1, -9, 2), out.map { it.id })
        assertEquals(4, out.size)
    }

    @Test fun keepAllAddsWhatTheOrderForgotAndSkipsWhatIsGone() {
        assertEquals(listOf("c", "a", "b", "d"), keepAll(listOf("c", "x", "a"), listOf("a", "b", "c", "d")))
        assertEquals(listOf("a", "a"), keepAll(listOf("a", "a", "a"), listOf("a", "a")))
    }

    // ---------------------------------------------------------------- files
    @Test fun aCorruptFileIsKeptAsideNotLost() {
        val dir = tmp.newFolder()
        val f = File(dir, "likes.json").apply { writeText("[{\"id\":1,") }
        assertEquals(0, readArrayFile(f).length())
        val bak = dir.listFiles()!!.single { it.name.startsWith("likes.json.") && it.name.endsWith(".bak") }
        assertEquals("[{\"id\":1,", bak.readText())
    }

    @Test fun missingAndEmptyFilesAreEmpty() {
        val dir = tmp.newFolder()
        assertEquals(0, readArrayFile(File(dir, "none.json")).length())
        assertEquals(0, readObjectFile(File(dir, "none.json")).length())
        assertEquals(0, readArrayFile(File(dir, "e.json").apply { writeText("") }).length())
        assertEquals(1, dir.listFiles()!!.size)   // nothing set aside for an empty file
    }

    @Test fun writeAtomicReplacesTheFile() {
        val f = File(tmp.newFolder(), "p.json").apply { writeText("old") }
        writeAtomic(f, "[1]")
        assertEquals("[1]", f.readText())
        assertTrue(!File(f.path + ".tmp").exists())
    }

    @Test fun oneBrokenEntryDoesNotEmptyTheList() {
        val a = JSONArray("""[{"id":1,"at":5},{"at":6},7,{"id":3,"at":8}]""")
        assertEquals(listOf(1, 3), a.parseEach { it.getInt("id").also { _ -> it.getLong("at") } })
    }

    // ---------------------------------------------------------------- downloads index
    @Test fun linkedKeysSurviveARestart() {
        val j = JSONObject().put("500", JSONObject().put("key", "dz:1").put("title", "T").put("artist", "A"))
        linkKey(j, 500, "yt:v", "A", "T")      // same file found again under another key: its tags stay
        linkKey(j, 500, "yt:v", "A", "T")      // no duplicate
        linkKey(j, 700, "dz:2", "B", "U")      // a file of the user's own
        assertEquals(mapOf("dz:1" to 500, "yt:v" to 500, "dz:2" to 700), indexKeys(j))
        assertEquals(1, j.getJSONObject("500").getJSONArray("keys").length())
        assertEquals("T", j.getJSONObject("500").getString("title"))
        assertTrue(j.getJSONObject("700").getBoolean("linked"))
        assertTrue(!j.getJSONObject("500").has("linked"))
    }

    @Test fun badIndexEntriesAreIgnored() {
        val j = JSONObject().put("x", JSONObject().put("key", "dz:1")).put("5", "nope").put("6", JSONObject())
        assertEquals(emptyMap<String, Int>(), indexKeys(j))
    }
}
