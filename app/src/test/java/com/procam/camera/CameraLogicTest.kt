package com.procam.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class FormatTest {
    @Test fun shutterUsesNominalLabels() {
        assertEquals("1/125", Format.shutter(8_000_000L))       // 1/125 s
        assertEquals("1/60", Format.shutter(16_666_667L))
        assertEquals("1/8000", Format.shutter(125_000L))
        assertEquals("1/90", Format.shutter(11_111_111L))       // between stops: real value
    }

    @Test fun longShutterInSeconds() {
        assertEquals("1\u2033", Format.shutter(1_000_000_000L))
        assertEquals("2.5\u2033", Format.shutter(2_500_000_000L))
        assertEquals("30\u2033", Format.shutter(30_000_000_000L))
    }

    @Test fun evSignsAndZero() {
        assertEquals("0.0", Format.evValue(0.01f))
        assertEquals("+0.7", Format.evValue(2f / 3f))
        assertEquals("\u22121.3", Format.evValue(-4f / 3f))
    }

    @Test fun focusDistances() {
        assertEquals("\u221E", Format.focus(0f, true, 10f))
        assertEquals("2 m", Format.focus(0.5f, true, 10f))
        assertEquals("1.5 m", Format.focus(1f / 1.5f, true, 10f))
        assertEquals("10 cm", Format.focus(10f, true, 10f))
        assertEquals("50%", Format.focus(5f, false, 10f))
    }

    @Test fun zoomLabels() {
        assertEquals("1", Format.zoom(1f))
        assertEquals("0.6", Format.zoom(0.6f))
        assertEquals("2.4", Format.zoom(2.43f))
    }
}

class StopsTest {
    @Test fun focusStopsStartAtInfinityAndEndAtClosest() {
        val stops = Stops.focus(10f, calibrated = true)
        assertEquals(0f, stops.first())
        assertEquals(10f, stops.last())
        assertTrue(stops.zipWithNext().all { (a, b) -> b > a })
    }

    @Test fun uncalibratedFocusIsEven() {
        val stops = Stops.focus(4f, calibrated = false)
        assertEquals(41, stops.size)
        assertEquals(0.1f, stops[1], 1e-4f)
    }

    @Test fun fixedFocusHasSingleStop() {
        assertEquals(listOf(0f), Stops.focus(0f, true))
    }

    @Test fun whiteBalanceStops() {
        val manual = Stops.whiteBalance(true)
        assertEquals(2000, manual.first())
        assertEquals(10000, manual.last())
        assertEquals(81, manual.size)
        assertEquals(Stops.WB_PRESETS, Stops.whiteBalance(false))
    }

    @Test fun nearestIsoIsLogarithmic() {
        val stops = listOf(100, 200, 400, 800)
        assertEquals(1, Stops.nearestIso(stops, 260))   // closer to 200 in stops than 400
        assertEquals(2, Stops.nearestIso(stops, 300))
    }
}

class GeometryTest {
    @Test fun orientationSnapsWithHysteresis() {
        assertEquals(0, Geometry.snapOrientation(40, 0))     // not far enough past 45
        assertEquals(90, Geometry.snapOrientation(70, 0))
        assertEquals(0, Geometry.snapOrientation(350, 0))
        assertEquals(270, Geometry.snapOrientation(290, 0))
        assertEquals(90, Geometry.snapOrientation(-1, 90))   // flat: keep previous
    }

    @Test fun jpegOrientationFollowsCamera2Formula() {
        assertEquals(90, Geometry.jpegOrientation(90, 0, front = false))
        assertEquals(180, Geometry.jpegOrientation(90, 90, front = false))
        assertEquals(270, Geometry.jpegOrientation(270, 0, front = true))
        assertEquals(180, Geometry.jpegOrientation(270, 90, front = true))
    }

    @Test fun viewCentreMapsToSensorCentre() {
        for (o in listOf(0, 90, 180, 270)) {
            val (x, y) = Geometry.viewToSensor(0.5f, 0.5f, o, front = false)
            assertEquals(0.5f, x, 1e-6f)
            assertEquals(0.5f, y, 1e-6f)
        }
    }

    @Test fun backCameraTopLeftOfScreenIsSensorBottomLeft() {
        // Sensor mounted at 90: the top of the portrait screen is the sensor's left edge.
        val (x, y) = Geometry.viewToSensor(0f, 0f, 90, front = false)
        assertEquals(0f, x, 1e-6f)
        assertEquals(1f, y, 1e-6f)
    }
}

class ColorTemperatureTest {
    @Test fun d65WhitePointIsCloseToStandard() {
        val xyz = ColorTemperatureModel.whitePointXyz(6504.0)
        val sum = xyz.sum()
        // Planckian 6504 K sits slightly off D65 (0.3127, 0.3290); allow a small margin.
        assertEquals(0.313, xyz[0] / sum, 0.005)
        assertEquals(0.323, xyz[1] / sum, 0.01)
    }

    @Test fun warmLightNeedsMoreBlueGain() {
        val warm = ColorTemperatureModel.blackBodyNeutral(2850.0)
        val cool = ColorTemperatureModel.blackBodyNeutral(7500.0)
        // Neutral under warm light is red-heavy, so the blue gain (G / B) is larger.
        assertTrue(warm[1] / warm[2] > cool[1] / cool[2])
        assertTrue(warm[0] / warm[2] > cool[0] / cool[2])
    }

    @Test fun calibratedModelInterpolatesBetweenIlluminants() {
        val identity = Array(3) { r -> DoubleArray(3) { c -> if (r == c) 1.0 else 0.0 } }
        val model = ColorTemperatureModel(identity, identity, null, null, 2856.0, 6504.0)
        val n = model.cameraNeutral(5000.0)
        val xyz = ColorTemperatureModel.whitePointXyz(5000.0)
        for (i in 0..2) assertEquals(xyz[i], n[i], 1e-9)
    }

    @Test fun illuminantCodes() {
        assertEquals(2856.0, ColorTemperatureModel.illuminantKelvin(17), 0.0)
        assertEquals(6504.0, ColorTemperatureModel.illuminantKelvin(21), 0.0)
    }
}

class FrameAnalyzerTest {
    private fun grey(v: Int, n: Int) = IntArray(n) { (0xFF shl 24) or (v shl 16) or (v shl 8) or v }

    @Test fun middleGreyMetersNearZero() {
        // sRGB 118 is ~18% linear reflectance.
        val stats = FrameAnalyzer.analyze(grey(118, 64 * 48), 64, 48)
        assertTrue("ev=${stats.evOffset}", abs(stats.evOffset) < 0.1f)
        assertEquals(0f, stats.highlightClip, 0f)
    }

    @Test fun whiteFrameIsClippedAndBright() {
        val stats = FrameAnalyzer.analyze(grey(255, 64 * 48), 64, 48)
        assertTrue(stats.evOffset > 2.3f)
        assertEquals(1f, stats.highlightClip, 1e-6f)
    }

    @Test fun oneStopDarkerReadsMinusOne() {
        // Half of 18% linear = 9% -> sRGB ~ 85.
        val stats = FrameAnalyzer.analyze(grey(85, 32 * 32), 32, 32)
        assertEquals(-1f, stats.evOffset, 0.1f)
    }
}

class SaveErrorTest {
    @Test fun outOfSpaceIsDetectedThroughCauses() {
        assertTrue(MediaSaver.isOutOfSpace(RuntimeException(java.io.IOException("write failed: ENOSPC (No space left on device)"))))
        assertTrue(!MediaSaver.isOutOfSpace(IllegalArgumentException("Image with invalid width")))
        assertTrue(!MediaSaver.isOutOfSpace(null))
    }

    @Test fun reasonIsShortAndNamesTheException() {
        val r = MediaSaver.reason(IllegalArgumentException("Bad DNG\nsecond line"))
        assertEquals("IllegalArgumentException: Bad DNG", r)
        assertEquals(null, MediaSaver.reason(null))
    }
}

class ExposureCheckTest {
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    @Test fun classifiesClippedPixels() {
        assertEquals(1, ExposureCheck.classify(rgb(255, 255, 255)))
        assertEquals(1, ExposureCheck.classify(rgb(252, 120, 40)))   // one blown channel is enough
        assertEquals(-1, ExposureCheck.classify(rgb(4, 5, 6)))
        assertEquals(0, ExposureCheck.classify(rgb(118, 118, 118)))
        assertEquals(0, ExposureCheck.classify(rgb(30, 10, 10)))     // dark red keeps detail
    }

    @Test fun maskColoursOnlyClippedPixels() {
        val px = intArrayOf(rgb(255, 255, 255), rgb(0, 0, 0), rgb(128, 128, 128))
        val out = IntArray(3)
        ExposureCheck.mask(px, out)
        assertEquals(ExposureCheck.RED, out[0])
        assertEquals(ExposureCheck.BLUE, out[1])
        assertEquals(0, out[2])
    }
}

class VideoTest {
    private val everything: (VideoCodec, VideoSize, Int) -> Boolean = { _, _, _ -> true }
    private fun v(r: VideoResolution, ratio: AspectRatio = AspectRatio.R16_9) = VideoSize(ratio, r)

    @Test fun modesKnowWhatTheyAre() {
        assertEquals(listOf(false, true, false, true), CaptureMode.entries.map { it.pro })
        assertEquals(listOf(false, false, true, true), CaptureMode.entries.map { it.video })
    }

    @Test fun videoSizesFollowTheRatio() {
        assertEquals(1920 to 1080, v(VideoResolution.FHD).let { it.width to it.height })
        assertEquals(3840 to 2160, v(VideoResolution.UHD).let { it.width to it.height })
        assertEquals(1440 to 1080, v(VideoResolution.FHD, AspectRatio.R4_3).let { it.width to it.height })
        assertEquals(1080 to 1080, v(VideoResolution.FHD, AspectRatio.R1_1).let { it.width to it.height })
    }

    @Test fun aspectRatiosRecogniseCameraSizes() {
        assertEquals(AspectRatio.R4_3, AspectRatio.of(4080, 3060))
        assertEquals(AspectRatio.R16_9, AspectRatio.of(4080, 2296))
        assertEquals(AspectRatio.R16_9, AspectRatio.of(1080, 1920))
        assertEquals(AspectRatio.R1_1, AspectRatio.of(3060, 3060))
        assertEquals(null, AspectRatio.of(2400, 1080))
    }

    @Test fun requestedSpecIsKeptWhenPossible() {
        val want = VideoSpec(VideoResolution.UHD, 30, VideoCodec.HEVC)
        val max = mapOf(v(VideoResolution.FHD) to 60, v(VideoResolution.UHD) to 30)
        assertEquals(want, VideoSpec.resolve(want, max, everything))
    }

    @Test fun frameRateStepsDownBeforeResolution() {
        // 4K60 asked, the sensor does 4K at 30 only: keep 4K, drop to 30.
        val max = mapOf(v(VideoResolution.FHD) to 60, v(VideoResolution.UHD) to 30)
        val got = VideoSpec.resolve(VideoSpec(VideoResolution.UHD, 60, VideoCodec.HEVC), max, everything)
        assertEquals(VideoSpec(VideoResolution.UHD, 30, VideoCodec.HEVC), got)
    }

    @Test fun sixtyIsKeptWhenTheSensorStreamsIt() {
        val max = mapOf(v(VideoResolution.FHD) to 60, v(VideoResolution.UHD) to 30)
        val want = VideoSpec(VideoResolution.FHD, 60, VideoCodec.H264)
        assertEquals(want, VideoSpec.resolve(want, max, everything))
    }

    @Test fun missingSizeFallsToTheNextSmaller() {
        val max = mapOf(v(VideoResolution.HD) to 30, v(VideoResolution.FHD) to 30)
        val got = VideoSpec.resolve(VideoSpec(VideoResolution.UHD, 30, VideoCodec.H264), max, everything)
        assertEquals(VideoSpec(VideoResolution.FHD, 30, VideoCodec.H264), got)
    }

    @Test fun ratioIsKeptBeforeAnythingElse() {
        val max = mapOf(v(VideoResolution.FHD) to 60, v(VideoResolution.FHD, AspectRatio.R4_3) to 30)
        val got = VideoSpec.resolve(VideoSpec(VideoResolution.UHD, 60, VideoCodec.HEVC, AspectRatio.R4_3), max, everything)
        assertEquals(VideoSpec(VideoResolution.FHD, 30, VideoCodec.HEVC, AspectRatio.R4_3), got)
    }

    @Test fun codecChangesOnlyWhenTheEncoderCannot() {
        val max = mapOf(v(VideoResolution.FHD) to 30)
        val noHevc: (VideoCodec, VideoSize, Int) -> Boolean = { c, _, _ -> c == VideoCodec.H264 }
        val got = VideoSpec.resolve(VideoSpec(VideoResolution.FHD, 30, VideoCodec.HEVC), max, noHevc)
        assertEquals(VideoSpec(VideoResolution.FHD, 30, VideoCodec.H264), got)
        assertEquals(null, VideoSpec.resolve(VideoSpec(), emptyMap(), everything))
    }

    @Test fun bitRatesAreSane() {
        assertEquals(20_000_000, VideoSpec(VideoResolution.FHD, 30, VideoCodec.H264).bitRate)
        assertEquals(32_500_000, VideoSpec(VideoResolution.UHD, 30, VideoCodec.HEVC).bitRate)
        assertEquals(15_000_000, VideoSpec(VideoResolution.FHD, 30, VideoCodec.H264, AspectRatio.R4_3).bitRate)
        val fhd60 = VideoSpec(VideoResolution.FHD, 60, VideoCodec.H264).bitRate
        assertTrue(fhd60 in 30_000_000..36_000_000)
        assertEquals(33_333_333L, VideoSpec(fps = 30).frameDurationNs)
    }

    @Test fun aeRangePrefersAFixedRate() {
        val ranges = listOf(15 to 30, 30 to 30, 7 to 60, 60 to 60, 24 to 24)
        assertEquals(30 to 30, VideoSpec.aeFpsRange(30, ranges))
        assertEquals(24 to 24, VideoSpec.aeFpsRange(24, ranges))
        assertEquals(15 to 25, VideoSpec.aeFpsRange(25, listOf(10 to 25, 15 to 25)))
        assertEquals(null, VideoSpec.aeFpsRange(25, ranges))
    }

    @Test fun softExposureUsesTheHalfFrameShutter() {
        // ISO 400 x 1/120 s of light at 60 fps: the 180-degree shutter is 1/120.
        val (iso, t) = VideoSpec.softExposure(400.0 / 120, 60, 50, 6400, 10_000)
        assertEquals(400, iso)
        assertEquals(8_333_333L, t)
    }

    @Test fun softExposureShortensInBrightLightAndLengthensInTheDark() {
        val bright = VideoSpec.softExposure(50.0 / 2000, 60, 50, 6400, 10_000)
        assertEquals(50, bright.first)
        assertEquals(500_000L, bright.second)
        val dark = VideoSpec.softExposure(6400.0 / 30, 60, 50, 6400, 10_000)
        assertEquals(6400, dark.first)
        assertEquals(16_666_667L, dark.second) // never longer than one frame at 60 fps
    }

    @Test fun sixtyComesFromTheLowestHighSpeedMultiple() {
        assertEquals(120, VideoSpec.highSpeedRateFor(60, listOf(120, 240)))
        assertEquals(240, VideoSpec.highSpeedRateFor(60, listOf(240)))
        assertEquals(null, VideoSpec.highSpeedRateFor(60, listOf(90)))
        assertEquals(null, VideoSpec.highSpeedRateFor(60, emptyList()))
    }

    @Test fun slowMotionPlaysAtThirty() {
        val slow = VideoSpec(VideoResolution.FHD, 30, VideoCodec.HEVC, slowMotion = 120)
        assertEquals(30, slow.fileFps)
        assertEquals(4, slow.slowFactor)
        assertEquals(8_333_333L, slow.frameDurationNs)
        // Bits per second of the file: the same as ordinary 1080p30.
        assertEquals(VideoSpec(VideoResolution.FHD, 30, VideoCodec.HEVC).bitRate, slow.bitRate)
        assertEquals(8, VideoSpec(slowMotion = 240).slowFactor)
    }

    @Test fun slowMotionResolvesToWhatTheHighSpeedModeOffers() {
        // As this Redmi reports: 1080p up to 120, 720p up to 240.
        val all = VideoCodec.entries.toSet()
        val support = mapOf(
            v(VideoResolution.FHD) to mapOf(120 to all),
            v(VideoResolution.HD) to mapOf(120 to all, 240 to all),
        )
        val want120 = VideoSpec(VideoResolution.FHD, 30, VideoCodec.HEVC, slowMotion = 120)
        assertEquals(want120, VideoSpec.resolveSlowMotion(want120, support))
        // 240 at 1080p does not exist: the rate is kept, the size steps down to 720p.
        val got = VideoSpec.resolveSlowMotion(want120.copy(slowMotion = 240), support)
        assertEquals(VideoSpec(VideoResolution.HD, 30, VideoCodec.HEVC, slowMotion = 240), got)
        // From 4:3, slow motion falls back to the 16:9 high-speed sizes.
        val fromFourThree = VideoSpec.resolveSlowMotion(want120.copy(ratio = AspectRatio.R4_3), support)
        assertEquals(AspectRatio.R16_9, fromFourThree?.ratio)
        assertEquals(null, VideoSpec.resolveSlowMotion(want120, emptyMap()))
    }

    @Test fun durationsReadLikeACameraCounter() {
        assertEquals("00:07", Format.duration(7))
        assertEquals("12:34", Format.duration(754))
        assertEquals("1:02:03", Format.duration(3723))
    }
}

class PhotoExposureRangeTest {
    @Test fun stillsGetTheWidestRangeDownToTenFps() {
        // This Redmi's back camera.
        val back = listOf(1 to 5, 5 to 5, 10 to 10, 14 to 14, 15 to 15, 12 to 24, 24 to 24, 7 to 30, 14 to 30, 30 to 30)
        assertEquals(14 to 30, CameraEngine.photoAeRange(back))
        // Its front camera.
        assertEquals(10 to 30, CameraEngine.photoAeRange(listOf(10 to 10, 15 to 15, 12 to 24, 24 to 24, 10 to 30, 30 to 30)))
        // Only fixed ranges: keep the camera's default.
        assertEquals(null, CameraEngine.photoAeRange(listOf(30 to 30)))
        // Nothing at 10 or more: the lowest floor offered.
        assertEquals(7 to 30, CameraEngine.photoAeRange(listOf(7 to 30, 30 to 30)))
    }
}

class FocusPeakingTest {
    private fun grey(v: Int) = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
    private val w = 16
    private val h = 4
    private fun image(f: (Int) -> Int) = IntArray(w * h) { grey(f(it % w)) }
    private fun outlined(px: IntArray) = IntArray(px.size).also { FocusPeaking.mask(px, w, h, 0x7F00FF00, it) }.count { it != 0 }

    @Test fun sharpEdgeIsOutlined() {
        val out = IntArray(w * h)
        FocusPeaking.mask(image { if (it < 8) 40 else 200 }, w, h, PeakingColor.GREEN.argb, out)
        for (y in 0 until h) {
            assertEquals(PeakingColor.GREEN.argb, out[y * w + 7])
            assertEquals(PeakingColor.GREEN.argb, out[y * w + 8])
            assertEquals(0, out[y * w + 2])
            assertEquals(0, out[y * w + 13])
        }
    }

    @Test fun defocusedEdgeIsNot() {
        // The same 160-level step spread over the whole width: about 11 levels per pixel.
        assertEquals(0, outlined(image { 40 + it * 160 / 15 }))
    }

    @Test fun flatAreaAndLowNoiseAreNot() {
        assertEquals(0, outlined(image { 128 }))
        assertEquals(0, outlined(image { if (it % 2 == 0) 60 else 72 }))
    }

    @Test fun strengthOfAStepIsItsHeight() {
        val luma = IntArray(w * h) { if (it % w < 8) 40 else 200 }
        assertEquals(160, FocusPeaking.strength(luma, w, h, 8, 1))
        assertEquals(0, FocusPeaking.strength(luma, w, h, 0, 0))
    }
}

class SteadyIndexTest {
    private val iso = listOf(3200, 4000, 5000, 6400, 8000)
    private fun pick(value: Int, prev: Int?) = Stops.steadyIndex(iso, value, prev) { a, b -> Stops.logDistance(a.toLong(), b.toLong()) }

    @Test fun firstReadingTakesTheNearestStop() {
        assertEquals(2, pick(5450, null))   // 5450 shows as ISO 5000
    }

    @Test fun readingsHoveringBetweenTwoStopsDoNotFlicker() {
        // Midpoint of 5000-6400 is about 5657: values around it keep the stop already shown.
        var shown = pick(5450, null)
        for (v in listOf(5600, 5700, 5650, 5750, 5620, 5800)) shown = pick(v, shown)
        assertEquals(2, shown)
    }

    @Test fun aClearMoveSwitchesStop() {
        assertEquals(3, pick(6100, 2))      // well past the midpoint: ISO 6400
        assertEquals(4, pick(8000, 2))      // jumps over several stops at once
        assertEquals(2, pick(5300, 3))      // and back down when clearly lower
    }
}

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class VideoShutterStopsTest {
    @Test fun videoShutterStopsEndAtOneFrame() {
        val range = android.util.Range(10_000L, 30_000_000_000L)
        val photo = Stops.shutter(range)
        val at30 = Stops.shutter(range, VideoSpec(fps = 30).frameDurationNs)
        val at60 = Stops.shutter(range, VideoSpec(fps = 60).frameDurationNs)
        assertTrue(photo.last() > 1_000_000_000L)
        assertEquals("1/30", Format.shutter(at30.last()))
        assertEquals("1/60", Format.shutter(at60.last()))
        assertEquals(photo.first(), at30.first())
    }
}
