package com.procam.ui

import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.util.Range
import android.util.Size
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.procam.camera.CameraInfo
import com.procam.camera.CaptureFormat
import com.procam.camera.CaptureMode
import com.procam.camera.FrameAnalyzer
import com.procam.camera.Framing
import com.procam.R
import com.procam.camera.FrameStats
import com.procam.camera.LensOption
import com.procam.camera.ZoomCamera
import com.procam.camera.LiveReadout
import com.procam.camera.NormalizedPoint
import com.procam.camera.ProControl
import com.procam.camera.VideoCodec
import com.procam.camera.VideoSize
import com.procam.camera.AspectRatio
import com.procam.camera.VideoResolution
import com.procam.camera.VideoSpec
import com.procam.ui.components.RecordingBadge
import com.procam.gallery.GalleryImages
import com.procam.gallery.GalleryItem
import com.procam.gallery.LocalGalleryImages
import com.procam.gallery.PhotoInfo
import com.procam.ui.components.FocusReticle
import com.procam.ui.gallery.GalleryGrid
import com.procam.ui.gallery.PhotoViewer
import com.procam.ui.components.GridOverlay
import com.procam.ui.components.Histogram
import com.procam.ui.components.PermissionScreen
import com.procam.ui.theme.ProCamTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.sin

/**
 * Renders the real screen composables with a painted stand-in for the camera feed, so the design
 * can be reviewed without a device. Images land in app/screenshots/.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
@OptIn(ExperimentalRoborazziApi::class)
class ScreenshotTest {

    @get:Rule val compose = createComposeRule()

    private val info = CameraInfo(
        id = "0", isFront = false, sensorOrientation = 90,
        activeArray = Rect(0, 0, 4032, 3024), jpegSize = Size(4032, 3024),
        jpegSizes = listOf(Size(4032, 3024), Size(4032, 2268), Size(3024, 3024), Size(1920, 1080)),
        rawSize = Size(4032, 3024),
        previewSize = Size(1440, 1080),
        previewSizes = listOf(Size(1920, 1080), Size(1440, 1080), Size(1080, 1080), Size(1280, 720)),
        supportsRaw = true, manualSensor = true, manualPostProcessing = true,
        isoRange = Range(50, 6400), exposureRange = Range(10_000L, 30_000_000_000L),
        minFocusDiopters = 10f, focusCalibrated = true, hasContinuousAf = true,
        evRange = Range(-12, 12), evStep = 1f / 6f, hasFlash = true,
        zoomMin = 0.5f, zoomMax = 10f, usesZoomRatio = true, equivalentFocal = 24f,
        physicalEquivalentFocals = listOf(13f, 24f, 72f), hasOis = true,
        hasEis = true,
        hasPreviewStabilization = false,
        videoMaxFps = mapOf(
            VideoSize(AspectRatio.R16_9, VideoResolution.HD) to 60, VideoSize(AspectRatio.R16_9, VideoResolution.FHD) to 60,
            VideoSize(AspectRatio.R16_9, VideoResolution.UHD) to 30, VideoSize(AspectRatio.R4_3, VideoResolution.FHD) to 30,
        ),
        highSpeedRanges = mapOf(
            VideoSize(AspectRatio.R16_9, VideoResolution.FHD) to listOf(30 to 120, 120 to 120),
            VideoSize(AspectRatio.R16_9, VideoResolution.HD) to listOf(30 to 120, 120 to 120, 30 to 240, 240 to 240),
        ),
        aeFpsRanges = listOf(Range(15, 30), Range(30, 30), Range(60, 60)),
        hasContinuousVideoAf = true,
        maxAfRegions = 1, maxAeRegions = 1, lensShadingMapAvailable = true,
    )

    /** What a typical phone records: 4K up to 30 fps, H.265 everywhere except 720p60 in H.264 only. */
    private val videoSupport: Map<VideoSize, Map<Int, Set<VideoCodec>>> = run {
        val all = VideoCodec.entries.toSet()
        mapOf(
            VideoSize(AspectRatio.R16_9, VideoResolution.HD) to mapOf(24 to all, 25 to all, 30 to all, 60 to setOf(VideoCodec.H264)),
            VideoSize(AspectRatio.R16_9, VideoResolution.FHD) to mapOf(24 to all, 25 to all, 30 to all, 60 to all),
            VideoSize(AspectRatio.R16_9, VideoResolution.UHD) to mapOf(24 to all, 25 to all, 30 to all),
            VideoSize(AspectRatio.R4_3, VideoResolution.FHD) to mapOf(24 to all, 25 to all, 30 to all),
        )
    }

    private val slowSupport: Map<VideoSize, Map<Int, Set<VideoCodec>>> = mapOf(
        VideoSize(AspectRatio.R16_9, VideoResolution.FHD) to mapOf(120 to VideoCodec.entries.toSet()),
        VideoSize(AspectRatio.R16_9, VideoResolution.HD) to mapOf(120 to VideoCodec.entries.toSet(), 240 to VideoCodec.entries.toSet()),
    )

    private fun videoState(mode: CaptureMode, spec: VideoSpec = VideoSpec(VideoResolution.UHD, 30, VideoCodec.HEVC)) =
        baseState(mode, CaptureFormat.RAW_JPEG).copy(
            settings = AppSettings(mode = mode, format = CaptureFormat.RAW_JPEG, video = spec),
            activeVideo = spec,
            videoSupport = videoSupport,
            slowMotionSupport = if (mode.pro) emptyMap() else slowSupport,
            thumbnail = thumbnail,
        )

    private val lenses = listOf(
        LensOption("0", 0.5f, 0.5f), LensOption("0", 1f, 1f), LensOption("0", 2f, 2f), LensOption("0", 3f, 3f),
    )

    private val readout = LiveReadout(iso = 320, exposureNs = 8_333_333L, focusDiopters = 0.8f, estimatedKelvin = 5600, afState = 4)

    private val stats: FrameStats = run {
        val w = 72
        val h = 96
        val px = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            val sky = y < h * 0.55
            val r = if (sky) (120 + 100 * y / h) else (40 + 30 * sin(x * 0.4).toInt() + 20)
            val g = if (sky) (110 + 60 * y / h) else (50 + 25 * sin(x * 0.3 + y).toInt() + 20)
            val b = if (sky) (170 - 60 * y / h) else (45 + 10 * sin(y * 0.2).toInt())
            (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
        }
        FrameAnalyzer.analyze(px, w, h)
    }

    private val thumbnail: Thumbnail = run {
        val bmp = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        c.drawColor(0xFF2B3A55.toInt())
        c.drawCircle(80f, 60f, 22f, android.graphics.Paint().apply { color = 0xFFFFC27A.toInt() })
        c.drawRect(0f, 100f, 120f, 160f, android.graphics.Paint().apply { color = 0xFF1B2416.toInt() })
        Thumbnail(bmp, 0, takenAt = 0L, id = 1)
    }

    private object NoActions : CameraActions {
        override fun startBurst() = Unit
        override fun stopBurst() = Unit
        override fun cycleFlash() = Unit
        override fun cycleTimer() = Unit
        override fun setFormat(format: CaptureFormat) = Unit
        override fun setMode(mode: CaptureMode) = Unit
        override fun setActiveControl(control: ProControl?) = Unit
        override fun setManual(transform: (ManualValues) -> ManualValues) = Unit
        override fun selectLens(option: LensOption) = Unit
        override fun onShutter() = Unit
        override fun flipCamera() = Unit
        override fun updateSettings(transform: (AppSettings) -> AppSettings) = Unit
        override fun notify(text: Int) = Unit
        override fun setMagnification(magnification: Float) = Unit
        override fun toggleNight() = Unit
        override fun cameraReport() = ""
        override fun startFraming() = Unit
        override fun reframe() = Unit
        override fun closeFraming() = Unit
    }

    private fun baseState(mode: CaptureMode, format: CaptureFormat) = CameraUiState(
        permissionGranted = true, cameraId = "0", info = info, lenses = lenses, zoom = 1f,
        settings = AppSettings(mode = mode, format = format), switching = false, hasGyro = true,
    )

    /** A dusk landscape painted in place of the camera feed. */
    @Composable
    private fun FakeViewfinder(state: CameraUiState, modifier: Modifier, topInset: Dp = 0.dp) {
        Box(modifier.clipToBounds()) {
            Canvas(Modifier.fillMaxSize()) {
                drawRect(Brush.verticalGradient(0f to Color(0xFF1E2C4F), 0.45f to Color(0xFFB8708A), 0.6f to Color(0xFFF2B27A)))
                drawCircle(Color(0xFFFFE2B0), radius = size.width * 0.07f, center = Offset(size.width * 0.68f, size.height * 0.5f))
                val far = Path().apply {
                    moveTo(0f, size.height * 0.62f)
                    lineTo(size.width * 0.2f, size.height * 0.5f); lineTo(size.width * 0.38f, size.height * 0.58f)
                    lineTo(size.width * 0.55f, size.height * 0.47f); lineTo(size.width * 0.8f, size.height * 0.6f)
                    lineTo(size.width, size.height * 0.53f); lineTo(size.width, size.height); lineTo(0f, size.height); close()
                }
                drawPath(far, Color(0xFF4A3B5C))
                val near = Path().apply {
                    moveTo(0f, size.height * 0.74f)
                    cubicTo(size.width * 0.3f, size.height * 0.66f, size.width * 0.6f, size.height * 0.8f, size.width, size.height * 0.7f)
                    lineTo(size.width, size.height); lineTo(0f, size.height); close()
                }
                drawPath(near, Color(0xFF1C1F24))
            }
            if (state.settings.grid) GridOverlay()
            state.focusPoint?.let { FocusReticle(it.x, it.y, 1, focused = true, locked = false, evFraction = 0f) }
            state.recording?.let { RecordingBadge(it, Modifier.align(Alignment.TopCenter).padding(top = topInset).padding(12.dp)) }
            state.burst?.let { com.procam.ui.components.BurstBadge(it, Modifier.align(Alignment.TopCenter).padding(top = topInset).padding(12.dp)) }
            if (state.mode.pro && state.settings.histogram) {
                Histogram(stats, Modifier.align(Alignment.TopStart).padding(top = topInset).padding(12.dp))
            }
        }
    }

    private fun render(
        state: CameraUiState,
        readout: LiveReadout = this.readout,
        settingsOpen: Boolean = false,
        menuOpen: Boolean = false,
        stabilizationOpen: Boolean = false,
        zoomWheel: Boolean = false,
        framingAim: AimPoint? = null,
    ) {
        compose.setContent {
            ProCamTheme {
                CameraScreenContent(
                    state = state, readout = readout, stats = stats, orientation = 0, actions = NoActions,
                    onOpenLastPhoto = { _ -> }, viewfinder = { m, inset -> FakeViewfinder(state, m, inset) },
                    initialSettingsOpen = settingsOpen, initialFormatMenuOpen = menuOpen,
                    initialStabilizationOpen = stabilizationOpen,
                    initialZoomWheel = zoomWheel,
                    framingAim = framingAim,
                )
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
    }

    @Test fun photoMode() {
        render(baseState(CaptureMode.PHOTO, CaptureFormat.JPEG).copy(focusPoint = NormalizedPoint(0.42f, 0.62f)))
        compose.onRoot().captureRoboImage("screenshots/01_photo.png")
    }

    /** A phone with an ultra-wide and a macro module on separate camera IDs, macro selected. */
    @Test fun macroLens() {
        val lenses = listOf(
            LensOption("2", 1f, 0.6f), LensOption("0", 1f, 1f), LensOption("0", 2f, 2f), LensOption("3", 1f, 1f, macro = true),
        )
        render(baseState(CaptureMode.PHOTO, CaptureFormat.RAW_JPEG).copy(cameraId = "3", lenses = lenses))
        compose.onRoot().captureRoboImage("screenshots/23_macro_lens.png")
    }

    /** Zoom wheel open at 1.2x across an ultra-wide (0.6x) and a main camera (1x to 10x). */
    @Test fun zoomWheel() {
        val lenses = listOf(LensOption("2", 1f, 0.6f), LensOption("0", 1f, 1f), LensOption("0", 2f, 2f), LensOption("3", 1f, 1f, macro = true))
        val cameras = listOf(ZoomCamera("2", 0.6f, 1f, 2f), ZoomCamera("0", 1f, 1f, 10f))
        render(
            baseState(CaptureMode.PHOTO, CaptureFormat.RAW_JPEG).copy(lenses = lenses, zoomCameras = cameras, focal35AtOne = 23f, zoom = 1.2f),
            zoomWheel = true,
        )
        compose.onRoot().captureRoboImage("screenshots/24_zoom_wheel.png")
    }

    /** Night mode on, in the middle of a burst: the moon lit, the flash off, "Hold still · 5/8". */
    @Test fun nightBurst() {
        render(
            baseState(CaptureMode.PHOTO, CaptureFormat.RAW_JPEG).copy(
                settings = AppSettings(mode = CaptureMode.PHOTO, format = CaptureFormat.RAW_JPEG, night = true),
                night = NightProgress(5, 8),
                capturing = true,
            ),
        )
        compose.onRoot().captureRoboImage("screenshots/25_night_burst.png")
    }

    /** A burst under way: 12 photos so far, the count on glass under the top bar. */
    @Test fun burst() {
        render(baseState(CaptureMode.PHOTO, CaptureFormat.RAW_JPEG).copy(burst = 12, capturing = true))
        compose.onRoot().captureRoboImage("screenshots/26_burst.png")
    }

    /** Framing assistant, aiming: the ring in the centre, the point up and to the left of it. */
    @Test fun framingAim() {
        val plan = Framing.Plan(
            subject = Framing.Box(0.18f, 0.42f, 0.42f, 0.6f), target = Framing.Box(0.05f, 0.18f, 0.55f, 0.68f),
            aimX = 0.3f, aimY = 0.43f, zoom = 2f, rule = Framing.Rule.CENTRE,
        )
        render(
            baseState(CaptureMode.PHOTO, CaptureFormat.RAW_JPEG).copy(
                framing = FramingUi(FramingPhase.AIMING, plan, magnification = 2f, reason = R.string.framing_reason_centre_zoom),
            ),
            framingAim = AimPoint(0.3f, 0.43f, aligned = false),
        )
        compose.onRoot().captureRoboImage("screenshots/30_framing_aim.png")
    }

    /** Framing assistant, done: why the framing works, Reframe and close; in French. */
    @Test @Config(qualifiers = "fr-w411dp-h914dp-xxhdpi") fun framingDoneFrench() {
        val plan = Framing.Plan(
            subject = Framing.Box(0.4f, 0.4f, 0.6f, 0.6f), target = Framing.Box(0.25f, 0.25f, 0.75f, 0.75f),
            aimX = 0.5f, aimY = 0.5f, zoom = 2f, rule = Framing.Rule.THIRDS,
        )
        render(
            baseState(CaptureMode.PHOTO, CaptureFormat.RAW_JPEG).copy(
                zoom = 2f,
                framing = FramingUi(FramingPhase.FRAMED, plan, magnification = 2f, reason = R.string.framing_reason_thirds_zoom),
            ),
        )
        compose.onRoot().captureRoboImage("screenshots/31_framing_done_fr.png")
    }

    @Test fun proModeIsoDial() {
        render(
            baseState(CaptureMode.PRO, CaptureFormat.RAW_JPEG).copy(
                manual = ManualValues(iso = 400, whiteBalanceK = 5200),
                activeControl = ProControl.ISO,
                thumbnail = thumbnail,
            ),
        )
        compose.onRoot().captureRoboImage("screenshots/02_pro_iso_dial.png")
    }

    @Test fun proFullManualShutterDial() {
        render(
            baseState(CaptureMode.PRO, CaptureFormat.RAW).copy(
                manual = ManualValues(iso = 100, exposureNs = 4_000_000L, focusDiopters = 0f),
                activeControl = ProControl.SHUTTER,
                thumbnail = thumbnail,
            ),
        )
        compose.onRoot().captureRoboImage("screenshots/03_pro_manual_shutter.png")
    }

    @Test fun proWhiteBalanceDial() {
        render(
            baseState(CaptureMode.PRO, CaptureFormat.RAW_JPEG).copy(
                manual = ManualValues(whiteBalanceK = 3200),
                activeControl = ProControl.WB,
            ),
        )
        compose.onRoot().captureRoboImage("screenshots/04_pro_wb_dial.png")
    }

    @Test fun formatMenu() {
        render(baseState(CaptureMode.PRO, CaptureFormat.RAW_JPEG), menuOpen = true)
        captureScreenRoboImage("screenshots/05_format_menu.png")
    }

    @Test fun settingsSheet() {
        render(baseState(CaptureMode.PHOTO, CaptureFormat.JPEG), settingsOpen = true)
        captureScreenRoboImage("screenshots/06_settings.png")
    }

    @Config(qualifiers = "fr-w411dp-h914dp-xxhdpi")
    @Test fun proModeFrench() {
        render(
            baseState(CaptureMode.PRO, CaptureFormat.RAW_JPEG).copy(
                manual = ManualValues(exposureNs = 16_666_667L, focusDiopters = 2f),
                activeControl = ProControl.FOCUS,
                thumbnail = thumbnail,
            ),
        )
        compose.onRoot().captureRoboImage("screenshots/07_pro_focus_fr.png")
    }

    private val galleryItems = List(14) { i ->
        if (i == 1 || i == 5) {
            GalleryItem(
                key = i.toLong() + 1, name = "PRC_$i", jpeg = null, raw = null,
                dateTaken = 1_765_000_000_000L - i * 3_600_000L,
                video = Uri.parse("content://procam/$i.mp4"), videoBytes = 182_000_000,
                durationMs = if (i == 1) 83_000 else 12_400,
            )
        } else {
            GalleryItem(
                key = i.toLong() + 1, name = "PRC_$i",
                jpeg = Uri.parse("content://procam/$i.jpg"),
                raw = if (i % 3 == 0) Uri.parse("content://procam/$i.dng") else null,
                dateTaken = 1_765_000_000_000L - i * 3_600_000L,
                jpegBytes = 3_400_000, rawBytes = if (i % 3 == 0) 24_100_000 else 0,
            )
        }
    }

    /** A burst of 12 RAW + JPEG frames between the newest photo and the next. */
    private val burstFrames = List(12) { i ->
        GalleryItem(
            key = 100L + i, name = "PRC_20251206_174600_000_BURST%03d".format(i + 1),
            jpeg = Uri.parse("content://procam/b$i.jpg"), raw = Uri.parse("content://procam/b$i.dng"),
            dateTaken = 1_765_000_000_000L - 1_800_000L + i * 120L,
            jpegBytes = 3_400_000, rawBytes = 24_100_000,
        )
    }.reversed()
    private val galleryWithBurst = listOf(galleryItems[0]) + burstFrames + galleryItems.drop(1)
    private val galleryEntries = com.procam.gallery.GalleryEntry.group(galleryWithBurst)

    /** Paints a different dusk scene per photo in place of decoded files. */
    private object FakeImages : GalleryImages {
        private fun paint(key: Long, w: Int, h: Int): Bitmap {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = android.graphics.Canvas(bmp)
            val hue = (key * 47 % 360).toFloat()
            val sky = android.graphics.Color.HSVToColor(floatArrayOf(hue, 0.45f, 0.55f))
            val glow = android.graphics.Color.HSVToColor(floatArrayOf((hue + 30) % 360, 0.5f, 0.95f))
            val p = android.graphics.Paint()
            p.shader = android.graphics.LinearGradient(0f, 0f, 0f, h * 0.7f, sky, glow, android.graphics.Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
            p.shader = null
            p.color = 0xFF1C1F24.toInt()
            c.drawRect(0f, h * (0.62f + (key % 4) * 0.05f), w.toFloat(), h.toFloat(), p)
            p.color = 0xFFFFE2B0.toInt()
            c.drawCircle(w * (0.3f + (key % 5) * 0.1f), h * 0.45f, w * 0.06f, p)
            return bmp
        }
        override fun cachedThumbnail(item: GalleryItem) = paint(item.key, 240, 320)
        override suspend fun thumbnail(item: GalleryItem, sizePx: Int) = paint(item.key, 240, 320)
        override suspend fun full(item: GalleryItem, maxPx: Int) = paint(item.key, 900, 1200)
        override suspend fun info(item: GalleryItem) = PhotoInfo(
            iso = 400, exposureSeconds = 1.0 / 125, aperture = 1.8, focalLength = 6.9, focalLength35 = 24,
            width = 4032, height = 3024, model = "Pixel 9 Pro",
        )
    }

    private fun renderGallery(content: @Composable () -> Unit) {
        compose.setContent {
            ProCamTheme { CompositionLocalProvider(LocalGalleryImages provides FakeImages) { content() } }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
    }

    @Test fun galleryGrid() {
        renderGallery {
            GalleryGrid(galleryEntries, onBack = {}, onOpen = { _, _ -> }, onShare = {}, onDelete = {}, showAccessFooter = true, onRequestAccess = {})
        }
        compose.onRoot().captureRoboImage("screenshots/09_gallery_grid.png")
    }

    /** Selecting: the burst (all its frames) and two photos, the toolbar at the bottom. */
    @Config(qualifiers = "fr-w411dp-h914dp-xxhdpi")
    @Test fun gallerySelection() {
        val picked = setOf(galleryEntries[1].key, galleryEntries[2].key, galleryEntries[4].key)
        renderGallery {
            GalleryGrid(
                galleryEntries, onBack = {}, onOpen = { _, _ -> }, onShare = {}, onDelete = {},
                showAccessFooter = false, onRequestAccess = {}, initialSelection = picked,
            )
        }
        compose.onRoot().captureRoboImage("screenshots/27_gallery_selection_fr.png")
    }

    /** Inside a burst: its frames in shooting order. */
    @Test fun burstGrid() {
        val burst = galleryEntries.first { it.isBurst }
        renderGallery {
            GalleryGrid(
                burst.items.map { com.procam.gallery.GalleryEntry(listOf(it)) }, onBack = {}, onOpen = { _, _ -> },
                onShare = {}, onDelete = {}, showAccessFooter = false, onRequestAccess = {}, burst = burst,
            )
        }
        compose.onRoot().captureRoboImage("screenshots/28_burst_grid.png")
    }

    /** The viewer on a burst: one page, with the chip that opens the burst. */
    @Test fun viewerOnBurst() {
        val burst = galleryEntries.first { it.isBurst }
        renderGallery {
            PhotoViewer(
                items = galleryEntries.map { it.cover }, startKey = burst.key,
                onClose = {}, onShowGrid = {}, onShare = {}, onOpenWith = {}, onDelete = {},
                burstSize = { if (it.key == burst.key) burst.items.size else 1 },
            )
        }
        compose.onRoot().captureRoboImage("screenshots/29_viewer_burst.png")
    }

    @Test fun galleryEmpty() {
        renderGallery { GalleryGrid(emptyList(), onBack = {}, onOpen = { _, _ -> }, onShare = {}, onDelete = {}, showAccessFooter = false, onRequestAccess = {}) }
        compose.onRoot().captureRoboImage("screenshots/10_gallery_empty.png")
    }

    @Test fun photoViewerWithInfo() {
        renderGallery {
            PhotoViewer(
                items = galleryItems, startKey = 1, onClose = {}, onShowGrid = {}, onShare = {},
                onOpenWith = {}, onDelete = {}, initialInfo = true,
            )
        }
        compose.onRoot().captureRoboImage("screenshots/11_viewer_info.png")
    }

    @Config(qualifiers = "fr-w411dp-h914dp-xxhdpi")
    @Test fun photoViewerFrench() {
        renderGallery {
            PhotoViewer(items = galleryItems, startKey = 2, onClose = {}, onShowGrid = {}, onShare = {}, onOpenWith = {}, onDelete = {})
        }
        compose.onRoot().captureRoboImage("screenshots/12_viewer_fr.png")
    }

    /** A scene with a blown-out sun and a crushed foreground, as the camera would deliver it. */
    private fun clippedScene(w: Int, h: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        val p = android.graphics.Paint()
        p.shader = android.graphics.LinearGradient(0f, 0f, 0f, h * 0.6f, 0xFF3A4E7A.toInt(), 0xFFF6C38A.toInt(), android.graphics.Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.shader = null
        p.color = 0xFFFFFFFF.toInt()
        c.drawCircle(w * 0.65f, h * 0.42f, w * 0.12f, p)
        p.color = 0xFFC0392B.toInt()          // a red object: must not look like a warning
        c.drawRect(w * 0.08f, h * 0.48f, w * 0.3f, h * 0.62f, p)
        p.color = 0xFF020202.toInt()
        c.drawRect(0f, h * 0.68f, w.toFloat(), h.toFloat(), p)
        p.color = 0xFF2A2A2E.toInt()
        c.drawRect(w * 0.55f, h * 0.72f, w * 0.9f, h * 0.9f, p)
        return bmp
    }

    @Test fun exposureCheck() {
        val scene = clippedScene(135, 180)
        val px = IntArray(135 * 180).also { scene.getPixels(it, 0, 135, 0, 0, 135, 180) }
        val out = IntArray(px.size)
        com.procam.camera.ExposureCheck.mask(px, out)
        val mask = Bitmap.createBitmap(135, 180, Bitmap.Config.ARGB_8888).apply { setPixels(out, 0, 135, 0, 0, 135, 180) }
        val state = baseState(CaptureMode.PRO, CaptureFormat.RAW_JPEG).copy(settings = AppSettings(mode = CaptureMode.PRO, format = CaptureFormat.RAW_JPEG, exposureCheck = true))
        compose.setContent {
            ProCamTheme {
                CameraScreenContent(
                    state = state, readout = readout, stats = stats, orientation = 0, actions = NoActions,
                    onOpenLastPhoto = { _ -> },
                    viewfinder = { modifier, _ ->
                        Box(modifier.clipToBounds()) {
                            androidx.compose.foundation.Image(
                                scene.asImageBitmap(), null,
                                contentScale = androidx.compose.ui.layout.ContentScale.FillBounds,
                                modifier = Modifier.fillMaxSize(),
                            )
                            com.procam.ui.components.ExposureMask(mask.asImageBitmap())
                            GridOverlay()
                        }
                    },
                )
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/13_exposure_check.png")
    }

    /** A subject in focus (crisp edges) in front of a soft, defocused background. */
    private fun focusScene(w: Int, h: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        p.shader = android.graphics.LinearGradient(0f, 0f, 0f, h.toFloat(), 0xFF6B7F99.toInt(), 0xFF2E3A2C.toInt(), android.graphics.Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        // Background shapes: soft radial blobs, like out-of-focus lights and foliage.
        listOf(Triple(0.2f, 0.2f, 0xFFE8D7A0), Triple(0.75f, 0.15f, 0xFF9DB4C9), Triple(0.85f, 0.45f, 0xFF7A9461)).forEach { (x, y, col) ->
            p.shader = android.graphics.RadialGradient(w * x, h * y, w * 0.16f, intArrayOf(col.toInt(), col.toInt() and 0x00FFFFFF), null, android.graphics.Shader.TileMode.CLAMP)
            c.drawCircle(w * x, h * y, w * 0.16f, p)
        }
        p.shader = null
        // Subject: a cup with a striped label, sharp.
        p.color = 0xFFEDE6DA.toInt()
        c.drawRoundRect(w * 0.22f, h * 0.45f, w * 0.62f, h * 0.8f, w * 0.03f, w * 0.03f, p)
        p.color = 0xFFB5523B.toInt()
        for (i in 0 until 4) c.drawRect(w * 0.22f, h * (0.52f + i * 0.06f), w * 0.62f, h * (0.545f + i * 0.06f), p)
        p.style = android.graphics.Paint.Style.STROKE
        p.strokeWidth = w * 0.03f
        p.color = 0xFFEDE6DA.toInt()
        c.drawArc(w * 0.56f, h * 0.53f, w * 0.74f, h * 0.68f, -90f, 180f, false, p)
        p.style = android.graphics.Paint.Style.FILL
        p.color = 0xFF3B2F2A.toInt()
        c.drawRect(0f, h * 0.8f, w.toFloat(), h.toFloat(), p)
        return bmp
    }

    @Test fun focusPeaking() {
        val (w, h) = 270 to 360
        val scene = focusScene(w, h)
        val px = IntArray(w * h).also { scene.getPixels(it, 0, w, 0, 0, w, h) }
        val out = IntArray(px.size)
        com.procam.camera.FocusPeaking.mask(px, w, h, com.procam.camera.PeakingColor.AMBER.argb, out)
        val mask = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { setPixels(out, 0, w, 0, 0, w, h) }
        val state = baseState(CaptureMode.PRO, CaptureFormat.RAW_JPEG).copy(
            manual = ManualValues(focusDiopters = 2.5f),
            activeControl = ProControl.FOCUS,
            thumbnail = thumbnail,
        )
        compose.setContent {
            ProCamTheme {
                CameraScreenContent(
                    state = state, readout = readout, stats = stats, orientation = 0, actions = NoActions,
                    onOpenLastPhoto = { _ -> },
                    viewfinder = { modifier, _ ->
                        Box(modifier.clipToBounds()) {
                            androidx.compose.foundation.Image(
                                scene.asImageBitmap(), null,
                                contentScale = androidx.compose.ui.layout.ContentScale.FillBounds,
                                modifier = Modifier.fillMaxSize(),
                            )
                            com.procam.ui.components.PeakingMask(mask.asImageBitmap())
                            GridOverlay()
                        }
                    },
                )
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/14_focus_peaking.png")
    }

    @Test fun videoMode() {
        render(videoState(CaptureMode.VIDEO))
        compose.onRoot().captureRoboImage("screenshots/15_video.png")
    }

    @Test fun proVideoRecording() {
        render(
            videoState(CaptureMode.PRO_VIDEO).copy(
                manual = ManualValues(iso = 200, exposureNs = 20_000_000L, focusDiopters = 0.5f),
                activeControl = ProControl.SHUTTER,
                recording = RecordingClock(startedAt = android.os.SystemClock.uptimeMillis() - 83_000, audio = true),
            ),
        )
        compose.onRoot().captureRoboImage("screenshots/16_pro_video_recording.png")
    }

    @Test fun videoFormatMenu() {
        render(videoState(CaptureMode.VIDEO), menuOpen = true)
        captureScreenRoboImage("screenshots/17_video_format_menu.png")
    }

    @Config(qualifiers = "fr-w411dp-h914dp-xxhdpi")
    @Test fun stabilizationMenuFrench() {
        // The phone reports OIS applied but drops EIS: the menu says so.
        render(videoState(CaptureMode.PRO_VIDEO), readout = readout.copy(oisApplied = true, eisApplied = false), stabilizationOpen = true)
        captureScreenRoboImage("screenshots/18_stabilization_fr.png")
    }

    /** Filming for Gyroflow on a phone without OIS reports: OIS chosen on, its movements estimated. */
    @Config(qualifiers = "fr-w411dp-h914dp-xxhdpi")
    @Test fun gyroflowOisFrench() {
        val s = videoState(CaptureMode.VIDEO)
        render(
            s.copy(settings = s.settings.copy(gyroflow = true, gyroflowOis = true)),
            readout = readout.copy(oisApplied = true, eisApplied = false),
            stabilizationOpen = true,
        )
        captureScreenRoboImage("screenshots/32_gyroflow_ois_fr.png")
    }

    @Config(qualifiers = "fr-w411dp-h914dp-xxhdpi")
    @Test fun slowMotionMenuFrench() {
        render(videoState(CaptureMode.VIDEO, VideoSpec(VideoResolution.FHD, 30, VideoCodec.HEVC, slowMotion = 120, highSpeedFps = 120)), menuOpen = true)
        captureScreenRoboImage("screenshots/20_slow_motion_fr.png")
    }

    @Config(qualifiers = "fr-w411dp-h914dp-xxhdpi")
    @Test fun photoRatioMenuFrench() {
        val state = baseState(CaptureMode.PRO, CaptureFormat.RAW_JPEG).let {
            it.copy(settings = it.settings.copy(photoRatio = AspectRatio.R16_9))
        }
        render(state, menuOpen = true)
        captureScreenRoboImage("screenshots/19_photo_ratio_fr.png")
    }

    private val release = com.procam.update.Release(
        version = "1.9.0",
        notes = "Nouveautés\n\u2022 Mises à jour dans l’app : ProCam détecte les nouvelles versions et les installe.\n\u2022 Vérification de l’empreinte et de la signature avant installation.",
        apkUrl = "https://github.com/Minher0/ProCam/releases/download/v1.9.0/ProCam-1.9.0.apk",
        apkSize = 2_900_000, sha256 = null, pageUrl = "",
    )

    @Config(qualifiers = "fr-w411dp-h914dp-xxhdpi")
    @Test fun updateSheetFrench() {
        val update = com.procam.update.UpdateUi("1.8.0", com.procam.update.UpdateState.Available(release), autoCheck = true, sheet = release)
        compose.setContent {
            ProCamTheme {
                CameraScreenContent(
                    state = baseState(CaptureMode.PHOTO, CaptureFormat.RAW_JPEG).copy(thumbnail = thumbnail),
                    readout = readout, stats = stats, orientation = 0, actions = NoActions,
                    onOpenLastPhoto = { _ -> }, viewfinder = { m, inset -> FakeViewfinder(baseState(CaptureMode.PHOTO, CaptureFormat.RAW_JPEG), m, inset) },
                    update = update,
                )
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        captureScreenRoboImage("screenshots/21_update_fr.png")
    }

    // Tall enough to show the whole sheet, the update section at the bottom included.
    @Config(qualifiers = "fr-w411dp-h1400dp-xxhdpi")
    @Test fun settingsWithUpdateFrench() {
        val update = com.procam.update.UpdateUi("1.8.0", com.procam.update.UpdateState.Available(release), autoCheck = true)
        compose.setContent {
            ProCamTheme {
                CameraScreenContent(
                    state = baseState(CaptureMode.PHOTO, CaptureFormat.JPEG),
                    readout = readout, stats = stats, orientation = 0, actions = NoActions,
                    onOpenLastPhoto = { _ -> }, viewfinder = { m, inset -> FakeViewfinder(baseState(CaptureMode.PHOTO, CaptureFormat.JPEG), m, inset) },
                    initialSettingsOpen = true,
                    update = update,
                )
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        captureScreenRoboImage("screenshots/22_settings_update_fr.png")
    }

    @Test fun permission() {
        compose.setContent { ProCamTheme { PermissionScreen(permanentlyDenied = false, onAllow = {}, onOpenSettings = {}) } }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/08_permission.png")
    }
}
