package com.rizetune.app.offline

import android.content.Context
import android.net.Uri
import com.rizetune.app.data.Api
import com.rizetune.app.data.Track
import com.rizetune.app.data.toLyrics
import com.rizetune.app.data.toTrack
import com.rizetune.app.data.Lyrics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
        scope.launch { for (t in queue) runCatching { download(t) }.onFailure { e -> errors.value = "${t.title}: ${e.message}"; progress.update { it - t.id } } }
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

    fun remove(id: Int) {
        entries.value[id]?.file?.delete()
        File(dir, "$id.lyrics.json").delete(); File(dir, "$id.wave.json").delete()
        entries.update { it - id }; saveIndex()
    }

    private suspend fun download(t: Track) = withContext(Dispatchers.IO) {
        val prof = profile
        val req = Request.Builder().url(api.streamUrl(t.id, prof.takeIf { it != "original" })).apply { api.authHeader()?.let { header("Authorization", it) } }.build()
        api.http.newCall(req).execute().use { r ->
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
            val tmp = File(dir, "${t.id}.part"); val out = File(dir, "${t.id}.$ext")
            val md = MessageDigest.getInstance("SHA-256")
            var done = 0L; var lastEmit = 0L
            r.body.byteStream().use { input -> tmp.outputStream().use { os ->
                val buf = ByteArray(128 * 1024)
                while (true) {
                    val n = input.read(buf); if (n < 0) break
                    os.write(buf, 0, n); md.update(buf, 0, n); done += n
                    if (done - lastEmit > 256 * 1024) { lastEmit = done; progress.update { it + (t.id to (done.toFloat() / total).coerceIn(0f, 0.99f)) } }
                }
            } }
            val sha = md.digest().joinToString("") { "%02x".format(it) }
            if (expectedSha != null && !expectedSha.equals(sha, ignoreCase = true)) { tmp.delete(); error("checksum SHA-256 não confere") }
            tmp.renameTo(out)
            // lyrics + waveform for a fully offline Now Playing
            runCatching { File(dir, "${t.id}.lyrics.json").writeText(get("/api/tracks/${t.id}/lyrics")) }
            if (t.hasWaveform) runCatching { File(dir, "${t.id}.wave.json").writeText(get("/api/tracks/${t.id}/waveform")) }
            entries.update { it + (t.id to OfflineEntry(t, out, prof, out.length())) }
            progress.update { it - t.id }
            saveIndex()
        }
    }

    private fun get(path: String): String {
        val req = Request.Builder().url(api.base + path).apply { api.authHeader()?.let { header("Authorization", it) } }.build()
        return api.http.newCall(req).execute().use { if (!it.isSuccessful) error("HTTP ${it.code}"); it.body.string() }
    }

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

/** Append-only listening log queued locally; flushed when the server is reachable (idempotent client ids). */
class Scrobbler(ctx: Context, private val api: Api) {
    private val p = ctx.getSharedPreferences("scrobble", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Synchronized fun add(ev: JSONObject) {
        val a = JSONArray(p.getString("q", "[]")); a.put(ev)
        p.edit().putString("q", a.toString()).apply()
        flush()
    }
    fun flush() = scope.launch {
        val snapshot = synchronized(this@Scrobbler) { p.getString("q", "[]")!! }
        val a = JSONArray(snapshot)
        if (a.length() == 0) return@launch
        runCatching { api.postEvents(a) }.onSuccess {
            synchronized(this@Scrobbler) {
                val now = JSONArray(p.getString("q", "[]"))
                val rest = JSONArray(); for (i in a.length() until now.length()) rest.put(now.get(i))
                p.edit().putString("q", rest.toString()).apply()
            }
        }
    }
    fun pending() = JSONArray(p.getString("q", "[]")).length()
}
