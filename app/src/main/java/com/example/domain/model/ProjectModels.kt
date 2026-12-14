package com.example.domain.model

import com.squareup.moshi.JsonClass

enum class SyncCategory(val labelPt: String) {
    RAW_DEVELOPMENT("Revelação RAW"),
    LIGHT("Luz"),
    COLOR("Cor"),
    CURVES("Curvas"),
    HSL("Mistura HSL"),
    COLOR_GRADING("Color Grading"),
    LUT("LUT"),
    EFFECTS("Efeitos"),
    DETAIL("Detalhes"),
    OPTICS("Óptica"),
    HDR("HDR e Cor"),
    CROP_GEOMETRY("Corte e Geometria")
}

enum class LibraryFormatFilter(val labelPt: String) {
    ALL("Todas"),
    RAW_DNG("RAW / DNG"),
    ULTRA_HDR("Ultra HDR"),
    JPEG("JPEG"),
    HEIC("HEIC"),
    PNG("PNG")
}

@JsonClass(generateAdapter = true)
data class OriginalImageReference(
    val uriString: String,
    val displayName: String,
    val mimeType: String = "image/jpeg",
    val width: Int = 0,
    val height: Int = 0,
    val fileSizeBytes: Long = 0L,
    val isRaw: Boolean = false,
    val rawMetadata: com.example.raw.RawImageMetadata? = null,
    val fileFormatLabel: String = "JPEG",
    val hdrMetadata: HdrImageMetadata? = null
)

data class PhotoProject(
    val id: String,
    val original: OriginalImageReference,
    val adjustments: AdjustmentSettings = AdjustmentSettings(),
    val editHistory: EditHistory = EditHistory(),
    val isFavorite: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val modifiedAt: Long = System.currentTimeMillis(),
    val thumbnailPath: String? = null
)

data class Album(
    val id: String,
    val name: String,
    val createdAt: Long = System.currentTimeMillis(),
    val photoCount: Int = 0,
    val coverUri: String? = null
)

@JsonClass(generateAdapter = true)
data class EditHistoryEntry(
    val label: String,
    val timestamp: Long = System.currentTimeMillis(),
    val adjustments: AdjustmentSettings
)

@JsonClass(generateAdapter = true)
data class EditHistory(
    val entries: List<EditHistoryEntry> = emptyList(),
    val currentIndex: Int = -1
) {
    val canUndo: Boolean get() = currentIndex > 0
    val canRedo: Boolean get() = currentIndex in 0 until (entries.size - 1)

    fun trimmed(maxEntries: Int = MAX_HISTORY_ENTRIES): EditHistory {
        if (entries.size <= maxEntries) return this
        val overflow = entries.size - maxEntries
        val kept = entries.drop(overflow)
        val newIdx = (currentIndex - overflow).coerceIn(0, kept.lastIndex)
        return EditHistory(entries = kept, currentIndex = newIdx)
    }

    companion object {
        const val MAX_HISTORY_ENTRIES = 35
    }
}

data class ProjectVersion(
    val id: String,
    val projectId: String,
    val name: String,
    val createdAt: Long = System.currentTimeMillis(),
    val adjustments: AdjustmentSettings
)

enum class PresetCategory(val labelPt: String) {
    NATURAL("Natural"),
    CINEMATIC("Cinematográfico"),
    PORTRAIT("Retrato"),
    LANDSCAPE("Paisagem"),
    BLACK_AND_WHITE("Preto e Branco"),
    VINTAGE("Vintage e Analógico"),
    SPORTS("Esportes"),
    URBAN("Urbano"),
    MINIMALIST("Minimalista"),
    TRAVEL("Viagem"),
    CUSTOM("Personalizadas")
}

enum class PresetSourceType(val labelPt: String) {
    NATIVE("Nativa"),
    CUSTOM("Personalizada"),
    XMP_IMPORTED("XMP Importada")
}

@JsonClass(generateAdapter = true)
data class Preset(
    val id: String,
    val name: String,
    val category: PresetCategory,
    val customCategoryName: String? = null,
    val description: String,
    val adjustments: AdjustmentSettings,
    val isBuiltIn: Boolean = true,
    val isFavorite: Boolean = false,
    val sourceType: PresetSourceType = if (isBuiltIn) PresetSourceType.NATIVE else PresetSourceType.CUSTOM,
    val contentHash: String? = null,
    val createdAt: Long = 0L,
    val includedCategories: Set<SyncCategory> = setOf(
        SyncCategory.LIGHT,
        SyncCategory.COLOR,
        SyncCategory.CURVES,
        SyncCategory.HSL,
        SyncCategory.COLOR_GRADING,
        SyncCategory.EFFECTS,
        SyncCategory.DETAIL
    ),
    val schemaVersion: Int = 1
)

@JsonClass(generateAdapter = true)
data class PresetExportEnvelope(
    val format: String = "ph_studio_preset_bundle",
    val version: Int = 1,
    val exportedAt: Long = System.currentTimeMillis(),
    val presets: List<Preset>
)

data class ImportHistoryRecord(
    val id: String,
    val itemType: String, // "LUT", "XMP", "PRESET_JSON", "PACKAGE"
    val itemName: String,
    val sourceSummary: String,
    val status: String,
    val details: String,
    val importedAt: Long
)
