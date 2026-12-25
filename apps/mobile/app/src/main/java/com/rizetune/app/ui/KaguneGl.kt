package com.rizetune.app.ui

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLES30.*
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.rizetune.app.playback.Spectrum
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** What the surface needs from the app: written by the UI, read by the GL thread. */
internal class KaguneInput {
    @Volatile var playing = false
    @Volatile var progress = 0f
    @Volatile var cover: Bitmap? = null
    @Volatile var mood = floatArrayOf(0.4f, 0.05f, 0.08f)
}

/** False on a phone without OpenGL ES 3, or where the shaders failed: the flat drawing takes over. */
internal var kaguneInSpace by mutableStateOf(true); private set
internal fun hasGles3(c: Context) = ((c.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.deviceConfigurationInfo?.reqGlEsVersion ?: 0) >= 0x30000

/** The Kagune in space. It advances [Spectrum] itself, on its own thread: nothing else may tick it meanwhile. */
@Composable
internal fun KaguneSurface(input: KaguneInput, still: Boolean, modifier: Modifier) {
    val ctx = LocalContext.current; val owner = LocalLifecycleOwner.current
    var broken by remember { mutableStateOf(false) }
    val view = remember {
        GLSurfaceView(ctx).apply {
            setEGLContextClientVersion(3); setEGLConfigChooser(8, 8, 8, 0, 0, 0)
            setRenderer(KaguneRenderer(input, still) { post { broken = true } })
            renderMode = if (still) GLSurfaceView.RENDERMODE_WHEN_DIRTY else GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
    }
    LaunchedEffect(broken) { if (broken) kaguneInSpace = false }
    LaunchedEffect(input.cover, still) { if (still) while (true) { view.requestRender(); kotlinx.coroutines.delay(1000) } }
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) view.onResume() else if (e == Lifecycle.Event.ON_PAUSE) view.onPause() }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o); view.onPause() }
    }
    AndroidView({ view }, modifier)
}

/** The passes of apps/web/js/kagune.js in OpenGL ES 3: scene (antialiased), trails, bloom, picture. */
private class KaguneRenderer(private val input: KaguneInput, private val still: Boolean, private val failed: () -> Unit) : GLSurfaceView.Renderer {
    private class Prog(val id: Int) { private val at = HashMap<String, Int>(); fun u(n: String) = at.getOrPut(n) { glGetUniformLocation(id, n) } }
    private class Target(val tex: Int, val fbo: Int, val w: Int, val h: Int)

    private lateinit var back: Prog; private lateinit var arm: Prog; private lateinit var cell: Prog
    private lateinit var trail: Prog; private lateinit var down: Prog; private lateinit var up: Prog; private lateinit var final: Prog
    private var mesh = 0; private var none = 0; private var count = 0; private var art = 0; private var artOf: Bitmap? = null
    private var inner = GL_RGBA8; private var type = GL_UNSIGNED_BYTE; private var samples = 0
    private var outW = 0; private var outH = 0; private var w = 0; private var h = 0; private var scale = 1f; private var slow = 16f; private var frames = 0; private var pace = 0.016f
    private var scene: Target? = null; private var msFbo = 0; private val msBuf = IntArray(2)
    private var trails = emptyList<Target>(); private var downs = emptyList<Target>(); private var ups = emptyList<Target>()
    private val body = KaguneBody(); private val waves = FloatArray(24); private var last = 0L; private var dead = false; private var posed = false

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        // a new context: whatever the old one held is gone
        scene = null; trails = emptyList(); downs = emptyList(); ups = emptyList(); w = 0; h = 0; art = 0; artOf = null; dead = false
        try { build() } catch (e: Exception) { Log.w("Kagune", e); dead = true; failed() }
    }
    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) { outW = width; outH = height }
    override fun onDrawFrame(gl: GL10?) {
        val now = System.nanoTime(); val gap = if (last == 0L) 0.016f else (now - last) / 1e9f; last = now
        if (dead || outW == 0 || outH == 0) { glClearColor(0f, 0f, 0f, 1f); glClear(GL_COLOR_BUFFER_BIT); return }
        // fewer pixels on a phone that can't keep up, before the motion slows down
        if (!still && gap < 0.2f) { slow += (gap * 1000 - slow) * 0.04f; if (++frames > 60 && slow > 21 && scale > 0.45f) { scale *= 0.8f; frames = 0; slow = 16f } }
        // the screen shows frames evenly even when this is called a little early or late: so does the motion
        pace += (gap.coerceIn(0.001f, 0.05f) - pace) * 0.15f
        try { frame(now, pace) } catch (e: Exception) { Log.w("Kagune", e); dead = true; failed() }
    }

    private fun shader(kind: Int, src: String): Int {
        val s = glCreateShader(kind); glShaderSource(s, KaguneGlsl.HEAD + src); glCompileShader(s)
        val ok = IntArray(1); glGetShaderiv(s, GL_COMPILE_STATUS, ok, 0); check(ok[0] != 0) { "shader: " + glGetShaderInfoLog(s) }
        return s
    }
    private fun make(vs: String, fs: String): Prog {
        val p = glCreateProgram(); for (s in intArrayOf(shader(GL_VERTEX_SHADER, vs), shader(GL_FRAGMENT_SHADER, fs))) { glAttachShader(p, s); glDeleteShader(s) }
        glLinkProgram(p)
        val ok = IntArray(1); glGetProgramiv(p, GL_LINK_STATUS, ok, 0); check(ok[0] != 0) { "program: " + glGetProgramInfoLog(p) }
        return Prog(p)
    }
    private inline fun gen(f: (Int, IntArray, Int) -> Unit) = IntArray(1).also { f(1, it, 0) }[0]

    private fun build() = with(KaguneGlsl) {
        back = make(FULL_VS, BACK_FS); arm = make(ARM_VS, ARM_FS); cell = make(CELL_VS, CELL_FS)
        trail = make(FULL_VS, TRAIL_FS); down = make(FULL_VS, DOWN_FS); up = make(FULL_VS, UP_FS); final = make(FULL_VS, FINAL_FS)
        val ext = glGetString(GL_EXTENSIONS) ?: ""; val v = IntArray(2); glGetIntegerv(GL_MAJOR_VERSION, v, 0); glGetIntegerv(GL_MINOR_VERSION, v, 1)
        val half = "GL_EXT_color_buffer_half_float" in ext || "GL_EXT_color_buffer_float" in ext || v[0] * 10 + v[1] >= 32
        inner = if (half) GL_RGBA16F else GL_RGBA8; type = if (half) GL_HALF_FLOAT else GL_UNSIGNED_BYTE
        val m = IntArray(1); glGetInternalformativ(GL_RENDERBUFFER, inner, GL_SAMPLES, 1, m, 0); samples = min(4, m[0])

        val seg = KaguneBody.SEG; val uv = ByteBuffer.allocateDirect((seg + 1) * (ROUND + 1) * 8).order(ByteOrder.nativeOrder()); val ix = ByteBuffer.allocateDirect(seg * ROUND * 12).order(ByteOrder.nativeOrder())
        for (k in 0..seg) for (j in 0..ROUND) { uv.putFloat(k.toFloat()); uv.putFloat(j / ROUND.toFloat()) }
        for (k in 0 until seg) for (j in 0 until ROUND) { val a = k * (ROUND + 1) + j; val b = a + ROUND + 1; for (q in intArrayOf(a, b, a + 1, a + 1, b, b + 1)) ix.putShort(q.toShort()) }
        uv.flip(); ix.flip(); count = seg * ROUND * 6
        mesh = gen(::glGenVertexArrays); none = gen(::glGenVertexArrays); glBindVertexArray(mesh)
        glBindBuffer(GL_ARRAY_BUFFER, gen(::glGenBuffers)); glBufferData(GL_ARRAY_BUFFER, uv.limit(), uv, GL_STATIC_DRAW); glEnableVertexAttribArray(0); glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, 0)
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, gen(::glGenBuffers)); glBufferData(GL_ELEMENT_ARRAY_BUFFER, ix.limit(), ix, GL_STATIC_DRAW)
        glBindVertexArray(none)
    }

    private fun texture(): Int { val t = gen(::glGenTextures); glBindTexture(GL_TEXTURE_2D, t); for (k in intArrayOf(GL_TEXTURE_MIN_FILTER, GL_TEXTURE_MAG_FILTER)) glTexParameteri(GL_TEXTURE_2D, k, GL_LINEAR); for (k in intArrayOf(GL_TEXTURE_WRAP_S, GL_TEXTURE_WRAP_T)) glTexParameteri(GL_TEXTURE_2D, k, GL_CLAMP_TO_EDGE); return t }
    private fun target(w: Int, h: Int): Target {
        val t = texture(); glTexImage2D(GL_TEXTURE_2D, 0, inner, w, h, 0, GL_RGBA, type, null)
        val f = gen(::glGenFramebuffers); glBindFramebuffer(GL_FRAMEBUFFER, f); glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, t, 0)
        check(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE) { "framebuffer $w×$h" }
        glClearColor(0f, 0f, 0f, 0f); glClear(GL_COLOR_BUFFER_BIT)
        return Target(t, f, w, h)
    }
    private fun size(nw: Int, nh: Int) {
        if (nw == w && nh == h) return
        for (x in listOfNotNull(scene) + trails + downs + ups) { glDeleteTextures(1, intArrayOf(x.tex), 0); glDeleteFramebuffers(1, intArrayOf(x.fbo), 0) }
        if (scene != null) { glDeleteFramebuffers(1, intArrayOf(msFbo), 0); glDeleteRenderbuffers(2, msBuf, 0) }
        w = nw; h = nh; scene = target(w, h)
        glGenRenderbuffers(2, msBuf, 0)
        for ((i, f) in intArrayOf(inner, GL_DEPTH_COMPONENT24).withIndex()) { glBindRenderbuffer(GL_RENDERBUFFER, msBuf[i]); glRenderbufferStorageMultisample(GL_RENDERBUFFER, samples, f, w, h) }
        msFbo = gen(::glGenFramebuffers); glBindFramebuffer(GL_FRAMEBUFFER, msFbo)
        glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_RENDERBUFFER, msBuf[0]); glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, msBuf[1])
        check(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE) { "antialiased framebuffer" }
        fun part(d: Int) = target(max(2, w / d), max(2, h / d))
        trails = List(2) { part(3) }; downs = listOf(6, 12, 24, 48).map(::part); ups = listOf(3, 6, 12, 24).map(::part)
    }
    private fun pass(p: Prog, to: Target?, tex: Target, old: Target? = null) {
        glBindFramebuffer(GL_FRAMEBUFFER, to?.fbo ?: 0); glViewport(0, 0, to?.w ?: outW, to?.h ?: outH); glUseProgram(p.id)
        glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D, tex.tex); glUniform1i(p.u("uTex"), 0)
        if (old != null) { glActiveTexture(GL_TEXTURE1); glBindTexture(GL_TEXTURE_2D, old.tex); glUniform1i(p.u("uOld"), 1) }
        glUniform2f(p.u("uStep"), 1f / tex.w, 1f / tex.h)
    }
    private fun triangle() = glDrawArrays(GL_TRIANGLES, 0, 3)

    private fun frame(now: Long, dt: Float) {
        val k = min(1f, sqrt(1_300_000f / (outW.toFloat() * outH))) * scale; size(max(16, (outW * k).roundToInt()), max(16, (outH * k).roundToInt()))
        val r = Spectrum.tick(now, input.playing); val aspect = outW.toFloat() / outH
        if (!still) body.step(r, dt, aspect) else if (!posed) { posed = true; repeat(40) { body.step(r, 0.05f, aspect) } }
        val cover = input.cover
        if (cover !== artOf) { artOf = cover; if (cover != null) { if (art == 0) art = texture(); glBindTexture(GL_TEXTURE_2D, art); GLUtils.texImage2D(GL_TEXTURE_2D, 0, cover, 0) } }

        val m = min(w, h).toFloat(); val hx = w / m; val hy = h / m; val zoom = body.zoom
        val disc = body.disc; val sway = sin(body.clock * PI / 4).toFloat() * 0.012f; val time = (now / 1_000_000 % 3_600_000) / 1000f
        fun common(p: Prog) {
            glUniform1f(p.u("uTime"), time); glUniform1f(p.u("uKick"), r.kick); glUniform1f(p.u("uHat"), r.hat); glUniform1f(p.u("uLevel"), r.level); glUniform1f(p.u("uDrop"), r.drop); glUniform1f(p.u("uFlow"), body.flow)
            glUniform2f(p.u("uHalf"), hx, hy); glUniform4f(p.u("uView"), DEPTH / hx * zoom, DEPTH / hy * zoom, DEPTH, sway)
        }
        body.waves.forEachIndexed { i, v -> waves[i * 4] = v.at; waves[i * 4 + 1] = if (v.at > 1.4f) 0f else v.s * (if (v.snare) 0.55f else 1f) * min(1f, v.age / 0.04f) }
        // ---- the scene: smoke, tentacles, cells
        glBindFramebuffer(GL_FRAMEBUFFER, msFbo); glViewport(0, 0, w, h); glDisable(GL_BLEND); glDepthMask(true); glClear(GL_DEPTH_BUFFER_BIT)
        glDisable(GL_DEPTH_TEST); glBindVertexArray(none); glUseProgram(back.id); common(back); glUniform3fv(back.u("uMood"), 1, input.mood, 0); triangle()
        glEnable(GL_DEPTH_TEST); glDepthFunc(GL_LESS); glBindVertexArray(mesh); glUseProgram(arm.id); common(arm)
        glUniform4fv(arm.u("uWave"), 6, waves, 0); glUniform2f(arm.u("uRes"), w.toFloat(), h.toFloat()); glUniform1f(arm.u("uDisc"), disc)
        KaguneBody.ARMS.forEachIndexed { i, a ->
            glUniform4fv(arm.u("uP"), KaguneBody.SEG + 1, body.p[i], 0); glUniform4fv(arm.u("uN"), KaguneBody.SEG + 1, body.n[i], 0)
            glUniform1f(arm.u("uBack"), if (a.z < -0.3f) 1f else 0f); glUniform1f(arm.u("uSeed"), i * 7.3f); glDrawElements(GL_TRIANGLES, count, GL_UNSIGNED_SHORT, 0)
        }
        glDepthMask(false); glEnable(GL_BLEND); glBlendFunc(GL_ONE, GL_ONE); glBindVertexArray(none); glUseProgram(cell.id); common(cell); glUniform1f(cell.u("uPx"), m / 2); glDrawArrays(GL_POINTS, 0, CELLS)
        glDisable(GL_BLEND); glDisable(GL_DEPTH_TEST)
        val sc = scene!!
        glBindFramebuffer(GL_READ_FRAMEBUFFER, msFbo); glBindFramebuffer(GL_DRAW_FRAMEBUFFER, sc.fbo); glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, GL_COLOR_BUFFER_BIT, GL_NEAREST)
        // ---- the light around it
        trails = trails.reversed(); pass(trail, trails[0], sc, trails[1]); glUniform1f(trail.u("uKeep"), exp(-dt * 7)); triangle()
        downs.forEachIndexed { i, to -> pass(down, to, if (i > 0) downs[i - 1] else trails[0]); triangle() }
        for (i in 3 downTo 0) { pass(up, ups[i], if (i == 3) downs[3] else ups[i + 1], if (i > 0) downs[i - 1] else trails[0]); glUniform1f(up.u("uKeep"), 0.72f); triangle() }
        // ---- the picture
        pass(final, null, sc, ups[0]); common(final)
        glActiveTexture(GL_TEXTURE2); glBindTexture(GL_TEXTURE_2D, if (art != 0) art else sc.tex); glUniform1i(final.u("uArt"), 2)
        glUniform1f(final.u("uDisc"), disc); glUniform1f(final.u("uCover"), if (cover != null) 1f else -1f); glUniform1f(final.u("uProg"), input.progress)
        glUniform2f(final.u("uShock"), disc + body.shock * 2.4f, body.ring); triangle()
        glActiveTexture(GL_TEXTURE0)
    }

    private companion object { const val ROUND = 20; const val CELLS = 420; const val DEPTH = 3.1f }
}
