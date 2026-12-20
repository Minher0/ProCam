package com.procam.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CropFree
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.procam.R
import com.procam.ui.AimPoint
import com.procam.ui.FramingPhase
import com.procam.ui.FramingUi
import com.procam.ui.theme.GlassTokens
import com.procam.ui.theme.GlassVariant
import com.procam.ui.theme.Haptic
import com.procam.ui.theme.LocalGlass
import com.procam.ui.theme.LocalHaptics
import com.procam.ui.theme.LocalMotion
import com.procam.ui.theme.ProColors
import com.procam.ui.theme.ProShapes
import com.procam.ui.theme.ProType
import com.procam.ui.theme.glass
import com.procam.ui.theme.glassPress

/**
 * The framing assistant's button, beside the lens buttons: glass, filled with the accent while
 * the assistant is open (a second tap closes it).
 */
@Composable
fun FramingButton(active: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, rotation: () -> Float = { 0f }) {
    val motion = LocalMotion.current
    val interaction = remember { MutableInteractionSource() }
    val fill by androidx.compose.animation.animateColorAsState(
        if (active) GlassTokens.ActiveFill else Color.Transparent, motion.defaultEffects(), label = "framingFill",
    )
    val glyph by androidx.compose.animation.animateColorAsState(
        if (active) GlassTokens.ActiveGlyph else ProColors.Label, motion.defaultEffects(), label = "framingGlyph",
    )
    val description = stringResource(R.string.cd_framing)
    val state = stringResource(if (active) R.string.framing_on else R.string.framing_off)
    Box(
        modifier
            .size(44.dp)
            .glassPress(interaction, CircleShape)
            .glass(CircleShape, LocalGlass.current)
            .background(fill, CircleShape)
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = description
                stateDescription = state
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Outlined.CropFree, contentDescription = null, tint = glyph,
            modifier = Modifier.size(22.dp).graphicsLayer { rotationZ = rotation() },
        )
    }
}

/**
 * What the framing assistant draws over the viewfinder:
 * - reading the scene: a band of light sweeping down the picture (a scan; still with motion off);
 * - aiming: a ring in the centre (where the phone points) and the accent point (where the new
 *   framing's centre is), joined by a dotted line; the ring turns accent on the point;
 * - zooming: the new framing's outline, which opens out to the whole picture as the zoom reaches it;
 * - and on top, a glass card saying what to do, then why the framing works, with Reframe and close.
 */
@Composable
fun FramingOverlay(
    framing: FramingUi?,
    aim: AimPoint?,
    magnification: Float,
    topInset: Dp,
    onClose: () -> Unit,
    onReframe: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val motion = LocalMotion.current
    val haptics = LocalHaptics.current
    var last by remember { mutableStateOf(framing) }
    if (framing != null) last = framing

    // The ring reaching the point, and the framing found: felt as well as seen.
    LaunchedEffect(framing?.phase) {
        when (framing?.phase) {
            FramingPhase.ZOOMING -> haptics.perform(Haptic.CONFIRM)
            FramingPhase.FRAMED -> if (framing.plan != null) haptics.perform(Haptic.TOGGLE_ON)
            else -> Unit
        }
    }

    Box(modifier.fillMaxSize()) {
        AnimatedVisibility(framing?.phase == FramingPhase.ANALYSING, enter = motion.fadeInEffect(), exit = motion.fadeOutEffect()) {
            ScanSweep()
        }
        if (framing?.phase == FramingPhase.AIMING && aim != null) AimMarks(aim)
        AnimatedVisibility(framing?.phase == FramingPhase.ZOOMING, enter = motion.fadeInEffect(), exit = motion.fadeOutEffect()) {
            // Remaining zoom: the outline is the part of the picture the zoom will fill.
            val remaining = ((last?.magnification ?: magnification) / magnification).coerceAtLeast(1f)
            TargetOutline(1f / remaining)
        }

        AnimatedVisibility(
            visible = framing != null,
            enter = motion.fadeInEffect() + slideInVertically(motion.defaultSpatial()) { -it / 3 },
            exit = motion.fadeOutEffect(),
            modifier = Modifier.align(Alignment.TopCenter).padding(top = topInset).padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            last?.let { FramingCard(it, onClose, onReframe) }
        }
    }
}

@Composable
private fun FramingCard(f: FramingUi, onClose: () -> Unit, onReframe: () -> Unit) {
    val motion = LocalMotion.current
    val text = when (f.phase) {
        FramingPhase.ANALYSING -> R.string.framing_analysing
        FramingPhase.AIMING -> R.string.framing_aim
        FramingPhase.ZOOMING -> R.string.framing_zooming
        FramingPhase.FRAMED -> f.reason ?: R.string.framing_good
    }
    // While aiming, and once framed by ProCam, another subject can be picked by touching it.
    val hint = when {
        f.phase == FramingPhase.AIMING && !f.touched -> R.string.framing_touch_hint
        f.phase == FramingPhase.FRAMED && f.reason == R.string.framing_good -> R.string.framing_touch_hint
        else -> null
    }
    Row(
        Modifier
            .widthIn(max = 420.dp)
            .glass(ProShapes.Card, LocalGlass.current, GlassVariant.Regular)
            .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.CropFree, contentDescription = null, tint = ProColors.Accent, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        AnimatedContent(
            targetState = text to hint,
            transitionSpec = { fadeIn(motion.defaultEffects()) togetherWith fadeOut(motion.fastEffects()) },
            modifier = Modifier.weight(1f, fill = false).padding(vertical = 6.dp),
            label = "framingText",
        ) { (t, h) ->
            Column {
                Text(stringResource(t), style = ProType.Footnote, color = ProColors.Label)
                if (h != null) Text(stringResource(h), style = ProType.Caption, color = ProColors.Label2)
            }
        }
        if (f.phase == FramingPhase.FRAMED) {
            Spacer(Modifier.width(8.dp))
            ReframeChip(onReframe)
        }
        CloseButton(onClose)
    }
}

@Composable
private fun ReframeChip(onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier
            .glassPress(interaction, ProShapes.Pill)
            .clip(ProShapes.Pill)
            .background(ProColors.Fill, ProShapes.Pill)
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(stringResource(R.string.framing_reframe), style = ProType.Footnote, color = ProColors.Label, maxLines = 1)
    }
}

@Composable
private fun CloseButton(onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val description = stringResource(R.string.cd_framing_close)
    Box(
        Modifier
            .size(44.dp)
            .glassPress(interaction, CircleShape)
            .clip(CircleShape)
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Outlined.Close, contentDescription = null, tint = ProColors.Label, modifier = Modifier.size(18.dp))
    }
}

/** A soft band of light sweeping down the picture while the scene is read. */
@Composable
private fun ScanSweep() {
    val motion = LocalMotion.current
    val position = if (motion.enabled) {
        val sweep = rememberInfiniteTransition(label = "scan")
        sweep.animateFloat(
            -0.3f, 1.3f,
            infiniteRepeatable(tween(SCAN_MS, easing = LinearEasing), RepeatMode.Restart),
            label = "scanPosition",
        ).value
    } else 0.5f
    Canvas(Modifier.fillMaxSize()) {
        drawRect(Color.White.copy(alpha = 0.06f))
        val band = size.height * 0.35f
        val y = position * size.height
        drawRect(
            Brush.verticalGradient(
                0f to Color.Transparent,
                0.7f to Color.White.copy(alpha = 0.16f),
                0.97f to Color.White.copy(alpha = 0.28f),
                1f to Color.Transparent,
                startY = y - band, endY = y,
            ),
            topLeft = Offset(0f, y - band),
            size = Size(size.width, band),
        )
    }
}

/** The ring (where the phone points) and the point (where it should point). */
@Composable
private fun AimMarks(aim: AimPoint) {
    val motion = LocalMotion.current
    val onTarget by animateFloatAsState(if (aim.aligned) 1f else 0f, motion.fastEffects(), label = "onTarget")
    val description = stringResource(R.string.cd_framing_target)
    Canvas(Modifier.fillMaxSize().semantics { contentDescription = description }) {
        val centre = Offset(size.width / 2, size.height / 2)
        val margin = 20.dp.toPx()
        // Off screen, the point waits at the edge, on the side to turn towards.
        val point = Offset(
            (aim.x * size.width).coerceIn(margin, size.width - margin),
            (aim.y * size.height).coerceIn(margin, size.height - margin),
        )
        val ring = 24.dp.toPx()
        val shadow = Color.Black.copy(alpha = 0.35f)
        if ((point - centre).getDistance() > ring) {
            drawLine(
                Color.White.copy(alpha = 0.6f), centre, point, strokeWidth = 1.5.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 5.dp.toPx())),
            )
        }
        drawCircle(ProColors.Accent.copy(alpha = 0.25f * onTarget), ring, centre)
        drawCircle(shadow, ring, centre, style = Stroke(3.5.dp.toPx()))
        drawCircle(androidx.compose.ui.graphics.lerp(Color.White, ProColors.Accent, onTarget), ring, centre, style = Stroke(2.dp.toPx()))
        drawCircle(shadow, 9.dp.toPx(), point)
        drawCircle(Color.White, 8.dp.toPx(), point)
        drawCircle(ProColors.Accent, 6.dp.toPx(), point)
    }
}

/** The new framing's outline, [fraction] of the picture on each side, centred. */
@Composable
private fun TargetOutline(fraction: Float) {
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width * fraction
        val h = size.height * fraction
        val topLeft = Offset((size.width - w) / 2, (size.height - h) / 2)
        val corner = CornerRadius(14.dp.toPx())
        // Outside the new framing: dimmed, what the zoom leaves out.
        drawRect(Color.Black.copy(alpha = 0.25f * (1f - fraction)))
        drawRoundRect(ProColors.Accent.copy(alpha = 0.3f), topLeft, Size(w, h), corner, style = Stroke(6.dp.toPx()))
        drawRoundRect(ProColors.Accent, topLeft, Size(w, h), corner, style = Stroke(2.dp.toPx()))
    }
}

private const val SCAN_MS = 1100
