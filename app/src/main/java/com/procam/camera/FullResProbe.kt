package com.procam.camera

import android.annotation.SuppressLint
import android.graphics.ImageFormat
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Size
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.Executor

/**
 * Experimental check: can this phone hand an app its sensor's full resolution (200 MP on a
 * 16-in-1 sensor) although it only declares the binned size?
 *
 * Some Xiaomi phones do it when an output asks for a vendor stream use case and, for the very
 * largest mode, a vendor session mode; this is what the open-source Rawr forks found on the
 * Xiaomi 17 Ultra. Nothing here is documented by Xiaomi, so every attempt is made in its own
 * session and anything the camera refuses is reported, not retried. The regular camera must be
 * closed while this runs.
 */
class FullResProbe(private val manager: CameraManager) {

    /** One way of asking for a large RAW frame. */
    data class Attempt(
        val label: String,
        /** Size as a multiple of the largest declared RAW size (4 = 16-in-1, 2 = 4-in-1). */
        val scale: Int,
        val format: Int,
        /** Vendor stream use case on the RAW output, or null for none. */
        val useCase: Long?,
        /** Session operating mode: 0 is the regular one, 0x8000 and above are vendor modes. */
        val sessionMode: Int,
        /** Gralloc usage of the RAW reader. */
        val usage: Long,
    )

    private val thread = HandlerThread("ProCamProbe").apply { start() }
    private val handler = Handler(thread.looper)
    private val executor = Executor { handler.post(it) }

    suspend fun run(cameraId: String): String = try {
        buildString { probe(cameraId) }
    } finally {
        thread.quitSafely()
    }

    private suspend fun StringBuilder.probe(cameraId: String) {
        appendLine("== Test pleine définition (expérimental) ==")
        appendLine("Caméra $cameraId · méthode des versions de Rawr pour Xiaomi (cas d'usage 0x80103, mode 0x9004)")
        val c = runCatching { manager.getCameraCharacteristics(cameraId) }.getOrElse {
            appendLine("Caractéristiques illisibles : ${it.javaClass.simpleName} ${it.message.orEmpty()}")
            return
        }
        val binned = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.RAW_SENSOR)?.maxByOrNull { it.width.toLong() * it.height }
        if (binned == null) {
            appendLine("Pas de RAW déclaré : test impossible")
            return
        }
        val requestKeys = c.availableCaptureRequestKeys.associateBy { it.name }
        val remosaic = requestKeys[REMOSAIC_TAG]
        appendLine("Réglage $REMOSAIC_TAG : ${if (remosaic != null) "présent" else "absent"}")
        if (Build.VERSION.SDK_INT < 33) appendLine("Android 13 ou plus requis pour les cas d'usage de flux")

        val attempts = attempts(Build.VERSION.SDK_INT >= 33)
        for ((i, a) in attempts.withIndex()) {
            val size = Size(binned.width * a.scale, binned.height * a.scale)
            append("${i + 1}. ${a.label} · ${formatName(a.format)} ${size.width}×${size.height}")
            a.useCase?.let { append(" · cas d'usage 0x${it.toString(16)}") }
            append(" · mode ${if (a.sessionMode == 0) "normal" else "0x" + a.sessionMode.toString(16)}")
            appendLine(" · usage 0x${a.usage.toString(16)}")
            val outcome = runCatching { attempt(cameraId, size, a, remosaic) }.getOrElse { e ->
                if (e is kotlinx.coroutines.CancellationException && e !is TimeoutCancellationException) throw e
                Log.w(TAG, "attempt ${a.label} failed", e)
                "   échec : ${describe(e)}"
            }
            appendLine(outcome)
            // Let the camera service settle between sessions.
            delay(300)
        }
    }

    private fun attempts(useCases: Boolean): List<Attempt> = buildList {
        add(Attempt("Référence 12,5 Mpx", 1, ImageFormat.RAW_SENSOR, null, 0, USAGE_CPU))
        if (useCases) {
            add(Attempt("200 Mpx", 4, ImageFormat.RAW10, VENDOR_FULL_SIZE, VENDOR_MODE_200MP, USAGE_FULL_SIZE))
            add(Attempt("200 Mpx", 4, ImageFormat.RAW10, VENDOR_FULL_SIZE, 0, USAGE_FULL_SIZE))
            add(Attempt("200 Mpx", 4, ImageFormat.RAW_SENSOR, VENDOR_FULL_SIZE, VENDOR_MODE_200MP, USAGE_FULL_SIZE))
            add(Attempt("50 Mpx", 2, ImageFormat.RAW_SENSOR, VENDOR_FULL_SIZE, 0, USAGE_FULL_SIZE))
            add(Attempt("50 Mpx", 2, ImageFormat.RAW10, VENDOR_FULL_SIZE, 0, USAGE_FULL_SIZE))
        }
        // Without the use case: shows whether the size alone is accepted.
        add(Attempt("200 Mpx sans cas d'usage", 4, ImageFormat.RAW10, null, VENDOR_MODE_200MP, USAGE_FULL_SIZE))
    }

    @SuppressLint("MissingPermission") // Only reachable from the viewfinder, after permission.
    private suspend fun attempt(cameraId: String, size: Size, a: Attempt, remosaic: CaptureRequest.Key<*>?): String {
        var device: CameraDevice? = null
        var session: CameraCaptureSession? = null
        var raw: ImageReader? = null
        var yuv: ImageReader? = null
        try {
            raw = ImageReader.newInstance(size.width, size.height, a.format, 1, a.usage)
            // Xiaomi's camera fails every request of these sessions without a small YUV output.
            yuv = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 2)
            yuv.setOnImageAvailableListener({ r -> r.acquireLatestImage()?.close() }, handler)
            val gotImage = CompletableDeferred<Image>()
            raw.setOnImageAvailableListener({ r ->
                val img = r.acquireNextImage() ?: return@setOnImageAvailableListener
                if (!gotImage.complete(img)) img.close()
            }, handler)

            device = withTimeout(OPEN_TIMEOUT_MS) { openDevice(cameraId) }
            val rawOut = OutputConfiguration(raw.surface)
            if (a.useCase != null && Build.VERSION.SDK_INT >= 33) rawOut.streamUseCase = a.useCase
            val yuvOut = OutputConfiguration(yuv.surface)
            val configured = CompletableDeferred<CameraCaptureSession>()
            val config = SessionConfiguration(a.sessionMode, listOf(rawOut, yuvOut), executor, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (!configured.complete(s)) s.close()
                }

                override fun onConfigureFailed(s: CameraCaptureSession) {
                    configured.completeExceptionally(IllegalStateException("session refusée par la caméra"))
                }
            })
            device.createCaptureSession(config)
            session = withTimeout(CONFIGURE_TIMEOUT_MS) { configured.await() }

            // Let auto-exposure settle on the small stream.
            val preview = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply { addTarget(yuv.surface) }.build()
            session.setRepeatingRequest(preview, null, handler)
            delay(WARMUP_MS)

            val still = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(raw.surface)
                addTarget(yuv.surface)
                if (remosaic != null) setVendor(this, remosaic, 1)
            }.build()
            val result = CompletableDeferred<TotalCaptureResult>()
            val started = SystemClock.elapsedRealtime()
            session.capture(still, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, total: TotalCaptureResult) {
                    result.complete(total)
                }

                override fun onCaptureFailed(s: CameraCaptureSession, r: CaptureRequest, failure: CaptureFailure) {
                    val e = IllegalStateException("prise échouée (raison ${failure.reason})")
                    result.completeExceptionally(e)
                    gotImage.completeExceptionally(e)
                }
            }, handler)
            val image = withTimeout(STILL_TIMEOUT_MS) { gotImage.await() }
            val elapsed = SystemClock.elapsedRealtime() - started
            val total = runCatching { withTimeout(RESULT_TIMEOUT_MS) { result.await() } }.getOrNull()
            return try {
                buildString {
                    append("   OK : image ${image.width}×${image.height} reçue en ${elapsed} ms")
                    total?.let { t ->
                        append(" · ISO ${t.get(CaptureResult.SENSOR_SENSITIVITY) ?: "?"}")
                        t.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { append(" · ${Format.shutter(it)}") }
                    }
                    appendLine()
                    append(RawStats.describe(image))
                    total?.let { t ->
                        t.keys.filter { CameraReport.isVendor(it.name) && CameraReport.relevant(it.name) }.forEach { k ->
                            append("\n   [résultat] ${k.name} = ${CameraReport.value(runCatching { t.get(k) }.getOrNull())}")
                        }
                    }
                }
            } finally {
                image.close()
            }
        } finally {
            runCatching { session?.stopRepeating() }
            runCatching { session?.close() }
            runCatching { device?.close() }
            runCatching { raw?.close() }
            runCatching { yuv?.close() }
        }
    }

    /**
     * Sets a vendor tag whose value type is not public: tries a byte (u8 tags such as
     * [REMOSAIC_TAG]), then an int. A wrong type is refused by the framework when set.
     */
    private fun setVendor(b: CaptureRequest.Builder, key: CaptureRequest.Key<*>, value: Int) {
        val asByte = runCatching { b.set(CaptureRequest.Key(key.name, Byte::class.javaObjectType), value.toByte()) }
        if (asByte.isSuccess) return
        runCatching { b.set(CaptureRequest.Key(key.name, Int::class.javaObjectType), value) }
            .onFailure { Log.w(TAG, "cannot set ${key.name}", it) }
    }

    @SuppressLint("MissingPermission")
    private suspend fun openDevice(id: String): CameraDevice {
        val opened = CompletableDeferred<CameraDevice>()
        manager.openCamera(id, executor, object : CameraDevice.StateCallback() {
            override fun onOpened(camera: CameraDevice) {
                if (!opened.complete(camera)) camera.close()
            }

            override fun onDisconnected(camera: CameraDevice) {
                camera.close()
                opened.completeExceptionally(CameraAccessException(CameraAccessException.CAMERA_DISCONNECTED))
            }

            override fun onError(camera: CameraDevice, error: Int) {
                camera.close()
                opened.completeExceptionally(IllegalStateException("erreur caméra $error"))
            }
        })
        return opened.await()
    }

    private fun describe(e: Throwable): String = when (e) {
        is TimeoutCancellationException -> "pas de réponse de la caméra à temps"
        else -> "${e.javaClass.simpleName}${e.message?.let { " : " + it.take(160) } ?: ""}"
    }

    private fun formatName(format: Int) = when (format) {
        ImageFormat.RAW10 -> "RAW10"
        ImageFormat.RAW_SENSOR -> "RAW16"
        else -> "format $format"
    }

    /** Reads a few statistics from a RAW frame without copying it. */
    object RawStats {

        fun describe(image: Image): String {
            val plane = image.planes[0]
            val buffer = plane.buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            val stride = plane.rowStride
            val w = image.width
            val h = image.height
            val read: (Int, Int) -> Int = when (image.format) {
                ImageFormat.RAW10 -> { x, y -> raw10(buffer, stride, x, y) }
                else -> { x, y -> buffer.getShort(y * stride + x * 2).toInt() and 0xFFFF }
            }
            return describe(w, h, stride, read)
        }

        /**
         * Quadrant means show whether the frame really fills the large buffer (a binned frame
         * written into a full-size buffer leaves three quarters empty); the 8 × 8 table of mean
         * values over the centre shows the colour-filter layout (Bayer, 2 × 2 or 4 × 4 blocks).
         */
        fun describe(w: Int, h: Int, stride: Int, read: (Int, Int) -> Int): String = buildString {
            append("   pas de ligne : $stride octets")
            val names = listOf("haut gauche", "haut droit", "bas gauche", "bas droit")
            val quads = listOf(0 to 0, w / 2 to 0, 0 to h / 2, w / 2 to h / 2).map { (x0, y0) ->
                var sum = 0L
                var max = 0
                var zeros = 0
                val n = 64
                for (j in 0 until n) for (i in 0 until n) {
                    // The small offsets keep the samples off a single colour of the filter pattern.
                    val v = read(x0 + i * (w / 2 - 8) / n + i % 8, y0 + j * (h / 2 - 8) / n + j % 8)
                    sum += v
                    if (v > max) max = v
                    if (v == 0) zeros++
                }
                Triple(sum / (n * n), max, zeros * 100 / (n * n))
            }
            names.zip(quads).forEach { (name, q) -> append("\n   quart $name : moyenne ${q.first}, max ${q.second}, ${q.third} % de zéros") }
            val tile = 8
            val sums = LongArray(tile * tile)
            val side = minOf(1024, w, h) / tile * tile
            val x0 = (w - side) / 2 / tile * tile
            val y0 = (h - side) / 2 / tile * tile
            for (y in 0 until side) for (x in 0 until side) {
                sums[(y % tile) * tile + (x % tile)] += read(x0 + x, y0 + y).toLong()
            }
            val count = (side / tile).toLong() * (side / tile)
            append("\n   motif 8×8 au centre (moyenne par position) :")
            for (r in 0 until tile) {
                append("\n     ")
                append((0 until tile).joinToString(" ") { cIdx -> "%5d".format(Locale.US, sums[r * tile + cIdx] / count.coerceAtLeast(1)) })
            }
        }

        /** RAW10: four pixels in five bytes, high 8 bits first, then a byte of the four low pairs. */
        internal fun raw10(b: java.nio.ByteBuffer, stride: Int, x: Int, y: Int): Int {
            val base = y * stride + (x / 4) * 5
            val hi = b.get(base + x % 4).toInt() and 0xFF
            val lo = (b.get(base + 4).toInt() shr (2 * (x % 4))) and 0x3
            return (hi shl 2) or lo
        }
    }

    companion object {
        private const val TAG = "FullResProbe"
        const val REMOSAIC_TAG = "xiaomi.remosaic.enabled"
        /** Vendor stream use case Xiaomi's camera expects on a full-size RAW output. */
        const val VENDOR_FULL_SIZE = 0x80103L
        /** Vendor session mode of the 200 MP capture on the Xiaomi 17 Ultra. */
        const val VENDOR_MODE_200MP = 0x9004
        private const val USAGE_CPU = 0x3L
        /** CPU read + RenderScript: the camera service then keeps the requested size as is. */
        private const val USAGE_FULL_SIZE = 0x100003L
        private const val OPEN_TIMEOUT_MS = 5_000L
        private const val CONFIGURE_TIMEOUT_MS = 8_000L
        private const val WARMUP_MS = 1_200L
        private const val STILL_TIMEOUT_MS = 12_000L
        private const val RESULT_TIMEOUT_MS = 2_000L
    }
}
