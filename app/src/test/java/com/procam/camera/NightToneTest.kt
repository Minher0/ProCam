package com.procam.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NightToneTest {
    private val w = 256
    private val h = 192
    private val scale = 64

    /** A picture whose luma is [luma] (0..255) at each pixel, neutral colour. */
    private fun toned(frames: Int = 6, luma: (Int, Int) -> Int): ByteArray {
        val y = ShortArray(w * h) { (luma(it % w, it / w) * scale).toShort() }
        val c = ShortArray(w * h / 4) { (128 * scale).toShort() }
        return NightTone.nv21(w, h, y, c, c.copyOf(), scale, frames)
    }

    private fun lumaAt(out: ByteArray, x: Int, y: Int) = out[y * w + x].toInt() and 0xFF

    @Test fun darkSceneIsBrightened() {
        val out = toned { _, _ -> 30 }
        val v = lumaAt(out, w / 2, h / 2)
        assertTrue("a dark night scene comes out lighter: $v", v > 50)
        // Still a night picture: not pushed to daylight.
        assertTrue("$v", v < 120)
    }

    @Test fun moreFramesAllowMoreGain() {
        val few = lumaAt(toned(frames = 3) { _, _ -> 12 }, w / 2, h / 2)
        val many = lumaAt(toned(frames = 8) { _, _ -> 12 }, w / 2, h / 2)
        assertTrue("$few < $many", few < many)
        assertTrue(NightTone.maxGain(8) <= NightTone.MAX_GAIN)
    }

    @Test fun brightSceneKeepsItsMidtones() {
        val out = toned { _, _ -> 150 }
        assertEquals(150f, lumaAt(out, w / 2, h / 2).toFloat(), 6f)
    }

    @Test fun lightsKeepTheirDetail() {
        // A dark street with a bright lamp, itself with detail (240 and 250).
        val out = toned { x, y ->
            val lamp = x in 100..140 && y in 80..120
            if (lamp) (if ((x + y) % 2 == 0) 240 else 250) else 20
        }
        val a = lumaAt(out, 120, 100)
        val b = lumaAt(out, 121, 100)
        assertTrue("the lamp stays bright: $a $b", minOf(a, b) > 200)
        assertTrue("and keeps its texture: $a $b", a != b)
        assertTrue("the street opens up", lumaAt(out, 10, 10) > 30)
    }

    @Test fun neutralStaysNeutral() {
        val out = toned { x, _ -> 10 + x / 2 }
        for (k in 0 until w * h / 2) assertEquals(128, out[w * h + k].toInt() and 0xFF)
    }

    @Test fun shoulderIsSmoothAndBounded() {
        assertEquals(0.5f, NightTone.shoulder(0.5f), 1e-6f)
        assertTrue(NightTone.shoulder(3f) <= 1f)
        assertTrue(NightTone.shoulder(1.2f) > NightTone.shoulder(1f))
    }
}
