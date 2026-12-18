package com.procam.ui.theme

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize

/**
 * Motion tokens (motionist). Two families of springs, mass 1:
 * - spatial (position, scale, rotation, size) may overshoot slightly, so it reads as physical;
 * - effects (alpha, colour) are critically damped, so they never flicker.
 * When the system animator scale is 0 ("Remove animations"), every token becomes a snap; functional
 * feedback (the capture blink, haptics) stays.
 */
@Immutable
class Motion(val enabled: Boolean) {
    /** ζ 0.6 / k 800: press squish, popups, chips, small parts (settle ~360 ms). */
    fun <T> fastSpatial(): FiniteAnimationSpec<T> = if (enabled) spring(0.6f, 800f) else snap()
    /** ζ 0.8 / k 380: dials, sheets, rotations, bounds (settle ~435 ms). */
    fun <T> defaultSpatial(): FiniteAnimationSpec<T> = if (enabled) spring(0.8f, 380f) else snap()
    /** ζ 0.8 / k 200: large moves (settle ~600 ms). */
    fun <T> slowSpatial(): FiniteAnimationSpec<T> = if (enabled) spring(0.8f, 200f) else snap()
    /** ζ 1 / k 3800: popup and overlay fades (~150 ms). */
    fun <T> fastEffects(): FiniteAnimationSpec<T> = if (enabled) spring(1f, 3800f) else snap()
    /** ζ 1 / k 1600: content swaps, state colours (~230 ms). */
    fun <T> defaultEffects(): FiniteAnimationSpec<T> = if (enabled) spring(1f, 1600f) else snap()
    /** ζ 1 / k 800: large background opacity (~325 ms). */
    fun <T> slowEffects(): FiniteAnimationSpec<T> = if (enabled) spring(1f, 800f) else snap()
    /** ζ 0.9 / k 700: bars and chrome showing or hiding (~315 ms). */
    fun <T> chrome(): FiniteAnimationSpec<T> = if (enabled) spring(0.9f, 700f) else snap()

    /** Icon swap: in = fade 180 ms + bouncy scale 0.8 -> 1; out = fade 120 ms + scale 0.85. */
    fun iconIn(): EnterTransition = if (!enabled) EnterTransition.None else
        fadeIn(tween(180)) + scaleIn(spring(0.5f, 400f), initialScale = 0.8f)

    fun iconOut(): ExitTransition = if (!enabled) ExitTransition.None else
        fadeOut(tween(120)) + scaleOut(tween(120), targetScale = 0.85f)

    /** Panels that expand in place (dial, Pro bar): size on defaultSpatial, alpha on defaultEffects. */
    fun expandIn(): EnterTransition = if (!enabled) EnterTransition.None else
        expandVertically(defaultSpatial<IntSize>(), expandFrom = Alignment.Bottom) + fadeIn(defaultEffects())

    /** Exits are quicker and quieter than entrances. */
    fun collapseOut(): ExitTransition = if (!enabled) ExitTransition.None else
        shrinkVertically(defaultSpatial<IntSize>(), shrinkTowards = Alignment.Bottom) + fadeOut(fastEffects())

    /** Popups grow from their trigger: alpha fastEffects, scale 0.95 -> 1 fastSpatial. */
    fun popupIn(origin: TransformOrigin): EnterTransition = if (!enabled) EnterTransition.None else
        fadeIn(fastEffects()) + scaleIn(fastSpatial(), initialScale = 0.95f, transformOrigin = origin)

    fun popupOut(origin: TransformOrigin): ExitTransition = if (!enabled) ExitTransition.None else
        fadeOut(fastEffects()) + scaleOut(fastSpatial(), targetScale = 0.95f, transformOrigin = origin)

    fun fadeInEffect(): EnterTransition = if (!enabled) EnterTransition.None else fadeIn(defaultEffects())
    fun fadeOutEffect(): ExitTransition = if (!enabled) ExitTransition.None else fadeOut(fastEffects())

    companion object {
        /** The blink after the shutter is feedback, not decoration: it runs even with motion off. */
        val captureBlink: AnimationSpec<Float> = spring(1f, 800f)
    }
}

val LocalMotion = staticCompositionLocalOf { Motion(enabled = true) }

@Composable
fun ProvideMotion(content: @Composable () -> Unit) {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(animatorsEnabled(context)) }
    DisposableEffect(context) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                enabled = animatorsEnabled(context)
            }
        }
        context.contentResolver.registerContentObserver(
            Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer,
        )
        onDispose { context.contentResolver.unregisterContentObserver(observer) }
    }
    val motion = remember(enabled) { Motion(enabled) }
    CompositionLocalProvider(LocalMotion provides motion, content = content)
}

private fun animatorsEnabled(context: android.content.Context): Boolean =
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
