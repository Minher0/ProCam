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
    val haptics: Boolean = true,
    val shutterSound: Boolean = true,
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
        haptics = prefs.getBoolean("haptics", true),
        shutterSound = prefs.getBoolean("shutterSound", true),
        jpegQuality = prefs.getInt("jpegQuality", 95),
    )

    fun save(s: AppSettings) {
        prefs.edit {
            putString("format", s.format.name)
            putString("mode", s.mode.name)
            putBoolean("grid", s.grid)
            putBoolean("level", s.level)
            putBoolean("histogram", s.histogram)
            putBoolean("haptics", s.haptics)
            putBoolean("shutterSound", s.shutterSound)
            putInt("jpegQuality", s.jpegQuality)
        }
    }

    private inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
        name?.let { n -> enumValues<E>().firstOrNull { it.name == n } } ?: default
}
