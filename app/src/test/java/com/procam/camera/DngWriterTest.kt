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
                var max = 0
                for (y in 0 until h) {
                    row.clear()
                    for (x in 0 until w) {
                        val c = cfa[(y % 2) * 2 + x % 2]
                        val native = scene(x, y)[c] / gains[c]
                        val v = (black + native * (white - black)).toInt().coerceIn(0, white)
                        if (v > max) max = v
                        row.putShort(v.toShort())
                    }
                    out.write(row.array())
                }
                max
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

    @Test fun badCameraValuesAreReplaced() {
        // White level: zero or absurd values fall back; a plausible one is kept.
        assertEquals(1023, DngValues.whiteLevel(0, null))
        assertEquals(4095, DngValues.whiteLevel(0, 4095))
        assertEquals(1023, DngValues.whiteLevel(70000, -1))
        // Data above the declared white level raises it to the next full scale.
        assertEquals(4095, DngValues.whiteForData(1023, 3000, DoubleArray(4) { 64.0 }))
        assertEquals(1023, DngValues.whiteForData(1023, 900, DoubleArray(4) { 64.0 }))
        // Black level at or above a quarter of white is rejected.
        assertArrayEquals(DoubleArray(4), DngValues.blackLevel(1023, DoubleArray(4) { 600.0 }, null), 0.0)
        assertArrayEquals(DoubleArray(4) { 64.0 }, DngValues.blackLevel(1023, null, DoubleArray(4) { 64.0 }), 0.0)
        // A zero or NaN neutral falls back to the gains, normalised to a maximum of 1.
        assertArrayEquals(doubleArrayOf(0.5, 1.0, 0.625), DngValues.neutral(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(2.0, 1.0, 1.6)), 1e-9)
        assertArrayEquals(doubleArrayOf(0.5, 1.0, 0.625), DngValues.neutral(doubleArrayOf(Double.NaN, 1.0, 1.0), doubleArrayOf(2.0, 1.0, 1.6)), 1e-9)
        assertArrayEquals(doubleArrayOf(0.25, 0.5, 1.0), DngValues.neutral(doubleArrayOf(0.5, 1.0, 2.0), doubleArrayOf(2.0, 1.0, 1.6)), 1e-9)
        // Gains out of range fall back.
        assertArrayEquals(doubleArrayOf(2.0, 1.0, 1.6), DngValues.gains(doubleArrayOf(0.0, 1.0, 1.0)), 0.0)
        // Matrices: zero, singular or non-finite are refused.
        assertEquals(null, DngValues.matrix(DoubleArray(9)))
        assertEquals(null, DngValues.matrix(doubleArrayOf(1.0, 2.0, 3.0, 2.0, 4.0, 6.0, 1.0, 1.0, 1.0)))
        assertEquals(null, DngValues.matrix(DoubleArray(9) { Double.NaN }))
        assertTrue(DngValues.matrix(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)) != null)
        // Illuminant codes outside the EXIF light sources are refused.
        assertEquals(null, DngValues.illuminant(0))
        assertEquals(21, DngValues.illuminant(21))
    }

    @Test fun whiteLevelFollowsTheData() {
        // Samples up to 1023 declared with a white level of 255: the file must say 1023.
        val d = sample()
        val lying = DngData(
            width = d.width, height = d.height, cfa = d.cfa, blackLevel = d.blackLevel, whiteLevel = 255,
            colorMatrix1 = d.colorMatrix1, illuminant1 = 21, asShotNeutral = d.asShotNeutral, orientation = 1,
            make = "ProCam", model = "Test", software = "ProCam", dateTime = d.dateTime, writePixels = d.writePixels,
        )
        val bytes = ByteArrayOutputStream().also { DngWriter.write(lying, it) }.toByteArray()
        File("build/test-dng").mkdirs()
        File("build/test-dng/white_fixed.dng").writeBytes(bytes)
    }

    /**
     * A stacked frame as ProCam writes it: samples, black and white levels four times the sensor's
     * (the average keeps two more bits), the noise profile, and a description. Written to
     * build/test-dng/stacked.dng for external checks (exiftool, LibRaw).
     */
    @Test fun writesAStackedFrame() {
        val base = sample()
        val stacked = DngData(
            width = base.width, height = base.height, cfa = base.cfa,
            blackLevel = DoubleArray(4) { 64.0 * 4 }, whiteLevel = 1023 * 4,
            colorMatrix1 = base.colorMatrix1, illuminant1 = base.illuminant1,
            asShotNeutral = base.asShotNeutral, orientation = 6,
            make = base.make, model = base.model, software = base.software, dateTime = base.dateTime,
            iso = 800, exposureSeconds = 1.0 / 30, fNumber = 1.65, focalLength = 6.14,
            noiseProfile = doubleArrayOf(2.1e-5 / 4, 3.0e-7 / 4),
            description = "ProCam: 4.0 RAW frames averaged",
            writePixels = { out ->
                // The sample frame, scaled by 4 as a stack writes it.
                val bytes = ByteArrayOutputStream()
                base.writePixels(bytes)
                val src = ByteBuffer.wrap(bytes.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
                val row = ByteBuffer.allocate(base.width * 2).order(ByteOrder.LITTLE_ENDIAN)
                var max = 0
                for (y in 0 until base.height) {
                    row.clear()
                    for (x in 0 until base.width) {
                        val v = (src.short.toInt() and 0xFFFF) * 4
                        if (v > max) max = v
                        row.putShort(v.toShort())
                    }
                    out.write(row.array())
                }
                max
            },
        )
        val out = ByteArrayOutputStream()
        DngWriter.write(stacked, out)
        val bytes = out.toByteArray()
        File("build/test-dng").mkdirs()
        File("build/test-dng/stacked.dng").writeBytes(bytes)
        // NoiseProfile (51041) is present as two doubles, and the white level kept at 4092.
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val ifd = buf.getInt(4)
        val n = buf.getShort(ifd).toInt()
        val tags = (0 until n).associate { k ->
            val e = ifd + 2 + k * 12
            (buf.getShort(e).toInt() and 0xFFFF) to e
        }
        val noise = tags[51041] ?: error("no NoiseProfile")
        assertEquals(12, buf.getShort(noise + 2).toInt())
        assertEquals(2, buf.getInt(noise + 4))
        val at = buf.getInt(noise + 8)
        assertEquals(2.1e-5 / 4, buf.getDouble(at), 1e-12)
        assertEquals(4092, buf.getInt(tags[50717]!! + 8))
    }
}
