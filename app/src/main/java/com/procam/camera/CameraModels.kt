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

/** Picture shape in landscape terms, as sensors and streams report sizes (4:3 = 4 wide, 3 high). */
enum class AspectRatio(val w: Int, val h: Int, val label: String) {
    R4_3(4, 3, "4:3"),
    R16_9(16, 9, "16:9"),
    R1_1(1, 1, "1:1");

    val value: Float get() = w.toFloat() / h

    /** True when a stream size has this shape (within 1 %, either orientation). */
    fun matches(width: Int, height: Int): Boolean {
        if (width <= 0 || height <= 0) return false
        val a = maxOf(width, height).toFloat() / minOf(width, height)
        return abs(a - value) / value < 0.01f
    }

    companion object {
        fun of(width: Int, height: Int): AspectRatio? = entries.firstOrNull { it.matches(width, height) }
    }
}

/** Video sizes by their short side, the way cameras name them (720p, 1080p, 4K = 2160 lines). */
enum class VideoResolution(val shortSide: Int, val label: String) {
    HD(720, "720p"),
    FHD(1080, "1080p"),
    UHD(2160, "4K"),
}

/** One recordable frame size: a resolution at an aspect ratio (1080p 16:9 = 1920 x 1080). */
data class VideoSize(val ratio: AspectRatio, val resolution: VideoResolution) {
    val height: Int get() = resolution.shortSide
    val width: Int get() = resolution.shortSide * ratio.w / ratio.h
}

enum class VideoCodec(val mime: String, val label: String) {
    H264("video/avc", "H.264"),
    HEVC("video/hevc", "H.265"),
}

/** What a video recording writes: size, aspect ratio, constant frame rate and codec. */
data class VideoSpec(
    val resolution: VideoResolution = VideoResolution.FHD,
    val fps: Int = 30,
    val codec: VideoCodec = VideoCodec.HEVC,
    val ratio: AspectRatio = AspectRatio.R16_9,
    /** Slow motion: frames captured per second (120, 240), played back at 30. 0 = real time. */
    val slowMotion: Int = 0,
    /**
     * Rate of the camera's high-speed session, 0 for a regular one. Set by ProCam, not chosen:
     * slow motion, or 60 fps on phones that stream 60 only in high-speed mode (every other frame
     * of 120 is kept).
     */
    val highSpeedFps: Int = 0,
) {
    /** Frame rate of the file: 30 for slow motion, else [fps]. */
    val fileFps: Int get() = if (slowMotion > 0) SLOW_MOTION_PLAYBACK else fps

    /** Slowdown factor of a slow-motion file (x4 for 120 fps). */
    val slowFactor: Int get() = if (slowMotion > 0) slowMotion / SLOW_MOTION_PLAYBACK else 1

    val size: VideoSize get() = VideoSize(ratio, resolution)
    val width: Int get() = size.width
    val height: Int get() = size.height

    /** Bit rate: about what phone cameras use for 16:9, scaled by pixel count; H.265 a third lighter. */
    val bitRate: Int
        get() {
            val at30 = when (resolution) {
                VideoResolution.HD -> 10_000_000.0
                VideoResolution.FHD -> 20_000_000.0
                VideoResolution.UHD -> 50_000_000.0
            }
            val area = VideoSize(AspectRatio.R16_9, resolution).let { it.width.toDouble() * it.height }
            val pixels = width.toDouble() * height / area
            val codecFactor = if (codec == VideoCodec.HEVC) 0.65 else 1.0
            return (at30 * pixels * (fileFps / 30.0).pow(0.75) * codecFactor).roundToLong().toInt()
        }

    /** Longest exposure a frame can have at the rate the sensor runs. */
    val frameDurationNs: Long get() = 1_000_000_000L / (if (slowMotion > 0) slowMotion else fps)

    companion object {
        val FRAME_RATES = listOf(24, 25, 30, 60)
        val SLOW_MOTION_RATES = listOf(120, 240)
        const val SLOW_MOTION_PLAYBACK = 30

        /**
         * High-speed session rate that gives [fps] in real time by keeping every n-th frame: the
         * lowest fixed high-speed rate that is a multiple of [fps]. Null if there is none.
         */
        fun highSpeedRateFor(fps: Int, fixedRates: List<Int>): Int? =
            fixedRates.filter { it > fps && it % fps == 0 }.minOrNull()

        /**
         * Auto-exposure target range for a constant [fps]: exactly [fps, fps] when offered,
         * otherwise the range ending at [fps] with the highest floor. Pairs are (lower, upper).
         */
        fun aeFpsRange(fps: Int, ranges: List<Pair<Int, Int>>): Pair<Int, Int>? =
            ranges.firstOrNull { it.first == fps && it.second == fps }
                ?: ranges.filter { it.second == fps }.maxByOrNull { it.first }

        /**
         * The spec that will really be recorded: the requested one, stepped down to what the camera
         * ([maxFps] per size) and the encoders ([encodes]) can do. What gives way first: the codec,
         * then the frame rate, then the resolution, and the aspect ratio last.
         */
        fun resolve(
            requested: VideoSpec,
            maxFps: Map<VideoSize, Int>,
            encodes: (VideoCodec, VideoSize, Int) -> Boolean,
        ): VideoSpec? {
            val ratios = listOf(requested.ratio) + AspectRatio.entries.filter { it != requested.ratio }
            val resolutions = VideoResolution.entries.filter { it.ordinal <= requested.resolution.ordinal }.reversed() +
                VideoResolution.entries.filter { it.ordinal > requested.resolution.ordinal }
            val rates = FRAME_RATES.filter { it <= requested.fps }.reversed() + FRAME_RATES.filter { it > requested.fps }
            val codecs = listOf(requested.codec) + VideoCodec.entries.filter { it != requested.codec }
            for (ratio in ratios) for (res in resolutions) {
                val size = VideoSize(ratio, res)
                val max = maxFps[size] ?: continue
                for (fps in rates) for (codec in codecs) {
                    if (fps <= max && encodes(codec, size, fps)) return VideoSpec(res, fps, codec, ratio)
                }
            }
            return null
        }

        /**
         * The slow-motion spec to record. The slowdown (rate) is what was chosen, so it is kept
         * first: then the requested size and codec when possible, else the other codec, then the
         * nearest size (same shape first). Another rate only when none has the chosen one. Null
         * when the camera has no slow motion.
         */
        fun resolveSlowMotion(requested: VideoSpec, support: Map<VideoSize, Map<Int, Set<VideoCodec>>>): VideoSpec? {
            if (support.isEmpty()) return null
            val sizes = support.keys.sortedWith(
                compareBy<VideoSize>({ it.ratio != requested.ratio }, { kotlin.math.abs(it.resolution.ordinal - requested.resolution.ordinal) }),
            )
            val rates = listOf(requested.slowMotion) + SLOW_MOTION_RATES.filter { it != requested.slowMotion }
            val codecs = listOf(requested.codec) + VideoCodec.entries.filter { it != requested.codec }
            for (rate in rates) for (size in sizes) for (codec in codecs) {
                if (support[size]?.get(rate)?.contains(codec) == true) {
                    return requested.copy(resolution = size.resolution, ratio = size.ratio, slowMotion = rate, codec = codec)
                }
            }
            return null
        }

        /**
         * Exposure for a video frame when ProCam meters itself (the camera's auto-exposure cannot
         * hold this frame rate): the 180-degree shutter (1/(2 fps)) at the ISO the light asks for;
         * shorter at base ISO in bright light, up to one full frame at top ISO in the dark.
         * [product] is ISO x seconds. Returns (ISO, exposure ns).
         */
        fun softExposure(product: Double, fps: Int, isoMin: Int, isoMax: Int, tMinNs: Long): Pair<Int, Long> {
            val frame = 1e9 / fps
            var t = frame / 2
            var iso = product / (t / 1e9)
            if (iso < isoMin) {
                iso = isoMin.toDouble()
                t = (product / iso * 1e9).coerceAtLeast(tMinNs.toDouble())
            } else if (iso > isoMax) {
                iso = isoMax.toDouble()
                t = (product / iso * 1e9).coerceAtMost(frame)
            }
            return iso.roundToInt().coerceIn(isoMin, isoMax) to t.roundToLong()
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
    /** Largest JPEG the camera offers. */
    val jpegSize: Size,
    /** Every JPEG size the camera offers, as it lists them. */
    val jpegSizes: List<Size>,
    val rawSize: Size?,
    /** Default (4:3) viewfinder size. */
    val previewSize: Size,
    /** Every viewfinder (SurfaceTexture) size the camera offers. */
    val previewSizes: List<Size>,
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
    /** The camera reports where its stabilised lens is, sample by sample (STATISTICS_OIS_SAMPLES). */
    val hasOisData: Boolean = false,
    /** Electronic (video) stabilisation: CONTROL_VIDEO_STABILIZATION_MODE_ON. */
    val hasEis: Boolean,
    /** Stabilisation that also steadies the viewfinder (Android 13+, PREVIEW_STABILIZATION). */
    val hasPreviewStabilization: Boolean,
    /**
     * Highest frame rate the sensor can stream at each video size, from its minimum frame
     * duration for MediaRecorder (not from the auto-exposure ranges, which some phones cap at 30).
     */
    val videoMaxFps: Map<VideoSize, Int>,
    /** High-speed video ranges per size (empty without CONSTRAINED_HIGH_SPEED_VIDEO). */
    val highSpeedRanges: Map<VideoSize, List<Pair<Int, Int>>> = emptyMap(),
    /** Target frame-rate ranges the auto-exposure accepts. */
    val aeFpsRanges: List<Range<Int>>,
    val hasContinuousVideoAf: Boolean,
    val maxAfRegions: Int,
    val maxAeRegions: Int,
    val lensShadingMapAvailable: Boolean,
) {
    val manualFocus: Boolean get() = minFocusDiopters > 0f

    /** Aspect ratios the camera can shoot stills in (it lists a JPEG size of that shape). */
    val photoRatios: List<AspectRatio>
        get() = AspectRatio.entries.filter { r -> jpegSizes.any { r.matches(it.width, it.height) } }

    /** Largest JPEG of [ratio], or the largest JPEG when the camera has none of that shape. */
    fun photoSize(ratio: AspectRatio): Size =
        jpegSizes.filter { ratio.matches(it.width, it.height) }.maxByOrNull { it.width.toLong() * it.height } ?: jpegSize

    /** Viewfinder of [ratio] (up to 1920 x 1080), or the 4:3 one when the camera has none. */
    fun previewSize(ratio: AspectRatio): Size =
        previewSizes.filter { it.width <= 1920 && it.height <= 1080 && ratio.matches(it.width, it.height) }
            .maxByOrNull { it.width.toLong() * it.height } ?: previewSize

    /** Video aspect ratios with at least one recordable size. */
    val videoRatios: List<AspectRatio> get() = AspectRatio.entries.filter { r -> videoMaxFps.keys.any { it.ratio == r } }

    /**
     * High-speed (constrained) video: for each size, the frame-rate ranges the camera offers,
     * as (lower, upper). Fixed ones (120, 120) record; variable ones (30, 120) preview.
     */
    fun highSpeedFixedRates(size: VideoSize): List<Int> =
        highSpeedRanges[size].orEmpty().filter { it.first == it.second }.map { it.second }.distinct().sorted()

    /** Can the camera's auto-exposure run at [fps]? Otherwise ProCam meters video itself. */
    fun aeSupports(fps: Int): Boolean = VideoSpec.aeFpsRange(fps, aeFpsRanges.map { it.lower to it.upper }) != null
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
    /** Report the lens's OIS shifts with each frame (filming for Gyroflow with OIS on). */
    val oisData: Boolean = false,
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
    /** Stabilisation the camera reports it really applied to the last frame (null: not reported). */
    val oisApplied: Boolean? = null,
    val eisApplied: Boolean? = null,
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
