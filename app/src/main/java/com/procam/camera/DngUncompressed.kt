package com.procam.camera

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Turns a DNG that Android's DngCreator compressed (some phones' builds store the image as
 * lossless JPEG) into an uncompressed one. Every tag DngCreator wrote is kept as it is (colour
 * calibration, lens shading and distortion opcodes, noise profile); only the image strip is
 * replaced, by the very samples the camera delivered.
 */
object DngUncompressed {

    /**
     * The start of the uncompressed file: everything before the image strip, with Compression set
     * to none and the strip's byte count updated. The caller then writes the [width] x [height]
     * 16-bit little-endian samples right after it. Null when there is nothing to do (the file is
     * already uncompressed) or when the file is laid out in a way this does not handle safely:
     * the caller then keeps the original, which holds the same data.
     */
    fun header(dng: ByteArray, width: Int, height: Int): ByteArray? = rewrite(dng, width, height, null)

    /**
     * The start of a DNG for merged night samples, from DngCreator's file of the reference frame
     * (compressed or not): the samples are [scale] times the sensor's, so the black and white
     * levels are too, and averaging [frames] frames divides the noise variance by that much.
     * Null when the file can't be rewritten safely.
     */
    fun mergedHeader(dng: ByteArray, width: Int, height: Int, scale: Int, frames: Double): ByteArray? =
        rewrite(dng, width, height, Levels(scale, frames))

    private class Levels(val scale: Int, val frames: Double)

    private fun rewrite(dng: ByteArray, width: Int, height: Int, levels: Levels?): ByteArray? {
        if (dng.size < 8 || dng[0] != 'I'.code.toByte() || dng[1] != 'I'.code.toByte()) return null
        val b = ByteBuffer.wrap(dng).order(ByteOrder.LITTLE_ENDIAN)
        if (b.getShort(2).toInt() != 42) return null
        val ifd = b.getInt(4)
        if (ifd < 8 || ifd > dng.size - 2) return null
        val n = b.getShort(ifd).toInt() and 0xFFFF
        val ifdEnd = ifd + 2 + n * 12 + 4
        if (n == 0 || ifdEnd > dng.size) return null
        // A second IFD (a thumbnail, say) is not moved: keep such files as they are.
        if (b.getInt(ifd + 2 + n * 12) != 0) return null

        val entries = (0 until n).associate { i ->
            val e = ifd + 2 + i * 12
            (b.getShort(e).toInt() and 0xFFFF) to e
        }
        fun single(tag: Int): Long? {
            val e = entries[tag] ?: return null
            if (b.getInt(e + 4) != 1) return null
            return when (b.getShort(e + 2).toInt() and 0xFFFF) {
                SHORT -> (b.getShort(e + 8).toInt() and 0xFFFF).toLong()
                LONG -> b.getInt(e + 8).toLong() and 0xFFFFFFFFL
                else -> null
            }
        }

        if (single(TAG_WIDTH) != width.toLong() || single(TAG_HEIGHT) != height.toLong()) return null
        if (single(TAG_BITS) != 16L) return null
        if ((single(TAG_SAMPLES) ?: 1L) != 1L) return null
        if (TAG_TILE_OFFSETS in entries || TAG_SUB_IFDS in entries) return null
        val compression = single(TAG_COMPRESSION) ?: return null
        if (compression == 1L && levels == null) return null
        val compressionEntry = entries.getValue(TAG_COMPRESSION)
        if ((b.getShort(compressionEntry + 2).toInt() and 0xFFFF) != SHORT) return null
        val stripStart = single(TAG_STRIP_OFFSETS) ?: return null
        single(TAG_STRIP_BYTES) ?: return null
        if (stripStart < ifdEnd || stripStart > dng.size) return null

        // Everything the IFD points to must lie before the strip, since the strip is replaced
        // and what follows it dropped.
        if (!dataBefore(b, entries.values, stripStart)) return null
        for (pointer in POINTER_TAGS) {
            val at = single(pointer) ?: continue
            if (!ifdBefore(b, at, stripStart)) return null
        }

        val header = dng.copyOf(stripStart.toInt())
        val h = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        h.putShort(compressionEntry + 8, 1)
        putLong(h, entries.getValue(TAG_STRIP_BYTES), width.toLong() * height * 2)
        entries[TAG_ROWS_PER_STRIP]?.let { putLong(h, it, height.toLong()) }
        if (levels != null && !scaleLevels(h, entries, levels)) return null
        return header
    }

    /** Multiplies BlackLevel and WhiteLevel by the scale and divides NoiseProfile by the frames. */
    private fun scaleLevels(h: ByteBuffer, entries: Map<Int, Int>, levels: Levels): Boolean {
        for (tag in intArrayOf(TAG_BLACK_LEVEL, TAG_WHITE_LEVEL)) {
            val e = entries[tag] ?: continue
            val type = h.getShort(e + 2).toInt() and 0xFFFF
            val count = h.getInt(e + 4)
            val size = typeSize(type) ?: return false
            val at = if (count * size <= 4) e + 8 else h.getInt(e + 8)
            for (i in 0 until count) {
                when (type) {
                    SHORT -> {
                        val v = (h.getShort(at + 2 * i).toInt() and 0xFFFF).toLong() * levels.scale
                        if (v > 65535) return false
                        h.putShort(at + 2 * i, v.toInt().toShort())
                    }
                    LONG -> h.putInt(at + 4 * i, ((h.getInt(at + 4 * i).toLong() and 0xFFFFFFFFL) * levels.scale).toInt())
                    RATIONAL -> {
                        val num = (h.getInt(at + 8 * i).toLong() and 0xFFFFFFFFL) * levels.scale
                        if (num > 0xFFFFFFFFL) return false
                        h.putInt(at + 8 * i, num.toInt())
                    }
                    else -> return false
                }
            }
        }
        entries[TAG_NOISE_PROFILE]?.let { e ->
            if ((h.getShort(e + 2).toInt() and 0xFFFF) != DOUBLE) return false
            val count = h.getInt(e + 4)
            val at = h.getInt(e + 8)
            for (i in 0 until count) h.putDouble(at + 8 * i, h.getDouble(at + 8 * i) / levels.frames.coerceAtLeast(1.0))
        }
        return true
    }

    /** True when every out-of-line value of these IFD entries ends before [limit]. */
    private fun dataBefore(b: ByteBuffer, entries: Collection<Int>, limit: Long): Boolean {
        for (e in entries) {
            val size = typeSize(b.getShort(e + 2).toInt() and 0xFFFF) ?: return false
            val bytes = (b.getInt(e + 4).toLong() and 0xFFFFFFFFL) * size
            if (bytes > 4) {
                val offset = b.getInt(e + 8).toLong() and 0xFFFFFFFFL
                if (offset + bytes > limit) return false
            }
        }
        return true
    }

    /** True when the IFD at [offset] (EXIF, GPS) and all its values end before [limit]. */
    private fun ifdBefore(b: ByteBuffer, offset: Long, limit: Long): Boolean {
        if (offset < 8 || offset + 2 > limit) return false
        val at = offset.toInt()
        val n = b.getShort(at).toInt() and 0xFFFF
        if (at + 2 + n * 12 + 4 > limit) return false
        return dataBefore(b, (0 until n).map { at + 2 + it * 12 }, limit)
    }

    /** Rewrites an entry as one LONG value (its four value bytes hold it inline). */
    private fun putLong(h: ByteBuffer, entry: Int, value: Long) {
        h.putShort(entry + 2, LONG.toShort())
        h.putInt(entry + 4, 1)
        h.putInt(entry + 8, value.toInt())
    }

    private fun typeSize(type: Int): Int? = when (type) {
        1, 2, 6, 7 -> 1
        3, 8 -> 2
        4, 9, 11, 13 -> 4
        5, 10, 12 -> 8
        else -> null
    }

    private const val SHORT = 3
    private const val LONG = 4
    private const val RATIONAL = 5
    private const val DOUBLE = 12
    private const val TAG_BLACK_LEVEL = 50714
    private const val TAG_WHITE_LEVEL = 50717
    private const val TAG_NOISE_PROFILE = 51041
    private const val TAG_WIDTH = 256
    private const val TAG_HEIGHT = 257
    private const val TAG_BITS = 258
    private const val TAG_COMPRESSION = 259
    private const val TAG_STRIP_OFFSETS = 273
    private const val TAG_SAMPLES = 277
    private const val TAG_ROWS_PER_STRIP = 278
    private const val TAG_STRIP_BYTES = 279
    private const val TAG_TILE_OFFSETS = 324
    private const val TAG_SUB_IFDS = 330
    /** EXIF and GPS IFD pointers. */
    private val POINTER_TAGS = intArrayOf(34665, 34853)
}
