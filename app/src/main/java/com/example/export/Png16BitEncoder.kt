package com.example.export

import com.example.raw.FloatRgbBuffer
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/**
 * Genuine RFC 2083 16-bit-per-channel (48-bit RGB) lossless PNG encoder.
 *
 * Writes directly from a 32-bit float [FloatRgbBuffer] into big-endian 16-bit unsigned samples
 * (0..65535 per channel) with PNG Sub scanline filtering (stride = 6 bytes/pixel) and streaming
 * chunked IDAT blocks so high-resolution photos do not require duplicating the full pixel buffer.
 */
object Png16BitEncoder {

    private val PNG_SIGNATURE = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    )

    private const val IDAT_CHUNK_SIZE = 65536

    fun encode(
        buffer: FloatRgbBuffer,
        output: OutputStream,
        compressionLevel: Int = Deflater.DEFAULT_COMPRESSION,
        includeSrgbChunk: Boolean = true,
        iccProfile: ByteArray? = null,
        iccProfileName: String = "PH Studio ICC",
        checkCancellation: () -> Unit = {}
    ) {
        val w = buffer.width
        val h = buffer.height
        require(w > 0 && h > 0) { "Dimensões inválidas para PNG 16-bit: ${w}x${h}" }

        val bos = BufferedOutputStream(output, 65536)
        bos.write(PNG_SIGNATURE)

        // IHDR: width(4), height(4), bitDepth(1)=16, colorType(1)=2 (Truecolor RGB),
        // compression(1)=0, filter(1)=0, interlace(1)=0
        val ihdr = ByteArray(13)
        putBe32(ihdr, 0, w)
        putBe32(ihdr, 4, h)
        ihdr[8] = 16.toByte()
        ihdr[9] = 2.toByte()
        ihdr[10] = 0
        ihdr[11] = 0
        ihdr[12] = 0
        writeChunk(bos, "IHDR", ihdr, 0, ihdr.size)

        if (iccProfile != null && iccProfile.size >= 128) {
            // RFC 2083 iCCP chunk: profile name (1..79 Latin-1) + null + compression method (0=zlib) + compressed ICC
            val safeName = iccProfileName.take(70).ifBlank { "PH Studio ICC" }
            val iccpPayload = ByteArrayOutputStream()
            iccpPayload.write(safeName.toByteArray(Charsets.ISO_8859_1))
            iccpPayload.write(0) // null terminator
            iccpPayload.write(0) // zlib deflate compression method
            val iccDeflater = Deflater(Deflater.DEFAULT_COMPRESSION)
            try {
                DeflaterOutputStream(iccpPayload, iccDeflater).use { zos ->
                    zos.write(iccProfile)
                    zos.finish()
                }
            } finally {
                iccDeflater.end()
            }
            val iccpBytes = iccpPayload.toByteArray()
            writeChunk(bos, "iCCP", iccpBytes, 0, iccpBytes.size)
        } else if (includeSrgbChunk) {
            // Rendering intent 0 = Perceptual
            writeChunk(bos, "sRGB", byteArrayOf(0), 0, 1)
        }

        val softwareBytes = "Software\u0000PH Studio Android 1.7".toByteArray(Charsets.ISO_8859_1)
        writeChunk(bos, "tEXt", softwareBytes, 0, softwareBytes.size)

        // Stream filtered 16-bit RGB scanlines through zlib Deflater into 64 KB IDAT chunks
        val idatSink = IdatChunkingStream(bos)
        val effectiveCompression = if (compressionLevel == Deflater.DEFAULT_COMPRESSION) {
            Deflater.DEFAULT_COMPRESSION
        } else {
            compressionLevel.coerceIn(Deflater.NO_COMPRESSION, Deflater.BEST_COMPRESSION)
        }
        val deflater = Deflater(effectiveCompression)
        try {
            val rowBytes = w * 6
            val rawRow = ByteArray(rowBytes)
            val filteredRow = ByteArray(rowBytes + 1)

            DeflaterOutputStream(idatSink, deflater, 32768).use { zos ->
                for (y in 0 until h) {
                    if ((y and 63) == 0) checkCancellation()
                    val rowOff = y * w
                    var bi = 0
                    for (x in 0 until w) {
                        val idx = rowOff + x
                        val r16 = (buffer.r[idx].coerceIn(0f, 1f) * 65535f + 0.5f).toInt().coerceIn(0, 65535)
                        val g16 = (buffer.g[idx].coerceIn(0f, 1f) * 65535f + 0.5f).toInt().coerceIn(0, 65535)
                        val b16 = (buffer.b[idx].coerceIn(0f, 1f) * 65535f + 0.5f).toInt().coerceIn(0, 65535)
                        rawRow[bi++] = (r16 ushr 8).toByte()
                        rawRow[bi++] = (r16 and 0xFF).toByte()
                        rawRow[bi++] = (g16 ushr 8).toByte()
                        rawRow[bi++] = (g16 and 0xFF).toByte()
                        rawRow[bi++] = (b16 ushr 8).toByte()
                        rawRow[bi++] = (b16 and 0xFF).toByte()
                    }
                    // PNG Filter Type 1 (Sub): bpp = 6 bytes per pixel
                    filteredRow[0] = 1
                    for (i in 0 until 6.coerceAtMost(rowBytes)) {
                        filteredRow[i + 1] = rawRow[i]
                    }
                    for (i in 6 until rowBytes) {
                        filteredRow[i + 1] = ((rawRow[i].toInt() - rawRow[i - 6].toInt()) and 0xFF).toByte()
                    }
                    zos.write(filteredRow)
                }
                zos.finish()
            }
            idatSink.flushChunk()
        } finally {
            deflater.end()
        }

        writeChunk(bos, "IEND", ByteArray(0), 0, 0)
        bos.flush()
    }

    fun encodeToByteArray(
        buffer: FloatRgbBuffer,
        compressionLevel: Int = Deflater.DEFAULT_COMPRESSION,
        iccProfile: ByteArray? = null
    ): ByteArray {
        val baos = ByteArrayOutputStream()
        encode(buffer, baos, compressionLevel, iccProfile = iccProfile)
        return baos.toByteArray()
    }

    private class IdatChunkingStream(private val out: OutputStream) : OutputStream() {
        private val buf = ByteArray(IDAT_CHUNK_SIZE)
        private var pos = 0

        override fun write(b: Int) {
            if (pos >= buf.size) flushChunk()
            buf[pos++] = b.toByte()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            var offset = off
            var remaining = len
            while (remaining > 0) {
                val space = buf.size - pos
                if (space == 0) {
                    flushChunk()
                }
                val toCopy = minOf(remaining, buf.size - pos)
                System.arraycopy(b, offset, buf, pos, toCopy)
                pos += toCopy
                offset += toCopy
                remaining -= toCopy
            }
        }

        fun flushChunk() {
            if (pos > 0) {
                writeChunk(out, "IDAT", buf, 0, pos)
                pos = 0
            }
        }
    }

    private fun writeChunk(
        out: OutputStream,
        type: String,
        data: ByteArray,
        offset: Int,
        length: Int
    ) {
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        val header = ByteArray(8)
        putBe32(header, 0, length)
        System.arraycopy(typeBytes, 0, header, 4, 4)
        out.write(header)
        if (length > 0) {
            out.write(data, offset, length)
        }
        val crc = CRC32()
        crc.update(typeBytes, 0, 4)
        if (length > 0) {
            crc.update(data, offset, length)
        }
        val crcBytes = ByteArray(4)
        putBe32(crcBytes, 0, crc.value.toInt())
        out.write(crcBytes)
    }

    private fun putBe32(dst: ByteArray, off: Int, v: Int) {
        dst[off] = (v ushr 24).toByte()
        dst[off + 1] = (v ushr 16).toByte()
        dst[off + 2] = (v ushr 8).toByte()
        dst[off + 3] = (v and 0xFF).toByte()
    }
}
