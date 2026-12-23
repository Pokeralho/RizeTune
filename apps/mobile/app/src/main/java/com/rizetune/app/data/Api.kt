package com.rizetune.app.data

import com.rizetune.app.tr
import android.content.Context
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit

/** [message] is read when it is shown, in the language of that moment. */
class ApiException(val code: Int, private val raw: String) : Exception(raw) { override val message get() = trServer(raw) }

/** The server's {"error": "..."} text, else "HTTP <code>". */
internal fun errorText(body: String, code: Int): String =
    runCatching { JSONObject(body).optString("error") }.getOrNull()?.takeIf { it.isNotEmpty() } ?: "HTTP $code"

/** Persisted session: server URL, token, user, stable device id. */
class Session(ctx: Context) {
    private val p = ctx.getSharedPreferences("session", Context.MODE_PRIVATE)
    var server: String
        get() = p.getString("server", "")!!
        set(v) = p.edit().putString("server", v.trimEnd('/')).apply()
    var token: String?
        get() = p.getString("token", null)
        set(v) = p.edit().putString("token", v).apply()
    var user: User?
        get() = p.getString("user", null)?.let { runCatching { JSONObject(it).let { j -> User(j.getInt("id"), j.getString("username"), j.optBoolean("isAdmin")) } }.getOrNull() }
        set(v) = p.edit().putString("user", v?.let { JSONObject().put("id", it.id).put("username", it.username).put("isAdmin", it.isAdmin).toString() }).apply()
    val deviceId: String = p.getString("device", null) ?: ("android-" + UUID.randomUUID().toString().take(8)).also { p.edit().putString("device", it).apply() }
    val deviceName: String = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}".replace("motorola moto", "Moto", ignoreCase = true)
    val loggedIn = MutableStateFlow(token != null)

    /** A 401 ends the session only if it answered the token that is still current: a late reply to the
     *  previous account's request must not sign out the account that logged in meanwhile. */
    @Synchronized fun expire(sentToken: String?) {
        if (sentToken == null || token != sentToken) return
        token = null; loggedIn.value = false
    }
}

/** True when an HTTP reply should end the session (see Session.expire). Login answers 401 for a wrong password. */
internal fun endsSession(code: Int, path: String, sentToken: String?, currentToken: String?) =
    code == 401 && !path.startsWith("/api/auth") && sentToken != null && sentToken == currentToken

/** Optional server features (GET /api/server-info → {features:{ingest}}). A missing field (older server) means enabled. */
object ServerFeatures {
    /** "Caçar": web discovery, link/playlist ingest, YouTube/Spotify imports, overrides. Self-hosters can turn it off. */
    var ingest by androidx.compose.runtime.mutableStateOf(true)
    val DISABLED get() = tr("O Caçar está desativado neste servidor", "Hunt (downloading from the web) is turned off on this server")
}

class Api(private val session: Session) {
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true).build()
    private val json = "application/json; charset=utf-8".toMediaType()
    val base get() = session.server
    fun authHeader() = session.token?.let { "Bearer $it" }

    /** Runs an authorised request (token header added here) and returns the body; non-2xx → ApiException.
     *  Every path that talks to the server with the session token goes through this, so a 401 is handled once. */
    fun execute(path: String, client: OkHttpClient = http, server: String = base, build: Request.Builder.() -> Unit): String {
        val sent = session.token
        val b = Request.Builder().url(server + path)
        sent?.let { b.header("Authorization", "Bearer $it") }
        b.apply(build)
        return client.newCall(b.build()).execute().use { r ->
            val text = r.body.string()
            checkAuth(path, sent, r.code)
            if (!r.isSuccessful) throw ApiException(r.code, errorText(text, r.code))
            text
        }
    }
    /** Token as it is right now: callers that read a response themselves pass it back to checkAuth. */
    fun token() = session.token
    /** Same 401 rule for callers that read the response themselves (streams). */
    fun checkAuth(path: String, sent: String?, code: Int) { if (endsSession(code, path, sent, session.token)) session.expire(sent) }

    private suspend fun call(method: String, path: String, body: JSONObject? = null, server: String = base, client: OkHttpClient = http): String = withContext(Dispatchers.IO) {
        execute(path, client, server) {
            when (method) {
                "GET" -> get()
                "DELETE" -> delete()
                else -> method(method, (body ?: JSONObject()).toString().toRequestBody(json))
            }
        }
    }
    private suspend fun obj(path: String) = JSONObject(call("GET", path))
    private suspend fun arr(path: String) = JSONArray(call("GET", path))
    private fun q(s: String) = URLEncoder.encode(s, "UTF-8")

    /** The server is persisted only once it accepted the login: a typo must not replace a working address. */
    suspend fun login(server: String, username: String, password: String): User {
        val srv = server.trim().trimEnd('/')
        val r = JSONObject(call("POST", "/api/auth/login", JSONObject().put("username", username).put("password", password), server = srv))
        val token = r.getString("token")
        val u = r.getJSONObject("user").let { User(it.getInt("id"), it.getString("username"), it.optBoolean("isAdmin")) }
        // user before token: anything keyed on the account (scrobble queue) must never see the new token with the old user
        session.server = srv; session.user = u; session.token = token; session.loggedIn.value = true
        return u
    }
    private fun requireIngest() { if (!ServerFeatures.ingest) error(ServerFeatures.DISABLED) }
    /** Public feature flags; a failed request keeps the last known value, a missing field means enabled. */
    suspend fun refreshFeatures() {
        runCatching { JSONObject(call("GET", "/api/server-info")) }.onSuccess { j ->
            ServerFeatures.ingest = j.optJSONObject("features")?.optBoolean("ingest", true) ?: true
        }
    }
    fun logout() { session.token = null; session.user = null; session.loggedIn.value = false }

    suspend fun tracks(limit: Int = 1000) = arr("/api/tracks?limit=$limit").map { it.toTrack() }
    suspend fun track(id: Int) = obj("/api/tracks/$id").toTrack()
    suspend fun albums() = arr("/api/albums?limit=500").map { it.toAlbum() }
    suspend fun album(id: Int) = obj("/api/albums/$id").toAlbum()
    suspend fun artists() = arr("/api/artists?limit=500").map { it.toArtist() }
    suspend fun artist(id: Int) = obj("/api/artists/$id").toArtist()
    suspend fun recent(limit: Int = 8) = arr("/api/me/recent?limit=$limit").map { it.toTrack() }
    /** Listening history for Início (oldest first, with done / skip). */
    suspend fun history(limit: Int = 5000) = withContext(Dispatchers.Default) { parseHistory(call("GET", "/api/me/history?limit=$limit")) }
    suspend fun search(s: String): SearchResult {
        val o = obj("/api/search?q=${q(s)}")
        return SearchResult(o.getJSONArray("tracks").map { it.toTrack() }, o.getJSONArray("albums").map { it.toAlbum() },
            o.getJSONArray("artists").map { Artist(it.getInt("id"), it.getString("name")) })
    }
    suspend fun discover(s: String) = requireIngest().let { arr("/api/discover?q=${q(s)}").map { it.toDiscover() } }
    suspend fun ingest(deezerId: Long): JSONObject = requireIngest().let { JSONObject(call("POST", "/api/ingest", JSONObject().put("deezerId", deezerId))) }
    suspend fun ingestUrl(url: String): JSONObject = requireIngest().let { JSONObject(call("POST", "/api/ingest", JSONObject().put("url", url))) }
    suspend fun override(trackId: Int, url: String) = requireIngest().let { call("POST", "/api/tracks/$trackId/override", JSONObject().put("url", url)) }

    suspend fun likeIds(): Set<Int> = JSONArray(call("GET", "/api/likes/ids")).let { a -> (0 until a.length()).map { a.getInt(it) }.toSet() }
    suspend fun likes() = arr("/api/likes").map { it.toTrack() }
    suspend fun setLike(id: Int, on: Boolean) = call(if (on) "PUT" else "DELETE", "/api/likes/$id")

    /** trackId → grade (1..6) for this account. */
    suspend fun grades(): Map<Int, Int> = parseGrades(call("GET", "/api/grades"))
    /** Notas tab: graded tracks, highest grade first, each with its grade. */
    suspend fun gradedTracks(): List<Pair<Track, Int>> = arr("/api/grades/tracks").map { it.toTrack() to it.optInt("grade") }
    /** null (or 0) removes the grade. */
    suspend fun setGrade(id: Int, grade: Int?) {
        if (grade == null || grade == 0) call("DELETE", "/api/grades/$id") else call("PUT", "/api/grades/$id", JSONObject().put("grade", grade))
    }

    suspend fun playlists() = arr("/api/playlists").map { it.toPlaylist() }
    suspend fun playlist(id: Int) = obj("/api/playlists/$id").toPlaylist()
    suspend fun createPlaylist(name: String, collaborative: Boolean, trackIds: List<Int> = emptyList()): Int =
        JSONObject(call("POST", "/api/playlists", JSONObject().put("name", name).put("collaborative", collaborative).put("trackIds", JSONArray(trackIds)))).getInt("id")
    suspend fun addToPlaylist(id: Int, trackIds: List<Int>) = call("POST", "/api/playlists/$id/tracks", JSONObject().put("trackIds", JSONArray(trackIds)))
    suspend fun removeFromPlaylist(id: Int, entryId: Long) = call("DELETE", "/api/playlists/$id/tracks/$entryId")
    suspend fun updatePlaylist(id: Int, name: String, description: String, collaborative: Boolean, color: String) =
        call("PATCH", "/api/playlists/$id", JSONObject().put("name", name).put("description", description).put("collaborative", collaborative).put("color", color))
    suspend fun deletePlaylist(id: Int) = call("DELETE", "/api/playlists/$id")
    suspend fun sortPlaylist(id: Int, by: String) = call("POST", "/api/playlists/$id/sort", JSONObject().put("by", by))
    suspend fun shiftInPlaylist(id: Int, entryId: Long, delta: Int) = call("POST", "/api/playlists/$id/shift", JSONObject().put("entryId", entryId).put("delta", delta))
    suspend fun removePlaylistCover(id: Int) = call("DELETE", "/api/playlists/$id/cover")
    suspend fun uploadPlaylistCover(id: Int, bytes: ByteArray, mime: String): String = withContext(Dispatchers.IO) {
        val body = okhttp3.MultipartBody.Builder().setType(okhttp3.MultipartBody.FORM)
            .addFormDataPart("file", "cover", bytes.toRequestBody(mime.toMediaType())).build()
        JSONObject(execute("/api/playlists/$id/cover") { post(body) }).getString("coverHash")
    }

    suspend fun lyrics(id: Int) = obj("/api/tracks/$id/lyrics").toLyrics()
    suspend fun waveform(id: Int): FloatArray = obj("/api/tracks/$id/waveform").getJSONArray("peaks").let { a -> FloatArray(a.length()) { a.getDouble(it).toFloat() } }
    suspend fun radio(seed: Int) = arr("/api/radio?seed=$seed&limit=50").map { it.toTrack() }
    suspend fun smartShuffle(ids: List<Int>): List<Int> = JSONObject(call("POST", "/api/smart-shuffle", JSONObject().put("trackIds", JSONArray(ids)))).getJSONArray("order").let { a -> (0 until a.length()).map { a.getInt(it) } }
    suspend fun users() = arr("/api/users").map { User(it.getInt("id"), it.getString("username")) }
    suspend fun blend(userId: Int): Blend = obj("/api/blend/$userId").let { o ->
        Blend(o.getJSONObject("with").getString("username"), o.getInt("compatibility"), o.getJSONArray("sharedArtists").let { a -> (0 until a.length()).map { a.getString(it) } },
            o.getJSONArray("tracks").map { it.toTrack() }, o.optBoolean("enoughData"))
    }
    suspend fun rewind(period: String) = obj("/api/rewind?period=$period&tz=${q(java.util.TimeZone.getDefault().id)}").toRewind()
    suspend fun importPlaylist(url: String, name: String?, collaborative: Boolean, mode: String = "stream", items: JSONArray? = null): JSONObject = requireIngest().let {
        JSONObject(call("POST", "/api/playlists/import", JSONObject().put("url", url).put("collaborative", collaborative).put("mode", mode).apply { if (!name.isNullOrBlank()) put("name", name); items?.let { put("items", it) } })) }
    suspend fun listen(deezerId: Long): Track = requireIngest().let { JSONObject(call("POST", "/api/remote", JSONObject().put("deezerId", deezerId))).toTrack() }
    suspend fun listenUrl(url: String, title: String? = null, artist: String? = null, durationMs: Long? = null): Track = requireIngest().let {
        JSONObject(call("POST", "/api/remote", JSONObject().put("url", url).apply { title?.let { put("title", it) }; artist?.let { put("artist", it) }; durationMs?.let { put("durationMs", it) } })).toTrack() }
    suspend fun discoverYoutube(q: String): List<JSONObject> = requireIngest().let { JSONArray(call("GET", "/api/discover/youtube?q=${q(q)}")).let { a -> (0 until a.length()).map { a.getJSONObject(it) } } }
    suspend fun discoverYoutubePlaylists(q: String): List<JSONObject> = requireIngest().let { JSONArray(call("GET", "/api/discover/youtube-playlists?q=${q(q)}")).let { a -> (0 until a.length()).map { a.getJSONObject(it) } } }
    suspend fun youtubePlaylist(listId: String) = requireIngest().let { arr("/api/youtube/playlist?list=${q(listId)}").map { it.toTrack() } }
    suspend fun radioSimilar(trackId: Int, exclude: List<Int>, count: Int = 8) =
        JSONArray(call("POST", "/api/radio/similar", JSONObject().put("trackId", trackId).put("exclude", JSONArray(exclude.filter { it > 0 }.takeLast(1500))).put("count", count)))
            .let { a -> (0 until a.length()).map { a.getJSONObject(it).toTrack() } }
    suspend fun materialize(trackId: Int) = requireIngest().let { call("POST", "/api/tracks/$trackId/materialize") }
    suspend fun uploads() = arr("/api/uploads").map { it.toTrack() }
    suspend fun playlistImport(playlistId: Int): ImportStatus? = call("GET", "/api/playlists/$playlistId/import").let { if (it.isBlank() || it == "null") null else JSONObject(it).toImport() }
    suspend fun syncImport(id: Int, items: JSONArray? = null): JSONObject = requireIngest().let { JSONObject(call("POST", "/api/imports/$id/sync", items?.let { JSONObject().put("items", it) })) }
    suspend fun retryImport(id: Int): JSONObject = requireIngest().let { JSONObject(call("POST", "/api/imports/$id/retry")) }
    suspend fun blends(): List<JSONObject> = JSONArray(call("GET", "/api/blends")).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
    suspend fun inviteBlend(userId: Int): JSONObject = JSONObject(call("POST", "/api/blends", JSONObject().put("userId", userId)))
    suspend fun acceptBlend(id: Int) = call("POST", "/api/blends/$id/accept")
    suspend fun declineBlend(id: Int) = call("POST", "/api/blends/$id/decline")
    suspend fun leaveBlend(id: Int) = call("DELETE", "/api/blends/$id")
    suspend fun blendDetail(id: Int): JSONObject = obj("/api/blends/$id")
    suspend fun saveBlend(id: Int): JSONObject = JSONObject(call("POST", "/api/blends/$id/save"))
    suspend fun invites(): List<JSONObject> = JSONArray(call("GET", "/api/invites")).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
    suspend fun createInvite(name: String): JSONObject = JSONObject(call("POST", "/api/invites", JSONObject().put("name", name)))
    suspend fun resetInvite(id: Int): JSONObject = JSONObject(call("POST", "/api/invites/$id/reset"))
    /** The server revokes older tokens on a password change and answers with a fresh one; keep the old one if it
     *  sends none (older servers). Swapping the token first means a 401 to an old-token request can't sign us out. */
    suspend fun changePassword(current: String, next: String) {
        val r = call("POST", "/api/me/password", JSONObject().put("current", current).put("next", next))
        runCatching { JSONObject(r).optString("token") }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { session.token = it }
    }
    suspend fun wsTicket(): String = obj("/api/ws-ticket").getString("ticket")
    suspend fun postEvents(events: JSONArray, client: OkHttpClient? = null) = call("POST", "/api/play-events", JSONObject().put("events", events), client = client ?: http)

    fun streamUrl(id: Int, profile: String? = null) = "$base/api/tracks/$id/stream" + (profile?.let { "?profile=$it" } ?: "")
    fun coverUrl(hash: String?, size: Int = 512) = hash?.let { "$base/api/covers/$it/$size" }
}
