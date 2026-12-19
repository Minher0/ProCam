package com.procam.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class FullResProbeTest {

    @Test
    fun readsPackedRaw10() {
        // Pixels 1023, 0, 512, 3: high bytes, then the low pairs of pixels 0..3 from bit 0 up.
        val values = intArrayOf(1023, 0, 512, 3)
        val bytes = ByteArray(5)
        var low = 0
        values.forEachIndexed { i, v ->
            bytes[i] = (v shr 2).toByte()
            low = low or ((v and 3) shl (2 * i))
        }
        bytes[4] = low.toByte()
        val buffer = ByteBuffer.wrap(bytes)
        values.forEachIndexed { x, v -> assertEquals(v, FullResProbe.RawStats.raw10(buffer, 5, x, 0)) }
    }

    @Test
    fun showsAFourByFourLayout() {
        // 4 x 4 blocks of one colour, as a 16-in-1 sensor delivers its full resolution.
        val read = { x: Int, y: Int -> if ((x / 4 + y / 4) % 2 == 0) 400 else 100 }
        val text = FullResProbe.RawStats.describe(2048, 2048, 4096, read)
        assertTrue(text, text.contains("quart bas droit : moyenne 250, max 400, 0 % de zéros"))
        val rows = text.lines().takeLast(8).map { line -> line.trim().split(Regex("\\s+")).map { it.toInt() } }
        assertEquals(listOf(400, 400, 400, 400, 100, 100, 100, 100), rows[0])
        assertEquals(listOf(100, 100, 100, 100, 400, 400, 400, 400), rows[4])
    }

    @Test
    fun showsABinnedFrameInAFullSizeBuffer() {
        val w = 2048
        val h = 2048
        val read = { x: Int, y: Int -> if (x >= w / 2 || y >= h / 2) 0 else 300 }
        val text = FullResProbe.RawStats.describe(w, h, w * 2, read)
        assertTrue(text, text.contains("quart haut gauche : moyenne 300, max 300, 0 % de zéros"))
        assertTrue(text, text.contains("quart bas droit : moyenne 0, max 0, 100 % de zéros"))
    }

    @Test
    fun measuresTheWrittenPartOfTheBuffer() {
        // A 4080 x 3060 RAW10 frame (5100-byte rows) written into a 16320 x 12240 buffer.
        val stride = 20400
        val read = { _: Int, y: Int -> if (y < 765) 200 else 0 }
        assertEquals(
            "lignes remplies : 765 sur 12240 (15,6 Mo de données sur 249,7 Mo)",
            FullResProbe.RawStats.filledLine(16320, 12240, stride, read),
        )
    }

    @Test
    fun picksBrandSettingsWorthListing() {
        assertTrue(CameraReport.relevant("xiaomi.remosaic.enabled"))
        assertTrue(CameraReport.relevant("org.codeaurora.qcamera3.sensor_meta_data.current_mode"))
        assertTrue(!CameraReport.relevant("xiaomi.beauty.level"))
        assertTrue(!CameraReport.isVendor("android.sensor.sensitivity"))
        assertEquals("[1, 2, 3]", CameraReport.value(intArrayOf(1, 2, 3)))
    }
}
