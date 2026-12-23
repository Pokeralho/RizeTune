package com.rizetune.app.playback

import com.rizetune.app.tr
import org.json.JSONArray
import kotlin.math.roundToLong

/** A-B loop math (the web's play-math.js A-B part): times, validation, the jump point and the remembered loops.
 *  Pure, so the JVM tests cover it; PlayerHub does the playing. All times are in ms. */
object AbLoop {
    /** B must come more than this after A. */
    const val MIN_MS = 1000L
    /** The jump starts this early, so the short fade-out ends on B. */
    const val LEAD_MS = 30L
    /** Remembered loops: the most recently used songs are kept. */
    const val CAP = 200

    data class Range(val a: Long, val b: Long)

    /** "1:20", "01:20.5", "1:02:03", "80" or "80,5" → ms; null when it isn't a time. */
    fun parseClock(s: String?): Long? {
        val v = s.orEmpty().trim().replace(',', '.')
        if (v.isEmpty()) return null
        if (Regex("""\d+(\.\d+)?""").matches(v)) return (v.toDouble() * 1000).roundToLong()
        val m = Regex("""(?:(\d+):)?(\d{1,3}):(\d{1,2}(?:\.\d+)?)""").matchEntire(v) ?: return null
        val h = m.groupValues[1].takeIf { it.isNotEmpty() }?.toLong()
        val min = m.groupValues[2].toLong(); val sec = m.groupValues[3].toDouble()
        if (sec >= 60 || (h != null && min >= 60)) return null
        return ((h ?: 0) * 3_600_000 + min * 60_000 + sec * 1000).roundToLong()
    }

    /** ms → "1:20" (or "1:20.5" with [tenths] when there is a fraction; "1:02:03" past an hour). */
    fun clock(ms: Long, tenths: Boolean = false): String {
        val x = if (ms <= 0) 0L else if (tenths) (ms + 50) / 100 else ms / 1000 * 10   // in tenths of a second
        val whole = x / 10; val frac = x % 10
        val h = whole / 3600; val m = whole / 60 % 60; val s = whole % 60
        val ss = s.toString().padStart(2, '0') + if (tenths && frac != 0L) ".$frac" else ""
        return if (h > 0) "$h:${m.toString().padStart(2, '0')}:$ss" else "${whole / 60}:$ss"
    }

    /** What the typed times (or a new mark) make: a loop, or why not (with the field to fix: 'a' or 'b'). */
    sealed interface Check {
        data class Ok(val range: Range) : Check
        data class Bad(val field: Char, val message: String) : Check
    }

    /** [durMs] ≤ 0 = length unknown (no upper bound). B past the end by up to half a second is taken as the end. */
    fun check(a: Long?, b: Long?, durMs: Long): Check {
        if (a == null || a < 0) return Check.Bad('a', tr("Escreva o início em minutos e segundos, por exemplo 1:20", "Enter the start in minutes and seconds, for example 1:20"))
        if (b == null || b < 0) return Check.Bad('b', tr("Escreva o fim em minutos e segundos, por exemplo 1:40", "Enter the end in minutes and seconds, for example 1:40"))
        if (durMs > 0 && a >= durMs) return Check.Bad('a', tr("A música tem ${clock(durMs)}: o início precisa vir antes disso", "The song is ${clock(durMs)} long: the start must come before that"))
        if (durMs > 0 && b > durMs + 500) return Check.Bad('b', tr("A música tem ${clock(durMs)}: o fim precisa vir antes disso", "The song is ${clock(durMs)} long: the end must come before that"))
        val end = if (durMs > 0) minOf(b, durMs) else b
        if (end <= a) return Check.Bad('b', tr("O fim (B) precisa vir depois do início (A)", "The end (B) must come after the start (A)"))
        if (end <= a + MIN_MS) return Check.Bad('b', tr("O trecho precisa ter mais de 1 segundo", "The section has to be longer than 1 second"))
        return Check.Ok(Range(a, end))
    }

    /** Where playback must jump now (A), or -1 to keep going. Past B (a seek beyond it) also goes back to A. */
    fun jump(posMs: Long, loop: Range?, lead: Long = LEAD_MS): Long =
        if (loop != null && posMs >= loop.b - lead) loop.a else -1

    /** The player position at which the jump is armed. */
    fun armAt(loop: Range, lead: Long = LEAD_MS): Long = (loop.b - lead).coerceAtLeast(loop.a)

    /** Fraction (0..1) of the song where a time sits, for the markers on the seek bar. */
    fun frac(ms: Long, durMs: Long): Float = if (durMs > 0) (ms.toFloat() / durMs).coerceIn(0f, 1f) else 0f

    // ---------------------------------------------------------------- remembered loops: [[songKey, a, b], …], least recently used first
    data class Saved(val key: String, val a: Long, val b: Long)

    /** The stored JSON; anything broken reads as empty. */
    fun read(raw: String?): List<Saved> = runCatching {
        val arr = JSONArray(raw?.takeIf { it.isNotBlank() } ?: "[]")
        (0 until arr.length()).mapNotNull { i ->
            val e = arr.optJSONArray(i) ?: return@mapNotNull null
            if (e.length() != 3) return@mapNotNull null
            val k = e.optString(0, "").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val a = e.optLong(1, -1); val b = e.optLong(2, -1)
            if (a < 0 || b <= a) null else Saved(k, a, b)
        }.distinctBy { it.key }
    }.getOrDefault(emptyList())

    fun write(list: List<Saved>): String = JSONArray().apply { list.forEach { put(JSONArray().put(it.key).put(it.a).put(it.b)) } }.toString()

    fun find(list: List<Saved>, key: String): Range? = list.lastOrNull { it.key == key }?.let { Range(it.a, it.b) }

    /** A new list with [key]'s loop set (moved to the most recent end) or removed when [loop] is null; capped at [cap]. */
    fun with(list: List<Saved>, key: String, loop: Range?, cap: Int = CAP): List<Saved> {
        val out = list.filter { it.key != key }.toMutableList()
        if (loop != null) out += Saved(key, loop.a, loop.b)
        return out.takeLast(cap)
    }

    /** Playing a song with a remembered loop counts as a use: it moves to the most recent end. */
    fun touch(list: List<Saved>, key: String): List<Saved> {
        val e = list.lastOrNull { it.key == key } ?: return list
        return list.filter { it.key != key } + e
    }
}
