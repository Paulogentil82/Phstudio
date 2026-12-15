package com.example.export

import java.io.DataInputStream
import java.io.InputStream
import java.io.IOException

/**
 * Conservative first-stage capability gate. Only ordinary 8-bit SOF0 JPEGs, with EXIF/JFIF
 * metadata but no APP2/MPF/ICC or non-EXIF APP1/XMP, qualify. This is NOT an Ultra HDR decoder.
 */
internal object BaselineJpegProbe {
    data class Dimensions(val width: Int, val height: Int)
    private const val MAX_HEADER_BYTES = 4 * 1024 * 1024
    private val exifPrefix = byteArrayOf(69, 120, 105, 102, 0, 0)

    fun inspect(input: InputStream): Dimensions? {
        val source = DataInputStream(input.buffered())
        try {
            if (source.readUnsignedShort() != 0xFFD8) return null
            var total = 2
            var dimensions: Dimensions? = null
            while (total < MAX_HEADER_BYTES) {
                if (source.readUnsignedByte() != 0xFF) return null
                total++
                var marker = source.readUnsignedByte()
                total++
                while (marker == 0xFF) {
                    if (total++ >= MAX_HEADER_BYTES) return null
                    marker = source.readUnsignedByte()
                }
                if (marker == 0xDA) return dimensions // first scan; pixels decoded by Android
                if (marker == 0xD9 || marker == 0xD8 || marker == 0 || marker == 1 || marker in 0xD0..0xD7) return null
                val length = source.readUnsignedShort()
                if (length < 2 || total + length > MAX_HEADER_BYTES) return null
                total += length
                val payload = ByteArray(length - 2).also { source.readFully(it) }
                when (marker) {
                    0xE1 -> if (payload.size < exifPrefix.size ||
                        !exifPrefix.indices.all { payload[it] == exifPrefix[it] }) return null
                    0xE2 -> return null // MPF, ISO gain maps, ICC and other APP2 variants: legacy path only
                    0xC0 -> {
                        if (dimensions != null || payload.size < 6 || payload[0].toInt() != 8) return null
                        val h = ((payload[1].toInt() and 255) shl 8) or (payload[2].toInt() and 255)
                        val w = ((payload[3].toInt() and 255) shl 8) or (payload[4].toInt() and 255)
                        val components = payload[5].toInt() and 255
                        if (components !in listOf(1, 3) || payload.size != 6 + components * 3 ||
                            w <= 0 || h <= 0) return null
                        dimensions = Dimensions(w, h)
                    }
                    // Other SOF types (progressive, lossless, arithmetic-coded etc.) are not enabled.
                    in 0xC1..0xC3, in 0xC5..0xC7, in 0xC9..0xCB, in 0xCD..0xCF -> return null
                }
            }
        } catch (_: IOException) {
            return null
        }
        return null
    }
}
