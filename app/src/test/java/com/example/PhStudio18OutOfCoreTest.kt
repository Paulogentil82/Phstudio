package com.example

import com.example.domain.model.*
import com.example.export.DiskRgbImage
import com.example.hdr.UltraHdrCodec
import com.example.optics.OpticalCorrectionEngine
import com.example.raw.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.nio.ByteOrder
import javax.imageio.ImageIO

class PhStudio18OutOfCoreTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun seekableDngRowsMatchDecoderAndDevelopedInterior() {
        for (linear in listOf(false, true)) for (order in listOf(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
            val bytes = DngTestFixtureBuilder.buildDngBytes(width = 41, height = 74, bitDepth = 16,
                isLinearDng = linear, order = order)
            val file = files.newFile().apply { writeBytes(bytes) }
            val full = DngBinaryDecoderBackend.decode(bytes, availableHeapOverride = 1L shl 30)
            val settings = RawDevelopmentSettings(rawColorNoiseReduction = 0f)
            val reference = RawProcessingEngine.developSync(full, settings)
            file.inputStream().use {
                val stripes = requireNotNull(DngBinaryDecoderBackend.openStrips(it.channel))
                val band = stripes.read(12, 32)
                val n = full.width * full.samplesPerPixel
                assertArrayEquals(full.samples.copyOfRange(12*n, 44*n), band.samples)
                val developed = RawProcessingEngine.developSync(band, settings)
                for (y in 8 until 24) for (x in 0 until full.width) {
                    val i = y * full.width + x
                    val j = i + 12 * full.width
                    assertEquals(reference.r[j], developed.r[i], 0.00001f)
                    assertEquals(reference.g[j], developed.g[i], 0.00001f)
                    assertEquals(reference.b[j], developed.b[i], 0.00001f)
                }
            }
        }
    }

    @Test fun diskWarpMatchesLanczosAcrossCacheBoundaries() {
        val src = FloatRgbBuffer.allocate(271, 177)
        for (i in src.r.indices) {
            src.r[i] = (i % 101) / 100f
            src.g[i] = (i % 71) / 70f
            src.b[i] = (i % 53) / 52f
        }
        val crop = CropSettings(rotationDegrees = 90, left = 0.03f, bottom = 0.97f)
        val optics = OpticalCorrectionSettings()
        val geometry = GeometrySettings()
        val transform = OpticalCorrectionEngine.prepareTransform(src.width, src.height, optics, geometry, crop)
        val expected = OpticalCorrectionEngine.applyComposedToFloatBufferSync(src, optics, geometry, crop)
        DiskRgbImage.create(files.root, src.width, src.height, 0).use { disk ->
            for (y in 0 until src.height) disk.writeRow(y, src, src.width*y)
            val row = FloatRgbBuffer.allocate(expected.width, 1)
            for (y in 0 until expected.height) {
                disk.warpRow(transform, y, row)
                for ((a,b) in listOf(row.r to expected.r, row.g to expected.g, row.b to expected.b)) {
                    for (x in a.indices) assertEquals(b[y*expected.width+x], a[x], 0.00002f)
                }
            }
        }
        assertTrue(files.root.listFiles()!!.isEmpty())
    }

    @Test fun containerHasTwoIsoSegmentsAndDecodableRenditions() {
        val primary = files.newFile()
        val gain = files.newFile()
        ImageIO.write(BufferedImage(64, 40, BufferedImage.TYPE_INT_RGB), "jpeg", primary)
        ImageIO.write(BufferedImage(16, 10, BufferedImage.TYPE_INT_RGB), "jpeg", gain)
        val out = files.newFile()
        UltraHdrCodec.writeContainer(primary, gain, GainMapMetadata(), out, null) {}
        val bytes = out.readBytes()
        val text = String(bytes, Charsets.ISO_8859_1)
        assertEquals(3, text.split("urn:iso:std:iso:ts:21496:-1").size)
        assertTrue(UltraHdrCodec.verifyUltraHdrBytes(bytes))
        assertEquals(64, ImageIO.read(out).width)
    }
}
