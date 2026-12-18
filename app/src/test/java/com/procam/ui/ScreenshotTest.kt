package com.procam.ui

import android.graphics.Bitmap
import android.graphics.Rect
import android.util.Range
import android.util.Size
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.procam.camera.CameraInfo
import com.procam.camera.CaptureFormat
import com.procam.camera.CaptureMode
import com.procam.camera.FrameAnalyzer
import com.procam.camera.FrameStats
import com.procam.camera.LensOption
import com.procam.camera.LiveReadout
import com.procam.camera.NormalizedPoint
import com.procam.camera.ProControl
import com.procam.ui.components.FocusReticle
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
        activeArray = Rect(0, 0, 4032, 3024), jpegSize = Size(4032, 3024), rawSize = Size(4032, 3024),
        previewSize = Size(1440, 1080), supportsRaw = true, manualSensor = true, manualPostProcessing = true,
        isoRange = Range(50, 6400), exposureRange = Range(10_000L, 30_000_000_000L),
        minFocusDiopters = 10f, focusCalibrated = true, hasContinuousAf = true,
        evRange = Range(-12, 12), evStep = 1f / 6f, hasFlash = true,
        zoomMin = 0.5f, zoomMax = 10f, usesZoomRatio = true, equivalentFocal = 24f,
        physicalEquivalentFocals = listOf(13f, 24f, 72f), hasOis = true,
        maxAfRegions = 1, maxAeRegions = 1, lensShadingMapAvailable = true,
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
        Thumbnail(bmp, 0, id = 1)
    }

    private object NoActions : CameraActions {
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
    }

    private fun baseState(mode: CaptureMode, format: CaptureFormat) = CameraUiState(
        permissionGranted = true, cameraId = "0", info = info, lenses = lenses, zoom = 1f,
        settings = AppSettings(mode = mode, format = format), switching = false,
    )

    /** A dusk landscape painted in place of the camera feed. */
    @Composable
    private fun FakeViewfinder(state: CameraUiState, modifier: Modifier) {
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
            if (state.mode == CaptureMode.PRO && state.settings.histogram) {
                Histogram(stats, Modifier.align(Alignment.TopStart).padding(12.dp))
            }
        }
    }

    private fun render(
        state: CameraUiState,
        settingsOpen: Boolean = false,
        menuOpen: Boolean = false,
    ) {
        compose.setContent {
            ProCamTheme {
                CameraScreenContent(
                    state = state, readout = readout, stats = stats, orientation = 0, actions = NoActions,
                    onOpenLastPhoto = {}, viewfinder = { FakeViewfinder(state, it) },
                    initialSettingsOpen = settingsOpen, initialFormatMenuOpen = menuOpen,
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

    @Test fun permission() {
        compose.setContent { ProCamTheme { PermissionScreen(permanentlyDenied = false, onAllow = {}, onOpenSettings = {}) } }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/08_permission.png")
    }
}
