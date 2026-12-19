package com.procam.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationEndReason
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.spring
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.scale
import com.procam.ui.theme.Motion
import kotlin.math.sign
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.procam.R
import com.procam.camera.Format
import com.procam.ui.theme.Haptic
import com.procam.ui.theme.Haptics
import com.procam.ui.theme.LocalHaptics
import com.procam.ui.theme.LocalMotion
import com.procam.ui.theme.ProColors
import com.procam.ui.theme.GlassTokens
import androidx.compose.ui.graphics.drawscope.Stroke
import com.procam.ui.theme.ProType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Drives the zoom wheel from any surface (the lens buttons it opens from, or the wheel itself):
 * the position is log2 of the magnification, so each doubling takes the same travel. Under the
 * finger it tracks 1:1; on release it coasts with the release velocity (exponential decay).
 *
 * The ends are elastic, as a physical dial with a stop: dragged past one, the scale follows with
 * growing resistance ([overscroll], visual only: the zoom stays at the end) and springs back on
 * release; a fling that runs into one carries on a little and springs back.
 */
@Stable
class ZoomWheelDriver internal constructor(
    private val scope: CoroutineScope,
    private val haptics: Haptics,
    private val motion: Motion,
    initiallyVisible: Boolean = false,
) {
    /** Shown while used, and for a moment after. */
    var visible by mutableStateOf(initiallyVisible)
        private set

    /** Bumped on every interaction: restarts the hide timer. */
    var touches by mutableIntStateOf(0)
        private set

    /** True while a finger drives the wheel. */
    var dragging by mutableStateOf(false)
        private set

    /** Pixels of drag per doubling of the magnification; set by the wheel's layout. */
    internal var stopPx = 400f

    internal var read: () -> Float = { 1f }
    internal var range: () -> ClosedFloatingPointRange<Float>? = { null }
    internal var majors: () -> List<Float> = { emptyList() }
    internal var write: (Float) -> Unit = {}

    /** How far past an end the scale is drawn, in doublings (rubber band; the zoom itself stops). */
    var overscroll by mutableFloatStateOf(0f)
        private set

    /** Bumped at each detent (a lens, a labelled value, an end): the index pulses with the haptic tick. */
    var detents by mutableIntStateOf(0)
        private set

    private var position = 0f
    /** The finger's travel past the end, before the rubber band's resistance. */
    private var pull = 0f
    private var fling: Job? = null
    private var bounce: Job? = null

    /** A finger takes the wheel, from the magnification on screen (catching a spring-back mid-way). */
    fun start() {
        fling?.cancel()
        bounce?.cancel()
        position = log2(read())
        pull = unrubber(overscroll)
        visible = true
        dragging = true
        touches++
    }

    /** Finger moved by [dx] pixels: moving left zooms in, as the scale slides under the index. */
    fun drag(dx: Float) {
        val raw = position + pull - dx / stopPx
        moveTo(raw)
        pull = raw - position
        overscroll = rubber(pull)
    }

    /** Finger lifted at [velocityX] px/s. */
    fun release(velocityX: Float) {
        dragging = false
        touches++
        if (pull != 0f) {
            pull = 0f
            springBack(0f)
            return
        }
        val r = range() ?: return
        if (!motion.enabled || abs(velocityX) < 50f) return
        fling = scope.launch {
            val coast = Animatable(position)
            coast.updateBounds(log2(r.start), log2(r.endInclusive))
            val result = coast.animateDecay(-velocityX / stopPx, exponentialDecay(frictionMultiplier = 3f)) { moveTo(value) }
            // Ran into an end: the scale carries on a little with what speed is left, then returns.
            if (result.endReason == AnimationEndReason.BoundReached) {
                springBack((result.endState.velocity * BOUNCE_CARRY).coerceIn(-MAX_BOUNCE_SPEED, MAX_BOUNCE_SPEED))
            }
            touches++
        }
    }

    private fun springBack(velocity: Float) {
        bounce?.cancel()
        if (!motion.enabled) {
            overscroll = 0f
            return
        }
        bounce = scope.launch {
            Animatable(overscroll).animateTo(0f, spring(dampingRatio = 0.55f, stiffness = 500f), velocity) { overscroll = value }
        }
    }

    fun hide() {
        if (!dragging) visible = false
    }

    /** Returns false when the end of the range stopped the move. */
    private fun moveTo(target: Float): Boolean {
        val r = range() ?: return false
        val clamped = target.coerceIn(log2(r.start), log2(r.endInclusive))
        // A detent at each lens and at each labelled value crossed.
        val from = position
        val ends = listOf(log2(r.start), log2(r.endInclusive))
        if (majors().any { val m = log2(it); (from - m) * (clamped - m) < 0f || (clamped == m && from != m) } ||
            ends.any { clamped == it && from != it }
        ) {
            haptics.perform(Haptic.SEGMENT_TICK)
            detents++
        }
        position = clamped
        write(2f.pow(clamped))
        touches++
        return clamped == target
    }

    companion object {
        fun log2(v: Float): Float = (ln(v.toDouble()) / ln(2.0)).toFloat()

        /** Rubber band: half the finger's travel at first, never more than [MAX_OVERSCROLL]. */
        internal fun rubber(x: Float): Float =
            if (x == 0f) 0f else sign(x) * MAX_OVERSCROLL * (1f - 1f / (1f + RUBBER * abs(x) / MAX_OVERSCROLL))

        internal fun unrubber(r: Float): Float {
            val f = (abs(r) / MAX_OVERSCROLL).coerceAtMost(0.95f)
            return if (r == 0f) 0f else sign(r) * MAX_OVERSCROLL / RUBBER * (1f / (1f - f) - 1f)
        }
    }
}

@Composable
fun rememberZoomWheelDriver(
    magnification: Float,
    range: ClosedFloatingPointRange<Float>?,
    majors: List<Float>,
    onMagnification: (Float) -> Unit,
    haptics: Haptics = LocalHaptics.current,
    initiallyVisible: Boolean = false,
): ZoomWheelDriver {
    val scope = rememberCoroutineScope()
    val motion = LocalMotion.current
    val driver = remember(scope, haptics, motion) { ZoomWheelDriver(scope, haptics, motion, initiallyVisible) }
    val currentMag by rememberUpdatedState(magnification)
    val currentRange by rememberUpdatedState(range)
    val currentMajors by rememberUpdatedState(majors)
    val currentWrite by rememberUpdatedState(onMagnification)
    driver.read = { currentMag }
    driver.range = { currentRange }
    driver.majors = { currentMajors }
    driver.write = { currentWrite(it) }
    // Hidden again a moment after the last touch.
    LaunchedEffect(driver.touches, driver.dragging) {
        if (driver.visible && !driver.dragging && !initiallyVisible) {
            delay(WHEEL_HIDE_MS)
            driver.hide()
        }
    }
    return driver
}

/** The scale's ticks: every 0.1x up to 2x, 0.5x to 5x, then every 1x. */
internal fun wheelTicks(range: ClosedFloatingPointRange<Float>): List<Float> {
    val out = mutableListOf<Float>()
    var v = (range.start * 10f).roundToInt() / 10f
    while (v <= range.endInclusive + 1e-3f) {
        if (v >= range.start - 1e-3f) out += v
        v = ((v + if (v < 1.99f) 0.1f else if (v < 4.99f) 0.5f else 1f) * 10f).roundToInt() / 10f
    }
    return out
}

/** Labelled values: the lenses, plus 1x, 2x, 5x, 10x... within range. */
internal fun wheelMajors(range: ClosedFloatingPointRange<Float>, lenses: List<Float>): List<Float> =
    (lenses + listOf(1f, 2f, 5f, 10f, 20f, 50f, 100f))
        .filter { it in range }
        .map { (it * 10f).roundToInt() / 10f }
        .distinct()
        .sorted()
        // Keep labels apart: drop a value too close to the previous one.
        .fold(mutableListOf()) { acc, v -> if (acc.isEmpty() || ZoomWheelDriver.log2(v) - ZoomWheelDriver.log2(acc.last()) > 0.45f) acc += v; acc }

/**
 * The zoom wheel: the top of a large dial whose scale turns under a fixed amber index, one
 * doubling per [DEG_PER_STOP]. The value reads above it; lenses and round values are labelled
 * with their 35 mm equivalent focal length.
 */
@Composable
fun ZoomWheel(
    driver: ZoomWheelDriver,
    magnification: Float,
    range: ClosedFloatingPointRange<Float>,
    majors: List<Float>,
    focal35AtOne: Float?,
    modifier: Modifier = Modifier,
) {
    val motion = LocalMotion.current
    // Opening: the dial rises out of the lens buttons and its scale unrolls from the index outward
    // (defaultSpatial, a touch of overshoot). Closing: the same in reverse, quicker (fastSpatial).
    val reveal by animateFloatAsState(
        if (driver.visible) 1f else 0f,
        if (driver.visible) motion.defaultSpatial() else motion.fastSpatial(),
        label = "wheelReveal",
    )
    val shown by animateFloatAsState(if (driver.visible) 1f else 0f, motion.defaultEffects(), label = "wheelAlpha")
    // Held: the dial is in the hand. The index thickens and glows, the scale brightens, the value
    // swells a little (fastSpatial), and all of it settles back when the finger lets go.
    val grab by animateFloatAsState(if (driver.dragging) 1f else 0f, motion.fastSpatial(), label = "wheelGrab")
    val haptics = LocalHaptics.current
    // Each detent: the index and the value pulse once, with the haptic tick.
    val pulse = remember { Animatable(0f) }
    LaunchedEffect(driver.detents) {
        if (driver.detents > 0 && motion.enabled) {
            pulse.snapTo(1f)
            pulse.animateTo(0f, motion.slowEffects())
        }
    }
    val measurer = rememberTextMeasurer()
    val ticks = remember(range) { wheelTicks(range) }
    val labels: Map<Float, Pair<TextLayoutResult, TextLayoutResult?>> = remember(majors, focal35AtOne) {
        majors.associateWith { v ->
            measurer.measure(Format.zoom(v), ProType.Footnote.copy(color = ProColors.Label)) to
                focal35AtOne?.let { measurer.measure("${(it * v).roundToInt()} mm", ProType.Caption.copy(color = ProColors.Label2)) }
        }
    }
    val zoomLabel = stringResource(R.string.cd_zoom_wheel)
    val valueText = Format.zoom(magnification) + "\u00D7"
    val valueLayout = remember(valueText) { measurer.measure(valueText, ProType.Headline.copy(color = ProColors.Label)) }
    if (!driver.visible && shown <= 0.01f && reveal <= 0.01f) return
    Box(
        modifier
            .fillMaxWidth()
            .height(WHEEL_HEIGHT)
            .clipToBounds()
            .graphicsLayer { alpha = shown.coerceIn(0f, 1f) }
            .then(
                if (!driver.visible) Modifier else Modifier.pointerInput(driver) {
                    val tracker = VelocityTracker()
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        tracker.resetTracking()
                        tracker.addPointerInputChange(down)
                        haptics.perform(Haptic.DRAG_START)
                        driver.start()
                        horizontalDrag(down.id) { change ->
                            tracker.addPointerInputChange(change)
                            driver.drag(change.positionChange().x)
                            change.consume()
                        }
                        driver.release(tracker.calculateVelocity().x)
                    }
                },
            )
            .semantics {
                contentDescription = zoomLabel
                stateDescription = valueText
                progressBarRangeInfo = ProgressBarRangeInfo(magnification, range)
                setProgress { v ->
                    driver.start()
                    driver.drag(-(ZoomWheelDriver.log2(v) - ZoomWheelDriver.log2(magnification)) * driver.stopPx)
                    driver.release(0f)
                    true
                }
            },
    ) {
        Canvas(Modifier.fillMaxWidth().height(WHEEL_HEIGHT)) {
            val radius = size.width * 0.8f
            // Rising: the dial starts lower and settles (it may overshoot a little: a spring).
            val rise = (1f - reveal) * WHEEL_RISE.toPx()
            val center = Offset(size.width / 2f, WHEEL_TOP.toPx() + radius + rise)
            val rim = center.y - radius
            driver.stopPx = radius * (DEG_PER_STOP * PI.toFloat() / 180f)
            // How far the scale has unrolled on each side of the index.
            val open = MAX_ANGLE * reveal.coerceIn(0f, 1.1f)
            fun visibility(angle: Float): Float {
                val a = abs(angle)
                if (a > open || a > MAX_ANGLE) return 0f
                val edge = ((open - a) / UNROLL_EDGE).coerceIn(0f, 1f)
                return edge * (1f - (a / MAX_ANGLE).pow(2))
            }
            // A large disc of clear glass: the veil, the body light, and the bright rim, which
            // lights up outward from the index as the scale unrolls.
            drawCircle(GlassTokens.ClearVeilText, radius, center)
            drawCircle(GlassTokens.BodyLight, radius, center)
            val rimSweep = (open * 2f + 40f).coerceAtMost(360f)
            drawArc(
                GlassTokens.Rim, startAngle = -90f - rimSweep / 2f, sweepAngle = rimSweep, useCenter = false,
                topLeft = Offset(center.x - radius, center.y - radius), size = Size(radius * 2f, radius * 2f),
                style = Stroke(GlassTokens.RimWidth.toPx()),
            )
            val here = ZoomWheelDriver.log2(magnification) + driver.overscroll
            for (v in ticks) {
                val angle = (ZoomWheelDriver.log2(v) - here) * DEG_PER_STOP
                val fade = visibility(angle)
                if (fade <= 0f) continue
                val major = majors.any { abs(it - v) < 0.05f }
                rotate(angle, center) {
                    drawLine(
                        ProColors.Label.copy(alpha = fade * (if (major) 1f else 0.5f + 0.25f * grab.coerceIn(0f, 1f))),
                        Offset(center.x, rim + 6.dp.toPx()),
                        Offset(center.x, rim + (if (major) 18.dp else 12.dp).toPx()),
                        strokeWidth = (if (major) 2.dp else 1.dp).toPx(),
                        cap = StrokeCap.Round,
                    )
                }
            }
            for ((v, texts) in labels) {
                val angle = (ZoomWheelDriver.log2(v) - here) * DEG_PER_STOP
                val fade = visibility(angle)
                if (fade <= 0f) continue
                rotate(angle, center) {
                    val (value, focal) = texts
                    drawText(value, topLeft = Offset(center.x - value.size.width / 2f, rim + 24.dp.toPx()), alpha = fade)
                    focal?.let { drawText(it, topLeft = Offset(center.x - it.size.width / 2f, rim + 24.dp.toPx() + value.size.height), alpha = fade) }
                }
            }
            // The fixed index: it grows from nothing as the wheel opens, and pulses at each detent.
            val p = pulse.value
            val g = grab.coerceAtLeast(0f)
            val indexLength = (18.dp + 4.dp * g + 6.dp * p).toPx() * reveal.coerceIn(0f, 1f)
            val halo = (0.22f * g.coerceAtMost(1f) + 0.35f * p).coerceAtMost(0.5f)
            if (halo > 0f) {
                drawLine(
                    ProColors.Safelight.copy(alpha = halo),
                    Offset(center.x, rim + 2.dp.toPx()), Offset(center.x, rim + 2.dp.toPx() + indexLength),
                    strokeWidth = 10.dp.toPx(), cap = StrokeCap.Round,
                )
            }
            drawLine(
                ProColors.Safelight,
                Offset(center.x, rim + 2.dp.toPx()), Offset(center.x, rim + 2.dp.toPx() + indexLength),
                strokeWidth = (3.dp + 1.dp * g + 1.dp * p).toPx(), cap = StrokeCap.Round,
            )
            // The value it points at, which swells a little at each detent.
            val valueTop = Offset(center.x - valueLayout.size.width / 2f, rim - valueLayout.size.height - 6.dp.toPx())
            scale(1f + 0.06f * g + 0.1f * p, pivot = Offset(center.x, valueTop.y + valueLayout.size.height)) {
                drawText(valueLayout, topLeft = valueTop, alpha = reveal.coerceIn(0f, 1f))
            }
        }
    }
}

private val WHEEL_HEIGHT = 176.dp
private val WHEEL_TOP = 34.dp
private const val DEG_PER_STOP = 34f
private const val MAX_ANGLE = 62f
private const val WHEEL_HIDE_MS = 500L
/** How far below its place the dial starts when it opens. */
private val WHEEL_RISE = 56.dp
/** Degrees over which a tick fades in at the unrolling edge of the scale. */
private const val UNROLL_EDGE = 12f
/** Rubber band: at most a quarter of a doubling past an end, half the finger's travel at first. */
private const val MAX_OVERSCROLL = 0.25f
private const val RUBBER = 0.5f
/** Share of a fling's speed carried past the end, and its cap (doublings per second). */
private const val BOUNCE_CARRY = 0.5f
private const val MAX_BOUNCE_SPEED = 3f
