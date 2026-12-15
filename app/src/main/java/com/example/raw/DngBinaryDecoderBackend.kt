package com.example.raw

import java.util.zip.Inflater
import kotlin.math.min

/**
 * Genuine binary TIFF-EP / Adobe DNG 1.4+ decoder backend for PH Studio 1.3.
 *
 * Parses real binary DNG files directly from raw sensor bytes — NEVER substitutes embedded JPEG
 * previews as RAW input.
 *
 * Supported DNG features:
 * - Little-endian (`II`) and big-endian (`MM`) TIFF headers with cyclic-IFD & bounds protection.
 * - IFD0, SubIFDs (`0x014A`), and ExifIFD (`0x8769`).
 * - Both Bayer CFA RAW (`PhotometricInterpretation = 32803`) and Linear DNG (`PhotometricInterpretation = 34892`).
 * - Both Strip (`StripOffsets`/`StripByteCounts`) and Tile (`TileOffsets`/`TileByteCounts`) layouts.
 * - Compression `1` (Uncompressed 8/10/12/14/16-bit packed samples),
 *   Compression `7` (ITU-T T.81 Lossless JPEG via [LosslessJpegDecoder]),
 *   Compression `8` (Deflate/ZIP lossless compression).
 * - Full DNG sensor & color metadata (`BlackLevel`, `WhiteLevel`, `LinearizationTable`, `CFAPattern`,
 *   `ActiveArea`, `DefaultCropOrigin/Size`, `ColorMatrix1/2`, `ForwardMatrix1/2`, `AsShotNeutral`,
 *   `AnalogBalance`, `CameraCalibration1`, `CalibrationIlluminant1/2`, `Orientation`, EXIF tags).
 * - Separate embedded JPEG preview extraction strictly for library thumbnails.
 */
object DngBinaryDecoderBackend {

    const val BACKEND_NAME = "PH Studio Binary DNG Decoder (TIFF-EP / DNG 1.4)"

    // Standard TIFF / DNG / EXIF Tag IDs
    private const val TAG_NEW_SUBFILE_TYPE = 0x00FE
    private const val TAG_IMAGE_WIDTH = 0x0100
    private const val TAG_IMAGE_LENGTH = 0x0101
    private const val TAG_BITS_PER_SAMPLE = 0x0102
    private const val TAG_COMPRESSION = 0x0103
    private const val TAG_PHOTOMETRIC = 0x0106
    private const val TAG_MAKE = 0x010F
    private const val TAG_MODEL = 0x0110
    private const val TAG_STRIP_OFFSETS = 0x0111
    private const val TAG_ORIENTATION = 0x0112
    private const val TAG_SAMPLES_PER_PIXEL = 0x0115
    private const val TAG_ROWS_PER_STRIP = 0x0116
    private const val TAG_STRIP_BYTE_COUNTS = 0x0117
    private const val TAG_PREDICTOR = 0x013D
    private const val TAG_TILE_WIDTH = 0x0142
    private const val TAG_TILE_LENGTH = 0x0143
    private const val TAG_TILE_OFFSETS = 0x0144
    private const val TAG_TILE_BYTE_COUNTS = 0x0145
    private const val TAG_SUB_IFDS = 0x014A
    private const val TAG_JPEG_INTERCHANGE_OFFSET = 0x0201
    private const val TAG_JPEG_INTERCHANGE_LENGTH = 0x0202
    private const val TAG_CFA_REPEAT_DIM = 0x828D
    private const val TAG_CFA_PATTERN = 0x828E
    private const val TAG_EXPOSURE_TIME = 0x829A
    private const val TAG_F_NUMBER = 0x829D
    private const val TAG_EXIF_IFD = 0x8769
    private const val TAG_ISO_SPEED = 0x8827
    private const val TAG_DATETIME_ORIGINAL = 0x9003
    private const val TAG_FOCAL_LENGTH = 0x920A
    private const val TAG_FOCAL_LENGTH_35MM = 0xA405
    private const val TAG_LENS_MAKE = 0xA433
    private const val TAG_LENS_MODEL = 0xA434
    private const val TAG_DNG_VERSION = 0xC612
    private const val TAG_UNIQUE_CAMERA_MODEL = 0xC614
    private const val TAG_LINEARIZATION_TABLE = 0xC618
    private const val TAG_BLACK_LEVEL_REPEAT_DIM = 0xC619
    private const val TAG_BLACK_LEVEL = 0xC61A
    private const val TAG_WHITE_LEVEL = 0xC61D
    private const val TAG_DEFAULT_CROP_ORIGIN = 0xC61F
    private const val TAG_DEFAULT_CROP_SIZE = 0xC620
    private const val TAG_COLOR_MATRIX_1 = 0xC621
    private const val TAG_COLOR_MATRIX_2 = 0xC622
    private const val TAG_CAMERA_CALIBRATION_1 = 0xC623
    private const val TAG_ANALOG_BALANCE = 0xC627
    private const val TAG_AS_SHOT_NEUTRAL = 0xC628
    private const val TAG_CALIBRATION_ILLUM_1 = 0xC65A
    private const val TAG_CALIBRATION_ILLUM_2 = 0xC65B
    private const val TAG_ACTIVE_AREA = 0xC68D
    private const val TAG_FORWARD_MATRIX_1 = 0xC714
    private const val TAG_FORWARD_MATRIX_2 = 0xC715
    private const val TAG_OPCODE_LIST_1 = 0xC740
    private const val TAG_OPCODE_LIST_2 = 0xC741
    private const val TAG_OPCODE_LIST_3 = 0xC742

    private const val PHOTOMETRIC_CFA = 32803
    private const val PHOTOMETRIC_LINEAR_RAW = 34892

    private const val MAX_IFDS_VISITED = 32
    private const val MAX_ENTRIES_PER_IFD = 2048

    private class TiffTag(
        val id: Int,
        val type: Int,
        val count: Int,
        val valueOffset: Int
    )

    private class TiffIfd(
        val offset: Int,
        val tags: Map<Int, TiffTag>
    )

    private interface TiffBytes {
        val size: Int
        operator fun get(offset: Int): Byte
        fun copyOfRange(start: Int, end: Int): ByteArray
    }

    private class ArrayBytes(val data: ByteArray) : TiffBytes {
        override val size get() = data.size
        override fun get(offset: Int) = data[offset]
        override fun copyOfRange(start: Int, end: Int) = data.copyOfRange(start, end)
    }

    private class ChannelBytes(val channel: java.nio.channels.FileChannel) : TiffBytes {
        override val size = Math.toIntExact(channel.size())
        private var base = -1
        private var page = ByteArray(0)
        override fun get(offset: Int): Byte {
            require(offset in 0 until size)
            if (offset < base || offset - base >= page.size) {
                base = offset / 8192 * 8192
                page = copyOfRange(base, base + min(8192, size - base))
            }
            return page[offset - base]
        }
        override fun copyOfRange(start: Int, end: Int): ByteArray {
            require(start >= 0 && end in start..size)
            val buf = java.nio.ByteBuffer.allocate(end - start)
            while (buf.hasRemaining()) {
                if (channel.read(buf, start.toLong() + buf.position()) <= 0) throw java.io.EOFException()
            }
            return buf.array()
        }
    }

    private class TiffReader(private val bytes: TiffBytes, val littleEndian: Boolean) {
        val size: Int get() = bytes.size

        fun u8(off: Int): Int {
            if (off < 0 || off >= bytes.size) throw RawDecodeException("Leitura fora dos limites do arquivo DNG.")
            return bytes[off].toInt() and 0xFF
        }

        fun u16(off: Int): Int {
            if (off < 0 || off + 2 > bytes.size) throw RawDecodeException("Leitura u16 fora dos limites do DNG.")
            val b0 = bytes[off].toInt() and 0xFF
            val b1 = bytes[off + 1].toInt() and 0xFF
            return if (littleEndian) (b1 shl 8) or b0 else (b0 shl 8) or b1
        }

        fun s16(off: Int): Int = u16(off).toShort().toInt()

        fun u32(off: Int): Long {
            if (off < 0 || off + 4 > bytes.size) throw RawDecodeException("Leitura u32 fora dos limites do DNG.")
            val b0 = (bytes[off].toInt() and 0xFF).toLong()
            val b1 = (bytes[off + 1].toInt() and 0xFF).toLong()
            val b2 = (bytes[off + 2].toInt() and 0xFF).toLong()
            val b3 = (bytes[off + 3].toInt() and 0xFF).toLong()
            return if (littleEndian) {
                (b3 shl 24) or (b2 shl 16) or (b1 shl 8) or b0
            } else {
                (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
            }
        }

        fun s32(off: Int): Int = u32(off).toInt()

        fun typeByteSize(type: Int): Int = when (type) {
            1, 2, 6, 7 -> 1
            3, 8 -> 2
            4, 9, 11 -> 4
            5, 10, 12 -> 8
            else -> 1
        }

        fun readIfd(offset: Int): TiffIfd {
            if (offset < 8 || offset + 2 > bytes.size) {
                throw RawDecodeException("Offset IFD inválido no arquivo DNG ($offset).")
            }
            val count = u16(offset)
            if (count > MAX_ENTRIES_PER_IFD) {
                throw RawDecodeException("IFD excede o limite seguro de tags ($count).")
            }
            val map = LinkedHashMap<Int, TiffTag>(count)
            var p = offset + 2
            for (i in 0 until count) {
                if (p + 12 > bytes.size) break
                val tagId = u16(p)
                val type = u16(p + 2)
                val cnt = u32(p + 4).toInt().coerceAtLeast(0)
                val totalBytes = cnt.toLong() * typeByteSize(type).toLong()
                val valOff = if (totalBytes <= 4L) {
                    p + 8
                } else {
                    u32(p + 8).toInt()
                }
                map[tagId] = TiffTag(tagId, type, cnt, valOff)
                p += 12
            }
            return TiffIfd(offset, map)
        }

        fun readInts(tag: TiffTag?): IntArray {
            if (tag == null || tag.count <= 0) return IntArray(0)
            val safeCount = tag.count.coerceAtMost(65536)
            val step = typeByteSize(tag.type)
            val base = tag.valueOffset
            if (base < 0 || base.toLong() + safeCount.toLong() * step.toLong() > bytes.size.toLong()) {
                return IntArray(0)
            }
            return IntArray(safeCount) { idx ->
                val o = base + idx * step
                when (tag.type) {
                    1, 7 -> u8(o)
                    6 -> bytes[o].toInt()
                    3 -> u16(o)
                    8 -> s16(o)
                    4 -> u32(o).toInt()
                    9 -> s32(o)
                    5 -> {
                        val num = u32(o).toDouble()
                        val den = u32(o + 4).toDouble()
                        if (den != 0.0) (num / den).toInt() else 0
                    }
                    10 -> {
                        val num = s32(o).toDouble()
                        val den = s32(o + 4).toDouble()
                        if (den != 0.0) (num / den).toInt() else 0
                    }
                    else -> u8(o)
                }
            }
        }

        fun readFloats(tag: TiffTag?): List<Float> {
            if (tag == null || tag.count <= 0) return emptyList()
            val safeCount = tag.count.coerceAtMost(256)
            val step = typeByteSize(tag.type)
            val base = tag.valueOffset
            if (base < 0 || base.toLong() + safeCount.toLong() * step.toLong() > bytes.size.toLong()) {
                return emptyList()
            }
            val list = ArrayList<Float>(safeCount)
            for (idx in 0 until safeCount) {
                val o = base + idx * step
                val v = when (tag.type) {
                    1, 7 -> u8(o).toFloat()
                    3 -> u16(o).toFloat()
                    4 -> u32(o).toFloat()
                    8 -> s16(o).toFloat()
                    9 -> s32(o).toFloat()
                    5 -> {
                        val num = u32(o).toDouble()
                        val den = u32(o + 4).toDouble()
                        if (den != 0.0) (num / den).toFloat() else 0f
                    }
                    10 -> {
                        val num = s32(o).toDouble()
                        val den = s32(o + 4).toDouble()
                        if (den != 0.0) (num / den).toFloat() else 0f
                    }
                    11 -> Float.fromBits(s32(o))
                    else -> 0f
                }
                list.add(v)
            }
            return list
        }

        fun readDoubleFirst(tag: TiffTag?): Double? {
            if (tag == null || tag.count <= 0) return null
            val step = typeByteSize(tag.type)
            val o = tag.valueOffset
            if (o < 0 || o + step > bytes.size) return null
            return when (tag.type) {
                5 -> {
                    val num = u32(o).toDouble()
                    val den = u32(o + 4).toDouble()
                    if (den != 0.0) num / den else null
                }
                10 -> {
                    val num = s32(o).toDouble()
                    val den = s32(o + 4).toDouble()
                    if (den != 0.0) num / den else null
                }
                3 -> u16(o).toDouble()
                4 -> u32(o).toDouble()
                else -> null
            }
        }

        fun readString(tag: TiffTag?): String? {
            if (tag == null || tag.count <= 0) return null
            val safeLen = tag.count.coerceAtMost(512)
            val o = tag.valueOffset
            if (o < 0 || o + safeLen > bytes.size) return null
            val slice = bytes.copyOfRange(o, o + safeLen)
            val nul = slice.indexOf(0)
            val end = if (nul >= 0) nul else slice.size
            return String(slice, 0, end, Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
        }
    }

    private data class ParsedDngStructure(
        val reader: TiffReader,
        val ifd0: TiffIfd,
        val rawIfd: TiffIfd,
        val exifIfd: TiffIfd?,
        val previewIfd: TiffIfd?,
        val metadata: RawImageMetadata,
        val compressionCode: Int,
        val samplesPerPixel: Int
    )

    /**
     * Quickly inspects a DNG file header and IFDs without unpacking full sensor planes.
     */
    fun inspect(bytes: ByteArray): RawCompatibilityReport {
        return try {
            val parsed = parseStructure(ArrayBytes(bytes))
            val comp = parsed.metadata.compression
            val decodable = comp.isSupported &&
                parsed.metadata.bitDepth in 8..16 &&
                parsed.samplesPerPixel in setOf(1, 3)

            val unsupportedReason = when {
                !comp.isSupported ->
                    "Compressão DNG não suportada nesta versão (${comp.labelPt}, código ${parsed.compressionCode})."
                parsed.metadata.bitDepth !in 8..16 ->
                    "Profundidade de bits DNG não suportada (${parsed.metadata.bitDepth}-bit)."
                parsed.samplesPerPixel !in setOf(1, 3) ->
                    "Amostras por pixel não suportadas (${parsed.samplesPerPixel})."
                else -> null
            }

            RawCompatibilityReport(
                isRawFile = true,
                isDecodable = decodable,
                format = parsed.metadata.format,
                compression = comp,
                summaryPt = buildString {
                    append(parsed.metadata.format.labelPt)
                    append(" • ${parsed.metadata.effectiveWidth}×${parsed.metadata.effectiveHeight} px")
                    append(" • ${parsed.metadata.bitDepth}-bit")
                    append(" • ${comp.labelPt}")
                },
                unsupportedReasonPt = unsupportedReason,
                metadata = parsed.metadata,
                warnings = parsed.metadata.warnings
            )
        } catch (t: Throwable) {
            RawCompatibilityReport(
                isRawFile = true,
                isDecodable = false,
                format = RawFormat.UNSUPPORTED,
                compression = RawCompressionType.UNKNOWN,
                summaryPt = "Arquivo DNG inválido ou corrompido.",
                unsupportedReasonPt = t.localizedMessage ?: "Falha na leitura da estrutura TIFF/DNG."
            )
        }
    }

    /**
     * Extracts ONLY the embedded JPEG preview (if present) for fast library thumbnails.
     * NEVER call this for RAW development or RAW export.
     */
    fun extractEmbeddedPreviewOnly(bytes: ByteArray): ByteArray? {
        return runCatching {
            val parsed = parseStructure(ArrayBytes(bytes))
            extractEmbeddedJpegFromIfd(bytes, parsed.reader, parsed.previewIfd)
        }.getOrNull()
    }

    /**
     * Decodes genuine full-resolution sensor samples from a binary DNG file.
     * Enforces [RawMemoryEstimator] limits before allocating sensor arrays.
     */
    fun decode(
        bytes: ByteArray,
        availableHeapOverride: Long? = null,
        checkCancellation: () -> Unit = {}
    ): RawDecodedFrame {
        checkCancellation()
        if (bytes.size.toLong() > RawMemoryEstimator.MAX_RAW_FILE_BYTES) {
            throw RawDecodeException("Arquivo RAW excede o limite máximo de segurança.")
        }

        val parsed = parseStructure(ArrayBytes(bytes))
        val meta = parsed.metadata
        val comp = meta.compression
        if (!comp.isSupported) {
            throw UnsupportedRawFormatException(
                format = meta.format,
                compression = comp,
                message = "Compressão DNG não suportada (${comp.labelPt}, código ${parsed.compressionCode})."
            )
        }

        val rawW = meta.rawWidth
        val rawH = meta.rawHeight
        val spp = parsed.samplesPerPixel
        if (spp != 1 && spp != 3) {
            throw UnsupportedRawFormatException(
                format = meta.format,
                compression = comp,
                message = "Layout de canal DNG não suportado ($spp amostras/pixel)."
            )
        }

        RawMemoryEstimator.requireWithinBudget(
            width = rawW,
            height = rawH,
            samplesPerPixel = spp,
            fileSizeBytes = bytes.size.toLong(),
            availableHeapOverride = availableHeapOverride
        )

        checkCancellation()
        val samples = unpackSensorPlane(
            bytes = bytes,
            reader = parsed.reader,
            rawIfd = parsed.rawIfd,
            width = rawW,
            height = rawH,
            samplesPerPixel = spp,
            bitsPerSample = meta.bitDepth,
            compressionCode = parsed.compressionCode,
            checkCancellation = checkCancellation
        )

        val linTable = parsed.reader.readInts(parsed.rawIfd.tags[TAG_LINEARIZATION_TABLE])
            .takeIf { it.isNotEmpty() }

        val embeddedJpeg = extractEmbeddedJpegFromIfd(bytes, parsed.reader, parsed.previewIfd)

        return RawDecodedFrame(
            width = rawW,
            height = rawH,
            samplesPerPixel = spp,
            bitDepth = meta.bitDepth,
            bayerPattern = meta.bayerPattern,
            samples = samples,
            linearizationTable = linTable,
            metadata = meta,
            embeddedPreviewJpegBytes = embeddedJpeg,
            decodedBackend = BACKEND_NAME
        )
    }

    /** Seekable strip layout with sensor rows decoded on demand. */
    internal class StripSource(val width: Int, val height: Int, val read: (Int, Int) -> RawDecodedFrame)

    internal fun openStrips(channel: java.nio.channels.FileChannel): StripSource? {
        if (channel.size() !in 16L..Int.MAX_VALUE.toLong()) return null
        val bytes = ChannelBytes(channel)
        val p = parseStructure(bytes)
        val meta = p.metadata
        val w = meta.rawWidth
        val h = meta.rawHeight
        val spp = p.samplesPerPixel
        val tags = p.rawIfd.tags
        fun ints(id: Int) = p.reader.readInts(tags[id])
        val compression = p.compressionCode
        val predictor = ints(TAG_PREDICTOR).firstOrNull() ?: 1
        if (compression !in setOf(1, 7, 8, 32946) || meta.orientation != 1 ||
            (if (compression == 7) meta.bitDepth !in 8..16 else meta.bitDepth !in setOf(8, 16)) ||
            meta.opticalOpcodeIds.isNotEmpty() || (meta.isLinearDng && spp != 3) ||
            (!meta.isLinearDng && spp != 1) || TAG_TILE_OFFSETS in tags ||
            (ints(0x011c).firstOrNull() ?: 1) != 1 || (ints(0x010a).firstOrNull() ?: 1) != 1 ||
            (predictor != 1 && (compression !in setOf(8, 32946) || predictor != 2)) || ints(TAG_BITS_PER_SAMPLE).any { it != meta.bitDepth } ||
            (meta.activeArea.isNotEmpty() && meta.activeArea != listOf(0, 0, h, w)) ||
            meta.defaultCropOrigin.any { it != 0f } ||
            (meta.defaultCropSize.isNotEmpty() && meta.defaultCropSize != listOf(w.toFloat(), h.toFloat()))) return null
        val offsets = ints(TAG_STRIP_OFFSETS)
        val counts = ints(TAG_STRIP_BYTE_COUNTS)
        val rowsPerStrip = ints(TAG_ROWS_PER_STRIP).firstOrNull() ?: h
        if (rowsPerStrip <= 0 || offsets.size != (h - 1) / rowsPerStrip + 1 || counts.size != offsets.size) return null
        val pitch = w * spp * (meta.bitDepth / 8)
        for (i in offsets.indices) {
            val stripSamples = min(rowsPerStrip, h - i * rowsPerStrip).toLong() * w * spp
            val n = (stripSamples * meta.bitDepth + 7) / 8
            if (offsets[i] < 0 || counts[i] <= 0 || offsets[i].toLong() + counts[i] > bytes.size) return null
            if (compression == 1 && counts[i] < n) return null
            if (compression != 1 && (n > 2 * 1024 * 1024 || counts[i] > 3 * 1024 * 1024)) return null
            if (compression == 7 && stripSamples > 1_048_576) return null
        }
        val linearization = ints(TAG_LINEARIZATION_TABLE).takeIf { it.isNotEmpty() }
        val stripMeta = meta.copy(activeArea = emptyList(), defaultCropSize = emptyList(), defaultCropOrigin = emptyList())
        var cachedIndex = -1
        var cachedSamples = IntArray(0)
        return StripSource(w, h) { top, rows ->
            require(top >= 0 && top % 2 == 0 && rows > 0 && top <= h - rows && w.toLong() * rows <= 1_048_576)
            val samples = IntArray(w * rows * spp)
            for (i in 0 until rows) {
                val y = top + i
                val stripIndex = y / rowsPerStrip
                val rowInStrip = y % rowsPerStrip
                if (compression == 1) {
                    val start = offsets[stripIndex] + rowInStrip * pitch
                    val packed = bytes.copyOfRange(start, start + pitch)
                    val row = unpackBits(packed, 0, pitch, w * spp, meta.bitDepth, p.reader.littleEndian)
                    row.copyInto(samples, i * w * spp)
                } else {
                    if (stripIndex != cachedIndex) {
                        val start = offsets[stripIndex]
                        val packed = bytes.copyOfRange(start, start + counts[stripIndex])
                        val stripHeight = min(rowsPerStrip, h - stripIndex * rowsPerStrip)
                        cachedSamples = if (compression == 7) {
                            val decoded = LosslessJpegDecoder.decode(packed, maxSamples = w * stripHeight * spp)
                            val ordinary = decoded.width == w && decoded.components == spp
                            val pairedCfa = spp == 1 && decoded.components == 2 && decoded.width * 2 == w
                            if ((!ordinary && !pairedCfa) || decoded.height != stripHeight ||
                                decoded.precision != meta.bitDepth) {
                                throw RawDecodeException("Dimensões ou precisão da tira JPEG DNG incompatíveis.")
                            }
                            decoded.samples
                        } else decodeChunk(packed, 0, packed.size, w, stripHeight,
                            spp, meta.bitDepth, compression, predictor, p.reader.littleEndian)
                        cachedIndex = stripIndex
                    }
                    val start = rowInStrip * w * spp
                    cachedSamples.copyInto(samples, i * w * spp, start, start + w * spp)
                }
            }
            RawDecodedFrame(w, rows, spp, meta.bitDepth, meta.bayerPattern, samples, linearization, stripMeta)
        }
    }

    private fun parseStructure(bytes: TiffBytes): ParsedDngStructure {
        if (bytes.size < 16) {
            throw RawDecodeException("Arquivo muito pequeno para ser um TIFF/DNG válido.")
        }
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val littleEndian = when {
            b0 == 0x49 && b1 == 0x49 -> true  // "II"
            b0 == 0x4D && b1 == 0x4D -> false // "MM"
            else -> throw RawDecodeException("Cabeçalho TIFF inválido (esperado II ou MM).")
        }
        val reader = TiffReader(bytes, littleEndian)
        val magic = reader.u16(2)
        if (magic != 42) {
            throw RawDecodeException("Assinatura TIFF inválida (magic=$magic, esperado 42).")
        }
        val ifd0Offset = reader.u32(4).toInt()
        val ifd0 = reader.readIfd(ifd0Offset)

        // Collect IFD0 + all SubIFDs (protecting against cyclic offsets)
        val visited = HashSet<Int>()
        val allIfds = mutableListOf<TiffIfd>()
        fun collectIfdTree(ifd: TiffIfd, depth: Int) {
            if (depth > 4 || allIfds.size >= MAX_IFDS_VISITED) return
            if (!visited.add(ifd.offset)) return
            allIfds.add(ifd)
            val subOffsets = reader.readInts(ifd.tags[TAG_SUB_IFDS])
            for (subOff in subOffsets) {
                if (subOff >= 8 && subOff < bytes.size - 2 && subOff !in visited) {
                    runCatching { reader.readIfd(subOff) }.getOrNull()?.let { sub ->
                        collectIfdTree(sub, depth + 1)
                    }
                }
            }
        }
        collectIfdTree(ifd0, 0)

        // Find ExifIFD
        val exifOff = reader.readInts(ifd0.tags[TAG_EXIF_IFD]).firstOrNull()
        val exifIfd = exifOff?.takeIf { it >= 8 && it < bytes.size - 2 }?.let {
            runCatching { reader.readIfd(it) }.getOrNull()
        }

        // Select full-resolution RAW IFD (Photometric = CFA 32803 or LinearRaw 34892)
        val rawCandidates = allIfds.filter { ifd ->
            val photo = reader.readInts(ifd.tags[TAG_PHOTOMETRIC]).firstOrNull()
            photo == PHOTOMETRIC_CFA || photo == PHOTOMETRIC_LINEAR_RAW
        }
        val rawIfd = rawCandidates.maxByOrNull { ifd ->
            val w = reader.readInts(ifd.tags[TAG_IMAGE_WIDTH]).firstOrNull() ?: 0
            val h = reader.readInts(ifd.tags[TAG_IMAGE_LENGTH]).firstOrNull() ?: 0
            val subType = reader.readInts(ifd.tags[TAG_NEW_SUBFILE_TYPE]).firstOrNull() ?: 0
            val fullResBonus = if ((subType and 1) == 0) 1_000_000_000L else 0L
            fullResBonus + w.toLong() * h.toLong()
        } ?: throw RawDecodeException("Nenhum plano RAW (CFA ou LinearRaw) encontrado neste arquivo DNG.")

        // Locate optional embedded preview IFD (strictly for thumbnails)
        val previewIfd = allIfds.firstOrNull { ifd ->
            ifd.offset != rawIfd.offset &&
                (ifd.tags.containsKey(TAG_JPEG_INTERCHANGE_OFFSET) ||
                    (reader.readInts(ifd.tags[TAG_COMPRESSION]).firstOrNull() in setOf(6, 7) &&
                        reader.readInts(ifd.tags[TAG_PHOTOMETRIC]).firstOrNull() !in setOf(PHOTOMETRIC_CFA, PHOTOMETRIC_LINEAR_RAW)))
        }

        val rawW = reader.readInts(rawIfd.tags[TAG_IMAGE_WIDTH]).firstOrNull() ?: 0
        val rawH = reader.readInts(rawIfd.tags[TAG_IMAGE_LENGTH]).firstOrNull() ?: 0
        RawMemoryEstimator.validateDimensions(rawW, rawH)

        val photometric = reader.readInts(rawIfd.tags[TAG_PHOTOMETRIC]).firstOrNull() ?: PHOTOMETRIC_CFA
        val isLinearDng = photometric == PHOTOMETRIC_LINEAR_RAW
        val spp = reader.readInts(rawIfd.tags[TAG_SAMPLES_PER_PIXEL]).firstOrNull()
            ?: if (isLinearDng) 3 else 1
        val bps = reader.readInts(rawIfd.tags[TAG_BITS_PER_SAMPLE]).firstOrNull() ?: 14
        val compCode = reader.readInts(rawIfd.tags[TAG_COMPRESSION]).firstOrNull() ?: 1

        val compression = when (compCode) {
            1 -> RawCompressionType.UNCOMPRESSED
            7 -> RawCompressionType.LOSSLESS_JPEG
            8, 32946 -> RawCompressionType.DEFLATE_ZIP
            34892 -> RawCompressionType.LOSSY_JPEG_DNG
            else -> RawCompressionType.UNKNOWN
        }

        val bayerPattern = if (isLinearDng) {
            BayerPattern.NONE_LINEAR
        } else {
            parseBayerPattern(reader.readInts(rawIfd.tags[TAG_CFA_PATTERN]))
        }

        val activeArea = reader.readInts(rawIfd.tags[TAG_ACTIVE_AREA]).toList()
        val cropOrigin = reader.readFloats(rawIfd.tags[TAG_DEFAULT_CROP_ORIGIN])
        val cropSize = reader.readFloats(rawIfd.tags[TAG_DEFAULT_CROP_SIZE])

        val croppedW = when {
            cropSize.size >= 2 && cropSize[0] >= 1f -> cropSize[0].toInt().coerceAtMost(rawW)
            activeArea.size == 4 -> (activeArea[3] - activeArea[1]).coerceIn(1, rawW)
            else -> rawW
        }
        val croppedH = when {
            cropSize.size >= 2 && cropSize[1] >= 1f -> cropSize[1].toInt().coerceAtMost(rawH)
            activeArea.size == 4 -> (activeArea[2] - activeArea[0]).coerceIn(1, rawH)
            else -> rawH
        }

        val blackLevels = reader.readFloats(rawIfd.tags[TAG_BLACK_LEVEL]).ifEmpty {
            reader.readFloats(ifd0.tags[TAG_BLACK_LEVEL]).ifEmpty { listOf(0f, 0f, 0f, 0f) }
        }
        val defaultWhite = ((1 shl bps.coerceIn(8, 16)) - 1).toFloat()
        val whiteLevels = reader.readFloats(rawIfd.tags[TAG_WHITE_LEVEL]).ifEmpty {
            reader.readFloats(ifd0.tags[TAG_WHITE_LEVEL]).ifEmpty { listOf(defaultWhite) }
        }

        val cm1 = reader.readFloats(ifd0.tags[TAG_COLOR_MATRIX_1]).ifEmpty { reader.readFloats(rawIfd.tags[TAG_COLOR_MATRIX_1]) }
        val cm2 = reader.readFloats(ifd0.tags[TAG_COLOR_MATRIX_2]).ifEmpty { reader.readFloats(rawIfd.tags[TAG_COLOR_MATRIX_2]) }
        val fm1 = reader.readFloats(ifd0.tags[TAG_FORWARD_MATRIX_1]).ifEmpty { reader.readFloats(rawIfd.tags[TAG_FORWARD_MATRIX_1]) }
        val fm2 = reader.readFloats(ifd0.tags[TAG_FORWARD_MATRIX_2]).ifEmpty { reader.readFloats(rawIfd.tags[TAG_FORWARD_MATRIX_2]) }
        val illum1 = reader.readInts(ifd0.tags[TAG_CALIBRATION_ILLUM_1]).firstOrNull() ?: 17
        val illum2 = reader.readInts(ifd0.tags[TAG_CALIBRATION_ILLUM_2]).firstOrNull() ?: 21
        val analogBal = reader.readFloats(ifd0.tags[TAG_ANALOG_BALANCE]).ifEmpty { listOf(1f, 1f, 1f) }
        val camCal1 = reader.readFloats(ifd0.tags[TAG_CAMERA_CALIBRATION_1])
        val asShotNeutral = reader.readFloats(ifd0.tags[TAG_AS_SHOT_NEUTRAL]).ifEmpty {
            if (isLinearDng) listOf(1f, 1f, 1f) else listOf(0.55f, 1f, 0.65f)
        }
        val (asShotKelvin, asShotTint) = RawColorScience.estimateKelvinAndTintFromNeutral(
            asShotNeutral, cm1, cm2, illum1, illum2
        )

        val orientation = reader.readInts(ifd0.tags[TAG_ORIENTATION]).firstOrNull()
            ?: reader.readInts(rawIfd.tags[TAG_ORIENTATION]).firstOrNull() ?: 1

        val make = reader.readString(ifd0.tags[TAG_MAKE])
        val model = reader.readString(ifd0.tags[TAG_MODEL]) ?: reader.readString(ifd0.tags[TAG_UNIQUE_CAMERA_MODEL])
        val lensMake = reader.readString(exifIfd?.tags?.get(TAG_LENS_MAKE))
        val lens = reader.readString(exifIfd?.tags?.get(TAG_LENS_MODEL))
        val iso = reader.readInts(exifIfd?.tags?.get(TAG_ISO_SPEED)).firstOrNull()
        val expTime = reader.readDoubleFirst(exifIfd?.tags?.get(TAG_EXPOSURE_TIME))
        val fNumber = reader.readDoubleFirst(exifIfd?.tags?.get(TAG_F_NUMBER))
        val focal = reader.readDoubleFirst(exifIfd?.tags?.get(TAG_FOCAL_LENGTH))
        val focal35 = reader.readDoubleFirst(exifIfd?.tags?.get(TAG_FOCAL_LENGTH_35MM))
        val dtOrig = reader.readString(exifIfd?.tags?.get(TAG_DATETIME_ORIGINAL))

        val opticalOpcodeIds = buildList {
            for (tagId in intArrayOf(TAG_OPCODE_LIST_1, TAG_OPCODE_LIST_2, TAG_OPCODE_LIST_3)) {
                val tag = rawIfd.tags[tagId] ?: ifd0.tags[tagId]
                if (tag != null) {
                    addAll(parseDngOpcodeIds(bytes, tag))
                }
            }
        }.distinct()

        val warnings = mutableListOf<String>()
        if (opticalOpcodeIds.isNotEmpty() ||
            rawIfd.tags.containsKey(TAG_OPCODE_LIST_1) ||
            rawIfd.tags.containsKey(TAG_OPCODE_LIST_2) ||
            rawIfd.tags.containsKey(TAG_OPCODE_LIST_3)
        ) {
            val idText = if (opticalOpcodeIds.isNotEmpty()) " (IDs: ${opticalOpcodeIds.joinToString(", ")})" else ""
            warnings += "O arquivo DNG contém DNG OpcodeList$idText — inspecionado na aba Óptica para evitar dupla correção."
        }
        val isSamsungLikeLinear = isLinearDng && (make?.contains("Samsung", ignoreCase = true) == true)
        if (isLinearDng) {
            warnings += if (isSamsungLikeLinear) {
                "Linear DNG computacional detectado (ex.: modo Pro/Expert RAW): etapa de demosaicing ignorada automaticamente."
            } else {
                "Linear DNG (RGB linear já demosaizado): etapa de demosaicing ignorada automaticamente."
            }
        }

        val metadata = RawImageMetadata(
            format = if (isLinearDng) RawFormat.DNG_LINEAR else RawFormat.DNG_BAYER,
            compression = compression,
            isLinearDng = isLinearDng,
            bayerPattern = bayerPattern,
            bitDepth = bps,
            rawWidth = rawW,
            rawHeight = rawH,
            croppedWidth = croppedW,
            croppedHeight = croppedH,
            activeArea = activeArea,
            defaultCropOrigin = cropOrigin,
            defaultCropSize = cropSize,
            blackLevels = blackLevels,
            whiteLevels = whiteLevels,
            asShotNeutral = asShotNeutral,
            asShotKelvin = asShotKelvin,
            asShotTint = asShotTint,
            colorMatrix1 = cm1,
            colorMatrix2 = cm2,
            forwardMatrix1 = fm1,
            forwardMatrix2 = fm2,
            calibrationIlluminant1 = illum1,
            calibrationIlluminant2 = illum2,
            analogBalance = analogBal,
            cameraCalibration1 = camCal1,
            orientation = orientation,
            make = make,
            model = model,
            lensMake = lensMake,
            lensModel = lens,
            iso = iso,
            exposureTimeSeconds = expTime,
            fNumber = fNumber,
            focalLengthMm = focal,
            focalLength35mm = focal35,
            dateTimeOriginal = dtOrig,
            isMultiFrameComputational = isLinearDng,
            hasEmbeddedPreview = previewIfd != null,
            opticalOpcodeIds = opticalOpcodeIds,
            decodedBackend = BACKEND_NAME,
            warnings = warnings
        )

        return ParsedDngStructure(
            reader = reader,
            ifd0 = ifd0,
            rawIfd = rawIfd,
            exifIfd = exifIfd,
            previewIfd = previewIfd,
            metadata = metadata,
            compressionCode = compCode,
            samplesPerPixel = spp
        )
    }

    /**
     * Parses big-endian Adobe DNG 1.4 OpcodeList binary blocks to inspect embedded optical opcode IDs
     * (e.g., 1=WarpRectilinear, 2=WarpFisheye, 3=FixVignetteRadial, 9=GainMap) without crashing on
     * truncated or malformed streams.
     */
    private fun parseDngOpcodeIds(bytes: TiffBytes, tag: TiffTag): List<Int> {
        val start = tag.valueOffset
        val length = tag.count
        if (start < 0 || length < 4 || start.toLong() + length.toLong() > bytes.size.toLong()) {
            return emptyList()
        }
        fun beU32(pos: Int): Long {
            val b0 = (bytes[pos].toInt() and 0xFF).toLong()
            val b1 = (bytes[pos + 1].toInt() and 0xFF).toLong()
            val b2 = (bytes[pos + 2].toInt() and 0xFF).toLong()
            val b3 = (bytes[pos + 3].toInt() and 0xFF).toLong()
            return (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
        }
        val end = start + length
        val opcodeCount = beU32(start).coerceAtMost(64L).toInt()
        if (opcodeCount <= 0) return emptyList()
        val ids = ArrayList<Int>(opcodeCount)
        var pos = start + 4
        for (i in 0 until opcodeCount) {
            if (pos + 16 > end) break
            val opcodeId = beU32(pos).toInt()
            // pos+4 = DNG version, pos+8 = flags, pos+12 = parameter byte count
            val paramBytes = beU32(pos + 12)
            ids.add(opcodeId)
            if (paramBytes < 0L || pos.toLong() + 16L + paramBytes > end.toLong()) break
            pos += 16 + paramBytes.toInt()
        }
        return ids
    }

    private fun parseBayerPattern(cfa: IntArray): BayerPattern {
        if (cfa.size < 4) return BayerPattern.RGGB
        // Standard TIFF-EP codes: 0=Red, 1=Green, 2=Blue
        return when {
            cfa[0] == 0 && cfa[1] == 1 && cfa[2] == 1 && cfa[3] == 2 -> BayerPattern.RGGB
            cfa[0] == 2 && cfa[1] == 1 && cfa[2] == 1 && cfa[3] == 0 -> BayerPattern.BGGR
            cfa[0] == 1 && cfa[1] == 0 && cfa[2] == 2 && cfa[3] == 1 -> BayerPattern.GRBG
            cfa[0] == 1 && cfa[1] == 2 && cfa[2] == 0 && cfa[3] == 1 -> BayerPattern.GBRG
            else -> BayerPattern.RGGB
        }
    }

    private fun extractEmbeddedJpegFromIfd(bytes: ByteArray, reader: TiffReader, ifd: TiffIfd?): ByteArray? {
        if (ifd == null) return null
        val jpegOff = reader.readInts(ifd.tags[TAG_JPEG_INTERCHANGE_OFFSET]).firstOrNull()
        val jpegLen = reader.readInts(ifd.tags[TAG_JPEG_INTERCHANGE_LENGTH]).firstOrNull()
        if (jpegOff != null && jpegLen != null && jpegOff >= 0 && jpegLen > 4 && jpegOff + jpegLen <= bytes.size) {
            return bytes.copyOfRange(jpegOff, jpegOff + jpegLen)
        }
        val stripOff = reader.readInts(ifd.tags[TAG_STRIP_OFFSETS]).firstOrNull()
        val stripLen = reader.readInts(ifd.tags[TAG_STRIP_BYTE_COUNTS]).firstOrNull()
        if (stripOff != null && stripLen != null && stripOff >= 0 && stripLen > 4 && stripOff + stripLen <= bytes.size) {
            if ((bytes[stripOff].toInt() and 0xFF) == 0xFF && (bytes[stripOff + 1].toInt() and 0xFF) == 0xD8) {
                return bytes.copyOfRange(stripOff, stripOff + stripLen)
            }
        }
        return null
    }

    private fun unpackSensorPlane(
        bytes: ByteArray,
        reader: TiffReader,
        rawIfd: TiffIfd,
        width: Int,
        height: Int,
        samplesPerPixel: Int,
        bitsPerSample: Int,
        compressionCode: Int,
        checkCancellation: () -> Unit
    ): IntArray {
        val totalSamples = Math.multiplyExact(Math.multiplyExact(width, height), samplesPerPixel)
        val out = IntArray(totalSamples)
        val predictor = reader.readInts(rawIfd.tags[TAG_PREDICTOR]).firstOrNull() ?: 1

        val tileOffsets = reader.readInts(rawIfd.tags[TAG_TILE_OFFSETS])
        val tileCounts = reader.readInts(rawIfd.tags[TAG_TILE_BYTE_COUNTS])
        if (tileOffsets.isNotEmpty() && tileCounts.size == tileOffsets.size) {
            val tileW = reader.readInts(rawIfd.tags[TAG_TILE_WIDTH]).firstOrNull() ?: width
            val tileH = reader.readInts(rawIfd.tags[TAG_TILE_LENGTH]).firstOrNull() ?: height
            if (tileW <= 0 || tileH <= 0) throw RawDecodeException("Dimensões de tile DNG inválidas.")
            val tilesAcross = (width + tileW - 1) / tileW
            val tilesDown = (height + tileH - 1) / tileH
            val expectedTiles = tilesAcross * tilesDown
            if (tileOffsets.size < expectedTiles) {
                throw RawDecodeException("Contagem de tiles DNG insuficiente (${tileOffsets.size} < $expectedTiles).")
            }

            var tileIdx = 0
            for (ty in 0 until tilesDown) {
                for (tx in 0 until tilesAcross) {
                    checkCancellation()
                    val off = tileOffsets[tileIdx]
                    val len = tileCounts[tileIdx]
                    tileIdx++
                    validateSlice(bytes.size, off, len)

                    val tileSamples = decodeChunk(
                        bytes = bytes,
                        offset = off,
                        length = len,
                        chunkW = tileW,
                        chunkH = tileH,
                        samplesPerPixel = samplesPerPixel,
                        bitsPerSample = bitsPerSample,
                        compressionCode = compressionCode,
                        predictor = predictor,
                        littleEndian = reader.littleEndian
                    )

                    val dstX0 = tx * tileW
                    val dstY0 = ty * tileH
                    val copyW = min(tileW, width - dstX0)
                    val copyH = min(tileH, height - dstY0)
                    for (ry in 0 until copyH) {
                        val srcRowOff = ry * tileW * samplesPerPixel
                        val dstRowOff = ((dstY0 + ry) * width + dstX0) * samplesPerPixel
                        System.arraycopy(tileSamples, srcRowOff, out, dstRowOff, copyW * samplesPerPixel)
                    }
                }
            }
            return out
        }

        // Strip layout
        val stripOffsets = reader.readInts(rawIfd.tags[TAG_STRIP_OFFSETS])
        val stripCounts = reader.readInts(rawIfd.tags[TAG_STRIP_BYTE_COUNTS])
        if (stripOffsets.isEmpty() || stripCounts.size != stripOffsets.size) {
            throw RawDecodeException("DNG não possui StripOffsets nem TileOffsets válidos.")
        }
        val rowsPerStrip = (reader.readInts(rawIfd.tags[TAG_ROWS_PER_STRIP]).firstOrNull() ?: height)
            .coerceAtLeast(1)

        var currentRow = 0
        for (s in stripOffsets.indices) {
            checkCancellation()
            if (currentRow >= height) break
            val stripH = min(rowsPerStrip, height - currentRow)
            val off = stripOffsets[s]
            val len = stripCounts[s]
            validateSlice(bytes.size, off, len)

            val stripSamples = decodeChunk(
                bytes = bytes,
                offset = off,
                length = len,
                chunkW = width,
                chunkH = stripH,
                samplesPerPixel = samplesPerPixel,
                bitsPerSample = bitsPerSample,
                compressionCode = compressionCode,
                predictor = predictor,
                littleEndian = reader.littleEndian
            )

            val dstOff = currentRow * width * samplesPerPixel
            val count = min(stripSamples.size, stripH * width * samplesPerPixel)
            System.arraycopy(stripSamples, 0, out, dstOff, count)
            currentRow += stripH
        }
        return out
    }

    private fun decodeChunk(
        bytes: ByteArray,
        offset: Int,
        length: Int,
        chunkW: Int,
        chunkH: Int,
        samplesPerPixel: Int,
        bitsPerSample: Int,
        compressionCode: Int,
        predictor: Int,
        littleEndian: Boolean
    ): IntArray {
        val expectedSamples = Math.multiplyExact(Math.multiplyExact(chunkW, chunkH), samplesPerPixel)
        return when (compressionCode) {
            1 -> unpackBits(bytes, offset, length, expectedSamples, bitsPerSample, littleEndian)
            7 -> {
                val decoded = LosslessJpegDecoder.decode(bytes, offset, length)
                // Handle common DNG CFA 2-component (even/odd column) or 1-component packing seamlessly
                if (decoded.samples.size >= expectedSamples) {
                    if (decoded.samples.size == expectedSamples) decoded.samples
                    else decoded.samples.copyOf(expectedSamples)
                } else {
                    throw RawDecodeException(
                        "Segmento Lossless JPEG gerou menos amostras que o esperado (${decoded.samples.size} < $expectedSamples)."
                    )
                }
            }
            8, 32946 -> {
                val expectedBytes = ((expectedSamples.toLong() * bitsPerSample + 7L) / 8L).toInt()
                val inflated = inflateDeflate(bytes, offset, length, expectedBytes)
                val unpacked = unpackBits(inflated, 0, inflated.size, expectedSamples, bitsPerSample, littleEndian)
                if (predictor == 2) {
                    undoHorizontalDifferencing(unpacked, chunkW, chunkH, samplesPerPixel, bitsPerSample)
                }
                unpacked
            }
            else -> throw UnsupportedRawFormatException(
                format = RawFormat.UNSUPPORTED,
                compression = RawCompressionType.UNKNOWN,
                message = "Compressão DNG não suportada: $compressionCode"
            )
        }
    }

    private fun unpackBits(
        src: ByteArray,
        offset: Int,
        length: Int,
        sampleCount: Int,
        bitsPerSample: Int,
        littleEndian: Boolean
    ): IntArray {
        val out = IntArray(sampleCount)
        val end = offset + length
        when (bitsPerSample) {
            16 -> {
                var p = offset
                for (i in 0 until sampleCount) {
                    if (p + 2 > end) break
                    val b0 = src[p].toInt() and 0xFF
                    val b1 = src[p + 1].toInt() and 0xFF
                    out[i] = if (littleEndian) (b1 shl 8) or b0 else (b0 shl 8) or b1
                    p += 2
                }
            }
            8 -> {
                var p = offset
                for (i in 0 until sampleCount) {
                    if (p >= end) break
                    out[i] = src[p++].toInt() and 0xFF
                }
            }
            else -> {
                // Bit-packed 10, 12, or 14-bit samples (MSB-first per TIFF-EP/DNG spec)
                var bitBuf = 0L
                var bitsInBuf = 0
                var p = offset
                val mask = (1L shl bitsPerSample) - 1L
                for (i in 0 until sampleCount) {
                    while (bitsInBuf < bitsPerSample && p < end) {
                        bitBuf = (bitBuf shl 8) or (src[p++].toInt() and 0xFF).toLong()
                        bitsInBuf += 8
                    }
                    if (bitsInBuf < bitsPerSample) break
                    bitsInBuf -= bitsPerSample
                    out[i] = ((bitBuf ushr bitsInBuf) and mask).toInt()
                }
            }
        }
        return out
    }

    private fun inflateDeflate(src: ByteArray, offset: Int, length: Int, expectedBytes: Int): ByteArray {
        val inflater = Inflater()
        try {
            inflater.setInput(src, offset, length)
            val out = ByteArray(expectedBytes.coerceAtLeast(1))
            var total = 0
            while (!inflater.finished() && total < out.size) {
                val n = inflater.inflate(out, total, out.size - total)
                if (n == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                }
                total += n
            }
            return out
        } catch (t: Throwable) {
            throw RawDecodeException("Falha ao descompactar bloco Deflate/ZIP do DNG: ${t.message}", t)
        } finally {
            inflater.end()
        }
    }

    private fun undoHorizontalDifferencing(
        samples: IntArray,
        w: Int,
        h: Int,
        spp: Int,
        bitsPerSample: Int
    ) {
        val mask = (1 shl bitsPerSample) - 1
        for (y in 0 until h) {
            val rowOff = y * w * spp
            for (x in 1 until w) {
                for (c in 0 until spp) {
                    val idx = rowOff + x * spp + c
                    val prev = samples[rowOff + (x - 1) * spp + c]
                    samples[idx] = (samples[idx] + prev) and mask
                }
            }
        }
    }

    private fun validateSlice(totalSize: Int, offset: Int, length: Int) {
        if (offset < 0 || length <= 0 || offset.toLong() + length.toLong() > totalSize.toLong()) {
            throw RawDecodeException("Bloco de dados RAW corrompido (offset=$offset, len=$length, tamanho=$totalSize).")
        }
    }
}
