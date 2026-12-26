package com.rizetune.app.data

import com.rizetune.app.tr
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.ExtractionException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.UnknownHostException
import java.security.MessageDigest
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs

/*
 * Pure logic behind "Buscar e ouvir / baixar" (no Android types): matching a song to a YouTube upload, stream URL
 * lifetimes, file naming and user-facing error messages. Kept apart so it runs in plain JVM unit tests.
 */

// ---------------------------------------------------------------- words
private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")
private val BRACKETS = Regex("""\s*[(\[][^)\]]*[)\]]""")

/** Normalised words: no accents, no punctuation, lower case. */
fun words(s: String): List<String> = norm(s).replace(NON_WORD, " ").trim().split(' ').filter { it.isNotEmpty() }

/** "Song (feat. X) - Remastered 2011" → "Song". */
fun coreTitle(t: String): String = t.replace(BRACKETS, "").substringBefore(" - ").trim().ifEmpty { t.trim() }

/** True when [phrase] appears in [ws] as whole words ("live" matches "(Live)" but not "Alive"). */
fun hasPhrase(ws: List<String>, phrase: String): Boolean {
    val p = phrase.split(' ')
    if (p.isEmpty() || p.size > ws.size) return false
    for (i in 0..ws.size - p.size) if (p.indices.all { ws[i + it] == p[it] }) return true
    return false
}

/** Same song for de-duplication (downloads vs the library): artist + title, ignoring case, accents and punctuation. */
fun dedupeKey(artist: String, title: String): String = words(artist).joinToString(" ") + "|" + words(title).joinToString(" ")

// ---------------------------------------------------------------- matching a song to a YouTube upload
/** A YouTube result considered as the audio of a wanted song. */
data class MatchCandidate(val url: String, val title: String, val uploader: String, val durationSec: Long, val fromMusic: Boolean = false)

/** Versions nobody means unless the wanted title says so. */
val UNWANTED_VERSIONS = listOf("live", "ao vivo", "cover", "remix", "karaoke", "instrumental", "sped up", "slowed", "nightcore", "8d", "reaction")
/** A concert goes by any of these names: "(Ao Vivo)" in the catalogue is "Live DVD" in the upload. */
private val LIVE = listOf("live", "ao vivo", "en vivo", "concert", "show", "dvd")
private val ARTIST_GLUE = setOf("feat", "ft", "featuring", "e", "and", "x", "with", "part", "the")

/** Above this the best upload is probably a different song: better to say so than to play it. */
const val MATCH_REJECT_SCORE = 40.0

/** Lower is better: seconds of length difference plus penalties for the wrong version, title or artist. */
fun matchScore(wantTitle: String, wantArtist: String, wantDurationMs: Long, c: MatchCandidate): Double {
    val title = words(c.title)
    val hay = words("${c.uploader} ${c.title}")
    val want = words(wantTitle)
    var s = if (wantDurationMs > 0 && c.durationSec > 0) minOf(abs(c.durationSec * 1000 - wantDurationMs) / 1000.0, 90.0) else 10.0
    // a live / cover / remix … the user didn't ask for
    val live = LIVE.any { it != "dvd" && hasPhrase(want, it) }
    if (UNWANTED_VERSIONS.any { hasPhrase(title, it) && !hasPhrase(want, it) && !(live && it in LIVE) }) s += 60
    if (live && LIVE.none { hasPhrase(title, it) }) s += 6 // may be the studio one
    // most of the title's own words must be there
    val core = words(coreTitle(wantTitle)).ifEmpty { want }
    if (core.isNotEmpty()) {
        val f = core.count { it in title }.toDouble() / core.size
        s += if (f < 0.5) 50.0 else (1 - f) * 15
    }
    // every artist word counts, not only the first one
    val artist = words(wantArtist).filter { it !in ARTIST_GLUE }
    if (artist.isNotEmpty()) {
        val f = artist.count { it in hay }.toDouble() / artist.size
        s += if (f == 0.0) 25.0 else (1 - f) * 12
    }
    // the label's audio upload beats a music video (no intro, no skit, no sound effects)
    when {
        c.uploader.endsWith(" - Topic") -> s -= 4
        hasPhrase(title, "official audio") || hasPhrase(title, "audio oficial") || hasPhrase(title, "audio") -> s -= 2
    }
    if (c.fromMusic) s -= 3
    return s
}

/** Plausible uploads, best first; empty when none is trustworthy. Live streams (no length) are never a match. */
fun rankMatches(wantTitle: String, wantArtist: String, wantDurationMs: Long, cands: List<MatchCandidate>): List<MatchCandidate> =
    cands.filter { it.durationSec > 0 }.distinctBy { it.url }
        .map { it to matchScore(wantTitle, wantArtist, wantDurationMs, it) }
        .filter { it.second <= MATCH_REJECT_SCORE }
        .sortedBy { it.second }.map { it.first }

// ---------------------------------------------------------------- stream URLs
private val EXPIRE = Regex("""[?&]expire=(\d+)""")
private val CLEN = Regex("""[?&]clen=(\d+)""")

/** googlevideo URLs carry their own deadline (`expire=` in Unix seconds, ~6 h ahead). */
fun urlExpiryMs(url: String): Long? = EXPIRE.find(url)?.groupValues?.get(1)?.toLongOrNull()?.times(1000)

/** File size announced in the URL (`clen=`), so progress works without a HEAD request. */
fun urlContentLength(url: String): Long? = CLEN.find(url)?.groupValues?.get(1)?.toLongOrNull()?.takeIf { it > 0 }

/** Reusable until 10 minutes before it expires; URLs without a deadline are trusted for 3 hours from [resolvedAt]. */
fun urlStillValid(url: String, resolvedAt: Long, now: Long): Boolean {
    val deadline = urlExpiryMs(url) ?: (resolvedAt + 3 * 3_600_000L)
    return now < deadline - 10 * 60_000L
}

// ---------------------------------------------------------------- files
/** Extension + MIME type that match the real container (YouTube's Opus comes in WebM, not Ogg). */
fun audioFileType(f: MediaFormat?): Pair<String, String> = when (f) {
    MediaFormat.M4A -> "m4a" to "audio/mp4"
    MediaFormat.WEBMA, MediaFormat.WEBMA_OPUS, MediaFormat.WEBM, null -> "webm" to "audio/webm"
    MediaFormat.OPUS -> "opus" to "audio/ogg"
    MediaFormat.OGG -> "ogg" to "audio/ogg"
    MediaFormat.MP3 -> "mp3" to "audio/mpeg"
    MediaFormat.FLAC -> "flac" to "audio/flac"
    else -> "webm" to "audio/webm"
}

private val ILLEGAL = Regex("""[\\/:*?"<>|\u0000-\u001f]""")
/** "Artist - Title.ext", safe on every file system, at most ~120 characters before the extension. */
fun safeFileName(artist: String, title: String, ext: String): String {
    val base = listOf(artist, title).filter { it.isNotBlank() }.joinToString(" - ").replace(ILLEGAL, "_").replace(Regex("\\s+"), " ").trim().trimStart('.').take(120).trim()
    return base.ifEmpty { "musica" } + "." + ext
}

// ---------------------------------------------------------------- lyrics cache key
/** Stable across rescans (MediaStore ids change): artist + title + length in seconds. */
fun lyricsKey(artist: String, title: String, durationMs: Long): String = norm("$artist|$title|${durationMs / 1000}")
fun md5(s: String): String = MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

// ---------------------------------------------------------------- small LRU
class Lru<K, V>(private val max: Int) {
    private val m = object : LinkedHashMap<K, V>(16, 0.75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<K, V>?) = size > max }
    @Synchronized fun get(k: K): V? = m[k]
    @Synchronized fun put(k: K, v: V) { m[k] = v }
    @Synchronized fun remove(k: K): V? = m.remove(k)
    @Synchronized fun size() = m.size
}

// ---------------------------------------------------------------- which picture of a video to show
/** One size of a video's picture. [lines]: the shorter side. */
class Shot(val lines: Int, val mp4: Boolean, val avc: Boolean, val only: Boolean)
/** The sharpest one up to [max] lines (else the smallest there is); H.264 first, which every phone decodes in hardware, and without sound, which comes apart. */
fun pickPicture(l: List<Shot>, max: Int): Int? {
    val fit = l.indices.filter { l[it].lines in 1..max }.ifEmpty { l.indices.filter { l[it].lines > 0 }.sortedBy { l[it].lines }.take(1) }
    return fit.maxWithOrNull(compareBy<Int> { l[it].lines }.thenBy { l[it].avc }.thenBy { l[it].mp4 }.thenBy { l[it].only })
}

// ---------------------------------------------------------------- errors
class NoMatchException : Exception(tr("não achei uma versão confiável dessa música", "couldn't find a reliable version of this song"))
class NoPictureException : Exception(tr("sem imagem disponível nesse vídeo", "no picture available in this video"))
class NoAudioException : Exception(tr("sem áudio disponível nesse vídeo", "no audio available in this video"))
/** A song that could not be turned into a playable URL (thrown inside the player's data source). */
class StreamResolveException(message: String, cause: Throwable?) : IOException(message, cause)

/** runCatching that lets cancellation through: a cancelled search or a screen leaving is not an error. */
inline fun <T> catching(block: () -> T): Result<T> = try { Result.success(block()) } catch (e: CancellationException) { throw e } catch (e: Throwable) { Result.failure(e) }

private fun Throwable.chain(): Sequence<Throwable> = generateSequence(this) { it.cause?.takeIf { c -> c !== it } }.take(12)

fun noInternet() = tr("Sem internet", "No internet")

/** What to tell the user for anything thrown while searching, streaming or downloading. */
fun friendlyError(e: Throwable?): String {
    if (e == null) return tr("Algo deu errado, tente de novo", "Something went wrong, try again")
    val all = e.chain().toList()
    all.firstOrNull { it is StreamResolveException }?.message?.let { return it }
    return when {
        all.any { it is NoMatchException } -> tr("Não achei uma versão confiável dessa música", "No reliable version of this song found")
        all.any { it is ReCaptchaException || it is SignInConfirmNotBotException } -> tr("O servidor de áudio pediu verificação, tente mais tarde", "The audio server asked for a check, try again later")
        all.any { it is NoAudioException || it is ContentNotAvailableException } -> tr("Vídeo indisponível", "Video unavailable")
        all.any { it is UnknownHostException || it is ConnectException || it is NoRouteToHostException } -> noInternet()
        all.any { it is InterruptedIOException || it is SocketException } -> tr("A conexão caiu, tente de novo", "The connection dropped, try again")
        all.any { it is ExtractionException } -> tr("O servidor de áudio mudou algo, atualize o app", "Something changed on the audio server, update the app")
        all.any { it is IOException } -> tr("Falha de conexão, tente de novo", "Connection failed, try again")
        else -> tr("Algo deu errado, tente de novo", "Something went wrong, try again")
    }
}
