package com.rizetune.app.offline

import android.content.Context
import android.net.Uri
import com.rizetune.app.data.Api
import com.rizetune.app.data.Lyrics
import com.rizetune.app.data.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class OfflineEntry(val track: Track, val file: File, val profile: String, val bytes: Long)

/** Local edition: every song already lives on the phone, so there is nothing to download. Kept as a no-op for the shared UI. */
class Offline(@Suppress("UNUSED_PARAMETER") ctx: Context, @Suppress("UNUSED_PARAMETER") api: Api) {
    val entries = MutableStateFlow<Map<Int, OfflineEntry>>(emptyMap())
    val progress = MutableStateFlow<Map<Int, Float>>(emptyMap())
    val errors = MutableStateFlow<String?>(null)
    fun isOffline(id: Int) = false
    fun uriFor(id: Int): Uri? = null
    fun lyrics(id: Int): Lyrics? = null
    fun waveform(id: Int): FloatArray? = null
}

/** Listening history: written straight to local storage (feeds "Continuar ouvindo", Smart Radio and Rize Recap). */
class Scrobbler(@Suppress("UNUSED_PARAMETER") ctx: Context, private val api: Api) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    fun add(ev: JSONObject) { scope.launch { runCatching { api.postEvents(JSONArray().put(ev)) } } }
    /** Plays are batched in memory: written now (the app left the screen, playback stopped). */
    fun flush() = api.flushHistory()
    fun pending() = 0
}
