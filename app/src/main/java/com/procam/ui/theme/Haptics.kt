package com.procam.ui.theme

import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalView
import androidx.core.view.HapticFeedbackConstantsCompat
import androidx.core.view.ViewCompat

/** Haptics named by meaning, not by motor pattern (motionist law 14). */
enum class Haptic { PRESS, TOGGLE_ON, TOGGLE_OFF, CONFIRM, REJECT, DRAG_START, DRAG_SNAP, SEGMENT_TICK, LONG_PRESS, SHUTTER }

@Stable
fun interface Haptics {
    fun perform(h: Haptic)
}

val LocalHaptics = staticCompositionLocalOf { Haptics { } }

/** One user-facing switch ([enabled]) turns every haptic off. */
@Composable
fun rememberHaptics(enabled: Boolean): Haptics {
    val view: View = LocalView.current
    val on = rememberUpdatedState(enabled)
    return remember(view) {
        Haptics { h ->
            if (!on.value) return@Haptics
            ViewCompat.performHapticFeedback(view, when (h) {
                Haptic.PRESS -> HapticFeedbackConstantsCompat.VIRTUAL_KEY
                Haptic.TOGGLE_ON -> HapticFeedbackConstantsCompat.TOGGLE_ON
                Haptic.TOGGLE_OFF -> HapticFeedbackConstantsCompat.TOGGLE_OFF
                Haptic.CONFIRM -> HapticFeedbackConstantsCompat.CONFIRM
                Haptic.REJECT -> HapticFeedbackConstantsCompat.REJECT
                Haptic.DRAG_START -> HapticFeedbackConstantsCompat.DRAG_START
                Haptic.DRAG_SNAP -> HapticFeedbackConstantsCompat.GESTURE_THRESHOLD_ACTIVATE
                Haptic.SEGMENT_TICK -> HapticFeedbackConstantsCompat.SEGMENT_TICK
                Haptic.LONG_PRESS -> HapticFeedbackConstantsCompat.LONG_PRESS
                Haptic.SHUTTER -> HapticFeedbackConstantsCompat.KEYBOARD_PRESS
            })
        }
    }
}
