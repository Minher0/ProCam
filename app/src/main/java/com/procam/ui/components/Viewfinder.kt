package com.procam.ui.components

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.SurfaceTexture
import android.os.Build
import android.hardware.camera2.CameraMetadata
import android.view.TextureView
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.createBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.procam.R
import com.procam.camera.AspectRatio
import com.procam.camera.CaptureMode
import com.procam.camera.ExposureCheck
import com.procam.camera.FocusPeaking
import com.procam.camera.FrameAnalyzer
import com.procam.camera.FrameStats
import com.procam.camera.LiveReadout
import com.procam.camera.NormalizedPoint
import com.procam.camera.Stops
import com.procam.camera.ViewfinderShader
import com.procam.ui.CameraUiState
import com.procam.ui.CameraViewModel
import com.procam.ui.theme.Haptic
import com.procam.ui.theme.LocalHaptics
import com.procam.ui.theme.LocalMotion
import com.procam.ui.theme.Motion
import com.procam.ui.theme.ProColors
import com.procam.ui.theme.ProShapes
import com.procam.ui.theme.ProType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ModeNight
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import com.procam.ui.NightProgress
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.material.icons.outlined.BurstMode
import androidx.compose.ui.unit.Dp
import com.procam.ui.theme.GlassVariant
import com.procam.ui.theme.LocalGlass
import com.procam.ui.theme.glass

private enum class Gesture { NONE, LONG, PINCH, SWIPE, EV }

@Composable
fun Viewfinder(
    vm: CameraViewModel,
    state: CameraUiState,
    readout: LiveReadout,
    stats: FrameStats?,
    modifier: Modifier = Modifier,
    topInset: Dp = 0.dp,
) {
    val motion = LocalMotion.current
    val haptics = LocalHaptics.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var texture by remember { mutableStateOf<TextureView?>(null) }
    val current by rememberUpdatedState(state)

    // Small preview copies: thumbnails at capture time.
    DisposableEffect(texture) {
        val tv = texture
        // At the view's own aspect (3:4 for stills, 9:16 for video), so thumbnails are not squashed.
        vm.frameSource = tv?.let {
            {
                if (it.isAvailable && it.width > 0) it.getBitmap(240, (240f * it.height / it.width).roundToInt().coerceAtLeast(1)) else null
            }
        }
        onDispose { vm.frameSource = null }
    }

    // Light meter + histogram: ~7 analyses per second on a 72x96 copy, only while resumed.
    LaunchedEffect(texture) {
        val tv = texture ?: return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val w = 72
            val h = 96
            val bmp = createBitmap(w, h)
            val px = IntArray(w * h)
            while (isActive) {
                delay(140)
                if (!tv.isAvailable || current.switching) continue
                tv.getBitmap(bmp)
                bmp.getPixels(px, 0, w, 0, 0, w, h)
                val result = withContext(Dispatchers.Default) { FrameAnalyzer.analyze(px, w, h) }
                vm.onFrameStats(result)
            }
        }
    }

    // Viewfinder assists: exposure check and focus peaking. Android 13+: one AGSL shader on the
    // preview itself, full resolution, no copy. Older versions, or if the shader fails to compile:
    // masks computed several times a second from small copies of the frame.
    val exposureCheck = state.settings.exposureCheck
    val peaking = state.settings.focusPeaking && state.mode.pro &&
        state.manual.focusDiopters != null && state.info?.manualFocus == true
    val peakingColor = state.settings.peakingColor
    val density = LocalDensity.current
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    val gpuSupported = remember {
        Build.VERSION.SDK_INT >= 33 && runCatching { RuntimeShader(ViewfinderShader.AGSL) }.isSuccess
    }
    val gpuEffect: Any? = remember(gpuSupported, exposureCheck, peaking, peakingColor, viewSize, density) {
        if (Build.VERSION.SDK_INT >= 33 && gpuSupported && (exposureCheck || peaking) && viewSize != IntSize.Zero) {
            runCatching {
                val c = peakingColor.argb
                RuntimeShader(ViewfinderShader.AGSL).apply {
                    setFloatUniform("size", viewSize.width.toFloat(), viewSize.height.toFloat())
                    setFloatUniform("exposure", if (exposureCheck) 1f else 0f)
                    setFloatUniform("stripe", with(density) { 10.dp.toPx() } * 1.4142f)
                    setFloatUniform("peaking", if (peaking) 1f else 0f)
                    setFloatUniform("threshold", FocusPeaking.THRESHOLD)
                    // About one preview pixel: previews are rarely sharper than 1 px per 0.5 dp.
                    setFloatUniform("stepPx", with(density) { 0.5.dp.toPx() }.coerceAtLeast(1f))
                    setFloatUniform(
                        "peakColor",
                        ((c shr 16) and 0xFF) / 255f, ((c shr 8) and 0xFF) / 255f, (c and 0xFF) / 255f, 1f,
                    )
                }.let { RenderEffect.createRuntimeShaderEffect(it, "content") }
            }.getOrNull()
        } else null
    }
    var cpuMask by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(texture, exposureCheck, gpuSupported) {
        val tv = texture ?: return@LaunchedEffect
        if (!exposureCheck || gpuSupported) {
            cpuMask = null
            return@LaunchedEffect
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val w = 135
            val h = 180
            val frame = createBitmap(w, h)
            val px = IntArray(w * h)
            val out = IntArray(w * h)
            while (isActive) {
                if (tv.isAvailable && !current.switching) {
                    tv.getBitmap(frame)
                    frame.getPixels(px, 0, w, 0, 0, w, h)
                    val bmp = withContext(Dispatchers.Default) {
                        ExposureCheck.mask(px, out)
                        createBitmap(w, h).apply { setPixels(out, 0, w, 0, 0, w, h) }.asImageBitmap()
                    }
                    cpuMask = bmp
                }
                delay(120)
            }
        }
    }
    var cpuPeaking by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(texture, peaking, peakingColor, gpuSupported) {
        val tv = texture ?: return@LaunchedEffect
        if (!peaking || gpuSupported) {
            cpuPeaking = null
            return@LaunchedEffect
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val w = 270
            val h = 360
            val frame = createBitmap(w, h)
            val px = IntArray(w * h)
            val luma = IntArray(w * h)
            val out = IntArray(w * h)
            while (isActive) {
                if (tv.isAvailable && !current.switching) {
                    tv.getBitmap(frame)
                    frame.getPixels(px, 0, w, 0, 0, w, h)
                    val bmp = withContext(Dispatchers.Default) {
                        FocusPeaking.mask(px, w, h, peakingColor.argb, out, luma)
                        createBitmap(w, h).apply { setPixels(out, 0, w, 0, 0, w, h) }.asImageBitmap()
                    }
                    cpuPeaking = bmp
                }
                delay(100)
            }
        }
    }

    // Continuity: while the camera reconfigures, hold the last frame, blurred, then dissolve it.
    var frozen by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(state.switching) {
        if (state.switching) {
            texture?.takeIf { it.isAvailable }?.getBitmap(180, 240)?.let { frozen = it.asImageBitmap() }
        }
    }

    // Capture blink: functional feedback, so it runs even with animations off.
    val blink = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        vm.shutterEvents.collect {
            blink.snapTo(0.85f)
            blink.animateTo(0f, Motion.captureBlink)
        }
    }

    val viewfinderDescription = stringResource(R.string.cd_viewfinder)
    Box(
        modifier
            .clipToBounds()
            .background(ProColors.Black)
            .semantics { contentDescription = viewfinderDescription }
            .pointerInput(Unit) {
                val tracker = VelocityTracker()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    tracker.resetTracking()
                    tracker.addPointerInputChange(down)
                    var gesture = Gesture.NONE
                    var pan = Offset.Zero
                    var pinchStart = current.magnification
                    var pinchFactor = 1f
                    val evStops = current.info?.let { Stops.ev(it.evRange, it.evStep) }.orEmpty()
                    val evStart = Stops.nearestInt(evStops.ifEmpty { listOf(0) }, current.photoEv)
                    var evIndex = evStart
                    val longPressAt = down.uptimeMillis + viewConfiguration.longPressTimeoutMillis
                    while (true) {
                        val wait = if (gesture == Gesture.NONE) longPressAt - currentEvent.changes.first().uptimeMillis else Long.MAX_VALUE
                        val event = if (gesture == Gesture.NONE) withTimeoutOrNull(wait.coerceAtLeast(1)) { awaitPointerEvent() } else awaitPointerEvent()
                        if (event == null) {
                            gesture = Gesture.LONG
                            haptics.perform(Haptic.LONG_PRESS)
                            vm.onLockFocus(normalize(down.position, size.width, size.height))
                            continue
                        }
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) {
                            when (gesture) {
                                // A child (the lock badge) may have handled this tap already.
                                Gesture.NONE -> if (event.changes.none { it.isConsumed }) {
                                    val p = normalize(down.position, size.width, size.height)
                                    vm.onTapFocus(p)
                                    // Framing: the touched subject is the one to frame.
                                    if (current.framing != null) vm.onFramingTouch(p)
                                }
                                Gesture.SWIPE -> {
                                    val vx = tracker.calculateVelocity().x
                                    if ((abs(pan.x) > 56.dp.toPx() || abs(vx) > 500f) && current.recording == null) {
                                        // Swipe left for the next mode, right for the previous one.
                                        val modes = CaptureMode.entries
                                        val i = current.mode.ordinal + if (pan.x < 0) 1 else -1
                                        val next = modes[i.coerceIn(0, modes.lastIndex)]
                                        if (next != current.mode) {
                                            haptics.perform(Haptic.SEGMENT_TICK)
                                            vm.setMode(next)
                                        }
                                    }
                                }
                                else -> Unit
                            }
                            break
                        }
                        event.changes.forEach { tracker.addPointerInputChange(it) }
                        if (pressed.size >= 2 && gesture != Gesture.LONG) {
                            if (gesture != Gesture.PINCH) {
                                gesture = Gesture.PINCH
                                pinchStart = current.magnification
                                pinchFactor = 1f
                            }
                            pinchFactor *= event.calculateZoom()
                            // Past either end the pinch stops counting, so pinching back responds at once.
                            current.zoomRange?.let { r -> pinchFactor = pinchFactor.coerceIn(r.start / pinchStart, r.endInclusive / pinchStart) }
                            vm.setMagnification(pinchStart * pinchFactor)
                            event.changes.forEach { it.consume() }
                            continue
                        }
                        pan += event.calculatePan()
                        if (gesture == Gesture.NONE && pan.getDistance() > viewConfiguration.touchSlop) {
                            gesture = when {
                                abs(pan.x) > abs(pan.y) -> Gesture.SWIPE
                                !current.mode.pro && current.focusPoint != null && evStops.isNotEmpty() -> Gesture.EV
                                else -> Gesture.SWIPE
                            }
                        }
                        if (gesture == Gesture.EV) {
                            val next = (evStart + (-pan.y / 16.dp.toPx()).roundToInt()).coerceIn(0, evStops.lastIndex)
                            if (next != evIndex) {
                                evIndex = next
                                haptics.perform(Haptic.SEGMENT_TICK)
                                vm.setPhotoEv(evStops[next])
                            }
                        }
                        if (gesture != Gesture.NONE) event.changes.forEach { it.consume() }
                    }
                }
            },
    ) {
        AndroidView(
            factory = { ctx ->
                TextureView(ctx).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) = vm.onSurfaceAvailable(st)
                        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit
                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                            vm.onSurfaceDestroyed()
                            return true
                        }

                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                    }
                    texture = this
                }
            },
            update = { tv ->
                if (Build.VERSION.SDK_INT >= 31) tv.setRenderEffect(gpuEffect as? RenderEffect)
            },
            modifier = Modifier.fillMaxSize().onSizeChanged { viewSize = it },
        )
        if (exposureCheck && !gpuSupported) ExposureMask(cpuMask)
        if (peaking && !gpuSupported) PeakingMask(cpuPeaking)

        AnimatedVisibility(
            visible = state.switching && frozen != null,
            enter = EnterTransition.None,
            exit = fadeOut(motion.slowEffects()),
        ) {
            frozen?.let {
                Image(
                    it, contentDescription = null, contentScale = ContentScale.FillBounds,
                    modifier = Modifier.fillMaxSize().blur(24.dp).graphicsLayer { alpha = 0.9f },
                )
            }
        }

        // When the camera has no viewfinder size in the shape being recorded, show that shape.
        val previewShape = state.previewSize?.let { AspectRatio.of(it.width, it.height) }
        if (previewShape != state.frameRatio) FrameMask(state.frameRatio)
        if (state.settings.grid) GridOverlay()
        if (state.settings.level) LevelOverlay()

        state.focusPoint?.let { p ->
            val evFraction = if (!state.mode.pro) {
                val info = state.info
                if (info != null && info.evRange.upper > 0) state.photoEv.toFloat() / info.evRange.upper else null
            } else null
            FocusReticle(
                x = p.x, y = p.y,
                eventId = state.focusEventId,
                focused = readout.afState == CameraMetadata.CONTROL_AF_STATE_FOCUSED_LOCKED,
                locked = state.aeAfLocked,
                evFraction = evFraction,
            )
        }

        // Top of the viewfinder, below the floating top bar: AE/AF lock badge, transient messages.
        Column(
            Modifier.fillMaxSize().padding(top = topInset).padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Recording: red dot and running time, the first thing to check while filming.
            AnimatedVisibility(state.recording != null, enter = motion.fadeInEffect(), exit = motion.fadeOutEffect()) {
                var last by remember { mutableStateOf(state.recording) }
                state.recording?.let { last = it }
                last?.let { RecordingBadge(it, Modifier.padding(bottom = 8.dp)) }
            }
            // Burst: how many photos so far, on a glass capsule (the finger hides the shutter).
            AnimatedVisibility(
                state.burst != null,
                enter = motion.fadeInEffect() + scaleIn(motion.fastSpatial(), initialScale = 0.9f),
                exit = motion.fadeOutEffect(),
            ) {
                var last by remember { mutableIntStateOf(0) }
                state.burst?.let { last = it }
                BurstBadge(last, Modifier.padding(bottom = 8.dp))
            }
            AnimatedVisibility(state.aeAfLocked, enter = motion.popupIn(androidx.compose.ui.graphics.TransformOrigin.Center), exit = motion.fadeOutEffect()) {
                Box(
                    Modifier
                        .background(ProColors.Accent, ProShapes.Pill)
                        .clickable { vm.clearFocusLock() }
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                ) {
                    Text(stringResource(R.string.ae_af_lock), style = ProType.Caption, color = ProColors.Black)
                }
            }
            AnimatedContent(
                targetState = state.message,
                contentKey = { it?.id },
                transitionSpec = {
                    (fadeIn(motion.defaultEffects()) + slideInVertically(motion.defaultSpatial()) { -it / 2 }) togetherWith
                        fadeOut(motion.fastEffects())
                },
                label = "message",
            ) { msg ->
                if (msg != null) {
                    Column(
                        Modifier
                            .padding(top = 8.dp)
                            .glass(ProShapes.Card, LocalGlass.current, GlassVariant.Regular)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(stringResource(msg.text, *msg.args.toTypedArray()), style = ProType.Footnote, color = ProColors.Label, textAlign = TextAlign.Center)
                        msg.detail?.let {
                            Text(it, style = ProType.Caption, color = ProColors.Label2, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
        }
        AnimatedVisibility(
            visible = state.mode.pro && state.settings.histogram,
            enter = motion.fadeInEffect(),
            exit = motion.fadeOutEffect(),
            modifier = Modifier.align(Alignment.TopStart).padding(top = topInset).padding(12.dp),
        ) {
            Histogram(stats)
        }

        AnimatedContent(
            targetState = state.countdown,
            transitionSpec = {
                (fadeIn(motion.fastEffects()) + scaleIn(motion.fastSpatial(), initialScale = 1.3f)) togetherWith
                    fadeOut(motion.fastEffects())
            },
            modifier = Modifier.align(Alignment.Center),
            label = "countdown",
        ) { n ->
            if (n != null) Text(n.toString(), style = ProType.Countdown, color = ProColors.Label)
        }

        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = blink.value }
                .background(ProColors.Black),
        )
    }
}

/** The burst's count. Each new photo makes the number pop (fastSpatial), the tick's twin. */
@Composable
fun BurstBadge(count: Int, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    val pop = remember { Animatable(1f) }
    LaunchedEffect(count) {
        if (count > 0 && motion.enabled) {
            pop.snapTo(1.18f)
            pop.animateTo(1f, motion.fastSpatial())
        }
    }
    val description = stringResource(R.string.cd_burst_count, count)
    Row(
        modifier
            .glass(ProShapes.Pill, LocalGlass.current, carriesText = true)
            .padding(horizontal = 14.dp, vertical = 6.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = description
                liveRegion = LiveRegionMode.Polite
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.BurstMode, contentDescription = null, tint = ProColors.Accent, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            count.toString(),
            style = ProType.Value,
            color = ProColors.Label,
            modifier = Modifier.graphicsLayer {
                scaleX = pop.value
                scaleY = pop.value
            },
        )
    }
}

/** "Hold still · 3/8" with the burst's progress, then "Merging 8 frames…". */
@Composable
fun NightPill(p: NightProgress) {
    val motion = LocalMotion.current
    // The bar fills twice: with the frames taken (hold still), then with the frames merged.
    val fraction by animateFloatAsState(
        when {
            p.saving -> 1f
            p.merging -> p.merged.toFloat() / p.total.coerceAtLeast(1)
            else -> p.taken.toFloat() / p.total.coerceAtLeast(1)
        },
        motion.defaultSpatial(),
        label = "nightProgress",
    )
    val text = when {
        p.saving -> stringResource(R.string.night_saving)
        p.merging -> stringResource(R.string.night_merging_progress, p.merged, p.total)
        else -> stringResource(R.string.night_hold, p.taken, p.total)
    }
    Column(
        Modifier
            .glass(ProShapes.Card, LocalGlass.current, GlassVariant.Regular)
            .padding(horizontal = 18.dp, vertical = 12.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.ModeNight, contentDescription = null, tint = ProColors.Accent, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(text, style = ProType.Footnote, color = ProColors.Label)
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.width(140.dp).height(3.dp).clip(ProShapes.Pill).background(ProColors.Fill)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).clip(ProShapes.Pill).background(ProColors.Accent))
        }
    }
}

private fun normalize(p: Offset, w: Int, h: Int) =
    NormalizedPoint((p.x / w).coerceIn(0f, 1f), (p.y / h).coerceIn(0f, 1f))
