package com.procam.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.procam.ui.theme.Haptic
import com.procam.ui.theme.LocalHaptics
import com.procam.ui.theme.LocalMotion
import com.procam.ui.theme.ProColors
import com.procam.ui.theme.ProType
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * The engraved dial: a ruler of stops that slides under a fixed amber index, like the scale on a
 * lens barrel.
 *
 * - Under the finger it tracks 1:1 (no easing), with rubber-band resistance past the ends.
 * - On release it projects the fling, rounds to a stop and settles there on `defaultSpatial`,
 *   carrying the release velocity (motionist laws 2-4).
 * - Every stop crossed while the user drives it gives a SEGMENT_TICK detent and reports the value,
 *   so the camera follows live.
 * - When the value is automatic the dial follows the camera passively; grabbing it takes over from
 *   exactly the value on screen.
 * - Screen readers get a slider (setProgress); keyboards get the arrow keys.
 */
@Composable
fun ValueDial(
    labels: List<String?>,
    index: Int,
    valueText: String,
    contentDescription: String,
    onIndexChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    manual: Boolean = true,
    spacing: Dp = 11.dp,
) {
    val count = labels.size
    val motion = LocalMotion.current
    val haptics = LocalHaptics.current
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val scope = rememberCoroutineScope()
    val baseSpacingPx = with(density) { spacing.toPx() }
    val position = remember { Animatable(index.toFloat()) }
    var userActive by remember { mutableStateOf(false) }
    var generation by remember { mutableIntStateOf(0) }
    val latestOnChange by rememberUpdatedState(onIndexChange)
    val last = (count - 1).coerceAtLeast(0)

    // Passive follow (auto values, external resets). Skipped while the user drives the dial.
    LaunchedEffect(index, count) {
        if (!userActive) position.animateTo(index.coerceIn(0, last).toFloat(), motion.defaultSpatial())
    }

    // Detents: one tick per stop crossed while the user is in control.
    LaunchedEffect(count) {
        snapshotFlow { position.value.roundToInt().coerceIn(0, last) }
            .distinctUntilChanged()
            .drop(1)
            .collect { i ->
                if (userActive) {
                    haptics.perform(Haptic.SEGMENT_TICK)
                    latestOnChange(i)
                }
            }
    }

    fun rubber(raw: Float): Float = when {
        raw < 0f -> raw * 0.35f
        raw > last -> last + (raw - last) * 0.35f
        else -> raw
    }

    fun settle(velocity: Float) {
        val myGen = generation
        val v = velocity.coerceIn(-60f, 60f)
        val target = (position.value + v * 0.18f).roundToInt().coerceIn(0, last)
        scope.launch {
            var completed = false
            try {
                position.animateTo(target.toFloat(), motion.defaultSpatial(), initialVelocity = v)
                completed = true
            } finally {
                if (generation == myGen) {
                    userActive = false
                    if (completed) latestOnChange(target)
                }
            }
        }
    }

    val textMeasurer = rememberTextMeasurer()
    val layouts = remember(labels) {
        labels.map { it?.let { s -> textMeasurer.measure(s, ProType.Caption.copy(color = ProColors.Label2)) } }
    }
    // Widen the stop spacing until neighbouring labels keep an 8 dp gap, whatever the language
    // or font scale.
    val minGapPx = with(density) { 8.dp.toPx() }
    val spacingPx = remember(layouts, baseSpacingPx, minGapPx) {
        var required = baseSpacingPx
        var prev = -1
        layouts.forEachIndexed { i, l ->
            if (l == null) return@forEachIndexed
            if (prev >= 0) {
                val a = layouts[prev]!!.size.width
                val need = ((a + l.size.width) / 2f + minGapPx) / (i - prev)
                if (need > required) required = need
            }
            prev = i
        }
        required
    }
    val valueLayout = remember(valueText, manual) {
        textMeasurer.measure(valueText, ProType.Footnote.copy(color = if (manual) ProColors.Safelight else ProColors.Label))
    }

    val dir = if (rtl) -1f else 1f
    Box(
        modifier
            .fillMaxWidth()
            .height(64.dp)
            .semantics {
                this.contentDescription = contentDescription
                stateDescription = valueText
                progressBarRangeInfo = ProgressBarRangeInfo(index.toFloat(), 0f..last.toFloat(), steps = (count - 2).coerceAtLeast(0))
                setProgress { v ->
                    latestOnChange(v.roundToInt().coerceIn(0, last))
                    true
                }
            }
            .onKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                val step = when (e.key) {
                    Key.DirectionRight -> 1
                    Key.DirectionLeft -> -1
                    else -> return@onKeyEvent false
                } * dir.toInt()
                latestOnChange((index + step).coerceIn(0, last))
                true
            }
            .focusable()
            .pointerInput(count, spacingPx, rtl) {
                val tracker = VelocityTracker()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    generation++
                    userActive = true
                    scope.launch { position.stop() }
                    tracker.resetTracking()
                    tracker.addPointerInputChange(down)
                    var raw = position.value
                    val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, over ->
                        change.consume()
                        tracker.addPointerInputChange(change)
                        raw -= dir * over / spacingPx
                        val shown = rubber(raw)
                        scope.launch { position.snapTo(shown) }
                    }
                    if (drag != null) {
                        val finished = horizontalDrag(drag.id) { change ->
                            tracker.addPointerInputChange(change)
                            raw -= dir * change.positionChange().x / spacingPx
                            change.consume()
                            val shown = rubber(raw)
                            scope.launch { position.snapTo(shown) }
                        }
                        val v = if (finished) -dir * tracker.calculateVelocity().x / spacingPx else 0f
                        settle(v)
                    } else {
                        // A tap on the ruler jumps to the stop under the finger.
                        val delta = dir * (down.position.x - size.width / 2f) / spacingPx
                        val target = (position.value + delta).roundToInt().coerceIn(0, last)
                        if (abs(delta) > 0.5f) {
                            scope.launch { position.snapTo(position.value) }
                            val myGen = generation
                            scope.launch {
                                try {
                                    position.animateTo(target.toFloat(), motion.defaultSpatial())
                                } finally {
                                    if (generation == myGen) userActive = false
                                }
                            }
                        } else {
                            userActive = false
                        }
                    }
                }
            },
    ) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(64.dp)
                // Offscreen so the edge fade (DstIn) masks the ticks only.
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen },
        ) {
            val pos = position.value
            val cx = size.width / 2f
            val tickTop = 26.dp.toPx()
            val minor = 9.dp.toPx()
            val major = 15.dp.toPx()
            val stroke = 1.dp.toPx()
            val visibleHalf = ceil(cx / spacingPx).toInt() + 1
            val from = (floor(pos).toInt() - visibleHalf).coerceAtLeast(0)
            val to = (ceil(pos).toInt() + visibleHalf).coerceAtMost(last)
            for (i in from..to) {
                val x = cx + dir * (i - pos) * spacingPx
                val layout = layouts.getOrNull(i)
                val isMajor = layout != null
                drawLine(
                    color = if (isMajor) ProColors.Label2 else ProColors.Label3,
                    start = Offset(x, tickTop),
                    end = Offset(x, tickTop + if (isMajor) major else minor),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                )
                if (layout != null) {
                    drawText(layout, topLeft = Offset(x - layout.size.width / 2f, tickTop + major + 4.dp.toPx()))
                }
            }
            // Edge fade: ticks dissolve towards both sides instead of being cut.
            drawRect(
                brush = Brush.horizontalGradient(
                    0f to Color.Transparent, 0.18f to Color.Black, 0.82f to Color.Black, 1f to Color.Transparent,
                ),
                blendMode = BlendMode.DstIn,
            )
            // Index: an amber needle with a small notch, plus the value above it.
            val needleColor = if (manual) ProColors.Safelight else ProColors.Label
            drawLine(
                color = needleColor,
                start = Offset(cx, tickTop - 4.dp.toPx()),
                end = Offset(cx, tickTop + major + 2.dp.toPx()),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round,
            )
            val notch = Path().apply {
                moveTo(cx - 4.dp.toPx(), tickTop - 8.dp.toPx())
                lineTo(cx + 4.dp.toPx(), tickTop - 8.dp.toPx())
                lineTo(cx, tickTop - 3.dp.toPx())
                close()
            }
            drawPath(notch, needleColor)
            drawText(valueLayout, topLeft = Offset(cx - valueLayout.size.width / 2f, 0f))
        }
    }
}
