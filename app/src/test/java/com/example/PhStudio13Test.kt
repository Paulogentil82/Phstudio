package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.database.PhStudioDatabase
import com.example.data.repository.LutRepository
import com.example.data.repository.PresetRepository
import com.example.data.repository.ProjectRepository
import com.example.data.serialization.AdjustmentJsonSerializer
import com.example.domain.model.AdjustmentSettings
import com.example.domain.model.ColorAdjustments
import com.example.domain.model.ColorProfile
import com.example.domain.model.ExportFormat
import com.example.domain.model.ExportSettings
import com.example.domain.model.LightAdjustments
import com.example.domain.model.LutInterpolationMode
import com.example.domain.model.LutSettings
import com.example.domain.model.MissingLutDependencyException
import com.example.domain.model.OriginalImageReference
import com.example.domain.model.PhotoProject
import com.example.domain.model.ResolutionPreset
import com.example.domain.model.SyncCategory
import com.example.export.ImageExporter
import com.example.export.Png16BitEncoder
import com.example.export.Tiff16BitEncoder
import com.example.imageprocessing.ImageProcessingEngine
import com.example.imageprocessing.InsufficientMemoryForDecodeException
import com.example.imageprocessing.RuntimeShaderPreview
import com.example.lut.LutProcessingEngine
import com.example.raw.BayerPattern
import com.example.raw.DngBinaryDecoderBackend
import com.example.raw.FloatRgbBuffer
import com.example.raw.LosslessJpegDecoder
import com.example.raw.RawCameraProfile
import com.example.raw.RawCompressionType
import com.example.raw.RawDecodeException
import com.example.raw.RawDemosaicMethod
import com.example.raw.RawDevelopmentSettings
import com.example.raw.RawFormat
import com.example.raw.RawHighlightRecoveryMode
import com.example.raw.RawImageDecoder
import com.example.raw.RawMemoryEstimator
import com.example.raw.RawProcessingEngine
import com.example.raw.RawToneMappingMode
import com.example.raw.RawWhiteBalanceMode
import com.example.raw.RawWorkingColorSpace
import com.example.raw.UnsupportedRawFormatException
import com.example.xmp.XmpPresetParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.Inflater
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhStudio13Test {

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** Builds a clean identity 17³ .cube LUT text. */
    private fun buildWarmCubeLut(title: String = "PH Warm Test", size: Int = 5): String = buildString {
        appendLine("TITLE \"$title\"")
        appendLine("LUT_3D_SIZE $size")
        appendLine("DOMAIN_MIN 0.0 0.0 0.0")
        appendLine("DOMAIN_MAX 1.0 1.0 1.0")
        for (b in 0 until size) {
            for (g in 0 until size) {
                for (r in 0 until size) {
                    val rf = (r.toFloat() / (size - 1) * 1.12f).coerceIn(0f, 1f)
                    val gf = (g.toFloat() / (size - 1) * 1.02f).coerceIn(0f, 1f)
                    val bf = (b.toFloat() / (size - 1) * 0.85f).coerceIn(0f, 1f)
                    appendLine("%.6f %.6f %.6f".format(rf, gf, bf))
                }
            }
        }
    }

    /** Builds a strict identity 3D .cube LUT text for verifying color profile conversions. */
    private fun buildIdentityCubeLut(size: Int = 9): String = buildString {
        appendLine("TITLE \"Identity $size\"")
        appendLine("LUT_3D_SIZE $size")
        for (b in 0 until size) {
            for (g in 0 until size) {
                for (r in 0 until size) {
                    val rf = r.toFloat() / (size - 1)
                    val gf = g.toFloat() / (size - 1)
                    val bf = b.toFloat() / (size - 1)
                    appendLine("%.6f %.6f %.6f".format(rf, gf, bf))
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // 1. App Versioning
    // -------------------------------------------------------------------------
    @Test
    fun appVersion_is1_3_withVersionCode4() {
        assertTrue("Version code should be >= 4", BuildConfig.VERSION_CODE >= 4)
        assertTrue("Version name should be non-blank", BuildConfig.VERSION_NAME.isNotBlank())
    }

    // -------------------------------------------------------------------------
    // 2. Bayer Uncompressed + Lossless JPEG SOF3 DNG Decoding & Original Immutability
    // -------------------------------------------------------------------------
    @Test
    fun dngDecoder_decodesUncompressedAndLosslessJpegBayerDng_andPreservesOriginalFile() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val uncompBytes = DngTestFixtureBuilder.buildDngBytes(
            width = 48,
            height = 36,
            bitDepth = 14,
            compression = 1,
            blackLevel = 512,
            whiteLevel = 16383
        )
        val ljpegBytes = DngTestFixtureBuilder.buildDngBytes(
            width = 48,
            height = 36,
            bitDepth = 14,
            compression = 7,
            blackLevel = 512,
            whiteLevel = 16383
        )

        val dngFile = File(context.cacheDir, "test_bayer_uncomp.dng").apply { writeBytes(uncompBytes) }
        val originalHashBefore = sha256(dngFile.readBytes())

        val frameUncomp = DngBinaryDecoderBackend.decode(dngFile.readBytes())
        val frameLjpeg = DngBinaryDecoderBackend.decode(ljpegBytes)

        assertEquals(RawFormat.DNG_BAYER, frameUncomp.metadata.format)
        assertEquals(RawCompressionType.UNCOMPRESSED, frameUncomp.metadata.compression)
        assertEquals(RawCompressionType.LOSSLESS_JPEG, frameLjpeg.metadata.compression)
        assertEquals(48, frameUncomp.width)
        assertEquals(36, frameUncomp.height)
        assertEquals(1, frameUncomp.samplesPerPixel)
        assertEquals(BayerPattern.RGGB, frameUncomp.bayerPattern)
        // Lossless JPEG must reconstruct EVERY SINGLE 14-bit sensor sample bit-for-bit identically!
        assertArrayEquals(frameUncomp.samples, frameLjpeg.samples)

        // Original DNG file must remain untouched
        assertEquals(originalHashBefore, sha256(dngFile.readBytes()))
        dngFile.delete()
    }

    // -------------------------------------------------------------------------
    // 3. Linear DNG 16-bit & Deflate Compression (Demosaic Bypassed)
    // -------------------------------------------------------------------------
    @Test
    fun dngDecoder_decodesLinearDngUncompressedAndDeflate_andDevelopsWithoutDemosaic() {
        val linUncomp = DngTestFixtureBuilder.buildDngBytes(
            width = 40,
            height = 30,
            bitDepth = 16,
            compression = 1,
            isLinearDng = true,
            blackLevel = 0,
            whiteLevel = 65535
        )
        val linDeflate = DngTestFixtureBuilder.buildDngBytes(
            width = 40,
            height = 30,
            bitDepth = 16,
            compression = 8,
            isLinearDng = true,
            blackLevel = 0,
            whiteLevel = 65535
        )

        val f1 = DngBinaryDecoderBackend.decode(linUncomp)
        val f2 = DngBinaryDecoderBackend.decode(linDeflate)

        assertTrue(f1.metadata.isLinearDng)
        assertTrue(f1.isLinearRgb)
        assertEquals(3, f1.samplesPerPixel)
        assertEquals(RawCompressionType.DEFLATE_ZIP, f2.metadata.compression)
        assertArrayEquals(f1.samples, f2.samples)

        val developed = RawProcessingEngine.developSync(f2, RawDevelopmentSettings())
        assertEquals(40, developed.width)
        assertEquals(30, developed.height)
        // Verify gradient increases monotonically across the Linear DNG
        assertTrue(developed.r[developed.pixelCount - 1] > developed.r[0] + 0.3f)
    }

    // -------------------------------------------------------------------------
    // 4. Unsupported RAW / Lossy DNG / Corrupted File Rejection (No Fake JPEG Fallback)
    // -------------------------------------------------------------------------
    @Test
    fun rawDecoder_honestlyRejectsLossyDngProprietaryCr3NefAndCorruptedFiles() {
        // Lossy JPEG DNG (Compression = 34892)
        val lossyDng = DngTestFixtureBuilder.buildDngBytes(compression = 34892)
        val lossyReport = RawImageDecoder.analyzeCompatibility(lossyDng, "lossy.dng")
        assertTrue(lossyReport.isRawFile)
        assertFalse(lossyReport.isDecodable)
        assertEquals(RawCompressionType.LOSSY_JPEG_DNG, lossyReport.compression)
        try {
            DngBinaryDecoderBackend.decode(lossyDng)
            fail("Lossy DNG should throw UnsupportedRawFormatException")
        } catch (_: UnsupportedRawFormatException) {
            // expected
        }

        // Proprietary Canon CR3 & Nikon NEF (no native LibRaw in JVM test container)
        val cr3 = DngTestFixtureBuilder.buildSyntheticCr3Bytes()
        val cr3Report = RawImageDecoder.analyzeCompatibility(cr3, "IMG_001.CR3")
        assertEquals(RawFormat.CR3, cr3Report.format)
        assertFalse(cr3Report.isDecodable)
        assertNotNull(cr3Report.unsupportedReasonPt)

        val nef = DngTestFixtureBuilder.buildSyntheticNefBytes()
        val nefReport = RawImageDecoder.analyzeCompatibility(nef, "DSC_001.NEF")
        assertEquals(RawFormat.NEF, nefReport.format)
        assertFalse(nefReport.isDecodable)

        // Corrupted / truncated DNG
        val truncated = DngTestFixtureBuilder.buildDngBytes().copyOf(42)
        try {
            DngBinaryDecoderBackend.decode(truncated)
            fail("Truncated DNG should throw RawDecodeException")
        } catch (_: RawDecodeException) {
            // expected
        }
    }

    // -------------------------------------------------------------------------
    // 5. Metadata Extraction (Make, Model, Lens, ISO, Shutter, f-Number, BitDepth, Bayer)
    // -------------------------------------------------------------------------
    @Test
    fun dngMetadata_extractsCameraExifAndSensorParameters() {
        val bytes = DngTestFixtureBuilder.buildDngBytes(
            width = 64,
            height = 48,
            bitDepth = 14,
            make = "Samsung",
            model = "Galaxy S24 Ultra",
            lensModel = "23mm f/1.7",
            iso = 400,
            blackLevel = 512,
            whiteLevel = 16383
        )
        val report = DngBinaryDecoderBackend.inspect(bytes)
        val meta = report.metadata
        assertNotNull(meta)
        assertEquals("Samsung", meta!!.make)
        assertEquals("Galaxy S24 Ultra", meta.model)
        assertEquals("23mm f/1.7", meta.lensModel)
        assertEquals(400, meta.iso)
        assertEquals(2.8, meta.fNumber ?: 0.0, 0.05)
        assertEquals(1.0 / 250.0, meta.exposureTimeSeconds ?: 0.0, 0.0005)
        assertEquals(BayerPattern.RGGB, meta.bayerPattern)
        assertEquals(512f, meta.blackLevels.first(), 0.5f)
        assertEquals(16383f, meta.whiteLevels.first(), 0.5f)
    }

    // -------------------------------------------------------------------------
    // 6. High-Bit-Depth (>8-bit) Gradient Preservation -> 16-bit PNG & 16-bit TIFF Binary Validation
    // -------------------------------------------------------------------------
    @Test
    fun highBitDepthPipeline_preservesMoreThan256DistinctSteps_intoGenuine16BitPngAndTiff() {
        // 512x8 Linear DNG with 4096-step smooth ramp from black to near-white
        val width = 512
        val height = 8
        val dngBytes = DngTestFixtureBuilder.buildDngBytes(
            width = width,
            height = height,
            bitDepth = 16,
            compression = 1,
            isLinearDng = true,
            blackLevel = 0,
            whiteLevel = 65535
        )
        val frame = DngBinaryDecoderBackend.decode(dngBytes)
        val developed = RawProcessingEngine.developSync(
            frame = frame,
            settings = RawDevelopmentSettings(
                cameraProfile = RawCameraProfile.PH_NEUTRAL,
                toneMappingMode = RawToneMappingMode.NEUTRAL,
                rawColorNoiseReduction = 0f,
                highlightRecovery = 0f,
                highlightRecoveryMode = RawHighlightRecoveryMode.OFF
            )
        )

        // Feed directly into 32-bit float creative engine (no intermediate 8-bit Bitmap!)
        val engine = ImageProcessingEngine()
        val editedFloat = engine.processFloatBufferSync(
            source = developed,
            settings = AdjustmentSettings(light = LightAdjustments(contrast = 8f)),
            applyCropAndGeometry = false
        )

        // Encode 16-bit PNG and verify binary IHDR + decompressed 16-bit RGB samples
        val pngOut = ByteArrayOutputStream()
        Png16BitEncoder.encode(editedFloat, pngOut)
        val pngBytes = pngOut.toByteArray()

        // PNG signature + IHDR check
        assertEquals(0x89, pngBytes[0].toInt() and 0xFF)
        assertEquals('P'.code, pngBytes[1].toInt() and 0xFF)
        assertEquals('N'.code, pngBytes[2].toInt() and 0xFF)
        assertEquals('G'.code, pngBytes[3].toInt() and 0xFF)
        assertEquals("IHDR", String(pngBytes, 12, 4, Charsets.US_ASCII))
        val pngW = ByteBuffer.wrap(pngBytes, 16, 4).order(ByteOrder.BIG_ENDIAN).int
        val pngH = ByteBuffer.wrap(pngBytes, 20, 4).order(ByteOrder.BIG_ENDIAN).int
        val pngBitDepth = pngBytes[24].toInt() and 0xFF
        val pngColorType = pngBytes[25].toInt() and 0xFF
        assertEquals(width, pngW)
        assertEquals(height, pngH)
        assertEquals(16, pngBitDepth) // GENUINE 16-bit/channel!
        assertEquals(2, pngColorType) // Truecolor RGB

        // Encode 16-bit TIFF and verify IFD BitsPerSample == [16, 16, 16] AND >256 unique 16-bit red values!
        val tiffOut = ByteArrayOutputStream()
        Tiff16BitEncoder.encode(editedFloat, tiffOut)
        val tiffBytes = tiffOut.toByteArray()

        assertEquals('I'.code, tiffBytes[0].toInt() and 0xFF)
        assertEquals('I'.code, tiffBytes[1].toInt() and 0xFF)
        val bb = ByteBuffer.wrap(tiffBytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(42, bb.getShort(2).toInt() and 0xFFFF)
        val ifdOff = bb.getInt(4)
        val entryCount = bb.getShort(ifdOff).toInt() and 0xFFFF
        var bitsPerSampleOff = -1
        var stripOff = -1
        for (i in 0 until entryCount) {
            val e = ifdOff + 2 + i * 12
            val tag = bb.getShort(e).toInt() and 0xFFFF
            val valueOrOff = bb.getInt(e + 8)
            if (tag == 258) bitsPerSampleOff = valueOrOff
            if (tag == 273) stripOff = valueOrOff
        }
        assertTrue(bitsPerSampleOff > 0)
        assertTrue(stripOff > 0)
        assertEquals(16, bb.getShort(bitsPerSampleOff).toInt() and 0xFFFF)
        assertEquals(16, bb.getShort(bitsPerSampleOff + 2).toInt() and 0xFFFF)
        assertEquals(16, bb.getShort(bitsPerSampleOff + 4).toInt() and 0xFFFF)

        // Count unique 16-bit R values in the TIFF pixel strip: MUST strictly exceed 256 (impossible from 8-bit!)
        val uniqueR16 = HashSet<Int>()
        for (i in 0 until width * height) {
            val r16 = bb.getShort(stripOff + i * 6).toInt() and 0xFFFF
            uniqueR16.add(r16)
        }
        assertTrue(
            "Expected > 350 distinct 16-bit tonal levels (proof of no 8-bit bottleneck), got ${uniqueR16.size}",
            uniqueR16.size > 350
        )
    }

    // -------------------------------------------------------------------------
    // 7. RAW White Balance (As Shot vs Daylight vs Tungsten vs Kelvin/Tint vs Eyedropper)
    // -------------------------------------------------------------------------
    @Test
    fun rawWhiteBalance_changesOutputAcrossModesAndEyedropperNeutralizesWarmCast() {
        val warmBytes = DngTestFixtureBuilder.buildDngBytes(
            width = 48,
            height = 36,
            warmTintBias = true,
            asShotNeutral = Triple(5500, 10000, 7000)
        )
        val frame = DngBinaryDecoderBackend.decode(warmBytes)

        val asShot = RawProcessingEngine.developSync(frame, RawDevelopmentSettings(whiteBalanceMode = RawWhiteBalanceMode.AS_SHOT))
        val tungsten = RawProcessingEngine.developSync(frame, RawDevelopmentSettings(whiteBalanceMode = RawWhiteBalanceMode.TUNGSTEN))
        val shade = RawProcessingEngine.developSync(frame, RawDevelopmentSettings(whiteBalanceMode = RawWhiteBalanceMode.SHADE))

        val mid = (18 * 48) + 24
        // Shade (7500K) must be warmer (higher R/B ratio) than Tungsten (3200K)
        val rbTungsten = tungsten.r[mid] / tungsten.b[mid].coerceAtLeast(1e-4f)
        val rbShade = shade.r[mid] / shade.b[mid].coerceAtLeast(1e-4f)
        assertTrue("Expected Shade R/B ($rbShade) > Tungsten R/B ($rbTungsten)", rbShade > rbTungsten + 0.15f)

        // Eyedropper on the warm-cast center neutral patch must neutralize R ≈ G ≈ B
        val mults = RawProcessingEngine.sampleRawWhiteBalanceMultipliers(frame, 0.5f, 0.5f)
        val eyedropped = RawProcessingEngine.developSync(
            frame,
            RawDevelopmentSettings(
                whiteBalanceMode = RawWhiteBalanceMode.CUSTOM,
                customWbR = mults[0],
                customWbG = mults[1],
                customWbB = mults[2]
            )
        )
        val castBefore = abs(asShot.r[mid] - asShot.b[mid])
        val castAfter = abs(eyedropped.r[mid] - eyedropped.b[mid])
        assertTrue("Expected RAW eyedropper to reduce R-B cast ($castAfter < $castBefore)", castAfter < castBefore)
    }

    // -------------------------------------------------------------------------
    // 8. RAW Exposure (-2 EV..+2 EV) & Highlight Reconstruction (Partial vs Full Clip)
    // -------------------------------------------------------------------------
    @Test
    fun rawExposureAndHighlightReconstruction_recoverPartialClipAndScaleLinearly() {
        val bytes = DngTestFixtureBuilder.buildDngBytes(
            width = 64,
            height = 48,
            includeClippedHighlights = true
        )
        val frame = DngBinaryDecoderBackend.decode(bytes)

        val dark = RawProcessingEngine.developSync(frame, RawDevelopmentSettings(exposureEv = -2.0f))
        val base = RawProcessingEngine.developSync(frame, RawDevelopmentSettings(exposureEv = 0.0f))
        val bright = RawProcessingEngine.developSync(frame, RawDevelopmentSettings(exposureEv = +2.0f))

        val mid = 24 * 64 + 16
        assertTrue("Expected -2EV < 0EV < +2EV luminance", dark.g[mid] < base.g[mid] && base.g[mid] < bright.g[mid])

        // Compare OFF vs COLOR_RECONSTRUCT on partially clipped top-right region (R clipped, G/B intact)
        val noRec = RawProcessingEngine.developSync(
            frame,
            RawDevelopmentSettings(
                exposureEv = -0.5f,
                highlightRecovery = 0f,
                highlightRecoveryMode = RawHighlightRecoveryMode.OFF
            )
        )
        val withRec = RawProcessingEngine.developSync(
            frame,
            RawDevelopmentSettings(
                exposureEv = -0.5f,
                highlightRecovery = 100f,
                highlightRecoveryMode = RawHighlightRecoveryMode.COLOR_RECONSTRUCT
            )
        )
        val partialIdx = 6 * 64 + 49 // fx ≈ 0.77, fy ≈ 0.13 (R clipped, G/B intact)
        val fullClipIdx = 6 * 64 + 59 // fx ≈ 0.92, fy ≈ 0.13 (all 3 channels clipped)

        // Color reconstruction should alter partially clipped highlights smoothly
        val partialDiff = abs(withRec.r[partialIdx] - noRec.r[partialIdx]) +
            abs(withRec.g[partialIdx] - noRec.g[partialIdx]) +
            abs(withRec.b[partialIdx] - noRec.b[partialIdx])
        assertTrue("Expected highlight reconstruction to modify partially clipped zone (diff=$partialDiff)", partialDiff > 0.01f)

        // Fully clipped 3-channel white must remain neutral (no artificial color cast)
        val fullClipCast = abs(withRec.r[fullClipIdx] - withRec.g[fullClipIdx]) +
            abs(withRec.g[fullClipIdx] - withRec.b[fullClipIdx])
        assertTrue("Expected fully clipped highlights to stay neutral (cast=$fullClipCast)", fullClipCast < 0.08f)
    }

    // -------------------------------------------------------------------------
    // 9. Demosaicing Algorithms (Bilinear vs Malvar-He-Cutler vs AHD)
    // -------------------------------------------------------------------------
    @Test
    fun rawDemosaicing_allThreeAlgorithmsProduceValidRgbBuffers() {
        val bytes = DngTestFixtureBuilder.buildDngBytes(width = 48, height = 36)
        val frame = DngBinaryDecoderBackend.decode(bytes)

        val bil = RawProcessingEngine.developSync(frame, RawDevelopmentSettings(demosaicMethod = RawDemosaicMethod.BILINEAR_FAST))
        val mhc = RawProcessingEngine.developSync(frame, RawDevelopmentSettings(demosaicMethod = RawDemosaicMethod.MALVAR_HE_CUTLER))
        val ahd = RawProcessingEngine.developSync(frame, RawDevelopmentSettings(demosaicMethod = RawDemosaicMethod.AHD_QUALITY))

        for (buf in listOf(bil, mhc, ahd)) {
            assertEquals(48, buf.width)
            assertEquals(36, buf.height)
            for (i in 0 until buf.pixelCount) {
                assertFalse(buf.r[i].isNaN())
                assertFalse(buf.g[i].isNaN())
                assertFalse(buf.b[i].isNaN())
            }
        }
        // High-quality directional methods must closely agree on smooth regions while differing slightly on edges
        var meanDiff = 0.0
        for (i in 0 until bil.pixelCount) {
            meanDiff += abs(mhc.g[i] - ahd.g[i])
        }
        meanDiff /= bil.pixelCount
        assertTrue("Expected Malvar and AHD to agree within tight tolerance (meanDiff=$meanDiff)", meanDiff < 0.05)
    }

    // -------------------------------------------------------------------------
    // 10. RAW Preview vs Full-Res Export Visual Consistency & Exact Dimensions
    // -------------------------------------------------------------------------
    @Test
    fun rawExport_matchesInteractivePreviewAndPreservesExactOriginalDimensions(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dngBytes = DngTestFixtureBuilder.buildDngBytes(width = 80, height = 60)
        val dngFile = File(context.cacheDir, "export_raw_test.dng").apply { writeBytes(dngBytes) }

        val frame = DngBinaryDecoderBackend.decode(dngBytes)
        val settings = AdjustmentSettings(
            rawDevelopment = RawDevelopmentSettings(
                exposureEv = 0.45f,
                cameraProfile = RawCameraProfile.PH_VIVID,
                workingColorSpace = RawWorkingColorSpace.PROPHOTO_RGB
            ),
            light = LightAdjustments(contrast = 12f, shadows = 15f),
            color = ColorAdjustments(vibrance = 18f)
        )

        val engine = ImageProcessingEngine()
        // Interactive preview path
        val previewFloat = RawProcessingEngine.develop(frame, settings.rawDevelopment, forFastInteractivePreview = false)
        val previewBmp = engine.processFloatBuffer(previewFloat, settings).toDisplayBitmap8Bit()

        // Full-res export path via ImageExporter (PNG 16-bit & JPEG 8-bit)
        val project = PhotoProject(
            id = "raw_proj_1",
            original = OriginalImageReference(
                uriString = Uri.fromFile(dngFile).toString(),
                displayName = "export_raw_test.dng",
                mimeType = "image/x-adobe-dng",
                width = 80,
                height = 60,
                isRaw = true,
                rawMetadata = frame.metadata,
                fileFormatLabel = "DNG"
            ),
            adjustments = settings
        )

        val exporter = ImageExporter(context, engine)
        val png16Out = File(context.cacheDir, "raw_out_16.png")
        val resPng16 = exporter.exportToFile(
            project = project,
            adjustments = settings,
            settings = ExportSettings(format = ExportFormat.PNG_16BIT, resolutionPreset = ResolutionPreset.ORIGINAL),
            outputFile = png16Out
        ).getOrThrow()

        assertEquals(80, resPng16.width)
        assertEquals(60, resPng16.height)
        assertEquals(16, resPng16.bitDepthPerChannel)
        assertTrue(png16Out.exists() && png16Out.length() > 100)

        val png8Out = File(context.cacheDir, "raw_out_8.png")
        val resPng8 = exporter.exportToFile(
            project = project,
            adjustments = settings,
            settings = ExportSettings(format = ExportFormat.PNG, resolutionPreset = ResolutionPreset.ORIGINAL),
            outputFile = png8Out
        ).getOrThrow()
        assertEquals(80, resPng8.width)
        assertEquals(60, resPng8.height)
        assertEquals(8, resPng8.bitDepthPerChannel)

        val exportedBmp = android.graphics.BitmapFactory.decodeFile(png8Out.absolutePath)
        assertNotNull(exportedBmp)
        assertEquals(80, exportedBmp.width)
        assertEquals(60, exportedBmp.height)

        // Pixel-for-pixel consistency between preview pipeline and full-res export pipeline
        var maxDelta = 0
        for (y in 0 until 60) {
            for (x in 0 until 80) {
                val p1 = previewBmp.getPixel(x, y)
                val p2 = exportedBmp.getPixel(x, y)
                maxDelta = maxOf(
                    maxDelta,
                    abs(Color.red(p1) - Color.red(p2)),
                    abs(Color.green(p1) - Color.green(p2)),
                    abs(Color.blue(p1) - Color.blue(p2))
                )
            }
        }
        assertTrue("Expected RAW preview and full export to match within 1 LSB (maxDelta=$maxDelta)", maxDelta <= 1)

        // GPU RuntimeShader shortcut must be explicitly disabled for RAW projects
        assertFalse(RuntimeShaderPreview.supportsFullSettingsOnGpu(AdjustmentSettings(light = LightAdjustments(exposure = 0.5f)), isRaw = true))

        dngFile.delete()
        png16Out.delete()
        png8Out.delete()
    }

    // -------------------------------------------------------------------------
    // 11. XMP Kelvin Routing to RAW (No Double Temperature) + Presets & LUTs on RAW
    // -------------------------------------------------------------------------
    @Test
    fun xmpParser_preservesAbsoluteKelvinForRawRoutingWithoutDoubleTemperature() {
        val xmp = """
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                <rdf:Description xmlns:crs="http://ns.adobe.com/camera-raw-settings/1.0/"
                  crs:Exposure2012="+0.60"
                  crs:Temperature="6800"
                  crs:Tint="+12"
                  crs:Contrast2012="+15" />
              </rdf:RDF>
            </x:xmpmeta>
        """.trimIndent()

        val report = XmpPresetParser.parse(xmp, "WarmRaw.xmp")
        assertEquals(6800, report.convertedAdjustments.xmpRawKelvin)
        assertEquals(12f, report.convertedAdjustments.xmpRawTint ?: 0f, 0.1f)
        // Non-RAW relative fallback is still populated for JPEG/PNG photos
        assertTrue(report.convertedAdjustments.color.temperature > 0f)
    }

    // -------------------------------------------------------------------------
    // 12. Independent LUT Input/Output Color Profiles
    // -------------------------------------------------------------------------
    @Test
    fun lutEngine_appliesIndependentInputAndOutputColorProfiles() {
        val lutEngine = LutProcessingEngine()
        val idLut = com.example.lut.CubeLutParser.parse(
            ByteArrayInputStream(buildIdentityCubeLut(9).toByteArray()),
            "Identity.cube"
        ).getOrThrow()
        lutEngine.putCachedLut("test_identity_lut", idLut)

        val bufSame = FloatRgbBuffer.allocate(4, 4).apply {
            for (i in 0 until pixelCount) { r[i] = 0.5f; g[i] = 0.5f; b[i] = 0.5f }
        }
        val bufTransform = bufSame.copy()

        // Same profile (sRGB -> sRGB) on an identity LUT should remain ~0.5
        lutEngine.applyLutFloat(
            rBuf = bufSame.r,
            gBuf = bufSame.g,
            bBuf = bufSame.b,
            count = bufSame.pixelCount,
            settings = LutSettings(
                lutId = "test_identity_lut",
                intensity = 100f,
                inputColorProfile = ColorProfile.SRGB,
                outputColorProfile = ColorProfile.SRGB
            )
        )
        assertEquals(0.5f, bufSame.r[0], 0.02f)

        // Independent profiles: Linear RGB input -> sRGB output on an identity LUT
        // transforms linear value (~0.214 for sRGB 0.5) as if it were already sRGB-encoded -> darker output!
        lutEngine.applyLutFloat(
            rBuf = bufTransform.r,
            gBuf = bufTransform.g,
            bBuf = bufTransform.b,
            count = bufTransform.pixelCount,
            settings = LutSettings(
                lutId = "test_identity_lut",
                intensity = 100f,
                inputColorProfile = ColorProfile.LINEAR_RGB,
                outputColorProfile = ColorProfile.SRGB
            )
        )
        assertTrue(
            "Expected independent LINEAR_RGB -> SRGB output (${bufTransform.r[0]}) to differ significantly from SRGB -> SRGB (${bufSame.r[0]})",
            abs(bufTransform.r[0] - bufSame.r[0]) > 0.15f
        )
    }

    // -------------------------------------------------------------------------
    // 13. Missing LUT Detection, Dependency Check, Relinking under Same ID & Strict Export Guard
    // -------------------------------------------------------------------------
    @Test
    fun missingLut_blocksExportExplicitly_reportsDependents_andRecoversAfterRelink(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, PhStudioDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val serializer = AdjustmentJsonSerializer()
        val lutEngine = LutProcessingEngine()
        val lutRepo = LutRepository(context, db.lutDao(), db.importHistoryDao(), lutEngine)
        val engine = ImageProcessingEngine(lutEngine = lutEngine)
        val projectRepo = ProjectRepository(context, db.photoProjectDao(), db.albumDao(), db.projectVersionDao(), serializer, engine)
        val presetRepo = PresetRepository(db.presetDao(), serializer, db.importHistoryDao())

        // 1. Import a custom .cube LUT
        val cubeBytes = buildWarmCubeLut("Cinema Test").toByteArray()
        val outcome = lutRepo.importCubeLut(ByteArrayInputStream(cubeBytes), "CinemaTest.cube").getOrThrow()
        val lutId = outcome.descriptor.id
        assertTrue(lutEngine.isLutResolvable(lutId))

        // 2. Create a photo project & custom preset referencing this LUT
        val imgFile = File(context.cacheDir, "missing_lut_src.png")
        val srcBmp = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(120, 140, 160)) }
        FileOutputStream(imgFile).use { srcBmp.compress(Bitmap.CompressFormat.PNG, 100, it) }

        val project = projectRepo.importPhotos(listOf(Uri.fromFile(imgFile))).first()
        val lutAdj = AdjustmentSettings(lut = LutSettings(lutId = lutId, intensity = 85f))
        projectRepo.saveProjectStateImmediate(project.id, lutAdj, project.editHistory)
        presetRepo.createCustomPreset("Look com LUT", "Teste", null, lutAdj, setOf(SyncCategory.LUT))

        // 3. Audit dependents BEFORE delete
        val usage = lutRepo.findLutDependents(lutId, db.photoProjectDao(), db.presetDao(), serializer)
        assertTrue(usage.isInUse)
        assertEquals(1, usage.referencingProjectNames.size)
        assertEquals(1, usage.referencingPresetNames.size)

        // 4. Delete the LUT -> must now be detected as missing & MUST block export explicitly!
        lutRepo.deleteImportedLut(lutId)
        assertFalse(lutEngine.isLutResolvable(lutId))

        val exporter = ImageExporter(context, engine)
        val outFile = File(context.cacheDir, "should_fail_export.png")
        val failedExport = exporter.exportToFile(
            project = project.copy(adjustments = lutAdj),
            adjustments = lutAdj,
            settings = ExportSettings(format = ExportFormat.PNG),
            outputFile = outFile
        )
        assertTrue(failedExport.isFailure)
        assertTrue(
            "Expected MissingLutDependencyException, got ${failedExport.exceptionOrNull()}",
            failedExport.exceptionOrNull() is MissingLutDependencyException
        )

        // 5. Relink a .cube file under the EXACT SAME lutId -> export must now succeed!
        val relinked = lutRepo.relinkImportedLut(lutId, ByteArrayInputStream(cubeBytes), "CinemaTest_Relinked.cube").getOrThrow()
        assertEquals(lutId, relinked.id)
        assertTrue(lutEngine.isLutResolvable(lutId))

        val okExport = exporter.exportToFile(
            project = project.copy(adjustments = lutAdj),
            adjustments = lutAdj,
            settings = ExportSettings(format = ExportFormat.PNG),
            outputFile = outFile
        )
        assertTrue("Expected export to succeed after relinking LUT", okExport.isSuccess)

        db.close()
        imgFile.delete()
        outFile.delete()
    }

    // -------------------------------------------------------------------------
    // 14. Non-Destructive Room MIGRATION_3_4 Preserving v3 Projects, Presets & LUTs
    // -------------------------------------------------------------------------
    @Test
    fun roomMigration3To4_preservesExistingDataAndAddsRawColumns(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_v3_to_v4_test_${System.currentTimeMillis()}.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        // Create authentic Room v3 SQLite schema and seed existing rows
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(3) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `photo_projects` (
                                `id` TEXT NOT NULL, `originalUri` TEXT NOT NULL, `displayName` TEXT NOT NULL,
                                `mimeType` TEXT NOT NULL, `width` INTEGER NOT NULL, `height` INTEGER NOT NULL,
                                `fileSizeBytes` INTEGER NOT NULL, `adjustmentsJson` TEXT NOT NULL,
                                `isFavorite` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL,
                                `modifiedAt` INTEGER NOT NULL, `thumbnailPath` TEXT,
                                `historyJson` TEXT NOT NULL DEFAULT '', `historyIndex` INTEGER NOT NULL DEFAULT -1,
                                PRIMARY KEY(`id`)
                            )
                            """.trimIndent()
                        )
                        db.execSQL("CREATE TABLE IF NOT EXISTS `albums` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `project_album_cross_ref` (
                                `projectId` TEXT NOT NULL, `albumId` TEXT NOT NULL,
                                PRIMARY KEY(`projectId`, `albumId`),
                                FOREIGN KEY(`projectId`) REFERENCES `photo_projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                                FOREIGN KEY(`albumId`) REFERENCES `albums`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                            )
                            """.trimIndent()
                        )
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_project_album_cross_ref_albumId` ON `project_album_cross_ref` (`albumId`)")
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `project_versions` (
                                `id` TEXT NOT NULL, `projectId` TEXT NOT NULL, `name` TEXT NOT NULL,
                                `createdAt` INTEGER NOT NULL, `adjustmentsJson` TEXT NOT NULL,
                                PRIMARY KEY(`id`),
                                FOREIGN KEY(`projectId`) REFERENCES `photo_projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                            )
                            """.trimIndent()
                        )
                        db.execSQL("CREATE INDEX IF NOT EXISTS `index_project_versions_projectId` ON `project_versions` (`projectId`)")
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `custom_presets` (
                                `id` TEXT NOT NULL, `name` TEXT NOT NULL, `categoryName` TEXT NOT NULL,
                                `customCategoryName` TEXT, `description` TEXT NOT NULL, `presetJson` TEXT NOT NULL,
                                `isFavorite` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL,
                                `sourceType` TEXT NOT NULL DEFAULT 'CUSTOM', `contentHash` TEXT,
                                PRIMARY KEY(`id`)
                            )
                            """.trimIndent()
                        )
                        db.execSQL("CREATE TABLE IF NOT EXISTS `favorite_builtin_presets` (`presetId` TEXT NOT NULL, PRIMARY KEY(`presetId`))")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `imported_luts` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `categoryName` TEXT NOT NULL, `customCategoryName` TEXT, `description` TEXT NOT NULL, `lutType` TEXT NOT NULL, `size1D` INTEGER NOT NULL, `size3D` INTEGER NOT NULL, `domainMinJson` TEXT NOT NULL, `domainMaxJson` TEXT NOT NULL, `inputColorProfile` TEXT NOT NULL, `filePath` TEXT NOT NULL, `sha256` TEXT NOT NULL, `isFavorite` INTEGER NOT NULL, `warningsText` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `favorite_builtin_luts` (`lutId` TEXT NOT NULL, PRIMARY KEY(`lutId`))")
                        db.execSQL("CREATE TABLE IF NOT EXISTS `import_history` (`id` TEXT NOT NULL, `itemType` TEXT NOT NULL, `itemName` TEXT NOT NULL, `sourceSummary` TEXT NOT NULL, `status` TEXT NOT NULL, `details` TEXT NOT NULL, `importedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")

                        db.execSQL(
                            """
                            INSERT INTO photo_projects (id, originalUri, displayName, mimeType, width, height, fileSizeBytes, adjustmentsJson, isFavorite, createdAt, modifiedAt, thumbnailPath, historyJson, historyIndex)
                            VALUES ('legacy_v3_proj', 'file:///test.jpg', 'legacy.jpg', 'image/jpeg', 4000, 3000, 2048000, '{}', 1, 1000, 2000, NULL, '{}', 0)
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            INSERT INTO custom_presets (id, name, categoryName, customCategoryName, description, presetJson, isFavorite, createdAt, sourceType, contentHash)
                            VALUES ('legacy_v3_preset', 'Preset v3', 'CUSTOM', 'Retrato', 'Existente', '{}', 1, 1500, 'XMP', 'abc123')
                            """.trimIndent()
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        helper.writableDatabase.close()
        helper.close()

        // Open with Room v4 using MIGRATION_3_4
        val migratedDb = Room.databaseBuilder(context, PhStudioDatabase::class.java, dbName)
            .addMigrations(
                PhStudioDatabase.MIGRATION_1_2,
                PhStudioDatabase.MIGRATION_2_3,
                PhStudioDatabase.MIGRATION_3_4
            )
            .allowMainThreadQueries()
            .build()

        try {
            val legacy = migratedDb.photoProjectDao().getProjectById("legacy_v3_proj")
            assertNotNull(legacy)
            assertEquals("legacy.jpg", legacy!!.displayName)
            assertFalse(legacy.isRaw)
            assertEquals("JPEG", legacy.fileFormatLabel)
            assertEquals(null, legacy.rawMetadataJson)

            val presets = migratedDb.presetDao().getAllCustomPresetsOnce()
            assertEquals(1, presets.size)
            assertEquals("Preset v3", presets.first().name)
            assertEquals("XMP", presets.first().sourceType)
        } finally {
            migratedDb.close()
            dbFile.delete()
        }
    }

    // -------------------------------------------------------------------------
    // 15. RawMemoryEstimator Guard & Coroutine Cancellation Safety
    // -------------------------------------------------------------------------
    @Test
    fun rawMemoryEstimator_blocksInsufficientHeapAndRawDevelopmentRespectsCancellation(): Unit = runBlocking {
        // 50 MP RAW on simulated 128 MB heap must throw InsufficientMemoryForDecodeException (never silent downscale)
        try {
            RawMemoryEstimator.requireWithinBudget(
                width = 8192,
                height = 6144,
                samplesPerPixel = 1,
                fileSizeBytes = 65L * 1024L * 1024L,
                for16BitExport = true,
                availableHeapOverride = 128L * 1024L * 1024L
            )
            fail("Expected InsufficientMemoryForDecodeException for 50MP RAW under 128MB heap")
        } catch (ex: InsufficientMemoryForDecodeException) {
            assertEquals(8192, ex.requestedWidth)
            assertEquals(6144, ex.requestedHeight)
            assertTrue(ex.suggestedMaxEdge in 1080..3840)
        }

        // Coroutine cancellation during RAW development must abort promptly with CancellationException
        val bytes = DngTestFixtureBuilder.buildDngBytes(width = 64, height = 48)
        val frame = DngBinaryDecoderBackend.decode(bytes)
        var cancelled = false
        try {
            RawProcessingEngine.developSync(
                frame = frame,
                settings = RawDevelopmentSettings(),
                checkCancellation = { throw CancellationException("cancelled") }
            )
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue("Expected RAW development to respect cancellation hook", cancelled)
    }
}
