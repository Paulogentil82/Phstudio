package com.example.domain.model

import com.squareup.moshi.JsonClass

/**
 * Supported non-destructive photographic restoration tools in PH Studio 1.5.
 */
enum class RestorationToolType(val labelPt: String, val shortLabelPt: String) {
    OBJECT_REMOVAL("Remover objetos", "Remover"),
    HEALING_BRUSH("Pincel de recuperação", "Recuperação"),
    SPOT_REMOVAL("Remover manchas", "Manchas"),
    CLONE_STAMP("Carimbo de clonagem", "Clonar"),
    PATCH_REPAIR("Correção por área", "Área"),
    PHOTO_REPAIR("Restaurar danos", "Danos")
}

/**
 * Genuinely distinct offline restoration processing quality modes:
 * - [FAST]: Fast Marching / Telea-style directional gradient inpainting & rapid local patch transfer.
 * - [DETAILED]: Deterministic Criminisi exemplar-based PatchMatch multiscale texture synthesis
 *   + Poisson gradient-domain seamless blending.
 *
 * Note: An "Intelligent / Neural" mode is intentionally omitted because no verified redistributable
 * neural inpainting model is bundled in this release.
 */
enum class RestorationQualityMode(val labelPt: String, val descriptionPt: String) {
    FAST("Rápido", "Inpainting direcional rápido (ideal para manchas, fios e objetos pequenos)"),
    DETAILED("Detalhado", "Síntese de textura PatchMatch multiescala + fusão Poisson de bordas")
}

/**
 * Canonical normalized point `(0..1, 0..1)` in pre-crop oriented source image space.
 */
@JsonClass(generateAdapter = true)
data class NormalizedPoint(
    val x: Float,
    val y: Float
)

/**
 * Canonical normalized bounding rectangle `(0..1)` in pre-crop oriented source image space.
 */
@JsonClass(generateAdapter = true)
data class NormalizedRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    fun isValid(): Boolean = right > left && bottom > top
}

/**
 * Individual stroke or spot dab in canonical normalized coordinates.
 */
@JsonClass(generateAdapter = true)
data class RestorationStrokePoint(
    val x: Float,         // 0..1 canonical X
    val y: Float,         // 0..1 canonical Y
    val radius: Float,    // 0.004..0.25 normalized to image long edge
    val feather: Float = 0.35f,
    val isEraser: Boolean = false
)

/**
 * Full transformation & sampling parameters for the Clone Stamp tool.
 */
@JsonClass(generateAdapter = true)
data class CloneTransformSettings(
    val aligned: Boolean = true,
    val offsetX: Float = 0.10f,          // normalized X delta (source - dest)
    val offsetY: Float = 0.0f,           // normalized Y delta (source - dest)
    val rotationDegrees: Float = 0f,     // -180..+180
    val scale: Float = 1.0f,             // 0.5..2.0
    val flipHorizontal: Boolean = false,
    val flow: Float = 100f               // 10..100%
)

/**
 * Localized damage repair controls for scanned/aged photographs (dust, scratches, faded contrast/color).
 * Strictly localized inside the user's selected region — never modifies facial geometry or identity.
 */
@JsonClass(generateAdapter = true)
data class PhotoDamageRepairParams(
    val dustAndSpeckleReduction: Float = 60f,  // 0..100
    val scratchHealing: Float = 55f,           // 0..100
    val localContrastRecovery: Float = 18f,    // 0..100
    val localColorFadeCorrection: Float = 15f  // 0..100
)

/**
 * Single non-destructive restoration operation persisted in project state & history.
 *
 * Canonical coordinate system:
 * All `(x, y)` coordinates and [patchBoundsNorm] are stored in `[0..1]` space of the oriented
 * source photograph BEFORE user crop/straighten/perspective transformations. This guarantees
 * exact coordinate alignment across preview scaling, zoom, pan, crop, rotation, flip, and
 * full-resolution 8-bit/16-bit exports.
 */
@JsonClass(generateAdapter = true)
data class RestorationOperation(
    val id: String,
    val name: String,
    val toolType: RestorationToolType,
    val enabled: Boolean = true,
    val qualityMode: RestorationQualityMode = RestorationQualityMode.DETAILED,
    val algorithmId: String = "ph_restoration_v1",
    val algorithmVersion: Int = 1,
    val seed: Long = 15001L,
    // Selection specification (brush strokes, freehand lasso, or linked AI/manual mask)
    val strokes: List<RestorationStrokePoint> = emptyList(),
    val lassoPoints: List<NormalizedPoint> = emptyList(),
    val sourceAiMaskAssetId: String? = null,
    val sourceMaskLayerId: String? = null,
    // Source sampling & clone controls
    val autoSource: Boolean = true,
    val sourceX: Float? = null,
    val sourceY: Float? = null,
    val cloneTransform: CloneTransformSettings = CloneTransformSettings(),
    // Blending & strength controls
    val feather: Float = 0.35f,          // 0..1
    val opacity: Float = 1.0f,           // 0..1
    val strength: Float = 1.0f,          // 0..1
    val colorAdaptation: Float = 0.85f,  // 0..1
    val damageRepairParams: PhotoDamageRepairParams = PhotoDamageRepairParams(),
    // Persisted high-precision float reconstruction patch (reproducible across preview, reopen, export)
    val committedPatchAssetId: String? = null,
    val patchBoundsNorm: NormalizedRect? = null,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val processingNotesPt: String? = null
) {
    fun hasValidSelection(): Boolean =
        strokes.any { !it.isEraser } || lassoPoints.size >= 3 || !sourceAiMaskAssetId.isNullOrBlank()

    fun referencedAssetIds(): Set<String> = buildSet {
        if (!committedPatchAssetId.isNullOrBlank()) add(committedPatchAssetId)
    }
}

@JsonClass(generateAdapter = true)
data class RestorationSettings(
    val operations: List<RestorationOperation> = emptyList()
) {
    fun isNeutral(): Boolean =
        operations.none { it.enabled && !it.committedPatchAssetId.isNullOrBlank() }

    fun activeCommittedOperations(): List<RestorationOperation> =
        operations.filter { it.enabled && !it.committedPatchAssetId.isNullOrBlank() && it.patchBoundsNorm?.isValid() == true }

    fun allReferencedRestorationAssetIds(): Set<String> = buildSet {
        for (op in operations) {
            addAll(op.referencedAssetIds())
        }
    }

    fun allReferencedAiMaskAssetIds(): Set<String> = buildSet {
        for (op in operations) {
            if (!op.sourceAiMaskAssetId.isNullOrBlank()) add(op.sourceAiMaskAssetId)
        }
    }
}

/**
 * Thrown during strict export or project rendering when a required committed restoration patch
 * is missing from local storage, preventing silent export of an incomplete photograph.
 */
class MissingRestorationAssetException(val assetId: String) : IllegalStateException(
    "Ativo de restauração ausente ($assetId). Reaplique ou remova a camada de recuperação antes de exportar."
)

/**
 * Thrown when a persisted restoration patch fails SHA-256 / header integrity verification.
 */
class CorruptedRestorationAssetException(val assetId: String, reason: String) : IllegalStateException(
    "Ativo de restauração corrompido ($assetId): $reason"
)
