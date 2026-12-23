package com.rizetune.app.ui

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

class GestureTest {
    private val rnd = Random(7)
    /** A hand-made stroke through [corners]: many points, a little shaky, at any size and place. */
    private fun hand(vararg corners: Pair<Float, Float>, size: Float = 400f, at: Offset = Offset(200f, 300f), shake: Float = 0.02f): List<Offset> =
        corners.toList().zipWithNext().flatMap { (a, b) -> (0 until 15).map { i -> val k = i / 15f
            at + Offset((a.first + (b.first - a.first) * k + (rnd.nextFloat() - 0.5f) * shake) * size, (a.second + (b.second - a.second) * k + (rnd.nextFloat() - 0.5f) * shake) * size) } } +
            (at + Offset(corners.last().first, corners.last().second) * size)
    private fun circle(size: Float, back: Boolean = false) = (0..40).map { i -> val a = 2 * PI * i / 40 * (if (back) -1 else 1); Offset(500 + (cos(a) * size).toFloat(), 500 + (sin(a) * size).toFloat()) }

    private val v = arrayOf(0f to 0f, 0.5f to 1f, 1f to 0f)
    private val z = arrayOf(0f to 0f, 1f to 0f, 0f to 1f, 1f to 1f)
    private val right = arrayOf(0f to 0f, 1f to 0f)
    private val left = arrayOf(1f to 0f, 0f to 0f)
    private fun set() = Gestures(listOf(
        Drawn(Gestures.L, Doing(Act.LIKE)), Drawn(Gestures.tidy(hand(*v))!!, Doing(Act.PLAY)), Drawn(Gestures.tidy(hand(*z))!!, Doing(Act.SHUFFLE_ALL)),
        Drawn(Gestures.tidy(hand(*right))!!, Doing(Act.NEXT)), Drawn(Gestures.tidy(hand(*left))!!, Doing(Act.PREV)), Drawn(Gestures.tidy(circle(200f))!!, Doing(Act.QUEUE))))
    private fun does(p: List<Offset>) = set().match(p, 180f, 140f)?.does?.act

    @Test fun `each drawing is found at any size and place`() {
        for (size in listOf(200f, 500f, 900f)) for (at in listOf(Offset.Zero, Offset(80f, 900f))) {
            assertEquals(Act.PLAY, does(hand(*v, size = size, at = at))); assertEquals(Act.SHUFFLE_ALL, does(hand(*z, size = size, at = at)))
            assertEquals(Act.NEXT, does(hand(*right, size = size, at = at))); assertEquals(Act.PREV, does(hand(*left, size = size, at = at)))
            assertEquals(Act.LIKE, does(hand(0f to 0f, 0f to 1f, 0.8f to 1f, size = size, at = at)))
        }
        assertEquals(Act.QUEUE, does(circle(330f)))
    }

    @Test fun `the direction counts and a stranger is nobody`() {
        assertNull(does(circle(330f, back = true)))
        assertNull(does(hand(0f to 1f, 0.25f to 0f, 0.5f to 1f, 0.75f to 0f, 1f to 1f)))
        assertNull(does(hand(0f to 1f, 0f to 0f)))
        assertNull(does(emptyList())); assertNull(does(listOf(Offset(1f, 1f), Offset(1f, 1f))))
    }

    @Test fun `a loose L still likes, unless the L was deleted`() {
        val loose = hand(0f to 0f, 0.3f to 1f, 0.75f to 0.9f, size = 600f)
        assertTrue(isL(loose, 180f, 140f))
        assertEquals(Act.LIKE, Gestures().match(loose, 180f, 140f)?.does?.act)
        assertNull(Gestures(emptyList()).match(loose, 180f, 140f))
    }

    @Test fun `a twin is refused`() {
        assertNotNull(set().like(hand(*v))); assertNull(set().like(hand(0f to 1f, 0.5f to 0f, 1f to 1f)))
    }

    @Test fun `gestures come back as they were saved`() {
        val g = set().copy(touches = mapOf(Touch.TWO_FINGERS to Doing(Act.PLAYLIST, 12), Touch.COVER_HOLD to Doing(Act.NONE)))
        assertEquals(g, Gestures.parse(g.toJson()))
        assertEquals(Doing(Act.PLAYLIST, 12), g.of(Touch.TWO_FINGERS)); assertEquals(Doing(Act.NEXT), g.of(Touch.COVER_LEFT))
        assertEquals(Gestures(emptyList()), Gestures.parse(Gestures(emptyList()).toJson()))
        assertNull(Gestures.parse("{")); assertNull(Gestures.parse(null)); assertNull(Doing.parse("FLY"))
        assertFalse(Gestures().drawn.isEmpty())
    }
}
