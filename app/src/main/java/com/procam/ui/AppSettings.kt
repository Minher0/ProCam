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
    /** RAW frames averaged into each DNG (1 = a single frame). */
    val rawStack: Int = 4,
    /** Shape of the stills (the JPEG; a DNG keeps the whole sensor). */
    val photoRatio: AspectRatio = AspectRatio.R4_3,
    /** Requested video format; the camera may record a lower one (see VideoSpec.resolve). */
    val video: VideoSpec = VideoSpec(),
    /** Optical stabilisation in Pro and video modes (Photo always uses it). */
    val ois: Boolean = true,
    /** Electronic stabilisation in the video modes. */
    val eis: Boolean = true,
)

/** Choices for [AppSettings.rawStack]: off, 4 or 8 frames. */
val RAW_STACK_CHOICES = listOf(1, 4, 8)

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
        video = VideoSpec(
            resolution = enumOr(prefs.getString("videoResolution", null), VideoResolution.FHD),
            fps = prefs.getInt("videoFps", 30).takeIf { it in VideoSpec.FRAME_RATES } ?: 30,
            codec = enumOr(prefs.getString("videoCodec", null), VideoCodec.HEVC),
            ratio = enumOr(prefs.getString("videoRatio", null), AspectRatio.R16_9),
            slowMotion = prefs.getInt("videoSlowMotion", 0).takeIf { it in VideoSpec.SLOW_MOTION_RATES } ?: 0,
        ),
        photoRatio = enumOr(prefs.getString("photoRatio", null), AspectRatio.R4_3),
        rawStack = prefs.getInt("rawStack", 4).takeIf { it in RAW_STACK_CHOICES } ?: 4,
        ois = prefs.getBoolean("ois", true),
        eis = prefs.getBoolean("eis", true),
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
            putString("videoResolution", s.video.resolution.name)
            putInt("videoFps", s.video.fps)
            putString("videoCodec", s.video.codec.name)
            putString("videoRatio", s.video.ratio.name)
            putInt("videoSlowMotion", s.video.slowMotion)
            putString("photoRatio", s.photoRatio.name)
            putInt("rawStack", s.rawStack)
            putBoolean("ois", s.ois)
            putBoolean("eis", s.eis)
        }
    }

    private inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
        name?.let { n -> enumValues<E>().firstOrNull { it.name == n } } ?: default
}
