package com.rizetune.app.data

import com.rizetune.app.tr
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import okio.source
import org.json.JSONObject

/** "Só reprodutor": songs already on the phone (MediaStore), played locally — and optionally sent to the server. */
object DeviceMusic {
    suspend fun list(ctx: Context): List<Track> = withContext(Dispatchers.IO) {
        val col = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val proj = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.TRACK, MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.SIZE, MediaStore.Audio.Media.DISPLAY_NAME)
        val out = mutableListOf<Track>()
        ctx.contentResolver.query(col, proj, "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} > 20000", null,
            "${MediaStore.Audio.Media.ARTIST} COLLATE NOCASE, ${MediaStore.Audio.Media.ALBUM} COLLATE NOCASE, ${MediaStore.Audio.Media.TRACK}")?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val artist = c.getString(2)?.takeUnless { it == "<unknown>" } ?: NO_ARTIST.pt
                val mime = c.getString(7) ?: ""
                val name = c.getString(9) ?: ""
                out += Track(
                    id = -(id.toInt().coerceAtLeast(1)), title = c.getString(1) ?: name, trackNo = c.getInt(6).takeIf { it > 0 }?.rem(1000), durationMs = c.getLong(5),
                    artist = ArtistRef(0, artist), album = AlbumRef(0, c.getString(3) ?: NO_ALBUM.pt, null, null),
                    audio = AudioInfo(name.substringAfterLast('.', "").uppercase(), mime, mime.contains("flac") || mime.contains("wav"), null, null, null, c.getLong(8)),
                    replayGainDb = null, bpm = null, energy = null, genre = null, hasWaveform = false, lyrics = null, sha256 = null,
                    raw = JSONObject().put("local", true),
                    localUri = ContentUris.withAppendedId(col, id).toString(),
                    localArt = "content://media/external/audio/albumart/${c.getLong(4)}",
                    fileName = name,
                )
            }
        }
        out
    }

    /** Stream a device file to POST /api/upload (one file per request — Cloudflare caps a request at 100 MB). */
    suspend fun upload(ctx: Context, api: Api, t: Track): JSONObject = withContext(Dispatchers.IO) {
        val uri = Uri.parse(t.localUri ?: error(tr("sem arquivo", "no file")))
        val body = object : RequestBody() {
            override fun contentType() = (ctx.contentResolver.getType(uri) ?: "audio/mpeg").toMediaType()
            override fun contentLength() = t.audio.sizeBytes.takeIf { it > 0 } ?: -1
            override fun writeTo(sink: BufferedSink) { ctx.contentResolver.openInputStream(uri)!!.source().use { sink.writeAll(it) } }
        }
        val form = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("file", t.fileName ?: "${t.title}.mp3", body).build()
        val req = Request.Builder().url(api.base + "/api/upload").post(form).apply { api.authHeader()?.let { header("Authorization", it) } }.build()
        api.http.newBuilder().writeTimeout(10, java.util.concurrent.TimeUnit.MINUTES).readTimeout(5, java.util.concurrent.TimeUnit.MINUTES).build()
            .newCall(req).execute().use { r ->
                val j = JSONObject(r.body.string())
                if (!r.isSuccessful) error(trServer(j.optString("error", "HTTP ${r.code}")))
                j.getJSONArray("results").getJSONObject(0)
            }
    }
}
