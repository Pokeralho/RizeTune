package com.rizetune.app.data

import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Minimal iTunes-style tags (title / artist / album / cover) for downloaded M4A files, so other players and a
 * copied file keep the clean metadata. Rewrites `moov` with a fresh `udta/meta/ilst` and moves every absolute file
 * offset that points past it (stco/co64 chunk tables, tfhd base offsets of fragmented files). Anything unusual
 * (mfra index, broken box sizes, huge files) is left untouched: tagging is optional, a playable file is not.
 */
object Mp4Tags {
    private const val MAX_FILE = 150 * 1024 * 1024

    fun write(f: File, title: String, artist: String, album: String?, cover: ByteArray?) {
        if (f.length() !in 16..MAX_FILE.toLong()) return
        val out = inject(f.readBytes(), title, artist, album, cover) ?: return
        val tmp = File(f.path + ".tag")
        tmp.writeBytes(out)
        if (!tmp.renameTo(f)) tmp.delete()
    }

    private class Box(val type: String, val start: Int, val header: Int, val size: Int) {
        val body get() = start + header
        val end get() = start + size
    }

    private fun u32(b: ByteArray, p: Int): Long = ((b[p].toLong() and 0xff) shl 24) or ((b[p + 1].toLong() and 0xff) shl 16) or ((b[p + 2].toLong() and 0xff) shl 8) or (b[p + 3].toLong() and 0xff)
    private fun u64(b: ByteArray, p: Int): Long = (u32(b, p) shl 32) or u32(b, p + 4)
    private fun put32(b: ByteArray, p: Int, v: Long) { for (i in 0..3) b[p + i] = (v ushr (24 - 8 * i)).toByte() }
    private fun put64(b: ByteArray, p: Int, v: Long) { put32(b, p, v ushr 32); put32(b, p + 4, v and 0xffffffffL) }

    private fun boxes(b: ByteArray, from: Int, to: Int): List<Box>? {
        val out = mutableListOf<Box>()
        var p = from
        while (p + 8 <= to) {
            var size = u32(b, p); var header = 8
            val type = String(b, p + 4, 4, Charsets.ISO_8859_1)
            if (size == 1L) { if (p + 16 > to) return null; size = u64(b, p + 8); header = 16 }
            else if (size == 0L) size = (to - p).toLong()
            if (size < header || p + size > to) return null
            out += Box(type, p, header, size.toInt())
            p += size.toInt()
        }
        return if (p == to) out else null
    }

    private fun box(type: ByteArray, vararg parts: ByteArray): ByteArray {
        val len = 8 + parts.sumOf { it.size }
        val o = ByteArrayOutputStream(len)
        val h = ByteArray(4); put32(h, 0, len.toLong()); o.write(h); o.write(type)
        parts.forEach { o.write(it) }
        return o.toByteArray()
    }
    private fun box(type: String, vararg parts: ByteArray) = box(type.toByteArray(Charsets.ISO_8859_1), *parts)
    private fun int32(v: Int) = ByteArray(4).also { put32(it, 0, v.toLong()) }

    private fun item(name: String, kind: Int, payload: ByteArray): ByteArray {
        val type = if (name.length == 3) byteArrayOf(0xA9.toByte()) + name.toByteArray(Charsets.ISO_8859_1) else name.toByteArray(Charsets.ISO_8859_1)
        return box(type, box("data", int32(kind), int32(0), payload))
    }

    /** udta → meta (hdlr "mdir") → ilst. */
    private fun udta(title: String, artist: String, album: String?, cover: ByteArray?): ByteArray {
        val items = mutableListOf(item("nam", 1, title.toByteArray()), item("ART", 1, artist.toByteArray()))
        album?.takeIf { it.isNotBlank() }?.let { items += item("alb", 1, it.toByteArray()) }
        cover?.let { c ->
            val kind = when {
                c.size > 3 && c[0] == 0xFF.toByte() && c[1] == 0xD8.toByte() -> 13   // JPEG
                c.size > 3 && c[0] == 0x89.toByte() && c[1] == 'P'.code.toByte() -> 14 // PNG
                else -> 0
            }
            if (kind != 0) items += item("covr", kind, c)
        }
        val hdlr = box("hdlr", ByteArray(4), ByteArray(4), "mdir".toByteArray(Charsets.ISO_8859_1), "appl".toByteArray(Charsets.ISO_8859_1), ByteArray(8), ByteArray(1))
        return box("udta", box("meta", ByteArray(4), hdlr, box("ilst", *items.toTypedArray())))
    }

    private val CONTAINERS = setOf("moov", "trak", "mdia", "minf", "stbl")

    /** Move chunk offsets (stco/co64) that point at or past [after] by [delta]. */
    private fun shiftChunkOffsets(b: ByteArray, from: Int, to: Int, after: Long, delta: Long): Boolean {
        for (x in boxes(b, from, to) ?: return false) when (x.type) {
            in CONTAINERS -> if (!shiftChunkOffsets(b, x.body, x.end, after, delta)) return false
            "stco", "co64" -> {
                val n = u32(b, x.body + 4)
                val w = if (x.type == "stco") 4 else 8
                if (x.body + 8 + n * w > x.end) return false
                for (i in 0 until n.toInt()) {
                    val p = x.body + 8 + i * w
                    val v = if (w == 4) u32(b, p) else u64(b, p)
                    if (v >= after) { val nv = v + delta; if (w == 4) { if (nv > 0xffffffffL) return false; put32(b, p, nv) } else put64(b, p, nv) }
                }
            }
        }
        return true
    }

    /** Fragmented files: a tfhd with an explicit base-data-offset holds an absolute position. */
    private fun shiftFragments(b: ByteArray, moof: Box, after: Long, delta: Long): Boolean {
        for (traf in boxes(b, moof.body, moof.end) ?: return false) {
            if (traf.type != "traf") continue
            for (x in boxes(b, traf.body, traf.end) ?: return false) {
                if (x.type != "tfhd") continue
                val flags = (u32(b, x.body) and 0xffffff).toInt()
                if (flags and 0x1 != 0) { val p = x.body + 8; val v = u64(b, p); if (v >= after) put64(b, p, v + delta) }
            }
        }
        return true
    }

    // ---------------------------------------------------------------- reading: lyrics and ReplayGain from moov/udta/meta/ilst
    private const val MAX_MOOV = 16 * 1024 * 1024

    /**
     * Tags of an MP4 stream positioned just after the first box's header ([firstSize]: that box's size; it is "ftyp").
     * Walks the top-level boxes, skipping media data, until `moov`; null when there is none or it is not readable.
     */
    fun read(inp: java.io.DataInputStream, firstSize: Long): FileTags? {
        fun skip(n: Long): Boolean { var left = n; while (left > 0) { val k = inp.skip(left); if (k <= 0) return false; left -= k }; return true }
        if (firstSize < 8 || !skip(firstSize - 8)) return null
        val h = ByteArray(8)
        while (true) {
            if (runCatching { inp.readFully(h) }.isFailure) return null
            var size = u32(h, 0); var header = 8L
            val type = String(h, 4, 4, Charsets.ISO_8859_1)
            if (size == 1L) { val x = ByteArray(8); if (runCatching { inp.readFully(x) }.isFailure) return null; size = u64(x, 0); header = 16 }
            if (type == "moov") {
                if (size == 0L || size - header > MAX_MOOV) return null
                val b = ByteArray((size - header).toInt())
                if (runCatching { inp.readFully(b) }.isFailure) return null
                return moovTags(b)
            }
            if (size == 0L || size < header || !skip(size - header)) return null
        }
    }

    /** moov's body → udta → meta → ilst: `©lyr` and the iTunes freeform `replaygain_track_gain`. */
    fun moovTags(moov: ByteArray): FileTags? {
        fun kids(b: ByteArray, from: Int, to: Int) = boxes(b, from, to) ?: emptyList()
        val udta = kids(moov, 0, moov.size).firstOrNull { it.type == "udta" } ?: return null
        val meta = kids(moov, udta.body, udta.end).firstOrNull { it.type == "meta" } ?: return null
        // meta is a full box (version + flags) in iTunes files, a plain container in some QuickTime ones
        val metaBody = if (meta.body + 4 <= meta.end && u32(moov, meta.body) == 0L) meta.body + 4 else meta.body
        val ilst = kids(moov, metaBody, meta.end).firstOrNull { it.type == "ilst" } ?: return null
        var lyrics: String? = null; var gain: Double? = null
        for (item in kids(moov, ilst.body, ilst.end)) {
            val parts = kids(moov, item.body, item.end)
            fun text(t: String) = parts.firstOrNull { it.type == t }?.let { x ->
                val skipHead = if (t == "data") 8 else 4   // data: type + locale; mean / name: version + flags
                if (x.body + skipHead > x.end) null else String(moov, x.body + skipHead, x.end - x.body - skipHead, Charsets.UTF_8)
            }
            when (item.type) {
                "\u00A9lyr" -> lyrics = text("data")?.replace("\r\n", "\n")?.replace('\r', '\n')?.trim()?.takeIf { it.isNotEmpty() }
                "----" -> if (text("name")?.equals("replaygain_track_gain", ignoreCase = true) == true) gain = EmbeddedLyrics.parseGain(text("data"))
            }
        }
        return FileTags(lyrics, gain)
    }

    /** The tagged file, or null when the layout is not one we can safely rewrite. */
    fun inject(b: ByteArray, title: String, artist: String, album: String?, cover: ByteArray?): ByteArray? {
        val top = boxes(b, 0, b.size) ?: return null
        val moov = top.firstOrNull { it.type == "moov" } ?: return null
        if (top.any { it.type == "mfra" }) return null
        val kids = boxes(b, moov.body, moov.end) ?: return null
        val body = ByteArrayOutputStream(moov.size + 1024)
        kids.filter { it.type != "udta" }.forEach { body.write(b, it.start, it.size) }
        body.write(udta(title, artist, album, cover))
        val newMoov = box("moov", body.toByteArray())
        val delta = (newMoov.size - moov.size).toLong()
        val after = moov.end.toLong()
        if (delta != 0L && !shiftChunkOffsets(newMoov, 0, newMoov.size, after, delta)) return null
        val out = ByteArray(b.size + delta.toInt())
        System.arraycopy(b, 0, out, 0, moov.start)
        System.arraycopy(newMoov, 0, out, moov.start, newMoov.size)
        System.arraycopy(b, moov.end, out, moov.start + newMoov.size, b.size - moov.end)
        if (delta != 0L) for (x in top) if (x.type == "moof" && x.start > moov.start) {
            val moved = Box(x.type, x.start + delta.toInt(), x.header, x.size)
            if (!shiftFragments(out, moved, after, delta)) return null
        }
        return out
    }
}
