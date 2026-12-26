package com.rizetune.app.data

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToLong

/*
 * Which lyrics belong to a song. Titles come from uploads as often as from catalogues: "VMZ - Redento (Ichigo) [Prod. X] |
 * Clipe Oficial". The web / PC app has the same rules in apps/web/local/lrc.js; change both. No Android types here.
 */

/** One answer of LRCLIB. */
data class LyricHit(val title: String, val artist: String, val secs: Double, val synced: String?, val plain: String?, val album: String = "", val instrumental: Boolean = false)
data class LyricName(val title: String, val artist: String?)
data class LyricFound(val text: String, val synced: Boolean, val cost: Double, val secs: Double = 0.0)
/** One line of the list to pick from by hand. */
data class LyricChoice(val title: String, val artist: String, val secs: Double, val synced: Boolean, val text: String)

/** Seconds: up to here the times of another cut still fit. */
const val SAME_CUT = 8.0

private val JUNK = Regex("""\b(official|oficial|clipe|video ?clipe|video|audio|lyrics?|letra|legendado|traducao|visuali[sz]er|hd|hq|4k|mv|m/v|amv|remaster(ed|izado)?|ao vivo|live|explicit|prod|beat|feat|ft|com|with|participacao)\b|\bpart\.(?!\s*\d)""")
private val TAIL = Regex("""\s*(?:[(\[]\s*)?(?:\b(?:feat|ft|part|prod|c/)\.(?!\s*\d)|\b(?:feat|ft|featuring|participação|prod by|produced by)\s).*$""", RegexOption.IGNORE_CASE)
private val CHANNEL = Regex("""\s*(- topic|vevo|\b(oficial|official|channel|canal|music|tv)\b)\s*$""", RegexOption.IGNORE_CASE)
private val GROUP = Regex("""\s*[(\[][^()\[\]]*[)\]]""")
private val HASHTAG = Regex("""#[\p{L}\p{N}_]+""")
private val QUOTES = Regex("""["“”„«»]""")
private val EDGES = Regex("""^[\s\-–—|:•.,]+|[\s\-–—|:•,]+$""")
private val PARTS = Regex("""\s+[-–—|｜•]+\s+|\s*[|｜]\s*|\s*//\s*""")
private val OTHERS = Regex(""",|&|;|/| x | feat\.? | ft\.? | part\. | e (?=[A-ZÀ-Ú])""")
private val BLANKS = Regex("\\s+")
private val DIGITS = Regex("\\d+")

private fun tidy(s: String) = s.replace(HASHTAG, " ").replace(QUOTES, "").replace(BLANKS, " ").replace(EDGES, "").trim()
private fun junk(s: String) = JUNK.containsMatchIn(norm(s))
/** "Song (Official Video) [HD] feat. X" → "Song"; other brackets ("(Interlude)") stay. */
fun cleanTitle(s: String): String = tidy(s.replace(GROUP) { if (junk(it.value)) "" else it.value }.replace(TAIL, "")).ifEmpty { s.trim() }
private fun bare(s: String) = tidy(s.replace(GROUP, "")).ifEmpty { s }
private fun joined(s: String?) = words(s.orEmpty()).joinToString("")
private fun phrase(s: String) = " ${words(s).joinToString(" ")} "
private val APART = Regex("""(?<![\p{L}\p{N}])\p{L}(?: \p{L}){2,}(?![\p{L}\p{N}])""")
/** "k o d a" → "koda": names written with their letters apart. */
private fun close(s: String) = s.replace(APART) { it.value.replace(" ", "") }
private fun mainArtist(a: String) = close(tidy(a.split(OTHERS, 2).first().replace(CHANNEL, "")))

/** Whether two artist names share someone: the same main artist, or one named whole inside the other. */
private fun sameArtist(a: String, b: String): Boolean {
    val x = mainArtist(a); val y = mainArtist(b)
    if (joined(x).isEmpty() || joined(y).isEmpty()) return false
    return joined(x) == joined(y) || phrase(x) in phrase(b) || phrase(y) in phrase(a)
}

/** The same artist under a slightly longer name ("Fula", "FulaB"). Only worth something when the title and the length are the same too. */
private fun akin(a: String, b: String): Boolean {
    val x = words(mainArtist(a)); val y = words(mainArtist(b)); val n = min(x.size, y.size); val p = x.take(n).joinToString(""); val q = y.take(n).joinToString("")
    return min(p.length, q.length) >= 4 && abs(p.length - q.length) <= 2 && (p.startsWith(q) || q.startsWith(p))
}

/** What the song may be called, likeliest first. An upload's title often carries the artist, in either order. */
fun lyricNames(title: String, artist: String?): List<LyricName> {
    val out = mutableListOf<LyricName>()
    fun add(t: String, a: String?) {
        val n = LyricName(tidy(t), a?.let(::mainArtist)?.ifEmpty { null })
        if (n.title.isNotEmpty() && out.none { joined(it.title) == joined(n.title) && joined(it.artist) == joined(n.artist) }) out += n
    }
    val full = cleanTitle(title)
    // "a - b | c": the parts, without the ones that only say what kind of upload it is
    val parts = full.split(PARTS).map { tidy(it.replace(TAIL, "")) }.filter { p -> p.isNotEmpty() && !(junk(p) && words(p).all { DIGITS.matches(it) || junk(it) }) }
    val own = parts.filter { !(artist != null && sameArtist(it, artist)) }
    if (parts.size > 1 && own.isNotEmpty() && own.size < parts.size) own.take(2).forEach { add(it, artist); add(bare(it), artist) } // the artist was in the title
    else if (parts.size > 1) { // someone else's channel: "Artist - Song", then "Song - Artist"
        add(full, artist); add(bare(parts[1]), parts[0]); add(bare(parts[0]), parts[1]); add(bare(parts[0]), artist)
    } else { val t = parts.firstOrNull() ?: full; add(t, artist); add(bare(t), artist) }
    add(full, artist)
    return out
}

/** The words to look a song up with by hand: its shortest name, without what an upload adds. */
fun searchWords(title: String, artist: String?): String {
    val first = lyricNames(title, artist).firstOrNull() ?: return ""
    return listOfNotNull(first.artist, shortTitle(title, artist)).joinToString(" ")
}
private fun shortTitle(title: String, artist: String?): String = lyricNames(title, artist).let { l -> l.filter { it.artist == l[0].artist }.minByOrNull { it.title.length }?.title.orEmpty() }

/** Timed lyrics without their times: the words of another edit of the song, whose times would be wrong here. */
fun untimed(lrc: String): String = parseLrc(lrc).lines.joinToString("\n") { it.text }

/**
 * The best answer for a song, or null. The title and the artist must match. When the length doesn't (a video with an
 * intro, a sped-up edit) the words are still right, so they come without the times.
 */
fun pickLyrics(hits: List<LyricHit>, name: LyricName, secs: Double?): LyricFound? = hits.mapNotNull { h ->
    val any = h.synced ?: h.plain ?: (if (h.instrumental) "[00:00.00]♪ (instrumental)" else return@mapNotNull null)
    val want = words(name.title); val core = words(bare(name.title))
    val hit = cleanTitle(h.title); val hw = words(hit); val hc = words(bare(hit))
    val known = (want + words(name.artist.orEmpty()) + words(h.artist)).toSet()
    val same = joined(hit) == joined(name.title) || joined(bare(hit)) == joined(bare(name.title))
    val found = core.count { it in hw } / core.size.coerceAtLeast(1).toDouble()
    val extra = hc.count { it !in known } / hc.size.coerceAtLeast(1).toDouble()
    if (!same && (found < 0.75 || extra > 0.34)) return@mapNotNull null
    val off = if (secs != null && h.secs > 0) abs(h.secs - secs) else null
    if (if (name.artist != null) !(sameArtist(name.artist, h.artist) || phrase(name.artist) in phrase(h.title) || same && off != null && off <= 3 && akin(name.artist, h.artist)) else !same) return@mapNotNull null
    if (name.artist == null && (off == null || off > SAME_CUT)) return@mapNotNull null // a title alone says little: the length has to agree
    val fits = off == null || off <= SAME_CUT
    if (h.synced == null && h.plain == null && !fits) return@mapNotNull null
    val timed = fits && h.synced != null
    val text = if (timed) h.synced!! else h.plain ?: if (h.synced != null) untimed(h.synced) else any
    LyricFound(text, timed, (if (timed) 0.0 else 20.0) + (if (off == null) 4.0 else min(off, 60.0) / (if (fits) 1 else 6)) + (if (hw == want) 0 else if (same) 1 else 6), h.secs)
}.minByOrNull { it.cost }

/**
 * Looks a song up, one name after the other. [exact] (title, artist, with the album?) and [search] (query) ask LRCLIB.
 * Stops at timed lyrics; settles for plain ones.
 */
fun findLyrics(title: String, artist: String?, secs: Double?, exact: (LyricName) -> List<LyricHit>, search: (Map<String, String>) -> List<LyricHit>): LyricFound? {
    val names = lyricNames(title, artist).take(4)
    val first = names.firstOrNull() ?: return null
    var best = if (first.artist != null && secs != null) pickLyrics(exact(first), first, secs) else null
    if (best?.synced == true) return best
    for (n in names) {
        val hits = (n.artist?.let { search(mapOf("track_name" to n.title, "artist_name" to it)) } ?: emptyList()).let { a ->
            if (pickLyrics(a, n, secs)?.synced == true) a else a + search(mapOf("q" to listOfNotNull(n.artist, n.title).joinToString(" "))) }
        pickLyrics(hits, n, secs)?.let { if (best == null || it.cost < best!!.cost) best = it }
        if (best != null) return best
    }
    // the artist's name may carry more than the name ("Acústico Fulano"), which finds nothing: by the title alone, then the artist is compared
    if (best != null || first.artist == null) return best
    val hits = search(mapOf("track_name" to shortTitle(title, artist)))
    return names.filter { it.artist != null }.mapNotNull { pickLyrics(hits, it, secs) }.minByOrNull { it.cost }
}

/** The timed versions there are of a song: by artist and title, then by the title alone. */
fun findTimed(title: String, artist: String?, secs: Double?, search: (Map<String, String>) -> List<LyricHit>): List<LyricFound> =
    timedVersions(search(mapOf("q" to searchWords(title, artist))), title, artist, secs).ifEmpty {
        if (artist == null) emptyList() else timedVersions(search(mapOf("track_name" to shortTitle(title, artist))), title, artist, secs) }

/** The answers for words typed by hand. An artist written in another way hides the song: when nothing comes, the title of the song playing is asked alone. */
fun searchTyped(q: String, title: String, artist: String?, search: (Map<String, String>) -> List<LyricHit>): List<LyricHit> = search(mapOf("q" to close(q))).ifEmpty {
    val t = shortTitle(title, artist); if (t.isNotEmpty() && words(close(q)).containsAll(words(t))) search(mapOf("track_name" to t)) else emptyList() }

/** Every timed version of a song in the answers, whatever its length, the likeliest first. */
fun timedVersions(hits: List<LyricHit>, title: String, artist: String?, secs: Double?, most: Int = 6): List<LyricFound> {
    val names = lyricNames(title, artist).take(4)
    fun off(v: LyricFound) = if (secs != null && v.secs > 0) abs(v.secs - secs) else 30.0
    return hits.filter { it.synced != null }.mapNotNull { h -> names.firstNotNullOfOrNull { n -> pickLyrics(listOf(h.copy(plain = null)), n, h.secs.takeIf { it > 0 })?.takeIf { it.synced } } }
        .sortedBy(::off).distinctBy { v -> parseLrc(v.text).lines.take(12).map { (it.t / 200.0).roundToLong() } }.take(most) // the same times are filed many times over
}

/** Search answers as a list to pick from: timed ones of the right length first. Times that don't fit this cut are dropped. */
fun lyricChoices(hits: List<LyricHit>, secs: Double?): List<LyricChoice> = hits.filter { it.synced != null || it.plain != null }.map { h ->
    val off = if (secs != null && secs > 0 && h.secs > 0) abs(h.secs - secs) else 0.0
    val timed = h.synced != null && off <= SAME_CUT
    off to LyricChoice(h.title, h.artist, h.secs, timed, if (timed) h.synced!! else h.plain ?: untimed(h.synced!!))
}.sortedWith(compareBy({ !it.second.synced }, { it.first })).take(20).map { it.second }
