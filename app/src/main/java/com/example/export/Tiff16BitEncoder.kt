package com.example.export

import com.example.raw.FloatRgbBuffer
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream

/**
 * Genuine Baseline TIFF 6.0 uncompressed 16-bit-per-channel (48-bit RGB) encoder.
 *
 * Streams little-endian 16-bit unsigned RGB samples directly from [FloatRgbBuffer] without
 * allocating an intermediate full-frame byte array, preserving full 16-bit tonal precision.
 */
object Tiff16BitEncoder {

    private const val TYPE_ASCII = 2
    private const val TYPE_SHORT = 3
    private const val TYPE_LONG = 4

    fun encode(
        buffer: FloatRgbBuffer,
        output: OutputStream,
        software: String = "PH Studio Android 1.3",
        checkCancellation: () -> Unit = {}
    ) {
        val w = buffer.width
        val h = buffer.height
        require(w > 0 && h > 0) { "Dimensões inválidas para TIFF 16-bit: ${w}x${h}" }

        val stripByteCountsLong = w.toLong() * h.toLong() * 6L
        require(stripByteCountsLong <= 0xFFFF_FFF0L) {
            "A imagem excede o limite de 4 GB do formato TIFF clássico."
        }
        val stripByteCounts = stripByteCountsLong.toInt()

        val softwareBytes = (software + "\u0000").toByteArray(Charsets.US_ASCII)
        val softwarePaddedLen = (softwareBytes.size + 1) and 1.inv()

        // Layout:
        // [0..7]   TIFF header ("II", 42, ifdOffset=8)
        // [8..]    IFD0: count(2) + 11 entries * 12 bytes (132) + nextIfdOffset(4) = 138 bytes -> end = 146
        // [146..151] BitsPerSample: 3 * SHORT (6 bytes)
        // [152..]  Software ASCII (softwarePaddedLen bytes)
        // [pixelOffset..] Uncompressed 16-bit RGB chunky pixels (w * h * 6 bytes)
        val ifdOffset = 8
        val entryCount = 11
        val ifdSize = 2 + entryCount * 12 + 4
        val bpsOffset = ifdOffset + ifdSize // 146
        val softwareOffset = bpsOffset + 6  // 152
        val pixelOffset = softwareOffset + softwarePaddedLen

        val bos = BufferedOutputStream(output, 65536)

        // Header
        val header = ByteArray(8)
        header[0] = 'I'.code.toByte()
        header[1] = 'I'.code.toByte()
        putLe16(header, 2, 42)
        putLe32(header, 4, ifdOffset)
        bos.write(header)

        // IFD0 entries in strictly ascending tag ID order (TIFF 6.0 requirement)
        val ifd = ByteArray(ifdSize)
        putLe16(ifd, 0, entryCount)
        var pos = 2
        pos = putEntry(ifd, pos, 256, TYPE_LONG, 1, w)                    // ImageWidth
        pos = putEntry(ifd, pos, 257, TYPE_LONG, 1, h)                    // ImageLength
        pos = putEntry(ifd, pos, 258, TYPE_SHORT, 3, bpsOffset)           // BitsPerSample = [16,16,16]
        pos = putEntry(ifd, pos, 259, TYPE_SHORT, 1, 1)                   // Compression = Uncompressed
        pos = putEntry(ifd, pos, 262, TYPE_SHORT, 1, 2)                   // PhotometricInterpretation = RGB
        pos = putEntry(ifd, pos, 273, TYPE_LONG, 1, pixelOffset)          // StripOffsets
        pos = putEntry(ifd, pos, 277, TYPE_SHORT, 1, 3)                   // SamplesPerPixel = 3
        pos = putEntry(ifd, pos, 278, TYPE_LONG, 1, h)                    // RowsPerStrip = h
        pos = putEntry(ifd, pos, 279, TYPE_LONG, 1, stripByteCounts)      // StripByteCounts
        pos = putEntry(ifd, pos, 284, TYPE_SHORT, 1, 1)                   // PlanarConfiguration = Chunky
        pos = putEntry(ifd, pos, 305, TYPE_ASCII, softwareBytes.size, softwareOffset) // Software
        putLe32(ifd, pos, 0) // next IFD offset = 0
        bos.write(ifd)

        // BitsPerSample values: [16, 16, 16]
        val bps = ByteArray(6)
        putLe16(bps, 0, 16)
        putLe16(bps, 2, 16)
        putLe16(bps, 4, 16)
        bos.write(bps)

        // Software string (padded to even byte boundary)
        bos.write(softwareBytes)
        if (softwarePaddedLen > softwareBytes.size) {
            bos.write(0)
        }

        // Stream 16-bit little-endian RGB rows directly from FloatRgbBuffer
        val rowBytes = ByteArray(w * 6)
        for (y in 0 until h) {
            if ((y and 63) == 0) checkCancellation()
            val rowOff = y * w
            var bi = 0
            for (x in 0 until w) {
                val idx = rowOff + x
                val r16 = (buffer.r[idx].coerceIn(0f, 1f) * 65535f + 0.5f).toInt().coerceIn(0, 65535)
                val g16 = (buffer.g[idx].coerceIn(0f, 1f) * 65535f + 0.5f).toInt().coerceIn(0, 65535)
                val b16 = (buffer.b[idx].coerceIn(0f, 1f) * 65535f + 0.5f).toInt().coerceIn(0, 65535)
                rowBytes[bi++] = (r16 and 0xFF).toByte()
                rowBytes[bi++] = (r16 ushr 8).toByte()
                rowBytes[bi++] = (g16 and 0xFF).toByte()
                rowBytes[bi++] = (g16 ushr 8).toByte()
                rowBytes[bi++] = (b16 and 0xFF).toByte()
                rowBytes[bi++] = (b16 ushr 8).toByte()
            }
            bos.write(rowBytes)
        }
        bos.flush()
    }

    fun encodeToByteArray(buffer: FloatRgbBuffer): ByteArray {
        val baos = ByteArrayOutputStream()
        encode(buffer, baos)
        return baos.toByteArray()
    }

    private fun putEntry(dst: ByteArray, off: Int, tag: Int, type: Int, count: Int, valueOrOffset: Int): Int {
        putLe16(dst, off, tag)
        putLe16(dst, off + 2, type)
        putLe32(dst, off + 4, count)
        if (type == TYPE_SHORT && count == 1) {
            putLe16(dst, off + 8, valueOrOffset)
            putLe16(dst, off + 10, 0)
        } else {
            putLe32(dst, off + 8, valueOrOffset)
        }
        return off + 12
    }

    private fun putLe16(dst: ByteArray, off: Int, v: Int) {
        dst[off] = (v and 0xFF).toByte()
        dst[off + 1] = ((v ushr 8) and 0xFF).toByte()
    }

    private fun putLe32(dst: ByteArray, off: Int, v: Int) {
        dst[off] = (v and 0xFF).toByte()
        dst[off + 1] = ((v ushr 8) and 0xFF).toByte()
        dst[off + 2] = ((v ushr 16) and 0xFF).toByte()
        dst[off + 3] = ((v ushr 24) and 0xFF).toByte()
    }
}
