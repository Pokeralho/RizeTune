package com.rizetune.app.data

import com.rizetune.app.tr
import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.update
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

/** How songs are matched to lyrics (LyricMatch.kt); answers kept by older rules are asked again. */
private const val PLACED = 2 // raise it when the rules of Hear.kt or LyricCut.kt get better: every song is placed again
private const val LYRICS_RULES = 4

class ApiException(val code: Int, message: String) : Exception(message)

/** What an import made: the new playlist and how much of the original came through ([missingOf] = songs the original has, when not all came). */
data class ImportResult(val playlistId: Int, val total: Int, val existing: Int, val name: String, val source: String, val missingOf: Int, val cut: Boolean, val left: Int = 0)

/** A playlist cover picked on the phone is copied whole: past this it is refused. */
private const val MAX_COVER = 20L * 1024 * 1024
private val OFFLINE_ONLY get() = tr("Indisponível na edição local (sem servidor)", "Not available in the local edition (no server)")

/** Kept for source compatibility: the local edition is always "signed in". */
class Session(ctx: Context) {
    val user: User? get() = User(1, tr("você", "you"), false)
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

    /** The user's own YouTube (optional): history, likes and playlists for Início. */
    val youtube by lazy { YouTubeAccount(ctx, http) }
    suspend fun refreshYouTube(force: Boolean = false) {
        youtube.refresh(force) { y ->
            val id = y.url.substringAfter("v=")
            online.playlistItems("https://www.youtube.com/watch?v=$id&list=RD$id", 40)
        }
        youtube.sortOldLists()
    }
    /** The episodes of a podcast playlist, account's own or public. */
    suspend fun episodes(url: String): List<Track> {
        val mine = if (youtube.state.value == YouTubeAccount.State.IN) catching { youtube.playlist(url) }.getOrDefault(emptyList()) else emptyList()
        return mine.ifEmpty { online.playlist(url, 100, long = true).second }.map(online::episodeTrack).distinctBy { it.id }
    }
    /** A playlist of the account → a playlist on the phone (the one made last time, while it exists). */
    suspend fun openYouTubeList(ctx: Context, l: YtList): Int {
        val key = "ytlist:" + l.url.substringAfter("list=")
        val old = store.prefs.getInt(key, 0)
        if (old != 0 && store.playlists().any { it.id == old && importedByLink(it.description) }) return old
        return importLink(ctx, l.url, l.title, anyway = true, onProgress = { _, _ -> }).playlistId.also { store.prefs.edit().putInt(key, it).apply() }
    }

    init { bg.launch { File(ctx.filesDir, "lyrics2").deleteRecursively() } } // old cache, keyed by MediaStore id (ids change on rescans)

    /** WhatsApp voice notes and audio messages are hidden from the library (default on). */
    var hideWhatsApp: Boolean
        get() = store.prefs.getBoolean("hideWhatsApp", true)
        set(v) { store.prefs.edit().putBoolean("hideWhatsApp", v).apply(); invalidate() }

    /** The folders the user picked (null until they do: then [suggestedFolders] stands in). */
    var folderRules: FolderRules?
        get() = FolderRules.parse(store.prefs.getString("folders", null))
        set(v) { store.prefs.edit().apply { if (v == null) remove("folders") else putString("folders", v.toJson()) }.apply(); invalidate() }
    /** Songs per folder found by the last scan, before the folder choice: what the folder picker lists. */
    @Volatile private var folderCounts: Map<String, Int> = emptyMap()
    suspend fun folders(): Pair<Map<String, Int>, FolderRules> { all(); val c = folderCounts; return c to (folderRules ?: suggestedFolders(c.keys)) }

    // ---------------------------------------------------------------- catalog (MediaStore)
    private val mutex = Mutex()
    @Volatile private var cache: List<Track>? = null
    /** Bumped by [invalidate]: a scan that was already running when the library changed is used once, never cached. */
    private val generation = java.util.concurrent.atomic.AtomicInteger()
    fun invalidate() { generation.incrementAndGet(); cache = null }

    /** The songs. Podcasts are apart ([podcasts]): they never reach albums, artists, mixes, shuffle or the Recap. */
    private suspend fun all(): List<Track> = everything().let { l -> if (l.none { it.podcast }) l else l.filterNot { it.podcast } }
    /** Podcast episodes on the phone, newest first. */
    suspend fun podcasts(): List<Track> = everything().filter { it.podcast }.sortedByDescending { it.raw.optLong("addedAt") }
    private suspend fun everything(): List<Track> = cache ?: mutex.withLock {
        cache ?: run { val g = generation.get(); scan().also { if (g == generation.get()) cache = it } }
    }

    private suspend fun scan(): List<Track> = withContext(Dispatchers.IO) {
        val col = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val cols = mutableListOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.ARTIST_ID,
            MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.TRACK,
            MediaStore.Audio.Media.MIME_TYPE, MediaStore.Audio.Media.SIZE, MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.YEAR,
            MediaStore.Audio.Media.DATE_ADDED, "album_artist", MediaStore.Audio.Media.DATA)
        cols += MediaStore.Audio.Media.IS_PODCAST
        if (Build.VERSION.SDK_INT >= 30) { cols += MediaStore.Audio.Media.GENRE; cols += MediaStore.Audio.Media.BITRATE }
        val minMs = store.prefs.getLong("minDurationMs", 30_000)
        val out = mutableListOf<Track>()
        val overrides = runCatching { online.overrides() }.getOrDefault(emptyMap())
        var where = "(${MediaStore.Audio.Media.IS_MUSIC} != 0 OR ${MediaStore.Audio.Media.IS_PODCAST} != 0) AND ${MediaStore.Audio.Media.DURATION} >= ?"
        // WhatsApp (and WhatsApp Business) keep voice notes / received audio under …/WhatsApp/Media/… — not music
        if (hideWhatsApp) where += " AND ${MediaStore.Audio.Media.DATA} NOT LIKE '%/WhatsApp%' AND ${MediaStore.Audio.Media.DATA} NOT LIKE '%com.whatsapp%'"
        val dirCounts = HashMap<String, Int>()
        val scanned = ctx.contentResolver.query(col, cols.toTypedArray(), where, arrayOf(minMs.toString()), null)?.use { c ->
            fun idx(n: String) = c.getColumnIndex(n)
            val iGenre = idx("genre"); val iBitrate = idx("bitrate"); val iAlbumArtist = idx("album_artist"); val iPodcast = idx(MediaStore.Audio.Media.IS_PODCAST)
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val name = c.getString(10) ?: ""
                if (hideWhatsApp && whatsAppName(name)) continue
                val path = c.getString(14) ?: ""
                dirCounts.merge(dirOf(path), 1, Int::plus)
                val mime = c.getString(8) ?: ""
                val artist = c.getString(2)?.takeUnless { it.isBlank() || it == "<unknown>" } ?: NO_ARTIST.pt
                val albumArtist = if (iAlbumArtist >= 0) c.getString(iAlbumArtist)?.takeUnless { it.isBlank() } else null
                val albumId = c.getLong(5)
                val ext = name.substringAfterLast('.', "").uppercase()
                val lossless = ext in setOf("FLAC", "WAV", "ALAC", "AIFF", "AIF", "APE", "WV") || "flac" in mime || "wav" in mime
                val tagTitle = c.getString(1)?.takeUnless { it.isBlank() } ?: name.substringBeforeLast('.')
                val split = if (artist == NO_ARTIST.pt) splitTitle(tagTitle) else null // "Artist - Title.mp3" with no tags
                val raw = JSONObject().put("addedAt", c.getLong(12)).put("albumArtist", albumArtist ?: split?.first ?: artist).put("year", c.getInt(11)).put("path", path)
                split?.let { raw.put("tagTitle", tagTitle) }
                if (podcastFile(iPodcast >= 0 && c.getInt(iPodcast) != 0, path, if (iGenre >= 0) c.getString(iGenre) else null, c.getString(4), tagTitle, c.getLong(6))) raw.put("podcast", true)
                out += Track(
                    id = id.toInt(), title = split?.second ?: tagTitle,
                    trackNo = c.getInt(7).takeIf { it > 0 }?.rem(1000), durationMs = c.getLong(6),
                    artist = split?.let { ArtistRef(neg("ar:${it.first}"), it.first) } ?: ArtistRef(c.getLong(3).toInt(), artist),
                    album = AlbumRef(albumId.toInt(), c.getString(4)?.takeUnless { it.isBlank() } ?: NO_ALBUM.pt, c.getInt(11).takeIf { it > 0 }, albumId.toString()),
                    audio = AudioInfo(ext.ifEmpty { "AUDIO" }, mime, lossless, if (iBitrate >= 0) c.getInt(iBitrate).takeIf { it > 0 } else null, null, null, c.getLong(9)),
                    replayGainDb = null, bpm = null, energy = null, genre = if (iGenre >= 0) c.getString(iGenre)?.takeUnless { it.isBlank() } else null,
                    hasWaveform = false, lyrics = null, sha256 = null,
                    localUri = ContentUris.withAppendedId(col, id).toString(), fileName = name, raw = raw,
                ).let { t -> overrides[t.id]?.takeUnless { it.optBoolean("linked") }?.let { o -> applyOverride(t, o) } ?: t }
            }
        }
        // downloads whose files are gone (deleted elsewhere) leave the index; checked without the filters above
        if (scanned != null) runCatching { pruneDownloads(overrides.keys - out.map { it.id }.toSet()) }
        folderCounts = dirCounts
        // only the folders the user picked; songs downloaded by the app always show
        val rules = folderRules ?: suggestedFolders(dirCounts.keys)
        // an artist read from a file name is the same one the tagged songs have
        val known = out.filter { !it.raw.has("tagTitle") && !it.raw.optBoolean("downloaded") }.associate { norm(it.artist.name) to it.artist }
        val songs = out.map { t -> if (t.raw.has("tagTitle")) known[norm(t.artist.name)]?.let { t.copy(artist = it) } ?: t else t }
        groupAlbums(songs.filter { it.raw.optBoolean("downloaded") || folderIncluded(dirOf(it.raw.optString("path")), rules) }).sortedWith(compareBy<Track>({ norm(it.artist.name) }, { norm(it.album.title) }, { it.trackNo ?: 999 }, { norm(it.title) }))
    }

    /** An id of our own for a name Android has none for (Android's are positive). */
    private fun neg(s: String) = -((norm(s).hashCode() and 0x3fffffff) + 1)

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
    suspend fun track(id: Int) = everything().first { it.id == id }
    suspend fun albums() = toAlbums(all()).sortedWith(compareBy({ it.title == NO_ALBUM.pt }, { norm(it.artist.name) }, { it.year ?: 0 }, { norm(it.title) }))
    suspend fun recentlyAdded() = toAlbums(all()).sortedByDescending { a -> a.tracks.maxOf { it.raw.optLong("addedAt") } }
    suspend fun album(id: Int) = toAlbums(all().filter { it.album.id == id }).first()
    suspend fun artists() = all().groupBy { it.artist.id }.map { (id, ts) -> Artist(id, ts.first().artist.name, ts.map { it.album.id }.distinct().size) }.sortedBy { norm(it.name) }
    suspend fun artist(id: Int): Artist {
        val ts = all().filter { it.artist.id == id }
        return Artist(id, ts.first().artist.name, ts.map { it.album.id }.distinct().size, toAlbums(ts).sortedBy { it.year ?: 0 })
    }
    /** Somebody with songs on the phone, by name. */
    suspend fun artistNamed(credit: String): Artist? { val names = artistNames(credit); return all().firstOrNull { t -> names.any { sameName(it, t.artist.name) } }?.let { artist(it.artist.id) } }
    suspend fun search(s: String): SearchResult {
        val lib = all(); val every = everything()
        return withContext(Dispatchers.Default) {
            val words = norm(s).split(SPACES).filter { it.isNotEmpty() }
            fun hit(x: String) = norm(x).let { n -> words.all { it in n } }
            val ts = every.filter { hit("${it.title} ${it.artist.name} ${it.album.title}") }
            val artists = lib.groupBy { it.artist.id }.map { (id, ts) -> Artist(id, ts.first().artist.name, ts.map { it.album.id }.distinct().size) }
            SearchResult(ts.take(200), toAlbums(lib).filter { hit("${it.title} ${it.artist.name}") }.take(24), artists.filter { hit(it.name) }.sortedBy { norm(it.name) }.take(24))
        }
    }

    // ---------------------------------------------------------------- likes & playlists (private storage)
    /**
     * Every id a liked song can show up as: a song from the internet is liked by its want key, so the heart stays on
     * once it is downloaded (MediaStore id) and while it streams again; a file that was downloaded also covers its stream id.
     */
    suspend fun likeIds(): Set<Int> {
        val done = online.done.value
        return store.likes().flatMapTo(HashSet()) { l -> songAliases(l.id, l.key, done).first }
    }
    suspend fun likes(): List<Track> {
        val byId = everything().associateBy { it.id }
        return store.likes().mapNotNull { l -> l.online?.let { catching { trackOf(it, byId) }.getOrNull() } ?: byId[l.id] }.distinctBy { it.id }
    }
    /** Songs from the internet can be liked too: the song itself is kept with the like. Any earlier like of the same song is replaced / removed. */
    suspend fun setLike(t: Track, on: Boolean) {
        val w = if (t.id < 0) online.wantOf(t) else null
        val (ids, keys) = songAliases(t.id, w?.key, online.done.value)
        store.setLike(t.id, on, w?.let { Online.wantJson(it) }) { l -> l.id in ids || (l.key != null && l.key in keys) }
    }

    // ---------------------------------------------------------------- grades (1..6; C … SSS, or the CCG ranks)
    /** Every id a graded song can show up as (stream id, downloaded copy) → its grade. */
    suspend fun grades(): Map<Int, Int> {
        val done = online.done.value
        val out = HashMap<Int, Int>()
        for ((id, gr) in store.grades()) for (a in songAliases(id, gr.key, done).first) out[a] = gr.g
        return out
    }
    /** [grade] null takes the grade off. A song from the internet keeps itself with the grade (`o`), like a like. */
    suspend fun setGrade(t: Track, grade: Int?) {
        val w = if (t.id < 0) online.wantOf(t) else null
        val (ids, keys) = songAliases(t.id, w?.key, online.done.value)
        store.setGrade(t.id, grade, w?.let { Online.wantJson(it) }) { id, g -> id in ids || (g.key != null && g.key in keys) }
    }
    /** Graded songs with their grade: highest first, the latest graded first within a grade. */
    suspend fun gradeTracks(): List<Pair<Track, Int>> {
        val byId = everything().associateBy { it.id }
        return store.grades().entries.sortedWith(compareByDescending<Map.Entry<Int, Grade>> { it.value.g }.thenByDescending { it.value.at })
            .mapNotNull { (id, gr) -> (gr.online?.let { catching { trackOf(it, byId) }.getOrNull() } ?: byId[id])?.let { it to gr.g } }
            .distinctBy { it.first.id }
    }

    /** A saved queue entry (see SavedQueue) → the song, or null when its file is gone. */
    suspend fun queued(l: List<com.rizetune.app.playback.SavedQueue.Entry>): List<Track?> {
        val byId = if (l.any { it.id > 0 }) everything().associateBy { it.id } else emptyMap()
        return l.map { e ->
            e.online?.let { o -> catching { trackOf(o, byId) }.getOrNull()?.also { if (e.podcast) it.raw.put("podcast", true) } } ?: byId[e.id]
        }
    }

    /** An entry that came from the internet: the downloaded copy once it is on the phone, else a stream. */
    private fun trackOf(o: JSONObject, byId: Map<Int, Track>): Track {
        val w = Online.wantOf(o)
        return online.done.value[w.key]?.let { byId[it] } ?: online.streamTrack(w)
    }

    suspend fun playlists(): List<Playlist> { val byId = everything().associateBy { it.id }; return store.playlists().map { it.toModel(byId, withTracks = false) } }
    suspend fun playlist(id: Int): Playlist { val byId = everything().associateBy { it.id }; return store.playlists().first { it.id == id }.toModel(byId, withTracks = true) }
    suspend fun createPlaylist(name: String, collaborative: Boolean, trackIds: List<Int> = emptyList()): Int = store.createPlaylist(name, trackIds)
    suspend fun addToPlaylist(id: Int, trackIds: List<Int>) = store.addToPlaylist(id, trackIds)
    /** Like [addToPlaylist], for any song (from the phone or streaming). */
    suspend fun addTracksToPlaylist(id: Int, tracks: List<Track>) =
        store.addToPlaylist(id, tracks.map { it.id }, tracks.filter { it.id < 0 }.mapNotNull { t -> online.wantOf(t)?.let { t.id to Online.wantJson(it) } }.toMap())
    suspend fun createPlaylistWith(name: String, tracks: List<Track>): Int = store.createPlaylist(name, emptyList()).also { addTracksToPlaylist(it, tracks) }

    /**
     * A playlist or album from Spotify, Deezer, Apple Music or YouTube → a playlist on the phone.
     * Songs already on the phone link to the file; the rest stream on demand (⇩ keeps them).
     * A playlist that is not music throws [NotMusicException] unless [anyway].
     */
    suspend fun importLink(ctx: Context, url: String, name: String?, anyway: Boolean = false, onProgress: (Int, Int) -> Unit): ImportResult {
        val r = Links.read(ctx, http, online, url, youtube.takeIf { it.state.value == YouTubeAccount.State.IN }, onProgress)
        if (r.kind != ListKind.MUSIC && !anyway) throw NotMusicException(r.kind)
        if (r.items.isEmpty()) throw IllegalStateException(tr("playlist vazia ou privada", "the playlist is empty or private"))
        val mine = HashMap<String, Int>()
        for (t in all()) mine.putIfAbsent(importKey(t.artist.name, t.title), t.id)
        var existing = 0
        // the song is kept even when it is on the phone: if that file goes away the entry streams instead of vanishing
        val items = r.items.map { w ->
            (mine[importKey(w.artist, w.title)]?.also { existing++ } ?: streamTrackId(w.key)) to Online.wantJson(w)
        }
        val id = store.createImported(name?.takeIf { it.isNotBlank() } ?: r.title, importedFrom(r.source), r.cover, items)
        // covers / albums for Spotify and YouTube songs come from the Deezer catalog, in the background
        val need = r.items.filter { it.deezerId == null && (it.cover == null || it.cover.contains("ytimg")) }
        if (need.isNotEmpty()) bg.launch {
            // best effort: a bad answer from Deezer must never take the app down
            catching {
                val better = HashMap<String, JSONObject>()
                suspend fun flush() { if (better.isNotEmpty()) { store.updateOnline(id, HashMap(better)); better.clear(); playlistChanged.tryEmit(id) } }
                for (w in need) {
                    catching { Links.enrich(http, w) }.getOrNull()?.let { better[w.key] = Online.wantJson(it) }
                    if (better.size >= 15) flush()
                }
                flush()
            }.onFailure { android.util.Log.w("RizeTune", "import: enrichment stopped", it) }
        }
        return ImportResult(id, r.items.size, existing, name?.takeIf { it.isNotBlank() } ?: r.title, r.source, r.missingOf, r.cut, r.left)
    }
    private fun importKey(artist: String, title: String) = norm(artist).split(' ')[0] + "|" + norm(title)
    /** A playlist's songs got better metadata in the background (import enrichment). */
    val playlistChanged = kotlinx.coroutines.flow.MutableSharedFlow<Int>(extraBufferCapacity = 4)
    suspend fun removeFromPlaylist(id: Int, entryId: Long) = store.removeEntry(id, entryId)
    suspend fun deletePlaylist(id: Int) { store.deletePlaylist(id)?.let { dropCover(it) } }
    /** "Editar": name, description and colour ("#RRGGBB", "" = none). */
    suspend fun updatePlaylist(id: Int, name: String, description: String, color: String) = store.editPlaylist(id, name, description, color)
    /** "Ordenar" ([PL_SORTS] keys): applies a new stored order. */
    suspend fun sortPlaylist(id: Int, by: String) {
        val order = sortedEntryIds(playlist(id).tracks, by) ?: throw IllegalArgumentException(tr("ordem desconhecida", "unknown order"))
        store.reorder(id, order)
    }

    // a playlist's own cover: a copy of the picked picture in the app's storage (the original may be moved or deleted)
    private val coversDir get() = File(ctx.filesDir, "covers")
    private fun ownCover(path: String?) = isOwnCover(path, coversDir)
    private suspend fun dropCover(path: String?) { if (ownCover(path)) withContext(Dispatchers.IO) { if (ownCover(path)) File(path!!).canonicalFile.delete() } }
    suspend fun setPlaylistCover(id: Int, uri: android.net.Uri) {
        val f = withContext(Dispatchers.IO) {
            val f = File(coversDir.apply { mkdirs() }, "pl$id-${System.currentTimeMillis()}")
            try {
                val input = ctx.contentResolver.openInputStream(uri) ?: throw IllegalStateException(tr("não deu para abrir a imagem", "couldn't open the image"))
                input.use { i -> f.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024); var n = 0L
                    while (true) { val r = i.read(buf); if (r < 0) break; n += r; if (n > MAX_COVER) throw IllegalStateException(tr("imagem grande demais", "image too large")); o.write(buf, 0, r) }
                } }
            } catch (e: Throwable) { f.delete(); throw e }
            f
        }
        // once saved, the swap finishes even if the screen goes away: the new picture is only deleted when saving it failed
        withContext(NonCancellable) {
            val old = try { store.setCover(id, f.absolutePath) } catch (e: Throwable) { withContext(Dispatchers.IO) { f.delete() }; throw e }
            dropCover(old)
        }
    }
    /** Back to the songs' covers. */
    suspend fun removePlaylistCover(id: Int) = withContext(NonCancellable) { dropCover(store.setCover(id, null)) }
    /** Pictures no playlist names any more (a restored backup, a wipe); one written in the last minute may be a cover being saved. */
    private suspend fun pruneCovers() {
        val keep = store.playlists().mapNotNull { c -> c.cover?.takeIf { ownCover(it) }?.let { runCatching { File(it).canonicalPath }.getOrNull() } }.toSet()
        withContext(Dispatchers.IO) {
            val recent = System.currentTimeMillis() - 60_000
            coversDir.listFiles()?.forEach { if (it.lastModified() < recent && it.canonicalPath !in keep) it.delete() }
        }
    }

    private fun LocalStore.Pl.toModel(byId: Map<Int, Track>, withTracks: Boolean): Playlist {
        val ts = entries.mapNotNull { (eid, tid) -> (byId[tid] ?: online[eid]?.let { catching { trackOf(it, byId) }.getOrNull() })?.copy(entryId = eid) }
        // a picture of its own from a backup made on another phone is not here: the songs' covers show instead
        val own = ownCover(cover)
        val shown = when {
            cover == null -> null
            cover.startsWith("/") -> cover.takeIf { own && File(it).exists() }?.let { "file://$it" }
            else -> cover
        }
        return Playlist(id, name, description, false, ME, true, true, ts.size, mosaicCovers(ts), if (withTracks) ts else emptyList(),
            shown, customCover = own && shown != null, color = color)
    }

    // ---------------------------------------------------------------- listening history → recent, Smart Radio, Rize Recap
    /** Bumped when the history changes (a play logged, a backup restored, a wipe): Início recomputes its shelves. */
    val playsVersion = MutableStateFlow(0)
    suspend fun postEvents(events: JSONArray) { store.addPlays(events); playsVersion.update { it + 1 } }
    /** Writes the history kept in memory now (the app went to the background, playback stopped). */
    fun flushHistory() = store.flushPlaysSoon()
    /** Início's shelves (see [buildHome]), computed off the main thread from the library, history, likes and grades. */
    suspend fun home(): HomeFeed {
        val lib = all(); val plays = store.plays(); val likes = likeIds(); val grades = grades()
        return withContext(Dispatchers.Default) {
            val job = coroutineContext
            buildHome(lib, plays, likes, grades, System.currentTimeMillis(), check = { job.ensureActive() })
        }
    }
    suspend fun recent(): List<Track> {
        val byId = all().associateBy { it.id }
        val seen = LinkedHashSet<Int>()
        for (p in store.plays().asReversed()) { if (seen.size >= 8) break; if (byId.containsKey(p.trackId)) seen += p.trackId }
        return seen.mapNotNull { byId[it] }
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
    /** Smart Shuffle: each next track resembles the previous one, never the same artist twice in a row (songs from the internet stay in). */
    suspend fun smartShuffle(ids: List<Int>): List<Int> {
        val byId = all().associateBy { it.id }; val liked = likeIds()
        return withContext(Dispatchers.Default) { smartOrder(ids, byId, liked) }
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
        if (t.podcast) return Lyrics(false, emptyList(), "talk")   // nobody sings: nothing to look for
        val key = lyricsKey(t.artist.name, t.title, t.durationMs)
        lyricsMem.get(key)?.let { return it }
        val d = lyricsJobs.computeIfAbsent(key) { bg.async(start = CoroutineStart.LAZY) { loadLyrics(t, key) } }
        d.invokeOnCompletion { lyricsJobs.remove(key, d) }
        d.start()
        return d.await().also { if (it.status != "error" && it.status != "off") lyricsMem.put(key, it) }
    }
    suspend fun lyrics(id: Int): Lyrics = lyrics(track(id))
    /** Warm the lyrics of the song that just started, so the Letra tab opens instantly, and put them on its time; then those of the [next] one. */
    fun prefetchLyrics(t: Track, next: Track? = null) {
        val before = placing; if (placingId != t.id) before?.cancel() // else it is already being done: that work goes on
        placing = bg.launch {
            before?.join()
            for (x in listOfNotNull(t, next)) { placingId = x.id; catching { lyrics(x).let { if (it.lines.isNotEmpty() || it.status == "video") followSound(x, now = x === t) } } }
        }
    }
    @Volatile private var placing: Job? = null
    @Volatile private var placingId: Int? = null
    private val ear by lazy { Ear(ctx) }

    /**
     * Timed lyrics were made for somebody else's copy of the song. Two witnesses put them in place: a video's captions know
     * the words (LyricCut.kt: scenes and intros), the sound itself knows the moment (Hear.kt). Done once per song; when
     * neither can tell, the lyrics stay as they are.
     */
    private suspend fun followSound(t: Track, now: Boolean) {
        val key = lyricsKey(t.artist.name, t.title, t.durationMs); val file = lyricsFile(key)
        fun kept() = runCatching { JSONObject(file.readText()) }.getOrNull()?.takeIf { !it.isNull("text") }
        val k = kept() ?: return captionLyrics(t, key)
        if (k.optInt("placed") == PLACED || localLyrics(t) != null || t.raw.optBoolean("podcast")) return
        if (t.durationMs > Ear.LONGEST * 1000L) return
        if (t.remote && k.has("cut") && online.metered()) return // the captions did what they can; the sound waits for Wi-Fi
        val job = kotlinx.coroutines.currentCoroutineContext(); val alive = { job.ensureActive() }
        val cues = if (t.remote) online.captions(t)?.let(::captionCues) else null
        if (t.remote && now) delay(5000) // the song that starts gets the network first
        val heard = catching {
            if (t.remote) online.withSound(t) { f -> ear.hear(alive) { it.setDataSource(f.path) } }
            else (t.localUri ?: streamUrl(t.id)).let { u -> ear.hear(alive) { it.setDataSource(ctx, android.net.Uri.parse(u), null) } }
        }.onFailure { alive(); android.util.Log.w("RizeTune", "the lyrics stay where they are: ${it.javaClass.simpleName}") }.getOrNull()
        if (cues == null && heard == null) return // no answer: asked again another time
        fun placeOnce(text: String, own: Double): Placed? {
            val l = parseLrc(text); val told = cues?.takeIf { it.isNotEmpty() }
            if (!l.synced) return told?.let { timesOf(l.lines, it) }?.let { Placed(emptyList(), 98f, toLrc(it)) }
            val said = told?.let { cutOf(l.lines, it) }
            val p = heard?.let { placeLyrics(it, l.lines, own) }
            if (told == null) return p
            if (said == null || said.size > 1) { // in stretches, or sung at another pace: line by line
                val steps = said?.let { s -> heard?.let { placeLyrics(it, l.lines, said = s) }?.steps ?: s }
                val each = if (said == null) followOf(l.lines, told) ?: timesOf(l.lines, told) ?: return p else null
                if (!worth(fitOf(applyCut(l.lines, p?.steps.orEmpty()), told), fitOf(each ?: applyCut(l.lines, steps!!), told), each != null)) return Placed(p?.steps.orEmpty(), 99f)
                return if (each != null) Placed(emptyList(), 99f, toLrc(each)) else Placed(steps!!, 99f)
            }
            if (p == null) return Placed(said, 99f)
            return Placed(if (kotlin.math.abs((p.steps.firstOrNull()?.by ?: 0) - (said.firstOrNull()?.by ?: 0)) < 1500) p.steps else said, 99f)
        }
        fun place(text: String, own: Double): Placed? { // with what the video sings twice
            val p = placeOnce(text, own) ?: return null
            val more = cues?.takeIf { it.isNotEmpty() }?.let { againOf(applyCut(parseLrc(p.text ?: text).lines, p.steps), it) } ?: return p
            return Placed(emptyList(), p.lead, toLrc(more))
        }
        var text = k.getString("text"); var best = place(text, k.optDouble("made", 0.0))
        best?.text?.let { text = it }
        if ((best == null || best.lead == 98f) && !k.optBoolean("picked") && onlineLyrics) { // these don't fit, or have no times: another timed version may
            val lrc = Lrclib(); val artist = t.artist.name.takeUnless { it == NO_ARTIST.pt }
            for (v in findTimed(t.title, artist, heard?.secs ?: (t.durationMs / 1000.0).takeIf { it > 0 }) { lrc.get("search", it) })
                place(v.text, v.secs)?.takeIf { it.lead > (best?.lead ?: 0f) }?.let { best = it; text = it.text ?: v.text }
            if (lrc.failed && best == null) return
        }
        val saved = kept()?.takeIf { it.getString("text") == k.getString("text") } ?: return // the user picked others meanwhile
        val before = saved.optJSONArray("cut")?.toString() ?: "[]"; val steps = JSONArray(best?.steps.orEmpty().map { JSONArray(listOf(it.from, it.by)) })
        val same = text == k.getString("text") && steps.toString() == before
        file.writeText(saved.put("text", text).put("cut", steps).put("placed", if (!t.remote || (heard != null && cues != null)) PLACED else 0).toString())
        if (same) return
        if (com.rizetune.app.ui.LyricTime.times.own(t.id) != 0L) withContext(Dispatchers.Main) { com.rizetune.app.ui.LyricTime.set(t.id, 0) } // corrected by hand before: that was for the old times
        lyricsMem.remove(key); lyricsPicked.value++
    }

    /** Nobody has these lyrics: the video's captions are the words, on their own time. */
    private suspend fun captionLyrics(t: Track, key: String) {
        val file = lyricsFile(key); fun kept() = runCatching { JSONObject(file.readText()) }.getOrNull()?.takeIf { it.isNull("text") }
        val k = kept() ?: return
        if (!t.remote || k.optBoolean("noCap") || localLyrics(t) != null) return
        val cap = online.captions(t); val text = cap?.let(::captionLrc)
        if (cap != null && kept() != null) file.writeText((if (text == null) k.put("noCap", true) else k.put("text", text).put("at", System.currentTimeMillis())
            .put("source", if (cap.written.isNotEmpty()) LYRICS_VIDEO else LYRICS_HEARD).put("cut", JSONArray()).put("placed", PLACED)).toString())
        if (cap == null) lyricsMem.put(key, Lyrics(false, emptyList(), "none")) else lyricsMem.remove(key) // no answer: asked again another time
        lyricsPicked.value++
    }

    /** Goes up when the user picks lyrics by hand, or the video put them in place: whoever shows them asks again. */
    val lyricsPicked = MutableStateFlow(0)

    private fun lyricsFile(key: String) = File(ctx.filesDir, "lyrics3/${md5(key)}.json").apply { parentFile?.mkdirs() }
    private fun saveLyrics(key: String, text: String?, picked: Boolean = false, made: Double = 0.0) = lyricsFile(key).writeText(JSONObject().put("text", text ?: JSONObject.NULL).put("source", "LRCLIB")
        .put("at", System.currentTimeMillis()).put("v", LYRICS_RULES).put("picked", picked).put("made", made).toString())

    private fun loadLyrics(t: Track, key: String): Lyrics {
        val kept = runCatching { JSONObject(lyricsFile(key).readText()) }.getOrNull()
        val old = kept?.takeIf { !it.isNull("text") }?.let { k ->
            val cut = k.optJSONArray("cut")?.let { a -> List(a.length()) { i -> a.getJSONArray(i).let { CutStep(it.getLong(0), it.getLong(1)) } } }.orEmpty()
            parseLrc(k.optString("text"), k.optString("source", "LRCLIB")).let { l -> l.copy(lines = applyCut(l.lines, cut)) }
        }
        if (kept?.optBoolean("picked") == true && old != null) return old
        // the song's own lyrics (.lrc beside it, or embedded tags) always win over anything cached from the internet
        localLyrics(t)?.let { return parseLrc(it, LYRICS_FILE) }
        // timed lyrics stay; plain ones may get their times later, missing ones may appear (LRCLIB keeps growing)
        val age = System.currentTimeMillis() - (kept?.optLong("at") ?: 0); val caption = old?.source == LYRICS_VIDEO || old?.source == LYRICS_HEARD
        if ((kept?.optInt("v") == LYRICS_RULES || (kept?.optInt("v") ?: 0) >= 2 && old != null) && (old?.synced == true && !caption || age < (if (old != null) 7 else 1) * 86_400_000L)) return old ?: Lyrics(false, emptyList(), if (t.remote && kept?.optBoolean("noCap") != true) "video" else "none")
        if (!onlineLyrics) return old ?: Lyrics(false, emptyList(), "off")
        val lrc = Lrclib(); val album = t.album.title.takeUnless { it == NO_ALBUM.pt || it == t.title }
        val secs = (t.durationMs / 1000).takeIf { it > 0 }
        val found = findLyrics(t.title, t.artist.name.takeUnless { it == NO_ARTIST.pt }, secs?.toDouble(), exact = { n ->
            val q = mapOf("track_name" to n.title, "artist_name" to n.artist.orEmpty(), "duration" to secs.toString())
            album?.let { lrc.get("get", q + ("album_name" to it)) }?.takeIf { l -> l.any { it.synced != null } } ?: lrc.get("get", q)
        }, search = { lrc.get("search", it) })
        // network failure ≠ "no lyrics": only a real answer is cached
        if (found == null && lrc.failed) return old ?: Lyrics(false, emptyList(), "error")
        if (found == null && kept != null && old != null) { // asked again, nothing new: what was here stays as it was
            lyricsFile(key).writeText(kept.put("at", System.currentTimeMillis()).put("v", LYRICS_RULES).toString()); return old
        }
        saveLyrics(key, found?.text, made = found?.secs ?: 0.0)
        return if (found == null && t.remote) Lyrics(false, emptyList(), "video") else parseLrc(found?.text, "LRCLIB") // not there: the video may say it itself
    }

    /** What LRCLIB has for the words the user typed. */
    suspend fun searchLyrics(t: Track, q: String): List<LyricChoice> = withContext(Dispatchers.IO) {
        val lrc = Lrclib(); val hits = searchTyped(q, t.title, t.artist.name.takeUnless { it == NO_ARTIST.pt }) { lrc.get("search", it) }
        if (hits.isEmpty() && lrc.failed) throw ApiException(503, tr("Sem conexão para buscar a letra", "No connection to look for the lyrics"))
        lyricChoices(hits, t.durationMs / 1000.0)
    }
    /** The user's choice stays with the song. */
    suspend fun pickLyrics(t: Track, text: String) {
        val key = lyricsKey(t.artist.name, t.title, t.durationMs)
        withContext(Dispatchers.IO) { saveLyrics(key, text, picked = true) }
        lyricsMem.remove(key); lyricsPicked.value++; prefetchLyrics(t)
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

    // ---------------------------------------------------------------- ReplayGain: read from the file's own tags, once per song
    private val gains = java.util.concurrent.ConcurrentHashMap<String, Double>()
    private fun gainKey(t: Track) = t.localUri ?: "id:${t.id}"
    /** The song's REPLAYGAIN_TRACK_GAIN if already read ([Double.NaN]: read, the file has none; null: not read yet). */
    fun knownGain(t: Track): Double? = t.replayGainDb ?: gains[gainKey(t)]
    /** Reads the gain from the file (ID3 TXXX, FLAC Vorbis comment, MP4 freeform atom); songs from the internet have none. */
    suspend fun replayGain(t: Track): Double? {
        t.replayGainDb?.let { return it }
        gains[gainKey(t)]?.let { return it.takeUnless { g -> g.isNaN() } }
        val uri = t.localUri?.takeIf { it.startsWith("content:") || it.startsWith("file:") } ?: return null
        // only "the file has no gain" is remembered: a file that could not be read (busy, gone, no access) is tried again
        var known = true
        val g = withContext(Dispatchers.IO) {
            try { ctx.contentResolver.openInputStream(android.net.Uri.parse(uri))?.use { EmbeddedLyrics.replayGain(it) } ?: run { known = false; null } }
            catch (e: java.io.IOException) { known = false; null }
            catch (e: SecurityException) { known = false; null }
            catch (e: RuntimeException) { null } // a broken tag: read, nothing usable
        }
        if (known) gains[gainKey(t)] = g ?: Double.NaN
        return g
    }

    private val lrcTurn = Any()
    /** LRCLIB for one lookup. [failed] tells "no answer" (network, too many requests) from "no such lyrics". */
    private inner class Lrclib {
        var failed = false
        /** One question at a time: LRCLIB refuses who asks too much at once. A refused one waits and asks again. */
        fun get(path: String, q: Map<String, String>): List<LyricHit> = synchronized(lrcTurn) {
            for (n in 1..3) { wait = 0; val l = ask(path, q, n); if (wait == 0L) return l; Thread.sleep(wait) }
            wait = 0; ask(path, q, 4)
        }
        private var wait = 0L
        private fun ask(path: String, q: Map<String, String>, n: Int): List<LyricHit> = try {
            val url = "https://lrclib.net/api/$path".toHttpUrl().newBuilder().apply { q.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
            http.newCall(Request.Builder().url(url).header("User-Agent", "RizeTune-Local/1.2 (https://github.com/Pokeralho/RizeTune)").build()).execute().use {
                if (it.code == 429 && n < 4) { wait = (it.header("retry-after")?.toLongOrNull() ?: (2L * n)).coerceIn(1, 10) * 1000; return emptyList() }
                if (!it.isSuccessful) { if (it.code != 404) failed = true; return emptyList() }
                val body = it.body.string()
                if (path == "get") listOf(hit(JSONObject(body))) else JSONArray(body).map(::hit)
            }
        } catch (e: Exception) { failed = true; emptyList() }
        private fun hit(j: JSONObject): LyricHit {
            fun s(k: String) = if (j.isNull(k)) null else j.optString(k).takeIf { it.isNotBlank() }
            return LyricHit(s("trackName") ?: s("name").orEmpty(), s("artistName").orEmpty(), j.optDouble("duration", 0.0).takeUnless { it.isNaN() } ?: 0.0, s("syncedLyrics"), s("plainLyrics"), s("albumName").orEmpty(), j.optBoolean("instrumental"))
        }
    }

    suspend fun waveform(id: Int): FloatArray = throw ApiException(404, tr("sem waveform", "no waveform"))

    // ---------------------------------------------------------------- media URIs
    fun streamUrl(id: Int, profile: String? = null) = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id.toLong()).toString()
    fun coverUrl(hash: String?, size: Int = 512): String? = hash?.let {
        when {
            it.startsWith("t:") -> coverIds(it)?.let { ids -> "rtart://art/" + ids.joinToString(".") } // the songs' own pictures ([TrackArtFetcher])
            it.startsWith("/") -> "file://$it"
            "://" in it -> it
            else -> "content://media/external/audio/albumart/$it" // saved by an older version
        }
    }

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
    /** Likes, grades, playlists, history and the downloads index (clean tags of downloaded songs, songs linked to files). */
    suspend fun exportBackup(): String {
        val index = JSONObject().apply { for (t in everything()) if (t.id > 0) put(t.id.toString(), songKey(t.artist.name, t.title)) }
        return withContext(Dispatchers.IO) { store.export(online.exportIndex(), index) }
    }
    /**
     * Songs are matched to this phone's library by artist + title when the backup names them (see [remapBackup]).
     * Refused when the library is empty and the backup has songs on files, and ([RestoreMismatch]) when most of them
     * would be left out, unless [force]. The current files are copied aside (.restore.bak) before they are replaced.
     */
    suspend fun importBackup(json: String, force: Boolean = false) {
        val j = JSONObject(json)
        validateBackup(j)
        val lib = all()
        // a backup from before artists were read from file names knows those songs by the whole name
        val names = j.optJSONObject("index")?.let { ix -> ix.keys().asSequence().mapTo(HashSet()) { k -> ix.optString(k) } }.orEmpty()
        val here = LinkedHashMap<Int, String>().apply { for (t in lib) if (t.id > 0) {
            val whole = t.raw.optString("tagTitle").takeIf { it.isNotEmpty() }?.let { songKey(NO_ARTIST.pt, it) }
            put(t.id, whole?.takeIf { it in names } ?: songKey(t.artist.name, t.title))
        } }
        val (kept, total) = withContext(Dispatchers.Default) { backupCoverage(j, here) }
        if (lib.isEmpty() && total > 0) throw IllegalStateException(tr("libere o acesso às músicas antes de restaurar", "allow access to your music before restoring"))
        if (!force && kept * 2 < total) throw RestoreMismatch(kept, total)
        val remapped = withContext(Dispatchers.Default) { sanitizeBackupCovers(remapBackup(j, here), coversDir) }
        val downloads = store.import(remapped)
        // backups from before the downloads index was included simply leave it as it is
        downloads?.let { d -> withContext(Dispatchers.IO) { online.mergeIndex(restorableDownloads(d)) } }
        catching { pruneCovers() }
        invalidate(); playsVersion.update { it + 1 }
    }
    suspend fun wipe() {
        withContext(Dispatchers.IO) { store.wipe(); coversDir.deleteRecursively(); youtube.signOut() }
        playsVersion.update { it + 1 }
    }

    /**
     * Downloads-index entries whose MediaStore id is, on this phone, still the same file (same name or same artist + title).
     * On another phone the ids belong to other songs: those entries would put wrong tags on them.
     */
    private fun restorableDownloads(d: JSONObject): Map<Int, JSONObject> {
        val wanted = d.keys().asSequence().mapNotNull { k -> k.toIntOrNull()?.let { id -> d.optJSONObject(k)?.let { id to it } } }.toMap()
        val out = HashMap<Int, JSONObject>()
        for (chunk in wanted.keys.chunked(500)) {
            ctx.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.TITLE),
                "${MediaStore.Audio.Media._ID} IN (${chunk.joinToString(",")})", null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getInt(0); val o = wanted[id] ?: continue
                    val artist = o.optString("artist"); val title = o.optString("title")
                    if (artist.isEmpty() && title.isEmpty()) continue
                    val base = safeFileName(artist, title, "x").removeSuffix(".x")
                    val same = (c.getString(1) ?: "").startsWith(base) || dedupeKey(c.getString(2) ?: "", c.getString(3) ?: "") == dedupeKey(artist, title)
                    if (same) out[id] = o
                }
            }
        }
        return out
    }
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
 * A second line with the same stamp is a translation (as on the web): it goes under the first one instead of
 * becoming a verse of its own; a blank repeat of a stamp, or the same text again at the same stamp, is dropped.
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
    // stable sort: lines with the same stamp keep the file's order (original first, then its translation)
    val merged = mutableListOf<LyricLine>()
    for (l in out.sortedBy { it.t }) {
        val prev = merged.lastOrNull()
        when {
            prev == null || prev.t != l.t -> merged += l
            l.text == prev.text || l.text == prev.translation -> {}   // the same line twice (a doubled file), not a translation
            l.text.isNotEmpty() && prev.text.isNotEmpty() && prev.translation == null -> merged[merged.size - 1] = prev.copy(translation = l.text)
            l.text.isEmpty() -> {}
            else -> merged += l
        }
    }
    return Lyrics(true, merged, null, source)
}

/**
 * A backup is checked whole before anything is overwritten: a broken or hand-edited file would otherwise be written as is
 * and every later read of likes / playlists / history would fail (empty Home, Recap and Smart Radio until a wipe).
 */
fun validateBackup(j: JSONObject) {
    require(j.optString("app").let { it.startsWith("rizetune-local") || it.startsWith("radio-morioh-local") /* backups from before the rename */ }) { tr("arquivo de backup inválido", "invalid backup file") }
    fun song(o: JSONObject) { if (o.has("o")) o.getJSONObject("o").getString("key") }
    try {
        j.optJSONArray("likes")?.let { a -> for (i in 0 until a.length()) a.getJSONObject(i).let { it.getInt("id"); it.getLong("at"); song(it) } }
        j.optJSONArray("playlists")?.let { a ->
            for (i in 0 until a.length()) a.getJSONObject(i).let { p ->
                p.getInt("id"); p.getString("name")
                // colour: "#RRGGBB" or null (web Local playlists too); an unknown string reads as none
                if (p.has("color") && !p.isNull("color") && p.get("color") !is String) throw org.json.JSONException(tr("cor ${p.opt("color")}", "color ${p.opt("color")}"))
                val e = p.getJSONArray("entries"); for (k in 0 until e.length()) e.getJSONObject(k).let { it.getLong("e"); it.getInt("t"); song(it) }
            }
        }
        j.optJSONArray("plays")?.let { a -> for (i in 0 until a.length()) parsePlay(a.getJSONObject(i)) }
        if (j.has("downloads")) j.getJSONObject("downloads").let { d ->
            for (k in d.keys()) { if (k.toIntOrNull() == null) throw org.json.JSONException("id $k"); d.getJSONObject(k) }
        }
        // grades: { id: { g, at, o? } } (also in web backups); null = the backup has none
        if (j.has("grades") && !j.isNull("grades")) j.getJSONObject("grades").let { d ->
            for (k in d.keys()) {
                if (k.toIntOrNull() == null) throw org.json.JSONException("id $k")
                d.getJSONObject(k).let { if (it.getInt("g") !in 1..MAX_GRADE) throw org.json.JSONException(tr("nota ${it.opt("g")}", "rating ${it.opt("g")}")); it.getLong("at"); song(it) }
            }
        }
        // id → "artist|title" (how another device finds the same song)
        if (j.has("index") && !j.isNull("index")) j.getJSONObject("index").let { d ->
            for (k in d.keys()) { if (k.toIntOrNull() == null) throw org.json.JSONException("id $k"); d.getString(k) }
        }
    } catch (e: org.json.JSONException) { throw IllegalArgumentException(tr("arquivo de backup corrompido", "corrupted backup file"), e) }
}

/** A play is on disk at most this long after it was logged (also written when the app leaves the screen). */
private const val PLAYS_FLUSH_MS = 3_000L

/** Likes, playlists and listening history — JSON in the app's private storage (never leaves the phone). */
class LocalStore(ctx: Context) {
    /** [online]: entry id → the song from the internet behind that entry (imported playlists, songs added while streaming). */
    /** [cover]: an imported playlist's picture (URL) or one picked on the phone (a file in the app's storage); [color]: "#RRGGBB". */
    data class Pl(val id: Int, val name: String, val createdAt: Long, val entries: List<Pair<Long, Int>>,
                  val online: Map<Long, JSONObject> = emptyMap(), val description: String? = null, val cover: String? = null, val color: String? = null)
    /** [done]: heard to the end; [skip]: skipped early (both false in plays from before they were kept). */
    data class Play(val trackId: Int, val at: Long, val playedMs: Long, val done: Boolean = false, val skip: Boolean = false)
    /** [online]: a liked song from the internet (its want), so the like survives until — and after — it is downloaded. */
    data class Like(val id: Int, val at: Long, val online: JSONObject?) {
        val key: String? get() = online?.optString("key")?.ifEmpty { null }
    }

    val prefs = ctx.getSharedPreferences("local", Context.MODE_PRIVATE)
    private val dir = File(ctx.filesDir, "local").apply { mkdirs() }
    private val likesF = File(dir, "likes.json"); private val plF = File(dir, "playlists.json"); private val playsF = File(dir, "plays.json")
    private val gradesF = File(dir, "grades.json")
    private val lock = Any()
    // a read error throws (nothing is overwritten); a corrupt file is copied aside before the next write replaces it
    private fun read(f: File) = readArrayFile(f)
    private fun write(f: File, a: JSONArray) = writeAtomic(f, a.toString())

    private fun JSONObject.toLike() = Like(getInt("id"), getLong("at"), optJSONObject("o"))
    private fun Like.toJson() = JSONObject().put("id", id).put("at", at).apply { online?.let { put("o", it) } }
    private fun readLikes() = read(likesF).parseEach { it.toLike() }
    suspend fun likes(): List<Like> = io { readLikes() }
    /** Removes every like [same] matches (one song can have several ids), then adds this one when [on]. */
    suspend fun setLike(id: Int, on: Boolean, online: JSONObject? = null, same: (Like) -> Boolean = { it.id == id }) = io {
        val (old, l) = readLikes().partition { it.id == id || same(it) }.let { (a, b) -> a to b.toMutableList() }
        // re-liking the downloaded copy keeps the song itself, so the like streams again if the file goes away
        if (on) l.add(0, Like(id, System.currentTimeMillis(), online ?: old.firstNotNullOfOrNull { it.online }))
        write(likesF, JSONArray().apply { l.forEach { put(it.toJson()) } })
    }

    private fun readGrades() = parseGrades(readObjectFile(gradesF))
    suspend fun grades(): Map<Int, Grade> = io { readGrades() }
    /** Removes every grade [same] matches (one song can have several ids), then grades [id] with [g] (null = none). */
    suspend fun setGrade(id: Int, g: Int?, online: JSONObject? = null, same: (Int, Grade) -> Boolean = { k, _ -> k == id }) = io {
        writeAtomic(gradesF, gradesJson(withGrade(readGrades(), id, g, online, System.currentTimeMillis(), same)).toString())
    }

    private fun readPl() = read(plF).parseEach(::parsePl)
    suspend fun playlists(): List<Pl> = io { readPl() }
    private fun Pl.toJson() = plJson(this)
    /** Read, change and write the playlists under one lock: a background update (import enrichment) can't undo an edit made meanwhile. */
    private suspend fun mutatePl(change: (List<Pl>) -> List<Pl>) = io { write(plF, JSONArray().apply { change(readPl()).forEach { put(it.toJson()) } }) }
    private var lastEntry = 0L
    /** Entry ids: time-based, strictly increasing (two adds in the same millisecond never collide). Called under the lock. */
    private fun entryIds(n: Int): List<Long> = List(n) { maxOf(System.currentTimeMillis() * 1000, lastEntry + 1).also { lastEntry = it } }
    suspend fun createPlaylist(name: String, ids: List<Int>): Int = createImported(name, null, null, ids.map { it to null })
    suspend fun addToPlaylist(id: Int, ids: List<Int>, online: Map<Int, JSONObject> = emptyMap()) = mutatePl { l ->
        l.map { p ->
            if (p.id != id) return@map p
            val add = entryIds(ids.size).zip(ids)
            p.copy(entries = p.entries + add, online = p.online + add.mapNotNull { (e, t) -> online[t]?.let { e to it } })
        }
    }
    /** A playlist read from another platform: (track id, song from the internet or null when it is only a file on the phone). */
    suspend fun createImported(name: String, description: String?, cover: String?, items: List<Pair<Int, JSONObject?>>): Int {
        var id = 0
        mutatePl { l ->
            id = (l.maxOfOrNull { it.id } ?: 0) + 1
            val entries = entryIds(items.size).zip(items.map { it.first })
            val online = entries.zip(items).mapNotNull { (e, it) -> it.second?.let { o -> e.first to o } }.toMap()
            listOf(Pl(id, name.take(100), System.currentTimeMillis(), entries, online, description, cover)) + l
        }
        return id
    }
    /** Better metadata for imported songs (Deezer cover / album), by want key. */
    suspend fun updateOnline(id: Int, byKey: Map<String, JSONObject>) = mutatePl { l ->
        l.map { p -> if (p.id != id) p else p.copy(online = p.online.mapValues { (_, o) -> byKey[o.optString("key")] ?: o }) }
    }
    suspend fun removeEntry(id: Int, e: Long) = mutatePl { l -> l.map { if (it.id == id) it.copy(entries = it.entries.filter { x -> x.first != e }, online = it.online - e) else it } }
    suspend fun editPlaylist(id: Int, name: String, description: String?, color: String?) = mutatePl { l -> l.map { if (it.id == id) editedPl(it, name, description, color) else it } }
    /** A new stored order (entry ids, see [reorderEntries]). */
    suspend fun reorder(id: Int, order: List<Long>) = mutatePl { l -> l.map { if (it.id == id) it.copy(entries = reorderEntries(it.entries, order)) else it } }
    /** Sets the cover ([cover] null takes it off) and returns the one it replaced. */
    suspend fun setCover(id: Int, cover: String?): String? {
        var found = false; var old: String? = null
        mutatePl { l -> l.map { if (it.id == id) { found = true; old = it.cover; it.copy(cover = cover) } else it } }
        if (!found) throw NoSuchElementException(tr("a playlist não existe mais", "the playlist no longer exists"))
        return old
    }
    /** Returns the deleted playlist's cover (so a picture of its own can go too). */
    suspend fun deletePlaylist(id: Int): String? {
        var cover: String? = null
        mutatePl { l -> cover = l.firstOrNull { it.id == id }?.cover; l.filter { it.id != id } }
        return cover
    }

    // the history lives in memory once read: a play is appended there and written out in batches ([flushPlaysSoon])
    @Volatile private var playsMem: List<Play>? = null
    private var playsDirty = false
    private var playsFlush: Job? = null
    private val bg = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private fun readPlays() = read(playsF).parseEach(::parsePlay)
    // filled under the lock: a read racing a restore can't put the old list back after it was replaced
    private fun playsLocked(): List<Play> = playsMem ?: readPlays().also { playsMem = it }
    suspend fun plays(): List<Play> = playsMem ?: io { playsLocked() }
    suspend fun addPlays(events: JSONArray) = io {
        val now = System.currentTimeMillis()
        val add = (0 until events.length()).mapNotNull { i -> events.optJSONObject(i)?.let { playOf(it, now) }?.let(::parsePlay) }
        if (add.isEmpty()) return@io
        playsMem = boundedPlays(playsLocked(), add)
        playsDirty = true
        if (playsFlush == null) playsFlush = bg.launch { delay(PLAYS_FLUSH_MS); writePlays() }
    }
    /** Writes the history now if plays are waiting in memory (the app went to the background, playback stopped). */
    fun flushPlaysSoon() { bg.launch { writePlays() } }
    private suspend fun writePlays() {
        try { io { playsFlush = null; flushPlaysLocked() } }
        catch (e: Exception) { android.util.Log.w("RizeTune", "history: write failed, kept in memory", e) }
    }
    /** Under the lock. A failed write keeps the plays marked: the next play or flush tries again. */
    private fun flushPlaysLocked() {
        if (!playsDirty) return
        val p = playsMem ?: return
        write(playsF, JSONArray().apply { p.forEach { put(playJson(it)) } })
        playsDirty = false
    }

    /** The web Local's shape where it can be (likes, grades, playlists, plays, index), plus this app's downloads index. */
    fun export(downloads: JSONObject, index: JSONObject): String = synchronized(lock) {
        runCatching { flushPlaysLocked() }
        val now = Instant.now().toString()
        // the history from memory: plays not written yet go in too
        val plays = JSONArray().apply { playsLocked().forEach { put(playJson(it)) } }
        JSONObject().put("app", "rizetune-local-android").put("version", 2).put("at", now).put("exportedAt", now)
            .put("likes", read(likesF)).put("grades", gradesJson(readGrades())).put("playlists", read(plF)).put("plays", plays)
            .put("index", index).put("downloads", downloads).toString()
    }
    /**
     * Writes what a (validated, remapped) backup has: likes / playlists / history are replaced, also when empty; grades
     * only when the backup has them (older backups leave the current ones). Returns its downloads index (null in backups made before it).
     */
    suspend fun import(j: JSONObject): JSONObject? = io {
        validateBackup(j)
        // what is here now is copied aside first (plays still in memory included), so a bad restore can be undone by hand
        flushPlaysLocked()
        val now = System.currentTimeMillis()
        for (f in listOf(likesF, plF, playsF, gradesF)) keepRestoreCopy(f, now)
        write(likesF, j.optJSONArray("likes") ?: JSONArray()); write(plF, j.optJSONArray("playlists") ?: JSONArray()); write(playsF, j.optJSONArray("plays") ?: JSONArray())
        j.optJSONObject("grades")?.let { writeAtomic(gradesF, gradesJson(parseGrades(it)).toString()) }
        playsMem = null; playsDirty = false
        j.optJSONObject("downloads")
    }
    fun wipe() = synchronized(lock) { likesF.delete(); plF.delete(); playsF.delete(); gradesF.delete(); playsMem = null; playsDirty = false }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { synchronized(lock) { block() } }
}
