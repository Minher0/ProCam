package com.procam.gallery

import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.Context
import android.content.IntentSender
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import com.procam.camera.MediaSaver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

/** One shot as people think of it: a JPEG, a DNG, both from the same shutter press, or a video. */
data class GalleryItem(
    val key: Long,
    val name: String,
    val jpeg: Uri?,
    val raw: Uri?,
    val dateTaken: Long,
    val jpegBytes: Long = 0,
    val rawBytes: Long = 0,
    val video: Uri? = null,
    val videoBytes: Long = 0,
    val durationMs: Long = 0,
) {
    /** The file to display and share: the JPEG when there is one. */
    val primary: Uri get() = jpeg ?: video ?: raw!!
    val uris: List<Uri> get() = listOfNotNull(jpeg, raw, video)
    val isVideo: Boolean get() = video != null

    /** The burst this photo belongs to (the name shared by its frames), null for a single shot. */
    val burst: String?
        get() = name.indexOf(MediaSaver.BURST_MARK).takeIf { it > 0 }?.let { name.substring(0, it) }
}

/**
 * A cell of the gallery: one photo or video, or a whole burst, whose [items] run in shooting
 * order. A burst shows its first frame ([cover]), as the camera's own galleries do.
 */
data class GalleryEntry(val items: List<GalleryItem>) {
    val cover: GalleryItem get() = items.first()
    val key: Long get() = cover.key
    val burst: String? get() = cover.burst
    val isBurst: Boolean get() = burst != null && items.size > 1
    val dateTaken: Long get() = items.maxOf { it.dateTaken }

    companion object {
        /**
         * Gathers the frames of each burst into one entry, at the place of its newest frame;
         * everything else stays as it is, newest first. A burst left with one frame is a photo.
         */
        fun group(items: List<GalleryItem>): List<GalleryEntry> {
            val bursts = items.filter { it.burst != null }.groupBy { it.burst!! }
            val seen = HashSet<String>()
            val out = ArrayList<GalleryEntry>()
            for (item in items) {
                val id = item.burst
                if (id == null) {
                    out += GalleryEntry(listOf(item))
                } else if (seen.add(id)) {
                    out += GalleryEntry(bursts.getValue(id).sortedWith(compareBy({ it.dateTaken }, { it.name })))
                }
            }
            return out
        }
    }
}

/** Shooting data read from the file's EXIF. Any field may be missing. */
data class PhotoInfo(
    val iso: Int?,
    val exposureSeconds: Double?,
    val aperture: Double?,
    val focalLength: Double?,
    val focalLength35: Int?,
    val width: Int?,
    val height: Int?,
    val model: String?,
    /** Videos only. */
    val durationMs: Long? = null,
    val frameRate: Int? = null,
)

/** Reads, decodes and deletes ProCam's photos in DCIM/ProCam through MediaStore. */
class GalleryRepository(context: Context) {

    private val context = context.applicationContext
    private val resolver = context.applicationContext.contentResolver
    private val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    private val videos = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    private val thumbCache = object : LruCache<Long, Bitmap>((Runtime.getRuntime().maxMemory() / 16).toInt()) {
        override fun sizeOf(key: Long, value: Bitmap) = value.allocationByteCount
    }

    /** Lists the photos, newest first, pairing a JPEG and a DNG that share a base name. */
    suspend fun query(): List<GalleryItem> = withContext(Dispatchers.IO) {
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.SIZE,
        )
        val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? AND ${MediaStore.MediaColumns.IS_PENDING} = 0"
        val args = arrayOf("${MediaSaver.RELATIVE_PATH}%")
        val order = "${MediaStore.Images.Media.DATE_TAKEN} DESC, ${MediaStore.Images.Media._ID} DESC"
        val groups = LinkedHashMap<String, GalleryItem>()
        runCatching {
            resolver.query(collection, projection, selection, args, order)?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val mimeCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.MIME_TYPE)
                val takenCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
                val addedCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
                val sizeCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
                while (c.moveToNext()) {
                    val id = c.getLong(idCol)
                    val display = c.getString(nameCol) ?: continue
                    val base = display.substringBeforeLast('.')
                    val uri = ContentUris.withAppendedId(collection, id)
                    val isRaw = c.getString(mimeCol) == MediaSaver.MIME_DNG || display.endsWith(".dng", true)
                    val taken = c.getLong(takenCol).takeIf { it > 0 } ?: (c.getLong(addedCol) * 1000)
                    val size = c.getLong(sizeCol)
                    val prev = groups[base]
                    groups[base] = when {
                        prev == null -> GalleryItem(
                            key = id, name = base,
                            jpeg = if (isRaw) null else uri, raw = if (isRaw) uri else null,
                            dateTaken = taken,
                            jpegBytes = if (isRaw) 0 else size, rawBytes = if (isRaw) size else 0,
                        )
                        isRaw -> prev.copy(raw = uri, rawBytes = size)
                        else -> prev.copy(jpeg = uri, jpegBytes = size, key = id)
                    }
                }
            }
        }
        groups.values.toList().plus(queryVideos()).sortedByDescending { it.dateTaken }
    }

    private fun queryVideos(): List<GalleryItem> {
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DATE_TAKEN,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DURATION,
        )
        val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? AND ${MediaStore.MediaColumns.IS_PENDING} = 0"
        val args = arrayOf("${MediaSaver.RELATIVE_PATH}%")
        val out = ArrayList<GalleryItem>()
        runCatching {
            resolver.query(videos, projection, selection, args, null)?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val takenCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_TAKEN)
                val addedCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
                val sizeCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                val durationCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                while (c.moveToNext()) {
                    val id = c.getLong(idCol)
                    val name = c.getString(nameCol)?.substringBeforeLast('.') ?: continue
                    out += GalleryItem(
                        // Keys must not collide with image ids from the other collection.
                        key = -id, name = name, jpeg = null, raw = null,
                        dateTaken = c.getLong(takenCol).takeIf { it > 0 } ?: (c.getLong(addedCol) * 1000),
                        video = ContentUris.withAppendedId(videos, id),
                        videoBytes = c.getLong(sizeCol),
                        durationMs = c.getLong(durationCol),
                    )
                }
            }
        }
        return out
    }

    /** Emits whenever the media collection changes (new photo, deletion). */
    fun changes(): Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        resolver.registerContentObserver(collection, true, observer)
        resolver.registerContentObserver(videos, true, observer)
        awaitClose { resolver.unregisterContentObserver(observer) }
    }

    fun cachedThumbnail(item: GalleryItem): Bitmap? = thumbCache.get(item.key)

    suspend fun thumbnail(item: GalleryItem, sizePx: Int): Bitmap? = withContext(Dispatchers.IO) {
        thumbCache.get(item.key)?.let { return@withContext it }
        val bmp = item.uris.firstNotNullOfOrNull { uri ->
            runCatching { resolver.loadThumbnail(uri, Size(sizePx, sizePx), null) }.getOrNull()
        }
        bmp?.also { thumbCache.put(item.key, it) }
    }

    /** Decodes the photo for the viewer, at most [maxPx] on its long side, EXIF orientation applied. */
    suspend fun decode(item: GalleryItem, maxPx: Int): Bitmap? = withContext(Dispatchers.IO) {
        // A video's poster frame, as large as the viewer shows it.
        item.video?.let { uri ->
            return@withContext runCatching { resolver.loadThumbnail(uri, Size(maxPx, maxPx), null) }.getOrNull()
        }
        item.uris.firstNotNullOfOrNull { uri ->
            runCatching {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                    val w = info.size.width
                    val h = info.size.height
                    val scale = maxPx.toFloat() / max(w, h)
                    if (scale < 1f) decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
                }
            }.getOrNull()
        }
    }

    suspend fun info(item: GalleryItem): PhotoInfo? = withContext(Dispatchers.IO) {
        item.video?.let { return@withContext videoInfo(it) }
        item.uris.firstNotNullOfOrNull { uri ->
            runCatching {
                resolver.openInputStream(uri)?.use { stream ->
                    val exif = ExifInterface(stream)
                    PhotoInfo(
                        iso = exif.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0).takeIf { it > 0 },
                        exposureSeconds = exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0).takeIf { it > 0 },
                        aperture = exif.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0).takeIf { it > 0 },
                        focalLength = exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0).takeIf { it > 0 },
                        focalLength35 = exif.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0).takeIf { it > 0 },
                        width = (exif.getAttributeInt(ExifInterface.TAG_PIXEL_X_DIMENSION, 0).takeIf { it > 0 }
                            ?: exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0).takeIf { it > 0 }),
                        height = (exif.getAttributeInt(ExifInterface.TAG_PIXEL_Y_DIMENSION, 0).takeIf { it > 0 }
                            ?: exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0).takeIf { it > 0 }),
                        model = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim()?.takeIf { it.isNotEmpty() },
                    )
                }
            }.getOrNull()
        }
    }

    private fun videoInfo(uri: Uri): PhotoInfo? = runCatching {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, uri)
            fun int(key: Int) = r.extractMetadata(key)?.toIntOrNull()
            val rotation = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) ?: 0
            var w = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            var h = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            if (rotation % 180 != 0) w = h.also { h = w }
            val duration = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            val frames = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)
            val fps = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toFloatOrNull()?.roundToInt()
                ?: if (frames != null && duration != null && duration > 0) (frames * 1000.0 / duration).roundToInt() else null
            PhotoInfo(
                iso = null, exposureSeconds = null, aperture = null, focalLength = null, focalLength35 = null,
                width = w, height = h, model = null, durationMs = duration, frameRate = fps,
            )
        } finally {
            r.release()
        }
    }.getOrNull()

    sealed interface DeleteResult {
        data object Deleted : DeleteResult
        /** The files belong to an earlier install: the system must ask the person first. */
        data class NeedsConsent(val intentSender: IntentSender) : DeleteResult
        data class Failed(val error: Throwable) : DeleteResult
    }

    /**
     * Deletes photos (every file of each). What this install saved goes at once; the files of an
     * earlier install need the person's consent, asked once for all of them.
     */
    suspend fun delete(items: List<GalleryItem>): DeleteResult = withContext(Dispatchers.IO) {
        val blocked = ArrayList<Uri>()
        var recoverable: RecoverableSecurityException? = null
        try {
            for (item in items) {
                for (uri in item.uris) {
                    try {
                        resolver.delete(uri, null, null)
                    } catch (e: SecurityException) {
                        blocked += uri
                        if (e is RecoverableSecurityException) recoverable = e
                    }
                }
                thumbCache.remove(item.key)
            }
            when {
                blocked.isEmpty() -> DeleteResult.Deleted
                Build.VERSION.SDK_INT >= 30 -> DeleteResult.NeedsConsent(MediaStore.createDeleteRequest(resolver, blocked).intentSender)
                recoverable != null -> DeleteResult.NeedsConsent(recoverable!!.userAction.actionIntent.intentSender)
                else -> DeleteResult.Failed(SecurityException("Not allowed to delete ${blocked.size} files"))
            }
        } catch (e: Exception) {
            DeleteResult.Failed(e)
        }
    }
}
