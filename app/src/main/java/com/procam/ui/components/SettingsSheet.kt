package com.procam.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.procam.R
import com.procam.camera.PeakingColor
import com.procam.ui.AppSettings
import com.procam.update.UpdateAction
import com.procam.update.UpdateState
import com.procam.update.UpdateUi
import com.procam.ui.theme.Haptic
import com.procam.ui.theme.LocalHaptics
import com.procam.ui.theme.LocalMotion
import com.procam.ui.theme.ProColors
import com.procam.ui.theme.ProShapes
import com.procam.ui.theme.ProType

/**
 * Settings as an inset grouped list in a sheet: a short, focused task with an obvious way out
 * (swipe down, tap outside, back).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    settings: AppSettings,
    onChange: (AppSettings) -> Unit,
    onDismiss: () -> Unit,
    onShowReport: () -> Unit = {},
    update: UpdateUi? = null,
    onUpdate: (UpdateAction) -> Unit = {},
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val motion = LocalMotion.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ProColors.Sheet,
        shape = ProShapes.Sheet,
    ) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .navigationBarsPadding()
                .padding(bottom = 16.dp),
        ) {
            Text(stringResource(R.string.settings_title), style = ProType.Title, color = ProColors.Label, modifier = Modifier.padding(start = 4.dp, bottom = 16.dp))

            Section(stringResource(R.string.settings_viewfinder)) {
                ToggleRow(stringResource(R.string.settings_grid), null, settings.grid) { onChange(settings.copy(grid = it)) }
                Divider()
                ToggleRow(stringResource(R.string.settings_level), null, settings.level) { onChange(settings.copy(level = it)) }
                Divider()
                ToggleRow(stringResource(R.string.settings_histogram), stringResource(R.string.settings_histogram_detail), settings.histogram) {
                    onChange(settings.copy(histogram = it))
                }
                Divider()
                ToggleRow(stringResource(R.string.settings_exposure_check), stringResource(R.string.settings_exposure_check_detail), settings.exposureCheck) {
                    onChange(settings.copy(exposureCheck = it))
                }
                Divider()
                ToggleRow(stringResource(R.string.settings_focus_peaking), stringResource(R.string.settings_focus_peaking_detail), settings.focusPeaking) {
                    onChange(settings.copy(focusPeaking = it))
                }
                AnimatedVisibility(settings.focusPeaking, enter = motion.expandIn(), exit = motion.collapseOut()) {
                    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                        Text(stringResource(R.string.settings_peaking_color), style = ProType.Subhead, color = ProColors.Label2)
                        Spacer(Modifier.height(8.dp))
                        val colors = listOf(
                            PeakingColor.AMBER to R.string.peaking_amber,
                            PeakingColor.GREEN to R.string.peaking_green,
                            PeakingColor.MAGENTA to R.string.peaking_magenta,
                        )
                        Segmented(colors, settings.peakingColor, onSelect = { onChange(settings.copy(peakingColor = it)) }) { c, label ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(8.dp).background(Color(c.argb), CircleShape))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(label))
                            }
                        }
                    }
                }
            }

            Section(stringResource(R.string.settings_capture)) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text(stringResource(R.string.settings_quality), style = ProType.Body, color = ProColors.Label)
                    Spacer(Modifier.height(10.dp))
                    val qualities = listOf(90 to R.string.quality_standard, 95 to R.string.quality_high, 100 to R.string.quality_max)
                    Segmented(qualities, settings.jpegQuality, onSelect = { onChange(settings.copy(jpegQuality = it)) }) { _, label ->
                        Text(stringResource(label))
                    }
                }
                Divider()
                ToggleRow(stringResource(R.string.settings_burst), stringResource(R.string.settings_burst_detail), settings.burst) {
                    onChange(settings.copy(burst = it))
                }
                Divider()
                ToggleRow(stringResource(R.string.settings_dng_uncompressed), stringResource(R.string.settings_dng_uncompressed_detail), settings.uncompressedDng) {
                    onChange(settings.copy(uncompressedDng = it))
                }
            }

            Section(stringResource(R.string.settings_video)) {
                ToggleRow(stringResource(R.string.settings_gyroflow), stringResource(R.string.settings_gyroflow_detail), settings.gyroflow) {
                    onChange(settings.copy(gyroflow = it))
                }
            }

            Section(stringResource(R.string.settings_feedback)) {
                ToggleRow(stringResource(R.string.settings_haptics), null, settings.haptics) { onChange(settings.copy(haptics = it)) }
            }

            if (update != null) {
                Section(stringResource(R.string.settings_updates)) {
                    UpdateRow(update, onUpdate)
                    Divider()
                    ToggleRow(
                        stringResource(R.string.settings_auto_update), stringResource(R.string.settings_auto_update_detail),
                        update.autoCheck,
                    ) { onUpdate(UpdateAction.AutoCheck(it)) }
                }
            }

            Section(stringResource(R.string.settings_diagnostics)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clickable(role = Role.Button, onClick = onShowReport)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.settings_report), style = ProType.Body, color = ProColors.Label)
                        Text(stringResource(R.string.settings_report_detail), style = ProType.Subhead, color = ProColors.Label2)
                    }
                    Text("\u203A", style = ProType.Title, color = ProColors.Label2, modifier = Modifier.padding(start = 12.dp))
                }
            }

            Text(
                stringResource(R.string.settings_footer),
                style = ProType.Footnote.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal),
                color = ProColors.Label2,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }
}

/** A grouped section, its header in sentence case as Apple's current lists have it. */
@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Text(
        title,
        style = ProType.Footnote.copy(fontWeight = FontWeight.SemiBold),
        color = ProColors.Label2,
        modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp),
    )
    Column(
        Modifier
            .fillMaxWidth()
            .clip(ProShapes.Card)
            .background(ProColors.SheetCell),
    ) { content() }
    Spacer(Modifier.height(20.dp))
}

/** The installed version, where the updater is, and the one action that makes sense now. */
@Composable
private fun UpdateRow(update: UpdateUi, onUpdate: (UpdateAction) -> Unit) {
    val s = update.state
    val release = when (s) {
        is UpdateState.Available -> s.release
        is UpdateState.NeedsPermission -> s.release
        is UpdateState.Downloading -> s.release
        is UpdateState.Installing -> s.release
        is UpdateState.Failed -> s.release
        else -> null
    }
    val status = when (s) {
        UpdateState.Checking -> stringResource(R.string.update_checking)
        UpdateState.UpToDate -> stringResource(R.string.update_up_to_date)
        is UpdateState.Downloading -> stringResource(R.string.update_downloading, (s.progress * 100).toInt())
        is UpdateState.Installing -> stringResource(R.string.update_installing)
        is UpdateState.Failed -> stringResource(s.message)
        else -> release?.let { stringResource(R.string.update_new, it.version) }
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.update_version, update.currentVersion), style = ProType.Body, color = ProColors.Label)
            status?.let {
                Text(it, style = ProType.Subhead, color = if (release != null && s !is UpdateState.Failed) ProColors.Safelight else ProColors.Label2)
            }
        }
        val busy = s is UpdateState.Checking || s is UpdateState.Downloading || s is UpdateState.Installing
        Box(
            Modifier
                .padding(start = 12.dp)
                .clip(ProShapes.Pill)
                .background(if (release != null) ProColors.Safelight else ProColors.Fill)
                .clickable(enabled = !busy, role = Role.Button) {
                    onUpdate(if (release != null) UpdateAction.Open(release) else UpdateAction.Check)
                }
                .padding(horizontal = 14.dp, vertical = 8.dp),
        ) {
            Text(
                stringResource(if (release != null) R.string.update_install else R.string.update_check),
                style = ProType.Footnote,
                color = if (release != null) ProColors.Black else ProColors.Label,
            )
        }
    }
}

@Composable
private fun Divider() = HorizontalDivider(Modifier.padding(start = 16.dp), thickness = 0.5.dp, color = ProColors.Separator)

@Composable
private fun ToggleRow(title: String, detail: String?, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    val haptics = LocalHaptics.current
    val toggle = { v: Boolean ->
        haptics.perform(if (v) Haptic.TOGGLE_ON else Haptic.TOGGLE_OFF)
        onChange(v)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(enabled = enabled, role = Role.Switch) { toggle(!checked) }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = ProType.Body, color = ProColors.Label)
            if (detail != null) Text(detail, style = ProType.Subhead, color = ProColors.Label2)
        }
        Box(Modifier.padding(start = 12.dp)) {
            Switch(
                checked = checked,
                onCheckedChange = null,
                enabled = enabled,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = ProColors.Black,
                    checkedTrackColor = ProColors.Safelight,
                    checkedBorderColor = ProColors.Safelight,
                    uncheckedThumbColor = ProColors.Label,
                    uncheckedTrackColor = ProColors.Fill,
                    uncheckedBorderColor = ProColors.Fill,
                ),
            )
        }
    }
}
