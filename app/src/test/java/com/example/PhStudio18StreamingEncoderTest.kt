package com.example

import com.example.export.BaselineJpegProbe
import com.example.export.StreamingPngEncoder
import org.junit.Assert.*
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

class PhStudio18StreamingEncoderTest {
    @Test
    fun pngRows_decodeIndependentlyAtBothBitDepths() {
        for (depth in listOf(8, 16)) {
            val out = ByteArrayOutputStream()
            StreamingPngEncoder.encode(19, 7, depth, out) { y, row ->
                var i = 0
                for (x in 0 until 19) for (c in 0..2) {
                    val v = if (depth == 16) 1000 + 137 * x + 41 * y + c else (13 * x + y + c) and 255
                    if (depth == 16) row[i++] = (v ushr 8).toByte()
                    row[i++] = v.toByte()
                }
            }
            val bytes = out.toByteArray()
            assertTrue(StreamingPngEncoder.verifyHeader(bytes.inputStream(), 19, 7, depth))
            val decoded = ImageIO.read(bytes.inputStream())
            assertNotNull(decoded)
            assertEquals(19, decoded.width)
            assertEquals(7, decoded.height)
            assertEquals(depth, decoded.sampleModel.getSampleSize(0))
            for (y in 0 until 7) for (x in 0 until 19) for (c in 0..2) {
                val expected = if (depth == 16) 1000 + 137 * x + 41 * y + c else (13 * x + y + c) and 255
                assertEquals(expected, decoded.raster.getSample(x, y, c))
            }
        }
    }

    @Test
    fun jpegProbe_acceptsOrdinaryBaselineAndRejectsAmbiguousApp2OrXmp() {
        val original = ByteArrayOutputStream().also {
            assertTrue(ImageIO.write(BufferedImage(32, 24, BufferedImage.TYPE_INT_RGB), "jpeg", it))
        }.toByteArray()
        val dimensions = BaselineJpegProbe.inspect(original.inputStream())
        assertEquals(BaselineJpegProbe.Dimensions(32, 24), dimensions)
        fun injectApp(marker: Int, payload: ByteArray): ByteArray = ByteArrayOutputStream().also { out ->
            out.write(original, 0, 2)
            out.write(0xFF); out.write(marker)
            val length = payload.size + 2
            out.write(length ushr 8); out.write(length and 255)
            out.write(payload)
            out.write(original, 2, original.size - 2)
        }.toByteArray()
        assertNull(BaselineJpegProbe.inspect(injectApp(0xE2, "MPF\u0000".toByteArray()).inputStream()))
        assertNull(BaselineJpegProbe.inspect(injectApp(0xE1, "hdrgm:GainMapMax".toByteArray()).inputStream()))
        assertNull(BaselineJpegProbe.inspect(original.copyOf(5).inputStream()))
    }

    @Test
    fun boundsAndCancellation() {
        assertThrows(IllegalArgumentException::class.java) { StreamingPngEncoder.validateDimensions(32_768, 32_768, 16) }
        assertThrows(IllegalArgumentException::class.java) { StreamingPngEncoder.validateDimensions(1, 1, 12) }
        val output = ByteArrayOutputStream()
        var rows = 0
        assertThrows(IllegalStateException::class.java) {
            StreamingPngEncoder.encode(9, 8, 16, output, checkCancellation = {
                if (rows >= 3) error("cancelled")
            }) { _, bytes -> bytes.fill(0); rows++ }
        }
        assertEquals(3, rows)
    }
}
