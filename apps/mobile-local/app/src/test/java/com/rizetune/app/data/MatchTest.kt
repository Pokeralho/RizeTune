package com.rizetune.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MatchTest {
    private fun c(url: String, title: String, uploader: String, sec: Long, music: Boolean = false) = MatchCandidate(url, title, uploader, sec, music)

    @Test fun normStripsAccentsAndCase() {
        assertEquals("joao gilberto", norm("  João GILBERTO "))
        assertEquals("acao", norm("Ação"))
        assertEquals("cafe", norm("Café"))
    }

    @Test fun wordsDropPunctuation() {
        assertEquals(listOf("guns", "n", "roses", "sweet", "child", "o", "mine"), words("Guns N' Roses — Sweet Child O' Mine!"))
        assertEquals(emptyList<String>(), words("  ...  "))
    }

    @Test fun phrasesMatchWholeWordsOnly() {
        assertTrue(hasPhrase(words("Song (Live at Wembley)"), "live"))
        assertFalse(hasPhrase(words("Stayin' Alive"), "live"))
        assertTrue(hasPhrase(words("Música Ao Vivo"), "ao vivo"))
        assertFalse(hasPhrase(words("ao"), "ao vivo"))
        assertTrue(hasPhrase(words("Song 8D Audio"), "8d"))
    }

    @Test fun coreTitleDropsDecorations() {
        assertEquals("Song", coreTitle("Song (feat. Someone)"))
        assertEquals("Song", coreTitle("Song - Remastered 2011"))
        assertEquals("(Untitled)", coreTitle("(Untitled)"))
    }

    @Test fun aConcertByAnyOfItsNamesIsTheLiveVersionAskedFor() {
        val live = c("live", "Copper Lantern - Paper River feat. Tin | Live DVD in Lisbon", "Copper Lantern", 158)
        val cands = listOf(c("other", "Copper Lantern - Paper River - TOP HITS", "Top Hits", 148), live, c("plain", "Copper Lantern - Paper River | Blue Moments", "Copper Lantern", 157))
        assertEquals(listOf("live", "plain", "other"), rankMatches("Paper River (Ao Vivo)", "Copper Lantern", 155_000, cands).map { it.url })
        assertTrue(matchScore("Paper River", "Copper Lantern", 155_000, live) > MATCH_REJECT_SCORE) // the studio one was asked for
    }

    @Test fun topicUploadBeatsVideoAndLiveAndKaraoke() {
        val cands = listOf(
            c("v1", "Queen - Bohemian Rhapsody (Official Video Remastered)", "Queen Official", 359),
            c("live", "Bohemian Rhapsody (Live Aid 1985)", "Queen Official", 356),
            c("topic", "Bohemian Rhapsody", "Queen - Topic", 355, music = true),
            c("kar", "Bohemian Rhapsody - Karaoke Version", "Sing King", 354),
        )
        val ranked = rankMatches("Bohemian Rhapsody", "Queen", 354_000, cands).map { it.url }
        assertEquals("topic", ranked.first())
        assertFalse("live" in ranked)
        assertFalse("kar" in ranked)
        assertTrue("v1" in ranked)
    }

    @Test fun unwantedWordIsFineWhenTheWantedTitleHasIt() {
        val live = c("a", "Oasis - Live Forever", "Oasis", 277)
        assertTrue(matchScore("Live Forever", "Oasis", 276_000, live) < 10)
        val asked = c("b", "Song (Ao Vivo)", "Artista", 200)
        assertTrue(matchScore("Song (Ao Vivo)", "Artista", 200_000, asked) < 10)
    }

    @Test fun differentSongIsRejected() {
        val other = c("x", "Completely Different Track", "Another Band", 210)
        assertTrue(rankMatches("Bohemian Rhapsody", "Queen", 354_000, listOf(other)).isEmpty())
    }

    @Test fun everyArtistWordCounts() {
        val full = c("full", "Anitta, Pedro Sampaio - Song", "Anitta", 180)
        val first = c("first", "Pedro Sampaio - Song", "Pedro Sampaio", 180)
        assertTrue(matchScore("Song", "Anitta, Pedro Sampaio", 180_000, full) < matchScore("Song", "Anitta, Pedro Sampaio", 180_000, first))
        val none = c("none", "Song", "Random Uploader", 180)
        assertTrue(matchScore("Song", "Anitta", 180_000, none) >= 25)
    }

    @Test fun titleOverlapIsRequired() {
        val wrong = c("w", "Queen - Another One Bites The Dust", "Queen - Topic", 354, music = true)
        assertTrue(matchScore("Bohemian Rhapsody", "Queen", 354_000, wrong) > MATCH_REJECT_SCORE)
    }

    @Test fun durationDifferenceCountsAndIsCapped() {
        val near = c("n", "Artist - Song", "Artist", 200)
        val far = c("f", "Artist - Song", "Artist", 260)
        val veryFar = c("vf", "Artist - Song", "Artist", 2000)
        val sNear = matchScore("Song", "Artist", 200_000, near)
        val sFar = matchScore("Song", "Artist", 200_000, far)
        assertTrue(sNear < sFar)
        assertEquals(90.0, matchScore("Song", "Artist", 200_000, veryFar) - sNear, 0.001)
    }

    @Test fun liveStreamsAndDuplicatesAreDropped() {
        val ranked = rankMatches("Song", "Artist", 200_000, listOf(
            c("live", "Artist - Song", "Artist", 0), c("a", "Artist - Song", "Artist", 200), c("a", "Artist - Song", "Artist", 200)))
        assertEquals(listOf("a"), ranked.map { it.url })
    }

    @Test fun unknownDurationStillMatches() {
        val r = rankMatches("Song", "Artist", 0, listOf(c("a", "Artist - Song", "Artist", 200)))
        assertEquals(1, r.size)
    }

    @Test fun dedupeKeyIgnoresCaseAccentsAndPunctuation() {
        assertEquals(dedupeKey("Beyoncé", "Halo!"), dedupeKey("beyonce", "HALO"))
        assertFalse(dedupeKey("A", "Song") == dedupeKey("B", "Song"))
    }
}
