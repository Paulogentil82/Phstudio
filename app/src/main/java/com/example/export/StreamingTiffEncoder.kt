package com.example.export

import java.io.BufferedOutputStream
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Classic TIFF, opaque RGB 16-bit, uncompressed, multiple strips; no full frame. */
internal object StreamingTiffEncoder {
    private const val ROWS_PER_STRIP = 32
    private const val MAX_UINT32 = 0xffff_ffffL
    private data class Layout(val header: ByteArray, val totalBytes: Long)

    private fun layout(width: Int, height: Int, icc: ByteArray? = null): Layout {
        StreamingPngEncoder.validateDimensions(width, height, 16)
        val rowBytes = width.toLong() * 6L
        val rowsPerStrip = minOf(ROWS_PER_STRIP, height)
        val strips = (height + rowsPerStrip - 1) / rowsPerStrip
        require(icc == null || icc.size in 128..65536)
        val entries = if (icc == null) 12 else 13
        val ifdEnd = 8 + 2 + 12 * entries + 4
        val bitsOffset = ifdEnd
        val software = "PH Studio Android 1.7 streaming\u0000".toByteArray(Charsets.US_ASCII)
        val softwareOffset = bitsOffset + 6
        val offsetsTable = (softwareOffset + software.size + 3) and 3.inv()
        val countsTable = offsetsTable + if (strips > 1) strips * 4 else 0
        val profileOffset = countsTable + if (strips > 1) strips * 4 else 0
        val pixelsOffset = (profileOffset + (icc?.size ?: 0) + 3) and 3.inv()
        val total = pixelsOffset.toLong() + rowBytes * height
        require(total <= MAX_UINT32) { "Imagem excede o limite do TIFF clássico." }
        val bb = ByteBuffer.allocate(pixelsOffset).order(ByteOrder.LITTLE_ENDIAN)
        bb.put('I'.code.toByte()).put('I'.code.toByte()).putShort(42).putInt(8)
        bb.putShort(entries.toShort())
        fun entry(tag: Int, type: Int, count: Int, value: Long) {
            require(value in 0..MAX_UINT32)
            bb.putShort(tag.toShort()).putShort(type.toShort()).putInt(count).putInt(value.toInt())
        }
        entry(256, 4, 1, width.toLong())
        entry(257, 4, 1, height.toLong())
        entry(258, 3, 3, bitsOffset.toLong())
        entry(259, 3, 1, 1)
        entry(262, 3, 1, 2)
        entry(273, 4, strips, if (strips == 1) pixelsOffset.toLong() else offsetsTable.toLong())
        entry(274, 3, 1, 1) // pixels physically oriented; no EXIF rotation remains
        entry(277, 3, 1, 3)
        entry(278, 4, 1, rowsPerStrip.toLong())
        entry(279, 4, strips, if (strips == 1) rowBytes * height else countsTable.toLong())
        entry(284, 3, 1, 1)
        entry(305, 2, software.size, softwareOffset.toLong())
        if (icc != null) entry(34675, 7, icc.size, profileOffset.toLong())
        bb.putInt(0)
        bb.position(bitsOffset)
        repeat(3) { bb.putShort(16) }
        bb.position(softwareOffset); bb.put(software)
        if (strips > 1) {
            bb.position(offsetsTable)
            repeat(strips) { i -> bb.putInt((pixelsOffset.toLong() + i.toLong() * rowsPerStrip * rowBytes).toInt()) }
            bb.position(countsTable)
            repeat(strips) { i -> bb.putInt((minOf(rowsPerStrip, height - i * rowsPerStrip) * rowBytes).toInt()) }
        }
        if (icc != null) { bb.position(profileOffset); bb.put(icc) }
        return Layout(bb.array(), total)
    }

    fun expectedBytes(width: Int, height: Int): Long = layout(width, height).totalBytes

    /** fillRow supplies packed big-endian RGB16 samples (same contract as StreamingPngEncoder). */
    fun encodeWithProfile(width: Int, height: Int, output: OutputStream,
               icc: ByteArray?, checkCancellation: () -> Unit = {}, fillRow: (Int, ByteArray) -> Unit) {
        val layout = layout(width, height, icc)
        checkCancellation()
        val out = BufferedOutputStream(output, 65_536)
        out.write(layout.header)
        val row = ByteArray(width * 6)
        for (y in 0 until height) {
            checkCancellation()
            fillRow(y, row)
            for (i in row.indices step 2) {
                val first = row[i]; row[i] = row[i + 1]; row[i + 1] = first
            }
            out.write(row)
        }
        checkCancellation()
        out.flush()
    }

    /** Exact header/strip layout and file length check for our own output. Not a pixel checksum. */
    fun encode(width: Int, height: Int, output: OutputStream, checkCancellation: () -> Unit = {},
               fillRow: (Int, ByteArray) -> Unit) = encodeWithProfile(width, height, output, null, checkCancellation, fillRow)

    fun verifyFile(file: File, width: Int, height: Int, icc: ByteArray? = null): Boolean = try {
        val expected = layout(width, height, icc)
        file.length() == expected.totalBytes && file.inputStream().buffered().use { input ->
            expected.header.all { input.read() == (it.toInt() and 255) }
        }
    } catch (_: java.io.IOException) { false }
}
