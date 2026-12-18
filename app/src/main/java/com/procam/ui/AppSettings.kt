package com.procam.ui

import android.content.Context
import androidx.core.content.edit
import com.procam.camera.CaptureFormat
import com.procam.camera.CaptureMode

data class AppSettings(
    val format: CaptureFormat = CaptureFormat.JPEG,
    val mode: CaptureMode = CaptureMode.PHOTO,
    val grid: Boolean = true,
    val level: Boolean = true,
    val histogram: Boolean = true,
    /** Red/blue stripes over overexposed/underexposed zones. */
    val exposureCheck: Boolean = false,
    val haptics: Boolean = true,
    val jpegQuality: Int = 95,
)

class SettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("procam", Context.MODE_PRIVATE)

    fun load(): AppSettings = AppSettings(
        format = enumOr(prefs.getString("format", null), CaptureFormat.JPEG),
        mode = enumOr(prefs.getString("mode", null), CaptureMode.PHOTO),
        grid = prefs.getBoolean("grid", true),
        level = prefs.getBoolean("level", true),
        histogram = prefs.getBoolean("histogram", true),
        exposureCheck = prefs.getBoolean("exposureCheck", false),
        haptics = prefs.getBoolean("haptics", true),
        jpegQuality = prefs.getInt("jpegQuality", 95),
    )

    fun save(s: AppSettings) {
        prefs.edit {
            putString("format", s.format.name)
            putString("mode", s.mode.name)
            putBoolean("grid", s.grid)
            putBoolean("level", s.level)
            putBoolean("histogram", s.histogram)
            putBoolean("exposureCheck", s.exposureCheck)
            putBoolean("haptics", s.haptics)
            putInt("jpegQuality", s.jpegQuality)
        }
    }

    private inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
        name?.let { n -> enumValues<E>().firstOrNull { it.name == n } } ?: default
}
