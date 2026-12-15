package com.example

import com.example.export.ExifStripeMapping
import com.example.export.StreamingPngEncoder
import com.example.export.StreamingTiffEncoder
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import javax.imageio.ImageIO

class PhStudio18StreamingTiffTest {
    private fun value(x: Int, y: Int, c: Int) = (x * 13 + y * 29 + c * 10003) and 65535
    private fun fill(y: Int, row: ByteArray) {
        var k = 0
        for (x in 0 until row.size / 6) for (c in 0..2) {
            val v = value(x, y, c); row[k++] = (v ushr 8).toByte(); row[k++] = v.toByte()
        }
    }
    @Test fun tiffPreservesRgb16AcrossStripBoundaries() {
        for (h in listOf(1, 32, 33, 73)) {
            val f = File.createTempFile("ph18-tiff", ".tif")
            try {
                f.outputStream().use { StreamingTiffEncoder.encode(19, h, it, fillRow = ::fill) }
                assertTrue(StreamingTiffEncoder.verifyFile(f, 19, h))
                val image = ImageIO.read(f)
                assertEquals(h, image.height); assertEquals(19, image.width)
                assertEquals(16, image.sampleModel.getSampleSize(0))
                for (y in 0 until h) for (x in 0 until 19) for (c in 0..2)
                    assertEquals(value(x,y,c), image.raster.getSample(x,y,c))
                RandomAccessFile(f, "rw").use { it.setLength(it.length() - 1) }
                assertFalse(StreamingTiffEncoder.verifyFile(f,19,h))
            } finally { f.delete() }
        }
    }
    @Test fun allExifOrientationsMatchLabeledReference() {
        val expected = listOf("abcdef", "cbafed", "fedcba", "defabc", "adbecf", "daebfc", "fcebda", "cfbead")
        for (orientation in 1..8) {
            val m = ExifStripeMapping(3, 2, orientation)
            val actual = buildString { for (y in 0 until m.height) for (x in 0 until m.width)
                append("abcdef"[m.sourceY(x,y)*3+m.sourceX(x,y)]) }
            assertEquals(expected[orientation-1], actual)
            for (y in 0 until m.height) {
                val bounds = m.boundsForRows(y,y+1)
                assertEquals(m.width, bounds.width * bounds.height)
                for (x in 0 until m.width) {
                    assertTrue(m.sourceX(x,y) in bounds.left until bounds.right)
                    assertTrue(m.sourceY(x,y) in bounds.top until bounds.bottom)
                }
            }
        }
    }
    @Test fun pngStructureRejectsCorruptionAndTruncation() {
        val png = ByteArrayOutputStream().also { StreamingPngEncoder.encode(19,73,16,it,fillRow=::fill) }.toByteArray()
        assertTrue(StreamingPngEncoder.verifyStructure(png.inputStream(),19,73,16))
        assertFalse(StreamingPngEncoder.verifyStructure(png.copyOf(png.size-1).inputStream(),19,73,16))
        val corrupt = png.copyOf(); corrupt[corrupt.size-20] = (corrupt[corrupt.size-20].toInt() xor 1).toByte()
        assertFalse(StreamingPngEncoder.verifyStructure(corrupt.inputStream(),19,73,16))
        assertFalse(StreamingPngEncoder.verifyStructure((png+byteArrayOf(1)).inputStream(),19,73,16))
    }
    @Test fun tiffCancellationStopsBeforeWritingNextRow() {
        var rows = 0
        assertThrows(IllegalStateException::class.java) {
            StreamingTiffEncoder.encode(9,8,ByteArrayOutputStream(),checkCancellation={if(rows>=3) error("cancel")}) { _, bytes -> bytes.fill(0); rows++ }
        }
        assertEquals(3,rows)
    }
}
