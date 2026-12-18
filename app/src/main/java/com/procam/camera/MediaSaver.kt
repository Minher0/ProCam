package com.procam.camera

import android.content.ContentValues
import android.content.Context
import android.hardware.camera2.DngCreator
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Writes captures to DCIM/ProCam through MediaStore (no storage permission needed). */
class MediaSaver(context: Context) {

    private val resolver = context.applicationContext.contentResolver

    data class Saved(val jpeg: Uri?, val raw: Uri?)

    fun baseName(now: Date = Date()): String =
        "PRC_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(now)

    /** Saves the frames of one capture and closes their images, whatever happens. */
    suspend fun save(frames: StillFrames, rotation: Int, takenAt: Long): Saved = withContext(Dispatchers.IO) {
        try {
            val name = baseName(Date(takenAt))
            val rawUri = frames.raw?.let { image ->
                insert("$name.dng", MIME_DNG, takenAt) { out ->
                    DngCreator(frames.characteristics, frames.result).use { dng ->
                        dng.setOrientation(Geometry.exifOrientation(rotation))
                        dng.writeImage(out, image)
                    }
                }
            }
            val jpegUri = frames.jpeg?.let { image ->
                val buffer = image.planes[0].buffer
                val bytes = ByteArray(buffer.remaining()).also { buffer.get(it) }
                insert("$name.jpg", MIME_JPEG, takenAt) { out -> out.write(bytes) }
            }
            Saved(jpegUri, rawUri)
        } finally {
            frames.close()
        }
    }

    private fun insert(displayName: String, mime: String, takenAt: Long, write: (OutputStream) -> Unit): Uri {
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/ProCam")
            put(MediaStore.Images.Media.DATE_TAKEN, takenAt)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: error("MediaStore refused $displayName")
        try {
            resolver.openOutputStream(uri)?.use(write) ?: error("Cannot open $displayName")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    companion object {
        const val MIME_JPEG = "image/jpeg"
        const val MIME_DNG = "image/x-adobe-dng"
    }
}
