package com.rizetune.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LrcTest {
    @Test fun emptyOrBlankIsNone() {
        assertEquals("none", parseLrc(null).status)
        assertEquals("none", parseLrc("  \n \n").status)
        assertEquals("none", parseLrc("﻿").status)
    }

    @Test fun simpleSyncedLines() {
        val l = parseLrc("[00:01.50]Primeira\n[00:03.25]Segunda", "LRCLIB")
        assertTrue(l.synced)
        assertEquals(listOf(1500L, 3250L), l.lines.map { it.t })
        assertEquals(listOf("Primeira", "Segunda"), l.lines.map { it.text })
        assertEquals("LRCLIB", l.source)
    }

    @Test fun multipleStampsOnOneLineRepeatTheVerse() {
        val l = parseLrc("[00:10.00][00:40.00]Refrão\n[00:20.00]Verso")
        assertEquals(listOf(10_000L, 20_000L, 40_000L), l.lines.map { it.t })
        assertEquals(listOf("Refrão", "Verso", "Refrão"), l.lines.map { it.text })
    }

    @Test fun stampWithoutFractionAndColonFraction() {
        val l = parseLrc("[01:02]Sem fração\n[01:03:50]Dois pontos")
        assertEquals(listOf(62_000L, 63_500L), l.lines.map { it.t })
    }

    @Test fun threeDigitFractionAndLongMinutes() {
        val l = parseLrc("[00:00.125]a\n[100:00.00]b")
        assertEquals(125L, l.lines[0].t)
        assertEquals(6_000_000L, l.lines[1].t)
    }

    @Test fun positiveOffsetShowsLyricsEarlier() {
        val l = parseLrc("[ar:Alguém]\n[offset:+500]\n[00:02.00]x\n[00:00.20]y")
        assertEquals(listOf(0L, 1500L), l.lines.map { it.t })   // clamped at zero
    }

    @Test fun negativeOffsetShowsLyricsLater() {
        val l = parseLrc("[offset:-250]\n[00:01.00]x")
        assertEquals(1250L, l.lines.single().t)
    }

    @Test fun crlfAndBomAreHandled() {
        val l = parseLrc("﻿[00:01.00]Um\r\n[00:02.00]Dois\r\n")
        assertEquals(listOf("Um", "Dois"), l.lines.map { it.text })
        assertEquals(listOf(1000L, 2000L), l.lines.map { it.t })
    }

    @Test fun metadataTagsAreNotLines() {
        val l = parseLrc("[ti:Título]\n[ar:Artista]\n[length:03:20]\n[00:05.00]Canta")
        assertEquals(1, l.lines.size)
        assertEquals("Canta", l.lines[0].text)
    }

    @Test fun bracketsInsideTheVerseAreKept() {
        val l = parseLrc("[00:05.00][Refrão] Vem comigo [x2]")
        assertEquals("[Refrão] Vem comigo [x2]", l.lines.single().text)
    }

    @Test fun blankStampedLineIsAnInstrumentalGap() {
        val l = parseLrc("[00:05.00]Fim do verso\n[00:10.00]\n\n[00:30.00]Volta")
        assertEquals(listOf("Fim do verso", "", "Volta"), l.lines.map { it.text })
    }

    @Test fun enhancedLrcWordTimings() {
        val l = parseLrc("[00:01.00]<00:01.00>Olá <00:01.50>mundo")
        val line = l.lines.single()
        assertEquals("Olá mundo", line.text)
        assertEquals(listOf(1000L to "Olá", 1500L to "mundo"), line.words)
    }

    @Test fun offsetAlsoMovesWordTimings() {
        val w = parseLrc("[offset:1000]\n[00:02.00]<00:02.00>a <00:03.00>b").lines.single().words!!
        assertEquals(listOf(1000L, 2000L), w.map { it.first })
    }

    @Test fun plainTextIsUnsyncedWithStanzasKept() {
        val l = parseLrc("\n\nLinha um\n\nLinha dois\n\n", "arquivo")
        assertFalse(l.synced)
        assertNull(l.status)
        assertEquals(listOf("Linha um", "", "Linha dois"), l.lines.map { it.text })
        assertTrue(l.lines.all { it.t == -1L })
        assertEquals("arquivo", l.source)
    }

    @Test fun outOfOrderStampsAreSorted() {
        val l = parseLrc("[00:09.00]c\n[00:01.00]a\n[00:05.00]b")
        assertEquals(listOf("a", "b", "c"), l.lines.map { it.text })
    }

    // ---------------------------------------------------------------- translations (a second line with the same stamp)
    @Test fun sameStampSecondLineIsTheTranslation() {
        val l = parseLrc("[00:01.00]I love you\n[00:01.00]Eu te amo\n[00:03.00]Goodbye\n[00:03.00]Adeus")
        assertEquals(listOf("I love you", "Goodbye"), l.lines.map { it.text })
        assertEquals(listOf("Eu te amo", "Adeus"), l.lines.map { it.translation })
        assertEquals(listOf(1000L, 3000L), l.lines.map { it.t })
    }

    @Test fun translationsInABlockAfterTheOriginalsStillPair() {
        // some files list every original first, then every translation: the stable sort pairs them by stamp
        val l = parseLrc("[00:01.00]One\n[00:02.00]Two\n[00:01.00]Um\n[00:02.00]Dois")
        assertEquals(listOf("One" to "Um", "Two" to "Dois"), l.lines.map { it.text to it.translation })
    }

    @Test fun aThirdLineWithTheSameStampIsAVerseOfItsOwn() {
        val l = parseLrc("[00:01.00]a\n[00:01.00]b\n[00:01.00]c")
        assertEquals(listOf("a" to "b", "c" to null), l.lines.map { it.text to it.translation })
    }

    @Test fun blankRepeatOfAStampIsDroppedAndBlankLinesGetNoTranslation() {
        assertEquals(listOf("a" to null), parseLrc("[00:01.00]a\n[00:01.00]").lines.map { it.text to it.translation })
        // an instrumental gap followed by a verse with the same stamp: the verse is not hidden under the gap
        assertEquals(listOf("" to null, "b" to null), parseLrc("[00:05.00]\n[00:05.00]b").lines.map { it.text to it.translation })
    }

    @Test fun repeatedChorusStampsAreNotTranslations() {
        val l = parseLrc("[00:10.00][00:40.00]Refrão\n[00:20.00]Verso")
        assertTrue(l.lines.all { it.translation == null })
        assertEquals(3, l.lines.size)
    }

    @Test fun wordTimingsStayWithTheOriginal() {
        val line = parseLrc("[00:01.00]<00:01.00>Hello <00:01.50>world\n[00:01.00]Olá mundo").lines.single()
        assertEquals("Hello world", line.text)
        assertEquals("Olá mundo", line.translation)
        assertEquals(2, line.words!!.size)
    }

    @Test fun theSameLineTwiceAtTheSameStampIsOneLine() {
        // files with every line doubled (two copies merged) are not translations of themselves
        val l = parseLrc("[00:01.00]Hello\n[00:01.00]Hello\n[00:02.00]World\n[00:02.00]World")
        assertEquals(listOf("Hello" to null, "World" to null), l.lines.map { it.text to it.translation })
        // a real translation still pairs, and a repeat of either is dropped
        val t = parseLrc("[00:01.00]I love you\n[00:01.00]Eu te amo\n[00:01.00]Eu te amo\n[00:01.00]I love you")
        assertEquals(listOf("I love you" to "Eu te amo"), t.lines.map { it.text to it.translation })
    }
}
