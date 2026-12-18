package com.procam.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.procam.ui.theme.Haptic
import com.procam.ui.theme.LocalHaptics
import com.procam.ui.theme.ProColors

/**
 * Segmented choice in ProCam's colours: the selected segment in dim amber. [options] pairs each
 * value with a label resource; [enabled] greys out the values the camera cannot do right now.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun <T> Segmented(
    options: List<Pair<T, Int>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: (T) -> Boolean = { true },
    label: @Composable (T, Int) -> Unit,
) {
    val haptics = LocalHaptics.current
    SingleChoiceSegmentedButtonRow(modifier.fillMaxWidth()) {
        options.forEachIndexed { i, (value, text) ->
            SegmentedButton(
                selected = selected == value,
                onClick = {
                    if (selected != value) haptics.perform(Haptic.SEGMENT_TICK)
                    onSelect(value)
                },
                enabled = enabled(value),
                shape = SegmentedButtonDefaults.itemShape(i, options.size),
                colors = SegmentedButtonDefaults.colors(
                    activeContainerColor = ProColors.SafelightDim,
                    activeContentColor = ProColors.Safelight,
                    activeBorderColor = ProColors.Separator,
                    inactiveContainerColor = ProColors.SheetCell,
                    inactiveContentColor = ProColors.Label,
                    inactiveBorderColor = ProColors.Separator,
                    disabledInactiveContainerColor = ProColors.SheetCell,
                    disabledInactiveContentColor = ProColors.Label2.copy(alpha = 0.5f),
                    disabledInactiveBorderColor = ProColors.Separator,
                    disabledActiveContainerColor = ProColors.SafelightDim,
                    disabledActiveContentColor = ProColors.Safelight.copy(alpha = 0.6f),
                    disabledActiveBorderColor = ProColors.Separator,
                ),
                icon = {},
            ) { label(value, text) }
        }
    }
}
