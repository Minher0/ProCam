package com.procam.camera

import android.graphics.Rect
import android.util.Range
import android.util.Size
import java.util.Locale
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** What a still capture writes to disk. */
enum class CaptureFormat(val jpeg: Boolean, val raw: Boolean) {
    JPEG(jpeg = true, raw = false),
    RAW(jpeg = false, raw = true),
    RAW_JPEG(jpeg = true, raw = true),
}

enum class FlashMode { OFF, AUTO, ON, TORCH }

/** The four shooting modes, in the order of the mode switch. */
enum class CaptureMode(val pro: Boolean, val video: Boolean) {
    PHOTO(pro = false, video = false),
    PRO(pro = true, video = false),
    VIDEO(pro = false, video = true),
    PRO_VIDEO(pro = true, video = true),
}

enum class VideoResolution(val width: Int, val height: Int, val label: String) {
    HD(1280, 720, "720p"),
    FHD(1920, 1080, "1080p"),
    UHD(3840, 2160, "4K"),
}

enum class VideoCodec(val mime: String, val label: String) {
    H264("video/avc", "H.264"),
    HEVC("video/hevc", "H.265"),
}

/** What a video recording writes: size, constant frame rate and codec. */
data class VideoSpec(
    val resolution: VideoResolution = VideoResolution.FHD,
    val fps: Int = 30,
    val codec: VideoCodec = VideoCodec.HEVC,
) {
    /** Bit rate: about what phone cameras use, H.265 a third lighter for the same quality. */
    val bitRate: Int
        get() {
            val at30 = when (resolution) {
                VideoResolution.HD -> 10_000_000.0
                VideoResolution.FHD -> 20_000_000.0
                VideoResolution.UHD -> 50_000_000.0
            }
            val codecFactor = if (codec == VideoCodec.HEVC) 0.65 else 1.0
            return (at30 * (fps / 30.0).pow(0.75) * codecFactor).roundToLong().toInt()
        }

    /** Longest exposure a frame can have at this frame rate. */
    val frameDurationNs: Long get() = 1_000_000_000L / fps

    companion object {
        val FRAME_RATES = listOf(24, 25, 30, 60)

        /**
         * Auto-exposure target range for a constant [fps]: exactly [fps, fps] when offered,
         * otherwise the range ending at [fps] with the highest floor. Pairs are (lower, upper).
         */
        fun aeFpsRange(fps: Int, ranges: List<Pair<Int, Int>>): Pair<Int, Int>? =
            ranges.firstOrNull { it.first == fps && it.second == fps }
                ?: ranges.filter { it.second == fps }.maxByOrNull { it.first }

        /**
         * The spec that will really be recorded: the requested one, stepped down to what the camera
         * ([maxFps] per resolution) and the encoder ([encodes]) can do.
         */
        fun resolve(
            requested: VideoSpec,
            maxFps: Map<VideoResolution, Int>,
            encodes: (VideoCodec, VideoResolution, Int) -> Boolean,
        ): VideoSpec? {
            val codecs = listOf(requested.codec) + VideoCodec.entries.filter { it != requested.codec }
            val resolutions = VideoResolution.entries.filter { it.ordinal <= requested.resolution.ordinal }.reversed() +
                VideoResolution.entries.filter { it.ordinal > requested.resolution.ordinal }
            val rates = FRAME_RATES.filter { it <= requested.fps }.reversed() + FRAME_RATES.filter { it > requested.fps }
            for (codec in codecs) for (res in resolutions) {
                val max = maxFps[res] ?: continue
                for (fps in rates) {
                    if (fps <= max && encodes(codec, res, fps)) return VideoSpec(res, fps, codec)
                }
            }
            return null
        }
    }
}

/** The manual parameters the Pro bar exposes, in the order they are shown. */
enum class ProControl { EV, ISO, SHUTTER, WB, FOCUS }

enum class TimerDelay(val seconds: Int) { OFF(0), THREE(3), TEN(10) }

/** Everything the engine needs to know about one camera to drive it. */
data class CameraInfo(
    val id: String,
    val isFront: Boolean,
    val sensorOrientation: Int,
    val activeArray: Rect,
    val jpegSize: Size,
    val rawSize: Size?,
    val previewSize: Size,
    val supportsRaw: Boolean,
    val manualSensor: Boolean,
    val manualPostProcessing: Boolean,
    val isoRange: Range<Int>,
    val exposureRange: Range<Long>,
    /** Closest focus distance in diopters; 0 means fixed focus. */
    val minFocusDiopters: Float,
    val focusCalibrated: Boolean,
    val hasContinuousAf: Boolean,
    val evRange: Range<Int>,
    val evStep: Float,
    val hasFlash: Boolean,
    val zoomMin: Float,
    val zoomMax: Float,
    val usesZoomRatio: Boolean,
    /** 35 mm equivalent focal length at zoom 1. */
    val equivalentFocal: Float,
    /** 35 mm equivalent focal lengths of the physical lenses behind a logical camera. */
    val physicalEquivalentFocals: List<Float>,
    val hasOis: Boolean,
    /** Electronic (video) stabilisation: CONTROL_VIDEO_STABILIZATION_MODE_ON. */
    val hasEis: Boolean,
    /** Highest constant frame rate the camera can record at each video size it offers. */
    val videoMaxFps: Map<VideoResolution, Int>,
    /** 16:9 preview for the video modes. */
    val videoPreviewSize: Size,
    /** Target frame-rate ranges the auto-exposure accepts. */
    val aeFpsRanges: List<Range<Int>>,
    val hasContinuousVideoAf: Boolean,
    val maxAfRegions: Int,
    val maxAeRegions: Int,
    val lensShadingMapAvailable: Boolean,
) {
    val manualFocus: Boolean get() = minFocusDiopters > 0f
}

/**
 * The parameters the engine applies to every request. A `null` manual value means automatic.
 * ISO and exposure are either both set (AE off) or both null (AE on): partial priority modes are
 * computed by the view model, which always hands the engine a complete pair.
 */
data class RequestParams(
    val zoom: Float = 1f,
    val iso: Int? = null,
    val exposureNs: Long? = null,
    val evIndex: Int = 0,
    val focusDiopters: Float? = null,
    val whiteBalanceK: Int? = null,
    val flash: FlashMode = FlashMode.OFF,
    /** Tap-to-focus point in normalized view coordinates, or null for continuous AF. */
    val focusPoint: NormalizedPoint? = null,
    val aeAfLocked: Boolean = false,
    /** Video modes: frames at a constant [fps], AF and stabilisation tuned for motion. */
    val video: Boolean = false,
    val fps: Int = 30,
    /** Optical stabilisation (when the lens has it). */
    val ois: Boolean = true,
    /** Electronic stabilisation, video only (when the camera has it). */
    val eis: Boolean = false,
) {
    val manualExposure: Boolean get() = iso != null && exposureNs != null
}

data class NormalizedPoint(val x: Float, val y: Float)

/** What the camera is doing right now, read from capture results (throttled). */
data class LiveReadout(
    val iso: Int = 0,
    val exposureNs: Long = 0,
    val focusDiopters: Float = 0f,
    val estimatedKelvin: Int = 5500,
    val afState: Int = 0,
    val aeState: Int = 0,
)

/** Discrete stops shown on the dials. */
object Stops {
    private val isoStops = listOf(
        25, 32, 40, 50, 64, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000, 1250,
        1600, 2000, 2500, 3200, 4000, 5000, 6400, 8000, 10000, 12800, 16000, 20000, 25600,
    )

    fun iso(range: Range<Int>): List<Int> {
        val inside = isoStops.filter { it in range.lower..range.upper }
        return when {
            inside.isEmpty() -> listOf(range.lower, range.upper).distinct()
            else -> (listOf(range.lower).filter { it < inside.first() } + inside +
                listOf(range.upper).filter { it > inside.last() })
        }
    }

    /** One-third stops from 1/8000 s to 30 s, as nominal labels and real durations. */
    private val shutterStops: List<Pair<String, Double>> = listOf(
        8000, 6400, 5000, 4000, 3200, 2500, 2000, 1600, 1250, 1000, 800, 640, 500, 400, 320, 250,
        200, 160, 125, 100, 80, 60, 50, 40, 30, 25, 20, 15, 13, 10, 8, 6, 5, 4,
    ).map { "1/$it" to 1.0 / it } + listOf(
        0.3, 0.4, 0.5, 0.6, 0.8, 1.0, 1.3, 1.6, 2.0, 2.5, 3.2, 4.0, 5.0, 6.0, 8.0, 10.0, 13.0,
        15.0, 20.0, 25.0, 30.0,
    ).map { formatSeconds(it) to it }

    /** Shutter stops the sensor can do; in video, none longer than one frame ([maxNs]). */
    fun shutter(range: Range<Long>, maxNs: Long? = null): List<Long> {
        val upper = minOf(range.upper, maxNs ?: Long.MAX_VALUE)
        return shutterStops.map { (it.second * 1e9).roundToLong() }
            // A nominal 1/30 is 33.33 ms: accept a stop within 1 % of one frame.
            .filter { it >= range.lower && it <= upper + upper / 100 }
            .ifEmpty { listOf(range.lower, upper).distinct() }
    }

    /** Focus stops in diopters, from infinity (0) to the closest distance. */
    fun focus(minFocusDiopters: Float, calibrated: Boolean): List<Float> {
        if (minFocusDiopters <= 0f) return listOf(0f)
        if (!calibrated) return (0..40).map { minFocusDiopters * it / 40f }
        val meters = listOf(
            10f, 5f, 3f, 2f, 1.5f, 1.2f, 1f, 0.8f, 0.7f, 0.6f, 0.5f, 0.45f, 0.4f, 0.35f, 0.3f,
            0.25f, 0.22f, 0.2f, 0.18f, 0.15f, 0.13f, 0.12f, 0.1f, 0.09f, 0.08f, 0.07f, 0.06f,
            0.05f, 0.04f, 0.03f, 0.025f, 0.02f,
        )
        val d = meters.map { 1f / it }.filter { it < minFocusDiopters - 0.01f }
        return listOf(0f) + d + minFocusDiopters
    }

    /** Kelvin stops; presets only when the device has no manual post-processing. */
    fun whiteBalance(manual: Boolean): List<Int> =
        if (manual) (2000..10000 step 100).toList() else WB_PRESETS

    val WB_PRESETS = listOf(2850, 4000, 5500, 6500, 7500)

    /** Exposure compensation stops at 1/3 EV, in device steps. */
    fun ev(range: Range<Int>, step: Float): List<Int> {
        val all = (range.lower..range.upper).toList()
        val thirds = all.filter { val ev = it * step * 3f; abs(ev - ev.roundToInt()) < 0.02f }
        return thirds.ifEmpty { all }
    }

    fun <T : Comparable<T>> nearestIndex(stops: List<T>, value: T, distance: (T, T) -> Double): Int {
        var best = 0
        var bestD = Double.MAX_VALUE
        stops.forEachIndexed { i, s ->
            val d = distance(s, value)
            if (d < bestD) { bestD = d; best = i }
        }
        return best
    }

    /**
     * Index of the stop to show for a value the camera keeps changing (auto ISO, speed...): it
     * stays on [previous] until the value is clearly closer to another stop, a quarter of the gap
     * past the midpoint. A reading hovering between two stops then no longer flickers.
     */
    fun <T : Comparable<T>> steadyIndex(stops: List<T>, value: T, previous: Int?, distance: (T, T) -> Double): Int {
        val nearest = nearestIndex(stops, value, distance)
        val prev = previous?.takeIf { it in stops.indices } ?: return nearest
        if (prev == nearest) return prev
        val gap = distance(stops[prev], stops[nearest])
        val margin = distance(stops[prev], value) - distance(stops[nearest], value)
        return if (margin > gap * 0.25) nearest else prev
    }

    /** Distance in stops (log2), for ISO and exposure time. */
    fun logDistance(a: Long, b: Long): Double =
        abs(log2(a.toDouble().coerceAtLeast(1.0)) - log2(b.toDouble().coerceAtLeast(1.0)))

    /** One-third EV grid for the light meter readout. */
    val METER_THIRDS: List<Float> = (-15..15).map { it / 3f }

    fun nearestIso(stops: List<Int>, iso: Int) =
        nearestIndex(stops, iso) { a, b -> abs(log2(a.toDouble()) - log2(b.toDouble().coerceAtLeast(1.0))) }

    fun nearestShutter(stops: List<Long>, ns: Long) =
        nearestIndex(stops, ns) { a, b -> abs(log2(a.toDouble()) - log2(b.toDouble().coerceAtLeast(1.0))) }

    fun nearestFloat(stops: List<Float>, v: Float) =
        nearestIndex(stops, v) { a, b -> abs((a - b).toDouble()) }

    fun nearestInt(stops: List<Int>, v: Int) =
        nearestIndex(stops, v) { a, b -> abs((a - b).toDouble()) }
}

object Format {
    fun shutter(ns: Long): String {
        if (ns <= 0) return "—"
        val s = ns / 1e9
        return if (s < 0.3) {
            // Use the nominal label when the value sits on a stop (1/125, not 1/124).
            val denom = 1.0 / s
            val nominal = listOf(
                8000, 6400, 5000, 4000, 3200, 2500, 2000, 1600, 1250, 1000, 800, 640, 500, 400,
                320, 250, 200, 160, 125, 100, 80, 60, 50, 40, 30, 25, 20, 15, 13, 10, 8, 6, 5, 4,
            ).firstOrNull { abs(it - denom) / it < 0.03 }
            "1/${nominal ?: denom.roundToInt()}"
        } else formatSeconds(s)
    }

    fun iso(iso: Int): String = if (iso <= 0) "—" else iso.toString()

    fun kelvin(k: Int): String = "${k}K"

    fun ev(index: Int, step: Float): String = evValue(index * step)

    fun evValue(ev: Float): String {
        val rounded = (ev * 10f).roundToInt() / 10f
        return when {
            abs(rounded) < 0.05f -> "%.1f".format(0f)
            rounded > 0 -> "+%.1f".format(rounded)
            else -> "\u2212%.1f".format(-rounded)
        }
    }

    fun focus(diopters: Float, calibrated: Boolean, minDiopters: Float): String {
        if (diopters <= 0.001f) return "\u221E"
        if (!calibrated) return "${(diopters / minDiopters * 100f).roundToInt()}%"
        val m = 1f / diopters
        return when {
            m >= 10f || (m >= 1f && abs(m - m.roundToInt()) < 0.05f) -> "${m.roundToInt()} m"
            m >= 1f -> "%.1f m".format(m)
            else -> "${(m * 100f).roundToInt()} cm"
        }
    }

    /** Recording time: 00:07, 12:34, 1:02:03. */
    fun duration(seconds: Long): String {
        val h = seconds / 3600
        val m = (seconds / 60) % 60
        val sec = seconds % 60
        return if (h > 0) "%d:%02d:%02d".format(Locale.US, h, m, sec) else "%02d:%02d".format(Locale.US, m, sec)
    }

    fun zoom(z: Float): String {
        val r = (z * 10f).roundToInt() / 10f
        return if (abs(r - r.roundToInt()) < 0.05f) "${r.roundToInt()}" else "%.1f".format(r)
    }
}

internal fun formatSeconds(s: Double): String {
    val r = (s * 10.0).roundToInt() / 10.0
    return if (abs(r - r.roundToInt()) < 0.05) "${r.roundToInt()}\u2033" else "${r}\u2033"
}

/** Exposure value offset of a scene luminance (linear, 0..1) from middle grey. */
fun evOffsetFromLinear(meanLinear: Double): Double = log2(meanLinear.coerceAtLeast(1e-4) / 0.18)

fun srgbToLinear(c: Double): Double = if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
