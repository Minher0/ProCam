package com.procam.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.procam.R
import com.procam.camera.CameraInfo
import com.procam.camera.Format
import com.procam.camera.FrameStats
import com.procam.camera.LiveReadout
import com.procam.camera.ProControl
import com.procam.camera.Stops
import com.procam.ui.CameraUiState
import com.procam.ui.ManualValues
import com.procam.ui.theme.Haptic
import com.procam.ui.theme.LocalHaptics
import com.procam.ui.theme.LocalMotion
import com.procam.ui.theme.ProColors
import com.procam.ui.theme.ProType
import com.procam.ui.theme.ProShapes
import com.procam.ui.theme.GlassVariant
import com.procam.ui.theme.LocalGlass
import com.procam.ui.theme.glass
import com.procam.ui.theme.rememberHeldPress
import kotlin.math.abs
import kotlin.math.roundToInt

/** One control as shown on its chip and on its dial. */
@Immutable
class ProModel(
    val control: ProControl,
    val label: String,
    val value: String,
    /** True when the photographer set it; false when the camera is choosing. */
    val manual: Boolean,
    val interactive: Boolean,
    val labels: List<String?>,
    val index: Int,
    val spacing: Dp,
    val autoLabel: String,
    val onIndex: (Int) -> Unit,
    val onAuto: () -> Unit,
)

private val fullIsoStops = setOf(25, 50, 100, 200, 400, 800, 1600, 3200, 6400, 12800, 25600)
private val fullShutterLabels = setOf(
    "1/8000", "1/4000", "1/2000", "1/1000", "1/500", "1/250", "1/125", "1/60", "1/30", "1/15", "1/8", "1/4",
    "0.5\u2033", "1\u2033", "2\u2033", "4\u2033", "8\u2033", "15\u2033", "30\u2033",
)
private val majorFocusMeters = listOf(10f, 3f, 1f, 0.5f, 0.3f, 0.2f, 0.1f, 0.05f, 0.03f)

/** Builds the models for every control this camera can drive by hand. */
@Composable
fun rememberProModels(
    state: CameraUiState,
    readout: LiveReadout,
    stats: FrameStats?,
    setManual: ((ManualValues) -> ManualValues) -> Unit,
): List<ProModel> {
    val info = state.info ?: return emptyList()
    val m = state.manual
    val sLabels = ProLabels(
        ev = stringResource(R.string.pro_ev),
        meter = stringResource(R.string.pro_meter),
        iso = stringResource(R.string.pro_iso),
        shutter = stringResource(R.string.pro_shutter),
        wb = stringResource(R.string.pro_wb),
        focus = stringResource(R.string.pro_focus),
        auto = stringResource(R.string.pro_auto),
        reset = stringResource(R.string.pro_reset),
        macro = stringResource(R.string.pro_macro),
        presets = listOf(
            stringResource(R.string.wb_tungsten),
            stringResource(R.string.wb_fluorescent),
            stringResource(R.string.wb_daylight),
            stringResource(R.string.wb_cloudy),
            stringResource(R.string.wb_shade),
        ),
    )
    // Last stop shown for each automatic value, so readings hovering between two stops stay put.
    val steady = remember(info) { HashMap<ProControl, Int>() }
    // In video a frame cannot be exposed longer than it lasts: the speed dial stops at 1/fps.
    val maxShutter = state.activeVideo?.takeIf { state.mode.video }?.frameDurationNs
    return remember(info, m, readout, stats?.evOffset?.let { (it * 10).roundToInt() }, sLabels, maxShutter) {
        buildModels(info, m, readout, stats, sLabels, setManual, steady, maxShutter)
    }
}

@Immutable
data class ProLabels(
    val ev: String, val meter: String, val iso: String, val shutter: String, val wb: String,
    val focus: String, val auto: String, val reset: String, val macro: String, val presets: List<String>,
)

private fun buildModels(
    info: CameraInfo,
    m: ManualValues,
    r: LiveReadout,
    stats: FrameStats?,
    l: ProLabels,
    setManual: ((ManualValues) -> ManualValues) -> Unit,
    steady: HashMap<ProControl, Int>,
    maxShutter: Long?,
): List<ProModel> = buildList {
    // Automatic values are shown on the nearest 1/3 stop with hysteresis, as a camera does;
    // manual values are shown exactly as set.
    fun <T : Comparable<T>> pick(control: ProControl, stops: List<T>, value: T, auto: Boolean, distance: (T, T) -> Double): Int {
        if (!auto) return Stops.nearestIndex(stops, value, distance).also { steady.remove(control) }
        return Stops.steadyIndex(stops, value, steady[control], distance).also { steady[control] = it }
    }

    val fullManual = info.manualSensor && m.iso != null && m.exposureNs != null

    // EV: exposure compensation, or the light meter when exposure is fully manual.
    if (fullManual) {
        val grid = Stops.METER_THIRDS
        val ev = grid[pick(ProControl.EV, grid, stats?.evOffset ?: 0f, auto = true) { a, b -> abs(a - b).toDouble() }]
        add(ProModel(ProControl.EV, l.meter, Format.evValue(ev), manual = false, interactive = false,
            labels = emptyList(), index = 0, spacing = 11.dp, autoLabel = "", onIndex = {}, onAuto = {}))
    } else if (info.evRange.upper > info.evRange.lower) {
        val stops = Stops.ev(info.evRange, info.evStep)
        val idx = Stops.nearestInt(stops, m.evIndex)
        add(ProModel(
            control = ProControl.EV, label = l.ev, value = Format.ev(m.evIndex, info.evStep),
            manual = m.evIndex != 0, interactive = true,
            labels = stops.map { s -> val ev = s * info.evStep; if (abs(ev - ev.roundToInt()) < 0.02f) Format.evValue(ev).removeSuffix(".0") else null },
            index = idx, spacing = 14.dp, autoLabel = l.reset,
            onIndex = { i -> setManual { it.copy(evIndex = stops[i]) } },
            onAuto = { setManual { it.copy(evIndex = 0) } },
        ))
    }

    if (info.manualSensor) {
        val isoStops = Stops.iso(info.isoRange)
        val isoValue = m.iso ?: r.iso
        val isoIdx = pick(ProControl.ISO, isoStops, isoValue, auto = m.iso == null) { a, b -> Stops.logDistance(a.toLong(), b.toLong()) }
        add(ProModel(
            control = ProControl.ISO, label = l.iso, value = Format.iso(m.iso ?: isoStops[isoIdx]), manual = m.iso != null,
            interactive = true, labels = isoStops.map { if (it in fullIsoStops) it.toString() else null },
            index = isoIdx, spacing = 12.dp, autoLabel = l.auto,
            onIndex = { i -> setManual { it.copy(iso = isoStops[i]) } },
            onAuto = { setManual { it.copy(iso = if (it.iso == null) isoStops[isoIdx] else null) } },
        ))

        val shutterStops = Stops.shutter(info.exposureRange, maxShutter)
        val tValue = m.exposureNs ?: r.exposureNs
        val tIdx = pick(ProControl.SHUTTER, shutterStops, tValue, auto = m.exposureNs == null) { a, b -> Stops.logDistance(a, b) }
        add(ProModel(
            control = ProControl.SHUTTER, label = l.shutter, value = Format.shutter(m.exposureNs ?: shutterStops[tIdx]), manual = m.exposureNs != null,
            interactive = true,
            labels = shutterStops.map { ns -> Format.shutter(ns).takeIf { it in fullShutterLabels } },
            index = tIdx, spacing = 12.dp, autoLabel = l.auto,
            onIndex = { i -> setManual { it.copy(exposureNs = shutterStops[i]) } },
            onAuto = { setManual { it.copy(exposureNs = if (it.exposureNs == null) shutterStops[tIdx] else null) } },
        ))
    }

    // White balance: Kelvin when the device allows manual colour gains, presets otherwise.
    val wbStops = Stops.whiteBalance(info.manualPostProcessing)
    // Auto white balance is read on a 100 K grid (steadied), whatever the dial shows.
    val kelvinGrid = Stops.whiteBalance(true)
    val autoKelvin = kelvinGrid[pick(ProControl.WB, kelvinGrid, r.estimatedKelvin, auto = true) { a, b -> abs(a - b).toDouble() }]
    val wbValue = m.whiteBalanceK ?: autoKelvin
    val wbIdx = Stops.nearestInt(wbStops, wbValue)
    val presets = !info.manualPostProcessing
    add(ProModel(
        control = ProControl.WB, label = l.wb,
        value = when {
            m.whiteBalanceK == null -> Format.kelvin(autoKelvin)
            presets -> l.presets.getOrElse(wbIdx) { Format.kelvin(wbValue) }
            else -> Format.kelvin(m.whiteBalanceK)
        },
        manual = m.whiteBalanceK != null, interactive = true,
        labels = if (presets) l.presets else wbStops.map { if (it % 1000 == 0) it.toString() else null },
        index = wbIdx, spacing = if (presets) 64.dp else 10.dp, autoLabel = l.auto,
        onIndex = { i -> setManual { it.copy(whiteBalanceK = wbStops[i]) } },
        onAuto = { setManual { it.copy(whiteBalanceK = if (it.whiteBalanceK == null) wbStops[wbIdx] else null) } },
    ))

    if (info.manualFocus) {
        val fStops = Stops.focus(info.minFocusDiopters, info.focusCalibrated)
        val fValue = m.focusDiopters ?: r.focusDiopters
        val fIdx = pick(ProControl.FOCUS, fStops, fValue, auto = m.focusDiopters == null) { a, b -> abs(a - b).toDouble() }
        add(ProModel(
            control = ProControl.FOCUS, label = l.focus,
            value = Format.focus(m.focusDiopters ?: fStops[fIdx], info.focusCalibrated, info.minFocusDiopters),
            manual = m.focusDiopters != null, interactive = true,
            labels = fStops.mapIndexed { i, d ->
                when {
                    i == 0 -> "\u221E"
                    !info.focusCalibrated -> if (i == fStops.lastIndex) l.macro else null
                    majorFocusMeters.any { abs(1f / it - d) < 0.01f } -> Format.focus(d, true, info.minFocusDiopters)
                    else -> null
                }
            },
            index = fIdx, spacing = 12.dp, autoLabel = l.auto,
            onIndex = { i -> setManual { it.copy(focusDiopters = fStops[i]) } },
            onAuto = { setManual { it.copy(focusDiopters = if (it.focusDiopters == null) fStops[fIdx] else null) } },
        ))
    }
}

/**
 * The row of value chips, on regular glass: it carries dense words and amber values, which clear
 * glass over a bright scene can't keep legible. Tap opens the dial; long-press returns to automatic.
 */
@Composable
fun ProBar(
    models: List<ProModel>,
    selected: ProControl?,
    onSelect: (ProControl?) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .glass(ProShapes.Card, LocalGlass.current, GlassVariant.Regular)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        models.forEach { model ->
            ProChip(
                model = model,
                selected = model.control == selected,
                onClick = { onSelect(if (model.control == selected) null else model.control) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun ProChip(model: ProModel, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val motion = LocalMotion.current
    val haptics = LocalHaptics.current
    val interaction = remember { MutableInteractionSource() }
    val pressed = rememberHeldPress(interaction)
    val scale by animateFloatAsState(if (pressed) 0.94f else 1f, motion.fastSpatial(), label = "chipScale")
    val fill by animateColorAsState(if (selected) ProColors.FillPressed else Color.Transparent, motion.defaultEffects(), label = "chipFill")
    val valueColor by animateColorAsState(if (model.manual) ProColors.Safelight else ProColors.Label, motion.defaultEffects(), label = "chipValue")
    val radius by animateFloatAsState(if (selected) 16f else 12f, motion.fastSpatial(), label = "chipRadius")
    val autoText = stringResource(R.string.state_auto)
    val manualText = stringResource(R.string.state_manual)
    Column(
        modifier
            .height(48.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(radius.dp))
            .background(fill)
            .then(
                if (model.interactive) Modifier.combinedClickable(
                    interactionSource = interaction,
                    indication = null,
                    role = Role.Tab,
                    onClick = onClick,
                    onLongClick = {
                        if (model.manual) {
                            haptics.perform(Haptic.TOGGLE_OFF)
                            model.onAuto()
                        }
                    },
                ) else Modifier,
            )
            .semantics(mergeDescendants = true) {
                this.selected = selected
                contentDescription = "${model.label} ${model.value}"
                stateDescription = if (model.manual) manualText else autoText
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(model.label, style = ProType.Caption, color = ProColors.Label2, maxLines = 1)
            if (!model.manual && model.interactive && model.control != ProControl.EV) {
                Text(" A", style = ProType.Caption, color = ProColors.Label2)
            }
        }
        // Values change in place, no crossfade: auto readings update several times a second and a
        // fade on each would read as blinking. Tabular figures keep the width steady.
        Text(model.value, style = ProType.Value, color = valueColor, maxLines = 1, overflow = TextOverflow.Clip)
    }
}

/** The dial for the selected control, with its Auto (or reset) button, on regular glass. */
@Composable
fun ProDialPanel(model: ProModel, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    val haptics = LocalHaptics.current
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .glass(ProShapes.Card, LocalGlass.current, GlassVariant.Regular)
            .padding(start = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val isReset = model.control == ProControl.EV
        val active = if (isReset) !model.manual else !model.manual
        val fill by animateColorAsState(if (active) ProColors.Safelight else ProColors.Fill, motion.defaultEffects(), label = "autoFill")
        val text by animateColorAsState(if (active) ProColors.Black else ProColors.Label, motion.defaultEffects(), label = "autoText")
        val description = if (isReset) stringResource(R.string.cd_reset_ev) else stringResource(R.string.cd_auto, model.label)
        Box(
            Modifier
                .size(width = 56.dp, height = 48.dp)
                .padding(vertical = 8.dp)
                .clip(RoundedCornerShape(50))
                .background(fill)
                .combinedClickable(role = Role.Switch, onClick = {
                    haptics.perform(if (model.manual) Haptic.TOGGLE_ON else Haptic.TOGGLE_OFF)
                    model.onAuto()
                })
                .semantics {
                    contentDescription = description
                    stateDescription = model.value
                },
            contentAlignment = Alignment.Center,
        ) {
            Text(model.autoLabel, style = ProType.Caption, color = text)
        }
        Box(Modifier.width(4.dp))
        AnimatedContent(
            targetState = model.control,
            transitionSpec = { motion.fadeInEffect() togetherWith motion.fadeOutEffect() },
            modifier = Modifier.weight(1f),
            label = "dial",
        ) { control ->
            // The dial instance is keyed by control so each keeps its own position and spacing.
            if (control == model.control) {
                ValueDial(
                    labels = model.labels,
                    index = model.index,
                    valueText = model.value,
                    contentDescription = model.label,
                    manual = model.manual,
                    spacing = model.spacing,
                    onIndexChange = model.onIndex,
                )
            } else {
                Box(Modifier.fillMaxWidth().height(64.dp))
            }
        }
    }
}
