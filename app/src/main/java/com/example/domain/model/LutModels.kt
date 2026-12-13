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

@JsonClass(generateAdapter = true)
data class LutSettings(
    val lutId: String? = null,
    val intensity: Float = 100f, // 0..100%
    val interpolation: LutInterpolationMode = LutInterpolationMode.TETRAHEDRAL,
    val inputColorProfile: ColorProfile = ColorProfile.SRGB
) {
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
