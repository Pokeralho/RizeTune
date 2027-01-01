package com.rizetune.app.data

import com.rizetune.app.tr
import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

/** A YouTube result (rare songs, covers, live versions). */
data class YtItem(val url: String, val title: String, val channel: String, val durationMs: Long, val thumb: String?)
/** A YouTube playlist found in search. */
data class YtList(val url: String, val title: String, val channel: String, val count: Long, val thumb: String?,
                  /** what it holds, once its videos were looked at (null = not yet) */
                  val kind: ListKind? = null)

/** What a download/stream needs: clean metadata (Deezer when available) + where the audio comes from. */
data class Want(val key: String, val title: String, val artist: String, val album: String?, val durationMs: Long, val cover: String?,
                val deezerId: Long? = null, val ytUrl: String? = null)

/** A playable audio URL for a song and when YouTube stops honouring it. */
data class Resolved(val videoUrl: String, val url: String, val format: MediaFormat?, val bitrateKbps: Int, val resolvedAt: Long,
                    val contentLength: Long?, val muxedVideo: Boolean = false) {
    fun valid(now: Long = System.currentTimeMillis()) = urlStillValid(url, resolvedAt, now)
}

private val LIVE = setOf(StreamType.LIVE_STREAM, StreamType.AUDIO_LIVE_STREAM)
private val VIDEO_ID = Regex("[?&]v=([A-Za-z0-9_-]{11})")

/**
 * "Buscar e baixar" without any server: the phone itself
 *  1. searches the Deezer public catalog (metadata + cover, no key),
 *  2. finds the matching song on YouTube Music with NewPipeExtractor,
 *  3. streams it or saves the AAC/M4A into Music/RizeTune (MediaStore), keeping the clean tags in a local index.
 *
 * Streaming is lazy: a queued song is only an `rzt://` URI; the player resolves it (match → stream URL) when it is
 * about to play, through [resolve], which caches both steps and shares one lookup between concurrent callers.
 */
class Online(private val ctx: Context, private val http: OkHttpClient) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val index = File(ctx.filesDir, "downloads.json")
    private val coverDir = File(ctx.filesDir, "covers").apply { mkdirs() }

    /** key → progress (0..1) while downloading. */
    val progress = MutableStateFlow<Map<String, Float>>(emptyMap())
    /** key → MediaStore id of finished downloads. */
    val done = MutableStateFlow<Map<String, Int>>(emptyMap())
    val events = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 16)
    var onLibraryChanged: (() -> Unit)? = null
    /** Set by Api: the library id of a song already on the phone with this artist + title (downloads are not duplicated). */
    var inLibrary: (suspend (artist: String, title: String) -> Int?)? = null

    /** NewPipe page/API calls: short, a stuck call gives up instead of hanging a search. */
    private val ytHttp = http.newBuilder().readTimeout(20, TimeUnit.SECONDS).callTimeout(30, TimeUnit.SECONDS).build()
    /** Audio bytes: a stalled read fails, a long but moving transfer does not. */
    private val dlHttp = http.newBuilder().readTimeout(30, TimeUnit.SECONDS).callTimeout(0, TimeUnit.SECONDS).build()

    private val matches = Lru<String, List<String>>(300)     // Want.key → plausible video URLs, best first
    private val picked = Lru<String, String>(300)            // Want.key → the video URL that played
    private val streams = Lru<String, Resolved>(150)         // video URL → audio stream, until it expires
    private val pictures = Lru<String, List<Pair<Shot, Resolved>>>(60)   // video URL → its picture without sound, in each size, until it expires
    private val infos = Lru<String, VideoInfo>(60)           // video URL → chapters, small frames, sizes
    private val subtitles = Lru<String, List<Subtitle>>(20)  // video URL → its lines
    private val captionLinks = Lru<String, Pair<String?, String?>>(150) // video URL → its captions in the language that is sung: written, automatic
    private val resolving = ConcurrentHashMap<String, Deferred<Resolved>>()
    private val downloading = ConcurrentHashMap.newKeySet<String>()

    /** While YouTube refuses this network, nobody asks it for songs (see Blocked.kt). */
    private val restPrefs = ctx.getSharedPreferences("rest", 0)
    private val rest = Rest(restPrefs.getString("audio", null)) { restPrefs.edit().putString("audio", it).apply() }
    private val network get() = ctx.getSystemService(android.net.ConnectivityManager::class.java)?.activeNetwork?.networkHandle ?: 0L
    /** Milliseconds until the audio server is asked again; 0 = now. */
    fun restingMs(): Long = rest.left(network, System.currentTimeMillis())

    init {
        NewPipe.init(NpDownloader(ytHttp), Localization("pt", "BR"), ContentCountry("BR"))
        done.value = catching { indexKeys(readIndex()) }.getOrDefault(emptyMap())
        // half-made downloads from a process that was killed mid-transfer (only files older than this start: a new download may already be running)
        val started = System.currentTimeMillis()
        scope.launch { ctx.cacheDir.listFiles { f -> f.name.startsWith("dl-") && f.lastModified() < started }?.forEach { it.delete() } }
    }

    // ---------------------------------------------------------------- search
    /** Artists, their songs and their records. */
    val artists = WebArtists { url ->
        withContext(Dispatchers.IO) {
            http.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { if (!it.isSuccessful) throw IOException("HTTP ${it.code}"); JSONObject(it.body.string()) }
        }
    }
    suspend fun deezer(q: String): List<Discover> = withContext(Dispatchers.IO) {
        val url = "https://api.deezer.com/search?limit=25&q=" + URLEncoder.encode(q, "UTF-8")
        val j = http.newCall(okhttp3.Request.Builder().url(url).build()).execute().use {
            if (!it.isSuccessful) throw IOException("HTTP ${it.code}")
            JSONObject(it.body.string())
        }
        val a = j.optJSONArray("data") ?: return@withContext emptyList()
        val have = done.value
        (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            val al = o.getJSONObject("album")
            Discover(o.getLong("id"), o.getString("title"), o.getJSONObject("artist").getString("name"), al.optString("title"), o.optLong("duration") * 1000,
                al.optString("cover_xl").ifEmpty { al.optString("cover_medium") }.ifEmpty { null }, o.optBoolean("explicit_lyrics"), have["dz:${o.getLong("id")}"])
        }
    }

    suspend fun youtube(q: String): List<YtItem> = withContext(Dispatchers.IO) {
        val yt = ServiceList.YouTube
        val qh = yt.searchQHFactory.fromQuery(q, listOf(YoutubeSearchQueryHandlerFactory.VIDEOS), "")
        SearchInfo.getInfo(yt, qh).relatedItems.filterIsInstance<StreamInfoItem>()
            .filter { it.duration > 0 && it.streamType !in LIVE }   // live streams can't be queued or saved
            .take(15).map { YtItem(it.url, it.name, it.uploaderName ?: "", it.duration * 1000, it.thumbnails.maxByOrNull { t -> t.width }?.url) }
    }

    /** Playlists on YouTube (shown apart from songs in search). */
    suspend fun youtubePlaylists(q: String): List<YtList> = withContext(Dispatchers.IO) {
        val yt = ServiceList.YouTube
        val qh = yt.searchQHFactory.fromQuery(q, listOf(YoutubeSearchQueryHandlerFactory.PLAYLISTS), "")
        SearchInfo.getInfo(yt, qh).relatedItems.filterIsInstance<org.schabi.newpipe.extractor.playlist.PlaylistInfoItem>().take(10).map {
            YtList(it.url, it.name, it.uploaderName ?: "", it.streamCount, it.thumbnails.maxByOrNull { t -> t.width }?.url)
        }
    }

    /** The songs of a YouTube playlist (or a Mix), following pages up to [max]. Long videos (sets, albums in one file) are skipped. */
    suspend fun playlistItems(url: String, max: Int = 150): List<YtItem> = playlist(url, max).second

    /** A YouTube playlist's name and songs (see [playlistItems]); [long]: the long videos too (podcasts). */
    suspend fun playlist(url: String, max: Int = 150, long: Boolean = false): Pair<String, List<YtItem>> = withContext(Dispatchers.IO) {
        val yt = ServiceList.YouTube
        val info = org.schabi.newpipe.extractor.playlist.PlaylistInfo.getInfo(yt, url)
        val out = info.relatedItems.toMutableList()
        var page = info.nextPage
        while (page != null && out.size < max) {
            val more = runCatching { org.schabi.newpipe.extractor.playlist.PlaylistInfo.getMoreItems(yt, url, page) }.getOrNull() ?: break
            if (more.items.isEmpty()) break
            out += more.items; page = more.nextPage
        }
        info.name to out.filterIsInstance<StreamInfoItem>().filter { it.duration > 0 && (long || it.duration < 1200) && it.streamType !in LIVE }.take(max).map {
            YtItem(it.url, it.name, it.uploaderName ?: "", it.duration * 1000, it.thumbnails.maxByOrNull { t -> t.width }?.url)
        }
    }

    /** YouTube's own "Mix" for a song: ~50 related songs. Seed = the video itself, or the best match for a song from the phone. */
    suspend fun similar(t: Track): List<YtItem> = withContext(Dispatchers.IO) {
        val w = wantOf(t) ?: Want("seed:" + dedupeKey(t.artist.name, t.title), t.title, t.artist.name, null, t.durationMs, null)
        val video = picked.get(w.key) ?: candidates(w).first()
        val id = VIDEO_ID.find(video)?.groupValues?.get(1) ?: error(tr("sem vídeo de referência", "no reference video"))
        playlistItems("https://www.youtube.com/watch?v=$id&list=RD$id", 60).filter { !it.url.contains(id) && !longVideo(it) && !notSong(it) }
    }

    /** "Artist - Title (Official Video)" → clean artist/title for a YouTube result. */
    fun wantOf(y: YtItem): Want {
        val (artist, title) = artistAndTitle(y)
        return Want("yt:${y.url}", title, artist, null, y.durationMs, y.thumb, ytUrl = y.url)
    }
    fun wantOf(d: Discover) = Want("dz:${d.deezerId}", d.title, d.artist, d.album, d.durationMs, d.cover, deezerId = d.deezerId)

    /** The Want behind a streamed (negative id) track, or null for a song from the phone. */
    fun wantOf(t: Track): Want? {
        val r = t.raw
        if (!r.optBoolean("online")) return null
        return Want(r.optString("wantKey").ifEmpty { return null }, t.title, t.artist.name, t.album.title.takeUnless { it == "Online" }, t.durationMs, t.localArt,
            r.optLong("deezerId").takeIf { it > 0 }, r.optString("ytUrl").takeIf { it.isNotEmpty() })
    }

    // ---------------------------------------------------------------- match → stream URL (cached, shared)
    /** Plausible YouTube uploads for a song, best first (both searches in parallel, results cached). */
    private suspend fun candidates(w: Want): List<String> {
        w.ytUrl?.let { return listOf(it) }
        matches.get(w.key)?.let { return it }
        val yt = ServiceList.YouTube
        val q = "${w.artist} ${w.title}"; val on = network
        fun search(filter: String) = SearchInfo.getInfo(yt, yt.searchQHFactory.fromQuery(q, listOf(filter), "")).relatedItems
            .filterIsInstance<StreamInfoItem>().filter { it.streamType !in LIVE }
            .map { MatchCandidate(it.url, it.name, it.uploaderName ?: "", it.duration, filter == YoutubeSearchQueryHandlerFactory.MUSIC_SONGS) }
        val (songs, vids) = withContext(Dispatchers.IO) {
            coroutineScope {
                val a = async { catching { search(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS) } }
                val b = async { catching { search(YoutubeSearchQueryHandlerFactory.VIDEOS) } }
                a.await() to b.await()
            }
        }
        if (songs.isFailure && vids.isFailure) { if (refusedByCheck(songs.exceptionOrNull())) rest.refused(on, System.currentTimeMillis()); throw songs.exceptionOrNull()!! }
        val ranked = rankMatches(w.title, w.artist, w.durationMs, songs.getOrDefault(emptyList()) + vids.getOrDefault(emptyList()))
        if (ranked.isEmpty()) throw NoMatchException()
        return ranked.take(4).map { it.url }.also { matches.put(w.key, it) }
    }

    /** The best audio of one video. For playback, a muxed video file is the last resort (the player ignores the picture). */
    private fun extract(videoUrl: String, forDownload: Boolean): Resolved {
        val info = StreamInfo.getInfo(ServiceList.YouTube, videoUrl)
        if (info.streamType in LIVE) throw NoAudioException()
        captionLinks.put(videoUrl, captionsOf(info))
        val now = System.currentTimeMillis()
        val shots = picturesOf(info).map { (s, v) -> s to Resolved(videoUrl, v.content, v.format, 0, now, urlContentLength(v.content), muxedVideo = !v.isVideoOnly) }
        if (shots.isNotEmpty()) pictures.put(videoUrl, shots)
        infos.put(videoUrl, infoOf(info, shots.map { it.first }))
        val audio = info.audioStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
        val a = audio.filter { it.format == MediaFormat.M4A }.maxByOrNull { it.averageBitrate } ?: audio.maxByOrNull { it.averageBitrate }
        if (a != null) return Resolved(videoUrl, a.content, a.format, a.averageBitrate, now, urlContentLength(a.content))
        if (!forDownload) info.videoStreams.filter { it.isUrl && !it.isVideoOnly && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .minByOrNull { it.height }?.let { return Resolved(videoUrl, it.content, it.format, 0, now, urlContentLength(it.content), muxedVideo = true) }
        throw NoAudioException()
    }

    /** [extract], unless this network was refused a moment ago. */
    private fun ask(videoUrl: String, forDownload: Boolean): Resolved {
        if (restingMs() > 0) throw RestingException()
        val on = network
        return try { extract(videoUrl, forDownload).also { rest.allowed() } }
            catch (e: Exception) { if (refusedByCheck(e)) rest.refused(on, System.currentTimeMillis()); throw e }
    }

    private suspend fun doResolve(w: Want, forDownload: Boolean): Resolved = withContext(Dispatchers.IO) {
        var last: Throwable? = null
        for (v in candidates(w)) {
            streams.get(v)?.takeIf { it.valid() && !(forDownload && it.muxedVideo) }?.let { picked.put(w.key, v); return@withContext it }
            try {
                return@withContext ask(v, forDownload).also { streams.put(v, it); picked.put(w.key, v) }
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                if (refusedByCheck(e)) throw e                 // YouTube refuses the network, not the song: more requests only make it worse
                last = e                                       // unavailable / age-restricted upload → the next candidate
            }
        }
        throw last ?: NoMatchException()
    }

    /** Uploads of [w] for the official player, best first. [others]: a song picked by its video may have another one that can be embedded. */
    suspend fun uploads(w: Want, others: Boolean): List<String> {
        if (others && (w.ytUrl == null || w.durationMs > 1_200_000)) return emptyList()
        return candidates(if (others) w.copy(key = "other:" + w.key, ytUrl = null) else w).mapNotNull { VIDEO_ID.find(it)?.groupValues?.get(1) }
    }

    /** The captions in the language that is sung, written and automatic. Translations don't count. */
    private fun captionsOf(info: StreamInfo): Pair<String?, String?> = catching {
        fun base(tag: String?) = tag.orEmpty().substringBefore('-').lowercase()
        val (auto, written) = info.subtitles.filter { it.isUrl }.distinctBy { it.languageTag to it.isAutoGenerated }.partition { it.isAutoGenerated }
        val heard = auto.firstOrNull()
        (if (heard != null) written.firstOrNull { base(it.languageTag) == base(heard.languageTag) } else written.singleOrNull())?.content to heard?.content
    }.getOrDefault(null to null)

    /** What the video that plays [t] says and when (none: empty). null = nothing to ask, or no answer. */
    suspend fun captions(t: Track): Captions? = withContext(Dispatchers.IO) {
        val (written, heard) = captionLinks.get(videoOf(t) ?: return@withContext null) ?: return@withContext null
        val (a, b) = listOf(written, heard).map { l -> async { l?.let(::captionText)?.let { catching { parseCaptions(it) }.getOrNull() } } }.awaitAll()
        if (a == null && b == null && (written ?: heard) != null) null else Captions(a.orEmpty(), b.orEmpty()) // one of them is enough
    }
    /** The same captions as lines to read. null = no answer; empty = the video has none. */
    suspend fun subtitles(t: Track): List<Subtitle>? = withContext(Dispatchers.IO) {
        wantOf(t)?.let { w -> (w.ytUrl ?: picked.get(w.key))?.let(subtitles::get) }?.let { return@withContext it }
        val video = videoOf(t) ?: return@withContext null; val (written, heard) = captionLinks.get(video) ?: return@withContext null
        val link = written ?: heard ?: return@withContext emptyList<Subtitle>().also { subtitles.put(video, it) }
        captionText(link)?.let { catching { parseSubtitles(it) }.getOrNull() }?.also { subtitles.put(video, it) }
    }
    private suspend fun videoOf(t: Track): String? { val w = wantOf(t) ?: return null; return catching { resolve(w).videoUrl }.getOrNull() }
    /** Until when no captions are asked for: the site said "too many requests", and insisting makes it last longer. */
    @Volatile private var captionsRest = 0L
    /** Captions as they come. */
    private fun captionText(link: String): String? {
        if (System.currentTimeMillis() < captionsRest) return null
        val url = link.toHttpUrlOrNull()?.takeIf { it.isHttps && it.host.endsWith("youtube.com") }?.newBuilder()?.setQueryParameter("fmt", "json3")?.build() ?: return null
        return catching { ytHttp.newCall(okhttp3.Request.Builder().url(url).headers(headersFor(link)).build()).execute().use { r ->
            if (r.code == 429) captionsRest = System.currentTimeMillis() + 15 * 60_000
            if (r.isSuccessful) r.body.string() else null
        } }.getOrNull()
    }

    private fun picturesOf(info: StreamInfo) = catching {
        (info.videoOnlyStreams + info.videoStreams).filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }.map {
            Shot(minOf(it.height, it.width).takeIf { s -> s > 0 } ?: it.height, it.format == MediaFormat.MPEG_4, it.codec.orEmpty().startsWith("avc"), it.isVideoOnly) to it }
    }.getOrDefault(emptyList())

    private fun infoOf(info: StreamInfo, shots: List<Shot>) = VideoInfo(
        catching { tidyChapters(info.streamSegments.map { Chapter(it.startTimeSeconds * 1000L, it.title.orEmpty().trim()) }) }.getOrDefault(emptyList()),
        catching { info.previewFrames.filter { it.frameWidth in 1..400 && it.durationPerFrame > 0 && it.urls.all { u -> u.startsWith("https://") } }.maxByOrNull { it.frameWidth }
            ?.let { Frames(it.urls, it.frameWidth, it.frameHeight, it.totalCount, it.durationPerFrame.toLong(), it.framesPerPageX, it.framesPerPageY) } }.getOrNull(),
        shots.map { it.lines }.filter { it in 144..MAX_LINES }.distinct().sortedDescending())

    /** How sharp a picture may be when the user left it to the app: 720p, or 480p on mobile data. */
    fun autoLines() = if (ctx.getSystemService(android.net.ConnectivityManager::class.java)?.isActiveNetworkMetered == true) 480 else 720

    /** The picture of the video that plays [w], with up to [lines]. Known since its sound was found; asked again only when the address got old. */
    suspend fun picture(w: Want, lines: Int): Resolved {
        val video = resolve(w).videoUrl
        fun known() = pictures.get(video)?.let { l -> pickPicture(l.map { it.first }, lines)?.let { l[it].second } }
        known()?.takeIf { it.valid() }?.let { return it }
        withContext(Dispatchers.IO) { streams.put(video, ask(video, forDownload = false)) }
        return known() ?: throw NoPictureException()
    }
    /** What is known about the video that plays [w], once its picture was found. */
    fun videoInfo(w: Want): VideoInfo? = (w.ytUrl ?: picked.get(w.key))?.let(infos::get)

    private fun fresh(w: Want): Resolved? = (w.ytUrl ?: picked.get(w.key))?.let { streams.get(it) }?.takeIf { it.valid() }

    /** Its audio can be played without asking YouTube again. */
    fun known(w: Want) = fresh(w) != null

    /** The playable audio for a song. Concurrent callers (prefetch + player) share one lookup. */
    suspend fun resolve(w: Want): Resolved {
        fresh(w)?.let { return it }
        val d = resolving.computeIfAbsent(w.key) { scope.async(start = CoroutineStart.LAZY) { doResolve(w, forDownload = false) } }
        d.invokeOnCompletion { resolving.remove(w.key, d) }
        d.start()
        return d.await()
    }

    /** Start resolving in the background (next song in the queue, top search result) so play starts at once. */
    fun prefetch(w: Want) { if (fresh(w) == null) scope.launch { catching { resolve(w) } } }
    fun prefetch(uri: Uri) { if (uri.scheme == SCHEME) prefetch(wantOf(uri)) }

    /** The stream URL was refused (HTTP 403/410): forget it so the next open resolves a fresh one. */
    fun invalidate(uri: Uri) {
        if (uri.scheme != SCHEME) return
        val w = wantOf(uri)
        (w.ytUrl ?: picked.get(w.key))?.let { if (uri.authority == PICTURE) pictures.remove(it) else streams.remove(it) }
    }

    /** A queue entry for a song from the internet: nothing is resolved until the player needs it. */
    fun streamTrack(w: Want): Track =
        Track(id = streamTrackId(w.key), title = w.title, trackNo = null, durationMs = w.durationMs,
            artist = ArtistRef(0, w.artist), album = AlbumRef(0, w.album ?: "Online", null, null),
            audio = AudioInfo("Online", null, false, null, null, null, 0),
            replayGainDb = null, bpm = null, energy = null, genre = null, hasWaveform = false, lyrics = null, sha256 = null,
            remote = true, localUri = lazyUri(w), localArt = w.cover,
            raw = JSONObject().put("online", true).put("wantKey", w.key).put("ytUrl", w.ytUrl ?: "").put("deezerId", w.deezerId ?: 0L))

    /** An episode of a podcast: like [streamTrack], but kept apart from the songs. */
    fun episodeTrack(y: YtItem): Track = Want("yt:${y.url}", y.title, y.channel, null, y.durationMs, y.thumb, ytUrl = y.url).let(::streamTrack).also { it.raw.put("podcast", true) }

    // ---------------------------------------------------------------- downloads that wait for the audio server
    private val waitFile = File(ctx.filesDir, "waiting-downloads.json")
    /** key → the song, in the order they were asked for. They are tried again by themselves, and outlive the app. */
    val waiting = MutableStateFlow(catching { waitingOf(waitFile.readText()) }.getOrDefault(emptyMap()))
    private val retrying = kotlinx.coroutines.sync.Mutex()
    private fun setWaiting(change: (Map<String, Want>) -> Map<String, Want>) = synchronized(waiting) {
        val before = waiting.value; val after = change(before)
        if (after.keys != before.keys) { waiting.value = after; catching { writeAtomic(waitFile, waitingJson(after.values)) } }
    }
    fun stopWaiting(w: Want) { setWaiting { it - w.key } }

    /** One after the other until none is left or the server refuses again. */
    suspend fun tryWaiting() = retrying.withLock {
        for (w in waiting.value.values.toList()) {
            if (network == 0L || restingMs() > 0) return@withLock
            if (w.key !in waiting.value || w.key in progress.value) continue
            load(w, again = true); delay(4_000)
        }
    }
    init {
        scope.launch {
            if (waiting.value.isNotEmpty()) WaitingDownloads.plan(ctx, restingMs())
            var pause = 5_000L
            while (true) {
                waiting.first { it.isNotEmpty() }; delay(pause)
                if (network == 0L || restingMs() > 0) { pause = 60_000; continue }   // another network may come meanwhile
                val before = waiting.value.size
                catching { tryWaiting() }
                pause = if (waiting.value.size < before || restingMs() > 0) 60_000 else (pause * 2).coerceIn(60_000, 900_000)
            }
        }
    }

    // ---------------------------------------------------------------- download → Music/RizeTune
    fun download(w: Want) { scope.launch { load(w, again = false) } }

    /** [again]: a song that was waiting; only what is final is told. */
    private suspend fun load(w: Want, again: Boolean) {
        if (done.value.containsKey(w.key)) return stopWaiting(w)   // saved already: nothing to wait for
        if (progress.value.containsKey(w.key)) return
        val dk = dedupeKey(w.artist, w.title)
        if (!downloading.add(dk)) { if (!again) events.tryEmit(tr("“${w.title}” já está baixando", "“${w.title}” is already downloading")); return }
        progress.update { it + (w.key to 0f) }
        try {
            val have = catching { inLibrary?.invoke(w.artist, w.title) }.getOrNull()
            if (have != null) {
                // kept in the index too: after a restart the song still shows as on the phone (its own tags stay)
                catching { synchronized(this@Online) { writeIndex(linkKey(readIndex(), have, w.key, w.artist, w.title)) } }
                done.update { it + (w.key to have) }; stopWaiting(w); events.tryEmit(tr("“${w.title}” já está no celular", "“${w.title}” is already on your phone")); return
            }
            val id = save(w)
            done.update { it + (w.key to id) }; stopWaiting(w); events.tryEmit(tr("“${w.title}” salva no celular", "“${w.title}” saved to your phone")); onLibraryChanged?.invoke()
        } catch (e: CancellationException) { throw e
        } catch (e: Throwable) {
            if (refusedByCheck(e)) {
                setWaiting { it + (w.key to w) }
                if (!again) { WaitingDownloads.plan(ctx, restingMs()); events.tryEmit(tr("O servidor de áudio está recusando esta internet. “${w.title}” fica na fila e baixa sozinha quando ele voltar a responder", "The audio server is refusing this connection. “${w.title}” stays in the queue and downloads by itself when it answers again")) }
            } else if (!(again && droppedConnection(e))) {
                stopWaiting(w)
                events.tryEmit(tr("Não deu para baixar “${w.title}”: ${friendlyError(e).replaceFirstChar { it.lowercase() }}", "Couldn't download “${w.title}”: ${friendlyError(e).replaceFirstChar { it.lowercase() }}"))
            }
        } finally { progress.update { it - w.key }; downloading.remove(dk) }
    }

    private suspend fun save(w: Want): Int {
        var r = doResolve(w, forDownload = true)   // M4A preferred: real tags, plays everywhere
        val (ext, mime) = audioFileType(r.format)
        val name = safeFileName(w.artist, w.title, ext)
        val coverFile = w.cover?.let { c -> catching { File(coverDir, "${w.key.hashCode()}.jpg").also { f -> http.newCall(okhttp3.Request.Builder().url(c).build()).execute().use { res -> if (!res.isSuccessful) throw IOException("HTTP ${res.code}"); f.outputStream().use { res.body.byteStream().copyTo(it) } } } }.getOrNull() }
        // into the app cache first: a failed transfer never leaves half a song in Music/
        val tmp = File(ctx.cacheDir, "dl-${w.key.hashCode() and 0x7fffffff}.$ext")
        try {
            val total = r.contentLength ?: catching { dlHttp.newCall(okhttp3.Request.Builder().url(r.url).head().headers(headersFor(r.url)).build()).execute().use { it.header("Content-Length")?.toLong() } }.getOrNull() ?: -1L
            tmp.outputStream().buffered(256 * 1024).use { out ->
                fetch(r.url, total, w.key, out) { streams.remove(r.videoUrl); r = runBlockingIo { doResolve(w, forDownload = true) }; r.url }
            }
            if (ext == "m4a") catching { Mp4Tags.write(tmp, w.title, w.artist, w.album, coverFile?.takeIf { it.length() in 1..5_000_000 }?.readBytes()) }
            val id = publish(tmp, name, mime, w)
            // clean metadata lives here (YouTube files have no tags); Api applies it when scanning
            val meta = JSONObject().put("key", w.key).put("title", w.title).put("artist", w.artist).put("album", w.album ?: JSONObject.NULL)
                .put("cover", coverFile?.absolutePath ?: JSONObject.NULL).put("durationMs", w.durationMs).put("deezerId", w.deezerId ?: JSONObject.NULL)
            if (w.deezerId != null) catching { deezerExtra(w.deezerId, meta) }
            synchronized(this) { writeIndex(readIndex().put(id.toString(), meta)) }
            return id
        } catch (e: Throwable) { coverFile?.delete(); throw e
        } finally { tmp.delete() }
    }

    private fun <T> runBlockingIo(block: suspend () -> T): T = kotlinx.coroutines.runBlocking(Dispatchers.IO) { block() }

    /** Copy the finished file into Music/RizeTune; on any failure the half-made entry is removed. */
    private suspend fun publish(tmp: File, name: String, mime: String, w: Want): Int =
        if (Build.VERSION.SDK_INT >= 29) {
            val cv = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, name); put(MediaStore.Audio.Media.MIME_TYPE, mime)
                put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/RizeTune"); put(MediaStore.Audio.Media.IS_PENDING, 1)
                put(MediaStore.Audio.Media.TITLE, w.title); put(MediaStore.Audio.Media.ARTIST, w.artist); w.album?.let { put(MediaStore.Audio.Media.ALBUM, it) }
            }
            val uri = ctx.contentResolver.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), cv) ?: error(tr("sem espaço para salvar", "no space left to save"))
            try {
                (ctx.contentResolver.openOutputStream(uri) ?: error(tr("sem acesso à pasta Music", "no access to the Music folder"))).use { out -> tmp.inputStream().use { it.copyTo(out, 256 * 1024) } }
                ctx.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
            } catch (e: Throwable) { ctx.contentResolver.delete(uri, null, null); throw e }
            uri.lastPathSegment!!.toInt()
        } else {
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "RizeTune").apply { mkdirs() }
            val f = File(dir, name)
            try { tmp.copyTo(f, overwrite = true) } catch (e: Throwable) { f.delete(); throw e }
            val uri = suspendCancellableCoroutine<Uri?> { c -> MediaScannerConnection.scanFile(ctx, arrayOf(f.absolutePath), arrayOf(mime)) { _, u -> c.resumeWith(Result.success(u)) } }
            uri?.lastPathSegment?.toIntOrNull() ?: run { f.delete(); error(tr("o Android não indexou o arquivo", "Android did not index the file")) }
        }

    private fun deezerExtra(id: Long, meta: JSONObject) {
        val t = http.newCall(okhttp3.Request.Builder().url("https://api.deezer.com/track/$id").build()).execute().use { JSONObject(it.body.string()) }
        meta.put("trackNo", t.optInt("track_position")).put("discNo", t.optInt("disk_number")).put("year", t.optString("release_date").take(4).toIntOrNull() ?: JSONObject.NULL)
    }

    private class UrlRefused : IOException("HTTP 403")

    /**
     * Ranged chunks (YouTube throttles single big requests), progress on every buffer, each chunk retried up to 3 times
     * resuming where it stopped; a refused URL (403/410) is re-resolved once.
     */
    private fun fetch(first: String, total: Long, key: String?, out: OutputStream, alive: () -> Unit = {}, refresh: () -> String) {
        val buf = ByteArray(64 * 1024)
        val chunk = 4L * 1024 * 1024
        var url = first
        var pos = 0L
        var shown = -1f
        fun report() {
            if (total <= 0 || key == null) return
            val p = (pos.toFloat() / total).coerceIn(0f, 0.99f)
            if (p - shown >= 0.01f) { shown = p; progress.update { it + (key to p) } }
        }
        fun get(range: String?, start: Long) = dlHttp.newCall(okhttp3.Request.Builder().url(url).headers(headersFor(url)).apply { range?.let { header("Range", it) } }.build()).execute().use { r ->
            if (r.code == 403 || r.code == 410) throw UrlRefused()
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            r.body.byteStream().use { inp ->
                // a server that ignores Range answers 200 with the whole file: skip what we already have
                if (r.code == 200 && start > 0) { var skip = start; while (skip > 0) { val n = inp.skip(skip); if (n <= 0) throw IOException(tr("download interrompido", "download interrupted")); skip -= n } }
                while (true) {
                    val k = inp.read(buf); if (k < 0) break
                    out.write(buf, 0, k); pos += k; report()
                    if (total > 0 && pos >= total) break
                }
            }
        }
        var attempts = 0
        var refreshed = false
        while (total <= 0 || pos < total) {
            alive(); val before = pos
            val range = if (total > 0) "bytes=$pos-${minOf(total - 1, pos + chunk - 1)}" else if (pos > 0) "bytes=$pos-" else null
            try {
                get(range, pos)
                if (total <= 0) break                       // unknown size: one response carried the rest of the file
                if (pos == before) throw IOException(tr("download interrompido", "download interrupted"))
                attempts = 0
            } catch (e: UrlRefused) {
                if (refreshed) throw e
                refreshed = true; url = refresh()
            } catch (e: IOException) {
                if (++attempts > 3) throw e
                Thread.sleep(700L * attempts)
            }
        }
    }

    fun metered() = ctx.getSystemService(android.net.ConnectivityManager::class.java)?.isActiveNetworkMetered != false
    /** The sound of [t] in a file of its own for a moment (Ear.kt), or null: no answer, too big, or it would cost mobile data. */
    suspend fun <R> withSound(t: Track, use: (File) -> R): R? = withContext(Dispatchers.IO) {
        if (metered()) return@withContext null
        val w = wantOf(t) ?: return@withContext null; val r = catching { resolve(w) }.getOrNull()?.takeIf { !it.muxedVideo && (it.contentLength ?: 0) in 1..30_000_000 } ?: return@withContext null
        val job = coroutineContext; val tmp = File.createTempFile("ear", null, ctx.cacheDir)
        try { tmp.outputStream().use { fetch(r.url, r.contentLength!!, null, it, { job.ensureActive() }) { throw IOException("HTTP 403") } }; use(tmp) } finally { tmp.delete() }
    }

    /** Metadata for files this app downloaded or linked (MediaStore id → JSON; "linked" entries carry no tags to apply). */
    fun overrides(): Map<Int, JSONObject> = synchronized(this) {
        readIndex().let { j -> j.keys().asSequence().mapNotNull { k -> k.toIntOrNull()?.let { id -> j.optJSONObject(k)?.let { id to it } } }.toMap() }
    }

    /** The whole index, for the backup. */
    fun exportIndex(): JSONObject = synchronized(this) { readIndex() }
    /** Entries from a backup (already checked against the files on this phone); entries already here win. */
    fun mergeIndex(entries: Map<Int, JSONObject>) {
        if (entries.isEmpty()) return
        val j = synchronized(this) { readIndex().also { j -> entries.forEach { (id, o) -> if (!j.has(id.toString())) j.put(id.toString(), o) }; writeIndex(j) } }
        done.value = indexKeys(j)
    }
    fun forget(id: Int) = forget(listOf(id))
    /** Drop index entries whose files are gone (deleted in a file manager, another app…). */
    fun forget(ids: Collection<Int>) {
        if (ids.isEmpty()) return
        val gone = ids.toSet()
        synchronized(this) { writeIndex(readIndex().apply { gone.forEach { remove(it.toString()) } }) }
        done.update { m -> m.filterValues { it !in gone } }
    }

    /** Throws on an I/O error (a write then never replaces the index with an empty one); a corrupt file is kept aside. */
    private fun readIndex() = readObjectFile(index)
    private fun writeIndex(j: JSONObject) = writeAtomic(index, j.toString())

    companion object {
        const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
        /** Lazy queue entries: rzt://song?k=…&t=…&a=… → resolved by the player's data source. */
        const val SCHEME = "rzt"
        /** rzt://picture?…: the picture of the same video (see playback/Picture.kt). */
        const val PICTURE = "picture"
        /** rzt://official?…: a song that only the official player can play now (see PlayerHub.hold): silence in the queue. */
        const val OFFICIAL = "official"
        /** Above this YouTube has no H.264, and a phone screen shows no difference. */
        const val MAX_LINES = 1080

        fun lazyUri(w: Want): String = Uri.Builder().scheme(SCHEME).authority("song")
            .appendQueryParameter("k", w.key).appendQueryParameter("t", w.title).appendQueryParameter("a", w.artist)
            .appendQueryParameter("d", w.durationMs.toString())
            .apply { w.album?.let { appendQueryParameter("al", it) }; w.ytUrl?.let { appendQueryParameter("y", it) }; w.deezerId?.let { appendQueryParameter("dz", it.toString()) } }
            .build().toString()

        fun wantJson(w: Want): JSONObject = JSONObject().put("key", w.key).put("title", w.title).put("artist", w.artist).put("album", w.album ?: JSONObject.NULL)
            .put("durationMs", w.durationMs).put("cover", w.cover ?: JSONObject.NULL).put("deezerId", w.deezerId ?: JSONObject.NULL).put("ytUrl", w.ytUrl ?: JSONObject.NULL)
        fun wantOf(o: JSONObject): Want = Want(o.getString("key"), o.optString("title"), o.optString("artist"), o.optString("album").takeIf { it.isNotEmpty() && !o.isNull("album") },
            o.optLong("durationMs"), o.optString("cover").takeIf { it.isNotEmpty() && !o.isNull("cover") }, o.optLong("deezerId").takeIf { it > 0 },
            o.optString("ytUrl").takeIf { it.isNotEmpty() && !o.isNull("ytUrl") })

        fun wantOf(u: Uri): Want = Want(u.getQueryParameter("k") ?: u.toString(), u.getQueryParameter("t") ?: "", u.getQueryParameter("a") ?: "",
            u.getQueryParameter("al"), u.getQueryParameter("d")?.toLongOrNull() ?: 0L, null, u.getQueryParameter("dz")?.toLongOrNull(), u.getQueryParameter("y"))

        /** The headers YouTube expects for a stream URL: the same client the extractor pretended to be. */
        fun headersFor(url: String): okhttp3.Headers = okhttp3.Headers.Builder().apply { playbackHeaders(url).forEach { (k, v) -> add(k, v) } }.build()
        fun playbackHeaders(url: String): Map<String, String> =
            if (runCatching { YoutubeParsingHelper.isVisionOsStreamingUrl(url) }.getOrDefault(false))
                mapOf("User-Agent" to YoutubeParsingHelper.getVisionOsUserAgent(NewPipe.getPreferredLocalization()))
            else mapOf("User-Agent" to UA, "Origin" to "https://www.youtube.com", "Referer" to "https://www.youtube.com/")
    }
}

/** NewPipeExtractor ↔ OkHttp. */
private class NpDownloader(private val http: OkHttpClient) : Downloader() {
    override fun execute(request: Request): Response {
        val b = okhttp3.Request.Builder().url(request.url()).header("User-Agent", Online.UA)
        request.headers().forEach { (k, vs) -> b.removeHeader(k); vs.forEach { v -> b.addHeader(k, v) } }
        val body = request.dataToSend()?.toRequestBody() ?: if (request.httpMethod() == "POST") ByteArray(0).toRequestBody() else null
        b.method(request.httpMethod(), body)
        http.newCall(b.build()).execute().use { r ->
            if (r.code == 429) throw ReCaptchaException("reCaptcha", request.url())
            return Response(r.code, r.message, r.headers.toMultimap(), r.body.string(), r.request.url.toString())
        }
    }
}
