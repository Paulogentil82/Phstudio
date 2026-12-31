package com.example

import com.example.imageprocessing.Png16Decoder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class Png16DecoderTest {
    private fun png(alpha: Boolean = false, transparent: Boolean = false, interlace: Int = 0): ByteArray {
        val w = 7; val h = 5; val channels = if (alpha) 4 else 3; val bpp = channels * 2
        val raw = ByteArrayOutputStream()
        var previous = ByteArray(w * bpp)
        for (y in 0 until h) {
            val row = ByteArray(w * bpp)
            for (x in 0 until w) for (c in 0 until channels) {
                val v = if (c == 3) { if (transparent) 12345 else 65535 } else (x * 7001 + y * 3011 + c * 101 + 17) and 65535
                val i = (x * channels + c) * 2
                row[i] = (v ushr 8).toByte(); row[i + 1] = v.toByte()
            }
            val filter = y % 5
            raw.write(filter)
            for (i in row.indices) {
                val a = if (i >= bpp) row[i - bpp].toInt() and 255 else 0
                val b = previous[i].toInt() and 255
                val c = if (i >= bpp) previous[i - bpp].toInt() and 255 else 0
                val predictor = when (filter) {
                    0 -> 0; 1 -> a; 2 -> b; 3 -> (a + b) / 2
                    else -> {
                        val p = a + b - c
                        val pa = abs(p - a); val pb = abs(p - b); val pc = abs(p - c)
                        if (pa <= pb && pa <= pc) a else if (pb <= pc) b else c
                    }
                }
                raw.write(((row[i].toInt() and 255) - predictor) and 255)
            }
            previous = row
        }
        val compressed = ByteArrayOutputStream().also { out -> DeflaterOutputStream(out).use { it.write(raw.toByteArray()) } }.toByteArray()
        val result = ByteArrayOutputStream(); val out = DataOutputStream(result)
        out.write(byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10))
        fun chunk(type: String, data: ByteArray) {
            val t = type.toByteArray(Charsets.US_ASCII); val crc = CRC32().apply { update(t); update(data) }
            out.writeInt(data.size); out.write(t); out.write(data); out.writeInt(crc.value.toInt())
        }
        val header = ByteArrayOutputStream()
        DataOutputStream(header).apply { writeInt(w); writeInt(h); writeByte(16); writeByte(if (alpha) 6 else 2); writeByte(0); writeByte(0); writeByte(interlace) }
        chunk("IHDR", header.toByteArray())
        val mid = compressed.size / 2
        chunk("IDAT", compressed.copyOfRange(0, mid)); chunk("IDAT", compressed.copyOfRange(mid, compressed.size))
        chunk("IEND", byteArrayOf())
        return result.toByteArray()
    }

    @Test fun preservesAllSixteenBitsAcrossAllFiltersAndSplitIdat() {
        val image = Png16Decoder.decode(ByteArrayInputStream(png()))!!
        assertEquals(7, image.width); assertEquals(5, image.height)
        for (y in 0 until 5) for (x in 0 until 7) {
            val i = y * 7 + x
            for ((c, plane) in listOf(image.r, image.g, image.b).withIndex()) {
                val expected = (x * 7001 + y * 3011 + c * 101 + 17) and 65535
                assertEquals(expected, (plane[i] * 65535f + 0.5f).toInt())
            }
        }
    }
    @Test fun acceptsOpaqueAlphaButRejectsTransparencyRatherThanDroppingIt() {
        assertNotNull(Png16Decoder.decode(ByteArrayInputStream(png(alpha = true))))
        try { Png16Decoder.decode(ByteArrayInputStream(png(alpha = true, transparent = true))); fail("transparent") } catch (_: IOException) {}
    }
    @Test fun rejectsCorruptionAndUnsupportedInterlace() {
        val corrupt = png().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        for (bytes in listOf(corrupt, png(interlace = 1))) {
            try { Png16Decoder.decode(ByteArrayInputStream(bytes)); fail("invalid") } catch (_: IOException) {}
        }
    }
    @Test fun otherFormatsUseExistingDecoder() {
        assertNull(Png16Decoder.decode(ByteArrayInputStream(byteArrayOf(1, 2, 3))))
    }
}
