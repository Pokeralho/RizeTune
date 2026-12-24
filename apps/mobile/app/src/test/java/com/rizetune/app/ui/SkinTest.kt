package com.rizetune.app.ui

import com.rizetune.app.ui.theme.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SkinTest {
    private fun check(name: String, s: Side) {
        for (bg in listOf(s.page, s.sheet)) for ((k, c) in listOf("ink" to s.ink, "ink2" to s.ink2, "ink3" to s.ink3))
            assertTrue("$name $k: ${contrast(c, bg)}", contrast(c, bg) >= 4.4f)
        assertTrue("$name accent: ${contrast(s.kakugan, s.page)}", contrast(s.kakugan, s.page) >= 4.4f)
        assertTrue("$name button: ${contrast(s.onKakugan, s.btn)}", contrast(s.onKakugan, s.btn) >= 4.4f)
    }

    @Test fun `every palette of Sintonia and Capa is readable`() {
        check("sintonia", SINTONIA); check("dock", SINTONIA_DOCK); check("capa", NO_COVER.page); check("night", CAPA_NIGHT); check("capa dark", NO_COVER.night); check("dark player", NO_COVER.nightMask)
    }

    @Test fun `any cover gives readable colours`() {
        for (h in 0..35) for (s in 0..10) for (l in 0..10) {
            val p = coverPaint(h / 36f, s / 10f, l / 10f)
            val at = "h=$h s=$s l=$l"
            assertTrue(at, contrast(p.bg, p.on) >= 4.5f)
            assertTrue(at, contrast(p.ink, p.page.page) >= 4.5f)
            assertTrue(at, contrast(p.mask.btn, p.mask.onKakugan) >= 4.5f)
            assertTrue(at, contrast(p.nightMask.page, p.nightMask.ink) >= 4.5f)
            for (bg in listOf(p.night.page, p.night.sheet, p.night.sheet2)) assertTrue(at, contrast(p.night.kakugan, bg) >= 4.5f)
            assertTrue(at, contrast(p.night.btn, p.night.onKakugan) >= 4.5f)
        }
    }

    @Test fun `an unknown style falls back to the Original`() {
        assertEquals("", skinOf("nope").key)
        assertEquals(4, SKINS.map { it.key }.toSet().size)
    }

    @Test fun `the poster shrinks for long words and long titles`() {
        assertEquals(92f, posterSize("Kaku", 340f), 0.01f)
        assertTrue(posterSize("Otorrinolaringologista", 340f) < 40f)
        assertTrue(posterSize("Uma música com um nome comprido demais para caber num cartaz", 340f) <= 52f)
        assertTrue(posterSize("", 340f) > 0f)
    }

    @Test fun `the eye is symmetric in outline and has a slit`() {
        val b = eyeBars(81)
        assertEquals(81, b.size)
        assertTrue(b.all { it in 0.05f..1f })
        assertTrue(b[40] < b[34])
    }
}
