package com.procam.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FlashAuto
import androidx.compose.material.icons.outlined.FlashOff
import androidx.compose.material.icons.outlined.FlashOn
import androidx.compose.material.icons.outlined.FlashlightOn
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Timer10
import androidx.compose.material.icons.outlined.Timer3
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.procam.R
import com.procam.camera.CaptureFormat
import com.procam.camera.FlashMode
import com.procam.camera.TimerDelay
import com.procam.ui.theme.Haptic
import com.procam.ui.theme.LocalHaptics
import com.procam.ui.theme.LocalMotion
import com.procam.ui.theme.ProColors
import com.procam.ui.theme.ProShapes
import com.procam.ui.theme.ProType

/**
 * Top bar on black: flash, timer, the format chip (centre, the one thing a RAW shooter checks
 * before every shot) and settings. Icons counter-rotate with the phone via [iconRotation].
 */
@Composable
fun TopBar(
    flash: FlashMode,
    hasFlash: Boolean,
    timer: TimerDelay,
    format: CaptureFormat,
    rawSupported: Boolean,
    iconRotation: () -> Float,
    onFlash: () -> Unit,
    onTimer: () -> Unit,
    onFormat: (CaptureFormat) -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
    initialMenuOpen: Boolean = false,
) {
    var menuOpen by remember { mutableStateOf(initialMenuOpen) }
    Row(
        modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (hasFlash) {
            val (icon, state) = when (flash) {
                FlashMode.OFF -> Icons.Outlined.FlashOff to R.string.flash_off
                FlashMode.AUTO -> Icons.Outlined.FlashAuto to R.string.flash_auto
                FlashMode.ON -> Icons.Outlined.FlashOn to R.string.flash_on
                FlashMode.TORCH -> Icons.Outlined.FlashlightOn to R.string.flash_torch
            }
            BarIcon(icon, stringResource(R.string.cd_flash), stringResource(state), active = flash != FlashMode.OFF, rotation = iconRotation, onClick = onFlash)
        } else {
            Spacer(Modifier.size(48.dp))
        }
        val (timerIcon, timerState) = when (timer) {
            TimerDelay.OFF -> Icons.Outlined.Timer to R.string.timer_off
            TimerDelay.THREE -> Icons.Outlined.Timer3 to R.string.timer_3
            TimerDelay.TEN -> Icons.Outlined.Timer10 to R.string.timer_10
        }
        BarIcon(timerIcon, stringResource(R.string.cd_timer), stringResource(timerState), active = timer != TimerDelay.OFF, rotation = iconRotation, onClick = onTimer)

        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            FormatChip(format, rawSupported, onClick = { menuOpen = true })
            FormatMenu(
                expanded = menuOpen,
                current = format,
                rawSupported = rawSupported,
                onSelect = {
                    onFormat(it)
                    menuOpen = false
                },
                onDismiss = { menuOpen = false },
            )
        }

        Spacer(Modifier.size(48.dp))
        BarIcon(Icons.Outlined.Settings, stringResource(R.string.cd_settings), null, active = false, rotation = iconRotation, onClick = onSettings)
    }
}

@Composable
private fun BarIcon(
    icon: ImageVector,
    description: String,
    state: String?,
    active: Boolean,
    rotation: () -> Float,
    onClick: () -> Unit,
) {
    val motion = LocalMotion.current
    Box(
        Modifier
            .size(48.dp)
            .clip(ProShapes.Pill)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = description
                if (state != null) stateDescription = state
            },
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = icon,
            transitionSpec = { motion.iconIn() togetherWith motion.iconOut() },
            label = "barIcon",
        ) { i ->
            Icon(
                i, contentDescription = null,
                tint = if (active) ProColors.Safelight else ProColors.Label,
                modifier = Modifier.size(24.dp).graphicsLayer { rotationZ = rotation() },
            )
        }
    }
}

@Composable
private fun FormatChip(format: CaptureFormat, rawSupported: Boolean, onClick: () -> Unit) {
    val effective = if (format.raw && !rawSupported) CaptureFormat.JPEG else format
    val label = buildAnnotatedString {
        if (effective.raw) withStyle(SpanStyle(color = ProColors.Safelight)) { append("RAW") }
        if (effective.raw && effective.jpeg) withStyle(SpanStyle(color = ProColors.Label2)) { append(" + ") }
        if (effective.jpeg) withStyle(SpanStyle(color = ProColors.Label)) { append("JPEG") }
    }
    val description = stringResource(R.string.cd_format)
    val state = formatName(effective)
    Box(
        Modifier
            .height(48.dp)
            .clip(ProShapes.Pill)
            .clickable(role = Role.DropdownList, onClick = onClick)
            .semantics {
                contentDescription = description
                stateDescription = state
            }
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .clip(ProShapes.Pill)
                .border(1.dp, if (effective.raw) ProColors.Safelight.copy(alpha = 0.6f) else ProColors.Separator, ProShapes.Pill)
                .padding(horizontal = 14.dp, vertical = 6.dp),
        ) {
            Text(label, style = ProType.Footnote)
        }
    }
}

@Composable
private fun formatName(f: CaptureFormat) = stringResource(
    when (f) {
        CaptureFormat.JPEG -> R.string.format_jpeg
        CaptureFormat.RAW -> R.string.format_raw
        CaptureFormat.RAW_JPEG -> R.string.format_raw_jpeg
    },
)

/**
 * Pull-down menu anchored under the chip. Grows from the chip (scale 0.95 -> 1, fastSpatial) and
 * stays mounted while it fades out.
 */
@Composable
private fun FormatMenu(
    expanded: Boolean,
    current: CaptureFormat,
    rawSupported: Boolean,
    onSelect: (CaptureFormat) -> Unit,
    onDismiss: () -> Unit,
) {
    val motion = LocalMotion.current
    val haptics = LocalHaptics.current
    val visible = remember { MutableTransitionState(false) }
    visible.targetState = expanded
    if (!visible.currentState && !visible.targetState) return
    val origin = TransformOrigin(0.5f, 0f)
    val offsetY = with(LocalDensity.current) { 44.dp.roundToPx() }
    Popup(
        alignment = Alignment.TopCenter,
        offset = IntOffset(0, offsetY),
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        AnimatedVisibility(visibleState = visible, enter = motion.popupIn(origin), exit = motion.popupOut(origin)) {
            Column(
                Modifier
                    .widthIn(min = 280.dp, max = 320.dp)
                    .clip(ProShapes.Menu)
                    .background(ProColors.Sheet)
                    .padding(6.dp),
            ) {
                val options = if (rawSupported) CaptureFormat.entries else listOf(CaptureFormat.JPEG)
                options.forEach { f ->
                    val selected = f == current || (!rawSupported && f == CaptureFormat.JPEG)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(ProShapes.MenuRow)
                            .clickable(role = Role.RadioButton) {
                                haptics.perform(Haptic.PRESS)
                                onSelect(f)
                            }
                            .semantics { this.selected = selected }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(formatName(f), style = ProType.Headline, color = ProColors.Label)
                            Text(
                                stringResource(
                                    when (f) {
                                        CaptureFormat.JPEG -> R.string.format_jpeg_detail
                                        CaptureFormat.RAW -> R.string.format_raw_detail
                                        CaptureFormat.RAW_JPEG -> R.string.format_raw_jpeg_detail
                                    },
                                ),
                                style = ProType.Footnote.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal),
                                color = ProColors.Label2,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        if (selected) Icon(Icons.Rounded.Check, contentDescription = null, tint = ProColors.Safelight)
                        else Spacer(Modifier.size(24.dp))
                    }
                }
                if (!rawSupported) {
                    Text(
                        stringResource(R.string.format_raw_unsupported),
                        style = ProType.Footnote.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal),
                        color = ProColors.Label2,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}
