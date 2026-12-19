package com.procam.camera

import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureResult
import android.media.MediaRecorder
import android.os.Build
import android.util.Size
import java.util.Locale

/**
 * Plain-text report of what the phone declares to apps through Camera2 (sizes, frame rates,
 * stabilisation, capabilities), what its encoders accept, and what the last frame really used.
 * ProCam builds its menus from these same values; the report lets anyone check them.
 */
object CameraReport {

    fun build(
        manager: CameraManager,
        currentId: String?,
        last: CaptureResult?,
        requested: RequestParams,
        video: VideoSpec?,
    ): String = buildString {
        appendLine("ProCam · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        appendLine("Caméra active : ${currentId ?: "-"}")
        val ids = runCatching { manager.cameraIdList.toList() }.getOrDefault(emptyList())
        val ordered = listOfNotNull(currentId) + ids.filter { it != currentId }
        for (id in ordered) {
            val c = runCatching { manager.getCameraCharacteristics(id) }.getOrNull() ?: continue
            appendLine()
            camera(id, c)
        }
        appendLine()
        hiddenCameras(manager, ids)
        appendLine()
        appendLine("== Encodeurs vidéo ==")
        VideoCodec.entries.forEach { codec ->
            val list = EncoderSupport.describe(codec)
            if (list.isEmpty()) appendLine("${codec.label} : aucun") else list.forEach { appendLine("${codec.label} : $it") }
        }
        appendLine()
        appendLine("== Dernière image (ce que la caméra applique vraiment) ==")
        if (last == null) {
            appendLine("aucune")
        } else {
            val ae = last.get(CaptureResult.CONTROL_AE_MODE)
            val range = last.get(CaptureResult.CONTROL_AE_TARGET_FPS_RANGE)
            val frame = last.get(CaptureResult.SENSOR_FRAME_DURATION)
            val exposure = last.get(CaptureResult.SENSOR_EXPOSURE_TIME)
            appendLine(
                "AE ${if (ae == CameraMetadata.CONTROL_AE_MODE_OFF) "manuelle" else "auto"}" +
                    (range?.let { " · plage [${it.lower}, ${it.upper}] i/s" } ?: "") +
                    (frame?.let { " · durée d'image %.1f ms (%.1f i/s)".format(Locale.US, it / 1e6, 1e9 / it) } ?: "") +
                    (exposure?.let { " · exposition ${Format.shutter(it)}" } ?: "") +
                    (last.get(CaptureResult.SENSOR_SENSITIVITY)?.let { " · ISO $it" } ?: ""),
            )
            appendLine(
                "OIS ${onOff(last.get(CaptureResult.LENS_OPTICAL_STABILIZATION_MODE), CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON)}" +
                    " · stabilisation vidéo ${videoStab(last.get(CaptureResult.CONTROL_VIDEO_STABILIZATION_MODE))}" +
                    " · AF ${afMode(last.get(CaptureResult.CONTROL_AF_MODE))}",
            )
        }
        appendLine(
            "Demandé par ProCam : OIS ${if (requested.ois) "oui" else "non"}, EIS ${if (requested.eis && requested.video) "oui" else "non"}" +
                (video?.let { " · vidéo ${it.resolution.label} ${it.ratio.label} ${it.fps} i/s ${it.codec.label}" } ?: ""),
        )
    }

    private fun StringBuilder.camera(id: String, c: CameraCharacteristics) {
        val facing = when (c.get(CameraCharacteristics.LENS_FACING)) {
            CameraMetadata.LENS_FACING_BACK -> "arrière"
            CameraMetadata.LENS_FACING_FRONT -> "avant"
            else -> "externe"
        }
        appendLine("== Caméra $id ($facing) ==")
        appendLine("Niveau : ${level(c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL))}")
        val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toList().orEmpty()
        appendLine("Capacités : ${caps.joinToString(", ") { capability(it) }}")
        if (c.physicalCameraIds.isNotEmpty()) {
            appendLine("Caméras physiques : ${c.physicalCameraIds.joinToString(", ")}")
        }
        c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.let { f ->
            appendLine("Focales : ${f.joinToString(", ") { "%.2f mm".format(Locale.US, it) }}")
        }
        c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)?.let { appendLine("Capteur (pixels) : ${it.width} × ${it.height} (${mp(it)})") }

        val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return
        appendLine("JPEG : ${sizes(map.getOutputSizes(ImageFormat.JPEG))}")
        map.getOutputSizes(ImageFormat.RAW_SENSOR)?.takeIf { it.isNotEmpty() }?.let { appendLine("RAW : ${sizes(it)}") }
        if (Build.VERSION.SDK_INT >= 31) {
            c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)?.let { max ->
                appendLine("JPEG pleine résolution (mode max) : ${sizes(max.getOutputSizes(ImageFormat.JPEG))}")
                max.getOutputSizes(ImageFormat.RAW_SENSOR)?.takeIf { it.isNotEmpty() }?.let { appendLine("RAW pleine résolution (mode max) : ${sizes(it)}") }
            }
        }
        map.getOutputSizes(ImageFormat.RAW10)?.takeIf { it.isNotEmpty() }?.let { appendLine("RAW10 : ${sizes(it)}") }
        if (Build.VERSION.SDK_INT >= 31) {
            c.get(CameraCharacteristics.SENSOR_INFO_BINNING_FACTOR)?.let { appendLine("Regroupement de pixels déclaré : ${it.width} × ${it.height}") }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            c.get(CameraCharacteristics.SCALER_AVAILABLE_STREAM_USE_CASES)?.takeIf { it.isNotEmpty() }?.let { cases ->
                appendLine("Cas d'usage de flux : ${cases.joinToString(", ") { "0x" + it.toString(16) }}")
            }
        }
        vendorKeys(c)
        appendLine("Viseur : ${sizes(map.getOutputSizes(SurfaceTexture::class.java)?.filter { it.width <= 1920 }?.toTypedArray())}")
        val rec = map.getOutputSizes(MediaRecorder::class.java).orEmpty().sortedByDescending { it.width.toLong() * it.height }
        appendLine("Vidéo (taille ≤ cadence max du capteur) :")
        rec.forEach { s ->
            val d = runCatching { map.getOutputMinFrameDuration(MediaRecorder::class.java, s) }.getOrDefault(0L)
            val fps = if (d > 0) "%.0f".format(Locale.US, 1e9 / d) else "?"
            appendLine("  ${s.width} × ${s.height} ${AspectRatio.of(s.width, s.height)?.label ?: ""} ≤ $fps i/s")
        }
        val ranges = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
        appendLine("Plages de cadence de l'auto-exposition : ${ranges.joinToString(" ") { "[${it.lower}, ${it.upper}]" }}")
        if (CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO in caps) {
            val hs = map.highSpeedVideoSizes.orEmpty()
            appendLine("Vidéo haute vitesse : " + hs.joinToString("; ") { s ->
                "${s.width}×${s.height} " + map.getHighSpeedVideoFpsRangesFor(s).joinToString(" ") { "[${it.lower}, ${it.upper}]" }
            })
        }
        appendLine("OIS : ${c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)?.joinToString(", ") { if (it == 1) "ON" else "OFF" } ?: "-"}")
        val oisData = c.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_OIS_DATA_MODES)
            ?.contains(CameraMetadata.STATISTICS_OIS_DATA_MODE_ON) == true
        appendLine("Positions de l'OIS fournies (pour Gyroflow) : ${if (oisData) "oui" else "non"}")
        appendLine("Stabilisation vidéo : ${c.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)?.joinToString(", ") { videoStab(it) } ?: "-"}")
        val iso = c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val exp = c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        appendLine(
            "ISO : ${iso?.let { "${it.lower}–${it.upper}" } ?: "-"} · exposition : " +
                (exp?.let { "${Format.shutter(it.lower)} – ${Format.shutter(it.upper)}" } ?: "-") +
                " · MAP mini : ${c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f} dioptries" +
                " · flash : ${if (c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true) "oui" else "non"}",
        )
    }

    /**
     * Camera IDs the phone does not list. Some brands keep their extra lenses (ultra-wide, macro,
     * telephoto) out of the list for apps they have not approved; asking for an ID directly shows
     * whether it is only unlisted or refused outright.
     */
    private fun StringBuilder.hiddenCameras(manager: CameraManager, listed: List<String>) {
        appendLine("== Caméras non listées (essai des numéros 0 à $HIDDEN_ID_MAX) ==")
        val refused = mutableListOf<String>()
        for (n in 0..HIDDEN_ID_MAX) {
            val id = n.toString()
            if (id in listed) continue
            val result = runCatching { manager.getCameraCharacteristics(id) }
            val c = result.getOrNull()
            if (c == null) {
                refused += id
                continue
            }
            val facing = when (c.get(CameraCharacteristics.LENS_FACING)) {
                CameraMetadata.LENS_FACING_BACK -> "arrière"
                CameraMetadata.LENS_FACING_FRONT -> "avant"
                else -> "externe"
            }
            val focal = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
            val pixels = c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
            val raw = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(ImageFormat.RAW_SENSOR)
                ?.maxByOrNull { it.width.toLong() * it.height }
            appendLine(
                "Caméra $id accessible : $facing" +
                    (focal?.let { " · %.2f mm".format(Locale.US, it) } ?: "") +
                    (pixels?.let { " · capteur ${it.width} × ${it.height} (${mp(it)})" } ?: "") +
                    (raw?.let { " · RAW ${it.width} × ${it.height}" } ?: " · pas de RAW"),
            )
        }
        appendLine(if (refused.isEmpty()) "Aucun numéro refusé" else "Refusées ou absentes : ${refused.joinToString(", ")}")
    }

    /**
     * Brand-specific settings (vendor tags) whose names point at full-resolution capture, sensor
     * modes or pixel binning, with the values the camera declares for them.
     */
    private fun StringBuilder.vendorKeys(c: CameraCharacteristics) {
        val chars = c.keys.filter { isVendor(it.name) }
        val requests = c.availableCaptureRequestKeys.filter { isVendor(it.name) }
        val results = c.availableCaptureResultKeys.filter { isVendor(it.name) }
        val session = c.availableSessionKeys.filter { isVendor(it.name) }
        appendLine(
            "Réglages propres à la marque : ${chars.size} caractéristiques, ${requests.size} réglages de prise, " +
                "${results.size} résultats, ${session.size} réglages de session",
        )
        chars.filter { relevant(it.name) }.sortedBy { it.name }.forEach { key ->
            appendLine("  [carac.] ${key.name} = ${value(runCatching { c.get(key) }.getOrNull())}")
        }
        requests.filter { relevant(it.name) }.sortedBy { it.name }.forEach { appendLine("  [prise] ${it.name}") }
        session.filter { relevant(it.name) }.sortedBy { it.name }.forEach { appendLine("  [session] ${it.name}") }
        results.filter { relevant(it.name) }.sortedBy { it.name }.forEach { appendLine("  [résultat] ${it.name}") }
    }

    fun isVendor(name: String) = !name.startsWith("android.")

    /** Names worth listing: full resolution, remosaic, sensor modes, binning, stream use cases. */
    fun relevant(name: String): Boolean {
        val n = name.lowercase(Locale.US)
        return RELEVANT_WORDS.any { it in n }
    }

    /** A characteristic's value as short text: arrays are shown in full up to a limit. */
    fun value(v: Any?): String {
        fun <T> list(items: List<T>): String =
            items.take(VALUE_ITEMS).joinToString(", ", "[", if (items.size > VALUE_ITEMS) ", … (${items.size})]" else "]")
        return when (v) {
            null -> "-"
            is IntArray -> list(v.toList())
            is LongArray -> list(v.toList())
            is FloatArray -> list(v.toList())
            is DoubleArray -> list(v.toList())
            is ByteArray -> list(v.toList())
            is BooleanArray -> list(v.toList())
            is Array<*> -> list(v.toList())
            else -> v.toString()
        }
    }

    private const val HIDDEN_ID_MAX = 15
    private const val VALUE_ITEMS = 48
    private val RELEVANT_WORDS = listOf(
        "remosaic", "quad", "qcfa", "cfa", "sensor_meta", "sensormode", "sensor_mode", "full_size", "fullsize",
        "highres", "high_res", "hires", "superres", "super_res", "resolution", "binning", "pixel", "usecase",
        "use_case", "sessionmode", "session_mode", "opmode", "op_mode", "operation", "200m", "108m", "50m",
    )

    private fun mp(s: Size) = "%.1f MP".format(Locale.US, s.width.toLong() * s.height / 1e6)

    private fun sizes(list: Array<Size>?): String =
        list.orEmpty().sortedByDescending { it.width.toLong() * it.height }
            .joinToString(", ") { s -> "${s.width}×${s.height} (${mp(s)}${AspectRatio.of(s.width, s.height)?.let { " " + it.label } ?: ""})" }
            .ifEmpty { "-" }

    private fun onOff(v: Int?, on: Int) = when (v) {
        null -> "non indiqué"
        on -> "ON"
        else -> "OFF"
    }

    private fun videoStab(v: Int?) = when (v) {
        null -> "non indiquée"
        CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF -> "OFF"
        CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON -> "ON"
        2 -> "PREVIEW_STABILIZATION"
        else -> v.toString()
    }

    private fun afMode(v: Int?) = when (v) {
        CameraMetadata.CONTROL_AF_MODE_OFF -> "manuel"
        CameraMetadata.CONTROL_AF_MODE_AUTO -> "auto"
        CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE -> "continu photo"
        CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO -> "continu vidéo"
        null -> "non indiqué"
        else -> v.toString()
    }

    private fun level(v: Int?) = when (v) {
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
        CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
        else -> v.toString()
    }

    private fun capability(v: Int) = when (v) {
        0 -> "BACKWARD_COMPATIBLE"
        1 -> "MANUAL_SENSOR"
        2 -> "MANUAL_POST_PROCESSING"
        3 -> "RAW"
        4 -> "PRIVATE_REPROCESSING"
        5 -> "READ_SENSOR_SETTINGS"
        6 -> "BURST_CAPTURE"
        7 -> "YUV_REPROCESSING"
        8 -> "DEPTH_OUTPUT"
        9 -> "CONSTRAINED_HIGH_SPEED_VIDEO"
        10 -> "MOTION_TRACKING"
        11 -> "LOGICAL_MULTI_CAMERA"
        12 -> "MONOCHROME"
        13 -> "SECURE_IMAGE_DATA"
        14 -> "SYSTEM_CAMERA"
        15 -> "OFFLINE_PROCESSING"
        16 -> "ULTRA_HIGH_RESOLUTION_SENSOR"
        17 -> "REMOSAIC_REPROCESSING"
        18 -> "DYNAMIC_RANGE_TEN_BIT"
        19 -> "STREAM_USE_CASE"
        20 -> "COLOR_SPACE_PROFILES"
        else -> v.toString()
    }
}
