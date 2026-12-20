package com.procam.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.procam.R
import com.procam.camera.AimTracker
import com.procam.camera.CameraEngine
import com.procam.camera.Framing
import com.procam.camera.CameraInfo
import com.procam.camera.CaptureFormat
import com.procam.camera.CaptureMode
import com.procam.camera.BurstFrame
import com.procam.camera.DescriptorFile
import com.procam.camera.FlashMode
import com.procam.camera.GyroflowCapture
import com.procam.camera.GyroflowMp4
import com.procam.camera.GyroflowRecording
import com.procam.camera.FrameStats
import com.procam.camera.Geometry
import com.procam.camera.LensOption
import com.procam.camera.LiveReadout
import com.procam.camera.MediaSaver
import com.procam.camera.NormalizedPoint
import com.procam.camera.ProControl
import com.procam.camera.RequestParams
import com.procam.camera.StillSpec
import com.procam.camera.TimerDelay
import com.procam.camera.EncoderSupport
import com.procam.camera.StillFrames
import com.procam.camera.PendingVideo
import com.procam.camera.VideoCodec
import com.procam.camera.VideoFiles
import com.procam.camera.VideoResolution
import com.procam.camera.VideoSize
import com.procam.camera.AspectRatio
import com.procam.camera.VideoSpec
import com.procam.camera.ZoomCamera
import com.procam.camera.ZoomPlan
import android.Manifest
import android.content.pm.PackageManager
import android.util.Log
import android.util.Size
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.abs
import kotlin.math.pow

/** Values the photographer set by hand. `null` = automatic. Kept while in Photo mode. */
data class ManualValues(
    val iso: Int? = null,
    val exposureNs: Long? = null,
    val focusDiopters: Float? = null,
    val whiteBalanceK: Int? = null,
    val evIndex: Int = 0,
)

/** A transient message; [detail] carries a short technical cause for error reports. */
data class UiMessage(
    @param:StringRes val text: Int,
    val detail: String? = null,
    val id: Long = SystemClock.uptimeMillis(),
    /** Format arguments of [text]. */
    val args: List<Any> = emptyList(),
)

/** A long exposure in progress, so the shutter ring can show it on the same clock. */
data class ExposureClock(val startedAt: Long, val durationMs: Long)

/** A recording in progress: when it started (for the counter) and whether it has sound. */
data class RecordingClock(val startedAt: Long, val audio: Boolean)

data class ZoomRequest(val target: Float, val id: Long = SystemClock.uptimeMillis())

/**
 * Thumbnail of the last photo. [orientation] is the device rotation the bitmap was framed in (0 for
 * an upright image); [takenAt] is wall-clock time, to tell which of two thumbnails is newer.
 */
data class Thumbnail(
    val bitmap: Bitmap,
    val orientation: Int,
    val takenAt: Long,
    val id: Long = SystemClock.uptimeMillis(),
)

/**
 * A night burst: [taken] of [total] frames, [merged] of them merged so far; [merging] once the
 * burst is over (the phone can move), [saving] while the files are written.
 */
data class NightProgress(val taken: Int, val total: Int, val merged: Int = 0, val saving: Boolean = false) {
    val merging: Boolean get() = taken >= total
}

/** Steps of the framing assistant. */
enum class FramingPhase {
    /** Hold still: a few frames are read to find the subject. */
    ANALYSING,
    /** Move the phone until the ring meets the target point. */
    AIMING,
    /** On target: the zoom moves to the proposed framing. */
    ZOOMING,
    /** Done: the framing and why it works. */
    FRAMED,
}

/**
 * The framing assistant at work. [plan] is the proposed framing (null while analysing, or when
 * nothing stands out); [magnification] the one to reach; [reason] says why the framing works, or
 * why there is nothing to change.
 */
data class FramingUi(
    val phase: FramingPhase,
    val plan: Framing.Plan? = null,
    val magnification: Float = 1f,
    @param:StringRes val reason: Int? = null,
    /** Shown while aiming: the subject was picked by a touch, not found by ProCam. */
    val touched: Boolean = false,
    val id: Long = SystemClock.uptimeMillis(),
)

/**
 * Where the proposed framing's centre is on the viewfinder right now (fractions, may be outside
 * 0..1), updated with every gyroscope reading while aiming; [aligned] once the ring is on it.
 */
data class AimPoint(val x: Float, val y: Float, val aligned: Boolean)

data class CameraUiState(
    val permissionGranted: Boolean = false,
    val front: Boolean = false,
    val cameraId: String? = null,
    val info: CameraInfo? = null,
    val lenses: List<LensOption> = emptyList(),
    /** Cameras the zoom moves between on this side, as one scale of magnifications. */
    val zoomCameras: List<ZoomCamera> = emptyList(),
    /** 35 mm equivalent focal length at 1x, for the zoom wheel's labels. */
    val focal35AtOne: Float? = null,
    val zoom: Float = 1f,
    val flash: FlashMode = FlashMode.OFF,
    val timer: TimerDelay = TimerDelay.OFF,
    val manual: ManualValues = ManualValues(),
    val photoEv: Int = 0,
    val activeControl: ProControl? = null,
    val focusPoint: NormalizedPoint? = null,
    val focusEventId: Int = 0,
    val aeAfLocked: Boolean = false,
    val capturing: Boolean = false,
    val exposure: ExposureClock? = null,
    val countdown: Int? = null,
    val thumbnail: Thumbnail? = null,
    val lastUri: Uri? = null,
    val message: UiMessage? = null,
    val settings: AppSettings = AppSettings(),
    /** True between a camera (re)configuration and its first frame: the UI holds the last frame. */
    val switching: Boolean = true,
    /** Video modes: the format this camera really records (settings.video stepped down to it). */
    val activeVideo: VideoSpec? = null,
    /** What this camera and the encoders can record: frame rates and codecs per size. */
    val videoSupport: Map<VideoSize, Map<Int, Set<VideoCodec>>> = emptyMap(),
    /** Slow-motion capture rates (120, 240) and codecs per size; empty in Pro video. */
    val slowMotionSupport: Map<VideoSize, Map<Int, Set<VideoCodec>>> = emptyMap(),
    val recording: RecordingClock? = null,
    /** A night shot under way: frames taken so far out of the burst, then the merge. */
    val night: NightProgress? = null,
    /** A burst under way: photos taken so far. */
    val burst: Int? = null,
    /** The framing assistant, while it is open. */
    val framing: FramingUi? = null,
    /** The phone has a gyroscope, which the framing assistant aims with. */
    val hasGyro: Boolean = false,
) {
    /** The framing assistant applies: stills, a gyroscope, nothing under way. */
    val framingAvailable: Boolean
        get() = hasGyro && !mode.video && recording == null && burst == null && night == null && !front


    /**
     * Holding the shutter shoots a burst: in Photo and Pro (JPEG, RAW or both), without night mode
     * or the timer, when the setting is on.
     */
    val burstAvailable: Boolean
        get() = settings.burst && !mode.video && !nightActive && timer == TimerDelay.OFF

    /** Night mode applies: Photo mode with the moon on. */
    val nightActive: Boolean get() = mode == CaptureMode.PHOTO && settings.night

    val mode: CaptureMode get() = settings.mode
    val format: CaptureFormat get() = settings.format

    /**
     * Shape of the stills: the chosen ratio when this camera has JPEGs of that shape. A DNG always
     * holds the whole sensor, so RAW alone is 4:3.
     */
    val photoRatio: AspectRatio
        get() {
            if (effectiveFormat == CaptureFormat.RAW) return AspectRatio.R4_3
            val ratios = info?.photoRatios.orEmpty()
            return settings.photoRatio.takeIf { it in ratios } ?: AspectRatio.R4_3
        }

    /** The JPEG size the next photo will have, as the camera lists it. */
    val photoSize: Size? get() = info?.photoSize(photoRatio)

    /** Shape of what will be recorded: the photo ratio, or the video's. */
    val frameRatio: AspectRatio get() = if (mode.video) activeVideo?.ratio ?: AspectRatio.R16_9 else photoRatio

    /** Size of the frames the viewfinder shows, in the shape of what will be recorded when the camera allows. */
    val previewSize: Size?
        get() {
            val video = activeVideo
            // A high-speed session wants the viewfinder at the recording size.
            if (mode.video && video != null && video.highSpeedFps > 0) return Size(video.width, video.height)
            return info?.previewSize(frameRatio)
        }

    /** Format that will really be written, given what this lens supports. */
    val effectiveFormat: CaptureFormat
        get() = if (format.raw && info?.supportsRaw != true) CaptureFormat.JPEG else format

    /** Magnification relative to the main camera, as shown on the lens buttons. */
    val magnification: Float
        get() = (lenses.firstOrNull { it.cameraId == cameraId && it.zoom == 1f }?.magnification ?: 1f) * zoom

    /** Magnifications the zoom wheel covers; null when the current camera zooms on its own (macro). */
    val zoomRange: ClosedFloatingPointRange<Float>?
        get() = if (zoomCameras.any { it.cameraId == cameraId }) ZoomPlan.range(zoomCameras) else null
}

/** What the camera UI can ask for. Implemented by [CameraViewModel]; faked in previews and tests. */
interface CameraActions {
    fun cycleFlash()
    fun cycleTimer()
    fun toggleNight()
    fun setFormat(format: CaptureFormat)
    fun setMode(mode: CaptureMode)
    fun setActiveControl(control: ProControl?)
    fun setManual(transform: (ManualValues) -> ManualValues)
    fun selectLens(option: LensOption)
    fun onShutter()
    /** The shutter is held past the long-press time: photos follow one another until [stopBurst]. */
    fun startBurst()
    fun stopBurst()
    fun flipCamera()
    fun updateSettings(transform: (AppSettings) -> AppSettings)
    fun notify(@StringRes text: Int)
    /** Zoom to a magnification across the cameras of this side (ultra-wide below 1x, main above). */
    fun setMagnification(magnification: Float)
    /** Plain-text report of the camera's declared capabilities and what it really applies. */
    fun cameraReport(): String
    /** Framing assistant: find the subject, guide the aim, zoom to a better framing. */
    fun startFraming()
    /** Analyse again from where the phone points now. */
    fun reframe()
    fun closeFraming()
}

class CameraViewModel(app: Application) : AndroidViewModel(app), CameraActions {

    private val engine = CameraEngine(app)
    private val saver = MediaSaver(app)
    private val videoFiles = VideoFiles(app)
    /** The file the current recording writes to. */
    private var pendingVideo: PendingVideo? = null
    private var recordingThumb: Thumbnail? = null
    private val store = SettingsStore(app)
    /**
     * Video sizes / rates / codecs per camera. Declared before [_state]: building the initial state
     * reads it, and Kotlin initialises properties in order (1.6.0 crashed at launch in video mode).
     */
    private val supportCache = HashMap<Pair<String, Boolean>, Map<VideoSize, Map<Int, Set<VideoCodec>>>>()
    private val slowCache = HashMap<String, Map<VideoSize, Map<Int, Set<VideoCodec>>>>()

    private val _state = MutableStateFlow(initialState())
    val state: StateFlow<CameraUiState> = _state.asStateFlow()

    val readout: StateFlow<LiveReadout> = engine.readout

    private val _stats = MutableStateFlow<FrameStats?>(null)
    val stats: StateFlow<FrameStats?> = _stats.asStateFlow()

    private val _orientation = MutableStateFlow(0)
    /** Device rotation snapped to 0/90/180/270, for counter-rotating icons. */
    val orientation: StateFlow<Int> = _orientation.asStateFlow()

    private val _zoomRequests = MutableSharedFlow<ZoomRequest>(extraBufferCapacity = 1)
    val zoomRequests: SharedFlow<ZoomRequest> = _zoomRequests.asSharedFlow()

    private val _shutterEvents = MutableSharedFlow<Long>(extraBufferCapacity = 2)
    /** Fires at the moment of capture: drives the viewfinder blink. */
    val shutterEvents: SharedFlow<Long> = _shutterEvents.asSharedFlow()

    /** Supplied by the viewfinder: a small copy of the current preview frame. */
    var frameSource: (() -> Bitmap?)? = null

    private val aimTracker = AimTracker(app)
    private var framingJob: Job? = null
    private val _framingAim = MutableStateFlow<AimPoint?>(null)
    /** The framing assistant's target point while aiming, at the gyroscope's rate (not in [state]). */
    val framingAim: StateFlow<AimPoint?> = _framingAim.asStateFlow()
    /** The proposed framing's centre as found, in radians from the lens axis (right, down). */
    private var aimAngles = 0f to 0f
    /** When the ring came onto the target point; 0 when it is not on it. */
    private var alignedSince = 0L

    private var surface: SurfaceTexture? = null
    private var resumed = false
    /** True while another full-screen surface (the gallery) covers the viewfinder. */
    private var suspended = false
    private val openMutex = Mutex()
    private var openJob: Job? = null
    private var focusResetJob: Job? = null
    private var countdownJob: Job? = null

    /** Exposure product (ISO x seconds) held by the software meter in ISO/shutter priority. */
    private var softExposure: Double? = null

    init {
        _state.value = _state.value.copy(hasGyro = aimTracker.available)
        viewModelScope.launch {
            engine.firstFrame.collect { _state.value = _state.value.copy(switching = false) }
        }
        viewModelScope.launch {
            engine.errors.collect { e ->
                when (e) {
                    CameraEngine.EngineError.RAW_UNAVAILABLE -> showMessage(R.string.msg_raw_unavailable)
                    CameraEngine.EngineError.CAMERA_UNAVAILABLE -> showMessage(R.string.msg_camera_unavailable)
                    CameraEngine.EngineError.CAPTURE_FAILED -> showMessage(R.string.msg_capture_failed)
                }
            }
        }
    }

    private fun initialState(): CameraUiState {
        val catalog = engine.catalog
        val id = catalog.backId ?: catalog.frontId
        val front = id != null && id == catalog.frontId && catalog.backId == null
        val s = CameraUiState(
            front = front,
            cameraId = id,
            info = id?.let { runCatching { catalog.info(it) }.getOrNull() },
            settings = store.load(),
        ).let { withLenses(it, runCatching { catalog.lensOptions(front) }.getOrDefault(emptyList())) }
        // Never let capability probing stop the app from starting: video falls back to 1080p30.
        return runCatching { withVideo(s) }.getOrElse { e ->
            Log.e(TAG, "Video capabilities unavailable", e)
            s.copy(activeVideo = if (s.mode.video) VideoSpec(VideoResolution.FHD, 30, VideoCodec.H264) else null)
        }
    }

    /**
     * Every size / real-time frame rate / codec this camera and the phone's encoders can record.
     * A rate the camera's auto-exposure cannot hold is still offered when the sensor can be driven
     * by hand: ProCam then meters the video itself. In Video (not Pro), a rate the regular stream
     * cannot reach comes from the high-speed mode when it offers a multiple of it (60 from 120),
     * when [highSpeed] allows it (not in Pro, nor when filming for Gyroflow).
     */
    private fun videoSupportFor(info: CameraInfo, highSpeed: Boolean) = supportCache.getOrPut(info.id to highSpeed) {
        (info.videoMaxFps.keys + info.highSpeedRanges.keys).associateWith { size ->
            val regular = info.videoMaxFps[size] ?: 0
            VideoSpec.FRAME_RATES.filter { fps ->
                (fps <= regular && (info.aeSupports(fps) || info.manualSensor)) ||
                    (highSpeed && fps > regular && VideoSpec.highSpeedRateFor(fps, info.highSpeedFixedRates(size)) != null)
            }.associateWith { fps -> VideoCodec.entries.filter { EncoderSupport.supports(it, size, fps) }.toSet() }
                .filterValues { it.isNotEmpty() }
        }.filterValues { it.isNotEmpty() }
    }

    /** Slow-motion rates the high-speed mode offers per size, with the codecs that can take them. */
    private fun slowMotionSupportFor(info: CameraInfo) = slowCache.getOrPut(info.id) {
        info.highSpeedRanges.keys.associateWith { size ->
            info.highSpeedFixedRates(size).filter { it in VideoSpec.SLOW_MOTION_RATES }
                .associateWith { rate -> VideoCodec.entries.filter { EncoderSupport.supports(it, size, rate) }.toSet() }
                .filterValues { it.isNotEmpty() }
        }.filterValues { it.isNotEmpty() }
    }

    /** State with the video format this camera will record: the requested one, or the closest it can do. */
    private fun withVideo(s: CameraUiState): CameraUiState {
        val info = s.info
        if (info == null || !s.mode.video) return s.copy(activeVideo = null)
        // Filming for Gyroflow: only real-time rates of the regular stream, whose frames keep the
        // camera's timestamps (slow motion and 60 from the high-speed mode retime them).
        val gyroflow = s.settings.gyroflow
        val support = videoSupportFor(info, highSpeed = !s.mode.pro && !gyroflow)
        val slow = if (s.mode.pro || gyroflow) emptyMap() else slowMotionSupportFor(info)
        val requested = s.settings.video
        val maxFps = support.mapValues { (_, rates) -> rates.keys.max() }
        val chosen = requested.takeIf { it.slowMotion > 0 }?.let { VideoSpec.resolveSlowMotion(it, slow) }
            ?: VideoSpec.resolve(requested.copy(slowMotion = 0), maxFps) { c, v, f -> support[v]?.get(f)?.contains(c) == true }
            ?: VideoSpec(VideoResolution.FHD, 30, VideoCodec.H264)
        // Which session records it: high speed for slow motion, and for rates only it can reach.
        val highSpeed = when {
            chosen.slowMotion > 0 -> chosen.slowMotion
            chosen.fps > (info.videoMaxFps[chosen.size] ?: 0) ->
                VideoSpec.highSpeedRateFor(chosen.fps, info.highSpeedFixedRates(chosen.size)) ?: 0
            else -> 0
        }
        return s.copy(activeVideo = chosen.copy(highSpeedFps = highSpeed), videoSupport = support, slowMotionSupport = slow)
    }

    // region lifecycle

    fun onPermission(granted: Boolean) {
        mutate(push = false) { it.copy(permissionGranted = granted) }
        requestOpen()
    }

    fun onResume() {
        resumed = true
        requestOpen()
    }

    fun onPause() {
        resumed = false
        closeFraming()
        countdownJob?.cancel()
        requestOpen()
    }

    /** Releases the camera while the gallery covers the viewfinder, and reopens it afterwards. */
    fun setSuspended(value: Boolean) {
        if (suspended == value) return
        suspended = value
        if (value) {
            countdownJob?.cancel()
            closeFraming()
        }
        requestOpen()
    }

    fun hasAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(getApplication(), Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun isShutterKeyActive(): Boolean = !suspended && resumed && _state.value.permissionGranted

    /** Volume and camera keys. Returns false when the viewfinder is not showing. */
    fun onHardwareShutter(): Boolean {
        if (!isShutterKeyActive()) return false
        onShutter()
        return true
    }

    private var keyHold: Job? = null
    private var keyBursting = false

    /**
     * Volume down pressed. Where a burst can be shot, the photo waits for the key: let go before
     * the long-press time and it is one photo; hold it and a burst runs until the key comes up.
     * Elsewhere (video, night, timer) it acts at once, as the other keys do.
     */
    fun onBurstKeyDown(): Boolean {
        if (!isShutterKeyActive()) return false
        val s = _state.value
        if (keyHold != null || keyBursting) return true
        if (!s.burstAvailable || s.capturing || s.recording != null || s.countdown != null) {
            onShutter()
            return true
        }
        keyHold = viewModelScope.launch {
            delay(BURST_HOLD_MS)
            keyHold = null
            keyBursting = true
            startBurst()
        }
        return true
    }

    /** Volume down released: the photo of a short press, or the end of the burst. */
    fun onBurstKeyUp(): Boolean {
        val pending = keyHold
        when {
            pending != null -> {
                pending.cancel()
                keyHold = null
                onShutter()
            }
            keyBursting -> {
                keyBursting = false
                stopBurst()
            }
            else -> return isShutterKeyActive()
        }
        return true
    }

    fun onSurfaceAvailable(texture: SurfaceTexture) {
        surface = texture
        requestOpen()
    }

    fun onSurfaceDestroyed() {
        surface = null
        requestOpen()
    }

    /** Opens or closes the camera to match lifecycle, permission and surface. */
    private fun requestOpen() {
        openJob?.cancel()
        openJob = viewModelScope.launch {
            openMutex.withLock {
                val texture = surface
                val s = _state.value
                val id = s.cameraId
                // Whatever comes next, a recording ends first, and is saved.
                finishRecording()
                if (!resumed || suspended || !s.permissionGranted || texture == null || id == null) {
                    engine.close()
                    return@withLock
                }
                mutate(push = false) { withVideo(it.copy(switching = true)) }
                val now = _state.value
                if (!now.mode.video && now.format.raw && now.info?.supportsRaw != true) showMessage(R.string.msg_raw_unavailable)
                val info = now.info ?: return@withLock
                engine.open(
                    id, texture, now.effectiveFormat, buildParams(now),
                    video = now.activeVideo,
                    previewSize = now.previewSize ?: info.previewSize,
                    stillSize = now.photoSize ?: info.jpegSize,
                    night = now.nightActive,
                )
            }
        }
    }

    override fun onCleared() {
        aimTracker.stop()
        engine.release()
    }

    // endregion

    // region parameters

    /** Applies a state change and keeps the camera request and the priority meter in step. */
    private fun mutate(push: Boolean = true, block: (CameraUiState) -> CameraUiState) {
        val before = _state.value
        val after = block(before)
        _state.value = after
        val wasPriority = meterDriven(before)
        val nowPriority = meterDriven(after)
        if (nowPriority && (!wasPriority || softExposure == null)) softExposure = exposureProduct(before)
        if (!nowPriority) softExposure = null
        if (push) engine.update(buildParams(after))
    }

    /** ProCam's own meter sets the exposure: ISO/shutter priority, or video the AE cannot follow. */
    private fun meterDriven(s: CameraUiState) = isPriority(s) || isSoftAe(s)

    /**
     * Video at a frame rate the camera's auto-exposure cannot hold (some phones cap it at 30 i/s
     * while the sensor streams 60): with ISO and shutter both automatic, ProCam meters the frames
     * and sets them itself, at a fixed frame duration.
     */
    private fun isSoftAe(s: CameraUiState): Boolean {
        val info = s.info ?: return false
        val video = s.activeVideo ?: return false
        // High speed is auto-only: the camera meters there.
        if (!s.mode.video || !info.manualSensor || video.highSpeedFps > 0 || info.aeSupports(video.fps)) return false
        val m = if (s.mode.pro) s.manual else ManualValues()
        return m.iso == null && m.exposureNs == null
    }

    private fun isPriority(s: CameraUiState): Boolean =
        s.mode.pro && s.info?.manualSensor == true &&
            ((s.manual.iso == null) != (s.manual.exposureNs == null))

    private fun exposureProduct(s: CameraUiState): Double {
        val m = s.manual
        if (s.mode.pro && m.iso != null && m.exposureNs != null) return m.iso * m.exposureNs / 1e9
        val r = engine.readout.value
        return if (r.iso > 0 && r.exposureNs > 0) r.iso * r.exposureNs / 1e9 else 100.0 / 60.0
    }

    private fun buildParams(s: CameraUiState): RequestParams {
        val info = s.info
        val pro = s.mode.pro
        val m = if (pro) s.manual else ManualValues()
        var iso = m.iso
        var exposure = m.exposureNs
        val longest = longestShutter(s)
        val video = s.activeVideo
        if (info == null || !info.manualSensor) {
            iso = null
            exposure = null
        } else if (isSoftAe(s) && video != null) {
            val (i, t) = VideoSpec.softExposure(
                softExposure ?: exposureProduct(s), video.fps,
                info.isoRange.lower, info.isoRange.upper, info.exposureRange.lower,
            )
            iso = i
            exposure = t
        } else if (iso != null && exposure == null) {
            val e = softExposure ?: exposureProduct(s)
            exposure = (e / iso * 1e9).toLong()
                .coerceIn(info.exposureRange.lower, minOf(info.exposureRange.upper, longest))
        } else if (iso == null && exposure != null) {
            val e = softExposure ?: exposureProduct(s)
            iso = (e / (exposure / 1e9)).toInt().coerceIn(info.isoRange.lower, info.isoRange.upper)
        }
        return RequestParams(
            zoom = s.zoom,
            iso = iso,
            exposureNs = exposure,
            evIndex = if (pro) m.evIndex else s.photoEv,
            focusDiopters = if (pro) m.focusDiopters else null,
            whiteBalanceK = if (pro) m.whiteBalanceK else null,
            flash = s.flash,
            focusPoint = s.focusPoint,
            aeAfLocked = s.aeAfLocked,
            video = s.mode.video,
            fps = s.activeVideo?.fps ?: 30,
            // Photo mode always stabilises; Pro and video follow the switch, and filming for
            // Gyroflow turns both off.
            ois = s.settings.oisFor(s.mode, info?.hasOisData == true),
            eis = s.settings.eisFor(s.mode),
            oisData = s.mode.video && s.settings.gyroflow && info?.hasOisData == true && s.settings.ois,
        ).let { p ->
            // In video no frame can last longer than 1/fps.
            if (s.mode.video && p.exposureNs != null) p.copy(exposureNs = p.exposureNs.coerceAtMost(longest)) else p
        }
    }

    /** Longest shutter the priority meter may pick: 1/4 s for stills, one frame in video. */
    private fun longestShutter(s: CameraUiState): Long =
        s.activeVideo?.takeIf { s.mode.video }?.frameDurationNs ?: MAX_AUTO_SHUTTER_NS

    override fun setManual(transform: (ManualValues) -> ManualValues) = mutate { it.copy(manual = transform(it.manual)) }

    override fun setActiveControl(control: ProControl?) = mutate(push = false) { it.copy(activeControl = control) }

    fun setPhotoEv(index: Int) = mutate {
        val range = it.info?.evRange
        it.copy(photoEv = if (range == null) 0 else index.coerceIn(range.lower, range.upper))
    }

    override fun setMode(mode: CaptureMode) {
        val s = _state.value
        if (mode == s.mode || s.recording != null) return
        if (mode.video) closeFraming()
        updateSettings { it.copy(mode = mode) }
        mutate {
            // Video lights with the torch or not at all; a flash setting would mean nothing there.
            val flash = if (mode.video && it.flash != FlashMode.TORCH) FlashMode.OFF else it.flash
            it.copy(activeControl = null, flash = flash)
        }
    }

    override fun toggleNight() {
        if (_state.value.mode != CaptureMode.PHOTO) return
        updateSettings { it.copy(night = !it.night) }
    }

    override fun cycleFlash() = mutate {
        val next = if (it.mode.video) {
            if (it.flash == FlashMode.TORCH) FlashMode.OFF else FlashMode.TORCH
        } else {
            FlashMode.entries[(it.flash.ordinal + 1) % FlashMode.entries.size]
        }
        it.copy(flash = next)
    }

    override fun cycleTimer() = mutate(push = false) {
        it.copy(timer = TimerDelay.entries[(it.timer.ordinal + 1) % TimerDelay.entries.size])
    }

    override fun setFormat(format: CaptureFormat) {
        val was = _state.value
        val before = was.effectiveFormat
        updateSettings { it.copy(format = format) }
        val now = _state.value
        if (format.raw && now.info?.supportsRaw != true) showMessage(R.string.msg_raw_unavailable)
        if (now.photoRatio != was.photoRatio) {
            // RAW alone is always 4:3: the viewfinder changes shape.
            mutate(push = false) { it.copy(switching = true) }
            requestOpen()
        } else if (now.effectiveFormat != before) {
            mutate(push = false) { it.copy(switching = true) }
            viewModelScope.launch { openMutex.withLock { engine.reconfigure(now.effectiveFormat, now.nightActive) } }
        }
    }

    override fun cameraReport(): String = engine.report(_state.value.cameraId)

    override fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val before = _state.value
        val next = transform(before.settings)
        mutate { it.copy(settings = next) }
        store.save(next)
        // Photo <-> video changes the preview and the session; so do another video format, the
        // electronic stabilisation (a session parameter) and another photo shape.
        val reopen = before.mode.video != next.mode.video ||
            (next.mode.video && (before.settings.video != next.video || before.settings.gyroflow != next.gyroflow ||
                before.settings.eisFor(next.mode) != next.eisFor(next.mode))) ||
            (!next.mode.video && before.settings.photoRatio != next.photoRatio)
        if (reopen) {
            mutate(push = false) { withVideo(it.copy(switching = true)) }
            requestOpen()
        } else if (!next.mode.video && before.nightActive != _state.value.nightActive) {
            // Night swaps the camera's JPEG for full-size YUV frames to merge: another session.
            mutate(push = false) { it.copy(switching = true) }
            val now = _state.value
            viewModelScope.launch { openMutex.withLock { engine.reconfigure(now.effectiveFormat, now.nightActive) } }
        }
    }

    /** Feeds the light meter: drives ISO/shutter priority and the full-manual meter readout. */
    fun onFrameStats(stats: FrameStats) {
        _stats.value = stats
        val s = _state.value
        val e = softExposure ?: return
        val info = s.info ?: return
        if (!meterDriven(s) || s.capturing || s.aeAfLocked) return
        val m = if (s.mode.pro) s.manual else ManualValues()
        val target = (if (s.mode.pro) m.evIndex else s.photoEv) * info.evStep
        val error = (stats.evOffset - target).coerceIn(-2f, 2f)
        if (abs(error) < METER_DEADBAND_EV) return
        var next = e * 2.0.pow(-error * 0.5)
        val longest = minOf(info.exposureRange.upper, longestShutter(s))
        m.iso?.let { iso ->
            next = next.coerceIn(iso * info.exposureRange.lower / 1e9, iso * longest / 1e9)
        }
        m.exposureNs?.let { t ->
            next = next.coerceIn(info.isoRange.lower * t / 1e9, info.isoRange.upper * t / 1e9)
        }
        if (m.iso == null && m.exposureNs == null) {
            next = next.coerceIn(info.isoRange.lower * info.exposureRange.lower / 1e9, info.isoRange.upper * longest / 1e9)
        }
        if (abs(next - e) / e < 0.01) return
        softExposure = next
        engine.update(buildParams(s))
    }

    // endregion

    // region focus and zoom

    fun onTapFocus(point: NormalizedPoint) {
        focusResetJob?.cancel()
        mutate { it.copy(focusPoint = point, focusEventId = it.focusEventId + 1, aeAfLocked = false, photoEv = 0) }
        engine.triggerAutoFocus()
        focusResetJob = viewModelScope.launch {
            delay(FOCUS_HOLD_MS)
            if (!_state.value.aeAfLocked) mutate { it.copy(focusPoint = null) }
        }
    }

    fun onLockFocus(point: NormalizedPoint) {
        focusResetJob?.cancel()
        mutate { it.copy(focusPoint = point, focusEventId = it.focusEventId + 1, aeAfLocked = true) }
        engine.triggerAutoFocus()
    }

    fun clearFocusLock() {
        focusResetJob?.cancel()
        mutate { it.copy(focusPoint = null, aeAfLocked = false) }
    }

    fun setZoom(zoom: Float) = mutate {
        val info = it.info ?: return@mutate it
        it.copy(zoom = zoom.coerceIn(info.zoomMin, info.zoomMax))
    }

    /**
     * Pinch and zoom wheel: one magnification scale over separate cameras. Crossing a camera's base
     * magnification reopens on that camera (never while recording); a camera outside the scale
     * (a macro module) just zooms itself.
     */
    override fun setMagnification(magnification: Float) {
        val s = _state.value
        val plan = ZoomPlan.choose(s.zoomCameras, s.cameraId, magnification, canSwitch = s.recording == null)
        if (plan == null) {
            val base = s.lenses.firstOrNull { it.cameraId == s.cameraId && it.zoom == 1f }?.magnification ?: 1f
            setZoom(magnification / base)
            return
        }
        val (id, zoom) = plan
        if (id == s.cameraId) setZoom(zoom) else switchCamera(id, zoom)
    }

    /** The lens buttons and the zoom scale they span. */
    private fun withLenses(s: CameraUiState, lenses: List<LensOption>): CameraUiState {
        val catalog = engine.catalog
        val cameras = lenses.filter { !it.macro && it.zoom == 1f }.mapNotNull { lens ->
            runCatching { catalog.info(lens.cameraId) }.getOrNull()?.let { ZoomCamera(lens.cameraId, lens.magnification, it.zoomMin, it.zoomMax) }
        }.distinctBy { it.cameraId }
        val one = cameras.firstOrNull { it.base == 1f }?.let { runCatching { catalog.info(it.cameraId) }.getOrNull() }
        return s.copy(lenses = lenses, zoomCameras = cameras, focal35AtOne = one?.equivalentFocal)
    }

    override fun selectLens(option: LensOption) {
        val s = _state.value
        if (option.cameraId != s.cameraId) {
            // Another camera means another session: not in the middle of a recording.
            if (s.recording == null) switchCamera(option.cameraId, option.zoom)
        }
        else _zoomRequests.tryEmit(ZoomRequest(option.zoom))
    }

    override fun flipCamera() {
        val s = _state.value
        if (s.recording != null) return
        val front = !s.front
        val id = (if (front) engine.catalog.frontId else engine.catalog.backId) ?: return
        closeFraming()
        mutate(push = false) { withLenses(it.copy(front = front), engine.catalog.lensOptions(front)) }
        switchCamera(id, 1f)
    }

    private fun switchCamera(id: String, zoom: Float) {
        val info = engine.catalog.info(id)
        focusResetJob?.cancel()
        mutate(push = false) {
            it.copy(
                cameraId = id,
                info = info,
                zoom = zoom.coerceIn(info.zoomMin, info.zoomMax),
                focusPoint = null,
                aeAfLocked = false,
                manual = clampManual(it.manual, info),
                photoEv = 0,
                switching = true,
            ).let(::withVideo)
        }
        requestOpen()
    }

    private fun clampManual(m: ManualValues, info: CameraInfo) = m.copy(
        iso = m.iso?.coerceIn(info.isoRange.lower, info.isoRange.upper)?.takeIf { info.manualSensor },
        exposureNs = m.exposureNs?.coerceIn(info.exposureRange.lower, info.exposureRange.upper)?.takeIf { info.manualSensor },
        focusDiopters = m.focusDiopters?.coerceIn(0f, info.minFocusDiopters)?.takeIf { info.manualFocus },
        evIndex = m.evIndex.coerceIn(info.evRange.lower, info.evRange.upper),
    )

    fun onDeviceOrientation(degrees: Int) {
        _orientation.value = degrees
    }

    // endregion

    // region capture

    override fun onShutter() {
        val s = _state.value
        if (s.recording != null) {
            stopRecording()
            return
        }
        if (s.countdown != null) {
            countdownJob?.cancel()
            return
        }
        if (s.capturing || s.switching) return
        val action = when {
            s.mode.video -> ::startRecording
            s.nightActive -> ::captureNight
            else -> ::capture
        }
        if (s.timer == TimerDelay.OFF) {
            action()
            return
        }
        countdownJob = viewModelScope.launch {
            try {
                for (i in s.timer.seconds downTo 1) {
                    _state.value = _state.value.copy(countdown = i)
                    delay(1000)
                }
            } finally {
                _state.value = _state.value.copy(countdown = null)
            }
            action()
        }
    }

    /** Night: the burst, its merge, then the files; the progress shows on the viewfinder. */
    private fun captureNight() {
        val s = _state.value
        val info = s.info ?: return
        val orientation = _orientation.value
        val rotation = Geometry.jpegOrientation(info.sensorOrientation, orientation, info.isFront)
        val takenAt = System.currentTimeMillis()
        val thumb = runCatching { frameSource?.invoke() }.getOrNull()
        _state.value = s.copy(capturing = true, night = NightProgress(0, 1))
        _shutterEvents.tryEmit(SystemClock.uptimeMillis())
        viewModelScope.launch {
            val shot = try {
                engine.captureNight { taken, merged, total ->
                    _state.value = _state.value.copy(night = NightProgress(taken, total, merged))
                }
            } catch (e: CancellationException) {
                _state.value = _state.value.copy(capturing = false, night = null)
                throw e
            } catch (e: Throwable) {
                // OutOfMemoryError included: say so rather than end without a picture.
                Log.e(TAG, "Night capture failed", e)
                showMessage(R.string.msg_capture_failed, MediaSaver.reason(e))
                null
            }
            if (shot == null) {
                _state.value = _state.value.copy(capturing = false, night = null)
                return@launch
            }
            _state.value = _state.value.copy(night = _state.value.night?.copy(saving = true))
            val saved = try {
                saver.saveNight(shot, rotation, takenAt, s.settings.jpegQuality)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.e(TAG, "Night save failed", e)
                MediaSaver.Saved(null, null, jpegError = e)
            } finally {
                _state.value = _state.value.copy(capturing = false, night = null)
            }
            if (thumb != null && saved.any != null) _state.value = _state.value.copy(thumbnail = Thumbnail(thumb, orientation, takenAt))
            saved.any?.let { _state.value = _state.value.copy(lastUri = it) }
            reportSave(saved)
            if (saved.jpegError == null && saved.rawError == null && saved.any != null) {
                when {
                    CaptureFormat.JPEG in shot.lost -> showMessage(R.string.msg_night_jpeg_lost)
                    CaptureFormat.RAW in shot.lost -> showMessage(R.string.msg_night_raw_lost)
                }
            }
        }
    }

    private var burstJob: Job? = null
    @Volatile private var burstHeld = false

    /**
     * A burst while the shutter is held (at most [MAX_BURST]), in the photo format: JPEG, RAW or
     * both. The engine pipelines the requests and copies every image out of the camera at once
     * (CameraEngine.burst); here each frame goes to a short queue written in the background. A
     * full queue holds back the camera, so a slow storage slows the burst instead of filling the
     * memory (Open Camera does the same). No flash, no flash metering between frames.
     */
    override fun startBurst() {
        val s = _state.value
        if (!s.burstAvailable || s.capturing || s.switching || s.recording != null || s.countdown != null) {
            onShutter()
            return
        }
        val info = s.info ?: return
        val format = s.effectiveFormat
        val uncompressed = s.settings.uncompressedDng
        val rotation = Geometry.jpegOrientation(info.sensorOrientation, _orientation.value, info.isFront)
        val spec = StillSpec(format, rotation, s.settings.jpegQuality, burst = true)
        val burstStart = System.currentTimeMillis()
        burstHeld = true
        _state.value = s.copy(capturing = true, burst = 0)
        // One flash of the viewfinder for the whole burst: one per frame would strobe.
        _shutterEvents.tryEmit(SystemClock.uptimeMillis())
        burstJob = viewModelScope.launch {
            val queue = Channel<Pair<Int, BurstFrame>>(if (format.raw) BURST_QUEUE_RAW else BURST_QUEUE)
            var saved = 0
            var lastSaved: Uri? = null
            var saveError: Throwable? = null
            val writer = launch(Dispatchers.IO) {
                for ((index, frame) in queue) {
                    try {
                        val result = saver.saveBurst(frame, burstStart, index, uncompressed)
                        result.any?.let {
                            lastSaved = it
                            saved++
                        }
                        (result.jpegError ?: result.rawError)?.let { saveError = it }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Burst frame save failed", e)
                        saveError = e
                    }
                }
            }
            var taken = 0
            try {
                engine.burst(spec, keepGoing = { burstHeld && taken < MAX_BURST }) { frame ->
                    taken++
                    val n = taken
                    withContext(Dispatchers.Main) {
                        val thumb = runCatching { frameSource?.invoke() }.getOrNull()
                        _state.value = _state.value.let { st ->
                            st.copy(burst = n, thumbnail = thumb?.let { Thumbnail(it, _orientation.value, frame.takenAt) } ?: st.thumbnail)
                        }
                    }
                    queue.send(n to frame)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The frames already taken are still written; say why the burst stopped.
                Log.e(TAG, "Burst capture stopped", e)
                showMessage(R.string.msg_capture_failed, MediaSaver.reason(e))
            } finally {
                queue.close()
                burstHeld = false
                _state.value = _state.value.copy(capturing = false, burst = null)
            }
            writer.join()
            lastSaved?.let { _state.value = _state.value.copy(lastUri = it) }
            val error = saveError
            when {
                error != null && MediaSaver.isOutOfSpace(error) -> showMessage(R.string.msg_save_no_space)
                error != null -> _state.value = _state.value.copy(message = UiMessage(R.string.msg_burst_partial, MediaSaver.reason(error), args = listOf(saved, taken)))
                taken > 1 -> _state.value = _state.value.copy(message = UiMessage(R.string.msg_burst_saved, args = listOf(saved)))
            }
        }
    }

    override fun stopBurst() {
        burstHeld = false
    }

    private fun capture() {
        val s = _state.value
        val info = s.info ?: return
        val orientation = _orientation.value
        val rotation = Geometry.jpegOrientation(info.sensorOrientation, orientation, info.isFront)
        val params = buildParams(s)
        val takenAt = System.currentTimeMillis()
        val thumb = runCatching { frameSource?.invoke() }.getOrNull()
        val exposureMs = if (params.manualExposure) (params.exposureNs ?: 0L) / 1_000_000L else 0L
        _state.value = s.copy(
            capturing = true,
            exposure = if (exposureMs >= 500) ExposureClock(SystemClock.uptimeMillis(), exposureMs) else null,
        )
        _shutterEvents.tryEmit(SystemClock.uptimeMillis())

        viewModelScope.launch {
            val frames = try {
                engine.capture(StillSpec(s.effectiveFormat, rotation, s.settings.jpegQuality))
            } catch (e: CancellationException) {
                _state.value = _state.value.copy(capturing = false, exposure = null)
                throw e
            } catch (e: Exception) {
                showMessage(R.string.msg_capture_failed, MediaSaver.reason(e))
                null
            }
            if (frames == null) {
                _state.value = _state.value.copy(capturing = false, exposure = null)
                return@launch
            }
            _state.value = _state.value.copy(capturing = false, exposure = null)
            if (thumb != null) _state.value = _state.value.copy(thumbnail = Thumbnail(thumb, orientation, takenAt))
            val saved = try {
                saver.save(frames, rotation, takenAt, s.settings.uncompressedDng)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MediaSaver.Saved(null, null, jpegError = e)
            }
            saved.any?.let { _state.value = _state.value.copy(lastUri = it) }
            reportSave(saved)
        }
    }

    // endregion

    // region video

    private fun startRecording() {
        val s = _state.value
        val info = s.info ?: return
        if (s.activeVideo == null || s.recording != null) return
        val orientation = _orientation.value
        val hint = Geometry.jpegOrientation(info.sensorOrientation, orientation, info.isFront)
        // Slow motion is silent by design; only real-time video asks for the microphone.
        val slowMotion = (s.activeVideo?.slowMotion ?: 0) > 0
        val audio = hasAudioPermission() && !slowMotion
        val takenAt = System.currentTimeMillis()
        val thumb = runCatching { frameSource?.invoke() }.getOrNull()
        _state.value = s.copy(capturing = true)
        viewModelScope.launch {
            openMutex.withLock {
                val file = try {
                    withContext(Dispatchers.IO) { videoFiles.create(videoFiles.baseName(takenAt), takenAt) }
                } catch (e: CancellationException) {
                    _state.value = _state.value.copy(capturing = false)
                    throw e
                } catch (e: Exception) {
                    _state.value = _state.value.copy(capturing = false)
                    showMessage(if (MediaSaver.isOutOfSpace(e)) R.string.msg_save_no_space else R.string.msg_record_failed, MediaSaver.reason(e))
                    return@withLock
                }
                try {
                    engine.startRecording(file, audio, hint, gyroflow = s.settings.gyroflow)
                } catch (e: CancellationException) {
                    withContext(NonCancellable + Dispatchers.IO) { videoFiles.discard(file) }
                    _state.value = _state.value.copy(capturing = false)
                    throw e
                } catch (e: Exception) {
                    withContext(Dispatchers.IO) { videoFiles.discard(file) }
                    _state.value = _state.value.copy(capturing = false)
                    showMessage(R.string.msg_record_failed, MediaSaver.reason(e))
                    return@withLock
                }
                pendingVideo = file
                recordingThumb = thumb?.let { Thumbnail(it, orientation, takenAt) }
                _state.value = _state.value.copy(capturing = false, recording = RecordingClock(SystemClock.uptimeMillis(), audio))
                if (!audio && !slowMotion) showMessage(R.string.msg_no_audio)
            }
        }
    }

    private fun stopRecording() {
        if (pendingVideo == null) return
        viewModelScope.launch { openMutex.withLock { finishRecording() } }
    }

    /** Stops the recording in progress, if any, and publishes the file (or drops an empty one). */
    private suspend fun finishRecording() {
        val file = pendingVideo ?: return
        pendingVideo = null
        val thumb = recordingThumb
        recordingThumb = null
        _state.value = _state.value.copy(recording = null, capturing = true)
        withContext(NonCancellable) {
            val stopped = engine.stopRecording()
            val ok = stopped.ok
            var motionMissing = false
            withContext(Dispatchers.IO) {
                if (ok) {
                    stopped.gyroflow?.let { motion ->
                        motionMissing = !runCatching { embedGyroflow(file, motion) }
                            .onFailure { Log.w(TAG, "Gyroflow track not written", it) }
                            .getOrDefault(false)
                    }
                    runCatching { videoFiles.publish(file) }
                } else {
                    videoFiles.discard(file)
                }
            }
            if (motionMissing) showMessage(R.string.msg_gyroflow_missing)
            _state.value = _state.value.copy(capturing = false)
            if (ok) {
                _state.value = _state.value.copy(lastUri = file.uri, thumbnail = thumb ?: _state.value.thumbnail)
            } else {
                showMessage(R.string.msg_record_too_short)
            }
        }
    }

    /** Adds the recording's motion to its MP4 for Gyroflow. False when it can't be matched to the frames. */
    private fun embedGyroflow(file: PendingVideo, motion: GyroflowRecording): Boolean {
        val mp4 = DescriptorFile(file.descriptor.fileDescriptor)
        val timing = GyroflowMp4.videoTiming(mp4) ?: return false
        val messages = GyroflowCapture.messages(timing, motion.frames, motion.gyro, motion.accel, motion.camera, motion.ois) ?: return false
        return GyroflowMp4.addTrack(mp4, messages, timing)
    }

    // endregion

    // region framing assistant

    override fun startFraming() {
        if (_state.value.framingAvailable) analyseFraming(null)
    }

    override fun reframe() {
        if (_state.value.framing != null) analyseFraming(null)
    }

    override fun closeFraming() {
        framingJob?.cancel()
        framingJob = null
        aimTracker.stop()
        _framingAim.value = null
        if (_state.value.framing != null) _state.value = _state.value.copy(framing = null)
    }

    /** A touch on the viewfinder while framing: that is the subject to frame. */
    fun onFramingTouch(point: NormalizedPoint) {
        val f = _state.value.framing ?: return
        if (f.phase != FramingPhase.ANALYSING) analyseFraming(point)
    }

    /**
     * Reads a few frames while the phone is still, finds the subject (or takes the one at
     * [touch]), then asks to aim at the proposed framing, or says there is nothing to change.
     */
    private fun analyseFraming(touch: NormalizedPoint?) {
        framingJob?.cancel()
        _framingAim.value = null
        alignedSince = 0L
        _state.value = _state.value.copy(framing = FramingUi(FramingPhase.ANALYSING, touched = touch != null))
        // The gyroscope tells when the phone is still enough to read, then follows the aim.
        aimTracker.start(::onAimMoved)
        framingJob = viewModelScope.launch {
            val started = SystemClock.uptimeMillis()
            val frames = ArrayList<Array<FloatArray>>()
            while (frames.size < FRAMING_FRAMES) {
                delay(FRAMING_FRAME_GAP_MS)
                if (_state.value.switching) continue
                // A frame taken while the phone swings is blurred and elsewhere: start again once still.
                if (aimTracker.speed > FRAMING_STEADY) {
                    frames.clear()
                    continue
                }
                val bmp = runCatching { frameSource?.invoke() }.getOrNull() ?: continue
                frames += withContext(Dispatchers.Default) {
                    val px = IntArray(bmp.width * bmp.height)
                    bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
                    Framing.grid(px, bmp.width, bmp.height)
                }
            }
            // The plan describes the view as of now: the turn is counted from here.
            aimTracker.reset()
            val s = _state.value
            val magnification = s.magnification
            val maxZoom = minOf(MAX_FRAMING_ZOOM, (s.zoomRange?.endInclusive ?: magnification) / magnification)
            val plan = withContext(Dispatchers.Default) {
                val saliency = Framing.saliency(frames)
                val subject = if (touch != null) Framing.subjectAt(saliency, touch.x, touch.y) else Framing.subject(saliency)
                subject?.let { Framing.plan(it, maxZoom) }
            }
            // The scan reads as a scan: never a flash.
            delay((FRAMING_MIN_MS - (SystemClock.uptimeMillis() - started)).coerceAtLeast(0))
            val current = _state.value.framing ?: return@launch
            when {
                plan == null || (plan.alreadyGood && touch == null) -> {
                    aimTracker.stop()
                    _state.value = _state.value.copy(
                        framing = current.copy(
                            phase = FramingPhase.FRAMED,
                            plan = null,
                            reason = if (plan == null) R.string.framing_none else R.string.framing_good,
                        ),
                    )
                }
                else -> {
                    val aspect = previewAspect(s)
                    aimAngles = Framing.angles(plan.aimX, plan.aimY, focalWidths(s), aspect)
                    _state.value = _state.value.copy(
                        framing = current.copy(
                            phase = FramingPhase.AIMING,
                            plan = plan,
                            magnification = magnification * plan.zoom,
                            reason = framingReason(plan),
                        ),
                    )
                    onAimMoved()
                }
            }
        }
    }

    /** Each gyroscope reading while aiming: where the target is now, and whether the ring is on it. */
    private fun onAimMoved() {
        val f = _state.value.framing ?: return
        if (f.phase != FramingPhase.AIMING) return
        val s = _state.value
        val aspect = previewAspect(s)
        val (x, y) = Framing.project(aimAngles.first, aimAngles.second, aimTracker.yaw, aimTracker.pitch, focalWidths(s), aspect)
        // Distance in frame widths, the same on both axes.
        val dx = x - 0.5f
        val dy = (y - 0.5f) / aspect
        val aligned = dx * dx + dy * dy < FRAMING_ALIGN * FRAMING_ALIGN
        _framingAim.value = AimPoint(x, y, aligned)
        val now = SystemClock.uptimeMillis()
        when {
            !aligned -> alignedSince = 0L
            alignedSince == 0L -> alignedSince = now
            now - alignedSince >= FRAMING_ALIGN_HOLD_MS -> zoomToFraming()
        }
    }

    /** On target: the zoom glides (evenly, in ratio) to the proposed framing. */
    private fun zoomToFraming() {
        val f = _state.value.framing ?: return
        aimTracker.stop()
        _framingAim.value = null
        _state.value = _state.value.copy(framing = f.copy(phase = FramingPhase.ZOOMING))
        framingJob?.cancel()
        framingJob = viewModelScope.launch {
            val from = _state.value.magnification
            val to = f.magnification
            if (abs(to / from - 1f) > 0.01f) {
                val steps = (FRAMING_ZOOM_MS / FRAME_MS).toInt()
                for (i in 1..steps) {
                    val t = i.toFloat() / steps
                    val eased = if (t < 0.5f) 2 * t * t else 1 - (-2 * t + 2).pow(2) / 2
                    setMagnification(from * (to / from).pow(eased))
                    delay(FRAME_MS)
                }
            }
            _state.value.framing?.let { _state.value = _state.value.copy(framing = it.copy(phase = FramingPhase.FRAMED)) }
        }
    }

    private fun framingReason(plan: Framing.Plan): Int = when {
        plan.rule == Framing.Rule.CENTRE && plan.zooms -> R.string.framing_reason_centre_zoom
        plan.rule == Framing.Rule.CENTRE -> R.string.framing_reason_centre
        plan.zooms -> R.string.framing_reason_thirds_zoom
        else -> R.string.framing_reason_thirds
    }

    /** The viewfinder's width / height (3:4 for stills). */
    private fun previewAspect(s: CameraUiState): Float =
        s.previewSize?.let { it.height.toFloat() / it.width } ?: 0.75f

    /** The current focal length in viewfinder widths. */
    private fun focalWidths(s: CameraUiState): Float =
        Framing.focalWidths((s.focal35AtOne ?: DEFAULT_FOCAL_35) * s.magnification, previewAspect(s))

    // endregion

    private fun showMessage(@StringRes text: Int, detail: String? = null) {
        _state.value = _state.value.copy(message = UiMessage(text, detail))
    }

    /** Says exactly what was and was not saved, with the cause, instead of a generic failure. */
    private fun reportSave(saved: MediaSaver.Saved) {
        val error = saved.jpegError ?: saved.rawError ?: return
        when {
            MediaSaver.isOutOfSpace(error) -> showMessage(R.string.msg_save_no_space)
            saved.any == null -> showMessage(R.string.msg_save_failed, MediaSaver.reason(error))
            saved.rawError != null -> showMessage(R.string.msg_raw_save_failed, MediaSaver.reason(saved.rawError))
            else -> showMessage(R.string.msg_jpeg_save_failed, MediaSaver.reason(saved.jpegError))
        }
    }

    override fun notify(@StringRes text: Int) = showMessage(text)

    fun dismissMessage(id: Long) {
        if (_state.value.message?.id == id) _state.value = _state.value.copy(message = null)
    }

    companion object {
        private const val TAG = "ProCamVM"
        /** Longest shutter speed the priority meter picks on its own: 1/4 s. */
        private const val MAX_AUTO_SHUTTER_NS = 250_000_000L
        private const val METER_DEADBAND_EV = 0.12f
        private const val FOCUS_HOLD_MS = 6_000L
        /** Held this long, the shutter (on screen or volume down) starts a burst. */
        const val BURST_HOLD_MS = 350L
        /** Longest burst; and JPEGs waiting for the storage before the burst slows to its pace. */
        private const val MAX_BURST = 200
        /** Frames waiting for the storage: about 30 MB of JPEGs, or 75 MB of RAW (25 MB each). */
        private const val BURST_QUEUE = 6
        private const val BURST_QUEUE_RAW = 3
        /** Framing assistant: frames averaged, their spacing, and the scan's shortest length. */
        private const val FRAMING_FRAMES = 3
        private const val FRAMING_FRAME_GAP_MS = 150L
        private const val FRAMING_MIN_MS = 1_100L
        /** Turning faster than this (rad/s), the phone is not still enough to read the scene. */
        private const val FRAMING_STEADY = 0.35f
        /** The ring is on the target within this distance (frame widths), held this long. */
        private const val FRAMING_ALIGN = 0.045f
        private const val FRAMING_ALIGN_HOLD_MS = 250L
        /** At most this much closer: further, the digital zoom costs too much detail. */
        private const val MAX_FRAMING_ZOOM = 4f
        private const val FRAMING_ZOOM_MS = 700L
        private const val FRAME_MS = 16L
        /** 35 mm-equivalent focal length when the camera does not say: a typical main camera. */
        private const val DEFAULT_FOCAL_35 = 24f
    }
}
