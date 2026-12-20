package com.rizetune.app.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class RecsTest {
    private val day = 86_400_000L
    private val now = 1_766_000_000_000L
    private val genres = listOf("rock", "rock/indie", "mpb", "mpb; samba", "eletrônica", "rock")

    private fun track(id: Int, artist: Int, genre: String? = null, durationMs: Long = 200_000) = Track(
        id = id, title = "t$id", trackNo = null, durationMs = durationMs, artist = ArtistRef(artist, "Artista $artist"), album = AlbumRef(artist, "x", null, null),
        audio = AudioInfo(null, null, false, null, null, null, 0), replayGainDb = null, bpm = null, energy = null, genre = genre,
        hasWaveform = false, lyrics = null, sha256 = null, raw = JSONObject(),
    )
    private fun play(id: Int, at: Long, ms: Long = 180_000, done: Boolean = true, skip: Boolean = false) = Play(id, at, ms, done, skip)

    /** 6 artists × 8 songs; 120 plays of artists 1–4 every 5 h (every 5th skipped) and 10 old plays of artist 6. */
    private val lib = (0 until 6).flatMap { a -> (0 until 8).map { k -> track(a * 10 + k + 1, a + 1, genres[a]) } }
    private val history = (0 until 120).map { i -> val sk = i % 5 == 0; play(lib[(i * 7) % 30].id, now - (119 - i) * 5 * 3_600_000L, if (sk) 10_000 else 180_000, !sk, sk) } +
        (0 until 10).map { i -> play(lib[40 + i % 8].id, now - 60 * day - i * 3_600_000L, 200_000) }
    private val likes = setOf(41, 42, 3)
    private val grades = mapOf(41 to 5, 43 to 6, 44 to 4, 12 to 1)

    private fun home(hour: Int = 15, tracks: List<Track> = lib, plays: List<Play> = history, l: Set<Int> = likes, g: Map<Int, Int> = grades) =
        buildHome(tracks, plays, l, g, now, ZoneOffset.UTC, hour, "2026-12-20")

    private fun dump(h: HomeFeed) = h.shelves.joinToString("\n") { s ->
        s.key + ":" + if (s.mixes.isNotEmpty()) s.mixes.joinToString(" ") { m -> "${m.key}[${m.sub}]=" + m.tracks.joinToString(",") { it.id.toString() } }
        else s.tracks.joinToString(",") { it.id.toString() }
    }

    // ---------------------------------------------------------------- same numbers as the web (smartshuffle.js / recs.js under node)
    @Test fun seededRandomMatchesTheWeb() {
        assertEquals(4119429919L, seedOf("2026-12-20|3").toLong() and 0xffffffffL)
        assertEquals(2166136261L, seedOf("").toLong() and 0xffffffffL)
        val r = Mulberry32(seedOf("2026-12-20|3"))
        assertEquals(0.2701748351100832, r(), 0.0)
        assertEquals(0.7259071180596948, r(), 0.0)
        assertEquals(0.23957681911997497, r(), 0.0)
    }

    @Test fun smartOrderMatchesTheWeb() {
        val items = listOf("a" to 1.0, "a" to 2.0, "b" to 1.0, "c" to 0.5, "a" to 1.0, "b" to 3.0)
        assertEquals(listOf(5, 4, 3, 1, 2, 0), tasteOrder(items, Mulberry32(42)))
    }

    @Test fun homeMatchesTheWeb() {
        val h = home()
        assertFalse(h.firstRun)
        assertEquals("Artista 3", h.similarSeed?.name)
        assertEquals(listOf("Artista 3", "Artista 1", "Artista 2", "Artista 4", "Artista 5", "Artista 6"), h.favourites)
        assertEquals("""
            continue:28,21,12,3,23,14,5,34,16,7,36,27
            mixes:part-tarde[O que você costuma ouvir à tarde]=57,55,54,53,58,56 mix-3[Artista 3 e Artista 4]=24,38,26,37,27,35,23,34,21,33,22,31,28,36 mix-1[Artista 1, Artista 6 e Artista 2]=56,8,17,53,5,16,57,3,15,52,2,14,55,7,58,11,54,4,51 mix-5[Artista 5]=44,41,43,42,46,47,45,48
            top:28,21,12,3,23,14,5,34,16,7,36,27,11,2,31,22,4,33,24,15
            similar:35,38,37,31
            rediscover:41,43,42
            grades:43,41,44
            unheard:45,48,38,37
        """.trimIndent(), dump(h))
        assertEquals(listOf("Continue de onde parou", "Feito para você", "Suas mais tocadas", "Parecido com Artista 3", "Redescubra", "Notas altas", "Ainda sem play"), h.shelves.map { it.title })
        assertEquals("Sua tarde", h.shelves[1].mixes[0].title)
    }

    // ---------------------------------------------------------------- behaviour
    @Test fun theSameDayGivesTheSameHomeAndTheNextDayNewMixes() {
        assertEquals(dump(home()), dump(home()))
        val tomorrow = buildHome(lib, history, likes, grades, now, ZoneOffset.UTC, 15, "2026-12-21")
        val mixes = { h: HomeFeed -> h.shelves.first { it.key == "mixes" }.mixes.map { m -> m.tracks.map { it.id } } }
        assertTrue(mixes(home()) != mixes(tomorrow))
        // the same songs, only reordered
        assertEquals(mixes(home()).map { it.toSet() }.drop(1), mixes(tomorrow).map { it.toSet() }.drop(1))
    }

    @Test fun noHistoryIsAFirstRunWithNoShelves() {
        val h = home(plays = emptyList(), l = emptySet(), g = emptyMap())
        assertTrue(h.firstRun)
        assertTrue(h.shelves.isEmpty())
        assertNull(h.similarSeed)
        // a like alone is already a signal
        assertFalse(home(plays = emptyList(), l = setOf(1), g = emptyMap()).firstRun)
    }

    @Test fun playsOfSongsNoLongerOnThePhoneAreIgnored() {
        val h = home(plays = listOf(play(999, now - 1000), play(998, now - 2000)), l = emptySet(), g = emptyMap())
        assertTrue(h.firstRun)
        assertTrue(h.shelves.isEmpty())
    }

    @Test fun continueSkipsWhatWasJustSkippedAndOldPlays() {
        val plays = listOf(play(1, now - 20 * day), play(2, now - 3 * day), play(3, now - 2 * day, 5_000, false, true), play(2, now - day), play(4, now - 1000))
        val cont = continueListening(buildTaste(lib, plays, emptySet(), emptyMap(), now) { 0 })
        assertEquals(listOf(4, 2), cont.map { it.id })
    }

    @Test fun skipsCountAgainstASong() {
        val heard = buildTaste(lib, List(4) { play(1, now - it * day) }, emptySet(), emptyMap(), now) { 0 }
        val skipped = buildTaste(lib, List(4) { play(1, now - it * day, 5_000, false, true) }, emptySet(), emptyMap(), now) { 0 }
        assertTrue(heard.affOf(1) > 1)
        assertTrue(skipped.affOf(1) < 0)
        assertTrue(shuffleWeight(heard.stats[1], now = now) > shuffleWeight(skipped.stats[1], now = now))
        // a song skipped a lot never makes the most played
        assertEquals(listOf(1), mostPlayed(heard, 5).map { it.id }.filter { it == 1 })
        assertTrue(mostPlayed(skipped, 5).isEmpty())
    }

    @Test fun likesAndGradesPullWeightUp() {
        assertEquals(1.0, shuffleWeight(null, now = now), 1e-9)
        assertEquals(1.4, shuffleWeight(null, liked = true, now = now), 1e-9)
        assertEquals(2.05, shuffleWeight(null, grade = 6, now = now), 1e-9)
        assertTrue(affinity(null, grade = 6) > affinity(null, liked = true))
        assertTrue(affinity(null, grade = 1) < 0)
    }

    @Test fun theTimeOfDayMixNeedsFiveSongsOfThatHour() {
        // 6 songs heard twice each in the evening (UTC 20:00)
        val evening = now - now % day + 20 * 3_600_000L - day
        val plays = (1..6).flatMap { id -> listOf(play(id, evening - id * 60_000), play(id, evening - day - id * 60_000)) }
        val T = buildTaste(lib, plays, emptySet(), emptyMap(), now) { java.time.Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).hour }
        val m = daypartMix(T, 21, Mulberry32(1))!!
        assertEquals("Sua noite", m.title)
        assertEquals("noite", m.daypart)
        assertEquals((1..6).toSet(), m.tracks.map { it.id }.toSet())
        assertNull(daypartMix(T, 9, Mulberry32(1)))
    }

    @Test fun mixesSpreadArtists() {
        val h = home()
        for (m in h.shelves.first { it.key == "mixes" }.mixes) {
            val a = m.tracks.map { it.artist.id }
            if (a.toSet().size > 1) assertTrue(m.title, a.zipWithNext().none { (x, y) -> x == y })
            assertEquals(m.tracks.size, m.tracks.map { it.id }.toSet().size)
        }
    }

    @Test fun arrangeSpreadsADominantArtistInEvenRuns() {
        val artists = listOf("a", "a", "a", "a", "b", "c")
        val out = arrange(artists.indices.toList(), artists).map { artists[it] }
        assertEquals(6, out.size)
        assertTrue(out.joinToString(""), "aaa" !in out.joinToString(""))
    }

    @Test fun badGradesNeverReachRediscoverOrMixes() {
        val h = home()
        val all = h.shelves.flatMap { s -> s.tracks + s.mixes.flatMap { it.tracks } }.filter { it.id == 12 }
        // 12 has grade 1: only the plain history shelves may show it
        assertTrue(h.shelves.filter { it.key in setOf("mixes", "rediscover", "grades") }.none { s -> (s.tracks + s.mixes.flatMap { it.tracks }).any { it.id == 12 } })
        assertTrue(all.isNotEmpty())
    }

    // ---------------------------------------------------------------- server edition: the history and the fallback
    @Test fun historyRowsMapCompletedAndSkipped() {
        val h = parseHistory("""{"events":[[5,1766000000000,180000,1,0],[7,1766000100000,9000,0,1],[9,1766000200000,0,false,true]]}""")
        assertEquals(listOf(Play(5, 1_766_000_000_000, 180_000, true, false), Play(7, 1_766_000_100_000, 9_000, false, true), Play(9, 1_766_000_200_000, 0, false, true)), h)
        assertTrue(parseHistory("""{"events":[]}""").isEmpty())
    }

    @Test fun serverHistoryGivesTheSameHome() {
        val body = JSONObject().put("events", org.json.JSONArray(history.sortedBy { it.at }.map { p ->
            org.json.JSONArray(listOf(p.trackId, p.at, p.playedMs, if (p.done) 1 else 0, if (p.skip) 1 else 0))
        })).toString()
        val h = homeFeed(lib, parseHistory(body), emptyList(), likes, grades, now, ZoneOffset.UTC)
        assertEquals(dump(buildHome(lib, history, likes, grades, now, ZoneOffset.UTC)), dump(h))
    }

    @Test fun anOlderServerWithoutHistoryShowsItsRecentList() {
        val recent = lib.take(3)
        val h = homeFeed(lib, null, recent, emptySet(), emptyMap(), now, ZoneOffset.UTC)
        assertTrue(h.firstRun)
        assertEquals(listOf("continue"), h.shelves.map { it.key })
        assertEquals(recent, h.shelves[0].tracks)
        // with a history the server's recent list is not used, and none at all adds nothing
        assertTrue(homeFeed(lib, emptyList(), recent, emptySet(), emptyMap(), now, ZoneOffset.UTC).shelves.isEmpty())
        assertTrue(homeFeed(lib, null, emptyList(), emptySet(), emptyMap(), now, ZoneOffset.UTC).shelves.isEmpty())
    }
}
