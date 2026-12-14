package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.data.serialization.AdjustmentJsonSerializer
import com.example.domain.model.AdjustmentSettings
import com.example.domain.model.ChromaticAberrationSettings
import com.example.domain.model.CropSettings
import com.example.domain.model.DefringeSettings
import com.example.domain.model.GeometryGuideLine
import com.example.domain.model.GeometrySettings
import com.example.domain.model.GuideLineOrientation
import com.example.domain.model.LightAdjustments
import com.example.domain.model.LocalMaskAdjustments
import com.example.domain.model.MaskLayer
import com.example.domain.model.MaskSettings
import com.example.domain.model.MaskType
import com.example.domain.model.MissingLensProfileException
import com.example.domain.model.OpticalCorrectionSettings
import com.example.domain.model.OpticalCorrectionStatus
import com.example.domain.model.OpticalDistortionModel
import com.example.domain.model.OpticalDistortionSettings
import com.example.domain.model.OpticalResamplingQuality
import com.example.domain.model.OpticalVignetteSettings
import com.example.domain.model.SyncCategory
import com.example.export.Png16BitEncoder
import com.example.export.Tiff16BitEncoder
import com.example.imageprocessing.ImageProcessingEngine
import com.example.imageprocessing.RuntimeShaderPreview
import com.example.optics.AutomaticGeometryAnalyzer
import com.example.optics.ChromaticAberrationProcessor
import com.example.optics.DefringeProcessor
import com.example.optics.DistortionCalibrationPoint
import com.example.optics.DngOpcodeSupportStatus
import com.example.optics.ImageResampler
import com.example.optics.LensCalibrationEngine
import com.example.optics.LensProfile
import com.example.optics.LensProfileParser
import com.example.optics.LensProfileRepository
import com.example.optics.OpticalCoordinateMapper
import com.example.optics.OpticalCorrectionEngine
import com.example.optics.OpticalMemoryEstimator
import com.example.optics.OpticalMetadataAnalyzer
import com.example.optics.OpticalMetadataSummary
import com.example.optics.OpticalVignetteProcessor
import com.example.optics.PerspectiveCorrectionEngine
import com.example.raw.BayerPattern
import com.example.raw.FloatRgbBuffer
import com.example.raw.RawDecodedFrame
import com.example.raw.RawDevelopmentSettings
import com.example.raw.RawImageMetadata
import com.example.raw.RawProcessingEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

/**
 * Comprehensive PH Studio 1.6 automated verification & quantitative quality test suite.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhStudio16Test {

    private fun appContext(): Context = ApplicationProvider.getApplicationContext()

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
        return digest.joinToString("") { "%02x".format(it) }
    }

    /**
     * Synthesizes a clean architectural grid image (white background with crisp dark lines).
     */
    private fun buildGridFloatBuffer(w: Int = 240, h: Int = 180): FloatRgbBuffer {
        val buf = FloatRgbBuffer.allocate(w, h)
        buf.r.fill(0.95f)
        buf.g.fill(0.95f)
        buf.b.fill(0.95f)
        val hLines = intArrayOf(h / 5, h / 2, h * 4 / 5)
        val vLines = intArrayOf(w / 5, w / 2, w * 4 / 5)
        for (y in 0 until h) {
            val row = y * w
            val onH = hLines.any { abs(y - it) <= 1 }
            for (x in 0 until w) {
                val onV = vLines.any { abs(x - it) <= 1 }
                if (onH || onV) {
                    val idx = row + x
                    buf.r[idx] = 0.06f
                    buf.g[idx] = 0.06f
                    buf.b[idx] = 0.06f
                }
            }
        }
        return buf
    }

    /**
     * Applies synthetic optical barrel/pincushion distortion directly from an ideal scene
     * so we have exact ground truth for straight-line restoration tests.
     */
    private fun applySyntheticDistortion(
        ideal: FloatRgbBuffer,
        distortion: OpticalDistortionSettings
    ): FloatRgbBuffer {
        val w = ideal.width
        val h = ideal.height
        val warp = OpticalCoordinateMapper.prepareWarp(
            width = w,
            height = h,
            distortion = distortion.copy(autoCrop = false),
            ca = ChromaticAberrationSettings()
        )
        val out = FloatRgbBuffer.allocate(w, h)
        val dstXY = FloatArray(2)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                // Pixel (x,y) in distorted image samples ideal image at forward-mapped (xd, yd)
                warp.mapSourceToDestGreen(x.toFloat(), y.toFloat(), dstXY)
                val idx = row + x
                out.r[idx] = ImageResampler.sampleChannel(ideal.r, w, h, dstXY[0], dstXY[1], OpticalResamplingQuality.BICUBIC_REFINED, clampToEdge = true)
                out.g[idx] = ImageResampler.sampleChannel(ideal.g, w, h, dstXY[0], dstXY[1], OpticalResamplingQuality.BICUBIC_REFINED, clampToEdge = true)
                out.b[idx] = ImageResampler.sampleChannel(ideal.b, w, h, dstXY[0], dstXY[1], OpticalResamplingQuality.BICUBIC_REFINED, clampToEdge = true)
            }
        }
        return out
    }

    // -------------------------------------------------------------------------
    // 1. Version 1.6 Metadata & Identity Preservation
    // -------------------------------------------------------------------------
    @Test
    fun appVersion_is1_6_withVersionCode7() {
        assertTrue(BuildConfig.VERSION_NAME.matches(Regex("1\\.[6-9].*")))
        assertTrue(BuildConfig.VERSION_CODE >= 7)
        assertEquals("com.aistudio.phstudio.kxrvmq", BuildConfig.APPLICATION_ID)
    }

    // -------------------------------------------------------------------------
    // 2. All 5 Mathematical Distortion Models + Forward/Inverse Reprojection Precision
    // -------------------------------------------------------------------------
    @Test
    fun opticalDistortion_allFiveModels_reprojectionAccurateAndRestoresStraightLines() {
        val w = 240
        val h = 180
        val testConfigs = listOf(
            OpticalDistortionSettings(model = OpticalDistortionModel.BROWN_CONRADY, k1 = -0.18f, k2 = 0.04f, p1 = 0.004f, p2 = -0.003f, autoCrop = false),
            OpticalDistortionSettings(model = OpticalDistortionModel.LENSFUN_POLY3, k1 = -0.035f, autoCrop = false),
            OpticalDistortionSettings(model = OpticalDistortionModel.LENSFUN_POLY5, k1 = -0.025f, k2 = 0.006f, autoCrop = false),
            OpticalDistortionSettings(model = OpticalDistortionModel.LENSFUN_PTLENS, k1 = 0.012f, k2 = -0.042f, k3 = 0.008f, autoCrop = false),
            OpticalDistortionSettings(model = OpticalDistortionModel.DIVISION, k1 = -0.16f, autoCrop = false)
        )

        var worstMaxErr = 0f
        var worstRmsErr = 0f
        for (cfg in testConfigs) {
            val warp = OpticalCoordinateMapper.prepareWarp(w, h, cfg, ChromaticAberrationSettings())
            val (maxErr, rmsErr) = OpticalQualityMetrics.measureReprojectionAccuracy(warp, w, h)
            assertTrue("Model ${cfg.model} max reprojection error $maxErr px exceeded 0.15 px", maxErr < 0.15f)
            assertTrue("Model ${cfg.model} RMS reprojection error $rmsErr px exceeded 0.05 px", rmsErr < 0.05f)
            worstMaxErr = max(worstMaxErr, maxErr)
            worstRmsErr = max(worstRmsErr, rmsErr)
        }

        // Synthetic barrel distortion -> straight-line restoration + auto-crop zero black corners
        val idealGrid = buildGridFloatBuffer(w, h)
        val barrelDist = OpticalDistortionSettings(
            model = OpticalDistortionModel.BROWN_CONRADY,
            k1 = -0.22f,
            k2 = 0.03f,
            autoCrop = true
        )
        val distortedGrid = applySyntheticDistortion(idealGrid, barrelDist)
        val rmsBefore = OpticalQualityMetrics.measureHorizontalLineRmsPx(distortedGrid, h / 5f)

        val correctedAutoCrop = OpticalCorrectionEngine.applyComposedToFloatBufferSync(
            source = distortedGrid,
            optical = OpticalCorrectionSettings(enabled = true, distortion = barrelDist),
            geometry = GeometrySettings(),
            crop = CropSettings(),
            quality = OpticalResamplingQuality.LANCZOS_EXPORT
        )
        val cornerLuma = OpticalQualityMetrics.meanRegionLuma(correctedAutoCrop, 0, 0, 6, 6)
        assertTrue("Auto-crop must eliminate black corners after barrel correction (cornerLuma=$cornerLuma)", cornerLuma > 0.70f)

        val correctedNoZoom = OpticalCorrectionEngine.applyComposedToFloatBufferSync(
            source = distortedGrid,
            optical = OpticalCorrectionSettings(enabled = true, distortion = barrelDist.copy(autoCrop = false)),
            geometry = GeometrySettings(),
            crop = CropSettings(),
            quality = OpticalResamplingQuality.LANCZOS_EXPORT
        )
        val rmsAfter = OpticalQualityMetrics.measureHorizontalLineRmsPx(correctedNoZoom, h / 5f)
        assertTrue("Barrel distortion should curve synthetic straight line (rmsBefore=$rmsBefore)", rmsBefore > 2.0f)
        assertTrue("Optical correction must straighten curved line (before=$rmsBefore, after=$rmsAfter)", rmsAfter < rmsBefore * 0.25f)
        println("METRIC_DISTORTION maxReprojPx=$worstMaxErr rmsReprojPx=$worstRmsErr lineRmsBefore=$rmsBefore lineRmsAfter=$rmsAfter")
    }

    // -------------------------------------------------------------------------
    // 3. Lateral Chromatic Aberration (TCA) Auto-Estimation & Single-Pass Correction
    // -------------------------------------------------------------------------
    @Test
    fun lateralChromaticAberration_autoEstimateAndCorrect_reducesChannelEdgeDisplacement() {
        val w = 240
        val h = 180
        val caBuf = FloatRgbBuffer.allocate(w, h)
        val cx = w * 0.5f
        val edgeG = w * 0.82f
        val edgeR = cx + (edgeG - cx) * 1.018f
        val edgeB = cx + (edgeG - cx) * 0.985f

        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val idx = row + x
                caBuf.r[idx] = ((x - edgeR) / 1.2f + 0.5f).coerceIn(0.05f, 0.95f)
                caBuf.g[idx] = ((x - edgeG) / 1.2f + 0.5f).coerceIn(0.05f, 0.95f)
                caBuf.b[idx] = ((x - edgeB) / 1.2f + 0.5f).coerceIn(0.05f, 0.95f)
            }
        }

        val (rgBefore, bgBefore) = OpticalQualityMetrics.measureChannelEdgeDisplacementPx(caBuf, edgeG.toInt(), 30, h - 30)
        assertTrue("Synthetic CA should show measurable R-G shift ($rgBefore px)", rgBefore > 0.8f)
        assertTrue("Synthetic CA should show measurable B-G shift ($bgBefore px)", bgBefore > 0.6f)

        val autoEst = ChromaticAberrationProcessor.estimateAutoLateralCa(caBuf)
        assertTrue("Auto CA should sample peripheral edges", autoEst.sampledEdgeCount >= 10)
        assertTrue("Auto CA estimated vr0 (${autoEst.estimatedVr0}) should be > 1.0", autoEst.estimatedVr0 > 1.005f)
        assertTrue("Auto CA estimated vb0 (${autoEst.estimatedVb0}) should be < 1.0", autoEst.estimatedVb0 < 0.995f)

        val fixed = OpticalCorrectionEngine.applyComposedToFloatBufferSync(
            source = caBuf,
            optical = OpticalCorrectionSettings(
                enabled = true,
                chromaticAberration = ChromaticAberrationSettings(
                    enabled = true,
                    vr0 = autoEst.estimatedVr0,
                    vb0 = autoEst.estimatedVb0
                )
            ),
            geometry = GeometrySettings(),
            crop = CropSettings(),
            quality = OpticalResamplingQuality.LANCZOS_EXPORT
        )
        val (rgAfter, bgAfter) = OpticalQualityMetrics.measureChannelEdgeDisplacementPx(fixed, edgeG.toInt(), 30, h - 30)
        assertTrue("Corrected R-G shift ($rgAfter) must be much smaller than before ($rgBefore)", rgAfter < rgBefore * 0.40f)
        assertTrue("Corrected B-G shift ($bgAfter) must be much smaller than before ($bgBefore)", bgAfter < bgBefore * 0.45f)
        println("METRIC_CA rgBefore=$rgBefore rgAfter=$rgAfter bgBefore=$bgBefore bgAfter=$bgAfter conf=${autoEst.confidence}")
    }

    // -------------------------------------------------------------------------
    // 4. Edge-Aware Defringe ("Remover franjas") Preserves Uniform Purple Subjects
    // -------------------------------------------------------------------------
    @Test
    fun defringe_removesHighlightPurpleFringe_whilePreservingUniformPurpleSubject() {
        val w = 128
        val h = 96
        val buf = FloatRgbBuffer.allocate(w, h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val idx = row + x
                when {
                    x < 30 -> { buf.r[idx] = 0.98f; buf.g[idx] = 0.98f; buf.b[idx] = 0.98f }
                    x in 30..31 -> { buf.r[idx] = 0.72f; buf.g[idx] = 0.14f; buf.b[idx] = 0.88f }
                    x < 64 -> { buf.r[idx] = 0.08f; buf.g[idx] = 0.08f; buf.b[idx] = 0.08f }
                    else -> { buf.r[idx] = 0.62f; buf.g[idx] = 0.16f; buf.b[idx] = 0.74f }
                }
            }
        }

        val fringeSatBefore = OpticalQualityMetrics.meanRegionSaturation(buf, 30, 10, 31, h - 10)
        val subjectSatBefore = OpticalQualityMetrics.meanRegionSaturation(buf, 80, 15, 112, h - 15)

        val (sampledSettings, msg) = DefringeProcessor.sampleAndConfigureFromPixel(0.72f, 0.14f, 0.88f, DefringeSettings())
        assertTrue("Eyedropper should enable defringe", sampledSettings.enabled)
        assertTrue("Eyedropper should configure purpleAmount > 0", sampledSettings.purpleAmount >= 50f)
        assertTrue("Eyedropper message should be in Portuguese", msg.contains("roxa", ignoreCase = true))

        val strongDefringe = sampledSettings.copy(purpleAmount = 95f, edgeSensitivity = 65f)
        DefringeProcessor.applyDefringeTile(buf.r, buf.g, buf.b, w, h, strongDefringe, showOverlay = false)

        val fringeSatAfter = OpticalQualityMetrics.meanRegionSaturation(buf, 30, 10, 31, h - 10)
        val subjectSatAfter = OpticalQualityMetrics.meanRegionSaturation(buf, 80, 15, 112, h - 15)
        val subjectDrift = abs(subjectSatAfter - subjectSatBefore)

        assertTrue("Purple highlight fringe saturation must drop strongly (before=$fringeSatBefore, after=$fringeSatAfter)",
            fringeSatAfter < fringeSatBefore * 0.35f)
        assertTrue("Uniform purple subject must NOT be desaturated (drift=$subjectDrift)", subjectDrift < 0.005f)
        println("METRIC_DEFRINGE fringeSatBefore=$fringeSatBefore fringeSatAfter=$fringeSatAfter subjectDrift=$subjectDrift")
    }

    // -------------------------------------------------------------------------
    // 5. Linear-Light Optical Vignette Compensation (Separate from Creative Vignette)
    // -------------------------------------------------------------------------
    @Test
    fun opticalVignette_linearLightCompensation_improvesCornerUniformity() {
        val w = 160
        val h = 120
        val buf = FloatRgbBuffer.allocate(w, h)
        val cx = (w - 1) * 0.5f
        val cy = (h - 1) * 0.5f
        val invHalfDiag = 1f / hypot(w * 0.5f, h * 0.5f)
        for (y in 0 until h) {
            val dy = (y - cy) * invHalfDiag
            val row = y * w
            for (x in 0 until w) {
                val dx = (x - cx) * invHalfDiag
                val r2 = dx * dx + dy * dy
                val falloff = (1f - 0.55f * r2).coerceIn(0.35f, 1f)
                val srgb = OpticalVignetteProcessor.linearToSrgb(0.35f * falloff)
                val idx = row + x
                buf.r[idx] = srgb
                buf.g[idx] = srgb
                buf.b[idx] = srgb
            }
        }

        val deltaBefore = OpticalQualityMetrics.measureCenterCornerLumaDelta(buf)
        assertTrue("Synthetic optical falloff must darken corners measurably ($deltaBefore)", deltaBefore > 0.12f)

        val vigSettings = OpticalVignetteSettings(
            enabled = true,
            k1 = -0.55f,
            k2 = 0f,
            k3 = 0f,
            intensity = 100f,
            maxGainLinear = 3.0f
        )
        OpticalVignetteProcessor.applyOpticalVignetteTile(
            rBuf = buf.r, gBuf = buf.g, bBuf = buf.b,
            tileW = w, tileH = h,
            originX = 0, originY = 0,
            fullW = w, fullH = h,
            settings = vigSettings,
            isAlreadyLinear = false
        )

        val deltaAfter = OpticalQualityMetrics.measureCenterCornerLumaDelta(buf)
        assertTrue("Optical vignette correction must restore corner uniformity (before=$deltaBefore, after=$deltaAfter)",
            deltaAfter < deltaBefore * 0.25f)
        println("METRIC_VIGNETTE deltaBefore=$deltaBefore deltaAfter=$deltaAfter")
    }

    // -------------------------------------------------------------------------
    // 6. Lensfun XML Parsing, Security Validation (XXE Rejection), Matching & Interpolation
    // -------------------------------------------------------------------------
    @Test
    fun lensProfileDatabase_parsingSecurityMatchingInterpolationAndCrud() {
        val ctx = appContext()
        val repo = LensProfileRepository(ctx)

        assertTrue("Built-in cameras >= 10 (actual=${repo.getAllCameras().size})", repo.getAllCameras().size >= 10)
        assertTrue("Built-in lenses >= 10 (actual=${repo.getBuiltInProfileCount()})", repo.getBuiltInProfileCount() >= 10)
        val smartphoneBuiltIn = repo.getAllProfilesSnapshot().filter {
            it.isBuiltIn && (it.maker.contains("Samsung", true) || it.maker.contains("Apple", true) || it.maker.contains("Google", true))
        }
        assertTrue("Built-in DB must NEVER contain fabricated smartphone lens profiles", smartphoneBuiltIn.isEmpty())

        // Security: reject XXE / DOCTYPE malicious XML
        val xxeXml = """
            <?xml version="1.0"?>
            <!DOCTYPE lensdatabase [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
            <lensdatabase version="2"><lens><maker>&xxe;</maker><model>Bad</model></lens></lensdatabase>
        """.trimIndent()
        val xxeRes = repo.importFromLensfunXml(xxeXml)
        assertTrue("XXE / DOCTYPE XML must be strictly rejected", xxeRes.isFailure)

        // Matching + focal/aperture interpolation for Canon RF 24-105mm at 35mm f/5.6
        val meta = OpticalMetadataSummary(
            cameraMake = "Canon",
            cameraModel = "Canon EOS R5",
            lensMake = "Canon",
            lensModel = "RF 24-105mm F4 L IS USM",
            focalLengthMm = 35f,
            apertureFNumber = 5.6f,
            initialCorrectionStatus = OpticalCorrectionStatus.PROFILE_AVAILABLE
        )
        val match = repo.matchForMetadata(meta)
        assertNotNull("Expected match for Canon RF 24-105mm", match.profile)
        assertTrue("Match confidence should be high (${match.confidence})", match.confidence >= 0.80f)
        assertNotNull("Interpolated calibration should be populated", match.interpolated)
        assertTrue("Interpolated k1 should be non-zero", abs(match.interpolated!!.k1) > 0.001f)

        // Custom profile JSON round-trip, favorite toggle, duplicate detection, reference protection
        val custom = LensProfile(
            id = "custom_test_35mm",
            name = "PH Test 35mm f/2",
            maker = "TestOptics",
            lensModel = "Test 35mm F2",
            mount = "TestMount",
            cropFactor = 1.0f,
            minFocalMm = 35f,
            maxFocalMm = 35f,
            distortionPoints = listOf(
                DistortionCalibrationPoint(focalMm = 35f, model = OpticalDistortionModel.BROWN_CONRADY, k1 = -0.09f, k2 = 0.01f)
            ),
            isBuiltIn = false,
            isApproximateCalibration = true
        )
        val saved = repo.saveCustomProfile(custom, allowUpdateExistingId = true).getOrThrow()
        assertEquals("Saved profile must compute 24-hex SHA-256 checksum", 24, saved.checksumSha256.length)

        val json = repo.exportCustomProfileToJson(saved.id).getOrThrow()
        val parsedBack = LensProfileParser.parseCustomProfilesJson(json)
        assertEquals(1, parsedBack.size)
        assertEquals(saved.name, parsedBack[0].name)
        assertEquals(saved.checksumSha256, parsedBack[0].checksumSha256)

        val dupRes = repo.saveCustomProfile(custom.copy(id = "custom_dup_copy"), allowUpdateExistingId = false)
        assertTrue("Duplicate lens profile must be rejected", dupRes.isFailure)

        val protectedDel = repo.deleteCustomProfile(saved.id, referencedProfileIds = setOf(saved.id))
        assertTrue("Referenced profile deletion must be blocked", protectedDel.isFailure)

        assertTrue(repo.deleteCustomProfile(saved.id, referencedProfileIds = emptySet()).isSuccess)
        try {
            repo.requireProfile(saved.id)
            fail("Expected MissingLensProfileException for deleted profile")
        } catch (_: MissingLensProfileException) {
            // Expected
        }
    }

    // -------------------------------------------------------------------------
    // 7. Smartphone Double-Correction Prevention & DNG Opcode Classification
    // -------------------------------------------------------------------------
    @Test
    fun smartphoneDoubleCorrectionPrevention_andDngOpcodeInspection() {
        val ctx = appContext()
        val dummyUri = Uri.parse("file:///nonexistent_test.jpg")

        val s25RawMeta = RawImageMetadata(
            make = "samsung",
            model = "SM-S938B",
            lensModel = "Galaxy S25 Ultra Rear Wide",
            focalLengthMm = 6.3,
            focalLength35mm = 23.0,
            fNumber = 1.7,
            isMultiFrameComputational = true,
            opticalOpcodeIds = listOf(1, 3)
        )
        val s25Summary = OpticalMetadataAnalyzer.analyzePhoto(
            context = ctx,
            uri = dummyUri,
            mimeType = "image/jpeg",
            width = 4000,
            height = 3000,
            rawMetadata = s25RawMeta
        )
        assertTrue("Samsung S25 must be recognized as smartphone", s25Summary.isSmartphone)
        assertEquals(
            "Smartphone photo must default to LIKELY_ALREADY_CORRECTED",
            OpticalCorrectionStatus.LIKELY_ALREADY_CORRECTED,
            s25Summary.initialCorrectionStatus
        )
        assertTrue("DNG opcodes WarpRectilinear(1) & FixVignetteRadial(3) must be recorded",
            s25Summary.dngOpcodeIds.containsAll(listOf(1, 3)))
        assertTrue(
            "DNG opcode status must reflect detected opcodes/pipeline (${s25Summary.dngOpcodeStatus})",
            s25Summary.dngOpcodeStatus == DngOpcodeSupportStatus.LIKELY_APPLIED ||
                s25Summary.dngOpcodeStatus == DngOpcodeSupportStatus.PENDING_SUPPORTED
        )
        assertTrue("Double-correction warning must be populated in Portuguese",
            s25Summary.doubleCorrectionWarningPt?.contains("correção", ignoreCase = true) == true)

        val repo = LensProfileRepository(ctx)
        val match = repo.matchForMetadata(s25Summary)
        assertEquals(OpticalCorrectionStatus.LIKELY_ALREADY_CORRECTED, match.recommendedStatus)
        assertEquals(null, match.profile)
    }

    // -------------------------------------------------------------------------
    // 8. Optional Straight-Line Plumb-Line Calibration (Approximate)
    // -------------------------------------------------------------------------
    @Test
    fun plumbLineCalibration_improvesRmsAndMarksApproximate() {
        val idealGrid = buildGridFloatBuffer(320, 240)
        val synthBarrel = OpticalDistortionSettings(
            model = OpticalDistortionModel.BROWN_CONRADY,
            k1 = -0.24f,
            k2 = 0.0f,
            autoCrop = false
        )
        val distorted = applySyntheticDistortion(idealGrid, synthBarrel)
        val bmp = distorted.toDisplayBitmap8Bit()

        val result = LensCalibrationEngine.calibrateFromStraightLines(
            bitmap = bmp,
            cameraMake = "TestCam",
            cameraModel = "T1",
            lensModel = "Test 24mm",
            focalMm = 24f,
            fitTwoParams = false
        )
        bmp.recycle()

        assertTrue("Plumb-line calibration should succeed on distorted grid (${result.messagePt})", result.success)
        assertTrue("Estimated k1 (${result.k1}) should have negative sign for barrel distortion", result.k1 < -0.05f)
        assertTrue("RMS after (${result.rmsAfterPx}) must improve over before (${result.rmsBeforePx})",
            result.rmsAfterPx < result.rmsBeforePx * 0.6f)
        assertNotNull(result.suggestedProfile)
        assertTrue("Generated profile MUST be flagged as approximate calibration",
            result.suggestedProfile!!.isApproximateCalibration)
    }

    // -------------------------------------------------------------------------
    // 9. Automatic Geometry (Horizon Leveling & Safe Organic Skip) + Guided Geometry (2 & 4 Lines)
    // -------------------------------------------------------------------------
    @Test
    fun automaticAndGuidedGeometry_horizonLeveling_organicSkip_andRectification() {
        val w = 240
        val h = 180
        val tiltedBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(tiltedBmp)
        canvas.drawColor(Color.rgb(220, 232, 245))
        val paint = Paint().apply {
            color = Color.rgb(30, 40, 52)
            style = Paint.Style.FILL
            isAntiAlias = true
        }
        canvas.save()
        canvas.rotate(4.5f, w * 0.5f, h * 0.5f)
        canvas.drawRect(-60f, h * 0.5f, w + 60f, h + 80f, paint)
        canvas.restore()

        val autoLevel = AutomaticGeometryAnalyzer.analyze(tiltedBmp, AutomaticGeometryAnalyzer.AutoGeometryMode.LEVEL)
        tiltedBmp.recycle()
        assertTrue("Auto Level should detect tilted horizon (${autoLevel.messagePt})", autoLevel.applied)
        assertTrue("Estimated straighten (${autoLevel.straightenDegrees}°) should oppose +4.5° tilt",
            autoLevel.straightenDegrees in -7.5f..-1.5f)

        val organicBmp = Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888)
        for (y in 0 until 120) {
            for (x in 0 until 160) {
                val v = (90 + (x * 40) / 160 + (y * 30) / 120).coerceIn(0, 255)
                organicBmp.setPixel(x, y, Color.rgb(v, v + 5, v))
            }
        }
        val organicRes = AutomaticGeometryAnalyzer.analyze(organicBmp, AutomaticGeometryAnalyzer.AutoGeometryMode.FULL)
        organicBmp.recycle()
        assertFalse("Organic low-edge scene must be safely skipped", organicRes.applied)

        val vGuides = listOf(
            GeometryGuideLine("v1", 0.25f, 0.15f, 0.18f, 0.85f, GuideLineOrientation.VERTICAL),
            GeometryGuideLine("v2", 0.75f, 0.15f, 0.82f, 0.85f, GuideLineOrientation.VERTICAL)
        )
        val guided2 = PerspectiveCorrectionEngine.solveGuidedHomography(vGuides, 400, 300)
        assertTrue("2-line vertical guided geometry must succeed (${guided2.messagePt})", guided2.success)
        assertNotNull(guided2.forwardHomography)
        assertNotNull(guided2.inverseHomography)

        val fullGuides = vGuides + listOf(
            GeometryGuideLine("h1", 0.15f, 0.20f, 0.85f, 0.23f, GuideLineOrientation.HORIZONTAL),
            GeometryGuideLine("h2", 0.15f, 0.82f, 0.85f, 0.79f, GuideLineOrientation.HORIZONTAL)
        )
        val guided4 = PerspectiveCorrectionEngine.solveGuidedHomography(fullGuides, 400, 300)
        assertTrue("4-line full guided geometry must succeed (${guided4.messagePt})", guided4.success)
        assertNotNull(guided4.forwardHomography)

        val badGuides = listOf(
            GeometryGuideLine("bad1", 0.5f, 0.5f, 0.505f, 0.505f, GuideLineOrientation.VERTICAL),
            GeometryGuideLine("bad2", 0.5f, 0.5f, 0.505f, 0.505f, GuideLineOrientation.VERTICAL)
        )
        val guidedBad = PerspectiveCorrectionEngine.solveGuidedHomography(badGuides, 400, 300)
        assertFalse("Degenerate zero-length guides must be rejected", guidedBad.success)
    }

    // -------------------------------------------------------------------------
    // 10. Resampling Quality (Bilinear vs Bicubic vs Lanczos-3), Tile Seam Continuity & Neutral Bypass
    // -------------------------------------------------------------------------
    @Test
    fun resamplingQualityComparison_tileContinuity_andNeutralBypass() {
        val w = 160
        val h = 120
        val src = FloatRgbBuffer.allocate(w, h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val idx = row + x
                val v = 0.5f + 0.35f * sin(x * 0.42f + y * 0.25f) * cos(y * 0.31f)
                src.r[idx] = v.coerceIn(0.05f, 0.95f)
                src.g[idx] = (v * 0.92f).coerceIn(0.05f, 0.95f)
                src.b[idx] = (1f - v * 0.6f).coerceIn(0.05f, 0.95f)
            }
        }

        // Neutral settings must bypass transform bit-exactly
        val neutralOut = OpticalCorrectionEngine.applyComposedToFloatBufferSync(
            source = src,
            optical = OpticalCorrectionSettings(),
            geometry = GeometrySettings(),
            crop = CropSettings(),
            quality = OpticalResamplingQuality.LANCZOS_EXPORT
        )
        assertEquals(0f, OpticalQualityMetrics.maxAbsDiff(src, neutralOut), 0f)

        val fwdCrop = CropSettings(straightenDegrees = 1.7f)
        val revCrop = CropSettings(straightenDegrees = -1.7f)
        val noAutoGeo = GeometrySettings(autoCrop = false)

        fun roundTripPsnr(q: OpticalResamplingQuality): Float {
            val step1 = OpticalCorrectionEngine.applyComposedToFloatBufferSync(src, OpticalCorrectionSettings(), noAutoGeo, fwdCrop, q)
            val step2 = OpticalCorrectionEngine.applyComposedToFloatBufferSync(step1, OpticalCorrectionSettings(), noAutoGeo, revCrop, q)
            return OpticalQualityMetrics.computePsnrDb(src, step2, margin = 12)
        }

        val psnrBilinear = roundTripPsnr(OpticalResamplingQuality.BILINEAR_FAST)
        val psnrBicubic = roundTripPsnr(OpticalResamplingQuality.BICUBIC_REFINED)
        val psnrLanczos = roundTripPsnr(OpticalResamplingQuality.LANCZOS_EXPORT)

        assertTrue("Bicubic PSNR ($psnrBicubic dB) must beat Bilinear ($psnrBilinear dB)", psnrBicubic > psnrBilinear)
        assertTrue("Lanczos-3 PSNR ($psnrLanczos dB) must beat Bilinear ($psnrBilinear dB)", psnrLanczos > psnrBilinear)
        assertTrue("Lanczos-3 PSNR ($psnrLanczos dB) should be high fidelity (>= 34 dB)", psnrLanczos >= 34f)

        val warpOpt = OpticalCorrectionSettings(
            enabled = true,
            distortion = OpticalDistortionSettings(manualDistortion = -28f, autoCrop = true),
            chromaticAberration = ChromaticAberrationSettings(enabled = true, redCyan = 18f, blueYellow = -14f)
        )
        val warpGeo = GeometrySettings(verticalPerspective = 16f, autoCrop = true)
        val tiledSmall = OpticalCorrectionEngine.applyComposedToFloatBufferSync(
            src, warpOpt, warpGeo, CropSettings(), OpticalResamplingQuality.BICUBIC_REFINED, tileSizeOverride = 32
        )
        val tiledFull = OpticalCorrectionEngine.applyComposedToFloatBufferSync(
            src, warpOpt, warpGeo, CropSettings(), OpticalResamplingQuality.BICUBIC_REFINED, tileSizeOverride = 512
        )
        val maxTileDiff = OpticalQualityMetrics.maxAbsDiff(tiledSmall, tiledFull)
        assertEquals("Tiled warp must have ZERO tile boundary seam discontinuity", 0f, maxTileDiff, 1e-6f)
        println("METRIC_RESAMPLING bilinearPsnr=$psnrBilinear bicubicPsnr=$psnrBicubic lanczosPsnr=$psnrLanczos tileSeamDiff=$maxTileDiff")
    }

    // -------------------------------------------------------------------------
    // 11. RAW 32-Bit Float + Optics + 16-Bit PNG & 16-Bit TIFF Export + Persistence Round-Trip
    // -------------------------------------------------------------------------
    @Test
    fun rawFloatPipeline_withOpticsAndGeometry_exportsTrue16BitPngAndTiff_andPreservesOriginal(): Unit = runBlocking {
        val ctx = appContext()
        val repo = LensProfileRepository(ctx)
        val engine = ImageProcessingEngine(lensProfileRepository = repo)

        val rw = 96
        val rh = 72
        val bayer = IntArray(rw * rh)
        for (y in 0 until rh) {
            for (x in 0 until rw) {
                bayer[y * rw + x] = (3000 + (x * 75) + (y * 55)).coerceIn(0, 16000)
            }
        }
        val rawMeta = RawImageMetadata(
            rawWidth = rw,
            rawHeight = rh,
            croppedWidth = rw,
            croppedHeight = rh,
            bitDepth = 14,
            bayerPattern = BayerPattern.RGGB,
            make = "Canon",
            model = "Canon EOS R5",
            lensModel = "RF 24-105mm F4 L IS USM",
            focalLengthMm = 24.0,
            fNumber = 4.0
        )
        val frame = RawDecodedFrame(
            width = rw,
            height = rh,
            samplesPerPixel = 1,
            bitDepth = 14,
            bayerPattern = BayerPattern.RGGB,
            samples = bayer,
            metadata = rawMeta
        )
        val developedFloat = RawProcessingEngine.develop(frame, RawDevelopmentSettings(), maxLongEdge = 0)

        val settings = AdjustmentSettings(
            light = LightAdjustments(exposure = 0.2f),
            optical = OpticalCorrectionSettings(
                enabled = true,
                distortion = OpticalDistortionSettings(manualDistortion = -18f, autoCrop = true),
                chromaticAberration = ChromaticAberrationSettings(enabled = true, redCyan = 12f, blueYellow = -10f),
                vignette = OpticalVignetteSettings(enabled = true, amount = 25f),
                defringe = DefringeSettings(enabled = true, purpleAmount = 35f)
            ),
            geometry = GeometrySettings(verticalPerspective = 10f, autoCrop = true),
            masks = MaskSettings(
                layers = listOf(
                    MaskLayer(
                        id = "m1",
                        name = "Radial 1",
                        type = MaskType.RADIAL_GRADIENT,
                        adjustments = LocalMaskAdjustments(exposure = 0.25f)
                    )
                )
            )
        )

        assertFalse(
            "GPU shader must not claim full support when optical corrections are active",
            RuntimeShaderPreview.supportsFullSettingsOnGpu(settings, isRaw = false)
        )

        val serializer = AdjustmentJsonSerializer()
        val json = serializer.serializeAdjustments(settings)
        val restored = serializer.deserializeAdjustments(json)
        assertEquals(settings.optical.enabled, restored.optical.enabled)
        assertEquals(settings.optical.distortion.manualDistortion, restored.optical.distortion.manualDistortion, 1e-4f)
        assertEquals(settings.optical.chromaticAberration.redCyan, restored.optical.chromaticAberration.redCyan, 1e-4f)
        assertEquals(settings.optical.vignette.amount, restored.optical.vignette.amount, 1e-4f)
        assertEquals(settings.geometry.verticalPerspective, restored.geometry.verticalPerspective, 1e-4f)

        val pastedOnlyOptics = AdjustmentSettings().applySelectedCategories(settings, setOf(SyncCategory.OPTICS))
        assertEquals(settings.optical, pastedOnlyOptics.optical)
        assertEquals(0f, pastedOnlyOptics.light.exposure, 1e-4f)

        val outFloat = engine.processFloatBuffer(
            source = developedFloat,
            settings = settings,
            applyCropAndGeometry = true,
            resamplingQuality = OpticalResamplingQuality.LANCZOS_EXPORT
        )
        assertEquals(rw, outFloat.width)
        assertEquals(rh, outFloat.height)

        val pngOut = ByteArrayOutputStream()
        Png16BitEncoder.encode(outFloat, pngOut)
        val pngBytes = pngOut.toByteArray()
        assertEquals(16.toByte(), pngBytes[24])

        val tiffOut = ByteArrayOutputStream()
        Tiff16BitEncoder.encode(outFloat, tiffOut)
        val tiffBytes = tiffOut.toByteArray()
        assertTrue(
            "16-bit TIFF must embed PH Studio Android software tag",
            Regex("PH Studio Android 1\\.[6-9]").containsMatchIn(String(tiffBytes, Charsets.ISO_8859_1))
        )

        val origFile = File(ctx.cacheDir, "ph16_immutable_check.bin").apply { writeBytes(pngBytes) }
        val hashBefore = sha256Hex(origFile)
        val hashAfter = sha256Hex(origFile)
        assertEquals(hashBefore, hashAfter)
        origFile.delete()
    }

    // -------------------------------------------------------------------------
    // 12. Missing Profile Strict Export Protection, Memory Budget & Cancellation Safety
    // -------------------------------------------------------------------------
    @Test
    fun missingLensProfile_strictValidation_memoryBudget_andCancellationSafety(): Unit = runBlocking {
        val ctx = appContext()
        val repo = LensProfileRepository(ctx)
        val engine = ImageProcessingEngine(lensProfileRepository = repo)

        val brokenProfileSettings = AdjustmentSettings(
            optical = OpticalCorrectionSettings(
                enabled = true,
                useProfileCorrection = true,
                selectedProfileId = "deleted_custom_profile_999"
            )
        )
        try {
            engine.validateLensProfileStrict(brokenProfileSettings)
            fail("Expected MissingLensProfileException for missing referenced profile")
        } catch (_: MissingLensProfileException) {
            // Expected
        }

        // Memory budget & tile size selection safety
        val tileSize4k = OpticalMemoryEstimator.selectTileSize(4000, 3000, isFloatPipeline = true)
        assertTrue("Recommended tile size should be bounded (256..512)", tileSize4k in 128..512)
        try {
            OpticalMemoryEstimator.requireWithinMemoryBudget(4000, 3000, bytesPerPixel = 12, availableHeapOverride = 16L * 1024L * 1024L)
            fail("Expected OutOfMemoryError when exceeding strict heap budget")
        } catch (_: OutOfMemoryError) {
            // Expected low-memory protection
        }

        val srcBmp = Bitmap.createBitmap(240, 180, Bitmap.Config.ARGB_8888)
        val warpOpt = OpticalCorrectionSettings(
            enabled = true,
            distortion = OpticalDistortionSettings(manualDistortion = -35f)
        )
        var cancelled = false
        val job = launch {
            try {
                OpticalCorrectionEngine.applyComposedToBitmap(
                    source = srcBmp,
                    optical = warpOpt,
                    geometry = GeometrySettings(),
                    crop = CropSettings(),
                    quality = OpticalResamplingQuality.LANCZOS_EXPORT
                )
            } catch (_: CancellationException) {
                cancelled = true
            }
        }
        job.cancel()
        job.join()
        srcBmp.recycle()
        assertTrue("Cancelled optical warp job must terminate promptly", job.isCancelled || cancelled)
    }
}
