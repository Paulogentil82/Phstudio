package com.example.imageprocessing

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.zip.CRC32
import java.util.zip.InflaterInputStream
import kotlin.math.abs

/** Reads 16-bit PNG samples directly, without an Android 8-bit Bitmap intermediary.
 * Untagged PNGs follow the app's existing sRGB convention. Unsupported color profiles,
 * interlacing and transparency fail explicitly instead of silently reducing precision.
 */
object Png16Decoder {
    data class Decoded(val width: Int, val height: Int, val r: FloatArray, val g: FloatArray, val b: FloatArray)
    private val signature = byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10)
    private data class Header(val length: Int, val type: String)

    private fun header(input: DataInputStream): Header {
        val length = input.readInt()
        if (length < 0) throw IOException("PNG: tamanho de bloco inválido.")
        val type = ByteArray(4).also { input.readFully(it) }.toString(Charsets.US_ASCII)
        if (type.any { it !in 'A'..'Z' && it !in 'a'..'z' }) throw IOException("PNG: bloco inválido.")
        return Header(length, type)
    }
    private fun checkCrc(input: DataInputStream, crc: CRC32) {
        if ((input.readInt().toLong() and 0xffffffffL) != crc.value) throw IOException("PNG: CRC inválido.")
    }
    private fun chunk(input: DataInputStream, h: Header, keep: Boolean): ByteArray {
        if (keep && h.length > 2 * 1024 * 1024) throw IOException("PNG: metadados excedem o limite seguro.")
        val crc = CRC32().apply { update(h.type.toByteArray(Charsets.US_ASCII)) }
        val result = if (keep) ByteArray(h.length) else byteArrayOf()
        if (keep) {
            input.readFully(result); crc.update(result)
        } else {
            val scratch = ByteArray(8192)
            var left = h.length
            while (left > 0) {
                val n = minOf(left, scratch.size)
                input.readFully(scratch, 0, n); crc.update(scratch, 0, n); left -= n
            }
        }
        checkCrc(input, crc)
        return result
    }

    /** Only consumes the header for non-16-bit/non-PNG inputs; callers reopen the stream for fallback. */
    fun decode(
        stream: InputStream,
        checkDimensions: (Int, Int) -> Unit = { _, _ -> },
        acceptIcc: (ByteArray) -> Boolean = { false },
        checkCancellation: () -> Unit = {}
    ): Decoded? {
        val input = DataInputStream(stream)
        val sig = ByteArray(8)
        try { input.readFully(sig) } catch (_: EOFException) { return null }
        if (!sig.contentEquals(signature)) return null
        val ih = header(input)
        if (ih.type != "IHDR" || ih.length != 13) throw IOException("PNG: IHDR inválido.")
        val ihdr = java.io.DataInputStream(chunk(input, ih, true).inputStream())
        val w = ihdr.readInt(); val h = ihdr.readInt()
        val depth = ihdr.readUnsignedByte(); val color = ihdr.readUnsignedByte()
        val compression = ihdr.readUnsignedByte(); val filter = ihdr.readUnsignedByte(); val interlace = ihdr.readUnsignedByte()
        if (depth != 16) return null
        val channels = when (color) { 0 -> 1; 2 -> 3; 4 -> 2; 6 -> 4; else -> throw IOException("PNG 16-bit: tipo de cor não suportado.") }
        if (w <= 0 || h <= 0 || w > 16384 || h > 16384 || w.toLong() * h > 80_000_000L)
            throw IOException("PNG 16-bit: dimensões fora do limite seguro.")
        if (compression != 0 || filter != 0 || interlace != 0)
            throw IOException("PNG 16-bit entrelaçado ou com método não suportado; exportação de alta precisão interrompida.")
        checkDimensions(w, h)
        var hasSrgb = false; var hasIcc = false; var gamma: Int? = null; var chromaticities: ByteArray? = null
        var next = header(input)
        var chunks = 0
        while (next.type != "IDAT") {
            if (++chunks > 100000) throw IOException("PNG: blocos demais.")
            when (next.type) {
                "sRGB" -> {
                    val v = chunk(input, next, true)
                    if (v.size != 1 || (v[0].toInt() and 255) > 3 || hasIcc) throw IOException("PNG: sRGB inválido.")
                    hasSrgb = true
                }
                "iCCP" -> {
                    if (hasSrgb || hasIcc) throw IOException("PNG: perfil de cor duplicado.")
                    val v = chunk(input, next, true)
                    val zero = v.indexOf(0)
                    if (zero !in 1..79 || zero + 2 >= v.size || v[zero + 1].toInt() != 0)
                        throw IOException("PNG: perfil ICC inválido.")
                    val profile = InflaterInputStream(v.inputStream(zero + 2, v.size - zero - 2)).use { inf ->
                        val out = ByteArrayOutputStream(); val buf = ByteArray(8192)
                        while (true) {
                            val n = inf.read(buf); if (n < 0) break
                            if (out.size() + n > 2 * 1024 * 1024) throw IOException("PNG: ICC excede o limite seguro.")
                            out.write(buf, 0, n)
                        }
                        out.toByteArray()
                    }
                    if (!acceptIcc(profile)) throw IOException("PNG 16-bit: perfil ICC não suportado com precisão; exportação interrompida.")
                    hasIcc = true
                }
                "gAMA" -> {
                    val v = chunk(input, next, true)
                    if (v.size != 4) throw IOException("PNG: gAMA inválido.")
                    gamma = DataInputStream(v.inputStream()).readInt()
                }
                "cHRM" -> {
                    val v = chunk(input, next, true)
                    if (v.size != 32) throw IOException("PNG: cHRM inválido.")
                    chromaticities = v
                }
                "tRNS" -> throw IOException("PNG 16-bit com transparência não suportada neste fluxo RGB.")
                "IEND", "IHDR" -> throw IOException("PNG: sequência de blocos inválida.")
                else -> {
                    if (next.type[0].isUpperCase() && next.type != "PLTE") throw IOException("PNG: bloco crítico desconhecido.")
                    chunk(input, next, false)
                }
            }
            next = header(input)
        }
        if (!hasSrgb && !hasIcc) {
            if (gamma != null && gamma != 45455) throw IOException("PNG 16-bit: gama não sRGB não suportada.")
            val standard = intArrayOf(31270, 32900, 64000, 33000, 30000, 60000, 15000, 6000)
            chromaticities?.let { bytes ->
                val c = DataInputStream(bytes.inputStream())
                if (standard.any { c.readInt() != it }) throw IOException("PNG 16-bit: cromaticidades não sRGB não suportadas.")
            }
        }
        val idat = IdatStream(input, next)
        val inflated = InflaterInputStream(idat)
        try {
            val bpp = channels * 2
            val rowSize = Math.multiplyExact(w, bpp)
            var previous = ByteArray(rowSize)
            var row = ByteArray(rowSize)
            val count = Math.multiplyExact(w, h)
            val r = FloatArray(count); val g = FloatArray(count); val b = FloatArray(count)
            for (y in 0 until h) {
                if ((y and 63) == 0) checkCancellation()
                val ft = inflated.read()
                if (ft !in 0..4) throw IOException("PNG: filtro ou dados inválidos.")
                DataInputStream(inflated).readFully(row)
                for (i in row.indices) {
                    val a = if (i >= bpp) row[i - bpp].toInt() and 255 else 0
                    val up = previous[i].toInt() and 255
                    val c = if (i >= bpp) previous[i - bpp].toInt() and 255 else 0
                    val pred = when (ft) { 0 -> 0; 1 -> a; 2 -> up; 3 -> (a + up) / 2; else -> paeth(a, up, c) }
                    row[i] = ((row[i].toInt() and 255) + pred).toByte()
                }
                fun sample(i: Int) = ((row[i].toInt() and 255) shl 8) or (row[i + 1].toInt() and 255)
                for (x in 0 until w) {
                    val pos = x * bpp; val idx = y * w + x
                    if ((color == 4 || color == 6) && sample(pos + bpp - 2) != 65535)
                        throw IOException("PNG 16-bit transparente não suportado neste fluxo RGB.")
                    val rv = sample(pos) / 65535f
                    r[idx] = rv
                    g[idx] = if (color == 0 || color == 4) rv else sample(pos + 2) / 65535f
                    b[idx] = if (color == 0 || color == 4) rv else sample(pos + 4) / 65535f
                }
                val tmp = previous; previous = row; row = tmp
            }
            if (inflated.read() != -1) throw IOException("PNG: dados de pixels excedentes.")
            idat.finish()
            return Decoded(w, h, r, g, b)
        } finally {
            inflated.close()
        }
    }

    private fun paeth(a: Int, b: Int, c: Int): Int {
        val p = a + b - c; val pa = abs(p - a); val pb = abs(p - b); val pc = abs(p - c)
        return if (pa <= pb && pa <= pc) a else if (pb <= pc) b else c
    }

    /** Streams consecutive IDAT chunks without buffering the compressed image. */
    private class IdatStream(private val input: DataInputStream, first: Header) : InputStream() {
        private var left = first.length
        private var crc = CRC32().apply { update("IDAT".toByteArray(Charsets.US_ASCII)) }
        private var after: Header? = null
        private var chunks = 1
        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 255
        }
        override fun read(dst: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (after != null) return -1
            while (left == 0) {
                checkCrc(input, crc)
                val h = header(input)
                if (h.type != "IDAT") { after = h; return -1 }
                if (++chunks > 1000000) throw IOException("PNG: blocos IDAT demais.")
                left = h.length
                crc = CRC32().apply { update("IDAT".toByteArray(Charsets.US_ASCII)) }
            }
            val n = input.read(dst, off, minOf(left, len))
            if (n < 0) throw EOFException("PNG truncado.")
            crc.update(dst, off, n); left -= n
            return n
        }
        fun finish() {
            val buf = ByteArray(8192)
            while (read(buf) != -1) { /* finish CRC */ }
            var h = after ?: throw IOException("PNG sem IEND.")
            var n = 0
            while (h.type != "IEND") {
                if (++n > 100000 || h.type[0].isUpperCase()) throw IOException("PNG: bloco final inválido.")
                chunk(input, h, false); h = header(input)
            }
            if (h.length != 0) throw IOException("PNG: IEND inválido.")
            chunk(input, h, false)
        }
    }
}
