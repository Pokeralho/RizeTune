package com.rizetune.app

import com.rizetune.app.data.Grades
import com.rizetune.app.data.gradeSections
import com.rizetune.app.data.parseGrades
import com.rizetune.app.ui.theme.rowPadding
import com.rizetune.app.ui.theme.textScale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GradesTest {
    @Test fun `grades map parses ids and drops out-of-range values`() =
        assertEquals(mapOf(12 to 6, 7 to 1), parseGrades("""{"12":6,"7":1,"9":0,"3":7,"x":4}"""))

    @Test fun `empty grades body`() = assertEquals(emptyMap<Int, Int>(), parseGrades("{}"))

    @Test fun `two vocabularies on one scale`() {
        assertEquals("SSS", Grades.info(6, "ghoul")!!.short)
        assertEquals("C", Grades.info(1, "human")!!.short)
        assertEquals("Classe Especial", Grades.info(6, "ccg")!!.name)
        assertEquals("R3", Grades.info(1, "ccg")!!.short)
        assertEquals(Grades.info(4, "ghoul")!!.hint, Grades.info(4, "ccg")!!.hint)
        assertNull(Grades.info(0, "ghoul")); assertNull(Grades.info(7, "ccg"))
    }

    @Test fun `picker order is highest first`() = assertEquals(listOf(6, 5, 4, 3, 2, 1), Grades.ORDER)

    @Test fun `sections highest first, server order kept inside each`() {
        val items = listOf("a" to 3, "b" to 6, "c" to 3, "d" to 0, "e" to 6, "f" to 1)
        val s = gradeSections(items) { it.second }
        assertEquals(listOf(6, 3, 1), s.map { it.first })
        assertEquals(listOf("b", "e"), s[0].second.map { it.first })
        assertEquals(listOf("a", "c"), s[1].second.map { it.first })
        assertTrue(s.none { (g, _) -> g == 0 })
    }
}

class LookTest {
    @Test fun `text size keys match the web`() {
        assertEquals(0.9f, textScale("s")); assertEquals(1f, textScale("")); assertEquals(1.12f, textScale("l")); assertEquals(1.25f, textScale("xl"))
        assertEquals(1f, textScale("bogus"))
    }
    @Test fun `density keys match the web`() {
        assertEquals(4, rowPadding("compact")); assertEquals(8, rowPadding("")); assertEquals(12, rowPadding("roomy"))
    }
}
