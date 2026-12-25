package com.rizetune.app.ui

import com.rizetune.app.playback.Rhythm
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The body of the kagune: eight tentacles as curves in space that move with the rhythm. The same thing as
 * apps/web/js/kagune-body.js, where every step is explained; [KaguneGl] draws it.
 */
internal class KaguneBody {
    /** a: where it leaves the cover (degrees, 90 = up), l: length, r: thickness, z: how far behind it starts, b: the bands it listens to. */
    class Arm(val a: Int, val l: Float, val r: Float, val z: Float, val b0: Int, val b1: Int, val ph: Float)
    class Wave { var at = 9f; var age = 9f; var s = 0f; var side = 1f; var snare = false }

    val p = Array(ARMS.size) { FloatArray((SEG + 1) * 4) }   // x, y, z, radius
    val n = Array(ARMS.size) { FloatArray((SEG + 1) * 4) }   // a direction across the body, distance along it in radii
    val waves = Array(6) { Wave() }
    private val open = FloatArray(ARMS.size) { 0.2f }; private val speed = FloatArray(ARMS.size)
    private var side = 1f
    var clock = 0.0; private set
    var flow = 0f; private set
    var shock = 9f; private set
    var shockS = 0f; private set
    var push = 0f; private set
    private var hit = 0f; private var boom = 0f; private var lift = 0f; private var burst = 0f
    /** How much closer the camera is, how strong the ring of pressure is and the radius of the cover: they follow the hits without a jump. */
    val zoom get() = 1 + 0.035f * push + 0.06f * boom
    val ring get() = shockS * exp(-shock * 2.2f) * smooth(shock / RISE)
    val disc get() = DISC * (1 + 0.05f * lift + 0.05f * push) * zoom
    private var wild = 0f; private var pose = 0f; private var poseTo = 0f
    private var kicks = 0L; private var snares = 0L; private var drops = 0L; private var beats = 0L

    /** In the place of the one nearest to its end. */
    private fun wave(s: Float, side: Float, snare: Boolean) { waves.maxBy { it.at }.let { it.at = 0f; it.age = 0f; it.s = s; it.side = side; it.snare = snare } }

    fun step(r: Rhythm, dt: Float, aspect: Float) {
        val beat = if (r.locked && r.bpm > 0) 60 / r.bpm else 0.6f; val live = (r.level * 5).coerceIn(0f, 1f)
        if (r.kicks != kicks) { kicks = r.kicks; side = -side; wave(0.45f + 0.55f * r.kick, side, false); hit = max(hit, r.kick) }
        if (r.snares != snares) { snares = r.snares; wave(0.5f + 0.5f * r.snare, -side, true) }
        if (r.drops != drops) { drops = r.drops; shock = 0f; shockS = 1f; burst = 7f }
        if (r.beats != beats) { beats = r.beats; if (r.locked && r.bar == 0) { poseTo = 1 - poseTo; if (shock > 1.2f) { shock = 0f; shockS = 0.28f * live } } }
        for (w in waves) { w.at += dt / (beat * 0.8f); w.age += dt }
        shock += dt; hit *= exp(-dt * 7)
        push += (hit - push) * (1 - exp(-dt * 32)); boom += (r.drop - boom) * (1 - exp(-dt * 18)); lift += (r.bass - lift) * (1 - exp(-dt * 22))
        var rate = if (r.locked) r.bpm / 60.0 else 0.35 + 1.3 * live
        if (r.locked) { val d = r.clock - clock; rate *= 1 + (d - round(d)).coerceIn(-0.4, 0.4) * 0.9 }
        clock += dt * rate * (0.12 + 0.88 * live)
        wild += ((r.energy * 2.1f + r.drop * 0.5f).coerceIn(0f, 1f) - wild) * (1 - exp(-dt * 1.6f))
        pose += (poseTo - pose) * (1 - exp(-dt * 2.4f))
        flow += dt * (0.05f + 0.25f * r.level + 0.9f * r.kick * r.kick + 0.9f * r.drop)
        val more = burst * (1 - exp(-dt * 22)); burst -= more
        ARMS.forEachIndexed { i, arm ->
            var e = 0f; for (k in arm.b0 until arm.b1) e += r.bands[k]; e /= arm.b1 - arm.b0
            val to = 0.16f + 0.42f * wild + 0.5f * e + 0.2f * push + 0.35f * boom; val h = dt / 3; speed[i] += more
            repeat(3) { speed[i] += ((to - open[i]) * 150 - speed[i] * 13) * h; open[i] += speed[i] * h }
            bend(i, arm, open[i].coerceIn(0.05f, 1.5f), e, aspect)
        }
    }

    private fun bend(i: Int, arm: Arm, open: Float, e: Float, aspect: Float) {
        val pp = p[i]; val nn = n[i]; val a0 = arm.a * PI.toFloat() / 180; val out = if (cos(a0) >= 0) 1f else -1f
        val wide = min(max(1f, aspect), 1.9f); val tall = min(max(1f, 1 / aspect), 1.9f); val c = cos(a0); val s = sin(a0)
        val len = arm.l * (1 + (wide - 1) * 0.75f * c * c + (tall - 1) * 0.75f * s * s) * (0.5f + 0.62f * open)
        val t = (clock * PI / 2 % (4 * PI)).toFloat()     // the slowest motion below runs at half of it
        val side = if (s >= -0.25f) out else -out
        val calm = 1 - smooth(open); val hook = 2.9f + 1.9f * calm - 0.6f * open + 0.5f * sin(arm.ph * 3) + (if (i % 2 == 1) 0.4f else -0.4f) * (pose - 0.5f) * 2
        val swing = 0.16f + 0.26f * wild + 0.2f * e; val rr = arm.r * (0.82f + 0.3f * open + 0.1f * push)
        var x = c * DISC * 0.55f; var y = s * DISC * 0.55f; var z = arm.z; var along = 0f; var nx = 0f; var ny = 0f; var nz = 1f
        val du = 1f / SEG
        for (k in 0..SEG) {
            val u = k * du; val w1 = sin(u * 5.2f - t + arm.ph); val w2 = sin(u * 9.4f - t * 2 + arm.ph * 1.7f)
            var th = a0 - side * 0.62f * smooth(u * 2.2f) * (0.6f + 0.4f * open) + side * hook * smooth((u - 0.26f) / 0.8f).pow(1.25f) + swing * u.pow(0.6f) * (w1 + 0.42f * w2)
            var fat = 0f
            for (w in waves) {
                if (w.at > 1.6f) continue
                val d = (u - w.at) / 0.15f; val g = exp(-d * d) * w.s * smooth(w.age / RISE) * sqrt(u + 0.03f)
                th += g * w.side * (if (w.snare) 0.62f * out else 0.4f); fat += g * (if (w.snare) 0.08f else 0.24f)
            }
            val ph = 0.55f * sin(u * 3.4f - t * 0.5f + arm.ph * 2.3f) * u + (0.25f + 0.75f * calm) * 0.9f * smooth((u - 0.35f) / 0.6f) - 0.05f
            val cp = cos(ph); val dx = cos(th) * cp; val dy = sin(th) * cp; val dz = sin(ph)
            val rad = rr * (0.62f + 0.38f * smooth(u * 5)) * (1 - u).pow(0.85f) * (1 + fat) + 0.0016f
            val dot = nx * dx + ny * dy + nz * dz; nx -= dot * dx; ny -= dot * dy; nz -= dot * dz
            val l = sqrt(nx * nx + ny * ny + nz * nz).let { if (it > 0) it else 1f }; nx /= l; ny /= l; nz /= l
            val j = k * 4
            pp[j] = x; pp[j + 1] = y; pp[j + 2] = z; pp[j + 3] = rad
            nn[j] = nx; nn[j + 1] = ny; nn[j + 2] = nz; nn[j + 3] = along
            x += dx * len * du; y += dy * len * du; z += dz * len * du; along += len * du / max(rad, rr * 0.16f)
        }
    }

    companion object {
        const val SEG = 56           // points per tentacle, plus one
        private const val RISE = 0.09f // seconds a hit takes to reach its strength: a body with weight never jumps from one frame to the next
        const val DISC = 0.34f       // radius of the cover; 1 = half of the short side of the screen
        val ARMS = listOf(
            Arm(47, 1.62f, 0.098f, -0.30f, 0, 6, 0.0f), Arm(136, 1.50f, 0.102f, -0.34f, 2, 9, 1.9f),
            Arm(8, 1.48f, 0.086f, -0.42f, 8, 16, 3.1f), Arm(176, 1.60f, 0.084f, -0.40f, 10, 19, 4.4f),
            Arm(-38, 1.30f, 0.076f, -0.32f, 18, 28, 5.3f), Arm(222, 1.38f, 0.080f, -0.36f, 20, 31, 0.8f),
            Arm(78, 1.34f, 0.054f, -0.70f, 30, 42, 2.6f), Arm(254, 1.12f, 0.054f, -0.66f, 34, 47, 3.9f),
        )
        private fun smooth(v: Float): Float { val x = v.coerceIn(0f, 1f); return x * x * (3 - 2 * x) }
    }
}
