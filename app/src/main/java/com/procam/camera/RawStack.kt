package com.procam.camera

import java.io.OutputStream
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Multi-frame RAW noise reduction, the way phone cameras get clean pictures from small sensors:
 * several RAW frames of the same exposure are aligned on the first one and averaged. Noise falls
 * with the square root of the frame count (4 frames: half the noise, one stop).
 *
 * Alignment is a global shift, found coarse-to-fine on a small luma pyramid, rounded to whole
 * 2 x 2 Bayer tiles so colours never mix. Merging is robust: a sample that differs from the
 * reference by more than the expected noise (something moved, or the shift is off at the edges
 * because the hand also rotated) is left out, so the stack never ghosts; that pixel simply keeps
 * fewer frames.
 *
 * Pure Kotlin on 16-bit samples, so it is tested off the phone.
 */
class RawStack(
    val width: Int,
    val height: Int,
    /** Black level for each position of the 2 x 2 tile, row-major. */
    private val black: DoubleArray,
    private val white: Int,
    /**
     * Noise model per tile position, normalised as Camera2's SENSOR_NOISE_PROFILE: variance =
     * S * x + O for a signal x in 0..1 above black. Null: estimated from the second frame.
     */
    private val noise: Array<DoubleArray>?,
) {
    private val size = width * height
    private val ref = ShortArray(size)
    private val sum = IntArray(size)
    private val count = ByteArray(size)
    /** Reused buffer for incoming frames. */
    val scratch = ShortArray(size)
    private lateinit var refPyramid: List<Level>
    /** Largest accepted difference, per tile position and reference value. */
    private var thresholds: Array<IntArray>? = null

    /** Frames merged so far, the reference included. */
    var frames = 0
        private set

    /** The shifts (in sensor pixels) of the frames added after the reference. */
    val shifts = mutableListOf<Pair<Int, Int>>()

    init {
        require(width % 2 == 0 && height % 2 == 0) { "Bayer frames have even sizes" }
        require(black.size == 4) { "Four black levels" }
    }

    /** Sets the first frame, from [scratch] filled by [fill]. */
    fun setReference(fill: (ShortArray) -> Unit) {
        fill(ref)
        for (i in 0 until size) {
            sum[i] = ref[i].toInt() and 0xFFFF
            count[i] = 1
        }
        refPyramid = pyramid(ref)
        noise?.let { thresholds = thresholdsFromModel(it) }
        frames = 1
    }

    /** Aligns and merges one more frame, written into [scratch] by [fill]. */
    fun add(fill: (ShortArray) -> Unit) {
        check(frames > 0) { "Set the reference first" }
        fill(scratch)
        val (dqx, dqy) = align(pyramid(scratch))
        val dx = dqx * 2
        val dy = dqy * 2
        shifts += dx to dy
        val t = thresholds ?: thresholdsFromFrame(scratch, dx, dy).also { thresholds = it }
        for (y in 0 until height) {
            val sy = y + dy
            if (sy < 0 || sy >= height) continue
            val row = y * width
            val srow = sy * width
            val yPos = (y and 1) shl 1
            val x0 = maxOf(0, -dx)
            val x1 = minOf(width, width - dx)
            for (x in x0 until x1) {
                val i = row + x
                val r = ref[i].toInt() and 0xFFFF
                val v = scratch[srow + x + dx].toInt() and 0xFFFF
                val limit = t[yPos or (x and 1)][if (r > white) white else r]
                if (abs(v - r) <= limit) {
                    sum[i] += v
                    count[i] = (count[i] + 1).toByte()
                }
            }
        }
        frames++
    }

    /** Average number of frames merged per pixel (equals [frames] when nothing was rejected). */
    fun meanCount(): Double {
        var total = 0L
        for (c in count) total += c
        return total.toDouble() / size
    }

    /** Averaged sample at [i], times [scale], rounded. */
    fun value(i: Int, scale: Int = 1): Int {
        val c = count[i].toInt()
        return ((sum[i].toLong() * scale * 2 + c) / (2L * c)).toInt()
    }

    /**
     * Writes the averaged frame as little-endian 16-bit samples, multiplied by [scale] (averaging
     * gives finer than whole values: a scale of 4 keeps two more bits). Returns the largest sample.
     */
    fun write(out: OutputStream, scale: Int): Int {
        val row = ByteArray(width * 2)
        var max = 0
        for (y in 0 until height) {
            var o = 0
            val base = y * width
            for (x in 0 until width) {
                val v = value(base + x, scale).coerceAtMost(65535)
                if (v > max) max = v
                row[o++] = v.toByte()
                row[o++] = (v shr 8).toByte()
            }
            out.write(row)
        }
        return max
    }

    // region alignment

    /** One pyramid level: luma of 2 x 2 Bayer tiles, then halved again per level. */
    private class Level(val w: Int, val h: Int, val px: FloatArray)

    private fun pyramid(raw: ShortArray): List<Level> {
        val w0 = width / 2
        val h0 = height / 2
        val l0 = FloatArray(w0 * h0)
        for (y in 0 until h0) {
            val r0 = 2 * y * width
            val r1 = r0 + width
            for (x in 0 until w0) {
                val c = 2 * x
                l0[y * w0 + x] = ((raw[r0 + c].toInt() and 0xFFFF) + (raw[r0 + c + 1].toInt() and 0xFFFF) +
                    (raw[r1 + c].toInt() and 0xFFFF) + (raw[r1 + c + 1].toInt() and 0xFFFF)) * 0.25f
            }
        }
        val levels = mutableListOf(Level(w0, h0, l0))
        while (levels.size < LEVELS) {
            val p = levels.last()
            val w = p.w / 2
            val h = p.h / 2
            if (w < 16 || h < 16) break
            val px = FloatArray(w * h)
            for (y in 0 until h) for (x in 0 until w) {
                val i = 2 * y * p.w + 2 * x
                px[y * w + x] = (p.px[i] + p.px[i + 1] + p.px[i + p.w] + p.px[i + p.w + 1]) * 0.25f
            }
            levels += Level(w, h, px)
        }
        return levels
    }

    /** Shift of [frame] against the reference, in tiles: frame(x + dx, y + dy) ~ ref(x, y). */
    private fun align(frame: List<Level>): Pair<Int, Int> {
        var dx = 0
        var dy = 0
        for (l in frame.indices.reversed()) {
            if (l < frame.lastIndex) {
                dx *= 2
                dy *= 2
            }
            val radius = if (l == frame.lastIndex) COARSE_RADIUS else 1
            val best = search(refPyramid[l], frame[l], dx, dy, radius, step = if (l == 0) 2 else 1)
            dx = best.first
            dy = best.second
        }
        return dx to dy
    }

    private fun search(ref: Level, frame: Level, cx: Int, cy: Int, radius: Int, step: Int): Pair<Int, Int> {
        var best = cx to cy
        var bestCost = Double.MAX_VALUE
        // Compare only the middle of the frame, so every candidate sees the same pixels.
        val margin = maxOf(abs(cx), abs(cy)) + radius + 2
        val x0 = maxOf(margin, ref.w / 10)
        val x1 = minOf(ref.w - margin, ref.w - ref.w / 10)
        val y0 = maxOf(margin, ref.h / 10)
        val y1 = minOf(ref.h - margin, ref.h - ref.h / 10)
        if (x1 <= x0 || y1 <= y0) return best
        for (dy in cy - radius..cy + radius) for (dx in cx - radius..cx + radius) {
            var cost = 0.0
            var y = y0
            while (y < y1) {
                val r = y * ref.w
                val f = (y + dy) * frame.w + dx
                var x = x0
                while (x < x1) {
                    cost += abs(ref.px[r + x] - frame.px[f + x])
                    x += step
                }
                y += step
            }
            // Prefer the smaller shift on ties (a flat scene).
            if (cost < bestCost - 1e-6 || (abs(cost - bestCost) <= 1e-6 && abs(dx) + abs(dy) < abs(best.first) + abs(best.second))) {
                bestCost = cost
                best = dx to dy
            }
        }
        return best
    }

    // endregion

    // region noise

    /** Thresholds from the sensor's noise model: 3 standard deviations of a two-frame difference. */
    private fun thresholdsFromModel(model: Array<DoubleArray>): Array<IntArray> {
        val range = (white - black.average()).coerceAtLeast(1.0)
        return Array(4) { pos ->
            val (s, o) = model[pos].let { it[0] to it[1] }
            IntArray(white + 1) { r ->
                val signal = ((r - black[pos]) / range).coerceIn(0.0, 1.0)
                val sigma = sqrt((s * signal + o).coerceAtLeast(0.0)) * range
                (K_SIGMA * sqrt(2.0) * sigma).roundToInt().coerceAtLeast(MIN_THRESHOLD)
            }
        }
    }

    /**
     * Without a noise model: measures the noise from this frame against the reference (median
     * absolute difference, robust to what moved) and uses it at every level.
     */
    private fun thresholdsFromFrame(frame: ShortArray, dx: Int, dy: Int): Array<IntArray> {
        val diffs = IntArray(4096)
        var n = 0
        var y = height / 10 + (if (dy < 0) -dy else 0)
        while (y < height - height / 10 - maxOf(dy, 0) && n < diffs.size) {
            var x = width / 10 + (if (dx < 0) -dx else 0)
            while (x < width - width / 10 - maxOf(dx, 0) && n < diffs.size) {
                diffs[n++] = abs((frame[(y + dy) * width + x + dx].toInt() and 0xFFFF) - (ref[y * width + x].toInt() and 0xFFFF))
                x += maxOf(1, width / 64) or 1
            }
            y += maxOf(2, height / 64) and 1.inv()
        }
        val median = diffs.copyOf(n).sorted().let { if (it.isEmpty()) 0 else it[it.size / 2] }
        val limit = (1.4826 * median * K_SIGMA).roundToInt().coerceAtLeast(MIN_THRESHOLD)
        return Array(4) { IntArray(white + 1) { limit } }
    }

    // endregion

    companion object {
        private const val LEVELS = 4
        /** Coarse search at 1/16 scale: +-10 steps, +-160 sensor pixels of hand shake. */
        private const val COARSE_RADIUS = 10
        private const val K_SIGMA = 3.0
        private const val MIN_THRESHOLD = 2
    }
}
