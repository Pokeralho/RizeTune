package com.rizetune.app.data

import java.io.DataInputStream
import java.io.InputStream
import java.nio.charset.Charset

/** Reads lyrics stored inside the audio file: ID3v2 USLT/ULT (MP3, and ID3 in front of FLAC) and FLAC Vorbis comments. */
object EmbeddedLyrics {
    private const val MAX_TAG = 16 * 1024 * 1024

    fun read(input: InputStream): String? {
        val inp = DataInputStream(input.buffered(64 * 1024))
        val head = ByteArray(4)
        inp.readFully(head)
        var magic = String(head, Charsets.ISO_8859_1)
        if (magic.startsWith("ID3")) {
            val rest = ByteArray(6); inp.readFully(rest)
            val ver = head[3].toInt()
            val size = synchsafe(rest, 2)
            if (size <= 0 || size > MAX_TAG) return null
            val tag = ByteArray(size); inp.readFully(tag)
            id3(tag, ver, rest[1].toInt())?.let { return it }
            // FLAC files sometimes carry an ID3 header before "fLaC"
            if (runCatching { inp.readFully(head) }.isFailure) return null
            magic = String(head, Charsets.ISO_8859_1)
        }
        return if (magic == "fLaC") flac(inp) else null
    }

    private fun synchsafe(b: ByteArray, o: Int) =
        ((b[o].toInt() and 0x7f) shl 21) or ((b[o + 1].toInt() and 0x7f) shl 14) or ((b[o + 2].toInt() and 0x7f) shl 7) or (b[o + 3].toInt() and 0x7f)
    private fun be(b: ByteArray, o: Int, n: Int): Int { var v = 0; for (i in 0 until n) v = (v shl 8) or (b[o + i].toInt() and 0xff); return v }

    private fun id3(raw: ByteArray, ver: Int, flags: Int): String? {
        // whole-tag unsynchronisation (v2.2/2.3): drop the 0x00 that follows every 0xFF
        val tag = if (flags and 0x80 != 0 && ver < 4) unsync(raw) else raw
        var p = 0
        if (ver >= 3 && flags and 0x40 != 0) p += if (ver == 4) synchsafe(tag, 0) else be(tag, 0, 4) + 4 // extended header
        val idLen = if (ver == 2) 3 else 4
        val hdr = if (ver == 2) 6 else 10
        var best: String? = null
        while (p + hdr <= tag.size) {
            val id = String(tag, p, idLen, Charsets.ISO_8859_1)
            if (id[0] == '\u0000') break
            val size = when (ver) { 2 -> be(tag, p + 3, 3); 4 -> synchsafe(tag, p + 4); else -> be(tag, p + 4, 4) }
            val start = p + hdr
            if (size <= 0 || start + size > tag.size) break
            if (id == "USLT" || id == "ULT") {
                val text = uslt(tag.copyOfRange(start, start + size))
                // prefer an LRC-formatted copy if the file has several
                if (!text.isNullOrBlank() && (best == null || text.contains(Regex("""\[\d{1,3}:\d"""))) ) best = text
            }
            p = start + size
        }
        return best
    }

    private fun unsync(b: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream(b.size)
        var i = 0
        while (i < b.size) { out.write(b[i].toInt()); if (b[i] == 0xff.toByte() && i + 1 < b.size && b[i + 1] == 0.toByte()) i++; i++ }
        return out.toByteArray()
    }

    private fun uslt(f: ByteArray): String? {
        if (f.size < 5) return null
        val enc = f[0].toInt()
        val cs: Charset = when (enc) { 1 -> Charsets.UTF_16; 2 -> Charsets.UTF_16BE; 3 -> Charsets.UTF_8; else -> Charsets.ISO_8859_1 }
        val wide = enc == 1 || enc == 2
        var p = 4 // encoding + 3-byte language
        // skip the content descriptor (null-terminated, 2 bytes wide for UTF-16)
        if (wide) { while (p + 1 < f.size && !(f[p] == 0.toByte() && f[p + 1] == 0.toByte())) p += 2; p += 2 }
        else { while (p < f.size && f[p] != 0.toByte()) p++; p++ }
        if (p >= f.size) return null
        var body = f.copyOfRange(p, f.size)
        // UTF-16 with BOM per string: the descriptor's BOM doesn't carry over
        if (enc == 1 && body.size >= 2 && !((body[0] == 0xff.toByte() && body[1] == 0xfe.toByte()) || (body[0] == 0xfe.toByte() && body[1] == 0xff.toByte())))
            body = byteArrayOf(0xff.toByte(), 0xfe.toByte()) + body
        return String(body, cs).trimEnd('\u0000').replace("\r\n", "\n").replace('\r', '\n').trim()
    }

    private fun flac(inp: DataInputStream): String? {
        while (true) {
            val h = inp.readUnsignedByte()
            val last = h and 0x80 != 0
            val type = h and 0x7f
            val len = (inp.readUnsignedByte() shl 16) or (inp.readUnsignedByte() shl 8) or inp.readUnsignedByte()
            if (type == 4) {
                if (len > MAX_TAG) return null
                val b = ByteArray(len); inp.readFully(b)
                return vorbis(b)
            }
            if (last) return null
            var left = len.toLong()
            while (left > 0) { val n = inp.skip(left); if (n <= 0) return null; left -= n }
        }
    }

    private fun vorbis(b: ByteArray): String? {
        fun le(o: Int) = (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8) or ((b[o + 2].toInt() and 0xff) shl 16) or ((b[o + 3].toInt() and 0xff) shl 24)
        var p = 4 + le(0)
        val n = le(p); p += 4
        val found = mutableMapOf<String, String>()
        repeat(n) {
            if (p + 4 > b.size) return@repeat
            val l = le(p); p += 4
            if (l < 0 || p + l > b.size) return@repeat
            val kv = String(b, p, l, Charsets.UTF_8); p += l
            val k = kv.substringBefore('=').uppercase()
            if (k in setOf("LYRICS", "SYNCEDLYRICS", "UNSYNCEDLYRICS", "UNSYNCED LYRICS")) if (k !in found) found[k] = kv.substringAfter('=')
        }
        return (found["SYNCEDLYRICS"] ?: found["LYRICS"] ?: found["UNSYNCEDLYRICS"] ?: found["UNSYNCED LYRICS"])
            ?.replace("\r\n", "\n")?.trim()?.takeIf { it.isNotEmpty() }
    }
}
