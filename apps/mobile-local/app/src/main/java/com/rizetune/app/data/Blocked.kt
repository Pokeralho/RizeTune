package com.rizetune.app.data

import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException
import java.io.IOException

/*
 * What to do while YouTube refuses this internet connection ("confirm you're not a bot"): stop asking for a while
 * instead of asking for every song, and keep the downloads for later. Nothing here tries to get past the check.
 * Pure logic (no Android types), tested on the JVM.
 */

/** Not asked: the audio server refused this connection a moment ago. */
class RestingException : IOException("resting")

/** The audio server refused the connection itself, not this song. */
fun refusedByCheck(e: Throwable?): Boolean = generateSequence(e) { it.cause?.takeIf { c -> c !== it } }.take(12)
    .any { it is ReCaptchaException || it is SignInConfirmNotBotException || it is RestingException }

/** The internet failed, which says nothing about the song: a waiting download stays in the queue. */
fun droppedConnection(e: Throwable): Boolean = generateSequence(e) { it.cause?.takeIf { c -> c !== it } }.take(12).let { c -> c.any { it is IOException } && c.none { it is NoMatchException || it is NoAudioException } }

/** How long to leave the audio server alone after a refusal: 15 minutes, then twice as much each time, up to 2 hours.
 *  Another network starts from zero. [saved] is what [keep] was last given: closing the app does not shorten the rest. */
class Rest(saved: String?, private val keep: (String) -> Unit) {
    private var until = 0L
    private var times = 0
    private var net = 0L
    init { saved?.split('|')?.mapNotNull { it.toLongOrNull() }?.takeIf { it.size == 3 }?.let { (u, t, n) -> until = u; times = t.toInt().coerceIn(0, 10); net = n } }

    /** Milliseconds still to wait on this network; 0 = it can be asked. */
    @Synchronized fun left(on: Long, now: Long): Long = if (on != net) 0 else (until - now).takeIf { it in 1..MAX } ?: 0   // longer than that: the clock was set back

    /** [on]: the network that was asked. Several songs refused at once count as one refusal. */
    @Synchronized fun refused(on: Long, now: Long) {
        if (left(on, now) > 0) return
        times = if (on == net) times + 1 else 1
        net = on; until = now + (MIN shl (times - 1).coerceAtMost(3)).coerceAtMost(MAX)
        save()
    }
    @Synchronized fun allowed() { if (times == 0) return; times = 0; until = 0; save() }
    private fun save() = keep("$until|$times|$net")

    companion object { const val MIN = 15 * 60_000L; const val MAX = 2 * 3_600_000L }
}

/** The downloads that wait, as kept in the file; an entry that can't be read is left out. */
fun waitingJson(l: Collection<Want>): String = JSONArray().apply { l.forEach { put(Online.wantJson(it)) } }.toString()
fun waitingOf(text: String): Map<String, Want> = runCatching { JSONArray(text) }.getOrNull()?.let { a ->
    (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { runCatching { Online.wantOf(it) }.getOrNull() } }.associateBy { it.key }
}.orEmpty()
