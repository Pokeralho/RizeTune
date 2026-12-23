package com.rizetune.app.playback

import com.rizetune.app.Phrase
import com.rizetune.app.data.Online
import com.rizetune.app.data.Track
import org.json.JSONArray
import org.json.JSONObject

/** The queue as it is kept between starts, so ▶ (or a headphone) goes on where the music stopped. */
class SavedQueue(val from: Int, val source: Phrase, val entries: List<Entry>) {
    /** A file by its id, or a song from the internet with everything needed to play it. */
    class Entry(val id: Int, val online: JSONObject?, val podcast: Boolean)

    /** Does this still cover position [index] of the whole queue? */
    fun covers(index: Int) = index in from until from + entries.size

    fun toJson(): String = JSONObject().put("from", from).put("pt", source.pt).put("en", source.en).put("q", JSONArray().apply {
        entries.forEach { e -> put(JSONObject().put("id", e.id).apply { e.online?.let { put("o", it) }; if (e.podcast) put("p", true) }) }
    }).toString()

    companion object {
        const val MAX = 400
        /** The stretch of a queue of [size] that is kept: a few songs back, the rest ahead. */
        fun window(size: Int, index: Int, max: Int = MAX): IntRange {
            if (size <= max) return 0 until size
            val start = (index - max / 5).coerceIn(0, size - max)
            return start until start + max
        }

        fun of(tracks: List<Track>, index: Int, source: Phrase, wantOf: (Track) -> JSONObject?): SavedQueue {
            val w = window(tracks.size, index)
            return SavedQueue(w.first, source, tracks.slice(w).map { Entry(it.id, if (it.id < 0) wantOf(it) else null, it.podcast) })
        }

        fun parse(s: String): SavedQueue? = runCatching {
            val j = JSONObject(s); val q = j.getJSONArray("q")
            SavedQueue(j.getInt("from"), Phrase(j.getString("pt"), j.getString("en")), (0 until q.length()).map { q.getJSONObject(it) }.map { Entry(it.getInt("id"), it.optJSONObject("o"), it.optBoolean("p")) })
        }.getOrNull()?.takeIf { it.entries.isNotEmpty() }
    }
}
