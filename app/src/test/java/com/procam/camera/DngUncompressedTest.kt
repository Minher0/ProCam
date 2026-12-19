package com.procam.camera

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A DNG laid out like DngCreator's compressed ones: header, IFD0, its values, then the strip. */
class DngUncompressedTest {

    private val width = 8
    private val height = 4

    private class Entry(val tag: Int, val type: Int, val count: Int, val inline: Int = 0, val data: ByteArray? = null)

    private fun tiff(
        compression: Int = 7,
        width: Int = this.width,
        makeAfterStrip: Boolean = false,
        nextIfd: Int = 0,
    ): ByteArray {
        val make = "Xiaomi\u0000".toByteArray()
        val strip = ByteArray(10) { 0x5A } // stands for the lossless JPEG data
        val entries = listOf(
            Entry(256, 3, 1, width),
            Entry(257, 3, 1, height),
            Entry(258, 3, 1, 16),
            Entry(259, 3, 1, compression),
            Entry(262, 3, 1, 32803),
            Entry(271, 2, make.size, data = make),
            Entry(273, 4, 1),
            Entry(277, 3, 1, 1),
            Entry(278, 3, 1, height),
            Entry(279, 4, 1, strip.size),
        )
        val ifdEnd = 8 + 2 + entries.size * 12 + 4
        val makeAt = if (makeAfterStrip) ifdEnd + strip.size else ifdEnd
        val stripAt = if (makeAfterStrip) ifdEnd else ifdEnd + make.size
        val b = ByteBuffer.allocate(ifdEnd + make.size + strip.size).order(ByteOrder.LITTLE_ENDIAN)
        b.put('I'.code.toByte()).put('I'.code.toByte()).putShort(42).putInt(8)
        b.putShort(entries.size.toShort())
        for (e in entries) {
            b.putShort(e.tag.toShort()).putShort(e.type.toShort()).putInt(e.count)
            when {
                e.tag == 273 -> b.putInt(stripAt)
                e.data != null -> b.putInt(makeAt)
                e.type == 3 -> b.putShort(e.inline.toShort()).putShort(0)
                else -> b.putInt(e.inline)
            }
        }
        b.putInt(nextIfd)
        b.position(makeAt); b.put(make)
        b.position(stripAt); b.put(strip)
        return b.array()
    }

    private fun value(file: ByteArray, tag: Int): Int {
        val b = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN)
        val n = b.getShort(8).toInt()
        for (i in 0 until n) {
            val e = 10 + i * 12
            if (b.getShort(e).toInt() == tag) {
                return if (b.getShort(e + 2).toInt() == 3) b.getShort(e + 8).toInt() and 0xFFFF else b.getInt(e + 8)
            }
        }
        error("no tag $tag")
    }

    @Test fun replacesOnlyTheStrip() {
        val original = tiff()
        val header = DngUncompressed.header(original, width, height)
        assertNotNull(header)
        header!!
        val stripAt = value(original, 273)
        assertEquals(stripAt, header.size)
        // Every other byte is kept, the make (stored before the strip) included.
        assertEquals(1, value(header, 259))
        assertEquals(width * height * 2, value(header, 279))
        assertEquals(height, value(header, 278))
        assertEquals(stripAt, value(header, 273))
        assertArrayEquals(original.copyOfRange(value(original, 271), stripAt), header.copyOfRange(value(header, 271), stripAt))
    }

    @Test fun leavesFilesItCannotRewriteSafely() {
        // Already uncompressed: nothing to do.
        assertNull(DngUncompressed.header(tiff(compression = 1), width, height))
        // Not the frame the camera delivered.
        assertNull(DngUncompressed.header(tiff(width = 16), width, height))
        // A value stored after the strip would be lost.
        assertNull(DngUncompressed.header(tiff(makeAfterStrip = true), width, height))
        // A second IFD (a thumbnail) is not handled.
        assertNull(DngUncompressed.header(tiff(nextIfd = 8), width, height))
        // Not a little-endian TIFF.
        assertNull(DngUncompressed.header(ByteArray(64), width, height))
    }
}
