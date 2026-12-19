package com.procam.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import kotlin.math.sqrt
import kotlin.random.Random

class RawStackTest {
    private val w = 320
    private val h = 240
    private val black = 64.0
    private val white = 1023

    /** Fixed random values on a 16-pixel grid: smooth, textured, never repeating like a pattern. */
    private val lattice = Random(1234).let { r -> Array(64) { DoubleArray(64) { r.nextDouble() } } }

    private fun valueNoise(x: Double, y: Double): Double {
        val gx = x / 16.0
        val gy = y / 16.0
        val ix = gx.toInt()
        val iy = gy.toInt()
        val fx = gx - ix
        val fy = gy - iy
        fun at(a: Int, b: Int) = lattice[a.mod(64)][b.mod(64)]
        val top = at(ix, iy) * (1 - fx) + at(ix + 1, iy) * fx
        val bottom = at(ix, iy + 1) * (1 - fx) + at(ix + 1, iy + 1) * fx
        return top * (1 - fy) + bottom * fy
    }

    /** A scene with gradients, edges and texture, larger than the frame so it can be shifted. */
    private fun scene(x: Int, y: Int): Double {
        val gx = (x + 60).toDouble()
        val gy = (y + 60).toDouble()
        var v = 150.0 + 0.6 * gx + 0.4 * gy + 400.0 * valueNoise(gx, gy)
        if (gx in 150.0..210.0 && gy in 90.0..170.0) v += 150.0 // a hard-edged object
        return v
    }

    /** One RAW frame: the scene seen [dx], [dy] pixels further along, with noise of [sigma] DN. */
    private fun frame(dx: Int, dy: Int, sigma: Double, rnd: Random, ghost: Boolean = false): ShortArray =
        ShortArray(w * h) { i ->
            val x = i % w
            val y = i / w
            var v = scene(x + dx, y + dy)
            if (ghost && x in 100..140 && y in 80..120) v = 900.0 // something walked through
            v += rnd.nextGaussian() * sigma
            v.toInt().coerceIn(0, white).toShort()
        }

    private fun Random.nextGaussian(): Double {
        // Box-Muller
        val u = nextDouble().coerceAtLeast(1e-12)
        val v = nextDouble()
        return sqrt(-2.0 * kotlin.math.ln(u)) * kotlin.math.cos(2 * Math.PI * v)
    }

    private fun stack(noiseModel: Boolean) = RawStack(
        w, h, DoubleArray(4) { black }, white,
        // Constant read noise of 8 DN, normalised as Camera2 does.
        noise = if (noiseModel) Array(4) { doubleArrayOf(0.0, (8.0 / (white - black)).let { it * it }) } else null,
    )

    /** RMS error of the stacked frame against the clean scene, in the central area. */
    private fun rmsError(s: RawStack): Double {
        var e = 0.0
        var n = 0
        for (y in 40 until h - 40) for (x in 40 until w - 40) {
            val d = s.value(y * w + x) - scene(x, y)
            e += d * d
            n++
        }
        return sqrt(e / n)
    }

    @Test fun findsHandShakeAndAveragesTheNoiseAway() {
        val rnd = Random(7)
        val shifts = listOf(4 to -2, -6 to 8, 10 to 2, -2 to -4, 0 to 6, 8 to -8, -4 to 0)
        val s = stack(noiseModel = true)
        s.setReference { frame(0, 0, 8.0, rnd).copyInto(it) }
        val single = rmsError(s)
        shifts.forEach { (dx, dy) -> s.add { frame(dx, dy, 8.0, rnd).copyInto(it) } }
        // A frame that saw the scene (dx, dy) further along matches the reference shifted back.
        assertEquals(shifts.map { (dx, dy) -> -dx to -dy }, s.shifts)
        val stacked = rmsError(s)
        // Eight frames: noise / sqrt(8) = 0.35 in theory; allow for clipping and rejected samples.
        assertTrue("single $single, stacked $stacked", stacked < single * 0.45)
        assertTrue(s.meanCount() > 7.0)
    }

    @Test fun shiftsAreWholeBayerTiles() {
        val rnd = Random(3)
        val s = stack(noiseModel = true)
        s.setReference { frame(0, 0, 6.0, rnd).copyInto(it) }
        // A 3-pixel shift cannot be matched without swapping colours: it is rounded to a tile.
        s.add { frame(3, -5, 6.0, rnd).copyInto(it) }
        val (dx, dy) = s.shifts.single()
        assertEquals(0, dx % 2)
        assertEquals(0, dy % 2)
        assertTrue("got $dx, $dy", kotlin.math.abs(dx + 3) <= 1 && kotlin.math.abs(dy - 5) <= 1)
    }

    @Test fun somethingThatMovedDoesNotGhost() {
        val rnd = Random(11)
        val s = stack(noiseModel = false) // noise measured from the frames
        s.setReference { frame(0, 0, 6.0, rnd).copyInto(it) }
        repeat(3) { k -> s.add { frame(0, 0, 6.0, rnd, ghost = k == 1).copyInto(it) } }
        // Where the object passed in one frame, the result stays close to the scene.
        var worst = 0.0
        for (y in 85..115) for (x in 105..135) worst = maxOf(worst, kotlin.math.abs(s.value(y * w + x) - scene(x, y)))
        assertTrue("worst error $worst", worst < 40)
    }

    @Test fun writesScaledSamplesForExtraPrecision() {
        val rnd = Random(5)
        val s = stack(noiseModel = true)
        s.setReference { frame(0, 0, 4.0, rnd).copyInto(it) }
        s.add { frame(0, 0, 4.0, rnd).copyInto(it) }
        val out = ByteArrayOutputStream()
        val max = s.write(out, scale = 4)
        assertEquals(w * h * 2, out.size())
        val bytes = out.toByteArray()
        val first = (bytes[0].toInt() and 0xFF) or ((bytes[1].toInt() and 0xFF) shl 8)
        assertEquals(s.value(0, 4), first)
        assertTrue(max <= white * 4)
    }
}
