package com.rizetune.app.ui

import com.rizetune.app.ui.theme.rowPadding
import com.rizetune.app.ui.theme.textScale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class LookTest {
    @Test fun `text size keys match the web`() {
        assertEquals(0.9f, textScale("s")); assertEquals(1f, textScale("")); assertEquals(1.12f, textScale("l")); assertEquals(1.25f, textScale("xl"))
        assertEquals(1f, textScale("bogus"))
    }
    @Test fun `density keys match the web`() {
        assertEquals(4, rowPadding("compact")); assertEquals(8, rowPadding("")); assertEquals(12, rowPadding("roomy")); assertEquals(8, rowPadding("bogus"))
    }
    @Test fun `playlist swatches are the web's`() {
        assertEquals(10, PL_SWATCHES.size); assertEquals("", PL_SWATCHES.first())
        for (c in PL_SWATCHES.drop(1)) assertNotNull(c, com.rizetune.app.data.plColor(c))
    }
}
