package com.procam.camera

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DngWriterTest {

    /**
     * A 256 x 192 RGGB frame: a grey ramp on top, red / green / blue patches below. Raw values are
     * what a sensor would record under light that needs gains (2.0, 1.0, 1.6) to look neutral.
     */
    private fun sample(shading: ShadingMap? = null): DngData {
        val w = 256
        val h = 192
        val gains = doubleArrayOf(2.0, 1.0, 1.6)
        val black = 64.0
        val white = 1023
        fun scene(x: Int, y: Int): DoubleArray = if (y < h / 2) {
            val v = 0.05 + 0.9 * x / (w - 1)
            doubleArrayOf(v, v, v)
        } else when (x * 3 / w) {
            0 -> doubleArrayOf(0.8, 0.1, 0.1)
            1 -> doubleArrayOf(0.1, 0.8, 0.1)
            else -> doubleArrayOf(0.1, 0.1, 0.8)
        }
        val cfa = intArrayOf(0, 1, 1, 2)
        return DngData(
            width = w, height = h, cfa = cfa,
            blackLevel = DoubleArray(4) { black }, whiteLevel = white,
            colorMatrix1 = DngWriter.colorMatrixFromCcm(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0), gains),
            illuminant1 = 21,
            asShotNeutral = doubleArrayOf(1 / gains[0], 1 / gains[1], 1 / gains[2]),
            orientation = 1, make = "ProCam", model = "Test", software = "ProCam", dateTime = "2026:12:18 16:36:00",
            iso = 400, exposureSeconds = 1.0 / 125, fNumber = 1.8, focalLength = 6.9,
            shading = shading,
            writePixels = { out ->
                val row = ByteBuffer.allocate(w * 2).order(ByteOrder.LITTLE_ENDIAN)
                for (y in 0 until h) {
                    row.clear()
                    for (x in 0 until w) {
                        val c = cfa[(y % 2) * 2 + x % 2]
                        val native = scene(x, y)[c] / gains[c]
                        row.putShort((black + native * (white - black)).toInt().coerceIn(0, white).toShort())
                    }
                    out.write(row.array())
                }
            },
        )
    }

    @Test fun writesTiffHeaderAndExpectedSize() {
        val bytes = ByteArrayOutputStream().also { DngWriter.write(sample(), it) }.toByteArray()
        assertEquals('I'.code.toByte(), bytes[0])
        assertEquals(42, ByteBuffer.wrap(bytes, 2, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt())
        val ifd0 = ByteBuffer.wrap(bytes, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        assertTrue(ifd0 >= 8 + 256 * 192 * 2)
        assertTrue(bytes.size > ifd0)
        // Kept for decoding with LibRaw outside the JVM test.
        File("build/test-dng").mkdirs()
        File("build/test-dng/synthetic.dng").writeBytes(bytes)
        val shading = ShadingMap(3, 4, Array(4) { FloatArray(12) { 1.2f } })
        File("build/test-dng/synthetic_shading.dng").writeBytes(
            ByteArrayOutputStream().also { DngWriter.write(sample(shading), it) }.toByteArray(),
        )
    }

    @Test fun derivedColorMatrixMapsWhiteToAsShotNeutral() {
        val gains = doubleArrayOf(2.0, 1.0, 1.6)
        val ccm = doubleArrayOf(1.6, -0.4, -0.2, -0.2, 1.4, -0.2, 0.0, -0.5, 1.5)
        val cm = DngWriter.colorMatrixFromCcm(ccm, gains)
        // D65 white in XYZ must land on the camera's neutral (1/gains), up to scale.
        val n = DngWriter.mulVec(cm, doubleArrayOf(0.95047, 1.0, 1.08883))
        val scaled = DoubleArray(3) { n[it] / n[1] }
        assertArrayEquals(doubleArrayOf(0.5, 1.0, 0.625), scaled, 0.01)
    }

    @Test fun invertIsInverse() {
        val m = doubleArrayOf(2.0, 0.5, 0.1, 0.3, 1.5, 0.2, 0.1, 0.4, 1.8)
        val id = DngWriter.mul(m, DngWriter.invert(m))
        for (i in 0 until 9) assertEquals(if (i % 4 == 0) 1.0 else 0.0, id[i], 1e-9)
    }

    @Test fun gainMapHasFourOpcodes() {
        val map = ShadingMap(3, 4, Array(4) { FloatArray(12) { 1f } })
        val bytes = DngWriter.gainMapOpcodes(map, 100, 80)
        assertEquals(4, ByteBuffer.wrap(bytes).int)
        assertEquals(4 + 4 * (16 + 76 + 4 * 12), bytes.size)
    }
}
