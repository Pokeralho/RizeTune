package com.rizetune.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Chapters, the small frames of the seek bar and the subtitles of a video. */
class VideoInfoTest {
    @Test fun `chapters come in order, each once, and one alone is none`() {
        val l = tidyChapters(listOf(Chapter(60_000, "Meio"), Chapter(0, "Início"), Chapter(60_000, "Repetido"), Chapter(90_000, " ")))
        assertEquals(listOf("Início", "Meio"), l.map { it.title })
        assertEquals(0, chapterAt(l, 59_999)); assertEquals(1, chapterAt(l, 60_000)); assertEquals(-1, chapterAt(emptyList(), 5))
        assertTrue(tidyChapters(listOf(Chapter(0, "Tudo"))).isEmpty())
    }

    @Test fun `a frame is found on its sheet`() {
        val f = Frames(listOf("a", "b"), 160, 90, 30, 10_000, 5, 5)
        fun at(ms: Long) = f.at(ms)!!.let { Triple(it.sheet, it.x, it.y) }
        assertEquals(Triple("a", 0, 0), at(0)); assertEquals(Triple("a", 160, 0), at(19_999))
        assertEquals(Triple("a", 0, 90), at(50_000)); assertEquals(Triple("b", 0, 0), at(250_000))
        assertEquals("past the end: the last one", Triple("b", 640, 0), at(9_000_000))
        assertNull("a sheet that is missing", f.copy(sheets = listOf("a")).at(250_000)); assertNull(f.copy(every = 0).at(1))
    }

    @Test fun `subtitles roll, each line until the next one`() {
        val l = parseSubtitles("""{"events":[{"tStartMs":0,"dDurationMs":9000,"id":1},
            {"tStartMs":1000,"dDurationMs":5000,"segs":[{"utf8":"bom "},{"utf8":"dia","tOffsetMs":300}]},
            {"tStartMs":2900,"aAppend":1,"dDurationMs":100,"segs":[{"utf8":"\n"}]},
            {"tStartMs":3000,"dDurationMs":2000,"segs":[{"utf8":"tudo bem"}]}]}""")
        assertEquals(listOf(Subtitle(1000, 3000, "bom dia"), Subtitle(3000, 5000, "tudo bem")), l)
        assertNull(subtitleAt(l, 999)); assertEquals("bom dia", subtitleAt(l, 2999)); assertEquals("tudo bem", subtitleAt(l, 3000)); assertNull(subtitleAt(l, 5000))
        assertTrue(parseSubtitles("{}").isEmpty()); assertNull(subtitleAt(emptyList(), 0))
    }
}
