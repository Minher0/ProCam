package com.procam.camera

import kotlin.math.PI
import kotlin.math.tan

/**
 * The OIS lens's movements estimated from the gyroscope, for phones that keep optical
 * stabilisation on while filming for Gyroflow but do not report where the lens is
 * (STATISTICS_OIS_SAMPLES).
 *
 * The OIS steadies the image against the hand's quick tremor, not against deliberate moves: its
 * controller follows the rotation's fast part (a high-pass filter on the angle, [CUTOFF_HZ]) and
 * shifts the image by as much the other way, within its travel ([MAX_ANGLE_RAD]), and lets a
 * steady pan through, answering only the tremor on top of it ([PAN_RATE]). This replays
 * that on the gyroscope's samples and gives the shifts it made, in active-array pixels, as the
 * camera would have reported them. Gyroflow undoes them, then stabilises the rest with the gyro.
 *
 * It is a model of a controller whose exact tuning is the maker's: the image carries a little less
 * blur than with the OIS off, and the stabilisation can leave a slight residual shake.
 */
object OisEstimate {
    /** Rotations slower than this go through: they are the photographer's moves. */
    const val CUTOFF_HZ = 0.5
    /** The OIS's travel, as an angle: about ±1.2° on phones. */
    const val MAX_ANGLE_RAD = 0.021
    /**
     * Pan detection: turning steadily faster than this (rad/s, about 6°/s), the controller only
     * answers the tremor on top of the turn, instead of holding the lens against its stop.
     */
    const val PAN_RATE = 0.1
    /** Time constant of the rate the pan detection looks at (s). */
    private const val PAN_SMOOTHING_S = 0.15

    /**
     * Shifts of the image content (x right, y down, active-array pixels) the OIS made against the
     * rotation in [gyro] (rad/s, device axes), for a lens of [focalMm] on pixels [pitchMm] wide.
     */
    fun shifts(gyro: MotionSeries, focalMm: Float, pitchMm: Float, sensorOrientation: Int, front: Boolean): MotionSeries {
        val m = GyroflowProto.cameraAxes(sensorOrientation, front)
        val f = focalMm.toDouble() / pitchMm
        val rc = 1.0 / (2 * PI * CUTOFF_HZ)
        val out = MotionSeries()
        // The rotation's fast part about the camera's x and y axes: what the OIS answers.
        var hx = 0.0
        var hy = 0.0
        // The steady part of the rotation rate, for the pan detection.
        var px = 0.0
        var py = 0.0
        for (i in 0 until gyro.size) {
            val dt = if (i == 0) 0.0 else ((gyro.t[i] - gyro.t[i - 1]) / 1e9).coerceIn(0.0, 0.05)
            val wx = gyro.v[3 * i].toDouble()
            val wy = gyro.v[3 * i + 1].toDouble()
            val wz = gyro.v[3 * i + 2].toDouble()
            val cx = m[0][0] * wx + m[0][1] * wy + m[0][2] * wz
            val cy = m[1][0] * wx + m[1][1] * wy + m[1][2] * wz
            val k = dt / (PAN_SMOOTHING_S + dt)
            px += (cx - px) * k
            py += (cy - py) * k
            val panning = px * px + py * py > PAN_RATE * PAN_RATE
            val ix = if (panning) cx - px else cx
            val iy = if (panning) cy - py else cy
            val a = rc / (rc + dt)
            hx = (a * (hx + ix * dt)).coerceIn(-MAX_ANGLE_RAD, MAX_ANGLE_RAD)
            hy = (a * (hy + iy * dt)).coerceIn(-MAX_ANGLE_RAD, MAX_ANGLE_RAD)
            // Turning about the camera's y axis moves the content by -f·angle along x, about its x
            // axis by +f·angle along y; the OIS moves it back by as much.
            out.add(gyro.t[i], (f * tan(hy)).toFloat(), (-f * tan(hx)).toFloat(), 0f)
        }
        return out
    }
}
