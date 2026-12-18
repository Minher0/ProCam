package com.procam.camera

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodecList
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.view.Surface
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.util.Date

/** What the phone's video encoders can do, asked once per combination. */
object EncoderSupport {
    private val cache = HashMap<Triple<VideoCodec, VideoSize, Int>, Boolean>()
    private val encoders by lazy {
        runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder } }
            .getOrDefault(emptyList())
    }

    /**
     * Can an encoder take [size] at [fps]? Asked with the encoder's own frame-rate range for that
     * size: areSizeAndRateSupported() is stricter than what encoders really sustain on many phones
     * (it rejects 1080p60 that the phone's own camera records).
     */
    @Synchronized
    fun supports(codec: VideoCodec, size: VideoSize, fps: Int): Boolean =
        cache.getOrPut(Triple(codec, size, fps)) {
            encodersFor(codec).any { info ->
                runCatching {
                    val caps = info.getCapabilitiesForType(codec.mime).videoCapabilities ?: return@runCatching false
                    caps.isSizeSupported(size.width, size.height) &&
                        caps.getSupportedFrameRatesFor(size.width, size.height).upper >= fps - 0.5
                }.getOrDefault(false)
            }
        }

    /** Encoder names and what each reports for the standard sizes, for the capability report. */
    fun describe(codec: VideoCodec): List<String> = encodersFor(codec).map { info ->
        val caps = runCatching { info.getCapabilitiesForType(codec.mime).videoCapabilities }.getOrNull()
        val sizes = listOf(VideoResolution.HD, VideoResolution.FHD, VideoResolution.UHD).joinToString(", ") { r ->
            val v = VideoSize(AspectRatio.R16_9, r)
            val fps = runCatching {
                if (caps?.isSizeSupported(v.width, v.height) == true) caps.getSupportedFrameRatesFor(v.width, v.height).upper.toInt().toString() else "-"
            }.getOrDefault("?")
            val strict60 = runCatching { caps?.areSizeAndRateSupported(v.width, v.height, 60.0) == true }.getOrDefault(false)
            "${r.label} ≤$fps fps${if (strict60) " (60 strict ok)" else ""}"
        }
        "${info.name}${if (info.isHardwareAccelerated) " [hw]" else ""}: $sizes"
    }

    private fun encodersFor(codec: VideoCodec) =
        encoders.filter { info -> info.supportedTypes.any { it.equals(codec.mime, ignoreCase = true) } }
}

/** Builds the MediaRecorder for one recording, fed by the camera through [surface]. */
object Recorders {
    fun create(
        context: Context,
        surface: Surface,
        spec: VideoSpec,
        audio: Boolean,
        orientationHint: Int,
        output: FileDescriptor?,
        outputFile: File? = null,
    ): MediaRecorder {
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
        // Slow motion has no sound: it would not match the stretched picture.
        val withAudio = audio && spec.slowMotion == 0
        try {
            if (withAudio) r.setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
            r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            if (output != null) r.setOutputFile(output) else r.setOutputFile(outputFile)
            r.setVideoEncodingBitRate(spec.bitRate)
            if (spec.slowMotion > 0) {
                // Frames arrive at 120 or 240 per second; the file plays them at 30: slow motion.
                r.setCaptureRate(spec.slowMotion.toDouble())
            }
            r.setVideoFrameRate(spec.fileFps)
            r.setVideoSize(spec.width, spec.height)
            r.setVideoEncoder(if (spec.codec == VideoCodec.HEVC) MediaRecorder.VideoEncoder.HEVC else MediaRecorder.VideoEncoder.H264)
            if (withAudio) {
                r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                r.setAudioEncodingBitRate(192_000)
                r.setAudioSamplingRate(48_000)
                r.setAudioChannels(2)
            }
            r.setOrientationHint(orientationHint)
            r.setInputSurface(surface)
            r.prepare()
            return r
        } catch (e: Exception) {
            r.release()
            throw e
        }
    }

    /**
     * A persistent input surface only gets its size once a recorder has been prepared on it, and
     * the camera session needs that size. Prepare a throw-away recorder so the session can be
     * built before the first recording, and recording starts without rebuilding it.
     */
    fun prime(context: Context, surface: Surface, spec: VideoSpec) {
        val probe = File(context.cacheDir, "procam-probe.mp4")
        try {
            create(context, surface, spec, audio = false, orientationHint = 0, output = null, outputFile = probe).release()
        } finally {
            probe.delete()
        }
    }
}

/** A video file being written to DCIM/ProCam, hidden from other apps until it is published. */
class PendingVideo(val uri: Uri, val descriptor: ParcelFileDescriptor, val takenAt: Long)

/** Creates, publishes or discards the MP4 of a recording through MediaStore. */
class VideoFiles(context: Context) {
    private val resolver = context.applicationContext.contentResolver
    private val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    fun create(name: String, takenAt: Long): PendingVideo {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.mp4")
            put(MediaStore.MediaColumns.MIME_TYPE, MIME_MP4)
            put(MediaStore.MediaColumns.RELATIVE_PATH, MediaSaver.RELATIVE_PATH)
            put(MediaStore.Video.Media.DATE_TAKEN, takenAt)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw IOException("MediaStore refused $name.mp4")
        val fd = try {
            resolver.openFileDescriptor(uri, "rw") ?: throw IOException("Cannot open $name.mp4")
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        return PendingVideo(uri, fd, takenAt)
    }

    fun publish(video: PendingVideo) {
        runCatching { video.descriptor.close() }
        resolver.update(video.uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    }

    fun discard(video: PendingVideo) {
        runCatching { video.descriptor.close() }
        runCatching { resolver.delete(video.uri, null, null) }
    }

    fun baseName(takenAt: Long) = MediaSaver.baseNameFor(Date(takenAt))

    companion object {
        const val MIME_MP4 = "video/mp4"
    }
}
