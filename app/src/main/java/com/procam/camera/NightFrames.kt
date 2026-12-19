package com.procam.camera

import android.media.Image
import java.nio.ByteOrder

/** Copies camera images into the arrays the night merge works on. */
object NightFrames {

    /** RAW_SENSOR: 16-bit samples, row padding dropped. */
    fun copyRaw(image: Image, out: ShortArray) {
        val plane = image.planes[0]
        val buffer = plane.buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val stride = plane.rowStride
        val w = image.width
        val shorts = buffer.asShortBuffer()
        if (stride == w * 2) {
            shorts.get(out, 0, w * image.height)
            return
        }
        for (y in 0 until image.height) {
            shorts.position(y * stride / 2)
            shorts.get(out, y * w, w)
        }
    }

    /** YUV_420_888: the luma and both chroma planes, whatever their strides. */
    fun copyYuv(image: Image, luma: ByteArray, cb: ByteArray, cr: ByteArray) {
        val w = image.width
        val h = image.height
        copyPlane(image.planes[0], w, h, luma)
        copyPlane(image.planes[1], w / 2, h / 2, cb)
        copyPlane(image.planes[2], w / 2, h / 2, cr)
    }

    private fun copyPlane(plane: Image.Plane, w: Int, h: Int, out: ByteArray) {
        val buffer = plane.buffer.duplicate()
        val stride = plane.rowStride
        val step = plane.pixelStride
        if (step == 1) {
            for (y in 0 until h) {
                buffer.position(y * stride)
                buffer.get(out, y * w, w)
            }
            return
        }
        val row = ByteArray(stride)
        for (y in 0 until h) {
            buffer.position(y * stride)
            val n = minOf(stride, buffer.remaining())
            buffer.get(row, 0, n)
            for (x in 0 until w) out[y * w + x] = row[x * step]
        }
    }
}
