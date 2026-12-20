package com.procam.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraConstrainedHighSpeedCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.RggbChannelVector
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Images and metadata of one still capture. The caller must close the images. */
class StillFrames(
    val jpeg: Image?,
    val raw: Image?,
    val result: TotalCaptureResult,
    val characteristics: CameraCharacteristics,
    /** Characteristics of the physical sensor that produced the frame, on a logical multi-camera. */
    val physicalCharacteristics: CameraCharacteristics? = null,
) {
    fun close() {
        runCatching { jpeg?.close() }
        runCatching { raw?.close() }
    }
}

/**
 * A night burst merged: the RAW merge (with the reference frame, still open, for the DNG's
 * metadata), the YUV merge for the JPEG, and the reference frame's result.
 */
class NightShot(
    val raw: BayerNightMerge?,
    val rawReference: Image?,
    val yuv: YuvNightMerge?,
    val result: TotalCaptureResult,
    val characteristics: CameraCharacteristics,
    val physicalCharacteristics: CameraCharacteristics?,
    val plan: NightPlan,
    /** Formats asked for whose images the camera dropped: saved without them. */
    val lost: List<CaptureFormat> = emptyList(),
) {
    fun close() {
        runCatching { rawReference?.close() }
    }
}

data class StillSpec(
    val format: CaptureFormat,
    val jpegOrientation: Int,
    val jpegQuality: Int,
    /** A frame of a burst: no flash and no flash metering first, so the frames follow at pace. */
    val burst: Boolean = false,
)

/**
 * Camera2 engine. Every camera call runs on one handler thread (also used as the coroutine
 * dispatcher), so state is never touched from two threads at once.
 */
class CameraEngine(context: Context) {

    private val appContext = context.applicationContext
    private val manager = context.applicationContext.getSystemService(CameraManager::class.java)
    val catalog = LensCatalog(manager)

    private val thread = HandlerThread("ProCamCamera").apply { start() }
    private val handler = Handler(thread.looper)
    private val dispatcher = handler.asCoroutineDispatcher("camera")
    private val executor = Executor { handler.post(it) }
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var jpegReader: ImageReader? = null
    /** Night mode: full-size YUV frames to merge for the JPEG (in place of the camera's JPEG). */
    private var yuvReader: ImageReader? = null
    /** The stills session is the night one (YUV + RAW bursts). */
    private var night = false
    /** Where night frames go while a burst runs. */
    @Volatile private var nightSink: kotlinx.coroutines.channels.SendChannel<Any>? = null
    private var rawReader: ImageReader? = null
    private var previewSurface: Surface? = null
    /** Video modes: the recorder's persistent input surface, part of the session from the start. */
    private var recordSurface: Surface? = null
    private var recorder: MediaRecorder? = null
    /** High-speed 60 fps: keeps every other camera frame for the encoder. */
    private var dropper: FrameDropper? = null
    /** What the camera writes recorded frames to: the recorder's surface, or the dropper's input. */
    private var cameraRecordTarget: Surface? = null
    private var videoSpec: VideoSpec? = null
    private var recording = false
    /** Gyroflow mode: the frames' capture results and the motion samples of the current recording. */
    private var frameLog: ArrayList<FrameRecord>? = null
    /** Lens OIS shifts (active-array pixels) during the recording, when the camera reports them. */
    private var oisLog: MotionSeries? = null
    private var motionLog: MotionLog? = null
    private var gyroflowCamera: GyroflowCamera? = null
    /** Added to camera timestamps to put them on the sensors' clock (0 with a REALTIME source). */
    private var cameraClockOffsetNs = 0L
    /** JPEG size of the stills session, from the chosen aspect ratio. */
    private var jpegSize: Size? = null
    /** Last frame's result, for the capability report ("what the camera really does"). */
    @Volatile private var lastResult: CaptureResult? = null
    private var characteristics: CameraCharacteristics? = null
    private var info: CameraInfo? = null
    private var colorModel: ColorTemperatureModel? = null
    private var lastAutoCcm: ColorSpaceTransform? = null
    private var lastAutoGains: RggbChannelVector? = null
    private var pending: PendingStill? = null
    private var awaitingFirstFrame = false
    private var lastReadoutAt = 0L
    private var lastKelvinAt = 0L
    private var lastKelvin = 5500

    private val paramsFlow = MutableStateFlow(RequestParams())

    private val _readout = MutableStateFlow(LiveReadout())
    val readout: StateFlow<LiveReadout> = _readout.asStateFlow()

    private val _firstFrame = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** Emits when the first preview frame of a new session has been delivered. */
    val firstFrame: SharedFlow<Unit> = _firstFrame.asSharedFlow()

    private val _errors = MutableSharedFlow<EngineError>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val errors: SharedFlow<EngineError> = _errors.asSharedFlow()

    private val results = MutableSharedFlow<CaptureResult>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Format the open session can actually deliver (RAW may be unavailable). */
    @Volatile var sessionFormat: CaptureFormat? = null
        private set

    enum class EngineError { CAMERA_UNAVAILABLE, RAW_UNAVAILABLE, CAPTURE_FAILED }

    init {
        scope.launch {
            // Conflated: a burst of dial ticks results in one repeating request per camera turn.
            paramsFlow.collect { startRepeating() }
        }
    }

    // region lifecycle

    /**
     * Opens [cameraId] for stills in [format] at [stillSize], or for video when [video] is set,
     * with a viewfinder of [previewSize].
     */
    suspend fun open(
        cameraId: String,
        texture: SurfaceTexture,
        format: CaptureFormat,
        params: RequestParams,
        video: VideoSpec?,
        previewSize: Size,
        stillSize: Size,
        night: Boolean = false,
    ) =
        withContext(dispatcher) {
            closeInternal()
            val camInfo = catalog.info(cameraId)
            info = camInfo
            characteristics = catalog.characteristics(cameraId)
            colorModel = ColorTemperatureModel.from(characteristics!!)
            lastAutoCcm = null
            paramsFlow.value = params
            videoSpec = video
            this@CameraEngine.night = night && video == null
            jpegSize = stillSize
            texture.setDefaultBufferSize(previewSize.width, previewSize.height)
            previewSurface = Surface(texture)
            try {
                device = openDevice(cameraId)
                createSession(format)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "open failed", e)
                _errors.tryEmit(EngineError.CAMERA_UNAVAILABLE)
                closeInternal()
            }
        }

    suspend fun reconfigure(format: CaptureFormat, night: Boolean = this.night) = withContext(dispatcher) {
        if (device == null || videoSpec != null) return@withContext
        this@CameraEngine.night = night
        try {
            createSession(format)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "reconfigure failed", e)
            _errors.tryEmit(EngineError.CAMERA_UNAVAILABLE)
        }
    }

    suspend fun close() = withContext(dispatcher) { closeInternal() }

    fun release() {
        scope.launch {
            closeInternal()
            scope.cancel()
            thread.quitSafely()
        }
    }

    private fun closeInternal() {
        pending?.fail(CancellationException("Camera closed"))
        pending = null
        recorder?.let { r ->
            runCatching { r.stop() }
            r.release()
        }
        recorder = null
        recording = false
        takeGyroflow()
        runCatching { session?.close() }
        session = null
        runCatching { device?.close() }
        device = null
        runCatching { jpegReader?.close() }
        jpegReader = null
        runCatching { yuvReader?.close() }
        yuvReader = null
        runCatching { rawReader?.close() }
        rawReader = null
        runCatching { previewSurface?.release() }
        previewSurface = null
        runCatching { recordSurface?.release() }
        recordSurface = null
        dropper?.release()
        dropper = null
        cameraRecordTarget = null
        sessionFormat = null
    }

    @SuppressLint("MissingPermission") // The UI only opens the camera once permission is granted.
    private suspend fun openDevice(id: String): CameraDevice = suspendCancellableCoroutine { cont ->
        manager.openCamera(id, executor, object : CameraDevice.StateCallback() {
            override fun onOpened(camera: CameraDevice) {
                if (cont.isActive) cont.resume(camera) else camera.close()
            }

            override fun onDisconnected(camera: CameraDevice) {
                camera.close()
                if (device === camera) {
                    device = null
                    session = null
                    _errors.tryEmit(EngineError.CAMERA_UNAVAILABLE)
                }
                if (cont.isActive) cont.resumeWithException(CameraAccessException(CameraAccessException.CAMERA_DISCONNECTED))
            }

            override fun onError(camera: CameraDevice, error: Int) {
                camera.close()
                if (device === camera) {
                    device = null
                    session = null
                    _errors.tryEmit(EngineError.CAMERA_UNAVAILABLE)
                }
                if (cont.isActive) cont.resumeWithException(CameraAccessException(CameraAccessException.CAMERA_ERROR, "error $error"))
            }
        })
    }

    private suspend fun createSession(format: CaptureFormat) {
        val dev = device ?: return
        val camInfo = info ?: return
        val preview = previewSurface ?: return
        videoSpec?.let { spec ->
            if (spec.highSpeedFps > 0) createHighSpeedSession(dev, preview, spec) else createVideoSession(dev, preview, spec)
            return
        }
        val oldJpeg = jpegReader
        val oldRaw = rawReader
        runCatching { session?.stopRepeating() }

        var wantRaw = format.raw && camInfo.supportsRaw
        if (format.raw && !camInfo.supportsRaw) _errors.tryEmit(EngineError.RAW_UNAVAILABLE)

        val oldYuv = yuvReader
        suspend fun attempt(raw: Boolean): CameraCaptureSession {
            val wantPicture = format.jpeg || !raw
            jpegReader = if (wantPicture && !night) {
                val size = jpegSize ?: camInfo.jpegSize
                ImageReader.newInstance(size.width, size.height, ImageFormat.JPEG, 3)
                    .also { it.setOnImageAvailableListener(::onImageAvailable, handler) }
            } else null
            // Night: the JPEG comes from merged YUV frames, at the photo's size when the camera gives it.
            yuvReader = if (wantPicture && night) {
                val size = nightYuvSize(camInfo, jpegSize ?: camInfo.jpegSize)
                ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, NIGHT_BUFFERS)
                    .also { it.setOnImageAvailableListener(::onImageAvailable, handler) }
            } else null
            rawReader = if (raw) {
                val size = camInfo.rawSize!!
                ImageReader.newInstance(size.width, size.height, ImageFormat.RAW_SENSOR, if (night) NIGHT_BUFFERS else 3)
                    .also { it.setOnImageAvailableListener(::onImageAvailable, handler) }
            } else null
            val outputs = listOfNotNull(preview, jpegReader?.surface, yuvReader?.surface, rawReader?.surface).map { OutputConfiguration(it) }
            return suspendCancellableCoroutine { cont ->
                dev.createCaptureSession(
                    SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outputs, executor,
                        object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(s: CameraCaptureSession) {
                                if (cont.isActive) cont.resume(s) else s.close()
                            }

                            override fun onConfigureFailed(s: CameraCaptureSession) {
                                if (cont.isActive) cont.resumeWithException(IllegalStateException("Session configuration failed"))
                            }
                        })
                )
            }
        }

        session = try {
            attempt(wantRaw)
        } catch (e: IllegalStateException) {
            if (!wantRaw) throw e
            // Some devices refuse preview + JPEG + RAW together: keep shooting JPEG.
            runCatching { jpegReader?.close() }
            runCatching { yuvReader?.close() }
            runCatching { rawReader?.close() }
            wantRaw = false
            _errors.tryEmit(EngineError.RAW_UNAVAILABLE)
            attempt(false)
        }
        runCatching { oldJpeg?.close() }
        runCatching { oldYuv?.close() }
        runCatching { oldRaw?.close() }
        val picture = jpegReader != null || yuvReader != null
        sessionFormat = when {
            wantRaw && picture -> CaptureFormat.RAW_JPEG
            wantRaw -> CaptureFormat.RAW
            else -> CaptureFormat.JPEG
        }
        awaitingFirstFrame = true
        startRepeating()
    }

    /** Preview + the recorder's persistent surface, with the frame rate as a session parameter. */
    private suspend fun createVideoSession(dev: CameraDevice, preview: Surface, spec: VideoSpec) {
        runCatching { session?.stopRepeating() }
        val surface = MediaCodec.createPersistentInputSurface()
        Recorders.prime(appContext, surface, spec)
        recordSurface = surface
        cameraRecordTarget = surface
        val outputs = listOf(OutputConfiguration(preview), OutputConfiguration(surface))
        session = suspendCancellableCoroutine { cont ->
            val config = SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outputs, executor,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        if (cont.isActive) cont.resume(s) else s.close()
                    }

                    override fun onConfigureFailed(s: CameraCaptureSession) {
                        if (cont.isActive) cont.resumeWithException(IllegalStateException("Video session configuration failed"))
                    }
                })
            runCatching {
                val b = dev.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
                apply(b, paramsFlow.value, still = false)
                config.sessionParameters = b.build()
            }
            dev.createCaptureSession(config)
        }
        sessionFormat = null
        awaitingFirstFrame = true
        startRepeating()
    }

    // endregion

    /**
     * Constrained high-speed session: the viewfinder and one recording target, both at the video
     * size. Slow motion writes straight to the recorder; real-time 60 fps goes through a
     * [FrameDropper] that keeps every other frame of the 120 the camera delivers.
     */
    private suspend fun createHighSpeedSession(dev: CameraDevice, preview: Surface, spec: VideoSpec) {
        runCatching { session?.stopRepeating() }
        val surface = MediaCodec.createPersistentInputSurface()
        Recorders.prime(appContext, surface, spec)
        recordSurface = surface
        val target = if (spec.slowMotion > 0) {
            surface
        } else {
            FrameDropper(spec.width, spec.height, spec.fps).also { dropper = it }.input
        }
        cameraRecordTarget = target
        val outputs = listOf(OutputConfiguration(preview), OutputConfiguration(target))
        session = suspendCancellableCoroutine { cont ->
            dev.createCaptureSession(
                SessionConfiguration(SessionConfiguration.SESSION_HIGH_SPEED, outputs, executor,
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(s: CameraCaptureSession) {
                            if (cont.isActive) cont.resume(s) else s.close()
                        }

                        override fun onConfigureFailed(s: CameraCaptureSession) {
                            if (cont.isActive) cont.resumeWithException(IllegalStateException("High-speed session configuration failed"))
                        }
                    }),
            )
        }
        sessionFormat = null
        awaitingFirstFrame = true
        startRepeating()
    }

    /**
     * High-speed requests: automatic exposure, focus and white balance only (the camera allows
     * nothing manual at these rates). While recording, the fixed rate on both outputs; otherwise
     * the viewfinder alone at the variable rate the camera offers for preview.
     */
    private fun startHighSpeedRepeating(s: CameraConstrainedHighSpeedCaptureSession, dev: CameraDevice, preview: Surface, spec: VideoSpec) {
        val camInfo = info ?: return
        val ranges = camInfo.highSpeedRanges[spec.size].orEmpty()
        val rate = spec.highSpeedFps
        val range = if (recording) rate to rate else (ranges.filter { it.second == rate && it.first < rate }.minByOrNull { it.first } ?: (rate to rate))
        val b = dev.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
        b.addTarget(preview)
        if (recording) cameraRecordTarget?.let { b.addTarget(it); b.setTag(RECORDING_TAG) }
        val p = paramsFlow.value.copy(iso = null, exposureNs = null, focusDiopters = null, whiteBalanceK = null, eis = false)
        apply(b, p, still = false)
        b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(range.first, range.second))
        b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
        s.setRepeatingBurst(s.createHighSpeedRequestList(b.build()), repeatingCallback, handler)
    }

    /** Everything the phone declares about its cameras and encoders, plus what the last frame used. */
    fun report(currentId: String?): String = CameraReport.build(manager, currentId, lastResult, paramsFlow.value, videoSpec)

    // region video recording

    /**
     * Starts recording into [output]. The session already holds the recorder's surface, so this
     * only adds it to the repeating request: no pause in the viewfinder.
     */
    suspend fun startRecording(output: PendingVideo, audio: Boolean, orientationHint: Int, gyroflow: Boolean = false) = withContext(dispatcher) {
        val spec = videoSpec ?: throw IllegalStateException("Not in a video mode")
        val surface = recordSurface ?: throw IllegalStateException("Camera not ready")
        session ?: throw IllegalStateException("Camera not ready")
        val r = Recorders.create(appContext, surface, spec, audio, orientationHint, output.descriptor.fileDescriptor)
        try {
            r.start()
            // 60 fps from high speed: the dropper draws into the recorder's surface from now on.
            dropper?.attach(surface)
        } catch (e: Exception) {
            runCatching { r.stop() }
            r.release()
            throw e
        }
        recorder = r
        // Slow motion retimes the frames in the file: their motion can't be matched to them.
        if (gyroflow && spec.slowMotion == 0) startMotionLog(spec, orientationHint)
        recording = true
        startRepeating()
    }

    private fun startMotionLog(spec: VideoSpec, orientationHint: Int) {
        val c = characteristics ?: return
        val pixels = c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE) ?: return
        val active = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return
        val physical = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return
        val log = MotionLog(appContext)
        if (!log.start()) return
        val realtime = c.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) ==
            CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
        // An UNKNOWN source counts on the monotonic clock (System.nanoTime), which stops in deep sleep.
        cameraClockOffsetNs = if (realtime) 0L else SystemClock.elapsedRealtimeNanos() - System.nanoTime()
        val focal = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
        gyroflowCamera = GyroflowCamera(
            brand = Build.MANUFACTURER,
            model = Build.MODEL,
            lensModel = "Camera ${info?.id ?: "?"}" + (focal?.let { " %.2f mm".format(java.util.Locale.US, it) } ?: ""),
            pixelArrayWidth = pixels.width,
            pixelArrayHeight = pixels.height,
            activeWidth = active.width(),
            activeHeight = active.height(),
            physicalWidthMm = physical.width,
            physicalHeightMm = physical.height,
            sensorOrientation = c.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90,
            front = c.get(CameraCharacteristics.LENS_FACING) == CameraMetadata.LENS_FACING_FRONT,
            nominalFps = spec.fps,
            rotationDegrees = orientationHint,
        )
        frameLog = ArrayList()
        oisLog = MotionSeries()
        motionLog = log
    }

    private fun logFrame(result: CaptureResult) {
        val log = frameLog ?: return
        val ts = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
        log += FrameRecord(
            timestampNs = ts + cameraClockOffsetNs,
            exposureNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L,
            skewNs = result.get(CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW) ?: 0L,
            zoom = if (Build.VERSION.SDK_INT >= 30) result.get(CaptureResult.CONTROL_ZOOM_RATIO) ?: 1f else 1f,
            focalMm = result.get(CaptureResult.LENS_FOCAL_LENGTH),
            iso = result.get(CaptureResult.SENSOR_SENSITIVITY),
            ois = result.get(CaptureResult.LENS_OPTICAL_STABILIZATION_MODE)?.let { it == CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON },
        )
        // Each result carries the OIS samples since the previous one; keep each sample once.
        val ois = oisLog ?: return
        result.get(CaptureResult.STATISTICS_OIS_SAMPLES)?.forEach { sample ->
            val t = sample.timestamp + cameraClockOffsetNs
            if (ois.size == 0 || t > ois.t[ois.size - 1]) ois.add(t, sample.xshift, sample.yshift, 0f)
        }
    }

    /** What the recording that just stopped collected for Gyroflow, once. */
    private fun takeGyroflow(): GyroflowRecording? {
        val frames = frameLog
        val motion = motionLog
        val camera = gyroflowCamera
        val ois = oisLog
        oisLog = null
        frameLog = null
        motionLog = null
        gyroflowCamera = null
        motion?.stop()
        if (frames == null || motion == null || camera == null) return null
        return GyroflowRecording(frames, motion.gyro, motion.accel, camera, ois?.takeIf { it.size > 0 })
    }

    /** How a recording ended: [ok] false when the file holds no usable video (stopped too soon). */
    class Stopped(val ok: Boolean, val gyroflow: GyroflowRecording?)

    /** Stops the recording. */
    suspend fun stopRecording(): Stopped = withContext(dispatcher) {
        val r = recorder ?: return@withContext Stopped(false, takeGyroflow())
        recording = false
        recorder = null
        startRepeating()
        runCatching { dropper?.detach() }
        val ok = try {
            r.stop()
            true
        } catch (e: RuntimeException) {
            Log.w(TAG, "Recording stopped without data", e)
            false
        } finally {
            r.release()
        }
        Stopped(ok, takeGyroflow())
    }

    // endregion

    // region requests

    fun update(params: RequestParams) {
        paramsFlow.value = params
    }

    /** Runs a one-shot autofocus on the current focus point (after [update] set it). */
    fun triggerAutoFocus() {
        scope.launch {
            val s = session ?: return@launch
            // High speed: the camera focuses continuously and takes no one-shot triggers.
            if (s is CameraConstrainedHighSpeedCaptureSession) {
                startRepeating()
                return@launch
            }
            val dev = device ?: return@launch
            val preview = previewSurface ?: return@launch
            val p = paramsFlow.value
            try {
                val b = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                b.addTarget(preview)
                apply(b, p, still = false)
                b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
                s.capture(b.build(), null, handler)
                if (b.get(CaptureRequest.CONTROL_AF_MODE) == CameraMetadata.CONTROL_AF_MODE_AUTO) {
                    b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
                    s.capture(b.build(), null, handler)
                }
                startRepeating()
            } catch (e: Exception) {
                Log.w(TAG, "AF trigger failed", e)
            }
        }
    }

    private fun startRepeating() {
        val s = session ?: return
        val dev = device ?: return
        val preview = previewSurface ?: return
        try {
            val spec = videoSpec
            if (s is CameraConstrainedHighSpeedCaptureSession && spec != null) {
                startHighSpeedRepeating(s, dev, preview, spec)
                return
            }
            val b = dev.createCaptureRequest(if (spec != null) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW)
            b.addTarget(preview)
            // Tagged: the results of frames that also went to the recorder, for Gyroflow's frame log.
            if (recording) cameraRecordTarget?.let { b.addTarget(it); b.setTag(RECORDING_TAG) }
            apply(b, paramsFlow.value, still = false)
            s.setRepeatingRequest(b.build(), repeatingCallback, handler)
        } catch (e: Exception) {
            Log.w(TAG, "setRepeatingRequest failed", e)
        }
    }

    private fun apply(
        b: CaptureRequest.Builder,
        p: RequestParams,
        still: Boolean,
        jpegOrientation: Int = 0,
        jpegQuality: Int = 95,
        raw: Boolean = false,
    ) {
        val camInfo = info ?: return
        b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)

        // Zoom. With CONTROL_ZOOM_RATIO the 3A regions use the zoomed field of view as the full
        // active array; with SCALER_CROP_REGION they live inside the crop.
        val crop = if (camInfo.usesZoomRatio && Build.VERSION.SDK_INT >= 30) {
            b.set(CaptureRequest.CONTROL_ZOOM_RATIO, p.zoom.coerceIn(camInfo.zoomMin, camInfo.zoomMax))
            camInfo.activeArray
        } else {
            Geometry.cropRegion(camInfo.activeArray, p.zoom.coerceIn(1f, camInfo.zoomMax)).also {
                b.set(CaptureRequest.SCALER_CROP_REGION, it)
            }
        }
        val region = p.focusPoint?.let { pt ->
            val (sx, sy) = Geometry.viewToSensor(pt.x, pt.y, camInfo.sensorOrientation, camInfo.isFront)
            MeteringRectangle(Geometry.meteringRect(camInfo.activeArray, crop, sx, sy), MeteringRectangle.METERING_WEIGHT_MAX - 1)
        }

        // Exposure. In video every frame lasts exactly 1/fps; no exposure may be longer.
        val video = videoSpec
        if (p.manualExposure && camInfo.manualSensor) {
            var iso = p.iso!!.coerceIn(camInfo.isoRange.lower, camInfo.isoRange.upper)
            var t = p.exposureNs!!.coerceIn(camInfo.exposureRange.lower, camInfo.exposureRange.upper)
            if (video != null) {
                t = t.coerceAtMost(video.frameDurationNs)
            } else if (!still && t > PREVIEW_MAX_EXPOSURE_NS) {
                // Keep the viewfinder fluid on long exposures: shorter frames, brighter gain.
                val gain = t.toDouble() / PREVIEW_MAX_EXPOSURE_NS
                iso = (iso * gain).toInt().coerceAtMost(camInfo.isoRange.upper)
                t = PREVIEW_MAX_EXPOSURE_NS
            }
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            b.set(CaptureRequest.SENSOR_SENSITIVITY, iso)
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, t)
            b.set(CaptureRequest.SENSOR_FRAME_DURATION, video?.frameDurationNs ?: t)
            b.set(CaptureRequest.FLASH_MODE, when {
                !camInfo.hasFlash -> CameraMetadata.FLASH_MODE_OFF
                p.flash == FlashMode.TORCH -> CameraMetadata.FLASH_MODE_TORCH
                still && p.flash == FlashMode.ON -> CameraMetadata.FLASH_MODE_SINGLE
                else -> CameraMetadata.FLASH_MODE_OFF
            })
        } else {
            val aeMode = when {
                !camInfo.hasFlash -> CameraMetadata.CONTROL_AE_MODE_ON
                p.flash == FlashMode.AUTO -> CameraMetadata.CONTROL_AE_MODE_ON_AUTO_FLASH
                p.flash == FlashMode.ON -> CameraMetadata.CONTROL_AE_MODE_ON_ALWAYS_FLASH
                else -> CameraMetadata.CONTROL_AE_MODE_ON
            }
            b.set(CaptureRequest.CONTROL_AE_MODE, aeMode)
            b.set(CaptureRequest.FLASH_MODE,
                if (camInfo.hasFlash && p.flash == FlashMode.TORCH) CameraMetadata.FLASH_MODE_TORCH
                else CameraMetadata.FLASH_MODE_OFF)
            b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION,
                p.evIndex.coerceIn(camInfo.evRange.lower, camInfo.evRange.upper))
            b.set(CaptureRequest.CONTROL_AE_LOCK, p.aeAfLocked)
            if (video != null && video.highSpeedFps == 0) {
                VideoSpec.aeFpsRange(video.fps, camInfo.aeFpsRanges.map { it.lower to it.upper })?.let { (lo, hi) ->
                    b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(lo, hi))
                }
            } else if (video == null) {
                // Stills: let auto-exposure lengthen the shutter in dim light before it raises the
                // ISO (a fixed 30 fps range caps it at 1/30 s and pushes the gain, hence noise).
                photoAeRange(camInfo.aeFpsRanges.map { it.lower to it.upper })?.let { (lo, hi) ->
                    b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(lo, hi))
                }
            }
            if (region != null && camInfo.maxAeRegions > 0) {
                b.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(region))
            }
        }

        // Focus.
        when {
            p.focusDiopters != null && camInfo.manualFocus -> {
                b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
                b.set(CaptureRequest.LENS_FOCUS_DISTANCE, p.focusDiopters.coerceIn(0f, camInfo.minFocusDiopters))
            }
            region != null && camInfo.maxAfRegions > 0 -> {
                b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
                b.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(region))
            }
            video != null && camInfo.hasContinuousVideoAf ->
                b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
            camInfo.hasContinuousAf ->
                b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            camInfo.manualFocus ->
                b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
        }

        // White balance.
        val kelvin = p.whiteBalanceK
        val ccm = lastAutoCcm
        val model = colorModel
        when {
            kelvin == null -> {
                b.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
                b.set(CaptureRequest.CONTROL_AWB_LOCK, p.aeAfLocked)
            }
            camInfo.manualPostProcessing && ccm != null && model != null -> {
                b.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_OFF)
                b.set(CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
                b.set(CaptureRequest.COLOR_CORRECTION_GAINS, model.gainsFor(kelvin))
                b.set(CaptureRequest.COLOR_CORRECTION_TRANSFORM, ccm)
            }
            else -> b.set(CaptureRequest.CONTROL_AWB_MODE, awbPresetFor(kelvin))
        }

        // Stabilisation: optical as chosen (off on a tripod), electronic only while filming.
        if (camInfo.hasOis) {
            b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                if (p.ois) CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON else CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF)
        }
        // For Gyroflow: where the stabilised lens was during each frame, so the shift can be undone.
        if (camInfo.hasOisData) {
            b.set(CaptureRequest.STATISTICS_OIS_DATA_MODE,
                if (p.oisData) CameraMetadata.STATISTICS_OIS_DATA_MODE_ON else CameraMetadata.STATISTICS_OIS_DATA_MODE_OFF)
        }
        if (camInfo.hasEis || camInfo.hasPreviewStabilization) {
            b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, when {
                video == null || !p.eis -> CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF
                // Steadies the viewfinder too, so what you see is what is recorded.
                camInfo.hasPreviewStabilization && Build.VERSION.SDK_INT >= 33 ->
                    CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION
                else -> CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON
            })
        }

        if (still) {
            b.set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation)
            b.set(CaptureRequest.JPEG_QUALITY, jpegQuality.coerceIn(1, 100).toByte())
            b.set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY)
            b.set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_HIGH_QUALITY)
            b.set(CaptureRequest.CONTROL_CAPTURE_INTENT, CameraMetadata.CONTROL_CAPTURE_INTENT_STILL_CAPTURE)
            if (raw && camInfo.lensShadingMapAvailable) {
                // Lets DngCreator embed the lens shading map so raw editors correct vignetting.
                b.set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE, CameraMetadata.STATISTICS_LENS_SHADING_MAP_MODE_ON)
            }
        }
    }

    private fun awbPresetFor(kelvin: Int): Int = when {
        kelvin <= 3300 -> CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT
        kelvin <= 4500 -> CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT
        kelvin <= 6000 -> CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT
        kelvin <= 7000 -> CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT
        else -> CameraMetadata.CONTROL_AWB_MODE_SHADE
    }

    private val repeatingCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            if (awaitingFirstFrame) {
                awaitingFirstFrame = false
                _firstFrame.tryEmit(Unit)
            }
            results.tryEmit(result)
            lastResult = result
            if (recording && request.tag == RECORDING_TAG) logFrame(result)
            if (result.get(CaptureResult.CONTROL_AWB_MODE) == CameraMetadata.CONTROL_AWB_MODE_AUTO) {
                result.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)?.let { lastAutoCcm = it }
                result.get(CaptureResult.COLOR_CORRECTION_GAINS)?.let { lastAutoGains = it }
            }
            val now = SystemClock.uptimeMillis()
            if (now - lastReadoutAt < READOUT_INTERVAL_MS) return
            lastReadoutAt = now
            if (now - lastKelvinAt > KELVIN_INTERVAL_MS) {
                lastKelvinAt = now
                val gains = lastAutoGains
                val model = colorModel
                if (gains != null && model != null) lastKelvin = model.estimateKelvin(gains)
            }
            _readout.value = LiveReadout(
                iso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0,
                exposureNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L,
                focusDiopters = result.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: 0f,
                estimatedKelvin = lastKelvin,
                afState = result.get(CaptureResult.CONTROL_AF_STATE) ?: 0,
                aeState = result.get(CaptureResult.CONTROL_AE_STATE) ?: 0,
                oisApplied = result.get(CaptureResult.LENS_OPTICAL_STABILIZATION_MODE)
                    ?.let { it == CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON },
                eisApplied = result.get(CaptureResult.CONTROL_VIDEO_STABILIZATION_MODE)
                    ?.let { it != CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF },
            )
        }
    }

    // endregion

    // region still capture

    private class PendingStill(wantJpeg: Boolean, wantRaw: Boolean) {
        val jpeg: CompletableDeferred<Image>? = if (wantJpeg) CompletableDeferred() else null
        val raw: CompletableDeferred<Image>? = if (wantRaw) CompletableDeferred() else null
        val result = CompletableDeferred<TotalCaptureResult>()

        fun fail(e: Throwable) {
            jpeg?.completeExceptionally(e)
            raw?.completeExceptionally(e)
            result.completeExceptionally(e)
        }
    }

    private fun onImageAvailable(reader: ImageReader) {
        if (reader === yuvReader || (night && reader === rawReader)) {
            drainNight(reader)
            return
        }
        burstCollector?.let { collector ->
            // Every image waiting, not just one: several frames of a burst can arrive together.
            while (true) {
                val image = runCatching { reader.acquireNextImage() }.getOrNull() ?: break
                collector.image(raw = reader === rawReader, image)
            }
            return
        }
        val image = runCatching { reader.acquireNextImage() }.getOrNull() ?: return
        val target = pending?.let { if (reader === rawReader) it.raw else if (reader === jpegReader) it.jpeg else null }
        if (target == null || !target.complete(image)) image.close()
    }

    /** The burst under way: its images go to it, copied and closed at once (camera thread). */
    private class BurstCollector(val assembler: BurstAssembler<TotalCaptureResult>) {
        fun image(raw: Boolean, image: Image) {
            val ts = image.timestamp
            val copied = try {
                if (raw) RawCopy.of(image) else jpegBytesOf(image)
            } catch (e: Throwable) {
                Log.w(TAG, "Burst image copy failed", e)
                null
            } finally {
                image.close()
            }
            if (raw) assembler.raw(ts, copied as RawCopy?) else assembler.jpeg(ts, copied as ByteArray?)
        }

        private fun jpegBytesOf(image: Image): ByteArray {
            val buffer = image.planes[0].buffer
            buffer.rewind()
            return ByteArray(buffer.remaining()).also { buffer.get(it) }
        }
    }

    @Volatile private var burstCollector: BurstCollector? = null

    /**
     * A burst, the way Open Camera runs its fast bursts: the still requests are pipelined (up to
     * [BURST_IN_FLIGHT] at once, each sent as soon as a frame comes back, never waiting for one
     * to be written), they don't draw the viewfinder (lighter for the camera, which keeps its own
     * preview going in between), there is no flash and no flash metering, and every image is
     * copied out of its buffer the moment it arrives. JPEG, RAW or both, as [spec] says.
     *
     * Runs while [keepGoing] is true; hands each frame to [onFrame], whose suspension (a full save
     * queue) holds back new requests: the burst then runs at the storage's pace, without piling
     * up frames in memory. Returns the number of frames taken.
     */
    suspend fun burst(spec: StillSpec, keepGoing: () -> Boolean, onFrame: suspend (BurstFrame) -> Unit): Int = withContext(dispatcher) {
        if (videoSpec != null || night) throw IllegalStateException("No burst in this mode")
        val s = session ?: throw IllegalStateException("Camera not ready")
        val dev = device ?: throw IllegalStateException("Camera not ready")
        val camInfo = info!!
        val chars = characteristics!!
        val p = paramsFlow.value.let { if (it.flash != FlashMode.TORCH) it.copy(flash = FlashMode.OFF) else it }

        val wantRaw = spec.format.raw && rawReader != null
        val wantJpeg = jpegReader != null && (spec.format.jpeg || !wantRaw)
        if (!wantRaw && !wantJpeg) throw IllegalStateException("No still output")
        val b = dev.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
        jpegReader?.takeIf { wantJpeg }?.let { b.addTarget(it.surface) }
        rawReader?.takeIf { wantRaw }?.let { b.addTarget(it.surface) }
        apply(b, p, still = true, jpegOrientation = spec.jpegOrientation, jpegQuality = spec.jpegQuality, raw = wantRaw)
        b.setTag(BURST_TAG)
        val request = b.build()

        val arrivals = kotlinx.coroutines.channels.Channel<BurstAssembler.Part<TotalCaptureResult>>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        val assembler = BurstAssembler<TotalCaptureResult>(wantJpeg, wantRaw) { arrivals.trySend(it) }
        val collector = BurstCollector(assembler)
        val physicalChars = HashMap<String, CameraCharacteristics?>()
        val callback = object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureStarted(session: CameraCaptureSession, request: CaptureRequest, timestamp: Long, frameNumber: Long) {
                assembler.started(frameNumber, timestamp)
            }

            override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                assembler.result(result.frameNumber, result.get(CaptureResult.SENSOR_TIMESTAMP), result)
            }

            override fun onCaptureFailed(session: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure) {
                assembler.failed(failure.frameNumber)
            }

            override fun onCaptureBufferLost(session: CameraCaptureSession, request: CaptureRequest, target: Surface, frameNumber: Long) {
                assembler.lost(frameNumber, raw = target == rawReader?.surface)
            }
        }

        val maxInFlight = if (wantRaw) BURST_IN_FLIGHT_RAW else BURST_IN_FLIGHT
        val wallStart = System.currentTimeMillis()
        var firstSensorTs = -1L
        var inFlight = 0
        var taken = 0
        burstCollector = collector
        try {
            while (true) {
                while (inFlight < maxInFlight && keepGoing()) {
                    s.capture(request, callback, handler)
                    inFlight++
                }
                if (inFlight == 0) break
                val exposureMs = if (p.manualExposure) (p.exposureNs ?: 0L) / 1_000_000L else 0L
                val arrival = withTimeoutOrNull(CAPTURE_TIMEOUT_MS + exposureMs * 2) { arrivals.receive() }
                    ?: throw IllegalStateException("Burst: no frame from the camera")
                inFlight--
                if (arrival !is BurstAssembler.Part.Done) continue
                val result = arrival.result
                val sensorTs = arrival.timestamp
                if (firstSensorTs < 0) firstSensorTs = sensorTs
                val physicalId = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)?.takeIf { it != camInfo.id }
                val physical = physicalId?.let { id ->
                    physicalChars.getOrPut(id) { runCatching { manager.getCameraCharacteristics(id) }.getOrNull() }
                }
                taken++
                onFrame(
                    BurstFrame(
                        jpeg = arrival.jpeg,
                        raw = arrival.raw,
                        result = result,
                        characteristics = chars,
                        physicalCharacteristics = physical,
                        takenAt = wallStart + (sensorTs - firstSensorTs) / 1_000_000L,
                        rotation = spec.jpegOrientation,
                    ),
                )
            }
        } finally {
            burstCollector = null
            assembler.clear()
            arrivals.close()
        }
        taken
    }

    /** Takes one still. Suspends until the sensor read-out and the image buffers are ready. */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun capture(spec: StillSpec): StillFrames = withContext(dispatcher) {
        if (videoSpec != null) throw IllegalStateException("No stills in a video mode")
        val s = session ?: throw IllegalStateException("Camera not ready")
        val dev = device ?: throw IllegalStateException("Camera not ready")
        val preview = previewSurface ?: throw IllegalStateException("Camera not ready")
        val camInfo = info!!
        val chars = characteristics!!
        val p = paramsFlow.value.let { if (spec.burst && it.flash != FlashMode.TORCH) it.copy(flash = FlashMode.OFF) else it }

        val needsPrecapture = !spec.burst && !p.manualExposure && camInfo.hasFlash &&
            (p.flash == FlashMode.AUTO || p.flash == FlashMode.ON)
        if (needsPrecapture) precapture(s, dev, preview, p)

        val wantRaw = spec.format.raw && rawReader != null
        val wantJpeg = jpegReader != null && (spec.format.jpeg || !wantRaw)
        val b = dev.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
        b.addTarget(preview)
        jpegReader?.takeIf { wantJpeg }?.let { b.addTarget(it.surface) }
        rawReader?.takeIf { wantRaw }?.let { b.addTarget(it.surface) }
        apply(b, p, still = true, jpegOrientation = spec.jpegOrientation, jpegQuality = spec.jpegQuality, raw = wantRaw)

        val pend = PendingStill(wantJpeg, wantRaw)
        pending = pend
        try {
            s.capture(b.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                    pend.result.complete(result)
                }

                override fun onCaptureFailed(session: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure) {
                    pend.fail(IllegalStateException("Capture failed: ${failure.reason}"))
                }
            }, handler)

            val exposureMs = if (p.manualExposure) (p.exposureNs ?: 0L) / 1_000_000L else 0L
            withTimeout(CAPTURE_TIMEOUT_MS + exposureMs * 2) {
                val result = pend.result.await()
                val physical = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
                    ?.takeIf { it != camInfo.id }
                    ?.let { id -> runCatching { manager.getCameraCharacteristics(id) }.getOrNull() }
                StillFrames(pend.jpeg?.await(), pend.raw?.await(), result, chars, physical)
            }
        } catch (e: Throwable) {
            // Close whatever arrived so the readers do not run out of buffers.
            pend.jpeg?.takeIf { it.isCompleted && !it.isCancelled }?.let { d -> runCatching { d.getCompleted().close() } }
            pend.raw?.takeIf { it.isCompleted && !it.isCancelled }?.let { d -> runCatching { d.getCompleted().close() } }
            pend.fail(e)
            throw e
        } finally {
            if (pending === pend) pending = null
            if (needsPrecapture) startRepeating()
        }
    }

    /**
     * Night: a burst of [NightPlan] exposures (focus and white balance held), each frame aligned
     * and merged as it arrives, RAW and YUV separately. [onProgress] gets the frames taken and
     * merged so far. Only waiting for a frame is timed out, never the merge.
     */
    suspend fun captureNight(onProgress: (taken: Int, merged: Int, total: Int) -> Unit): NightShot = withContext(dispatcher) {
        if (!night || videoSpec != null) throw IllegalStateException("Not in night mode")
        val s = session ?: throw IllegalStateException("Camera not ready")
        val dev = device ?: throw IllegalStateException("Camera not ready")
        val preview = previewSurface ?: throw IllegalStateException("Camera not ready")
        val camInfo = info!!
        val chars = characteristics!!
        val raw = rawReader
        val yuv = yuvReader
        if (raw == null && yuv == null) throw IllegalStateException("Camera not ready")

        val last = lastResult
        val plan = NightPlan.from(
            iso = last?.get(CaptureResult.SENSOR_SENSITIVITY) ?: 800,
            exposureNs = last?.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 33_000_000L,
            isoRange = camInfo.isoRange.lower..camInfo.isoRange.upper,
            exposureRange = camInfo.exposureRange.lower..camInfo.exposureRange.upper,
            ois = camInfo.hasOis && paramsFlow.value.ois,
        )
        val focus = last?.get(CaptureResult.LENS_FOCUS_DISTANCE)
        val p = paramsFlow.value.copy(
            iso = plan.iso,
            exposureNs = plan.exposureNs,
            flash = FlashMode.OFF,
            focusDiopters = focus.takeIf { camInfo.manualFocus },
        )
        // One output per request, RAW and YUV taking turns: some cameras (Xiaomi's) accept both
        // full-size streams in the session but drop the YUV image of a request that has both.
        val outputs = listOfNotNull(raw, yuv)
        val requests = List(plan.frames * outputs.size) { i ->
            val target = outputs[i % outputs.size]
            dev.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(preview)
                addTarget(target.surface)
                setTag(if (target === raw) NIGHT_RAW_TAG else NIGHT_YUV_TAG)
                apply(this, p, still = true, raw = target === raw)
                // The same colour in every frame, or the merge would blend two white balances.
                set(CaptureRequest.CONTROL_AWB_LOCK, true)
            }.build()
        }
        /** Frames taken, counting a RAW and its YUV as one. */
        fun framesTaken(requestsDone: Int) = (requestsDone + outputs.size - 1) / outputs.size

        // Images, plus a wake-up (Unit) whenever the camera says a frame's image won't come.
        val frames = kotlinx.coroutines.channels.Channel<Any>(capacity = kotlinx.coroutines.channels.Channel.UNLIMITED)
        nightSink = frames
        val first = CompletableDeferred<TotalCaptureResult>()
        // Written from the camera thread (frames taken, images lost) and the merge (frames merged).
        val taken = java.util.concurrent.atomic.AtomicInteger(0)
        val mergedFrames = java.util.concurrent.atomic.AtomicInteger(0)
        val expectedRaw = java.util.concurrent.atomic.AtomicInteger(if (raw != null) plan.frames else 0)
        val expectedYuv = java.util.concurrent.atomic.AtomicInteger(if (yuv != null) plan.frames else 0)
        try {
            s.stopRepeating()
            s.captureBurst(requests, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                    first.complete(result)
                    onProgress(framesTaken(taken.incrementAndGet()), mergedFrames.get(), plan.frames)
                }

                override fun onCaptureFailed(session: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure) {
                    if (!failure.wasImageCaptured()) {
                        if (request.tag == NIGHT_RAW_TAG) expectedRaw.decrementAndGet()
                        if (request.tag == NIGHT_YUV_TAG) expectedYuv.decrementAndGet()
                    }
                    taken.incrementAndGet()
                    frames.trySend(Unit)
                }

                override fun onCaptureBufferLost(session: CameraCaptureSession, request: CaptureRequest, target: Surface, frameNumber: Long) {
                    // This frame's image for that output is gone: merge without it.
                    if (raw != null && target == raw.surface) expectedRaw.decrementAndGet()
                    if (yuv != null && target == yuv.surface) expectedYuv.decrementAndGet()
                    frames.trySend(Unit)
                }
            }, handler)

            val white = chars.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL) ?: 1023
            // The next frame is due within its exposure; a camera that stops sending them fails
            // the shot instead of leaving it hanging.
            val frameWaitMs = plan.exposureNs / 1_000_000L + NIGHT_FRAME_WAIT_MS
            val shot = withContext(Dispatchers.Default) {
                val rawMerge = raw?.let { BayerNightMerge(it.width, it.height, white) }
                val yuvMerge = yuv?.let { YuvNightMerge(it.width, it.height) }
                var reference: Image? = null
                try {
                    val samples = raw?.let { ShortArray(it.width * it.height) }
                    val luma = yuv?.let { ByteArray(it.width * it.height) }
                    val cb = yuv?.let { ByteArray(it.width * it.height / 4) }
                    val cr = yuv?.let { ByteArray(it.width * it.height / 4) }
                    var rawCount = 0
                    var yuvCount = 0
                    while (rawCount < expectedRaw.get() || yuvCount < expectedYuv.get()) {
                        val item = withTimeoutOrNull(frameWaitMs) { frames.receive() }
                            ?: throw IllegalStateException(
                                "Night burst: no frame from the camera after $frameWaitMs ms " +
                                    "(RAW $rawCount/${expectedRaw.get()}, YUV $yuvCount/${expectedYuv.get()})",
                            )
                        val image = item as? Image ?: continue
                        if (image.format == ImageFormat.RAW_SENSOR && rawMerge != null && samples != null) {
                            NightFrames.copyRaw(image, samples)
                            if (rawCount == 0) reference = image else image.close()
                            rawMerge.add(samples)
                            rawCount++
                        } else if (image.format == ImageFormat.YUV_420_888 && yuvMerge != null && luma != null) {
                            NightFrames.copyYuv(image, luma, cb!!, cr!!)
                            image.close()
                            yuvMerge.add(luma, cb, cr)
                            yuvCount++
                        } else {
                            image.close()
                        }
                        // A buffer was just freed: take any image that was waiting for one.
                        handler.post {
                            raw?.let { drainNight(it) }
                            yuv?.let { drainNight(it) }
                        }
                        val done = minOf(if (rawMerge != null) rawCount else Int.MAX_VALUE, if (yuvMerge != null) yuvCount else Int.MAX_VALUE)
                        if (mergedFrames.getAndSet(done) != done) onProgress(framesTaken(taken.get()), done, plan.frames)
                    }
                    // One format may come out empty (its images all dropped): the other is still saved.
                    if (rawCount == 0 && yuvCount == 0) {
                        throw IllegalStateException("Night burst: the camera delivered no image (RAW $rawCount, YUV $yuvCount)")
                    }
                } catch (e: Throwable) {
                    runCatching { reference?.close() }
                    throw e
                }
                Triple(rawMerge?.takeIf { it.frames > 0 }, yuvMerge?.takeIf { it.frames > 0 }, reference)
            }
            val lost = buildList {
                if (raw != null && shot.first == null) add(CaptureFormat.RAW)
                if (yuv != null && shot.second == null) add(CaptureFormat.JPEG)
            }
            val result = first.await()
            val physical = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
                ?.takeIf { it != camInfo.id }
                ?.let { id -> runCatching { manager.getCameraCharacteristics(id) }.getOrNull() }
            NightShot(shot.first, shot.third, shot.second, result, chars, physical, plan, lost)
        } finally {
            nightSink = null
            frames.close()
            while (true) {
                val leftover = frames.tryReceive().getOrNull() ?: break
                (leftover as? Image)?.close()
            }
            startRepeating()
        }
    }

    /**
     * Hands every image waiting in a night reader to the burst being merged (outside one, drops
     * them). Android signals each image once: one that couldn't be taken then (all buffers held)
     * is only picked up here, after the merge frees one ([captureNight] calls this again).
     */
    private fun drainNight(reader: ImageReader) {
        while (true) {
            val image = runCatching { reader.acquireNextImage() }.getOrNull() ?: return
            val sink = nightSink
            if (sink == null || sink.trySend(image).isFailure) image.close()
        }
    }

    private fun nightYuvSize(camInfo: CameraInfo, wanted: Size): Size {
        val sizes = characteristics?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty()
        if (sizes.any { it == wanted }) return wanted
        val aspect = wanted.width.toFloat() / wanted.height
        return sizes.filter { kotlin.math.abs(it.width.toFloat() / it.height - aspect) < 0.02f }
            .maxByOrNull { it.width.toLong() * it.height }
            ?: sizes.maxByOrNull { it.width.toLong() * it.height } ?: camInfo.jpegSize
    }

    private suspend fun precapture(s: CameraCaptureSession, dev: CameraDevice, preview: Surface, p: RequestParams) {
        val b = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
        b.addTarget(preview)
        apply(b, p, still = false)
        b.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_START)
        s.capture(b.build(), null, handler)
        val start = SystemClock.uptimeMillis()
        var sawPrecapture = false
        withTimeoutOrNull(PRECAPTURE_TIMEOUT_MS) {
            results.first { r ->
                val ae = r.get(CaptureResult.CONTROL_AE_STATE) ?: return@first true
                if (ae == CameraMetadata.CONTROL_AE_STATE_PRECAPTURE) sawPrecapture = true
                val settled = ae == CameraMetadata.CONTROL_AE_STATE_CONVERGED ||
                    ae == CameraMetadata.CONTROL_AE_STATE_FLASH_REQUIRED ||
                    ae == CameraMetadata.CONTROL_AE_STATE_LOCKED
                settled && (sawPrecapture || SystemClock.uptimeMillis() - start > 400)
            }
        }
    }

    // endregion

    companion object {
        /**
         * Image buffers per night stream: a whole burst (NightPlan's most frames) waits in them
         * while earlier frames are merged. With fewer, a camera that runs out of buffers drops
         * the burst's later images.
         */
        private const val NIGHT_BUFFERS = 8
        /** Which output a night request fills. */
        private const val NIGHT_RAW_TAG = "procam.night.raw"
        private const val NIGHT_YUV_TAG = "procam.night.yuv"
        /** Beyond a frame's exposure, how long a night burst waits for it. */
        private const val NIGHT_FRAME_WAIT_MS = 5_000L
        /** Burst requests in flight at once (Open Camera keeps up to 5); fewer with RAW, 25 MB a frame. */
        private const val BURST_IN_FLIGHT = 4
        private const val BURST_IN_FLIGHT_RAW = 3
        private const val BURST_TAG = "procam.burst"
        /** Marks the requests whose frames are recorded. */
        private const val RECORDING_TAG = "procam.recording"
        /**
         * Auto-exposure range for stills: the widest that still refreshes the viewfinder at up to
         * 30 fps, with a floor of 10 fps when the camera offers one (1/10 s at most, which optical
         * stabilisation holds by hand). Null keeps the camera's default.
         */
        fun photoAeRange(ranges: List<Pair<Int, Int>>): Pair<Int, Int>? {
            val top = ranges.filter { it.second in 24..30 }.maxOfOrNull { it.second } ?: return null
            val candidates = ranges.filter { it.second == top && it.first < it.second }
            return candidates.filter { it.first >= 10 }.minByOrNull { it.first }
                ?: candidates.minByOrNull { it.first }
        }

        private const val TAG = "ProCamEngine"
        /** Longest exposure used for viewfinder frames: 1/15 s. */
        const val PREVIEW_MAX_EXPOSURE_NS = 66_666_666L
        private const val READOUT_INTERVAL_MS = 100L
        private const val KELVIN_INTERVAL_MS = 400L
        private const val CAPTURE_TIMEOUT_MS = 8_000L
        private const val PRECAPTURE_TIMEOUT_MS = 1_500L
    }
}
