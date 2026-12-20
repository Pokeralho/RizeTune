package com.rizetune.app.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GradesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun webShapeIsReadAndBrokenEntriesAreSkipped() {
        val m = parseGrades(JSONObject("""{
            "12":{"g":6,"at":100},
            "-5":{"g":3,"at":200,"o":{"key":"dz:1","title":"x"}},
            "13":{"g":0,"at":1}, "14":{"g":7,"at":1}, "15":"x", "abc":{"g":2,"at":1},
            "16":{"g":2,"at":1,"o":{"title":"no key"}}}"""))
        assertEquals(setOf(12, -5, 16), m.keys)
        assertEquals(6, m.getValue(12).g)
        assertEquals("dz:1", m.getValue(-5).key)
        assertNull(m.getValue(16).online)   // a song from the internet without its key is only a grade
    }

    @Test fun roundTrip() {
        val m = mapOf(1 to Grade(4, 10), -9 to Grade(2, 20, JSONObject().put("key", "sp:z")))
        val back = parseGrades(JSONObject(gradesJson(m).toString()))
        assertEquals(m.mapValues { it.value.g }, back.mapValues { it.value.g })
        assertEquals(20L, back.getValue(-9).at)
        assertEquals("sp:z", back.getValue(-9).key)
    }

    @Test fun gradingReplacesTheSameSongUnderOtherIds() {
        val m = mapOf(-5 to Grade(2, 1, JSONObject().put("key", "dz:1")), 7 to Grade(5, 2))
        // the downloaded copy (id 40) is graded: the stream's entry goes, the song from the internet stays with it
        val out = withGrade(m, 40, 6, null, 99) { id, g -> id == -5 || g.key == "dz:1" }
        assertEquals(setOf(7, 40), out.keys)
        assertEquals(6, out.getValue(40).g)
        assertEquals(99L, out.getValue(40).at)
        assertEquals("dz:1", out.getValue(40).key)
    }

    @Test fun takingTheGradeOff() {
        val out = withGrade(mapOf(1 to Grade(3, 1), 2 to Grade(4, 1)), 1, null, null, 5)
        assertEquals(setOf(2), out.keys)
    }

    @Test fun outOfRangeGradeIsRefused() {
        assertThrows(IllegalArgumentException::class.java) { withGrade(emptyMap(), 1, 0, null, 1) }
        assertThrows(IllegalArgumentException::class.java) { withGrade(emptyMap(), 1, 7, null, 1) }
    }

    @Test fun storedFileSurvivesCorruption() {
        val f = tmp.newFile("grades.json")
        writeAtomic(f, gradesJson(mapOf(3 to Grade(1, 1))).toString())
        assertEquals(setOf(3), parseGrades(readObjectFile(f)).keys)
        f.writeText("{broken")
        assertTrue(parseGrades(readObjectFile(f)).isEmpty())
        assertTrue(tmp.root.listFiles()!!.any { it.name.startsWith("grades.json.") && it.name.endsWith(".bak") })
    }
}
