package com.rizetune.app.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.rizetune.app.App
import com.rizetune.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okio.source
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

data class ChatPeer(val id: Int, val username: String, val displayName: String, val avatarHash: String?)
data class ChatMedia(val url: String, val mime: String, val w: Int?, val h: Int?, val durationMs: Long?, val posterUrl: String?)
data class SharedPlaylist(val id: Int, val name: String, val owner: String, val trackCount: Int, val covers: List<String>)
data class ChatMessage(
    val id: Long, val conversationId: Int, val senderId: Int, val sender: String, val mine: Boolean, val kind: String,
    val body: String?, val createdAt: String, val deleted: Boolean, val viewOnce: Boolean, val opened: Boolean, val canOpen: Boolean,
    val media: ChatMedia?, val onceMime: String?, val track: Track?, val playlist: SharedPlaylist?,
    // local (optimistic) state
    val pending: Boolean = false, val localUri: String? = null, val progress: Float? = null, val failed: Boolean = false,
)
data class Conversation(val id: Int, val peers: List<ChatPeer>, val unread: Int, val lastAt: String, val peerRead: Long, val last: ChatMessage?) {
    val title get() = peers.joinToString { it.displayName }.ifEmpty { "Conversa" }
}
data class Sticker(val id: Int, val url: String)

/** Chat state for the whole app: conversations, messages, stickers, realtime events, notifications. Everything lives on the server. */
object Chat {
    private val app get() = App.instance
    private val api get() = app.api
    val conversations = MutableStateFlow<List<Conversation>>(emptyList())
    val peers = MutableStateFlow<List<ChatPeer>>(emptyList())
    val messages = MutableStateFlow<Map<Int, List<ChatMessage>>>(emptyMap())   // newest first
    val hasMore = MutableStateFlow<Map<Int, Boolean>>(emptyMap())
    val typing = MutableStateFlow<Map<Int, Long>>(emptyMap())
    val peerRead = MutableStateFlow<Map<Int, Long>>(emptyMap())
    val stickers = MutableStateFlow<List<Sticker>>(emptyList())
    val unread = MutableStateFlow(0)
    /** conversation currently on screen (no notification, auto read) */
    @Volatile var visible: Int? = null
    /** app-wide request to open a conversation (notification tap, share sheet…) */
    val openRequest = MutableStateFlow<Int?>(null)
    /** media shared into the app from another app (gallery, WhatsApp…), waiting to be sent */
    val sharedMedia = MutableStateFlow<List<Uri>>(emptyList())
    val sent = MutableSharedFlow<String>(extraBufferCapacity = 4)
    private var tempId = -1L

    fun abs(u: String?) = u?.let { if (it.startsWith("/")) api.base + it else it }

    // ------------------------------------------------------------ parsing
    private fun JSONObject.str(k: String) = if (isNull(k)) null else optString(k)
    private fun msg(o: JSONObject): ChatMessage {
        val media = o.optJSONObject("media")?.let { m ->
            ChatMedia(abs(m.getString("url"))!!, m.optString("mime"), m.optInt("w").takeIf { it > 0 }, m.optInt("h").takeIf { it > 0 },
                m.optLong("durationMs").takeIf { it > 0 }, abs(m.str("posterUrl")))
        }
        val pl = o.optJSONObject("playlist")?.let { p ->
            val c = p.optJSONArray("covers") ?: JSONArray()
            SharedPlaylist(p.getInt("id"), p.getString("name"), p.optString("owner"), p.optInt("trackCount"), (0 until c.length()).map { c.getString(it) })
        }
        return ChatMessage(o.getLong("id"), o.getInt("conversationId"), o.getInt("senderId"), o.optString("sender"), o.optBoolean("mine"), o.getString("kind"),
            o.str("body"), o.optString("createdAt"), o.optBoolean("deleted"), o.optBoolean("viewOnce"), o.optBoolean("opened"), o.optBoolean("canOpen"),
            media, o.optJSONObject("mediaInfo")?.optString("mime"), o.optJSONObject("track")?.toTrack(), pl)
    }
    private fun peer(o: JSONObject) = ChatPeer(o.getInt("id"), o.optString("username"), o.optString("displayName", o.optString("username")), o.str("avatarHash"))
    private fun conv(o: JSONObject): Conversation {
        val p = o.optJSONArray("peers") ?: JSONArray()
        return Conversation(o.getInt("id"), (0 until p.length()).map { peer(p.getJSONObject(it)) }, o.optInt("unread"), o.optString("lastAt"),
            o.optLong("peerRead"), o.optJSONObject("last")?.let { msg(it) })
    }

    // ------------------------------------------------------------ http
    private suspend fun call(method: String, path: String, body: JSONObject? = null): String = withContext(Dispatchers.IO) {
        val b = Request.Builder().url(api.base + path)
        api.authHeader()?.let { b.header("Authorization", it) }
        when (method) {
            "GET" -> b.get(); "DELETE" -> b.delete()
            else -> b.method(method, (body ?: JSONObject()).toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        }
        api.http.newCall(b.build()).execute().use { r ->
            val t = r.body.string()
            if (!r.isSuccessful) throw ApiException(r.code, runCatching { JSONObject(t).optString("error") }.getOrNull()?.takeIf { it.isNotEmpty() } ?: "HTTP ${r.code}")
            t
        }
    }

    // ------------------------------------------------------------ lifecycle
    fun start() {
        app.scope.launch { app.live.events.collect { runCatching { onEvent(it) } } }
        app.scope.launch { app.live.connected.collect { if (it) refresh() } }   // catch up after reconnects
        app.scope.launch { conversations.collect { l -> unread.value = l.sumOf { it.unread } } }
    }

    fun refresh() = app.scope.launch {
        runCatching {
            val a = JSONArray(call("GET", "/api/chat/conversations"))
            val list = (0 until a.length()).map { conv(a.getJSONObject(it)) }
            conversations.value = list
            peerRead.update { m -> m + list.associate { it.id to it.peerRead } }
            visible?.let { v -> if (list.any { it.id == v }) load(v) }
        }
        runCatching { val a = JSONArray(call("GET", "/api/chat/peers")); peers.value = (0 until a.length()).map { peer(a.getJSONObject(it)) } }
    }

    suspend fun conversationWith(userId: Int): Int = JSONObject(call("POST", "/api/chat/with/$userId")).getInt("id")

    suspend fun load(convId: Int, older: Boolean = false) {
        val cur = messages.value[convId].orEmpty().filter { !it.pending }
        val before = if (older) cur.lastOrNull()?.id else null
        val a = JSONArray(call("GET", "/api/chat/conversations/$convId/messages?limit=40" + (before?.let { "&before=$it" } ?: "")))
        val got = (0 until a.length()).map { msg(a.getJSONObject(it)) }
        messages.update { m ->
            val pend = m[convId].orEmpty().filter { it.pending }
            val merged = if (older) cur + got else (got + cur.filter { c -> got.none { it.id == c.id } && c.id < (got.lastOrNull()?.id ?: 0) })
            m + (convId to (pend + merged.distinctBy { it.id }.sortedByDescending { it.id }))
        }
        hasMore.update { it + (convId to (got.size >= 40)) }
        if (!older) markRead(convId)
    }

    fun markRead(convId: Int) = app.scope.launch {
        val last = messages.value[convId]?.firstOrNull { !it.pending }?.id ?: return@launch
        conversations.update { l -> l.map { if (it.id == convId) it.copy(unread = 0) else it } }
        runCatching { call("POST", "/api/chat/conversations/$convId/read", JSONObject().put("lastId", last)) }
    }

    private var lastTyping = 0L
    fun typing(convId: Int) {
        val now = System.currentTimeMillis()
        if (now - lastTyping < 3000) return
        lastTyping = now
        app.scope.launch { runCatching { call("POST", "/api/chat/conversations/$convId/typing") } }
    }

    // ------------------------------------------------------------ realtime
    private fun upsert(m: ChatMessage) = messages.update { map ->
        val l = map[m.conversationId] ?: return@update map            // not loaded yet → will load on open
        val withoutDup = l.filter { it.id != m.id }
        map + (m.conversationId to (listOf(m) + withoutDup).sortedWith(compareByDescending<ChatMessage> { it.pending }.thenByDescending { it.id }))
    }

    private fun onEvent(e: JSONObject) {
        when (e.optString("type")) {
            "chat.message" -> {
                val m = msg(e.getJSONObject("message"))
                upsert(m)
                typing.update { it - m.conversationId }
                if (!m.mine) {
                    if (visible == m.conversationId) markRead(m.conversationId) else notify(m)
                }
                refresh()
            }
            "chat.updated" -> { val m = msg(e.getJSONObject("message")); messages.update { map -> map[m.conversationId]?.let { l -> map + (m.conversationId to l.map { if (it.id == m.id) m else it }) } ?: map } }
            "chat.typing" -> typing.update { it + (e.getInt("conversationId") to System.currentTimeMillis()) }
            "chat.read" -> if (e.optInt("readerId") != app.session.user?.id) peerRead.update { it + (e.getInt("conversationId") to e.optLong("lastId")) }
        }
    }

    // ------------------------------------------------------------ sending
    private fun optimistic(convId: Int, kind: String, body: String? = null, localUri: String? = null, track: Track? = null, viewOnce: Boolean = false): ChatMessage {
        val m = ChatMessage(tempId--, convId, app.session.user?.id ?: 0, "", true, kind, body, "", false, viewOnce, false, false, null, null, track, null,
            pending = true, localUri = localUri, progress = if (localUri != null) 0f else null)
        messages.update { map -> map + (convId to (listOf(m) + map[convId].orEmpty())) }
        return m
    }
    private fun settle(temp: ChatMessage, real: ChatMessage?) = messages.update { map ->
        val l = map[temp.conversationId].orEmpty().filter { it.id != temp.id && (real == null || it.id != real.id) }
        map + (temp.conversationId to (if (real != null) listOf(real) + l else l).sortedWith(compareByDescending<ChatMessage> { it.pending }.thenByDescending { it.id }))
    }
    private fun fail(temp: ChatMessage, e: Throwable) {
        messages.update { map -> map + (temp.conversationId to map[temp.conversationId].orEmpty().map { if (it.id == temp.id) it.copy(failed = true, progress = null) else it }) }
        app.store.toast.tryEmit("Não enviou: ${e.message}")
    }

    fun sendText(convId: Int, text: String) {
        val t = optimistic(convId, "text", text)
        app.scope.launch {
            runCatching { msg(JSONObject(call("POST", "/api/chat/conversations/$convId/messages", JSONObject().put("kind", "text").put("body", text)))) }
                .onSuccess { settle(t, it) }.onFailure { fail(t, it) }
        }
    }
    fun sendTrack(convId: Int, track: Track) {
        val t = optimistic(convId, "track", track = track)
        app.scope.launch {
            runCatching { msg(JSONObject(call("POST", "/api/chat/conversations/$convId/messages", JSONObject().put("kind", "track").put("trackId", track.id)))) }
                .onSuccess { settle(t, it) }.onFailure { fail(t, it) }
        }
    }
    fun sendSticker(convId: Int, s: Sticker) {
        val t = optimistic(convId, "sticker", localUri = s.url).copy(progress = null)
        app.scope.launch {
            runCatching { msg(JSONObject(call("POST", "/api/chat/conversations/$convId/messages", JSONObject().put("kind", "sticker").put("stickerId", s.id)))) }
                .onSuccess { settle(t, it) }.onFailure { fail(t, it) }
        }
    }

    /** The L gesture / share buttons: send a track or playlist to my partner. Returns the recipient's name. */
    suspend fun share(trackId: Int? = null, playlistId: Int? = null, convId: Int? = null, toUserId: Int? = null): String {
        val b = JSONObject(); trackId?.let { b.put("trackId", it) }; playlistId?.let { b.put("playlistId", it) }; convId?.let { b.put("conversationId", it) }; toUserId?.let { b.put("toUserId", it) }
        val r = JSONObject(call("POST", "/api/chat/share", b))
        val m = msg(r.getJSONObject("message")); upsert(m); refresh()
        return r.optString("to")
    }

    private class Progress(private val ctx: Context, private val uri: Uri, private val type: String, private val len: Long, private val cb: (Float) -> Unit) : RequestBody() {
        override fun contentType() = type.toMediaType()
        override fun contentLength() = len
        override fun writeTo(sink: BufferedSink) {
            ctx.contentResolver.openInputStream(uri)!!.source().use { src ->
                var done = 0L; val buf = okio.Buffer()
                while (true) { val n = src.read(buf, 64 * 1024); if (n < 0) break; sink.write(buf, n); done += n; if (len > 0) cb(done.toFloat() / len) }
            }
        }
    }

    private fun meta(ctx: Context, uri: Uri): Pair<String, Long> {
        var name = "arquivo"; var size = -1L
        if (uri.scheme == "file") { val f = File(uri.path!!); return f.name to f.length() }
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) { name = c.getString(0) ?: name; size = if (c.isNull(1)) -1 else c.getLong(1) }
        }
        return name to size
    }

    /** Photo / video / voice note. kind = image | video | audio */
    fun sendMedia(ctx: Context, convId: Int, uri: Uri, kind: String, viewOnce: Boolean = false, durationMs: Long? = null, caption: String? = null) {
        val t = optimistic(convId, kind, caption, uri.toString(), viewOnce = viewOnce)
        app.scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val (name, size) = meta(ctx, uri)
                    val type = ctx.contentResolver.getType(uri) ?: when (kind) { "audio" -> "audio/mp4"; "video" -> "video/mp4"; else -> "image/jpeg" }
                    val body = Progress(ctx, uri, type, size) { p -> messages.update { map -> map + (convId to map[convId].orEmpty().map { if (it.id == t.id) it.copy(progress = p) else it }) } }
                    val form = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("file", name, body).build()
                    val q = "kind=$kind" + (if (viewOnce) "&viewOnce=1" else "") + (durationMs?.let { "&durationMs=$it" } ?: "") + (caption?.takeIf { it.isNotBlank() }?.let { "&body=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: "")
                    val req = Request.Builder().url("${api.base}/api/chat/conversations/$convId/upload?$q").post(form).apply { api.authHeader()?.let { header("Authorization", it) } }.build()
                    api.http.newBuilder().writeTimeout(15, TimeUnit.MINUTES).readTimeout(5, TimeUnit.MINUTES).build().newCall(req).execute().use { r ->
                        val txt = r.body.string()
                        if (!r.isSuccessful) throw ApiException(r.code, runCatching { JSONObject(txt).optString("error") }.getOrNull() ?: "HTTP ${r.code}")
                        msg(JSONObject(txt))
                    }
                }
            }.onSuccess { settle(t, it); if (uri.scheme == "file") runCatching { File(uri.path!!).delete() } }.onFailure { fail(t, it) }
        }
    }

    fun retry(ctx: Context, m: ChatMessage) {
        settle(m, null)
        when {
            m.kind == "text" -> sendText(m.conversationId, m.body ?: "")
            m.kind == "track" && m.track != null -> sendTrack(m.conversationId, m.track)
            m.localUri != null && m.kind != "sticker" -> sendMedia(ctx, m.conversationId, Uri.parse(m.localUri), m.kind, m.viewOnce, null, m.body)
        }
    }

    suspend fun openOnce(id: Long): ChatMedia {
        val o = JSONObject(call("POST", "/api/chat/messages/$id/open"))
        return ChatMedia(abs(o.getString("url"))!!, o.optString("mime"), o.optInt("w").takeIf { it > 0 }, o.optInt("h").takeIf { it > 0 }, o.optLong("durationMs").takeIf { it > 0 }, null)
    }
    suspend fun delete(id: Long) { call("DELETE", "/api/chat/messages/$id") }
    suspend fun copyPlaylist(id: Int): Int = JSONObject(call("POST", "/api/playlists/$id/copy")).getInt("id").also { app.refresh() }

    // ------------------------------------------------------------ stickers
    fun loadStickers() = app.scope.launch {
        runCatching { val a = JSONArray(call("GET", "/api/stickers")); stickers.value = (0 until a.length()).map { a.getJSONObject(it).let { s -> Sticker(s.getInt("id"), abs(s.getString("url"))!!) } } }
    }
    suspend fun addSticker(ctx: Context, uri: Uri): Sticker = withContext(Dispatchers.IO) {
        val (name, size) = meta(ctx, uri)
        val body = Progress(ctx, uri, ctx.contentResolver.getType(uri) ?: "image/webp", size) {}
        val form = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("file", name, body).build()
        val req = Request.Builder().url("${api.base}/api/stickers").post(form).apply { api.authHeader()?.let { header("Authorization", it) } }.build()
        api.http.newCall(req).execute().use { r ->
            val o = JSONObject(r.body.string()); if (!r.isSuccessful) error(o.optString("error", "HTTP ${r.code}"))
            Sticker(o.getInt("id"), abs(o.getString("url"))!!).also { s -> stickers.update { l -> listOf(s) + l.filter { it.id != s.id } } }
        }
    }
    suspend fun stickerFromMessage(id: Long) { call("POST", "/api/stickers/from-message/$id"); loadStickers() }
    suspend fun deleteSticker(id: Int) { call("DELETE", "/api/stickers/$id"); stickers.update { l -> l.filter { it.id != id } } }

    // ------------------------------------------------------------ notifications (while the app is alive in background)
    private const val CH = "chat"
    private fun notify(m: ChatMessage) {
        val ctx = app
        // Android 13+: the user may have refused notifications (asked on the Conversas tab)
        if (android.os.Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CH) == null) nm.createNotificationChannel(NotificationChannel(CH, "Conversas", NotificationManager.IMPORTANCE_HIGH))
        val text = preview(m)
        val open = Intent(ctx, com.rizetune.app.ui.MainActivity::class.java).putExtra("openChat", m.conversationId).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pi = PendingIntent.getActivity(ctx, m.conversationId, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(ctx, CH).setSmallIcon(R.drawable.ic_launcher_fg).setContentTitle(m.sender).setContentText(text)
            .setAutoCancel(true).setContentIntent(pi).setCategory(NotificationCompat.CATEGORY_MESSAGE).setPriority(NotificationCompat.PRIORITY_HIGH).build()
        runCatching { NotificationManagerCompat.from(ctx).notify(9000 + m.conversationId, n) }
    }
    fun clearNotification(convId: Int) = runCatching { NotificationManagerCompat.from(app).cancel(9000 + convId) }

    fun preview(m: ChatMessage): String = when {
        m.deleted -> "Mensagem apagada"
        m.viewOnce -> if (m.kind == "video") "① Vídeo de visualização única" else "① Foto de visualização única"
        m.kind == "image" -> "Foto" + (m.body?.let { " · $it" } ?: "")
        m.kind == "video" -> "Vídeo" + (m.body?.let { " · $it" } ?: "")
        m.kind == "audio" -> "Mensagem de voz"
        m.kind == "sticker" -> "Figurinha"
        m.kind == "track" -> "♪ ${m.track?.title ?: "Música"}" + (m.track?.artist?.name?.let { " — $it" } ?: "")
        m.kind == "playlist" -> "Playlist ${m.playlist?.name ?: ""}"
        else -> m.body ?: ""
    }
}
