package com.rizetune.app.data

import com.rizetune.app.Phrase
import com.rizetune.app.both
import java.time.Instant
import java.time.ZoneId
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.ln1p
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.tanh

/*
 * Início: personal shelves from real listening signals — a port of the web's recs.js (and the Smart Shuffle order of
 * smartshuffle.js that the mixes use). Pure: no Android types, runs in JVM unit tests.
 * Inputs: the library (/api/tracks), the history (/api/me/history, with done / skip), likes and grades (id → 1..6).
 * A shelf without enough real data is left out, never padded. Same day + same library size = same mixes (seeded like
 * the web). Same code as the Local edition; only the history comes from the server.
 */

/** One play of the history: [done] = heard to the end, [skip] = skipped. */
data class Play(val trackId: Int, val at: Long, val playedMs: Long, val done: Boolean, val skip: Boolean)

/** GET /api/me/history → `{ events: [[trackId, startedAtMs, playedMs, completed 0/1, skipped 0/1], …] }`, oldest first. */
fun parseHistory(body: String): List<Play> {
    val a = org.json.JSONObject(body).getJSONArray("events")
    return (0 until a.length()).map { i ->
        val e = a.getJSONArray(i)
        Play(e.getInt(0), e.getLong(1), e.optLong(2), flag(e.opt(3)), flag(e.opt(4)))
    }
}
private fun flag(v: Any?) = v == true || (v is Number && v.toInt() != 0)

private const val DAY = 86_400_000L
private const val SESSION_GAP = 45 * 60_000L

class Daypart(val key: String, val from: Int, val to: Int, val name: Phrase, val usual: Phrase)
val DAYPARTS = listOf(
    Daypart("madrugada", 0, 6, both("Sua madrugada", "Your late nights"), both("O que você costuma ouvir de madrugada", "What you usually play late at night")),
    Daypart("manha", 6, 12, both("Sua manhã", "Your mornings"), both("O que você costuma ouvir de manhã", "What you usually play in the morning")),
    Daypart("tarde", 12, 18, both("Sua tarde", "Your afternoons"), both("O que você costuma ouvir à tarde", "What you usually play in the afternoon")),
    Daypart("noite", 18, 24, both("Sua noite", "Your evenings"), both("O que você costuma ouvir à noite", "What you usually play in the evening")),
)
fun daypartOf(hour: Int) = DAYPARTS.indexOfFirst { hour >= it.from && hour < it.to }

// ---------------------------------------------------------------- seeded random (the web's mulberry32 + FNV-1a)
class Mulberry32(seed: Int) : () -> Double {
    private var a = seed
    override fun invoke(): Double {
        a += 0x6d2b79f5
        var t = a
        t = (t xor (t ushr 15)) * (t or 1)
        t = t xor (t + (t xor (t ushr 7)) * (t or 61))
        return ((t xor (t ushr 14)).toLong() and 0xffffffffL) / 4294967296.0
    }
}
fun seedOf(s: String): Int { var h = 0x811c9dc5.toInt(); for (c in s) h = (h xor c.code) * 0x01000193; return h }

// ---------------------------------------------------------------- Smart Shuffle order (smartshuffle.js)
private const val LOOKAHEAD = 40

/**
 * A permutation of [items] (artist key, taste weight > 0, 1 = neutral): each artist spread evenly, heavier songs pulled
 * forward by up to [pull] of the list, never the same artist twice in a row when the list allows it.
 */
fun <K : Any> tasteOrder(items: List<Pair<K, Double>>, rng: () -> Double, first: Int = -1, pull: Double = 0.35): List<Int> {
    val n = items.size
    if (n == 0) return emptyList()
    val f = if (first in 0 until n) first else -1
    val w = items.map { (_, x) -> if (x > 0 && x.isFinite()) x else 1.0 }
    val groups = LinkedHashMap<K, MutableList<Int>>()
    items.forEachIndexed { i, (a, _) -> if (i != f) groups.getOrPut(a) { mutableListOf() } += i }
    val key = DoubleArray(n)
    for (idx in groups.values) {
        val ord = idx.map { it to ln(max(rng(), 1e-12)) / w[it] }.sortedByDescending { it.second }.map { it.first }
        val gap = 1.0 / ord.size; val off = rng() * gap
        ord.forEachIndexed { j, i -> key[i] = off + j * gap + (rng() - 0.5) * gap * 0.2 }
    }
    val log4 = ln(4.0)
    for (i in 0 until n) key[i] -= pull * (ln(w[i]) / log4).coerceIn(-1.0, 1.0)
    return arrange(groups.values.flatten().sortedBy { key[it] }, items.map { it.first }, f)
}

/** Greedy arrangement of a priority list: keeps the ranking, but never puts an artist next to itself when avoidable. */
fun <K : Any> arrange(prio: List<Int>, artistOf: List<K>, first: Int = -1): List<Int> {
    val counts = LinkedHashMap<K, Int>()
    for (i in prio) counts[artistOf[i]] = (counts[artistOf[i]] ?: 0) + 1
    val distinct = counts.size + if (first >= 0 && artistOf[first] !in counts) 1 else 0
    val window = (distinct - 1).coerceIn(0, 3) // also avoid the last few artists, not just the last one
    val out = ArrayList<Int>(prio.size + 1)
    val recent = ArrayDeque<K>()
    var prev: K? = null
    var run = 0
    if (first >= 0) { out += first; recent += artistOf[first]; prev = artistOf[first]; run = 1 }
    val rem = prio.toMutableList()
    while (rem.isNotEmpty()) {
        // the two biggest artists left decide what is still possible
        var top1: K? = null; var c1 = 0; var c2 = 0
        for ((a, c) in counts) if (c > c1) { c2 = c1; c1 = c; top1 = a } else if (c > c2) c2 = c
        val r = rem.size; val left = r - 1
        fun fits(a: K) = counts.getValue(a) - 1 <= left / 2 && (if (a == top1) c2 else c1) <= (left + 1) / 2
        val cPrev = prev?.let { counts[it] } ?: 0
        val dom = if (cPrev > r / 2) prev else if (c1 > (r + 1) / 2) top1 else null
        var pick = -1
        if (dom != null) {
            // no way around repeats any more: the dominant artist goes in even runs between the others
            val cd = counts.getValue(dom); val cur = if (prev == dom) run else 0
            val wantDom = cur < ceil((cd + cur).toDouble() / (r - cd + 1))
            pick = rem.indexOfFirst { (artistOf[it] == dom) == wantDom }.coerceAtLeast(0)
        } else {
            var fallback = -1
            for (k in rem.indices) {
                val a = artistOf[rem[k]]
                if (a == prev || !fits(a)) continue
                if (fallback < 0) fallback = k
                if (a !in recent) { pick = k; break }
                if (k >= LOOKAHEAD) break
            }
            if (pick < 0) pick = if (fallback >= 0) fallback else rem.indexOfFirst { artistOf[it] != prev }.coerceAtLeast(0)
        }
        val i = rem.removeAt(pick); val a = artistOf[i]
        out += i
        val c = counts.getValue(a) - 1
        if (c == 0) counts.remove(a) else counts[a] = c
        run = if (a == prev) run + 1 else 1; prev = a
        recent += a; if (recent.size > window) recent.removeFirst()
    }
    return out
}

// ---------------------------------------------------------------- taste
class TrackStats(var first: Long, var last: Long) {
    var n = 0; var comp = 0.0; var skip = 0; var ms = 0L; var n7 = 0; var n30 = 0
    /** decayed "really listened" score (90 days, half-life 30) */
    var hot = 0.0
    val parts = IntArray(4)
}

/** How much of a play counted: finished = 1, otherwise the share of the song that was heard. */
private fun heard(ms: Long, done: Boolean, durMs: Long): Double = when {
    done -> 1.0
    durMs > 0 -> (ms.toDouble() / durMs).coerceIn(0.0, 1.0)
    else -> if (ms >= 120_000) 0.8 else ms / 150_000.0
}

/** Per-track listening stats from the history (oldest first). */
fun trackStats(plays: List<Play>, durOf: (Int) -> Long, now: Long, hourOf: (Long) -> Int): LinkedHashMap<Int, TrackStats> {
    val m = LinkedHashMap<Int, TrackStats>()
    for (p in plays) {
        val s = m.getOrPut(p.trackId) { TrackStats(p.at, p.at) }
        val c = heard(p.playedMs, p.done, durOf(p.trackId))
        s.n++; s.comp += c; s.ms += p.playedMs
        if (p.skip) s.skip++
        if (p.at < s.first) s.first = p.at
        if (p.at > s.last) s.last = p.at
        val age = now - p.at
        if (age < 7 * DAY) s.n7++
        if (age < 30 * DAY) s.n30++
        if (age < 90 * DAY && !p.skip) s.hot += c * 0.5.pow(age.toDouble() / (30 * DAY))
        s.parts[daypartOf(hourOf(p.at))]++
    }
    return m
}

/** Long-term taste for one song (roughly -2..6): plays heard through, likes and grades; skips count against. */
fun affinity(s: TrackStats?, liked: Boolean = false, grade: Int = 0): Double {
    var a = 0.0
    if (s != null && s.n > 0) {
        val compl = (s.comp + 1) / (s.n + 2); val skipR = s.skip.toDouble() / s.n
        a += ln1p(s.n.toDouble()) * (0.4 + compl) - 1.2 * skipR * min(1.0, s.n / 3.0)
    }
    if (liked) a += 1.5
    if (grade != 0) a += (grade - 2.5) * 0.6
    return a
}

/** Smart Shuffle weight (1 = neutral): grades, likes and completion pull forward; skips and "just heard" push back. */
fun shuffleWeight(s: TrackStats?, liked: Boolean = false, grade: Int = 0, now: Long): Double {
    var w = 1.0
    if (grade != 0) w *= 0.55 + 0.25 * grade // 1 → 0.8 … 6 → 2.05
    if (liked) w *= 1.4
    if (s != null && s.n > 0) {
        val compl = (s.comp + 1) / (s.n + 2); val skipR = s.skip.toDouble() / s.n
        w *= 0.7 + 0.6 * compl
        w *= 1 - 0.65 * skipR * min(1.0, s.n / 2.0)
        w *= 1 - 0.7 * exp(-max(0L, now - s.last).toDouble() / (0.75 * DAY)) // heard an hour ago → about a third
        if (s.n7 >= 6) w *= 0.75 // on heavy rotation this week
    }
    return max(0.05, w)
}

private val GENRE_SPLIT = Regex("\\s*[/;,|]\\s*")
private fun genresOf(g: String?) = g.orEmpty().lowercase().split(GENRE_SPLIT).map { it.trim() }.filter { it.isNotEmpty() }

class ArtistTaste(val id: Int, val name: String) {
    val tracks = mutableListOf<Track>(); val genres = HashSet<String>()
    var aff = 0.0; var n14 = 0; var plays = 0; var skips = 0
}

/** Everything the shelves need, computed once. */
class Taste(
    val tracks: List<Track>, val byId: Map<Int, Track>, val events: List<Play>, val stats: Map<Int, TrackStats>,
    val aff: Map<Int, Double>, val artists: Map<Int, ArtistTaste>, private val co: Map<Long, Int>,
    val likes: Set<Int>, val grades: Map<Int, Int>, val now: Long,
) {
    /** How alike two artists are: shared genre tags + heard one after the other in the same session. */
    fun sim(a: Int, b: Int): Double {
        if (a == b) return 1.0
        val x = artists[a] ?: return 0.0; val y = artists[b] ?: return 0.0
        val inter = x.genres.count { it in y.genres }
        val uni = x.genres.size + y.genres.size - inter
        val c = co[pairKey(a, b)] ?: 0
        return 0.55 * (if (uni > 0) inter.toDouble() / uni else 0.0) + 0.45 * min(1.0, c / 3.0)
    }
    fun grade(id: Int) = grades[id] ?: 0
    fun affOf(id: Int) = aff[id] ?: 0.0
}

private fun pairKey(a: Int, b: Int): Long = if (a < b) (a.toLong() shl 32) or (b.toLong() and 0xffffffffL) else (b.toLong() shl 32) or (a.toLong() and 0xffffffffL)

fun buildTaste(tracks: List<Track>, plays: List<Play>, likes: Set<Int>, grades: Map<Int, Int>, now: Long, hourOf: (Long) -> Int): Taste {
    val byId = tracks.associateBy { it.id }
    val ev = plays.filter { it.trackId in byId }.sortedBy { it.at }
    val stats = trackStats(ev, { byId[it]?.durationMs ?: 0 }, now, hourOf)
    val aff = tracks.associate { it.id to affinity(stats[it.id], it.id in likes, grades[it.id] ?: 0) }
    val artists = LinkedHashMap<Int, ArtistTaste>()
    for (t in tracks) {
        val a = artists.getOrPut(t.artist.id) { ArtistTaste(t.artist.id, t.artist.name) }
        a.tracks += t
        a.genres += genresOf(t.genre)
        val x = aff.getValue(t.id)
        if (x > 0) a.aff += x
        stats[t.id]?.let { a.plays += it.n; a.skips += it.skip }
    }
    for (p in ev) if (now - p.at < 14 * DAY) artists.getValue(byId.getValue(p.trackId).artist.id).n14++
    // co-listening: two artists heard one after the other in the same session
    val co = HashMap<Long, Int>()
    for (i in 1 until ev.size) {
        if (ev[i].at - ev[i - 1].at > SESSION_GAP) continue
        val a = byId.getValue(ev[i - 1].trackId).artist.id; val b = byId.getValue(ev[i].trackId).artist.id
        if (a == b) continue
        co[pairKey(a, b)] = (co[pairKey(a, b)] ?: 0) + 1
    }
    return Taste(tracks, byId, ev, stats, aff, artists, co, likes, grades, now)
}

// ---------------------------------------------------------------- shelves
/** A mix to play as a context. [daypart]: the time-of-day mix ("Agora"). [short]: its name on the dial. */
data class Mix(val key: String, val name: Phrase, val about: Phrase, val tracks: List<Track>, val daypart: String? = null, val short: Phrase = name) {
    val title get() = name.text
    val sub get() = about.text
    /** What the player shows as "Tocando de". */
    val source get() = both("Mix • ${short.pt}", "Mix • ${short.en}")
}
/** A shelf of Início: songs or mixes. */
data class Shelf(val key: String, val name: Phrase, val about: Phrase? = null, val tracks: List<Track> = emptyList(), val mixes: List<Mix> = emptyList()) {
    val title get() = name.text
    val sub get() = about?.text
}
/** [similarSeed] / [favourites]: what the online shelves would ask the internet about. */
data class HomeFeed(val firstRun: Boolean, val shelves: List<Shelf>, val similarSeed: ArtistRef?, val favourites: List<String>)

private fun skipsALot(s: TrackStats?) = s != null && s.n >= 3 && s.skip.toDouble() / s.n > 0.6
private fun skippedArtist(a: ArtistTaste) = a.plays >= 3 && a.skips.toDouble() / a.plays > 0.6
/** At most [per] songs per artist, in order. */
private fun capPerArtist(list: List<Track>, per: Int): List<Track> {
    val c = HashMap<Int, Int>()
    return list.filter { val n = c[it.artist.id] ?: 0; c[it.artist.id] = n + 1; n < per }
}
private fun names(l: List<String>, and: String) = if (l.size <= 1) l.joinToString("") else l.dropLast(1).joinToString(", ") + " $and " + l.last()
private fun List<Pair<Track, Double>>.ranked() = sortedByDescending { it.second }.map { it.first }

/** "Continue de onde parou": songs played in the last two weeks, newest first (one just skipped is left out). */
fun continueListening(T: Taste, n: Int = 12): List<Track> {
    val seen = HashSet<Int>(); val out = mutableListOf<Track>()
    for (i in T.events.indices.reversed()) {
        if (out.size >= n) break
        val p = T.events[i]
        if (T.now - p.at > 14 * DAY) break
        if (seen.add(p.trackId) && !p.skip) out += T.byId.getValue(p.trackId)
    }
    return out
}

/** "Suas mais tocadas": the last 90 days, weighted by how much was really heard and how recently. */
fun mostPlayed(T: Taste, n: Int = 20): List<Track> = T.stats.entries.filter { (_, s) -> s.n >= 2 && s.hot > 0 && !skipsALot(s) }
    .sortedByDescending { it.value.hot }.take(n).map { T.byId.getValue(it.key) }

/** "Redescubra": songs you loved (liked, graded high, played through many times) not heard in a month. */
fun rediscover(T: Taste, rng: () -> Double, n: Int = 16, exclude: Set<Int> = emptySet()): List<Track> {
    val out = mutableListOf<Pair<Track, Double>>()
    for (t in T.tracks) {
        if (t.id in exclude) continue
        val s = T.stats[t.id]; val g = T.grade(t.id)
        val loved = t.id in T.likes || g >= 4 || (s != null && s.n >= 3 && s.comp / s.n >= 0.6 && s.skip.toDouble() / s.n < 0.3)
        if (!loved || (s != null && T.now - s.last < 30 * DAY) || g == 1 || g == 2) continue
        out += t to T.affOf(t.id) + rng() * 0.6
    }
    return capPerArtist(out.ranked(), 3).take(n)
}

/** "Notas altas": the best-graded songs, the ones heard least recently first. */
fun highGrades(T: Taste, n: Int = 20): List<Track> = T.tracks.filter { T.grade(it.id) >= 4 }
    .sortedWith(compareByDescending<Track> { T.grade(it.id) }.thenBy { T.stats[it.id]?.last ?: 0L }).take(n)

/** Artists by taste (affinity of their songs). */
fun topArtists(T: Taste, n: Int = 8): List<ArtistTaste> = T.artists.values.filter { it.aff > 0 }.sortedByDescending { it.aff }.take(n)

/** Artists most like [id] in the library (genre tags + heard in the same sessions). */
fun similarArtists(T: Taste, id: Int, atLeast: Double = 0.12): List<Pair<ArtistTaste, Double>> =
    T.artists.values.filter { it.id != id }.map { it to T.sim(id, it.id) }.filter { it.second >= atLeast }.sortedByDescending { it.second }

/** A list in Smart Shuffle order (taste weights, artists spread out). */
private fun shuffled(T: Taste, list: List<Track>, rng: () -> Double): List<Track> =
    tasteOrder(list.map { it.artist.id to shuffleWeight(T.stats[it.id], it.id in T.likes, T.grade(it.id), T.now) }, rng).map { list[it] }

/** "Feito para você": daily mixes, each around a favourite artist and the ones that sound like them. */
fun dailyMixes(T: Taste, rng: () -> Double, count: Int = 4, size: Int = 30): List<Mix> {
    val mixes = mutableListOf<Mix>(); val used = HashSet<Int>()
    for (seed in topArtists(T, 12)) {
        if (mixes.size >= count) break
        if (seed.id in used || skippedArtist(seed)) continue
        val near = similarArtists(T, seed.id, 0.15).filter { !skippedArtist(it.first) }.take(5)
        val members = listOf(seed) + near.map { it.first }
        val simOf = mapOf(seed.id to 1.0) + near.associate { it.first.id to it.second }
        val pool = members.flatMap { it.tracks }.filter { !skipsALot(T.stats[it.id]) && T.grade(it.id) != 1 }
            .map { it to simOf.getValue(it.artist.id) + 0.35 * tanh(T.affOf(it.id) / 3) + (if (it.id in T.stats) 0.0 else 0.2) + rng() * 0.4 }.ranked()
        val list = capPerArtist(pool, max(4, ceil(size * 0.4).toInt())).take(size)
        if (list.size < 6) continue
        members.take(3).forEach { used += it.id }
        val shown = members.filter { a -> list.any { it.artist.id == a.id } }.take(3).map { it.name }
        mixes += Mix("mix-${seed.id}", both("Mix de ${seed.name}", "${artistEn(seed.name)} mix"), both(names(shown, "e"), names(shown.map(::artistEn), "and")), shuffled(T, list, rng),
            short = both(seed.name, artistEn(seed.name)))
    }
    return mixes
}

/** Time-of-day mix: what you usually play at this hour. */
fun daypartMix(T: Taste, hour: Int, rng: () -> Double, size: Int = 25): Mix? {
    val p = daypartOf(hour); val part = DAYPARTS[p]
    val list = T.stats.entries.filter { (_, s) -> !skipsALot(s) && (s.parts[p] >= 2 || (s.parts[p] >= 1 && s.parts[p].toDouble() / s.n >= 0.5)) }
        .map { (id, s) -> T.byId.getValue(id) to s.parts[p] + 0.5 * T.affOf(id) + rng() * 0.5 }.ranked().take(size)
    if (list.size < 5) return null
    return Mix("part-${part.key}", part.name, part.usual, shuffled(T, list, rng), part.key)
}

/** "Parecido com <artista>": a recent favourite (rotates daily) and songs of the artists closest to it. */
fun similarTo(T: Taste, rng: () -> Double, n: Int = 16): Pair<ArtistRef, List<Track>>? {
    val recent = T.artists.values.filter { it.n14 > 0 && it.aff > 0 && !skippedArtist(it) }.sortedByDescending { it.n14 }.take(3)
    if (recent.isEmpty()) return null
    val seed = recent[(rng() * recent.size).toInt()]
    val items = similarArtists(T, seed.id, 0.1)
        .flatMap { (a, s) -> a.tracks.map { t -> t to s + 0.3 * tanh(T.affOf(t.id) / 3) + (if (t.id in T.stats) 0.0 else 0.25) + rng() * 0.2 } }
        .filter { !skipsALot(T.stats[it.first.id]) }.ranked()
    return ArtistRef(seed.id, seed.name) to capPerArtist(items, 4).take(n)
}

/** "Ainda sem play": library songs never played, from artists you like or that sound like them. */
fun unheard(T: Taste, rng: () -> Double, n: Int = 16): List<Track> {
    if (T.events.size < 10) return emptyList()
    val fav = topArtists(T, 5)
    if (fav.isEmpty()) return emptyList()
    fun score(t: Track) = tanh(T.artists.getValue(t.artist.id).aff / 4) + fav.maxOf { T.sim(it.id, t.artist.id) } * 0.8 + rng() * 0.3
    val list = T.tracks.filter { it.id !in T.stats && it.id !in T.likes && it.id !in T.grades && !skippedArtist(T.artists.getValue(it.artist.id)) }
        .map { it to score(it) }.filter { it.second > 0.35 }.ranked()
    return capPerArtist(list, 2).take(n)
}

/**
 * The whole Início: the shelves with enough real data, in order. [hour] picks the time-of-day mix; [day] seeds the
 * randomness (stable for the day, new mixes tomorrow).
 */
fun buildHome(
    tracks: List<Track>, plays: List<Play>, likes: Set<Int>, grades: Map<Int, Int>, now: Long,
    zone: ZoneId = ZoneId.systemDefault(),
    hour: Int = Instant.ofEpochMilli(now).atZone(zone).hour,
    day: String = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toString(),
): HomeFeed {
    val T = buildTaste(tracks, plays, likes, grades, now) { Instant.ofEpochMilli(it).atZone(zone).hour }
    val rng = Mulberry32(seedOf("$day|${tracks.size}"))
    val shelves = mutableListOf<Shelf>()
    val firstRun = T.events.size < 3 && likes.isEmpty() && grades.isEmpty()
    val cont = continueListening(T)
    if (cont.isNotEmpty()) shelves += Shelf("continue", both("Continue de onde parou", "Pick up where you left off"), tracks = cont)
    val mixes = listOfNotNull(daypartMix(T, hour, rng)) + dailyMixes(T, rng)
    if (mixes.isNotEmpty()) shelves += Shelf("mixes", both("Feito para você", "Made for you"), both("Mixes do seu gosto, renovados todo dia", "Mixes of your taste, refreshed every day"), mixes = mixes)
    val top = mostPlayed(T)
    if (top.size >= 3) shelves += Shelf("top", both("Suas mais tocadas", "Your most played"), both("Últimos 90 dias", "Last 90 days"), top)
    val sim = similarTo(T, rng)
    if (sim != null && sim.second.size >= 4) shelves += Shelf("similar", both("Parecido com ${sim.first.name}", "Similar to ${artistEn(sim.first.name)}"),
        both("Do seu acervo, perto do que você tem ouvido", "From your library, close to what you've been playing"), sim.second)
    val redis = rediscover(T, rng, 16, cont.mapTo(HashSet()) { it.id })
    if (redis.size >= 3) shelves += Shelf("rediscover", both("Redescubra", "Rediscover"), both("Você amava, faz um mês que não toca", "You loved these, not played in a month"), redis)
    val high = highGrades(T)
    if (high.size >= 3) shelves += Shelf("grades", both("Notas altas", "Highly rated"), tracks = high)
    val fresh = unheard(T, rng)
    if (fresh.size >= 4) shelves += Shelf("unheard", both("Ainda sem play", "Not played yet"), both("Do seu acervo, com a sua cara", "From your library, right up your alley"), fresh)
    return HomeFeed(firstRun, shelves, sim?.first, topArtists(T, 6).map { it.name })
}

/**
 * Início from what the server gave: [plays] = null when it has no history (an older server); then, like the web, the
 * shelves are built without it and its "recent" list ([recent]) stands in for "Continue de onde parou".
 */
fun homeFeed(tracks: List<Track>, plays: List<Play>?, recent: List<Track>, likes: Set<Int>, grades: Map<Int, Int>, now: Long, zone: ZoneId = ZoneId.systemDefault()): HomeFeed {
    val h = buildHome(tracks, plays.orEmpty(), likes, grades, now, zone)
    if (plays != null || recent.isEmpty()) return h
    return h.copy(shelves = listOf(Shelf("continue", both("Continue de onde parou", "Pick up where you left off"), tracks = recent)) + h.shelves)
}
