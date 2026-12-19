package com.procam.camera

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToLong

/**
 * Everything a DNG needs, independent of Camera2, so the writer can be tested on the JVM.
 * Matrices are row-major 3x3.
 */
class DngData(
    val width: Int,
    val height: Int,
    /** CFA colours of the 2x2 tile, row-major: 0 red, 1 green, 2 blue. */
    val cfa: IntArray,
    /** Black level for each position of the 2x2 tile, row-major. */
    val blackLevel: DoubleArray,
    val whiteLevel: Int,
    /** XYZ -> camera native, for [illuminant1]. */
    val colorMatrix1: DoubleArray,
    val illuminant1: Int,
    val colorMatrix2: DoubleArray? = null,
    val illuminant2: Int? = null,
    val calibration1: DoubleArray? = null,
    val calibration2: DoubleArray? = null,
    /** Camera-native values of a neutral surface under the scene light (white balance). */
    val asShotNeutral: DoubleArray,
    /** EXIF orientation (1 normal, 6 rotate 90, 3 rotate 180, 8 rotate 270). */
    val orientation: Int,
    val make: String,
    val model: String,
    val software: String,
    /** "YYYY:MM:DD HH:MM:SS". */
    val dateTime: String,
    val iso: Int? = null,
    val exposureSeconds: Double? = null,
    val fNumber: Double? = null,
    val focalLength: Double? = null,
    /** Lens shading gains, or null. */
    val shading: ShadingMap? = null,
    /**
     * Noise model (S, O): variance = S * x + O for a normalised signal x. Raw converters size their
     * noise reduction from it. Null when the camera gives none.
     */
    val noiseProfile: DoubleArray? = null,
    /** "Stacked N frames" note for the description tag, or null. */
    val description: String? = null,
    /** Writes height rows of width little-endian 16-bit samples and returns the largest sample. */
    val writePixels: (OutputStream) -> Int,
)

/**
 * Sanity rules for values read from the camera. Some phones publish incomplete or odd metadata
 * (a zero white level, a zero neutral, a singular matrix); a DNG must never carry those, because
 * raw converters divide by them. Every rule falls back to a safe, ordinary value.
 */
object DngValues {
    private fun finite(v: Double) = !v.isNaN() && !v.isInfinite()

    /** First candidate white level that is plausible for 16-bit samples, else 10-bit full scale. */
    fun whiteLevel(vararg candidates: Int?): Int =
        candidates.firstOrNull { it != null && it in 16..65535 } ?: 1023

    /** Raises the white level when the data goes above it (the camera under-reported its range). */
    fun whiteForData(white: Int, maxSample: Int, black: DoubleArray): Int {
        var w = white
        if (maxSample > w) {
            w = 1
            while (w < maxSample) w = w * 2 + 1
            w = w.coerceAtMost(65535)
        }
        val minWhite = (black.maxOrNull() ?: 0.0).toInt() + 16
        return w.coerceAtLeast(minWhite).coerceAtMost(65535)
    }

    /** Four black levels below a quarter of the white level, else 0. */
    fun blackLevel(white: Int, vararg candidates: DoubleArray?): DoubleArray =
        candidates.firstOrNull { c -> c != null && c.size == 4 && c.all { finite(it) && it >= 0 && it < white / 4.0 } }
            ?.copyOf() ?: DoubleArray(4)

    /** White-balance gains (R, G, B), each finite and within 0.1..20, else typical daylight gains. */
    fun gains(g: DoubleArray?): DoubleArray =
        g?.takeIf { it.size == 3 && it.all { v -> finite(v) && v in 0.1..20.0 } } ?: doubleArrayOf(2.0, 1.0, 1.6)

    /**
     * AsShotNeutral: three positive finite values, normalised so the largest is 1. From the
     * camera's neutral point if sane, else from the gains.
     */
    fun neutral(point: DoubleArray?, gains: DoubleArray): DoubleArray {
        val n = point?.takeIf { it.size == 3 && it.all { v -> finite(v) && v > 0.01 && v < 100.0 } }
            ?: doubleArrayOf(gains[1] / gains[0], 1.0, gains[1] / gains[2])
        val max = n.maxOrNull()!!
        return DoubleArray(3) { (n[it] / max).coerceIn(0.01, 1.0) }
    }

    /** A 3x3 matrix with finite, bounded entries that can be inverted, else null. */
    fun matrix(m: DoubleArray?): DoubleArray? {
        if (m == null || m.size != 9 || !m.all { finite(it) && kotlin.math.abs(it) < 100.0 }) return null
        if (m.all { kotlin.math.abs(it) < 1e-9 }) return null
        return m.takeIf { runCatching { DngWriter.invert(it) }.isSuccess && DngWriter.invert(it).all { v -> finite(v) } }
    }

    /** EXIF light source codes the DNG specification accepts for calibration. */
    fun illuminant(code: Int?): Int? = code?.takeIf { it in 1..24 && it !in 5..8 && it !in 16..16 }
}

/**
 * Lens shading map: [gains] holds, for each of the four CFA tile positions (row-major), rows x
 * columns gains spread evenly over the image.
 */
class ShadingMap(val rows: Int, val columns: Int, val gains: Array<FloatArray>)

/**
 * Minimal, standards-conforming DNG 1.4 writer: one uncompressed CFA image in IFD0, an Exif IFD,
 * and an optional GainMap opcode list for lens shading. Used when Android's DngCreator refuses a
 * camera that does not publish all of its calibration metadata.
 */
object DngWriter {

    private const val BYTE = 1
    private const val ASCII = 2
    private const val SHORT = 3
    private const val LONG = 4
    private const val RATIONAL = 5
    private const val UNDEFINED = 7
    private const val SRATIONAL = 10
    private const val DOUBLE = 12

    private class Entry(val tag: Int, val type: Int, val count: Int, val data: ByteArray)

    fun write(d: DngData, out: OutputStream) {
        require(d.cfa.size == 4 && d.blackLevel.size == 4) { "CFA and black level need 4 values" }
        val imageBytes = d.width.toLong() * d.height * 2
        require(imageBytes < Int.MAX_VALUE) { "Image too large" }

        // Layout: header (8) | pixels | IFD0 | IFD0 values | Exif IFD | Exif values.
        // The IFDs follow the pixels, so their values can use what the pixels revealed.
        val ifd0Offset = align(8 + imageBytes.toInt())
        val exif = exifEntries(d)
        val ifd0Size = ifdSize(ifd0Entries(d, imageBytes.toInt(), exifOffset = 0, white = d.whiteLevel))
        val exifOffset = ifd0Offset + ifd0Size

        val header = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        header.put('I'.code.toByte()).put('I'.code.toByte()).putShort(42).putInt(ifd0Offset)
        out.write(header.array())

        val counting = CountingStream(out)
        val maxSample = d.writePixels(counting)
        check(counting.count == imageBytes) { "Pixel writer produced ${counting.count} bytes, expected $imageBytes" }
        repeat(ifd0Offset - 8 - imageBytes.toInt()) { out.write(0) }

        val white = DngValues.whiteForData(d.whiteLevel, maxSample, d.blackLevel)
        val ifd0Final = ifd0Entries(d, imageBytes.toInt(), exifOffset, white)
        check(ifdSize(ifd0Final) == ifd0Size)
        out.write(serializeIfd(ifd0Final, ifd0Offset))
        out.write(serializeIfd(exif, exifOffset))
        out.flush()
    }

    private fun ifd0Entries(d: DngData, imageBytes: Int, exifOffset: Int, white: Int): List<Entry> {
        val e = mutableListOf(
            long(254, 0),
            long(256, d.width),
            long(257, d.height),
            short(258, 16),
            short(259, 1),
            short(262, 32803),
            ascii(271, d.make),
            ascii(272, d.model),
            long(273, 8),
            short(274, d.orientation),
            short(277, 1),
            long(278, d.height),
            long(279, imageBytes),
            short(284, 1),
            ascii(305, d.software),
            ascii(306, d.dateTime),
            Entry(33421, SHORT, 2, shorts(2, 2)),
            Entry(33422, BYTE, 4, d.cfa.map { it.toByte() }.toByteArray()),
            long(34665, exifOffset),
            Entry(50706, BYTE, 4, byteArrayOf(1, 4, 0, 0)),
            // Opcode lists need a DNG 1.3 reader.
            Entry(50707, BYTE, 4, if (d.shading != null) byteArrayOf(1, 3, 0, 0) else byteArrayOf(1, 1, 0, 0)),
            ascii(50708, "${d.make} ${d.model}"),
            Entry(50710, BYTE, 3, byteArrayOf(0, 1, 2)),
            short(50711, 1),
            Entry(50713, SHORT, 2, shorts(2, 2)),
            Entry(50714, RATIONAL, 4, rationals(d.blackLevel, signed = false)),
            long(50717, white),
            Entry(50721, SRATIONAL, 9, rationals(d.colorMatrix1, signed = true)),
            Entry(50728, RATIONAL, 3, rationals(d.asShotNeutral, signed = false)),
            short(50778, d.illuminant1),
        )
        d.colorMatrix2?.let { e += Entry(50722, SRATIONAL, 9, rationals(it, signed = true)) }
        d.calibration1?.let { e += Entry(50723, SRATIONAL, 9, rationals(it, signed = true)) }
        d.calibration2?.let { e += Entry(50724, SRATIONAL, 9, rationals(it, signed = true)) }
        d.illuminant2?.let { e += short(50779, it) }
        d.shading?.let {
            val opcodes = gainMapOpcodes(it, d.width, d.height)
            e += Entry(51009, UNDEFINED, opcodes.size, opcodes)
        }
        d.noiseProfile?.takeIf { p -> p.size == 2 && p.all { it.isFinite() && it >= 0 } && p.any { it > 0 } }?.let { p ->
            e += Entry(51041, DOUBLE, 2, le(16) { putDouble(p[0]); putDouble(p[1]) })
        }
        d.description?.let { e += ascii(270, it) }
        return e.sortedBy { it.tag }
    }

    private fun exifEntries(d: DngData): List<Entry> {
        val e = mutableListOf<Entry>()
        d.exposureSeconds?.let { e += Entry(33434, RATIONAL, 1, exposureRational(it)) }
        d.fNumber?.let { e += Entry(33437, RATIONAL, 1, rationals(doubleArrayOf(it), signed = false)) }
        d.iso?.let { e += short(34855, it.coerceIn(1, 65535)) }
        e += Entry(36864, UNDEFINED, 4, "0231".toByteArray())
        e += ascii(36867, d.dateTime)
        d.focalLength?.let { e += Entry(37386, RATIONAL, 1, rationals(doubleArrayOf(it), signed = false)) }
        return e.sortedBy { it.tag }
    }

    /** One GainMap opcode per CFA position, as DngCreator writes them. Opcode lists are big-endian. */
    internal fun gainMapOpcodes(map: ShadingMap, width: Int, height: Int): ByteArray {
        val bytes = ByteArrayOutputStream()
        val o = DataOutputStream(bytes)
        o.writeInt(4)
        for (pos in 0 until 4) {
            val r = pos / 2
            val c = pos % 2
            val points = map.rows * map.columns
            o.writeInt(9)                 // GainMap
            o.writeInt(0x01030000)        // DNG 1.3
            o.writeInt(0)                 // flags
            o.writeInt(76 + 4 * points)   // parameter bytes
            o.writeInt(r); o.writeInt(c); o.writeInt(height); o.writeInt(width)
            o.writeInt(0); o.writeInt(1)  // plane, planes
            o.writeInt(2); o.writeInt(2)  // row pitch, column pitch
            o.writeInt(map.rows); o.writeInt(map.columns)
            o.writeDouble(1.0 / (map.rows - 1).coerceAtLeast(1))
            o.writeDouble(1.0 / (map.columns - 1).coerceAtLeast(1))
            o.writeDouble(0.0); o.writeDouble(0.0)
            o.writeInt(1)                 // map planes
            map.gains[pos].forEach { o.writeFloat(it) }
        }
        o.flush()
        return bytes.toByteArray()
    }

    // region TIFF encoding

    private fun ifdSize(entries: List<Entry>): Int =
        align(2 + entries.size * 12 + 4) + entries.filter { it.data.size > 4 }.sumOf { align(it.data.size) }

    private fun serializeIfd(entries: List<Entry>, offset: Int): ByteArray {
        val size = ifdSize(entries)
        val b = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        b.putShort(entries.size.toShort())
        var valueOffset = offset + align(2 + entries.size * 12 + 4)
        val values = mutableListOf<ByteArray>()
        for (e in entries) {
            b.putShort(e.tag.toShort()).putShort(e.type.toShort()).putInt(e.count)
            if (e.data.size <= 4) {
                b.put(e.data)
                repeat(4 - e.data.size) { b.put(0) }
            } else {
                b.putInt(valueOffset)
                values += e.data
                valueOffset += align(e.data.size)
            }
        }
        b.putInt(0) // no next IFD
        while (b.position() < align(2 + entries.size * 12 + 4)) b.put(0)
        for (v in values) {
            b.put(v)
            if (v.size % 2 == 1) b.put(0)
        }
        return b.array()
    }

    private fun align(n: Int) = (n + 1) and 1.inv()

    private fun le(size: Int, block: ByteBuffer.() -> Unit): ByteArray =
        ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(block).array()

    private fun short(tag: Int, v: Int) = Entry(tag, SHORT, 1, le(2) { putShort(v.toShort()) })
    private fun long(tag: Int, v: Int) = Entry(tag, LONG, 1, le(4) { putInt(v) })
    private fun shorts(vararg v: Int) = le(v.size * 2) { v.forEach { putShort(it.toShort()) } }

    private fun ascii(tag: Int, s: String): Entry {
        val bytes = s.filter { it.code in 32..126 }.toByteArray(Charsets.US_ASCII) + 0
        return Entry(tag, ASCII, bytes.size, bytes)
    }

    private fun rationals(values: DoubleArray, signed: Boolean): ByteArray = le(values.size * 8) {
        val den = 10_000
        values.forEach { v ->
            val num = (v * den).roundToLong()
            putInt(if (signed) num.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt() else num.coerceIn(0, 0xFFFFFFFFL).toInt())
            putInt(den)
        }
    }

    /** 1/125 s is stored as 1/125, long exposures as n/10. */
    private fun exposureRational(seconds: Double): ByteArray = le(8) {
        if (seconds < 1.0) {
            putInt(1)
            putInt((1.0 / seconds).roundToLong().coerceIn(1, Int.MAX_VALUE.toLong()).toInt())
        } else {
            putInt((seconds * 10).roundToLong().toInt())
            putInt(10)
        }
    }

    private class CountingStream(private val out: OutputStream) : OutputStream() {
        var count = 0L
        override fun write(b: Int) {
            out.write(b); count++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len); count += len
        }
    }

    // endregion

    // region colour maths

    /** sRGB (D65) -> XYZ. */
    private val SRGB_TO_XYZ = doubleArrayOf(
        0.4124564, 0.3575761, 0.1804375,
        0.2126729, 0.7151522, 0.0721750,
        0.0193339, 0.1191920, 0.9503041,
    )

    /**
     * Derives a ColorMatrix from what the ISP applied to this frame, for cameras that publish no
     * calibration: camera -> sRGB is CCM x diag(gains), so XYZ -> camera is its inverse
     * composed with XYZ -> sRGB. The result is valid for D65 (EXIF illuminant 21).
     */
    fun colorMatrixFromCcm(ccm: DoubleArray, gains: DoubleArray): DoubleArray {
        val camToSrgb = mul(ccm, diag(gains))
        val camToXyz = mul(SRGB_TO_XYZ, camToSrgb)
        return invert(camToXyz)
    }

    fun diag(v: DoubleArray) = doubleArrayOf(v[0], 0.0, 0.0, 0.0, v[1], 0.0, 0.0, 0.0, v[2])

    fun mul(a: DoubleArray, b: DoubleArray) = DoubleArray(9) { i ->
        val r = i / 3
        val c = i % 3
        a[r * 3] * b[c] + a[r * 3 + 1] * b[3 + c] + a[r * 3 + 2] * b[6 + c]
    }

    fun mulVec(m: DoubleArray, v: DoubleArray) = DoubleArray(3) { r -> m[r * 3] * v[0] + m[r * 3 + 1] * v[1] + m[r * 3 + 2] * v[2] }

    fun invert(m: DoubleArray): DoubleArray {
        val (a, b, c) = Triple(m[0], m[1], m[2])
        val (d, e, f) = Triple(m[3], m[4], m[5])
        val (g, h, i) = Triple(m[6], m[7], m[8])
        val det = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g)
        require(kotlin.math.abs(det) > 1e-12) { "Singular colour matrix" }
        return doubleArrayOf(
            (e * i - f * h) / det, (c * h - b * i) / det, (b * f - c * e) / det,
            (f * g - d * i) / det, (a * i - c * g) / det, (c * d - a * f) / det,
            (d * h - e * g) / det, (b * g - a * h) / det, (a * e - b * d) / det,
        )
    }

    // endregion
}
