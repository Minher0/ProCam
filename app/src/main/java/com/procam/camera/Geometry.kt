package com.procam.camera

import android.graphics.Rect
import androidx.exifinterface.media.ExifInterface

/** Pure geometry helpers, kept free of Android framework state so they are unit-testable. */
object Geometry {

    /** Snaps an OrientationEventListener angle to 0, 90, 180 or 270. */
    fun snapOrientation(degrees: Int, previous: Int): Int {
        if (degrees < 0) return previous
        // Hysteresis: only leave the current quadrant when 15 degrees past the boundary.
        val diff = ((degrees - previous + 540) % 360) - 180
        if (kotlin.math.abs(diff) < 60) return previous
        return ((degrees + 45) / 90 * 90) % 360
    }

    /** Rotation to write into JPEG_ORIENTATION / DNG for a device held at [deviceDegrees]. */
    fun jpegOrientation(sensorOrientation: Int, deviceDegrees: Int, front: Boolean): Int {
        val d = if (front) -deviceDegrees else deviceDegrees
        return (sensorOrientation + d + 360) % 360
    }

    fun exifOrientation(rotation: Int): Int = when (rotation) {
        90 -> ExifInterface.ORIENTATION_ROTATE_90
        180 -> ExifInterface.ORIENTATION_ROTATE_180
        270 -> ExifInterface.ORIENTATION_ROTATE_270
        else -> ExifInterface.ORIENTATION_NORMAL
    }

    /**
     * Maps a point on the portrait viewfinder (0..1 on both axes) to normalized sensor coordinates,
     * undoing the sensor rotation and, for the front camera, the preview mirror.
     */
    fun viewToSensor(x: Float, y: Float, sensorOrientation: Int, front: Boolean): Pair<Float, Float> {
        val vx = if (front) 1f - x else x
        return when (sensorOrientation) {
            90 -> y to 1f - vx
            180 -> 1f - vx to 1f - y
            270 -> 1f - y to vx
            else -> vx to y
        }
    }

    /** Area of the active array the camera currently reads, for a centred digital zoom. */
    fun cropRegion(active: Rect, zoom: Float): Rect {
        val z = zoom.coerceAtLeast(1f)
        val w = (active.width() / z).toInt()
        val h = (active.height() / z).toInt()
        val l = active.left + (active.width() - w) / 2
        val t = active.top + (active.height() - h) / 2
        return Rect(l, t, l + w, t + h)
    }

    /**
     * Metering rectangle in active-array coordinates around a normalized sensor point. Pass the
     * crop region as [crop] when zooming with SCALER_CROP_REGION; with CONTROL_ZOOM_RATIO the
     * active array already stands for the zoomed field of view, so pass [active] itself.
     */
    fun meteringRect(active: Rect, crop: Rect, sx: Float, sy: Float, fraction: Float = 0.12f): Rect {
        val half = (minOf(crop.width(), crop.height()) * fraction / 2f).toInt().coerceAtLeast(16)
        val cx = crop.left + (sx.coerceIn(0f, 1f) * crop.width()).toInt()
        val cy = crop.top + (sy.coerceIn(0f, 1f) * crop.height()).toInt()
        return Rect(
            (cx - half).coerceIn(active.left, active.right - 1),
            (cy - half).coerceIn(active.top, active.bottom - 1),
            (cx + half).coerceIn(active.left + 1, active.right),
            (cy + half).coerceIn(active.top + 1, active.bottom),
        )
    }
}
