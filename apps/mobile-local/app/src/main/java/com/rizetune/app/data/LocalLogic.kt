package com.rizetune.app.data

import com.rizetune.app.tr
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import kotlin.math.abs
import kotlin.random.Random

/*
 * Pure logic behind the local store and Smart Shuffle (no Android types), kept apart so it runs in JVM unit tests.
 */

// ---------------------------------------------------------------- ids of songs from the internet
/** The (negative) id of a streamed song. Long math: abs(Int.MIN_VALUE) is still negative; every other key keeps its old id. */
fun streamTrackId(key: String): Int = -((abs(key.hashCode().toLong()) % 1_000_000_000L).toInt() + 1)

/**
 * Every id and want key that mean the same song as ([id], [key]): the stream id of each key, the downloaded copy
 * ([done]: want key → MediaStore id) and the other keys that were saved as that same file.
 */
fun songAliases(id: Int, key: String?, done: Map<String, Int>): Pair<Set<Int>, Set<String>> {
    val media = mutableSetOf<Int>()
    if (id > 0) media += id
    key?.let { done[it] }?.let { media += it }
    val keys = mutableSetOf<String>()
    key?.let { keys += it }
    for ((k, v) in done) if (v in media) keys += k
    val ids = mutableSetOf(id)
    ids += media
    keys.forEach { ids += streamTrackId(it) }
    return ids to keys
}

// ---------------------------------------------------------------- Smart Shuffle
fun similarity(a: Track, b: Track): Double {
    var s = 0.0
    if (a.artist.id == b.artist.id) s += 0.35
    if (a.album.id == b.album.id) s += 0.1
    if (a.genre != null && b.genre != null && norm(a.genre) == norm(b.genre)) s += 0.3
    val ya = a.album.year; val yb = b.album.year
    if (ya != null && yb != null) s += (0.15 - abs(ya - yb) * 0.015).coerceAtLeast(0.0)
    return s
}

/**
 * Each next track resembles the previous one, never the same artist twice in a row.
 * Ids the library doesn't know (songs from the internet) are never dropped: they are spread evenly among the rest.
 */
fun smartOrder(ids: List<Int>, byId: Map<Int, Track>, liked: Set<Int>, rnd: Random = Random.Default): List<Int> {
    val rest = ids.mapNotNull { byId[it] }.toMutableList()
    val unknown = ids.filter { it !in byId }.shuffled(rnd)
    if (rest.isEmpty()) return unknown
    val out = mutableListOf(rest.removeAt(rnd.nextInt(rest.size)))
    while (rest.isNotEmpty()) {
        val prev = out.last()
        val pool = if (rest.size > 400) rest.shuffled(rnd).take(400) else rest
        val best = pool.maxBy { (if (it.artist.id == prev.artist.id) -1.0 else 0.0) + similarity(prev, it) + (if (it.id in liked) 0.1 else 0.0) + rnd.nextDouble() * 0.35 }
        rest.remove(best); out += best
    }
    return spread(out.map { it.id }, unknown)
}

/** [extra] interleaved evenly into [base] (both orders kept). */
fun <T> spread(base: List<T>, extra: List<T>): List<T> {
    val n = base.size + extra.size
    // extra j sits in the middle of its 1/u share of the list
    val at = extra.indices.map { ((2L * it + 1) * n / (2L * extra.size)).toInt() }
    val out = ArrayList<T>(n)
    var a = 0; var b = 0
    for (i in 0 until n) if (b < extra.size && at[b] == i) out += extra[b++] else out += base[a++]
    return out
}

/** [ordered] (as far as it holds items of [all], each counted once), then whatever of [all] it left out, in [all]'s order. */
fun <T> keepAll(ordered: List<T>, all: List<T>): List<T> {
    val left = all.groupingBy { it }.eachCount().toMutableMap()
    val out = ArrayList<T>(all.size)
    for (x in ordered) { val c = left[x] ?: 0; if (c > 0) { left[x] = c - 1; out += x } }
    for (x in all) { val c = left[x] ?: 0; if (c > 0) { left[x] = c - 1; out += x } }
    return out
}

/** [items] in the order of [order] (by id); items the order doesn't name stay, at the end. */
fun <T> reorderById(items: List<T>, order: List<Int>, id: (T) -> Int): List<T> {
    val byId = items.groupBy(id).mapValues { ArrayDeque(it.value) }
    return keepAll(order.mapNotNull { byId[it]?.removeFirstOrNull() }, items)
}

// ---------------------------------------------------------------- JSON files in private storage
/**
 * A JSON array file. Missing → empty. A file that can't be parsed is copied aside first (.bak) so the next write can't
 * destroy what is still recoverable by hand; an I/O error is thrown, never read as "empty".
 */
fun readArrayFile(f: File): JSONArray {
    if (!f.exists()) return JSONArray()
    val text = f.readText()
    if (text.isBlank()) return JSONArray()
    return try { JSONArray(text) } catch (e: JSONException) { keepCorrupt(f); JSONArray() }
}

/** Like [readArrayFile], for a JSON object file. */
fun readObjectFile(f: File): JSONObject {
    if (!f.exists()) return JSONObject()
    val text = f.readText()
    if (text.isBlank()) return JSONObject()
    return try { JSONObject(text) } catch (e: JSONException) { keepCorrupt(f); JSONObject() }
}

private fun keepCorrupt(f: File) { runCatching { f.copyTo(File(f.parentFile, "${f.name}.${System.currentTimeMillis()}.bak"), overwrite = false) } }

/**
 * A copy of [f] beside it (`<name>.<time>.restore.bak`) before a restore replaces it; only the newest [keep] stay.
 * Missing or empty: nothing to keep. A copy that fails throws, so the restore stops before anything is overwritten.
 */
fun keepRestoreCopy(f: File, now: Long = System.currentTimeMillis(), keep: Int = 3) {
    if (!f.exists() || f.length() == 0L) return
    f.copyTo(File(f.parentFile, "${f.name}.$now.restore.bak"), overwrite = true)
    val mine = Regex("^" + Regex.escape(f.name) + "\\.(\\d+)\\.restore\\.bak$")
    f.parentFile?.listFiles()?.mapNotNull { b -> mine.find(b.name)?.groupValues?.get(1)?.toLongOrNull()?.let { it to b } }
        ?.sortedByDescending { it.first }?.drop(keep)?.forEach { it.second.delete() }
}

/** Write via a temp file; rename can fail (some file systems, target busy): then copy over and drop the temp. */
fun writeAtomic(f: File, text: String) {
    val tmp = File(f.path + ".tmp")
    tmp.writeText(text)
    if (!tmp.renameTo(f)) {
        tmp.copyTo(f, overwrite = true)
        tmp.delete()
    }
}

/** The objects of [a] that parse with [parse]; a broken entry is skipped instead of failing the whole list. */
inline fun <T> JSONArray.parseEach(parse: (JSONObject) -> T): List<T> =
    (0 until length()).mapNotNull { i -> try { parse(getJSONObject(i)) } catch (e: JSONException) { null } }

// ---------------------------------------------------------------- downloads index (MediaStore id → clean tags / links)
/**
 * Want key → MediaStore id, from the downloads index: each file's own key plus the keys linked to it later
 * ("keys": songs found already on the phone instead of downloaded).
 */
fun indexKeys(j: JSONObject): Map<String, Int> {
    val out = HashMap<String, Int>()
    for (id in j.keys()) {
        val n = id.toIntOrNull() ?: continue
        val o = j.optJSONObject(id) ?: continue
        o.optString("key").takeIf { it.isNotEmpty() }?.let { out[it] = n }
        o.optJSONArray("keys")?.let { a -> for (i in 0 until a.length()) a.optString(i).takeIf { it.isNotEmpty() }?.let { out[it] = n } }
    }
    return out
}

/**
 * Remember that want [key] is the file [id] already on the phone. An entry the app downloaded keeps its tags (the key is
 * added to "keys"); a file of the user's own gets a "linked" entry, whose tags are never applied over the file's own.
 */
fun linkKey(j: JSONObject, id: Int, key: String, artist: String, title: String): JSONObject {
    val o = j.optJSONObject(id.toString())
    if (o == null) {
        j.put(id.toString(), JSONObject().put("key", key).put("linked", true).put("artist", artist).put("title", title))
        return j
    }
    if (o.optString("key") == key) return j
    val keys = o.optJSONArray("keys") ?: JSONArray().also { o.put("keys", it) }
    if ((0 until keys.length()).none { keys.optString(it) == key }) keys.put(key)
    return j
}

// ---------------------------------------------------------------- grades (1..6 per song; the theme names them)
const val MAX_GRADE = 6

/** [online]: a graded song from the internet (its want), so the grade follows it once downloaded — like a like. */
data class Grade(val g: Int, val at: Long, val online: JSONObject? = null) {
    val key: String? get() = online?.optString("key")?.ifEmpty { null }
}

/** grades.json: `{ "<id>": { g, at, o? } }` (the web's shape). A broken entry or an out-of-range grade is skipped. */
fun parseGrades(j: JSONObject): Map<Int, Grade> {
    val out = LinkedHashMap<Int, Grade>()
    for (k in j.keys()) {
        val id = k.toIntOrNull() ?: continue
        val o = j.optJSONObject(k) ?: continue
        val g = o.optInt("g", 0).takeIf { it in 1..MAX_GRADE } ?: continue
        out[id] = Grade(g, o.optLong("at"), o.optJSONObject("o")?.takeIf { it.optString("key").isNotEmpty() })
    }
    return out
}

fun gradesJson(m: Map<Int, Grade>): JSONObject = JSONObject().apply {
    for ((id, gr) in m) put(id.toString(), JSONObject().put("g", gr.g).put("at", gr.at).apply { gr.online?.let { put("o", it) } })
}

/**
 * Grade [id] with [g] (null = take the grade off). Every entry [same] matches (the same song under another id) is
 * replaced; re-grading the downloaded copy keeps the song from the internet, as likes do.
 */
fun withGrade(m: Map<Int, Grade>, id: Int, g: Int?, online: JSONObject?, now: Long, same: (Int, Grade) -> Boolean = { k, _ -> k == id }): Map<Int, Grade> {
    require(g == null || g in 1..MAX_GRADE) { tr("nota inválida", "invalid rating") }
    val (old, rest) = m.entries.partition { (k, v) -> k == id || same(k, v) }
    val out = LinkedHashMap<Int, Grade>()
    rest.forEach { out[it.key] = it.value }
    if (g != null) out[id] = Grade(g, now, online ?: old.firstNotNullOfOrNull { it.value.online })
    return out
}

// ---------------------------------------------------------------- plays (history)
/** A play's `done` / `skip` flag: missing (plays from before them) = false; 0/1 is read too. Anything else is broken. */
fun playFlag(o: JSONObject, k: String): Boolean = when (val v = o.opt(k)) {
    null, JSONObject.NULL -> false
    is Boolean -> v
    is Number -> v.toInt() != 0
    else -> throw JSONException("$k: $v")
}

/** plays.json entry: `{ t, at, ms, done?, skip? }` (the web Local's shape). */
fun parsePlay(o: JSONObject) = LocalStore.Play(o.getInt("t"), o.getLong("at"), o.getLong("ms"), playFlag(o, "done"), playFlag(o, "skip"))

fun playJson(p: LocalStore.Play): JSONObject = JSONObject().put("t", p.trackId).put("at", p.at).put("ms", p.playedMs).put("done", p.done).put("skip", p.skip)

/** The history kept bounded: the newest [max] plays. */
const val MAX_PLAYS = 50_000
fun boundedPlays(old: List<LocalStore.Play>, add: List<LocalStore.Play>, max: Int = MAX_PLAYS): List<LocalStore.Play> =
    (old + add).let { if (it.size > max) it.takeLast(max) else it }

/** A player event (`trackId`, `startedAt` ISO, `playedMs`, `completed`, `skipped`) → plays.json entry; null = not a play. */
fun playOf(e: JSONObject, now: Long): JSONObject? {
    val t = e.optInt("trackId", Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE } ?: return null
    val at = runCatching { java.time.Instant.parse(e.getString("startedAt")).toEpochMilli() }.getOrDefault(now)
    return JSONObject().put("t", t).put("at", at).put("ms", e.optLong("playedMs")).put("done", e.optBoolean("completed")).put("skip", e.optBoolean("skipped"))
}

// ---------------------------------------------------------------- backups across devices
private val ALL_MARKS = Regex("\\p{M}+")
/** Folded like the web's `norm` (NFD, marks dropped, lower case, trimmed). */
fun foldWeb(s: String): String = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replace(ALL_MARKS, "").lowercase().trim()
/** How a backup names a song on any device ("artist|title"): ids are MediaStore's here and path hashes on the web. */
fun songKey(artist: String, title: String) = "${foldWeb(artist)}|${foldWeb(title)}"

private fun androidBackup(j: JSONObject) = j.optString("app").let { it.startsWith("rizetune-local-android") || it.startsWith("radio-morioh-local-android") }

/** What a backup's song ids mean on this phone (see [remapBackup]). */
private class Remap(j: JSONObject, private val here: Map<Int, String>) {
    val android = androidBackup(j)
    val index: JSONObject? = j.optJSONObject("index")
    private val byKey = HashMap<String, Int>().apply { for ((id, k) in here) putIfAbsent(k, id) }
    /** Ids here that a song of the backup lands on by its name (its own id, or a song with the same artist + title). */
    private val claimed: Set<Int> = HashSet<Int>().apply {
        val ix = index ?: return@apply
        for (s in ix.keys()) {
            val id = s.toIntOrNull() ?: continue
            val k = ix.optString(s).takeIf { it.isNotEmpty() } ?: continue
            if (here[id] == k) add(id) else byKey[k]?.let { add(it) }
        }
    }

    fun local(id: Int): Int? {
        if (id < 0 && android) return id   // songs from the internet: their ids come from the song itself
        if (index == null) return if (android) id else id.takeIf { it in here }
        val k = index.optString(id.toString()).takeIf { it.isNotEmpty() } ?: return null
        if (here[id] == k) return id
        byKey[k]?.let { return it }
        // same phone, tags edited since the backup: the id is still here with the same artist or the same title,
        // and no other song of the backup lands on it
        val now = here[id] ?: return null
        return id.takeIf { android && id !in claimed && sameHalf(now, k) }
    }

    private fun sameHalf(a: String, b: String): Boolean {
        val (aa, at) = a.substringBefore('|') to a.substringAfter('|', "")
        val (ba, bt) = b.substringBefore('|') to b.substringAfter('|', "")
        return (aa.isNotEmpty() && aa == ba) || (at.isNotEmpty() && at == bt)
    }
}

/**
 * A (validated) backup's ids mapped onto this phone's library ([here]: track id → [songKey], in library order).
 * With an `index` (web backups, and Android ones since grades) a song keeps its id when the same song still has it,
 * else it takes the id of a song here with the same artist + title; an Android backup's song whose tags changed since
 * keeps its id when the song there still shares the artist or the title. An entry that maps nowhere stays when it
 * carries the song from the internet (`o`), under that song's stream id, and is dropped otherwise. A backup of this app
 * without an index is from before it: its ids are this phone's and pass as they are. Never changes [j].
 */
fun remapBackup(j: JSONObject, here: Map<Int, String>): JSONObject {
    val r = Remap(j, here)
    val android = r.android
    if (r.index == null && android) return j
    val out = JSONObject(j.toString())
    /** The id here, or the stream id of the song from the internet; [x]'s `o` is dropped when a web entry became a file. */
    fun song(x: JSONObject, id: Int): Int? {
        r.local(id)?.let { if (!android) x.remove("o"); return it }
        return x.optJSONObject("o")?.optString("key")?.takeIf { it.isNotEmpty() }?.let { streamTrackId(it) }
    }
    out.optJSONArray("likes")?.let { a ->
        val seen = HashSet<Int>()
        out.put("likes", JSONArray().apply {
            for (i in 0 until a.length()) { val l = a.getJSONObject(i); val id = song(l, l.getInt("id")) ?: continue; if (seen.add(id)) put(l.put("id", id)) }
        })
    }
    out.optJSONObject("grades")?.let { gs ->
        val m = JSONObject()
        for (k in gs.keys()) {
            val v = gs.getJSONObject(k); val id = song(v, k.toInt()) ?: continue
            val prev = m.optJSONObject(id.toString())
            if (prev == null || v.optLong("at") > prev.optLong("at")) m.put(id.toString(), v)
        }
        out.put("grades", m)
    }
    out.optJSONArray("playlists")?.let { a ->
        for (i in 0 until a.length()) {
            val p = a.getJSONObject(i); val e = p.getJSONArray("entries")
            p.put("entries", JSONArray().apply { for (k in 0 until e.length()) { val x = e.getJSONObject(k); song(x, x.getInt("t"))?.let { put(x.put("t", it)) } } })
        }
    }
    out.optJSONArray("plays")?.let { a ->
        out.put("plays", JSONArray().apply { for (i in 0 until a.length()) { val p = a.getJSONObject(i); r.local(p.getInt("t"))?.let { put(p.put("t", it)) } } })
    }
    return out
}

/** The songs on files (positive ids) a (validated) backup names: likes, grades, playlist entries, history. Id → it carries its song from the internet (`o`). */
fun backupFileIds(j: JSONObject): Map<Int, Boolean> {
    val out = HashMap<Int, Boolean>()
    fun see(id: Int, x: JSONObject?) { if (id > 0) out[id] = (out[id] ?: false) || x?.optJSONObject("o")?.optString("key")?.isNotEmpty() == true }
    j.optJSONArray("likes")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { see(it.optInt("id"), it) } }
    j.optJSONObject("grades")?.let { g -> for (k in g.keys()) k.toIntOrNull()?.let { see(it, g.optJSONObject(k)) } }
    j.optJSONArray("playlists")?.let { a ->
        for (i in 0 until a.length()) a.optJSONObject(i)?.optJSONArray("entries")?.let { e -> for (k in 0 until e.length()) e.optJSONObject(k)?.let { see(it.optInt("t"), it) } }
    }
    j.optJSONArray("plays")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { see(it.optInt("t"), null) } }
    return out
}

/**
 * (kept, total): of the backup's songs on files, how many land on a song here (or stay as the song from the internet).
 * The rest would be dropped by [remapBackup].
 */
fun backupCoverage(j: JSONObject, here: Map<Int, String>): Pair<Int, Int> {
    val r = Remap(j, here)
    val ids = backupFileIds(j)
    return ids.count { (id, online) -> online || r.local(id) != null } to ids.size
}

/** A restore that would leave most of the backup behind (the library not loaded yet, another phone's files). */
class RestoreMismatch(val kept: Int, val total: Int) :
    IllegalStateException(tr("só $kept de $total músicas do backup foram encontradas neste aparelho — confira se a biblioteca terminou de carregar", "only $kept of $total songs in the backup were found on this device. Check that the library has finished loading"))

// ---------------------------------------------------------------- playlist covers
private val OWN_COVER = Regex("^pl\\d+-\\d+$")

/** A picture this app copied for a playlist: a `pl<id>-<time>` file directly inside [dir] (after resolving `..` and links). */
fun isOwnCover(path: String?, dir: File): Boolean {
    if (path.isNullOrEmpty()) return false
    val f = File(path)
    if (!f.isAbsolute) return false
    return try {
        val c = f.canonicalFile
        c.parentFile == dir.canonicalFile && OWN_COVER.matches(c.name)
    } catch (e: java.io.IOException) { false }
}

/** A playlist cover from a backup: a web link, or one of this phone's own pictures; anything else (other paths, file: URIs) is none. */
fun safeCover(cover: String?, dir: File): String? = when {
    cover.isNullOrBlank() -> null
    cover.startsWith("https://", ignoreCase = true) || cover.startsWith("http://", ignoreCase = true) -> cover
    isOwnCover(cover, dir) -> cover
    else -> null
}

/** [j] with every playlist cover passed through [safeCover] (a copy; [j] is not changed). */
fun sanitizeBackupCovers(j: JSONObject, dir: File): JSONObject {
    if (j.optJSONArray("playlists") == null) return j
    val out = JSONObject(j.toString())
    val a = out.getJSONArray("playlists")
    for (i in 0 until a.length()) {
        val p = a.optJSONObject(i) ?: continue
        if (!p.has("cover")) continue
        val c = safeCover(p.opt("cover") as? String, dir)
        if (c == null) p.remove("cover") else p.put("cover", c)
    }
    return out
}

// ---------------------------------------------------------------- playlists
private val PL_COLOR = Regex("^#[0-9A-Fa-f]{6}$")
/** A playlist's colour: one of the web's swatches ("#RRGGBB"); anything else (absent, "", null, junk) is no colour. */
fun plColor(v: Any?): String? = (v as? String)?.takeIf { PL_COLOR.matches(it) }?.uppercase()

/** A stored playlist (Android or web Local backup). Files from before `color` simply have none. */
fun parsePl(o: JSONObject): LocalStore.Pl {
    fun str(k: String) = o.optString(k).takeIf { it.isNotEmpty() && !o.isNull(k) }
    val e = o.getJSONArray("entries").parseEach { x -> Triple(x.getLong("e"), x.getInt("t"), x.optJSONObject("o")) }
    return LocalStore.Pl(o.getInt("id"), o.getString("name"), o.optLong("createdAt"), e.map { it.first to it.second },
        e.mapNotNull { (eid, _, x) -> x?.let { eid to it } }.toMap(), str("description"), str("cover"), plColor(o.opt("color")))
}

fun plJson(p: LocalStore.Pl): JSONObject = JSONObject().put("id", p.id).put("name", p.name).put("createdAt", p.createdAt)
    .apply { p.description?.let { put("description", it) }; p.cover?.let { put("cover", it) }; p.color?.let { put("color", it) } }
    .put("entries", JSONArray().apply { p.entries.forEach { put(JSONObject().put("e", it.first).put("t", it.second).apply { p.online[it.first]?.let { o -> put("o", o) } }) } })

/** "Editar": a blank name keeps the old one, a blank description takes it off, an unknown colour is none. */
fun editedPl(p: LocalStore.Pl, name: String, description: String?, color: String?): LocalStore.Pl =
    p.copy(name = name.trim().take(100).ifEmpty { p.name }, description = description?.trim()?.take(500)?.ifEmpty { null }, color = plColor(color))

/** "Ordenar" keys, as on the web Local. */
val PL_SORTS get() = listOf("title" to tr("Por título", "By title"), "artist" to tr("Por artista", "By artist"), "album" to tr("Por álbum", "By album"), "added" to tr("Adicionadas recentemente", "Recently added"),
    "duration" to tr("Por duração", "By length"), "reverse" to tr("Inverter ordem", "Reverse order"), "shuffle" to tr("Embaralhar de vez", "Shuffle for good"))

/**
 * The entry ids of [ts] (a playlist's songs) in the order [by] asks for, compared like the web Local
 * (accents and case folded; artist → album → track no.; newest added first). Null for an unknown key.
 */
fun sortedEntryIds(ts: List<Track>, by: String, rnd: Random = Random.Default): List<Long>? {
    val es = ts.filter { it.entryId != null }
    val album = compareBy<Track> { foldWeb(it.album.title) }.thenBy { it.trackNo ?: 0 }
    val out = when (by) {
        "title" -> es.sortedWith(compareBy { foldWeb(it.title) })
        "artist" -> es.sortedWith(compareBy<Track> { foldWeb(it.artist.name) }.then(album))
        "album" -> es.sortedWith(album)
        "added" -> es.sortedByDescending { it.entryId }   // entry ids are time-based
        "duration" -> es.sortedBy { it.durationMs }
        "reverse" -> es.asReversed()
        "shuffle" -> es.shuffled(rnd)
        else -> return null
    }
    return out.map { it.entryId!! }
}

/** [entries] in [order] (entry ids); entries it doesn't name (added meanwhile, songs that are gone) stay at the end, in their order. */
fun reorderEntries(entries: List<Pair<Long, Int>>, order: List<Long>): List<Pair<Long, Int>> {
    val byE = entries.associateBy { it.first }
    return keepAll(order.mapNotNull { byE[it] }, entries)
}
