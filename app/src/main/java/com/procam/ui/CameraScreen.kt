package com.procam.ui

import android.view.OrientationEventListener
import android.widget.Toast
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import com.procam.gallery.GalleryViewModel
import com.procam.gallery.LocalGalleryImages
import com.procam.ui.gallery.GalleryHost
import com.procam.ui.gallery.GalleryRoute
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
import com.procam.ui.components.StabilizationState
import com.procam.ui.components.PhotoFrameState
import com.procam.ui.components.CameraReportDialog
import androidx.compose.animation.scaleIn
import com.procam.ui.components.NightPill
import androidx.compose.animation.core.animateFloatAsState
import com.procam.ui.components.wheelMajors
import com.procam.ui.components.rememberZoomWheelDriver
import com.procam.ui.components.ZoomWheel
import com.procam.ui.components.UpdateSheet
import com.procam.update.UpdateAction
import com.procam.update.UpdateState
import com.procam.update.UpdateUi
import com.procam.update.UpdateViewModel
import com.procam.ui.components.VideoBarState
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
 *   [  ---|---|---|-- dial --|---|---|---  ]   floating over the image, only while a Pro value is set
 *   [         .5   (1x)   2   3            ]   lens pills, floating (hidden under the dial)
 *   [   EV   ISO   SPEED   WB   FOCUS      ]   Pro bar        \
 *   [     PHOTO   PRO   VIDEO   PRO VIDEO  ]                   > on black, below the image
 *   [   [thumb]    ( O )     [flip]        ]                  /
 *
 * The viewfinder fits whole between the top bar and the controls (smaller than the screen width
 * when it must, as a 9:16 video frame does): no permanent control or scrim covers what is recorded.
 * Only the small lens capsule, and the dial while it is in use, float over its bottom edge.
 */
@Composable
fun CameraScreen(vm: CameraViewModel, gallery: GalleryViewModel, updates: UpdateViewModel) {
    val update by updates.ui.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val items by gallery.items.collectAsStateWithLifecycle()
    val stored by gallery.latest.collectAsStateWithLifecycle()
    var route by rememberSaveable(stateSaver = GalleryRoute.Saver) { mutableStateOf(GalleryRoute()) }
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
        val msg = state.message ?: return@LaunchedEffect
        // Errors with a technical cause stay longer, so the cause can be read or reported.
        delay(if (msg.detail != null) 7000 else 2600)
        vm.dismissMessage(msg.id)
    }

    // The camera is released while the gallery covers it, and reopened when it closes.
    LaunchedEffect(route.open) { vm.setSuspended(route.open) }

    // The newer of the instant capture preview and the newest photo on disk.
    val captured = state.thumbnail
    val photo = when {
        captured == null -> stored
        stored == null -> captured
        captured.takenAt >= stored!!.takenAt -> captured
        else -> stored
    }

    CompositionLocalProvider(LocalGalleryImages provides gallery) {
        Box(Modifier.fillMaxSize()) {
            CameraScreenContent(
                state = state,
                readout = readout,
                stats = stats,
                orientation = orientation,
                actions = vm,
                latestPhoto = photo,
                onOpenLastPhoto = { origin ->
                    val first = items?.firstOrNull() ?: return@CameraScreenContent
                    route = GalleryRoute(viewerKey = first.key, originX = origin.pivotFractionX, originY = origin.pivotFractionY)
                },
                viewfinder = { modifier -> Viewfinder(vm, state, readout, stats, modifier) },
                update = update,
                onUpdate = { action ->
                    if (action == UpdateAction.Allow) {
                        runCatching { context.startActivity(updates.permissionIntent()) }
                    } else {
                        updates.on(action)
                    }
                },
            )
            GalleryHost(
                items = items,
                route = route,
                onRoute = { route = it },
                onDelete = { item, consent ->
                    gallery.delete(item, consent) { toast(context, R.string.msg_delete_failed) }
                },
                onRefresh = gallery::refresh,
                onMessage = { toast(context, it) },
            )
        }
    }
}

private fun toast(context: android.content.Context, text: Int) =
    Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

/** The whole camera screen as a function of its state; the viewfinder is a slot. */
@Composable
fun CameraScreenContent(
    state: CameraUiState,
    readout: LiveReadout,
    stats: FrameStats?,
    orientation: Int,
    actions: CameraActions,
    onOpenLastPhoto: (TransformOrigin) -> Unit,
    viewfinder: @Composable (Modifier) -> Unit,
    latestPhoto: Thumbnail? = state.thumbnail,
    initialSettingsOpen: Boolean = false,
    initialFormatMenuOpen: Boolean = false,
    initialStabilizationOpen: Boolean = false,
    initialZoomWheel: Boolean = false,
    update: UpdateUi? = null,
    onUpdate: (UpdateAction) -> Unit = {},
) {
    val motion = LocalMotion.current
    val haptics = rememberHaptics(state.settings.haptics)

    // The zoom wheel spans every camera of this side, as one lens.
    val zoomRange = state.zoomRange
    val wheelMajors = remember(zoomRange, state.lenses) {
        zoomRange?.let { r -> wheelMajors(r, state.lenses.filterNot { it.macro }.map { it.magnification }) }.orEmpty()
    }
    val wheel = rememberZoomWheelDriver(
        state.magnification, zoomRange, wheelMajors, actions::setMagnification,
        haptics = haptics, initiallyVisible = initialZoomWheel,
    )
    val pillsAlpha by animateFloatAsState(if (wheel.visible) 0f else 1f, motion.fastEffects(), label = "pillsAlpha")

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
    var report by remember { mutableStateOf<String?>(null) }
    val models = rememberProModels(state, readout, stats, actions::setManual)
    val active = models.firstOrNull { it.control == state.activeControl && it.interactive }
    var lastActive by remember { mutableStateOf<ProModel?>(null) }
    if (active != null) lastActive = active

    CompositionLocalProvider(LocalHaptics provides haptics) {
        var rootSize by remember { mutableStateOf(IntSize(1, 1)) }
        var thumbBounds by remember { mutableStateOf(Rect.Zero) }
        Box(Modifier.fillMaxSize().background(ProColors.Black).onSizeChanged { rootSize = it }) {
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
                    video = if (state.mode.video) {
                        VideoBarState(
                            active = state.activeVideo,
                            support = state.videoSupport,
                            slowMotion = state.slowMotionSupport,
                            highSpeedInVideoMode = state.mode.pro && !state.settings.gyroflow && state.info?.highSpeedRanges?.isNotEmpty() == true,
                        )
                    } else null,
                    // The session type is ProCam's to choose again from what is asked.
                    onVideo = { spec -> actions.updateSettings { it.copy(video = spec.copy(highSpeedFps = 0)) } },
                    stabilization = stabilizationState(state, readout),
                    photo = if (state.mode.video) null else PhotoFrameState(
                        ratio = state.photoRatio,
                        ratios = state.info?.photoRatios.orEmpty(),
                        jpegSize = state.photoSize,
                        rawSize = state.info?.rawSize?.takeIf { state.info.supportsRaw },
                    ),
                    onPhotoRatio = { r -> actions.updateSettings { it.copy(photoRatio = r) } },
                    night = if (state.mode == CaptureMode.PHOTO) state.settings.night else null,
                    onNight = actions::toggleNight,
                    onStabilization = { st ->
                        // Filming for Gyroflow the EIS switch shows "off" without being the user's choice: keep theirs.
                        actions.updateSettings { it.copy(ois = st.ois ?: it.ois, eis = if (st.gyroflow) it.eis else st.eis ?: it.eis) }
                    },
                    locked = state.recording != null,
                    initialStabilizationOpen = initialStabilizationOpen,
                    settingsBadge = update?.state is UpdateState.Available,
                    modifier = Modifier.statusBarsPadding(),
                )
                val pro = state.mode.pro
                val recording = state.recording != null
                // 3:4 for stills, 9:16 for video. The viewfinder fits whole in the space between the
                // top bar and the controls: nothing permanent covers the frame being recorded.
                val ratio = state.previewSize?.let { it.height.toFloat() / it.width } ?: 0.75f
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                    viewfinder(Modifier.aspectRatio(ratio))
                    // Night burst: hold still while the frames come in, then the merge.
                    var lastNight by remember { mutableStateOf(NightProgress(0, 1)) }
                    state.night?.let { lastNight = it }
                    // The plain overload: this Box sits in a Column, whose scoped one would win.
                    androidx.compose.animation.AnimatedVisibility(
                        visible = state.night != null,
                        enter = motion.fadeInEffect() + scaleIn(motion.fastSpatial(), initialScale = 0.95f),
                        exit = motion.fadeOutEffect(),
                        modifier = Modifier.align(Alignment.Center),
                    ) {
                        NightPill(state.night ?: lastNight)
                    }
                    // Floating over the bottom of the image: the lens buttons on their own small
                    // capsule, or the dial while a Pro value is being set (scrim only behind it).
                    Column(
                        Modifier.align(Alignment.BottomCenter).widthIn(max = 600.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        AnimatedVisibility(pro && active != null, enter = motion.expandIn(), exit = motion.collapseOut()) {
                            lastActive?.let {
                                ProDialPanel(
                                    it,
                                    Modifier
                                        .background(Brush.verticalGradient(0f to Color.Transparent, 0.35f to ProColors.Black.copy(alpha = 0.6f)))
                                        .padding(top = 12.dp, bottom = 4.dp),
                                )
                            }
                        }
                        AnimatedVisibility(!(pro && active != null), enter = motion.expandIn(), exit = motion.collapseOut()) {
                            Box(contentAlignment = Alignment.BottomCenter) {
                                if (zoomRange != null) {
                                    ZoomWheel(wheel, state.magnification, zoomRange, wheelMajors, state.focal35AtOne)
                                }
                                LensPills(
                                    lenses = state.lenses,
                                    magnification = state.magnification,
                                    cameraId = state.cameraId,
                                    onSelect = actions::selectLens,
                                    modifier = Modifier.padding(bottom = 10.dp).graphicsLayer { alpha = pillsAlpha },
                                    wheel = wheel.takeIf { zoomRange != null },
                                )
                            }
                        }
                    }
                }

                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(ProColors.Black)
                        .navigationBarsPadding()
                        .padding(top = 4.dp, bottom = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Column(Modifier.widthIn(max = 600.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        AnimatedVisibility(pro, enter = motion.expandIn(), exit = motion.collapseOut()) {
                            ProBar(models, state.activeControl, actions::setActiveControl, Modifier.padding(bottom = 4.dp))
                        }
                        ModeSwitch(state.mode, actions::setMode, Modifier.padding(vertical = 6.dp), enabled = !recording)
                        Spacer(Modifier.height(6.dp))
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 28.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ThumbnailButton(
                                thumbnail = latestPhoto,
                                onClick = {
                                    // The viewer grows out of the thumbnail.
                                    val c = thumbBounds.center
                                    onOpenLastPhoto(TransformOrigin(c.x / rootSize.width, c.y / rootSize.height))
                                },
                                modifier = Modifier
                                    .onGloballyPositioned { thumbBounds = it.boundsInRoot() }
                                    .graphicsLayer { rotationZ = iconRotation.value },
                                enabled = !recording,
                            )
                            ShutterButton(
                                capturing = state.capturing,
                                countingDown = state.countdown != null,
                                exposure = state.exposure,
                                onClick = actions::onShutter,
                                video = state.mode.video,
                                recording = recording,
                            )
                            FlipButton(
                                onClick = actions::flipCamera,
                                modifier = Modifier.graphicsLayer { rotationZ = iconRotation.value },
                                enabled = !recording,
                            )
                        }
                    }
                }
            }
        }

        if (settingsOpen) {
            SettingsSheet(
                settings = state.settings,
                onChange = { next -> actions.updateSettings { next } },
                onDismiss = { settingsOpen = false },
                onShowReport = {
                    settingsOpen = false
                    report = actions.cameraReport()
                },
                update = update,
                onUpdate = { action ->
                    // The update panel takes over from the settings.
                    if (action is UpdateAction.Open) settingsOpen = false
                    onUpdate(action)
                },
            )
        }
        val release = update?.sheet
        if (update != null && release != null && state.recording == null) {
            UpdateSheet(
                release = release,
                currentVersion = update.currentVersion,
                state = update.state,
                onInstall = { onUpdate(UpdateAction.Install(release)) },
                onLater = { onUpdate(UpdateAction.Later(release)) },
                onAllow = { onUpdate(UpdateAction.Allow) },
            )
        }
        report?.let { CameraReportDialog(it, onDismiss = { report = null }) }
    }
}

/**
 * The stabilisation switches this mode offers: optical in Pro and video when the lens has it,
 * electronic in the video modes when the camera has it. Null in Photo (always stabilised).
 */
private fun stabilizationState(state: CameraUiState, readout: LiveReadout): StabilizationState? {
    val info = state.info ?: return null
    if (!state.mode.pro && !state.mode.video) return null
    val st = StabilizationState(
        ois = state.settings.oisFor(state.mode, info.hasOisData).takeIf { info.hasOis },
        eis = state.settings.eisFor(state.mode).takeIf { state.mode.video && (info.hasEis || info.hasPreviewStabilization) },
        oisApplied = readout.oisApplied,
        eisApplied = readout.eisApplied,
        eisInViewfinder = info.hasPreviewStabilization,
        gyroflow = state.mode.video && state.settings.gyroflow,
        oisRecorded = info.hasOisData,
    )
    return st.takeIf { it.ois != null || it.eis != null }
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
