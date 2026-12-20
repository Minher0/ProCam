package com.procam.ui

import android.content.Context
import androidx.core.content.edit
import com.procam.camera.CaptureFormat
import com.procam.camera.AspectRatio
import com.procam.camera.CaptureMode
import com.procam.camera.PeakingColor
import com.procam.camera.VideoCodec
import com.procam.camera.VideoResolution
import com.procam.camera.VideoSpec

data class AppSettings(
    val format: CaptureFormat = CaptureFormat.JPEG,
    val mode: CaptureMode = CaptureMode.PHOTO,
    val grid: Boolean = true,
    val level: Boolean = true,
    val histogram: Boolean = true,
    /** Red/blue stripes over overexposed/underexposed zones. */
    val exposureCheck: Boolean = false,
    /** Coloured outlines on the sharp edges while focusing by hand (Pro). */
    val focusPeaking: Boolean = true,
    val peakingColor: PeakingColor = PeakingColor.AMBER,
    val haptics: Boolean = true,
    val jpegQuality: Int = 95,
    /** Store DNGs uncompressed where the phone compresses them: same data, about four times bigger. */
    val uncompressedDng: Boolean = false,
    /** Shape of the stills (the JPEG; a DNG keeps the whole sensor). */
    val photoRatio: AspectRatio = AspectRatio.R4_3,
    /** Requested video format; the camera may record a lower one (see VideoSpec.resolve). */
    val video: VideoSpec = VideoSpec(),
    /** Optical stabilisation in Pro and video modes (Photo always uses it). */
    val ois: Boolean = true,
    /** Electronic stabilisation in the video modes. */
    val eis: Boolean = true,
    /**
     * Videos for Gyroflow: optical and electronic stabilisation off while filming, and the
     * gyroscope and accelerometer samples embedded in the MP4 for Gyroflow to stabilise it.
     */
    val gyroflow: Boolean = false,
    /**
     * Filming for Gyroflow on a camera that does not report its lens's movements: keep the
     * optical stabilisation on anyway; its shifts are then estimated from the gyroscope.
     */
    val gyroflowOis: Boolean = false,
    /** Night mode in Photo: a burst of longer exposures, aligned and merged (RAW and JPEG). */
    val night: Boolean = false,
    /** Burst while the shutter (on screen, or volume down) is held, in Photo and Pro. */
    val burst: Boolean = true,
) {
    /**
     * Optical stabilisation as the camera gets it. Filming for Gyroflow: when the camera reports
     * the lens's movements ([oisData]) the usual switch, and they go into the file with the gyro;
     * otherwise its own switch, off unless chosen, and the movements are estimated.
     */
    fun oisFor(mode: CaptureMode, oisData: Boolean): Boolean = when {
        mode.video && gyroflow -> if (oisData) ois else gyroflowOis
        mode == CaptureMode.PHOTO -> true
        else -> ois
    }

    /** Electronic stabilisation as the camera gets it. */
    fun eisFor(mode: CaptureMode): Boolean = eis && !(mode.video && gyroflow)
}


class SettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("procam", Context.MODE_PRIVATE)

    fun load(): AppSettings = AppSettings(
        format = enumOr(prefs.getString("format", null), CaptureFormat.JPEG),
        mode = enumOr(prefs.getString("mode", null), CaptureMode.PHOTO),
        grid = prefs.getBoolean("grid", true),
        level = prefs.getBoolean("level", true),
        histogram = prefs.getBoolean("histogram", true),
        exposureCheck = prefs.getBoolean("exposureCheck", false),
        focusPeaking = prefs.getBoolean("focusPeaking", true),
        peakingColor = enumOr(prefs.getString("peakingColor", null), PeakingColor.AMBER),
        haptics = prefs.getBoolean("haptics", true),
        jpegQuality = prefs.getInt("jpegQuality", 95),
        uncompressedDng = prefs.getBoolean("uncompressedDng", false),
        video = VideoSpec(
            resolution = enumOr(prefs.getString("videoResolution", null), VideoResolution.FHD),
            fps = prefs.getInt("videoFps", 30).takeIf { it in VideoSpec.FRAME_RATES } ?: 30,
            codec = enumOr(prefs.getString("videoCodec", null), VideoCodec.HEVC),
            ratio = enumOr(prefs.getString("videoRatio", null), AspectRatio.R16_9),
            slowMotion = prefs.getInt("videoSlowMotion", 0).takeIf { it in VideoSpec.SLOW_MOTION_RATES } ?: 0,
        ),
        photoRatio = enumOr(prefs.getString("photoRatio", null), AspectRatio.R4_3),
        ois = prefs.getBoolean("ois", true),
        eis = prefs.getBoolean("eis", true),
        gyroflow = prefs.getBoolean("gyroflow", false),
        gyroflowOis = prefs.getBoolean("gyroflowOis", false),
        night = prefs.getBoolean("night", false),
        burst = prefs.getBoolean("burst", true),
    )

    fun save(s: AppSettings) {
        prefs.edit {
            putString("format", s.format.name)
            putString("mode", s.mode.name)
            putBoolean("grid", s.grid)
            putBoolean("level", s.level)
            putBoolean("histogram", s.histogram)
            putBoolean("exposureCheck", s.exposureCheck)
            putBoolean("focusPeaking", s.focusPeaking)
            putString("peakingColor", s.peakingColor.name)
            putBoolean("haptics", s.haptics)
            putInt("jpegQuality", s.jpegQuality)
            putBoolean("uncompressedDng", s.uncompressedDng)
            putString("videoResolution", s.video.resolution.name)
            putInt("videoFps", s.video.fps)
            putString("videoCodec", s.video.codec.name)
            putString("videoRatio", s.video.ratio.name)
            putInt("videoSlowMotion", s.video.slowMotion)
            putString("photoRatio", s.photoRatio.name)
            putBoolean("ois", s.ois)
            putBoolean("eis", s.eis)
            putBoolean("gyroflow", s.gyroflow)
            putBoolean("gyroflowOis", s.gyroflowOis)
            putBoolean("night", s.night)
            putBoolean("burst", s.burst)
        }
    }

    private inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
        name?.let { n -> enumValues<E>().firstOrNull { it.name == n } } ?: default
}
