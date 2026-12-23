package com.rizetune.app.data

import com.rizetune.app.tr
import org.json.JSONArray
import org.json.JSONObject

/*
 * Which of the phone's audio files make up the library (folders the user picked) and how they group into albums
 * and covers. Pure logic (no Android types), kept apart so it runs in JVM unit tests.
 */

// ---------------------------------------------------------------- folders
/**
 * Folders in and out of the library. A rule covers its folder and everything under it; the deepest rule over a
 * folder wins, so "Music in, Music/Voice out" keeps all of Music but that one subfolder. A folder no rule covers is in:
 * new folders and a new SD card show up by themselves.
 */
data class FolderRules(val include: Set<String> = emptySet(), val exclude: Set<String> = emptySet()) {
    fun toJson(): String = JSONObject().put("include", JSONArray(include.sorted())).put("exclude", JSONArray(exclude.sorted())).toString()

    companion object {
        fun parse(s: String?): FolderRules? = s?.let {
            runCatching {
                val j = JSONObject(it)
                fun set(k: String) = j.optJSONArray(k)?.let { a -> (0 until a.length()).map { i -> a.getString(i).trimEnd('/') }.filter { p -> p.isNotEmpty() }.toSet() } ?: emptySet()
                FolderRules(set("include"), set("exclude"))
            }.getOrNull()
        }
    }
}

/** The folder a file is in ("" when the path is unknown). */
fun dirOf(path: String): String = path.substringBeforeLast('/', "")

private fun under(dir: String, folder: String) = dir == folder || dir.startsWith("$folder/")

/** Whether files directly in [dir] are part of the library. A file whose folder is unknown, or no rule covers, is kept. */
fun folderIncluded(dir: String, r: FolderRules): Boolean {
    if (dir.isEmpty()) return true
    val inc = r.include.filter { under(dir, it) }.maxOfOrNull { it.length } ?: -1
    val exc = r.exclude.filter { under(dir, it) }.maxOfOrNull { it.length } ?: -1
    return inc >= exc
}

/** [folder] and everything under it turned on or off; rules below it are dropped and a rule that repeats its parent is not kept. */
fun toggleFolder(r: FolderRules, folder: String, on: Boolean): FolderRules {
    val inc = r.include.filterNot { under(it, folder) }.toMutableSet()
    val exc = r.exclude.filterNot { under(it, folder) }.toMutableSet()
    if (folderIncluded(folder, FolderRules(inc, exc)) != on) (if (on) inc else exc) += folder
    return FolderRules(inc, exc)
}

/** The storage a folder is on: internal memory, an SD card or a USB drive. */
fun volumeRoot(dir: String): String {
    Regex("^(/storage/emulated/\\d+|/storage/[^/]+|/sdcard|/mnt/[^/]+/[^/]+)").find(dir)?.let { return it.value }
    val parts = dir.split('/').filter { it.isNotEmpty() }
    return if (parts.isEmpty()) "" else "/" + parts.take(2).joinToString("/")
}

/** A friendly name for a storage root. */
fun volumeLabel(root: String): String = when {
    root.startsWith("/storage/emulated/") || root == "/sdcard" -> tr("Memória interna", "Internal storage")
    Regex("^/storage/[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}$").matches(root) -> tr("Cartão SD", "SD card")
    else -> root.substringAfterLast('/').ifEmpty { root }
}

private val NOISE = Regex(
    "^(whatsapp.*|com\\.whatsapp.*|telegram.*|org\\.telegram.*|signal|org\\.thoughtcrime.*|recordings?|recorder|sound ?recorder|voice ?recorder|" +
        "call ?recordings?|callrecord.*|call|voice|voice notes|ptt|ringtones|notifications|alarms|android|\\.thumbnails)$",
    RegexOption.IGNORE_CASE,
)

/** Whether a folder holds messenger audio, recordings or system sounds rather than music. */
fun isNoiseFolder(name: String): Boolean = NOISE.matches(name.trim())

/**
 * The folders suggested before the user picks: all of them but the highest folder of each branch that holds
 * messenger audio, recordings, system sounds or other apps' files (…/Android, WhatsApp, Telegram, Recordings).
 */
fun suggestedFolders(dirs: Collection<String>): FolderRules {
    val exc = mutableSetOf<String>()
    for (d in dirs) {
        if (d.isEmpty()) continue
        val root = volumeRoot(d)
        val rest = d.removePrefix(root).split('/').filter { it.isNotEmpty() }
        var p = root
        for (seg in rest) {
            p = "$p/$seg"
            if (isNoiseFolder(seg)) { exc += p; break }
        }
    }
    // a noisy folder inside another noisy one is already out
    return FolderRules(emptySet(), exc.filterNot { e -> exc.any { it != e && under(e, it) } }.toSet())
}

/** WhatsApp names voice notes and received audio PTT-20240101-WA0001.opus / AUD-20240101-WA0001.m4a. */
fun whatsAppName(fileName: String): Boolean = Regex("^(PTT|AUD)-\\d{8}-WA\\d+", RegexOption.IGNORE_CASE).containsMatchIn(fileName)

/** One row of the folder picker: [count] songs in this folder and below. Single-child chains are shown as one row. */
data class FolderNode(val path: String, val label: String, val count: Int, val children: List<FolderNode>)

/** The folder tree of [counts] (folder → songs directly in it), one root per storage. */
fun folderTree(counts: Map<String, Int>): List<FolderNode> {
    class N(val path: String) { val kids = sortedMapOf<String, N>(String.CASE_INSENSITIVE_ORDER); var own = 0 }
    val roots = sortedMapOf<String, N>()
    for ((dir, n) in counts) {
        if (dir.isEmpty()) continue
        val root = volumeRoot(dir)
        var node = roots.getOrPut(root) { N(root) }
        for (seg in dir.removePrefix(root).split('/').filter { it.isNotEmpty() }) node = node.kids.getOrPut(seg) { N("${node.path}/$seg") }
        node.own += n
    }
    fun build(n: N, label: String): FolderNode {
        var cur = n; var lab = label
        // "Android › media › com.whatsapp › WhatsApp › Media" collapses into one row
        while (cur.own == 0 && cur.kids.size == 1) { val (k, v) = cur.kids.entries.first(); lab = "$lab/$k"; cur = v }
        val kids = cur.kids.map { (k, v) -> build(v, k) }
        return FolderNode(cur.path, lab, cur.own + kids.sumOf { it.count }, kids)
    }
    return roots.values.map { r ->
        val kids = r.kids.map { (k, v) -> build(v, k) }
        FolderNode(r.path, volumeLabel(r.path), r.own + kids.sumOf { it.count }, kids)
    }
}

/** On, off or mixed (some folders below differ) for a picker row. */
fun folderState(node: FolderNode, r: FolderRules): Boolean? {
    val me = folderIncluded(node.path, r)
    fun differs(n: FolderNode): Boolean = n.children.any { folderIncluded(it.path, r) != me || differs(it) } ||
        (r.include + r.exclude).any { it != n.path && under(it, n.path) && folderIncluded(it, r) != me }
    return if (differs(node)) null else me
}

// ---------------------------------------------------------------- albums
/** What album grouping needs to know about one file. */
data class AlbumRow(val id: Int, val album: String, val artist: String, val albumArtist: String?, val dir: String, val trackNo: Int?)

/** Folder names (without accents) that say nothing about what is inside. Also what some downloaders write as the album. */
private val GENERIC_NAMES = setOf("download", "downloads", "baixados", "baixadas", "music", "musics", "my music", "musica", "musicas", "minhas musicas", "minha musica",
    "audio", "audios", "media", "bluetooth", "sounds", "sons", "songs", "mp3", "0", "sdcard", "documents", "snaptube", "tubemate", "vidmate", "youtube", "youtube music",
    "whatsapp audio", "telegram audio", "playlist", "playlists", "favoritos", "favoritas", "favorites", "unknown", "unknown album", "album desconhecido", "sem album", "no album")

/**
 * Songs whose album is not a real album: the file has no album tag, so Android filled in the folder's name
 * ("Download", "WhatsApp Audio"), or a downloader did ("Músicas"). Grouping those by that name puts strangers in one
 * "album" with one cover. A name like that on one artist's songs only is kept: it can be a real title ("Music").
 * A folder named like its songs' album still counts as an album when they share an artist (or album artist)
 * or are numbered like one.
 */
fun looseAlbumSongs(rows: List<AlbumRow>): Set<Int> {
    val out = HashSet<Int>()
    for (r in rows) if (r.album.isBlank() || r.album.equals("<unknown>", true)) out += r.id
    rows.filter { it.id !in out && norm(it.album) in GENERIC_NAMES }.groupBy { norm(it.album) }.values
        .filter { rs -> rs.map { norm(it.artist) }.distinct().size > 1 }.forEach { rs -> rs.forEach { out += it.id } }
    val byFolderAlbum = rows.filter { it.id !in out && it.dir.isNotEmpty() && it.album.trim().equals(it.dir.substringAfterLast('/').trim(), true) }
        .groupBy { it.dir.lowercase() }
    for ((dir, rs) in byFolderAlbum) {
        val generic = norm(dir.substringAfterLast('/')) in GENERIC_NAMES
        val sharedAa = rs.mapNotNull { it.albumArtist?.takeIf { a -> a.isNotBlank() }?.lowercase() }.let { a -> a.size == rs.size && a.distinct().size == 1 }
        val oneArtist = rs.map { it.artist.lowercase() }.distinct().size == 1
        val numbered = rs.count { (it.trackNo ?: 0) > 0 } * 2 >= rs.size
        if (generic || (!sharedAa && !oneArtist && !numbered)) rs.forEach { out += it.id }
    }
    return out
}

/** A folder must have this many artists under one album title before it counts as a compilation. */
private const val MANY_ARTISTS = 4

/**
 * Compilations whose files name no album artist: one title in one folder, by many artists with about a song each.
 * They are one album, not one per artist. Returns song id → the key they group by.
 */
fun compilations(rows: List<AlbumRow>): Map<Int, String> {
    val out = HashMap<Int, String>()
    for ((k, rs) in rows.groupBy { "mix|${norm(it.album)}|${it.dir.lowercase()}" }) {
        if (rs.any { r -> r.albumArtist != null && norm(r.albumArtist) != norm(r.artist) }) continue
        val artists = rs.map { norm(it.artist) }.distinct().size
        if (artists >= MANY_ARTISTS && artists * 2 > rs.size) rs.forEach { out[it.id] = k }
    }
    return out
}

internal val CLIP_TAG = Regex("""\s*[(\[][^)\]]*\b(official|oficial|clipe|video|vídeo|lyrics?|letra|legendado|audio|áudio|visuali[sz]er)\b[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)
private val DASH = Regex("""\s[-–—]\s""")
/** A file with no artist tag named "Artist - Title (Official Video)" → artist and title; null when the name doesn't say. */
fun splitTitle(name: String): Pair<String, String>? {
    val parts = name.split(DASH, limit = 2).map { it.trim() }
    if (parts.size < 2 || parts[0].isEmpty() || parts[0].all { !it.isLetter() }) return null // "01 - Song"
    val title = parts[1].replace(CLIP_TAG, "").trim().ifEmpty { parts[1] }
    return if (title.isEmpty()) null else parts[0] to title
}

/** The key an album groups by: its (album) artist and its title, so files of one album in two folders are one album. */
fun albumKey(albumArtist: String, album: String): String = "${norm(albumArtist)}|${norm(album)}"

/**
 * The cover reference of a song: its own picture first, then up to two other songs of the same album (a file
 * without a picture of its own still shows the album's). "t:12.40.41" → tried in that order.
 */
fun trackCover(id: Int, albumMates: List<Int>): String = "t:" + (listOf(id) + albumMates.filter { it != id }.take(2)).joinToString(".")

/** An album's cover reference: the pictures of its first songs, in order, until one has a picture. */
fun albumCover(ids: List<Int>): String? = ids.take(4).takeIf { it.isNotEmpty() }?.let { "t:" + it.joinToString(".") }

/** The song ids a "t:" cover reference tries, in order (null for any other kind of cover). */
fun coverIds(hash: String): List<Long>? = hash.takeIf { it.startsWith("t:") }?.substring(2)?.split('.')?.mapNotNull { it.toLongOrNull() }?.takeIf { it.isNotEmpty() }

/** Up to [n] covers for a mosaic, one per album, so four songs of one album don't fill it with the same picture. */
fun mosaicCovers(tracks: List<Track>, n: Int = 4): List<String> =
    tracks.distinctBy { it.album.id }.mapNotNull { it.localArt ?: it.album.coverHash }.distinct().take(n)

/**
 * Regroups scanned songs into albums by (album artist, album title) instead of Android's album id, which splits
 * one album across folders and lumps tagless files of a folder together. Songs without a real album go to their
 * artist's "Sem álbum". Each song gets a cover reference of its own picture ([trackCover]); album mates are a
 * fallback only inside real albums. Ids stay stable between scans: an album keeps the Android id most of its
 * files have, unless another album took it first.
 */
fun groupAlbums(tracks: List<Track>): List<Track> {
    // songs the app downloaded have their own clean tags; Android's album ids can't tell (cut to 32 bits, half are negative)
    val local = tracks.filter { !it.remote && !it.raw.optBoolean("downloaded") }
    val rows = local.map {
        AlbumRow(it.id, it.album.title, it.artist.name, it.raw.optString("albumArtist").takeIf { a -> a.isNotBlank() }, dirOf(it.raw.optString("path")), it.trackNo)
    }
    val loose = looseAlbumSongs(rows)
    val mixed = compilations(rows.filter { it.id !in loose })
    val keyed = tracks.map { t ->
        if (t.id in loose) {
            t.raw.put("albumArtist", t.artist.name)
            t.copy(album = t.album.copy(title = NO_ALBUM.pt, year = null)) to "loose|" + albumKey(t.artist.name, "")
        } else if (t.id in mixed) {
            t.raw.put("albumArtist", VARIOUS.pt)
            t to mixed.getValue(t.id)
        } else t to albumKey(t.raw.optString("albumArtist").ifBlank { t.artist.name }, t.album.title)
    }
    val groups = keyed.groupBy({ it.second }, { it.first }).toSortedMap()
    val used = HashSet<Int>()
    val out = HashMap<Int, Track>(tracks.size * 2)
    for ((key, ts) in groups) {
        val androidIds = ts.map { it.album.id }
        val preferred = androidIds.groupingBy { it }.eachCount().entries.sortedWith(compareBy({ -it.value }, { it.key })).firstOrNull()?.key
        var id = preferred?.takeIf { it !in used } ?: -((key.hashCode() and 0x3fffffff) + 1)
        while (id in used) id = if (id > 0) -((key.hashCode() and 0x3fffffff) + 1) else id - 1
        used += id
        val order = ts.sortedWith(compareBy({ it.trackNo ?: 999 }, { norm(it.title) }))
        val mates = if (key.startsWith("loose|")) emptyList() else order.filter { it.id > 0 && it.album.coverHash?.startsWith("/") != true }.map { it.id }
        for (t in ts) {
            val own = t.album.coverHash?.takeIf { it.startsWith("/") } // a downloaded song's saved cover
            val cover = own ?: if (t.id > 0) trackCover(t.id, mates) else t.album.coverHash
            out[t.id] = t.copy(album = t.album.copy(id = id, coverHash = cover))
        }
    }
    return tracks.map { out[it.id] ?: it }
}
