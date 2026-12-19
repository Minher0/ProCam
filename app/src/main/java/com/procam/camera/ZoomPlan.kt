package com.procam.camera

/**
 * A camera on one side of the phone that the zoom can move to, with its magnification at zoom 1
 * ([base], relative to the main camera) and its zoom-ratio range.
 */
data class ZoomCamera(val cameraId: String, val base: Float, val minZoom: Float, val maxZoom: Float) {
    val minMagnification: Float get() = base * minZoom
    val maxMagnification: Float get() = base * maxZoom
}

/**
 * One zoom scale across separate cameras, as one lens with several focal lengths: each camera
 * takes over from its own magnification, so a wider camera is never cropped past the next one (an
 * ultra-wide is only used below 1x).
 */
object ZoomPlan {

    /** Below a camera's base, it keeps the picture down to this fraction before handing over, so a
     *  pinch hovering around 1x does not reopen cameras back and forth. */
    const val HYSTERESIS = 0.03f

    /**
     * Camera and zoom ratio for [target] magnification, starting from [currentId]. Without
     * [canSwitch] (while recording) the current camera only clamps. Null when [currentId] is not
     * one of [cameras] (a macro module, for one).
     */
    fun choose(cameras: List<ZoomCamera>, currentId: String?, target: Float, canSwitch: Boolean): Pair<String, Float>? {
        val sorted = cameras.sortedBy { it.base }
        val current = sorted.firstOrNull { it.cameraId == currentId } ?: return null
        fun on(c: ZoomCamera, magnification: Float) = c.cameraId to (magnification / c.base).coerceIn(c.minZoom, c.maxZoom)
        if (!canSwitch || sorted.size == 1) return on(current, target)
        val t = target.coerceIn(sorted.first().minMagnification, sorted.last().maxMagnification)
        val owner = sorted.lastOrNull { t >= it.base } ?: sorted.first()
        // Just under the current camera's base: stay, at its widest.
        if (owner.base < current.base && t >= current.base * (1f - HYSTERESIS)) return on(current, t)
        return on(owner, t)
    }

    /** Full magnification range across [cameras]. */
    fun range(cameras: List<ZoomCamera>): ClosedFloatingPointRange<Float>? {
        if (cameras.isEmpty()) return null
        return cameras.minOf { it.minMagnification }..cameras.maxOf { it.maxMagnification }
    }
}
