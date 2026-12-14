package com.example

import com.example.raw.LosslessJpegDecoder
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Deflater

/**
 * Generates genuine spec-compliant binary TIFF-EP / Adobe DNG 1.4 test fixtures for automated
 * testing without external assets:
 * - Uncompressed 14-bit Bayer RGGB DNG (single-strip, full DNG + EXIF metadata)
 * - Lossless JPEG (ITU-T T.81 SOF3, Compression=7) 14-bit Bayer RGGB DNG
 * - Linear DNG 16-bit 3-channel RGB (Uncompressed & Deflate/ZIP Compression=8)
 * - Unsupported Lossy DNG (Compression=34892), synthetic CR3/NEF, and truncated/corrupted DNGs
 */
object DngTestFixtureBuilder {

    private const val TYPE_BYTE = 1
    private const val TYPE_ASCII = 2
    private const val TYPE_SHORT = 3
    private const val TYPE_LONG = 4
    private const val TYPE_RATIONAL = 5
    private const val TYPE_SRATIONAL = 10

    private data class TagEntry(
        val id: Int,
        val type: Int,
        val count: Int,
        val payload: ByteArray
    )

    private class TiffWriter(private val order: ByteOrder = ByteOrder.LITTLE_ENDIAN) {
        private val out = ByteArrayOutputStream()

        fun writeHeader(firstIfdOffset: Int) {
            if (order == ByteOrder.LITTLE_ENDIAN) {
                out.write('I'.code); out.write('I'.code)
            } else {
                out.write('M'.code); out.write('M'.code)
            }
            writeU16(42)
            writeU32(firstIfdOffset)
        }

        fun size(): Int = out.size()

        fun writeBytes(data: ByteArray) = out.write(data)

        fun writeU16(v: Int) {
            val buf = ByteBuffer.allocate(2).order(order).putShort(v.toShort()).array()
            out.write(buf)
        }

        fun writeU32(v: Int) {
            val buf = ByteBuffer.allocate(4).order(order).putInt(v).array()
            out.write(buf)
        }

        fun toByteArray(): ByteArray = out.toByteArray()
    }

    private fun packShorts(order: ByteOrder, vararg values: Int): ByteArray {
        val bb = ByteBuffer.allocate(values.size * 2).order(order)
        for (v in values) bb.putShort(v.toShort())
        return bb.array()
    }

    private fun packLongs(order: ByteOrder, vararg values: Int): ByteArray {
        val bb = ByteBuffer.allocate(values.size * 4).order(order)
        for (v in values) bb.putInt(v)
        return bb.array()
    }

    private fun packRationals(order: ByteOrder, pairs: List<Pair<Int, Int>>): ByteArray {
        val bb = ByteBuffer.allocate(pairs.size * 8).order(order)
        for ((num, den) in pairs) {
            bb.putInt(num)
            bb.putInt(den)
        }
        return bb.array()
    }

    private fun packAscii(text: String): ByteArray = (text + "\u0000").toByteArray(Charsets.US_ASCII)

    private fun serializeIfd(
        tags: List<TagEntry>,
        baseOffset: Int,
        order: ByteOrder
    ): ByteArray {
        val sorted = tags.sortedBy { it.id }
        val dirSize = 2 + sorted.size * 12 + 4
        val dataBuf = ByteArrayOutputStream()
        val entryOut = ByteArrayOutputStream()
        val dirWriter = ByteBuffer.allocate(2).order(order).putShort(sorted.size.toShort()).array()
        entryOut.write(dirWriter)

        for (tag in sorted) {
            val header = ByteBuffer.allocate(12).order(order)
            header.putShort(tag.id.toShort())
            header.putShort(tag.type.toShort())
            header.putInt(tag.count)
            if (tag.payload.size <= 4) {
                val padded = ByteArray(4)
                System.arraycopy(tag.payload, 0, padded, 0, tag.payload.size)
                header.put(padded)
            } else {
                val valOffset = baseOffset + dirSize + dataBuf.size()
                header.putInt(valOffset)
                dataBuf.write(tag.payload)
                if (dataBuf.size() % 2 != 0) dataBuf.write(0)
            }
            entryOut.write(header.array())
        }
        // Next IFD offset = 0
        entryOut.write(ByteArray(4))
        entryOut.write(dataBuf.toByteArray())
        return entryOut.toByteArray()
    }

    /**
     * Generates a 14-bit Bayer RGGB sensor mosaic containing:
     * - Smooth high-bit-depth horizontal ramp (for testing >8-bit gradient preservation)
     * - Distinct color patches and neutral gray target at center (for RAW WB & eyedropper tests)
     * - Optional highlight clipping zone (partial R-channel clip + full 3-channel clip)
     */
    fun generateBayer14BitSamples(
        width: Int,
        height: Int,
        blackLevel: Int = 512,
        whiteLevel: Int = 16383,
        includeClippedHighlights: Boolean = false,
        warmTintBias: Boolean = false
    ): IntArray {
        val span = (whiteLevel - blackLevel).toFloat()
        val samples = IntArray(width * height)
        for (y in 0 until height) {
            val fy = y.toFloat() / (height - 1).coerceAtLeast(1)
            for (x in 0 until width) {
                val fx = x.toFloat() / (width - 1).coerceAtLeast(1)
                val evenRow = (y and 1) == 0
                val evenCol = (x and 1) == 0
                val ch = when {
                    evenRow && evenCol -> 0 // R
                    !evenRow && !evenCol -> 2 // B
                    else -> 1 // G
                }

                // Sensor-space normalized reflectance (0..1+)
                var rNorm = 0.08f + fx * 0.72f
                var gNorm = 0.08f + (fx * 0.65f + fy * 0.15f)
                var bNorm = 0.08f + (fx * 0.55f + (1f - fy) * 0.12f)

                if (warmTintBias) {
                    // Warm tungsten-like cast in camera space (strong R, weaker B)
                    rNorm *= 1.35f
                    bNorm *= 0.62f
                }

                // Neutral gray patch in center-right (0.45..0.55 x, 0.45..0.55 y)
                if (fx in 0.42f..0.58f && fy in 0.42f..0.58f) {
                    // Camera neutral responds to AsShotNeutral (0.55, 1.0, 0.70)
                    rNorm = if (warmTintBias) 0.58f else 0.275f
                    gNorm = 0.50f
                    bNorm = if (warmTintBias) 0.20f else 0.35f
                }

                if (includeClippedHighlights) {
                    // Partial clip (R clipped to 1.0, G=0.72, B=0.55) in top-right band
                    if (fx >= 0.70f && fx < 0.85f && fy <= 0.35f) {
                        rNorm = 1.0f
                        gNorm = 0.72f
                        bNorm = 0.55f
                    }
                    // Full 3-channel clip in far top-right corner
                    if (fx >= 0.85f && fy <= 0.35f) {
                        rNorm = 1.0f
                        gNorm = 1.0f
                        bNorm = 1.0f
                    }
                }

                val norm = when (ch) {
                    0 -> rNorm
                    1 -> gNorm
                    else -> bNorm
                }.coerceIn(0f, 1f)
                samples[y * width + x] = (blackLevel + norm * span).toInt().coerceIn(0, whiteLevel)
            }
        }
        return samples
    }

    /**
     * Builds a real binary Adobe DNG 1.4 file (Bayer RGGB or Linear RGB) with selectable compression:
     * - compression = 1 (Uncompressed 16-bit container with 14-bit or 16-bit samples)
     * - compression = 7 (Lossless JPEG SOF3)
     * - compression = 8 (Deflate / ZIP)
     * - compression = 34892 (Lossy JPEG DNG — intentionally unsupported)
     */
    fun buildDngBytes(
        width: Int = 64,
        height: Int = 48,
        bitDepth: Int = 14,
        compression: Int = 1,
        isLinearDng: Boolean = false,
        blackLevel: Int = 512,
        whiteLevel: Int = if (bitDepth == 14) 16383 else 65535,
        orientation: Int = 1,
        make: String = "PH Camera",
        model: String = "PH-1 Pro",
        lensModel: String = "35mm f/1.4",
        iso: Int = 200,
        asShotNeutral: Triple<Int, Int, Int> = Triple(5500, 10000, 7000), // / 10000
        customSamples: IntArray? = null,
        includeClippedHighlights: Boolean = false,
        warmTintBias: Boolean = false,
        order: ByteOrder = ByteOrder.LITTLE_ENDIAN
    ): ByteArray {
        val spp = if (isLinearDng) 3 else 1
        val samples = customSamples ?: if (isLinearDng) {
            // Smooth 16-bit linear RGB gradient with >1000 distinct steps across width
            val arr = IntArray(width * height * 3)
            val span = (whiteLevel - blackLevel).toFloat()
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val t = (y * width + x).toFloat() / (width * height - 1).coerceAtLeast(1)
                    val base = (y * width + x) * 3
                    arr[base] = (blackLevel + t * span * 0.92f).toInt().coerceIn(0, whiteLevel)
                    arr[base + 1] = (blackLevel + t * span * 0.88f).toInt().coerceIn(0, whiteLevel)
                    arr[base + 2] = (blackLevel + t * span * 0.84f).toInt().coerceIn(0, whiteLevel)
                }
            }
            arr
        } else {
            generateBayer14BitSamples(
                width = width,
                height = height,
                blackLevel = blackLevel,
                whiteLevel = whiteLevel,
                includeClippedHighlights = includeClippedHighlights,
                warmTintBias = warmTintBias
            )
        }

        // Encode raw pixel strip bytes
        val stripBytes: ByteArray = when (compression) {
            1 -> {
                // Uncompressed: 16-bit container if bitDepth > 8 (or exact bitDepth == 16)
                val bb = ByteBuffer.allocate(samples.size * 2).order(order)
                for (s in samples) bb.putShort(s.toShort())
                bb.array()
            }
            7 -> {
                // ITU-T T.81 Lossless JPEG (SOF3)
                LosslessJpegDecoder.encode(
                    samples = samples,
                    width = width,
                    height = height,
                    components = spp,
                    precision = bitDepth
                )
            }
            8 -> {
                // Deflate / ZIP over 16-bit samples (TIFF big-endian byte order for 16-bit Deflate)
                val rawBuf = ByteBuffer.allocate(samples.size * 2).order(order)
                for (s in samples) rawBuf.putShort(s.toShort())
                val rawArr = rawBuf.array()
                val deflater = Deflater()
                deflater.setInput(rawArr)
                deflater.finish()
                val out = ByteArrayOutputStream()
                val tmp = ByteArray(4096)
                while (!deflater.finished()) {
                    val n = deflater.deflate(tmp)
                    if (n > 0) out.write(tmp, 0, n)
                }
                deflater.end()
                out.toByteArray()
            }
            else -> byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
        }

        val containerBits = if (compression == 1 || compression == 8) 16 else bitDepth

        // Layout:
        // [0..7] TIFF Header (points to IFD0 at offset 8)
        // [8.. ] ExifIFD? Let's place pixel strip right after header, then ExifIFD, then IFD0!
        // Placing strip at offset 8 makes strip offset known deterministically!
        val stripOffset = 8
        val paddedStripLen = if (stripBytes.size % 2 == 0) stripBytes.size else stripBytes.size + 1
        val exifIfdOffset = stripOffset + paddedStripLen

        val exifTags = listOf(
            TagEntry(0x829A, TYPE_RATIONAL, 1, packRationals(order, listOf(1 to 250))), // ExposureTime 1/250s
            TagEntry(0x829D, TYPE_RATIONAL, 1, packRationals(order, listOf(28 to 10))), // FNumber f/2.8
            TagEntry(0x8827, TYPE_SHORT, 1, packShorts(order, iso)), // ISO
            TagEntry(0x920A, TYPE_RATIONAL, 1, packRationals(order, listOf(35 to 1))), // FocalLength 35mm
            TagEntry(0xA434, TYPE_ASCII, lensModel.length + 1, packAscii(lensModel)) // LensModel
        )
        val exifBytes = serializeIfd(exifTags, exifIfdOffset, order)
        val paddedExifLen = if (exifBytes.size % 2 == 0) exifBytes.size else exifBytes.size + 1
        val ifd0Offset = exifIfdOffset + paddedExifLen

        // Standard D65/A ColorMatrix1/2 (XYZ -> Camera, scaled by 10000)
        // Well-conditioned matrix close to sRGB-camera response
        val cm1 = listOf(
            6988 to 10000, -1384 to 10000, -714 to 10000,
            -5631 to 10000, 13410 to 10000, 2447 to 10000,
            -1485 to 10000, 2204 to 10000, 7318 to 10000
        )
        val cm2 = listOf(
            6722 to 10000, -635 to 10000, -963 to 10000,
            -4287 to 10000, 12460 to 10000, 2028 to 10000,
            -908 to 10000, 2162 to 10000, 5668 to 10000
        )

        val ifd0Tags = mutableListOf(
            TagEntry(0x00FE, TYPE_LONG, 1, packLongs(order, 0)), // NewSubfileType = 0 (Full-resolution image)
            TagEntry(0x0100, TYPE_LONG, 1, packLongs(order, width)),
            TagEntry(0x0101, TYPE_LONG, 1, packLongs(order, height)),
            TagEntry(
                0x0102,
                TYPE_SHORT,
                spp,
                if (spp == 3) packShorts(order, containerBits, containerBits, containerBits)
                else packShorts(order, containerBits)
            ),
            TagEntry(0x0103, TYPE_SHORT, 1, packShorts(order, compression)),
            TagEntry(0x0106, TYPE_SHORT, 1, packShorts(order, if (isLinearDng) 34892 else 32803)),
            TagEntry(0x010F, TYPE_ASCII, make.length + 1, packAscii(make)),
            TagEntry(0x0110, TYPE_ASCII, model.length + 1, packAscii(model)),
            TagEntry(0x0111, TYPE_LONG, 1, packLongs(order, stripOffset)),
            TagEntry(0x0112, TYPE_SHORT, 1, packShorts(order, orientation)),
            TagEntry(0x0115, TYPE_SHORT, 1, packShorts(order, spp)),
            TagEntry(0x0116, TYPE_LONG, 1, packLongs(order, height)), // RowsPerStrip
            TagEntry(0x0117, TYPE_LONG, 1, packLongs(order, stripBytes.size)),
            TagEntry(0x8769, TYPE_LONG, 1, packLongs(order, exifIfdOffset)),
            TagEntry(0xC612, TYPE_BYTE, 4, byteArrayOf(1, 4, 0, 0)), // DNGVersion 1.4.0.0
            TagEntry(0xC61A, TYPE_SHORT, 1, packShorts(order, blackLevel)),
            TagEntry(0xC61D, TYPE_LONG, 1, packLongs(order, whiteLevel)),
            TagEntry(0xC621, TYPE_SRATIONAL, 9, packRationals(order, cm1)),
            TagEntry(0xC622, TYPE_SRATIONAL, 9, packRationals(order, cm2)),
            TagEntry(
                0xC628,
                TYPE_RATIONAL,
                3,
                packRationals(
                    order,
                    listOf(
                        asShotNeutral.first to 10000,
                        asShotNeutral.second to 10000,
                        asShotNeutral.third to 10000
                    )
                )
            ),
            TagEntry(0xC65A, TYPE_SHORT, 1, packShorts(order, 17)), // Standard Light A
            TagEntry(0xC65B, TYPE_SHORT, 1, packShorts(order, 21)), // D65
            TagEntry(0xC68D, TYPE_LONG, 4, packLongs(order, 0, 0, height, width)) // ActiveArea [t, l, b, r]
        )

        if (!isLinearDng) {
            ifd0Tags += TagEntry(0x828D, TYPE_SHORT, 2, packShorts(order, 2, 2)) // CFARepeatPatternDim
            ifd0Tags += TagEntry(0x828E, TYPE_BYTE, 4, byteArrayOf(0, 1, 1, 2)) // RGGB
        }

        val ifd0Bytes = serializeIfd(ifd0Tags, ifd0Offset, order)

        val writer = TiffWriter(order)
        writer.writeHeader(ifd0Offset)
        writer.writeBytes(stripBytes)
        if (stripBytes.size % 2 != 0) writer.writeBytes(byteArrayOf(0))
        writer.writeBytes(exifBytes)
        if (exifBytes.size % 2 != 0) writer.writeBytes(byteArrayOf(0))
        writer.writeBytes(ifd0Bytes)
        return writer.toByteArray()
    }

    /** Synthetic Canon CR3 ISO-BMFF header (`ftypcrx `). */
    fun buildSyntheticCr3Bytes(): ByteArray = byteArrayOf(
        0x00, 0x00, 0x00, 0x18,
        'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
        'c'.code.toByte(), 'r'.code.toByte(), 'x'.code.toByte(), ' '.code.toByte(),
        0x00, 0x00, 0x00, 0x01,
        'c'.code.toByte(), 'r'.code.toByte(), 'x'.code.toByte(), ' '.code.toByte(),
        'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte()
    )

    /** Synthetic Nikon NEF (TIFF header without DNG tags). */
    fun buildSyntheticNefBytes(): ByteArray = byteArrayOf(
        'M'.code.toByte(), 'M'.code.toByte(), 0x00, 0x2A,
        0x00, 0x00, 0x00, 0x08,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00
    )
}
