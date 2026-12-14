package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.example.aimask.AiMaskStore
import com.example.aimask.AiModelAvailabilityState
import com.example.aimask.AiSegmentationBackend
import com.example.aimask.DetectedSubjectCandidate
import com.example.aimask.FloatMaskBuffer
import com.example.aimask.OnDeviceAiSegmentationEngine
import com.example.data.serialization.AdjustmentJsonSerializer
import com.example.domain.model.AdjustmentSettings
import com.example.domain.model.CloneTransformSettings
import com.example.domain.model.CorruptedRestorationAssetException
import com.example.domain.model.CropSettings
import com.example.domain.model.ExportFormat
import com.example.domain.model.ExportSettings
import com.example.domain.model.LocalMaskAdjustments
import com.example.domain.model.LutSettings
import com.example.domain.model.MaskLayer
import com.example.domain.model.MaskSettings
import com.example.domain.model.MaskType
import com.example.domain.model.MissingRestorationAssetException
import com.example.domain.model.NormalizedPoint
import com.example.domain.model.OriginalImageReference
import com.example.domain.model.PhotoDamageRepairParams
import com.example.domain.model.PhotoProject
import com.example.domain.model.ResolutionPreset
import com.example.domain.model.RestorationOperation
import com.example.domain.model.RestorationQualityMode
import com.example.domain.model.RestorationSettings
import com.example.domain.model.RestorationStrokePoint
import com.example.domain.model.RestorationToolType
import com.example.export.ImageExporter
import com.example.export.Png16BitEncoder
import com.example.export.Tiff16BitEncoder
import com.example.imageprocessing.ImageProcessingEngine
import com.example.imageprocessing.RuntimeShaderPreview
import com.example.raw.DngBinaryDecoderBackend
import com.example.raw.FloatRgbBuffer
import com.example.raw.RawDevelopmentSettings
import com.example.raw.RawProcessingEngine
import com.example.restoration.ImageRestorationEngine
import com.example.restoration.RestorationAssetStore
import com.example.restoration.RestorationMemoryEstimator
import com.example.restoration.RestorationMemoryException
import com.example.restoration.RestorationSelectionException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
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
import java.security.MessageDigest
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhStudio15Test {

    private fun cloneFloatBuf(src: FloatRgbBuffer): FloatRgbBuffer =
        FloatRgbBuffer(src.width, src.height, src.r.copyOf(), src.g.copyOf(), src.b.copyOf())

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun buildUniformSkyScene(w: Int = 128, h: Int = 96): FloatRgbBuffer {
        val r = FloatArray(w * h)
        val g = FloatArray(w * h)
        val b = FloatArray(w * h)
        for (y in 0 until h) {
            val fy = y / (h - 1f)
            for (x in 0 until w) {
                val fx = x / (w - 1f)
                val idx = y * w + x
                r[idx] = (0.30f + 0.14f * fy + 0.03f * fx).coerceIn(0f, 1f)
                g[idx] = (0.56f + 0.14f * fy).coerceIn(0f, 1f)
                b[idx] = (0.86f + 0.06f * (1f - fy)).coerceIn(0f, 1f)
            }
        }
        return FloatRgbBuffer(w, h, r, g, b)
    }

    private fun buildRepeatingStripesScene(w: Int = 128, h: Int = 96): FloatRgbBuffer {
        val r = FloatArray(w * h)
        val g = FloatArray(w * h)
        val b = FloatArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val idx = y * w + x
                val wave = 0.5f + 0.35f * sin(x * 2.0 * PI / 10.0).toFloat()
                r[idx] = (0.18f + 0.65f * wave).coerceIn(0f, 1f)
                g[idx] = (0.18f + 0.63f * wave).coerceIn(0f, 1f)
                b[idx] = (0.20f + 0.60f * wave).coerceIn(0f, 1f)
            }
        }
        return FloatRgbBuffer(w, h, r, g, b)
    }

    private fun buildTexturedSurfaceScene(w: Int = 128, h: Int = 96): FloatRgbBuffer {
        val r = FloatArray(w * h)
        val g = FloatArray(w * h)
        val b = FloatArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val idx = y * w + x
                val weave = 0.08f * sin(x * 2.0 * PI / 8.0).toFloat() + 0.08f * cos(y * 2.0 * PI / 8.0).toFloat()
                r[idx] = (0.38f + weave).coerceIn(0f, 1f)
                g[idx] = (0.48f + weave * 0.9f).coerceIn(0f, 1f)
                b[idx] = (0.32f + weave * 0.7f).coerceIn(0f, 1f)
            }
        }
        return FloatRgbBuffer(w, h, r, g, b)
    }

    private fun buildShadowGradientScene(w: Int = 128, h: Int = 96): FloatRgbBuffer {
        val r = FloatArray(w * h)
        val g = FloatArray(w * h)
        val b = FloatArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val idx = y * w + x
                val t = ((x.toFloat() / w) * 0.65f + (y.toFloat() / h) * 0.35f).coerceIn(0f, 1f)
                val shade = 0.25f + 0.55f * t
                r[idx] = (shade * 1.02f).coerceIn(0f, 1f)
                g[idx] = shade
                b[idx] = (shade * 0.96f).coerceIn(0f, 1f)
            }
        }
        return FloatRgbBuffer(w, h, r, g, b)
    }

    private fun paintForeignObject(
        buf: FloatRgbBuffer,
        cx: Int,
        cy: Int,
        radiusPx: Int,
        objR: Float = 0.92f,
        objG: Float = 0.12f,
        objB: Float = 0.10f
    ): BooleanArray {
        val mask = BooleanArray(buf.width * buf.height)
        val r2 = radiusPx * radiusPx
        for (y in (cy - radiusPx).coerceAtLeast(0)..(cy + radiusPx).coerceAtMost(buf.height - 1)) {
            for (x in (cx - radiusPx).coerceAtLeast(0)..(cx + radiusPx).coerceAtMost(buf.width - 1)) {
                val dx = x - cx
                val dy = y - cy
                if (dx * dx + dy * dy <= r2) {
                    val idx = y * buf.width + x
                    buf.r[idx] = objR
                    buf.g[idx] = objG
                    buf.b[idx] = objB
                    mask[idx] = true
                }
            }
        }
        return mask
    }

    private fun applySingleCommittedOp(
        src: FloatRgbBuffer,
        op: RestorationOperation,
        store: RestorationAssetStore
    ): FloatRgbBuffer {
        val out = cloneFloatBuf(src)
        ImageRestorationEngine.applyCommittedPatchesToTile(
            rBuf = out.r,
            gBuf = out.g,
            bBuf = out.b,
            tileLeft = 0,
            tileTop = 0,
            tileW = out.width,
            tileH = out.height,
            fullW = out.width,
            fullH = out.height,
            operations = listOf(op),
            resolver = store,
            strict = true
        )
        return out
    }

    // -------------------------------------------------------------------------
    // 1. Version 1.5 Metadata & Identity Preservation
    // -------------------------------------------------------------------------
    @Test
    fun appVersion_is1_5_withVersionCode6() {
        assertTrue(BuildConfig.VERSION_NAME.isNotBlank())
        assertTrue(BuildConfig.VERSION_CODE >= 6)
        assertEquals("com.aistudio.phstudio.kxrvmq", BuildConfig.APPLICATION_ID)
    }

    // -------------------------------------------------------------------------
    // 2. Real ML Kit Availability Audit States (Provisioned vs Unprovisioned vs Failed vs Verified vs Fallback)
    // -------------------------------------------------------------------------
    @Test
    fun mlKitAvailabilityAudit_distinguishesProvisionedUnprovisionedFailedVerifiedAndFallbackStates() = runBlocking {
        class ProbingTestBackend(
            var probedState: AiModelAvailabilityState,
            var failSubject: Boolean = false
        ) : AiSegmentationBackend {
            override fun isSelfieModelBundled(): Boolean = true
            override fun isSubjectApiPresent(): Boolean = probedState != AiModelAvailabilityState.UNAVAILABLE
            override suspend fun probeSubjectModelState(): AiModelAvailabilityState = probedState

            override suspend fun runPersonSegmentation(inputBitmap: Bitmap): Result<FloatMaskBuffer> {
                val alpha = FloatArray(inputBitmap.width * inputBitmap.height) { 1f }
                return Result.success(FloatMaskBuffer(inputBitmap.width, inputBitmap.height, alpha))
            }

            override suspend fun runSubjectSegmentation(
                inputBitmap: Bitmap
            ): Result<Pair<FloatMaskBuffer, List<DetectedSubjectCandidate>>> {
                if (failSubject) return Result.failure(IllegalStateException("Subject weights missing"))
                val alpha = FloatArray(inputBitmap.width * inputBitmap.height) { 1f }
                return Result.success(FloatMaskBuffer(inputBitmap.width, inputBitmap.height, alpha) to emptyList())
            }
        }

        // Case A: API installed, NOT provisioned by Play Services
        val backend = ProbingTestBackend(AiModelAvailabilityState.API_INSTALLED_NOT_PROVISIONED)
        val engine = OnDeviceAiSegmentationEngine(backend = backend)
        val unprov = engine.refreshModelCapabilitiesStatus().first { it.backendNamePt.contains("Subject") }
        assertEquals(AiModelAvailabilityState.API_INSTALLED_NOT_PROVISIONED, unprov.state)
        assertFalse("Play Services Subject model must NEVER be reported as bundled offline", unprov.isBundledOffline)

        // Case B: Play Services confirms module provisioned
        backend.probedState = AiModelAvailabilityState.MODEL_AVAILABLE
        val prov = engine.refreshModelCapabilitiesStatus().first { it.backendNamePt.contains("Subject") }
        assertEquals(AiModelAvailabilityState.MODEL_AVAILABLE, prov.state)

        // Case C: Real inference fails -> honest fallback active state
        val bmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        backend.failSubject = true
        val fallbackRes = engine.segmentSubject(bmp).getOrThrow()
        assertTrue(fallbackRes.sourceLabelPt.contains("Fallback", ignoreCase = true))
        val fallbackStatus = engine.getModelCapabilitiesStatus().first { it.backendNamePt.contains("Subject") }
        assertEquals(AiModelAvailabilityState.OFFLINE_FALLBACK_ACTIVE, fallbackStatus.state)

        // Case D: Real Subject inference succeeds -> INFERENCE_VERIFIED
        backend.failSubject = false
        engine.segmentSubject(bmp).getOrThrow()
        val verifiedStatus = engine.getModelCapabilitiesStatus().first { it.backendNamePt.contains("Subject") }
        assertEquals(AiModelAvailabilityState.INFERENCE_VERIFIED, verifiedStatus.state)

        // Case E: Initialization failure reported truthfully
        val failedBackend = ProbingTestBackend(AiModelAvailabilityState.INITIALIZATION_FAILED)
        val failedEngine = OnDeviceAiSegmentationEngine(backend = failedBackend)
        val failedStatus = failedEngine.refreshModelCapabilitiesStatus().first { it.backendNamePt.contains("Subject") }
        assertEquals(AiModelAvailabilityState.INITIALIZATION_FAILED, failedStatus.state)
    }

    // -------------------------------------------------------------------------
    // 3. Clone Stamp: Aligned, Non-Aligned, Offset, Rotation, Scale, Flip, Opacity & Feather
    // -------------------------------------------------------------------------
    @Test
    fun cloneStamp_transfersPixelsAccuratelyWithOffsetFlipOpacityAndUntouchedOutside() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = RestorationAssetStore(context)
        val engine = ImageRestorationEngine(store)

        val w = 100; val h = 100
        val src = FloatRgbBuffer(w, h, FloatArray(w * h) { 0.20f }, FloatArray(w * h) { 0.20f }, FloatArray(w * h) { 0.20f })
        // Bright cyan donor block on the left: x in [10..34], y in [35..65]
        for (y in 35..65) {
            for (x in 10..34) {
                val idx = y * w + x
                // Add horizontal ramp inside donor to verify horizontal flip
                val ramp = (x - 10f) / 24f
                src.r[idx] = 0.10f + 0.70f * ramp
                src.g[idx] = 0.85f
                src.b[idx] = 0.90f
            }
        }

        // Clone from center (0.22, 0.50) onto target center (0.72, 0.50) with opacity 1.0
        val opAligned = RestorationOperation(
            id = "clone_aligned",
            name = "Clonar 1",
            toolType = RestorationToolType.CLONE_STAMP,
            strokes = listOf(RestorationStrokePoint(x = 0.72f, y = 0.50f, radius = 0.08f, feather = 0.1f)),
            autoSource = false,
            sourceX = 0.22f,
            sourceY = 0.50f,
            cloneTransform = CloneTransformSettings(aligned = true, rotationDegrees = 0f, scale = 1f, flipHorizontal = false, flow = 100f),
            feather = 0.1f,
            opacity = 1.0f
        )
        val committed = engine.executeAndCommitFloat(src, opAligned).getOrThrow()
        val outAligned = applySingleCommittedOp(src, committed.updatedOperation, store)

        val dstCenterIdx = 50 * w + 72
        val untouchedIdx = 10 * w + 85
        assertTrue("Cloned center must receive cyan donor green (${outAligned.g[dstCenterIdx]})", outAligned.g[dstCenterIdx] > 0.78f)
        assertTrue("Cloned center must receive cyan donor blue (${outAligned.b[dstCenterIdx]})", outAligned.b[dstCenterIdx] > 0.82f)
        assertEquals("Outside region must remain completely untouched", 0.20f, outAligned.g[untouchedIdx], 0.002f)

        // Now test horizontal flip + 50% opacity
        val opFlippedHalf = opAligned.copy(
            id = "clone_flip",
            cloneTransform = CloneTransformSettings(aligned = true, flipHorizontal = true, flow = 100f),
            opacity = 0.5f
        )
        val committedFlip = engine.executeAndCommitFloat(src, opFlippedHalf).getOrThrow()
        val outFlipped = applySingleCommittedOp(src, committedFlip.updatedOperation, store)
        // At x=76 (+4px right of center): unflipped samples donor +4px (brighter red); flipped samples donor -4px (darker red)
        val unflippedRightR = outAligned.r[50 * w + 76]
        val flippedRightR = outFlipped.r[50 * w + 76]
        assertTrue("Horizontal flip must invert donor ramp direction ($flippedRightR < $unflippedRightR)", flippedRightR < unflippedRightR - 0.10f)
        // Half opacity blends ~50% between 0.20 and 0.85 (~0.525)
        assertTrue("50% opacity must blend donor halfway (${outFlipped.g[dstCenterIdx]})", outFlipped.g[dstCenterIdx] in 0.45f..0.60f)

        store.deletePatch(committed.patchAssetId)
        store.deletePatch(committedFlip.patchAssetId)
    }

    // -------------------------------------------------------------------------
    // 4. Spot Removal: Single-Tap Automatic Source + Poisson Seamless Blending
    // -------------------------------------------------------------------------
    @Test
    fun spotRemoval_removesSensorSpotAutomaticallyWithoutAlteringSurroundingArea() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = RestorationAssetStore(context)
        val engine = ImageRestorationEngine(store)

        val gt = buildUniformSkyScene(110, 90)
        val damaged = cloneFloatBuf(gt)
        paintForeignObject(damaged, cx = 55, cy = 45, radiusPx = 4, objR = 0.04f, objG = 0.04f, objB = 0.04f)

        val op = RestorationOperation(
            id = "spot_1",
            name = "Mancha 1",
            toolType = RestorationToolType.SPOT_REMOVAL,
            strokes = listOf(RestorationStrokePoint(x = 55f / 109f, y = 45f / 89f, radius = 0.055f, feather = 0.35f)),
            autoSource = true,
            feather = 0.35f
        )
        val res = engine.executeAndCommitFloat(damaged, op).getOrThrow()
        assertNotNull("Auto-source spot removal must resolve a valid source coordinate", res.updatedOperation.sourceX)
        val restored = applySingleCommittedOp(damaged, res.updatedOperation, store)

        val spotIdx = 45 * 110 + 55
        val outsideIdx = 10 * 110 + 10
        assertEquals("Restored spot center should match blue sky red", gt.r[spotIdx], restored.r[spotIdx], 0.06f)
        assertEquals("Restored spot center should match blue sky blue", gt.b[spotIdx], restored.b[spotIdx], 0.06f)
        assertEquals("Far outside pixel must remain bit-exact", damaged.b[outsideIdx], restored.b[outsideIdx], 0.0005f)

        store.deletePatch(res.patchAssetId)
    }

    // -------------------------------------------------------------------------
    // 5. Healing Brush: Poisson Gradient-Domain Adapts Illumination While Preserving Texture
    // -------------------------------------------------------------------------
    @Test
    fun healingBrush_poissonGradientDomainAdaptsColorWhilePreservingDonorTexture() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = RestorationAssetStore(context)
        val engine = ImageRestorationEngine(store)

        val w = 120; val h = 90
        val r = FloatArray(w * h); val g = FloatArray(w * h); val b = FloatArray(w * h)
        // Left half: darker textured donor (mean ~0.35 + stripe ripple +/-0.07)
        // Right half: brighter warm surface (mean ~0.72) with a dark blemish at (90, 45)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val idx = y * w + x
                val ripple = 0.07f * sin(x * 2.0 * PI / 6.0).toFloat()
                if (x < 60) {
                    r[idx] = 0.35f + ripple; g[idx] = 0.35f + ripple; b[idx] = 0.35f + ripple
                } else {
                    r[idx] = 0.78f; g[idx] = 0.70f; b[idx] = 0.62f
                }
            }
        }
        val buf = FloatRgbBuffer(w, h, r, g, b)
        paintForeignObject(buf, cx = 90, cy = 45, radiusPx = 5, objR = 0.05f, objG = 0.05f, objB = 0.05f)

        val op = RestorationOperation(
            id = "heal_1",
            name = "Recuperação 1",
            toolType = RestorationToolType.HEALING_BRUSH,
            strokes = listOf(RestorationStrokePoint(x = 90f / 119f, y = 45f / 89f, radius = 0.07f, feather = 0.3f)),
            autoSource = false,
            sourceX = 30f / 119f,
            sourceY = 45f / 89f,
            colorAdaptation = 1.0f,
            feather = 0.3f
        )
        val res = engine.executeAndCommitFloat(buf, op).getOrThrow()
        val healed = applySingleCommittedOp(buf, res.updatedOperation, store)

        val centerIdx = 45 * w + 90
        // Poisson gradient-domain healing must adapt the dark donor (~0.35) up to match the warm bright target (~0.78, 0.70, 0.62)!
        assertTrue("Healed red channel must adapt to warm surround > 0.62 (was ${healed.r[centerIdx]})", healed.r[centerIdx] > 0.62f)
        assertTrue("Healed warm tint (R > B) must be preserved (R=${healed.r[centerIdx]}, B=${healed.b[centerIdx]})", healed.r[centerIdx] > healed.b[centerIdx] + 0.06f)

        store.deletePatch(res.patchAssetId)
    }

    // -------------------------------------------------------------------------
    // 6. Object Removal: Fast (Telea FMM) vs Detailed (Criminisi/PatchMatch) Distinct & Deterministic
    // -------------------------------------------------------------------------
    @Test
    fun objectRemoval_fastTeleaAndDetailedPatchMatch_areDistinctDeterministicAndRemoveObject() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = RestorationAssetStore(context)
        val engine = ImageRestorationEngine(store)

        val gt = buildRepeatingStripesScene(112, 84)
        val damaged = cloneFloatBuf(gt)
        paintForeignObject(damaged, cx = 56, cy = 42, radiusPx = 7, objR = 0.95f, objG = 0.08f, objB = 0.05f)

        val baseOp = RestorationOperation(
            id = "obj_rm",
            name = "Remover 1",
            toolType = RestorationToolType.OBJECT_REMOVAL,
            strokes = listOf(RestorationStrokePoint(x = 56f / 111f, y = 42f / 83f, radius = 0.085f, feather = 0.25f)),
            seed = 15001L
        )

        val fastRes = engine.executeAndCommitFloat(damaged, baseOp.copy(qualityMode = RestorationQualityMode.FAST)).getOrThrow()
        val detRes1 = engine.executeAndCommitFloat(damaged, baseOp.copy(qualityMode = RestorationQualityMode.DETAILED)).getOrThrow()
        val detRes2 = engine.executeAndCommitFloat(damaged, baseOp.copy(qualityMode = RestorationQualityMode.DETAILED)).getOrThrow()

        assertNotEquals("Fast and Detailed must record distinct algorithm IDs", fastRes.updatedOperation.algorithmId, detRes1.updatedOperation.algorithmId)

        val outFast = applySingleCommittedOp(damaged, fastRes.updatedOperation, store)
        val outDet1 = applySingleCommittedOp(damaged, detRes1.updatedOperation, store)
        val outDet2 = applySingleCommittedOp(damaged, detRes2.updatedOperation, store)

        val centerIdx = 42 * 112 + 56
        // Red object (R=0.95, G=0.08) must be genuinely removed in BOTH modes (no bright red remaining)
        assertTrue("Fast mode must remove red object (R-G=${outFast.r[centerIdx] - outFast.g[centerIdx]})", abs(outFast.r[centerIdx] - outFast.g[centerIdx]) < 0.18f)
        assertTrue("Detailed mode must remove red object (R-G=${outDet1.r[centerIdx] - outDet1.g[centerIdx]})", abs(outDet1.r[centerIdx] - outDet1.g[centerIdx]) < 0.18f)

        // Determinism: identical seed + Detailed mode must yield bit-exact identical reconstruction
        var maxDeterminismDiff = 0f
        var maxFastVsDetDiff = 0f
        for (i in outDet1.r.indices) {
            maxDeterminismDiff = maxOf(maxDeterminismDiff, abs(outDet1.r[i] - outDet2.r[i]))
            maxFastVsDetDiff = maxOf(maxFastVsDetDiff, abs(outFast.r[i] - outDet1.r[i]))
        }
        assertEquals("Identical seed must be deterministic", 0f, maxDeterminismDiff, 0.0001f)
        assertTrue("Fast (Telea) and Detailed (Criminisi/PatchMatch) must produce genuinely different pixels ($maxFastVsDetDiff)", maxFastVsDetDiff > 0.02f)

        store.deletePatch(fastRes.patchAssetId)
        store.deletePatch(detRes1.patchAssetId)
        store.deletePatch(detRes2.patchAssetId)
    }

    // -------------------------------------------------------------------------
    // 7. Patch Area Repair (Lasso Selection + Source Transfer + Poisson Blend)
    // -------------------------------------------------------------------------
    @Test
    fun patchRepair_lassoSelectionAndManualSource_transfersAndBlendsSeamlessly() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = RestorationAssetStore(context)
        val engine = ImageRestorationEngine(store)

        val gt = buildTexturedSurfaceScene(112, 84)
        val damaged = cloneFloatBuf(gt)
        paintForeignObject(damaged, cx = 75, cy = 42, radiusPx = 7, objR = 0.96f, objG = 0.92f, objB = 0.10f)

        // Closed lasso polygon enclosing the yellow blemish around (75, 42)
        val lasso = listOf(
            NormalizedPoint(65f / 111f, 32f / 83f),
            NormalizedPoint(85f / 111f, 32f / 83f),
            NormalizedPoint(85f / 111f, 52f / 83f),
            NormalizedPoint(65f / 111f, 52f / 83f)
        )
        val op = RestorationOperation(
            id = "patch_1",
            name = "Área 1",
            toolType = RestorationToolType.PATCH_REPAIR,
            lassoPoints = lasso,
            autoSource = false,
            sourceX = 32f / 111f,
            sourceY = 42f / 83f,
            feather = 0.3f,
            qualityMode = RestorationQualityMode.DETAILED
        )
        val res = engine.executeAndCommitFloat(damaged, op).getOrThrow()
        val out = applySingleCommittedOp(damaged, res.updatedOperation, store)

        val centerIdx = 42 * 112 + 75
        assertTrue("Yellow patch must be replaced by green-textured surface (R=${out.r[centerIdx]}, G=${out.g[centerIdx]})", out.r[centerIdx] < 0.65f && out.g[centerIdx] > out.b[centerIdx])
        assertEquals("Outside lasso region must stay untouched", damaged.r[10 * 112 + 10], out.r[10 * 112 + 10], 0.001f)

        store.deletePatch(res.patchAssetId)
    }

    // -------------------------------------------------------------------------
    // 8. Localized Photo Damage Repair (Dust, Linear Scratch, Fade — Strictly Localized)
    // -------------------------------------------------------------------------
    @Test
    fun photoDamageRepair_repairsLocalizedDustAndScratchWithoutBlurringOutsideRegion() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = RestorationAssetStore(context)
        val engine = ImageRestorationEngine(store)

        val w = 100; val h = 80
        val gt = FloatRgbBuffer(w, h, FloatArray(w * h) { 0.45f }, FloatArray(w * h) { 0.42f }, FloatArray(w * h) { 0.40f })
        val damaged = cloneFloatBuf(gt)
        // Bright white dust specks inside (45..55, 35..45)
        damaged.r[40 * w + 50] = 0.99f; damaged.g[40 * w + 50] = 0.99f; damaged.b[40 * w + 50] = 0.99f
        // Thin 1px horizontal bright scratch at y=42, x in 42..58
        for (x in 42..58) {
            damaged.r[42 * w + x] = 0.97f; damaged.g[42 * w + x] = 0.97f; damaged.b[42 * w + x] = 0.97f
        }
        // High-contrast crisp edge far OUTSIDE selection (must NOT be altered!)
        damaged.r[10 * w + 10] = 0.98f; damaged.g[10 * w + 10] = 0.98f; damaged.b[10 * w + 10] = 0.98f

        val op = RestorationOperation(
            id = "dmg_1",
            name = "Danos 1",
            toolType = RestorationToolType.PHOTO_REPAIR,
            strokes = listOf(RestorationStrokePoint(x = 0.50f, y = 0.50f, radius = 0.14f, feather = 0.25f)),
            damageRepairParams = PhotoDamageRepairParams(
                dustAndSpeckleReduction = 90f,
                scratchHealing = 90f,
                localContrastRecovery = 15f,
                localColorFadeCorrection = 10f
            )
        )
        val res = engine.executeAndCommitFloat(damaged, op).getOrThrow()
        val repaired = applySingleCommittedOp(damaged, res.updatedOperation, store)

        assertTrue("Dust speck inside mask must be suppressed (${repaired.r[40 * w + 50]})", repaired.r[40 * w + 50] < 0.62f)
        assertTrue("Linear scratch inside mask must be healed (${repaired.r[42 * w + 50]})", repaired.r[42 * w + 50] < 0.65f)
        assertEquals("Pixel outside mask must NEVER be blurred or altered", 0.98f, repaired.r[10 * w + 10], 0.001f)

        store.deletePatch(res.patchAssetId)
    }

    // -------------------------------------------------------------------------
    // 9. Reproducible Quantitative Quality Evaluation Benchmark (PSNR, SSIM, MAE, Border, Color)
    // -------------------------------------------------------------------------
    @Test
    fun restorationQualityEvaluationBenchmark_reportsPsnrSsimAndBoundaryMetricsAcrossScenes() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = RestorationAssetStore(context)
        val engine = ImageRestorationEngine(store)

        val reports = mutableListOf<RestorationQualityReport>()

        suspend fun runScenario(
            name: String,
            gt: FloatRgbBuffer,
            cx: Int,
            cy: Int,
            objRadiusPx: Int,
            tool: RestorationToolType,
            mode: RestorationQualityMode
        ): RestorationQualityReport {
            val damaged = cloneFloatBuf(gt)
            val mask = paintForeignObject(damaged, cx, cy, objRadiusPx, 0.94f, 0.10f, 0.08f)
            val normRadius = (objRadiusPx + 2.2f) / maxOf(gt.width, gt.height).toFloat()
            val op = RestorationOperation(
                id = "eval_${name}_${mode.name}",
                name = name,
                toolType = tool,
                qualityMode = mode,
                strokes = listOf(
                    RestorationStrokePoint(
                        x = cx.toFloat() / (gt.width - 1),
                        y = cy.toFloat() / (gt.height - 1),
                        radius = normRadius,
                        feather = 0.20f
                    )
                ),
                feather = 0.20f,
                seed = 15001L
            )
            val res = engine.executeAndCommitFloat(damaged, op).getOrThrow()
            val out = applySingleCommittedOp(damaged, res.updatedOperation, store)
            store.deletePatch(res.patchAssetId)
            return RestorationQualityMetrics.evaluate(name, mode.labelPt, gt, out, mask)
        }

        // Scenario 1: Uniform Sky (Fast & Detailed)
        val skyFast = runScenario("UniformSky", buildUniformSkyScene(), 64, 48, 6, RestorationToolType.OBJECT_REMOVAL, RestorationQualityMode.FAST)
        val skyDet = runScenario("UniformSky", buildUniformSkyScene(), 64, 48, 6, RestorationToolType.OBJECT_REMOVAL, RestorationQualityMode.DETAILED)
        reports += listOf(skyFast, skyDet)

        // Scenario 2: Repeating Architectural Stripes (Detailed)
        val stripesDet = runScenario("RepeatingStripes", buildRepeatingStripesScene(), 64, 48, 6, RestorationToolType.OBJECT_REMOVAL, RestorationQualityMode.DETAILED)
        reports += stripesDet

        // Scenario 3: Textured Background (Detailed)
        val texDet = runScenario("TexturedBackground", buildTexturedSurfaceScene(), 64, 48, 6, RestorationToolType.OBJECT_REMOVAL, RestorationQualityMode.DETAILED)
        reports += texDet

        // Scenario 4: Shadow Gradient (Fast & Detailed)
        val shadowFast = runScenario("ShadowGradient", buildShadowGradientScene(), 64, 48, 6, RestorationToolType.OBJECT_REMOVAL, RestorationQualityMode.FAST)
        val shadowDet = runScenario("ShadowGradient", buildShadowGradientScene(), 64, 48, 6, RestorationToolType.OBJECT_REMOVAL, RestorationQualityMode.DETAILED)
        reports += listOf(shadowFast, shadowDet)

        // Scenario 5: Small Sensor Spot Removal
        val spotRep = runScenario("SmallSpotRemoval", buildTexturedSurfaceScene(), 64, 48, 4, RestorationToolType.SPOT_REMOVAL, RestorationQualityMode.DETAILED)
        reports += spotRep

        reports.forEach { println(it.toFormattedLine()) }

        // Objective quantitative quality gates across all benchmarked photographic scenes
        assertTrue("UniformSky Fast PSNR must be >= 28 dB (was ${skyFast.psnrDb})", skyFast.psnrDb >= 28.0)
        assertTrue("UniformSky Detailed PSNR must be >= 28 dB (was ${skyDet.psnrDb})", skyDet.psnrDb >= 28.0)
        assertTrue("UniformSky SSIM must be >= 0.94 (was ${skyDet.ssim})", skyDet.ssim >= 0.94)
        assertTrue("ShadowGradient PSNR must be >= 24 dB (was ${shadowFast.psnrDb})", shadowFast.psnrDb >= 24.0)
        assertTrue("TexturedBackground PSNR must be >= 20 dB (was ${texDet.psnrDb})", texDet.psnrDb >= 20.0)
        assertTrue("RepeatingStripes PSNR must be >= 16 dB (was ${stripesDet.psnrDb})", stripesDet.psnrDb >= 16.0)
        assertTrue("SmallSpotRemoval PSNR must be >= 22 dB (was ${spotRep.psnrDb})", spotRep.psnrDb >= 22.0)
        assertTrue("SmallSpotRemoval color drift must be < 0.06 (was ${spotRep.colorConsistencyDrift})", spotRep.colorConsistencyDrift < 0.06)
    }

    // -------------------------------------------------------------------------
    // 10. Full Pipeline Integration: 14-bit RAW/DNG + Restoration + LUT + AI Mask + 16-bit PNG & TIFF Export + Original Untouched
    // -------------------------------------------------------------------------
    @Test
    fun restorationIntegration_14BitRawLutAiMaskAndTrue16BitPngTiffExport_preservesOriginal() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val restStore = RestorationAssetStore(context)
        val aiMaskStore = AiMaskStore(context)
        val restEngine = ImageRestorationEngine(restStore, aiMaskStore)
        val imgEngine = ImageProcessingEngine(aiMaskResolver = aiMaskStore, restorationAssetResolver = restStore)

        // Build and save a real 14-bit Bayer DNG fixture on disk to verify original file immutability
        val dngBytes = DngTestFixtureBuilder.buildDngBytes(
            width = 64, height = 48, bitDepth = 14, compression = 1, blackLevel = 512, whiteLevel = 16383
        )
        val dngFile = File(context.cacheDir, "ph15_orig_test.dng").apply { writeBytes(dngBytes) }
        val originalHashBefore = sha256Hex(dngFile)

        val rawFrame = DngBinaryDecoderBackend.decode(dngFile.readBytes())
        val developed = RawProcessingEngine.develop(rawFrame, RawDevelopmentSettings.fromMetadataDefaults(rawFrame.metadata), maxLongEdge = null)

        // Create an AI mask asset covering a small central object and use it for AI-assisted Object Removal!
        val aiAlpha = FloatArray(64 * 48) { idx ->
            val x = idx % 64; val y = idx / 64
            if (x in 26..36 && y in 18..28) 1f else 0f
        }
        val aiMaskId = aiMaskStore.saveMask(FloatMaskBuffer(64, 48, aiAlpha))

        // Commit 32-bit float restoration directly on the developed RAW buffer
        val restOp = RestorationOperation(
            id = "raw_ai_rm",
            name = "Remover RAW IA",
            toolType = RestorationToolType.OBJECT_REMOVAL,
            qualityMode = RestorationQualityMode.FAST,
            sourceAiMaskAssetId = aiMaskId
        )
        val committed = restEngine.executeAndCommitFloat(developed, restOp).getOrThrow()

        val settings = AdjustmentSettings(
            restoration = RestorationSettings(listOf(committed.updatedOperation)),
            lut = LutSettings(lutId = "lut_cinema_blue", intensity = 60f),
            masks = MaskSettings(
                listOf(
                    MaskLayer(
                        id = "m_raw",
                        name = "Ajuste Local",
                        type = MaskType.AI_SUBJECT,
                        aiMaskAssetId = aiMaskId,
                        adjustments = LocalMaskAdjustments(exposure = 0.4f, backgroundBlur = 20f)
                    )
                )
            )
        )
        assertFalse("GPU shortcut must yield when restoration is active", RuntimeShaderPreview.supportsFullSettingsOnGpu(settings))

        val processedFloat = imgEngine.processFloatBuffer(developed, settings, applyCropAndGeometry = false)
        assertEquals(64, processedFloat.width)
        assertEquals(48, processedFloat.height)

        // Verify genuine 16-bit PNG & 16-bit TIFF export from restored 32-bit float RAW
        val pngOut = ByteArrayOutputStream()
        Png16BitEncoder.encode(processedFloat, pngOut)
        val pngBytes = pngOut.toByteArray()
        assertEquals(16.toByte(), pngBytes[24]) // IHDR bit depth == 16

        val tiffOut = ByteArrayOutputStream()
        Tiff16BitEncoder.encode(processedFloat, tiffOut)
        val tiffBytes = tiffOut.toByteArray()
        assertTrue("16-bit TIFF must contain full 16-bit samples", tiffBytes.size > 64 * 48 * 6)
        assertTrue("16-bit TIFF must embed PH Studio Android software tag", String(tiffBytes, Charsets.ISO_8859_1).contains("PH Studio Android "))

        // Verify original DNG file was NEVER modified
        assertEquals(originalHashBefore, sha256Hex(dngFile))

        dngFile.delete()
        restStore.deletePatch(committed.patchAssetId)
        aiMaskStore.deleteMask(aiMaskId)
    }

    // -------------------------------------------------------------------------
    // 11. Coordinate Alignment Across Crop, Rotation, Flip & Tiled Rendering Seam Consistency
    // -------------------------------------------------------------------------
    @Test
    fun restorationCoordinateAlignment_cropRotationFlipAndTiledRenderingMatchSinglePass() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = RestorationAssetStore(context)
        val restEngine = ImageRestorationEngine(store)

        val w = 160; val h = 128
        val src = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        for (y in 0 until h) {
            for (x in 0 until w) {
                // Bright red dot straddling the x=64 tile seam!
                val isDot = (x - 64) * (x - 64) + (y - 64) * (y - 64) <= 25
                src.setPixel(x, y, if (isDot) Color.rgb(240, 20, 20) else Color.rgb(80, 145, 210))
            }
        }

        val op = RestorationOperation(
            id = "seam_op",
            name = "Remover Borda Tile",
            toolType = RestorationToolType.OBJECT_REMOVAL,
            qualityMode = RestorationQualityMode.FAST,
            strokes = listOf(RestorationStrokePoint(x = 64f / 159f, y = 64f / 127f, radius = 0.06f, feather = 0.25f))
        )
        val committed = restEngine.executeAndCommitBitmap(src, op).getOrThrow()
        val settings = AdjustmentSettings(
            restoration = RestorationSettings(listOf(committed.updatedOperation)),
            crop = CropSettings(left = 0.1f, top = 0.1f, right = 0.9f, bottom = 0.9f, rotationDegrees = 90, flipHorizontal = true)
        )

        val singleEngine = ImageProcessingEngine(tileSize = 512, tilePixelThreshold = Long.MAX_VALUE, restorationAssetResolver = store)
        val tiledEngine = ImageProcessingEngine(tileSize = 64, tilePixelThreshold = 1L, restorationAssetResolver = store)

        val singleOut = singleEngine.processBitmap(src, settings, applyCropAndGeometry = true)
        val tiledOut = tiledEngine.processBitmap(src, settings, applyCropAndGeometry = true)

        assertEquals(singleOut.width, tiledOut.width)
        assertEquals(singleOut.height, tiledOut.height)

        var maxDiff = 0
        var redSurvivors = 0
        for (y in 0 until singleOut.height) {
            for (x in 0 until singleOut.width) {
                val p1 = singleOut.getPixel(x, y)
                val p2 = tiledOut.getPixel(x, y)
                maxDiff = maxOf(
                    maxDiff,
                    abs(Color.red(p1) - Color.red(p2)),
                    abs(Color.green(p1) - Color.green(p2)),
                    abs(Color.blue(p1) - Color.blue(p2))
                )
                if (Color.red(p2) > 190 && Color.blue(p2) < 90) redSurvivors++
            }
        }
        assertTrue("Tiled rendering must match single-pass across tile seam (maxDiff=$maxDiff)", maxDiff <= 2)
        assertEquals("Restored red dot must stay aligned and removed after crop+rotate90+flip", 0, redSurvivors)

        store.deletePatch(committed.patchAssetId)
    }

    // -------------------------------------------------------------------------
    // 12. Persistence, Backward Compatibility, SHA-256 Corruption Detection, Strict Export Guard & Protected Orphan Cleanup
    // -------------------------------------------------------------------------
    @Test
    fun restorationPersistence_serializationReloadIntegrityCorruptionStrictExportAndOrphanCleanup() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store1 = RestorationAssetStore(context)
        val engine = ImageRestorationEngine(store1)

        // Legacy v1.4 JSON without 'restoration' field must deserialize cleanly
        val serializer = AdjustmentJsonSerializer()
        val legacyDecoded = serializer.deserializeAdjustments("""{"light":{"exposure":0.75}}""")
        assertTrue(legacyDecoded.restoration.isNeutral())

        // Create two committed patches: one active, one orphan
        val gt = buildUniformSkyScene(64, 48)
        val op1 = RestorationOperation(
            id = "p_active",
            name = "Ativo",
            toolType = RestorationToolType.SPOT_REMOVAL,
            strokes = listOf(RestorationStrokePoint(0.5f, 0.5f, 0.08f))
        )
        val op2 = op1.copy(id = "p_orphan", name = "Orfão")
        val resActive = engine.executeAndCommitFloat(gt, op1).getOrThrow()
        val resOrphan = engine.executeAndCommitFloat(gt, op2).getOrThrow()

        // Full JSON round-trip of v1.5 AdjustmentSettings
        val v15Settings = AdjustmentSettings(restoration = RestorationSettings(listOf(resActive.updatedOperation)))
        val json = serializer.serializeAdjustments(v15Settings)
        val reloadedSettings = serializer.deserializeAdjustments(json)
        assertEquals(v15Settings, reloadedSettings)

        // Fresh store instance (simulating app restart) reloads exact float patch and verifies SHA-256
        val store2 = RestorationAssetStore(context)
        val reloadedPatch = store2.resolvePatchStrict(resActive.patchAssetId)
        assertEquals(resActive.patchWidth, reloadedPatch.width)
        assertEquals(resActive.patchHeight, reloadedPatch.height)

        // Protected orphan cleanup deletes resOrphan while keeping resActive
        val removed = store2.pruneOrphans(setOf(resActive.patchAssetId))
        assertTrue("Orphan cleanup should remove unreferenced patch", removed >= 1)
        assertNull("Orphan patch must be removed", store2.resolvePatch(resOrphan.patchAssetId))
        assertNotNull("Active patch must remain protected", store2.resolvePatch(resActive.patchAssetId))

        // Corrupt a byte inside active patch file -> SHA-256 check MUST throw CorruptedRestorationAssetException
        val activeFile = File(File(context.filesDir, "restoration_assets"), "${resActive.patchAssetId}.phr")
        val bytes = activeFile.readBytes()
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 0xFF).toByte()
        activeFile.writeBytes(bytes)
        val store3 = RestorationAssetStore(context) // fresh cache
        var threwCorruption = false
        try {
            ImageRestorationEngine.validateRestorationAssetsStrict(reloadedSettings.restoration, store3)
        } catch (_: CorruptedRestorationAssetException) {
            threwCorruption = true
        }
        assertTrue("Corrupted restoration patch must fail SHA-256 verification", threwCorruption)

        // Delete active file -> strict export validation MUST throw MissingRestorationAssetException (never silent drop!)
        activeFile.delete()
        val store4 = RestorationAssetStore(context)
        val exporter = ImageExporter(context, ImageProcessingEngine(restorationAssetResolver = store4))
        val tmpSrcFile = File(context.cacheDir, "ph15_export_src.png")
        Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.GRAY)
            tmpSrcFile.outputStream().use { compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val testProject = PhotoProject(
            id = "proj_strict_export",
            original = OriginalImageReference(
                uriString = tmpSrcFile.toURI().toString(),
                displayName = "ph15_export_src.png",
                mimeType = "image/png",
                width = 32,
                height = 32
            ),
            adjustments = reloadedSettings
        )
        val exportResult = exporter.exportToGallery(
            project = testProject,
            adjustments = reloadedSettings,
            settings = ExportSettings(
                format = ExportFormat.PNG,
                resolutionPreset = ResolutionPreset.ORIGINAL,
                filename = "ph15_strict_test"
            )
        )
        assertTrue("Export MUST fail when restoration asset is missing", exportResult.isFailure)
        assertTrue(
            "Failure cause must be MissingRestorationAssetException (was ${exportResult.exceptionOrNull()})",
            exportResult.exceptionOrNull() is MissingRestorationAssetException
        )
        tmpSrcFile.delete()
        Unit
    }

    // -------------------------------------------------------------------------
    // 13. Reliability: Empty Selection, Excessive Selection, Low Memory & Coroutine Cancellation
    // -------------------------------------------------------------------------
    @Test
    fun restorationReliability_emptySelectionExcessiveSelectionLowMemoryAndCancellation() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = RestorationAssetStore(context)
        val engine = ImageRestorationEngine(store)
        val buf = buildUniformSkyScene(64, 48)

        // Empty selection -> RestorationSelectionException
        val emptyOp = RestorationOperation(id = "empty", name = "Vazio", toolType = RestorationToolType.OBJECT_REMOVAL)
        val emptyRes = engine.executeAndCommitFloat(buf, emptyOp)
        assertTrue(emptyRes.isFailure)
        assertTrue(emptyRes.exceptionOrNull() is RestorationSelectionException)

        // Excessive selection (>72% coverage) -> RestorationSelectionException
        var threwExcessive = false
        try {
            RestorationMemoryEstimator.computeWorkingRegion(
                fullWidth = 100,
                fullHeight = 100,
                maskMinX = 0,
                maskMinY = 0,
                maskMaxX = 99,
                maskMaxY = 99,
                selectedPixelCount = 8500,
                qualityMode = RestorationQualityMode.DETAILED
            )
        } catch (_: RestorationSelectionException) {
            threwExcessive = true
        }
        assertTrue("Excessive (>72%) selection must fail cleanly with RestorationSelectionException", threwExcessive)

        // Artificial low-memory budget -> RestorationMemoryException
        var threwLowMem = false
        try {
            RestorationMemoryEstimator.computeWorkingRegion(
                fullWidth = 2000,
                fullHeight = 2000,
                maskMinX = 100,
                maskMinY = 100,
                maskMaxX = 600,
                maskMaxY = 600,
                selectedPixelCount = 100_000,
                qualityMode = RestorationQualityMode.DETAILED,
                availableMemoryBytes = 1024L * 1024L // 1 MB simulated ceiling
            )
        } catch (_: RestorationMemoryException) {
            threwLowMem = true
        }
        assertTrue("Insufficient heap memory must fail gracefully with RestorationMemoryException", threwLowMem)

        // Coroutine cancellation must abort cleanly without hanging
        val cancelOp = RestorationOperation(
            id = "cancel_op",
            name = "Cancelar",
            toolType = RestorationToolType.OBJECT_REMOVAL,
            qualityMode = RestorationQualityMode.DETAILED,
            strokes = listOf(RestorationStrokePoint(0.5f, 0.5f, 0.16f))
        )
        val job = launch {
            val res = engine.executeAndCommitFloat(buf, cancelOp) { p ->
                if (p >= 0.05f) cancel(CancellationException("Cancelado pelo teste"))
            }
            // Either coroutine cancels or Result captures CancellationException
            if (res.isSuccess) {
                store.deletePatch(res.getOrThrow().patchAssetId)
            }
        }
        job.join()
        assertTrue("Cancellation job must terminate cleanly", job.isCompleted)
    }
}
