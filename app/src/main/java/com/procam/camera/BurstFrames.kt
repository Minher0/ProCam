package com.procam.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.TotalCaptureResult
import android.media.Image
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A RAW frame copied out of the camera's buffer the moment it arrives, so the buffer goes back to
 * the camera at once and the next frames never wait for the storage. 16-bit samples, rows packed
 * ([width] * 2 bytes, the layout DngCreator.writeByteBuffer expects), outside the Java heap.
 */
class RawCopy(val width: Int, val height: Int, val pixels: ByteBuffer) {

    /** Writes the samples as they are; returns the largest one (as DngFromCamera.writePixels). */
    fun writePixels(out: OutputStream): Int {
        val src = pixels.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        src.rewind()
        val rowBytes = width * 2
        val row = ByteArray(rowBytes)
        var max = 0
        for (y in 0 until height) {
            src.get(row, 0, rowBytes)
            out.write(row)
            var x = 0
            while (x < rowBytes) {
                val v = (row[x].toInt() and 0xFF) or ((row[x + 1].toInt() and 0xFF) shl 8)
                if (v > max) max = v
                x += 2
            }
        }
        return max
    }

    companion object {
        fun of(image: Image): RawCopy {
            val plane = image.planes[0]
            require(plane.pixelStride == 2) { "Unexpected RAW pixel stride ${plane.pixelStride}" }
            val w = image.width
            val h = image.height
            val rowBytes = w * 2
            val stride = plane.rowStride
            val src = plane.buffer.duplicate()
            val dst = ByteBuffer.allocateDirect(rowBytes * h).order(ByteOrder.LITTLE_ENDIAN)
            if (stride == rowBytes) {
                src.rewind()
                src.limit(rowBytes * h)
                dst.put(src)
            } else {
                // Row padding dropped, row by row (a bulk copy of each row).
                for (y in 0 until h) {
                    src.limit(y * stride + rowBytes)
                    src.position(y * stride)
                    dst.put(src)
                }
            }
            dst.rewind()
            return RawCopy(w, h, dst)
        }
    }
}

/** One photo of a burst: its JPEG and/or RAW, already out of the camera's buffers. */
class BurstFrame(
    val jpeg: ByteArray?,
    val raw: RawCopy?,
    val result: TotalCaptureResult,
    val characteristics: CameraCharacteristics,
    val physicalCharacteristics: CameraCharacteristics?,
    /** Wall-clock time of the exposure, unique within the burst (it names the files). */
    val takenAt: Long,
    val rotation: Int,
)

/**
 * Puts each burst frame back together on the camera thread: its JPEG and RAW arrive by sensor
 * timestamp, its result by frame number and timestamp, and the camera may report a lost buffer or
 * a failed frame instead. A frame goes out ([emit] with a [Part.Done]) once it has its result and
 * every wanted image, or the report that the image won't come; [Part.Miss] when nothing usable is
 * left of it. [R] is the capture result type (TotalCaptureResult on a phone).
 */
class BurstAssembler<R : Any>(private val wantJpeg: Boolean, private val wantRaw: Boolean, private val emit: (Part<R>) -> Unit) {

    sealed interface Part<out R> {
        class Done<R>(val jpeg: ByteArray?, val raw: RawCopy?, val result: R, val timestamp: Long) : Part<R>
        data object Miss : Part<Nothing>
    }

    private class Partial<R> {
        var jpeg: ByteArray? = null
        var raw: RawCopy? = null
        var result: R? = null
        var frameNumber = -1L
        var jpegLost = false
        var rawLost = false
    }

    private val frames = HashMap<Long, Partial<R>>()
    private val timestamps = HashMap<Long, Long>()

    fun started(frameNumber: Long, timestamp: Long) {
        timestamps[frameNumber] = timestamp
    }

    fun jpeg(timestamp: Long, bytes: ByteArray?) {
        frames.getOrPut(timestamp) { Partial() }.let { if (bytes != null) it.jpeg = bytes else it.jpegLost = true }
        check(timestamp)
    }

    fun raw(timestamp: Long, copy: RawCopy?) {
        frames.getOrPut(timestamp) { Partial() }.let { if (copy != null) it.raw = copy else it.rawLost = true }
        check(timestamp)
    }

    fun result(frameNumber: Long, timestamp: Long?, result: R) {
        val ts = timestamp ?: timestamps[frameNumber] ?: return
        timestamps[frameNumber] = ts
        frames.getOrPut(ts) { Partial() }.let {
            it.result = result
            it.frameNumber = frameNumber
        }
        check(ts)
    }

    fun lost(frameNumber: Long, raw: Boolean) {
        val ts = timestamps[frameNumber] ?: return
        frames.getOrPut(ts) { Partial() }.let { if (raw) it.rawLost = true else it.jpegLost = true }
        check(ts)
    }

    fun failed(frameNumber: Long) {
        timestamps.remove(frameNumber)?.let { frames.remove(it) }
        emit(Part.Miss)
    }

    private fun check(ts: Long) {
        val p = frames[ts] ?: return
        val r = p.result ?: return
        if (wantJpeg && p.jpeg == null && !p.jpegLost) return
        if (wantRaw && p.raw == null && !p.rawLost) return
        frames.remove(ts)
        timestamps.remove(p.frameNumber)
        emit(if (p.jpeg == null && p.raw == null) Part.Miss else Part.Done(p.jpeg, p.raw, r, ts))
    }

    fun clear() {
        frames.clear()
        timestamps.clear()
    }
}
