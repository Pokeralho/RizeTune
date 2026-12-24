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
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.rizetune.app.Phrase
import com.rizetune.app.both
import com.rizetune.app.tr
import com.rizetune.app.data.label
import com.rizetune.app.data.Api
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
    val ui = MutableStateFlow(PlayerUi(shuffle = runCatching { Shuffle.valueOf(ctx.getSharedPreferences("settings", 0).getString("shuffle", "OFF")!!) }.getOrDefault(Shuffle.OFF)))

    private val http = DefaultHttpDataSource.Factory().setUserAgent("RizeTune-Android/1.0").setAllowCrossProtocolRedirects(true)
    private val authed = ResolvingDataSource.Factory(http) { spec ->
        val h = api.authHeader()
        if (h != null && spec.uri.scheme?.startsWith("http") == true) spec.withAdditionalHeaders(mapOf("Authorization" to h)) else spec
    }
    val exo: ExoPlayer = ExoPlayer.Builder(ctx, object : androidx.media3.exoplayer.DefaultRenderersFactory(ctx) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): androidx.media3.exoplayer.audio.AudioSink =
                SyncedSink(androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                    .setAudioProcessors(arrayOf<androidx.media3.common.audio.AudioProcessor>(androidx.media3.exoplayer.audio.TeeAudioProcessor(Spectrum)))
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams).build())
        })
        .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(ctx, authed)))
        // start as soon as ~0.5 s is buffered (default waits 2.5 s) — the source is our own server, rebuffers are rare
        .setLoadControl(androidx.media3.exoplayer.DefaultLoadControl.Builder().setBufferDurationsMs(15_000, 60_000, 500, 1_500).build())
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .build()

    private var tracks: List<Track> = emptyList() // in playback order (== exo media items)
    private var original: List<Track> = emptyList() // context order, restored when shuffle is turned off

    // Jam: when set, user actions are sent to the server instead of applied locally
    var jamSend: ((String, JSONObject) -> Unit)? = null
    val jam = MutableStateFlow<JamState?>(null)
    val drift = MutableStateFlow(0L)
    var serverNow: () -> Long = { System.currentTimeMillis() }
    var onStateChanged: (() -> Unit)? = null

    init {
        dsp.attach(exo.audioSessionId)
        applyDsp()
        exo.addListener(object : Player.Listener {
            override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && abMissedEnd()) return
                abForTrack()
                finishScrobble(completed = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
                startScrobble()
                applyDsp()
                publish()
                warmNext()
                topUpRadio()
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) { accumulate(); publish() }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) sleepEndOfTrack()
                // another app took the audio / headphones unplugged: the Jam tick must not start the speaker again
                if (!playWhenReady && (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS || reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY)) jamHold = true
                publish()
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED && !sleep.value.endOfTrack && abMissedEnd()) return
                if (state == Player.STATE_ENDED) {
                    finishScrobble(true)
                    if (sleep.value.endOfTrack) sleepEndOfTrack()
                    else if (ui.value.shuffle == Shuffle.SMART && !inJam()) current()?.let { startRadio(it) } // in a Jam the server picks what's next
                }
                publish()
            }
            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) abSync()
            }
            override fun onPlayerError(error: PlaybackException) { ui.update { it.copy(error = error.message) }; publish() }
            override fun onAudioSessionIdChanged(audioSessionId: Int) { dsp.attach(audioSessionId) }
        })
        scope.launch { dsp.state.collect { applyDsp() } }
        scope.launch { while (isActive) { delay(500); jamTick() } }
    }

    /** Streaming-only tracks take a few seconds to resolve on the server: ask for the next one early (HEAD). */
    private fun warmNext() {
        val nxt = tracks.getOrNull(exo.currentMediaItemIndex + 1) ?: return
        if (!nxt.remote || offline.isOffline(nxt.id)) return
        val req = okhttp3.Request.Builder().url(api.streamUrl(nxt.id)).head().apply { api.authHeader()?.let { header("Authorization", it) } }.build()
        api.http.newCall(req).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {}
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) { response.close() }
        })
    }

    fun current(): Track? = exo.currentMediaItem?.mediaId?.toIntOrNull()?.let { id -> tracks.getOrNull(exo.currentMediaItemIndex)?.takeIf { it.id == id } ?: tracks.firstOrNull { it.id == id } }
    fun positionMs() = exo.currentPosition
    /** The place in the song the lyrics follow: with the user's correction (ui/LyricTime.kt). */
    fun lyricMs() = positionMs() + com.rizetune.app.ui.LyricTime.times.shift(current()?.id)
    /** A song still being fetched streams from a growing file: the player's length is only "what arrived so far".
     *  Trust the catalog length unless the file says something close to it (else the bar fills up mid-song). */
    fun durationMs(): Long {
        val meta = current()?.durationMs ?: 0L
        val real = exo.duration.takeIf { it > 0 } ?: return meta
        return if (meta > 0 && real < meta - 2000) meta else real
    }
    /** "Playing" for the UI = the user wants it to play (also while it buffers), minus a fade-out in progress. */
    private fun wantsPlay() = exo.playWhenReady && exo.playbackState != Player.STATE_ENDED && exo.playbackState != Player.STATE_IDLE && !pausing

    private fun publish() {
        ui.update { it.copy(track = current(), playing = wantsPlay(), buffering = exo.playbackState == Player.STATE_BUFFERING, queue = tracks, index = exo.currentMediaItemIndex) }
        onStateChanged?.invoke()
    }

    private fun item(t: Track): MediaItem = MediaItem.Builder()
        .setMediaId(t.id.toString())
        .setUri(t.localUri?.let(Uri::parse) ?: offline.uriFor(t.id) ?: Uri.parse(api.streamUrl(t.id)))
        .setMediaMetadata(MediaMetadata.Builder().setTitle(t.title).setArtist(t.artist.label).setAlbumTitle(t.album.label)
            .setArtworkUri((t.localArt ?: api.coverUrl(t.album.coverHash, 512))?.let(Uri::parse)).setIsPlayable(true).build())
        .build()

    private fun applyDsp() {
        val s = dsp.state.value
        // a Jam follows the wall clock: any speed but 1 (or skipped silence) drifts and forces a seek every tick
        val inJam = jam.value != null
        exo.skipSilenceEnabled = s.skipSilence && !inJam
        val speed = if (inJam) 1f else s.speed
        exo.playbackParameters = PlaybackParameters(speed, s.pitch)
        Spectrum.speed = speed
        // ReplayGain (attenuation only) + negative preamp via player volume
        val rg = if (s.replayGain) current()?.replayGainDb ?: 0.0 else 0.0
        val pre = if (s.enabled && s.preampDb < 0) s.preampDb.toDouble() else 0.0
        baseVolume = 10.0.pow((rg + pre) / 20).toFloat().coerceIn(0f, 1f)
        pushVolume()
    }

    // ---------------------------------------------------------------- click-free transport (short volume fades instead of hard cuts)
    private var baseVolume = 1f
    private var fadeLevel = 1f
    /** Lowered while a voice note plays over the music. */
    private var duckLevel = 1f
    /** Set by a Connect remote. */
    private var userVolume = 1f
    private var fadeJob: kotlinx.coroutines.Job? = null
    private var pausing = false
    // every writer goes through here: setting exo.volume elsewhere was undone by the next fade (or restored a stale value)
    private fun pushVolume() { exo.volume = mixVolume(baseVolume, fadeLevel, duckLevel, userVolume) }
    fun duck(on: Boolean) { duckLevel = if (on) DUCK else 1f; pushVolume() }
    fun setVolume(v: Float) { userVolume = v.coerceIn(0f, 1f); pushVolume() }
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
    /** The loop of the song playing now, or null (none, another song's marks, or a Jam). */
    private fun looping(): AbLoop.Range? = ab.value.takeIf { !inJam() && it.trackId != null && it.trackId == current()?.id }?.range
    private fun abStore(id: Int, loop: AbLoop.Range?) {
        abSaved = AbLoop.with(abSaved, id.toString(), loop)
        abPersist()
    }
    private fun abPersist() = abPrefs.edit { putString("list", AbLoop.write(abSaved)) }

    /** A new song: its remembered loop comes back (starting at A), otherwise the marks are cleared. */
    private fun abForTrack() {
        val t = current()
        if (t == null || ab.value.trackId == t.id) { abSync(); return } // the same song again: keep everything
        val s = if (inJam()) null else AbLoop.find(abSaved, t.id.toString())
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
        if (inJam() || s.trackId == null || tracks.getOrNull(abIndex)?.id != s.trackId) return false
        if (exo.playbackState != Player.STATE_ENDED && abIndex == exo.currentMediaItemIndex) return false
        exo.seekTo(abIndex, loop.a); exo.play()
        return true
    }

    private fun abAllowed(): Boolean {
        if (!inJam()) return true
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
            sleepNow()
        }
    }
    private fun sleepNow() {
        if (!wantsPlay()) return
        if (jamSend != null) { pause(); toasts.tryEmit(tr("Timer: boa noite", "Timer: good night")); return }
        // a slow 8 s fade, then pause (the next ▶ fades back in as usual)
        fadeTo(0f, 8000) { if (exo.playWhenReady) exo.pause(); fadeLevel = 1f; pushVolume(); publish(); toasts.tryEmit(tr("Timer: boa noite", "Timer: good night")) }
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

    /** Bumped whenever the queue is replaced: async work started for an older queue must not apply to a newer one.
     *  (Edits reassign `tracks`, which an in-flight reorder checks by identity.) */
    private var queueGen = 0
    private var shuffleGen = 0
    private var contextJob: Job? = null

    /** order: how to arrange the list (default: the user's shuffle setting). Only the latest call applies. */
    fun playContext(list: List<Track>, index: Int, source: Phrase, radio: Boolean = false, order: Shuffle = ui.value.shuffle) {
        if (list.isEmpty()) return
        radioOn = radio
        jamSend?.let { send -> send("jam.load", JSONObject().put("trackId", list[index.coerceIn(0, list.size - 1)].id).put("positionMs", 0)); return }
        val gen = ++queueGen
        contextJob?.cancel()
        contextJob = scope.launch {
            val first = if (index in list.indices) list[index] else if (order == Shuffle.OFF) list[0] else list.random()
            val ordered = when (order) {
                Shuffle.OFF -> list
                Shuffle.REAL -> realShuffle(list, first)
                Shuffle.SMART -> if (list.size <= 2) realShuffle(list, first) else runCatching {
                    val byId = list.associateBy { it.id }
                    val o = api.smartShuffle(list.map { it.id }).mapNotNull { byId[it] }
                    listOf(first) + o.filter { it.id != first.id }
                }.getOrElse { realShuffle(list, first) }
            }
            if (gen != queueGen || jamSend != null) return@launch // a newer request (or a Jam) took over while smart shuffle was asked
            ++queueGen
            val start = if (order == Shuffle.OFF) ordered.indexOf(first) else 0
            tracks = ordered; original = list
            ui.update { it.copy(source = source, error = null) }
            exo.setMediaItems(ordered.map(::item), start, 0)
            exo.prepare(); exo.play()
            publish()
        }
    }

    fun addToQueue(list: List<Track>, next: Boolean) {
        jamSend?.let { send -> list.forEach { send("jam.enqueue", JSONObject().put("trackId", it.id)) }; return }
        if (exo.mediaItemCount == 0) return playContext(list, 0, both("Fila", "Queue"))
        val at = if (next) exo.currentMediaItemIndex + 1 else exo.mediaItemCount
        exo.addMediaItems(at, list.map(::item))
        tracks = tracks.toMutableList().apply { addAll(at.coerceAtMost(size), list) }
        publish()
    }

    fun removeAt(i: Int) {
        if (i <= exo.currentMediaItemIndex || i >= exo.mediaItemCount) return
        exo.removeMediaItem(i); tracks = tracks.toMutableList().apply { removeAt(i) }; publish()
    }

    fun setShuffle(mode: Shuffle) {
        ctx.getSharedPreferences("settings", 0).edit().putString("shuffle", mode.name).apply()
        ui.update { it.copy(shuffle = mode) }
        val cur = exo.currentMediaItemIndex
        if (jamSend != null || cur < 0 || exo.mediaItemCount <= cur + 1) return
        val gen = queueGen; val sg = ++shuffleGen // a mode change must not cancel a playlist that is still loading
        val snapshot = tracks
        scope.launch {
            val upcoming = snapshot.drop(cur + 1)
            val reordered = when (mode) {
                Shuffle.OFF -> { val cur0 = original.indexOf(snapshot[cur]); original.drop(cur0 + 1).filter { it in upcoming } }
                Shuffle.REAL -> realShuffle(upcoming, null)
                Shuffle.SMART -> runCatching { val byId = upcoming.associateBy { it.id }; api.smartShuffle(upcoming.map { it.id }).mapNotNull { byId[it] } }.getOrElse { realShuffle(upcoming, null) }
            }
            // the queue was replaced/edited (or another mode picked) while the server answered: this order is stale
            if (gen != queueGen || sg != shuffleGen || jamSend != null || tracks !== snapshot) return@launch
            // songs may have advanced meanwhile: keep what's playing, reorder only what's still ahead
            val now = exo.currentMediaItemIndex
            if (now < cur || now >= exo.mediaItemCount) return@launch
            val ahead = tracks.drop(now + 1).toSet()
            val rest = reordered.filter { it in ahead }
            exo.removeMediaItems(now + 1, exo.mediaItemCount)
            exo.addMediaItems(rest.map(::item))
            tracks = tracks.take(now + 1) + rest
            ++queueGen
            publish()
        }
    }
    fun cycleShuffle() = setShuffle(when (ui.value.shuffle) { Shuffle.OFF -> Shuffle.REAL; Shuffle.REAL -> Shuffle.SMART; Shuffle.SMART -> Shuffle.OFF })

    // ---------------------------------------------------------------- search radio: the song, then similar ones (random), refilled as it plays
    private var radioOn = false
    private var radioLoading = false
    /** Played from search: this track now, and a never-ending tail of similar songs after it. */
    fun playWithRadio(t: Track) {
        if (jamSend != null) return playContext(listOf(t), 0, both("Busca", "Search"))
        playContext(listOf(t), 0, both("Rádio • ${t.title}", "Radio • ${t.title}"), radio = true)
        topUpRadio(force = true, seed = t)
    }
    private fun topUpRadio(force: Boolean = false, seed: Track? = null) {
        if (!radioOn || radioLoading || jamSend != null) return
        val left = tracks.size - 1 - exo.currentMediaItemIndex
        if (!force && left > 2) return
        val s = seed ?: tracks.lastOrNull() ?: return
        radioLoading = true
        scope.launch {
            runCatching { api.radioSimilar(s.id, tracks.map { it.id } + s.id, 8) }.onSuccess { more ->
                val have = tracks.map { it.id }.toSet()
                val fresh = more.filter { it.id !in have }
                if (radioOn && fresh.isNotEmpty() && s.id in have && !inJam()) { // still the radio it was asked for
                    if (exo.mediaItemCount == 0) { radioLoading = false; return@launch }
                    exo.addMediaItems(fresh.map(::item))
                    tracks = tracks + fresh; original = original + fresh
                    publish()
                }
            }
            radioLoading = false
        }
    }

    /** Never in a Jam: playContext would broadcast jam.load and replace everyone's song. */
    fun startRadio(seed: Track) = scope.launch {
        if (inJam()) return@launch
        val gen = queueGen
        runCatching { api.radio(seed.id) }.onSuccess { list ->
            // the user picked something else while the radio loaded
            if (list.isEmpty() || inJam() || gen != queueGen) return@onSuccess
            playContext(list, 0, both("Rádio • ${seed.title}", "Radio • ${seed.title}"), order = Shuffle.OFF)
        }
    }

    // ---------------------------------------------------------------- transport (Jam-aware)
    private fun jam(action: String, data: JSONObject = JSONObject()): Boolean { val s = jamSend ?: return false; s(action, data); return true }
    private fun inJam() = jamSend != null || jam.value != null
    fun toggle() {
        val playing = wantsPlay() // buffering counts as playing: the button can always pause
        if (!playing) jamHold = false
        if (jam(if (playing) "jam.pause" else "jam.play")) return
        if (playing) {
            pausing = true; publishPausing(true)
            fadeTo(0f, 120) { pausing = false; exo.pause(); fadeLevel = 1f; pushVolume() }
        } else if (pausing) {
            pausing = false; publishPausing(false); fadeTo(1f, 140)
        } else {
            if (exo.playbackState == Player.STATE_IDLE) exo.prepare()
            fadeJob?.cancel(); fadeLevel = 0f; pushVolume()
            exo.play(); fadeInWhenReady(200)
        }
    }
    private fun publishPausing(p: Boolean) { ui.update { it.copy(playing = !p && exo.playWhenReady) }; onStateChanged?.invoke() }
    fun play() { if (!wantsPlay()) toggle() }
    fun pause() { if (wantsPlay()) toggle() }
    /** Notification swiped away: stop and drop the queue so nothing is left "now playing". */
    fun close() { radioOn = false; ++queueGen; contextJob?.cancel(); setSleep(0); pause(); exo.stop(); exo.clearMediaItems(); tracks = emptyList(); publish() }
    fun next() { if (jam("jam.next", JSONObject().put("fromTrackId", current()?.id))) return; if (exo.hasNextMediaItem()) dipAround { exo.seekToNextMediaItem() } else current()?.let { if (ui.value.shuffle == Shuffle.SMART && !inJam()) startRadio(it) } }
    fun prev() { if (jam("jam.prev")) return; dipAround { if (exo.currentPosition > 3000 || !exo.hasPreviousMediaItem()) exo.seekTo(0) else exo.seekToPreviousMediaItem() } }
    fun seekTo(ms: Long) { if (jam("jam.seek", JSONObject().put("positionMs", ms))) return; dipAround { exo.seekTo(ms) }; onStateChanged?.invoke() }
    fun jumpTo(i: Int) { if (i in 0 until exo.mediaItemCount) { dipAround { exo.seekTo(i, 0); exo.play() }; if (!exo.isPlaying) exo.play() } }

    /** Load a list without touching shuffle state (Connect handoff / Jam). */
    fun loadExternal(list: List<Track>, index: Int, positionMs: Long, play: Boolean, source: Phrase) {
        radioOn = false
        ++queueGen; contextJob?.cancel()
        tracks = list; original = list
        ui.update { it.copy(source = source) }
        exo.setMediaItems(list.map(::item), index, positionMs)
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

    /** Music overlays (chat video) pause the player without telling the Jam; the tick must leave it paused. */
    fun holdForOverlay() { jamHold = true; exo.pause() }
    fun releaseOverlay() { jamHold = false; if (jam.value == null) exo.play() } // in a Jam the tick resumes it in sync

    // ---------------------------------------------------------------- Jam sync: <40 ms ignore · 40–180 ms ±2% speed · >180 ms seek
    private var loadingJamTrack: Int? = null
    private var jamLoad: Job? = null
    /** Paused here for a local reason (audio focus lost, headphones out, overlay): only the user's play resumes. */
    private var jamHold = false
    fun applyJam(state: JamState?, resolve: suspend (Int) -> Track) {
        val joining = jam.value == null && state != null
        jam.value = state
        armLoop() // a Jam keeps everyone at the same second: no A-B loop while it lasts
        if (state == null) { jamLoad?.cancel(); jamLoad = null; loadingJamTrack = null; jamHold = false; applyDsp(); return }
        if (joining) { jamHold = false; applyDsp() }
        val tid = state.trackId ?: return
        if (current()?.id == tid) { jamLoad?.cancel(); loadingJamTrack = null; jamTick(hard = true); return }
        if (loadingJamTrack == tid) return
        // two quick states with different songs: only the latest may load (an older resolve finishing last used to win)
        jamLoad?.cancel()
        loadingJamTrack = tid
        jamLoad = scope.launch {
            val t = runCatching { resolve(tid) }.getOrNull()
            if (!isActive || loadingJamTrack != tid) return@launch
            loadingJamTrack = null
            val now = jam.value?.takeIf { it.trackId == tid } ?: return@launch
            if (t != null) loadExternal(listOf(t), 0, expected(now).coerceAtLeast(0), now.playing && !jamHold, both("Jam • ${now.code}"))
        }
    }
    private fun expected(j: JamState) = if (j.playing) j.positionMs + (serverNow() - j.anchor) else j.positionMs
    private fun jamTick(hard: Boolean = false) {
        val j = jam.value ?: return
        if (current()?.id != j.trackId || exo.playbackState != Player.STATE_READY) return
        val exp = expected(j)
        if (!j.playing) { if (exo.playWhenReady) exo.pause(); if (abs(exo.currentPosition - exp) > 250) exo.seekTo(exp); drift.value = 0; return }
        if (exp < 0) { exo.pause(); return }
        if (!exo.playWhenReady) { if (jamHold) { drift.value = 0; return }; exo.seekTo(exp); exo.play() }
        val diff = exo.currentPosition - exp
        drift.value = diff
        val rate = jamSpeed(diff, hard)
        if (rate == null) exo.seekTo(exp)
        // keep the user's pitch; only the speed is the Jam's (see applyDsp)
        val p = PlaybackParameters(rate ?: 1f, dsp.state.value.pitch)
        if (exo.playbackParameters != p) exo.playbackParameters = p
    }

    fun release() { sleepJob?.cancel(); dsp.release(); exo.release() }
}

/** Ducking factor while a voice note plays. */
private const val DUCK = 0.15f

internal fun mixVolume(base: Float, fade: Float, duck: Float, user: Float) = (base * fade * duck * user).coerceIn(0f, 1f)

/** Jam drift correction for `diff` = local - expected position: null = seek (hard sync or > 180 ms),
 *  else the playback speed (2 % nudge between 40 and 180 ms, 1 inside the 40 ms dead zone). */
internal fun jamSpeed(diffMs: Long, hard: Boolean): Float? = when {
    hard || abs(diffMs) > 180 -> null
    abs(diffMs) > 40 -> if (diffMs > 0) 0.98f else 1.02f
    else -> 1f
}
