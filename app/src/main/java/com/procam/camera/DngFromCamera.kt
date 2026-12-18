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

    fun build(image: Image, chars: CameraCharacteristics, result: CaptureResult, rotation: Int, takenAt: Long): DngData {
        val width = image.width
        val height = image.height
        val cfa = when (chars.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT)) {
            CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB -> intArrayOf(0, 1, 1, 2)
            CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GRBG -> intArrayOf(1, 0, 2, 1)
            CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GBRG -> intArrayOf(1, 2, 0, 1)
            CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_BGGR -> intArrayOf(2, 1, 1, 0)
            else -> throw IllegalArgumentException("Sensor is not a Bayer CFA")
        }

        val black = result.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)?.map { it.toDouble() }?.toDoubleArray()
            ?: chars.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)?.let { p ->
                DoubleArray(4) { i -> p.getOffsetForIndex(i % 2, i / 2).toDouble() }
            }
            ?: DoubleArray(4) { 64.0 }
        val white = result.get(CaptureResult.SENSOR_DYNAMIC_WHITE_LEVEL)
            ?: chars.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL)
            ?: 1023

        val g = result.get(CaptureResult.COLOR_CORRECTION_GAINS)
        val gains = if (g != null) doubleArrayOf(g.red.toDouble(), (g.greenEven + g.greenOdd) / 2.0, g.blue.toDouble())
        else doubleArrayOf(2.0, 1.0, 1.6)
        val neutral = result.get(CaptureResult.SENSOR_NEUTRAL_COLOR_POINT)?.map { it.toDouble() }?.toDoubleArray()
            ?: doubleArrayOf(gains[1] / gains[0], 1.0, gains[1] / gains[2])

        // Prefer the sensor's own calibration; otherwise derive one from this frame's ISP colour matrix.
        val cm1 = chars.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1)?.toArray()
        val ill1 = chars.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1)?.toInt()
        val calibrated = cm1 != null && ill1 != null && ill1 != 0
        val colorMatrix1: DoubleArray
        val illuminant1: Int
        if (calibrated) {
            colorMatrix1 = cm1!!
            illuminant1 = ill1!!
        } else {
            val ccm = result.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)?.toArray()
                ?: doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
            colorMatrix1 = DngWriter.colorMatrixFromCcm(ccm, gains)
            illuminant1 = 21 // D65
        }
        val cm2 = if (calibrated) chars.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM2)?.toArray() else null
        val ill2 = if (calibrated) chars.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2)?.toInt()?.takeIf { it != 0 } else null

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
        }

        val date = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date(takenAt))
        return DngData(
            width = width, height = height, cfa = cfa,
            blackLevel = black, whiteLevel = white,
            colorMatrix1 = colorMatrix1, illuminant1 = illuminant1,
            colorMatrix2 = if (ill2 != null) cm2 else null, illuminant2 = if (cm2 != null) ill2 else null,
            calibration1 = if (calibrated) chars.get(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM1)?.toArray() else null,
            calibration2 = if (calibrated && cm2 != null && ill2 != null) chars.get(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM2)?.toArray() else null,
            asShotNeutral = neutral,
            orientation = Geometry.exifOrientation(rotation),
            make = Build.MANUFACTURER.replaceFirstChar { it.uppercase() },
            model = Build.MODEL,
            software = "ProCam",
            dateTime = date,
            iso = result.get(CaptureResult.SENSOR_SENSITIVITY),
            exposureSeconds = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { it / 1e9 },
            fNumber = result.get(CaptureResult.LENS_APERTURE)?.toDouble(),
            focalLength = result.get(CaptureResult.LENS_FOCAL_LENGTH)?.toDouble(),
            shading = shading,
            writePixels = { out -> writePixels(image, out) },
        )
    }

    /** Copies the 16-bit samples row by row, dropping any row padding. */
    private fun writePixels(image: Image, out: OutputStream) {
        val plane = image.planes[0]
        val buffer = plane.buffer.duplicate()
        val rowBytes = image.width * 2
        val stride = plane.rowStride
        require(plane.pixelStride == 2) { "Unexpected RAW pixel stride ${plane.pixelStride}" }
        val row = ByteArray(rowBytes)
        for (y in 0 until image.height) {
            buffer.position(y * stride)
            buffer.get(row, 0, rowBytes)
            out.write(row)
        }
    }

    private fun ColorSpaceTransform.toArray() = DoubleArray(9) { i -> getElement(i % 3, i / 3).toDouble() }
}
