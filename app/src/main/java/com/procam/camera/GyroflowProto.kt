package com.procam.camera

import java.io.ByteArrayOutputStream

/**
 * Just enough of the protobuf wire format to write Gyroflow's per-frame messages
 * (telemetry-parser's gyroflow.proto, protocol version 1). Every field is written explicitly.
 */
class ProtoWriter {
    private val out = ByteArrayOutputStream()

    fun bytes(): ByteArray = out.toByteArray()

    private fun varint(value: Long) {
        var v = value
        while (v and 0x7FL.inv() != 0L) {
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
    }

    private fun tag(field: Int, wire: Int) = varint(((field shl 3) or wire).toLong())

    fun uint32(field: Int, value: Int) { tag(field, 0); varint(value.toLong() and 0xFFFFFFFFL) }

    /** int32 and enums: negative values take ten bytes, as protobuf sign-extends them. */
    fun int32(field: Int, value: Int) { tag(field, 0); varint(value.toLong()) }

    fun float(field: Int, value: Float) {
        tag(field, 5)
        fixed32(java.lang.Float.floatToIntBits(value))
    }

    fun double(field: Int, value: Double) {
        tag(field, 1)
        val bits = java.lang.Double.doubleToLongBits(value)
        for (i in 0 until 8) out.write(((bits ushr (8 * i)) and 0xFF).toInt())
    }

    fun string(field: Int, value: String) = bytes(field, value.toByteArray(Charsets.UTF_8))

    fun bytes(field: Int, value: ByteArray) {
        tag(field, 2)
        varint(value.size.toLong())
        out.write(value)
    }

    fun message(field: Int, build: ProtoWriter.() -> Unit) = bytes(field, ProtoWriter().apply(build).bytes())

    /** A repeated float, packed (proto3's default for repeated scalars). */
    fun packedFloats(field: Int, values: FloatArray) {
        val body = ByteArrayOutputStream()
        for (v in values) {
            val bits = java.lang.Float.floatToIntBits(v)
            for (i in 0 until 4) body.write((bits ushr (8 * i)) and 0xFF)
        }
        bytes(field, body.toByteArray())
    }

    private fun fixed32(bits: Int) {
        for (i in 0 until 4) out.write((bits ushr (8 * i)) and 0xFF)
    }
}

/** What Gyroflow needs to know about the camera and the clip, written once in the first message. */
data class GyroflowHeader(
    val brand: String,
    val model: String,
    val lensModel: String,
    val pixelPitchXnm: Int,
    val pixelPitchYnm: Int,
    val sensorWidth: Int,
    val sensorHeight: Int,
    val cropFactor: Float,
    /** Gyroflow's IMU axes in terms of Android's sensor axes ("XYZ" for the usual back camera). */
    val imuOrientation: String,
    val frameWidth: Int,
    val frameHeight: Int,
    val durationUs: Double,
    val recordFps: Float,
    val fileFps: Float,
    val rotationDegrees: Int,
    val imuSampleRate: Int,
    val readoutUs: Double,
)

/** One video frame: readout of its first and last visible rows on the IMU clock, in microseconds. */
data class GyroflowFrame(
    val number: Int,
    val startUs: Double,
    val endUs: Double,
    val exposureUs: Double,
    val iso: Int?,
    /** fx, 0, cx, 0, fy, cy, 0, 0, 1 in output pixels, or null when unknown. */
    val intrinsics: FloatArray?,
    val focalMm: Float?,
    /** Gyro (deg/s) and accelerometer (m/s²) samples taken during this frame. */
    val imu: List<GyroflowImu>,
    /** Sensor area the frame shows: x, y, width, height in active-array pixels; null when unknown. */
    val crop: FloatArray? = null,
    /** OIS shifts of the image content during this frame. */
    val ois: List<GyroflowOis> = emptyList(),
)

/** Image content displacement caused by OIS, in nanometres on the sensor (+x right, +y down). */
data class GyroflowOis(val timestampUs: Double, val xNm: Float, val yNm: Float)

data class GyroflowImu(val timestampUs: Double, val gx: Float, val gy: Float, val gz: Float, val ax: Float, val ay: Float, val az: Float)

object GyroflowProto {
    const val MAGIC = "GyroflowProtobuf"

    /** The serialized `Main` message of one frame; the first carries [header]. */
    fun message(frame: GyroflowFrame, header: GyroflowHeader?): ByteArray = ProtoWriter().apply {
        string(1, MAGIC)
        uint32(2, 1)
        if (header != null) message(3) {
            message(1) {
                string(1, header.brand)
                string(2, header.model)
                string(5, header.brand)
                string(6, header.lensModel)
                uint32(7, header.pixelPitchXnm)
                uint32(8, header.pixelPitchYnm)
                uint32(9, header.sensorWidth)
                uint32(10, header.sensorHeight)
                float(11, header.cropFactor)
                string(13, header.imuOrientation)
            }
            message(2) {
                uint32(1, header.frameWidth)
                uint32(2, header.frameHeight)
                double(3, header.durationUs)
                float(4, header.recordFps)
                float(5, header.recordFps)
                float(6, header.fileFps)
                int32(7, header.rotationDegrees)
                uint32(8, header.imuSampleRate)
                float(10, 1f)
                double(11, header.readoutUs)
                int32(12, 0) // top to bottom, in the recorded (unrotated) frame
            }
        }
        message(4) {
            double(1, frame.startUs)
            double(2, frame.endUs)
            uint32(3, frame.number)
            frame.iso?.let { uint32(4, it) }
            double(5, frame.exposureUs)
            frame.crop?.let { c ->
                float(12, c[0]); float(13, c[1]); float(14, c[2]); float(15, c[3])
            }
            if (frame.intrinsics != null || frame.focalMm != null) message(16) {
                frame.intrinsics?.let { packedFloats(1, it) }
                frame.focalMm?.let { float(2, it) }
                // The phone corrects its lens distortion itself: a pinhole camera.
                message(5) {}
            }
            for (s in frame.imu) message(17) {
                double(1, s.timestampUs)
                float(2, s.gx); float(3, s.gy); float(4, s.gz)
                float(5, s.ax); float(6, s.ay); float(7, s.az)
            }
            for (o in frame.ois) message(19) {
                double(1, o.timestampUs)
                float(2, o.xNm)
                float(3, o.yNm)
            }
        }
    }.bytes()

    /**
     * Gyroflow's IMU orientation for Android's sensor axes, from the camera's sensor orientation
     * and facing: the axes of the recorded (unrotated) image, as Gyroflow's MotionCam reader
     * derives them. "XYZ" for the usual back camera at 90°.
     */
    fun imuOrientation(sensorOrientation: Int, front: Boolean): String {
        val m = cameraAxes(sensorOrientation, front)
        // Gyroflow's frame: up (camera y negated), left (camera x negated), towards the viewer (z negated).
        val rows = arrayOf(neg(m[1]), neg(m[0]), neg(m[2]))
        return buildString {
            for (row in rows) {
                val axis = row.indices.maxBy { kotlin.math.abs(row[it]) }
                val c = "XYZ"[axis]
                append(if (row[axis] < 0) c.lowercaseChar() else c)
            }
        }
    }

    /**
     * The camera's axes (x right along the pixel rows, y down the columns, z out of the lens) in
     * Android's device axes, one row each, for a sensor mounted at [sensorOrientation].
     */
    fun cameraAxes(sensorOrientation: Int, front: Boolean): Array<IntArray> {
        fun back(angle: Int): Array<IntArray> {
            val rad = Math.toRadians(angle.toDouble())
            val s = Math.round(Math.sin(rad)).toInt()
            val c = Math.round(Math.cos(rad)).toInt()
            return arrayOf(intArrayOf(c, -s, 0), intArrayOf(-s, -c, 0), intArrayOf(0, 0, -1))
        }
        return if (front) {
            val b = back(360 - sensorOrientation)
            arrayOf(neg(b[0]), b[1], neg(b[2]))
        } else {
            back(sensorOrientation)
        }
    }

    private fun neg(r: IntArray) = IntArray(r.size) { -r[it] }
}
