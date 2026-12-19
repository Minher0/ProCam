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
 * 16-in-1 sensor) although it only declares the binned size, and can an app open the lenses
 * it does not list?
 *
 * Some Xiaomi phones deliver full-size frames when the app asks for them through vendor
 * settings; the open-source Rawr forks found one way on the Xiaomi 17 Ultra. Nothing here is
 * documented by Xiaomi, so every attempt runs in its own session and whatever the camera
 * refuses is reported, not retried. The regular camera must be closed while this runs.
 */
class FullResProbe(private val manager: CameraManager) {

    /** One way of asking for a RAW frame. */
    data class Attempt(
        val label: String,
        val cameraId: String,
        val size: Size,
        val format: Int,
        /** Vendor stream use case on the RAW output, or null for none. */
        val useCase: Long? = null,
        /** Session operating mode: 0 is the regular one, 0x8000 and above are vendor modes. */
        val sessionMode: Int = 0,
        /** Gralloc usage of the RAW reader. */
        val usage: Long = USAGE_CPU,
        /** Vendor settings given when the session is created. */
        val sessionTags: Map<String, Int> = emptyMap(),
        /** Vendor settings on the still request only. */
        val stillTags: Map<String, Int> = emptyMap(),
        /** Vendor settings on the viewfinder requests too. */
        val streamTags: Map<String, Int> = emptyMap(),
        /** Size the stock camera announces on its full-size still ([EXPECT_SIZE_TAG]). */
        val expectSize: Size? = null,
        /** A YUV output at the binned size, which the stock camera adds to its full-size sessions. */
        val binningYuv: Size? = null,
        /** Also send the still to [binningYuv]. */
        val stillToBinning: Boolean = false,
        /** Lists every vendor value the camera returns, and its default still settings. */
        val dumpAll: Boolean = false,
        /** Full image statistics; otherwise only the size and the filled part. */
        val fullStats: Boolean = true,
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
        appendLine("== Test pleine définition (expérimental, essai 5 : recette Xiaomi avec flux regroupé) ==")
        val c = runCatching { manager.getCameraCharacteristics(cameraId) }.getOrElse {
            appendLine("Caractéristiques illisibles : ${it.javaClass.simpleName} ${it.message.orEmpty()}")
            return
        }
        val binned = largestRaw(c)
        if (binned == null) {
            appendLine("Pas de RAW déclaré : test impossible")
            return
        }

        // The stock app reads its full-size stream sizes from these brand lists, not from the
        // public stream map.
        val large = mutableListOf<Triple<Int, Int, Int>>()
        for (name in STREAM_LISTS) {
            val configs = readInts(c, name)
            if (configs == null) {
                appendLine("[carac.] $name : absent")
                continue
            }
            val outputs = configs.toList().chunked(4).filter { it.size == 4 && it[3] == 0 }
            val big = outputs.filter { it[1].toLong() * it[2] >= LARGE_PIXELS }
            appendLine("[carac.] $name : ${outputs.size} sorties, grandes : " +
                big.joinToString(", ") { "${formatName(it[0])} ${it[1]}×${it[2]}" }.ifEmpty { "aucune" })
            big.forEach { large += Triple(it[0], it[1], it[2]) }
        }
        for (name in FLAG_TAGS) {
            appendLine("[carac.] $name = ${readAny(c, name)}")
        }

        // Largest brand-listed RAW size, or 16 times the binned one.
        val rawFormats = setOf(ImageFormat.RAW_SENSOR, ImageFormat.RAW10, ImageFormat.RAW12)
        val listed = large.filter { it.first in rawFormats }.maxByOrNull { it.second.toLong() * it.third }
        val full = listed?.let { Size(it.second, it.third) } ?: Size(binned.width * 4, binned.height * 4)
        val listedFormat = listed?.first ?: ImageFormat.RAW_SENSOR

        val attempts = mutableListOf<Attempt>()
        attempts += Attempt("Référence ${mpLabel(binned)}", cameraId, binned, ImageFormat.RAW_SENSOR, fullStats = false)
        // Round 5: the stock app's full-size sessions also carry a YUV stream at the binned size.
        val remosaicOn = mapOf(REMOSAIC_TAG to 1)
        fun recipe(label: String, mode: Int, format: Int, still: Boolean = true, toBinning: Boolean = false) = Attempt(
            label, cameraId, full, format, null, mode, USAGE_FULL_SIZE,
            stillTags = if (still) remosaicOn else emptyMap(),
            expectSize = if (still) full else null,
            binningYuv = binned,
            stillToBinning = toBinning,
            fullStats = true,
        )
        attempts += recipe("Ultra Pixel (36868) + YUV regroupé, remosaic", VENDOR_MODE_200MP, listedFormat)
        attempts += recipe("Ultra Pixel (36868) + YUV regroupé, sans remosaic", VENDOR_MODE_200MP, listedFormat, still = false)
        attempts += recipe("Ultra Pixel (33011) + YUV regroupé, remosaic", MODE_ULTRA_PIXEL, listedFormat)
        attempts += recipe("Photo Xiaomi (32769) + YUV regroupé, remosaic", MODE_MIUI_BACK, listedFormat)
        attempts += recipe("Photo Xiaomi (36869) + YUV regroupé, remosaic", MODE_ALGO_UP_NORMAL, listedFormat)
        attempts += recipe("Ultra Pixel (36868), prise aussi vers le YUV regroupé", VENDOR_MODE_200MP, listedFormat, toBinning = true)
        if (listedFormat != ImageFormat.RAW_SENSOR) {
            attempts += recipe("Ultra Pixel (36868) + YUV regroupé, remosaic, RAW16", VENDOR_MODE_200MP, ImageFormat.RAW_SENSOR)
        }

        for ((i, a) in attempts.withIndex()) {
            append("${i + 1}. ${a.label} · ${formatName(a.format)} ${a.size.width}×${a.size.height}")
            a.useCase?.let { append(" · cas d'usage 0x${it.toString(16)}") }
            appendLine(" · mode ${if (a.sessionMode == 0) "normal" else "0x" + a.sessionMode.toString(16)}")
            val outcome = runCatching { attempt(a) }.getOrElse { e ->
                if (e is kotlinx.coroutines.CancellationException && e !is TimeoutCancellationException) throw e
                Log.w(TAG, "attempt ${a.label} failed", e)
                "   échec : ${describe(e)}"
            }
            appendLine(outcome)
            // Let the camera service settle between sessions.
            delay(300)
        }
    }

    private fun largestRaw(c: CameraCharacteristics): Size? =
        c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.RAW_SENSOR)?.maxByOrNull { it.width.toLong() * it.height }

    private fun mpLabel(s: Size) = "%.1f Mpx".format(Locale.FRANCE, s.width.toLong() * s.height / 1e6)

    // The vendor gralloc usage (RenderScript bit) and session modes are not public constants.
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class) // getCompleted, after isCompleted
    @SuppressLint("MissingPermission", "WrongConstant") // Only reachable from the viewfinder, after permission.
    private suspend fun attempt(a: Attempt): String {
        var device: CameraDevice? = null
        var session: CameraCaptureSession? = null
        var raw: ImageReader? = null
        var yuv: ImageReader? = null
        var binning: ImageReader? = null
        try {
            raw = ImageReader.newInstance(a.size.width, a.size.height, a.format, 1, a.usage)
            // Xiaomi's camera fails every request of these sessions without a small YUV output.
            yuv = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 2)
            yuv.setOnImageAvailableListener({ r -> r.acquireLatestImage()?.close() }, handler)
            val gotImage = CompletableDeferred<Image>()
            raw.setOnImageAvailableListener({ r ->
                val img = r.acquireNextImage() ?: return@setOnImageAvailableListener
                if (!gotImage.complete(img)) img.close()
            }, handler)

            device = withTimeout(OPEN_TIMEOUT_MS) { openDevice(a.cameraId) }
            val notes = mutableListOf<String>()
            val rawOut = OutputConfiguration(raw.surface)
            if (a.useCase != null && Build.VERSION.SDK_INT >= 33) rawOut.streamUseCase = a.useCase
            val yuvOut = OutputConfiguration(yuv.surface)
            binning = a.binningYuv?.let { b ->
                ImageReader.newInstance(b.width, b.height, ImageFormat.YUV_420_888, 2).apply {
                    setOnImageAvailableListener({ r -> r.acquireLatestImage()?.close() }, handler)
                }
            }
            val configured = CompletableDeferred<CameraCaptureSession>()
            val config = SessionConfiguration(a.sessionMode, listOfNotNull(rawOut, yuvOut, binning?.let { OutputConfiguration(it.surface) }), executor, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (!configured.complete(s)) s.close()
                }

                override fun onConfigureFailed(s: CameraCaptureSession) {
                    configured.completeExceptionally(IllegalStateException("session refusée par la caméra"))
                }
            })
            if (a.sessionTags.isNotEmpty()) {
                val params = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                a.sessionTags.forEach { (name, v) -> notes += setVendor(params, name, v, "session") }
                config.sessionParameters = params.build()
            }
            device.createCaptureSession(config)
            session = withTimeout(CONFIGURE_TIMEOUT_MS) { configured.await() }

            // Let auto-exposure settle on the small stream.
            val preview = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(yuv.surface)
                a.streamTags.forEach { (name, v) -> notes += setVendor(this, name, v, "continu") }
            }.build()
            session.setRepeatingRequest(preview, null, handler)
            delay(WARMUP_MS)

            val stillBuilder = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
            val defaults = if (a.dumpAll) stillBuilder.build().keys.filter { CameraReport.isVendor(it.name) }.sortedBy { it.name }
                .map { k -> "   [défaut prise] ${k.name} = ${vendorValue(k.name, runCatching { stillBuilder.get(k) }.getOrNull())}" } else emptyList()
            stillBuilder.addTarget(raw.surface)
            stillBuilder.addTarget(yuv.surface)
            if (a.stillToBinning) binning?.let { stillBuilder.addTarget(it.surface) }
            (a.streamTags + a.stillTags).forEach { (name, v) ->
                val note = setVendor(stillBuilder, name, v, "prise")
                if (name !in a.streamTags) notes += note
            }
            a.expectSize?.let { notes += setSize(stillBuilder, EXPECT_SIZE_TAG, it) }
            val result = CompletableDeferred<TotalCaptureResult>()
            val started = SystemClock.elapsedRealtime()
            session.capture(stillBuilder.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, total: TotalCaptureResult) {
                    result.complete(total)
                }

                override fun onCaptureFailed(s: CameraCaptureSession, r: CaptureRequest, failure: CaptureFailure) {
                    val e = IllegalStateException("prise échouée (raison ${failure.reason})")
                    result.completeExceptionally(e)
                    gotImage.completeExceptionally(e)
                }
            }, handler)
            val image = try {
                withTimeout(STILL_TIMEOUT_MS) { gotImage.await() }
            } catch (e: Exception) {
                // Say whether the camera finished the capture without delivering the picture.
                val r = if (result.isCompleted) runCatching { result.getCompleted() }.getOrNull() else null
                val got = when {
                    r != null -> "; résultat reçu sans image : " + r.keys
                        .filter { CameraReport.isVendor(it.name) && CameraReport.relevant(it.name) && !it.name.endsWith("sensor_mode_info") }
                        .joinToString(", ") { k -> "${k.name.substringAfterLast('.')} = ${vendorValue(k.name, runCatching { r.get(k) }.getOrNull())}" }
                    result.isCompleted -> "; prise signalée en échec"
                    else -> "; aucun résultat de prise"
                }
                throw IllegalStateException("${describe(e)}$got (${notes.joinToString(", ")})")
            }
            val elapsed = SystemClock.elapsedRealtime() - started
            val total = runCatching { withTimeout(RESULT_TIMEOUT_MS) { result.await() } }.getOrNull()
            return try {
                buildString {
                    if (notes.isNotEmpty()) appendLine("   ${notes.joinToString(", ")}")
                    append("   OK : image ${image.width}×${image.height} reçue en ${elapsed} ms")
                    total?.let { t ->
                        append(" · ISO ${t.get(CaptureResult.SENSOR_SENSITIVITY) ?: "?"}")
                        t.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { append(" · ${Format.shutter(it)}") }
                    }
                    appendLine()
                    append(
                        when {
                            image.format == ImageFormat.JPEG -> "   JPEG de ${image.planes[0].buffer.remaining() / 1_000_000} Mo"
                            a.fullStats -> RawStats.describe(image)
                            else -> RawStats.filled(image)
                        },
                    )
                    total?.let { t ->
                        t.keys.filter { CameraReport.isVendor(it.name) && (a.dumpAll || CameraReport.relevant(it.name)) }
                            .sortedBy { it.name }
                            .forEach { k -> append("\n   [résultat] ${k.name} = ${vendorValue(k.name, runCatching { t.get(k) }.getOrNull())}") }
                    }
                    defaults.forEach { append("\n").append(it) }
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
            runCatching { binning?.close() }
        }
    }

    /** A size setting: Android's Size type, else two ints. */
    private fun setSize(b: CaptureRequest.Builder, name: String, size: Size): String {
        val asSize = runCatching { b.set(CaptureRequest.Key(name, Size::class.java), size) }
        if (asSize.isSuccess) return "prise : ${name.substringAfterLast('.')} = ${size.width}×${size.height} appliqué"
        val asInts = runCatching { b.set(CaptureRequest.Key(name, IntArray::class.java), intArrayOf(size.width, size.height)) }
        if (asInts.isSuccess) return "prise : ${name.substringAfterLast('.')} = [${size.width}, ${size.height}] appliqué"
        Log.w(TAG, "cannot set $name", asInts.exceptionOrNull())
        return "prise : ${name.substringAfterLast('.')} refusé (${asInts.exceptionOrNull()?.javaClass?.simpleName})"
    }

    /** A brand characteristic stored as int32 values, or null when the phone does not have it. */
    private fun readInts(c: CameraCharacteristics, name: String): IntArray? =
        runCatching { c.get(CameraCharacteristics.Key(name, IntArray::class.java)) }.getOrNull()

    /** A brand characteristic of unknown type, as text. */
    private fun readAny(c: CameraCharacteristics, name: String): String {
        val types = listOf(IntArray::class.java, ByteArray::class.java, FloatArray::class.java, LongArray::class.java)
        for (t in types) {
            val v = runCatching { c.get(CameraCharacteristics.Key(name, t)) }.getOrNull()
            if (v != null) return CameraReport.value(v)
        }
        return "absent"
    }

    /**
     * Sets a vendor tag whose value type is not public: tries a byte (u8 tags such as
     * [REMOSAIC_TAG]), an int, then one-element arrays. The framework refuses a wrong type or
     * an unknown name when the value is set. Returns a short note of what happened.
     */
    private fun setVendor(b: CaptureRequest.Builder, name: String, value: Int, where: String): String {
        val tries = listOf<() -> Unit>(
            { b.set(CaptureRequest.Key(name, Byte::class.javaObjectType), value.toByte()) },
            { b.set(CaptureRequest.Key(name, Int::class.javaObjectType), value) },
            { b.set(CaptureRequest.Key(name, IntArray::class.java), intArrayOf(value)) },
            { b.set(CaptureRequest.Key(name, ByteArray::class.java), byteArrayOf(value.toByte())) },
            { b.set(CaptureRequest.Key(name, Long::class.javaObjectType), value.toLong()) },
        )
        var last: Throwable? = null
        for (t in tries) {
            val r = runCatching { t() }
            if (r.isSuccess) return "$where : ${name.substringAfterLast('.')} = $value appliqué"
            last = r.exceptionOrNull()
        }
        Log.w(TAG, "cannot set $name", last)
        return "$where : ${name.substringAfterLast('.')} refusé (${last?.javaClass?.simpleName})"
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

    /** Sensor mode tables are int32 records stored as bytes: shown whole, as integers. */
    private fun vendorValue(name: String, v: Any?): String =
        if (v is ByteArray && v.size % 4 == 0 && name.endsWith("sensor_mode_info")) {
            val b = java.nio.ByteBuffer.wrap(v).order(ByteOrder.LITTLE_ENDIAN)
            (0 until v.size / 4).joinToString(", ", "int32 [", "]") { b.getInt(it * 4).toString() }
        } else {
            CameraReport.value(v)
        }

    private fun describe(e: Throwable): String = when (e) {
        is TimeoutCancellationException -> "pas de réponse de la caméra à temps"
        else -> "${e.javaClass.simpleName}${e.message?.let { " : " + it.take(160) } ?: ""}"
    }

    private fun formatName(format: Int) = when (format) {
        ImageFormat.RAW10 -> "RAW10"
        ImageFormat.RAW12 -> "RAW12"
        ImageFormat.JPEG -> "JPEG"
        ImageFormat.YUV_420_888 -> "YUV"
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

        /** Only the size of the part of the buffer the camera really wrote. */
        fun filled(image: Image): String {
            val plane = image.planes[0]
            val buffer = plane.buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            val stride = plane.rowStride
            val read: (Int, Int) -> Int = when (image.format) {
                ImageFormat.RAW10 -> { x, y -> raw10(buffer, stride, x, y) }
                else -> { x, y -> buffer.getShort(y * stride + x * 2).toInt() and 0xFFFF }
            }
            return "   " + filledLine(image.width, image.height, stride, read)
        }

        /**
         * How many rows hold data, and what that is in bytes: a binned frame written into a
         * full-size buffer fills only its first rows.
         */
        fun filledLine(w: Int, h: Int, stride: Int, read: (Int, Int) -> Int): String {
            var rows = 0
            for (y in h - 1 downTo 0) {
                if ((0 until 32).any { i -> read(i * (w - 1) / 31, y) != 0 }) {
                    rows = y + 1
                    break
                }
            }
            val bytes = rows.toLong() * stride
            return "lignes remplies : $rows sur $h (%.1f Mo de données sur %.1f Mo)".format(
                Locale.FRANCE, bytes / 1e6, h.toLong() * stride / 1e6,
            )
        }

        /**
         * Quadrant means show whether the frame really fills the large buffer (a binned frame
         * written into a full-size buffer leaves three quarters empty); the 8 × 8 table of mean
         * values over the centre shows the colour-filter layout (Bayer, 2 × 2 or 4 × 4 blocks).
         */
        fun describe(w: Int, h: Int, stride: Int, read: (Int, Int) -> Int): String = buildString {
            append("   pas de ligne : $stride octets · ${filledLine(w, h, stride, read)}")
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
        /** Session setting the stock camera sets to true for its 200 MP captures. */
        const val SUPER_REMOSAIC_TAG = "com.xiaomi.control.qcfa.isSuperRemosaic"
        /** Full-size still request: the size the stock camera expects back. */
        const val EXPECT_SIZE_TAG = "com.xiaomi.qcfa.expectSize"
        /** Stock camera session modes: Ultra Pixel without its algorithm engine, and Pro Ultra Pixel RAW. */
        const val MODE_ULTRA_PIXEL = 33011
        /** Stock camera photo modes, where it switches to full size when it detects a remosaic scene. */
        const val MODE_MIUI_BACK = 32769
        const val MODE_ALGO_UP_NORMAL = 36869
        const val MODE_PRO_ULTRA_PIXEL_RAW = 36876
        private const val LARGE_PIXELS = 40_000_000L
        private val STREAM_LISTS = listOf(
            "xiaomi.scaler.availableSuperResolutionStreamConfigurations",
            "com.xiaomi.scaler.availableSuperResolutionStreamConfigurations",
            "org.codeaurora.qcamera3.quadra_cfa.availableStreamConfigurations",
            "com.xiaomi.scaler.availableManualRawStreamConfigurations",
            "xiaomi.scaler.availableStreamConfigurations",
            "com.xiaomi.scaler.availableStreamConfigurations",
            "xiaomi.scaler.availableLimitStreamConfigurations",
        )
        private val FLAG_TAGS = listOf(
            "com.xiaomi.qcfa.supported",
            "com.xiaomi.qcfa.customSizes",
            "org.codeaurora.qcamera3.quadra_cfa.is_qcfa_sensor",
            "com.xiaomi.miCam.sensorInfo.qcfaSupported",
            "com.xiaomi.camera.supportedfeatures.ultraPixelCaptureDuration",
        )
        const val SENSOR_MODE_TAG = "org.codeaurora.qcamera3.sensor_meta_data.current_mode"
        const val XIAOMI_OPERATION = "com.xiaomi.sessionparams.operation"
        const val XIAOMI_FULL_SIZE = "com.xiaomi.sessionparams.previewFullSize"
        /** Vendor session mode of the 200 MP capture on the Xiaomi 17 Ultra. */
        const val VENDOR_MODE_200MP = 0x9004
        private const val USAGE_CPU = 0x3L
        /** CPU read + RenderScript: the camera service then keeps the requested size as is. */
        private const val USAGE_FULL_SIZE = 0x100003L
        private const val OPEN_TIMEOUT_MS = 5_000L
        private const val CONFIGURE_TIMEOUT_MS = 8_000L
        private const val WARMUP_MS = 1_200L
        private const val STILL_TIMEOUT_MS = 25_000L
        private const val RESULT_TIMEOUT_MS = 2_000L
    }
}
