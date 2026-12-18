package com.procam.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.AudioManager
import android.media.MediaActionSound
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.procam.R
import com.procam.camera.CameraEngine
import com.procam.camera.CameraInfo
import com.procam.camera.CaptureFormat
import com.procam.camera.CaptureMode
import com.procam.camera.FlashMode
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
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
)

/** A long exposure in progress, so the shutter ring can show it on the same clock. */
data class ExposureClock(val startedAt: Long, val durationMs: Long)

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

data class CameraUiState(
    val permissionGranted: Boolean = false,
    val front: Boolean = false,
    val cameraId: String? = null,
    val info: CameraInfo? = null,
    val lenses: List<LensOption> = emptyList(),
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
) {
    val mode: CaptureMode get() = settings.mode
    val format: CaptureFormat get() = settings.format

    /** Format that will really be written, given what this lens supports. */
    val effectiveFormat: CaptureFormat
        get() = if (format.raw && info?.supportsRaw != true) CaptureFormat.JPEG else format

    /** Magnification relative to the main camera, as shown on the lens buttons. */
    val magnification: Float
        get() = (lenses.firstOrNull { it.cameraId == cameraId && it.zoom == 1f }?.magnification ?: 1f) * zoom
}

/** What the camera UI can ask for. Implemented by [CameraViewModel]; faked in previews and tests. */
interface CameraActions {
    fun cycleFlash()
    fun cycleTimer()
    fun setFormat(format: CaptureFormat)
    fun setMode(mode: CaptureMode)
    fun setActiveControl(control: ProControl?)
    fun setManual(transform: (ManualValues) -> ManualValues)
    fun selectLens(option: LensOption)
    fun onShutter()
    fun flipCamera()
    fun updateSettings(transform: (AppSettings) -> AppSettings)
    fun notify(@StringRes text: Int)
}

class CameraViewModel(app: Application) : AndroidViewModel(app), CameraActions {

    private val engine = CameraEngine(app)
    private val saver = MediaSaver(app)
    private val store = SettingsStore(app)
    private val sound = MediaActionSound().apply { load(MediaActionSound.SHUTTER_CLICK) }
    private val audio = app.getSystemService(AudioManager::class.java)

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
        return CameraUiState(
            front = front,
            cameraId = id,
            info = id?.let { runCatching { catalog.info(it) }.getOrNull() },
            lenses = runCatching { catalog.lensOptions(front) }.getOrDefault(emptyList()),
            settings = store.load(),
        )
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
        countdownJob?.cancel()
        requestOpen()
    }

    /** Releases the camera while the gallery covers the viewfinder, and reopens it afterwards. */
    fun setSuspended(value: Boolean) {
        if (suspended == value) return
        suspended = value
        if (value) countdownJob?.cancel()
        requestOpen()
    }

    fun isShutterKeyActive(): Boolean = !suspended && resumed && _state.value.permissionGranted

    /** Volume and camera keys. Returns false when the viewfinder is not showing. */
    fun onHardwareShutter(): Boolean {
        if (suspended || !resumed || !_state.value.permissionGranted) return false
        onShutter()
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
                if (!resumed || suspended || !s.permissionGranted || texture == null || id == null) {
                    engine.close()
                    return@withLock
                }
                mutate(push = false) { it.copy(switching = true) }
                if (s.format.raw && s.info?.supportsRaw != true) showMessage(R.string.msg_raw_unavailable)
                engine.open(id, texture, s.effectiveFormat, buildParams(_state.value))
            }
        }
    }

    override fun onCleared() {
        engine.release()
        sound.release()
    }

    // endregion

    // region parameters

    /** Applies a state change and keeps the camera request and the priority meter in step. */
    private fun mutate(push: Boolean = true, block: (CameraUiState) -> CameraUiState) {
        val before = _state.value
        val after = block(before)
        _state.value = after
        val wasPriority = isPriority(before)
        val nowPriority = isPriority(after)
        if (nowPriority && (!wasPriority || softExposure == null)) softExposure = exposureProduct(before)
        if (!nowPriority) softExposure = null
        if (push) engine.update(buildParams(after))
    }

    private fun isPriority(s: CameraUiState): Boolean =
        s.mode == CaptureMode.PRO && s.info?.manualSensor == true &&
            ((s.manual.iso == null) != (s.manual.exposureNs == null))

    private fun exposureProduct(s: CameraUiState): Double {
        val m = s.manual
        if (s.mode == CaptureMode.PRO && m.iso != null && m.exposureNs != null) return m.iso * m.exposureNs / 1e9
        val r = engine.readout.value
        return if (r.iso > 0 && r.exposureNs > 0) r.iso * r.exposureNs / 1e9 else 100.0 / 60.0
    }

    private fun buildParams(s: CameraUiState): RequestParams {
        val info = s.info
        val pro = s.mode == CaptureMode.PRO
        val m = if (pro) s.manual else ManualValues()
        var iso = m.iso
        var exposure = m.exposureNs
        if (info == null || !info.manualSensor) {
            iso = null
            exposure = null
        } else if (iso != null && exposure == null) {
            val e = softExposure ?: exposureProduct(s)
            exposure = (e / iso * 1e9).toLong()
                .coerceIn(info.exposureRange.lower, minOf(info.exposureRange.upper, MAX_AUTO_SHUTTER_NS))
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
        )
    }

    override fun setManual(transform: (ManualValues) -> ManualValues) = mutate { it.copy(manual = transform(it.manual)) }

    override fun setActiveControl(control: ProControl?) = mutate(push = false) { it.copy(activeControl = control) }

    fun setPhotoEv(index: Int) = mutate {
        val range = it.info?.evRange
        it.copy(photoEv = if (range == null) 0 else index.coerceIn(range.lower, range.upper))
    }

    override fun setMode(mode: CaptureMode) {
        if (mode == _state.value.mode) return
        updateSettings { it.copy(mode = mode) }
        mutate { it.copy(activeControl = null) }
    }

    override fun cycleFlash() = mutate {
        val next = FlashMode.entries[(it.flash.ordinal + 1) % FlashMode.entries.size]
        it.copy(flash = next)
    }

    override fun cycleTimer() = mutate(push = false) {
        it.copy(timer = TimerDelay.entries[(it.timer.ordinal + 1) % TimerDelay.entries.size])
    }

    override fun setFormat(format: CaptureFormat) {
        val before = _state.value.effectiveFormat
        updateSettings { it.copy(format = format) }
        val now = _state.value
        if (format.raw && now.info?.supportsRaw != true) showMessage(R.string.msg_raw_unavailable)
        if (now.effectiveFormat != before) {
            mutate(push = false) { it.copy(switching = true) }
            viewModelScope.launch { openMutex.withLock { engine.reconfigure(now.effectiveFormat) } }
        }
    }

    override fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val next = transform(_state.value.settings)
        mutate { it.copy(settings = next) }
        store.save(next)
    }

    /** Feeds the light meter: drives ISO/shutter priority and the full-manual meter readout. */
    fun onFrameStats(stats: FrameStats) {
        _stats.value = stats
        val s = _state.value
        val e = softExposure ?: return
        val info = s.info ?: return
        if (!isPriority(s) || s.capturing || s.aeAfLocked) return
        val target = s.manual.evIndex * info.evStep
        val error = (stats.evOffset - target).coerceIn(-2f, 2f)
        if (abs(error) < METER_DEADBAND_EV) return
        var next = e * 2.0.pow(-error * 0.5)
        s.manual.iso?.let { iso ->
            next = next.coerceIn(iso * info.exposureRange.lower / 1e9, iso * minOf(info.exposureRange.upper, MAX_AUTO_SHUTTER_NS) / 1e9)
        }
        s.manual.exposureNs?.let { t ->
            next = next.coerceIn(info.isoRange.lower * t / 1e9, info.isoRange.upper * t / 1e9)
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

    override fun selectLens(option: LensOption) {
        val s = _state.value
        if (option.cameraId != s.cameraId) switchCamera(option.cameraId, option.zoom)
        else _zoomRequests.tryEmit(ZoomRequest(option.zoom))
    }

    override fun flipCamera() {
        val s = _state.value
        val front = !s.front
        val id = (if (front) engine.catalog.frontId else engine.catalog.backId) ?: return
        mutate(push = false) { it.copy(front = front, lenses = engine.catalog.lensOptions(front)) }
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
            )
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
        if (s.countdown != null) {
            countdownJob?.cancel()
            return
        }
        if (s.capturing || s.switching) return
        if (s.timer == TimerDelay.OFF) {
            capture()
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
            capture()
        }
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
        if (shouldPlayShutterSound(s.settings.shutterSound)) sound.play(MediaActionSound.SHUTTER_CLICK)
        _shutterEvents.tryEmit(SystemClock.uptimeMillis())

        viewModelScope.launch {
            val frames = try {
                engine.capture(StillSpec(s.effectiveFormat, rotation, s.settings.jpegQuality))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showMessage(R.string.msg_capture_failed, MediaSaver.reason(e))
                null
            } finally {
                _state.value = _state.value.copy(capturing = false, exposure = null)
            }
            if (frames == null) return@launch
            if (thumb != null) _state.value = _state.value.copy(thumbnail = Thumbnail(thumb, orientation, takenAt))
            val saved = try {
                saver.save(frames, rotation, takenAt)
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

    /**
     * Silent and vibrate modes mute the shutter, except where the law requires the sound (the
     * system reports it through mustPlayShutterSound).
     */
    private fun shouldPlayShutterSound(enabled: Boolean): Boolean {
        if (Build.VERSION.SDK_INT >= 33 && MediaActionSound.mustPlayShutterSound()) return true
        return enabled && audio?.ringerMode == AudioManager.RINGER_MODE_NORMAL
    }

    override fun notify(@StringRes text: Int) = showMessage(text)

    fun dismissMessage(id: Long) {
        if (_state.value.message?.id == id) _state.value = _state.value.copy(message = null)
    }

    companion object {
        /** Longest shutter speed the priority meter picks on its own: 1/4 s. */
        private const val MAX_AUTO_SHUTTER_NS = 250_000_000L
        private const val METER_DEADBAND_EV = 0.12f
        private const val FOCUS_HOLD_MS = 6_000L
    }
}
