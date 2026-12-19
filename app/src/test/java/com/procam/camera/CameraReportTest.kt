package com.procam.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraReportTest {

    @Test
    fun picksBrandSettingsWorthListing() {
        assertTrue(CameraReport.relevant("xiaomi.remosaic.enabled"))
        assertTrue(CameraReport.relevant("org.codeaurora.qcamera3.sensor_meta_data.current_mode"))
        assertTrue(!CameraReport.relevant("xiaomi.beauty.level"))
        assertTrue(!CameraReport.isVendor("android.sensor.sensitivity"))
        assertEquals("[1, 2, 3]", CameraReport.value(intArrayOf(1, 2, 3)))
    }
}
