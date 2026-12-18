package com.procam.camera

/**
 * Exposure check: which pixels are clipped. Shared by the GPU shader ([ViewfinderShader], Android 13+) and the CPU
 * fallback so both mark exactly the same zones.
 */
object ExposureCheck {
    /** A channel at or above this (of 255) has no detail left: overexposed. */
    const val OVER = 250
    /** Luma at or below this (of 255) is crushed to black: underexposed. */
    const val UNDER = 8

    const val RED = 0xFFFF3B30.toInt()
    const val BLUE = 0xFF0A84FF.toInt()

    /** Classifies one ARGB pixel: 1 over, -1 under, 0 fine. */
    fun classify(argb: Int): Int {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        if (maxOf(r, g, b) >= OVER) return 1
        val luma = (2126 * r + 7152 * g + 722 * b) / 10000
        return if (luma <= UNDER) -1 else 0
    }

    /** Fills [out] with red, blue or transparent for each pixel of [pixels] (CPU fallback). */
    fun mask(pixels: IntArray, out: IntArray) {
        for (i in pixels.indices) {
            out[i] = when (classify(pixels[i])) {
                1 -> RED
                -1 -> BLUE
                else -> 0
            }
        }
    }
}
