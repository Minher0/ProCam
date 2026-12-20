package com.procam.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class NightMergeTest {

    /** A textured scene in proxy coordinates: smooth gradients, blobs and sharp edges. */
    private fun scene(x: Double, y: Double): Double {
        var v = 200 + 80 * sin(x / 23.0) * cos(y / 17.0) + 60 * sin((x + 2 * y) / 9.0)
        // Edges softened over a couple of pixels, as a lens renders them.
        v += 120 * smooth(sin(x * Math.PI / 31) * sin(y * Math.PI / 29) * 6)
        v += 200 * smooth((20 - Math.hypot(x - 120, y - 90)) * 1.5)
        return v
    }

    private class Truth(val motion: FrameMotion, val moving: Boolean)

    /**
     * A Bayer frame (2w x 2h) whose content at reference position p is at R(p - c) + c + t, with
     * Gaussian noise [sigma]; a bright square moves in it when [moving].
     */
    private fun bayerFrame(w: Int, h: Int, truth: Truth, sigma: Double, rnd: Random): ShortArray {
        val m = truth.motion
        val cx = (w - 1) / 2.0
        val cy = (h - 1) / 2.0
        val c = cos(-m.angle)
        val s = sin(-m.angle)
        val out = ShortArray(4 * w * h)
        for (qy in 0 until h) for (qx in 0 until w) {
            // Inverse motion: which reference position is seen here.
            val ux = qx - cx - m.dx
            val uy = qy - cy - m.dy
            val rx = c * ux - s * uy + cx
            val ry = s * ux + c * uy + cy
            var base = scene(rx, ry)
            if (truth.moving && qx in 40..70 && qy in 120..150) base += 400
            for (p in 0 until 4) {
                val gain = doubleArrayOf(0.6, 1.0, 1.0, 0.5)[p]
                val v = base * gain + rnd.nextGaussian() * sigma
                out[(2 * qy + (p shr 1)) * 2 * w + 2 * qx + (p and 1)] = v.coerceIn(0.0, 1023.0).toInt().toShort()
            }
        }
        return out
    }

    @Test
    fun alignsShiftAndRotationAndRemovesNoise() {
        val w = 320
        val h = 240
        val rnd = Random(1)
        val sigma = 40.0
        val truths = listOf(
            Truth(FrameMotion(0.0, 0.0, 0.0), false),
            Truth(FrameMotion(3.4, -2.1, 0.004), false),
            Truth(FrameMotion(-5.2, 1.6, -0.006), false),
            Truth(FrameMotion(1.3, 4.8, 0.002), true),
            Truth(FrameMotion(-2.7, -3.9, 0.005), false),
            Truth(FrameMotion(6.1, 0.4, -0.003), false),
        )
        val merge = BayerNightMerge(2 * w, 2 * h, 1023)
        for (t in truths) merge.add(bayerFrame(w, h, t, sigma, rnd))

        // The estimated motions match the truth within a fraction of a pixel (the noise here is
        // night-level on a small frame; noise-free, they match to a thousandth).
        for ((est, t) in merge.motions.zip(truths.drop(1))) {
            assertEquals(t.motion.dx, est.dx, 0.3)
            assertEquals(t.motion.dy, est.dy, 0.3)
            assertEquals(t.motion.angle, est.angle, 0.0015)
        }

        // Noise against the clean reference, away from the edges and the moving square.
        var errMerged = 0.0
        var errSingle = 0.0
        var n = 0
        val single = bayerFrame(w, h, truths[0], sigma, Random(99))
        for (qy in 20 until h - 20) for (qx in 20 until w - 20) {
            if (qx in 30..80 && qy in 110..160) continue
            val truth = scene(qx.toDouble(), qy.toDouble())
            val i = (2 * qy + 1) * 2 * w + 2 * qx // a green sample
            errMerged += sq(merge.value(2 * qx, 2 * qy + 1) / merge.scale.toDouble() - truth)
            errSingle += sq((single[i].toInt() and 0xFFFF) - truth)
            n++
        }
        val rmsMerged = sqrt(errMerged / n)
        val rmsSingle = sqrt(errSingle / n)
        assertTrue("merged $rmsMerged vs single $rmsSingle", rmsMerged < rmsSingle * 0.6)

        // Where the square moved in one frame, no ghost: close to the plain scene.
        var ghost = 0.0
        var g = 0
        for (qy in 125..145) for (qx in 45..65) {
            ghost += merge.value(2 * qx, 2 * qy + 1) / merge.scale.toDouble() - scene(qx.toDouble(), qy.toDouble())
            g++
        }
        assertTrue("ghost ${ghost / g}", ghost / g < 25)
    }

    @Test
    fun alignsExactlyWithoutNoise() {
        val w = 320
        val h = 240
        val truths = listOf(Truth(FrameMotion(0.0, 0.0, 0.0), false), Truth(FrameMotion(3.4, -2.1, 0.004), false), Truth(FrameMotion(-0.5, 0.7, -0.006), true))
        val merge = BayerNightMerge(2 * w, 2 * h, 1023)
        for (t in truths) merge.add(bayerFrame(w, h, t, 0.0, Random(0)))
        for ((est, t) in merge.motions.zip(truths.drop(1))) {
            assertEquals(t.motion.dx, est.dx, 0.01)
            assertEquals(t.motion.dy, est.dy, 0.01)
            assertEquals(t.motion.angle, est.angle, 0.0001)
        }
    }

    @Test
    fun yuvMergeKeepsAStillSceneAndAveragesNoise() {
        val w = 320
        val h = 240
        val rnd = Random(3)
        val merge = YuvNightMerge(w, h)
        val truthY = ByteArray(w * h) { k -> (scene((k % w) / 2.0, (k / w) / 2.0) / 4).toInt().coerceIn(0, 255).toByte() }
        repeat(5) {
            val y = ByteArray(w * h) { k -> ((truthY[k].toInt() and 0xFF) + rnd.nextGaussian() * 12).toInt().coerceIn(0, 255).toByte() }
            val u = ByteArray(w * h / 4) { 128.toByte() }
            val v = ByteArray(w * h / 4) { 120.toByte() }
            merge.add(y, u, v)
        }
        val out = merge.nv21(toned = false)
        var err = 0.0
        var n = 0
        for (yy in 20 until h - 20) for (x in 20 until w - 20) {
            err += sq((out[yy * w + x].toInt() and 0xFF) - (truthY[yy * w + x].toInt() and 0xFF).toDouble())
            n++
        }
        assertTrue("rms ${sqrt(err / n)}", sqrt(err / n) < 12 * 0.65)
        // Chroma comes out as V then U.
        assertEquals(120, out[w * h].toInt() and 0xFF)
        assertEquals(128, out[w * h + 1].toInt() and 0xFF)
    }

    private fun sq(v: Double) = v * v

    private fun smooth(t: Double) = 1 / (1 + Math.exp(-t))
}

class NightPlanTest {
    private val isos = 50..3200
    private val times = 83_000L..1_000_000_000L

    @Test
    fun darkSceneHandheldWithOis() {
        // The meter chose 1/15 s at ISO 3200 (the viewfinder's limit).
        val p = NightPlan.from(3200, 66_000_000L, isos, times, ois = true)
        assertEquals(125_000_000L, p.exposureNs)
        assertEquals(2382, p.iso)
        assertEquals(8, p.frames)
    }

    @Test
    fun noOisKeepsExposuresShort() {
        val p = NightPlan.from(1600, 33_000_000L, isos, times, ois = false)
        assertEquals(66_000_000L, p.exposureNs)
        assertEquals(6, p.frames)
    }

    @Test
    fun brightSceneUsesTheLowestIso() {
        val p = NightPlan.from(50, 5_000_000L, isos, times, ois = true)
        assertEquals(50, p.iso)
        assertEquals(7_050_000L, p.exposureNs)
        assertEquals(3, p.frames)
    }
}
