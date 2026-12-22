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

    @Test fun boundedJpegInspectionRejectsOversizedInput() {
        val bytes = ByteArray(100) { it.toByte() }
        assertArrayEquals(bytes, com.example.imageprocessing.ImageDecoderUtil.readBounded(bytes.inputStream(), 100))
        assertNull(com.example.imageprocessing.ImageDecoderUtil.readBounded(bytes.inputStream(), 99))
        assertArrayEquals(bytes, com.example.imageprocessing.ImageDecoderUtil.readBounded(bytes.inputStream(), 101))
    }

    @Test fun seekableDngRowsMatchDecoderAndDevelopedInterior() {
        for (linear in listOf(false, true)) for (order in listOf(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) for (compression in listOf(1, 7, 8)) {
            val bytes = DngTestFixtureBuilder.buildDngBytes(width = 41, height = 274, bitDepth = 16,
                isLinearDng = linear, order = order, compression = compression)
            val file = files.newFile().apply { writeBytes(bytes) }
            val full = DngBinaryDecoderBackend.decode(bytes, availableHeapOverride = 1L shl 30)
            val settings = RawDevelopmentSettings(rawLuminanceNoiseReduction = 45f, rawColorNoiseReduction = 30f)
            val reference = RawProcessingEngine.developSync(full, settings)
            file.inputStream().use {
                val stripes = requireNotNull(DngBinaryDecoderBackend.openStrips(it.channel))
                val band = stripes.read(112, 32)
                val n = full.width * full.samplesPerPixel
                assertArrayEquals(full.samples.copyOfRange(112*n, 144*n), band.samples)
                val developed = RawProcessingEngine.developSync(band, settings)
                for (y in 8 until 24) for (x in 0 until full.width) {
                    val i = y * full.width + x
                    val j = i + 112 * full.width
                    assertEquals(reference.r[j], developed.r[i], 0.00001f)
                    assertEquals(reference.g[j], developed.g[i], 0.00001f)
                    assertEquals(reference.b[j], developed.b[i], 0.00001f)
                }
            }
        }
    }

    @Test fun hdrToneMappingReusesChannelsAndMatchesReferenceAcrossBands() {
        val source = com.example.hdr.HdrImageBuffer.allocate(513, 257)
        for (i in 0 until source.pixelCount) {
            source.r[i] = (i % 100) / 75f
            source.g[i] = (i % 97) / 70f
            source.b[i] = (i % 47) / 60f
        }
        source.r[source.pixelCount - 1] = 10f
        val params = com.example.hdr.HdrToneMappingParams()
        val reference = com.example.hdr.HdrToneMappingEngine.applyToneMapping(source, params)
        val reused = com.example.hdr.HdrToneMappingEngine.mapInBands(source, params, reuseInput = true, checkCancellation = {})
        assertSame(source.r, reused.r)
        assertArrayEquals(reference.r, reused.r, 0f)
        assertArrayEquals(reference.g, reused.g, 0f)
        assertArrayEquals(reference.b, reused.b, 0f)
    }

    @Test fun spatialEffectsMatchFullFrameInsideHalo() {
        val source = FloatRgbBuffer.allocate(97, 112)
        for (i in 0 until source.pixelCount) {
            source.r[i] = (i % 101) / 100f
            source.g[i] = (i % 71) / 70f
            source.b[i] = (i % 53) / 52f
        }
        val edits = AdjustmentSettings(effects = EffectsSettings(clarity = 32f, dehaze = 18f, grainAmount = 12f))
        val engine = com.example.imageprocessing.ImageProcessingEngine()
        val full = engine.processFloatBufferSync(source, edits)
        val halo = com.example.imageprocessing.EffectsProcessor.computeRequiredHalo(
            edits.effects, edits.detail, source.width, source.height)
        val top = 32 - halo
        val stripe = FloatRgbBuffer.allocate(source.width, 31 + 2 * halo)
        for ((src, dst) in listOf(source.r to stripe.r, source.g to stripe.g, source.b to stripe.b)) {
            src.copyInto(dst, 0, top * source.width, (top + stripe.height) * source.width)
        }
        val rendered = engine.processExportStripe(stripe, edits, source.height, top) {}
        for ((a, b) in listOf(full.r to rendered.r, full.g to rendered.g, full.b to rendered.b)) {
            for (i in halo * source.width until (halo + 31) * source.width) {
                assertEquals(a[top * source.width + i], b[i], 0.00002f)
            }
        }
    }

    @Test fun diskWarpMatchesLanczosAcrossCacheBoundaries() {
        val src = FloatRgbBuffer.allocate(271, 177)
        for (i in src.r.indices) {
            src.r[i] = (i % 101) / 50f
            src.g[i] = (i % 71) / 70f
            src.b[i] = (i % 53) / 52f
        }
        val crop = CropSettings(rotationDegrees = 90, left = 0.03f, bottom = 0.97f)
        val optics = OpticalCorrectionSettings(
            enabled = true,
            distortion = OpticalDistortionSettings(manualDistortion = 16f, autoCrop = false),
            chromaticAberration = ChromaticAberrationSettings(enabled = true, redCyan = 12f, blueYellow = -8f)
        )
        val geometry = GeometrySettings()
        val transform = OpticalCorrectionEngine.prepareTransform(src.width, src.height, optics, geometry, crop)
        val expected = OpticalCorrectionEngine.applyComposedToFloatBufferSync(src, optics, geometry, crop, allowExtendedRange = true)
        DiskRgbImage.create(files.root, src.width, src.height, 0).use { disk ->
            for (y in 0 until src.height) disk.writeRow(y, src, src.width*y)
            val row = FloatRgbBuffer.allocate(expected.width, 1)
            for (y in 0 until expected.height) {
                disk.warpRow(transform, y, row, allowExtendedRange = true)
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
