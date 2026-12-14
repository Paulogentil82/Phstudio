package com.example.domain.model

import com.squareup.moshi.JsonClass

enum class LutCategory(val labelPt: String) {
    CINEMATIC("Cinematográfico"),
    ANALOG_FILM("Filme Analógico"),
    PORTRAIT("Retratos"),
    LANDSCAPE("Paisagens"),
    BLACK_AND_WHITE("Preto e Branco"),
    EDITORIAL("Editorial"),
    URBAN("Urbano"),
    SPORTS("Esportivo"),
    CUSTOM("Personalizados")
}

@JsonClass(generateAdapter = false)
enum class LutInterpolationMode(val labelPt: String) {
    TRILINEAR("Trilinear"),
    TETRAHEDRAL("Tetraédrica")
}

enum class LutType(val labelPt: String) {
    LUT_1D("1D LUT"),
    LUT_3D("3D LUT"),
    COMBINED_1D_3D("1D + 3D LUT")
}

/**
 * Thrown when an explicit export or strict rendering operation requires a LUT that is no longer
 * available on disk (e.g. deleted or missing `.cube` file). PH Studio never silently drops a
 * missing LUT during final export.
 */
class MissingLutDependencyException(
    val missingLutId: String,
    message: String = "O LUT referenciado ($missingLutId) não foi encontrado no dispositivo. Revincule o arquivo .cube ou remova o LUT antes de exportar."
) : IllegalStateException(message)

/**
 * Describes projects and custom presets currently referencing a given LUT ID.
 */
data class LutDependencyUsage(
    val lutId: String,
    val referencingProjectNames: List<String> = emptyList(),
    val referencingPresetNames: List<String> = emptyList()
) {
    val totalReferences: Int get() = referencingProjectNames.size + referencingPresetNames.size
    val isInUse: Boolean get() = totalReferences > 0
}

@JsonClass(generateAdapter = true)
data class LutSettings(
    val lutId: String? = null,
    val intensity: Float = 100f, // 0..100%
    val interpolation: LutInterpolationMode = LutInterpolationMode.TETRAHEDRAL,
    val inputColorProfile: ColorProfile = ColorProfile.SRGB,
    /**
     * Independent LUT output color profile (introduced in PH Studio 1.3).
     * Null defaults to [inputColorProfile] for full backward compatibility with v1.2 projects/presets.
     */
    val outputColorProfile: ColorProfile? = null,
    /** Optional explicit transfer function override for LUT input encoding. */
    val inputTransferFunction: TransferFunction? = null,
    /** Optional explicit transfer function override for LUT output encoding. */
    val outputTransferFunction: TransferFunction? = null
) {
    val effectiveOutputColorProfile: ColorProfile
        get() = outputColorProfile ?: inputColorProfile

    val effectiveInputTransferFunction: TransferFunction
        get() = inputTransferFunction ?: inputColorProfile.defaultTransferFunction

    val effectiveOutputTransferFunction: TransferFunction
        get() = outputTransferFunction ?: effectiveOutputColorProfile.defaultTransferFunction

    fun isNeutral(): Boolean = lutId.isNullOrBlank() || intensity <= 0.01f

    fun scaled(factor: Float): LutSettings = if (lutId.isNullOrBlank()) {
        this
    } else {
        copy(intensity = (intensity * factor).coerceIn(0f, 100f))
    }
}

data class LutDescriptor(
    val id: String,
    val name: String,
    val category: LutCategory,
    val customCategoryName: String? = null,
    val description: String = "",
    val type: LutType = LutType.LUT_3D,
    val size1D: Int = 0,
    val size3D: Int = 0,
    val domainMin: List<Float> = listOf(0f, 0f, 0f),
    val domainMax: List<Float> = listOf(1f, 1f, 1f),
    val inputColorProfile: ColorProfile = ColorProfile.SRGB,
    val outputColorProfile: ColorProfile = inputColorProfile,
    val filePath: String? = null,
    val sha256: String? = null,
    val isBuiltIn: Boolean = false,
    val isFavorite: Boolean = false,
    val warnings: List<String> = emptyList(),
    val createdAt: Long = System.currentTimeMillis()
) {
    val dimensionsLabel: String
        get() = when (type) {
            LutType.LUT_1D -> "1D ($size1D)"
            LutType.LUT_3D -> "3D (${size3D}³)"
            LutType.COMBINED_1D_3D -> "1D ($size1D) + 3D (${size3D}³)"
        }
}

/**
 * In-memory float representation of a validated .cube LUT ready for [com.example.lut.LutProcessingEngine].
 * 3D LUT entries are stored in standard .cube order: red changes fastest, then green, then blue:
 * index = ((b * size3D + g) * size3D + r) * 3.
 */
class ParsedCubeLut(
    val title: String,
    val size1D: Int,
    val table1D: FloatArray?,
    val size3D: Int,
    val table3D: FloatArray?,
    val domainMin: FloatArray = floatArrayOf(0f, 0f, 0f),
    val domainMax: FloatArray = floatArrayOf(1f, 1f, 1f),
    val inferredProfile: ColorProfile = ColorProfile.SRGB,
    val warnings: List<String> = emptyList()
) {
    val type: LutType
        get() = when {
            size1D > 0 && size3D > 0 -> LutType.COMBINED_1D_3D
            size1D > 0 -> LutType.LUT_1D
            else -> LutType.LUT_3D
        }

    val approximateMemoryBytes: Long
        get() = ((table1D?.size ?: 0).toLong() + (table3D?.size ?: 0).toLong()) * 4L
}
