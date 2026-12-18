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
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.unit.dp
import com.procam.R
import com.procam.camera.PeakingColor
import com.procam.ui.AppSettings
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
                                Text(stringResource(label), style = ProType.Footnote)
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
                        Text(stringResource(label), style = ProType.Footnote)
                    }
                }
            }

            Section(stringResource(R.string.settings_feedback)) {
                ToggleRow(stringResource(R.string.settings_haptics), null, settings.haptics) { onChange(settings.copy(haptics = it)) }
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

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Text(
        title.uppercase(),
        style = ProType.Caption,
        color = ProColors.Label2,
        modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 6.dp),
    )
    Column(
        Modifier
            .fillMaxWidth()
            .clip(ProShapes.Card)
            .background(ProColors.SheetCell),
    ) { content() }
    Spacer(Modifier.height(20.dp))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> Segmented(
    options: List<Pair<T, Int>>,
    selected: T,
    onSelect: (T) -> Unit,
    label: @Composable (T, Int) -> Unit,
) {
    val haptics = LocalHaptics.current
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { i, (value, text) ->
            SegmentedButton(
                selected = selected == value,
                onClick = {
                    if (selected != value) haptics.perform(Haptic.SEGMENT_TICK)
                    onSelect(value)
                },
                shape = SegmentedButtonDefaults.itemShape(i, options.size),
                colors = SegmentedButtonDefaults.colors(
                    activeContainerColor = ProColors.SafelightDim,
                    activeContentColor = ProColors.Safelight,
                    activeBorderColor = ProColors.Separator,
                    inactiveContainerColor = ProColors.SheetCell,
                    inactiveContentColor = ProColors.Label,
                    inactiveBorderColor = ProColors.Separator,
                ),
                icon = {},
            ) { label(value, text) }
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
