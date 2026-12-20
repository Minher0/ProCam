package com.procam.camera

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * How a burst frame sits on the reference: a rotation by [angle] (radians) about the centre of
 * the proxy image plus a shift, in proxy pixels (half the full resolution, one per Bayer tile).
 * source = R(angle) · (p - centre) + centre + (dx, dy)
 */
data class FrameMotion(val dx: Double, val dy: Double, val angle: Double)

/**
 * The night mode's view of a frame: a half-resolution luma image (one value per 2 x 2 Bayer tile,
 * or per 2 x 2 Y block), on which frames are aligned and compared.
 */
class Proxy(val width: Int, val height: Int, val values: FloatArray) {
    operator fun get(x: Int, y: Int) = values[y * width + x]

    /** Bilinear sample; NaN outside. */
    fun sample(x: Double, y: Double): Float {
        if (x < 0 || y < 0 || x > width - 1 || y > height - 1) return Float.NaN
        val x0 = x.toInt().coerceAtMost(width - 2)
        val y0 = y.toInt().coerceAtMost(height - 2)
        val fx = (x - x0).toFloat()
        val fy = (y - y0).toFloat()
        val i = y0 * width + x0
        val top = values[i] + (values[i + 1] - values[i]) * fx
        val bottom = values[i + width] + (values[i + width + 1] - values[i + width]) * fx
        return top + (bottom - top) * fy
    }

    /** Half the size, each value the mean of a 2 x 2 block. */
    fun half(): Proxy {
        val w = width / 2
        val h = height / 2
        val out = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val i = 2 * y * width + 2 * x
            out[y * w + x] = (values[i] + values[i + 1] + values[i + width] + values[i + width + 1]) * 0.25f
        }
        return Proxy(w, h, out)
    }
}

/**
 * Aligns burst frames on the first one and says, region by region, how much each can be trusted.
 *
 * 1. A global shift, coarse to fine on a pyramid (a hand moves a few dozen pixels in a second).
 * 2. A local shift for each block of a grid, searched around it.
 * 3. A rotation and a shift fitted to those local shifts (least squares, outliers dropped): the
 *    hand turns a little as well as moving, which a single shift misses in the corners.
 * 4. Per tile, how far the aligned frame is from the reference compared with the noise expected
 *    at that brightness: something that moved gets a low weight, so it never ghosts. The noise
 *    level per brightness is measured on the frame itself (most of a scene doesn't move).
 */
object NightAlign {

    /** Tiles the weights are given on, in proxy pixels. */
    const val TILE = 16

    class Result(val motion: FrameMotion, val weights: FloatArray, val tilesX: Int, val tilesY: Int)

    /**
     * Works on both images halved once more (a quarter of the pixels: the fit stays far below a
     * pixel of the proxy) and returns the motion in proxy pixels. The rotation centre maps onto
     * the proxy's, so only the shift doubles.
     */
    fun align(reference: Proxy, frame: Proxy): Result {
        val r = reference.half()
        val f = frame.half()
        val global = globalShift(r, f)
        val m = refine(r, f, fitMotion(r, f, global))
        val (weights, tx, ty) = tileWeights(r, f, m, TILE / 2)
        return Result(FrameMotion(2 * m.dx, 2 * m.dy, m.angle), weights, tx, ty)
    }

    // region global shift

    private fun globalShift(ref: Proxy, frame: Proxy): Pair<Int, Int> {
        val refs = mutableListOf(ref)
        val frames = mutableListOf(frame)
        while (refs.last().width > 160 && refs.last().height > 120) {
            refs += refs.last().half()
            frames += frames.last().half()
        }
        var dx = 0
        var dy = 0
        for (level in refs.indices.reversed()) {
            if (level != refs.lastIndex) {
                dx *= 2
                dy *= 2
            }
            val radius = if (level == refs.lastIndex) 8 else 2
            val (bx, by) = bestShift(refs[level], frames[level], dx, dy, radius, step = if (level == 0) 2 else 1)
            dx = bx
            dy = by
        }
        return dx to dy
    }

    /** The shift within [radius] of (cx, cy) with the least mean absolute difference. */
    private fun bestShift(ref: Proxy, frame: Proxy, cx: Int, cy: Int, radius: Int, step: Int): Pair<Int, Int> {
        var best = Double.MAX_VALUE
        var bx = cx
        var by = cy
        val margin = radius + abs(cx) + abs(cy) + 1
        for (sy in cy - radius..cy + radius) for (sx in cx - radius..cx + radius) {
            var sum = 0.0
            var n = 0
            var y = margin
            while (y < ref.height - margin) {
                var x = margin
                val fy = y + sy
                if (fy < 0 || fy >= frame.height) { y += step; continue }
                while (x < ref.width - margin) {
                    val fx = x + sx
                    if (fx in 0 until frame.width) {
                        sum += abs(ref[x, y] - frame[fx, fy])
                        n++
                    }
                    x += step
                }
                y += step
            }
            if (n > 0 && sum / n < best) {
                best = sum / n
                bx = sx
                by = sy
            }
        }
        return bx to by
    }

    // endregion

    // region rotation + shift

    private class Block(val x: Double, val y: Double, val dx: Double, val dy: Double)

    private fun fitMotion(ref: Proxy, frame: Proxy, global: Pair<Int, Int>): FrameMotion {
        val size = 48
        val radius = 3
        val blocks = ArrayList<Block>()
        var by = size
        while (by + 2 * size <= ref.height) {
            var bx = size
            while (bx + 2 * size <= ref.width) {
                localShift(ref, frame, bx, by, size, global.first, global.second, radius)?.let { (sx, sy) ->
                    blocks += Block(bx + size / 2.0, by + size / 2.0, sx, sy)
                }
                bx += size
            }
            by += size
        }
        val cx = (ref.width - 1) / 2.0
        val cy = (ref.height - 1) / 2.0
        var motion = FrameMotion(global.first.toDouble(), global.second.toDouble(), 0.0)
        var kept: List<Block> = blocks
        repeat(3) {
            if (kept.size < 6) return motion
            motion = solve(kept, cx, cy)
            // Drop blocks the fit doesn't explain (something moved there), then fit again.
            kept = blocks.filter { b ->
                val (px, py) = predicted(motion, b.x, b.y, cx, cy)
                abs(px - b.dx) <= 1.5 && abs(py - b.dy) <= 1.5
            }
        }
        return motion
    }

    /** Shift of the block at (x, y) moved by [motion], about (cx, cy). */
    private fun predicted(m: FrameMotion, x: Double, y: Double, cx: Double, cy: Double): Pair<Double, Double> {
        val c = cos(m.angle)
        val s = sin(m.angle)
        val sx = c * (x - cx) - s * (y - cy) + cx + m.dx
        val sy = s * (x - cx) + c * (y - cy) + cy + m.dy
        return (sx - x) to (sy - y)
    }

    /**
     * Least squares for small angles: shift = (dx - a·(y - cy), dy + a·(x - cx)), linear in
     * (dx, dy, a).
     */
    private fun solve(blocks: List<Block>, cx: Double, cy: Double): FrameMotion {
        val m = Array(3) { DoubleArray(3) }
        val v = DoubleArray(3)
        for (b in blocks) {
            val u = b.x - cx
            val w = b.y - cy
            // Rows: [1, 0, -w] -> b.dx ; [0, 1, u] -> b.dy
            m[0][0] += 1.0; m[0][2] += -w; m[2][0] += -w; m[2][2] += w * w; v[0] += b.dx; v[2] += -w * b.dx
            m[1][1] += 1.0; m[1][2] += u; m[2][1] += u; m[2][2] += u * u; v[1] += b.dy; v[2] += u * b.dy
        }
        val x = solve3(m, v) ?: return FrameMotion(blocks.map { it.dx }.average(), blocks.map { it.dy }.average(), 0.0)
        return FrameMotion(x[0], x[1], x[2])
    }

    private fun solve3(a: Array<DoubleArray>, b: DoubleArray): DoubleArray? {
        val m = Array(3) { i -> doubleArrayOf(a[i][0], a[i][1], a[i][2], b[i]) }
        for (col in 0 until 3) {
            val pivot = (col until 3).maxBy { abs(m[it][col]) }
            if (abs(m[pivot][col]) < 1e-12) return null
            val t = m[col]; m[col] = m[pivot]; m[pivot] = t
            for (r in 0 until 3) if (r != col) {
                val f = m[r][col] / m[col][col]
                for (k in col until 4) m[r][k] -= f * m[col][k]
            }
        }
        return DoubleArray(3) { m[it][3] / m[it][it] }
    }

    /**
     * Shift of one block around the global one, to a fraction of a pixel (a parabola through the
     * differences around the best whole-pixel shift); null for a flat block (no texture to align
     * on: every shift looks the same).
     */
    private fun localShift(ref: Proxy, frame: Proxy, bx: Int, by: Int, size: Int, gx: Int, gy: Int, radius: Int): Pair<Double, Double>? {
        val span = 2 * radius + 1
        val cost = DoubleArray(span * span)
        var best = Double.MAX_VALUE
        var worst = 0.0
        var bi = 0
        var bj = 0
        for (j in 0 until span) for (i in 0 until span) {
            val sx = gx - radius + i
            val sy = gy - radius + j
            if (bx + sx < 0 || by + sy < 0 || bx + size + sx > frame.width || by + size + sy > frame.height) return null
            var sum = 0.0
            // Squared differences: near the best shift they form a parabola, which the sub-pixel
            // step below relies on (absolute differences form a V and bias it).
            for (y in by until by + size step 2) for (x in bx until bx + size step 2) {
                val d = ref[x, y] - frame[x + sx, y + sy]
                sum += d * d
            }
            cost[j * span + i] = sum
            if (sum < best) { best = sum; bi = i; bj = j }
            if (sum > worst) worst = sum
        }
        if (worst <= best * 1.3) return null
        fun refine(a: Double, b: Double, c: Double): Double {
            val d = a - 2 * b + c
            return if (d <= 1e-9) 0.0 else ((a - c) / (2 * d)).coerceIn(-0.5, 0.5)
        }
        val fx = if (bi in 1 until span - 1) refine(cost[bj * span + bi - 1], best, cost[bj * span + bi + 1]) else 0.0
        val fy = if (bj in 1 until span - 1) refine(cost[(bj - 1) * span + bi], best, cost[(bj + 1) * span + bi]) else 0.0
        return (gx - radius + bi + fx) to (gy - radius + bj + fy)
    }

    // endregion

    /**
     * Final sub-pixel adjustment of (dx, dy, angle) on the image itself (Gauss-Newton on the
     * differences, every other pixel), robustly weighted so that what moved doesn't pull it.
     * Block matching alone sticks to whole pixels by up to a fifth of one.
     */
    private fun refine(ref: Proxy, frame: Proxy, start: FrameMotion): FrameMotion {
        var m = start
        val cx = (ref.width - 1) / 2.0
        val cy = (ref.height - 1) / 2.0
        // Angles scaled by the half-diagonal so the three unknowns have similar sizes.
        val r = Math.hypot(cx, cy)
        repeat(4) {
            val c = cos(m.angle)
            val s = sin(m.angle)
            val residuals = ArrayList<Float>()
            // First pass: the residual spread, for the Huber threshold.
            for (y in 8 until ref.height - 8 step 8) for (x in 8 until ref.width - 8 step 8) {
                val v = frame.sample(c * (x - cx) - s * (y - cy) + cx + m.dx, s * (x - cx) + c * (y - cy) + cy + m.dy)
                if (!v.isNaN()) residuals += abs(v - ref[x, y])
            }
            if (residuals.size < 50) return m
            val k = (median(residuals) * 2.5f).coerceAtLeast(1e-3f)
            val h = Array(3) { DoubleArray(3) }
            val g = DoubleArray(3)
            for (y in 2 until ref.height - 2 step 2) for (x in 2 until ref.width - 2 step 2) {
                val sx = c * (x - cx) - s * (y - cy) + cx + m.dx
                val sy = s * (x - cx) + c * (y - cy) + cy + m.dy
                val v = frame.sample(sx, sy)
                if (v.isNaN()) continue
                // Gradients of the reference, not of the frame being moved: the frame's noise
                // would correlate with its own differences and pull the result towards no shift.
                val fx = (ref[x + 1, y] - ref[x - 1, y]) / 2
                val fy = (ref[x, y + 1] - ref[x, y - 1]) / 2
                val e = (v - ref[x, y]).toDouble()
                // Far off (something moved there): not counted at all.
                val w = when {
                    abs(e) <= k -> 1.0
                    abs(e) <= 3 * k -> k / abs(e)
                    else -> 0.0
                }
                // d(source)/d(angle) for the current angle, scaled by r.
                val da = (-(s * (x - cx)) - c * (y - cy)) * fx + (c * (x - cx) - s * (y - cy)) * fy
                val j0 = fx.toDouble()
                val j1 = fy.toDouble()
                val j2 = da / r
                val jj = doubleArrayOf(j0, j1, j2)
                for (a in 0 until 3) {
                    g[a] += w * jj[a] * e
                    for (b in 0 until 3) h[a][b] += w * jj[a] * jj[b]
                }
            }
            val step = solve3(h, DoubleArray(3) { -g[it] }) ?: return m
            if (step.any { it.isNaN() || abs(it) > 3 }) return m
            m = FrameMotion(m.dx + step[0], m.dy + step[1], m.angle + step[2] / r)
            if (abs(step[0]) < 0.005 && abs(step[1]) < 0.005 && abs(step[2]) < 0.005) return m
        }
        return m
    }

    // region weights

    private fun tileWeights(ref: Proxy, frame: Proxy, motion: FrameMotion, tile: Int): Triple<FloatArray, Int, Int> {
        val tx = (ref.width + tile - 1) / tile
        val ty = (ref.height + tile - 1) / tile
        val diff = FloatArray(tx * ty) { Float.NaN }
        val level = FloatArray(tx * ty)
        val cx = (ref.width - 1) / 2.0
        val cy = (ref.height - 1) / 2.0
        val c = cos(motion.angle)
        val s = sin(motion.angle)
        parallelRows(ty) { j -> for (i in 0 until tx) {
            var sum = 0.0
            var mean = 0.0
            var n = 0
            for (y in j * tile until minOf((j + 1) * tile, ref.height)) for (x in i * tile until minOf((i + 1) * tile, ref.width)) {
                val sx = c * (x - cx) - s * (y - cy) + cx + motion.dx
                val sy = s * (x - cx) + c * (y - cy) + cy + motion.dy
                val v = frame.sample(sx, sy)
                if (v.isNaN()) continue
                val r = ref[x, y]
                sum += abs(r - v)
                mean += r
                n++
            }
            if (n >= tile * tile / 2) {
                diff[j * tx + i] = (sum / n).toFloat()
                level[j * tx + i] = (mean / n).toFloat()
            }
        } }
        val expected = expectedDiff(diff, level)
        val weights = FloatArray(tx * ty) { k ->
            val d = diff[k]
            if (d.isNaN()) 0f else {
                val e = expected(level[k]).coerceAtLeast(1e-3f)
                val r = d / e
                ((REJECT - r) / (REJECT - ACCEPT)).coerceIn(0f, 1f)
            }
        }
        return Triple(weights, tx, ty)
    }

    /**
     * The difference two frames of a still scene show at each brightness: the median per
     * brightness band (noise grows with the light), so a moving subject — a minority — doesn't
     * set it. Bands with too few tiles borrow from their neighbours.
     */
    private fun expectedDiff(diff: FloatArray, level: FloatArray): (Float) -> Float {
        val valid = diff.indices.filter { !diff[it].isNaN() }
        if (valid.isEmpty()) return { 1f }
        val lo = valid.minOf { level[it] }.coerceAtLeast(0f)
        val hi = valid.maxOf { level[it] }.coerceAtLeast(lo + 1f)
        val bands = 12
        fun band(v: Float) = (sqrt(((v - lo) / (hi - lo)).coerceIn(0f, 1f)) * (bands - 1)).toInt()
        val members = List(bands) { ArrayList<Float>() }
        for (k in valid) members[band(level[k])] += diff[k]
        val global = median(valid.map { diff[it] })
        val medians = FloatArray(bands) { b -> if (members[b].size >= 8) median(members[b]) else Float.NaN }
        for (b in 0 until bands) if (medians[b].isNaN()) {
            medians[b] = (1 until bands).firstNotNullOfOrNull { d ->
                listOf(b - d, b + d).firstOrNull { it in 0 until bands && members[it].size >= 8 }?.let { median(members[it]) }
            } ?: global
        }
        return { v -> medians[band(v)] }
    }

    private fun median(values: List<Float>): Float = values.sorted()[values.size / 2]

    /** At or under ACCEPT times the expected difference a tile is fully trusted; from REJECT, not at all. */
    private const val ACCEPT = 1.5f
    private const val REJECT = 3.0f

    // endregion
}

/** Weight of a frame at a proxy position, from its tile grid (bilinear between tile centres). */
internal fun tileWeightAt(r: NightAlign.Result, px: Double, py: Double): Float {
    val gx = (px / NightAlign.TILE - 0.5).coerceIn(0.0, (r.tilesX - 1).toDouble())
    val gy = (py / NightAlign.TILE - 0.5).coerceIn(0.0, (r.tilesY - 1).toDouble())
    val x0 = floor(gx).toInt().coerceAtMost(maxOf(0, r.tilesX - 2))
    val y0 = floor(gy).toInt().coerceAtMost(maxOf(0, r.tilesY - 2))
    val x1 = minOf(x0 + 1, r.tilesX - 1)
    val y1 = minOf(y0 + 1, r.tilesY - 1)
    val fx = (gx - x0).toFloat().coerceIn(0f, 1f)
    val fy = (gy - y0).toFloat().coerceIn(0f, 1f)
    val w = r.weights
    val top = w[y0 * r.tilesX + x0] + (w[y0 * r.tilesX + x1] - w[y0 * r.tilesX + x0]) * fx
    val bottom = w[y1 * r.tilesX + x0] + (w[y1 * r.tilesX + x1] - w[y1 * r.tilesX + x0]) * fx
    return top + (bottom - top) * fy
}

/**
 * The frame's weight at every proxy column of proxy row [py] (bilinear between tile centres, as
 * [tileWeightAt]), into [out]: the tile rows are blended once for the row, then across it.
 */
internal fun rowWeights(r: NightAlign.Result, py: Int, out: FloatArray) {
    val tile = NightAlign.TILE
    val gy = (py.toDouble() / tile - 0.5 + 0.5 / tile).coerceIn(0.0, (r.tilesY - 1).toDouble())
    val y0 = floor(gy).toInt().coerceAtMost(maxOf(0, r.tilesY - 2))
    val y1 = minOf(y0 + 1, r.tilesY - 1)
    val fy = (gy - y0).toFloat().coerceIn(0f, 1f)
    val w = r.weights
    val column = FloatArray(r.tilesX) { i -> w[y0 * r.tilesX + i] + (w[y1 * r.tilesX + i] - w[y0 * r.tilesX + i]) * fy }
    for (x in out.indices) {
        val gx = (x.toDouble() / tile - 0.5 + 0.5 / tile).coerceIn(0.0, (r.tilesX - 1).toDouble())
        val x0 = floor(gx).toInt().coerceAtMost(maxOf(0, r.tilesX - 2))
        val x1 = minOf(x0 + 1, r.tilesX - 1)
        val fx = (gx - x0).toFloat()
        out[x] = column[x0] + (column[x1] - column[x0]) * fx
    }
}

/** Runs [body] for rows 0 until [rows], split across the processor's cores. */
internal fun parallelRows(rows: Int, body: (Int) -> Unit) {
    val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
    if (threads == 1 || rows < 64) {
        for (r in 0 until rows) body(r)
        return
    }
    val next = java.util.concurrent.atomic.AtomicInteger(0)
    val workers = List(threads) {
        Thread {
            while (true) {
                val start = next.getAndAdd(16)
                if (start >= rows) break
                for (r in start until minOf(start + 16, rows)) body(r)
            }
        }.apply { start() }
    }
    workers.forEach { it.join() }
}

/**
 * Night merge of Bayer RAW frames: each one aligned on the first (its rotation and shift applied
 * to each of the four colour planes separately, so colours never mix) and folded into a running
 * weighted mean. The mean is kept at [scale] times the sensor's values (up to 16), so the merged
 * DNG keeps the finer levels averaging brings out of the shadows.
 */
class BayerNightMerge(val width: Int, val height: Int, white: Int) {
    val scale: Int = (65535 / white.coerceAtLeast(1)).coerceIn(1, 16)
    private val mean = ShortArray(width * height)
    /**
     * Sum of weights per 2 x 2 Bayer tile, in 1/256 (the reference counts 256): the four colours
     * of a tile always get the same weight, so they share it.
     */
    private val weight = ShortArray((width / 2) * (height / 2))
    private lateinit var reference: Proxy

    var frames = 0
        private set
    val motions = mutableListOf<FrameMotion>()

    /** Average weight per pixel: how many frames each pixel got, the reference counting one. */
    fun effectiveFrames(): Double {
        var sum = 0L
        for (w in weight) sum += w.toInt() and 0xFFFF
        return sum / 256.0 / weight.size
    }

    /** Adds a frame of [width] x [height] unsigned 16-bit samples; the first one is the reference. */
    fun add(frame: ShortArray) {
        require(frame.size >= width * height)
        val proxy = proxyOf(frame)
        if (frames == 0) {
            reference = proxy
            for (i in 0 until width * height) mean[i] = ((frame[i].toInt() and 0xFFFF) * scale).coerceAtMost(65535).toShort()
            weight.fill(256)
            frames = 1
            return
        }
        val a = NightAlign.align(reference, proxy)
        motions += a.motion
        val m = a.motion
        val c = cos(m.angle)
        val s = sin(m.angle)
        val cx = (proxy.width - 1) / 2.0
        val cy = (proxy.height - 1) / 2.0
        val pw = width / 2
        val ph = height / 2
        parallelRows(ph) { qy ->
            val weights = FloatArray(pw)
            rowWeights(a, qy, weights)
            // Along the row the source moves by (c, s) per column.
            var sx = c * (0 - cx) - s * (qy - cy) + cx + m.dx
            var sy = s * (0 - cx) + c * (qy - cy) + cy + m.dy
            for (qx in 0 until pw) {
                val w = weights[qx]
                val x = sx
                val y = sy
                sx += c
                sy += s
                if (w <= 0.004f || x < 0 || y < 0 || x > pw - 1 || y > ph - 1) continue
                val x0 = x.toInt().coerceAtMost(pw - 2)
                val y0 = y.toInt().coerceAtMost(ph - 2)
                val fx = (x - x0).toFloat()
                val fy = (y - y0).toFloat()
                val t = qy * pw + qx
                val total = (weight[t].toInt() and 0xFFFF) / 256f
                val f = w / (total + w)
                weight[t] = ((total + w) * 256f).toInt().coerceAtMost(65535).toShort()
                for (p in 0 until 4) {
                    val ox = p and 1
                    val oy = p shr 1
                    val i00 = (2 * y0 + oy) * width + 2 * x0 + ox
                    val v00 = frame[i00].toInt() and 0xFFFF
                    val v10 = frame[i00 + 2].toInt() and 0xFFFF
                    val v01 = frame[i00 + 2 * width].toInt() and 0xFFFF
                    val v11 = frame[i00 + 2 * width + 2].toInt() and 0xFFFF
                    val top = v00 + (v10 - v00) * fx
                    val bottom = v01 + (v11 - v01) * fx
                    val i = (2 * qy + oy) * width + 2 * qx + ox
                    val m0 = (mean[i].toInt() and 0xFFFF).toFloat()
                    mean[i] = (m0 + ((top + (bottom - top) * fy) * scale - m0) * f).toInt().coerceIn(0, 65535).toShort()
                }
            }
        }
        frames++
    }

    /** The merged sample at (x, y), at [scale] times the sensor's values. */
    fun value(x: Int, y: Int): Int = mean[y * width + x].toInt() and 0xFFFF

    private fun proxyOf(frame: ShortArray): Proxy {
        val w = width / 2
        val h = height / 2
        val out = FloatArray(w * h)
        parallelRows(h) { y ->
            val r0 = 2 * y * width
            val r1 = r0 + width
            for (x in 0 until w) {
                out[y * w + x] = ((frame[r0 + 2 * x].toInt() and 0xFFFF) + (frame[r0 + 2 * x + 1].toInt() and 0xFFFF) +
                    (frame[r1 + 2 * x].toInt() and 0xFFFF) + (frame[r1 + 2 * x + 1].toInt() and 0xFFFF)) * 0.25f
            }
        }
        return Proxy(w, h, out)
    }
}

/** Folds [v] with weight [w] into the running weighted mean at [i] (weights in 1/256). */
private fun fold(values: ShortArray, weights: ShortArray, i: Int, v: Float, w: Float) {
    val total = (weights[i].toInt() and 0xFFFF) / 256f
    val m = (values[i].toInt() and 0xFFFF).toFloat()
    values[i] = (m + (v - m) * w / (total + w)).toInt().coerceIn(0, 65535).toShort()
    weights[i] = ((total + w) * 256f).toInt().coerceAtMost(65535).toShort()
}

/**
 * Night merge of the camera's processed YUV frames, for the JPEG: the same alignment and
 * weights on the luma, the chroma moved with it at its own (half) resolution. Kept at 64 times
 * the 8-bit values.
 */
class YuvNightMerge(val width: Int, val height: Int) {
    private val y = ShortArray(width * height)
    private val cw = width / 2
    private val ch = height / 2
    /** Luma weights per 2 x 2 block, which all get the same weight. */
    private val yWeight = ShortArray(cw * ch)
    private val u = ShortArray(cw * ch)
    private val v = ShortArray(cw * ch)
    /** Shared by U and V, which always get the same weight. */
    private val uvWeight = ShortArray(cw * ch)
    private lateinit var reference: Proxy

    var frames = 0
        private set

    /** Adds a frame: [luma] width x height, [cb] and [cr] (width/2) x (height/2), all unsigned 8-bit. */
    fun add(luma: ByteArray, cb: ByteArray, cr: ByteArray) {
        val proxy = Proxy(cw, ch, FloatArray(cw * ch)).also { p ->
            parallelRows(ch) { j ->
                val r0 = 2 * j * width
                val r1 = r0 + width
                for (i in 0 until cw) {
                    p.values[j * cw + i] = ((luma[r0 + 2 * i].toInt() and 0xFF) + (luma[r0 + 2 * i + 1].toInt() and 0xFF) +
                        (luma[r1 + 2 * i].toInt() and 0xFF) + (luma[r1 + 2 * i + 1].toInt() and 0xFF)) * 0.25f
                }
            }
        }
        if (frames == 0) {
            reference = proxy
            for (k in 0 until width * height) y[k] = ((luma[k].toInt() and 0xFF) * SCALE).toShort()
            yWeight.fill(256)
            for (k in 0 until cw * ch) {
                u[k] = ((cb[k].toInt() and 0xFF) * SCALE).toShort()
                v[k] = ((cr[k].toInt() and 0xFF) * SCALE).toShort()
                uvWeight[k] = 256
            }
            frames = 1
            return
        }
        val a = NightAlign.align(reference, proxy)
        val m = a.motion
        val c = cos(m.angle)
        val s = sin(m.angle)
        val cx = (cw - 1) / 2.0
        val cy = (ch - 1) / 2.0
        // Luma at full resolution: the motion's shift doubles, its rotation centre too.
        // Luma by 2 x 2 blocks: one weight for the block, four samples moved with the motion.
        parallelRows(ch) { j ->
            val weights = FloatArray(cw)
            rowWeights(a, j, weights)
            for (i in 0 until cw) {
                val w = weights[i]
                if (w <= 0.004f) continue
                val k = j * cw + i
                var f = -1f
                for (dy in 0..1) for (dx in 0..1) {
                    val px = 2 * i + dx
                    val py = 2 * j + dy
                    val sx = c * (px - 2 * cx) - s * (py - 2 * cy) + 2 * cx + 2 * m.dx
                    val sy = s * (px - 2 * cx) + c * (py - 2 * cy) + 2 * cy + 2 * m.dy
                    val value = bilinear(luma, width, height, sx, sy)
                    if (value.isNaN()) continue
                    if (f < 0f) {
                        val total = (yWeight[k].toInt() and 0xFFFF) / 256f
                        f = w / (total + w)
                        yWeight[k] = ((total + w) * 256f).toInt().coerceAtMost(65535).toShort()
                    }
                    val idx = py * width + px
                    val m0 = (y[idx].toInt() and 0xFFFF).toFloat()
                    val next = (m0 + (value * SCALE - m0) * f).toInt()
                    y[idx] = (if (next < 0) 0 else if (next > 65535) 65535 else next).toShort()
                }
            }
        }
        parallelRows(ch) { j ->
            val weights = FloatArray(cw)
            rowWeights(a, j, weights)
            var sx = c * (0 - cx) - s * (j - cy) + cx + m.dx
            var sy = s * (0 - cx) + c * (j - cy) + cy + m.dy
            for (i in 0 until cw) {
                val w = weights[i]
                val x = sx
                val y = sy
                sx += c
                sy += s
                if (w <= 0.004f) continue
                val bu = bilinear(cb, cw, ch, x, y)
                val bv = bilinear(cr, cw, ch, x, y)
                if (bu.isNaN() || bv.isNaN()) continue
                val k = j * cw + i
                val total = (uvWeight[k].toInt() and 0xFFFF) / 256f
                val f = w / (total + w)
                uvWeight[k] = ((total + w) * 256f).toInt().coerceAtMost(65535).toShort()
                val mu = (u[k].toInt() and 0xFFFF).toFloat()
                val mv = (v[k].toInt() and 0xFFFF).toFloat()
                u[k] = (mu + (bu * SCALE - mu) * f).toInt().coerceIn(0, 65535).toShort()
                v[k] = (mv + (bv * SCALE - mv) * f).toInt().coerceIn(0, 65535).toShort()
            }
        }
        frames++
    }

    /**
     * The merged picture as NV21 (Y, then V and U interleaved), for the JPEG encoder: brightened
     * and tone-mapped as a night picture ([NightTone]), or as merged when [toned] is false.
     */
    fun nv21(toned: Boolean = true): ByteArray {
        if (toned) return NightTone.nv21(width, height, y, u, v, SCALE, frames)
        val out = ByteArray(width * height + 2 * cw * ch)
        for (k in 0 until width * height) out[k] = (((y[k].toInt() and 0xFFFF) + SCALE / 2) / SCALE).coerceIn(0, 255).toByte()
        var o = width * height
        for (k in 0 until cw * ch) {
            out[o++] = (((v[k].toInt() and 0xFFFF) + SCALE / 2) / SCALE).coerceIn(0, 255).toByte()
            out[o++] = (((u[k].toInt() and 0xFFFF) + SCALE / 2) / SCALE).coerceIn(0, 255).toByte()
        }
        return out
    }

    private fun bilinear(plane: ByteArray, w: Int, h: Int, x: Double, y: Double): Float {
        if (x < 0 || y < 0 || x > w - 1 || y > h - 1) return Float.NaN
        val x0 = x.toInt().coerceAtMost(w - 2)
        val y0 = y.toInt().coerceAtMost(h - 2)
        val fx = (x - x0).toFloat()
        val fy = (y - y0).toFloat()
        val i = y0 * w + x0
        val a = plane[i].toInt() and 0xFF
        val b = plane[i + 1].toInt() and 0xFF
        val c = plane[i + w].toInt() and 0xFF
        val d = plane[i + w + 1].toInt() and 0xFF
        val top = a + (b - a) * fx
        val bottom = c + (d - c) * fx
        return top + (bottom - top) * fy
    }

    companion object {
        private const val SCALE = 64
    }
}
