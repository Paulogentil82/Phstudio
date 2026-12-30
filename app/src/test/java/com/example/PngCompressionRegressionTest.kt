package com.example

import com.example.export.Png16BitEncoder
import com.example.export.Tiff16BitEncoder
import com.example.raw.FloatRgbBuffer
import java.io.ByteArrayInputStream
import java.util.zip.Deflater
import javax.imageio.ImageIO
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PngCompressionRegressionTest {
    private val width = 256
    private val height = 256
    private val pixelCount = width * height
    private val fixture = FloatRgbBuffer(
        width, height,
        FloatArray(pixelCount) { 0.25f },
        FloatArray(pixelCount) { 0.5f },
        FloatArray(pixelCount) { 0.75f }
    )

    // Use the independent JDK decoder, not the encoder's own interpretation of bytes.
    private fun verifyPixels(bytes: ByteArray) {
        val img = ImageIO.read(ByteArrayInputStream(bytes))
            ?: error("ImageIO could not decode the 16-bit fixture")
        assertEquals(width, img.width)
        assertEquals(height, img.height)
        assertArrayEquals(intArrayOf(16, 16, 16), img.sampleModel.sampleSize)
        for (y in 0 until height) for (x in 0 until width) {
            assertEquals(16384, img.raster.getSample(x, y, 0))
            assertEquals(32768, img.raster.getSample(x, y, 1))
            assertEquals(49151, img.raster.getSample(x, y, 2))
        }
    }

    @Test
    fun defaultCompressionActuallyCompressesAndPreservesPixels() {
        val compressed = Png16BitEncoder.encodeToByteArray(fixture)
        val uncompressed = Png16BitEncoder.encodeToByteArray(fixture, Deflater.NO_COMPRESSION)
        verifyPixels(compressed)
        verifyPixels(uncompressed)
        // This is a deliberately highly compressible fixture, not a photographic benchmark.
        assertTrue("Default must not silently disable compression", compressed.size < uncompressed.size / 10)
    }

    @Test
    fun explicitBestCompressionPreservesPixels() {
        val bytes = Png16BitEncoder.encodeToByteArray(fixture, Deflater.BEST_COMPRESSION)
        verifyPixels(bytes)
        assertTrue(bytes.size < 20_000)
    }

    @Test
    fun tiff16BitControlPreservesPixels() {
        verifyPixels(Tiff16BitEncoder.encodeToByteArray(fixture))
    }
}
