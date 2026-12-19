package com.procam.camera

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** An in-memory file, growing on writes past its end. */
class MemoryFile(initial: ByteArray) : RandomFile {
    var bytes = initial
        private set
    override val size: Long get() = bytes.size.toLong()
    override fun read(position: Long, length: Int) = bytes.copyOfRange(position.toInt(), position.toInt() + length)
    override fun write(position: Long, data: ByteArray) {
        val end = position.toInt() + data.size
        if (end > bytes.size) bytes = bytes.copyOf(end)
        data.copyInto(bytes, position.toInt())
    }
}

class DiskFile(path: File) : RandomFile, AutoCloseable {
    private val raf = RandomAccessFile(path, "rw")
    override val size: Long get() = raf.length()
    override fun read(position: Long, length: Int) = ByteArray(length).also { raf.seek(position); raf.readFully(it) }
    override fun write(position: Long, data: ByteArray) { raf.seek(position); raf.write(data) }
    override fun close() = raf.close()
}

class GyroflowTest {

    private fun be(size: Int, fill: ByteBuffer.() -> Unit) = ByteBuffer.allocate(size).order(ByteOrder.BIG_ENDIAN).apply(fill).array()
    private fun box(type: String, vararg parts: ByteArray): ByteArray {
        val content = parts.fold(ByteArray(0)) { a, b -> a + b }
        return be(8) { putInt(8 + content.size); put(type.toByteArray()) } + content
    }
    private fun full(type: String, content: ByteArray) = box(type, ByteArray(4), content)

    /** ftyp, mdat, then a moov with one 1920x1080 video track of [frames] frames at 30 fps (timescale 90000). */
    private fun mp4(frames: Int): ByteArray {
        val ftyp = box("ftyp", "isom".toByteArray(), ByteArray(4), "isom".toByteArray())
        val mdat = box("mdat", ByteArray(frames * 10) { 7 })
        val mvhd = full("mvhd", be(96) { putInt(0); putInt(0); putInt(1000); putInt(frames * 1000 / 30); putInt(0x10000); putShort(0x100); position(96 - 4); putInt(2) })
        val avc1 = box("avc1", be(78) { position(24); putShort(1920); putShort(1080) })
        val stsd = full("stsd", be(4) { putInt(1) } + avc1)
        val stts = full("stts", be(12) { putInt(1); putInt(frames); putInt(3000) })
        val stsz = full("stsz", be(8 + 4 * frames) { putInt(0); putInt(frames); repeat(frames) { putInt(10) } })
        val stco = full("stco", be(8) { putInt(1); putInt(ftyp.size + 8) })
        val minf = box("minf", box("stbl", stsd, stts, stsz, stco))
        val mdhd = full("mdhd", be(20) { putInt(0); putInt(0); putInt(90000); putInt(frames * 3000); putInt(0) })
        val hdlr = full("hdlr", be(21) { putInt(0); put("vide".toByteArray()) })
        val trak = box("trak", full("tkhd", ByteArray(80)), box("mdia", mdhd, hdlr, minf))
        return ftyp + mdat + box("moov", mvhd, trak)
    }

    private fun topLevel(b: ByteArray): List<Pair<String, Int>> {
        val out = ArrayList<Pair<String, Int>>()
        var at = 0
        while (at + 8 <= b.size) {
            var size = ByteBuffer.wrap(b, at, 4).int.toLong()
            if (size == 1L) size = ByteBuffer.wrap(b, at + 8, 8).long
            out += String(b, at + 4, 4) to at
            at += size.toInt()
        }
        return out
    }

    @Test
    fun imuOrientationFollowsTheSensor() {
        assertEquals("XYZ", GyroflowProto.imuOrientation(90, front = false))
        assertEquals("xyZ", GyroflowProto.imuOrientation(270, front = false))
        assertEquals("Xyz", GyroflowProto.imuOrientation(270, front = true))
    }

    @Test
    fun messageStartsWithTheMagicAndVersion() {
        val m = GyroflowProto.message(GyroflowFrame(1, 1.0, 2.0, 3.0, 100, null, null, emptyList()), null)
        val magic = GyroflowProto.MAGIC.toByteArray()
        assertArrayEquals(byteArrayOf(0x0A, magic.size.toByte()) + magic + byteArrayOf(0x10, 0x01), m.copyOfRange(0, magic.size + 4))
    }

    @Test
    fun readsTheVideoTiming() {
        val t = GyroflowMp4.videoTiming(MemoryFile(mp4(10)))
        assertNotNull(t)
        t!!
        assertEquals(1920, t.width)
        assertEquals(1080, t.height)
        assertEquals(10, t.frames)
        assertEquals(100_000.0, t.timeUs(3), 1e-6)
    }

    @Test
    fun appendsATrackAndKeepsEveryOffset() {
        val original = mp4(10)
        val file = MemoryFile(original)
        val timing = GyroflowMp4.videoTiming(file)!!
        val samples = List(10) { i -> GyroflowProto.message(GyroflowFrame(i + 1, i * 1.0, i + 0.5, 1.0, null, null, null, emptyList()), null) }
        assertTrue(GyroflowMp4.addTrack(file, samples, timing))
        val b = file.bytes
        // Nothing before the old index moved, which is now free space.
        val oldMoov = topLevel(original).first { it.first == "moov" }.second
        assertArrayEquals(original.copyOfRange(0, oldMoov), b.copyOfRange(0, oldMoov))
        assertEquals(listOf("ftyp", "mdat", "free", "moov", "mdat"), topLevel(b).map { it.first })
        // The new index: next track ID moved on, and a metadata track whose chunk holds the samples.
        val moovAt = topLevel(b).first { it.first == "moov" }.second
        val text = String(b, moovAt, b.size - moovAt, Charsets.ISO_8859_1)
        assertTrue(text.contains("hdlr") && text.contains("meta") && text.contains("gyrf"))
        val co64 = moovAt + text.indexOf("co64")
        val offset = ByteBuffer.wrap(b, co64 + 4 + 8, 8).long.toInt()
        assertArrayEquals(samples[0], b.copyOfRange(offset, offset + samples[0].size))
        val nextId = ByteBuffer.wrap(b, moovAt + 8 + 8 + 96, 4).int
        assertEquals(3, nextId)
        // And the edited file reads back the same video timing.
        assertEquals(10, GyroflowMp4.videoTiming(file)!!.frames)
    }

    @Test
    fun refusesAFileStillBeingWritten() {
        val b = mp4(4)
        val open = b + be(8) { putInt(0); put("mdat".toByteArray()) }
        assertNull(GyroflowMp4.videoTiming(MemoryFile(open)))
    }

    private fun motion(startNs: Long, seconds: Double, rateHz: Int): Pair<MotionSeries, MotionSeries> {
        val gyro = MotionSeries()
        val accel = MotionSeries()
        val n = (seconds * rateHz).toInt()
        for (i in 0 until n) {
            val t = startNs + i * 1_000_000_000L / rateHz
            gyro.add(t, 0f, 0f, Math.sin(i / 50.0).toFloat())
            accel.add(t + 300_000, 0f, 9.81f, 0f)
        }
        return gyro to accel
    }

    private val camera = GyroflowCamera("Xiaomi", "2312DRA50G", "Camera 0 6.14 mm", 4080, 3060, 4080, 3060, 6.4f, 4.8f, 90, false, 30, 90)

    @Test
    fun matchesTheFileFramesToTheCaptures() {
        val timing = GyroflowMp4.videoTiming(MemoryFile(mp4(30)))!!
        val first = 5_000_000_000L
        // The log starts with the first recorded frame; the encoder kept 30 of them.
        val frames = (0 until 40).map { FrameRecord(first + it * 33_333_333L, 10_000_000L, 20_000_000L, 1f, 6.14f, 100) }
        val (gyro, accel) = motion(first - 1_000_000_000L, 4.0, 400)
        val messages = GyroflowCapture.messages(timing, frames, gyro, accel, camera)
        assertNotNull(messages)
        assertEquals(30, messages!!.size)
        assertEquals(first, GyroflowCapture.matchFirst(LongArray(frames.size) { frames[it].timestampNs }, timing))
    }

    @Test
    fun givesUpWhenNothingLinesUp() {
        val timing = GyroflowMp4.videoTiming(MemoryFile(mp4(30)))!!
        val frames = (0 until 40).map { FrameRecord(it * 50_000_000L, 1L, 1L, 1f, null, null) }
        assertNull(GyroflowCapture.matchFirst(LongArray(frames.size) { frames[it].timestampNs }, timing))
    }

    /**
     * End to end on a real MP4 (ffmpeg): set GYROFLOW_E2E_IN and GYROFLOW_E2E_OUT. The output is
     * then read back with telemetry-parser outside this test.
     */
    @Test
    fun injectsIntoARealFile() {
        val input = System.getenv("GYROFLOW_E2E_IN")?.let(::File)
        val output = System.getenv("GYROFLOW_E2E_OUT")?.let(::File)
        assumeTrue(input != null && output != null && input.exists())
        input!!.copyTo(output!!, overwrite = true)
        DiskFile(output).use { file ->
            val timing = GyroflowMp4.videoTiming(file)!!
            val first = 7_000_000_000L
            val frames = (0 until timing.frames + 5).map { FrameRecord(first + (timing.timeUs(minOf(it, timing.frames - 1)) * 1000).toLong() + if (it >= timing.frames) it * 33_333_333L else 0L, 8_000_000L, 18_000_000L, 1f, 6.14f, 200) }
            val (gyro, accel) = motion(first - 500_000_000L, timing.durationUs / 1e6 + 1.0, 400)
            val ois = MotionSeries()
            var t = first - 100_000_000L
            while (t < first + (timing.durationUs * 1000).toLong()) {
                ois.add(t, 2.5f, -1.5f, 0f)
                t += 2_000_000L
            }
            val messages = GyroflowCapture.messages(timing, frames, gyro, accel, camera, ois)!!
            assertTrue(GyroflowMp4.addTrack(file, messages, timing))
        }
    }
}
