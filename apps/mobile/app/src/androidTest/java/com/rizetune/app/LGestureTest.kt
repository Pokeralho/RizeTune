package com.rizetune.app

import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rizetune.app.ui.MainActivity
import com.rizetune.app.ui.Tutorial
import androidx.compose.ui.geometry.Offset
import com.rizetune.app.data.Gestures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** On-device check of the two-finger L gesture, using the tutorial's practice page (nothing is sent to anyone). */
@RunWith(AndroidJUnit4::class)
class LGestureTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    private fun ev(down: Long, action: Int, pts: List<Pair<Float, Float>>): MotionEvent {
        val props = Array(pts.size) { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coords = Array(pts.size) { MotionEvent.PointerCoords().apply { x = pts[it].first; y = pts[it].second; pressure = 1f; size = 1f } }
        return MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, pts.size, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
    }
    private fun tap(x: Float, y: Float) {
        val d = SystemClock.uptimeMillis()
        inst.sendPointerSync(ev(d, MotionEvent.ACTION_DOWN, listOf(x to y))); inst.sendPointerSync(ev(d, MotionEvent.ACTION_UP, listOf(x to y)))
    }
    /** Two fingers 180 px apart following [path]. */
    private fun twoFinger(path: List<Pair<Float, Float>>) {
        val d = SystemClock.uptimeMillis()
        fun pair(p: Pair<Float, Float>) = listOf(p.first - 90f to p.second, p.first + 90f to p.second)
        inst.sendPointerSync(ev(d, MotionEvent.ACTION_DOWN, pair(path[0]).take(1)))
        inst.sendPointerSync(ev(d, MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), pair(path[0])))
        for (p in path.drop(1)) { inst.sendPointerSync(ev(d, MotionEvent.ACTION_MOVE, pair(p))); SystemClock.sleep(8) }
        inst.sendPointerSync(ev(d, MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), pair(path.last())))
        inst.sendPointerSync(ev(d, MotionEvent.ACTION_UP, pair(path.last()).take(1)))
    }
    private fun shot(name: String) {
        val b = inst.uiAutomation.takeScreenshot() ?: return
        File(inst.targetContext.getExternalFilesDir(null), "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    @Test fun lGestureOnTutorialPractice() {
        inst.runOnMainSync { Tutorial.replay() }
        inst.startActivitySync(Intent(inst.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        SystemClock.sleep(2500)
        val w = inst.targetContext.resources.displayMetrics.widthPixels.toFloat(); val h = inst.targetContext.resources.displayMetrics.heightPixels.toFloat()
        // "Próximo" twice → practice page
        tap(w * 0.84f, h * 0.955f); SystemClock.sleep(900); tap(w * 0.84f, h * 0.955f); SystemClock.sleep(1200)
        assertTrue("practice page active", Tutorial.practicing)
        // a straight two-finger swipe down must NOT count
        twoFinger((0..20).map { w * 0.4f to h * 0.25f + it * 30f }); SystemClock.sleep(400)
        assertFalse("straight swipe is not an L", Tutorial.practiced)
        // the L: down, then right
        twoFinger((0..20).map { w * 0.35f to h * 0.25f + it * 35f } + (1..20).map { w * 0.35f + it * 25f to h * 0.25f + 700f })
        SystemClock.sleep(300); shot("l_done")
        assertTrue("L recognised", Tutorial.practiced)
        SystemClock.sleep(1500); shot("l_after")
    }

    /** Hand-drawn-like strokes (jitter, uneven speed, odd size) of each bound letter must pick that letter, never a neighbour. */
    @Test fun lettersCompete() {
        val rnd = java.util.Random(7)
        val keys = listOf("P", "L", "M")
        fun handDrawn(k: String, scale: Float): List<Offset> {
            val base = Gestures.shape(k)!!
            val out = mutableListOf<Offset>()
            for (i in 1 until base.size) {
                val a = base[i - 1]; val b = base[i]; val n = 6 + rnd.nextInt(10)
                for (j in 0 until n) { val t = j / n.toFloat(); val q = a + (b - a) * t
                    out += Offset(q.x * scale + rnd.nextGaussian().toFloat() * scale * 0.025f + 300f, q.y * scale + rnd.nextGaussian().toFloat() * scale * 0.025f + 500f) }
            }
            out += Offset(base.last().x * scale + 300f, base.last().y * scale + 500f)
            return out
        }
        var ok = 0; var total = 0
        for (k in keys) repeat(20) { total++; if (Gestures.match(handDrawn(k, 300f + rnd.nextFloat() * 500f), keys)?.first == k) ok++ }
        android.util.Log.i("GestureTest", "letters: $ok/$total")
        assertEquals("every hand-drawn P/L/M recognised as itself", total, ok)
        // a scribble is not any letter
        val scribble = (0..60).map { Offset(400f + rnd.nextFloat() * 400f, 500f + rnd.nextFloat() * 400f) }
        assertNull("random scribble rejected", Gestures.match(scribble, keys))
    }
}
