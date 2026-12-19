package com.procam.ui.theme

import android.provider.Settings
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.clipPath
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/**
 * Liquid Glass for ProCam's functional layer: the controls that float over the picture. Never on
 * content (photos, the settings' rows): glass on chrome, never on cards.
 *
 * Two variants, as Apple defines them:
 * - [GlassVariant.Clear]: over the viewfinder and photos, where the image must stay prominent. A
 *   dark dimming veil (Apple's 35% raised to 45%, 50% when the glass carries words, so labels
 *   hold up even over a white sky) and a faint body light.
 * - [GlassVariant.Regular]: menus and popovers, which carry text: nearly opaque elevated charcoal.
 *
 * Both get the rim that makes glass read as glass rather than a flat sticker: a hairline ring,
 * brightest upper-left, faint along the sides, brighter again lower-right (a thick edge catching
 * light). The camera preview is a TextureView the app can't sample, so the glass doesn't blur or
 * bend it; Apple's clear variant is barely blurred anyway.
 *
 * With Android's high-contrast text on, every glass turns opaque (the reduced-transparency answer).
 */
enum class GlassVariant { Clear, Regular }

@Immutable
class GlassTheme(val opaque: Boolean)

val LocalGlass = staticCompositionLocalOf { GlassTheme(opaque = false) }

/** Reads Android's high-contrast text setting once per composition of the theme. */
@Composable
fun rememberGlassTheme(): GlassTheme {
    val context = LocalContext.current
    return remember(context) {
        val highContrast = runCatching {
            Settings.Secure.getInt(context.contentResolver, "high_text_contrast_enabled", 0) == 1
        }.getOrDefault(false)
        GlassTheme(opaque = highContrast)
    }
}

object GlassTokens {
    /**
     * Dimming veil for controls over media: Apple's 35% figure raised to 45%, so white glyphs keep
     * 3.0 to 3.4:1 even over a white sky (35% gives 2.2 to 2.4:1).
     */
    val ClearVeil = Color(0x73000000)
    /** Clear glass that carries words: 50%, white text 3.5 to 4.0:1 over a white backdrop. */
    val ClearVeilText = Color(0x80000000)
    /**
     * An active control: the accent goes on the background, black glyph on top (14.3:1). Accent
     * glyphs on clear glass over a bright scene fall to 2.7:1.
     */
    val ActiveFill = Color(0xFF9FE870)
    val ActiveGlyph = Color(0xFF000000)
    /** Selected item inside a glass group (the current lens): a darker raised thumb. */
    val Thumb = Color(0xD91C1C1E)
    /** Elevated charcoal (#1C1C1E) at 92%: menus stay legible over anything. */
    val RegularFill = Color(0xEB1C1C1E)
    /** High contrast / reduced transparency: no see-through at all. */
    val OpaqueFill = Color(0xFF1C1C1E)
    /** The light a press spreads from the touch point (white, 22 % at its heart). */
    val PressGlow = Color(0x38FFFFFF)

    /** The body's light: a little brighter at the top, as a lens is. */
    val BodyLight = Brush.verticalGradient(0f to Color(0x14FFFFFF), 1f to Color(0x05FFFFFF))

    /** The rim, brightest upper-left, faint along the sides, brighter lower-right. */
    val Rim = Brush.linearGradient(
        0f to Color(0x8CFFFFFF),
        0.45f to Color(0x17FFFFFF),
        1f to Color(0x4DFFFFFF),
    )
    val RimOpaque = Brush.linearGradient(listOf(Color(0x40FFFFFF), Color(0x40FFFFFF)))
    val RimWidth = 0.75.dp
}

/** The glass material on any shape: veil, body light and rim. Clips its content to [shape]. */
fun Modifier.glass(
    shape: Shape,
    theme: GlassTheme,
    variant: GlassVariant = GlassVariant.Clear,
    carriesText: Boolean = false,
): Modifier {
    val fill = when {
        theme.opaque -> GlassTokens.OpaqueFill
        variant == GlassVariant.Regular -> GlassTokens.RegularFill
        carriesText -> GlassTokens.ClearVeilText
        else -> GlassTokens.ClearVeil
    }
    return this
        .clip(shape)
        .background(fill, shape)
        .then(if (theme.opaque) Modifier else Modifier.background(GlassTokens.BodyLight, shape))
        .border(GlassTokens.RimWidth, if (theme.opaque) GlassTokens.RimOpaque else GlassTokens.Rim, shape)
}

/** A glass container: a capsule, a circle or a rounded panel. */
@Composable
fun GlassSurface(
    shape: Shape,
    modifier: Modifier = Modifier,
    variant: GlassVariant = GlassVariant.Clear,
    carriesText: Boolean = false,
    contentAlignment: Alignment = Alignment.Center,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier.glass(shape, LocalGlass.current, variant, carriesText), contentAlignment = contentAlignment, content = content)
}

/**
 * Press state for a glass control, as Apple's interactive glass behaves: under the finger the
 * glass swells a little ([swell], fastSpatial: it springs, it is physical) and lights up from the
 * point touched (fastEffects in, slowEffects out: light never bounces), then settles back on
 * release (defaultSpatial). Apple: without a press state a control "can feel unresponsive".
 *
 * A quick tap lifts the finger before a spring has travelled far, which reads as nothing: the
 * press is held for at least [MIN_PRESS_MS] so every tap shows its full gesture. [haptic], when
 * given, ticks on touch-down (for controls whose click has no haptic of its own).
 *
 * Put it before the control's clip or glass in the modifier chain, so the whole glass swells.
 */
@Composable
fun Modifier.glassPress(
    interaction: MutableInteractionSource,
    shape: Shape,
    enabled: Boolean = true,
    swell: Float = PRESS_SWELL,
    haptic: Haptic? = Haptic.PRESS,
): Modifier {
    val motion = LocalMotion.current
    val haptics = LocalHaptics.current
    val press = remember { Animatable(0f) }
    val glow = remember { Animatable(0f) }
    var origin by remember { mutableStateOf(Offset.Unspecified) }
    val on by rememberUpdatedState(enabled)
    LaunchedEffect(interaction) {
        coroutineScope {
            var downAt = 0L
            var lift: Job? = null
            interaction.interactions.collect { i ->
                when (i) {
                    is PressInteraction.Press -> if (on) {
                        lift?.cancel()
                        downAt = SystemClock.uptimeMillis()
                        origin = i.pressPosition
                        haptic?.let(haptics::perform)
                        launch { press.animateTo(1f, motion.fastSpatial()) }
                        launch { glow.animateTo(1f, motion.fastEffects()) }
                    }
                    is PressInteraction.Release, is PressInteraction.Cancel -> {
                        lift = launch {
                            val held = SystemClock.uptimeMillis() - downAt
                            if (motion.enabled && held < MIN_PRESS_MS) delay(MIN_PRESS_MS - held)
                            launch { press.animateTo(0f, motion.defaultSpatial()) }
                            glow.animateTo(0f, motion.slowEffects())
                        }
                    }
                }
            }
        }
    }
    return this
        .graphicsLayer {
            val s = 1f + (swell - 1f) * press.value
            scaleX = s
            scaleY = s
        }
        .drawWithContent {
            drawContent()
            val g = glow.value
            if (g <= 0f) return@drawWithContent
            val center = if (origin.isSpecified) origin else Offset(size.width / 2f, size.height / 2f)
            val path = Path().apply { addOutline(shape.createOutline(size, layoutDirection, this@drawWithContent)) }
            clipPath(path) {
                drawRect(
                    Brush.radialGradient(
                        0f to GlassTokens.PressGlow.copy(alpha = GlassTokens.PressGlow.alpha * g),
                        1f to Color.Transparent,
                        center = center,
                        radius = size.maxDimension * 0.9f,
                    ),
                )
            }
        }
}

/** Interactive glass grows under the finger (Apple's controls swell; they don't sink). */
const val PRESS_SWELL = 1.08f
/** A tap shows its whole press: the swell and the light hold at least this long. */
const val MIN_PRESS_MS = 110L

/**
 * Pressed, as the eye should see it: true while the finger is down, and for at least
 * [MIN_PRESS_MS] after a quick tap, so a squish or a state layer always shows in full.
 */
@Composable
fun rememberHeldPress(interaction: MutableInteractionSource): Boolean {
    val motion = LocalMotion.current
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(interaction) {
        coroutineScope {
            var downAt = 0L
            var lift: Job? = null
            interaction.interactions.collect { i ->
                when (i) {
                    is PressInteraction.Press -> {
                        lift?.cancel()
                        downAt = SystemClock.uptimeMillis()
                        shown = true
                    }
                    is PressInteraction.Release, is PressInteraction.Cancel -> lift = launch {
                        val held = SystemClock.uptimeMillis() - downAt
                        if (motion.enabled && held < MIN_PRESS_MS) delay(MIN_PRESS_MS - held)
                        shown = false
                    }
                }
            }
        }
    }
    return shown
}
