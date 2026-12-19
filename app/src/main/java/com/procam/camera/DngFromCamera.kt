package com.procam.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.params.ColorSpaceTransform
import android.media.Image
import android.os.Build
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Collects what [DngWriter] needs from a RAW_SENSOR frame and its Camera2 metadata. */
object DngFromCamera {

    fun build(image: Image, chars: CameraCharacteristics, result: CaptureResult, rotation: Int, takenAt: Long): DngData =
        build(image.width, image.height, chars, result, rotation, takenAt, writePixels = { out -> writePixels(image, out) })

    /**
     * Metadata for a [width] x [height] frame whose samples [writePixels] produces. A stacked frame
     * passes its [sampleScale] (samples were multiplied to keep the averaging's precision) and how
     * many frames were averaged ([frames]), which divides the noise.
     */
    fun build(
        width: Int,
        height: Int,
        chars: CameraCharacteristics,
        result: CaptureResult,
        rotation: Int,
        takenAt: Long,
        writePixels: (OutputStream) -> Int,
        sampleScale: Int = 1,
        frames: Double = 1.0,
    ): DngData {
        val cfa = when (chars.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT)) {
            CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB -> intArrayOf(0, 1, 1, 2)
            CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GRBG -> intArrayOf(1, 0, 2, 1)
            CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GBRG -> intArrayOf(1, 2, 0, 1)
            CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_BGGR -> intArrayOf(2, 1, 1, 0)
            else -> throw IllegalArgumentException("Sensor is not a Bayer CFA")
        }

        // Every value from the camera is checked (DngValues): this path exists precisely for
        // phones whose metadata is incomplete, so none of it is trusted blindly.
        val white = DngValues.whiteLevel(
            result.get(CaptureResult.SENSOR_DYNAMIC_WHITE_LEVEL),
            chars.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL),
        )
        val black = DngValues.blackLevel(
            white,
            result.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)?.map { it.toDouble() }?.toDoubleArray(),
            chars.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)?.let { p ->
                DoubleArray(4) { i -> p.getOffsetForIndex(i % 2, i / 2).toDouble() }
            },
        )

        val g = result.get(CaptureResult.COLOR_CORRECTION_GAINS)
        val gains = DngValues.gains(
            g?.let { doubleArrayOf(it.red.toDouble(), (it.greenEven + it.greenOdd) / 2.0, it.blue.toDouble()) },
        )
        val neutral = DngValues.neutral(
            result.get(CaptureResult.SENSOR_NEUTRAL_COLOR_POINT)?.map { it.toDouble() }?.toDoubleArray(),
            gains,
        )

        // Prefer the sensor's own calibration; otherwise derive one from this frame's ISP colour
        // matrix; otherwise a generic sRGB-like matrix. The result is always checked.
        val cm1 = DngValues.matrix(chars.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1)?.toArray())
        val ill1 = DngValues.illuminant(chars.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1)?.toInt())
        val calibrated = cm1 != null && ill1 != null
        val identity = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
        val colorMatrix1: DoubleArray
        val illuminant1: Int
        if (calibrated) {
            colorMatrix1 = cm1!!
            illuminant1 = ill1!!
        } else {
            val ccm = DngValues.matrix(result.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)?.toArray()) ?: identity
            colorMatrix1 = DngValues.matrix(runCatching { DngWriter.colorMatrixFromCcm(ccm, gains) }.getOrNull())
                ?: DngWriter.colorMatrixFromCcm(identity, gains)
            illuminant1 = 21 // D65
        }
        val cm2 = if (calibrated) DngValues.matrix(chars.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM2)?.toArray()) else null
        val ill2 = if (calibrated) DngValues.illuminant(chars.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2)?.toInt()) else null
        val pair = cm2 != null && ill2 != null && ill2 != illuminant1
        val cal1 = if (calibrated) DngValues.matrix(chars.get(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM1)?.toArray()) else null
        val cal2 = if (pair) DngValues.matrix(chars.get(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM2)?.toArray()) else null

        val shading = result.get(CaptureResult.STATISTICS_LENS_SHADING_CORRECTION_MAP)?.let { map ->
            // Camera2 channels: 0 R, 1 G on even rows, 2 G on odd rows, 3 B.
            val channels = IntArray(4) { pos ->
                when (cfa[pos]) {
                    0 -> 0
                    2 -> 3
                    else -> if (pos / 2 == 0) 1 else 2
                }
            }
            ShadingMap(map.rowCount, map.columnCount, Array(4) { pos ->
                FloatArray(map.rowCount * map.columnCount) { i ->
                    map.getGainFactor(channels[pos], i % map.columnCount, i / map.columnCount)
                }
            })
        }?.takeIf { m ->
            // Only a sane map: at least 2 x 2 points, finite gains between 0.5 and 16.
            m.rows >= 2 && m.columns >= 2 && m.gains.all { ch -> ch.all { it.isFinite() && it in 0.5f..16f } }
        }

        val date = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date(takenAt))
        // One (S, O) pair for the whole frame: the mean of the channels, divided by the frames averaged.
        val noise = noiseModel(result)?.let { m ->
            doubleArrayOf(m.map { it[0] }.average() / frames, m.map { it[1] }.average() / frames)
        }
        return DngData(
            width = width, height = height, cfa = cfa,
            blackLevel = DoubleArray(4) { black[it] * sampleScale },
            whiteLevel = (white * sampleScale).coerceAtMost(65535),
            colorMatrix1 = colorMatrix1, illuminant1 = illuminant1,
            colorMatrix2 = if (pair) cm2 else null, illuminant2 = if (pair) ill2 else null,
            calibration1 = cal1,
            calibration2 = if (cal1 != null) cal2 else null,
            asShotNeutral = neutral,
            orientation = Geometry.exifOrientation(rotation),
            make = Build.MANUFACTURER.replaceFirstChar { it.uppercase() },
            model = Build.MODEL,
            software = "ProCam",
            dateTime = date,
            iso = result.get(CaptureResult.SENSOR_SENSITIVITY)?.takeIf { it in 1..65535 },
            exposureSeconds = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.takeIf { it > 0 }?.let { it / 1e9 },
            fNumber = result.get(CaptureResult.LENS_APERTURE)?.toDouble()?.takeIf { it > 0 && it < 100 },
            focalLength = result.get(CaptureResult.LENS_FOCAL_LENGTH)?.toDouble()?.takeIf { it > 0 && it < 1000 },
            shading = shading,
            noiseProfile = noise,
            description = if (frames > 1.0) "ProCam: %.1f RAW frames averaged".format(Locale.US, frames) else null,
            writePixels = writePixels,
        )
    }

    /** Camera2's noise model per CFA position as (S, O) pairs, or null when absent or implausible. */
    fun noiseModel(result: CaptureResult): Array<DoubleArray>? {
        val p = result.get(CaptureResult.SENSOR_NOISE_PROFILE) ?: return null
        if (p.isEmpty()) return null
        val pairs = Array(4) { i -> p[minOf(i, p.size - 1)].let { doubleArrayOf(it.first, it.second) } }
        return pairs.takeIf { all -> all.all { it.all { v -> v.isFinite() && v >= 0 } } && all.any { it[0] > 0 || it[1] > 0 } }
    }

    /** A [RawStack] set up for frames of this camera: its black and white levels and noise model. */
    fun stackFor(width: Int, height: Int, chars: CameraCharacteristics, result: CaptureResult): RawStack {
        val white = DngValues.whiteLevel(
            result.get(CaptureResult.SENSOR_DYNAMIC_WHITE_LEVEL),
            chars.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL),
        )
        val black = DngValues.blackLevel(
            white,
            result.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)?.map { it.toDouble() }?.toDoubleArray(),
            chars.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)?.let { p ->
                DoubleArray(4) { i -> p.getOffsetForIndex(i % 2, i / 2).toDouble() }
            },
        )
        return RawStack(width, height, black, white, noiseModel(result))
    }

    /** Copies a RAW_SENSOR image's 16-bit samples into [into], dropping row padding. */
    fun copyRaw(image: Image, into: ShortArray) {
        val plane = image.planes[0]
        require(plane.pixelStride == 2) { "Unexpected RAW pixel stride ${plane.pixelStride}" }
        val buffer = plane.buffer.duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val w = image.width
        for (y in 0 until image.height) {
            buffer.position(y * plane.rowStride)
            buffer.asShortBuffer().get(into, y * w, w)
        }
    }

    /** Copies the 16-bit samples row by row, dropping any row padding; returns the largest sample. */
    private fun writePixels(image: Image, out: OutputStream): Int {
        val plane = image.planes[0]
        val buffer = plane.buffer.duplicate()
        val rowBytes = image.width * 2
        val stride = plane.rowStride
        require(plane.pixelStride == 2) { "Unexpected RAW pixel stride ${plane.pixelStride}" }
        val row = ByteArray(rowBytes)
        var max = 0
        for (y in 0 until image.height) {
            buffer.position(y * stride)
            buffer.get(row, 0, rowBytes)
            out.write(row)
            var x = 0
            while (x < rowBytes) {
                val v = (row[x].toInt() and 0xFF) or ((row[x + 1].toInt() and 0xFF) shl 8)
                if (v > max) max = v
                x += 2
            }
        }
        return max
    }

    private fun ColorSpaceTransform.toArray() = DoubleArray(9) { i -> getElement(i % 3, i / 3).toDouble() }
}
