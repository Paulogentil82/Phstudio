package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.data.serialization.AdjustmentJsonSerializer
import com.example.domain.model.AdjustmentSettings
import com.example.domain.model.CropSettings
import com.example.domain.model.ExportFormat
import com.example.domain.model.ExportSettings
import com.example.domain.model.GainMapMetadata
import com.example.domain.model.GamutMappingIntent
import com.example.domain.model.HdrColorSpace
import com.example.domain.model.HdrDevelopmentSettings
import com.example.domain.model.HdrExposureMergeSettings
import com.example.domain.model.HdrLutPolicy
import com.example.domain.model.HdrPreviewMode
import com.example.domain.model.HdrProcessingMode
import com.example.domain.model.HdrTransferFunction
import com.example.domain.model.LightAdjustments
import com.example.domain.model.LutSettings
import com.example.domain.model.MaskLayer
import com.example.domain.model.MaskSettings
import com.example.domain.model.MaskType
import com.example.domain.model.OpticalCorrectionSettings
import com.example.domain.model.OpticalDistortionModel
import com.example.domain.model.OpticalDistortionSettings
import com.example.domain.model.OpticalResamplingQuality
import com.example.domain.model.OriginalImageReference
import com.example.domain.model.PhotoProject
import com.example.domain.model.ResolutionPreset
import com.example.domain.model.SoftProofingSettings
import com.example.domain.model.ToneMappingAlgorithm
import com.example.export.ImageExporter
import com.example.export.Png16BitEncoder
import com.example.export.Tiff16BitEncoder
import com.example.hdr.ColorManagementEngine
import com.example.hdr.GainMapProcessor
import com.example.hdr.GamutMappingEngine
import com.example.hdr.HdrAssetStore
import com.example.hdr.HdrDisplayCapabilities
import com.example.hdr.HdrExposureMergeEngine
import com.example.hdr.HdrHistogramProcessor
import com.example.hdr.HdrImageBuffer
import com.example.hdr.HdrMemoryEstimator
import com.example.hdr.HdrProcessingEngine
import com.example.hdr.HdrToneMappingEngine
import com.example.hdr.HdrToneMappingParams
import com.example.hdr.IccProfileManager
import com.example.hdr.SoftProofingEngine
import com.example.hdr.UltraHdrCodec
import com.example.hdr.UnsupportedIccProfileException
import com.example.imageprocessing.ImageProcessingEngine
import com.example.optics.LensProfileRepository
import com.example.optics.OpticalCorrectionEngine
import com.example.raw.DngBinaryDecoderBackend
import com.example.raw.FloatRgbBuffer
import com.example.raw.RawDevelopmentSettings
import com.example.raw.RawProcessingEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhStudio17Test {

    private fun appContext(): Context = ApplicationProvider.getApplicationContext()

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun buildSyntheticHdrBuffer(w: Int = 96, h: Int = 64, peakLinear: Float = 4.0f): HdrImageBuffer {
        val buf = HdrImageBuffer.allocate(w, h, HdrColorSpace.LINEAR_SRGB)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                val u = x.toFloat() / (w - 1).coerceAtLeast(1)
                val v = y.toFloat() / (h - 1).coerceAtLeast(1)
                // Smooth SDR background + bright specular HDR highlight sun (>1.0 up to peakLinear)
                val dx = u - 0.72f
                val dy = v - 0.30f
                val d2 = dx * dx + dy * dy
                val sun = if (d2 < 0.04f) peakLinear * (1f - d2 / 0.04f) else 0f
                buf.r[i] = 0.06f + 0.60f * u + sun * 1.00f
                buf.g[i] = 0.05f + 0.45f * v + sun * 0.92f
                buf.b[i] = 0.08f + 0.50f * (1f - u) + sun * 0.75f
            }
        }
        return buf
    }

    // -------------------------------------------------------------------------
    // 1. Version 1.7 Metadata, Identity Preservation & v1.6 Lens Provenance Audit
    // -------------------------------------------------------------------------
    @Test
    fun appVersion_is1_9_withVersionCode10_andHonestLensProvenance() {
        assertEquals("1.9", BuildConfig.VERSION_NAME)
        assertEquals(10, BuildConfig.VERSION_CODE)
        assertEquals("com.aistudio.phstudio.kxrvmq", BuildConfig.APPLICATION_ID)

        val lensRepo = LensProfileRepository(appContext())
        val builtIn = lensRepo.allProfiles.value.filter { it.isBuiltIn }
        assertTrue("Built-in reference profiles must load", builtIn.isNotEmpty())
        assertTrue(
            "Built-in reference profiles must transparently report isApproximateCalibration = true",
            builtIn.all { it.isApproximateCalibration }
        )
        assertTrue(
            "Attribution must state reference/approximate status honestly",
            builtIn.all { it.sourceAttribution.contains("referência", ignoreCase = true) }
        )
    }

    // -------------------------------------------------------------------------
    // 2. Color Science: Wide-Gamut Matrices, Bradford Adaptation, CIEDE2000, PQ & HLG
    // -------------------------------------------------------------------------
    @Test
    fun colorScience_allColorSpaces_roundTripPrecision_andPqHlgReferenceChecks() {
        val pairs = listOf(
            HdrColorSpace.SRGB to HdrColorSpace.DISPLAY_P3,
            HdrColorSpace.SRGB to HdrColorSpace.ADOBE_RGB,
            HdrColorSpace.SRGB to HdrColorSpace.PROPHOTO_RGB,
            HdrColorSpace.DISPLAY_P3 to HdrColorSpace.PROPHOTO_RGB,
            HdrColorSpace.DISPLAY_P3 to HdrColorSpace.REC_2020,
            HdrColorSpace.PROPHOTO_RGB to HdrColorSpace.REC_2020,
            HdrColorSpace.REC_709 to HdrColorSpace.ADOBE_RGB
        )
        for ((a, b) in pairs) {
            val report = HdrQualityMetrics.measureColorSpaceRoundTrip(a, b)
            assertTrue(
                "Round-trip ${a.name}<->${b.name} RGB error ${report.maxRgbError} exceeded 1e-5",
                report.maxRgbError < 1e-5
            )
            assertTrue(
                "Round-trip ${a.name}<->${b.name} max Delta E 2000 ${report.maxDeltaE2000} exceeded 1e-3",
                report.maxDeltaE2000 < 1e-3
            )
        }

        // SMPTE ST 2084 PQ reference checks (1.0 scene linear == 203 nits BT.2408 diffuse white)
        assertEquals(0.0, ColorManagementEngine.linearRelativeToPq(0.0), 1e-6)
        assertEquals(0.5081, ColorManagementEngine.linearRelativeToPq(100.0 / 203.0), 0.002)
        assertEquals(0.5807, ColorManagementEngine.linearRelativeToPq(1.0), 0.002)
        assertEquals(0.7518, ColorManagementEngine.linearRelativeToPq(1000.0 / 203.0), 0.002)
        assertEquals(1.0, ColorManagementEngine.linearRelativeToPq(10000.0 / 203.0), 0.001)
        for (lin in doubleArrayOf(0.0, 0.18, 1.0, 4.0, 20.0)) {
            val pq = ColorManagementEngine.linearRelativeToPq(lin)
            val back = ColorManagementEngine.pqToLinearRelative(pq)
            assertEquals("PQ round-trip at $lin", lin, back, max(1e-4, lin * 1e-4))
        }

        // ITU-R BT.2100 HLG OETF / Inverse OETF reference checks
        assertEquals(0.0, ColorManagementEngine.hlgOetfNormalized(0.0), 1e-6)
        assertEquals(0.5, ColorManagementEngine.hlgOetfNormalized(1.0 / 12.0), 1e-4)
        assertEquals(1.0, ColorManagementEngine.hlgOetfNormalized(1.0), 1e-4)
        for (e in doubleArrayOf(0.0, 0.05, 1.0 / 12.0, 0.35, 0.95)) {
            val hlg = ColorManagementEngine.hlgOetfNormalized(e)
            val back = ColorManagementEngine.hlgInverseOetfNormalized(hlg)
            assertEquals("HLG round-trip at $e", e, back, 1e-4)
        }

        // CIEDE2000 sanity: identical = 0, distinct > 40
        val labWhite = ColorManagementEngine.xyzD65ToLab(0.95047, 1.0, 1.08883)
        assertEquals(0.0, ColorManagementEngine.deltaE2000(labWhite, labWhite), 1e-9)
        val labRed = ColorManagementEngine.linearRgbToLab(0.8, 0.1, 0.1, HdrColorSpace.SRGB)
        assertTrue("Red vs white Delta E 2000 must be large", ColorManagementEngine.deltaE2000(labWhite, labRed) > 40.0)
    }

    // -------------------------------------------------------------------------
    // 3. ICC v2/v4 Generation, Parsing, Security Hardening & Embedding (JPEG/PNG-16/TIFF-16)
    // -------------------------------------------------------------------------
    @Test
    fun iccProfiles_generateParseValidate_rejectInvalid_andEmbedInAllFormats() {
        val spaces = listOf(
            HdrColorSpace.SRGB,
            HdrColorSpace.DISPLAY_P3,
            HdrColorSpace.ADOBE_RGB,
            HdrColorSpace.PROPHOTO_RGB,
            HdrColorSpace.REC_2020
        )
        for (space in spaces) {
            val icc = IccProfileManager.generateIccProfile(space)
            val parsed = IccProfileManager.parseAndValidate(icc)
            assertEquals("Parsed ICC should identify ${space.name}", space, parsed.inferredSpace)
            assertTrue("ICC header size must match byte array", icc.size >= 300)
        }

        // Security & malformed ICC rejection
        var rejectedCorrupt = false
        try {
            IccProfileManager.parseAndValidate(ByteArray(32) { 0x42 })
        } catch (_: UnsupportedIccProfileException) {
            rejectedCorrupt = true
        }
        assertTrue("Short/corrupt ICC must be rejected", rejectedCorrupt)

        var rejectedOversize = false
        try {
            IccProfileManager.parseAndValidate(ByteArray(IccProfileManager.MAX_ICC_SIZE_BYTES + 16))
        } catch (_: UnsupportedIccProfileException) {
            rejectedOversize = true
        }
        assertTrue("Oversize ICC >2MB must be rejected", rejectedOversize)

        // Build CMYK header with valid acsp signature to verify explicit non-RGB rejection
        val cmykFake = IccProfileManager.generateIccProfile(HdrColorSpace.SRGB).copyOf()
        cmykFake[16] = 'C'.code.toByte(); cmykFake[17] = 'M'.code.toByte()
        cmykFake[18] = 'Y'.code.toByte(); cmykFake[19] = 'K'.code.toByte()
        var rejectedCmyk = false
        try {
            IccProfileManager.parseAndValidate(cmykFake)
        } catch (_: UnsupportedIccProfileException) {
            rejectedCmyk = true
        }
        assertTrue("CMYK ICC must be rejected explicitly", rejectedCmyk)

        // Verify JPEG APP2 ICC embedding & extraction
        val p3Icc = IccProfileManager.generateIccProfile(HdrColorSpace.DISPLAY_P3)
        val bmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(200, 80, 40)) }
        val jpgStream = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 92, jpgStream)
        val embeddedJpg = IccProfileManager.embedIccInJpeg(jpgStream.toByteArray(), p3Icc)
        val extracted = IccProfileManager.extractIccFromJpeg(embeddedJpg)
        assertNotNull("Embedded JPEG APP2 ICC must extract cleanly", extracted)
        assertEquals(HdrColorSpace.DISPLAY_P3, IccProfileManager.parseAndValidate(extracted!!).inferredSpace)

        // Verify PNG-16 iCCP chunk & TIFF-16 tag 34675 ICC embedding
        val floatBuf = FloatRgbBuffer.allocate(16, 16, sourceBitDepth = 16).apply {
            for (i in 0 until pixelCount) { r[i] = 0.7f; g[i] = 0.3f; b[i] = 0.2f }
        }
        val pngOut = ByteArrayOutputStream()
        Png16BitEncoder.encode(floatBuf, pngOut, iccProfile = p3Icc, iccProfileName = "Display P3")
        val pngBytes = pngOut.toByteArray()
        assertEquals(16.toByte(), pngBytes[24])
        assertTrue("PNG-16 must contain iCCP chunk", String(pngBytes, Charsets.ISO_8859_1).contains("iCCP"))

        val tiffOut = ByteArrayOutputStream()
        Tiff16BitEncoder.encode(floatBuf, tiffOut, iccProfile = p3Icc)
        val tiffBytes = tiffOut.toByteArray()
        assertTrue(
            "TIFF-16 must embed PH Studio Android 1.7 software tag",
            String(tiffBytes, Charsets.ISO_8859_1).contains("PH Studio Android 1.7")
        )
        assertTrue("TIFF-16 size must include embedded ICC profile bytes", tiffBytes.size > 16 * 16 * 6 + p3Icc.size)
        bmp.recycle()
    }

    // -------------------------------------------------------------------------
    // 4. Gamut Mapping (All 4 Intents) & Soft Proofing Accuracy
    // -------------------------------------------------------------------------
    @Test
    fun gamutMapping_andSoftProofing_mapOutOfGamutCleanly_andPreserveInGamut() {
        // Pure Display P3 green is strongly out-of-gamut in sRGB
        val p3ToSrgb = ColorManagementEngine.buildConversionMatrixDouble(HdrColorSpace.DISPLAY_P3, HdrColorSpace.SRGB)
        val p3GreenInSrgb = ColorManagementEngine.applyMatrix3x3Double(0.0, 0.90, 0.0, p3ToSrgb)
        assertTrue(
            "Saturated Display P3 green must be detected as out-of-gamut in sRGB",
            GamutMappingEngine.isOutOfGamut(p3GreenInSrgb[0].toFloat(), p3GreenInSrgb[1].toFloat(), p3GreenInSrgb[2].toFloat())
        )

        val out = FloatArray(3)
        for (intent in GamutMappingIntent.entries) {
            val wasOog = GamutMappingEngine.mapLinearPixel(
                p3GreenInSrgb[0].toFloat(), p3GreenInSrgb[1].toFloat(), p3GreenInSrgb[2].toFloat(),
                HdrColorSpace.SRGB, intent, out, upperLimit = 1.0f
            )
            assertTrue("Intent ${intent.name} must flag OOG pixel", wasOog)
            assertTrue("Mapped R in [0..1]", out[0] in 0f..1f)
            assertTrue("Mapped G in [0..1]", out[1] in 0f..1f)
            assertTrue("Mapped B in [0..1]", out[2] in 0f..1f)
        }

        // Neutral mid-gray must remain in-gamut & unaffected
        val grayOut = FloatArray(3)
        val grayOog = GamutMappingEngine.mapLinearPixel(
            0.18f, 0.18f, 0.18f, HdrColorSpace.SRGB, GamutMappingIntent.HUE_PRESERVING_GAMUT, grayOut
        )
        assertFalse(grayOog)
        assertEquals(0.18f, grayOut[0], 1e-4f)
        assertEquals(0.18f, grayOut[1], 1e-4f)
        assertEquals(0.18f, grayOut[2], 1e-4f)

        // Soft proofing detects OOG pixels on a P3 buffer when targeting sRGB
        val p3Buf = HdrImageBuffer.allocate(32, 32, HdrColorSpace.DISPLAY_P3)
        for (i in 0 until p3Buf.pixelCount) {
            if (i < p3Buf.pixelCount / 2) {
                p3Buf.r[i] = 0.0f; p3Buf.g[i] = 0.92f; p3Buf.b[i] = 0.0f // OOG in sRGB
            } else {
                p3Buf.r[i] = 0.25f; p3Buf.g[i] = 0.25f; p3Buf.b[i] = 0.25f // In-gamut
            }
        }
        val proofSettings = SoftProofingSettings(
            enabled = true,
            targetColorSpace = HdrColorSpace.SRGB,
            renderingIntent = GamutMappingIntent.PERCEPTUAL_COMPRESSION,
            showGamutWarning = true
        )
        var oogCount = 0
        val outDisp = FloatArray(3)
        val scratchT = FloatArray(3)
        val scratchM = FloatArray(3)
        for (i in 0 until p3Buf.pixelCount) {
            if (SoftProofingEngine.proofLinearPixel(
                    p3Buf.r[i], p3Buf.g[i], p3Buf.b[i],
                    HdrColorSpace.DISPLAY_P3, HdrColorSpace.SRGB,
                    proofSettings, outDisp, scratchT, scratchM
                )
            ) {
                oogCount++
            }
        }
        val oogPct = (oogCount * 100f) / p3Buf.pixelCount
        assertTrue("Expected ~50% OOG pixels, got $oogPct%", oogPct in 45f..55f)
    }

    // -------------------------------------------------------------------------
    // 5. Tone Mapping Strict Monotonicity Across All 5 Operators
    // -------------------------------------------------------------------------
    @Test
    fun toneMapping_allFiveOperators_areStrictlyMonotonic_andBounded() {
        for (alg in ToneMappingAlgorithm.entries) {
            var prev = -1.0
            val samples = doubleArrayOf(0.0, 0.01, 0.05, 0.18, 0.5, 1.0, 1.5, 2.5, 4.0, 8.0, 16.0)
            for (y in samples) {
                val mapped = HdrToneMappingEngine.evalScalarCurve(
                    xInput = y,
                    algorithm = alg,
                    targetPeak = 1.0,
                    highlightCompression = 0.5,
                    whitePointInput = 4.0
                )
                assertTrue("${alg.name} output must be finite", mapped.isFinite())
                assertTrue("${alg.name} output must be in [0..1.001]", mapped in 0.0..1.001)
                assertTrue("${alg.name} must be monotonic at y=$y (prev=$prev, cur=$mapped)", mapped >= prev - 1e-6)
                prev = mapped
            }
        }

        // Local Adaptive on full buffer preserves smooth highlight ordering without NaN/Inf
        val hdr = buildSyntheticHdrBuffer(64, 48, peakLinear = 4.0f)
        val localMapped = HdrToneMappingEngine.applyToneMapping(
            source = hdr,
            params = HdrToneMappingParams(
                algorithm = ToneMappingAlgorithm.LOCAL_ADAPTIVE,
                localContrast = 0.35f,
                targetPeakLinear = 1.0f
            )
        )
        assertTrue("Tone mapped SDR peak must stay <= 1.001f", localMapped.maxChannelValue() <= 1.001f)
        assertTrue("Tone mapped SDR peak must remain visible (>0.5)", localMapped.maxChannelValue() > 0.5f)
    }

    // -------------------------------------------------------------------------
    // 6. Ultra HDR Binary Detection (Rejects Fake Names), Gain Map 1-ch/3-ch & Crop/Rotate Sync
    // -------------------------------------------------------------------------
    @Test
    fun ultraHdrCodec_strictBinaryVerification_gainMapReconstruction_andGeometryTransform() {
        // Ordinary JPEG named "fake_ultrahdr.jpg" MUST NOT be misidentified as Ultra HDR!
        val plainBmp = Bitmap.createBitmap(48, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(120, 140, 160)) }
        val plainStream = ByteArrayOutputStream()
        plainBmp.compress(Bitmap.CompressFormat.JPEG, 92, plainStream)
        val plainBytes = plainStream.toByteArray()
        val plainMeta = UltraHdrCodec.inspectJpegBytes(plainBytes)
        assertFalse("Ordinary JPEG must never be labeled Ultra HDR", plainMeta.isUltraHdr)
        assertFalse("Ordinary JPEG must have hasGainMap == false", plainMeta.hasGainMap)
        assertFalse("verifyUltraHdrBytes must reject ordinary JPEG", UltraHdrCodec.verifyUltraHdrBytes(plainBytes))
        plainBmp.recycle()

        // Invalid gain map metadata must be rejected cleanly
        val invalidMeta = GainMapMetadata(
            gainMapMinR = 2f, gainMapMinG = 2f, gainMapMinB = 2f,
            gainMapMaxR = 1f, gainMapMaxG = 1f, gainMapMaxB = 1f, // min > max!
            gammaR = 0f, gammaG = 0f, gammaB = 0f
        )
        assertFalse("Invalid gain map metadata must fail validation", invalidMeta.isValid())

        // 1-channel AND 3-channel gain map round-trip reconstruction accuracy (with smaller gain map dims)
        val hdrSrc = buildSyntheticHdrBuffer(96, 64, peakLinear = 4.0f)
        val sdrSrc = HdrToneMappingEngine.applyToneMapping(
            hdrSrc,
            HdrToneMappingParams(algorithm = ToneMappingAlgorithm.BT2390_EETF, targetPeakLinear = 1.0f)
        )

        for (multiCh in listOf(false, true)) {
            val gm = GainMapProcessor.generateGainMap(
                sdrLinear = sdrSrc,
                hdrLinear = hdrSrc,
                maxGainMapLongEdge = 48, // intentionally half-res gain map to test aligned bilinear sampling!
                multiChannel = multiCh
            )
            assertEquals(multiCh, gm.isMultiChannel)
            assertTrue("Generated gain map metadata must be valid", gm.metadata.isValid())
            assertTrue("Gain map max must reflect >1.0 HDR headroom stops", gm.metadata.maxHeadroomStops > 0.8f)

            val reconstructed = GainMapProcessor.reconstructHdr(sdrSrc, gm)
            assertTrue("Reconstructed HDR must preserve extended highlights > 2.0", reconstructed.maxChannelValue() > 2.0f)
            val err = HdrQualityMetrics.measureLinearBufferError(hdrSrc, reconstructed)
            assertTrue("Gain map (multiCh=$multiCh) RMSE ${err.rmse} should stay low (< 0.15)", err.rmse < 0.15)
        }

        // Encode genuine Ultra HDR JPEG with Display P3 ICC, verify binary structure, and decode back!
        val gm1 = GainMapProcessor.generateGainMap(sdrSrc, hdrSrc, maxGainMapLongEdge = 64, multiChannel = false)
        val sdrBmp = sdrSrc.toSdrBitmap(HdrColorSpace.DISPLAY_P3)
        val p3Icc = IccProfileManager.generateIccProfile(HdrColorSpace.DISPLAY_P3)
        val ultraBytes = UltraHdrCodec.encodeUltraHdrJpeg(sdrBmp, gm1, quality = 95, iccProfile = p3Icc)

        assertTrue("Encoded Ultra HDR must pass binary verification", UltraHdrCodec.verifyUltraHdrBytes(ultraBytes))
        val decoded = UltraHdrCodec.decodeUltraHdrJpeg(ultraBytes)
        assertNotNull("Encoded Ultra HDR must re-import cleanly", decoded)
        assertEquals(96, decoded!!.sdrBitmap.width)
        assertEquals(64, decoded.sdrBitmap.height)
        assertTrue(decoded.metadata.isUltraHdr)
        assertTrue(decoded.metadata.hasGainMap)
        assertEquals(HdrColorSpace.DISPLAY_P3, decoded.metadata.detectedColorSpace)

        // Gain map rotation & crop transformation preserves spatial alignment
        val rotated = GainMapProcessor.transformGainMap(
            gainMap = gm1,
            optical = OpticalCorrectionSettings(),
            geometry = com.example.domain.model.GeometrySettings(),
            crop = CropSettings(rotationDegrees = 90)
        )
        assertEquals(gm1.height, rotated.width)
        assertEquals(gm1.width, rotated.height)
        val cropped = GainMapProcessor.transformGainMap(
            gainMap = gm1,
            optical = OpticalCorrectionSettings(),
            geometry = com.example.domain.model.GeometrySettings(),
            crop = CropSettings(left = 0.25f, top = 0.25f, right = 0.75f, bottom = 0.75f)
        )
        assertTrue(cropped.width in (gm1.width / 2 - 2)..(gm1.width / 2 + 2))

        sdrBmp.recycle()
        decoded.sdrBitmap.recycle()
    }

    // -------------------------------------------------------------------------
    // 7. Full HDR Processing Pipeline: Extended Float Preservation, Fresh Gain Map, Legacy SDR Parity
    // -------------------------------------------------------------------------
    @Test
    fun hdrProcessingEngine_preservesExtendedHeadroom_regeneratesGainMap_andKeepsSdrParity() {
        val hdrSrc = buildSyntheticHdrBuffer(80, 60, peakLinear = 4.5f)
        val engine = ImageProcessingEngine()

        // 1. HDR mode with crop + optical distortion + exposure + LUT + Mask preserves >1.0 headroom & regenerates aligned gain map!
        val settings = AdjustmentSettings(
            light = LightAdjustments(contrast = 12f),
            lut = LutSettings(lutId = "lut_film_portra", intensity = 40f),
            masks = MaskSettings(
                layers = listOf(
                    MaskLayer(
                        id = "mask_hdr_radial",
                        name = "Radial HDR",
                        type = MaskType.RADIAL_GRADIENT,
                        adjustments = com.example.domain.model.LocalMaskAdjustments(exposure = 0.25f)
                    )
                )
            ),
            optical = OpticalCorrectionSettings(
                enabled = true,
                distortion = OpticalDistortionSettings(model = OpticalDistortionModel.BROWN_CONRADY, k1 = -0.06f, autoCrop = true)
            ),
            crop = CropSettings(left = 0.1f, top = 0.1f, right = 0.9f, bottom = 0.9f),
            hdr = HdrDevelopmentSettings(
                enabled = true,
                mode = HdrProcessingMode.HDR,
                workingColorSpace = HdrColorSpace.DISPLAY_P3,
                hdrExposureEv = 0.35f,
                toneMappingAlgorithm = ToneMappingAlgorithm.BT2390_EETF,
                lutPolicy = HdrLutPolicy.HDR_COMPATIBLE,
                maxLuminanceStops = 3.0f
            )
        )

        val res = HdrProcessingEngine.processSync(
            sourceLinear = hdrSrc,
            settings = settings,
            creativeEngine = engine,
            displaySpace = HdrColorSpace.DISPLAY_P3,
            regenerateGainMap = true
        )
        assertTrue("HDR output must preserve extended highlights > 1.5", res.hdrLinearBuffer.maxChannelValue() > 1.5f)
        assertTrue("SDR output must be cleanly tone-mapped <= 1.01", res.sdrLinearBuffer.maxChannelValue() <= 1.01f)
        assertNotNull("Fresh gain map must be generated", res.regeneratedGainMap)
        assertEquals("Crop must resize both HDR and SDR outputs identically", res.hdrLinearBuffer.width, res.sdrBitmap.width)
        assertEquals(res.hdrLinearBuffer.height, res.sdrBitmap.height)
        assertTrue("Extended HDR histogram must record peak stops > 0.5 EV", res.histogram.maxStopsAboveSdrWhite > 0.5f)

        // 2. HDR -> SDR mode flattens headroom cleanly to SDR [0..1]
        val toSdrRes = HdrProcessingEngine.processSync(
            sourceLinear = hdrSrc,
            settings = AdjustmentSettings(
                hdr = HdrDevelopmentSettings(enabled = true, mode = HdrProcessingMode.HDR_TO_SDR)
            ),
            creativeEngine = engine,
            regenerateGainMap = true
        )
        assertTrue("HDR->SDR output must stay <= 1.01", toSdrRes.hdrLinearBuffer.maxChannelValue() <= 1.01f)
        assertNull("HDR->SDR must not attach a gain map", toSdrRes.regeneratedGainMap)

        // 3. Neutral HDR settings MUST leave legacy SDR pipeline bit-for-bit identical!
        val legacyAdj = AdjustmentSettings(light = LightAdjustments(exposure = 0.3f, contrast = 15f))
        assertTrue(legacyAdj.hdr.isNeutral())
        val sdrTestBmp = res.sdrBitmap.copy(Bitmap.Config.ARGB_8888, false)
        val run1 = engine.processBitmapSync(sdrTestBmp, legacyAdj)
        val run2 = engine.processBitmapSync(sdrTestBmp, legacyAdj)
        val p1 = IntArray(run1.width * run1.height).also { run1.getPixels(it, 0, run1.width, 0, 0, run1.width, run1.height) }
        val p2 = IntArray(run2.width * run2.height).also { run2.getPixels(it, 0, run2.width, 0, 0, run2.width, run2.height) }
        assertTrue("Legacy SDR pipeline must remain bit-for-bit deterministic", p1.contentEquals(p2))

        res.sdrBitmap.recycle()
        toSdrRes.sdrBitmap.recycle()
        sdrTestBmp.recycle()
        run1.recycle()
        run2.recycle()
    }

    // -------------------------------------------------------------------------
    // 8. HDR Exposure Merging: EXIF EV, Alignment, Radiance Reconstruction, Deghosting & Rejection
    // -------------------------------------------------------------------------
    @Test
    fun hdrExposureMerge_alignsReconstructsDeghosts_andRejectsInvalidInputs() {
        // EXIF EV formula verification: f/2.8, 1/100s, ISO 100 vs f/2.8, 1/400s, ISO 100 == +2.0 EV difference
        val evBase = HdrExposureMergeEngine.computeAbsoluteEv(exposureTimeSec = 0.01, apertureF = 2.8, iso = 100)!!
        val evUnder = HdrExposureMergeEngine.computeAbsoluteEv(exposureTimeSec = 0.0025, apertureF = 2.8, iso = 100)!!
        assertEquals(2.0, (evUnder - evBase).toDouble(), 0.01)

        // Build ground-truth HDR linear scene (0.04..5.0) and simulate 3 shifted exposures (-2 EV, 0 EV, +2 EV)
        // plus a moving ghost object in the +2 EV bracket!
        val w = 72
        val h = 54
        val gt = buildSyntheticHdrBuffer(w, h, peakLinear = 5.0f)

        fun simulateBracket(evOffset: Float, shiftX: Int, shiftY: Int, addGhost: Boolean = false): HdrImageBuffer {
            val gain = 2.0.pow(evOffset.toDouble()).toFloat()
            val out = HdrImageBuffer.allocate(w, h, HdrColorSpace.LINEAR_SRGB)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val sx = (x - shiftX).coerceIn(0, w - 1)
                    val sy = (y - shiftY).coerceIn(0, h - 1)
                    val sIdx = sy * w + sx
                    val dIdx = y * w + x
                    var r = (gt.r[sIdx] * gain).coerceIn(0f, 1f)
                    var g = (gt.g[sIdx] * gain).coerceIn(0f, 1f)
                    var b = (gt.b[sIdx] * gain).coerceIn(0f, 1f)
                    if (addGhost && x in 10..20 && y in 30..40) {
                        r = 0.95f; g = 0.05f; b = 0.05f // localized moving red ghost
                    }
                    out.r[dIdx] = r; out.g[dIdx] = g; out.b[dIdx] = b
                }
            }
            return out
        }

        val bUnder = simulateBracket(-2.0f, shiftX = 2, shiftY = -1)
        val bMid = simulateBracket(0.0f, shiftX = 0, shiftY = 0)
        val bOver = simulateBracket(+2.0f, shiftX = -2, shiftY = 1, addGhost = true)

        val merged = HdrExposureMergeEngine.mergeLinearBracketsSync(
            brackets = listOf(bUnder, bMid, bOver),
            explicitRelativeEvs = listOf(-2.0f, 0.0f, +2.0f),
            settings = HdrExposureMergeSettings(autoAlign = true, enableDeghosting = true, deghostingSensitivity = 0.6f)
        )
        assertTrue("Merged HDR must recover true highlights > 2.5 linear", merged.mergedHdrBuffer.maxChannelValue() > 2.5f)
        assertTrue("Merged HDR headroom must exceed 1.2 EV", merged.peakHeadroomStops > 1.2f)
        val maxGhosted = merged.brackets.maxOfOrNull { it.ghostedPixelPercent } ?: 0f
        assertTrue("Deghosting must detect moving region (>0%)", maxGhosted > 0f)
        val maxShift = merged.brackets.maxOfOrNull { kotlin.math.hypot(it.shiftX.toFloat(), it.shiftY.toFloat()) } ?: 0f
        assertTrue("Auto-alignment must measure sub-5px shift, got $maxShift", maxShift in 0.5f..5.0f)
        merged.previewSdrBitmap.recycle()

        // Rejection tests: <2 brackets, zero EV spread, unrelated scenes
        var rejectedSingle = false
        try {
            HdrExposureMergeEngine.mergeLinearBracketsSync(listOf(bMid), listOf(0f))
        } catch (_: IllegalArgumentException) {
            rejectedSingle = true
        }
        assertTrue("Merge must reject <2 brackets", rejectedSingle)

        var rejectedZeroSpread = false
        try {
            HdrExposureMergeEngine.mergeLinearBracketsSync(listOf(bMid, bMid.copy()), listOf(0f, 0.05f))
        } catch (_: IllegalArgumentException) {
            rejectedZeroSpread = true
        }
        assertTrue("Merge must reject identical EV brackets", rejectedZeroSpread)

        // Unrelated inverted scene must fail NCC similarity check
        val unrelated = HdrImageBuffer.allocate(w, h, HdrColorSpace.LINEAR_SRGB).apply {
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val i = y * w + x
                    val checker = if (((x / 4) + (y / 4)) % 2 == 0) 0.9f else 0.05f
                    r[i] = 1f - gt.r[i].coerceIn(0f, 1f) * checker
                    g[i] = checker
                    b[i] = 1f - checker
                }
            }
        }
        var rejectedUnrelated = false
        try {
            HdrExposureMergeEngine.mergeLinearBracketsSync(listOf(bMid, unrelated), listOf(0f, -2.0f))
        } catch (_: IllegalArgumentException) {
            rejectedUnrelated = true
        }
        assertTrue("Merge must reject unrelated scenes", rejectedUnrelated)
    }

    // -------------------------------------------------------------------------
    // 9. End-to-End Export (Ultra HDR JPEG + Wide-Gamut PNG-16), Persistence, Original SHA-256 Integrity
    // -------------------------------------------------------------------------
    @Test
    fun endToEndExport_ultraHdrAndWideGamut_persistence_andOriginalIntegrity(): Unit = runBlocking {
        val ctx = appContext()
        val serializer = AdjustmentJsonSerializer()
        val hdrStore = HdrAssetStore(ctx, serializer.moshiInstance)
        val engine = ImageProcessingEngine()
        val exporter = ImageExporter(ctx, engine, hdrStore)

        // Persist a genuine HDR float asset
        val hdrBuf = buildSyntheticHdrBuffer(80, 60, peakLinear = 4.0f)
        val assetId = hdrStore.saveFloatHdrAsset(hdrBuf)
        assertTrue(hdrStore.hasAsset(assetId))
        hdrStore.openFloatHdrRaster(assetId, ctx.cacheDir).use { raster ->
            assertEquals(hdrBuf.maxLuminance(), raster.maxLuminance(), 0f)
            val y = hdrBuf.height - 2
            val band = raster.readBand(y, 2)
            val start = y * hdrBuf.width
            assertArrayEquals(hdrBuf.r.copyOfRange(start, hdrBuf.pixelCount), band.r, 0f)
            assertArrayEquals(hdrBuf.g.copyOfRange(start, hdrBuf.pixelCount), band.g, 0f)
            assertArrayEquals(hdrBuf.b.copyOfRange(start, hdrBuf.pixelCount), band.b, 0f)
        }
        val preview = requireNotNull(hdrStore.loadFloatHdrAsset(assetId, 20))
        assertEquals(20, preview.width)
        assertEquals(15, preview.height)
        for (y in 0 until preview.height) for (x in 0 until preview.width) {
            val sourceX = ((x + 0.5f) * hdrBuf.width / preview.width - 0.5f).toInt()
            val sourceY = ((y + 0.5f) * hdrBuf.height / preview.height - 0.5f).toInt()
            val sourceIndex = sourceY * hdrBuf.width + sourceX
            val index = y * preview.width + x
            assertEquals(hdrBuf.r[sourceIndex], preview.r[index], 0f)
            assertEquals(hdrBuf.g[sourceIndex], preview.g[index], 0f)
            assertEquals(hdrBuf.b[sourceIndex], preview.b[index], 0f)
        }
        val reloaded = hdrStore.loadFloatHdrAsset(assetId)
        assertNotNull(reloaded)
        assertEquals(hdrBuf.maxChannelValue(), reloaded!!.maxChannelValue(), 1e-4f)

        // Create an untouched original JPEG file on disk and record its SHA-256 hash
        val origFile = File(ctx.cacheDir, "ph17_orig_source.jpg")
        val origBmp = hdrBuf.toSdrBitmap(HdrColorSpace.SRGB)
        origFile.outputStream().use { origBmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        origBmp.recycle()
        val originalHashBefore = sha256Hex(origFile.readBytes())

        val adjustments = AdjustmentSettings(
            hdr = HdrDevelopmentSettings(
                enabled = true,
                mode = HdrProcessingMode.HDR,
                workingColorSpace = HdrColorSpace.DISPLAY_P3,
                hdrAssetId = assetId,
                toneMappingAlgorithm = ToneMappingAlgorithm.FILMIC_ACES
            )
        )

        // Verify Moshi JSON persistence round-trip for HdrDevelopmentSettings
        val json = serializer.serializeAdjustments(adjustments)
        val parsedAdj = serializer.deserializeAdjustments(json)
        assertEquals(adjustments.hdr, parsedAdj.hdr)

        val project = PhotoProject(
            id = "proj_hdr_test",
            original = OriginalImageReference(
                uriString = Uri.fromFile(origFile).toString(),
                displayName = "hdr_test.jpg",
                mimeType = "image/jpeg",
                width = 80,
                height = 60
            ),
            adjustments = adjustments
        )

        val sdrEdits = adjustments.copy(
            effects = com.example.domain.model.EffectsSettings(clarity = 25f, dehaze = 12f, grainAmount = 9f),
            detail = com.example.domain.model.DetailSettings(sharpening = 24f, luminanceNoiseReduction = 18f, colorNoiseReduction = 12f),
            masks = com.example.domain.model.MaskSettings(listOf(com.example.domain.model.MaskLayer(
                "test-gradient", "Gradiente", com.example.domain.model.MaskType.LINEAR_GRADIENT,
                adjustments = com.example.domain.model.LocalMaskAdjustments(exposure = 0.4f, sharpness = 15f, backgroundBlur = 35f)
            ))),
            hdr = adjustments.hdr.copy(
            mode = HdrProcessingMode.HDR_TO_SDR, toneMappingAlgorithm = ToneMappingAlgorithm.BT2390_EETF,
            hdrExposureEv = 0.65f))
        val sdrOptions = ExportSettings(format = ExportFormat.PNG)
        val bandFile = File.createTempFile("ph-hdr-bands-", ".png", ctx.cacheDir)
        val fullFile = File.createTempFile("ph-hdr-reference-", ".png", ctx.cacheDir)
        try {
            com.example.export.StreamingHdrExport.encode(ctx.cacheDir,
                com.example.export.StreamingHdrExport.Plan(80, 60, assetId, hdrStore, sdrEdits, sdrOptions),
                bandFile, {}, {})
            exporter.exportToFile(project, sdrEdits, sdrOptions, fullFile).getOrThrow()
            val fullImage = javax.imageio.ImageIO.read(fullFile)
            val bandImage = javax.imageio.ImageIO.read(bandFile)
            assertArrayEquals(
                fullImage.getRGB(0, 0, 80, 60, null, 0, 80),
                bandImage.getRGB(0, 0, 80, 60, null, 0, 80)
            )
        } finally {
            bandFile.delete()
            fullFile.delete()
        }

        // 1. Export Ultra HDR JPEG with Display P3 ICC
        val ultraOutFile = File(ctx.cacheDir, "ph17_export_ultrahdr.jpg")
        val ultraResult = exporter.exportToFile(
            project = project,
            adjustments = adjustments,
            settings = ExportSettings(
                format = ExportFormat.ULTRA_HDR_JPEG,
                quality = 94,
                resolutionPreset = ResolutionPreset.ORIGINAL,
                outputColorSpace = HdrColorSpace.DISPLAY_P3,
                embedIccProfile = true
            ),
            outputFile = ultraOutFile
        ).getOrThrow()

        assertTrue("Ultra HDR export must be verified", ultraResult.isUltraHdrVerified)
        assertTrue("Ultra HDR export must embed ICC", ultraResult.iccProfileEmbedded)
        assertEquals(80, ultraResult.width)
        assertEquals(60, ultraResult.height)
        assertTrue("Exported Ultra HDR bytes must pass independent verification", UltraHdrCodec.verifyUltraHdrBytes(ultraOutFile.readBytes()))

        // 2. Export Wide-Gamut 16-bit PNG in Adobe RGB
        val pngOutFile = File(ctx.cacheDir, "ph17_export_adobe16.png")
        val pngResult = exporter.exportToFile(
            project = project,
            adjustments = adjustments,
            settings = ExportSettings(
                format = ExportFormat.PNG_16BIT,
                resolutionPreset = ResolutionPreset.ORIGINAL,
                outputColorSpace = HdrColorSpace.ADOBE_RGB,
                embedIccProfile = true
            ),
            outputFile = pngOutFile
        ).getOrThrow()
        assertTrue(pngResult.iccProfileEmbedded)
        assertTrue("PNG-16 export must embed iCCP", String(pngOutFile.readBytes(), Charsets.ISO_8859_1).contains("iCCP"))

        // 3. Original file SHA-256 must be 100% untouched!
        assertEquals(originalHashBefore, sha256Hex(origFile.readBytes()))

        // 4. Orphan-safe HDR asset pruning keeps referenced asset, removes unreferenced asset
        val orphanId = hdrStore.saveFloatHdrAsset(buildSyntheticHdrBuffer(16, 16))
        val removed = hdrStore.pruneOrphanedAssets(setOf(assetId))
        assertTrue("Orphan asset must be pruned", removed >= 1)
        assertTrue("Referenced HDR asset must be preserved", hdrStore.hasAsset(assetId))
        assertFalse("Unreferenced HDR asset must be deleted", hdrStore.hasAsset(orphanId))

        // Cleanup
        hdrStore.deleteAsset(assetId)
        origFile.delete()
        ultraOutFile.delete()
        pngOutFile.delete()
    }

    // -------------------------------------------------------------------------
    // 10. RAW HDR Headroom Preservation + Optical Unclamped Float Warp
    // -------------------------------------------------------------------------
    @Test
    fun rawHdrHeadroom_andOpticalUnclampedWarp_preserveHighlightsAboveOne() {
        // Test unclamped optical warp preserves HDR > 1.0 values cleanly
        val hdrBuf = buildSyntheticHdrBuffer(64, 48, peakLinear = 4.2f)
        val warped = OpticalCorrectionEngine.applyComposedToFloatBufferSync(
            source = hdrBuf.toFloatRgbBuffer(),
            optical = OpticalCorrectionSettings(
                enabled = true,
                distortion = OpticalDistortionSettings(model = OpticalDistortionModel.BROWN_CONRADY, k1 = -0.05f, autoCrop = false)
            ),
            geometry = com.example.domain.model.GeometrySettings(),
            crop = CropSettings(),
            quality = OpticalResamplingQuality.BICUBIC_REFINED,
            allowExtendedRange = true
        )
        var maxWarped = 0f
        for (i in 0 until warped.pixelCount) {
            maxWarped = max(maxWarped, max(warped.r[i], max(warped.g[i], warped.b[i])))
        }
        assertTrue("Unclamped optical warp must preserve HDR peak > 3.0, got $maxWarped", maxWarped > 3.0f)

        // Test RAW engine with preserveExtendedHdrHeadroom = true on synthetic Bayer DNG frame
        val rawW = 32
        val rawH = 32
        val samples = IntArray(rawW * rawH) { idx ->
            val x = idx % rawW
            val y = idx / rawW
            if (x in 12..19 && y in 12..19) 3900 else 500
        }
        val frame = com.example.raw.RawDecodedFrame(
            width = rawW,
            height = rawH,
            samplesPerPixel = 1,
            bitDepth = 12,
            bayerPattern = com.example.raw.BayerPattern.RGGB,
            samples = samples,
            metadata = com.example.raw.RawImageMetadata(
                format = com.example.raw.RawFormat.DNG_BAYER,
                rawWidth = rawW,
                rawHeight = rawH,
                bitDepth = 12,
                whiteLevels = listOf(4095f, 4095f, 4095f)
            )
        )
        val rawHdr = RawProcessingEngine.developSync(
            frame = frame,
            settings = RawDevelopmentSettings(exposureEv = 2.0f),
            preserveExtendedHdrHeadroom = true
        )
        var maxRawHdr = 0f
        for (i in 0 until rawHdr.pixelCount) {
            maxRawHdr = max(maxRawHdr, max(rawHdr.r[i], max(rawHdr.g[i], rawHdr.b[i])))
        }
        assertTrue("RAW HDR mode with +2 EV must preserve extended linear values > 1.5, got $maxRawHdr", maxRawHdr > 1.5f)
    }

    // -------------------------------------------------------------------------
    // 11. Display Capabilities, Histogram, Low-Memory Guard & Coroutine Cancellation
    // -------------------------------------------------------------------------
    @Test
    fun displayCapabilities_memoryGuard_andCancellation_behaveSafely(): Unit = runBlocking {
        // Display capabilities query runs cleanly on Robolectric without crashing
        val report = HdrDisplayCapabilities.query(appContext(), isHdrEditingActive = true, previewMode = HdrPreviewMode.HDR_ACTIVE)
        assertTrue(report.summaryPt.isNotBlank())
        assertTrue(report.currentHdrSdrRatio >= 1.0f)

        // Extended HDR histogram detects SDR white divider & HDR bins
        val hdr = buildSyntheticHdrBuffer(48, 36, peakLinear = 3.5f)
        val hist = HdrHistogramProcessor.analyze(hdr, HdrColorSpace.SRGB)
        assertEquals(192, hist.totalBins)
        assertEquals(127, hist.sdrWhiteMarkerIndex)
        assertTrue(hist.hasExtendedHdrContent)
        assertTrue(hist.maxStopsAboveSdrWhite > 1.2f)

        // Low-memory & extreme-dimension guards throw cleanly before allocation
        var threwDimGuard = false
        try {
            HdrMemoryEstimator.requireWithinBudget(
                width = 40_000,
                height = 30_000,
                requiredBytes = HdrMemoryEstimator.estimateFloatBufferBytes(40_000, 30_000)
            )
        } catch (_: IllegalArgumentException) {
            threwDimGuard = true
        }
        assertTrue("HdrMemoryEstimator must reject extreme dimensions", threwDimGuard)

        var threwOom = false
        try {
            HdrMemoryEstimator.requireWithinBudget(
                width = 4000,
                height = 3000,
                requiredBytes = HdrMemoryEstimator.estimateFloatBufferBytes(4000, 3000) * 4L,
                availableHeapOverride = 32L * 1024L * 1024L
            )
        } catch (_: OutOfMemoryError) {
            threwOom = true
        }
        assertTrue("HdrMemoryEstimator must guard against low-heap OOM", threwOom)

        // Coroutine cancellation stops HDR processing cleanly
        var cancelled = false
        val job = async {
            val big = buildSyntheticHdrBuffer(160, 120, peakLinear = 3.0f)
            cancel()
            HdrProcessingEngine.process(big, AdjustmentSettings(hdr = HdrDevelopmentSettings(enabled = true, mode = HdrProcessingMode.HDR)))
        }
        try {
            job.await()
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue("Cancelled HDR coroutine must throw CancellationException", cancelled)
    }
}
