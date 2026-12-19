package com.procam.camera

import kotlin.math.roundToInt

/** A night burst: [frames] exposures of [exposureNs] at [iso]. */
data class NightPlan(val frames: Int, val iso: Int, val exposureNs: Long) {
    companion object {
        /** Longest exposure held by hand: with optical stabilisation, and without. */
        const val HANDHELD_OIS_NS = 125_000_000L
        const val HANDHELD_NS = 66_000_000L
        private const val SHORTEST_NS = 33_000_000L
        /** The burst lasts at most this long, so the hand and the scene move little. */
        private const val BURST_NS = 2_400_000_000L
        /** Night pictures come out a little brighter than the meter: +0.5 EV. */
        private const val BRIGHTER = 1.41

        /**
         * From what auto-exposure chose ([iso], [exposureNs]): longer exposures than the
         * viewfinder's, as long as a hand holds, at the ISO that keeps the picture as bright
         * (plus half a stop), and more frames the higher the ISO, since merging them is what
         * removes the noise.
         */
        fun from(iso: Int, exposureNs: Long, isoRange: IntRange, exposureRange: LongRange, ois: Boolean): NightPlan {
            val target = iso.toDouble() * exposureNs * BRIGHTER
            val longest = minOf(if (ois) HANDHELD_OIS_NS else HANDHELD_NS, exposureRange.last)
            var t = (exposureNs * 2).coerceIn(minOf(SHORTEST_NS, longest), longest)
            var i = (target / t).roundToInt()
            if (i < isoRange.first) {
                // Bright enough: shorter exposures at the lowest ISO.
                i = isoRange.first
                t = (target / i).toLong().coerceIn(exposureRange.first, longest)
            }
            i = i.coerceIn(isoRange.first, isoRange.last)
            val frames = when {
                i <= 200 -> 3
                i <= 800 -> 4
                i <= 1600 -> 6
                else -> 8
            }.coerceAtMost((BURST_NS / t).toInt().coerceAtLeast(3))
            return NightPlan(frames, i, t)
        }
    }
}
