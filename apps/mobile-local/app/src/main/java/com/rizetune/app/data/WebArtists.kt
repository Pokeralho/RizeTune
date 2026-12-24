package com.rizetune.app.data

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder

/** An artist in the public catalogue. */
data class WebArtist(val id: Long, val name: String, val picture: String?)
enum class Release { ALBUM, EP, SINGLE }
/** A record of an artist, not on the phone. */
data class WebAlbum(val id: Long, val title: String, val artist: String, val year: Int?, val cover: String?, val kind: Release)
data class WebArtistPage(val artist: WebArtist, val top: List<Discover>, val albums: List<WebAlbum>, val similar: List<WebArtist>)

private fun JSONObject.data(): List<JSONObject> = optJSONArray("data")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
private fun JSONObject.str(k: String) = if (isNull(k)) null else optString(k).ifEmpty { null }

fun webArtist(o: JSONObject): WebArtist? = o.optLong("id").takeIf { it > 0 }?.let { id ->
    // an artist with no photo has an address with nothing between the slashes
    WebArtist(id, o.str("name") ?: return null, (o.str("picture_xl") ?: o.str("picture_medium"))?.takeUnless { "/artist//" in it })
}
fun webAlbum(o: JSONObject, artist: String?): WebAlbum? = o.optLong("id").takeIf { it > 0 }?.let { id ->
    WebAlbum(id, o.str("title") ?: return null, o.optJSONObject("artist")?.str("name") ?: artist ?: "", o.str("release_date")?.take(4)?.toIntOrNull()?.takeIf { it > 0 }, o.str("cover_xl") ?: o.str("cover_medium"),
        when (o.str("record_type")) { "single" -> Release.SINGLE; "ep" -> Release.EP; else -> Release.ALBUM })
}
/** A song of the catalogue. [album]: the record it is being read from, whose songs don't repeat its name and cover. */
fun webSong(o: JSONObject, album: WebAlbum? = null): Discover? {
    val id = o.optLong("id").takeIf { it > 0 } ?: return null
    val al = o.optJSONObject("album")
    return Discover(id, o.str("title") ?: return null, o.optJSONObject("artist")?.str("name") ?: album?.artist ?: return null, album?.title ?: al?.str("title") ?: "", o.optLong("duration") * 1000,
        album?.cover ?: al?.str("cover_xl") ?: al?.str("cover_medium"), o.optBoolean("explicit_lyrics"), null)
}

private val CREDITS = Regex("""\s*[,;/&]\s*|\s+(?:feat\.?|ft\.?|featuring|part\.?|with|x|e|y|and)\s+""", RegexOption.IGNORE_CASE)
private val CHANNEL = Regex("""\s+-\s+topic$|vevo$|\s+(?:official|oficial)$""", RegexOption.IGNORE_CASE)
/** What to look for, in order: the whole name ("Fulano, Beltrano & Cia" may be one band), then the first of the people credited. */
fun artistNames(credit: String): List<String> {
    val clean = credit.trim().replace(CHANNEL, "").trim()
    return listOf(credit.trim(), clean, clean.split(CREDITS).first().trim()).filter { it.isNotEmpty() }.distinct()
}
private fun bare(s: String) = norm(s).filter { it.isLetterOrDigit() }
/** The same name but for accents, capitals and signs. */
fun sameName(a: String, b: String) = a == b || bare(a).let { it.isNotEmpty() && it == bare(b) }
/** Does this video name [artist] in its title or channel? A search for an unknown name answers with anything. */
fun byArtist(y: YtItem, artist: String) = artistNames(artist).any { n -> bare(n).let { it.isNotEmpty() && (it in bare(y.title) || it in bare(y.channel)) } }
/** Does this credit name somebody? */
fun knownArtist(name: String) = name.isNotBlank() && name != NO_ARTIST.pt && name != VARIOUS.pt

/** Artists and their records in Deezer's public catalogue (no key, no account). [read]: gets one address as JSON. */
class WebArtists(private val read: suspend (String) -> JSONObject) {
    private val pages = Lru<Long, WebArtistPage>(20)
    private val found = Lru<String, WebArtist>(200)

    private suspend fun get(path: String): JSONObject = read("https://api.deezer.com/$path").also { j ->
        j.optJSONObject("error")?.let { throw IOException(it.optString("message").ifEmpty { "error" }) }   // it answers 200 also when it refuses
    }
    suspend fun search(q: String, limit: Int = 8): List<WebArtist> = get("search/artist?limit=$limit&q=" + URLEncoder.encode(q, "UTF-8")).data().mapNotNull(::webArtist)
    suspend fun searchAlbums(q: String, limit: Int = 12): List<WebAlbum> = get("search/album?limit=$limit&q=" + URLEncoder.encode(q, "UTF-8")).data().mapNotNull { webAlbum(it, null) }

    /** The artist with this name, or null: a similar name is somebody else. */
    suspend fun named(credit: String): WebArtist? {
        found.get(credit)?.let { return it }
        for (n in artistNames(credit)) search(n).firstOrNull { sameName(it.name, n) }?.let { found.put(credit, it); return it }
        return null
    }
    /** Songs and records are what the page is for; one of them, or the similar artists, may be missing. */
    suspend fun page(a: WebArtist): WebArtistPage = pages.get(a.id) ?: coroutineScope {
        fun ask(path: String) = async { catching { get("artist/${a.id}/$path").data() } }
        val top = ask("top?limit=50"); val albums = ask("albums?limit=100"); val similar = ask("related?limit=12")
        val t = top.await(); val al = albums.await()
        if (t.isFailure && al.isFailure) throw t.exceptionOrNull()!!
        WebArtistPage(a, t.getOrDefault(emptyList()).mapNotNull { webSong(it) },
            al.getOrDefault(emptyList()).mapNotNull { webAlbum(it, a.name) }.distinctBy { norm(it.title) to it.kind }.sortedByDescending { it.year ?: 0 },
            similar.await().getOrDefault(emptyList()).mapNotNull(::webArtist)).also { if (t.isSuccess && al.isSuccess) pages.put(a.id, it) }
    }
    suspend fun album(id: Long): Pair<WebAlbum, List<Discover>> {
        val j = get("album/$id")
        val a = webAlbum(j, null) ?: throw IOException("album")
        return a to j.optJSONObject("tracks")?.data().orEmpty().mapNotNull { webSong(it, a) }
    }
}
