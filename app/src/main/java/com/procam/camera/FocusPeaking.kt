package com.procam.camera

import kotlin.math.sqrt

/** Colour of the focus-peaking outlines, chosen so it stands out from the scene. */
enum class PeakingColor(val argb: Int) {
    AMBER(0xFFFFB340.toInt()),
    GREEN(0xFF30D158.toInt()),
    MAGENTA(0xFFFF2DD1.toInt()),
}

/**
 * Focus peaking: paints the sharp edges of the image, the ones in the plane of focus. Edge
 * strength is a Sobel gradient of luma, divided by 4 so a sharp step of height h (0..1) scores h.
 * A defocused edge spreads the same step over many pixels and scores far less, as does sensor
 * noise once the camera's noise reduction has run. Shared by the GPU shader and the CPU fallback.
 */
object FocusPeaking {
    /** GPU threshold, on the full-resolution preview. */
    const val THRESHOLD = 0.11f
    /** CPU threshold (of 255), on a copy about 4x smaller where edges look a little sharper. */
    const val CPU_THRESHOLD = 31

    /** Fills [luma] (0..255) from ARGB [pixels]. */
    fun luma(pixels: IntArray, luma: IntArray) {
        for (i in pixels.indices) {
            val c = pixels[i]
            luma[i] = (2126 * ((c shr 16) and 0xFF) + 7152 * ((c shr 8) and 0xFF) + 722 * (c and 0xFF)) / 10000
        }
    }

    /** Edge strength (0..255) at (x, y), edges clamped. */
    fun strength(luma: IntArray, w: Int, h: Int, x: Int, y: Int): Int {
        val x0 = if (x > 0) x - 1 else 0
        val x1 = if (x < w - 1) x + 1 else w - 1
        val r0 = (if (y > 0) y - 1 else 0) * w
        val r1 = y * w
        val r2 = (if (y < h - 1) y + 1 else h - 1) * w
        val tl = luma[r0 + x0]; val t = luma[r0 + x]; val tr = luma[r0 + x1]
        val l = luma[r1 + x0]; val r = luma[r1 + x1]
        val bl = luma[r2 + x0]; val b = luma[r2 + x]; val br = luma[r2 + x1]
        val gx = (tr + 2 * r + br) - (tl + 2 * l + bl)
        val gy = (bl + 2 * b + br) - (tl + 2 * t + tr)
        return (sqrt((gx * gx + gy * gy).toFloat()) * 0.25f).toInt()
    }

    /** Fills [out] with [color] on sharp edges of [pixels] and transparent elsewhere (CPU fallback). */
    fun mask(pixels: IntArray, w: Int, h: Int, color: Int, out: IntArray, scratch: IntArray = IntArray(pixels.size), threshold: Int = CPU_THRESHOLD) {
        luma(pixels, scratch)
        for (y in 0 until h) {
            for (x in 0 until w) {
                out[y * w + x] = if (strength(scratch, w, h, x, y) >= threshold) color else 0
            }
        }
    }
}

/**
 * The viewfinder's GPU assists in one AGSL pass over the live preview, so each reads the real
 * image: peaking never outlines the exposure stripes and the stripes never flag peaking colour.
 */
object ViewfinderShader {
    const val AGSL = """
        uniform shader content;
        uniform float2 size;
        uniform float exposure;
        uniform float stripe;
        uniform float peaking;
        uniform float threshold;
        uniform float stepPx;
        uniform float4 peakColor;

        float luma(float2 p) {
            float4 c = float4(content.eval(clamp(p, float2(0.5), size - float2(0.5))));
            return 0.2126 * c.r + 0.7152 * c.g + 0.0722 * c.b;
        }

        half4 main(float2 p) {
            float4 c = float4(content.eval(p));
            if (peaking > 0.5) {
                float d = stepPx;
                float tl = luma(p + float2(-d, -d));
                float t  = luma(p + float2(0.0, -d));
                float tr = luma(p + float2(d, -d));
                float l  = luma(p + float2(-d, 0.0));
                float r  = luma(p + float2(d, 0.0));
                float bl = luma(p + float2(-d, d));
                float b  = luma(p + float2(0.0, d));
                float br = luma(p + float2(d, d));
                float gx = (tr + 2.0 * r + br) - (tl + 2.0 * l + bl);
                float gy = (bl + 2.0 * b + br) - (tl + 2.0 * t + tr);
                if (sqrt(gx * gx + gy * gy) * 0.25 >= threshold) return half4(peakColor);
            }
            if (exposure > 0.5 && fract((p.x + p.y) / stripe) < 0.5) {
                float hi = max(c.r, max(c.g, c.b));
                float y = 0.2126 * c.r + 0.7152 * c.g + 0.0722 * c.b;
                if (hi >= 0.98) return half4(1.0, 0.231, 0.188, 1.0);
                if (y <= 0.031) return half4(0.039, 0.518, 1.0, 1.0);
            }
            return half4(c);
        }
    """
}
