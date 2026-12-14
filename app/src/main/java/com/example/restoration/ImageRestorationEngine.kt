package com.example.restoration

import android.graphics.Bitmap
import com.example.aimask.AiMaskResolver
import com.example.domain.model.CorruptedRestorationAssetException
import com.example.domain.model.MissingRestorationAssetException
import com.example.domain.model.RestorationOperation
import com.example.domain.model.RestorationSettings
import com.example.domain.model.RestorationToolType
import com.example.raw.FloatRgbBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt

/**
 * Result of executing and committing a single non-destructive restoration operation.
 */
data class CommittedRestorationResult(
    val updatedOperation: RestorationOperation,
    val patchAssetId: String,
    val patchWidth: Int,
    val patchHeight: Int,
    val elapsedMs: Long
)

/**
 * Central modular restoration engine for PH Studio 1.5.
 *
 * Responsibilities:
 * - Extracts only the tight working ROI + context margin around the selected region so 12 MP–50 MP
 *   images and 32-bit float RAW frames restore rapidly within bounded memory.
 * - Executes genuine offline algorithms for Object Removal, Healing Brush, Spot Removal, Clone
 *   Stamp, Patch Area Repair, and Localized Photo Damage Repair directly in 32-bit float RGB.
 * - Atomically persists committed 32-bit float patches into [RestorationAssetStore] with SHA-256
 *   integrity hashing so preview, app restart, and full-resolution 8-bit/16-bit exports produce
 *   repeatable, identical reconstruction results without re-running inpainting on every slider drag.
 */
class ImageRestorationEngine(
    private val assetStore: RestorationAssetStore,
    private val aiMaskResolver: AiMaskResolver? = null
) {

    /**
     * Executes [operation] against a 32-bit float source buffer (used directly for RAW/DNG
     * development frames or float-converted bitmaps) and commits the resulting patch atomically.
     */
    suspend fun executeAndCommitFloat(
        source: FloatRgbBuffer,
        operation: RestorationOperation,
        priorCommittedOperations: List<RestorationOperation> = emptyList(),
        onProgress: (Float) -> Unit = {}
    ): Result<CommittedRestorationResult> = withContext(Dispatchers.Default) {
        runCatching {
            val startNs = System.nanoTime()
            coroutineContext.ensureActive()
            onProgress(0.05f)

            val fullW = source.width
            val fullH = source.height
            val selection = RestorationMaskBuilder.analyzeSelectionBounds(
                operation = operation,
                fullWidth = fullW,
                fullHeight = fullH,
                aiMaskResolver = aiMaskResolver
            )

            val manualSrcPxX = if (!operation.autoSource && operation.sourceX != null) {
                (operation.sourceX.coerceIn(0f, 1f) * (fullW - 1)).roundToInt()
            } else null
            val manualSrcPxY = if (!operation.autoSource && operation.sourceY != null) {
                (operation.sourceY.coerceIn(0f, 1f) * (fullH - 1)).roundToInt()
            } else null

            val region = RestorationMemoryEstimator.computeWorkingRegion(
                fullWidth = fullW,
                fullHeight = fullH,
                maskMinX = selection.minX,
                maskMinY = selection.minY,
                maskMaxX = selection.maxX,
                maskMaxY = selection.maxY,
                selectedPixelCount = selection.selectedPixelCount,
                qualityMode = operation.qualityMode,
                extraIncludePointX = manualSrcPxX,
                extraIncludePointY = manualSrcPxY
            )

            coroutineContext.ensureActive()
            onProgress(0.14f)

            // Extract ROI float channels and composite any prior active restoration layers first
            // so stacked operations build coherently on top of previous edits.
            val roiW = region.roiWidthPx
            val roiH = region.roiHeightPx
            val roiCount = roiW * roiH
            val roiR = FloatArray(roiCount)
            val roiG = FloatArray(roiCount)
            val roiB = FloatArray(roiCount)

            for (y in 0 until roiH) {
                val srcRow = (region.roiTopPx + y) * fullW + region.roiLeftPx
                val dstRow = y * roiW
                System.arraycopy(source.r, srcRow, roiR, dstRow, roiW)
                System.arraycopy(source.g, srcRow, roiG, dstRow, roiW)
                System.arraycopy(source.b, srcRow, roiB, dstRow, roiW)
            }

            if (priorCommittedOperations.isNotEmpty()) {
                applyCommittedPatchesToTile(
                    rBuf = roiR,
                    gBuf = roiG,
                    bBuf = roiB,
                    tileLeft = region.roiLeftPx,
                    tileTop = region.roiTopPx,
                    tileW = roiW,
                    tileH = roiH,
                    fullW = fullW,
                    fullH = fullH,
                    operations = priorCommittedOperations,
                    resolver = assetStore,
                    strict = false
                )
            }

            val roiMasks = selection.buildRoiMasks(
                region.roiLeftPx,
                region.roiTopPx,
                roiW,
                roiH,
                operation.feather
            )

            coroutineContext.ensureActive()
            onProgress(0.22f)

            val checkCancel: () -> Unit = { coroutineContext.ensureActive() }
            val algoProgress: (Float) -> Unit = { p -> onProgress(0.22f + p * 0.68f) }

            val outR: FloatArray
            val outG: FloatArray
            val outB: FloatArray
            val outAlpha: FloatArray
            var resolvedSrcX = operation.sourceX
            var resolvedSrcY = operation.sourceY
            val algoId: String
            val notePt: String

            when (operation.toolType) {
                RestorationToolType.CLONE_STAMP -> {
                    val res = CloneStampProcessor.process(
                        srcR = roiR,
                        srcG = roiG,
                        srcB = roiB,
                        roiMasks = roiMasks,
                        operation = operation,
                        fullWidth = fullW,
                        fullHeight = fullH,
                        roiLeft = region.roiLeftPx,
                        roiTop = region.roiTopPx
                    )
                    outR = res.outR; outG = res.outG; outB = res.outB; outAlpha = res.outAlpha
                    resolvedSrcX = res.resolvedSourceX; resolvedSrcY = res.resolvedSourceY
                    algoId = "clone_stamp_bilinear_v1"
                    notePt = if (operation.cloneTransform.aligned) {
                        "Carimbo alinhado (${roiW}×${roiH}px)"
                    } else {
                        "Carimbo não alinhado (${roiW}×${roiH}px)"
                    }
                }
                RestorationToolType.SPOT_REMOVAL -> {
                    val res = SpotAndHealingProcessor.processSpotOrHealing(
                        srcR = roiR,
                        srcG = roiG,
                        srcB = roiB,
                        roiMasks = roiMasks,
                        operation = operation,
                        fullWidth = fullW,
                        fullHeight = fullH,
                        roiLeft = region.roiLeftPx,
                        roiTop = region.roiTopPx,
                        isSpotRemoval = true
                    )
                    outR = res.outR; outG = res.outG; outB = res.outB; outAlpha = res.outAlpha
                    resolvedSrcX = res.resolvedSourceX; resolvedSrcY = res.resolvedSourceY
                    algoId = "spot_removal_poisson_v1"
                    notePt = "Mancha removida com fusão Poisson (${operation.qualityMode.labelPt})"
                }
                RestorationToolType.HEALING_BRUSH -> {
                    val res = SpotAndHealingProcessor.processSpotOrHealing(
                        srcR = roiR,
                        srcG = roiG,
                        srcB = roiB,
                        roiMasks = roiMasks,
                        operation = operation,
                        fullWidth = fullW,
                        fullHeight = fullH,
                        roiLeft = region.roiLeftPx,
                        roiTop = region.roiTopPx,
                        isSpotRemoval = false
                    )
                    outR = res.outR; outG = res.outG; outB = res.outB; outAlpha = res.outAlpha
                    resolvedSrcX = res.resolvedSourceX; resolvedSrcY = res.resolvedSourceY
                    algoId = "healing_brush_poisson_v1"
                    notePt = "Pincel de recuperação com preservação de textura (${operation.qualityMode.labelPt})"
                }
                RestorationToolType.OBJECT_REMOVAL -> {
                    val res = ClassicalInpaintingProcessor.inpaint(
                        srcR = roiR,
                        srcG = roiG,
                        srcB = roiB,
                        roiMasks = roiMasks,
                        qualityMode = operation.qualityMode,
                        seed = operation.seed,
                        strength = operation.strength,
                        opacity = operation.opacity,
                        colorAdaptation = operation.colorAdaptation,
                        checkCancellation = checkCancel,
                        onProgress = algoProgress
                    )
                    outR = res.outR; outG = res.outG; outB = res.outB; outAlpha = res.outAlpha
                    algoId = res.algorithmId
                    notePt = if (operation.qualityMode == com.example.domain.model.RestorationQualityMode.DETAILED) {
                        "Remoção por síntese PatchMatch/Criminisi (${roiW}×${roiH}px)"
                    } else {
                        "Remoção rápida Telea FMM (${roiW}×${roiH}px)"
                    }
                }
                RestorationToolType.PATCH_REPAIR -> {
                    val res = PatchMatchProcessor.processPatchRepair(
                        srcR = roiR,
                        srcG = roiG,
                        srcB = roiB,
                        roiMasks = roiMasks,
                        operation = operation,
                        fullWidth = fullW,
                        fullHeight = fullH,
                        roiLeft = region.roiLeftPx,
                        roiTop = region.roiTopPx,
                        checkCancellation = checkCancel
                    )
                    outR = res.outR; outG = res.outG; outB = res.outB; outAlpha = res.outAlpha
                    resolvedSrcX = res.resolvedSourceX; resolvedSrcY = res.resolvedSourceY
                    algoId = res.algorithmId
                    notePt = "Correção por área com fusão Poisson (${operation.qualityMode.labelPt})"
                }
                RestorationToolType.PHOTO_REPAIR -> {
                    val res = PhotoDamageRepairProcessor.processLocalizedDamageRepair(
                        srcR = roiR,
                        srcG = roiG,
                        srcB = roiB,
                        roiMasks = roiMasks,
                        params = operation.damageRepairParams,
                        strength = operation.strength,
                        opacity = operation.opacity
                    )
                    outR = res.outR; outG = res.outG; outB = res.outB; outAlpha = res.outAlpha
                    algoId = PhotoDamageRepairProcessor.ALGO_DAMAGE_REPAIR
                    notePt = "Restauração localizada (${res.repairedPixelCount} px de poeira/riscos reparados)"
                }
            }

            coroutineContext.ensureActive()
            onProgress(0.92f)

            val patch = FloatRestorationPatch(
                width = roiW,
                height = roiH,
                boundsNorm = region.boundsNorm,
                r = outR,
                g = outG,
                b = outB,
                alpha = outAlpha,
                algorithmId = algoId
            )

            val assetId = withContext(Dispatchers.IO) {
                assetStore.savePatch(patch)
            }

            val updatedOp = operation.copy(
                algorithmId = algoId,
                algorithmVersion = FloatRestorationPatch.FORMAT_VERSION,
                sourceX = resolvedSrcX,
                sourceY = resolvedSrcY,
                committedPatchAssetId = assetId,
                patchBoundsNorm = region.boundsNorm,
                processingNotesPt = notePt
            )

            onProgress(1f)
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            CommittedRestorationResult(
                updatedOperation = updatedOp,
                patchAssetId = assetId,
                patchWidth = roiW,
                patchHeight = roiH,
                elapsedMs = elapsedMs
            )
        }
    }

    /**
     * Convenience entry point for standard 8-bit [Bitmap] photographs (JPEG/PNG/WebP/HEIF):
     * converts only the working ROI to 32-bit float (never allocating a full-image float copy!).
     */
    suspend fun executeAndCommitBitmap(
        sourceBitmap: Bitmap,
        operation: RestorationOperation,
        priorCommittedOperations: List<RestorationOperation> = emptyList(),
        onProgress: (Float) -> Unit = {}
    ): Result<CommittedRestorationResult> = withContext(Dispatchers.Default) {
        runCatching {
            val fullW = sourceBitmap.width
            val fullH = sourceBitmap.height
            val pixels = IntArray(fullW * fullH)
            sourceBitmap.getPixels(pixels, 0, fullW, 0, 0, fullW, fullH)
            val r = FloatArray(pixels.size)
            val g = FloatArray(pixels.size)
            val b = FloatArray(pixels.size)
            val inv255 = 1f / 255f
            for (i in pixels.indices) {
                val c = pixels[i]
                r[i] = ((c ushr 16) and 0xFF) * inv255
                g[i] = ((c ushr 8) and 0xFF) * inv255
                b[i] = (c and 0xFF) * inv255
            }
            val floatBuf = FloatRgbBuffer(fullW, fullH, r, g, b)
            executeAndCommitFloat(floatBuf, operation, priorCommittedOperations, onProgress).getOrThrow()
        }
    }

    companion object {
        /**
         * Validates that all active committed restoration assets referenced by [settings] exist
         * and pass SHA-256 integrity checks. Throws [MissingRestorationAssetException] or
         * [CorruptedRestorationAssetException] if any required asset is missing/corrupted.
         */
        @Throws(MissingRestorationAssetException::class, CorruptedRestorationAssetException::class)
        fun validateRestorationAssetsStrict(
            settings: RestorationSettings,
            resolver: RestorationAssetResolver?
        ) {
            val active = settings.activeCommittedOperations()
            if (active.isEmpty()) return
            if (resolver == null) {
                throw MissingRestorationAssetException(active.first().committedPatchAssetId ?: "")
            }
            for (op in active) {
                val id = op.committedPatchAssetId ?: continue
                resolver.resolvePatchStrict(id)
            }
        }

        /**
         * Fast, tile-safe, non-destructive compositing of committed 32-bit float restoration patches
         * directly into an arbitrary tile `(tileLeft, tileTop, tileW, tileH)` of the canonical
         * pre-crop photograph.
         *
         * Called at the start of [com.example.imageprocessing.ImageProcessingEngine] so all
         * subsequent tone/color/LUT/mask/crop stages operate naturally on restored pixels without
         * ever re-running expensive inpainting algorithms or double-applying restoration.
         */
        fun applyCommittedPatchesToTile(
            rBuf: FloatArray,
            gBuf: FloatArray,
            bBuf: FloatArray,
            tileLeft: Int,
            tileTop: Int,
            tileW: Int,
            tileH: Int,
            fullW: Int,
            fullH: Int,
            operations: List<RestorationOperation>,
            resolver: RestorationAssetResolver?,
            strict: Boolean
        ) {
            if (operations.isEmpty() || resolver == null) return
            val invFullW = 1f / (fullW - 1).coerceAtLeast(1).toFloat()
            val invFullH = 1f / (fullH - 1).coerceAtLeast(1).toFloat()
            val tileLeftNorm = tileLeft * invFullW
            val tileTopNorm = tileTop * invFullH
            val tileRightNorm = (tileLeft + tileW - 1) * invFullW
            val tileBottomNorm = (tileTop + tileH - 1) * invFullH
            val sampleRgba = FloatArray(4)

            for (op in operations) {
                if (!op.enabled) continue
                val assetId = op.committedPatchAssetId ?: continue
                val bounds = op.patchBoundsNorm ?: continue
                if (!bounds.isValid()) continue

                // Fast AABB tile rejection: skip patch completely if it doesn't overlap this tile
                if (bounds.right < tileLeftNorm || bounds.left > tileRightNorm ||
                    bounds.bottom < tileTopNorm || bounds.top > tileBottomNorm
                ) {
                    continue
                }

                val patch = if (strict) {
                    resolver.resolvePatchStrict(assetId)
                } else {
                    resolver.resolvePatch(assetId) ?: continue
                }

                val opOpacity = (op.opacity * op.strength).coerceIn(0f, 1f)
                if (opOpacity <= 0.001f) continue

                val startX = ((bounds.left * (fullW - 1)).toInt() - tileLeft - 1).coerceIn(0, tileW - 1)
                val endX = ((bounds.right * (fullW - 1)).toInt() - tileLeft + 1).coerceIn(0, tileW - 1)
                val startY = ((bounds.top * (fullH - 1)).toInt() - tileTop - 1).coerceIn(0, tileH - 1)
                val endY = ((bounds.bottom * (fullH - 1)).toInt() - tileTop + 1).coerceIn(0, tileH - 1)

                for (y in startY..endY) {
                    val ny = (tileTop + y) * invFullH
                    val row = y * tileW
                    for (x in startX..endX) {
                        val nx = (tileLeft + x) * invFullW
                        if (!patch.sampleCanonicalBilinear(nx, ny, sampleRgba)) continue
                        val a = (sampleRgba[3] * opOpacity).coerceIn(0f, 1f)
                        if (a <= 0.0005f) continue
                        val invA = 1f - a
                        val idx = row + x
                        rBuf[idx] = rBuf[idx] * invA + sampleRgba[0] * a
                        gBuf[idx] = gBuf[idx] * invA + sampleRgba[1] * a
                        bBuf[idx] = bBuf[idx] * invA + sampleRgba[2] * a
                    }
                }
            }
        }
    }
}
