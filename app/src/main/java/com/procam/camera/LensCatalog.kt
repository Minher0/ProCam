package com.procam.camera

import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA
import android.hardware.camera2.CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING
import android.hardware.camera2.CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR
import android.hardware.camera2.CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.media.MediaRecorder
import android.os.Build
import android.util.Range
import android.util.Size
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** A lens button: which camera to open and at what zoom. */
data class LensOption(
    val cameraId: String,
    /** Zoom ratio to apply on that camera. */
    val zoom: Float,
    /** Magnification relative to the main back camera, shown as "0.5", "1", "3". */
    val magnification: Float,
    /** A close-up lens (fixed focus a few centimetres away), shown apart from the zoom steps. */
    val macro: Boolean = false,
)

class LensCatalog(private val manager: CameraManager) {

    val backId: String?
    val frontId: String?
    private val infoCache = HashMap<String, CameraInfo>()
    private val charCache = HashMap<String, CameraCharacteristics>()

    init {
        val ids = runCatching { manager.cameraIdList.toList() }.getOrDefault(emptyList())
        backId = ids.firstOrNull { facing(it) == CameraMetadata.LENS_FACING_BACK }
        frontId = ids.firstOrNull { facing(it) == CameraMetadata.LENS_FACING_FRONT }
    }

    /**
     * Listed cameras, then those the phone does not list but lets apps open: some brands keep
     * their ultra-wide and macro lenses out of the list (Xiaomi on HyperOS, for one).
     */
    private val allIds: List<String> = run {
        val listed = runCatching { manager.cameraIdList.toList() }.getOrDefault(emptyList())
        val hidden = (0..HIDDEN_ID_MAX).map { it.toString() }
            .filter { it !in listed && runCatching { characteristics(it) }.isSuccess }
        listed + hidden
    }

    fun characteristics(id: String): CameraCharacteristics =
        charCache.getOrPut(id) { manager.getCameraCharacteristics(id) }

    private fun facing(id: String) = runCatching {
        characteristics(id).get(CameraCharacteristics.LENS_FACING)
    }.getOrNull()

    fun info(id: String): CameraInfo = infoCache.getOrPut(id) { buildInfo(id) }

    /** Lens buttons for one side of the phone, sorted by magnification. */
    fun lensOptions(front: Boolean): List<LensOption> {
        val mainId = (if (front) frontId else backId) ?: return emptyList()
        val main = info(mainId)
        val options = mutableListOf<LensOption>()
        fun addUnique(o: LensOption) {
            if (options.none { abs(it.magnification - o.magnification) < 0.15f }) options += o
        }
        addUnique(LensOption(mainId, 1f, 1f))
        if (main.usesZoomRatio && main.zoomMin < 0.95f) {
            addUnique(LensOption(mainId, main.zoomMin, main.zoomMin))
        }
        // Physical lenses behind a logical camera, reached through the zoom ratio.
        if (main.usesZoomRatio) {
            main.physicalEquivalentFocals.forEach { f ->
                val m = niceMagnification(f / main.equivalentFocal)
                if (m in main.zoomMin..main.zoomMax) addUnique(LensOption(mainId, m, m))
            }
        }
        // Separate cameras on the same side that the main camera cannot reach by zooming.
        var macro: LensOption? = null
        if (!front) {
            allIds.filter { it != mainId && facing(it) == CameraMetadata.LENS_FACING_BACK && isColorCamera(it) }
                .forEach { id ->
                    val other = runCatching { info(id) }.getOrNull() ?: return@forEach
                    val m = niceMagnification(other.equivalentFocal / main.equivalentFocal)
                    if (macro == null && isMacro(other, m)) {
                        macro = LensOption(id, 1f, m, macro = true)
                        return@forEach
                    }
                    val reachable = main.usesZoomRatio && m in main.zoomMin..main.zoomMax &&
                        main.physicalEquivalentFocals.any { abs(it / main.equivalentFocal - m) < 0.2f }
                    if (!reachable) addUnique(LensOption(id, 1f, m))
                }
        }
        if (2f in main.zoomMin..main.zoomMax) addUnique(LensOption(mainId, 2f, 2f))
        return options.sortedBy { it.magnification } + listOfNotNull(macro)
    }

    /** A regular colour camera, not a depth, infrared or monochrome helper sensor. */
    private fun isColorCamera(id: String): Boolean {
        val caps = runCatching { characteristics(id).get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) }
            .getOrNull()?.toSet().orEmpty()
        return CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE in caps &&
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MONOCHROME !in caps &&
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_DEPTH_OUTPUT !in caps
    }

    /**
     * Macro modules are small sensors (2 to 5 MP) with about the main camera's field of view or
     * narrower; ultra-wide and telephoto modules have far more pixels.
     */
    private fun isMacro(c: CameraInfo, magnification: Float): Boolean =
        c.jpegSize.width.toLong() * c.jpegSize.height <= MACRO_MAX_PIXELS && magnification >= 0.75f

    private fun niceMagnification(m: Float): Float = when {
        m < 1f -> (m * 10f).roundToInt() / 10f
        m < 10f -> (m * 2f).roundToInt() / 2f
        else -> m.roundToInt().toFloat()
    }

    private fun buildInfo(id: String): CameraInfo {
        val c = characteristics(id)
        val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toSet().orEmpty()
        val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
        val jpegSizes = map.getOutputSizes(ImageFormat.JPEG).orEmpty()
        val jpegSize = jpegSizes.maxByOrNull { it.width.toLong() * it.height } ?: Size(4000, 3000)
        val rawSizes = map.getOutputSizes(ImageFormat.RAW_SENSOR).orEmpty()
        val rawSize = rawSizes.maxByOrNull { it.width.toLong() * it.height }
        val supportsRaw = REQUEST_AVAILABLE_CAPABILITIES_RAW in caps && rawSize != null
        val aspect = jpegSize.width.toFloat() / jpegSize.height
        val previewSizes = map.getOutputSizes(SurfaceTexture::class.java).orEmpty()
        val preview = choosePreviewSize(previewSizes, aspect)

        val focal = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 4.5f
        val sensor = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val equivalent = equivalentFocal(focal, sensor?.width, sensor?.height)

        val physicalFocals = if (REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA in caps) {
            c.physicalCameraIds.mapNotNull { pid ->
                runCatching {
                    val pc = manager.getCameraCharacteristics(pid)
                    val pf = pc.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
                        ?: return@runCatching null
                    val ps = pc.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
                    equivalentFocal(pf, ps?.width, ps?.height)
                }.getOrNull()
            }
        } else emptyList()

        val zoomRange: Range<Float>? = if (Build.VERSION.SDK_INT >= 30) {
            c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
        } else null
        val maxDigital = c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f

        val afModes = c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.toSet().orEmpty()
        val ois = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)?.toSet().orEmpty()
        val shading = c.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_LENS_SHADING_MAP_MODES)?.toSet().orEmpty()
        val eis = c.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)?.toSet().orEmpty()
        val fpsRanges = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.toList().orEmpty()
        val recorderSizes = runCatching { map.getOutputSizes(MediaRecorder::class.java) }.getOrNull().orEmpty()
        // What the sensor can stream at each size: its minimum frame duration for that output.
        val videoMaxFps = AspectRatio.entries.flatMap { ratio -> VideoResolution.entries.map { VideoSize(ratio, it) } }
            .mapNotNull { v ->
                val size = recorderSizes.firstOrNull { it.width == v.width && it.height == v.height } ?: return@mapNotNull null
                val minDuration = runCatching { map.getOutputMinFrameDuration(MediaRecorder::class.java, size) }.getOrDefault(0L)
                v to if (minDuration > 0) (1e9 / minDuration).toInt() else 30
            }.toMap()

        return CameraInfo(
            id = id,
            isFront = c.get(CameraCharacteristics.LENS_FACING) == CameraMetadata.LENS_FACING_FRONT,
            sensorOrientation = c.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90,
            activeArray = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
                ?: android.graphics.Rect(0, 0, jpegSize.width, jpegSize.height),
            jpegSize = jpegSize,
            jpegSizes = jpegSizes.toList(),
            rawSize = rawSize,
            previewSize = preview,
            previewSizes = previewSizes.toList(),
            supportsRaw = supportsRaw,
            manualSensor = REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in caps,
            manualPostProcessing = REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING in caps,
            isoRange = c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) ?: Range(100, 3200),
            exposureRange = c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
                ?: Range(100_000L, 250_000_000L),
            minFocusDiopters = c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f,
            focusCalibrated = c.get(CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION) !=
                CameraMetadata.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_UNCALIBRATED,
            hasContinuousAf = CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE in afModes,
            evRange = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(0, 0),
            evStep = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: (1f / 3f),
            hasFlash = c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true,
            zoomMin = zoomRange?.lower ?: 1f,
            zoomMax = zoomRange?.upper ?: maxDigital,
            usesZoomRatio = zoomRange != null,
            equivalentFocal = equivalent,
            physicalEquivalentFocals = physicalFocals,
            hasOis = CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON in ois,
            hasOisData = CameraMetadata.STATISTICS_OIS_DATA_MODE_ON in
                c.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_OIS_DATA_MODES)?.toSet().orEmpty(),
            hasEis = CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON in eis,
            hasPreviewStabilization = Build.VERSION.SDK_INT >= 33 &&
                CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION in eis,
            videoMaxFps = videoMaxFps,
            highSpeedRanges = highSpeed(map, caps),
            aeFpsRanges = fpsRanges,
            hasContinuousVideoAf = CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO in afModes,
            maxAfRegions = c.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0,
            maxAeRegions = c.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0,
            lensShadingMapAvailable = CameraMetadata.STATISTICS_LENS_SHADING_MAP_MODE_ON in shading,
        )
    }

    /** High-speed video sizes we can name (720p, 1080p...) and their frame-rate ranges. */
    private fun highSpeed(map: android.hardware.camera2.params.StreamConfigurationMap, caps: Set<Int>): Map<VideoSize, List<Pair<Int, Int>>> {
        if (CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO !in caps) return emptyMap()
        return runCatching {
            map.highSpeedVideoSizes.orEmpty().mapNotNull { size ->
                val v = AspectRatio.entries.flatMap { r -> VideoResolution.entries.map { VideoSize(r, it) } }
                    .firstOrNull { it.width == size.width && it.height == size.height } ?: return@mapNotNull null
                v to map.getHighSpeedVideoFpsRangesFor(size).map { it.lower to it.upper }
            }.toMap()
        }.getOrDefault(emptyMap())
    }

    companion object {
        /** Camera IDs tried beyond the listed ones. */
        private const val HIDDEN_ID_MAX = 15
        private const val MACRO_MAX_PIXELS = 5_200_000L

        /** 35 mm equivalent: scale by the ratio of a full-frame diagonal (43.27 mm) to the sensor's. */
        fun equivalentFocal(focal: Float, sensorW: Float?, sensorH: Float?): Float {
            if (sensorW == null || sensorH == null || sensorW <= 0f) return focal * 7f
            return focal * 43.27f / sqrt(sensorW * sensorW + sensorH * sensorH)
        }

        /**
         * Largest preview with the capture's aspect ratio that stays within the PREVIEW size class
         * (1440 x 1080 for 4:3), so preview + JPEG + RAW remains a guaranteed stream combination.
         */
        fun choosePreviewSize(sizes: Array<out Size>, aspect: Float): Size {
            val fitting = sizes.filter { it.width <= 1920 && it.height <= 1080 }
            val sameAspect = fitting.filter { abs(it.width.toFloat() / it.height - aspect) < 0.02f }
            return (sameAspect.ifEmpty { fitting }.ifEmpty { sizes.toList() })
                .maxByOrNull { it.width.toLong() * it.height } ?: Size(1440, 1080)
        }
    }
}
