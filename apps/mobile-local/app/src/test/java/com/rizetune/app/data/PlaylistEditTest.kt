package com.rizetune.app.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import kotlin.random.Random

class PlaylistEditTest {
    private fun track(entry: Long, title: String, artist: String, album: String, no: Int?, ms: Long) = Track(
        id = entry.toInt(), title = title, trackNo = no, durationMs = ms, artist = ArtistRef(1, artist), album = AlbumRef(1, album, null, null),
        audio = AudioInfo(null, null, false, null, null, null, 0), replayGainDb = null, bpm = null, energy = null, genre = null,
        hasWaveform = false, lyrics = null, sha256 = null, entryId = entry, raw = JSONObject(),
    )
    // entry ids are time-based: 1 was added first, 4 last
    private val ts = listOf(
        track(1, "Zumbi", "Pitty", "Admirável", 2, 300_000),
        track(2, "água", "Cássia Eller", "Acústico", 1, 120_000),
        track(3, "Ébano", "cássia eller", "Acústico", null, 200_000),
        track(4, "Me Adora", "Pitty", "Admirável", 1, 250_000),
    )

    // ---------------------------------------------------------------- sort
    @Test fun sortsLikeTheWebLocal() {
        assertEquals(listOf(2L, 3L, 4L, 1L), sortedEntryIds(ts, "title"))      // accents and case folded
        assertEquals(listOf(3L, 2L, 4L, 1L), sortedEntryIds(ts, "artist"))     // artist → album → track no. (none = 0)
        assertEquals(listOf(3L, 2L, 4L, 1L), sortedEntryIds(ts, "album"))
        assertEquals(listOf(4L, 3L, 2L, 1L), sortedEntryIds(ts, "added"))      // newest first
        assertEquals(listOf(2L, 3L, 4L, 1L), sortedEntryIds(ts, "duration"))
        assertEquals(listOf(4L, 3L, 2L, 1L), sortedEntryIds(ts, "reverse"))
        assertNull(sortedEntryIds(ts, "bogus"))
    }

    @Test fun shuffleKeepsEverySong() {
        val s = sortedEntryIds(ts, "shuffle", Random(7))!!
        assertEquals(listOf(1L, 2L, 3L, 4L), s.sorted())
        assertEquals(s, sortedEntryIds(ts, "shuffle", Random(7)))
    }

    @Test fun everyMenuKeyIsKnown() = PL_SORTS.forEach { (k, _) -> assertEquals(k, 4, sortedEntryIds(ts, k)?.size) }

    @Test fun reorderKeepsEntriesTheOrderDoesNotName() {
        val entries = listOf(10L to 1, 11L to 2, 12L to 3, 13L to 4)
        // 12 is a song that is gone (not in the sorted list), 99 an entry removed meanwhile
        assertEquals(listOf(13L to 4, 11L to 2, 10L to 1, 12L to 3), reorderEntries(entries, listOf(13L, 99L, 11L, 10L)))
        assertEquals(entries, reorderEntries(entries, emptyList()))
    }

    // ---------------------------------------------------------------- colour, edit, storage
    @Test fun colourIsAWebSwatchOrNone() {
        assertEquals("#E8B64C", plColor("#e8b64c"))
        assertNull(plColor("")); assertNull(plColor(null)); assertNull(plColor(JSONObject.NULL)); assertNull(plColor("red")); assertNull(plColor(0xE8B64C))
    }

    @Test fun oldFilesHaveNoColour() {
        val p = parsePl(JSONObject("""{"id":1,"name":"Noite","createdAt":5,"entries":[{"e":10,"t":3}]}"""))
        assertNull(p.color); assertNull(p.description); assertNull(p.cover)
        assertEquals(listOf(10L to 3), p.entries)
        // the web Local writes null when there is none
        assertNull(parsePl(JSONObject("""{"id":1,"name":"x","description":null,"color":null,"entries":[]}""")).color)
    }

    @Test fun colourAndTheRestSurviveAWriteAndRead() {
        val p = LocalStore.Pl(4, "Mix", 9, listOf(10L to 3, 11L to -7), mapOf(11L to JSONObject().put("key", "dz:1")), "pra correr", "/data/covers/pl4-1", "#3FA7D6")
        val back = parsePl(JSONObject(plJson(p).toString()))
        assertEquals(p.copy(online = emptyMap()), back.copy(online = emptyMap()))
        assertEquals("dz:1", back.online.getValue(11L).getString("key"))
        assertEquals("#3FA7D6", plJson(p).getString("color"))
        assertEquals(false, plJson(p.copy(color = null)).has("color"))
    }

    @Test fun editTrimsAndClears() {
        val p = LocalStore.Pl(1, "Velha", 0, emptyList(), description = "x", color = "#E8B64C")
        assertEquals(LocalStore.Pl(1, "Nova", 0, emptyList(), description = "tarde", color = "#59C36A"), editedPl(p, "  Nova ", " tarde ", "#59c36a"))
        val cleared = editedPl(p, "   ", "  ", "")
        assertEquals("Velha", cleared.name); assertNull(cleared.description); assertNull(cleared.color)
        assertEquals(100, editedPl(p, "n".repeat(150), null, null).name.length)
        assertEquals(500, editedPl(p, "x", "d".repeat(900), null).description!!.length)
    }

    // ---------------------------------------------------------------- backup
    @Test fun backupsCarryTheColour() {
        val pl = plJson(LocalStore.Pl(1, "Mix", 0, listOf(10L to 5), color = "#E0457B"))
        val j = JSONObject().put("app", "rizetune-local-android").put("version", 2).put("playlists", org.json.JSONArray().put(pl))
            .put("index", JSONObject().put("5", "pitty|me adora"))
        validateBackup(j)
        val out = remapBackup(j, linkedMapOf(8 to "pitty|me adora")).getJSONArray("playlists").getJSONObject(0)
        assertEquals("#E0457B", parsePl(out).color)
        assertEquals(listOf(8), parsePl(out).entries.map { it.second })
    }

    @Test fun webPlaylistColoursPass() {
        validateBackup(JSONObject("""{"app":"rizetune-local","playlists":[{"id":1,"name":"a","color":"#9B5DE5","entries":[]},{"id":2,"name":"b","color":null,"entries":[]}]}"""))
    }

    @Test fun aColourThatIsNotTextIsRefused() {
        for (c in listOf("12", "{}", "[]", "true")) {
            val e = assertThrows(IllegalArgumentException::class.java) {
                validateBackup(JSONObject("""{"app":"rizetune-local","playlists":[{"id":1,"name":"a","color":$c,"entries":[]}]}"""))
            }
            assertEquals("arquivo de backup corrompido", e.message)
        }
    }
}
