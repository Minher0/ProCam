package com.procam.ui.components

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.procam.R
import com.procam.camera.Format
import com.procam.ui.RecordingClock
import com.procam.ui.theme.ProShapes
import com.procam.ui.theme.LocalGlass
import com.procam.ui.theme.GlassTokens
import com.procam.ui.theme.glass
import com.procam.ui.theme.ProType
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.procam.camera.FrameAnalyzer
import com.procam.camera.FrameStats
import com.procam.ui.theme.Haptic
import com.procam.ui.theme.LocalHaptics
import com.procam.ui.theme.LocalMotion
import com.procam.ui.theme.ProColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt

/** Rule-of-thirds grid: hairlines at 35% white with a faint dark edge, legible on any scene. */
@Composable
fun GridOverlay(modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxSize()) {
        val w = 1.dp.toPx() * 0.75f
        for (i in 1..2) {
            val x = size.width * i / 3f
            val y = size.height * i / 3f
            drawLine(Color.Black.copy(alpha = 0.18f), Offset(x + w, 0f), Offset(x + w, size.height), w)
            drawLine(Color.Black.copy(alpha = 0.18f), Offset(0f, y + w), Offset(size.width, y + w), w)
            drawLine(Color.White.copy(alpha = 0.35f), Offset(x, 0f), Offset(x, size.height), w)
            drawLine(Color.White.copy(alpha = 0.35f), Offset(0f, y), Offset(size.width, y), w)
        }
    }
}

/**
 * Horizon level. A fixed centre mark and a line that stays parallel to the real horizon. Within 1
 * degree both turn to the accent and join, with one DRAG_SNAP detent as the phone becomes level. Hidden when
 * the phone points at the floor or the sky (the horizon means nothing there).
 */
@Composable
fun LevelOverlay(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val haptics = LocalHaptics.current
    val motion = LocalMotion.current
    var angle by remember { mutableFloatStateOf(0f) }
    var usable by remember { mutableStateOf(false) }
    DisposableEffect(context) {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = sm.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            var smooth = Float.NaN
            override fun onSensorChanged(e: SensorEvent) {
                val gx = e.values[0]
                val gy = e.values[1]
                val gz = e.values[2]
                usable = abs(gz) < 7.5f
                val raw = Math.toDegrees(atan2(gx.toDouble(), gy.toDouble())).toFloat()
                smooth = if (smooth.isNaN()) raw else {
                    // Low-pass on the shortest angular path.
                    var d = raw - smooth
                    if (d > 180f) d -= 360f
                    if (d < -180f) d += 360f
                    smooth + d * 0.2f
                }
                angle = smooth
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        if (sensor != null) sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        onDispose { sm.unregisterListener(listener) }
    }
    val quadrant = (angle / 90f).roundToInt() * 90f
    val tilt = angle - quadrant
    val level = abs(tilt) < 1f
    var wasLevel by remember { mutableStateOf(false) }
    LaunchedEffect(level, usable) {
        if (level && usable && !wasLevel) haptics.perform(Haptic.DRAG_SNAP)
        wasLevel = level && usable
    }
    val color by animateColorAsState(if (level) ProColors.Accent else Color.White, motion.defaultEffects(), label = "level")
    val alpha by androidx.compose.animation.core.animateFloatAsState(if (usable) 1f else 0f, motion.defaultEffects(), label = "levelAlpha")
    Canvas(modifier.fillMaxSize().graphicsLayer { this.alpha = alpha }) {
        val c = center
        val half = 56.dp.toPx()
        val gap = 10.dp.toPx()
        val stroke = 1.5.dp.toPx()
        // Fixed reference marks, oriented to the current quadrant.
        rotate(quadrant, c) {
            drawLine(color.copy(alpha = 0.8f), Offset(c.x - half - gap - 14.dp.toPx(), c.y), Offset(c.x - half - gap, c.y), stroke, StrokeCap.Round)
            drawLine(color.copy(alpha = 0.8f), Offset(c.x + half + gap, c.y), Offset(c.x + half + gap + 14.dp.toPx(), c.y), stroke, StrokeCap.Round)
        }
        // The line that follows the horizon.
        rotate(angle, c) {
            drawLine(color, Offset(c.x - half, c.y), Offset(c.x + half, c.y), stroke, StrokeCap.Round)
        }
    }
}

/**
 * Focus square at the tapped point. Appears at 1.25x and settles (fastSpatial); turns to the accent once
 * focus locks; dims after a moment unless AE/AF is locked. A small sun mark beside it shows the
 * exposure bias set by dragging vertically in Photo mode.
 */
@Composable
fun FocusReticle(
    x: Float,
    y: Float,
    eventId: Int,
    focused: Boolean,
    locked: Boolean,
    evFraction: Float?,
    modifier: Modifier = Modifier,
) {
    val motion = LocalMotion.current
    val scale = remember { Animatable(1.25f) }
    val alpha = remember { Animatable(0f) }
    LaunchedEffect(eventId) {
        scale.snapTo(1.25f)
        alpha.snapTo(0f)
        launch { alpha.animateTo(1f, motion.fastEffects()) }
        scale.animateTo(1f, motion.fastSpatial())
    }
    LaunchedEffect(eventId, locked) {
        if (locked) {
            alpha.animateTo(1f, motion.defaultEffects())
        } else {
            delay(1500)
            alpha.animateTo(0.45f, motion.slowEffects())
        }
    }
    val color by animateColorAsState(if (focused || locked) ProColors.Accent else Color.White, motion.defaultEffects(), label = "reticle")
    Canvas(
        modifier
            .fillMaxSize()
            .graphicsLayer {
                this.alpha = alpha.value
                compositingStrategy = CompositingStrategy.ModulateAlpha
            },
    ) {
        val side = 72.dp.toPx() * scale.value
        val cx = x * size.width
        val cy = y * size.height
        val left = cx - side / 2f
        val top = cy - side / 2f
        val arm = side * 0.22f
        val stroke = 1.5.dp.toPx()
        drawRoundRect(color, Offset(left, top), Size(side, side), CornerRadius(6.dp.toPx()), style = Stroke(stroke))
        // Mid-edge ticks, as on a lens focusing screen.
        drawLine(color, Offset(cx, top), Offset(cx, top + arm * 0.4f), stroke)
        drawLine(color, Offset(cx, top + side), Offset(cx, top + side - arm * 0.4f), stroke)
        drawLine(color, Offset(left, cy), Offset(left + arm * 0.4f, cy), stroke)
        drawLine(color, Offset(left + side, cy), Offset(left + side - arm * 0.4f, cy), stroke)
        if (evFraction != null) drawSun(color, Offset(left + side + 18.dp.toPx(), cy), side, evFraction)
    }
}

private fun DrawScope.drawSun(color: Color, anchor: Offset, track: Float, fraction: Float) {
    val y = anchor.y - (fraction.coerceIn(-1f, 1f) * track / 2f)
    val stroke = 1.dp.toPx()
    drawLine(color.copy(alpha = 0.5f), Offset(anchor.x, anchor.y - track / 2f), Offset(anchor.x, y - 9.dp.toPx()), stroke)
    drawLine(color.copy(alpha = 0.5f), Offset(anchor.x, y + 9.dp.toPx()), Offset(anchor.x, anchor.y + track / 2f), stroke)
    drawCircle(color, 4.dp.toPx(), Offset(anchor.x, y))
    for (i in 0 until 8) {
        val a = Math.toRadians(i * 45.0)
        val r1 = 6.dp.toPx()
        val r2 = 8.dp.toPx()
        drawLine(
            color,
            Offset(anchor.x + (kotlin.math.cos(a) * r1).toFloat(), y + (kotlin.math.sin(a) * r1).toFloat()),
            Offset(anchor.x + (kotlin.math.cos(a) * r2).toFloat(), y + (kotlin.math.sin(a) * r2).toFloat()),
            stroke, StrokeCap.Round,
        )
    }
}

/**
 * Live histogram on a dimmed plate: R, G, B filled and added together (where they overlap they read
 * as white, as on a waveform monitor), luma as a white outline. A red edge marks clipping.
 */
@Composable
fun Histogram(stats: FrameStats?, modifier: Modifier = Modifier) {
    Box(modifier.size(width = 120.dp, height = 60.dp)) {
        Canvas(
            Modifier
                .fillMaxSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen },
        ) {
            // A small pane of clear glass.
            drawRoundRect(GlassTokens.ClearVeil, cornerRadius = CornerRadius(10.dp.toPx()))
            drawRoundRect(GlassTokens.Rim, cornerRadius = CornerRadius(10.dp.toPx()), style = Stroke(GlassTokens.RimWidth.toPx()))
            val s = stats ?: return@Canvas
            val pad = 6.dp.toPx()
            val w = size.width - pad * 2
            val h = size.height - pad * 2
            fun path(values: FloatArray): Path = Path().apply {
                moveTo(pad, pad + h)
                for (i in 0 until FrameAnalyzer.BINS) {
                    lineTo(pad + w * i / (FrameAnalyzer.BINS - 1), pad + h - values[i] * h)
                }
                lineTo(pad + w, pad + h)
                close()
            }
            drawPath(path(s.red), Color(0xFFFF3B30).copy(alpha = 0.55f), blendMode = BlendMode.Plus)
            drawPath(path(s.green), Color(0xFF34C759).copy(alpha = 0.55f), blendMode = BlendMode.Plus)
            drawPath(path(s.blue), Color(0xFF0A84FF).copy(alpha = 0.55f), blendMode = BlendMode.Plus)
            drawPath(path(s.luma), Color.White.copy(alpha = 0.9f), style = Stroke(1.dp.toPx()))
            if (s.highlightClip > 0.01f) {
                drawLine(ProColors.Signal, Offset(size.width - pad, pad), Offset(size.width - pad, pad + h), 2.dp.toPx())
            }
            if (s.shadowClip > 0.02f) {
                drawLine(ProColors.Signal, Offset(pad, pad), Offset(pad, pad + h), 2.dp.toPx())
            }
        }
    }
}

/**
 * Exposure check drawn from a low-resolution mask (CPU fallback): the red/blue mask is scaled up
 * and cut into the same diagonal stripes as the GPU version, so a red or blue object in the scene
 * is never mistaken for a warning.
 */
@Composable
fun ExposureMask(mask: androidx.compose.ui.graphics.ImageBitmap?, modifier: Modifier = Modifier) {
    val m = mask ?: return
    Canvas(
        modifier
            .fillMaxSize()
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen },
    ) {
        drawImage(
            m,
            dstSize = androidx.compose.ui.unit.IntSize(size.width.toInt(), size.height.toInt()),
            filterQuality = androidx.compose.ui.graphics.FilterQuality.Low,
        )
        val stripe = 10.dp.toPx()
        drawRect(
            brush = androidx.compose.ui.graphics.Brush.linearGradient(
                0f to Color.Black, 0.5f to Color.Black, 0.5f to Color.Transparent, 1f to Color.Transparent,
                start = Offset.Zero,
                // Same 10 dp period across the stripes as the GPU shader.
                end = Offset(stripe * 0.7071f, stripe * 0.7071f),
                tileMode = androidx.compose.ui.graphics.TileMode.Repeated,
            ),
            blendMode = BlendMode.DstIn,
        )
    }
}

/** Focus peaking drawn from a low-resolution edge mask (CPU fallback), scaled up to the viewfinder. */
@Composable
fun PeakingMask(mask: androidx.compose.ui.graphics.ImageBitmap?, modifier: Modifier = Modifier) {
    val m = mask ?: return
    Canvas(modifier.fillMaxSize()) {
        drawImage(
            m,
            dstSize = androidx.compose.ui.unit.IntSize(size.width.toInt(), size.height.toInt()),
            filterQuality = androidx.compose.ui.graphics.FilterQuality.Low,
        )
    }
}

/** "● 01:23" while recording. The dot breathes (steady with reduced motion); the time ticks each second. */
@Composable
fun RecordingBadge(clock: RecordingClock, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    val elapsed by produceState(0L, clock) {
        while (true) {
            value = (SystemClock.uptimeMillis() - clock.startedAt) / 1000L
            delay(250)
        }
    }
    val pulse = rememberInfiniteTransition(label = "rec")
    val breathing by pulse.animateFloat(
        initialValue = 1f, targetValue = 0.35f,
        animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
        label = "recDot",
    )
    val time = Format.duration(elapsed)
    val description = stringResource(R.string.cd_recording, time)
    Row(
        modifier
            .glass(ProShapes.Pill, LocalGlass.current, carriesText = true)
            .padding(horizontal = 14.dp, vertical = 6.dp)
            .semantics(mergeDescendants = true) { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(8.dp)
                .graphicsLayer { alpha = if (motion.enabled) breathing else 1f }
                .background(ProColors.Signal, CircleShape),
        )
        Spacer(Modifier.width(8.dp))
        Text(time, style = ProType.Value, color = ProColors.Label)
    }
}

/**
 * Darkens what falls outside [ratio] (shown upright: a 16:9 frame is 9 wide for 16 high), for when
 * the viewfinder stream cannot have the shape of the photo or video.
 */
@Composable
fun FrameMask(ratio: com.procam.camera.AspectRatio, modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxSize()) {
        val target = ratio.h.toFloat() / ratio.w
        val w: Float
        val h: Float
        if (size.width / size.height > target) {
            h = size.height
            w = h * target
        } else {
            w = size.width
            h = w / target
        }
        val left = (size.width - w) / 2f
        val top = (size.height - h) / 2f
        val shade = Color.Black.copy(alpha = 0.6f)
        drawRect(shade, Offset.Zero, Size(size.width, top))
        drawRect(shade, Offset(0f, top + h), Size(size.width, size.height - top - h))
        drawRect(shade, Offset(0f, top), Size(left, h))
        drawRect(shade, Offset(left + w, top), Size(size.width - left - w, h))
    }
}
