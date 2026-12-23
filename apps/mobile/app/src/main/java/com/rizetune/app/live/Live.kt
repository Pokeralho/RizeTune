package com.rizetune.app.live

import com.rizetune.app.data.trServer
import com.rizetune.app.both
import com.rizetune.app.tr
import com.rizetune.app.data.Api
import com.rizetune.app.data.Session
import com.rizetune.app.data.Track
import com.rizetune.app.playback.JamState
import com.rizetune.app.playback.PlayerHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

data class Device(val id: String, val name: String, val kind: String, val title: String?, val artist: String?, val playing: Boolean)

/** WebSocket client: Connect (devices, remote control, handoff), Jam (clock-synced shared session), live server events. */
class Live(private val api: Api, private val session: Session, private val hub: PlayerHub) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    @Volatile private var ws: WebSocket? = null
    private var job: Job? = null
    private var clockJob: Job? = null
    val connected = MutableStateFlow(false)
    val devices = MutableStateFlow<List<Device>>(emptyList())
    val events = MutableSharedFlow<JSONObject>(extraBufferCapacity = 64)
    val toasts = MutableSharedFlow<String>(extraBufferCapacity = 8)
    private var offset = 0L
    private val pings = mutableListOf<Pair<Long, Long>>()
    private val trackCache = ConcurrentHashMap<Int, Track>()
    private var jamCode: String? = null

    suspend fun track(id: Int): Track = trackCache[id] ?: api.track(id).also { trackCache[id] = it }

    init {
        hub.serverNow = { System.currentTimeMillis() + offset }
        hub.onStateChanged = { reportState() }
    }

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            var backoff = 1000L
            while (isActive) {
                if (session.token == null) { delay(2000); continue }
                val opened = runCatching { open() }.getOrDefault(false)
                if (opened) { backoff = 1000L; while (isActive && connected.value) delay(1000) }
                delay(backoff); backoff = (backoff * 2).coerceAtMost(30_000)
            }
        }
        clockJob?.cancel() // one clock loop per session, not one more per login
        clockJob = scope.launch { while (isActive) { delay(60_000); if (connected.value) syncClock() } }
    }

    /** Signed out: drop the socket, the device list and any Jam (rejoining belongs to that account). */
    fun stop() {
        job?.cancel(); job = null; clockJob?.cancel(); clockJob = null
        trailing?.cancel(); trailing = null
        ws?.close(1000, "bye"); ws = null
        connected.value = false; devices.value = emptyList()
        if (jamCode != null || hub.jam.value != null) leftJam(null)
    }

    private suspend fun open(): Boolean {
        val ticket = api.wsTicket()
        val url = api.base.replaceFirst("http", "ws") + "/ws?ticket=$ticket"
        val ready = kotlinx.coroutines.CompletableDeferred<Boolean>()
        ws?.close(1000, "reconnect"); ws = null
        // Callbacks of an older socket arrive late (on OkHttp's thread): only the current one may touch state.
        val mine = api.http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (ready.isCompleted) { webSocket.close(1000, null); return } // given up on (cancelled / timed out)
                ws = webSocket // onOpen can fire before newWebSocket() returns
                connected.value = true
                webSocket.send(JSONObject().put("type", "hello").put("deviceId", session.deviceId).put("name", session.deviceName).put("kind", "android").apply { jamCode?.let { put("jam", it) } }.toString())
                scope.launch { syncClock(); reportState() } // the player may only be touched on the main thread
                ready.complete(true)
            }
            override fun onMessage(webSocket: WebSocket, text: String) { if (ws === webSocket) scope.launch { runCatching { handle(JSONObject(text)) } } }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                android.util.Log.i("RT-Live", "closed $code $reason"); ready.complete(false)
                if (ws === webSocket) { ws = null; connected.value = false }
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                android.util.Log.w("RT-Live", "failure ${response?.code}: ${t.message}"); ready.complete(false)
                if (ws === webSocket) { ws = null; connected.value = false }
            }
        })
        if (ws == null) ws = mine
        return try { ready.await() } catch (e: kotlinx.coroutines.CancellationException) {
            ready.complete(false); mine.cancel(); if (ws === mine) ws = null
            throw e
        }
    }

    /** False when nothing could be sent (no socket / not connected): callers tell the user instead of pretending. */
    fun send(m: JSONObject): Boolean = connected.value && ws?.send(m.toString()) == true
    private fun sendOrWarn(m: JSONObject): Boolean = send(m).also { if (!it) toasts.tryEmit(OFFLINE) }

    private fun syncClock() { pings.clear(); scope.launch { repeat(3) { send(JSONObject().put("type", "ping").put("t0", System.currentTimeMillis())); delay(150) } } }

    private suspend fun handle(m: JSONObject) {
        when (m.optString("type")) {
            "pong" -> {
                val t3 = System.currentTimeMillis(); val t0 = m.getLong("t0")
                pings += (t3 - t0) to (m.getLong("server") - (t0 + t3) / 2)
                offset = pings.minBy { it.first }.second
            }
            "devices" -> {
                val self = m.optString("self")
                val a = m.getJSONArray("devices")
                devices.value = (0 until a.length()).map { a.getJSONObject(it) }.filter { it.getString("deviceId") != self && it.getString("deviceId") != session.deviceId }.map(::device)
            }
            "device.state" -> {
                val id = m.getString("deviceId"); val st = m.optJSONObject("state")
                devices.value = devices.value.map { if (it.id == id) it.copy(title = st?.optString("title"), artist = st?.optString("artist"), playing = st?.optBoolean("playing") == true) else it }
            }
            "connect.command" -> runCommand(m.getJSONObject("cmd"), m.optJSONObject("from")?.optString("name") ?: tr("outro dispositivo", "another device"))
            "connect.error" -> toasts.tryEmit(trServer(m.optString("error")))
            "jam.state" -> {
                val j = m.getJSONObject("jam")
                val first = hub.jam.value == null
                jamCode = j.getString("code")
                hub.jamSend = { type, data -> sendOrWarn(data.put("type", type)) }
                hub.applyJam(parseJam(j)) { track(it) }
                if (first) toasts.tryEmit("ON AIR • Jam ${j.getString("code")}")
            }
            "jam.left" -> leftJam(tr("Você saiu do Jam", "You left the Jam"))
            "jam.error" -> { toasts.tryEmit(trServer(m.optString("error"))); if (hub.jam.value != null) leftJam(null) else jamCode = null }
            else -> events.tryEmit(m) // ingest.progress, track.ready, library.updated, playlist.updated…
        }
    }

    private fun device(o: JSONObject): Device {
        val st = o.optJSONObject("state")
        return Device(o.getString("deviceId"), o.optString("name"), o.optString("kind"), st?.optString("title")?.takeIf { it.isNotEmpty() }, st?.optString("artist"), st?.optBoolean("playing") == true)
    }

    private fun parseJam(j: JSONObject): JamState {
        val mem = j.getJSONArray("members"); val q = j.getJSONArray("queue"); val on = j.optJSONArray("online") ?: JSONArray()
        val la = j.optJSONObject("lastAction")
        return JamState(j.getString("code"), (0 until mem.length()).map { mem.getJSONObject(it).let { x -> x.getInt("userId") to x.getString("username") } },
            (0 until on.length()).map { on.getInt(it) }.toSet(), if (j.isNull("trackId")) null else j.getInt("trackId"), j.getBoolean("playing"),
            j.getLong("positionMs"), j.getLong("anchor"), (0 until q.length()).map { q.getJSONObject(it).let { x -> Triple(x.getInt("trackId"), x.getString("addedBy"), x.getString("key")) } },
            la?.let { it.optString("by") to it.optString("what") })
    }

    private fun leftJam(msg: String?) {
        jamCode = null; hub.jamSend = null; hub.applyJam(null) { track(it) }
        msg?.let { toasts.tryEmit(it) }
    }

    // ---------------------------------------------------------------- Connect
    private var lastReport = 0L
    private var trailing: Job? = null
    /** At most one report per 300 ms, but the last state always goes out (trailing edge): a pause right
     *  after a skip used to be swallowed, leaving other devices showing it as playing. */
    fun reportState() {
        val wait = throttleWait(lastReport, System.currentTimeMillis(), REPORT_MS)
        if (wait > 0) { if (trailing?.isActive != true) trailing = scope.launch { delay(wait); sendState() }; return }
        trailing?.cancel(); trailing = null
        sendState()
    }
    private fun sendState() {
        lastReport = System.currentTimeMillis()
        val t = hub.current()
        send(JSONObject().put("type", "connect.state").put("state", if (t == null) JSONObject.NULL else JSONObject()
            .put("trackId", t.id).put("title", t.title).put("artist", t.artist.name).put("coverHash", t.album.coverHash ?: JSONObject.NULL)
            .put("playing", hub.exo.isPlaying).put("positionMs", hub.positionMs()).put("durationMs", t.durationMs)))
    }

    private suspend fun runCommand(cmd: JSONObject, from: String) {
        when (cmd.optString("action")) {
            "toggle" -> hub.toggle(); "play" -> hub.play(); "pause" -> hub.pause()
            "next" -> hub.next(); "prev" -> hub.prev(); "seek" -> hub.seekTo(cmd.optLong("positionMs"))
            "volume" -> hub.setVolume(cmd.optDouble("volume", 1.0).toFloat())
            "load" -> {
                val ids = cmd.getJSONArray("trackIds")
                val list = (0 until ids.length()).map { track(ids.getInt(it)) }
                hub.loadExternal(list, cmd.optInt("index"), cmd.optLong("positionMs"), cmd.optBoolean("play", true), both("Connect • $from"))
                toasts.tryEmit(tr("Tocando aqui — transferido de $from", "Playing here — transferred from $from"))
            }
        }
    }
    fun remote(deviceId: String, action: String) = sendOrWarn(JSONObject().put("type", "connect.command").put("target", deviceId).put("cmd", JSONObject().put("action", action)))
    fun transferTo(deviceId: String): Boolean {
        val q = hub.ui.value.queue.drop(hub.exo.currentMediaItemIndex.coerceAtLeast(0)).take(200)
        if (q.isEmpty()) { toasts.tryEmit(tr("Nada tocando para transferir", "Nothing playing to transfer")); return false }
        val sent = sendOrWarn(JSONObject().put("type", "connect.command").put("target", deviceId).put("cmd", JSONObject().put("action", "load")
            .put("trackIds", JSONArray(q.map { it.id })).put("index", 0).put("positionMs", hub.positionMs() + 250).put("play", true)))
        if (sent) { hub.pause(); toasts.tryEmit(tr("Transferido", "Transferred")) } // otherwise keep playing here: nothing reached the other device
        return sent
    }

    // ---------------------------------------------------------------- Jam
    fun createJam() = sendOrWarn(JSONObject().put("type", "jam.create").put("trackId", hub.current()?.id ?: JSONObject.NULL).put("positionMs", hub.positionMs()))
    fun joinJam(code: String) = sendOrWarn(JSONObject().put("type", "jam.join").put("code", code.trim()))
    fun leaveJam() = sendOrWarn(JSONObject().put("type", "jam.leave"))
    fun dequeue(key: String) = sendOrWarn(JSONObject().put("type", "jam.dequeue").put("key", key))

    private companion object {
        val OFFLINE get() = tr("Sem conexão com o servidor", "No connection to the server")
        const val REPORT_MS = 300L
    }
}

/** Milliseconds until the next report may go out (0 = now). */
internal fun throttleWait(last: Long, now: Long, window: Long): Long = (last + window - now).coerceAtLeast(0)
