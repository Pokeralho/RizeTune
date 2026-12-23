package com.rizetune.app.offline

import android.content.Context
import android.net.Uri
import com.rizetune.app.tr
import com.rizetune.app.data.Api
import com.rizetune.app.data.ApiException
import com.rizetune.app.data.Session
import com.rizetune.app.data.Track
import com.rizetune.app.data.toLyrics
import com.rizetune.app.data.toTrack
import com.rizetune.app.data.Lyrics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

data class OfflineEntry(val track: Track, val file: File, val profile: String, val bytes: Long)

/**
 * Offline-first library: files live in the app's private storage, a JSON index keeps metadata,
 * lyrics and waveform so the Now Playing screen works with zero network.
 */
class Offline(private val ctx: Context, private val api: Api) {
    private val dir = File(ctx.filesDir, "offline").apply { mkdirs() }
    private val indexFile = File(dir, "index.json")
    private val prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = Channel<Track>(Channel.UNLIMITED)

    val entries = MutableStateFlow<Map<Int, OfflineEntry>>(emptyMap())
    val progress = MutableStateFlow<Map<Int, Float>>(emptyMap())   // queued = 0f
    val errors = MutableStateFlow<String?>(null)

    var profile: String
        get() = prefs.getString("offline_profile", "opus160")!!
        set(v) = prefs.edit().putString("offline_profile", v).apply()

    init {
        entries.value = loadIndex()
        scope.launch {
            for (t in queue) {
                if (isOffline(t.id) || !wanted(t.id)) continue // removed while it waited, or a duplicate request
                runCatching { download(t) }.onFailure { e -> if (e !is Dropped) errors.value = "${t.title}: ${e.message}"; progress.update { it - t.id } }
            }
        }
    }

    fun isOffline(id: Int) = entries.value.containsKey(id)
    fun uriFor(id: Int): Uri? = entries.value[id]?.file?.takeIf { it.exists() }?.let { Uri.fromFile(it) }
    fun totalBytes() = entries.value.values.sumOf { it.bytes }
    fun lyrics(id: Int): Lyrics? = File(dir, "$id.lyrics.json").takeIf { it.exists() }?.let { JSONObject(it.readText()).toLyrics() }
    fun waveform(id: Int): FloatArray? = File(dir, "$id.wave.json").takeIf { it.exists() }?.let { f ->
        JSONObject(f.readText()).getJSONArray("peaks").let { a -> FloatArray(a.length()) { a.getDouble(it).toFloat() } }
    }

    fun enqueue(tracks: List<Track>) {
        for (t in tracks) if (!isOffline(t.id) && !progress.value.containsKey(t.id)) { progress.update { it + (t.id to 0f) }; queue.trySend(t) }
    }

    /** Also cancels a queued or running download: dropping it from `progress` is what stops it from being committed. */
    fun remove(id: Int) {
        val e = synchronized(this) { progress.update { it - id }; entries.value[id].also { entries.update { it - id } } }
        e?.file?.delete()
        File(dir, "$id.lyrics.json").delete(); File(dir, "$id.wave.json").delete()
        saveIndex()
    }

    private fun wanted(id: Int) = progress.value.containsKey(id)
    /** The user removed a download that was still running: not an error worth a toast. */
    private class Dropped : Exception()

    private suspend fun download(t: Track) = withContext(Dispatchers.IO) {
        val prof = profile
        val url = api.streamUrl(t.id, prof.takeIf { it != "original" })
        val sent = api.token()
        val req = Request.Builder().url(url).apply { sent?.let { header("Authorization", "Bearer $it") } }.build()
        val tmp = File(dir, "${t.id}.part")
        var out: File? = null
        var kept = false
        try { api.http.newCall(req).execute().use { r ->
            api.checkAuth(url.removePrefix(api.base), sent, r.code)
            if (!r.isSuccessful) error("HTTP ${r.code}")
            val expectedSha = r.header("X-Content-SHA256")
            val total = r.body.contentLength().takeIf { it > 0 } ?: t.audio.sizeBytes
            val ct = r.header("Content-Type") ?: ""
            val ext = when {
                t.remote -> if ("ogg" in ct || "opus" in ct) "opus" else "m4a"   // streaming-only tracks are relayed as-is (phone-only copy)
                prof != "original" -> "opus"
                else -> ct.let { ct -> when {
                    "flac" in ct -> "flac"; "mpeg" in ct -> "mp3"; "mp4" in ct -> "m4a"; "opus" in ct || "ogg" in ct -> "opus"; "wav" in ct -> "wav"; else -> "bin" } }
            }
            val dest = File(dir, "${t.id}.$ext").also { out = it }
            val md = MessageDigest.getInstance("SHA-256")
            var done = 0L; var lastEmit = 0L
            r.body.byteStream().use { input -> tmp.outputStream().use { os ->
                val buf = ByteArray(128 * 1024)
                while (true) {
                    val n = input.read(buf); if (n < 0) break
                    os.write(buf, 0, n); md.update(buf, 0, n); done += n
                    if (done - lastEmit > 256 * 1024) {
                        lastEmit = done
                        if (!wanted(t.id)) throw Dropped()
                        progress.update { if (t.id in it) it + (t.id to (done.toFloat() / total).coerceIn(0f, 0.99f)) else it }
                    }
                }
            } }
            val sha = md.digest().joinToString("") { "%02x".format(it) }
            if (expectedSha != null && !expectedSha.equals(sha, ignoreCase = true)) error(tr("checksum SHA-256 não confere", "SHA-256 checksum does not match"))
            if (!wanted(t.id)) return@use
            dest.delete()
            if (!tmp.renameTo(dest)) error(tr("não consegui gravar o arquivo", "couldn't write the file"))
            // lyrics + waveform for a fully offline Now Playing
            runCatching { File(dir, "${t.id}.lyrics.json").writeText(get("/api/tracks/${t.id}/lyrics")) }
            if (t.hasWaveform) runCatching { File(dir, "${t.id}.wave.json").writeText(get("/api/tracks/${t.id}/waveform")) }
            // removed while the extras were fetched → nothing to commit (remove() already took it out of progress)
            kept = synchronized(this@Offline) {
                wanted(t.id).also { ok -> if (ok) { entries.update { it + (t.id to OfflineEntry(t, dest, prof, dest.length())) }; progress.update { it - t.id } } }
            }
            if (kept) saveIndex()
        } } finally {
            tmp.delete()
            if (!kept) {
                out?.takeIf { f -> entries.value[t.id]?.file != f }?.delete()
                if (!entries.value.containsKey(t.id)) { File(dir, "${t.id}.lyrics.json").delete(); File(dir, "${t.id}.wave.json").delete() }
            }
        }
    }

    private fun get(path: String): String = api.execute(path) { get() }

    private fun loadIndex(): Map<Int, OfflineEntry> = runCatching {
        val a = JSONArray(indexFile.readText())
        (0 until a.length()).mapNotNull { i ->
            val o = a.getJSONObject(i); val f = File(o.getString("file"))
            if (!f.exists()) null else { val t = o.getJSONObject("track").toTrack(); t.id to OfflineEntry(t, f, o.optString("profile"), f.length()) }
        }.toMap()
    }.getOrDefault(emptyMap())

    @Synchronized private fun saveIndex() {
        val a = JSONArray()
        entries.value.values.forEach { a.put(JSONObject().put("track", it.track.raw).put("file", it.file.absolutePath).put("profile", it.profile)) }
        indexFile.writeText(a.toString())
    }
}

/** Append-only listening log queued locally; flushed when the server is reachable (idempotent client ids).
 *  The queue remembers whose listens it holds, so one account's history is never posted with another's token. */
class Scrobbler(ctx: Context, private val api: Api, private val session: Session) {
    private val p = ctx.getSharedPreferences("scrobble", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Overlapping flushes posted the same events twice and then trimmed by count, dropping events never sent. */
    private val sending = Mutex()
    /** Bumped after each batch the server took: Início re-reads the history then. */
    val sent = MutableStateFlow(0)

    private fun read(): List<JSONObject> = runCatching { JSONArray(p.getString("q", "[]")) }.getOrNull()
        ?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
    private fun write(q: List<JSONObject>) = p.edit().putString("q", JSONArray(q).toString()).apply()
    private val owner get() = p.getInt("owner", NO_OWNER)
    private fun uid() = session.user?.id ?: NO_OWNER

    @Synchronized fun add(ev: JSONObject) {
        val uid = uid()
        val q = if (owner != NO_OWNER && owner != uid) emptyList() else read()
        p.edit().putString("q", JSONArray(q + ev).toString()).putInt("owner", uid).apply()
        flush()
    }

    fun flush(): Job = scope.launch { flushNow() }

    /** Posts the queue in batches; sent events are removed by clientEventId. A batch the server rejects as
     *  malformed is dropped: retrying it can never succeed and would block everything queued behind it. */
    suspend fun flushNow(client: OkHttpClient? = null) = sending.withLock {
        while (session.token != null) {
            val batch = synchronized(this) {
                if (owner != NO_OWNER && owner != uid()) { clearLocked(); emptyList() } else read().take(BATCH)
            }
            if (batch.isEmpty()) return@withLock
            val res = runCatching { api.postEvents(JSONArray(batch), client) }
            val code = (res.exceptionOrNull() as? ApiException)?.code
            if (res.isFailure && !isPermanentRejection(code)) return@withLock
            if (res.isFailure) android.util.Log.w("RT-Scrobble", "dropped ${batch.size} events: HTTP $code") else sent.value++
            val sent = batch.map { it.optString("clientEventId") }.toSet()
            synchronized(this) { write(dropSent(read(), sent) { it.optString("clientEventId") }) }
            if (batch.size < BATCH) return@withLock
        }
    }

    /** Sign-out: whatever is still queued belongs to the account that is leaving. */
    @Synchronized fun clear() = clearLocked()
    private fun clearLocked() { p.edit().putString("q", "[]").putInt("owner", NO_OWNER).apply() }

    fun pending() = read().size

    private companion object {
        const val NO_OWNER = -1
        /** The server takes at most 500 per request. */
        const val BATCH = 200
    }
}

/** 400/413/422: the server will never accept this batch as is. Anything else (offline, 5xx, 401) is worth a retry. */
internal fun isPermanentRejection(code: Int?) = code == 400 || code == 413 || code == 422

/** The queue minus the events just sent, keeping the ones appended while the request was in flight. */
internal fun <T> dropSent(queue: List<T>, sent: Set<String>, id: (T) -> String): List<T> = queue.filter { id(it) !in sent }
