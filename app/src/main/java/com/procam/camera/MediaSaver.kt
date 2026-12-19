package com.procam.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import java.io.File
import android.media.Image
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Writes captures to DCIM/ProCam through MediaStore (no storage permission needed). */
class MediaSaver(context: Context) {

    private val resolver = context.applicationContext.contentResolver
    private val cacheDir = context.applicationContext.cacheDir

    /**
     * Outcome of one capture. Each file is saved on its own: a DNG failure never costs the JPEG.
     * An error is null when that file was saved or not requested.
     */
    data class Saved(
        val jpeg: Uri?,
        val raw: Uri?,
        val jpegError: Throwable? = null,
        val rawError: Throwable? = null,
    ) {
        val any: Uri? get() = jpeg ?: raw
    }

    fun baseName(now: Date = Date()): String = baseNameFor(now)

    /**
     * Saves the frames of one capture and closes their images, whatever happens. With
     * [uncompressedDng], a DNG the phone compressed is stored uncompressed (same data, bigger file).
     */
    suspend fun save(frames: StillFrames, rotation: Int, takenAt: Long, uncompressedDng: Boolean = false): Saved = withContext(Dispatchers.IO) {
        val name = baseName(Date(takenAt))
        try {
            // JPEG first: it is the file people share, and the cheaper one to get right.
            var jpegUri: Uri? = null
            var jpegError: Throwable? = null
            frames.jpeg?.let { image ->
                try {
                    val bytes = jpegBytes(image)
                    jpegUri = insert("$name.jpg", MIME_JPEG, takenAt) { out -> out.write(bytes) }
                } catch (e: Exception) {
                    Log.e(TAG, "JPEG save failed", e)
                    jpegError = e
                }
            }
            var rawUri: Uri? = null
            var rawError: Throwable? = null
            frames.raw?.let { image ->
                try {
                    rawUri = saveDng(frames, image, rotation, takenAt, "$name.dng", uncompressedDng)
                } catch (e: Exception) {
                    Log.e(TAG, "DNG save failed", e)
                    rawError = e
                }
            }
            Saved(jpegUri, rawUri, jpegError, rawError)
        } finally {
            frames.close()
        }
    }

    /**
     * Frame [index] (from 1) of the burst that started at [burstStart]: its JPEG and/or DNG, each
     * file on its own as in [save]. Named PRC_<start>_BURST001…, so the gallery can group a burst.
     */
    suspend fun saveBurst(frame: BurstFrame, burstStart: Long, index: Int, uncompressedDng: Boolean): Saved = withContext(Dispatchers.IO) {
        val name = burstName(Date(burstStart), index)
        var jpegUri: Uri? = null
        var jpegError: Throwable? = null
        frame.jpeg?.let { bytes ->
            try {
                jpegUri = insert("$name.jpg", MIME_JPEG, frame.takenAt) { out -> out.write(bytes) }
            } catch (e: Exception) {
                Log.e(TAG, "Burst JPEG save failed", e)
                jpegError = e
            }
        }
        var rawUri: Uri? = null
        var rawError: Throwable? = null
        frame.raw?.let { raw ->
            try {
                rawUri = saveBurstDng(frame, raw, "$name.dng", uncompressedDng)
            } catch (e: Exception) {
                Log.e(TAG, "Burst DNG save failed", e)
                rawError = e
            }
        }
        Saved(jpegUri, rawUri, jpegError, rawError)
    }

    private fun jpegBytes(image: Image): ByteArray {
        val buffer = image.planes[0].buffer
        buffer.rewind()
        return ByteArray(buffer.remaining()).also { buffer.get(it) }
    }

    /**
     * Android's DngCreator first (it knows every vendor tag), on the physical sensor's
     * characteristics then the logical camera's. Some phones omit calibration metadata that
     * DngCreator insists on; ProCam then writes the DNG itself ([DngWriter], never compressed).
     * Some phones' DngCreator compresses the image (lossless JPEG); with [uncompressed], its file
     * keeps every tag and gets the camera's samples as they are instead ([DngUncompressed]).
     */
    private fun saveDng(frames: StillFrames, image: Image, rotation: Int, takenAt: Long, displayName: String, uncompressed: Boolean): Uri =
        writeDng(
            listOfNotNull(frames.physicalCharacteristics, frames.characteristics).distinct(), frames.result,
            image.width, image.height, rotation, takenAt, displayName, uncompressed,
            creatorWrite = { dng, out -> dng.writeImage(out, image) },
            writePixels = { out -> DngFromCamera.writePixels(image, out) },
        )

    /** The DNG of one burst frame, from its RAW copied out of the camera's buffer. */
    private fun saveBurstDng(frame: BurstFrame, raw: RawCopy, displayName: String, uncompressed: Boolean): Uri =
        writeDng(
            listOfNotNull(frame.physicalCharacteristics, frame.characteristics).distinct(), frame.result,
            raw.width, raw.height, frame.rotation, frame.takenAt, displayName, uncompressed,
            creatorWrite = { dng, out -> dng.writeByteBuffer(out, android.util.Size(raw.width, raw.height), raw.pixels.duplicate(), 0) },
            writePixels = raw::writePixels,
        )

    private fun writeDng(
        candidates: List<android.hardware.camera2.CameraCharacteristics>,
        result: android.hardware.camera2.TotalCaptureResult,
        width: Int,
        height: Int,
        rotation: Int,
        takenAt: Long,
        displayName: String,
        uncompressed: Boolean,
        creatorWrite: (DngCreator, OutputStream) -> Unit,
        writePixels: (OutputStream) -> Int,
    ): Uri {
        for (chars in candidates) {
            try {
                // Rendered in memory so that a refusal leaves no half-written file.
                val out = ByteArrayOutputStream(width * height * 2 + 512 * 1024)
                DngCreator(chars, result).use { dng ->
                    dng.setOrientation(Geometry.exifOrientation(rotation))
                    creatorWrite(dng, out)
                }
                val header = if (uncompressed) DngUncompressed.header(out.toByteArray(), width, height) else null
                if (header == null) return insert(displayName, MIME_DNG, takenAt) { stream -> out.writeTo(stream) }
                return insert(displayName, MIME_DNG, takenAt) { stream ->
                    BufferedOutputStream(stream, 1 shl 20).let { buffered ->
                        buffered.write(header)
                        writePixels(buffered)
                        buffered.flush()
                    }
                }
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "DngCreator refused this camera, falling back to ProCam's writer", e)
            } catch (e: IllegalStateException) {
                Log.w(TAG, "DngCreator failed, falling back to ProCam's writer", e)
            }
        }
        val data = DngFromCamera.build(width, height, candidates.first(), result, rotation, takenAt, writePixels)
        return insert(displayName, MIME_DNG, takenAt) { stream ->
            BufferedOutputStream(stream, 1 shl 20).let { buffered ->
                DngWriter.write(data, buffered)
                buffered.flush()
            }
        }
    }

    /**
     * Saves a night shot: the merged YUV as a JPEG (with its EXIF), the merged RAW as a DNG. Each
     * file on its own, like [save]; the reference frame is closed whatever happens.
     */
    suspend fun saveNight(shot: NightShot, rotation: Int, takenAt: Long, jpegQuality: Int): Saved = withContext(Dispatchers.IO) {
        val name = baseName(Date(takenAt))
        try {
            var jpegUri: Uri? = null
            var jpegError: Throwable? = null
            shot.yuv?.let { merge ->
                try {
                    val bytes = nightJpeg(merge, shot, rotation, takenAt, jpegQuality)
                    jpegUri = insert("$name.jpg", MIME_JPEG, takenAt) { out -> out.write(bytes) }
                } catch (e: Exception) {
                    Log.e(TAG, "Night JPEG save failed", e)
                    jpegError = e
                }
            }
            var rawUri: Uri? = null
            var rawError: Throwable? = null
            val reference = shot.rawReference
            if (shot.raw != null && reference != null) {
                try {
                    rawUri = saveNightDng(shot, shot.raw, reference, rotation, takenAt, "$name.dng")
                } catch (e: Exception) {
                    Log.e(TAG, "Night DNG save failed", e)
                    rawError = e
                }
            }
            Saved(jpegUri, rawUri, jpegError, rawError)
        } finally {
            shot.close()
        }
    }

    private fun nightJpeg(merge: YuvNightMerge, shot: NightShot, rotation: Int, takenAt: Long, quality: Int): ByteArray {
        val out = ByteArrayOutputStream(merge.width * merge.height / 2)
        YuvImage(merge.nv21(), ImageFormat.NV21, merge.width, merge.height, null)
            .compressToJpeg(Rect(0, 0, merge.width, merge.height), quality.coerceIn(1, 100), out)
        // EXIF through a scratch file: ExifInterface rewrites files, not byte arrays.
        val file = File.createTempFile("night", ".jpg", cacheDir)
        try {
            file.writeBytes(out.toByteArray())
            val exif = ExifInterface(file)
            val date = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date(takenAt))
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, Geometry.exifOrientation(rotation).toString())
            exif.setAttribute(ExifInterface.TAG_DATETIME, date)
            exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, date)
            exif.setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER.replaceFirstChar { it.uppercase() })
            exif.setAttribute(ExifInterface.TAG_MODEL, Build.MODEL)
            exif.setAttribute(ExifInterface.TAG_SOFTWARE, "ProCam (night, ${shot.plan.frames} frames)")
            exif.setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, shot.plan.iso.toString())
            exif.setAttribute(ExifInterface.TAG_EXPOSURE_TIME, (shot.plan.exposureNs / 1e9).toString())
            shot.result.get(CaptureResult.LENS_APERTURE)?.let { exif.setAttribute(ExifInterface.TAG_F_NUMBER, it.toString()) }
            shot.result.get(CaptureResult.LENS_FOCAL_LENGTH)?.let {
                exif.setAttribute(ExifInterface.TAG_FOCAL_LENGTH, "${(it * 1000).toInt()}/1000")
            }
            exif.saveAttributes()
            return file.readBytes()
        } finally {
            file.delete()
        }
    }

    /**
     * The merged RAW as a DNG: DngCreator writes the reference frame's file (every tag the phone
     * knows: colour calibration, lens shading, distortion, noise profile), whose image is then
     * replaced by the merged samples, with the levels and the noise profile adjusted
     * ([DngUncompressed.mergedHeader]). ProCam's own writer when that isn't possible.
     */
    private fun saveNightDng(shot: NightShot, merge: BayerNightMerge, reference: Image, rotation: Int, takenAt: Long, displayName: String): Uri {
        val frames = merge.effectiveFrames()
        val writeSamples = { out: OutputStream -> writeMerged(merge, out) }
        for (chars in listOfNotNull(shot.physicalCharacteristics, shot.characteristics).distinct()) {
            try {
                val dng = ByteArrayOutputStream(reference.width * reference.height * 2 + 512 * 1024)
                DngCreator(chars, shot.result).use { creator ->
                    creator.setOrientation(Geometry.exifOrientation(rotation))
                    creator.writeImage(dng, reference)
                }
                val header = DngUncompressed.mergedHeader(dng.toByteArray(), merge.width, merge.height, merge.scale, frames) ?: continue
                return insert(displayName, MIME_DNG, takenAt) { stream ->
                    BufferedOutputStream(stream, 1 shl 20).let { buffered ->
                        buffered.write(header)
                        writeSamples(buffered)
                        buffered.flush()
                    }
                }
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "DngCreator refused this camera for the night DNG", e)
            } catch (e: IllegalStateException) {
                Log.w(TAG, "DngCreator failed for the night DNG", e)
            }
        }
        val base = DngFromCamera.build(merge.width, merge.height, shot.physicalCharacteristics ?: shot.characteristics, shot.result, rotation, takenAt, writeSamples)
        val data = DngFromCamera.merged(base, merge.scale, frames)
        return insert(displayName, MIME_DNG, takenAt) { stream ->
            BufferedOutputStream(stream, 1 shl 20).let { buffered ->
                DngWriter.write(data, buffered)
                buffered.flush()
            }
        }
    }

    /** The merged samples, 16-bit little-endian row by row; returns the largest. */
    private fun writeMerged(merge: BayerNightMerge, out: OutputStream): Int {
        val row = ByteArray(merge.width * 2)
        var max = 0
        for (y in 0 until merge.height) {
            for (x in 0 until merge.width) {
                val v = merge.value(x, y)
                if (v > max) max = v
                row[2 * x] = v.toByte()
                row[2 * x + 1] = (v shr 8).toByte()
            }
            out.write(row)
        }
        return max
    }

    private fun insert(displayName: String, mime: String, takenAt: Long, write: (OutputStream) -> Unit): Uri {
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, RELATIVE_PATH)
            put(MediaStore.Images.Media.DATE_TAKEN, takenAt)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw IOException("MediaStore refused $displayName")
        try {
            resolver.openOutputStream(uri)?.use(write) ?: throw IOException("Cannot open $displayName")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    companion object {
        private const val TAG = "ProCamSaver"
        const val MIME_JPEG = "image/jpeg"
        const val MIME_DNG = "image/x-adobe-dng"
        val RELATIVE_PATH = "${Environment.DIRECTORY_DCIM}/ProCam"

        /** PRC_20261218_180220_432: photos and videos share one naming scheme. */
        fun baseNameFor(now: Date): String =
            "PRC_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(now)

        /** PRC_20261218_180220_432_BURST007: every frame of a burst shares the burst's start. */
        fun burstName(start: Date, index: Int): String = baseNameFor(start) + BURST_MARK + "%03d".format(Locale.US, index)

        /** Marks the frames of a burst in their names; what precedes it identifies the burst. */
        const val BURST_MARK = "_BURST"

        /** True only when the device really ran out of space. */
        fun isOutOfSpace(e: Throwable?): Boolean {
            var t = e
            while (t != null) {
                val m = t.message.orEmpty()
                if (m.contains("ENOSPC") || m.contains("No space left", ignoreCase = true)) return true
                t = t.cause
            }
            return false
        }

        /** A short technical reason to show with an error, so a report can name the cause. */
        fun reason(e: Throwable?): String? {
            e ?: return null
            val msg = e.message?.lineSequence()?.firstOrNull()?.take(120)
            return listOfNotNull(e.javaClass.simpleName, msg).joinToString(": ")
        }
    }
}
