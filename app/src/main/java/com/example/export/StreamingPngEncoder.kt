package com.example.export

import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/** Sequential, opaque sRGB PNG encoder. The caller supplies one packed RGB scanline at a time. */
internal object StreamingPngEncoder {
    private val signature = byteArrayOf(0x89.toByte(), 80, 78, 71, 13, 10, 26, 10)
    const val MAX_PIXELS = 220_000_000L
    const val MAX_DIMENSION = 32_768

    fun validateDimensions(width: Int, height: Int, bitDepth: Int) {
        require(bitDepth == 8 || bitDepth == 16) { "Profundidade PNG não suportada." }
        require(width in 1..MAX_DIMENSION && height in 1..MAX_DIMENSION &&
            width.toLong() * height.toLong() <= MAX_PIXELS) { "Dimensões PNG fora dos limites seguros." }
    }

    /** fillRow must write every byte: RGB for 8-bit, big-endian RGB for 16-bit. Does not close output. */
    fun encode(
        width: Int,
        height: Int,
        bitDepth: Int,
        output: OutputStream,
        compressionLevel: Int = Deflater.DEFAULT_COMPRESSION,
        checkCancellation: () -> Unit = {},
        icc: ByteArray? = null,
        fillRow: (Int, ByteArray) -> Unit
    ) {
        validateDimensions(width, height, bitDepth)
        require(compressionLevel in -1..9)
        checkCancellation()
        val out = DataOutputStream(BufferedOutputStream(output, 65_536))
        out.write(signature)
        val ihdr = java.io.ByteArrayOutputStream(13)
        DataOutputStream(ihdr).use { header ->
            header.writeInt(width)
            header.writeInt(height)
            header.writeByte(bitDepth)
            header.writeByte(2) // RGB, no alpha; scope is opaque JPEG source.
            header.writeByte(0)
            header.writeByte(0)
            header.writeByte(0)
        }
        val headerBytes = ihdr.toByteArray()
        chunk(out, "IHDR", headerBytes, headerBytes.size)
        if (icc == null) chunk(out, "sRGB", byteArrayOf(0), 1) else {
            require(icc.size in 128..32768)
            val payload = java.io.ByteArrayOutputStream()
            payload.write("sRGB\u0000\u0000".toByteArray(Charsets.US_ASCII))
            DeflaterOutputStream(payload).use { it.write(icc) }
            val packed = payload.toByteArray()
            chunk(out, "iCCP", packed, packed.size)
        }
        val bpp = if (bitDepth == 16) 6 else 3
        val raw = ByteArray(width * bpp)
        val filtered = ByteArray(raw.size + 1)
        filtered[0] = 1 // Sub filter
        val sink = IdatSink(out)
        val deflater = Deflater(compressionLevel)
        try {
            DeflaterOutputStream(sink, deflater, 32_768).use { z ->
                for (y in 0 until height) {
                    checkCancellation()
                    fillRow(y, raw)
                    for (i in raw.indices) {
                        val left = if (i >= bpp) raw[i - bpp].toInt() else 0
                        filtered[i + 1] = (raw[i].toInt() - left).toByte()
                    }
                    z.write(filtered)
                }
                checkCancellation()
                z.finish()
            }
            sink.flushChunk()
        } finally {
            deflater.end()
        }
        chunk(out, "IEND", ByteArray(0), 0)
        out.flush()
    }

    /** Structural pre-publication check, including signature and IHDR CRC. Not a full external decode. */
    fun verifyHeader(input: InputStream, width: Int, height: Int, bitDepth: Int): Boolean {
        return try {
            val data = DataInputStream(input)
            val sig = ByteArray(8).also { data.readFully(it) }
            if (!sig.contentEquals(signature) || data.readInt() != 13) return false
            val type = ByteArray(4).also { data.readFully(it) }
            if (!type.contentEquals("IHDR".toByteArray(Charsets.US_ASCII))) return false
            val bytes = ByteArray(13).also { data.readFully(it) }
            val crc = CRC32().apply { update(type); update(bytes) }.value.toInt()
            if (data.readInt() != crc) return false
            val h = DataInputStream(bytes.inputStream())
            h.readInt() == width && h.readInt() == height && h.readUnsignedByte() == bitDepth &&
                h.readUnsignedByte() == 2 && h.readUnsignedByte() == 0 &&
                h.readUnsignedByte() == 0 && h.readUnsignedByte() == 0
        } catch (_: java.io.IOException) {
            false
        }
    }

    /** Validate every emitted chunk and CRC, including IEND; bounded memory, not pixel decoding. */
    fun verifyStructure(input: InputStream, width: Int, height: Int, bitDepth: Int,
                        checkCancellation: () -> Unit = {}): Boolean = try {
        val buffered = input.buffered()
        buffered.mark(64)
        if (!verifyHeader(buffered, width, height, bitDepth)) false else {
            buffered.reset()
            val data = DataInputStream(buffered)
            val first = ByteArray(33); data.readFully(first)
            val buffer = ByteArray(65_536)
            val type = ByteArray(4)
            var srgb = false
            var idat = false
            var ended = false
            var valid = true
            var compressedBytes = 0L
            val rawBytes = width.toLong() * height * (if (bitDepth == 16) 6 else 3) + height
            while (valid && !ended) {
                checkCancellation()
                val length = data.readInt()
                if (length !in 0..buffer.size) { valid = false; break }
                data.readFully(type); data.readFully(buffer, 0, length)
                val crc = CRC32().apply { update(type); update(buffer, 0, length) }.value.toInt()
                if (data.readInt() != crc) { valid = false; break }
                when (String(type, Charsets.US_ASCII)) {
                    "sRGB" -> { valid = !srgb && !idat && length == 1 && buffer[0].toInt() == 0; srgb = true }
                    "iCCP" -> {
                        valid = !srgb && !idat && length > 6 && buffer.copyOfRange(0, 6).contentEquals(
                            "sRGB\u0000\u0000".toByteArray(Charsets.US_ASCII))
                        srgb = true
                    }
                    "IDAT" -> { compressedBytes += length; valid = srgb && length > 0 && compressedBytes <= rawBytes + rawBytes / 100 + 65536; idat = true }
                    "IEND" -> { valid = idat && length == 0 && data.read() == -1; ended = true }
                    else -> valid = false
                }
            }
            valid && ended
        }
    } catch (_: java.io.IOException) { false }

    private fun chunk(out: DataOutputStream, name: String, bytes: ByteArray, size: Int) {
        val type = name.toByteArray(Charsets.US_ASCII)
        out.writeInt(size)
        out.write(type)
        out.write(bytes, 0, size)
        val crc = CRC32().apply { update(type); update(bytes, 0, size) }
        out.writeInt(crc.value.toInt())
    }

    private class IdatSink(private val out: DataOutputStream) : OutputStream() {
        private val buffer = ByteArray(65_536)
        private var count = 0
        override fun write(b: Int) {
            if (count == buffer.size) flushChunk()
            buffer[count++] = b.toByte()
        }
        override fun write(b: ByteArray, off: Int, len: Int) {
            var src = off
            var remaining = len
            while (remaining > 0) {
                if (count == buffer.size) flushChunk()
                val n = minOf(buffer.size - count, remaining)
                System.arraycopy(b, src, buffer, count, n)
                count += n
                src += n
                remaining -= n
            }
        }
        fun flushChunk() {
            if (count > 0) {
                chunk(out, "IDAT", buffer, count)
                count = 0
            }
        }
    }
}
