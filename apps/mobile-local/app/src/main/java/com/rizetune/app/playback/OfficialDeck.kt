package com.rizetune.app.playback

import com.rizetune.app.tr
import org.json.JSONObject
import kotlin.math.abs

/**
 * YouTube's official player as a second deck, for when this network is refused the sound itself. What YouTube asks of an
 * embedded player holds here: it stays visible at a size of its own, with its branding and ads and nothing over it; it
 * stops while the app is not on the screen; and its sound is not touched, so equalizer, fades and A-B loop don't apply.
 *
 * This class is the state only (tested on the JVM): the page with the player is assets/official.html, the view around it
 * is ui/OfficialVideo.kt, the queue is PlayerHub's. Everything runs on the main thread; [tick] is called twice a second.
 */
class OfficialDeck(private val now: () -> Long, private val on: Listener) {
    /** The page with the player in it. */
    fun interface Screen { fun send(m: JSONObject) }
    interface Listener {
        fun changed()
        /** The sound started. */
        fun started()
        fun ended()
        /** Uploads to try are needed, answered with [give]. [round] 0: the song's own; 1: others, when none of those may be embedded. */
        fun need(round: Int, session: Int)
        fun gaveUp(message: String)
    }

    var isOpen = false; private set
    /** One per song: answers that come for an older one are thrown away. */
    var session = 0; private set
    /** What the user wants; it is kept while the app is off the screen, and the song goes on when it comes back. */
    var wanted = false; private set
    var seen = false; private set
    val wantsPlay get() = wanted && seen && !ended
    val waiting get() = wantsPlay && !moving
    var started = false; private set
    var ended = false; private set
    var durationMs = 0L; private set

    private var screen: Screen? = null
    private var ready = false                   // the page can take orders
    private val ids = ArrayDeque<String>()
    private val tried = mutableSetOf<String>()
    private var round = 0
    private var id: String? = null
    private var loaded = false                  // … and it has this song
    private var code = 0
    private var problem: String? = null
    private var since = 0L                      // waiting for the page or for the sound since then
    private var at = 0L; private var clock = 0L; private var moving = false
    private var sought = Long.MIN_VALUE / 2
    private var speed = 1f; private var volume = 100

    // ---------------------------------------------------------------- what the app asks
    fun open(atMs: Long, play: Boolean) {
        reset(); isOpen = true; session++
        wanted = play; set(atMs.coerceAtLeast(0), false); since = now()
        on.need(0, session)
    }
    /** Uploads to try, best first. Empty: the next round, or the end. [why]: what went wrong, if something did. */
    fun give(list: List<String>, session: Int, why: String? = null) {
        if (!isOpen || session != this.session || id != null) return
        if (why != null) problem = why
        list.filterTo(ids) { it !in tried && it !in ids }
        next()
    }
    fun close() { if (!isOpen) return; if (loaded) tell("pause"); reset(); isOpen = false }
    fun play() {
        if (!isOpen || wanted && !ended) return
        wanted = true; since = now()
        if (ended) { ended = false; set(0, false); loaded = false }
        if (seen) { if (loaded) tell("play") else load() }
        on.changed()
    }
    fun pause() { if (!isOpen || !wanted) return; wanted = false; set(positionMs(), false); if (loaded) tell("pause"); on.changed() }
    fun seek(ms: Long) {
        if (!isOpen) return
        set(ms.coerceIn(0, if (durationMs > 0) durationMs else Long.MAX_VALUE), moving)
        if (ended) { ended = false; wanted = false; loaded = false; play(); return }
        sought = now()
        // a video that only waits would start with a seek: it is opened again at the new place
        if (started && loaded) tell("seek") { put("t", at / 1000.0) } else { loaded = false; load() }
        on.changed()
    }
    fun rate(r: Float) { if (r == speed) return; set(positionMs(), moving); speed = r; if (isOpen) tell("rate") { put("rate", r.toDouble()) } }
    fun volume(v: Float) { val n = (v * 100).toInt().coerceIn(0, 100); if (n == volume) return; volume = n; if (isOpen) tell("volume") { put("volume", n) } }
    fun positionMs(): Long = (if (moving) at + ((now() - clock) * speed).toLong() else at).let { if (durationMs > 0) it.coerceAtMost(durationMs) else it }

    // ---------------------------------------------------------------- the screen
    /** A page with the player appeared. It says "ready" when it can take orders. */
    fun attach(s: Screen) { freeze(); screen = s; since = now() }
    fun detach(s: Screen) { if (screen === s) { freeze(); screen = null } }
    private fun freeze() { set(positionMs(), false); ready = false; loaded = false; started = false }
    /** The app is on the screen and nothing covers the player. */
    fun seen(b: Boolean) {
        if (seen == b) return
        if (!b) set(positionMs(), false)
        seen = b
        if (!isOpen) return
        since = now()
        if (!b) { if (loaded) tell("pause") } else if (!loaded) load() else if (wanted) tell("play")
        on.changed()
    }
    fun tick() {
        if (!isOpen || !wantsPlay || started || screen == null) return
        if (!ready && now() - since > START_MS) { problem = problem ?: com.rizetune.app.data.noInternet(); fail() }
        else if (loaded && now() - since > START_MS) refused(0)   // no sound by then, ads included: it asked for a sign-in, or didn't open
    }

    /** What the page says: {ev: ready | net | state | time | error, id, state, t, dur (seconds), refused, code}. */
    fun hear(m: JSONObject) {
        if (!isOpen) return
        when (m.optString("ev")) {
            "ready" -> { ready = true; loaded = false; load(); return }
            "net" -> { problem = com.rizetune.app.data.noInternet(); fail(); return }
        }
        if (id == null || !loaded || m.optString("id") != id) return
        val t = (m.optDouble("t", 0.0).takeIf { it.isFinite() && it >= 0 } ?: 0.0).times(1000).toLong()
        m.optDouble("dur", 0.0).takeIf { it.isFinite() && it > 0 }?.let { val d = (it * 1000).toLong(); if (abs(d - durationMs) > 500) { durationMs = d; on.changed() } }
        when (m.optString("ev")) {
            "error" -> refused(m.optInt("code"))
            "state" -> state(m.optInt("state", -1), t)
            "time" -> when {
                !started -> if (m.optBoolean("refused") && wantsPlay && now() - since > REFUSED_MS) refused(0)   // the player itself says it can't be played
                now() - sought < 1500 && abs(t - at) > 1500 -> Unit   // still the place before the seek
                abs(t - positionMs()) > 150 -> set(t, moving)         // small steps would make the lyrics tremble
            }
        }
    }
    private fun state(s: Int, t: Long) {
        when (s) {
            1 -> {
                val first = !started
                started = true; ended = false; set(t, seen)
                if (!seen) tell("pause") else wanted = true   // ▶ in the player itself counts too
                on.changed(); if (first) on.started()
            }
            2 -> if (started && !ended) { set(t, false); if (seen) wanted = false; on.changed() }
            3 -> { set(positionMs(), false); on.changed() }
            0 -> if (started && !ended) { set(if (durationMs > 0) durationMs else t, false); ended = true; wanted = false; on.changed(); on.ended() }
        }
    }

    // ---------------------------------------------------------------- one upload after the other
    private fun next() {
        id = ids.removeFirstOrNull()
        val v = id
        if (v != null) { tried += v; load(); return }
        if (round == 0) { round = 1; on.need(1, session) } else fail()
    }
    private fun load() {
        val v = id ?: return
        since = now()
        if (!ready || !seen) return
        loaded = true; started = false
        tell("load") { put("id", v).put("at", at / 1000.0).put("paused", !wanted).put("rate", speed.toDouble()).put("volume", volume) }
    }
    private fun refused(why: Int) {
        if (why != 0) code = why
        set(positionMs(), false); loaded = false; started = false
        next()
    }
    private fun fail() {
        val base = tr("O servidor de áudio está recusando esta internet", "The audio server is refusing this connection")
        on.gaveUp(problem ?: (base + if (code == 101 || code == 150) tr(", e o dono do vídeo não deixa tocar no player oficial", ", and the owner of the video doesn't allow the official player")
            else tr(", e o player oficial também não abriu a música", ", and the official player couldn't open the song either")))
    }
    private fun reset() {
        wanted = false; started = false; ended = false; durationMs = 0; ids.clear(); tried.clear(); round = 0; id = null; loaded = false; code = 0; problem = null
        sought = Long.MIN_VALUE / 2; set(0, false)
    }
    private fun set(ms: Long, go: Boolean) { at = ms; clock = now(); moving = go }
    private inline fun tell(what: String, more: JSONObject.() -> Unit = {}) { screen?.send(JSONObject().put("do", what).apply(more)) }

    companion object { const val START_MS = 45_000L; const val REFUSED_MS = 4_000L }
}
