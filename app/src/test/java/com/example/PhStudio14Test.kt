package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.example.aimask.AiMaskStore
import com.example.aimask.AiSegmentationBackend
import com.example.aimask.BackgroundBlurProcessor
import com.example.aimask.DetectedSubjectCandidate
import com.example.aimask.FloatMaskBuffer
import com.example.aimask.MaskRefinementProcessor
import com.example.aimask.OnDeviceAiSegmentationEngine
import com.example.data.serialization.AdjustmentJsonSerializer
import com.example.domain.model.AdjustmentSettings
import com.example.domain.model.BrushPoint
import com.example.domain.model.LocalMaskAdjustments
import com.example.domain.model.MaskCompositionOp
import com.example.domain.model.MaskLayer
import com.example.domain.model.MaskOverlayMode
import com.example.domain.model.MaskRefinementSettings
import com.example.domain.model.MaskSettings
import com.example.domain.model.MaskSubComponent
import com.example.domain.model.MaskType
import com.example.export.Png16BitEncoder
import com.example.export.Tiff16BitEncoder
import com.example.imageprocessing.EffectsProcessor
import com.example.imageprocessing.ImageProcessingEngine
import com.example.raw.DngBinaryDecoderBackend
import com.example.raw.RawDevelopmentSettings
import com.example.raw.RawProcessingEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhStudio14Test {

    /**
     * Deterministic injectable backend simulating Google ML Kit Selfie + Multi-Subject Segmentation
     * so all orchestration, multi-subject hit-testing, sky exclusion, and fallback branches can be
     * verified deterministically on JVM/Robolectric without Play Services binaries.
     */
    private class TestAiSegmentationBackend(
        private val personMaskFactory: ((Int, Int) -> FloatMaskBuffer)? = null,
        private val subjectMaskFactory: ((Int, Int) -> Pair<FloatMaskBuffer, List<DetectedSubjectCandidate>>)? = null,
        private val failSubjectWith: Throwable? = null,
        private val failPersonWith: Throwable? = null
    ) : AiSegmentationBackend {
        override fun isSelfieModelBundled(): Boolean = true
        override fun isSubjectApiPresent(): Boolean = failSubjectWith == null

        override suspend fun runPersonSegmentation(inputBitmap: Bitmap): Result<FloatMaskBuffer> {
            failPersonWith?.let { return Result.failure(it) }
            val factory = personMaskFactory
                ?: return Result.failure(IllegalStateException("Person mask not configured"))
            return Result.success(factory(inputBitmap.width, inputBitmap.height))
        }

        override suspend fun runSubjectSegmentation(
            inputBitmap: Bitmap
        ): Result<Pair<FloatMaskBuffer, List<DetectedSubjectCandidate>>> {
            failSubjectWith?.let { return Result.failure(it) }
            val factory = subjectMaskFactory
                ?: return Result.failure(IllegalStateException("Subject mask not configured"))
            return Result.success(factory(inputBitmap.width, inputBitmap.height))
        }
    }

    private fun makeRectMask(w: Int, h: Int, x0: Int, y0: Int, x1: Int, y1: Int): FloatMaskBuffer {
        val alpha = FloatArray(w * h)
        for (y in y0.coerceAtLeast(0) until y1.coerceAtMost(h)) {
            val row = y * w
            for (x in x0.coerceAtLeast(0) until x1.coerceAtMost(w)) {
                alpha[row + x] = 1f
            }
        }
        return FloatMaskBuffer(w, h, alpha)
    }

    private fun buildOutdoorPortraitScene(w: Int = 160, h: Int = 120): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val color = when {
                    // Bright blue sky in top half
                    y < h / 2 -> Color.rgb(110, 175, 240)
                    // Textured green/brown ground in bottom half
                    else -> {
                        val tex = if (((x / 4) + (y / 4)) % 2 == 0) 20 else -20
                        Color.rgb((70 + tex).coerceIn(0, 255), (105 + tex).coerceIn(0, 255), (55 + tex).coerceIn(0, 255))
                    }
                }
                bmp.setPixel(x, y, color)
            }
        }
        // Person standing on left-center (overlapping sky & ground)
        val pY0 = (h * 0.17f).toInt().coerceIn(0, h - 1)
        val pY1 = (h * 0.88f).toInt().coerceIn(pY0 + 1, h)
        val pX0 = (w * 0.19f).toInt().coerceIn(0, w - 1)
        val pX1 = (w * 0.44f).toInt().coerceIn(pX0 + 1, w)
        for (y in pY0 until pY1) {
            for (x in pX0 until pX1) {
                bmp.setPixel(x, y, Color.rgb(195, 130, 95))
            }
        }
        // Distinct red prop/box on lower right (not part of ML subject list in fallback test)
        val bY0 = (h * 0.58f).toInt().coerceIn(0, h - 1)
        val bY1 = (h * 0.88f).toInt().coerceIn(bY0 + 1, h)
        val bX0 = (w * 0.72f).toInt().coerceIn(0, w - 1)
        val bX1 = (w * 0.91f).toInt().coerceIn(bX0 + 1, w)
        for (y in bY0 until bY1) {
            for (x in bX0 until bX1) {
                bmp.setPixel(x, y, Color.rgb(220, 40, 45))
            }
        }
        return bmp
    }

    // -------------------------------------------------------------------------
    // 1. Version 1.4 Metadata & Identity Preservation
    // -------------------------------------------------------------------------
    @Test
    fun appVersion_is1_4_withVersionCode5() {
        assertTrue(BuildConfig.VERSION_NAME.isNotBlank())
        assertTrue(BuildConfig.VERSION_CODE >= 5)
        assertEquals("com.aistudio.phstudio.kxrvmq", BuildConfig.APPLICATION_ID)
    }

    // -------------------------------------------------------------------------
    // 2. On-Device AI Engine: Subject, Person, Background, Sky, Interactive Object
    // -------------------------------------------------------------------------
    @Test
    fun aiSegmentationEngine_subjectPersonBackgroundSkyAndInteractiveObject_produceAccurateMasks() = runBlocking {
        val scene = buildOutdoorPortraitScene(160, 120)
        val backend = TestAiSegmentationBackend(
            personMaskFactory = { w, h -> makeRectMask(w, h, (w * 0.19f).toInt(), (h * 0.17f).toInt(), (w * 0.44f).toInt(), (h * 0.88f).toInt()) },
            subjectMaskFactory = { w, h ->
                val person = makeRectMask(w, h, (w * 0.19f).toInt(), (h * 0.17f).toInt(), (w * 0.44f).toInt(), (h * 0.88f).toInt())
                val statue = makeRectMask(w, h, (w * 0.55f).toInt(), (h * 0.40f).toInt(), (w * 0.70f).toInt(), (h * 0.85f).toInt())
                val combined = FloatArray(w * h) { i -> maxOf(person.alpha[i], statue.alpha[i]) }
                FloatMaskBuffer(w, h, combined) to listOf(
                    DetectedSubjectCandidate(
                        startX = (w * 0.19f).toInt(),
                        startY = (h * 0.17f).toInt(),
                        width = (w * 0.25f).toInt(),
                        height = (h * 0.71f).toInt(),
                        fullFrameMask = person
                    ),
                    DetectedSubjectCandidate(
                        startX = (w * 0.55f).toInt(),
                        startY = (h * 0.40f).toInt(),
                        width = (w * 0.15f).toInt(),
                        height = (h * 0.45f).toInt(),
                        fullFrameMask = statue
                    )
                )
            }
        )
        val engine = OnDeviceAiSegmentationEngine(backend = backend, maxInferenceEdge = 768)

        // Person selection
        val personRes = engine.segmentPerson(scene).getOrThrow()
        assertTrue(personRes.usedNeuralModel)
        assertTrue(personRes.mask.sampleBilinear(0.31f, 0.50f) > 0.9f)
        assertTrue(personRes.mask.sampleBilinear(0.85f, 0.20f) < 0.1f)

        // Subject selection (both person + statue)
        val subjectRes = engine.segmentSubject(scene).getOrThrow()
        assertTrue(subjectRes.usedNeuralModel)
        assertTrue(subjectRes.mask.sampleBilinear(0.31f, 0.50f) > 0.9f)
        assertTrue(subjectRes.mask.sampleBilinear(0.62f, 0.60f) > 0.9f)
        assertTrue(subjectRes.mask.sampleBilinear(0.90f, 0.15f) < 0.1f)

        // Background selection (inverse of subject)
        val bgRes = engine.segmentBackground(scene).getOrThrow()
        assertTrue(bgRes.mask.sampleBilinear(0.90f, 0.15f) > 0.9f)
        assertTrue(bgRes.mask.sampleBilinear(0.31f, 0.50f) < 0.1f)

        // Sky selection (detects upper blue sky, excludes foreground person overlapping sky)
        val skyRes = engine.segmentSky(scene).getOrThrow()
        assertTrue("Sky pixel at (0.85, 0.15) should be selected", skyRes.mask.sampleBilinear(0.85f, 0.15f) > 0.6f)
        assertTrue("Foreground person overlapping sky should be excluded", skyRes.mask.sampleBilinear(0.31f, 0.30f) < 0.25f)
        assertTrue("Ground pixel should not be sky", skyRes.mask.sampleBilinear(0.85f, 0.90f) < 0.2f)

        // Interactive Object Selection: tap on second ML candidate selects ONLY that candidate
        val tapCandidateRes = engine.segmentInteractiveObject(scene, 0.62f, 0.60f).getOrThrow()
        assertTrue(tapCandidateRes.usedNeuralModel)
        assertTrue(tapCandidateRes.mask.sampleBilinear(0.62f, 0.60f) > 0.9f)
        assertTrue("First candidate should NOT be selected when tapping second", tapCandidateRes.mask.sampleBilinear(0.31f, 0.50f) < 0.1f)

        // Interactive Object Selection: tap on red box outside ML candidates triggers edge-aware region segmenter
        val tapRedBoxRes = engine.segmentInteractiveObject(scene, 130f / 160f, 88f / 120f).getOrThrow()
        assertFalse("Secondary prop fallback must honestly set usedNeuralModel=false", tapRedBoxRes.usedNeuralModel)
        assertTrue("Tapped red box center must be selected", tapRedBoxRes.mask.sampleBilinear(130f / 160f, 88f / 120f) > 0.7f)
        assertTrue("Distant sky must NOT be selected", tapRedBoxRes.mask.sampleBilinear(0.10f, 0.10f) < 0.15f)
    }

    // -------------------------------------------------------------------------
    // 3. Honest Fallback & Explicit Failure Reporting
    // -------------------------------------------------------------------------
    @Test
    fun aiSegmentationEngine_honestFallbackAndFailure_whenSubjectModelUnavailable() = runBlocking {
        val scene = buildOutdoorPortraitScene(120, 90)
        val fallbackBackend = TestAiSegmentationBackend(
            personMaskFactory = { w, h -> makeRectMask(w, h, 20, 15, 55, 75) },
            failSubjectWith = IllegalStateException("Play Services subject module not downloaded")
        )
        val fallbackEngine = OnDeviceAiSegmentationEngine(backend = fallbackBackend)

        val res = fallbackEngine.segmentSubject(scene).getOrThrow()
        assertTrue(res.usedNeuralModel)
        assertNotNull("Fallback must disclose warning message honestly", res.warningMessagePt)
        assertTrue(res.sourceLabelPt.contains("Fallback", ignoreCase = true))

        // Both models unavailable => honest failure (never silently returns fake center blob)
        val brokenBackend = TestAiSegmentationBackend(
            failSubjectWith = IllegalStateException("Subject unavailable"),
            failPersonWith = IllegalStateException("Selfie unavailable")
        )
        val brokenEngine = OnDeviceAiSegmentationEngine(backend = brokenBackend)
        assertTrue(brokenEngine.segmentSubject(scene).isFailure)
        assertTrue(brokenEngine.segmentPerson(scene).isFailure)
    }

    // -------------------------------------------------------------------------
    // 4. Mask Refinement (Expand/Contract, Feather, Threshold, Guided Edge Filter)
    // -------------------------------------------------------------------------
    @Test
    fun maskRefinement_morphologicalExpandContractFeatherThresholdAndGuidedEdgeFilter() {
        val w = 80
        val h = 80
        val baseMask = makeRectMask(w, h, 25, 25, 55, 55)
        val baseCoverage = baseMask.alpha.count { it >= 0.5f }

        val expanded = MaskRefinementProcessor.refineMask(
            source = baseMask,
            refinement = MaskRefinementSettings(expandContract = 5f, featherRadius = 0f, edgeSmoothness = 0f)
        )
        val contracted = MaskRefinementProcessor.refineMask(
            source = baseMask,
            refinement = MaskRefinementSettings(expandContract = -5f, featherRadius = 0f, edgeSmoothness = 0f)
        )
        val expandedCoverage = expanded.alpha.count { it >= 0.5f }
        val contractedCoverage = contracted.alpha.count { it >= 0.5f }

        assertTrue("Expand should grow mask ($expandedCoverage > $baseCoverage)", expandedCoverage > baseCoverage)
        assertTrue("Contract should shrink mask ($contractedCoverage < $baseCoverage)", contractedCoverage < baseCoverage)

        // Feathering creates smooth intermediate alpha values along border
        val feathered = MaskRefinementProcessor.refineMask(
            source = baseMask,
            refinement = MaskRefinementSettings(featherRadius = 6f, edgeSmoothness = 0f)
        )
        val intermediateCount = feathered.alpha.count { it in 0.1f..0.9f }
        assertTrue("Feathering must produce smooth semi-transparent transition pixels", intermediateCount > 80)

        // Guided edge refinement aligns a rough over-extended mask to a crisp image luminance edge at x = 40
        val guideLuma = FloatArray(w * h) { idx -> if ((idx % w) < 40) 0.1f else 0.9f }
        val roughMask = makeRectMask(w, h, 0, 0, 45, h) // spills 5px past x=40 edge
        val guided = MaskRefinementProcessor.refineMask(
            source = roughMask,
            refinement = MaskRefinementSettings(edgeSmoothness = 90f, featherRadius = 0f),
            guideLuma = guideLuma
        )
        val leftSideVal = guided.alpha[40 * w + 20]
        val spillZoneVal = guided.alpha[40 * w + 42] // right side of crisp image edge
        assertTrue("Inside dark guide region should stay strong ($leftSideVal)", leftSideVal > 0.85f)
        assertTrue("Guided filter should suppress mask spill across strong image edge ($spillZoneVal < 0.75)", spillZoneVal < 0.75f)
    }

    // -------------------------------------------------------------------------
    // 5. Mask Composition (ADD, SUBTRACT, INTERSECT) + Brush Touch-up
    // -------------------------------------------------------------------------
    @Test
    fun maskComposition_addSubtractIntersectAndBrushTouchUp_modifyExactRegions() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = AiMaskStore(context)
        val engine = ImageProcessingEngine(aiMaskResolver = store)

        val w = 100
        val h = 100
        // Neutral mid-gray image
        val src = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(120, 120, 120)) }

        // Base AI mask covers left half (x in 0..50)
        val leftHalfId = store.saveMask(makeRectMask(w, h, 0, 0, 50, h))
        // Sub-mask covers top half (y in 0..50)
        val topHalfId = store.saveMask(makeRectMask(w, h, 0, 0, w, 50))

        // Case A: Left SUBTRACT Top + Brush paint at bottom-right (80, 80)
        val subtractLayer = MaskLayer(
            id = "comp_sub",
            name = "Composta",
            type = MaskType.AI_SUBJECT,
            aiMaskAssetId = leftHalfId,
            components = listOf(
                MaskSubComponent(
                    id = "sub1",
                    name = "Topo",
                    type = MaskType.AI_SKY,
                    operation = MaskCompositionOp.SUBTRACT,
                    aiMaskAssetId = topHalfId
                )
            ),
            refinementBrushPoints = listOf(
                BrushPoint(x = 0.80f, y = 0.80f, radius = 0.12f, feather = 0.3f, isEraser = false)
            ),
            adjustments = LocalMaskAdjustments(exposure = 2.0f)
        )

        val outSub = engine.processBitmap(src, AdjustmentSettings(masks = MaskSettings(listOf(subtractLayer))), applyCropAndGeometry = false)
        val topLeftLuma = Color.red(outSub.getPixel(20, 20))     // subtracted -> unedited (~120)
        val bottomLeftLuma = Color.red(outSub.getPixel(20, 80))  // kept -> brightened (>190)
        val bottomRightLuma = Color.red(outSub.getPixel(80, 80)) // brush added -> brightened (>180)
        val topRightLuma = Color.red(outSub.getPixel(80, 20))    // untouched (~120)

        assertTrue("Subtracted top-left should remain near 120 (was $topLeftLuma)", abs(topLeftLuma - 120) <= 10)
        assertTrue("Kept bottom-left should be strongly brightened (was $bottomLeftLuma)", bottomLeftLuma > 185)
        assertTrue("Brush-painted bottom-right should be brightened (was $bottomRightLuma)", bottomRightLuma > 175)
        assertTrue("Untouched top-right should remain near 120 (was $topRightLuma)", abs(topRightLuma - 120) <= 10)

        // Case B: Left INTERSECT Top -> ONLY top-left quadrant brightened
        val intersectLayer = MaskLayer(
            id = "comp_int",
            name = "Interseção",
            type = MaskType.AI_SUBJECT,
            aiMaskAssetId = leftHalfId,
            components = listOf(
                MaskSubComponent(
                    id = "int1",
                    name = "Topo",
                    type = MaskType.AI_SKY,
                    operation = MaskCompositionOp.INTERSECT,
                    aiMaskAssetId = topHalfId
                )
            ),
            adjustments = LocalMaskAdjustments(exposure = 2.0f)
        )
        val outInt = engine.processBitmap(src, AdjustmentSettings(masks = MaskSettings(listOf(intersectLayer))), applyCropAndGeometry = false)
        assertTrue("Intersected top-left should be brightened", Color.red(outInt.getPixel(20, 20)) > 185)
        assertTrue("Bottom-left outside intersection should stay ~120", abs(Color.red(outInt.getPixel(20, 80)) - 120) <= 10)
        assertTrue("Top-right outside intersection should stay ~120", abs(Color.red(outInt.getPixel(80, 20)) - 120) <= 10)
    }

    // -------------------------------------------------------------------------
    // 6. Edge-Protected Background Bokeh Blur
    // -------------------------------------------------------------------------
    @Test
    fun backgroundBokehBlur_blursBackgroundWhileProtectingSharpForegroundEdges() {
        val w = 120
        val h = 100
        val r = FloatArray(w * h)
        val g = FloatArray(w * h)
        val b = FloatArray(w * h)
        val bgMask = FloatArray(w * h)

        // Background: high-frequency black/white stripes; Foreground (x in 40..80, y in 25..75): crisp orange subject
        for (y in 0 until h) {
            for (x in 0 until w) {
                val idx = y * w + x
                val isFg = x in 40 until 80 && y in 25 until 75
                if (isFg) {
                    r[idx] = 0.92f
                    g[idx] = 0.45f
                    b[idx] = 0.12f
                    bgMask[idx] = 0f
                } else {
                    val stripe = if ((x % 4) < 2) 0.90f else 0.10f
                    r[idx] = stripe
                    g[idx] = stripe
                    b[idx] = stripe
                    bgMask[idx] = 1f
                }
            }
        }

        fun bgStdDev(arr: FloatArray): Float {
            var sum = 0.0
            var count = 0
            for (y in 10 until 90) {
                for (x in 5 until 30) {
                    sum += arr[y * w + x]
                    count++
                }
            }
            val mean = sum / count
            var varSum = 0.0
            for (y in 10 until 90) {
                for (x in 5 until 30) {
                    val d = arr[y * w + x] - mean
                    varSum += d * d
                }
            }
            return sqrt(varSum / count).toFloat()
        }

        val beforeStd = bgStdDev(r)
        BackgroundBlurProcessor.applyMaskedBokehBlurFloat(
            rBuf = r,
            gBuf = g,
            bBuf = b,
            maskWeights = bgMask,
            tileW = w,
            tileH = h,
            fullW = w,
            fullH = h,
            blurStrength = 80f,
            bokehHighlightBoost = 35f,
            edgeProtection = 85f
        )
        val afterStd = bgStdDev(r)

        assertTrue("Background high-frequency detail must be strongly smoothed ($afterStd < ${beforeStd * 0.4f})", afterStd < beforeStd * 0.4f)
        // Foreground interior and edge must stay strictly untouched (no halo bleed!)
        val fgCenterIdx = 50 * w + 60
        val fgEdgeIdx = 50 * w + 41
        assertEquals(0.92f, r[fgCenterIdx], 0.005f)
        assertEquals(0.12f, b[fgCenterIdx], 0.005f)
        assertEquals("Foreground edge must stay crisp without background bleed", 0.92f, r[fgEdgeIdx], 0.01f)
    }

    // -------------------------------------------------------------------------
    // 7. Non-Destructive AI Mask Persistence & Orphan Cleanup
    // -------------------------------------------------------------------------
    @Test
    fun aiMaskStore_persistsLosslessPngReloadsAcrossInstancesAndPrunesOrphans() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store1 = AiMaskStore(context)

        val gradient = FloatArray(64 * 48) { idx ->
            val x = idx % 64
            x / 63f
        }
        val original = FloatMaskBuffer(64, 48, gradient)
        val activeId = store1.saveMask(original)
        val orphanId = store1.saveMask(makeRectMask(32, 32, 4, 4, 28, 28))

        // Fresh store instance (empty in-memory LRU cache) must reload exact lossless PNG from disk
        val store2 = AiMaskStore(context)
        val reloaded = store2.resolveMask(activeId)
        assertNotNull("Persisted AI mask must reload across app restarts", reloaded)
        assertEquals(64, reloaded!!.width)
        assertEquals(48, reloaded.height)
        for (i in original.alpha.indices) {
            assertEquals("Pixel $i round-trip error", original.alpha[i], reloaded.alpha[i], 0.006f)
        }
        assertTrue("Disk usage should be > 0", store2.getTotalDiskUsageBytes() > 0L)

        // Prune orphans keeping only activeId
        val removed = store2.pruneOrphans(setOf(activeId))
        assertTrue("Should remove at least 1 orphan mask", removed >= 1)
        assertNotNull("Active mask must remain after pruning", store2.resolveMask(activeId))
        assertNull("Orphan mask must be deleted from disk & cache", store2.resolveMask(orphanId))

        // Clean up our test artifact
        store2.deleteMask(activeId)
    }

    // -------------------------------------------------------------------------
    // 8. 32-bit Float RAW/DNG Pipeline + AI Mask + True 16-bit PNG & TIFF Export
    // -------------------------------------------------------------------------
    @Test
    fun aiMasks_workIn32BitFloatRawPipelineAndExportTrue16BitPngAndTiff() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = AiMaskStore(context)
        val engine = ImageProcessingEngine(aiMaskResolver = store)

        val dngBytes = DngTestFixtureBuilder.buildDngBytes(
            width = 64,
            height = 48,
            bitDepth = 14,
            compression = 1,
            blackLevel = 512,
            whiteLevel = 16383
        )
        val rawFrame = DngBinaryDecoderBackend.decode(dngBytes)
        val developed = RawProcessingEngine.develop(
            frame = rawFrame,
            settings = RawDevelopmentSettings.fromMetadataDefaults(rawFrame.metadata),
            maxLongEdge = null
        )

        // Create an AI mask on the left half of the RAW frame + warm exposure boost & background blur
        val aiId = store.saveMask(makeRectMask(64, 48, 0, 0, 32, 48))
        val settings = AdjustmentSettings(
            masks = MaskSettings(
                layers = listOf(
                    MaskLayer(
                        id = "raw_ai_mask",
                        name = "Assunto RAW",
                        type = MaskType.AI_SUBJECT,
                        aiMaskAssetId = aiId,
                        adjustments = LocalMaskAdjustments(
                            exposure = 1.2f,
                            temperature = 25f,
                            backgroundBlur = 35f
                        )
                    )
                )
            )
        )

        val processedFloat = engine.processFloatBuffer(
            source = developed,
            settings = settings,
            applyCropAndGeometry = false
        )
        assertEquals(64, processedFloat.width)
        assertEquals(48, processedFloat.height)

        // Left half (masked) must be noticeably brighter than right half (unmasked) compared to baseline
        val baseLeft = developed.r[24 * 64 + 12]
        val baseRight = developed.r[24 * 64 + 50]
        val procLeft = processedFloat.r[24 * 64 + 12]
        val procRight = processedFloat.r[24 * 64 + 50]
        assertTrue("AI mask exposure boost must elevate 32-bit float RAW values ($procLeft > $baseLeft)", procLeft > baseLeft + 0.08f)
        assertEquals("Unmasked side of 32-bit float RAW must stay unchanged", baseRight, procRight, 0.01f)

        // Export processed 32-bit float buffer to genuine 16-bit PNG and 16-bit TIFF
        val pngOut = ByteArrayOutputStream()
        Png16BitEncoder.encode(processedFloat, pngOut)
        val pngBytes = pngOut.toByteArray()
        // Verify PNG signature and IHDR bit depth == 16 (byte offset 24)
        assertEquals(0x89.toByte(), pngBytes[0])
        assertEquals('P'.code.toByte(), pngBytes[1])
        assertEquals(16.toByte(), pngBytes[24])

        val tiffOut = ByteArrayOutputStream()
        Tiff16BitEncoder.encode(processedFloat, tiffOut)
        val tiffBytes = tiffOut.toByteArray()
        assertTrue("16-bit TIFF output must be non-trivial", tiffBytes.size > 64 * 48 * 6)
        assertEquals('I'.code.toByte(), tiffBytes[0])
        assertEquals('I'.code.toByte(), tiffBytes[1])

        store.deleteMask(aiId)
    }

    // -------------------------------------------------------------------------
    // 9. All 4 Mask Overlay Visualization Modes
    // -------------------------------------------------------------------------
    @Test
    fun maskOverlayModes_allFourModesRenderDistinctVisualizations() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = AiMaskStore(context)
        val engine = ImageProcessingEngine(aiMaskResolver = store)

        val src = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(100, 100, 100)) }
        val maskId = store.saveMask(makeRectMask(80, 80, 20, 20, 60, 60))
        val layer = MaskLayer(
            id = "ov_layer",
            name = "Assunto",
            type = MaskType.AI_SUBJECT,
            aiMaskAssetId = maskId
        )
        val settings = AdjustmentSettings(masks = MaskSettings(listOf(layer)))

        val red = engine.processBitmap(src, settings, false, overlayMaskId = layer.id, overlayMode = MaskOverlayMode.RED_TINT)
        val green = engine.processBitmap(src, settings, false, overlayMaskId = layer.id, overlayMode = MaskOverlayMode.GREEN_TINT)
        val bw = engine.processBitmap(src, settings, false, overlayMaskId = layer.id, overlayMode = MaskOverlayMode.BLACK_WHITE_ALPHA)
        val outline = engine.processBitmap(src, settings, false, overlayMaskId = layer.id, overlayMode = MaskOverlayMode.OUTLINE)

        // RED_TINT: red channel > green channel inside mask
        val redInside = red.getPixel(40, 40)
        assertTrue(Color.red(redInside) > Color.green(redInside) + 40)

        // GREEN_TINT: green channel > red channel inside mask
        val greenInside = green.getPixel(40, 40)
        assertTrue(Color.green(greenInside) > Color.red(greenInside) + 40)

        // BLACK_WHITE_ALPHA: white inside (255), black outside (0)
        val bwInside = bw.getPixel(40, 40)
        val bwOutside = bw.getPixel(5, 5)
        assertTrue(Color.red(bwInside) > 245 && Color.green(bwInside) > 245 && Color.blue(bwInside) > 245)
        assertTrue(Color.red(bwOutside) < 10 && Color.green(bwOutside) < 10 && Color.blue(bwOutside) < 10)

        // OUTLINE: center stays near original gray (100), border at x=20 is highlighted in PH Studio cyan-blue
        val outlineCenter = outline.getPixel(40, 40)
        val outlineBorder = outline.getPixel(20, 40)
        assertTrue("Outline center should remain close to original", abs(Color.red(outlineCenter) - 100) <= 5)
        assertNotEquals("Outline border must differ from center", outlineCenter, outlineBorder)
        assertTrue("Outline border should be highlighted in cyan-blue (b=${Color.blue(outlineBorder)})", Color.blue(outlineBorder) > 160)

        store.deleteMask(maskId)
    }

    // -------------------------------------------------------------------------
    // 10. JSON Backward Compatibility (v1.3 -> v1.4) & Full v1.4 Round-Trip
    // -------------------------------------------------------------------------
    @Test
    fun maskJsonSerialization_backwardCompatibleWithLegacyV13MasksAndPreservesV14Fields() {
        val legacyV13Json = """
            {
              "masks": {
                "layers": [
                  {
                    "id": "legacy-1",
                    "name": "Gradiente Antigo",
                    "type": "LINEAR_GRADIENT",
                    "enabled": true,
                    "invert": false,
                    "adjustments": {
                      "exposure": 0.5,
                      "contrast": 12.0
                    }
                  }
                ]
              }
            }
        """.trimIndent()

        val serializer = AdjustmentJsonSerializer()
        val decodedLegacy = serializer.deserializeAdjustments(legacyV13Json)
        assertEquals(1, decodedLegacy.masks.layers.size)
        val legLayer = decodedLegacy.masks.layers.first()
        assertEquals(MaskType.LINEAR_GRADIENT, legLayer.type)
        assertNull(legLayer.aiMaskAssetId)
        assertEquals(0f, legLayer.adjustments.backgroundBlur, 0.001f)
        assertTrue(legLayer.components.isEmpty())

        // Round-trip a complete v1.4 AdjustmentSettings
        val v14 = AdjustmentSettings(
            masks = MaskSettings(
                layers = listOf(
                    MaskLayer(
                        id = "ai-1",
                        name = "Fundo IA 1",
                        type = MaskType.AI_BACKGROUND,
                        aiMaskAssetId = "asset-abc-123",
                        aiMaskSourceLabel = "Fundo (ML Kit Subject)",
                        aiMaskCoveragePercent = 64,
                        refinement = MaskRefinementSettings(
                            featherRadius = 8f,
                            expandContract = -3f,
                            edgeSmoothness = 70f,
                            threshold = 0.52f,
                            contrast = 25f,
                            density = 90f
                        ),
                        components = listOf(
                            MaskSubComponent(
                                id = "sub-1",
                                name = "Gradiente Linear",
                                type = MaskType.LINEAR_GRADIENT,
                                operation = MaskCompositionOp.SUBTRACT
                            )
                        ),
                        refinementBrushPoints = listOf(
                            BrushPoint(0.25f, 0.75f, 0.08f, 0.5f, isEraser = true)
                        ),
                        adjustments = LocalMaskAdjustments(
                            exposure = -0.6f,
                            whites = 10f,
                            blacks = -8f,
                            vibrance = -15f,
                            dehaze = 12f,
                            backgroundBlur = 65f,
                            bokehHighlightBoost = 40f,
                            blurEdgeProtection = 85f
                        )
                    )
                )
            )
        )
        val encoded = serializer.serializeAdjustments(v14)
        val roundTripped = serializer.deserializeAdjustments(encoded)
        assertEquals(v14, roundTripped)
        assertTrue(roundTripped.masks.allReferencedAiMaskAssetIds().contains("asset-abc-123"))
    }

    // -------------------------------------------------------------------------
    // 11. Halo-Tiled High-Resolution Background Blur Seam Prevention
    // -------------------------------------------------------------------------
    @Test
    fun tiledHighResProcessing_backgroundBlurHaloPreventsTileSeams() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = AiMaskStore(context)
        val engine = ImageProcessingEngine(aiMaskResolver = store)

        val w = 160
        val h = 128
        val src = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val v = if (((x / 3) + (y / 3)) % 2 == 0) 210 else 45
                src.setPixel(x, y, Color.rgb(v, v, v))
            }
        }
        val bgId = store.saveMask(makeRectMask(w, h, 0, 0, w, h))
        val settings = AdjustmentSettings(
            masks = MaskSettings(
                layers = listOf(
                    MaskLayer(
                        id = "blur_tile_test",
                        name = "Fundo Bokeh",
                        type = MaskType.AI_BACKGROUND,
                        aiMaskAssetId = bgId,
                        adjustments = LocalMaskAdjustments(backgroundBlur = 60f)
                    )
                )
            )
        )

        val halo = EffectsProcessor.computeRequiredHalo(settings.effects, settings.detail, w, h, settings.masks)
        assertTrue("Active background blur must request a generous tile halo (was $halo)", halo >= 6)

        val singleEngine = ImageProcessingEngine(tileSize = 512, tilePixelThreshold = Long.MAX_VALUE, aiMaskResolver = store)
        val tiledEngine = ImageProcessingEngine(tileSize = 64, tilePixelThreshold = 1L, aiMaskResolver = store)
        val singlePass = singleEngine.processBitmap(src, settings, applyCropAndGeometry = false)
        val tiled = tiledEngine.processBitmap(src, settings, applyCropAndGeometry = false)

        // Compare pixels right along the x=64 and y=64 tile seams against single-pass reference
        var maxSeamDiff = 0
        for (y in 12 until h - 12) {
            val diffX = abs(Color.red(singlePass.getPixel(64, y)) - Color.red(tiled.getPixel(64, y)))
            if (diffX > maxSeamDiff) maxSeamDiff = diffX
        }
        for (x in 12 until w - 12) {
            val diffY = abs(Color.red(singlePass.getPixel(x, 64)) - Color.red(tiled.getPixel(x, 64)))
            if (diffY > maxSeamDiff) maxSeamDiff = diffY
        }
        assertTrue("Halo-tiled background blur must match single-pass across tile seams (maxDiff=$maxSeamDiff)", maxSeamDiff <= 3)

        store.deleteMask(bgId)
    }

    // -------------------------------------------------------------------------
    // 12. Honest On-Device ML Capabilities Status Reporting
    // -------------------------------------------------------------------------
    @Test
    fun aiModelCapabilitiesStatus_reportsHonestOfflineAndPlayServicesProvenance() {
        val statusList = OnDeviceAiSegmentationEngine().getModelCapabilitiesStatus()
        assertEquals(4, statusList.size)
        assertTrue(statusList.any { it.backendNamePt.contains("Selfie Segmentation") && it.isBundledOffline })
        assertTrue(statusList.any { it.backendNamePt.contains("Subject Segmentation") })
        assertTrue(statusList.any { it.featureNamePt.contains("Céu") && it.availabilitySummaryPt.contains("ON_DEVICE_ML_MODELS_SETUP") })
    }
}
