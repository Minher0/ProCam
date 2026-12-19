package com.procam.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LocalFlorist
import androidx.compose.material.icons.outlined.Cameraswitch
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.procam.R
import com.procam.camera.CaptureMode
import com.procam.camera.Format
import com.procam.camera.LensOption
import com.procam.ui.ExposureClock
import com.procam.ui.Thumbnail
import com.procam.ui.theme.Haptic
import com.procam.ui.theme.LocalHaptics
import com.procam.ui.theme.LocalMotion
import com.procam.ui.theme.ProColors
import com.procam.ui.theme.ProShapes
import com.procam.ui.theme.ProType
import com.procam.ui.theme.GlassTokens
import com.procam.ui.theme.LocalGlass
import com.procam.ui.theme.glass
import com.procam.ui.theme.glassPress
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalViewConfiguration
import com.procam.ui.theme.rememberHeldPress
import com.procam.ui.CameraViewModel
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.graphics.Color
import android.os.SystemClock
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import com.procam.ui.theme.Haptics
import kotlin.math.abs

/**
 * Shutter: a white ring and disc. Press squishes the disc (fastSpatial). While a timer counts down
 * the disc morphs into a red rounded square (tap again to cancel); during a long exposure an amber
 * arc fills the ring on the exposure's own clock (linear on purpose: it encodes time).
 * In the video modes the disc is red (record) and becomes the red stop square while recording.
 *
 * With [onBurstStart], holding past the long-press time shoots a burst until the finger lifts
 * (it may slide off the button meanwhile); a shorter press is one photo, on release.
 */
@Composable
fun ShutterButton(
    capturing: Boolean,
    countingDown: Boolean,
    exposure: ExposureClock?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    video: Boolean = false,
    recording: Boolean = false,
    onBurstStart: (() -> Unit)? = null,
    onBurstEnd: () -> Unit = {},
) {
    val motion = LocalMotion.current
    val haptics = LocalHaptics.current
    val interaction = remember { MutableInteractionSource() }
    val pressed = rememberHeldPress(interaction)
    val discScale by animateFloatAsState(
        when {
            pressed -> 0.86f
            capturing -> 0.9f
            else -> 1f
        },
        motion.fastSpatial(), label = "disc",
    )
    // Morph 0 = disc, 1 = stop square.
    val morph by animateFloatAsState(if (countingDown || recording) 1f else 0f, motion.defaultSpatial(), label = "morph")
    val discColor by animateColorAsState(if (countingDown || video) ProColors.Signal else ProColors.Label, motion.defaultEffects(), label = "discColor")
    var progress by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(exposure) {
        progress = 0f
        val clock = exposure ?: return@LaunchedEffect
        while (progress < 1f) {
            withFrameMillis { }
            progress = ((SystemClock.uptimeMillis() - clock.startedAt).toFloat() / clock.durationMs).coerceIn(0f, 1f)
        }
    }
    val description = stringResource(
        when {
            countingDown -> R.string.cd_cancel_timer
            recording -> R.string.cd_stop_recording
            video -> R.string.cd_record
            else -> R.string.cd_shutter
        },
    )
    val click by rememberUpdatedState(onClick)
    val burstStart by rememberUpdatedState(onBurstStart)
    val burstEnd by rememberUpdatedState(onBurstEnd)
    Canvas(
        modifier
            .size(80.dp)
            .pointerInput(interaction) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val press = PressInteraction.Press(down.position)
                    interaction.tryEmit(press)
                    try {
                        val canBurst = burstStart != null
                        val up = if (canBurst) {
                            withTimeoutOrNull(CameraViewModel.BURST_HOLD_MS) { waitForUpOrCancellation() }
                        } else {
                            waitForUpOrCancellation()
                        }
                        when {
                            up != null -> {
                                up.consume()
                                haptics.perform(Haptic.SHUTTER)
                                click()
                            }
                            canBurst && currentEvent.changes.any { it.pressed } -> {
                                // Held: a burst, until every finger is up, wherever it went.
                                haptics.perform(Haptic.LONG_PRESS)
                                burstStart?.invoke()
                                try {
                                    do {
                                        val e = awaitPointerEvent()
                                        e.changes.forEach { it.consume() }
                                    } while (e.changes.any { it.pressed })
                                } finally {
                                    burstEnd()
                                }
                            }
                        }
                    } finally {
                        interaction.tryEmit(PressInteraction.Release(press))
                    }
                }
            }
            .semantics {
                contentDescription = description
                role = Role.Button
                onClick {
                    click()
                    true
                }
            },
    ) {
        val ring = 4.dp.toPx()
        val r = size.minDimension / 2f
        // A faint dark halo outside the ring keeps it readable over a white sky.
        drawCircle(Color.Black.copy(alpha = 0.22f), radius = r - ring / 2f, style = Stroke(ring + 2.dp.toPx()))
        drawCircle(ProColors.Label, radius = r - ring / 2f, style = Stroke(ring))
        if (exposure != null) {
            drawArc(
                color = ProColors.Safelight,
                startAngle = -90f, sweepAngle = 360f * progress, useCenter = false,
                topLeft = Offset(ring / 2f, ring / 2f), size = Size(size.width - ring, size.height - ring),
                style = Stroke(ring),
            )
        }
        // Disc -> rounded square: size shrinks from 64 (58 for the red record disc) to 30 dp,
        // corner from round to 8 dp.
        val start = if (video) 58.dp.toPx() else 64.dp.toPx()
        val discSize = (start + (30.dp.toPx() - start) * morph) * discScale
        val corner = discSize / 2f + (8.dp.toPx() - discSize / 2f) * morph
        drawRoundRect(
            color = discColor,
            topLeft = Offset((size.width - discSize) / 2f, (size.height - discSize) / 2f),
            size = Size(discSize, discSize),
            cornerRadius = CornerRadius(corner, corner),
        )
    }
}

/** Last capture. A new photo pops in from 0.8 (fastSpatial); tapping opens it in the gallery. */
@Composable
fun ThumbnailButton(thumbnail: Thumbnail?, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val motion = LocalMotion.current
    val description = stringResource(R.string.cd_last_photo)
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier
            .size(52.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .glassPress(interaction, ProShapes.Thumbnail, enabled = enabled && thumbnail != null)
            .glass(ProShapes.Thumbnail, LocalGlass.current)
            .clickable(interaction, indication = null, enabled = enabled && thumbnail != null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
    ) {
        AnimatedContent(
            targetState = thumbnail,
            contentKey = { it?.id },
            transitionSpec = {
                (fadeIn(motion.fastEffects()) + scaleIn(motion.fastSpatial(), initialScale = 0.8f)) togetherWith
                    motion.fadeOutEffect()
            },
            label = "thumb",
        ) { t ->
            if (t != null) {
                val bitmap = remember(t.id) { t.bitmap.asImageBitmap() }
                Image(
                    bitmap = bitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    // Counter the icon rotation so the picture stays as it was framed.
                    modifier = Modifier.fillMaxSize().graphicsLayer { rotationZ = t.orientation.toFloat() },
                )
            }
        }
    }
}

/** Front/back switch. The glyph turns half a revolution per press (defaultSpatial). */
@Composable
fun FlipButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val motion = LocalMotion.current
    var turns by remember { mutableIntStateOf(0) }
    val rotation by animateFloatAsState(turns * 180f, motion.defaultSpatial(), label = "flip")
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier
            .size(52.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .glassPress(interaction, CircleShape, enabled)
            .glass(CircleShape, LocalGlass.current)
            .clickable(enabled = enabled, interactionSource = interaction, indication = null, role = Role.Button) {
                turns++
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Outlined.Cameraswitch,
            contentDescription = stringResource(R.string.cd_flip),
            tint = ProColors.Label,
            modifier = Modifier.size(26.dp).graphicsLayer { rotationY = rotation },
        )
    }
}

/**
 * PHOTO / PRO / VIDEO / PRO VIDEO on a clear glass capsule. A darker raised thumb slides under the
 * selected word (fastSpatial), which turns amber: the accent stays legible on the thumb (9:1).
 */
@Composable
fun ModeSwitch(mode: CaptureMode, onMode: (CaptureMode) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val motion = LocalMotion.current
    val haptics = LocalHaptics.current
    val bounds = remember { mutableStateMapOf<CaptureMode, Pair<Float, Float>>() }
    val target = bounds[mode]
    val x = remember { Animatable(0f) }
    val w = remember { Animatable(0f) }
    LaunchedEffect(target) {
        val (tx, tw) = target ?: return@LaunchedEffect
        if (w.value == 0f) {
            x.snapTo(tx)
            w.snapTo(tw)
        } else {
            coroutineScope {
                launch { x.animateTo(tx, motion.fastSpatial()) }
                launch { w.animateTo(tw, motion.fastSpatial()) }
            }
        }
    }
    Box(
        modifier
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .glass(ProShapes.Pill, LocalGlass.current, carriesText = true)
            .padding(3.dp)
            .height(36.dp)
            // The thumb is read in the draw phase: no recomposition per animation frame.
            .drawBehind {
                if (w.value > 0f) {
                    drawRoundRect(
                        GlassTokens.Thumb,
                        topLeft = Offset(x.value, 0f),
                        size = Size(w.value, size.height),
                        cornerRadius = CornerRadius(size.height / 2f),
                    )
                    drawRoundRect(
                        GlassTokens.Rim,
                        topLeft = Offset(x.value, 0f),
                        size = Size(w.value, size.height),
                        cornerRadius = CornerRadius(size.height / 2f),
                        style = Stroke(GlassTokens.RimWidth.toPx()),
                    )
                }
            },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            CaptureMode.entries.forEach { m ->
                val selected = m == mode
                val color by animateColorAsState(if (selected) ProColors.Safelight else ProColors.Label, motion.defaultEffects(), label = "modeColor")
                val press = remember { MutableInteractionSource() }
                Box(
                    Modifier
                        .height(36.dp)
                        .onPlaced { c -> bounds[m] = c.positionInParent().x to c.size.width.toFloat() }
                        .glassPress(press, ProShapes.Pill, enabled = enabled, swell = 1.06f, haptic = null)
                        .clip(ProShapes.Pill)
                        .clickable(press, indication = null, enabled = enabled, role = Role.Tab) {
                            if (!selected) {
                                haptics.perform(Haptic.SEGMENT_TICK)
                                onMode(m)
                            }
                        }
                        .semantics { this.selected = selected }
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(
                            when (m) {
                                CaptureMode.PHOTO -> R.string.mode_photo
                                CaptureMode.PRO -> R.string.mode_pro
                                CaptureMode.VIDEO -> R.string.mode_video
                                CaptureMode.PRO_VIDEO -> R.string.mode_pro_video
                            },
                        ),
                        style = ProType.Mode,
                        color = color,
                    )
                }
            }
        }
    }
}

/**
 * Lens buttons on a clear glass capsule. The selected one sits on a darker thumb, grows and shows the live magnification
 * ("2.4x"); the others show their nominal value. A macro lens shows a flower.
 *
 * Holding them, or dragging sideways across them, opens the zoom [wheel]; the same finger then
 * turns it without lifting. While the wheel shows, the buttons only pass drags to it.
 */
@Composable
fun LensPills(
    lenses: List<LensOption>,
    magnification: Float,
    cameraId: String?,
    onSelect: (LensOption) -> Unit,
    modifier: Modifier = Modifier,
    wheel: ZoomWheelDriver? = null,
) {
    if (lenses.size < 2) return
    val motion = LocalMotion.current
    val haptics = LocalHaptics.current
    val steps = lenses.filterNot { it.macro }
    val selected = lenses.firstOrNull { it.macro && it.cameraId == cameraId }
        ?: steps.lastOrNull { it.magnification <= magnification * 1.02f } ?: steps.firstOrNull() ?: lenses.first()
    val wheelShown = wheel?.visible == true
    // Holding the capsule charges it: it swells and lights up over the long-press time (a tween on
    // purpose: it shows time running), then the wheel takes over. Let go early: it springs back.
    var holding by remember { mutableStateOf(false) }
    val charge = remember { Animatable(0f) }
    val longPress = LocalViewConfiguration.current.longPressTimeoutMillis.toInt()
    LaunchedEffect(holding) {
        if (holding && motion.enabled) {
            charge.animateTo(1f, tween(longPress, easing = LinearEasing))
        } else {
            charge.animateTo(0f, motion.fastSpatial())
        }
    }
    Row(
        modifier
            .then(if (wheel == null) Modifier else Modifier.pointerInput(wheel) { wheelGesture(wheel, haptics) { holding = it } })
            .graphicsLayer {
                val s = 1f + HOLD_SWELL * charge.value
                scaleX = s
                scaleY = s
            }
            .glass(ProShapes.Pill, LocalGlass.current, carriesText = true)
            .drawWithContent {
                drawContent()
                val c = charge.value.coerceIn(0f, 1f)
                if (c > 0f) drawRoundRect(GlassTokens.PressGlow.copy(alpha = GlassTokens.PressGlow.alpha * c), cornerRadius = CornerRadius(size.height / 2f))
            }
            .padding(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        lenses.forEach { lens ->
            val isSel = lens == selected
            val size by animateDpAsState(if (isSel) 40.dp else 32.dp, motion.fastSpatial(), label = "lensSize")
            val fill by animateColorAsState(if (isSel) GlassTokens.Thumb else GlassTokens.Thumb.copy(alpha = 0f), motion.defaultEffects(), label = "lensFill")
            val text = if (isSel) Format.zoom(magnification) + "\u00D7" else Format.zoom(lens.magnification)
            val description = if (lens.macro) stringResource(R.string.cd_lens_macro) else stringResource(R.string.cd_lens, Format.zoom(lens.magnification))
            val press = remember { MutableInteractionSource() }
            Box(
                Modifier
                    .size(44.dp)
                    .glassPress(press, CircleShape, enabled = !wheelShown, swell = LENS_SWELL, haptic = null)
                    .clickable(press, indication = null, enabled = !wheelShown, role = Role.Button) {
                        haptics.perform(Haptic.SEGMENT_TICK)
                        onSelect(lens)
                    }
                    .semantics {
                        contentDescription = description
                        this.selected = isSel
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(size)
                        .clip(CircleShape)
                        .background(fill)
                        .then(if (isSel) Modifier.border(GlassTokens.RimWidth, GlassTokens.Rim, CircleShape) else Modifier),
                    contentAlignment = Alignment.Center,
                ) {
                    if (lens.macro) {
                        Icon(
                            Icons.Rounded.LocalFlorist,
                            contentDescription = null,
                            tint = if (isSel) ProColors.Safelight else ProColors.Label,
                            modifier = Modifier.size(16.dp),
                        )
                    } else {
                        Text(text, style = ProType.Caption, color = if (isSel) ProColors.Safelight else ProColors.Label)
                    }
                }
            }
        }
    }
}

/** The lens capsule while held, before the wheel opens; a lens under the finger. */
private const val HOLD_SWELL = 0.06f
private const val LENS_SWELL = 1.14f

/**
 * Hold (long-press timeout) or drag sideways past the touch slop: the wheel opens and follows this
 * finger. Read in the Initial pass so that, once the wheel has the finger, the buttons under it
 * never see a click.
 */
private suspend fun PointerInputScope.wheelGesture(wheel: ZoomWheelDriver, haptics: Haptics, onHold: (Boolean) -> Unit) {
    val tracker = VelocityTracker()
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        tracker.resetTracking()
        tracker.addPointerInputChange(down)
        var started = wheel.visible
        if (started) wheel.start() else onHold(true)
        try {
            var dragX = 0f
            val longPressAt = down.uptimeMillis + viewConfiguration.longPressTimeoutMillis
            while (true) {
                val event = if (started) {
                    awaitPointerEvent(PointerEventPass.Initial)
                } else {
                    withTimeoutOrNull((longPressAt - SystemClock.uptimeMillis()).coerceAtLeast(1L)) {
                        awaitPointerEvent(PointerEventPass.Initial)
                    }
                }
                if (event == null) {
                    started = true
                    onHold(false)
                    haptics.perform(Haptic.LONG_PRESS)
                    wheel.start()
                    continue
                }
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                tracker.addPointerInputChange(change)
                val dx = change.positionChange().x
                if (!started) {
                    dragX += dx
                    if (abs(dragX) > viewConfiguration.touchSlop) {
                        started = true
                        onHold(false)
                        wheel.start()
                    }
                } else {
                    wheel.drag(dx)
                }
                if (started) event.changes.forEach { it.consume() }
                if (!change.pressed) {
                    if (started) wheel.release(tracker.calculateVelocity().x)
                    break
                }
            }
        } finally {
            onHold(false)
            // The finger left without a lift (another pointer took over): let the wheel go too.
            if (started && wheel.dragging) wheel.release(0f)
        }
    }
}

