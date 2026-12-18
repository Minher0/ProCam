package com.procam.ui

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.util.Range
import android.util.Size
import com.procam.camera.CaptureMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowCameraCharacteristics
import org.robolectric.shadows.StreamConfigurationMapBuilder

/**
 * The app must open in whatever mode it was left in. 1.6.0 crashed in a loop when reopened in a
 * video mode: building the first state read a property not yet initialised.
 */
@RunWith(RobolectricTestRunner::class)
class CameraViewModelStartupTest {
    /** JPEG as the camera HAL lists it (HAL_PIXEL_FORMAT_BLOB). */
    private val HAL_BLOB = 0x21

    private fun addBackCamera() {
        val chars = ShadowCameraCharacteristics.newCameraCharacteristics()
        val shadow = Shadow.extract<ShadowCameraCharacteristics>(chars)
        shadow.set(CameraCharacteristics.LENS_FACING, CameraMetadata.LENS_FACING_BACK)
        shadow.set(CameraCharacteristics.SENSOR_ORIENTATION, 90)
        shadow.set(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES, arrayOf(Range(15, 30), Range(30, 30)))
        shadow.set(
            CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP,
            StreamConfigurationMapBuilder.newBuilder()
                .addOutputSize(HAL_BLOB, Size(4080, 3060))
                .addOutputSize(HAL_BLOB, Size(4080, 2296))
                .addOutputSize(Size(1920, 1080))
                .addOutputSize(Size(1440, 1080))
                .addOutputSize(Size(1280, 720))
                .build(),
        )
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.getSystemService(CameraManager::class.java)).addCamera("0", chars)
    }

    @Test fun opensInEveryMode() {
        addBackCamera()
        val app = RuntimeEnvironment.getApplication()
        for (mode in CaptureMode.entries) {
            SettingsStore(app).save(AppSettings(mode = mode))
            val state = CameraViewModel(app).state.value
            assertEquals(mode, state.mode)
            assertNotNull("camera info for $mode", state.info)
            if (mode.video) assertNotNull("video format for $mode", state.activeVideo)
        }
    }
}
