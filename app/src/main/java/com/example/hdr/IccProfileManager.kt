package com.example.hdr

import com.example.domain.model.HdrColorSpace
import com.example.domain.model.HdrTransferFunction
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Thrown when an untrusted ICC profile fails structural validation or uses unsupported profile
 * types (such as CMYK, Lab, or multi-dimensional CLUT A2B/B2A profiles).
 */
class UnsupportedIccProfileException(message: String) : IllegalArgumentException(message)

/**
 * Parsed, validated ICC v2/v4 Matrix/TRC RGB profile.
 */
data class ParsedIccProfile(
    val description: String,
    val majorVersion: Int,
    val minorVersion: Int,
    val colorSpaceSignature: String,
    val pcsSignature: String,
    val rgbToXyzD50: DoubleArray, // 3x3 matrix in ICC D50 PCS
    val inferredSpace: HdrColorSpace?,
    val trcGammaApprox: Double,
    val hasLutTags: Boolean = false
) {
    /** Converts linear RGB in this ICC profile's space to XYZ D65. */
    fun rgbToXyzD65Matrix(): DoubleArray =
        ColorManagementEngine.multiply3x3(ColorManagementEngine.BRADFORD_D50_TO_D65, rgbToXyzD50)
}

/**
 * Secure, bounded ICC v2/v4 Matrix/TRC profile generator and parser for PH Studio 1.7.
 *
 * Security guarantees:
 * - Hard profile size cap (2 MB) and minimum header check (128 bytes).
 * - Magic signature (`acsp`) verification at offset 36.
 * - Strict tag count limit (`<= 128`) and integer-overflow-safe offset/length bounds checking.
 * - Rejects malformed profiles, truncated tags, non-RGB profiles (CMYK/GRAY/Lab), and unsupported
 *   CLUT profiles (`A2B0`/`B2A0` without Matrix/TRC) cleanly without crashing or silently misinterpreting.
 *
 * Also generates spec-compliant ICC v2.4.0 RGB Display profiles for embedding in JPEG (APP2
 * `ICC_PROFILE`), 16-bit PNG (`iCCP`), and 16-bit TIFF (tag 34675).
 */
object IccProfileManager {

    const val MAX_ICC_SIZE_BYTES = 2 * 1024 * 1024 // 2 MB strict security bound
    const val MIN_ICC_HEADER_BYTES = 128
    const val MAX_TAG_COUNT = 128

    private val generatedCache = HashMap<HdrColorSpace, ByteArray>()

    /**
     * Generates (and caches) a valid binary ICC v2.4.0 Matrix/TRC RGB Display profile for [space].
     * Supported spaces: sRGB, Display P3, Adobe RGB (1998), ProPhoto RGB, Rec.709, Rec.2020.
     */
    @Synchronized
    fun generateIccProfile(space: HdrColorSpace): ByteArray {
        val canonical = canonicalProfileSpace(space)
        generatedCache[canonical]?.let { return it.copyOf() }
        val bytes = buildIccV2MatrixTrcProfile(canonical)
        generatedCache[canonical] = bytes
        return bytes.copyOf()
    }

    /**
     * Parses and strictly validates an untrusted ICC v2/v4 profile byte array.
     * Throws [UnsupportedIccProfileException] on malformed, truncated, oversized, or unsupported profiles.
     */
    @Throws(UnsupportedIccProfileException::class)
    fun parseAndValidate(bytes: ByteArray): ParsedIccProfile {
        if (bytes.size < MIN_ICC_HEADER_BYTES) {
            throw UnsupportedIccProfileException("Perfil ICC truncado (${bytes.size} bytes < 128).")
        }
        if (bytes.size > MAX_ICC_SIZE_BYTES) {
            throw UnsupportedIccProfileException("Perfil ICC excede o limite seguro de 2 MB (${bytes.size} bytes).")
        }

        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        val declaredSize = buf.getInt(0).toLong() and 0xFFFFFFFFL
        if (declaredSize < MIN_ICC_HEADER_BYTES || declaredSize > bytes.size.toLong()) {
            throw UnsupportedIccProfileException("Tamanho declarado no cabeçalho ICC inválido ($declaredSize vs ${bytes.size}).")
        }

        val magic = readAscii4(bytes, 36)
        if (magic != "acsp") {
            throw UnsupportedIccProfileException("Assinatura ICC inválida ('$magic', esperado 'acsp').")
        }

        val versionRaw = buf.getInt(8)
        val majorVersion = (versionRaw ushr 24) and 0xFF
        val minorVersion = (versionRaw ushr 20) and 0x0F
        if (majorVersion !in 2..4) {
            throw UnsupportedIccProfileException("Versão ICC não suportada (v$majorVersion.$minorVersion).")
        }

        val colorSpace = readAscii4(bytes, 16)
        val pcs = readAscii4(bytes, 20)
        if (colorSpace != "RGB ") {
            throw UnsupportedIccProfileException("Espaço de cor ICC '$colorSpace' não suportado (apenas perfis RGB Matrix/TRC).")
        }
        if (pcs != "XYZ ") {
            throw UnsupportedIccProfileException("PCS ICC '$pcs' não suportado (apenas XYZ).")
        }

        if (bytes.size < 132) {
            throw UnsupportedIccProfileException("Tabela de tags ICC ausente.")
        }
        val tagCount = buf.getInt(128)
        if (tagCount <= 0 || tagCount > MAX_TAG_COUNT) {
            throw UnsupportedIccProfileException("Número de tags ICC inválido ($tagCount).")
        }
        val tableEnd = 132L + tagCount.toLong() * 12L
        if (tableEnd > bytes.size.toLong()) {
            throw UnsupportedIccProfileException("Tabela de tags ICC excede o tamanho do arquivo.")
        }

        val tags = LinkedHashMap<String, Pair<Int, Int>>(tagCount)
        for (i in 0 until tagCount) {
            val entryOff = 132 + i * 12
            val sig = readAscii4(bytes, entryOff)
            val offset = buf.getInt(entryOff + 4).toLong() and 0xFFFFFFFFL
            val size = buf.getInt(entryOff + 8).toLong() and 0xFFFFFFFFL
            if (offset < MIN_ICC_HEADER_BYTES || size < 8L || offset + size > bytes.size.toLong()) {
                throw UnsupportedIccProfileException("Tag ICC '$sig' com deslocamento/tamanho fora dos limites ($offset+$size > ${bytes.size}).")
            }
            tags[sig] = offset.toInt() to size.toInt()
        }

        val hasLutTags = tags.containsKey("A2B0") || tags.containsKey("B2A0")
        val hasMatrixTrc = tags.containsKey("rXYZ") && tags.containsKey("gXYZ") && tags.containsKey("bXYZ") &&
            tags.containsKey("rTRC") && tags.containsKey("gTRC") && tags.containsKey("bTRC")

        if (!hasMatrixTrc) {
            if (hasLutTags) {
                throw UnsupportedIccProfileException(
                    "Perfil ICC baseado exclusivamente em tabela CLUT (A2B0/B2A0) não é suportado; apenas perfis Matrix/TRC."
                )
            }
            throw UnsupportedIccProfileException("Perfil ICC RGB sem tags Matrix/TRC obrigatórias (rXYZ/gXYZ/bXYZ/rTRC/gTRC/bTRC).")
        }

        val rXyz = parseXyzTag(bytes, tags.getValue("rXYZ"))
        val gXyz = parseXyzTag(bytes, tags.getValue("gXYZ"))
        val bXyz = parseXyzTag(bytes, tags.getValue("bXYZ"))
        val rGamma = parseTrcGamma(bytes, tags.getValue("rTRC"))
        parseTrcGamma(bytes, tags.getValue("gTRC"))
        parseTrcGamma(bytes, tags.getValue("bTRC"))

        val matrixD50 = doubleArrayOf(
            rXyz[0], gXyz[0], bXyz[0],
            rXyz[1], gXyz[1], bXyz[1],
            rXyz[2], gXyz[2], bXyz[2]
        )

        // Validate matrix invertibility and reasonable positive luminance weights
        val det = matrixD50[0] * (matrixD50[4] * matrixD50[8] - matrixD50[5] * matrixD50[7]) -
            matrixD50[1] * (matrixD50[3] * matrixD50[8] - matrixD50[5] * matrixD50[6]) +
            matrixD50[2] * (matrixD50[3] * matrixD50[7] - matrixD50[4] * matrixD50[6])
        if (!det.isFinite() || abs(det) < 1e-6) {
            throw UnsupportedIccProfileException("Matriz de primárias ICC singular ou corrompida.")
        }

        val desc = tags["desc"]?.let { parseDescriptionTag(bytes, it) } ?: "Perfil ICC RGB"
        val inferred = matchKnownColorSpace(matrixD50, desc)

        return ParsedIccProfile(
            description = desc,
            majorVersion = majorVersion,
            minorVersion = minorVersion,
            colorSpaceSignature = colorSpace,
            pcsSignature = pcs,
            rgbToXyzD50 = matrixD50,
            inferredSpace = inferred,
            trcGammaApprox = rGamma,
            hasLutTags = hasLutTags
        )
    }

    /**
     * Extracts an embedded ICC profile from JPEG APP2 `ICC_PROFILE\0` chunks (supports multi-chunk reassembly).
     */
    fun extractIccFromJpeg(jpegBytes: ByteArray): ByteArray? {
        if (jpegBytes.size < 4 || (jpegBytes[0].toInt() and 0xFF) != 0xFF || (jpegBytes[1].toInt() and 0xFF) != 0xD8) {
            return null
        }
        val chunks = HashMap<Int, ByteArray>()
        var expectedTotal = -1
        var pos = 2
        while (pos + 4 <= jpegBytes.size) {
            if ((jpegBytes[pos].toInt() and 0xFF) != 0xFF) break
            while (pos < jpegBytes.size && (jpegBytes[pos].toInt() and 0xFF) == 0xFF) pos++
            if (pos >= jpegBytes.size) break
            val marker = jpegBytes[pos].toInt() and 0xFF
            pos++
            if (marker == 0xD9 || marker == 0xDA) break
            if (marker == 0x01 || (marker in 0xD0..0xD7)) continue
            if (pos + 2 > jpegBytes.size) break
            val segLen = ((jpegBytes[pos].toInt() and 0xFF) shl 8) or (jpegBytes[pos + 1].toInt() and 0xFF)
            if (segLen < 2 || pos + segLen > jpegBytes.size) break
            val payloadStart = pos + 2
            val payloadLen = segLen - 2
            if (marker == 0xE2 && payloadLen > 14 && startsWithAscii(jpegBytes, payloadStart, "ICC_PROFILE\u0000")) {
                val seqNum = jpegBytes[payloadStart + 12].toInt() and 0xFF
                val totalCount = jpegBytes[payloadStart + 13].toInt() and 0xFF
                if (seqNum in 1..64 && totalCount in 1..64 && seqNum <= totalCount) {
                    expectedTotal = totalCount
                    chunks[seqNum] = jpegBytes.copyOfRange(payloadStart + 14, payloadStart + payloadLen)
                }
            }
            pos += segLen
        }
        if (expectedTotal <= 0 || chunks.size != expectedTotal) return null
        val out = ByteArrayOutputStream()
        for (i in 1..expectedTotal) {
            val part = chunks[i] ?: return null
            if (out.size() + part.size > MAX_ICC_SIZE_BYTES) return null
            out.write(part)
        }
        return out.toByteArray()
    }

    /**
     * Injects an ICC profile into a JPEG byte stream as APP2 `ICC_PROFILE\0` segment(s) immediately
     * after SOI/APP0/APP1 (preserving JFIF/EXIF/XMP), while stripping any pre-existing APP2
     * `ICC_PROFILE\0` segments so decoders never encounter conflicting color profiles.
     */
    fun embedIccInJpeg(jpegBytes: ByteArray, iccProfile: ByteArray): ByteArray {
        if (jpegBytes.size < 4 || (jpegBytes[0].toInt() and 0xFF) != 0xFF || (jpegBytes[1].toInt() and 0xFF) != 0xD8) {
            return jpegBytes
        }
        if (iccProfile.size < MIN_ICC_HEADER_BYTES || iccProfile.size > MAX_ICC_SIZE_BYTES) {
            return jpegBytes
        }

        val maxChunk = 65500
        val totalChunks = (iccProfile.size + maxChunk - 1) / maxChunk
        val out = ByteArrayOutputStream(jpegBytes.size + iccProfile.size + totalChunks * 20)
        // Write SOI
        out.write(0xFF)
        out.write(0xD8)

        fun writeIccChunks() {
            for (i in 0 until totalChunks) {
                val start = i * maxChunk
                val len = minOf(maxChunk, iccProfile.size - start)
                val segLen = 2 + 12 + 2 + len
                out.write(0xFF)
                out.write(0xE2)
                out.write((segLen ushr 8) and 0xFF)
                out.write(segLen and 0xFF)
                out.write("ICC_PROFILE\u0000".toByteArray(Charsets.US_ASCII))
                out.write(i + 1)
                out.write(totalChunks)
                out.write(iccProfile, start, len)
            }
        }

        var iccWritten = false
        var pos = 2
        while (pos + 2 <= jpegBytes.size) {
            if ((jpegBytes[pos].toInt() and 0xFF) != 0xFF) {
                if (!iccWritten) { writeIccChunks(); iccWritten = true }
                out.write(jpegBytes, pos, jpegBytes.size - pos)
                break
            }
            val markerStart = pos
            while (pos < jpegBytes.size && (jpegBytes[pos].toInt() and 0xFF) == 0xFF) pos++
            if (pos >= jpegBytes.size) {
                if (!iccWritten) { writeIccChunks(); iccWritten = true }
                out.write(jpegBytes, markerStart, jpegBytes.size - markerStart)
                break
            }
            val marker = jpegBytes[pos].toInt() and 0xFF
            pos++
            if (marker == 0xDA || marker == 0xD9) {
                // Start of Scan or EOI: write ICC before scan data and copy remainder verbatim
                if (!iccWritten) { writeIccChunks(); iccWritten = true }
                out.write(jpegBytes, markerStart, jpegBytes.size - markerStart)
                break
            }
            if (marker == 0x01 || (marker in 0xD0..0xD7)) {
                out.write(jpegBytes, markerStart, pos - markerStart)
                continue
            }
            if (pos + 2 > jpegBytes.size) {
                if (!iccWritten) { writeIccChunks(); iccWritten = true }
                out.write(jpegBytes, markerStart, jpegBytes.size - markerStart)
                break
            }
            val segLen = ((jpegBytes[pos].toInt() and 0xFF) shl 8) or (jpegBytes[pos + 1].toInt() and 0xFF)
            if (segLen < 2 || pos + segLen > jpegBytes.size) {
                if (!iccWritten) { writeIccChunks(); iccWritten = true }
                out.write(jpegBytes, markerStart, jpegBytes.size - markerStart)
                break
            }
            val payloadStart = pos + 2
            val payloadLen = segLen - 2
            val segEnd = pos + segLen

            val isExistingIcc = marker == 0xE2 && payloadLen > 14 && startsWithAscii(jpegBytes, payloadStart, "ICC_PROFILE\u0000")
            if (isExistingIcc) {
                // Strip old conflicting ICC profile chunk
                pos = segEnd
                continue
            }
            // Keep APP0/APP1 first; insert our ICC right after them (before DQT/SOF/APP2 MPF)
            if (!iccWritten && marker != 0xE0 && marker != 0xE1) {
                writeIccChunks()
                iccWritten = true
            }
            out.write(jpegBytes, markerStart, segEnd - markerStart)
            pos = segEnd
        }
        if (!iccWritten) writeIccChunks()
        return out.toByteArray()
    }

    private fun canonicalProfileSpace(space: HdrColorSpace): HdrColorSpace = when (space) {
        HdrColorSpace.SRGB,
        HdrColorSpace.LINEAR_SRGB,
        HdrColorSpace.EXTENDED_SRGB,
        HdrColorSpace.LINEAR_EXTENDED_SRGB -> HdrColorSpace.SRGB
        HdrColorSpace.DISPLAY_P3 -> HdrColorSpace.DISPLAY_P3
        HdrColorSpace.ADOBE_RGB -> HdrColorSpace.ADOBE_RGB
        HdrColorSpace.PROPHOTO_RGB -> HdrColorSpace.PROPHOTO_RGB
        HdrColorSpace.REC_709 -> HdrColorSpace.REC_709
        HdrColorSpace.REC_2020,
        HdrColorSpace.BT2020_PQ,
        HdrColorSpace.BT2020_HLG -> HdrColorSpace.REC_2020
    }

    private fun buildIccV2MatrixTrcProfile(space: HdrColorSpace): ByteArray {
        val descName = when (space) {
            HdrColorSpace.SRGB -> "PH Studio sRGB IEC61966-2.1"
            HdrColorSpace.DISPLAY_P3 -> "PH Studio Display P3"
            HdrColorSpace.ADOBE_RGB -> "PH Studio Adobe RGB (1998)"
            HdrColorSpace.PROPHOTO_RGB -> "PH Studio ProPhoto RGB"
            HdrColorSpace.REC_709 -> "PH Studio Rec.709"
            HdrColorSpace.REC_2020 -> "PH Studio Rec.2020"
            else -> "PH Studio sRGB IEC61966-2.1"
        }
        val mD50 = ColorManagementEngine.rgbToXyzD50Matrix(space)
        val wtptXyz = if (space.isD50Native) ColorManagementEngine.WHITE_D50 else ColorManagementEngine.WHITE_D65

        val descTag = encodeTextDescTag(descName)
        val cprtTag = encodeTextTag("PH Studio Offline Color Engine")
        val wtptTag = encodeXyzTag(wtptXyz[0], wtptXyz[1], wtptXyz[2])
        val rXyzTag = encodeXyzTag(mD50[0], mD50[3], mD50[6])
        val gXyzTag = encodeXyzTag(mD50[1], mD50[4], mD50[7])
        val bXyzTag = encodeXyzTag(mD50[2], mD50[5], mD50[8])
        val trcTag = encodeCurveTag(space.defaultTransfer)

        // Share rTRC/gTRC/bTRC payload cleanly
        val distinctTags = listOf(
            "desc" to descTag,
            "cprt" to cprtTag,
            "wtpt" to wtptTag,
            "rXYZ" to rXyzTag,
            "gXYZ" to gXyzTag,
            "bXYZ" to bXyzTag,
            "rTRC" to trcTag
        )
        val tagEntries = listOf("desc", "cprt", "wtpt", "rXYZ", "gXYZ", "bXYZ", "rTRC", "gTRC", "bTRC")
        val tableSize = 4 + tagEntries.size * 12
        var dataOffset = MIN_ICC_HEADER_BYTES + tableSize
        val offsetMap = HashMap<String, Pair<Int, Int>>()
        val payloadStream = ByteArrayOutputStream()

        for ((sig, payload) in distinctTags) {
            offsetMap[sig] = dataOffset to payload.size
            payloadStream.write(payload)
            val pad = (4 - (payload.size % 4)) % 4
            repeat(pad) { payloadStream.write(0) }
            dataOffset += payload.size + pad
        }
        offsetMap["gTRC"] = offsetMap.getValue("rTRC")
        offsetMap["bTRC"] = offsetMap.getValue("rTRC")

        val totalSize = dataOffset
        val out = ByteBuffer.allocate(totalSize).order(ByteOrder.BIG_ENDIAN)

        // 128-byte ICC v2.4.0 header
        out.putInt(0, totalSize)
        writeAscii4(out, 4, "PHST")      // Preferred CMM
        out.putInt(8, 0x02400000)        // Version 2.4.0
        writeAscii4(out, 12, "mntr")     // Display device class
        writeAscii4(out, 16, "RGB ")     // Data color space
        writeAscii4(out, 20, "XYZ ")     // PCS
        // Creation date 2026-01-01 00:00:00
        out.putShort(24, 2026); out.putShort(26, 1); out.putShort(28, 1)
        writeAscii4(out, 36, "acsp")     // Magic
        writeAscii4(out, 40, "APPL")     // Platform
        // D50 PCS Illuminant in s15Fixed16Number
        out.putInt(68, toS15Fixed16(ColorManagementEngine.WHITE_D50[0]))
        out.putInt(72, toS15Fixed16(ColorManagementEngine.WHITE_D50[1]))
        out.putInt(76, toS15Fixed16(ColorManagementEngine.WHITE_D50[2]))
        writeAscii4(out, 80, "PHST")     // Creator

        // Tag table
        out.putInt(128, tagEntries.size)
        for ((idx, sig) in tagEntries.withIndex()) {
            val base = 132 + idx * 12
            val (off, sz) = offsetMap.getValue(sig)
            writeAscii4(out, base, sig)
            out.putInt(base + 4, off)
            out.putInt(base + 8, sz)
        }

        // Tag payloads
        val body = payloadStream.toByteArray()
        out.position(MIN_ICC_HEADER_BYTES + tableSize)
        out.put(body)
        return out.array()
    }

    private fun encodeXyzTag(x: Double, y: Double, z: Double): ByteArray {
        val b = ByteBuffer.allocate(20).order(ByteOrder.BIG_ENDIAN)
        writeAscii4(b, 0, "XYZ ")
        b.putInt(4, 0)
        b.putInt(8, toS15Fixed16(x))
        b.putInt(12, toS15Fixed16(y))
        b.putInt(16, toS15Fixed16(z))
        return b.array()
    }

    private fun encodeCurveTag(tf: HdrTransferFunction): ByteArray {
        val count = 256
        val b = ByteBuffer.allocate(12 + count * 2).order(ByteOrder.BIG_ENDIAN)
        writeAscii4(b, 0, "curv")
        b.putInt(4, 0)
        b.putInt(8, count)
        for (i in 0 until count) {
            val v = i.toDouble() / (count - 1).toDouble()
            val lin = ColorManagementEngine.toLinear(v, tf).coerceIn(0.0, 1.0)
            val u16 = (lin * 65535.0).roundToInt().coerceIn(0, 65535)
            b.putShort(12 + i * 2, u16.toShort())
        }
        return b.array()
    }

    private fun encodeTextTag(text: String): ByteArray {
        val ascii = (text + "\u0000").toByteArray(Charsets.US_ASCII)
        val b = ByteBuffer.allocate(8 + ascii.size).order(ByteOrder.BIG_ENDIAN)
        writeAscii4(b, 0, "text")
        b.putInt(4, 0)
        b.position(8)
        b.put(ascii)
        return b.array()
    }

    private fun encodeTextDescTag(text: String): ByteArray {
        val ascii = (text + "\u0000").toByteArray(Charsets.US_ASCII)
        // ICC v2 'desc' tag: 8 header + 4 asciiLen + ascii + 4 unicodeCode + 4 unicodeCount + 2 scriptCode + 1 macCount + 67 macBuf
        val b = ByteBuffer.allocate(12 + ascii.size + 78).order(ByteOrder.BIG_ENDIAN)
        writeAscii4(b, 0, "desc")
        b.putInt(4, 0)
        b.putInt(8, ascii.size)
        b.position(12)
        b.put(ascii)
        return b.array()
    }

    private fun parseXyzTag(bytes: ByteArray, loc: Pair<Int, Int>): DoubleArray {
        val (off, sz) = loc
        if (sz < 20 || off + 20 > bytes.size) {
            throw UnsupportedIccProfileException("Tag XYZ truncada.")
        }
        val sig = readAscii4(bytes, off)
        if (sig != "XYZ ") {
            throw UnsupportedIccProfileException("Tipo de tag XYZ inválido ('$sig').")
        }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        return doubleArrayOf(
            buf.getInt(off + 8) / 65536.0,
            buf.getInt(off + 12) / 65536.0,
            buf.getInt(off + 16) / 65536.0
        )
    }

    private fun parseTrcGamma(bytes: ByteArray, loc: Pair<Int, Int>): Double {
        val (off, sz) = loc
        if (sz < 12 || off + sz > bytes.size) {
            throw UnsupportedIccProfileException("Tag TRC truncada.")
        }
        val sig = readAscii4(bytes, off)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        return when (sig) {
            "curv" -> {
                val count = buf.getInt(off + 8)
                if (count < 0 || count > 65536 || 12L + count.toLong() * 2L > sz.toLong()) {
                    throw UnsupportedIccProfileException("Tabela 'curv' ICC inválida (count=$count).")
                }
                when (count) {
                    0 -> 1.0
                    1 -> (buf.getShort(off + 12).toInt() and 0xFFFF) / 256.0
                    else -> {
                        val midIdx = count / 2
                        val midVal = (buf.getShort(off + 12 + midIdx * 2).toInt() and 0xFFFF) / 65535.0
                        if (midVal in 0.01..0.99) kotlin.math.ln(midVal) / kotlin.math.ln(0.5) else 2.2
                    }
                }
            }
            "para" -> {
                if (sz < 16) throw UnsupportedIccProfileException("Tag 'para' ICC truncada.")
                val funcType = buf.getShort(off + 8).toInt() and 0xFFFF
                if (funcType !in 0..4) throw UnsupportedIccProfileException("Tipo de curva paramétrica ICC não suportado ($funcType).")
                val gamma = buf.getInt(off + 12) / 65536.0
                if (!gamma.isFinite() || gamma <= 0.0) throw UnsupportedIccProfileException("Gamma paramétrico ICC inválido.")
                gamma
            }
            else -> throw UnsupportedIccProfileException("Tipo de tag TRC não suportado ('$sig').")
        }
    }

    private fun parseDescriptionTag(bytes: ByteArray, loc: Pair<Int, Int>): String {
        val (off, sz) = loc
        if (sz < 12 || off + sz > bytes.size) return "Perfil ICC RGB"
        val sig = readAscii4(bytes, off)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        return when (sig) {
            "desc" -> {
                val len = buf.getInt(off + 8).coerceIn(0, sz - 12)
                String(bytes, off + 12, len, Charsets.US_ASCII).trim('\u0000', ' ')
            }
            "mluc" -> {
                if (sz < 28) return "Perfil ICC v4"
                val recLen = buf.getInt(off + 20)
                val recOff = buf.getInt(off + 24)
                if (recOff >= 0 && recLen > 0 && off + recOff + recLen <= off + sz) {
                    String(bytes, off + recOff, recLen, Charsets.UTF_16BE).trim('\u0000', ' ')
                } else "Perfil ICC v4"
            }
            "text" -> String(bytes, off + 8, sz - 8, Charsets.US_ASCII).trim('\u0000', ' ')
            else -> "Perfil ICC RGB"
        }.ifBlank { "Perfil ICC RGB" }
    }

    private fun matchKnownColorSpace(mD50: DoubleArray, desc: String): HdrColorSpace? {
        val candidates = listOf(
            HdrColorSpace.SRGB,
            HdrColorSpace.DISPLAY_P3,
            HdrColorSpace.ADOBE_RGB,
            HdrColorSpace.PROPHOTO_RGB,
            HdrColorSpace.REC_2020
        )
        var best: HdrColorSpace? = null
        var bestErr = Double.POSITIVE_INFINITY
        for (c in candidates) {
            val ref = ColorManagementEngine.rgbToXyzD50Matrix(c)
            var maxDiff = 0.0
            for (i in 0 until 9) {
                maxDiff = maxOf(maxDiff, abs(mD50[i] - ref[i]))
            }
            if (maxDiff < bestErr) {
                bestErr = maxDiff
                best = c
            }
        }
        if (bestErr < 0.025) return best
        val lower = desc.lowercase()
        return when {
            "p3" in lower -> HdrColorSpace.DISPLAY_P3
            "adobe" in lower -> HdrColorSpace.ADOBE_RGB
            "prophoto" in lower || "romm" in lower -> HdrColorSpace.PROPHOTO_RGB
            "2020" in lower -> HdrColorSpace.REC_2020
            "srgb" in lower -> HdrColorSpace.SRGB
            else -> null
        }
    }

    private fun toS15Fixed16(v: Double): Int = (v * 65536.0).roundToInt()

    private fun writeAscii4(buf: ByteBuffer, offset: Int, s: String) {
        for (i in 0 until 4) {
            buf.put(offset + i, if (i < s.length) s[i].code.toByte() else 0x20)
        }
    }

    private fun readAscii4(bytes: ByteArray, offset: Int): String =
        String(bytes, offset, 4, Charsets.US_ASCII)

    private fun startsWithAscii(bytes: ByteArray, offset: Int, prefix: String): Boolean {
        if (offset + prefix.length > bytes.size) return false
        for (i in prefix.indices) {
            if ((bytes[offset + i].toInt() and 0xFF) != prefix[i].code) return false
        }
        return true
    }
}
