package com.rizetune.app.data

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.pow

/*
 * Pure logic behind "Entrar com o Google" (no Android types): reading songs and playlists out of YouTube's own pages and
 * telling the songs in a history from everything else. Plain JVM unit tests cover it.
 */

private fun cookieNames(cookies: String?) = cookies.orEmpty().split(';').map { it.substringBefore('=').trim() }.toSet()
/** Is there a Google account in YouTube's cookies? */
fun signedIn(cookies: String?) = cookieNames(cookies).any { it == "SAPISID" || it == "__Secure-3PAPISID" || it == "__Secure-1PAPISID" }
/** YouTube's own half of the session, which it only gives at /signin. Without it, YouTube may answer as if nobody were there. */
fun sessionComplete(cookies: String?) = signedIn(cookies) && "LOGIN_INFO" in cookieNames(cookies)
/** What we have of the session, for an error message: names only, never values. */
fun sessionCode(cookies: String?) = "G${if (signedIn(cookies)) 1 else 0} Y${if ("LOGIN_INFO" in cookieNames(cookies)) 1 else 0}"

/** What the login window does next. */
enum class LoginStep { WAIT, SIGN_IN_AGAIN, READ, NO_ACCOUNT }
/** [onYouTube]: ms since the window reached YouTube (null: still at Google). [again]: YouTube's /signin was already repeated. */
fun loginStep(cookies: String?, onYouTube: Long?, again: Boolean): LoginStep = when {
    onYouTube == null -> LoginStep.WAIT
    sessionComplete(cookies) -> LoginStep.READ
    onYouTube < 3_000 -> LoginStep.WAIT
    signedIn(cookies) -> if (again) LoginStep.READ else LoginStep.SIGN_IN_AGAIN
    onYouTube < 6_000 -> LoginStep.WAIT
    else -> LoginStep.NO_ACCOUNT
}

/** The page data YouTube writes into its HTML ("var ytInitialData = {…};"), or null. */
fun pageData(html: String): JSONObject? {
    val at = Regex("""ytInitialData["']?]?\s*=\s*\{""").find(html) ?: return null
    val end = html.indexOf("</script>", at.range.last).takeIf { it > 0 } ?: return null
    return runCatching { JSONObject(html.substring(at.range.last, end).trimEnd().trimEnd(';')) }.getOrNull()
}
/** Does YouTube say this page was made for a signed-in account? */
fun pageSignedIn(html: String) = Regex(""""LOGGED_IN"\s*:\s*true""").containsMatchIn(html)

private val CLOCK = Regex("""^\d{1,2}(:\d{2}){1,2}$""")
private fun clockMs(s: String) = s.split(':').fold(0L) { a, p -> a * 60 + p.toLong() } * 1000
private fun JSONArray.objects() = (0 until length()).asSequence().mapNotNull { optJSONObject(it) }

/** Every object and text below [v], in page order. */
private fun walk(v: Any?, see: (String, Any) -> Boolean) {
    when (v) {
        is JSONObject -> for (k in v.keys()) { val x = v.opt(k) ?: continue; if (see(k, x)) walk(x, see) }
        is JSONArray -> for (i in 0 until v.length()) walk(v.opt(i), see)
    }
}
private fun text(o: JSONObject?): String = o?.optString("simpleText")?.ifEmpty { null } ?: o?.optString("content")?.ifEmpty { null }
    ?: o?.optJSONArray("runs")?.objects()?.joinToString("") { it.optString("text") }.orEmpty()
private fun biggest(a: JSONArray?): String? = a?.objects()?.maxByOrNull { it.optInt("width") }?.optString("url")?.ifEmpty { null }?.let { if (it.startsWith("//")) "https:$it" else it }

private val VIDEO_BOXES = setOf("videoRenderer", "playlistVideoRenderer", "compactVideoRenderer", "gridVideoRenderer")
private val ID = Regex("^[A-Za-z0-9_-]{11}$")

/** The videos on a YouTube page (history, liked, one playlist), each once, in page order. Live ones have no length and are left out. */
fun pageVideos(data: JSONObject): List<YtItem> {
    val out = LinkedHashMap<String, YtItem>()
    fun add(id: String, title: String, channel: String, ms: Long, thumb: String?) {
        if (ID.matches(id) && title.isNotBlank() && ms > 0) out.putIfAbsent(id, YtItem("https://www.youtube.com/watch?v=$id", title.trim(), channel.trim(), ms, thumb))
    }
    walk(data) { k, v ->
        if (v is JSONObject && k in VIDEO_BOXES) {
            val by = listOf("ownerText", "shortBylineText", "longBylineText").firstNotNullOfOrNull { text(v.optJSONObject(it)).ifEmpty { null } }.orEmpty()
            val len = text(v.optJSONObject("lengthText"))
            add(v.optString("videoId"), text(v.optJSONObject("title")), by, if (CLOCK.matches(len)) clockMs(len) else 0, biggest(v.optJSONObject("thumbnail")?.optJSONArray("thumbnails")))
            false
        } else if (v is JSONObject && k == "lockupViewModel") {
            if (v.optString("contentType").endsWith("_VIDEO")) {
                val meta = v.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel")
                add(v.optString("contentId"), text(meta?.optJSONObject("title")), rows(meta).firstOrNull().orEmpty(), clockIn(v.optJSONObject("contentImage")), picture(v))
            }
            false
        } else true
    }
    return out.values.toList()
}

private fun rows(meta: JSONObject?): List<String> = meta?.optJSONObject("metadata")?.optJSONObject("contentMetadataViewModel")?.optJSONArray("metadataRows")?.objects()
    ?.flatMap { it.optJSONArray("metadataParts")?.objects() ?: emptySequence() }?.map { text(it.optJSONObject("text")) }?.filter { it.isNotEmpty() }?.toList().orEmpty()
private fun clockIn(o: JSONObject?): Long { var ms = 0L; walk(o) { k, v -> if (k == "text" && ms == 0L && v is String && CLOCK.matches(v)) ms = clockMs(v); true }; return ms }
private fun picture(o: JSONObject): String? { var u: String? = null; walk(o.optJSONObject("contentImage")) { k, v -> if (k == "sources" && v is JSONArray && u == null) u = biggest(v); u == null }; return u }
private val COUNT = Regex("""(\d[\d.,]*)""")
private fun countIn(o: JSONObject?): Long { var n = -1L
    walk(o) { k, v -> if (k == "text" && n < 0 && v is String && !CLOCK.matches(v)) COUNT.find(v)?.let { n = it.value.filter(Char::isDigit).toLongOrNull() ?: -1 }; true }; return n }

/** The playlists on the account's page, without the ones YouTube makes by itself (Watch later, Liked videos, mixes). */
fun pagePlaylists(data: JSONObject): List<YtList> {
    val out = LinkedHashMap<String, YtList>()
    fun add(id: String, title: String, by: String, count: Long, thumb: String?) {
        if (id.isBlank() || title.isBlank() || id in setOf("WL", "LL", "LM") || (id.startsWith("RD") && !id.startsWith("RDCLAK"))) return
        out.putIfAbsent(id, YtList("https://www.youtube.com/playlist?list=$id", title.trim(), by.trim(), count, thumb))
    }
    walk(data) { k, v ->
        if (v is JSONObject && (k == "gridPlaylistRenderer" || k == "playlistRenderer")) {
            add(v.optString("playlistId"), text(v.optJSONObject("title")), text(v.optJSONObject("shortBylineText")), COUNT.find(text(v.optJSONObject("videoCountShortText")).ifEmpty { v.optString("videoCount") })
                ?.value?.filter(Char::isDigit)?.toLongOrNull() ?: -1, biggest(v.optJSONObject("thumbnail")?.optJSONArray("thumbnails") ?: v.optJSONArray("thumbnails")?.optJSONObject(0)?.optJSONArray("thumbnails")))
            false
        } else if (v is JSONObject && k == "lockupViewModel") {
            val type = v.optString("contentType")
            if (type.endsWith("_PLAYLIST") || type.endsWith("_ALBUM")) {
                val meta = v.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel")
                add(v.optString("contentId"), text(meta?.optJSONObject("title")), "", countIn(v.optJSONObject("contentImage")), picture(v))
            }
            false
        } else true
    }
    return out.values.toList()
}

// ---------------------------------------------------------------- which videos are songs (the same rules as the PC app, apps/web/local/taste.js)
private val TAG = Regex("""[(\[][^)\]]*\b(official|oficial|clipe|music video|lyrics?|letra|legendado|audio|áudio|visuali[sz]er|mv|m/v)\b[^)\]]*[)\]]|\b(official (music )?video|clipe oficial|official audio|lyric video)\b""", RegexOption.IGNORE_CASE)
private val NOT_MUSIC = Regex("""\b(podcast|gameplay|trailer|teaser|review|react(ion)?|reagindo|tutorial|episod(e|io)|ep\.?\s?\d+|highlights|melhores momentos|ao vivo agora|notícias|news|vlog|como fazer|how to|unboxing|parte? \d+)\b""", RegexOption.IGNORE_CASE)
private val CHANNEL_NOISE = Regex("""\b(official|oficial|music|records|tv|channel|canal)\b""", RegexOption.IGNORE_CASE)
private val GUESTS = Regex("""\s*,\s*|\s+(?:feat\.?|ft\.?|featuring|part\.?|x)\s+""", RegexOption.IGNORE_CASE)
private val SEP = Regex("""\s[-–—]\s""")
private val KIND = Regex("""^(ac[uú]stico|acoustic|ao vivo|live)\s+|\s+(ac[uú]stico|acoustic|ao vivo|live)$""", RegexOption.IGNORE_CASE)
private fun glued(s: String) = words(s).joinToString("")

/** Artist and title of a video: "Artist - Title (Official Video)", or the other way round when the channel says so. */
fun artistAndTitle(y: YtItem): Pair<String, String> {
    val parts = y.title.split(SEP, limit = 2).map { p -> p.replace(CLIP_TAG, "").trim().ifEmpty { p.trim() } }
    if (parts.size < 2) return y.channel.removeSuffix(" - Topic") to y.title.replace(CLIP_TAG, "").trim().ifEmpty { y.title }
    val ch = glued(y.channel.removeSuffix(" - Topic").replace(CHANNEL_NOISE, " "))
    // "Acústico Fulano - Song" on Fulano's channel: the artist is Fulano
    val name = parts[0].replace(KIND, "").trim()
    if (name != parts[0] && glued(name).isNotEmpty() && glued(name) == ch) return name to "${parts[1]} (${KIND.find(parts[0])!!.value.trim()})"
    return if (ch.isNotEmpty() && ch in glued(parts[1]) && ch !in glued(parts[0])) parts[1] to parts[0] else parts[0] to parts[1]
}

/** How sure we are that a video is a song (0 = it isn't one). */
fun songness(y: YtItem): Double {
    if (y.title.isBlank() || y.durationMs !in 60_000..660_000) return 0.0
    if (y.channel.endsWith(" - Topic")) return 1.0
    if (NOT_MUSIC.containsMatchIn(y.title)) return 0.0
    if (y.channel.endsWith("VEVO")) return 1.0
    val left = if (SEP.containsMatchIn(y.title)) y.title.split(SEP, limit = 2)[0].split(GUESTS)[0].trim() else ""
    val l = glued(left); val ch = glued(y.channel.replace(CHANNEL_NOISE, " "))
    if (l.isNotEmpty() && ch.isNotEmpty() && (l in ch || ch in l)) return 0.9
    return if (left.isNotEmpty() && TAG.containsMatchIn(y.title)) 0.8 else 0.0
}

/** What a playlist holds. */
enum class ListKind { MUSIC, PODCAST, OTHER }

private val PODCAST = Regex("""podcast|videocast|mesacast|audiodrama|\bpodpah\b|\bpod\b""", RegexOption.IGNORE_CASE)
private val EPISODE = Regex("""(^|\s)#\s?\d+\b|\b(epis[oó]dio|episode|ep\.?)\s?\d+""", RegexOption.IGNORE_CASE)
private val LONG_MUSIC = Regex("""\b(mix|set|dj|live|ao vivo|show|session|sessions|sessão|concert|festival|playlist|full album|álbum completo|soundtrack|lofi|lo-fi)\b""", RegexOption.IGNORE_CASE)
/** Does this name say "podcast"? */
fun podcastName(s: String) = PODCAST.containsMatchIn(s)
/** An episode of a podcast: long, and either named as one or numbered like one. Short cuts of an episode are not episodes. */
fun isEpisode(y: YtItem): Boolean = when {
    y.durationMs < 10 * 60_000 -> false
    podcastName(y.title) || podcastName(y.channel) -> true
    else -> y.durationMs >= 25 * 60_000 && EPISODE.containsMatchIn(y.title) && !LONG_MUSIC.containsMatchIn(y.title)
}
/** Longer than any single song: shows, full albums, interviews. They go to a place of their own, never in between songs. */
fun longVideo(y: YtItem) = y.durationMs > 660_000
private val CLEARLY_OTHER = Regex("""\b(gameplay|trailer|unboxing|tutorial|reagindo|vlog|como fazer)\b""", RegexOption.IGNORE_CASE)
/** Certainly not a song: named as something else, or about podcasts. Doubtful ones stay: a song must never be lost from a playlist. */
fun notSong(y: YtItem) = songness(y) == 0.0 && (CLEARLY_OTHER.containsMatchIn(y.title) || podcastName(y.title) || podcastName(y.channel) || isEpisode(y))
private fun soundsLikeSong(y: YtItem) = songness(y) > 0 || y.durationMs in 60_000..660_000 && !NOT_MUSIC.containsMatchIn(y.title) && TAG.containsMatchIn(y.title)

/**
 * What a playlist is, by its name and its videos. Music needs proof (at least a third of the videos are clearly songs, or
 * nearly all have a song's length and a few are clearly songs); a playlist we could not read ([items] empty) goes by its name.
 */
fun listKind(title: String, items: List<YtItem>): ListKind {
    if (items.isEmpty()) return if (podcastName(title)) ListKind.PODCAST else if (NOT_MUSIC.containsMatchIn(title)) ListKind.OTHER else ListKind.MUSIC
    val n = items.size.toDouble()
    val songs = items.count(::soundsLikeSong) / n
    if (items.count(::isEpisode) / n >= 0.5 || podcastName(title) && songs < 0.34) return ListKind.PODCAST
    val songLength = items.count { it.durationMs in 60_000..660_000 && !notSong(it) && !NOT_MUSIC.containsMatchIn(it.title) } / n
    return if (songs >= 0.34 || songLength >= 0.9 && songs >= 0.1) ListKind.MUSIC else ListKind.OTHER
}

/** A file on the phone that is a podcast: Android says so, or its folder, genre or album does. */
fun podcastFile(flagged: Boolean, path: String, genre: String?, album: String?, title: String, durationMs: Long): Boolean =
    flagged || path.split('/').dropLast(1).any { it.equals("podcasts", true) || it.equals("podcast", true) } || genre?.let(::podcastName) == true ||
        durationMs >= 10 * 60_000 && (album?.let(::podcastName) == true || podcastName(title))

/** The songs of the history and the likes, the most listened to and most recent first (both lists come newest first). */
fun favouriteSongs(history: List<YtItem>, liked: List<YtItem>): List<YtItem> {
    val w = LinkedHashMap<String, Pair<YtItem, Double>>()
    fun add(list: List<YtItem>, base: Double) = list.forEachIndexed { i, y ->
        val s = songness(y); if (s > 0) w[y.url] = y to ((w[y.url]?.second ?: 0.0) + base * s * (0.35 + 0.65 * 0.5.pow(i / 60.0)))
    }
    add(history, 1.0); add(liked, 1.3)
    return w.values.sortedByDescending { it.second }.map { it.first }
}
