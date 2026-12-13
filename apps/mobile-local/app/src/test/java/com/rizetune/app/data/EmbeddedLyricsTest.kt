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
}
