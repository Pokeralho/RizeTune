package com.rizetune.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

class Mp4TagsTest {
    private fun box(type: String, vararg parts: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        val len = 8 + parts.sumOf { it.size }
        o.write(ByteBuffer.allocate(4).putInt(len).array()); o.write(type.toByteArray(Charsets.ISO_8859_1)); parts.forEach { o.write(it) }
        return o.toByteArray()
    }
    private fun int(v: Int) = ByteBuffer.allocate(4).putInt(v).array()
    private fun long(v: Long) = ByteBuffer.allocate(8).putLong(v).array()
    private val payload = "AUDIO-PAYLOAD".toByteArray()

    /** ftyp, moov(trak/mdia/minf/stbl/stco → the mdat payload), mdat. */
    private fun progressive(): ByteArray {
        val ftyp = box("ftyp", "M4A ".toByteArray(), int(0))
        fun moov(offset: Int) = box("moov", box("mvhd", ByteArray(100)), box("trak", box("mdia", box("minf", box("stbl", box("stco", int(0), int(1), int(offset)))))))
        val moovSize = moov(0).size
        val payloadAt = ftyp.size + moovSize + 8
        return ftyp + moov(payloadAt) + box("mdat", payload)
    }

    private fun find(b: ByteArray, s: ByteArray, from: Int = 0): Int {
        outer@ for (i in from..b.size - s.size) { for (j in s.indices) if (b[i + j] != s[j]) continue@outer; return i }
        return -1
    }

    @Test fun tagsAreAddedAndChunkOffsetsFollowTheData() {
        val src = progressive()
        val cover = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3)
        val out = Mp4Tags.inject(src, "Título", "Artista", "Álbum", cover)
        assertNotNull(out); out!!
        assertTrue(find(out, "Título".toByteArray()) > 0)
        assertTrue(find(out, "Artista".toByteArray()) > 0)
        assertTrue(find(out, "ilst".toByteArray()) > 0)
        assertTrue(find(out, "covr".toByteArray()) > 0)
        // the stco entry must still point at the audio payload
        val stco = find(out, "stco".toByteArray())
        val offset = ByteBuffer.wrap(out, stco + 4 + 8, 4).int
        assertEquals("AUDIO-PAYLOAD", String(out, offset, payload.size))
        // moov size field = its real size
        val moov = find(out, "moov".toByteArray()) - 4
        val moovSize = ByteBuffer.wrap(out, moov, 4).int
        assertEquals("mdat", String(out, moov + moovSize + 4, 4))
    }

    @Test fun retaggingReplacesTheOldTags() {
        val once = Mp4Tags.inject(progressive(), "Um", "A", null, null)!!
        val twice = Mp4Tags.inject(once, "Dois", "B", null, null)!!
        assertEquals(-1, find(twice, "Um".toByteArray().let { byteArrayOf(0, 0, 0, 0) + it }))
        assertTrue(find(twice, "Dois".toByteArray()) > 0)
        val stco = find(twice, "stco".toByteArray())
        val offset = ByteBuffer.wrap(twice, stco + 12, 4).int
        assertEquals("AUDIO-PAYLOAD", String(twice, offset, payload.size))
    }

    @Test fun fragmentedBaseOffsetsMoveToo() {
        val ftyp = box("ftyp", "dash".toByteArray(), int(0))
        val moov = box("moov", box("mvhd", ByteArray(100)), box("mvex", box("trex", ByteArray(24))))
        fun moof(base: Long) = box("moof", box("mfhd", int(0), int(1)), box("traf", box("tfhd", int(0x000001), int(1), long(base))))
        val moofSize = moof(0).size
        val dataAt = (ftyp.size + moov.size + moofSize + 8).toLong()
        val src = ftyp + moov + moof(dataAt) + box("mdat", payload)
        val out = Mp4Tags.inject(src, "T", "A", null, null)!!
        val tfhd = find(out, "tfhd".toByteArray())
        val base = ByteBuffer.wrap(out, tfhd + 4 + 8, 8).long
        assertEquals("AUDIO-PAYLOAD", String(out, base.toInt(), payload.size))
    }

    @Test fun unsupportedLayoutsAreLeftAlone() {
        assertNull(Mp4Tags.inject("not an mp4 at all".toByteArray(), "T", "A", null, null))
        val withMfra = progressive() + box("mfra", box("mfro", int(0), int(16)))
        assertNull(Mp4Tags.inject(withMfra, "T", "A", null, null))
    }
}
