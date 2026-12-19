package com.procam.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.procam.ui.theme.GlassTokens
import com.procam.ui.theme.rememberHeldPress
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.graphicsLayer
import com.procam.ui.theme.Haptic
import com.procam.ui.theme.LocalHaptics
import com.procam.ui.theme.LocalMotion
import com.procam.ui.theme.ProColors
import com.procam.ui.theme.ProType

/** Apple's dark segmented control: a filled track, a raised lighter thumb. */
private val Track = Color(0x3D787880)
private val Thumb = Color(0xFF636366)
private val TrackShape = RoundedCornerShape(10.dp)
/** State layer of a pressed segment: white at 12 %. */
private val PressLayer = Color(0x1FFFFFFF)

/**
 * Segmented choice as Apple draws it: the selected value sits on a raised thumb that slides
 * (fastSpatial) along a filled track; every label stays white, the selected one bolder. Colour is
 * kept for meaning. [options] pairs each value with a label resource; [enabled] greys out the
 * values the camera cannot do right now.
 */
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
    val motion = LocalMotion.current
    val index = options.indexOfFirst { it.first == selected }
    val pos = remember { Animatable(index.coerceAtLeast(0).toFloat()) }
    LaunchedEffect(index) {
        if (index >= 0) pos.animateTo(index.toFloat(), motion.fastSpatial())
    }
    val count = options.size.coerceAtLeast(1)
    // Pressing the selected value squeezes the thumb (fastSpatial), as Apple's control does.
    var pressed by remember { mutableIntStateOf(-1) }
    val squeeze by animateFloatAsState(if (pressed >= 0 && pressed == index) 0.94f else 1f, motion.fastSpatial(), label = "thumbSqueeze")
    Row(
        modifier
            .fillMaxWidth()
            .height(40.dp)
            .clip(TrackShape)
            .drawBehind { drawRoundRect(Track, cornerRadius = CornerRadius(10.dp.toPx())) }
            .padding(2.dp)
            // The thumb is read in the draw phase: no recomposition per animation frame.
            .drawBehind {
                if (index < 0) return@drawBehind
                val w = size.width / count
                val r = CornerRadius(8.dp.toPx())
                val tw = w * squeeze
                val th = size.height * squeeze
                val topLeft = Offset(pos.value * w + (w - tw) / 2f, (size.height - th) / 2f)
                drawRoundRect(Thumb, topLeft, Size(tw, th), r)
                drawRoundRect(GlassTokens.Rim, topLeft, Size(tw, th), r, style = Stroke(GlassTokens.RimWidth.toPx()))
            },
    ) {
        options.forEachIndexed { i, (value, text) ->
            val isSel = value == selected
            val on = enabled(value)
            val interaction = remember { MutableInteractionSource() }
            val held = rememberHeldPress(interaction)
            LaunchedEffect(held) {
                if (held) pressed = i else if (pressed == i) pressed = -1
            }
            // Any other value lights up under the finger and its word shrinks a touch.
            val layer by animateColorAsState(if (held && !isSel) PressLayer else Color.Transparent, motion.defaultEffects(), label = "segmentPress")
            val shrink by animateFloatAsState(if (held) 0.95f else 1f, motion.fastSpatial(), label = "segmentLabel")
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(8.dp))
                    .drawBehind { drawRect(layer) }
                    .clickable(
                        interactionSource = interaction,
                        indication = null,
                        enabled = on,
                        role = Role.Tab,
                    ) {
                        if (!isSel) haptics.perform(Haptic.SEGMENT_TICK)
                        onSelect(value)
                    }
                    .semantics { this.selected = isSel },
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.graphicsLayer { scaleX = shrink; scaleY = shrink }) {
                CompositionLocalProvider(
                    LocalContentColor provides if (on) ProColors.Label else ProColors.Label2.copy(alpha = 0.5f),
                    LocalTextStyle provides ProType.Footnote.copy(fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Medium),
                ) { label(value, text) }
                }
            }
        }
    }
}
