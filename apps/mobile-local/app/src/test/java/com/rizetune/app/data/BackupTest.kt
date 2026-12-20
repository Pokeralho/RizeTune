package com.rizetune.app.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupTest {
    private val good = """{"app":"rizetune-local-android","version":1,
        "likes":[{"id":12,"at":1765000000000}],
        "playlists":[{"id":1,"name":"Noite","createdAt":1765000000000,"entries":[{"e":1765000000000000,"t":12}]}],
        "plays":[{"t":12,"at":1765000000000,"ms":180000}]}"""

    @Test fun aValidBackupPasses() {
        validateBackup(JSONObject(good))
        // pre-rename backups and missing sections are fine
        validateBackup(JSONObject("""{"app":"radio-morioh-local-android"}"""))
    }

    @Test fun songsFromTheInternetAndTheDownloadsIndexPass() {
        validateBackup(JSONObject("""{"app":"rizetune-local-android","version":2,
            "likes":[{"id":-5,"at":1,"o":{"key":"dz:1","title":"x"}}],
            "playlists":[{"id":1,"name":"x","entries":[{"e":1,"t":12,"o":{"key":"sp:2"}}]}],
            "downloads":{"12":{"key":"sp:2","title":"x","artist":"y"},"13":{"key":"dz:3","linked":true}}}"""))
    }

    @Test fun anotherAppsFileIsRefused() {
        val e = assertThrows(IllegalArgumentException::class.java) { validateBackup(JSONObject("""{"app":"something-else","likes":[]}""")) }
        assertEquals("arquivo de backup inválido", e.message)
    }

    @Test fun brokenEntriesAreRefusedBeforeAnythingIsWritten() {
        val cases = listOf(
            """{"app":"rizetune-local","likes":[{"at":1}]}""",                                  // like without id
            """{"app":"rizetune-local","likes":[12]}""",                                        // not an object
            """{"app":"rizetune-local","playlists":[{"id":1,"name":"x"}]}""",                   // no entries
            """{"app":"rizetune-local","playlists":[{"id":1,"name":"x","entries":[{"e":1}]}]}""", // entry without track
            """{"app":"rizetune-local","plays":[{"t":"abc","at":1,"ms":1}]}""",                  // track id not a number
            """{"app":"rizetune-local","plays":[{"t":1,"at":1}]}""",                             // no played ms
            """{"app":"rizetune-local","plays":[{"t":1,"at":1,"ms":1,"done":"yes"}]}""",          // flags must be booleans (or 0/1)
            """{"app":"rizetune-local","plays":[{"t":1,"at":1,"ms":1,"skip":{}}]}""",
            """{"app":"rizetune-local","likes":[{"id":-5,"at":1,"o":"dz:1"}]}""",                // liked song from the internet not an object
            """{"app":"rizetune-local","likes":[{"id":-5,"at":1,"o":{"title":"x"}}]}""",          // … or without its key
            """{"app":"rizetune-local","playlists":[{"id":1,"name":"x","entries":[{"e":1,"t":-5,"o":[]}]}]}""",
            """{"app":"rizetune-local","downloads":[]}""",                                       // downloads index not an object
            """{"app":"rizetune-local","downloads":{"abc":{"key":"dz:1"}}}""",                   // not a MediaStore id
            """{"app":"rizetune-local","downloads":{"12":"x"}}""",
            """{"app":"rizetune-local","grades":[]}""",                                         // grades not an object
            """{"app":"rizetune-local","grades":{"abc":{"g":3,"at":1}}}""",                      // not a track id
            """{"app":"rizetune-local","grades":{"12":{"g":9,"at":1}}}""",                       // out of the scale
            """{"app":"rizetune-local","grades":{"12":{"at":1}}}""",                              // no grade
            """{"app":"rizetune-local","grades":{"12":{"g":3}}}""",                              // no time
            """{"app":"rizetune-local","grades":{"-5":{"g":3,"at":1,"o":{"title":"x"}}}}""",     // song from the internet without its key
            """{"app":"rizetune-local","index":{"x":"a|b"}}""",                                  // index keyed by something else
            """{"app":"rizetune-local","index":[]}""",
        )
        for (c in cases) {
            val e = assertThrows(c, IllegalArgumentException::class.java) { validateBackup(JSONObject(c)) }
            assertEquals("arquivo de backup corrompido", e.message)
        }
    }

    @Test fun playsKeepDoneAndSkip() {
        validateBackup(JSONObject("""{"app":"rizetune-local","plays":[{"t":1,"at":1,"ms":1,"done":true,"skip":false},{"t":2,"at":2,"ms":2,"done":0,"skip":1},{"t":3,"at":3,"ms":3}]}"""))
        // older plays have no flags: neither done nor skipped
        assertEquals(LocalStore.Play(3, 3, 3, false, false), parsePlay(JSONObject("""{"t":3,"at":3,"ms":3}""")))
        assertEquals(LocalStore.Play(2, 2, 2, false, true), parsePlay(JSONObject("""{"t":2,"at":2,"ms":2,"done":0,"skip":1}""")))
        // across devices the flags travel with the play
        val j = remapBackup(JSONObject(WEB), here).getJSONArray("plays").getJSONObject(0)
        assertTrue(parsePlay(j).done)
    }

    @Test fun playerEventsBecomePlaysWithTheirFlags() {
        val p = playOf(JSONObject().put("trackId", 7).put("startedAt", "2026-12-20T10:00:00Z").put("playedMs", 9_000).put("completed", false).put("skipped", true), 0)!!
        assertEquals(LocalStore.Play(7, 1_797_760_800_000, 9_000, false, true), parsePlay(p))
        assertTrue(p.has("done") && p.has("skip"))
        assertEquals(LocalStore.Play(8, 42, 0, false, false), parsePlay(playOf(JSONObject().put("trackId", 8), 42)!!))
        assertEquals(null, playOf(JSONObject().put("playedMs", 1), 0))
    }

    @Test fun gradesPassInBothShapes() {
        validateBackup(JSONObject("""{"app":"rizetune-local-android","version":2,
            "grades":{"12":{"g":6,"at":1},"-5":{"g":1,"at":2,"o":{"key":"dz:1"}}},"index":{"12":"a|b"}}"""))
    }

    /** What the web Local exports: v/at, null for parts it never had, extra fields per entry, the index. */
    @Test fun aWebBackupPasses() {
        validateBackup(JSONObject(WEB))
    }

    // ---------------------------------------------------------------- ids across devices
    private val WEB = """{"app":"rizetune-local","v":1,"at":"2026-12-01T10:00:00.000Z",
        "likes":[{"id":111,"at":5},{"id":222,"at":6},{"id":-1000000123,"at":7,"o":{"key":"dz:9","title":"Net","artist":"Web"}}],
        "grades":{"111":{"g":6,"at":10},"333":{"g":2,"at":11},"-1000000123":{"g":4,"at":12,"o":{"key":"dz:9"}}},
        "playlists":[{"id":77,"name":"Mix","description":null,"createdAt":1,"updatedAt":2,
            "entries":[{"e":1,"t":222,"at":1},{"e":2,"t":444,"at":1},{"e":3,"t":-1000000123,"at":1,"o":{"key":"dz:9"}}]}],
        "plays":[{"t":111,"at":1,"ms":1000,"done":true},{"t":444,"at":2,"ms":5}],
        "profile":null,
        "index":{"111":"pitty|me adora","222":"cassia eller|malandragem","333":"x|y","444":"nobody|here"}}"""

    /** This phone: MediaStore ids → the same "artist|title" keys. */
    private val here = linkedMapOf(5 to songKey("Pitty", "Me Adora"), 6 to songKey("Cássia Eller", "Malandragem"), 7 to "x|y")

    @Test fun songKeyFoldsLikeTheWeb() {
        assertEquals("cassia eller|malandragem", songKey(" Cássia Eller ", "MALANDRAGEM"))
        assertEquals("bjork|joga", songKey("Björk", "Jóga"))
    }

    @Test fun webIdsAreMappedByArtistAndTitle() {
        val j = remapBackup(JSONObject(WEB), here)
        val likes = j.getJSONArray("likes")
        assertEquals(listOf(5, 6, streamTrackId("dz:9")), (0 until likes.length()).map { likes.getJSONObject(it).getInt("id") })
        val g = j.getJSONObject("grades")
        assertEquals(setOf("5", "7", streamTrackId("dz:9").toString()), g.keys().asSequence().toSet())
        assertEquals(6, g.getJSONObject("5").getInt("g"))
        val e = j.getJSONArray("playlists").getJSONObject(0).getJSONArray("entries")
        // 444 is not on this phone and has no song from the internet behind it: dropped
        assertEquals(listOf(6, streamTrackId("dz:9")), (0 until e.length()).map { e.getJSONObject(it).getInt("t") })
        val plays = j.getJSONArray("plays")
        assertEquals(listOf(5), (0 until plays.length()).map { plays.getJSONObject(it).getInt("t") })
        validateBackup(j)
    }

    @Test fun aWebSongThatIsAFileHereLosesItsInternetCopy() {
        val j = remapBackup(JSONObject("""{"app":"rizetune-local","likes":[{"id":111,"at":1,"o":{"key":"dz:1"}}],"index":{"111":"pitty|me adora"}}"""), here)
        val l = j.getJSONArray("likes").getJSONObject(0)
        assertEquals(5, l.getInt("id"))
        assertFalse(l.has("o"))
    }

    @Test fun theOriginalIsNotChanged() {
        val src = JSONObject(WEB)
        remapBackup(src, here)
        assertEquals(111, src.getJSONArray("likes").getJSONObject(0).getInt("id"))
    }

    @Test fun oldAndroidBackupsKeepTheirIds() {
        val j = JSONObject(good)
        assertSame(j, remapBackup(j, emptyMap()))
    }

    @Test fun androidBackupWithIndexKeepsIdsOnTheSamePhoneAndMapsOnAnother() {
        val src = JSONObject("""{"app":"rizetune-local-android","version":2,
            "likes":[{"id":5,"at":1},{"id":900,"at":2},{"id":-42,"at":3,"o":{"key":"yt:a"}},{"id":31,"at":4,"o":{"key":"dz:3"}}],
            "plays":[{"t":5,"at":1,"ms":1},{"t":-42,"at":2,"ms":1}],
            "index":{"5":"pitty|me adora","900":"cassia eller|malandragem","31":"gone|song"}}""")
        val j = remapBackup(src, here)
        val likes = j.getJSONArray("likes")
        assertEquals(listOf(5, 6, -42, streamTrackId("dz:3")), (0 until likes.length()).map { likes.getJSONObject(it).getInt("id") })
        // the phone's own songs from the internet keep their data (a downloaded copy liked keeps its `o` too)
        assertTrue(likes.getJSONObject(2).has("o"))
        val plays = j.getJSONArray("plays")
        assertEquals(listOf(5, -42), (0 until plays.length()).map { plays.getJSONObject(it).getInt("t") })
    }

    @Test fun twoIdsOfOneSongKeepTheLatestGrade() {
        val j = remapBackup(JSONObject("""{"app":"rizetune-local","grades":{"1":{"g":2,"at":5},"2":{"g":5,"at":9}},"index":{"1":"x|y","2":"x|y"}}"""), here)
        assertEquals(5, j.getJSONObject("grades").getJSONObject("7").getInt("g"))
    }
}
