package com.rizetune.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class EmbeddedLyricsTest {
    private fun synchsafe(n: Int) = byteArrayOf(((n shr 21) and 0x7f).toByte(), ((n shr 14) and 0x7f).toByte(), ((n shr 7) and 0x7f).toByte(), (n and 0x7f).toByte())
    private fun be32(n: Int) = byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte())
    private fun le32(n: Int) = byteArrayOf(n.toByte(), (n ushr 8).toByte(), (n ushr 16).toByte(), (n ushr 24).toByte())

    /** ID3v2.[ver] tag with the given frames, followed by a few bytes of fake audio. */
    private fun id3(ver: Int, vararg frames: Pair<String, ByteArray>): ByteArray {
        val body = ByteArrayOutputStream()
        for ((id, data) in frames) {
            body.write(id.toByteArray(Charsets.ISO_8859_1))
            body.write(if (ver == 4) synchsafe(data.size) else be32(data.size))
            body.write(byteArrayOf(0, 0)); body.write(data)
        }
        body.write(ByteArray(16)) // padding
        val tag = body.toByteArray()
        return byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), ver.toByte(), 0, 0) + synchsafe(tag.size) + tag + byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0, 0)
    }

    private fun uslt(enc: Int, descriptor: ByteArray, text: ByteArray) = byteArrayOf(enc.toByte()) + "por".toByteArray() + descriptor + text

    @Test fun latin1Uslt() {
        val f = id3(3, "TIT2" to (byteArrayOf(0) + "Titulo".toByteArray()), "USLT" to uslt(0, byteArrayOf(0), "Linha um\r\nLinha dois".toByteArray(Charsets.ISO_8859_1)))
        assertEquals("Linha um\nLinha dois", EmbeddedLyrics.read(ByteArrayInputStream(f)))
    }

    @Test fun utf8UsltInId3v24() {
        val f = id3(4, "USLT" to uslt(3, "desc".toByteArray() + byteArrayOf(0), "[00:01.00]Coração".toByteArray(Charsets.UTF_8)))
        assertEquals("[00:01.00]Coração", EmbeddedLyrics.read(ByteArrayInputStream(f)))
    }

    @Test fun utf16UsltWithBom() {
        val desc = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0, 0)
        val text = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "Olá".toByteArray(Charsets.UTF_16LE)
        val f = id3(3, "USLT" to uslt(1, desc, text))
        assertEquals("Olá", EmbeddedLyrics.read(ByteArrayInputStream(f)))
    }

    @Test fun syncedCopyIsPreferred() {
        val f = id3(3,
            "USLT" to uslt(0, byteArrayOf(0), "texto simples".toByteArray()),
            "USLT" to uslt(0, byteArrayOf(0), "[00:02.00]sincronizada".toByteArray()))
        assertEquals("[00:02.00]sincronizada", EmbeddedLyrics.read(ByteArrayInputStream(f)))
    }

    @Test fun noLyricsFrame() {
        val f = id3(3, "TIT2" to (byteArrayOf(0) + "Titulo".toByteArray()))
        assertNull(EmbeddedLyrics.read(ByteArrayInputStream(f)))
    }

    @Test fun flacVorbisComment() {
        val vendor = "ref".toByteArray()
        val comments = listOf("TITLE=Música", "LYRICS=[00:03.00]Canta\r\n[00:04.00]Mais").map { it.toByteArray(Charsets.UTF_8) }
        val vc = ByteArrayOutputStream().apply {
            write(le32(vendor.size)); write(vendor); write(le32(comments.size))
            comments.forEach { write(le32(it.size)); write(it) }
        }.toByteArray()
        val streamInfo = ByteArray(34)
        val flac = ByteArrayOutputStream().apply {
            write("fLaC".toByteArray())
            write(byteArrayOf(0x00, 0, 0, 34)); write(streamInfo)                                   // STREAMINFO, not last
            write(byteArrayOf(0x84.toByte(), (vc.size shr 16).toByte(), (vc.size shr 8).toByte(), vc.size.toByte())); write(vc) // VORBIS_COMMENT, last
        }.toByteArray()
        assertEquals("[00:03.00]Canta\n[00:04.00]Mais", EmbeddedLyrics.read(ByteArrayInputStream(flac)))
    }

    @Test fun unknownFormatIsNull() {
        assertNull(EmbeddedLyrics.read(ByteArrayInputStream("OggS and more bytes".toByteArray())))
    }

    // ---------------------------------------------------------------- ReplayGain
    private fun txxx(enc: Int, desc: ByteArray, value: ByteArray) = byteArrayOf(enc.toByte()) + desc + value

    @Test fun gainStrings() {
        assertEquals(-6.52, EmbeddedLyrics.parseGain("-6.52 dB")!!, 1e-9)
        assertEquals(1.5, EmbeddedLyrics.parseGain("+1,5 dB")!!, 1e-9)
        assertEquals(-3.0, EmbeddedLyrics.parseGain(" -3 DB\u0000")!!, 1e-9)
        assertEquals(2.0, EmbeddedLyrics.parseGain("2")!!, 1e-9)
        assertNull(EmbeddedLyrics.parseGain("loud"))
        assertNull(EmbeddedLyrics.parseGain("-6.52 dB peak"))
        assertNull(EmbeddedLyrics.parseGain("-900 dB"))
        assertNull(EmbeddedLyrics.parseGain(null))
    }

    @Test fun id3TxxxLatin1() {
        val f = id3(3,
            "TXXX" to txxx(0, "REPLAYGAIN_ALBUM_GAIN".toByteArray() + byteArrayOf(0), "-9.00 dB".toByteArray()),
            "TXXX" to txxx(0, "replaygain_track_gain".toByteArray() + byteArrayOf(0), "-6.52 dB".toByteArray()),
            "USLT" to uslt(0, byteArrayOf(0), "letra".toByteArray()))
        val t = EmbeddedLyrics.tags(ByteArrayInputStream(f))
        assertEquals(-6.52, t.gainDb!!, 1e-9)
        assertEquals("letra", t.lyrics)
    }

    @Test fun id3TxxxUtf16AndV24() {
        val bom = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        val desc = bom + "REPLAYGAIN_TRACK_GAIN".toByteArray(Charsets.UTF_16LE) + byteArrayOf(0, 0)
        val value = bom + "+2.10 dB".toByteArray(Charsets.UTF_16LE)
        assertEquals(2.1, EmbeddedLyrics.replayGain(ByteArrayInputStream(id3(3, "TXXX" to txxx(1, desc, value))))!!, 1e-9)
        val v4 = id3(4, "TXXX" to txxx(3, "REPLAYGAIN_TRACK_GAIN".toByteArray() + byteArrayOf(0), "-1.25 dB".toByteArray()))
        assertEquals(-1.25, EmbeddedLyrics.replayGain(ByteArrayInputStream(v4))!!, 1e-9)
    }

    @Test fun noGainTag() {
        assertNull(EmbeddedLyrics.replayGain(ByteArrayInputStream(id3(3, "TIT2" to (byteArrayOf(0) + "x".toByteArray())))))
    }

    private fun flac(vararg comments: String): ByteArray {
        val vendor = "ref".toByteArray()
        val cs = comments.map { it.toByteArray(Charsets.UTF_8) }
        val vc = ByteArrayOutputStream().apply {
            write(le32(vendor.size)); write(vendor); write(le32(cs.size))
            cs.forEach { write(le32(it.size)); write(it) }
        }.toByteArray()
        return ByteArrayOutputStream().apply {
            write("fLaC".toByteArray())
            write(byteArrayOf(0x00, 0, 0, 34)); write(ByteArray(34))
            write(byteArrayOf(0x84.toByte(), (vc.size shr 16).toByte(), (vc.size shr 8).toByte(), vc.size.toByte())); write(vc)
        }.toByteArray()
    }

    @Test fun flacVorbisGain() {
        val t = EmbeddedLyrics.tags(ByteArrayInputStream(flac("TITLE=x", "replaygain_track_gain=-7.89 dB", "REPLAYGAIN_TRACK_PEAK=0.98")))
        assertEquals(-7.89, t.gainDb!!, 1e-9)
        assertNull(t.lyrics)
    }

    @Test fun id3InFrontOfFlacFillsWhatTheId3Lacks() {
        val tag = id3(3, "USLT" to uslt(0, byteArrayOf(0), "letra".toByteArray()))
        val f = tag.copyOfRange(0, tag.size - 4) + flac("REPLAYGAIN_TRACK_GAIN=-4 dB")   // ID3, then the FLAC stream
        val t = EmbeddedLyrics.tags(ByteArrayInputStream(f))
        assertEquals("letra", t.lyrics)
        assertEquals(-4.0, t.gainDb!!, 1e-9)
    }

    // ---------------------------------------------------------------- MP4
    private fun be(n: Int) = be32(n)
    private fun box(type: String, vararg parts: ByteArray): ByteArray {
        val body = parts.fold(ByteArray(0)) { a, b -> a + b }
        return be(8 + body.size) + type.toByteArray(Charsets.ISO_8859_1) + body
    }
    private fun full(type: String, vararg parts: ByteArray) = box(type, ByteArray(4), *parts)
    private fun m4a(vararg items: ByteArray, mdatFirst: Boolean = true): ByteArray {
        val ftyp = box("ftyp", "M4A ".toByteArray(), ByteArray(4))
        val moov = box("moov", box("mvhd", ByteArray(100)),
            box("udta", full("meta", full("hdlr", ByteArray(4), "mdir".toByteArray(), ByteArray(13)), box("ilst", *items))))
        val mdat = box("mdat", ByteArray(5000))
        return if (mdatFirst) ftyp + mdat + moov else ftyp + moov + mdat
    }
    private fun data(text: String) = box("data", be(1), ByteArray(4), text.toByteArray())
    private fun freeform(name: String, value: String) = box("----", full("mean", "com.apple.iTunes".toByteArray()), full("name", name.toByteArray()), data(value))

    @Test fun mp4FreeformGainAfterTheMediaData() {
        val f = m4a(box("\u00A9nam", data("Título")), freeform("iTunNORM", " 0000"), freeform("replaygain_track_gain", "-8.10 dB"))
        assertEquals(-8.1, EmbeddedLyrics.replayGain(ByteArrayInputStream(f))!!, 1e-9)
    }

    @Test fun mp4LyricsAndGainBeforeTheMediaData() {
        val lyr = byteArrayOf(0xA9.toByte()) + "lyr".toByteArray()
        val item = be(8 + data("[00:01.00]Oi\r\nTchau").size) + lyr + data("[00:01.00]Oi\r\nTchau")
        val t = EmbeddedLyrics.tags(ByteArrayInputStream(m4a(item, freeform("REPLAYGAIN_TRACK_GAIN", "+0.50 dB"), mdatFirst = false)))
        assertEquals("[00:01.00]Oi\nTchau", t.lyrics)
        assertEquals(0.5, t.gainDb!!, 1e-9)
    }

    @Test fun mp4WithoutTags() {
        val f = box("ftyp", "M4A ".toByteArray(), ByteArray(4)) + box("moov", box("mvhd", ByteArray(100))) + box("mdat", ByteArray(10))
        val t = EmbeddedLyrics.tags(ByteArrayInputStream(f))
        assertNull(t.gainDb); assertNull(t.lyrics)
    }

    /** A FLAC whose Vorbis block is [vc] as is (forged counts and lengths). */
    private fun flacRaw(vc: ByteArray) = ByteArrayOutputStream().apply {
        write("fLaC".toByteArray())
        write(byteArrayOf(0x00, 0, 0, 34)); write(ByteArray(34))
        write(byteArrayOf(0x84.toByte(), (vc.size shr 16).toByte(), (vc.size shr 8).toByte(), vc.size.toByte())); write(vc)
    }.toByteArray()

    @Test(timeout = 5_000) fun aForgedHugeCommentCountStopsAtOnce() {
        val c = "REPLAYGAIN_TRACK_GAIN=-3 dB".toByteArray()
        for (count in listOf(Int.MAX_VALUE, -1, 1_000_000)) {
            val vc = le32(3) + "ref".toByteArray() + le32(count) + le32(c.size) + c
            val t = EmbeddedLyrics.tags(ByteArrayInputStream(flacRaw(vc)))
            assertNull(t.gainDb); assertNull(t.lyrics)
        }
    }

    @Test(timeout = 5_000) fun aCommentRunningPastTheBlockEndsTheList() {
        val good = "LYRICS=oi".toByteArray()
        // the second comment claims more bytes than are left: the first one still counts, the rest is ignored
        val vc = le32(3) + "ref".toByteArray() + le32(3) + le32(good.size) + good + le32(Int.MAX_VALUE) + "x".toByteArray()
        assertEquals("oi", EmbeddedLyrics.read(ByteArrayInputStream(flacRaw(vc))))
        // a vendor length past the block: nothing read, no crash
        assertNull(EmbeddedLyrics.tags(ByteArrayInputStream(flacRaw(le32(Int.MAX_VALUE) + ByteArray(8)))).lyrics)
    }
}
