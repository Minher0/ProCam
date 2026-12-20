package com.procam.camera

import android.system.Os
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToLong

/** A file read and written at positions: the recording's descriptor on the phone, a byte array in tests. */
interface RandomFile {
    val size: Long
    fun read(position: Long, length: Int): ByteArray
    fun write(position: Long, data: ByteArray)
}

/** The recording's MediaStore descriptor, opened "rw". */
class DescriptorFile(private val fd: FileDescriptor) : RandomFile {
    override val size: Long get() = Os.fstat(fd).st_size

    override fun read(position: Long, length: Int): ByteArray {
        val out = ByteArray(length)
        var done = 0
        while (done < length) {
            val n = Os.pread(fd, out, done, length - done, position + done)
            if (n <= 0) throw java.io.EOFException("MP4 ends at ${position + done}")
            done += n
        }
        return out
    }

    override fun write(position: Long, data: ByteArray) {
        var done = 0
        while (done < data.size) {
            done += Os.pwrite(fd, data, done, data.size - done, position + done)
        }
    }
}

/** Presentation timing of the video track, as the MP4 stores it. */
class VideoTiming(
    val width: Int,
    val height: Int,
    val timescale: Long,
    /** Each frame's presentation time in display order, from the first frame, in [timescale] ticks. */
    val times: LongArray,
    /** Each frame's duration in [timescale] ticks (the next frame's time minus its own). */
    val durations: LongArray,
) {
    val frames: Int get() = times.size
    fun timeUs(i: Int): Double = times[i] * 1e6 / timescale
    val durationUs: Double get() = (times.last() + durations.last()) * 1e6 / timescale
}

/**
 * Adds a Gyroflow motion track to a finished MP4 without rewriting it: the new index (`moov`, the
 * old one plus a metadata track) and the track's data are appended, then the old index is
 * relabelled `free`. Every existing sample keeps its offset, so nothing else moves.
 *
 * The track follows Gyroflow's protobuf format: handler `meta`, sample entry `gyrf`, one `Main`
 * message per video frame with the video frame's duration, the first one with the header.
 */
object GyroflowMp4 {

    private class Box(val type: String, val start: Long, val size: Long, val header: Int) {
        val body: Long get() = start + header
        val end: Long get() = start + size
    }

    private class Moov(val box: Box, val bytes: ByteArray)

    /** The video track's frame size and timing, or null when the file isn't an MP4 this can edit. */
    fun videoTiming(file: RandomFile): VideoTiming? {
        val moov = readMoov(file) ?: return null
        return videoTiming(moov.bytes)
    }

    /** Appends the track; returns false (and leaves the file as it was) when the MP4 can't be edited. */
    fun addTrack(file: RandomFile, samples: List<ByteArray>, timing: VideoTiming): Boolean {
        if (samples.size != timing.frames || samples.isEmpty()) return false
        val moov = readMoov(file) ?: return false
        val m = moov.bytes
        val mvhd = children(m, 8, m.size).firstOrNull { it.type == "mvhd" } ?: return false
        val mvhdBody = mvhd.body.toInt()
        val version = m[mvhdBody].toInt()
        val movieScale = u32(m, mvhdBody + if (version == 1) 20 else 12)
        val nextIdAt = mvhdBody + if (version == 1) 108 else 96
        val trackId = u32(m, nextIdAt).toInt().coerceAtLeast(1)

        val mediaDuration = timing.times.last() + timing.durations.last()
        val movieDuration = mediaDuration * movieScale / timing.timescale
        val payloadSize = samples.sumOf { it.size.toLong() }
        fun trak(offset: Long) = trak(trackId, timing, samples.map { it.size }, offset, movieDuration, mediaDuration)

        // The new index: the old one's contents with the next track ID moved on, plus the track.
        val patched = m.copyOfRange(8, m.size).also { putU32(it, nextIdAt - 8, (trackId + 1).toLong()) }
        val newMoovSize = 8L + patched.size + trak(0).size
        val end = file.size
        val payloadAt = end + newMoovSize + 16
        val newMoov = box("moov", patched + trak(payloadAt))
        check(newMoov.size.toLong() == newMoovSize)
        val mdatHeader = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
            .putInt(1).put("mdat".toByteArray(Charsets.US_ASCII)).putLong(16 + payloadSize).array()

        file.write(end, newMoov)
        file.write(end + newMoov.size, mdatHeader)
        var at = end + newMoov.size + 16
        for (s in samples) {
            file.write(at, s)
            at += s.size
        }
        // Only now: until here the old index is the one a player reads.
        file.write(moov.box.start + 4, "free".toByteArray(Charsets.US_ASCII))
        return true
    }

    private fun readMoov(file: RandomFile): Moov? {
        val size = file.size
        var at = 0L
        var moov: Box? = null
        while (at + 8 <= size) {
            val head = file.read(at, minOf(16L, size - at).toInt())
            var boxSize = u32(head, 0)
            val type = String(head, 4, 4, Charsets.US_ASCII)
            var header = 8
            if (boxSize == 1L) {
                if (head.size < 16) return null
                boxSize = ByteBuffer.wrap(head, 8, 8).order(ByteOrder.BIG_ENDIAN).long
                header = 16
            }
            // A box running to the end of the file: one still being written, not something to append after.
            if (boxSize == 0L || boxSize < header || at + boxSize > size) return null
            if (type == "moov") {
                if (moov != null) return null
                moov = Box(type, at, boxSize, header)
            }
            at += boxSize
        }
        val b = moov ?: return null
        if (b.size > MAX_MOOV) return null
        val bytes = file.read(b.start, b.size.toInt())
        // Read with an 8-byte header, whatever the file's: every offset below counts from it.
        return Moov(b, if (b.header == 8) bytes else box("moov", bytes.copyOfRange(b.header, bytes.size)))
    }

    private fun videoTiming(moov: ByteArray): VideoTiming? {
        val trak = children(moov, 8, moov.size).filter { it.type == "trak" }.firstOrNull { t ->
            val hdlr = path(moov, t, "mdia", "hdlr") ?: return@firstOrNull false
            String(moov, hdlr.body.toInt() + 8, 4, Charsets.US_ASCII) == "vide"
        } ?: return null
        val mdhd = path(moov, trak, "mdia", "mdhd") ?: return null
        val mb = mdhd.body.toInt()
        val timescale = u32(moov, mb + if (moov[mb].toInt() == 1) 20 else 12)
        val stbl = path(moov, trak, "mdia", "minf", "stbl") ?: return null
        val boxes = children(moov, stbl.body.toInt(), stbl.end.toInt())
        val stsd = boxes.firstOrNull { it.type == "stsd" } ?: return null
        val entry = stsd.body.toInt() + 8
        val width = u16(moov, entry + 32)
        val height = u16(moov, entry + 34)
        val stts = boxes.firstOrNull { it.type == "stts" } ?: return null
        val deltas = ArrayList<Long>()
        run {
            val b = stts.body.toInt()
            val n = u32(moov, b + 4).toInt()
            for (i in 0 until n) {
                val count = u32(moov, b + 8 + i * 8)
                val delta = u32(moov, b + 12 + i * 8)
                for (k in 0 until count) deltas += delta
            }
        }
        if (deltas.isEmpty() || timescale <= 0) return null
        val decode = LongArray(deltas.size)
        for (i in 1 until deltas.size) decode[i] = decode[i - 1] + deltas[i - 1]
        val ctts = boxes.firstOrNull { it.type == "ctts" }
        val presentation = decode.copyOf()
        if (ctts != null) {
            val b = ctts.body.toInt()
            val n = u32(moov, b + 4).toInt()
            var i = 0
            for (e in 0 until n) {
                val count = u32(moov, b + 8 + e * 8)
                val offset = ByteBuffer.wrap(moov, b + 12 + e * 8, 4).order(ByteOrder.BIG_ENDIAN).int.toLong()
                for (k in 0 until count) if (i < presentation.size) presentation[i++] += offset
            }
        }
        presentation.sort()
        val first = presentation.first()
        val times = LongArray(presentation.size) { presentation[it] - first }
        val durations = LongArray(times.size) { i -> if (i + 1 < times.size) times[i + 1] - times[i] else deltas.last() }
        return VideoTiming(width, height, timescale, times, durations)
    }

    private fun trak(id: Int, timing: VideoTiming, sizes: List<Int>, offset: Long, movieDuration: Long, mediaDuration: Long): ByteArray {
        val identity = intArrayOf(0x00010000, 0, 0, 0, 0x00010000, 0, 0, 0, 0x40000000)
        val tkhd = fullBox("tkhd", 1, 1, buf(92) {
            putLong(0); putLong(0); putInt(id); putInt(0); putLong(movieDuration)
            putLong(0); putShort(0); putShort(0); putShort(0); putShort(0)
            identity.forEach { putInt(it) }
            putInt(0); putInt(0)
        })
        val mdhd = fullBox("mdhd", 1, 0, buf(32) {
            putLong(0); putLong(0); putInt(timing.timescale.toInt()); putLong(mediaDuration); putShort(0x55C4); putShort(0)
        })
        val name = "${GyroflowProto.MAGIC}\u0000".toByteArray(Charsets.US_ASCII)
        val hdlr = fullBox("hdlr", 0, 0, buf(20 + name.size) {
            putInt(0); put("meta".toByteArray(Charsets.US_ASCII)); putInt(0); putInt(0); putInt(0); put(name)
        })
        val dinf = box("dinf", fullBox("dref", 0, 0, buf(4) { putInt(1) } + fullBox("url ", 0, 1, ByteArray(0))))
        val stsd = fullBox("stsd", 0, 0, buf(4) { putInt(1) } + box("gyrf", buf(8) { putInt(0); putShort(0); putShort(1) }))
        // Same durations as the video's frames, run-length encoded.
        val runs = ArrayList<Pair<Int, Long>>()
        for (d in timing.durations) {
            if (runs.isNotEmpty() && runs.last().second == d) runs[runs.size - 1] = runs.last().first + 1 to d else runs += 1 to d
        }
        val stts = fullBox("stts", 0, 0, buf(4 + runs.size * 8) { putInt(runs.size); runs.forEach { putInt(it.first); putInt(it.second.toInt()) } })
        val stsc = fullBox("stsc", 0, 0, buf(16) { putInt(1); putInt(1); putInt(sizes.size); putInt(1) })
        val stsz = fullBox("stsz", 0, 0, buf(8 + sizes.size * 4) { putInt(0); putInt(sizes.size); sizes.forEach { putInt(it) } })
        val co64 = fullBox("co64", 0, 0, buf(12) { putInt(1); putLong(offset) })
        val stbl = box("stbl", stsd + stts + stsc + stsz + co64)
        val minf = box("minf", fullBox("nmhd", 0, 0, ByteArray(0)) + dinf + stbl)
        return box("trak", tkhd + box("mdia", mdhd + hdlr + minf))
    }

    // region boxes

    private fun children(b: ByteArray, from: Int, to: Int): List<Box> {
        val out = ArrayList<Box>()
        var at = from
        while (at + 8 <= to) {
            var size = u32(b, at)
            var header = 8
            if (size == 1L) {
                size = ByteBuffer.wrap(b, at + 8, 8).order(ByteOrder.BIG_ENDIAN).long
                header = 16
            } else if (size == 0L) {
                size = (to - at).toLong()
            }
            if (size < header || at + size > to) break
            out += Box(String(b, at + 4, 4, Charsets.US_ASCII), at.toLong(), size, header)
            at += size.toInt()
        }
        return out
    }

    private fun path(b: ByteArray, from: Box, vararg types: String): Box? {
        var current = from
        for (t in types) current = children(b, current.body.toInt(), current.end.toInt()).firstOrNull { it.type == t } ?: return null
        return current
    }

    private fun box(type: String, content: ByteArray): ByteArray =
        buf(8) { putInt(8 + content.size); put(type.toByteArray(Charsets.US_ASCII)) } + content

    private fun fullBox(type: String, version: Int, flags: Int, content: ByteArray): ByteArray =
        box(type, buf(4) { putInt((version shl 24) or flags) } + content)

    private inline fun buf(size: Int, fill: ByteBuffer.() -> Unit): ByteArray =
        ByteBuffer.allocate(size).order(ByteOrder.BIG_ENDIAN).apply(fill).array()

    private fun u32(b: ByteArray, at: Int): Long = ByteBuffer.wrap(b, at, 4).order(ByteOrder.BIG_ENDIAN).int.toLong() and 0xFFFFFFFFL
    private fun u16(b: ByteArray, at: Int): Int = ByteBuffer.wrap(b, at, 2).order(ByteOrder.BIG_ENDIAN).short.toInt() and 0xFFFF
    private fun putU32(b: ByteArray, at: Int, v: Long) {
        ByteBuffer.wrap(b, at, 4).order(ByteOrder.BIG_ENDIAN).putInt(v.toInt())
    }

    // endregion

    private const val MAX_MOOV = 64L shl 20
}

/** One frame's capture result, its timestamp on the IMU clock (elapsedRealtimeNanos). */
data class FrameRecord(
    val timestampNs: Long,
    val exposureNs: Long,
    val skewNs: Long,
    val zoom: Float,
    val focalMm: Float?,
    val iso: Int?,
    /** The camera reported optical stabilisation on for this frame; null when it does not say. */
    val ois: Boolean? = null,
)

/** Timestamped 3-axis samples (Android sensor units: rad/s, m/s²). */
class MotionSeries {
    var size = 0
        private set
    var t = LongArray(1024)
        private set
    var v = FloatArray(3 * 1024)
        private set

    fun add(timestampNs: Long, x: Float, y: Float, z: Float) {
        if (size == t.size) {
            t = t.copyOf(size * 2)
            v = v.copyOf(size * 6)
        }
        t[size] = timestampNs
        v[3 * size] = x; v[3 * size + 1] = y; v[3 * size + 2] = z
        size++
    }

    /** Linear interpolation at [ts]; the nearest end outside the series. */
    fun at(ts: Long, out: FloatArray) {
        if (size == 0) { out.fill(0f); return }
        var hi = java.util.Arrays.binarySearch(t, 0, size, ts)
        if (hi >= 0) { for (k in 0..2) out[k] = v[3 * hi + k]; return }
        hi = -hi - 1
        if (hi <= 0) { for (k in 0..2) out[k] = v[k]; return }
        if (hi >= size) { for (k in 0..2) out[k] = v[3 * (size - 1) + k]; return }
        val lo = hi - 1
        val f = (ts - t[lo]).toFloat() / (t[hi] - t[lo]).toFloat()
        for (k in 0..2) out[k] = v[3 * lo + k] + f * (v[3 * hi + k] - v[3 * lo + k])
    }
}

/** What doesn't change during a recording: the camera, its sensor geometry and the clip. */
data class GyroflowCamera(
    val brand: String,
    val model: String,
    val lensModel: String,
    val pixelArrayWidth: Int,
    val pixelArrayHeight: Int,
    val activeWidth: Int,
    val activeHeight: Int,
    val physicalWidthMm: Float,
    val physicalHeightMm: Float,
    val sensorOrientation: Int,
    val front: Boolean,
    val nominalFps: Int,
    val rotationDegrees: Int,
)

/**
 * Turns a recording's capture results and motion samples into Gyroflow's per-frame messages,
 * matched to the video's frames by their timestamps: the encoder keeps the camera's timestamps,
 * so frame i of the file is the capture whose timestamp is the first one's plus the file's time
 * of frame i.
 */
object GyroflowCapture {

    private const val MATCH_TOLERANCE_NS = 1_500_000L
    private const val MOTION_MARGIN_NS = 500_000_000L

    fun messages(
        timing: VideoTiming,
        frames: List<FrameRecord>,
        gyro: MotionSeries,
        accel: MotionSeries,
        camera: GyroflowCamera,
        ois: MotionSeries? = null,
    ): List<ByteArray>? {
        if (frames.isEmpty() || gyro.size < 2) return null
        val sorted = frames.sortedBy { it.timestampNs }
        val lensShifts = ois ?: estimatedOis(sorted, gyro, camera)
        val ts = LongArray(sorted.size) { sorted[it].timestampNs }
        val base = matchFirst(ts, timing) ?: return null
        val n = timing.frames
        val starts = LongArray(n) { base + (timing.timeUs(it) * 1000.0).roundToLong() }

        // Rows of the sensor the video uses: its aspect ratio and the zoom crop it.
        val aspect = timing.width.toFloat() / timing.height
        val sensorAspect = camera.activeWidth.toFloat() / camera.activeHeight
        val pitchMm = camera.physicalWidthMm / camera.pixelArrayWidth
        val pitchNm = (pitchMm * 1e6f).toInt()
        val pitchYNm = (camera.physicalHeightMm / camera.pixelArrayHeight * 1e6f).toInt()

        val accelNow = FloatArray(3)
        val out = ArrayList<ByteArray>(n)
        var g = java.util.Arrays.binarySearch(gyro.t, 0, gyro.size, starts[0] - MOTION_MARGIN_NS).let { if (it < 0) -it - 1 else it }
        var o = lensShifts?.let { series -> java.util.Arrays.binarySearch(series.t, 0, series.size, starts[0] - MOTION_MARGIN_NS).let { if (it < 0) -it - 1 else it } } ?: 0
        // Android reports OIS shifts in active-array pixels; Gyroflow wants nanometres on the sensor.
        val activePitchNm = camera.physicalWidthMm / camera.pixelArrayWidth * 1e6f
        var readoutUs = 0.0
        for (i in 0 until n) {
            val rec = nearest(sorted, ts, starts[i])
            val zoom = rec.zoom.coerceAtLeast(1f)
            val (usedW, usedH) = if (aspect >= sensorAspect) {
                camera.activeWidth / zoom to camera.activeWidth / aspect / zoom
            } else {
                camera.activeHeight * aspect / zoom to camera.activeHeight / zoom
            }
            val visible = (usedH / camera.activeHeight).coerceIn(0f, 1f)
            // Android stamps the start of the first row's exposure; Gyroflow wants each visible row's readout.
            val startNs = starts[i] + rec.exposureNs + rec.skewNs * (1f - visible) / 2f
            val endNs = startNs + rec.skewNs * visible
            if (i == 0) readoutUs = (endNs - startNs) / 1000.0
            val intrinsics = rec.focalMm?.let { f ->
                val fx = f / (usedW * pitchMm) * timing.width
                floatArrayOf(fx, 0f, timing.width / 2f, 0f, fx, timing.height / 2f, 0f, 0f, 1f)
            }
            val until = if (i + 1 < n) starts[i + 1] else starts[i] + MOTION_MARGIN_NS
            val imu = ArrayList<GyroflowImu>()
            while (g < gyro.size && gyro.t[g] < until) {
                val t = gyro.t[g]
                accel.at(t, accelNow)
                imu += GyroflowImu(
                    t / 1000.0,
                    Math.toDegrees(gyro.v[3 * g].toDouble()).toFloat(),
                    Math.toDegrees(gyro.v[3 * g + 1].toDouble()).toFloat(),
                    Math.toDegrees(gyro.v[3 * g + 2].toDouble()).toFloat(),
                    accelNow[0], accelNow[1], accelNow[2],
                )
                g++
            }
            val shifts = ArrayList<GyroflowOis>()
            if (lensShifts != null) {
                while (o < lensShifts.size && lensShifts.t[o] < until) {
                    // A shift of the optical centre moves the image content the same way.
                    shifts += GyroflowOis(lensShifts.t[o] / 1000.0, lensShifts.v[3 * o] * activePitchNm, lensShifts.v[3 * o + 1] * activePitchNm)
                    o++
                }
            }
            val crop = floatArrayOf((camera.activeWidth - usedW) / 2f, (camera.activeHeight - usedH) / 2f, usedW, usedH)
            val frame = GyroflowFrame(i + 1, startNs / 1000.0, endNs / 1000.0, rec.exposureNs / 1000.0, rec.iso, intrinsics, rec.focalMm, imu, crop, shifts)
            val header = if (i == 0) {
                val span = (gyro.t[gyro.size - 1] - gyro.t[0]).coerceAtLeast(1)
                GyroflowHeader(
                    brand = camera.brand,
                    model = camera.model,
                    lensModel = camera.lensModel,
                    pixelPitchXnm = pitchNm,
                    pixelPitchYnm = pitchYNm,
                    sensorWidth = camera.pixelArrayWidth,
                    sensorHeight = camera.pixelArrayHeight,
                    cropFactor = 43.27f / kotlin.math.hypot(camera.physicalWidthMm, camera.physicalHeightMm),
                    imuOrientation = GyroflowProto.imuOrientation(camera.sensorOrientation, camera.front),
                    frameWidth = timing.width,
                    frameHeight = timing.height,
                    durationUs = timing.durationUs,
                    recordFps = camera.nominalFps.toFloat(),
                    fileFps = (n / (timing.durationUs / 1e6)).toFloat(),
                    rotationDegrees = camera.rotationDegrees,
                    imuSampleRate = ((gyro.size - 1) * 1e9 / span).roundToLong().toInt(),
                    readoutUs = readoutUs,
                )
            } else null
            out += GyroflowProto.message(frame, header)
        }
        return out
    }

    /**
     * When the OIS stayed on (as most frames report it) but the camera gave no lens positions,
     * the shifts it made, estimated from the gyroscope ([OisEstimate]); null otherwise. Back
     * cameras only: front ones rarely have OIS.
     */
    internal fun estimatedOis(frames: List<FrameRecord>, gyro: MotionSeries, camera: GyroflowCamera): MotionSeries? {
        if (camera.front) return null
        val on = frames.count { it.ois == true }
        if (on * 2 <= frames.size) return null
        val focal = frames.firstNotNullOfOrNull { it.focalMm } ?: return null
        return OisEstimate.shifts(gyro, focal, camera.physicalWidthMm / camera.pixelArrayWidth, camera.sensorOrientation, front = false)
    }

    /**
     * The capture timestamp of the file's first frame: the one from which the file's next frame
     * times land on captures. Null when no capture lines up (the encoder retimed the frames).
     */
    internal fun matchFirst(ts: LongArray, timing: VideoTiming): Long? {
        val checks = minOf(timing.frames, 30)
        var best: Long? = null
        var bestScore = 0
        for (k in 0 until minOf(ts.size, 90)) {
            val base = ts[k]
            var score = 0
            for (j in 0 until checks) {
                val target = base + (timing.timeUs(j) * 1000.0).roundToLong()
                val idx = java.util.Arrays.binarySearch(ts, target).let { if (it < 0) -it - 1 else it }
                val d = listOfNotNull(ts.getOrNull(idx), ts.getOrNull(idx - 1)).minOf { abs(it - target) }
                if (d <= MATCH_TOLERANCE_NS) score++
            }
            if (score > bestScore) {
                bestScore = score
                best = base
            }
        }
        return best.takeIf { bestScore >= max(1, checks * 8 / 10) }
    }

    private fun nearest(sorted: List<FrameRecord>, ts: LongArray, t: Long): FrameRecord {
        val idx = java.util.Arrays.binarySearch(ts, t).let { if (it < 0) -it - 1 else it }
        val a = sorted.getOrNull(idx)
        val b = sorted.getOrNull(idx - 1)
        return when {
            a == null -> b!!
            b == null -> a
            abs(a.timestampNs - t) <= abs(b.timestampNs - t) -> a
            else -> b
        }
    }
}
