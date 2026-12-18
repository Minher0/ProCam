package com.procam.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.RggbChannelVector
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow

/**
 * Converts a colour temperature into white-balance gains for this sensor, using the DNG colour
 * model the camera publishes (colour matrices for two reference illuminants, interpolated by
 * inverse temperature). Falls back to a generic black-body estimate when the device publishes no
 * calibration.
 */
class ColorTemperatureModel(
    private val matrix1: Array<DoubleArray>?,
    private val matrix2: Array<DoubleArray>?,
    private val calibration1: Array<DoubleArray>?,
    private val calibration2: Array<DoubleArray>?,
    private val illuminant1K: Double,
    private val illuminant2K: Double,
) {
    /** Gains (R, G_even, G_odd, B) that render a surface lit at [kelvin] as neutral. */
    fun gainsFor(kelvin: Int): RggbChannelVector {
        val n = cameraNeutral(kelvin.toDouble())
        val g = n[1]
        val r = (g / n[0]).toFloat().coerceIn(0.25f, 8f)
        val b = (g / n[2]).toFloat().coerceIn(0.25f, 8f)
        return RggbChannelVector(r, 1f, 1f, b)
    }

    /** Estimates the temperature that auto white balance picked, from its gains. */
    fun estimateKelvin(gains: RggbChannelVector): Int {
        val target = ln(gains.red.toDouble() / gains.blue.toDouble().coerceAtLeast(1e-3))
        var best = 5500
        var bestD = Double.MAX_VALUE
        for (k in 2000..10000 step 100) {
            val n = cameraNeutral(k.toDouble())
            val ratio = ln((n[1] / n[0]) / (n[1] / n[2]))
            val d = abs(ratio - target)
            if (d < bestD) { bestD = d; best = k }
        }
        return best
    }

    internal fun cameraNeutral(kelvin: Double): DoubleArray {
        val xyz = whitePointXyz(kelvin)
        if (matrix1 == null) return blackBodyNeutral(kelvin)
        val m = interpolatedMatrix(kelvin)
        val n = mul(m, xyz)
        if (n.any { it <= 1e-6 }) return blackBodyNeutral(kelvin)
        return n
    }

    private fun interpolatedMatrix(kelvin: Double): Array<DoubleArray> {
        val cm1 = withCalibration(matrix1!!, calibration1)
        val cm2 = matrix2?.let { withCalibration(it, calibration2) } ?: return cm1
        val lo = minOf(illuminant1K, illuminant2K)
        val hi = maxOf(illuminant1K, illuminant2K)
        val k = kelvin.coerceIn(lo, hi)
        // Weight by inverse temperature, as the DNG specification does.
        val w = if (hi == lo) 0.0 else (1.0 / k - 1.0 / hi) / (1.0 / lo - 1.0 / hi)
        val (low, high) = if (illuminant1K <= illuminant2K) cm1 to cm2 else cm2 to cm1
        return Array(3) { r -> DoubleArray(3) { c -> w * low[r][c] + (1 - w) * high[r][c] } }
    }

    private fun withCalibration(m: Array<DoubleArray>, cal: Array<DoubleArray>?): Array<DoubleArray> =
        if (cal == null) m else mulM(cal, m)

    companion object {
        fun from(chars: CameraCharacteristics): ColorTemperatureModel {
            fun read(t: ColorSpaceTransform?): Array<DoubleArray>? = t?.let { cst ->
                Array(3) { r -> DoubleArray(3) { c -> cst.getElement(c, r).toDouble() } }
            }
            return ColorTemperatureModel(
                matrix1 = read(chars.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1)),
                matrix2 = read(chars.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM2)),
                calibration1 = read(chars.get(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM1)),
                calibration2 = read(chars.get(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM2)),
                illuminant1K = illuminantKelvin(chars.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1)?.toInt()),
                illuminant2K = illuminantKelvin(chars.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2)?.toInt()),
            )
        }

        /** Temperatures of the EXIF light sources Camera2 reports for its reference illuminants. */
        fun illuminantKelvin(code: Int?): Double = when (code) {
            1, 9, 18, 20 -> 5500.0   // daylight, fine weather, D55
            2, 14 -> 4150.0          // fluorescent, cool white
            3, 17 -> 2856.0          // tungsten, standard light A
            4 -> 5500.0              // flash
            10 -> 6500.0             // cloudy
            11 -> 7500.0             // shade
            12 -> 6430.0             // daylight fluorescent
            13 -> 5000.0             // day white fluorescent
            15 -> 3450.0             // white fluorescent
            19 -> 4874.0             // standard light B
            21 -> 6504.0             // D65
            22 -> 7504.0             // D75
            23 -> 5003.0             // D50
            24 -> 3200.0             // ISO studio tungsten
            else -> 6504.0
        }

        /** CIE xy of the Planckian locus (Kim et al. approximation), as XYZ with Y = 1. */
        fun whitePointXyz(kelvin: Double): DoubleArray {
            val t = kelvin.coerceIn(1667.0, 25000.0)
            val x = if (t <= 4000) {
                -0.2661239e9 / t.pow(3) - 0.2343589e6 / t.pow(2) + 0.8776956e3 / t + 0.179910
            } else {
                -3.0258469e9 / t.pow(3) + 2.1070379e6 / t.pow(2) + 0.2226347e3 / t + 0.240390
            }
            val y = when {
                t <= 2222 -> -1.1063814 * x.pow(3) - 1.34811020 * x.pow(2) + 2.18555832 * x - 0.20219683
                t <= 4000 -> -0.9549476 * x.pow(3) - 1.37418593 * x.pow(2) + 2.09137015 * x - 0.16748867
                else -> 3.0817580 * x.pow(3) - 5.87338670 * x.pow(2) + 3.75112997 * x - 0.37001483
            }
            return doubleArrayOf(x / y, 1.0, (1 - x - y) / y)
        }

        /** Generic sRGB-ish estimate used when the sensor publishes no colour matrices. */
        fun blackBodyNeutral(kelvin: Double): DoubleArray {
            val xyz = whitePointXyz(kelvin)
            val r = 3.2406 * xyz[0] - 1.5372 * xyz[1] - 0.4986 * xyz[2]
            val g = -0.9689 * xyz[0] + 1.8758 * xyz[1] + 0.0415 * xyz[2]
            val b = 0.0557 * xyz[0] - 0.2040 * xyz[1] + 1.0570 * xyz[2]
            return doubleArrayOf(r.coerceAtLeast(1e-3), g.coerceAtLeast(1e-3), b.coerceAtLeast(1e-3))
        }

        private fun mul(m: Array<DoubleArray>, v: DoubleArray) =
            DoubleArray(3) { r -> m[r][0] * v[0] + m[r][1] * v[1] + m[r][2] * v[2] }

        private fun mulM(a: Array<DoubleArray>, b: Array<DoubleArray>) =
            Array(3) { r -> DoubleArray(3) { c -> (0..2).sumOf { a[r][it] * b[it][c] } } }
    }
}
