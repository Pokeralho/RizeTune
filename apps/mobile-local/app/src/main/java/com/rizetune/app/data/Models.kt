package com.rizetune.app.data

import com.rizetune.app.both
import com.rizetune.app.tr
import org.json.JSONArray
import org.json.JSONObject

data class ArtistRef(val id: Int, val name: String)
data class AlbumRef(val id: Int, val title: String, val year: Int?, val coverHash: String?)
/** What a song says when its file has no artist or album tag. The Portuguese text is the value that is kept and compared; [label] is the one to show. */
val NO_ARTIST = both("Artista desconhecido", "Unknown artist")
val NO_ALBUM = both("Sem álbum", "No album")
/** The artist of an album whose songs are by many artists and whose files name no album artist. */
val VARIOUS = both("Vários artistas", "Various artists")
fun artistEn(name: String) = when (name) { NO_ARTIST.pt -> NO_ARTIST.en; VARIOUS.pt -> VARIOUS.en; else -> name }
fun albumEn(title: String) = if (title == NO_ALBUM.pt) NO_ALBUM.en else title
fun artistLabel(name: String) = when (name) { NO_ARTIST.pt -> NO_ARTIST.text; VARIOUS.pt -> VARIOUS.text; else -> name }
fun albumLabel(title: String) = if (title == NO_ALBUM.pt) NO_ALBUM.text else title
val ArtistRef.label get() = artistLabel(name)
val AlbumRef.label get() = albumLabel(title)
data class AudioInfo(val codec: String?, val container: String?, val lossless: Boolean, val bitrate: Int?, val sampleRate: Int?, val bitDepth: Int?, val sizeBytes: Long)

data class Track(
    val id: Int, val title: String, val trackNo: Int?, val durationMs: Long,
    val artist: ArtistRef, val album: AlbumRef, val audio: AudioInfo,
    val replayGainDb: Double?, val bpm: Double?, val energy: Double?, val genre: String?,
    val hasWaveform: Boolean, val lyrics: String?, val sha256: String?,
    val entryId: Long? = null, val addedBy: String? = null, val from: String? = null,
    val remote: Boolean = false, val localUri: String? = null, val localArt: String? = null, val fileName: String? = null,
    val raw: JSONObject,
) {
    /** A podcast episode: has its own section and stays out of mixes, shuffle, radio and the Recap. */
    val podcast: Boolean get() = raw.optBoolean("podcast")
    /** It comes from a video, which can be watched. */
    val video: Boolean get() = id < 0 && raw.optString("ytUrl").isNotEmpty()
    val techBadge: String
        get() {
            val codec = (audio.codec ?: audio.container ?: "AUDIO").split(' ', '(').first().uppercase().replace("MPEG", "MP3")
            val q = if (audio.lossless && audio.bitDepth != null && audio.sampleRate != null) "${audio.bitDepth}B/${String.format(java.util.Locale.US, "%.1f", audio.sampleRate / 1000.0).removeSuffix(".0")}KHZ"
            else audio.bitrate?.let { "${it / 1000} kbps" }
            return listOfNotNull(codec, q, bpm?.let { "${it.toInt()} BPM" }).joinToString(" • ")
        }
}

data class Album(val id: Int, val title: String, val year: Int?, val coverHash: String?, val artist: ArtistRef, val trackCount: Int, val tracks: List<Track> = emptyList())
/** Songs of one artist whose files name no real album: shown by the song or the artist, never as an album called "Sem álbum". */
val Album.loose get() = title == NO_ALBUM.pt
/** What an album's card and page are called: its title, or for loose songs the song itself / the artist. */
val Album.heading get() = if (!loose) both(title) else if (trackCount == 1 && tracks.isNotEmpty()) both(tracks[0].title) else both(artist.name, artistEn(artist.name))
data class Artist(val id: Int, val name: String, val albumCount: Int = 0, val albums: List<Album> = emptyList())
data class Playlist(
    val id: Int, val name: String, val description: String?, val collaborative: Boolean, val owner: String,
    val mine: Boolean, val canEdit: Boolean, val trackCount: Int, val covers: List<String>, val tracks: List<Track> = emptyList(),
    /** a picture for the whole playlist (imported ones bring the original cover; a picture picked on the phone, see [customCover]) */
    val cover: String? = null,
    val customCover: Boolean = false,
    /** "#RRGGBB" (the web's swatches) or null */
    val color: String? = null,
)
private val IMPORTED = Regex("^Importada do (.+)$")
/** The name older versions wrote for a playlist read from a plain link; "link" now. Both mean the same. */
private const val OLD_LINK = "YouTube"
/** The description an import writes ([source]: LinkList.source). Kept in Portuguese, shown through [aboutLabel]. */
fun importedFrom(source: String) = "Importada do $source"
fun importedByLink(description: String?) = description == importedFrom("link") || description == importedFrom(OLD_LINK)
/** A playlist's description as shown: the one an import writes follows the language, anything the user wrote is left alone. */
fun aboutLabel(text: String): String = if (importedByLink(text)) tr("Importada por link", "Imported from a link")
    else IMPORTED.find(text)?.let { val from = it.groupValues[1]; tr("Importada do $from", "Imported from $from") } ?: text
/** Owner of every playlist here. */
const val ME = "me"
val Playlist.by get() = if (owner == ME) tr("você", "you") else owner
data class SearchResult(val tracks: List<Track>, val albums: List<Album>, val artists: List<Artist>)
data class Discover(val deezerId: Long, val title: String, val artist: String, val album: String, val durationMs: Long, val cover: String?, val explicit: Boolean, val inLibrary: Int?)
/** [translation]: a second LRC line with the same stamp, shown smaller under this one. */
data class LyricLine(val t: Long, val text: String, val words: List<Pair<Long, String>>?, val translation: String? = null)
/** Lyrics that came with the song: its own .lrc or tags. */
const val LYRICS_FILE = "arquivo"
/** Lyrics that are the video's captions: written by people, or heard automatically. */
const val LYRICS_VIDEO = "video"; const val LYRICS_HEARD = "heard"
/** [source]: where the text came from ([LYRICS_FILE], [LYRICS_VIDEO], [LYRICS_HEARD] or "LRCLIB"), shown under the lyrics. */
data class Lyrics(val synced: Boolean, val lines: List<LyricLine>, val status: String?, val source: String? = null)
data class User(val id: Int, val username: String, val isAdmin: Boolean = false)
data class Blend(val withName: String, val compatibility: Int, val shared: List<String>, val tracks: List<Track>, val enoughData: Boolean)
data class Rewind(
    val minutes: Int, val plays: Int, val uniqueTracks: Int, val uniqueArtists: Int,
    val topArtists: List<Triple<String, Int, String?>>, val topTracks: List<Track>, val clock: List<Int>,
    val listenerType: String?, val discovered: List<String>, val jamMinutes: Int, val jamSessions: Int,
)

data class ImportStatus(
    val id: Int, val source: String, val url: String, val total: Int, val ready: Int, val pending: Int, val running: Int, val failed: Int,
    val done: Boolean, val failedItems: List<Pair<String, String>>,
)
val VIDEO_LINK = Regex("""https?://(?:(?:www|m|music)\.)?(?:youtube\.com/(?:watch\?\S*v=|shorts/)|youtu\.be/)[A-Za-z0-9_-]{11}\S*""", RegexOption.IGNORE_CASE)
val PLAYLIST_LINK = Regex("""(https?://(open\.spotify\.com/(intl-[a-z-]+/)?(playlist|album)/|((www|music|m)\.)?youtube\.com/\S*[?&]list=)|spotify:(playlist|album):)\S+""", RegexOption.IGNORE_CASE)

// ---------------------------------------------------------------- parsing
fun JSONObject.toImport() = ImportStatus(getInt("id"), getString("source"), getString("url"), optInt("total"), optInt("ready"), optInt("pending"), optInt("running"),
    optInt("failed"), optBoolean("done"), optJSONArray("failedItems")?.map { it.optString("title") to it.optString("artist") } ?: emptyList())
private fun JSONObject.optIntOrNull(k: String) = if (isNull(k) || !has(k)) null else optInt(k)
private fun JSONObject.optLongOrNull(k: String) = if (isNull(k) || !has(k)) null else optLong(k)
private fun JSONObject.optDoubleOrNull(k: String) = if (isNull(k) || !has(k)) null else optDouble(k)
private fun JSONObject.optStr(k: String) = if (isNull(k) || !has(k)) null else optString(k)
fun <T> JSONArray.map(f: (JSONObject) -> T): List<T> = (0 until length()).map { f(getJSONObject(it)) }

fun JSONObject.toTrack(): Track {
    val ar = getJSONObject("artist"); val al = getJSONObject("album"); val a = optJSONObject("audio") ?: JSONObject()
    return Track(
        id = getInt("id"), title = getString("title"), trackNo = optIntOrNull("trackNo"), durationMs = optLongOrNull("durationMs") ?: 0,
        artist = ArtistRef(ar.getInt("id"), ar.getString("name")),
        album = AlbumRef(al.getInt("id"), al.getString("title"), al.optIntOrNull("year"), al.optStr("coverHash")),
        audio = AudioInfo(a.optStr("codec"), a.optStr("container"), a.optBoolean("lossless"), a.optIntOrNull("bitrate"), a.optIntOrNull("sampleRate"), a.optIntOrNull("bitDepth"), a.optLong("sizeBytes")),
        replayGainDb = optJSONObject("replayGain")?.optDoubleOrNull("trackDb"), bpm = optDoubleOrNull("bpm"), energy = optDoubleOrNull("energy"), genre = optStr("genre"),
        hasWaveform = optBoolean("hasWaveform"), lyrics = optStr("lyrics"), sha256 = optStr("sha256"),
        entryId = optLongOrNull("entryId"), addedBy = optStr("addedBy"), from = optStr("from"), remote = optBoolean("remote"), raw = this,
    )
}
fun JSONObject.toAlbum(): Album {
    val ar = getJSONObject("artist")
    return Album(getInt("id"), getString("title"), optIntOrNull("year"), optStr("coverHash"), ArtistRef(ar.getInt("id"), ar.getString("name")), optInt("trackCount"),
        optJSONArray("tracks")?.map { it.toTrack() } ?: emptyList())
}
fun JSONObject.toArtist() = Artist(getInt("id"), getString("name"), optInt("albumCount"), optJSONArray("albums")?.map { it.toAlbum() } ?: emptyList())
fun JSONObject.toPlaylist(): Playlist {
    val owner = optJSONObject("owner")
    val covers = optJSONArray("covers")?.let { a -> (0 until a.length()).mapNotNull { a.optString(it).takeIf { s -> s.isNotEmpty() && s != "null" } } } ?: emptyList()
    val tracks = optJSONArray("tracks")?.map { it.toTrack() } ?: emptyList()
    return Playlist(getInt("id"), getString("name"), optStr("description"), optBoolean("collaborative"), owner?.optString("username") ?: "",
        optBoolean("mine"), optBoolean("canEdit", optBoolean("mine")), if (has("trackCount")) optInt("trackCount") else tracks.size,
        covers.ifEmpty { mosaicCovers(tracks) }, tracks, customCover = optBoolean("customCover"), color = plColor(opt("color")))
}
fun JSONObject.toDiscover() = Discover(getLong("deezerId"), getString("title"), getString("artist"), getString("album"), optLong("durationMs"),
    optStr("coverThumb"), optBoolean("explicit"), optIntOrNull("inLibrary"))
fun JSONObject.toLyrics(): Lyrics = Lyrics(optBoolean("synced"), optJSONArray("lines")?.map { l ->
    LyricLine(l.optLong("t", -1), l.optString("text"), l.optJSONArray("words")?.map { w -> w.getLong("t") to w.getString("text") },
        l.optString("sub").takeIf { it.isNotEmpty() && !l.isNull("sub") })
} ?: emptyList(), optStr("status"))
fun JSONObject.toRewind(): Rewind {
    val clock = getJSONArray("clock")
    val jam = optJSONObject("jam") ?: JSONObject()
    return Rewind(optInt("minutes"), optInt("plays"), optInt("uniqueTracks"), optInt("uniqueArtists"),
        getJSONArray("topArtists").map { Triple(it.getString("name"), it.optInt("minutes"), it.optStr("coverHash")) },
        getJSONArray("topTracks").map { it.toTrack() }, (0 until clock.length()).map { clock.optInt(it) },
        optStr("listenerType"), getJSONArray("discoveredArtists").map { it.getString("name") }, jam.optInt("minutes"), jam.optInt("sessions"))
}
