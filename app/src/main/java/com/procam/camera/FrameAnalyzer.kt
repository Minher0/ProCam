package com.procam.camera

import kotlin.math.exp

/** Histogram and light-meter reading of one downscaled viewfinder frame. */
class FrameStats(
    val luma: FloatArray,
    val red: FloatArray,
    val green: FloatArray,
    val blue: FloatArray,
    /** Centre-weighted exposure offset from middle grey, in EV. */
    val evOffset: Float,
    /** Share of pixels at or near pure white (0..1). */
    val highlightClip: Float,
    /** Share of pixels at or near pure black (0..1). */
    val shadowClip: Float,
)

object FrameAnalyzer {
    const val BINS = 64

    private val linear = DoubleArray(256) { srgbToLinear(it / 255.0) }

    /** Analyzes ARGB pixels of a [width] x [height] frame. */
    fun analyze(pixels: IntArray, width: Int, height: Int): FrameStats {
        val l = FloatArray(BINS)
        val r = FloatArray(BINS)
        val g = FloatArray(BINS)
        val b = FloatArray(BINS)
        var weighted = 0.0
        var weights = 0.0
        var hi = 0
        var lo = 0
        val count = (width * height).coerceAtLeast(1)
        for (y in 0 until height) {
            val ny = (y + 0.5) / height - 0.5
            for (x in 0 until width) {
                val c = pixels[y * width + x]
                val cr = (c shr 16) and 0xFF
                val cg = (c shr 8) and 0xFF
                val cb = c and 0xFF
                val lin = 0.2126 * linear[cr] + 0.7152 * linear[cg] + 0.0722 * linear[cb]
                // Display luma for the histogram (what the eye judges), linear for the meter.
                val y8 = (0.2126 * cr + 0.7152 * cg + 0.0722 * cb).toInt().coerceIn(0, 255)
                l[y8 * BINS / 256]++
                r[cr * BINS / 256]++
                g[cg * BINS / 256]++
                b[cb * BINS / 256]++
                if (y8 >= 250) hi++
                if (y8 <= 5) lo++
                val nx = (x + 0.5) / width - 0.5
                val w = exp(-(nx * nx + ny * ny) / (2 * 0.3 * 0.3))
                weighted += lin * w
                weights += w
            }
        }
        normalize(l, r, g, b)
        return FrameStats(
            luma = l, red = r, green = g, blue = b,
            evOffset = evOffsetFromLinear(weighted / weights.coerceAtLeast(1e-9)).toFloat(),
            highlightClip = hi.toFloat() / count,
            shadowClip = lo.toFloat() / count,
        )
    }

    /** Scales all channels by one peak so their heights stay comparable; ignores spikes at the ends. */
    private fun normalize(vararg channels: FloatArray) {
        var peak = 1f
        for (ch in channels) for (i in 1 until BINS - 1) if (ch[i] > peak) peak = ch[i]
        for (ch in channels) for (i in 0 until BINS) ch[i] = (ch[i] / peak).coerceAtMost(1f)
    }
}
