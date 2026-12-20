package com.procam.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

class OisEstimateTest {
    private val focalMm = 6.14f
    private val pitchMm = 0.0006f
    private val f = focalMm / pitchMm

    /** 200 Hz gyro for [seconds], the rate about the device's (x, y, z) at time t. */
    private fun gyro(seconds: Double, rate: (Double) -> Triple<Double, Double, Double>): MotionSeries {
        val s = MotionSeries()
        val n = (seconds * 200).toInt()
        for (i in 0 until n) {
            val t = i / 200.0
            val (x, y, z) = rate(t)
            s.add((t * 1e9).toLong(), x.toFloat(), y.toFloat(), z.toFloat())
        }
        return s
    }

    @Test fun tremorIsCountered() {
        // Hand tremor: ±0.003 rad at 6 Hz about the device's x axis (tilting up and down).
        val amp = 0.003
        val w = 2 * PI * 6
        val series = gyro(3.0) { t -> Triple(amp * w * cos(w * t), 0.0, 0.0) }
        val out = OisEstimate.shifts(series, focalMm, pitchMm, sensorOrientation = 90, front = false)
        // Sensor at 90°: tilting about the device's x moves the content along the sensor's x by
        // f·angle; the OIS moves it back. Compare over the last second, once settled.
        var worst = 0.0
        for (i in out.size - 200 until out.size) {
            val angle = amp * sin(w * i / 200.0)
            val expected = -f * angle
            worst = maxOf(worst, abs(out.v[3 * i] - expected))
            assertTrue(abs(out.v[3 * i + 1]) < 0.05f * f * amp)
        }
        assertTrue("worst ${worst / (f * amp)} of the amplitude", worst < 0.2 * f * amp)
    }

    @Test fun aSteadyPanGoesThrough() {
        // Turning at 0.3 rad/s about the device's y axis for 3 s: the photographer's move.
        val out = OisEstimate.shifts(gyro(3.0) { Triple(0.0, 0.3, 0.0) }, focalMm, pitchMm, 90, false)
        val last = abs(out.v[3 * (out.size - 1) + 1])
        val travel = f * tan(OisEstimate.MAX_ANGLE_RAD)
        assertTrue("the lens recentres during a pan: $last of $travel", last < 0.3 * travel)
    }

    @Test fun travelIsLimited() {
        val w = 2 * PI * 4
        val out = OisEstimate.shifts(gyro(2.0) { t -> Triple(0.08 * w * cos(w * t), 0.08 * w * sin(w * t), 0.0) }, focalMm, pitchMm, 90, false)
        val travel = f * tan(OisEstimate.MAX_ANGLE_RAD) * 1.001
        for (i in 0 until out.size) assertTrue(abs(out.v[3 * i]) <= travel && abs(out.v[3 * i + 1]) <= travel)
    }

    @Test fun estimatedOnlyWhenTheFramesSayOisWasOn() {
        val camera = GyroflowCamera("b", "m", "l", 4096, 3072, 4096, 3072, 4096 * pitchMm, 3072 * pitchMm, 90, false, 30, 90)
        val series = gyro(1.0) { Triple(0.01, 0.0, 0.0) }
        fun frames(ois: Boolean?) = (0 until 30).map { FrameRecord(it * 33_333_333L, 1L, 1L, 1f, focalMm, 100, ois) }
        assertNull(GyroflowCapture.estimatedOis(frames(false), series, camera))
        assertNull(GyroflowCapture.estimatedOis(frames(null), series, camera))
        assertNotNull(GyroflowCapture.estimatedOis(frames(true), series, camera))
        assertNull(GyroflowCapture.estimatedOis(frames(true), series, camera.copy(front = true)))
        assertEquals(series.size, GyroflowCapture.estimatedOis(frames(true), series, camera)!!.size)
    }
}
