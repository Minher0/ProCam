package com.procam.camera

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Temporary diagnostic: copies the phone's own camera app (its APK files, readable by any app)
 * to Download/ProCam, so its owner can send it for analysis of how it asks the camera for the
 * sensor's full resolution. Nothing is sent anywhere by ProCam.
 */
object StockCameraExport {

    const val PACKAGE = "com.android.camera"

    fun isPresent(context: Context): Boolean =
        runCatching { context.packageManager.getApplicationInfo(PACKAGE, 0) }.isSuccess

    /** Copies the APK and its splits; returns the names written. */
    suspend fun export(context: Context): List<String> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val info = pm.getApplicationInfo(PACKAGE, 0)
        @Suppress("DEPRECATION") // The flags overload is API 33+.
        val version = runCatching { pm.getPackageInfo(PACKAGE, 0).versionName }.getOrNull() ?: "?"
        val files = listOf(info.sourceDir) + info.splitSourceDirs.orEmpty().toList()
        val resolver = context.contentResolver
        files.map { path ->
            val source = File(path)
            val suffix = if (path == info.sourceDir) "" else "-" + source.nameWithoutExtension
            val name = "$PACKAGE-$version$suffix.apk"
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/vnd.android.package-archive")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/ProCam")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("Téléchargements inaccessible")
            try {
                resolver.openOutputStream(uri)!!.use { out -> source.inputStream().use { it.copyTo(out, 1 shl 20) } }
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
            "$name (${source.length() / 1_000_000} Mo)"
        }
    }
}
