package com.rizetune.app.data

import com.rizetune.app.tr
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder

/** A playlist or album read from another platform: every song as a [Want] (streams on demand, ⇩ keeps it). */
class LinkList(val source: String, val title: String, val cover: String?, val items: List<Want>,
               /** how many songs the original has, when more than [items] came through (0 = all of them) */
               val missingOf: Int = 0, val cut: Boolean = false,
               /** what the videos of a plain link turned out to be; [left] = how many of them were not songs and stayed out */
               val kind: ListKind = ListKind.MUSIC, val left: Int = 0)
/** The playlist is not music: nothing was imported. */
class NotMusicException(val kind: ListKind) : IOException(if (kind == ListKind.PODCAST) tr("Essa playlist parece ser de podcast, não de música.", "This playlist looks like a podcast, not music.")
    else tr("Essa playlist não parece ser de música.", "This playlist doesn't look like music."))

/**
 * Playlists and albums from Spotify, Deezer, Apple Music and YouTube, with no account and no key
 * (the same readers as the PC app, apps/web/local/online.js).
 */
object Links {
    val IMPORT = Regex("""(open\.spotify\.com/(intl-[a-z-]+/)?(playlist|album|track)/|spotify:(playlist|album|track):|spotify\.(app\.)?link/|deezer\.com/([a-z]{2}/)?(playlist|album)/|link\.deezer\.com/|deezer\.page\.link/|music\.apple\.com/[a-z]{2}/(playlist|album)/|youtube\.com/\S*[?&]list=|youtu\.be/\S*[?&]list=)""", RegexOption.IGNORE_CASE)
    private val URL = Regex("""https?://\S+|spotify:\S+""")

    /** The first supported link inside a pasted or shared text ("Ouça no Spotify: https://…"). */
    fun find(text: String): String? = URL.findAll(text).map { it.value.trimEnd('.', ',', ')', '"', '”') }.firstOrNull { IMPORT.containsMatchIn(it) }
        ?: text.trim().takeIf { IMPORT.containsMatchIn(it) }

    fun sourceName(u: String) = when {
        u.contains("spotify", true) -> "Spotify"; u.contains("deezer", true) -> "Deezer"
        u.contains("apple", true) -> "Apple Music"; else -> "link"
    }

    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private val SPACES = Regex("\\s+")
    private fun plain(s: String?) = (s ?: "").replace(' ', ' ').replace(SPACES, " ").trim()

    private fun want(pfx: String, id: String?, title: String?, artist: String?, album: String?, durationMs: Long, cover: String?, deezerId: Long? = null, ytUrl: String? = null): Want {
        val t = plain(title); val a = plain(artist).ifEmpty { "—" }
        val key = if (!id.isNullOrEmpty()) "$pfx:$id" else "q:${norm(a)}|${norm(t)}"
        return Want(key, t, a, plain(album).ifEmpty { null }, durationMs, cover, deezerId, ytUrl)
    }

    /** GET a page (redirects followed) → final URL + body. */
    private fun page(http: OkHttpClient, url: String): Pair<String, String> =
        http.newCall(Request.Builder().url(url).header("User-Agent", UA).header("Accept-Language", "pt-BR,pt;q=0.9,en;q=0.8").build()).execute().use {
            if (!it.isSuccessful) throw IOException(if (it.code == 404) tr("playlist não encontrada (privada ou apagada?)", "playlist not found (private or deleted?)") else "HTTP ${it.code}")
            it.request.url.toString() to it.body.string()
        }

    private fun json(http: OkHttpClient, url: String): JSONObject = JSONObject(page(http, url).second)

    suspend fun read(ctx: Context, http: OkHttpClient, online: Online, url: String, account: YouTubeAccount?, onProgress: (Int, Int) -> Unit): LinkList = withContext(Dispatchers.IO) {
        val u = url.trim()
        when {
            u.contains("spotify", true) -> spotify(ctx, http, u, onProgress)
            u.contains("deezer", true) -> deezer(http, u, onProgress)
            u.contains("music.apple.com", true) -> apple(http, u)
            u.contains("youtu", true) -> {
                // a private playlist only opens with the user's own account (its first hundred songs)
                val (name, items) = catching { online.playlist(u, 500, long = true) }.let { r ->
                    if (account == null || r.getOrNull()?.second?.isNotEmpty() == true) r.getOrThrow() else "" to account.playlist(u)
                }
                val kind = listKind(name, items)
                val songs = if (kind == ListKind.MUSIC) items.filter { it.durationMs < 1_200_000 && !notSong(it) } else items
                LinkList("link", name.ifBlank { tr("Playlist importada", "Imported playlist") }, items.firstOrNull()?.thumb, songs.map { online.wantOf(it) }, kind = kind, left = items.size - songs.size)
            }
            else -> error(tr("não reconheci esse link de playlist ou álbum", "this playlist or album link was not recognized"))
        }
    }

    // ---------------------------------------------------------------- Spotify
    private val SPOTIFY = Regex("""open\.spotify\.com/(?:intl-[a-z-]+/)?(playlist|album|track)/([A-Za-z0-9]+)|spotify:(playlist|album|track):([A-Za-z0-9]+)""")
    private val NEXT_DATA = Regex("""<script id="__NEXT_DATA__" type="application/json">([\s\S]*?)</script>""")

    private suspend fun spotify(ctx: Context, http: OkHttpClient, link: String, onProgress: (Int, Int) -> Unit): LinkList {
        var url = link
        if (Regex("""spotify\.(app\.)?link/""", RegexOption.IGNORE_CASE).containsMatchIn(url)) url = page(http, url).first
        val m = SPOTIFY.find(url) ?: error(tr("link do Spotify não reconhecido", "Spotify link not recognized"))
        val kind = m.groupValues[1].ifEmpty { m.groupValues[3] }; val id = m.groupValues[2].ifEmpty { m.groupValues[4] }
        val first = spotifyEmbed(http, kind, id)
        if (kind != "playlist" || first.items.size < 100) return first
        // the public embed stops at 100: read the whole playlist page in an off-screen WebView
        // a cancelled import stops here (catching lets cancellation through); any other failure keeps the first 100
        val r = catching { withContext(Dispatchers.Main) { SpotifyReader.read(ctx, "https://open.spotify.com/playlist/$id", onProgress) } }
            .onFailure { android.util.Log.w("RizeTune", "Spotify: full read failed, keeping the first 100", it) }.getOrNull()
            ?: return LinkList(first.source, first.title, first.cover, first.items, cut = true)
        if (r.items.length() <= first.items.size) return LinkList(first.source, first.title, first.cover, first.items, cut = true)
        val items = (0 until r.items.length()).map { r.items.getJSONObject(it) }.map { t ->
            want("sp", t.optString("id"), t.optString("title"), t.optString("artist"), t.optString("album"), t.optLong("durationMs"), null)
        }
        return LinkList("Spotify", r.name ?: first.title, first.cover, items, missingOf = if (r.total > items.size) r.total else 0)
    }

    private fun spotifyEmbed(http: OkHttpClient, kind: String, id: String): LinkList {
        val text = page(http, "https://open.spotify.com/embed/$kind/$id").second
        val e = NEXT_DATA.find(text)?.let { runCatching { JSONObject(it.groupValues[1]) }.getOrNull() }
            ?.optJSONObject("props")?.optJSONObject("pageProps")?.optJSONObject("state")?.optJSONObject("data")?.optJSONObject("entity")
            ?: error(tr("playlist do Spotify vazia ou privada", "the Spotify playlist is empty or private"))
        val name = e.optString("name").ifEmpty { e.optString("title") }.ifEmpty { "Spotify" }
        val sources = e.optJSONObject("coverArt")?.optJSONArray("sources") ?: e.optJSONObject("visualIdentity")?.optJSONArray("image") ?: JSONArray()
        val cover = (0 until sources.length()).map { sources.getJSONObject(it) }.maxByOrNull { it.optInt("width") }?.optString("url")?.ifEmpty { null }
        val list = e.optJSONArray("trackList")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
            ?: if (kind == "track") listOf(JSONObject().put("uri", e.optString("uri")).put("title", name)
                .put("subtitle", e.optJSONArray("artists")?.let { a -> (0 until a.length()).joinToString(", ") { a.getJSONObject(it).optString("name") } } ?: "")
                .put("duration", e.optJSONObject("duration")?.optLong("totalMilliseconds") ?: e.optLong("duration")))
            else emptyList()
        val items = list.filter { it.optString("title").isNotEmpty() }.map { t ->
            want("sp", t.optString("uri").substringAfterLast(':'), t.optString("title"), t.optString("subtitle"), if (kind == "album") name else null,
                t.optLong("duration"), if (kind == "album") cover else null)
        }
        return LinkList("Spotify", name, cover, items)
    }

    // ---------------------------------------------------------------- Deezer (public API)
    private fun deezerTrack(t: JSONObject, al: JSONObject?): Want {
        val alb = t.optJSONObject("album")
        return want("dz", t.optLong("id").toString(), t.optString("title"), t.optJSONObject("artist")?.optString("name"), alb?.optString("title") ?: al?.optString("title"),
            t.optLong("duration") * 1000, (alb?.optString("cover_xl") ?: al?.optString("cover_xl"))?.ifEmpty { null }, deezerId = t.optLong("id"))
    }

    private fun deezer(http: OkHttpClient, link: String, onProgress: (Int, Int) -> Unit): LinkList {
        var url = link
        if (Regex("""link\.deezer\.com|deezer\.page\.link""", RegexOption.IGNORE_CASE).containsMatchIn(url)) url = page(http, url).first
        val m = Regex("""deezer\.com/(?:[a-z]{2}/)?(playlist|album)/(\d+)""", RegexOption.IGNORE_CASE).find(url) ?: error(tr("link do Deezer não reconhecido", "Deezer link not recognized"))
        val (kind, id) = m.destructured
        val head = json(http, "https://api.deezer.com/$kind/$id")
        head.optJSONObject("error")?.let { error(tr("o Deezer não liberou essa ${if (kind == "album") "álbum" else "playlist"} (privada?)", "Deezer did not let us read this ${if (kind == "album") "album" else "playlist"} (private?)")) }
        val items = mutableListOf<Want>()
        if (kind == "album") head.optJSONObject("tracks")?.optJSONArray("data")?.let { a -> for (i in 0 until a.length()) items += deezerTrack(a.getJSONObject(i), head) }
        else {
            var i = 0
            while (i < 3000) {
                val r = json(http, "https://api.deezer.com/playlist/$id/tracks?index=$i&limit=100")
                val a = r.optJSONArray("data") ?: break
                for (k in 0 until a.length()) items += deezerTrack(a.getJSONObject(k), null)
                onProgress(items.size, head.optInt("nb_tracks"))
                if (!r.has("next") || a.length() == 0) break
                i += 100
            }
        }
        return LinkList("Deezer", head.optString("title").ifEmpty { "Deezer" }, head.optString("picture_xl").ifEmpty { head.optString("cover_xl") }.ifEmpty { null }, items)
    }

    // ---------------------------------------------------------------- Apple Music (the page's serialized data)
    private val APPLE_DATA = Regex("""<script type="application/json" id="serialized-server-data">([\s\S]*?)</script>""")

    private fun apple(http: OkHttpClient, link: String): LinkList {
        val url = link.substringBefore('?')
        val text = page(http, url).second
        val d = APPLE_DATA.find(text)?.let { runCatching { JSONObject(it.groupValues[1]) }.getOrNull() ?: runCatching { JSONArray(it.groupValues[1]).let { a -> JSONObject().put("data", a) } }.getOrNull() }
            ?.optJSONArray("data")?.optJSONObject(0)?.optJSONObject("data")
        val sections = d?.optJSONArray("sections") ?: error(tr("não consegui ler a página do Apple Music", "couldn't read the Apple Music page"))
        val secs = (0 until sections.length()).map { sections.getJSONObject(it) }
        val head = secs.firstOrNull { it.optString("itemKind").contains("Header", true) }?.optJSONArray("items")?.optJSONObject(0) ?: JSONObject()
        fun art(a: JSONObject?, n: Int) = a?.optJSONObject("dictionary")?.optString("url")?.ifEmpty { null }
            ?.replace("{w}x{h}bb.{f}", "${n}x${n}bb.jpg")?.replace("{w}", "$n")?.replace("{h}", "$n")?.replace("{f}", "jpg")
        fun names(a: JSONArray?) = a?.let { (0 until it.length()).joinToString(", ") { i -> it.getJSONObject(i).optString("title") } } ?: ""
        val headArtist = names(head.optJSONArray("subtitleLinks"))
        val isAlbum = url.contains("/album/")
        val items = secs.filter { val k = it.optString("itemKind"); k.contains("track", true) && !k.contains("Header", true) && !k.contains("Footer", true) }
            .flatMap { s -> s.optJSONArray("items")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } } ?: emptyList() }
            .filter { it.optString("title").isNotEmpty() && it.optJSONObject("contentDescriptor")?.optString("kind") == "song" }
            .map { t ->
                val id = t.optJSONObject("contentDescriptor")?.optJSONObject("identifiers")?.optString("storeAdamID")
                val artist = names(t.optJSONArray("subtitleLinks")).ifEmpty { t.optString("artistName").ifEmpty { headArtist } }
                want("am", id, t.optString("title"), artist, if (isAlbum) head.optString("title") else t.optJSONArray("tertiaryLinks")?.optJSONObject(0)?.optString("title"),
                    t.optLong("duration"), art(t.optJSONObject("artwork") ?: head.optJSONObject("artwork"), 1000))
            }
        val title = head.optString("title").ifEmpty { d.optJSONObject("seoData")?.optString("ogTitle") ?: "" }.ifEmpty { "Apple Music" }
        return LinkList("Apple Music", title, art(head.optJSONObject("artwork"), 1000), items)
    }

    // ---------------------------------------------------------------- covers for Spotify / YouTube songs (Deezer catalog)
    private val FEAT = Regex("""\s*[(\[](feat|ft|with|com)\.?\s[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)

    /** The Deezer match for a song with no catalog cover, or null. */
    fun enrich(http: OkHttpClient, w: Want): Want? {
        if (w.deezerId != null || (w.cover != null && !w.cover.contains("ytimg"))) return null
        val nt = norm(w.title.replace(FEAT, "")); val firstArtist = w.artist.split(',')[0].trim(); val na = norm(firstArtist).split(' ')[0]
        fun pick(r: JSONObject): JSONObject? {
            val a = r.optJSONArray("data") ?: return null
            return (0 until a.length()).map { a.getJSONObject(it) }.filter { t ->
                val tt = norm(t.optString("title"))
                (tt.contains(nt) || nt.contains(tt)) && norm(t.optJSONObject("artist")?.optString("name") ?: "").contains(na) &&
                    (w.durationMs <= 0 || kotlin.math.abs(t.optLong("duration") * 1000 - w.durationMs) < 25_000)
            }.minByOrNull { kotlin.math.abs(it.optLong("duration") * 1000 - w.durationMs) }
        }
        fun q(s: String) = "https://api.deezer.com/search?limit=8&q=" + URLEncoder.encode(s, "UTF-8")
        val hit = runCatching { pick(json(http, q("artist:\"$firstArtist\" track:\"${w.title}\""))) ?: pick(json(http, q("$firstArtist $nt"))) }.getOrNull() ?: return null
        val al = hit.optJSONObject("album")
        return w.copy(cover = al?.optString("cover_xl")?.ifEmpty { null } ?: w.cover, album = w.album ?: al?.optString("title")?.ifEmpty { null },
            deezerId = hit.optLong("id"), durationMs = if (w.durationMs > 0) w.durationMs else hit.optLong("duration") * 1000)
    }
}
