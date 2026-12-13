package com.rizetune.app.data

import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/*
 * RizeTune — EDIÇÃO LOCAL.
 * There is no server and no account: `Api` keeps the same surface the UI already uses, but everything is answered
 * from the phone itself — the catalog comes from MediaStore, likes/playlists/history live in the app's private storage,
 * Smart Radio / Smart Shuffle / Rize Recap are computed here. The only optional network call is LRCLIB (lyrics).
 */

class ApiException(val code: Int, message: String) : Exception(message)

/** What an import made: the new playlist and how much of the original came through ([missingOf] = songs the original has, when not all came). */
data class ImportResult(val playlistId: Int, val total: Int, val existing: Int, val name: String, val source: String, val missingOf: Int, val cut: Boolean)

private const val OFFLINE_ONLY = "Indisponível na edição local (sem servidor)"

/** Kept for source compatibility: the local edition is always "signed in". */
class Session(ctx: Context) {
    val user: User? = User(1, "você", false)
    val server: String = "local"
    val token: String? = null
    val deviceId: String = "android-local"
    val deviceName: String = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"
    val loggedIn = MutableStateFlow(true)
}

class Api(private val session: Session, private val ctx: Context) {
    val http: OkHttpClient = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).callTimeout(25, TimeUnit.SECONDS).build()
    val base = ""
    fun authHeader(): String? = null
    private val store = LocalStore(ctx)
    private val bg = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** On-device search / stream / download (Deezer metadata + YouTube Music audio via NewPipeExtractor). */
    val online by lazy {
        Online(ctx, http).also { o ->
            o.inLibrary = { artist, title -> val k = dedupeKey(artist, title); all().firstOrNull { dedupeKey(it.artist.name, it.title) == k }?.id }
        }
    }

    init { bg.launch { File(ctx.filesDir, "lyrics2").deleteRecursively() } } // old cache, keyed by MediaStore id (ids change on rescans)

    /** WhatsApp voice notes and audio messages are hidden from the library (default on). */
    var hideWhatsApp: Boolean
        get() = store.prefs.getBoolean("hideWhatsApp", true)
        set(v) { store.prefs.edit().putBoolean("hideWhatsApp", v).apply(); invalidate() }

    // ---------------------------------------------------------------- catalog (MediaStore)
    private val mutex = Mutex()
    @Volatile private var cache: List<Track>? = null
    fun invalidate() { cache = null }

    private suspend fun all(): List<Track> = cache ?: mutex.withLock { cache ?: scan().also { cache = it } }

    private suspend fun scan(): List<Track> = withContext(Dispatchers.IO) {
        val col = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val cols = mutableListOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.ARTIST_ID,
            MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.TRACK,
            MediaStore.Audio.Media.MIME_TYPE, MediaStore.Audio.Media.SIZE, MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.YEAR,
            MediaStore.Audio.Media.DATE_ADDED, "album_artist", MediaStore.Audio.Media.DATA)
        if (Build.VERSION.SDK_INT >= 30) { cols += MediaStore.Audio.Media.GENRE; cols += MediaStore.Audio.Media.BITRATE }
        val minMs = store.prefs.getLong("minDurationMs", 30_000)
        val out = mutableListOf<Track>()
        val overrides = runCatching { online.overrides() }.getOrDefault(emptyMap())
        var where = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= ?"
        // WhatsApp (and WhatsApp Business) keep voice notes / received audio under …/WhatsApp/Media/… — not music
        if (hideWhatsApp) where += " AND ${MediaStore.Audio.Media.DATA} NOT LIKE '%/WhatsApp%' AND ${MediaStore.Audio.Media.DATA} NOT LIKE '%com.whatsapp%'"
        val scanned = ctx.contentResolver.query(col, cols.toTypedArray(), where, arrayOf(minMs.toString()), null)?.use { c ->
            fun idx(n: String) = c.getColumnIndex(n)
            val iGenre = idx("genre"); val iBitrate = idx("bitrate"); val iAlbumArtist = idx("album_artist")
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val name = c.getString(10) ?: ""
                val mime = c.getString(8) ?: ""
                val artist = c.getString(2)?.takeUnless { it.isBlank() || it == "<unknown>" } ?: "Artista desconhecido"
                val albumArtist = if (iAlbumArtist >= 0) c.getString(iAlbumArtist)?.takeUnless { it.isBlank() } else null
                val albumId = c.getLong(5)
                val ext = name.substringAfterLast('.', "").uppercase()
                val lossless = ext in setOf("FLAC", "WAV", "ALAC", "AIFF", "AIF", "APE", "WV") || "flac" in mime || "wav" in mime
                val raw = JSONObject().put("addedAt", c.getLong(12)).put("albumArtist", albumArtist ?: artist).put("year", c.getInt(11)).put("path", c.getString(14) ?: "")
                out += Track(
                    id = id.toInt(), title = c.getString(1)?.takeUnless { it.isBlank() } ?: name.substringBeforeLast('.'),
                    trackNo = c.getInt(7).takeIf { it > 0 }?.rem(1000), durationMs = c.getLong(6),
                    artist = ArtistRef(c.getLong(3).toInt(), artist),
                    album = AlbumRef(albumId.toInt(), c.getString(4)?.takeUnless { it.isBlank() } ?: "Sem álbum", c.getInt(11).takeIf { it > 0 }, albumId.toString()),
                    audio = AudioInfo(ext.ifEmpty { "AUDIO" }, mime, lossless, if (iBitrate >= 0) c.getInt(iBitrate).takeIf { it > 0 } else null, null, null, c.getLong(9)),
                    replayGainDb = null, bpm = null, energy = null, genre = if (iGenre >= 0) c.getString(iGenre)?.takeUnless { it.isBlank() } else null,
                    hasWaveform = false, lyrics = null, sha256 = null,
                    localUri = ContentUris.withAppendedId(col, id).toString(), fileName = name, raw = raw,
                ).let { t -> overrides[t.id]?.let { o -> applyOverride(t, o) } ?: t }
            }
        }
        // downloads whose files are gone (deleted elsewhere) leave the index; checked without the filters above
        if (scanned != null) runCatching { pruneDownloads(overrides.keys - out.map { it.id }.toSet()) }
        out.sortedWith(compareBy<Track>({ norm(it.artist.name) }, { norm(it.album.title) }, { it.trackNo ?: 999 }, { norm(it.title) }))
    }

    private fun pruneDownloads(candidates: Set<Int>) {
        if (candidates.isEmpty()) return
        val alive = mutableSetOf<Int>()
        ctx.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Audio.Media._ID),
            "${MediaStore.Audio.Media._ID} IN (${candidates.joinToString(",")})", null, null)?.use { c -> while (c.moveToNext()) alive += c.getInt(0) }
            ?: return
        online.forget(candidates - alive)
    }

    /** Songs downloaded by this app: the file has no tags, the clean metadata comes from the local index. */
    private fun applyOverride(t: Track, o: JSONObject): Track {
        fun neg(s: String) = -((norm(s).hashCode() and 0x3fffffff) + 1)
        val artist = o.optString("artist", t.artist.name)
        val album = o.optString("album").takeIf { !o.isNull("album") && it.isNotBlank() } ?: o.optString("title", t.title)
        val cover = o.optString("cover").takeIf { !o.isNull("cover") && File(it).exists() }
        t.raw.put("albumArtist", artist).put("downloaded", true)
        return t.copy(title = o.optString("title", t.title), trackNo = o.optInt("trackNo").takeIf { it > 0 } ?: t.trackNo,
            artist = ArtistRef(neg("ar:$artist"), artist),
            album = AlbumRef(neg("al:$artist|$album"), album, o.optInt("year").takeIf { it > 0 } ?: t.album.year, cover ?: t.album.coverHash))
    }

    private fun albumArtistOf(t: Track) = t.raw.optString("albumArtist", t.artist.name)
    private fun toAlbums(list: List<Track>): List<Album> = list.groupBy { it.album.id }.map { (id, ts) ->
        val sorted = ts.sortedWith(compareBy({ it.trackNo ?: 999 }, { norm(it.title) }))
        val f = sorted.first()
        val aa = albumArtistOf(f)
        Album(id, f.album.title, f.album.year, f.album.coverHash, ArtistRef(ts.firstOrNull { it.artist.name == aa }?.artist?.id ?: f.artist.id, aa), ts.size, sorted)
    }

    suspend fun tracks(limit: Int = 100_000) = all().take(limit)
    suspend fun track(id: Int) = all().first { it.id == id }
    suspend fun albums() = toAlbums(all()).sortedWith(compareBy({ norm(it.artist.name) }, { it.year ?: 0 }, { norm(it.title) }))
    suspend fun recentlyAdded() = toAlbums(all()).sortedByDescending { a -> a.tracks.maxOf { it.raw.optLong("addedAt") } }
    suspend fun album(id: Int) = toAlbums(all().filter { it.album.id == id }).first()
    suspend fun artists() = all().groupBy { it.artist.id }.map { (id, ts) -> Artist(id, ts.first().artist.name, ts.map { it.album.id }.distinct().size) }.sortedBy { norm(it.name) }
    suspend fun artist(id: Int): Artist {
        val ts = all().filter { it.artist.id == id }
        return Artist(id, ts.first().artist.name, ts.map { it.album.id }.distinct().size, toAlbums(ts).sortedBy { it.year ?: 0 })
    }
    suspend fun search(s: String): SearchResult {
        val lib = all()
        return withContext(Dispatchers.Default) {
            val words = norm(s).split(SPACES).filter { it.isNotEmpty() }
            fun hit(x: String) = norm(x).let { n -> words.all { it in n } }
            val ts = lib.filter { hit("${it.title} ${it.artist.name} ${it.album.title}") }
            val artists = lib.groupBy { it.artist.id }.map { (id, ts) -> Artist(id, ts.first().artist.name, ts.map { it.album.id }.distinct().size) }
            SearchResult(ts.take(200), toAlbums(lib).filter { hit("${it.title} ${it.artist.name}") }.take(24), artists.filter { hit(it.name) }.sortedBy { norm(it.name) }.take(24))
        }
    }

    // ---------------------------------------------------------------- likes & playlists (private storage)
    suspend fun likeIds(): Set<Int> = store.likes().map { it.first }.toSet()
    suspend fun likes(): List<Track> {
        val byId = all().associateBy { it.id }; val on = store.likedOnline()
        return store.likes().mapNotNull { (id, _) -> byId[id] ?: on[id]?.let { trackOf(it, byId) } }
    }
    /** Songs from the internet can be liked too: the song itself is kept with the like. */
    suspend fun setLike(t: Track, on: Boolean) = store.setLike(t.id, on, if (t.id < 0) online.wantOf(t)?.let { Online.wantJson(it) } else null)

    /** An entry that came from the internet: the downloaded copy once it is on the phone, else a stream. */
    private fun trackOf(o: JSONObject, byId: Map<Int, Track>): Track {
        val w = Online.wantOf(o)
        return online.done.value[w.key]?.let { byId[it] } ?: online.streamTrack(w)
    }

    suspend fun playlists(): List<Playlist> { val byId = all().associateBy { it.id }; return store.playlists().map { it.toModel(byId, withTracks = false) } }
    suspend fun playlist(id: Int): Playlist { val byId = all().associateBy { it.id }; return store.playlists().first { it.id == id }.toModel(byId, withTracks = true) }
    suspend fun createPlaylist(name: String, collaborative: Boolean, trackIds: List<Int> = emptyList()): Int = store.createPlaylist(name, trackIds)
    suspend fun addToPlaylist(id: Int, trackIds: List<Int>) = store.addToPlaylist(id, trackIds)
    /** Like [addToPlaylist], for any song (from the phone or streaming). */
    suspend fun addTracksToPlaylist(id: Int, tracks: List<Track>) =
        store.addToPlaylist(id, tracks.map { it.id }, tracks.filter { it.id < 0 }.mapNotNull { t -> online.wantOf(t)?.let { t.id to Online.wantJson(it) } }.toMap())
    suspend fun createPlaylistWith(name: String, tracks: List<Track>): Int = store.createPlaylist(name, emptyList()).also { addTracksToPlaylist(it, tracks) }

    /**
     * A playlist or album from Spotify, Deezer, Apple Music or YouTube → a playlist on the phone.
     * Songs already on the phone link to the file; the rest stream on demand (⇩ keeps them).
     */
    suspend fun importLink(ctx: Context, url: String, name: String?, onProgress: (Int, Int) -> Unit): ImportResult {
        val r = Links.read(ctx, http, online, url, onProgress)
        if (r.items.isEmpty()) throw IllegalStateException("playlist vazia ou privada")
        val mine = HashMap<String, Int>()
        for (t in all()) mine.putIfAbsent(importKey(t.artist.name, t.title), t.id)
        var existing = 0
        val items = r.items.map { w ->
            mine[importKey(w.artist, w.title)]?.let { existing++; it to null } ?: (online.streamTrack(w).id to Online.wantJson(w))
        }
        val id = store.createImported(name?.takeIf { it.isNotBlank() } ?: r.title, "Importada do ${r.source}", r.cover, items)
        // covers / albums for Spotify and YouTube songs come from the Deezer catalog, in the background
        val need = r.items.filter { it.deezerId == null && (it.cover == null || it.cover.contains("ytimg")) }
        if (need.isNotEmpty()) bg.launch {
            val better = HashMap<String, JSONObject>()
            suspend fun flush() { if (better.isNotEmpty()) { store.updateOnline(id, HashMap(better)); better.clear(); playlistChanged.tryEmit(id) } }
            for (w in need) {
                Links.enrich(http, w)?.let { better[w.key] = Online.wantJson(it) }
                if (better.size >= 15) flush()
            }
            flush()
        }
        return ImportResult(id, r.items.size, existing, name?.takeIf { it.isNotBlank() } ?: r.title, r.source, r.missingOf, r.cut)
    }
    private fun importKey(artist: String, title: String) = norm(artist).split(' ')[0] + "|" + norm(title)
    /** A playlist's songs got better metadata in the background (import enrichment). */
    val playlistChanged = kotlinx.coroutines.flow.MutableSharedFlow<Int>(extraBufferCapacity = 4)
    suspend fun removeFromPlaylist(id: Int, entryId: Long) = store.removeEntry(id, entryId)
    suspend fun renamePlaylist(id: Int, name: String) = store.renamePlaylist(id, name)
    suspend fun deletePlaylist(id: Int) = store.deletePlaylist(id)

    private fun LocalStore.Pl.toModel(byId: Map<Int, Track>, withTracks: Boolean): Playlist {
        val ts = entries.mapNotNull { (eid, tid) -> (byId[tid] ?: online[eid]?.let { trackOf(it, byId) })?.copy(entryId = eid) }
        return Playlist(id, name, description, false, "você", true, true, ts.size, ts.mapNotNull { it.album.coverHash }.distinct().take(4), if (withTracks) ts else emptyList(), cover)
    }

    // ---------------------------------------------------------------- listening history → recent, Smart Radio, Rize Recap
    suspend fun postEvents(events: JSONArray) = store.addPlays(events)
    suspend fun recent(): List<Track> {
        val byId = all().associateBy { it.id }
        val seen = LinkedHashSet<Int>()
        for (p in store.plays().asReversed()) { if (seen.size >= 8) break; if (byId.containsKey(p.trackId)) seen += p.trackId }
        return seen.mapNotNull { byId[it] }
    }

    private fun similarity(a: Track, b: Track): Double {
        var s = 0.0
        if (a.artist.id == b.artist.id) s += 0.35
        if (a.album.id == b.album.id) s += 0.1
        if (a.genre != null && b.genre != null && norm(a.genre) == norm(b.genre)) s += 0.3
        val ya = a.album.year; val yb = b.album.year
        if (ya != null && yb != null) s += (0.15 - abs(ya - yb) * 0.015).coerceAtLeast(0.0)
        return s
    }
    suspend fun radio(seed: Int): List<Track> {
        val lib = all(); val s = lib.firstOrNull { it.id == seed } ?: return emptyList()
        val liked = likeIds(); val counts = store.plays().groupingBy { it.trackId }.eachCount()
        val scored = lib.filter { it.id != seed }.map { it to similarity(s, it) + (if (it.id in liked) 0.15 else 0.0) + ((counts[it.id] ?: 0) * 0.02).coerceAtMost(0.1) + Math.random() * 0.25 }
            .sortedByDescending { it.second }
        val out = mutableListOf(s); val perArtist = mutableMapOf(s.artist.id to 1)
        for ((t, _) in scored) {
            if (out.size >= 50) break
            val n = perArtist[t.artist.id] ?: 0
            if (n >= 3 || out.last().artist.id == t.artist.id) continue
            perArtist[t.artist.id] = n + 1; out += t
        }
        return out
    }
    /** Smart Shuffle: each next track resembles the previous one, never the same artist twice in a row. */
    suspend fun smartShuffle(ids: List<Int>): List<Int> {
        val byId = all().associateBy { it.id }; val liked = likeIds()
        return withContext(Dispatchers.Default) { smartOrder(ids, byId, liked) }
    }
    private fun smartOrder(ids: List<Int>, byId: Map<Int, Track>, liked: Set<Int>): List<Int> {
        val rest = ids.mapNotNull { byId[it] }.toMutableList()
        if (rest.isEmpty()) return ids
        val out = mutableListOf(rest.removeAt((0 until rest.size).random()))
        while (rest.isNotEmpty()) {
            val prev = out.last()
            val pool = if (rest.size > 400) rest.shuffled().take(400) else rest
            val best = pool.maxBy { (if (it.artist.id == prev.artist.id) -1.0 else 0.0) + similarity(prev, it) + (if (it.id in liked) 0.1 else 0.0) + Math.random() * 0.35 }
            rest.remove(best); out += best
        }
        return out.map { it.id }
    }

    suspend fun rewind(period: String): Rewind {
        val days = mapOf("week" to 7L, "month" to 30L, "year" to 365L)[period]
        val since = days?.let { System.currentTimeMillis() - it * 86_400_000 } ?: 0L
        val byId = all().associateBy { it.id }
        val plays = store.plays()
        val firstByArtist = mutableMapOf<Int, Long>()
        for (p in plays) byId[p.trackId]?.let { firstByArtist.putIfAbsent(it.artist.id, p.at) }
        val inP = plays.filter { it.at >= since && byId.containsKey(it.trackId) }
        val clock = DoubleArray(24); val art = mutableMapOf<Int, Pair<Track, Long>>(); val trk = mutableMapOf<Int, Pair<Int, Long>>()
        var ms = 0L
        for (p in inP) {
            val t = byId.getValue(p.trackId)
            ms += p.playedMs
            clock[Instant.ofEpochMilli(p.at).atZone(ZoneId.systemDefault()).hour] += p.playedMs / 60000.0
            art[t.artist.id] = t to ((art[t.artist.id]?.second ?: 0L) + p.playedMs)
            trk[t.id] = ((trk[t.id]?.first ?: 0) + 1) to ((trk[t.id]?.second ?: 0L) + p.playedMs)
        }
        val buckets = mapOf("madrugada" to 0..5, "manha" to 6..11, "tarde" to 12..17, "noite" to 18..23)
        val type = buckets.maxByOrNull { (_, r) -> r.sumOf { clock[it] } }?.key
        val topArtists = art.values.sortedByDescending { it.second }.take(10)
        return Rewind(
            minutes = (ms / 60000).toInt(), plays = inP.size, uniqueTracks = trk.size, uniqueArtists = art.size,
            topArtists = topArtists.map { (t, m) -> Triple(t.artist.name, (m / 60000).toInt(), t.album.coverHash) },
            topTracks = trk.entries.sortedWith(compareByDescending<Map.Entry<Int, Pair<Int, Long>>> { it.value.first }.thenByDescending { it.value.second }).take(20).map { byId.getValue(it.key) },
            clock = clock.map { it.toInt() }, listenerType = if (inP.isEmpty()) null else type,
            discovered = if (since == 0L) emptyList() else art.values.filter { (firstByArtist[it.first.artist.id] ?: 0) >= since }.take(12).map { it.first.artist.name },
            jamMinutes = 0, jamSessions = 0,
        )
    }

    // ---------------------------------------------------------------- lyrics: cache → file (.lrc / embedded tags) → LRCLIB (optional)
    var onlineLyrics: Boolean
        get() = store.prefs.getBoolean("lrclib", true)
        set(v) = store.prefs.edit().putBoolean("lrclib", v).apply()

    private val lyricsMem = Lru<String, Lyrics>(64)
    private val lyricsJobs = java.util.concurrent.ConcurrentHashMap<String, Deferred<Lyrics>>()

    /** The song's lyrics; the Now Playing screen and the prefetch on track change share one lookup. */
    suspend fun lyrics(t: Track): Lyrics {
        val key = lyricsKey(t.artist.name, t.title, t.durationMs)
        lyricsMem.get(key)?.let { return it }
        val d = lyricsJobs.computeIfAbsent(key) { bg.async(start = CoroutineStart.LAZY) { loadLyrics(t, key) } }
        d.invokeOnCompletion { lyricsJobs.remove(key, d) }
        d.start()
        return d.await().also { if (it.status != "error" && it.status != "off") lyricsMem.put(key, it) }
    }
    suspend fun lyrics(id: Int): Lyrics = lyrics(track(id))
    /** Warm the lyrics of the song that just started, so the Letra tab opens instantly. */
    fun prefetchLyrics(t: Track) { bg.launch { catching { lyrics(t) } } }

    private fun loadLyrics(t: Track, key: String): Lyrics {
        // the song's own lyrics (.lrc beside it, or embedded tags) always win over anything cached from the internet
        localLyrics(t)?.let { return parseLrc(it, "arquivo") }
        val f = File(ctx.filesDir, "lyrics3/${md5(key)}.json").apply { parentFile?.mkdirs() }
        runCatching { JSONObject(f.readText()) }.getOrNull()?.let { j ->
            // a found text is kept forever; "not found" is retried after a day (LRCLIB keeps growing)
            if (!j.isNull("text")) return parseLrc(j.optString("text"), j.optString("source", "LRCLIB"))
            if (System.currentTimeMillis() - j.optLong("at") < 86_400_000L) return Lyrics(false, emptyList(), "none")
        }
        if (!onlineLyrics) return Lyrics(false, emptyList(), "off")
        val res = fetchLrclib(t)
        // network failure ≠ "no lyrics": only a real answer is cached
        if (res.failed && res.text == null) return Lyrics(false, emptyList(), "error")
        f.writeText(JSONObject().put("text", res.text ?: JSONObject.NULL).put("source", "LRCLIB").put("at", System.currentTimeMillis()).toString())
        return parseLrc(res.text, "LRCLIB")
    }

    /** Lyrics that ship with the song itself: a side-by-side .lrc file, or USLT (MP3) / LYRICS (FLAC) tags. */
    private fun localLyrics(t: Track): String? {
        val path = t.raw.optString("path").takeIf { it.isNotBlank() }
        if (path != null) runCatching {
            val lrc = File(path.substringBeforeLast('.') + ".lrc")
            if (lrc.canRead()) lrc.readText().takeIf { it.isNotBlank() }?.let { return it }
        }
        val uri = t.localUri?.takeIf { it.startsWith("content:") || it.startsWith("file:") } ?: return null
        return runCatching {
            ctx.contentResolver.openInputStream(android.net.Uri.parse(uri))?.use { EmbeddedLyrics.read(it) }
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private class LrcResult(val text: String?, val failed: Boolean)
    private fun fetchLrclib(t: Track): LrcResult {
        var failed = false
        fun get(path: String, q: Map<String, String>): String? = try {
            val url = "https://lrclib.net/api/$path".toHttpUrl().newBuilder().apply { q.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
            http.newCall(Request.Builder().url(url).header("User-Agent", "RizeTune-Local/1.2 (https://github.com/Pokeralho/RizeTune)").build()).execute().use {
                when { it.isSuccessful -> it.body.string(); it.code == 404 -> null; else -> { failed = true; null } }
            }
        } catch (e: Exception) { failed = true; null }
        fun textOf(j: JSONObject): String? = j.optString("syncedLyrics").takeIf { !j.isNull("syncedLyrics") && it.isNotBlank() }
            ?: j.optString("plainLyrics").takeIf { !j.isNull("plainLyrics") && it.isNotBlank() }
            ?: if (j.optBoolean("instrumental")) "[00:00.00]♪ (instrumental)" else null

        var artist = t.artist.name.takeUnless { it == "Artista desconhecido" }
        var title = cleanTitle(t.title)
        // files named "Artist - Title" with no tags
        if (artist == null && " - " in title) { artist = title.substringBefore(" - ").trim(); title = title.substringAfter(" - ").trim() }
        val secs = (t.durationMs / 1000).takeIf { it > 0 }
        val album = t.album.title.takeUnless { it == "Sem álbum" || it == t.title }

        if (artist != null) {
            val q = mapOf("track_name" to title, "artist_name" to artist)
            for (extra in listOfNotNull(
                buildMap { album?.let { put("album_name", it) }; secs?.let { put("duration", it.toString()) } }.takeIf { album != null },
                secs?.let { mapOf("duration" to it.toString()) },
            )) get("get", q + extra)?.let { runCatching { textOf(JSONObject(it)) }.getOrNull() }?.let { return LrcResult(it, false) }
        }
        val queries = listOfNotNull(
            artist?.let { mapOf("track_name" to title, "artist_name" to it) },
            mapOf("q" to listOfNotNull(artist, title).joinToString(" ")),
        )
        for (q in queries) {
            val arr = get("search", q)?.let { runCatching { JSONArray(it) }.getOrNull() } ?: continue
            val hits = (0 until arr.length()).map { arr.getJSONObject(it) }.filter { textOf(it) != null }
            // closest length wins (±15 s); synced lyrics preferred among equally close
            val best = hits.filter { secs == null || abs(it.optDouble("duration", 0.0) - secs) <= 15 }
                .minByOrNull { (if (secs == null) 0.0 else abs(it.optDouble("duration", 0.0) - secs)) + (if (it.isNull("syncedLyrics")) 5 else 0) }
                ?: hits.firstOrNull().takeIf { secs == null }
            best?.let { return LrcResult(textOf(it), false) }
        }
        return LrcResult(null, failed)
    }
    private fun cleanTitle(s: String): String = s
        .replace(Regex("""\s*[(\[][^)\]]*(official|video|vídeo|audio|áudio|lyric|letra|clipe|visualizer|hd|4k|remaster|ao vivo|live)[^)\]]*[)\]]""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""\s*[(\[]?\s*(feat\.?|ft\.?|featuring)\s.*$""", RegexOption.IGNORE_CASE), "")
        .trim().ifEmpty { s }

    suspend fun waveform(id: Int): FloatArray = throw ApiException(404, "sem waveform")

    // ---------------------------------------------------------------- media URIs
    fun streamUrl(id: Int, profile: String? = null) = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id.toLong()).toString()
    fun coverUrl(hash: String?, size: Int = 512) = hash?.let { if (it.startsWith("/")) "file://$it" else "content://media/external/audio/albumart/$it" }

    // ---------------------------------------------------------------- server-only features (not part of the local edition)
    suspend fun login(server: String, username: String, password: String): User = session.user!!
    fun logout() {}
    suspend fun users(): List<User> = emptyList()
    suspend fun uploads(): List<Track> = emptyList()
    suspend fun playlistImport(playlistId: Int): ImportStatus? = null
    suspend fun ingest(deezerId: Long): JSONObject = error(OFFLINE_ONLY)
    suspend fun ingestUrl(url: String): JSONObject = error(OFFLINE_ONLY)
    suspend fun override(trackId: Int, url: String): String = error(OFFLINE_ONLY)
    suspend fun blend(userId: Int): Blend = error(OFFLINE_ONLY)
    suspend fun importPlaylist(url: String, name: String?, collaborative: Boolean, mode: String = "stream"): JSONObject = error(OFFLINE_ONLY)
    suspend fun listen(deezerId: Long): Track = error(OFFLINE_ONLY)
    suspend fun listenUrl(url: String, title: String? = null, artist: String? = null, durationMs: Long? = null): Track = error(OFFLINE_ONLY)
    suspend fun syncImport(id: Int): JSONObject = error(OFFLINE_ONLY)
    suspend fun retryImport(id: Int): JSONObject = error(OFFLINE_ONLY)
    suspend fun changePassword(current: String, next: String): String = error(OFFLINE_ONLY)
    suspend fun wsTicket(): String = error(OFFLINE_ONLY)

    // ---------------------------------------------------------------- backup / wipe
    fun exportBackup(): String = store.export()
    suspend fun importBackup(json: String) = store.import(json).also { invalidate() }
    fun wipe() = store.wipe()
}

private val MARKS = Regex("\\p{Mn}+")
private val SPACES = Regex("\\s+")
fun norm(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFD).replace(MARKS, "").lowercase().trim()

private val LRC_STAMP = Regex("""\[(\d{1,3}):(\d{1,2}(?:[.:]\d{1,3})?)]""")
private val LRC_LEAD = Regex("""^(\s*\[\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?])+""")
private val LRC_OFFSET = Regex("""^\s*\[offset:\s*([+-]?\d+)\s*]\s*$""", RegexOption.IGNORE_CASE)
private val LRC_WORD = Regex("""<(\d+):(\d+(?:\.\d+)?)>\s*([^<]*)""")
private val LRC_HAS_WORDS = Regex("""<\d+:\d+""")
private val LRC_ANGLE = Regex("<[^>]*>")

/**
 * LRC / Enhanced LRC → the app's Lyrics model (plain text becomes unsynced lines).
 * Handles several stamps per line, `[mm:ss]` without fraction, `[offset:±ms]` (positive = earlier), CRLF and a BOM.
 * Only the leading time stamps are removed: brackets inside the verse ("[Refrão]") stay.
 */
fun parseLrc(text: String?, source: String? = null): Lyrics {
    val clean = text?.removePrefix("\uFEFF")
    if (clean.isNullOrBlank()) return Lyrics(false, emptyList(), "none")
    fun ms(m: String, s: String) = ((m.toInt() * 60 + s.replace(':', '.').toDouble()) * 1000).toLong()
    val lines = clean.lines()
    if (lines.none { LRC_STAMP.containsMatchIn(it) }) {
        val plain = lines.map { LyricLine(-1, it.trim(), null) }.dropWhile { it.text.isEmpty() }.dropLastWhile { it.text.isEmpty() }
        return Lyrics(false, plain, null, source)
    }
    val offset = lines.firstNotNullOfOrNull { LRC_OFFSET.find(it)?.groupValues?.get(1)?.toLongOrNull() } ?: 0L
    fun shift(t: Long) = (t - offset).coerceAtLeast(0)
    val out = mutableListOf<LyricLine>()
    for (l in lines) {
        val lead = LRC_LEAD.find(l) ?: continue
        val stamps = LRC_STAMP.findAll(lead.value).toList()
        var body = l.substring(lead.range.last + 1).trim()
        var words: List<Pair<Long, String>>? = null
        if (LRC_HAS_WORDS.containsMatchIn(body)) {
            words = LRC_WORD.findAll(body).map { shift(ms(it.groupValues[1], it.groupValues[2])) to it.groupValues[3].trim() }.filter { it.second.isNotEmpty() }.toList()
            body = body.replace(LRC_ANGLE, "").replace(SPACES, " ").trim()
        }
        for (s in stamps) out += LyricLine(shift(ms(s.groupValues[1], s.groupValues[2])), body, words?.takeIf { it.isNotEmpty() })
    }
    return Lyrics(true, out.sortedBy { it.t }, null, source)
}

/**
 * A backup is checked whole before anything is overwritten: a broken or hand-edited file would otherwise be written as is
 * and every later read of likes / playlists / history would fail (empty Home, Recap and Smart Radio until a wipe).
 */
fun validateBackup(j: JSONObject) {
    require(j.optString("app").let { it.startsWith("rizetune-local") || it.startsWith("radio-morioh-local") /* backups from before the rename */ }) { "arquivo de backup inválido" }
    try {
        j.optJSONArray("likes")?.let { a -> for (i in 0 until a.length()) a.getJSONObject(i).let { it.getInt("id"); it.getLong("at") } }
        j.optJSONArray("playlists")?.let { a ->
            for (i in 0 until a.length()) a.getJSONObject(i).let { p ->
                p.getInt("id"); p.getString("name")
                val e = p.getJSONArray("entries"); for (k in 0 until e.length()) e.getJSONObject(k).let { it.getLong("e"); it.getInt("t") }
            }
        }
        j.optJSONArray("plays")?.let { a -> for (i in 0 until a.length()) a.getJSONObject(i).let { it.getInt("t"); it.getLong("at"); it.getLong("ms") } }
    } catch (e: org.json.JSONException) { throw IllegalArgumentException("arquivo de backup corrompido", e) }
}

/** Likes, playlists and listening history — JSON in the app's private storage (never leaves the phone). */
class LocalStore(ctx: Context) {
    /** [online]: entry id → the song from the internet behind that entry (imported playlists, songs added while streaming). */
    data class Pl(val id: Int, val name: String, val createdAt: Long, val entries: List<Pair<Long, Int>>,
                  val online: Map<Long, JSONObject> = emptyMap(), val description: String? = null, val cover: String? = null)
    data class Play(val trackId: Int, val at: Long, val playedMs: Long)

    val prefs = ctx.getSharedPreferences("local", Context.MODE_PRIVATE)
    private val dir = File(ctx.filesDir, "local").apply { mkdirs() }
    private val likesF = File(dir, "likes.json"); private val plF = File(dir, "playlists.json"); private val playsF = File(dir, "plays.json")
    private val lock = Any()
    private fun read(f: File) = runCatching { JSONArray(f.readText()) }.getOrDefault(JSONArray())
    private fun write(f: File, a: JSONArray) { val tmp = File(f.path + ".tmp"); tmp.writeText(a.toString()); tmp.renameTo(f) }

    private fun readLikes() = read(likesF).let { a -> (0 until a.length()).map { a.getJSONObject(it).let { o -> o.getInt("id") to o.getLong("at") } } }
    /** Liked songs from the internet: track id → the song (so the like survives until it is downloaded). */
    suspend fun likedOnline(): Map<Int, JSONObject> = io { read(likesF).let { a -> (0 until a.length()).map { a.getJSONObject(it) }.filter { it.has("o") }.associate { it.getInt("id") to it.getJSONObject("o") } } }
    suspend fun likes(): List<Pair<Int, Long>> = io { readLikes() }
    suspend fun setLike(id: Int, on: Boolean, online: JSONObject? = null) = io {
        val a = read(likesF)
        val l = (0 until a.length()).map { a.getJSONObject(it) }.filter { it.getInt("id") != id }.toMutableList()
        if (on) l.add(0, JSONObject().put("id", id).put("at", System.currentTimeMillis()).apply { online?.let { put("o", it) } })
        write(likesF, JSONArray().apply { l.forEach { put(it) } })
    }

    suspend fun playlists(): List<Pl> = io { read(plF).let { a -> (0 until a.length()).map { a.getJSONObject(it).toPl() } } }
    private fun JSONObject.toPl(): Pl {
        val e = getJSONArray("entries").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        return Pl(getInt("id"), getString("name"), optLong("createdAt"), e.map { it.getLong("e") to it.getInt("t") },
            e.filter { it.has("o") }.associate { it.getLong("e") to it.getJSONObject("o") },
            optString("description").takeIf { it.isNotEmpty() && !isNull("description") }, optString("cover").takeIf { it.isNotEmpty() && !isNull("cover") })
    }
    private fun Pl.toJson() = JSONObject().put("id", id).put("name", name).put("createdAt", createdAt)
        .apply { description?.let { put("description", it) }; cover?.let { put("cover", it) } }
        .put("entries", JSONArray().apply { entries.forEach { put(JSONObject().put("e", it.first).put("t", it.second).apply { online[it.first]?.let { o -> put("o", o) } }) } })
    private suspend fun savePl(l: List<Pl>) = io { write(plF, JSONArray().apply { l.forEach { put(it.toJson()) } }) }
    private fun entryId(i: Int) = System.currentTimeMillis() * 1000 + i
    suspend fun createPlaylist(name: String, ids: List<Int>): Int {
        val l = playlists(); val id = (l.maxOfOrNull { it.id } ?: 0) + 1
        savePl(listOf(Pl(id, name.take(100), System.currentTimeMillis(), ids.mapIndexed { i, t -> entryId(i) to t })) + l); return id
    }
    suspend fun addToPlaylist(id: Int, ids: List<Int>, online: Map<Int, JSONObject> = emptyMap()) = savePl(playlists().map { p ->
        if (p.id != id) return@map p
        val add = ids.mapIndexed { i, t -> entryId(i) to t }
        p.copy(entries = p.entries + add, online = p.online + add.mapNotNull { (e, t) -> online[t]?.let { e to it } })
    })
    /** A playlist read from another platform: (track id, song from the internet or null when it is on the phone). */
    suspend fun createImported(name: String, description: String, cover: String?, items: List<Pair<Int, JSONObject?>>): Int {
        val l = playlists(); val id = (l.maxOfOrNull { it.id } ?: 0) + 1
        val entries = items.mapIndexed { i, (t, _) -> entryId(i) to t }
        val online = entries.zip(items).mapNotNull { (e, it) -> it.second?.let { o -> e.first to o } }.toMap()
        savePl(listOf(Pl(id, name.take(100), System.currentTimeMillis(), entries, online, description, cover)) + l); return id
    }
    /** Better metadata for imported songs (Deezer cover / album), by want key. */
    suspend fun updateOnline(id: Int, byKey: Map<String, JSONObject>) = savePl(playlists().map { p ->
        if (p.id != id) p else p.copy(online = p.online.mapValues { (_, o) -> byKey[o.optString("key")] ?: o })
    })
    suspend fun removeEntry(id: Int, e: Long) = savePl(playlists().map { if (it.id == id) it.copy(entries = it.entries.filter { x -> x.first != e }) else it })
    suspend fun renamePlaylist(id: Int, name: String) = savePl(playlists().map { if (it.id == id) it.copy(name = name.take(100)) else it })
    suspend fun deletePlaylist(id: Int) = savePl(playlists().filter { it.id != id })

    @Volatile private var playsCache: List<Play>? = null
    suspend fun plays(): List<Play> = playsCache ?: io { read(playsF).let { a -> (0 until a.length()).map { a.getJSONObject(it).let { o -> Play(o.getInt("t"), o.getLong("at"), o.getLong("ms")) } } } }.also { playsCache = it }
    suspend fun addPlays(events: JSONArray) = io {
        val a = read(playsF)
        for (i in 0 until events.length()) {
            val e = events.getJSONObject(i)
            val at = runCatching { Instant.parse(e.getString("startedAt")).toEpochMilli() }.getOrDefault(System.currentTimeMillis())
            a.put(JSONObject().put("t", e.getInt("trackId")).put("at", at).put("ms", e.optLong("playedMs")))
        }
        // keep the log bounded (~50k plays)
        val trimmed = if (a.length() > 50_000) JSONArray().apply { for (i in a.length() - 50_000 until a.length()) put(a.get(i)) } else a
        write(playsF, trimmed); playsCache = null
    }

    fun export(): String = synchronized(lock) {
        JSONObject().put("app", "rizetune-local-android").put("version", 1).put("exportedAt", Instant.now().toString())
            .put("likes", read(likesF)).put("playlists", read(plF)).put("plays", read(playsF)).toString()
    }
    suspend fun import(json: String) = io {
        val j = JSONObject(json)
        validateBackup(j)
        write(likesF, j.optJSONArray("likes") ?: JSONArray()); write(plF, j.optJSONArray("playlists") ?: JSONArray()); write(playsF, j.optJSONArray("plays") ?: JSONArray())
        playsCache = null
    }
    fun wipe() { likesF.delete(); plF.delete(); playsF.delete(); playsCache = null }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { synchronized(lock) { block() } }
}
