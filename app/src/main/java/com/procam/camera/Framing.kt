package com.procam.camera

import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Framing assistant: finds the main subject of a viewfinder frame and proposes a better framing,
 * as the place to aim at and how much to zoom in.
 *
 * Everything runs on the phone, on a 60 x 80 copy of the preview, with no model to download:
 * - Saliency ("what stands out"): colour contrast against the frame's edges, which are most often
 *   background (sky, ground, wall), plus detail density, with a mild pull towards the centre where
 *   the photographer already points.
 * - Subject: the strongest connected region of that map.
 * - Framing: zoom so the subject fills about [FILL] of the picture, then place it in the centre
 *   (a subject near the centre, or a large one) or on the nearer vertical third, a little below the
 *   middle so it has room above it.
 */
object Framing {
    /** Grid the analysis runs on: portrait, as the viewfinder. */
    const val GRID_W = 60
    const val GRID_H = 80

    /** Share of the picture the subject's longer side fills after the zoom. */
    const val FILL = 0.6f
    /** Below this zoom factor, zooming is not worth it: the framing only moves. */
    const val MIN_ZOOM_STEP = 1.2f
    /** Where the subject's centre sits from the top of the new framing. */
    const val SUBJECT_Y = 0.56f
    /** Subjects this close to the centre (in frame widths) stay centred. */
    const val CENTRE_ZONE = 0.12f
    /** Without a zoom, moves below this (a fraction of the frame) are not worth asking for. */
    const val SMALL_MOVE = 0.1f
    /** Aim offsets below this are already on target (a fraction of the frame). */
    const val ON_TARGET = 0.04f

    enum class Rule { CENTRE, THIRDS }

    /** A rectangle in frame fractions (0..1, may reach outside the frame for a target to aim at). */
    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
        val centerX: Float get() = (left + right) / 2
        val centerY: Float get() = (top + bottom) / 2
    }

    /**
     * The proposed framing, in fractions of the analysed frame: [aimX], [aimY] is where the new
     * picture's centre is (0.5, 0.5 = where the phone points now), [zoom] the factor to zoom in by
     * from the current magnification, [target] the new picture's outline.
     */
    data class Plan(
        val subject: Box,
        val target: Box,
        val aimX: Float,
        val aimY: Float,
        val zoom: Float,
        val rule: Rule,
    ) {
        val zooms: Boolean get() = zoom > 1f
        /** The phone already points at the proposed framing. */
        val onTarget: Boolean get() = abs(aimX - 0.5f) < ON_TARGET && abs(aimY - 0.5f) < ON_TARGET
        /** Nothing worth changing: no zoom, and a move too small to matter. */
        val alreadyGood: Boolean get() = !zooms && abs(aimX - 0.5f) < SMALL_MOVE && abs(aimY - 0.5f) < SMALL_MOVE
    }

    /** Downscales ARGB pixels of a [width] x [height] frame to the analysis grid (block averages, 0..1). */
    fun grid(pixels: IntArray, width: Int, height: Int): Array<FloatArray> {
        val r = FloatArray(GRID_W * GRID_H)
        val g = FloatArray(GRID_W * GRID_H)
        val b = FloatArray(GRID_W * GRID_H)
        val n = FloatArray(GRID_W * GRID_H)
        for (y in 0 until height) {
            val gy = (y * GRID_H / height).coerceAtMost(GRID_H - 1)
            for (x in 0 until width) {
                val gx = (x * GRID_W / width).coerceAtMost(GRID_W - 1)
                val i = gy * GRID_W + gx
                val c = pixels[y * width + x]
                r[i] += ((c shr 16) and 0xFF) / 255f
                g[i] += ((c shr 8) and 0xFF) / 255f
                b[i] += (c and 0xFF) / 255f
                n[i]++
            }
        }
        for (i in n.indices) if (n[i] > 0f) {
            r[i] /= n[i]; g[i] /= n[i]; b[i] /= n[i]
        }
        return arrayOf(r, g, b)
    }

    /** Saliency of a grid frame (from [grid]), 0..1 per cell. */
    fun saliency(rgb: Array<FloatArray>): FloatArray {
        val size = GRID_W * GRID_H
        // Opponent colour space, roughly perceptual: lightness (weighted up) and two colour axes.
        val l = FloatArray(size)
        val a = FloatArray(size)
        val bb = FloatArray(size)
        for (i in 0 until size) {
            val r = rgb[0][i]; val g = rgb[1][i]; val b = rgb[2][i]
            l[i] = 0.2126f * r + 0.7152f * g + 0.0722f * b
            a[i] = r - g
            bb[i] = (r + g) / 2 - b
        }

        // Objects: centre-surround colour contrast at three sizes, a blob stands out from the ring
        // around it, while a long band (a skyline, a road) mostly does not.
        val objects = FloatArray(size)
        for ((c, s) in listOf(1 to 4, 2 to 8, 4 to 14)) {
            val lc = blur(l, c); val ac = blur(a, c); val bc = blur(bb, c)
            val ls = blur(l, s); val as2 = blur(a, s); val bs = blur(bb, s)
            val d = FloatArray(size) { i -> colourDistance(lc[i] - ls[i], ac[i] - as2[i], bc[i] - bs[i]) }
            normalize(d)
            for (i in 0 until size) objects[i] += d[i]
        }
        normalize(objects)

        // Background: the frame's edges, in short segments (a sky at the top, the ground at the
        // bottom, a wall on one side are each their own sample). What differs from all of them stands out.
        val ls = blur(l, 1); val asm = blur(a, 1); val bs = blur(bb, 1)
        val samples = ArrayList<FloatArray>()
        fun sample(x0: Int, y0: Int, x1: Int, y1: Int) {
            var sl = 0f; var sa = 0f; var sb = 0f; var n = 0
            for (y in y0 until y1) for (x in x0 until x1) {
                val i = y * GRID_W + x
                sl += ls[i]; sa += asm[i]; sb += bs[i]; n++
            }
            if (n > 0) samples += floatArrayOf(sl / n, sa / n, sb / n)
        }
        for (x in 0 until GRID_W step EDGE_SEGMENT) {
            sample(x, 0, min(x + EDGE_SEGMENT, GRID_W), EDGE_BAND)
            sample(x, GRID_H - EDGE_BAND, min(x + EDGE_SEGMENT, GRID_W), GRID_H)
        }
        for (y in 0 until GRID_H step EDGE_SEGMENT) {
            sample(0, y, EDGE_BAND, min(y + EDGE_SEGMENT, GRID_H))
            sample(GRID_W - EDGE_BAND, y, GRID_W, min(y + EDGE_SEGMENT, GRID_H))
        }
        val unlikeEdges = FloatArray(size) { i ->
            var best = Float.MAX_VALUE
            for (s in samples) best = min(best, colourDistance(ls[i] - s[0], asm[i] - s[1], bs[i] - s[2]))
            best
        }
        normalize(unlikeEdges)

        // Detail: lightness gradients spread over a few cells (a building, foliage, a face; not the sky).
        val grad = FloatArray(size)
        for (y in 1 until GRID_H - 1) for (x in 1 until GRID_W - 1) {
            val i = y * GRID_W + x
            val gx = l[i + 1] - l[i - 1]
            val gy = l[i + GRID_W] - l[i - GRID_W]
            grad[i] = sqrt(gx * gx + gy * gy)
        }
        val detail = blur(grad, 2)
        normalize(detail)

        val out = FloatArray(size)
        for (y in 0 until GRID_H) {
            val ny = (y + 0.5f) / GRID_H - 0.5f
            for (x in 0 until GRID_W) {
                val nx = (x + 0.5f) / GRID_W - 0.5f
                val centre = 0.65f + 0.35f * exp(-(nx * nx + ny * ny) / (2 * 0.3f * 0.3f))
                val i = y * GRID_W + x
                out[i] = (0.45f * objects[i] + 0.25f * unlikeEdges[i] + 0.30f * detail[i]) * centre
            }
        }
        normalize(out)
        return out
    }

    private fun colourDistance(dl: Float, da: Float, db: Float): Float {
        val l = dl * 1.5f
        return sqrt(l * l + da * da + db * db)
    }

    /**
     * The main subject's outline in frame fractions, or null when nothing stands out (a blank
     * wall, the sky, a uniform scene). It grows from the strongest point of the map (with a pull
     * towards the centre, where the photographer already points) over the cells nearly as salient;
     * a region as wide as the frame is a band of background, so the bar is raised until it is not.
     */
    fun subject(saliency: FloatArray): Box? {
        val size = GRID_W * GRID_H
        var mean = 0f
        for (v in saliency) mean += v
        mean /= size
        var variance = 0f
        for (v in saliency) variance += (v - mean) * (v - mean)
        // A flat map has nothing to pick out.
        if (sqrt(variance / size) < MIN_CONTRAST) return null

        val smooth = blur(saliency, 2)
        var peak = -1
        var peakScore = 0f
        for (y in 0 until GRID_H) for (x in 0 until GRID_W) {
            val nx = (x + 0.5f) / GRID_W - 0.5f
            val ny = (y + 0.5f) / GRID_H - 0.5f
            val i = y * GRID_W + x
            val score = smooth[i] * (0.4f + 0.6f * exp(-(nx * nx + ny * ny) / (2 * 0.3f * 0.3f)))
            if (score > peakScore) {
                peakScore = score
                peak = i
            }
        }
        if (peak < 0 || smooth[peak] < mean * 1.5f) return null
        return outline(saliency, smooth, peak)?.takeIf { standsOut(saliency, it) > MIN_STANDOUT }
    }

    /**
     * The subject the photographer touched at ([x], [y], frame fractions): the region around the
     * most salient point within [TOUCH_RADIUS] cells of the touch, or, on a flat area, a
     * default-size box centred on it.
     */
    fun subjectAt(saliency: FloatArray, x: Float, y: Float): Box {
        val smooth = blur(saliency, 2)
        val tx = (x * GRID_W).toInt().coerceIn(0, GRID_W - 1)
        val ty = (y * GRID_H).toInt().coerceIn(0, GRID_H - 1)
        var seed = ty * GRID_W + tx
        for (yy in max(0, ty - TOUCH_RADIUS)..min(GRID_H - 1, ty + TOUCH_RADIUS)) {
            for (xx in max(0, tx - TOUCH_RADIUS)..min(GRID_W - 1, tx + TOUCH_RADIUS)) {
                if (smooth[yy * GRID_W + xx] > smooth[seed]) seed = yy * GRID_W + xx
            }
        }
        // A touch names one thing: its outline stays a fraction of the frame.
        val box = outline(saliency, smooth, seed, TOUCH_MAX_AREA, TOUCH_MAX_SIDE)
        // Always around the touch: an outline grown far from it would not be what was touched.
        if (box != null && x in box.left - 0.05f..box.right + 0.05f && y in box.top - 0.05f..box.bottom + 0.05f) return box
        val half = TOUCH_BOX / 2
        return Box(x - half, y - half, x + half, y + half)
    }

    /**
     * Candidate outlines grown from [seed], from looser to tighter; the one that stands out most
     * from the ring around it (an object, not a band of background or a speck of it).
     */
    private fun outline(saliency: FloatArray, smooth: FloatArray, seed: Int, maxArea: Float = MAX_AREA, maxSide: Float = 1f): Box? {
        var best: Box? = null
        var bestScore = -1f
        var level = GROW_LEVEL
        while (level < 0.95f) {
            val box = grow(smooth, seed, smooth[seed] * level)
            level += 0.1f
            val area = box.width * box.height
            if (area > maxArea || max(box.width, box.height) > maxSide || max(box.width, box.height) < MIN_SUBJECT) continue
            // Contrast alone favours a speck at the peak; a subject has some size.
            val score = standsOut(saliency, box) * sqrt(sqrt(area))
            if (score > bestScore) {
                bestScore = score
                best = box
            }
        }
        return best
    }

    /** Mean saliency inside [box] less the mean in a ring around it, a quarter of its size wide. */
    private fun standsOut(map: FloatArray, box: Box): Float {
        val x0 = (box.left * GRID_W).toInt(); val x1 = (box.right * GRID_W).toInt()
        val y0 = (box.top * GRID_H).toInt(); val y1 = (box.bottom * GRID_H).toInt()
        val rx = max(1, (x1 - x0) / 4); val ry = max(1, (y1 - y0) / 4)
        var inside = 0f; var nIn = 0
        var ring = 0f; var nRing = 0
        for (y in max(0, y0 - ry) until min(GRID_H, y1 + ry)) for (x in max(0, x0 - rx) until min(GRID_W, x1 + rx)) {
            val v = map[y * GRID_W + x]
            if (x in x0 until x1 && y in y0 until y1) {
                inside += v; nIn++
            } else {
                ring += v; nRing++
            }
        }
        if (nIn == 0) return 0f
        return inside / nIn - (if (nRing > 0) ring / nRing else 0f)
    }

    /** Outline of the cells connected to [seed] at or above [threshold]. */
    private fun grow(map: FloatArray, seed: Int, threshold: Float): Box {
        val seen = BooleanArray(map.size)
        val stack = IntArray(map.size)
        var top = 0
        stack[top++] = seed
        seen[seed] = true
        var x0 = GRID_W; var y0 = GRID_H; var x1 = -1; var y1 = -1
        while (top > 0) {
            val i = stack[--top]
            val x = i % GRID_W; val y = i / GRID_W
            if (x < x0) x0 = x
            if (x > x1) x1 = x
            if (y < y0) y0 = y
            if (y > y1) y1 = y
            for (j in intArrayOf(if (x > 0) i - 1 else -1, if (x < GRID_W - 1) i + 1 else -1, if (y > 0) i - GRID_W else -1, if (y < GRID_H - 1) i + GRID_W else -1)) {
                if (j >= 0 && !seen[j] && map[j] >= threshold) {
                    seen[j] = true
                    stack[top++] = j
                }
            }
        }
        return Box(x0.toFloat() / GRID_W, y0.toFloat() / GRID_H, (x1 + 1).toFloat() / GRID_W, (y1 + 1).toFloat() / GRID_H)
    }

    /**
     * The framing for [subject], zooming in by at most [maxZoom] (1 = no zoom available). The new
     * picture keeps the frame's shape.
     */
    fun plan(subject: Box, maxZoom: Float): Plan {
        // Sizes in frame fractions: a crop zoomed by z is 1/z of the frame on each side, so the
        // subject's share of it is its own size times z.
        val longer = max(subject.width, subject.height)
        var zoom = (FILL / longer.coerceAtLeast(0.01f)).coerceIn(1f, max(1f, maxZoom))
        if (zoom < MIN_ZOOM_STEP) zoom = 1f
        val crop = 1f / zoom
        val rule = if (abs(subject.centerX - 0.5f) < CENTRE_ZONE || subject.width * zoom > 0.45f) Rule.CENTRE else Rule.THIRDS
        // Where the subject's centre goes in the new picture (fractions of it).
        val u = when (rule) {
            Rule.CENTRE -> 0.5f
            Rule.THIRDS -> if (subject.centerX < 0.5f) 1f / 3 else 2f / 3
        }
        val v = if (subject.height * zoom > 0.7f) 0.5f else SUBJECT_Y
        var cx = subject.centerX + (0.5f - u) * crop
        var cy = subject.centerY + (0.5f - v) * crop
        // The whole subject stays in: slide the picture back over it if a side would cut it.
        val half = crop / 2
        if (subject.width <= crop) cx = cx.coerceIn(subject.right - half, subject.left + half)
        if (subject.height <= crop) cy = cy.coerceIn(subject.bottom - half, subject.top + half)
        // Do not aim further than half a frame away: past that the subject would leave the screen.
        cx = cx.coerceIn(0f, 1f)
        cy = cy.coerceIn(0f, 1f)
        if (abs(cx - 0.5f) < ON_TARGET && abs(cy - 0.5f) < ON_TARGET && zoom == 1f) {
            cx = 0.5f; cy = 0.5f
        }
        return Plan(
            subject = subject,
            target = Box(cx - half, cy - half, cx + half, cy + half),
            aimX = cx, aimY = cy, zoom = zoom, rule = rule,
        )
    }

    /** Saliency of several frames of the same view, averaged against noise and passers-by. */
    fun saliency(frames: List<Array<FloatArray>>): FloatArray {
        val sum = FloatArray(GRID_W * GRID_H)
        for (f in frames) {
            val s = saliency(f)
            for (i in sum.indices) sum[i] += s[i] / frames.size
        }
        return sum
    }

    /**
     * Focal length in frame widths, for a 35 mm-equivalent focal length (defined on the 43.27 mm
     * full-frame diagonal) and a frame [aspect] = width / height, as the viewfinder shows it.
     */
    fun focalWidths(equivalentMm: Float, aspect: Float): Float =
        equivalentMm / FULL_FRAME_DIAGONAL * sqrt(1f + 1f / (aspect * aspect))

    /** Angles (radians, right and down) of the frame point [x], [y] from the lens axis. */
    fun angles(x: Float, y: Float, focal: Float, aspect: Float): Pair<Float, Float> =
        atan((x - 0.5f) / focal) to atan((y - 0.5f) / (focal * aspect))

    /**
     * Where a point seen at [angleX], [angleY] appears once the phone has turned by [yaw] (about
     * its long axis, positive to the left) and [pitch] (about its short axis, positive upwards),
     * as the gyroscope reports them for a phone upright in portrait: turning left moves the scene
     * right, tilting up moves it down.
     */
    fun project(angleX: Float, angleY: Float, yaw: Float, pitch: Float, focal: Float, aspect: Float): Pair<Float, Float> =
        (0.5f + focal * tan(angleX + yaw)) to (0.5f + focal * aspect * tan(angleY + pitch))

    /** Separable box blur of [radius] cells, edges clamped. */
    private fun blur(src: FloatArray, radius: Int): FloatArray {
        val tmp = FloatArray(src.size)
        val out = FloatArray(src.size)
        val n = 2 * radius + 1
        for (y in 0 until GRID_H) for (x in 0 until GRID_W) {
            var s = 0f
            for (k in -radius..radius) s += src[y * GRID_W + (x + k).coerceIn(0, GRID_W - 1)]
            tmp[y * GRID_W + x] = s / n
        }
        for (y in 0 until GRID_H) for (x in 0 until GRID_W) {
            var s = 0f
            for (k in -radius..radius) s += tmp[(y + k).coerceIn(0, GRID_H - 1) * GRID_W + x]
            out[y * GRID_W + x] = s / n
        }
        return out
    }

    private fun normalize(v: FloatArray) {
        var hi = 0f
        for (x in v) if (x > hi) hi = x
        if (hi <= 1e-6f) return
        for (i in v.indices) v[i] /= hi
    }

    private const val FULL_FRAME_DIAGONAL = 43.27f

    /** Saliency spread below which the scene is uniform. */
    private const val MIN_CONTRAST = 0.06f
    /** The subject grows over cells at least this share of its peak. */
    private const val GROW_LEVEL = 0.35f
    /** A subject covering more of the frame than this is the scene itself. */
    private const val MAX_AREA = 0.6f
    /** A touch picks the most salient point this many cells around it. */
    private const val TOUCH_RADIUS = 3
    /** Largest subject a touch picks (area and side, frame fractions). */
    private const val TOUCH_MAX_AREA = 0.2f
    private const val TOUCH_MAX_SIDE = 0.55f
    /** Size of the subject around a touch on a flat area (frame fractions). */
    private const val TOUCH_BOX = 0.25f
    /** Shortest a subject's longer side can be: smaller, it is a detail. */
    private const val MIN_SUBJECT = 0.12f
    /** How much a subject must stand out from its surroundings (saliency, 0..1). */
    private const val MIN_STANDOUT = 0.08f
    /** Edge samples: segments of this many cells, this deep. */
    private const val EDGE_SEGMENT = 10
    private const val EDGE_BAND = 3
}
