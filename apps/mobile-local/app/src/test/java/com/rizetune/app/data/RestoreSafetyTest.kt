package com.rizetune.app.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RestoreSafetyTest {
    @get:Rule val tmp = TemporaryFolder()

    // ---------------------------------------------------------------- playlist covers: only the app's own pictures
    private fun covers(): Pair<File, File> {
        val files = tmp.newFolder("files")
        val dir = File(files, "covers").apply { mkdirs() }
        File(files, "local").mkdirs()
        File(files, "local/likes.json").writeText("[]")
        return files to dir
    }

    @Test fun ownCoverIsAPictureDirectlyInsideTheCoversFolder() {
        val (_, dir) = covers()
        val own = File(dir, "pl3-1765000000000").apply { writeText("x") }
        assertTrue(isOwnCover(own.absolutePath, dir))
        assertFalse(isOwnCover(null, dir))
        assertFalse(isOwnCover("", dir))
        assertFalse(isOwnCover(File(dir, "notes.txt").absolutePath, dir))        // not a name the app gives
        assertFalse(isOwnCover("pl3-1765000000000", dir))                         // relative
        assertFalse(isOwnCover("file://" + own.absolutePath, dir))                // a URI, not a path
    }

    @Test fun traversalOutOfTheCoversFolderIsNotOwn() {
        val (files, dir) = covers()
        val sep = File.separator
        for (p in listOf(
            "${dir.absolutePath}$sep..${sep}local${sep}likes.json",
            "${dir.absolutePath}$sep..${sep}local${sep}pl1-1",
            "${dir.absolutePath}$sep.$sep..$sep..${sep}files${sep}local${sep}likes.json",
            "${dir.absolutePath}${sep}sub$sep..$sep..${sep}local${sep}likes.json",
            File(files, "local/likes.json").absolutePath,
            "${dir.absolutePath}${sep}pl1-1$sep..$sep..${sep}local${sep}likes.json",
        )) assertFalse(p, isOwnCover(p, dir))
        // a nested folder is not "directly inside" either
        val nested = File(dir, "x/pl1-1").apply { parentFile!!.mkdirs(); writeText("x") }
        assertFalse(isOwnCover(nested.absolutePath, dir))
        // `..` that resolves back into the folder is fine
        assertTrue(isOwnCover("${dir.absolutePath}${sep}x$sep..${sep}pl1-1", dir))
    }

    @Test fun backupCoversKeepWebLinksAndOwnPicturesOnly() {
        val (_, dir) = covers()
        val own = File(dir, "pl1-5").absolutePath
        val evil = "${dir.absolutePath}${File.separator}..${File.separator}local${File.separator}likes.json"
        assertEquals("https://e-cdns-images.dzcdn.net/x.jpg", safeCover("https://e-cdns-images.dzcdn.net/x.jpg", dir))
        assertEquals("http://x/y.png", safeCover("http://x/y.png", dir))
        assertEquals(own, safeCover(own, dir))
        assertNull(safeCover(evil, dir))
        assertNull(safeCover("file://$evil", dir))
        assertNull(safeCover("content://media/external/images/1", dir))
        assertNull(safeCover("/sdcard/Download/x.jpg", dir))
        assertNull(safeCover("", dir))

        val src = JSONObject().put("app", "rizetune-local-android").put("playlists", org.json.JSONArray()
            .put(JSONObject().put("id", 1).put("name", "a").put("cover", evil).put("entries", org.json.JSONArray()))
            .put(JSONObject().put("id", 2).put("name", "b").put("cover", "https://x/y.jpg").put("entries", org.json.JSONArray()))
            .put(JSONObject().put("id", 3).put("name", "c").put("cover", own).put("entries", org.json.JSONArray()))
            .put(JSONObject().put("id", 4).put("name", "d").put("cover", 42).put("entries", org.json.JSONArray()))
            .put(JSONObject().put("id", 5).put("name", "e").put("entries", org.json.JSONArray())))
        val out = sanitizeBackupCovers(src, dir).getJSONArray("playlists")
        val got = (0 until out.length()).map { out.getJSONObject(it).let { p -> if (p.has("cover")) p.getString("cover") else null } }
        assertEquals(listOf(null, "https://x/y.jpg", own, null, null), got)
        // the original stays as it was
        assertEquals(evil, src.getJSONArray("playlists").getJSONObject(0).getString("cover"))
        // and what parsePl reads afterwards has no cover pointing out of the folder
        assertNull(parsePl(out.getJSONObject(0)).cover)
    }

    // ---------------------------------------------------------------- restore: how much of the backup is found here
    private val here = linkedMapOf(5 to songKey("Pitty", "Me Adora"), 6 to songKey("Cássia Eller", "Malandragem"), 7 to "x|y")

    @Test fun fileIdsCountEachSongOnceAndSkipSongsFromTheInternet() {
        val j = JSONObject("""{"app":"rizetune-local-android","likes":[{"id":5,"at":1},{"id":-3,"at":1,"o":{"key":"yt:a"}}],
            "grades":{"6":{"g":3,"at":1},"8":{"g":3,"at":1,"o":{"key":"dz:8"}}},
            "playlists":[{"id":1,"name":"x","entries":[{"e":1,"t":5},{"e":2,"t":9}]}],
            "plays":[{"t":5,"at":1,"ms":1},{"t":10,"at":1,"ms":1}]}""")
        assertEquals(mapOf(5 to false, 6 to false, 8 to true, 9 to false, 10 to false), backupFileIds(j))
        assertTrue(backupFileIds(JSONObject("""{"app":"rizetune-local-android","likes":[{"id":-3,"at":1,"o":{"key":"yt:a"}}]}""")).isEmpty())
    }

    @Test fun coverageCountsWhatLandsHere() {
        val j = JSONObject("""{"app":"rizetune-local-android","likes":[{"id":5,"at":1},{"id":900,"at":1},{"id":901,"at":1},{"id":902,"at":1,"o":{"key":"dz:1"}}],
            "index":{"5":"pitty|me adora","900":"cassia eller|malandragem","901":"gone|a","902":"gone|b"}}""")
        // 5 (same id), 900 (same song, other id), 902 (streams) stay; 901 is dropped
        assertEquals(3 to 4, backupCoverage(j, here))
        // an empty library finds nothing but what streams
        assertEquals(1 to 4, backupCoverage(j, emptyMap()))
    }

    @Test fun mostOfTheBackupMissingIsAMismatch() {
        val j = JSONObject("""{"app":"rizetune-local","likes":[{"id":111,"at":1},{"id":222,"at":1},{"id":333,"at":1}],
            "index":{"111":"pitty|me adora","222":"nobody|a","333":"nobody|b"}}""")
        val (kept, total) = backupCoverage(j, here)
        assertEquals(1 to 3, kept to total)
        assertTrue(kept * 2 < total)
        assertEquals("só 1 de 3 músicas do backup foram encontradas neste aparelho — confira se a biblioteca terminou de carregar",
            RestoreMismatch(kept, total).message)
    }

    // ---------------------------------------------------------------- same phone, tags edited since the backup
    @Test fun aSongWhoseTagsChangedKeepsItsIdOnTheSamePhone() {
        // id 5 was "pitty|me adora (ao vivo)" when the backup was made; the title was fixed since
        val j = remapBackup(JSONObject("""{"app":"rizetune-local-android","version":2,
            "likes":[{"id":5,"at":1}],"plays":[{"t":5,"at":1,"ms":1}],"grades":{"5":{"g":5,"at":1}},
            "playlists":[{"id":1,"name":"x","entries":[{"e":1,"t":5}]}],
            "index":{"5":"pitty|me adora (ao vivo)"}}"""), here)
        assertEquals(5, j.getJSONArray("likes").getJSONObject(0).getInt("id"))
        assertEquals(5, j.getJSONArray("plays").getJSONObject(0).getInt("t"))
        assertEquals(5, j.getJSONObject("grades").getJSONObject("5").getInt("g"))
        assertEquals(5, j.getJSONArray("playlists").getJSONObject(0).getJSONArray("entries").getJSONObject(0).getInt("t"))
        // the artist changed instead: kept too
        val k = remapBackup(JSONObject("""{"app":"rizetune-local-android","likes":[{"id":6,"at":1}],"index":{"6":"cassia|malandragem"}}"""), here)
        assertEquals(6, k.getJSONArray("likes").getJSONObject(0).getInt("id"))
    }

    @Test fun anIdAnotherBackupSongLandsOnIsNotTakenTwice() {
        // 5 was retagged, but the backup also has the song now called "pitty|me adora" under id 50: that one gets 5
        val j = remapBackup(JSONObject("""{"app":"rizetune-local-android",
            "likes":[{"id":5,"at":1},{"id":50,"at":2}],
            "index":{"5":"pitty|outra","50":"pitty|me adora"}}"""), here)
        val likes = j.getJSONArray("likes")
        assertEquals(listOf(5), (0 until likes.length()).map { likes.getJSONObject(it).getInt("id") })
        assertEquals(2L, likes.getJSONObject(0).getLong("at"))
    }

    @Test fun anIdThatIsADifferentSongHereIsNotKept() {
        // another phone: id 7 here is "x|y", the backup's 7 was something else entirely
        val j = remapBackup(JSONObject("""{"app":"rizetune-local-android","likes":[{"id":7,"at":1}],"index":{"7":"queen|bohemian rhapsody"}}"""), here)
        assertEquals(0, j.getJSONArray("likes").length())
        // web ids are not MediaStore ids: never kept by id alone
        val w = remapBackup(JSONObject("""{"app":"rizetune-local","likes":[{"id":5,"at":1}],"index":{"5":"pitty|outra"}}"""), here)
        assertEquals(0, w.getJSONArray("likes").length())
    }

    // ---------------------------------------------------------------- copies kept before a restore
    @Test fun aRestoreKeepsTheNewestCopiesAside() {
        val dir = tmp.newFolder("local")
        val f = File(dir, "likes.json").apply { writeText("[1]") }
        File(dir, "likes.json.123.bak").writeText("corrupt copy")   // a corrupt-file copy is never pruned
        for (t in 1L..5L) { f.writeText("[$t]"); keepRestoreCopy(f, now = t, keep = 3) }
        val kept = dir.listFiles()!!.map { it.name }.filter { it.endsWith(".restore.bak") }.sorted()
        assertEquals(listOf("likes.json.3.restore.bak", "likes.json.4.restore.bak", "likes.json.5.restore.bak"), kept)
        assertEquals("[5]", File(dir, "likes.json.5.restore.bak").readText())
        assertTrue(File(dir, "likes.json.123.bak").exists())
        // nothing to keep: no copy
        keepRestoreCopy(File(dir, "plays.json"), now = 9)
        File(dir, "grades.json").writeText("")
        keepRestoreCopy(File(dir, "grades.json"), now = 9)
        assertFalse(dir.listFiles()!!.any { it.name.startsWith("plays.json.") || it.name.startsWith("grades.json.") })
    }

    // ---------------------------------------------------------------- history kept in memory
    @Test fun playsRoundTripAndStayBounded() {
        val p = LocalStore.Play(7, 100, 9_000, done = true, skip = false)
        assertEquals(p, parsePlay(playJson(p)))
        val old = (1..5).map { LocalStore.Play(it, it.toLong(), 1) }
        val add = (6..8).map { LocalStore.Play(it, it.toLong(), 1) }
        assertEquals((4..8).toList(), boundedPlays(old, add, max = 5).map { it.trackId })
        assertEquals((1..8).toList(), boundedPlays(old, add).map { it.trackId })
    }
}
