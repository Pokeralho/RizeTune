package com.rizetune.app.playback

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.content.edit
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.rizetune.app.Phrase
import com.rizetune.app.both
import com.rizetune.app.tr
import com.rizetune.app.data.label
import com.rizetune.app.data.Api
import com.rizetune.app.data.Online
import com.rizetune.app.data.StreamResolveException
import com.rizetune.app.data.catching
import com.rizetune.app.data.keepAll
import com.rizetune.app.data.reorderById
import com.rizetune.app.data.friendlyError
import com.rizetune.app.data.refusedByCheck
import com.rizetune.app.data.Track
import com.rizetune.app.offline.Offline
import com.rizetune.app.offline.Scrobbler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.time.Instant
import java.util.UUID
import kotlin.math.abs
import kotlin.math.pow

enum class Shuffle { OFF, REAL, SMART }

/** PlayerHub.setSleep value for "stop at the end of this song". */
const val SLEEP_END_OF_TRACK = -1

data class PlayerUi(
    val track: Track? = null, val playing: Boolean = false, val buffering: Boolean = false,
    val queue: List<Track> = emptyList(), val index: Int = -1, val shuffle: Shuffle = Shuffle.OFF,
    val source: Phrase = Phrase(""), val error: String? = null,
)

/** Shared Jam state as broadcast by the server. */
data class JamState(
    val code: String, val members: List<Pair<Int, String>>, val online: Set<Int>, val trackId: Int?, val playing: Boolean,
    val positionMs: Long, val anchor: Long, val queue: List<Triple<Int, String, String>>, val lastAction: Pair<String, String>?,
)

@OptIn(UnstableApi::class)
class PlayerHub(private val ctx: Context, private val api: Api, private val offline: Offline, private val scrobbler: Scrobbler) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val dsp = Dsp(ctx)
    private val settings = ctx.getSharedPreferences("settings", 0)
    /** How fast it plays. Podcasts and long videos keep their own speed, so a talk at 1.5× does not speed the music up. */
    val pace = MutableStateFlow(1f)
    private var talkPace = settings.getFloat("rt_talk_pace", 1f)
    private var rushing = false
    val ui = MutableStateFlow(PlayerUi(shuffle = runCatching { Shuffle.valueOf(ctx.getSharedPreferences("settings", 0).getString("shuffle", "OFF")!!) }.getOrDefault(Shuffle.OFF)))

    // no fixed User-Agent: each googlevideo URL gets the one of the YouTube client that produced it (Online.playbackHeaders)
    private val http = DefaultHttpDataSource.Factory().setUserAgent(null).setAllowCrossProtocolRedirects(true)
        .setConnectTimeoutMs(10_000).setReadTimeoutMs(15_000)
    /** rzt:// queue entries become a real stream URL only when the player opens them (cached until the URL expires). */
    private val authed = ResolvingDataSource.Factory(http) { spec ->
        if (spec.uri.scheme == Online.SCHEME) {
            val r = try { runBlocking { Online.wantOf(spec.uri).let { if (spec.uri.authority == Online.PICTURE) api.online.picture(it, pictureLines(spec.uri) ?: 480) else api.online.resolve(it) } } }
                catch (e: InterruptedException) { throw java.io.InterruptedIOException(tr("cancelado", "canceled")) }
                catch (e: Exception) { throw StreamResolveException(friendlyError(e), e) }
            return@Factory spec.buildUpon().setUri(Uri.parse(r.url)).setHttpRequestHeaders(spec.httpRequestHeaders + Online.playbackHeaders(r.url)).build()
        }
        val h = api.authHeader()
        if (h != null && spec.uri.scheme?.startsWith("http") == true) spec.withAdditionalHeaders(mapOf("Authorization" to h)) else spec
    }

    /** A refused stream URL (403/410, usually expired) is re-resolved and the load resumes where it was, once;
     *  a song that can't be resolved fails at once instead of retrying the same dead end. */
    private val loadErrors = object : DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            val e = info.exception
            if (httpRefused(e)) {
                if (info.errorCount > 1) return C.TIME_UNSET
                api.online.invalidate(info.loadEventInfo.dataSpec.uri)
                return 150
            }
            if (generateSequence<Throwable>(e) { it.cause }.take(8).any { it is StreamResolveException }) return C.TIME_UNSET
            return super.getRetryDelayMsFor(info)
        }
    }
    val exo: ExoPlayer = ExoPlayer.Builder(ctx, object : androidx.media3.exoplayer.DefaultRenderersFactory(ctx) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): androidx.media3.exoplayer.audio.AudioSink =
                SyncedSink(androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                    .setAudioProcessors(arrayOf<androidx.media3.common.audio.AudioProcessor>(androidx.media3.exoplayer.audio.TeeAudioProcessor(Spectrum)))
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams).build())
        })
        .setMediaSourceFactory(PictureSources(DefaultMediaSourceFactory(DefaultDataSource.Factory(ctx, authed)).setLoadErrorHandlingPolicy(loadErrors)))
        // start as soon as ~0.5 s is buffered (default waits 2.5 s): files on the phone, and YouTube streams arrive far faster than real time
        .setLoadControl(androidx.media3.exoplayer.DefaultLoadControl.Builder().setBufferDurationsMs(15_000, 60_000, 500, 1_500).build())
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_LOCAL)
        .build()

    private var tracks: List<Track> = emptyList() // in playback order (== exo media items)
    private var original: List<Track> = emptyList() // context order, restored when shuffle is turned off

    // Jam: when set, user actions are sent to the server instead of applied locally
    var jamSend: ((String, JSONObject) -> Unit)? = null
    val jam = MutableStateFlow<JamState?>(null)
    val drift = MutableStateFlow(0L)
    var serverNow: () -> Long = { System.currentTimeMillis() }
    var onStateChanged: (() -> Unit)? = null

    /** The song plays there now (see OfficialDeck.kt); ExoPlayer stays stopped at the same place of the queue. */
    val official = MutableStateFlow(false)
    val deck = OfficialDeck(android.os.SystemClock::elapsedRealtime, FromDeck())
    private inner class FromDeck : OfficialDeck.Listener {
        override fun changed() = publish()
        override fun started() { failStreak = 0; ui.update { it.copy(error = null) }; warmNext(); topUpRadio() }
        override fun need(round: Int, session: Int) {
            val w = current()?.let { api.online.wantOf(it) }
            scope.launch {
                val r = catching { w?.let { api.online.uploads(it, others = round > 0) }.orEmpty() }
                deck.give(r.getOrDefault(emptyList()), session, r.exceptionOrNull()?.takeIf { round == 0 }?.let(::friendlyError))
            }
        }
        override fun ended() {
            when {
                sleep.value.endOfTrack -> { exo.pauseAtEndOfMediaItems = false; sleepEndOfTrack() }
                exo.hasNextMediaItem() -> goTo(exo.currentMediaItemIndex + 1, true)
                ui.value.shuffle == Shuffle.SMART -> current()?.let { startRadio(it) }
            }
        }
        override fun gaveUp(message: String) {
            val t = current(); val play = deck.wanted; closeOfficial()
            ui.update { it.copy(error = message) }
            toasts.tryEmit(if (t != null && exo.mediaItemCount > 1) "$message: ${t.title}" else message)
            if (++failStreak < 6 && exo.hasNextMediaItem()) goTo(exo.currentMediaItemIndex + 1, play)
            publish()
        }
    }

    init {
        dsp.attach(exo.audioSessionId)
        applyDsp()
        // pictures are decoded only while somebody watches (see "watching"): a muxed file otherwise gives just its sound
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
        exo.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(size: androidx.media3.common.VideoSize) { if (size.width > 0 && size.height > 0) picture.update { it.copy(ratio = size.width * size.pixelWidthHeightRatio / size.height) } }
            override fun onRenderedFirstFrame() { picture.update { it.copy(ready = true) } }
            override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                if (swapping) return   // the same song, with or without its picture
                closeOfficial()
                if (held(item)) scope.launch { if (held(exo.currentMediaItem)) openHeld() }   // once whoever changed the song is done
                picture.value = Picture(); video.value = null
                if (watching.value) scope.launch { showPicture() }
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && abMissedEnd()) return
                abForTrack()
                finishScrobble(completed = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
                startScrobble()
                applyDsp()
                loadGain()
                publish()
                if (restoring) return   // nobody pressed play yet: nothing goes to the internet
                warmNext()
                current()?.let { api.prefetchLyrics(it, tracks.getOrNull(exo.currentMediaItemIndex + 1)) }
                if (exo.playbackState == Player.STATE_READY && !held(item)) topUpRadio()
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying && playedMs == 0L && playingSince == 0L) scrobbleStart = Instant.now().toString()   // it may have waited paused since the app opened
                accumulate(); publish()
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) sleepEndOfTrack()
                publish()
            }
            override fun onPlaybackStateChanged(state: Int) {
                picture.update { it.copy(waiting = state == Player.STATE_BUFFERING) }
                if (state == Player.STATE_READY && !held(exo.currentMediaItem)) {
                    failStreak = 0; current()?.let { refreshed.remove(it.id) }
                    if (ui.value.error != null) ui.update { it.copy(error = null) }
                    topUpRadio()   // the Mix is fetched once the song plays: the first song gets the network to itself
                }
                if (state == Player.STATE_ENDED && !sleep.value.endOfTrack && abMissedEnd()) return
                if (state == Player.STATE_ENDED) {
                    finishScrobble(true)
                    if (sleep.value.endOfTrack) sleepEndOfTrack()
                    else if (ui.value.shuffle == Shuffle.SMART) current()?.let { startRadio(it) }
                }
                publish()
            }
            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) abSync()
            }
            override fun onPlayerError(error: PlaybackException) = recover(error)
            override fun onAudioSessionIdChanged(audioSessionId: Int) { dsp.attach(audioSessionId) }
        })
        scope.launch { dsp.state.collect { applyDsp(); loadGain() } }
        scope.launch { while (isActive) { delay(500); jamTick(); deck.tick() } }
        scope.launch { while (isActive) { delay(10_000); if (exo.isPlaying || deck.wantsPlay) savePlace() } }
    }

    /** Songs from the internet take a moment to resolve (match + stream URL): do the next one while this one plays. */
    /** ReplayGain is read from the file's tags when a song starts (the next one is read ahead, so it starts at its level). */
    private fun loadGain() {
        if (!dsp.state.value.replayGain) return
        val t = current() ?: return
        val nxt = tracks.getOrNull(exo.currentMediaItemIndex + 1)
        scope.launch {
            if (api.knownGain(t) == null) { api.replayGain(t); if (current()?.id == t.id) applyDsp() }
            nxt?.let { api.replayGain(it) }
        }
    }

    private fun warmNext() {
        holdNext()
        val nxt = tracks.getOrNull(exo.currentMediaItemIndex + 1) ?: return
        nxt.localUri?.takeIf { it.startsWith(Online.SCHEME + ":") }?.let { api.online.prefetch(Uri.parse(it)) }
    }

    // ---------------------------------------------------------------- playback errors: tell the user, retry once, move on
    private var failStreak = 0
    private val refreshed = mutableSetOf<Int>()

    private fun httpRefused(e: Throwable?): Boolean = generateSequence(e) { it.cause }.take(8)
        .any { it is HttpDataSource.InvalidResponseCodeException && (it.responseCode == 403 || it.responseCode == 410) }

    /** Index of the queue entry that failed (a source error names its period; anything else is the current one). */
    private fun failedIndex(error: PlaybackException): Int {
        val uid = (error as? ExoPlaybackException)?.mediaPeriodId?.periodUid ?: return exo.currentMediaItemIndex
        val tl = exo.currentTimeline
        val p = tl.getIndexOfPeriod(uid)
        return if (p == C.INDEX_UNSET) exo.currentMediaItemIndex else tl.getPeriod(p, Timeline.Period()).windowIndex
    }

    private fun messageFor(error: PlaybackException): String {
        val chain = generateSequence<Throwable>(error) { it.cause }.take(8).toList()
        chain.firstOrNull { it is StreamResolveException }?.let { return it.message ?: friendlyError(it) }
        return when {
            httpRefused(error) -> tr("O servidor recusou o áudio dessa música", "The server refused the audio of this song")
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> com.rizetune.app.data.noInternet()
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> tr("A conexão caiu, tente de novo", "The connection dropped, try again")
            error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> tr("O arquivo dessa música não existe mais", "The file of this song no longer exists")
            error.errorCode == PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> tr("Sem permissão para ler esse arquivo", "No permission to read this file")
            error.errorCode in 3000..3999 || error.errorCode in 4000..4999 -> tr("Formato de áudio não suportado neste aparelho", "This device does not support this audio format")
            else -> tr("Não deu para tocar essa música", "Couldn't play this song")
        }
    }

    /** Never a silent stop: a refused URL is re-resolved and resumed at the same point once; otherwise the user is
     *  told why and the queue moves on (up to 3 failures in a row, so a dead connection doesn't run through the list). */
    private fun recover(error: PlaybackException) {
        val i = failedIndex(error)
        val t = tracks.getOrNull(i)
        val cur = exo.currentMediaItemIndex
        // what went wrong, without addresses: they are signed
        android.util.Log.w("RizeTune", "player: ${error.errorCodeName} at entry $i of ${tracks.size}, playing $cur: " +
            generateSequence<Throwable>(error) { it.cause }.take(8).joinToString(" < ") { "${it.javaClass.simpleName}: ${it.message?.replace(Regex("https?://\\S+"), "<url>")?.take(160)}" })
        if (t != null && jamSend == null && refusedByCheck(error) && api.online.wantOf(t) != null) {
            // YouTube refuses this network, not the song: its official player can still play it
            if (i == cur) { openOfficial(t, exo.playWhenReady); return }
            if (i > cur && cur >= 0) { hold(i, t); exo.prepare(); return }
        }
        if (t != null && i == cur && hasPicture(exo.currentMediaItem?.localConfiguration?.uri)) {   // maybe only the picture failed: the sound goes on alone
            noPicture += t.id; picture.update { it.copy(failed = true) }
            swapSource(item(t)); exo.prepare(); showPicture()
            toasts.tryEmit(tr("Não deu para abrir o vídeo, o áudio continua", "Couldn't open the video, the sound goes on"))
            return
        }
        if (jamSend == null && t != null && httpRefused(error) && refreshed.add(t.id)) {
            t.localUri?.let { api.online.invalidate(Uri.parse(it)) }
            // an upcoming song failed while preloading: prepare again where the current one is, never cut it
            if (i == cur) exo.seekTo(i, exo.currentPosition)
            exo.prepare()
            return
        }
        val msg = messageFor(error)
        if (jamSend == null && t != null && i > cur && cur >= 0) {
            // the song after this one can't play: take it out of the queue and let the current one go on
            toasts.tryEmit("$msg: ${t.title}")
            exo.removeMediaItem(i); tracks = tracks.toMutableList().apply { removeAt(i) }; dropOriginal(t); queueGen++
            exo.prepare()
            publish(); return
        }
        ui.update { it.copy(error = msg) }
        toasts.tryEmit(if (t != null && exo.mediaItemCount > 1) "$msg: ${t.title}" else msg)
        failStreak++
        if (jamSend == null && failStreak < 3 && i + 1 < exo.mediaItemCount) {
            exo.seekTo(i + 1, 0); exo.prepare(); exo.playWhenReady = true
        }
        publish()
    }

    fun current(): Track? = exo.currentMediaItem?.mediaId?.toIntOrNull()?.let { id -> tracks.getOrNull(exo.currentMediaItemIndex)?.takeIf { it.id == id } ?: tracks.firstOrNull { it.id == id } }
    fun positionMs() = if (deck.isOpen) deck.positionMs() else exo.currentPosition
    /** The place in the song the lyrics follow: with the user's correction (ui/LyricTime.kt). */
    fun lyricMs() = positionMs() + com.rizetune.app.ui.LyricTime.times.shift(current()?.id)
    /** A song still being fetched streams from a growing file: the player's length is only "what arrived so far".
     *  Trust the catalog length unless the file says something close to it (else the bar fills up mid-song). */
    fun durationMs(): Long {
        val meta = current()?.durationMs ?: 0L
        if (deck.isOpen) return deck.durationMs.takeIf { it > 0 } ?: meta
        val real = exo.duration.takeIf { it > 0 } ?: return meta
        return if (meta > 0 && real < meta - 2000) meta else real
    }
    /** "Playing" for the UI = the user wants it to play (also while it buffers), minus a fade-out in progress. */
    private fun wantsPlay() = if (deck.isOpen) deck.wantsPlay else exo.playWhenReady && exo.playbackState != Player.STATE_ENDED && exo.playbackState != Player.STATE_IDLE && !pausing

    // ---------------------------------------------------------------- YouTube's official player, for a song this network is refused
    private var officialTold = false
    /** The app is on the screen, in a window where the player fits. Something of the app over it (the visualizer) is closed when it opens. */
    var onScreen = false
    private fun openOfficial(t: Track, play: Boolean) {
        // it may not play with the app off the screen: a song that is on the phone goes first
        if (!onScreen && play) (exo.currentMediaItemIndex + 1 until tracks.size).firstOrNull { api.online.wantOf(tracks[it]) == null }?.let { goTo(it, true); return }
        val at = exo.currentPosition
        official.value = true; ab.value = Ab(); armLoop(); fadeJob?.cancel(); fadeLevel = 1f; pausing = false; pushVolume()
        deck.open(at, play)
        exo.playWhenReady = false; exo.stop()
        publish()
        if (!officialTold) { officialTold = true; toasts.tryEmit(tr("Áudio recusado nesta internet: tocando pelo player oficial do YouTube", "Sound refused on this connection: playing in YouTube's official player")) }
    }
    private fun closeOfficial() { if (deck.isOpen) { deck.close(); official.value = false } }
    private fun goTo(i: Int, play: Boolean) { closeOfficial(); exo.seekTo(i, 0); exo.prepare(); exo.playWhenReady = play }

    /** An upcoming song was refused while it was being prepared: it stays in the queue, silent, and opens in the official player when its turn comes. */
    private fun hold(i: Int, t: Track) {
        val it = item(t); val uri = it.localConfiguration?.uri ?: return
        exo.replaceMediaItem(i, it.buildUpon().setUri(uri.buildUpon().authority(Online.OFFICIAL).build()).build())
    }
    /** Nobody asks for audio now: without this ExoPlayer would try the next song and stop the one that is playing to say it failed. */
    private fun holdNext() {
        val i = exo.currentMediaItemIndex + 1; val t = tracks.getOrNull(i) ?: return
        if (api.online.restingMs() > 0 && jamSend == null && api.online.wantOf(t)?.let { !api.online.known(it) } == true && !held(exo.getMediaItemAt(i))) hold(i, t)
    }
    private fun held(it: MediaItem?) = it?.localConfiguration?.uri?.let { u -> u.scheme == Online.SCHEME && u.authority == Online.OFFICIAL } == true
    private fun openHeld() {
        val t = current() ?: return
        if (api.online.restingMs() > 0) return openOfficial(t, exo.playWhenReady)
        swapSource(item(t)); exo.prepare()   // the rest is over: the usual way again
    }

    // ---------------------------------------------------------------- watching: a video's picture over the sound that is already playing
    /** What is on the screen: its shape, whether the first image arrived, whether there is none to show, and whether it stopped to load. */
    data class Picture(val ratio: Float = 16f / 9, val ready: Boolean = false, val failed: Boolean = false, val waiting: Boolean = false)
    /** Chapters and the rest of the video being watched. */
    val video = MutableStateFlow<com.rizetune.app.data.VideoInfo?>(null)
    /** The sharpest picture the user wants, in lines; 0 = the app decides by the network. */
    val lines = MutableStateFlow(settings.getInt("rt_video_lines", 0))
    fun pickLines(n: Int) {
        lines.value = n; settings.edit { putInt("rt_video_lines", n) }
        val t = current() ?: return; val now = pictureLines(exo.currentMediaItem?.localConfiguration?.uri) ?: return
        if (now != wantedLines()) swapSource(item(t, picture = true))
    }
    private fun wantedLines() = lines.value.takeIf { it > 0 } ?: api.online.autoLines()
    val picture = MutableStateFlow(Picture())
    /** The user wants to see the video, now and in the ones that follow. */
    val watching = MutableStateFlow(false)
    private var screens = 0         // places that show the picture right now; with none (app in the background) only the sound is fetched
    private var swapping = false
    private val noPicture = mutableSetOf<Int>()
    fun watch(on: Boolean) { if (on) current()?.let { noPicture -= it.id; picture.update { p -> p.copy(failed = false) } }; watching.value = on; showPicture() }
    fun screen(on: Boolean) {
        screens = (screens + if (on) 1 else -1).coerceAtLeast(0)
        // going in or out of full screen leaves one place for the other: not a reason to stop the picture and fetch it again
        if (screens > 0) showPicture() else scope.launch { delay(800); if (screens == 0) showPicture() }
    }

    /** Turns the picture on or off. The first time in a song its source changes, once the picture is known to be there: the sound barely stops. */
    private fun showPicture() {
        val t = current()
        if (held(exo.currentMediaItem)) return
        val want = watching.value && screens > 0 && t != null && t.video && t.id !in noPicture
        if (exo.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_VIDEO) == want)
            exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !want).build()
        if (!want) { picture.update { it.copy(ready = false) }; return }
        if (hasPicture(exo.currentMediaItem?.localConfiguration?.uri)) return
        scope.launch {
            val want = api.online.wantOf(t!!) ?: return@launch
            val ok = catching { api.online.picture(want, wantedLines()) }
            if (current()?.id == t.id) video.value = api.online.videoInfo(want)
            if (current()?.id != t.id || !watching.value || hasPicture(exo.currentMediaItem?.localConfiguration?.uri)) return@launch
            ok.onSuccess { swapSource(item(t, picture = true)) }
                .onFailure { if (refusedByCheck(it)) { picture.update { p -> p.copy(failed = true) }; return@launch }; noPicture += t.id; picture.update { p -> p.copy(failed = true) }; showPicture(); toasts.tryEmit(tr("Não deu para abrir o vídeo: ${friendlyError(it).replaceFirstChar { c -> c.lowercase() }}", "Couldn't open the video: ${friendlyError(it).replaceFirstChar { c -> c.lowercase() }}")) }
        }
    }
    /** The song playing now, from another source, at the same second. */
    private fun swapSource(to: MediaItem) {
        val i = exo.currentMediaItemIndex; val pos = exo.currentPosition
        swapping = true
        exo.replaceMediaItem(i, to); exo.seekTo(i, pos)
        swapping = false
        abSync(); publish()
    }

    // ---------------------------------------------------------------- the last queue, kept between starts
    private val queueFile = java.io.File(ctx.filesDir, "last-queue.json")
    private val place = ctx.getSharedPreferences("resume", Context.MODE_PRIVATE)
    private var saved: SavedQueue? = null
    private var savedTracks: List<Track>? = null
    private var saveJob: Job? = null
    private var restoring = false
    private val restoreLock = kotlinx.coroutines.sync.Mutex()

    private fun saveSoon() {
        if (restoring || tracks.isEmpty()) return   // an emptied player keeps what was there for the next time
        saveJob?.cancel()
        saveJob = scope.launch { delay(700); savePlace() }
    }
    private suspend fun savePlace() {
        val list = tracks; val i = exo.currentMediaItemIndex; val pos = positionMs(); val t = current() ?: return
        if (jamSend != null || i !in list.indices) return
        if (t.podcast) podcastPlace(t, pos)
        place.edit().putInt("i", i).putInt("id", t.id).putLong("pos", pos).apply()
        if (savedTracks === list && saved?.covers(i) == true) return
        val q = SavedQueue.of(list, i, ui.value.source) { x -> api.online.wantOf(x)?.let(Online::wantJson) }
        saved = q; savedTracks = list
        kotlinx.coroutines.withContext(Dispatchers.IO) { catching { com.rizetune.app.data.writeAtomic(queueFile, q.toJson()) } }
    }
    /** Puts the last queue back in the player, paused where it stopped. True when the player has something to play. */
    suspend fun restoreLast(): Boolean = restoreLock.withLock {
        if (exo.mediaItemCount > 0) return true
        val gen = queueGen
        val q = kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching { SavedQueue.parse(queueFile.readText()) }.getOrNull() } ?: return false
        val found = catching { api.queued(q.entries) }.getOrNull() ?: return false
        if (exo.mediaItemCount > 0 || gen != queueGen) return exo.mediaItemCount > 0   // the user was faster
        val at = place.getInt("i", 0) - q.from
        val list = found.filterNotNull()
        if (list.isEmpty()) return false
        val cur = found.getOrNull(at)
        val start = if (cur != null) found.take(at).count { it != null } else 0
        restoring = true
        tracks = list; original = list
        ui.update { it.copy(source = q.source) }
        exo.setMediaItems(list.map { item(it) }, start, if (cur != null && cur.id == place.getInt("id", 0)) place.getLong("pos", 0) else 0)
        restoring = false
        publish()
        true
    }

    /** Where each podcast episode stopped; one that is nearly over starts again. */
    private val episodes = ctx.getSharedPreferences("episodes", Context.MODE_PRIVATE)
    private fun podcastPlace(t: Track, pos: Long) = episodes.edit().apply { if (pos > 30_000 && pos < durationMs() - 60_000) putLong("${t.id}", pos) else remove("${t.id}") }.apply()
    fun episodePlace(t: Track): Long = if (t.podcast) episodes.getLong("${t.id}", 0) else 0
    /** Podcasts play in order, from where each one stopped, whatever the shuffle setting is. */
    fun playEpisodes(list: List<Track>, index: Int, source: Phrase) = load(list, index, source, Shuffle.OFF)

    private fun publish() {
        saveSoon()
        ui.update { it.copy(track = current(), playing = wantsPlay(), buffering = if (deck.isOpen) deck.waiting else exo.playbackState == Player.STATE_BUFFERING, queue = tracks, index = exo.currentMediaItemIndex) }
        onStateChanged?.invoke()
    }

    private fun item(t: Track, picture: Boolean = false): MediaItem = MediaItem.Builder()
        .setMediaId(t.id.toString())
        .setUri(t.localUri?.let { Uri.parse(if (picture) withPicture(it, wantedLines()) else it) } ?: offline.uriFor(t.id) ?: Uri.parse(api.streamUrl(t.id)))
        .setMediaMetadata(MediaMetadata.Builder().setTitle(t.title).setArtist(t.artist.label).setAlbumTitle(t.album.label)
            .setArtworkUri((t.localArt ?: api.coverUrl(t.album.coverHash, 512))?.let(Uri::parse)).setIsPlayable(true).build())
        .build()

    fun setPace(v: Float) {
        if (current()?.podcast != true) { dsp.update(speed = v); return }
        talkPace = if (kotlin.math.abs(v - 1f) < 0.03f) 1f else v.coerceIn(0.5f, 2f)
        settings.edit { putFloat("rt_talk_pace", talkPace) }; applyDsp()
    }
    /** Twice as fast while a finger holds the video. */
    fun rush(on: Boolean) { if (rushing != on) { rushing = on; applyDsp() } }

    private fun applyDsp() {
        val s = dsp.state.value
        exo.skipSilenceEnabled = s.skipSilence
        pace.value = if (current()?.podcast == true) talkPace else s.speed
        val speed = if (rushing) maxOf(2f, pace.value) else pace.value
        exo.playbackParameters = PlaybackParameters(speed, s.pitch); deck.rate(speed)
        Spectrum.speed = speed
        // ReplayGain (attenuation only) + negative preamp via player volume
        val rg = if (s.replayGain) current()?.let { api.knownGain(it) }?.takeUnless { it.isNaN() } ?: 0.0 else 0.0
        val pre = if (s.enabled && s.preampDb < 0) s.preampDb.toDouble() else 0.0
        baseVolume = 10.0.pow((rg + pre) / 20).toFloat().coerceIn(0f, 1f)
        pushVolume()
    }

    // ---------------------------------------------------------------- click-free transport (short volume fades instead of hard cuts)
    private var baseVolume = 1f
    private var fadeLevel = 1f
    private var fadeJob: kotlinx.coroutines.Job? = null
    private var pausing = false
    private fun pushVolume() { exo.volume = (baseVolume * fadeLevel).coerceIn(0f, 1f); deck.volume(fadeLevel) }
    private fun fadeTo(to: Float, ms: Long, then: (() -> Unit)? = null) {
        fadeJob?.cancel()
        val from = fadeLevel
        fadeJob = scope.launch {
            val steps = (ms / 12).toInt().coerceAtLeast(1)
            for (i in 1..steps) {
                val x = i / steps.toFloat()
                fadeLevel = from + (to - from) * (if (to > from) 1f - (1f - x) * (1f - x) else x * x) // ease-out in, ease-in out
                pushVolume(); delay(12)
            }
            fadeLevel = to; pushVolume()
            then?.invoke()
        }
    }
    /** Wait until the new position is audible, then fade back in. */
    private fun fadeInWhenReady(ms: Long = 160, settle: Long = 40) {
        fadeJob?.cancel()
        fadeJob = scope.launch {
            var waited = 0
            while ((exo.playbackState == Player.STATE_BUFFERING || !exo.isPlaying) && waited < 3000) { delay(8); waited += 8 }
            delay(settle) // the audio output needs a moment to actually start
            fadeTo(1f, ms)
        }
    }
    private fun dipAround(action: () -> Unit) {
        if (!exo.isPlaying || pausing) { action(); return }
        fadeTo(0f, 70) { action(); fadeLevel = 0f; pushVolume(); fadeInWhenReady() }
    }

    // ---------------------------------------------------------------- A-B loop (the web's player.js A-B part): repeat a stretch of the current song
    /** The marks of song [trackId], in ms (null = not marked). Both marks = the loop is on. */
    data class Ab(val trackId: Int? = null, val a: Long? = null, val b: Long? = null) {
        val range get() = if (a != null && b != null) AbLoop.Range(a, b) else null
    }
    val ab = MutableStateFlow(Ab())
    private val abPrefs = ctx.getSharedPreferences("ab_loops", 0)
    /** Remembered loops per song (least recently used first, capped): a loop comes back whenever its song plays again. */
    private var abSaved = AbLoop.read(runCatching { abPrefs.getString("list", null) }.getOrNull())
    private var abMsg: androidx.media3.exoplayer.PlayerMessage? = null
    private var abIndex = -1
    private fun jamOn() = jamSend != null || jam.value != null
    /** The loop of the song playing now, or null (none, another song's marks, or a Jam). */
    private fun looping(): AbLoop.Range? = ab.value.takeIf { !jamOn() && it.trackId != null && it.trackId == current()?.id }?.range
    private fun abStore(id: Int, loop: AbLoop.Range?) {
        abSaved = AbLoop.with(abSaved, id.toString(), loop)
        abPersist()
    }
    private fun abPersist() = abPrefs.edit { putString("list", AbLoop.write(abSaved)) }

    /** A new song: its remembered loop comes back (starting at A), otherwise the marks are cleared. */
    private fun abForTrack() {
        val t = current()
        if (t == null || ab.value.trackId == t.id) { abSync(); return } // the same song again: keep everything
        val s = if (jamOn()) null else AbLoop.find(abSaved, t.id.toString())
        ab.value = Ab(t.id, s?.a, s?.b)
        if (s == null) { armLoop(); return }
        abSaved = AbLoop.touch(abSaved, t.id.toString()); abPersist()
        toasts.tryEmit(tr("Loop A-B lembrado: ${AbLoop.clock(s.a)} a ${AbLoop.clock(s.b)}", "A-B loop remembered: ${AbLoop.clock(s.a)} to ${AbLoop.clock(s.b)}"))
        if (exo.currentPosition < 1000) loopBack(s.a) else abSync() // from the start: right at A; a handoff mid-song keeps its second
    }

    /** One player message at B (minus the fade), re-armed after every seek: no polling. */
    private fun armLoop() {
        abMsg?.cancel(); abMsg = null
        val loop = looping() ?: return
        val i = exo.currentMediaItemIndex.takeIf { it >= 0 } ?: return
        abIndex = i
        abMsg = exo.createMessage { _, _ -> abMsg = null; looping()?.let { if (exo.currentMediaItemIndex == abIndex) loopBack(it.a) } }
            .setLooper(exo.applicationLooper).setPosition(i, AbLoop.armAt(loop)).send()
    }

    /** After a seek or a change of marks: past B goes straight back to A (like the web), otherwise wait for B. */
    private fun abSync() {
        val loop = looping() ?: run { armLoop(); return }
        if (AbLoop.jump(exo.currentPosition, loop) >= 0) loopBack(loop.a) else armLoop()
    }

    /** The jump to A: a very short dip hides the seek (the seek itself re-arms the message). */
    private fun loopBack(a: Long) {
        abMsg?.cancel(); abMsg = null
        if (!exo.isPlaying || pausing) { exo.seekTo(a); return }
        fadeTo(0f, AbLoop.LEAD_MS) { exo.seekTo(a); fadeLevel = 0f; pushVolume(); fadeInWhenReady(48, settle = 8) }
    }

    /** B sat on the very end and the song ran out before the message: back to A instead of the next song / the end. */
    private fun abMissedEnd(): Boolean {
        val s = ab.value; val loop = s.range ?: return false
        if (jamOn() || s.trackId == null || tracks.getOrNull(abIndex)?.id != s.trackId) return false
        if (exo.playbackState != Player.STATE_ENDED && abIndex == exo.currentMediaItemIndex) return false
        exo.seekTo(abIndex, loop.a); exo.play()
        return true
    }

    private fun abAllowed(): Boolean {
        if (deck.isOpen) { toasts.tryEmit(tr("O loop A-B não funciona no player oficial", "The A-B loop doesn't work in the official player")); return false }
        if (!jamOn()) return true
        toasts.tryEmit(tr("O loop A-B fica desligado durante um Jam", "The A-B loop stays off during a Jam")); return false
    }

    /** Marca A or B at the playhead. With both marks the loop starts; a B at or past the playhead goes back to A. */
    fun abMark(which: Char) {
        val t = current() ?: return
        if (!abAllowed()) return
        val dur = durationMs()
        val at = exo.currentPosition.let { if (dur > 0) it.coerceIn(0, dur) else it.coerceAtLeast(0) }
        val s = ab.value.takeIf { it.trackId == t.id } ?: Ab(t.id)
        if (which == 'a') {
            val c = s.b?.let { AbLoop.check(at, it, dur) }
            if (c is AbLoop.Check.Ok) { abApply(t.id, c.range); return }
            ab.value = Ab(t.id, at, null); armLoop()   // a B that no longer fits after the new A is dropped
            toasts.tryEmit(tr("Início marcado em ${AbLoop.clock(at)} · agora marque o fim (B)", "Start marked at ${AbLoop.clock(at)} · now mark the end (B)"))
        } else {
            val a = s.a ?: run { ab.value = Ab(t.id, null, at); armLoop(); toasts.tryEmit(tr("Fim marcado em ${AbLoop.clock(at)} · agora marque o início (A)", "End marked at ${AbLoop.clock(at)} · now mark the start (A)")); return }
            when (val c = AbLoop.check(a, at, dur)) {
                is AbLoop.Check.Ok -> abApply(t.id, c.range)
                is AbLoop.Check.Bad -> toasts.tryEmit(c.message)
            }
        }
    }

    /** Typed times. Ok: the loop is on and, when the playhead is outside it, playback goes to A right away. */
    fun abSet(a: Long?, b: Long?): AbLoop.Check {
        val t = current() ?: return AbLoop.Check.Bad('a', tr("Nada tocando", "Nothing playing"))
        if (deck.isOpen) return AbLoop.Check.Bad('a', tr("O loop A-B não funciona no player oficial", "The A-B loop doesn't work in the official player"))
        if (!abAllowed()) return AbLoop.Check.Bad('a', tr("O loop A-B fica desligado durante um Jam", "The A-B loop stays off during a Jam"))
        val c = AbLoop.check(a, b, durationMs())
        if (c is AbLoop.Check.Ok) {
            if (exo.currentPosition < c.range.a) { ab.value = Ab(t.id, c.range.a, c.range.b); abStore(t.id, c.range); loopBack(c.range.a); abToast(c.range) }
            else abApply(t.id, c.range)
        }
        return c
    }

    private fun abApply(id: Int, loop: AbLoop.Range) {
        ab.value = Ab(id, loop.a, loop.b)
        abStore(id, loop)
        abSync()
        abToast(loop)
    }
    private fun abToast(loop: AbLoop.Range) = toasts.tryEmit(tr("Repetindo ${AbLoop.clock(loop.a)} a ${AbLoop.clock(loop.b)}", "Repeating ${AbLoop.clock(loop.a)} to ${AbLoop.clock(loop.b)}"))

    /** Tirar loop: forget this song's marks (and its remembered loop). */
    fun abClear() {
        val s = ab.value
        if (s.trackId != null) abStore(s.trackId, null)
        ab.value = Ab(current()?.id)
        armLoop()
        toasts.tryEmit(tr("Loop desfeito", "Loop removed"))
    }

    // ---------------------------------------------------------------- sleep timer (mirrors web setSleep): lives here, so it survives the UI closing
    /** endsAt = wall-clock deadline (0 = none); endOfTrack = stop when the current song ends instead of advancing. */
    data class Sleep(val endsAt: Long = 0L, val endOfTrack: Boolean = false)
    val sleep = MutableStateFlow(Sleep())
    /** Messages for the app-wide toast. */
    val toasts = MutableSharedFlow<String>(extraBufferCapacity = 4)
    private var sleepJob: Job? = null
    /** minutes > 0: slow fade-out and pause after that long · SLEEP_END_OF_TRACK: stop at the end of this song · 0: off. */
    fun setSleep(minutes: Int) {
        sleepJob?.cancel(); sleepJob = null
        exo.pauseAtEndOfMediaItems = minutes == SLEEP_END_OF_TRACK
        sleep.value = when {
            minutes > 0 -> Sleep(endsAt = System.currentTimeMillis() + minutes * 60_000L)
            minutes == SLEEP_END_OF_TRACK -> Sleep(endOfTrack = true)
            else -> Sleep()
        }
        if (minutes > 0) sleepJob = scope.launch {
            // wall clock, in short naps: delay() alone runs on uptime, which stops while the phone sleeps
            while (isActive) { val left = sleep.value.endsAt - System.currentTimeMillis(); if (left <= 0) break; delay(left.coerceAtMost(15_000)) }
            sleepJob = null
            sleep.value = Sleep()
            if (deck.isOpen && !deck.seen) deck.pause() else sleepNow()   // off the screen it is already silent: it must not come back playing
        }
    }
    private fun sleepNow() {
        if (!wantsPlay()) return
        if (jamSend != null) { pause(); toasts.tryEmit(tr("Timer: boa noite", "Timer: good night")); return }
        // a slow 8 s fade, then pause (the next ▶ fades back in as usual)
        fadeTo(0f, 8000) { deck.pause(); if (exo.playWhenReady) exo.pause(); fadeLevel = 1f; pushVolume(); publish(); toasts.tryEmit(tr("Timer: boa noite", "Timer: good night")) }
    }
    private fun sleepEndOfTrack() {
        if (!sleep.value.endOfTrack) return
        exo.pauseAtEndOfMediaItems = false
        sleep.value = Sleep()
        toasts.tryEmit(tr("Timer: fim da faixa", "Timer: end of the song"))
    }

    // ---------------------------------------------------------------- queue & shuffle
    private fun realShuffle(list: List<Track>, first: Track?): List<Track> {
        val rest = list.filter { it !== first }.shuffled().toMutableList() // Fisher–Yates
        val out = mutableListOf<Track>().apply { first?.let(::add) }
        while (rest.isNotEmpty()) {
            val prev = out.lastOrNull()?.artist?.id
            val k = rest.indexOfFirst { it.artist.id != prev }.takeIf { it >= 0 } ?: 0
            out += rest.removeAt(k)
        }
        return out
    }

    /** Bumped whenever the queue is replaced or edited: a reorder computed for an older queue is thrown away. */
    private var queueGen = 0
    private var reorderJob: Job? = null

    private fun persistShuffle(mode: Shuffle) {
        ctx.getSharedPreferences("settings", 0).edit().putString("shuffle", mode.name).apply()
        ui.update { it.copy(shuffle = mode) }
    }

    /** [shuffle]: switch the mode for this list (the "Aleatório" / "Smart" buttons) without reordering the old queue first. */
    fun playContext(list: List<Track>, index: Int, source: Phrase, shuffle: Shuffle? = null) {
        shuffle?.let(::persistShuffle)
        load(list, index, source, ui.value.shuffle)
    }

    private fun load(list: List<Track>, index: Int, source: Phrase, mode: Shuffle) {
        if (list.isEmpty()) return
        radioGen++; radioOn = false; failStreak = 0   // anything the user picks ends the search radio / online list
        jamSend?.let { send -> send("jam.load", JSONObject().put("trackId", list[index.coerceAtLeast(0)].id).put("positionMs", 0)); return }
        reorderJob?.cancel()
        val gen = ++queueGen
        scope.launch {
            val first = if (index >= 0) list[index] else if (mode == Shuffle.OFF) list[0] else list.random()
            val ordered = when (mode) {
                Shuffle.OFF -> list
                Shuffle.REAL -> realShuffle(list, first)
                Shuffle.SMART -> catching {
                    val o = reorderById(list, api.smartShuffle(list.map { it.id })) { it.id }
                    listOf(first) + o.filter { it !== first }
                }.getOrElse { realShuffle(list, first) }
            }
            if (gen != queueGen) return@launch   // another list was picked while this one was being ordered
            val start = if (mode == Shuffle.OFF) ordered.indexOf(first) else 0
            tracks = ordered; original = list
            ui.update { it.copy(source = source, error = null) }
            exo.setMediaItems(ordered.map { item(it) }, start, episodePlace(first))
            exo.prepare(); exo.play()
            publish()
        }
    }

    // ---------------------------------------------------------------- search radio + online lists (everything resolved on the phone)
    private var radioOn = false
    private var radioSeed: Track? = null   // the Mix is fetched for it once its song is playing
    private var radioGen = 0
    private val radioPool = ArrayDeque<com.rizetune.app.data.YtItem>()   // the Mix of the seed, consumed a few at a time

    /** Played from search: this song now, then similar ones (YouTube Mix; the phone's own library when offline), refilled as it plays. */
    fun playWithRadio(t: Track) {
        if (t.podcast) return playEpisodes(listOf(t), 0, both("Podcasts"))
        radioPool.clear()
        playContext(listOf(t), 0, both("Rádio • ${t.title}", "Radio • ${t.title}"))
        radioOn = true
        radioSeed = t
    }

    /** The Mix of the seed, fetched once the seed is audible (never competing with the first song's own lookup). */
    private fun fetchMix(t: Track) {
        radioSeed = null
        val gen = radioGen
        scope.launch {
            val mix = catching { api.online.similar(t) }.getOrDefault(emptyList())
            if (gen != radioGen) return@launch
            if (mix.isNotEmpty()) { radioPool.addAll(mix.shuffled()); topUpRadio(force = true) }
            else catching { api.radio(if (t.id > 0) t.id else 0) }.onSuccess { more -> if (gen == radioGen) appendFresh(more.take(10)) }
        }
    }

    private fun topUpRadio(force: Boolean = false) {
        if (!radioOn || jamSend != null) return
        radioSeed?.let { seed -> if (current()?.id == seed.id && (deck.started || exo.playbackState == Player.STATE_READY)) fetchMix(seed); return }
        if (radioPool.isEmpty()) return
        val left = tracks.size - 1 - exo.currentMediaItemIndex
        if (!force && left > 2) return
        // queue entries are lazy: nothing is resolved until the player gets near them
        val have = tracks.mapNotNull { it.raw.optString("ytUrl").takeIf { u -> u.isNotEmpty() } }.toSet()
        val add = mutableListOf<Track>()
        while (add.size < 4 && radioPool.isNotEmpty()) {
            val y = radioPool.removeFirst()
            if (y.url !in have) add += api.online.streamTrack(api.online.wantOf(y))
        }
        if (appendFresh(add)) warmNext()
    }

    /** Append what isn't queued yet; false when nothing was added. */
    private fun appendFresh(list: List<Track>): Boolean {
        if (exo.mediaItemCount == 0) return false
        val have = tracks.map { it.id }.toSet()
        val fresh = list.filter { it.id !in have }
        if (fresh.isEmpty()) return false
        exo.addMediaItems(fresh.map { item(it) })
        tracks = tracks + fresh; original = original + fresh; queueGen++
        publish(); return true
    }

    /** A YouTube playlist: queued whole and at once; each song is resolved only when the player gets to it
     *  (the next one ahead of time), so a 150-song list costs no burst of requests. */
    fun playOnline(items: List<com.rizetune.app.data.YtItem>, source: Phrase) {
        val list = items.map { api.online.streamTrack(api.online.wantOf(it)) }.distinctBy { it.id }
        if (list.isEmpty()) return
        radioPool.clear()
        playContext(list, 0, source)
    }

    fun addToQueue(list: List<Track>, next: Boolean) {
        jamSend?.let { send -> list.forEach { send("jam.enqueue", JSONObject().put("trackId", it.id)) }; return }
        if (exo.mediaItemCount == 0) return playContext(list, 0, both("Fila", "Queue"))
        val at = if (next) exo.currentMediaItemIndex + 1 else exo.mediaItemCount
        exo.addMediaItems(at, list.map { item(it) })
        // the context order gets them too (right after the current song for "next"), so turning shuffle off keeps them
        val curT = tracks.getOrNull(exo.currentMediaItemIndex)
        val o = curT?.let { c -> original.indexOfFirst { it === c }.takeIf { it >= 0 } ?: original.indexOf(c) } ?: -1
        original = original.toMutableList().apply { if (next && o >= 0) addAll(o + 1, list) else addAll(list) }
        tracks = tracks.toMutableList().apply { addAll(at.coerceAtMost(size), list) }
        queueGen++; holdNext()
        publish()
    }

    fun removeAt(i: Int) {
        if (i <= exo.currentMediaItemIndex || i >= exo.mediaItemCount) return
        val t = tracks.getOrNull(i)
        exo.removeMediaItem(i); tracks = tracks.toMutableList().apply { removeAt(i) }
        t?.let(::dropOriginal); queueGen++
        publish()
    }

    /** A song taken out of the queue leaves the context order too (else turning shuffle off brings it back). */
    private fun dropOriginal(t: Track) {
        val k = original.indexOfFirst { it === t }.takeIf { it >= 0 } ?: original.indexOf(t)
        if (k >= 0) original = original.toMutableList().apply { removeAt(k) }
    }

    fun setShuffle(mode: Shuffle) {
        persistShuffle(mode)
        val cur = exo.currentMediaItemIndex
        if (jamSend != null || cur < 0 || exo.mediaItemCount <= cur + 1) return
        reorderJob?.cancel()
        val gen = ++queueGen
        reorderJob = scope.launch {
            val upcoming = tracks.drop(cur + 1)
            val reordered = when (mode) {
                Shuffle.OFF -> { val c = tracks[cur]; val cur0 = original.indexOfFirst { it === c }.takeIf { it >= 0 } ?: original.indexOf(c); keepAll(original.drop(cur0 + 1), upcoming) }
                Shuffle.REAL -> realShuffle(upcoming, null)
                Shuffle.SMART -> catching { reorderById(upcoming, api.smartShuffle(upcoming.map { it.id })) { it.id } }.getOrElse { realShuffle(upcoming, null) }
            }
            // the queue changed (new list, song added/removed, skipped ahead) while this was computed: keep what is there
            if (gen != queueGen || exo.currentMediaItemIndex != cur || exo.mediaItemCount != tracks.size) return@launch
            exo.removeMediaItems(cur + 1, exo.mediaItemCount)
            exo.addMediaItems(reordered.map { item(it) })
            tracks = tracks.take(cur + 1) + reordered
            holdNext(); publish()
        }
    }
    fun cycleShuffle() = setShuffle(when (ui.value.shuffle) { Shuffle.OFF -> Shuffle.REAL; Shuffle.REAL -> Shuffle.SMART; Shuffle.SMART -> Shuffle.OFF })

    fun startRadio(seed: Track) = scope.launch {
        catching { api.radio(seed.id) }.onSuccess { list ->
            if (list.isEmpty()) return@onSuccess
            // the radio is already in order (most similar first): played as is, the shuffle setting stays
            load(list, 0, both("Rádio • ${seed.title}", "Radio • ${seed.title}"), Shuffle.OFF)
        }
    }

    // ---------------------------------------------------------------- transport (Jam-aware)
    private fun jam(action: String, data: JSONObject = JSONObject()): Boolean { val s = jamSend ?: return false; s(action, data); return true }
    fun toggle() {
        val playing = wantsPlay() // buffering counts as playing: the button can always pause
        if (jam(if (playing) "jam.pause" else "jam.play")) return
        if (deck.isOpen) { if (playing) deck.pause() else { fadeJob?.cancel(); fadeLevel = 1f; pushVolume(); deck.play() }; return }
        if (playing) {
            pausing = true; publishPausing(true)
            fadeTo(0f, 120) { pausing = false; exo.pause(); fadeLevel = 1f; pushVolume() }
        } else if (pausing) {
            pausing = false; publishPausing(false); fadeTo(1f, 140)
        } else {
            if (exo.playbackState == Player.STATE_IDLE) { exo.prepare(); warmNext(); current()?.let { api.prefetchLyrics(it, tracks.getOrNull(exo.currentMediaItemIndex + 1)) } }
            fadeJob?.cancel(); fadeLevel = 0f; pushVolume()
            exo.play(); fadeInWhenReady(200)
        }
    }
    private fun publishPausing(p: Boolean) { ui.update { it.copy(playing = !p && exo.playWhenReady) }; onStateChanged?.invoke() }
    fun play() { if (exo.mediaItemCount > 0 && !wantsPlay()) toggle() }
    fun pause() { if (deck.isOpen && jamSend == null) deck.pause() else if (wantsPlay()) toggle() }   // also off the screen, where it is only waiting to go on
    fun next() { if (jam("jam.next", JSONObject().put("fromTrackId", current()?.id))) return; if (deck.isOpen && exo.hasNextMediaItem()) return goTo(exo.currentMediaItemIndex + 1, deck.wanted); if (exo.hasNextMediaItem()) dipAround { exo.seekToNextMediaItem() } else current()?.let { if (ui.value.shuffle == Shuffle.SMART) startRadio(it) } }
    fun prev() {
        if (jam("jam.prev")) return
        if (deck.isOpen) { if (deck.positionMs() > 3000 || !exo.hasPreviousMediaItem()) deck.seek(0) else goTo(exo.currentMediaItemIndex - 1, deck.wanted); return }
        dipAround { if (exo.currentPosition > 3000 || !exo.hasPreviousMediaItem()) exo.seekTo(0) else exo.seekToPreviousMediaItem() }
    }
    fun seekTo(ms: Long) { if (jam("jam.seek", JSONObject().put("positionMs", ms))) return; if (deck.isOpen) return deck.seek(ms); dipAround { exo.seekTo(ms) }; onStateChanged?.invoke() }
    fun jumpTo(i: Int) { if (i in 0 until exo.mediaItemCount) { if (deck.isOpen) return goTo(i, true); dipAround { exo.seekTo(i, 0); exo.play() }; if (!exo.isPlaying) exo.play() } }

    /** Load a list without touching shuffle state (Connect handoff / Jam). */
    fun loadExternal(list: List<Track>, index: Int, positionMs: Long, play: Boolean, source: Phrase) {
        radioGen++; radioOn = false; queueGen++; reorderJob?.cancel()
        tracks = list; original = list
        ui.update { it.copy(source = source) }
        exo.setMediaItems(list.map { item(it) }, index, positionMs)
        exo.prepare(); exo.playWhenReady = play
        publish()
    }

    /** Swap stream → local file when a download completes for an upcoming item. */
    fun refreshSources() {
        val cur = exo.currentMediaItemIndex
        for (i in cur + 1 until exo.mediaItemCount) tracks.getOrNull(i)?.let { if (offline.isOffline(it.id)) exo.replaceMediaItem(i, item(it)) }
    }

    // ---------------------------------------------------------------- scrobbling (offline queue)
    private var scrobbleTrack: Track? = null
    private var scrobbleStart: String? = null
    private var playedMs = 0L
    private var playingSince = 0L
    private fun accumulate() {
        val now = System.currentTimeMillis()
        if (playingSince > 0) playedMs += now - playingSince
        playingSince = if (exo.isPlaying) now else 0
    }
    private fun startScrobble() { scrobbleTrack = current(); scrobbleStart = Instant.now().toString(); playedMs = 0; playingSince = if (exo.isPlaying) System.currentTimeMillis() else 0 }
    private fun finishScrobble(completed: Boolean) {
        accumulate()
        val t = scrobbleTrack ?: return
        if (t.id < 0) { scrobbleTrack = null; return } // device files aren't in the server catalog
        val played = playedMs
        scrobbleTrack = null
        if (played < 1000) return
        val j = jam.value
        scrobbler.add(JSONObject().put("clientEventId", UUID.randomUUID().toString()).put("trackId", t.id).put("startedAt", scrobbleStart)
            .put("playedMs", played).put("completed", completed || played > t.durationMs * 0.9).put("skipped", !completed && played < 15000)
            .put("device", "android").put("source", if (j != null) "jam" else when (ui.value.shuffle) { Shuffle.OFF -> "library"; Shuffle.REAL -> "shuffle"; Shuffle.SMART -> "smart" })
            .apply { if (j != null) put("jamId", j.code) })
    }

    // ---------------------------------------------------------------- Jam sync: <40 ms ignore · 40–180 ms ±2% speed · >180 ms seek
    private var loadingJamTrack: Int? = null
    fun applyJam(state: JamState?, resolve: suspend (Int) -> Track) {
        jam.value = state
        armLoop() // a Jam keeps everyone at the same second: no A-B loop while it lasts
        if (state == null) { exo.playbackParameters = PlaybackParameters(dsp.state.value.speed, dsp.state.value.pitch); return }
        val tid = state.trackId ?: return
        if (current()?.id != tid && loadingJamTrack != tid) {
            loadingJamTrack = tid
            scope.launch {
                runCatching { resolve(tid) }.onSuccess { t -> loadExternal(listOf(t), 0, expected(state).coerceAtLeast(0), state.playing, both("Jam • ${state.code}")) }
                loadingJamTrack = null
            }
        } else jamTick(hard = true)
    }
    private fun expected(j: JamState) = if (j.playing) j.positionMs + (serverNow() - j.anchor) else j.positionMs
    private fun jamTick(hard: Boolean = false) {
        val j = jam.value ?: return
        if (current()?.id != j.trackId || exo.playbackState != Player.STATE_READY) return
        val exp = expected(j)
        if (!j.playing) { if (exo.playWhenReady) exo.pause(); if (abs(exo.currentPosition - exp) > 250) exo.seekTo(exp); drift.value = 0; return }
        if (exp < 0) { exo.pause(); return }
        if (!exo.playWhenReady) { exo.seekTo(exp); exo.play() }
        val diff = exo.currentPosition - exp
        drift.value = diff
        val base = PlaybackParameters(1f, 1f)
        exo.playbackParameters = when {
            hard || abs(diff) > 180 -> { exo.seekTo(exp); base }
            abs(diff) > 40 -> PlaybackParameters(if (diff > 0) 0.98f else 1.02f, 1f)
            else -> base
        }
    }

    /** Notification swiped away (or a "stop" from Bluetooth/lock screen): stop and clear the queue so the mini player goes away. */
    fun dismiss() {
        radioGen++; radioOn = false; setSleep(0); queueGen++; reorderJob?.cancel(); watching.value = false
        exo.stop(); exo.clearMediaItems() // the item transition to null closes the scrobble
        tracks = emptyList(); original = emptyList()
        publish()
    }

    fun release() { sleepJob?.cancel(); dsp.release(); exo.release() }
}
