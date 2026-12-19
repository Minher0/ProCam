package com.procam.camera

import android.content.ContentValues
import android.content.Context
import android.hardware.camera2.DngCreator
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
    private fun saveDng(frames: StillFrames, image: Image, rotation: Int, takenAt: Long, displayName: String, uncompressed: Boolean): Uri {
        val candidates = listOfNotNull(frames.physicalCharacteristics, frames.characteristics).distinct()
        for (chars in candidates) {
            try {
                // Rendered in memory so that a refusal leaves no half-written file.
                val out = ByteArrayOutputStream(image.width * image.height * 2 + 512 * 1024)
                DngCreator(chars, frames.result).use { dng ->
                    dng.setOrientation(Geometry.exifOrientation(rotation))
                    dng.writeImage(out, image)
                }
                val header = if (uncompressed) DngUncompressed.header(out.toByteArray(), image.width, image.height) else null
                if (header == null) return insert(displayName, MIME_DNG, takenAt) { stream -> out.writeTo(stream) }
                return insert(displayName, MIME_DNG, takenAt) { stream ->
                    BufferedOutputStream(stream, 1 shl 20).let { buffered ->
                        buffered.write(header)
                        DngFromCamera.writePixels(image, buffered)
                        buffered.flush()
                    }
                }
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "DngCreator refused this camera, falling back to ProCam's writer", e)
            } catch (e: IllegalStateException) {
                Log.w(TAG, "DngCreator failed, falling back to ProCam's writer", e)
            }
        }
        val data = DngFromCamera.build(image, frames.physicalCharacteristics ?: frames.characteristics, frames.result, rotation, takenAt)
        return insert(displayName, MIME_DNG, takenAt) { stream ->
            BufferedOutputStream(stream, 1 shl 20).let { buffered ->
                DngWriter.write(data, buffered)
                buffered.flush()
            }
        }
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
