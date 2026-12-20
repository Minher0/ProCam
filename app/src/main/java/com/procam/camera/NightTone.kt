package com.procam.camera

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Tone of the night JPEG, as a phone's night mode renders it: the merge has taken most of the
 * noise away, so the picture can be brightened, its shadows opened and its lights kept from
 * burning out, which a single frame could not stand.
 *
 * Local, edge-aware tone mapping on a coarse grid (about 64 cells across):
 * 1. The log-brightness of each cell, smoothed by a bilateral filter so that the gain map follows
 *    the edges of lights and buildings instead of making halos round them.
 * 2. A gain that brings the scene's key (its log-average) to [TARGET_KEY], a night key: lighter
 *    than the frame, still night. The more frames were merged, the more gain the noise allows.
 * 3. Shadows a further step up (their range compressed towards the key, at most [MAX_LIFT] stops),
 *    then a shoulder (Reinhard, white = the brightest lights) so the lights keep their detail.
 * 4. Each pixel takes its cell's gain, interpolated: local contrast and detail stay as they were.
 * Chroma follows the luma's gain (colours keep their saturation, a little more since night
 * pictures look washed out), softened first against chroma noise, and faded in the deepest
 * shadows where it is only noise.
 */
object NightTone {
    /** Scene key a night picture is brought to (linear, middle grey is 0.18). */
    const val TARGET_KEY = 0.1f
    /** Most gain, in any case: 2.6 stops. */
    const val MAX_GAIN = 6f
    /** Shadows' range towards the key: 1 keeps it, 0.7 opens them. */
    private const val SHADOW_SLOPE = 0.72f
    /** Most extra lift in the shadows, in stops. */
    private const val MAX_LIFT = 1f
    private const val SATURATION = 1.12f
    private const val GAMMA = 2.2f
    private const val EPS = 1e-4f
    /** Bilateral filter on the grid: radius (cells), spatial and range sigmas (cells, stops). */
    private const val RADIUS = 3
    private const val SIGMA_S = 2f
    private const val SIGMA_R = 1f
    /** Highlights start bending over at this luma (0..1). */
    private const val KNEE = 0.88f

    /** Most gain the noise of a [frames]-frame merge allows (noise falls with √frames). */
    fun maxGain(frames: Int): Float = min(MAX_GAIN, 1f + 1.25f * sqrt(frames.coerceAtLeast(1).toFloat()))

    /**
     * Tone-maps a merged picture held at [scale] times its 8-bit values ([y]: width x height,
     * [u], [v]: half size) and returns it as NV21 for the JPEG encoder.
     */
    fun nv21(width: Int, height: Int, y: ShortArray, u: ShortArray, v: ShortArray, scale: Int, frames: Int): ByteArray {
        val cw = width / 2
        val ch = height / 2
        val gain = gainGrid(width, height, y, scale, frames)
        val out = ByteArray(width * height + 2 * cw * ch)
        val toUnit = 1f / (255f * scale)

        // Luma: each pixel times its cell's gain (bilinear), with a soft shoulder at the top.
        // The ratio (after the shoulder) is kept per 2 x 2 block for the chroma.
        val ratio = FloatArray(cw * ch)
        parallelRows(ch) { j ->
            for (dy in 0..1) {
                val py = 2 * j + dy
                for (px in 0 until width) {
                    val g = gain.at(px, py)
                    val yin = (y[py * width + px].toInt() and 0xFFFF) * toUnit
                    val yout = shoulder(yin * g)
                    out[py * width + px] = (yout * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
                    if (px / 2 < cw) ratio[j * cw + px / 2] += if (yin > 1e-3f) yout / yin * 0.25f else g * 0.25f
                }
            }
        }

        // Chroma: softened (3 x 3 at half resolution, against colour blotches), then scaled with
        // the luma, a little more saturated, faded where the picture was nearly black.
        val us = soften(u, cw, ch)
        val vs = soften(v, cw, ch)
        val centre = 128f * scale
        var o = width * height
        for (j in 0 until ch) {
            for (i in 0 until cw) {
                val k = j * cw + i
                val yBlock = ((y[(2 * j) * width + 2 * i].toInt() and 0xFFFF) * toUnit)
                val fade = smoothstep(0.015f, 0.07f, yBlock)
                val f = ratio[k] * SATURATION * fade / scale
                out[o++] = (128f + (vs[k] - centre) * f + 0.5f).toInt().coerceIn(0, 255).toByte()
                out[o++] = (128f + (us[k] - centre) * f + 0.5f).toInt().coerceIn(0, 255).toByte()
            }
        }
        return out
    }

    /** The gain map: a coarse grid of luma multipliers (gamma-encoded), read bilinearly. */
    class GainGrid(val cell: Int, val gw: Int, val gh: Int, val values: FloatArray) {
        fun at(x: Int, y: Int): Float {
            val fx = ((x + 0.5f) / cell - 0.5f).coerceIn(0f, (gw - 1).toFloat())
            val fy = ((y + 0.5f) / cell - 0.5f).coerceIn(0f, (gh - 1).toFloat())
            val x0 = min(fx.toInt(), max(gw - 2, 0))
            val y0 = min(fy.toInt(), max(gh - 2, 0))
            val x1 = min(x0 + 1, gw - 1)
            val y1 = min(y0 + 1, gh - 1)
            val ax = fx - x0
            val ay = fy - y0
            val top = values[y0 * gw + x0] * (1 - ax) + values[y0 * gw + x1] * ax
            val bottom = values[y1 * gw + x0] * (1 - ax) + values[y1 * gw + x1] * ax
            return top * (1 - ay) + bottom * ay
        }
    }

    fun gainGrid(width: Int, height: Int, y: ShortArray, scale: Int, frames: Int): GainGrid {
        val cell = max(16, max(width, height) / 64)
        val gw = (width + cell - 1) / cell
        val gh = (height + cell - 1) / cell
        // Linear light of every luma level.
        val levels = 255 * scale + 1
        val linear = FloatArray(levels) { (it.toFloat() / (levels - 1)).pow(GAMMA) }

        // 1. Mean linear brightness per cell (every other pixel is plenty), in log2.
        val base = FloatArray(gw * gh)
        parallelRows(gh) { gy ->
            for (gx in 0 until gw) {
                var sum = 0f
                var n = 0
                val y0 = gy * cell
                val x0 = gx * cell
                var yy = y0
                while (yy < min(y0 + cell, height)) {
                    var xx = x0
                    while (xx < min(x0 + cell, width)) {
                        sum += linear[(y[yy * width + xx].toInt() and 0xFFFF).coerceAtMost(levels - 1)]
                        n++
                        xx += 2
                    }
                    yy += 2
                }
                base[gy * gw + gx] = log2(sum / max(n, 1) + EPS)
            }
        }
        val smooth = bilateral(base, gw, gh)

        // 2. Key and brightest lights of the scene.
        var keyLog = 0f
        for (b in smooth) keyLog += b
        keyLog /= smooth.size
        val sorted = smooth.copyOf().also { it.sort() }
        val hiLog = sorted[((sorted.size - 1) * 0.995f).toInt()]
        val gain = (TARGET_KEY / 2f.pow(keyLog)).coerceIn(1f, maxGain(frames))
        val gainLog = log2(gain)
        val k = log2(TARGET_KEY)
        val white = max(1f, 2f.pow(hiLog + gainLog))

        // 3. Per cell: gained, shadows opened, lights bent under the white; as a gamma-encoded multiplier.
        val values = FloatArray(gw * gh) { i ->
            val b = smooth[i]
            var e = b + gainLog
            if (e < k) e += min((k - e) * (1f - SHADOW_SLOPE), MAX_LIFT)
            val x = 2f.pow(e)
            val toned = x * (1f + x / (white * white)) / (1f + x)
            (toned / 2f.pow(b)).pow(1f / GAMMA)
        }
        return GainGrid(cell, gw, gh, values)
    }

    /** Edge-aware smoothing of the log-brightness grid. */
    private fun bilateral(src: FloatArray, w: Int, h: Int): FloatArray {
        val out = FloatArray(src.size)
        val spatial = FloatArray((2 * RADIUS + 1) * (2 * RADIUS + 1)) { i ->
            val dx = i % (2 * RADIUS + 1) - RADIUS
            val dy = i / (2 * RADIUS + 1) - RADIUS
            exp(-(dx * dx + dy * dy) / (2 * SIGMA_S * SIGMA_S))
        }
        for (y in 0 until h) for (x in 0 until w) {
            val c = src[y * w + x]
            var sum = 0f
            var weights = 0f
            for (dy in -RADIUS..RADIUS) {
                val yy = y + dy
                if (yy !in 0 until h) continue
                for (dx in -RADIUS..RADIUS) {
                    val xx = x + dx
                    if (xx !in 0 until w) continue
                    val v = src[yy * w + xx]
                    val d = v - c
                    val wgt = spatial[(dy + RADIUS) * (2 * RADIUS + 1) + dx + RADIUS] * exp(-(d * d) / (2 * SIGMA_R * SIGMA_R))
                    sum += v * wgt
                    weights += wgt
                }
            }
            out[y * w + x] = sum / weights
        }
        return out
    }

    /** 3 x 3 box average of a chroma plane (values as stored). */
    private fun soften(plane: ShortArray, w: Int, h: Int): FloatArray {
        val out = FloatArray(w * h)
        parallelRows(h) { y ->
            for (x in 0 until w) {
                var s = 0f
                var n = 0
                for (dy in -1..1) {
                    val yy = y + dy
                    if (yy !in 0 until h) continue
                    for (dx in -1..1) {
                        val xx = x + dx
                        if (xx !in 0 until w) continue
                        s += plane[yy * w + xx].toInt() and 0xFFFF
                        n++
                    }
                }
                out[y * w + x] = s / n
            }
        }
        return out
    }

    /** Identity below [KNEE], then an exponential shoulder that reaches 1 without a hard edge. */
    fun shoulder(v: Float): Float {
        if (v <= KNEE) return v
        val room = 1f - KNEE
        return KNEE + room * (1f - exp(-(v - KNEE) / room))
    }

    private fun smoothstep(a: Float, b: Float, x: Float): Float {
        val t = ((x - a) / (b - a)).coerceIn(0f, 1f)
        return t * t * (3 - 2 * t)
    }

    private fun log2(x: Float): Float = (ln(x.toDouble()) / LN2).toFloat()
    private val LN2 = ln(2.0)
}
