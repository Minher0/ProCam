package com.procam.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.view.OrientationEventListener
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.procam.R
import com.procam.camera.CaptureMode
import com.procam.camera.FrameStats
import com.procam.camera.LiveReadout
import com.procam.camera.Geometry
import com.procam.ui.components.FlipButton
import com.procam.ui.components.LensPills
import com.procam.ui.components.ModeSwitch
import com.procam.ui.components.ProBar
import com.procam.ui.components.ProDialPanel
import com.procam.ui.components.ProModel
import com.procam.ui.components.SettingsSheet
import com.procam.ui.components.ShutterButton
import com.procam.ui.components.ThumbnailButton
import com.procam.ui.components.TopBar
import com.procam.ui.components.Viewfinder
import com.procam.ui.components.rememberProModels
import com.procam.ui.theme.LocalHaptics
import com.procam.ui.theme.LocalMotion
import com.procam.ui.theme.ProColors
import com.procam.ui.theme.rememberHaptics
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/**
 * Layout (portrait, compact width):
 *
 *   [ flash  timer   RAW + JPEG   settings ]   top bar, on black
 *   [                                      ]
 *   [        viewfinder 3:4                ]   grid, level, focus, histogram
 *   [                                      ]
 *   [  ---|---|---|-- dial --|---|---|---  ]   only while a Pro value is selected
 *   [         .5   (1x)   2   3            ]   lens pills (hidden under the dial)
 *   [   EV   ISO   SPEED   WB   FOCUS      ]   Pro bar
 *   [            PHOTO   PRO               ]
 *   [   [thumb]    ( O )     [flip]        ]
 *
 * Controls live on black outside the image wherever the screen allows; where the bottom panel
 * overlaps the image, a gradient scrim keeps them legible.
 */
@Composable
fun CameraScreen(vm: CameraViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val readout by vm.readout.collectAsStateWithLifecycle()
    val stats by vm.stats.collectAsStateWithLifecycle()
    val orientation by vm.orientation.collectAsStateWithLifecycle()
    val motion = LocalMotion.current
    val context = LocalContext.current

    OrientationEffect(vm::onDeviceOrientation)

    // Lens buttons ask for an animated zoom; the latest request wins and starts from the current value.
    LaunchedEffect(vm) {
        vm.zoomRequests.collectLatest { req ->
            animate(vm.state.value.zoom, req.target, animationSpec = motion.defaultSpatial()) { v, _ -> vm.setZoom(v) }
        }
    }

    LaunchedEffect(state.message?.id) {
        val id = state.message?.id ?: return@LaunchedEffect
        delay(2600)
        vm.dismissMessage(id)
    }

    CameraScreenContent(
        state = state,
        readout = readout,
        stats = stats,
        orientation = orientation,
        actions = vm,
        onOpenLastPhoto = {
            val uri = state.lastUri ?: return@CameraScreenContent
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, context.contentResolver.getType(uri) ?: "image/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            try {
                context.startActivity(intent)
            } catch (e: ActivityNotFoundException) {
                vm.notify(R.string.msg_no_gallery)
            }
        },
        viewfinder = { modifier -> Viewfinder(vm, state, readout, stats, modifier) },
    )
}

/** The whole camera screen as a function of its state; the viewfinder is a slot. */
@Composable
fun CameraScreenContent(
    state: CameraUiState,
    readout: LiveReadout,
    stats: FrameStats?,
    orientation: Int,
    actions: CameraActions,
    onOpenLastPhoto: () -> Unit,
    viewfinder: @Composable (Modifier) -> Unit,
    initialSettingsOpen: Boolean = false,
    initialFormatMenuOpen: Boolean = false,
) {
    val motion = LocalMotion.current
    val haptics = rememberHaptics(state.settings.haptics)

    // Icons counter-rotate with the phone, along the shortest path.
    val iconRotation = remember { Animatable(-orientation.toFloat()) }
    LaunchedEffect(orientation) {
        var target = -orientation.toFloat()
        val now = iconRotation.value
        while (target - now > 180f) target -= 360f
        while (target - now < -180f) target += 360f
        iconRotation.animateTo(target, motion.defaultSpatial())
    }

    var settingsOpen by remember { mutableStateOf(initialSettingsOpen) }
    val models = rememberProModels(state, readout, stats, actions::setManual)
    val active = models.firstOrNull { it.control == state.activeControl && it.interactive }
    var lastActive by remember { mutableStateOf<ProModel?>(null) }
    if (active != null) lastActive = active

    CompositionLocalProvider(LocalHaptics provides haptics) {
        Box(Modifier.fillMaxSize().background(ProColors.Black)) {
            Column(Modifier.fillMaxSize()) {
                TopBar(
                    flash = state.flash,
                    hasFlash = state.info?.hasFlash == true,
                    timer = state.timer,
                    format = state.format,
                    rawSupported = state.info?.supportsRaw == true,
                    iconRotation = { iconRotation.value },
                    onFlash = actions::cycleFlash,
                    onTimer = actions::cycleTimer,
                    onFormat = actions::setFormat,
                    onSettings = { settingsOpen = true },
                    initialMenuOpen = initialFormatMenuOpen,
                    modifier = Modifier.statusBarsPadding(),
                )
                val ratio = state.info?.previewSize?.let { it.height.toFloat() / it.width } ?: 0.75f
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                    viewfinder(Modifier.aspectRatio(ratio))
                }
            }

            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.2f to ProColors.Black.copy(alpha = 0.55f),
                            0.45f to ProColors.Black,
                        ),
                    )
                    .navigationBarsPadding()
                    .padding(top = 28.dp, bottom = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val pro = state.mode == CaptureMode.PRO
                Column(Modifier.widthIn(max = 600.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    AnimatedVisibility(pro && active != null, enter = motion.expandIn(), exit = motion.collapseOut()) {
                        lastActive?.let { ProDialPanel(it, Modifier.padding(bottom = 4.dp)) }
                    }
                    AnimatedVisibility(!(pro && active != null), enter = motion.expandIn(), exit = motion.collapseOut()) {
                        LensPills(
                            lenses = state.lenses,
                            magnification = state.magnification,
                            onSelect = actions::selectLens,
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                    }
                    AnimatedVisibility(pro, enter = motion.expandIn(), exit = motion.collapseOut()) {
                        ProBar(models, state.activeControl, actions::setActiveControl, Modifier.padding(bottom = 4.dp))
                    }
                    ModeSwitch(state.mode, actions::setMode, Modifier.padding(vertical = 6.dp))
                    Spacer(Modifier.height(6.dp))
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 28.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ThumbnailButton(
                            thumbnail = state.thumbnail,
                            onClick = onOpenLastPhoto,
                            modifier = Modifier.graphicsLayer { rotationZ = iconRotation.value },
                        )
                        ShutterButton(
                            capturing = state.capturing,
                            countingDown = state.countdown != null,
                            exposure = state.exposure,
                            onClick = actions::onShutter,
                        )
                        FlipButton(
                            onClick = actions::flipCamera,
                            modifier = Modifier.graphicsLayer { rotationZ = iconRotation.value },
                        )
                    }
                }
            }
        }

        if (settingsOpen) {
            SettingsSheet(
                settings = state.settings,
                onChange = { next -> actions.updateSettings { next } },
                onDismiss = { settingsOpen = false },
            )
        }
    }
}

@Composable
private fun OrientationEffect(onChange: (Int) -> Unit) {
    val context = LocalContext.current
    val callback by rememberUpdatedState(onChange)
    DisposableEffect(context) {
        var current = 0
        val listener = object : OrientationEventListener(context) {
            override fun onOrientationChanged(degrees: Int) {
                val snapped = Geometry.snapOrientation(degrees, current)
                if (snapped != current) {
                    current = snapped
                    callback(snapped)
                }
            }
        }
        if (listener.canDetectOrientation()) listener.enable()
        onDispose { listener.disable() }
    }
}
