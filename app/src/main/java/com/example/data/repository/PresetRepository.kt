package com.example.data.repository

import com.example.data.database.CustomPresetEntity
import com.example.data.database.FavoriteBuiltInPresetEntity
import com.example.data.database.ImportHistoryDao
import com.example.data.database.ImportHistoryEntity
import com.example.data.database.PresetDao
import com.example.data.serialization.AdjustmentJsonSerializer
import com.example.domain.model.AdjustmentSettings
import com.example.domain.model.ImportHistoryRecord
import com.example.domain.model.Preset
import com.example.domain.model.PresetCategory
import com.example.domain.model.PresetSourceType
import com.example.domain.model.SyncCategory
import com.example.presets.BuiltInPresetsLibrary
import com.example.xmp.XmpCompatibilityReport
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import java.security.MessageDigest
import java.util.UUID

data class PresetImportOutcome(
    val importedCount: Int,
    val duplicateCount: Int,
    val presets: List<Preset>
)

class PresetRepository(
    private val presetDao: PresetDao,
    private val serializer: AdjustmentJsonSerializer,
    private val importHistoryDao: ImportHistoryDao? = null
) {

    val allPresets: Flow<List<Preset>> = combine(
        presetDao.observeCustomPresets(),
        presetDao.observeFavoriteBuiltInIds()
    ) { customEntities, favBuiltInIds ->
        val favSet = favBuiltInIds.toSet()
        val builtIns = BuiltInPresetsLibrary.all.map { preset ->
            preset.copy(
                isFavorite = preset.id in favSet,
                sourceType = PresetSourceType.NATIVE
            )
        }
        val customs = customEntities.mapNotNull { entity ->
            val srcType = runCatching { PresetSourceType.valueOf(entity.sourceType) }
                .getOrDefault(PresetSourceType.CUSTOM)
            serializer.deserializePreset(entity.presetJson)?.copy(
                id = entity.id,
                name = entity.name,
                customCategoryName = entity.customCategoryName,
                description = entity.description,
                isFavorite = entity.isFavorite,
                isBuiltIn = false,
                sourceType = srcType,
                contentHash = entity.contentHash,
                createdAt = entity.createdAt
            )
        }
        customs + builtIns
    }

    val importHistory: Flow<List<ImportHistoryRecord>> =
        importHistoryDao?.observeRecentImports()?.map { list ->
            list.map {
                ImportHistoryRecord(
                    id = it.id,
                    itemType = it.itemType,
                    itemName = it.itemName,
                    sourceSummary = it.sourceSummary,
                    status = it.status,
                    details = it.details,
                    importedAt = it.importedAt
                )
            }
        } ?: kotlinx.coroutines.flow.flowOf(emptyList())

    suspend fun getAllCustomPresetsOnce(): List<Preset> =
        presetDao.getAllCustomPresetsOnce().mapNotNull { entity ->
            val srcType = runCatching { PresetSourceType.valueOf(entity.sourceType) }
                .getOrDefault(PresetSourceType.CUSTOM)
            serializer.deserializePreset(entity.presetJson)?.copy(
                id = entity.id,
                name = entity.name,
                customCategoryName = entity.customCategoryName,
                description = entity.description,
                isFavorite = entity.isFavorite,
                isBuiltIn = false,
                sourceType = srcType,
                contentHash = entity.contentHash,
                createdAt = entity.createdAt
            )
        }

    suspend fun createCustomPreset(
        name: String,
        description: String,
        customCategoryName: String?,
        adjustments: AdjustmentSettings,
        includedCategories: Set<SyncCategory>
    ): Preset {
        val filtered = AdjustmentSettings().applySelectedCategories(adjustments, includedCategories)
        val now = System.currentTimeMillis()
        val preset = Preset(
            id = "usr_${UUID.randomUUID()}",
            name = name.trim(),
            category = PresetCategory.CUSTOM,
            customCategoryName = customCategoryName?.trim()?.takeIf { it.isNotEmpty() },
            description = description.trim().ifEmpty { "Predefinição personalizada criada no PH Studio." },
            adjustments = filtered,
            isBuiltIn = false,
            isFavorite = false,
            sourceType = PresetSourceType.CUSTOM,
            contentHash = computePresetHash(name.trim(), filtered),
            createdAt = now,
            includedCategories = includedCategories
        )
        upsertCustomPreset(preset)
        return preset
    }

    suspend fun upsertCustomPreset(preset: Preset) {
        val now = if (preset.createdAt > 0L) preset.createdAt else System.currentTimeMillis()
        val hash = preset.contentHash ?: computePresetHash(preset.name, preset.adjustments)
        val normalized = preset.copy(
            isBuiltIn = false,
            contentHash = hash,
            createdAt = now
        )
        presetDao.upsertCustomPreset(
            CustomPresetEntity(
                id = normalized.id,
                name = normalized.name,
                categoryName = normalized.category.name,
                customCategoryName = normalized.customCategoryName,
                description = normalized.description,
                presetJson = serializer.serializePreset(normalized),
                isFavorite = normalized.isFavorite,
                createdAt = now,
                sourceType = normalized.sourceType.name,
                contentHash = hash
            )
        )
    }

    suspend fun duplicatePreset(source: Preset): Preset {
        val now = System.currentTimeMillis()
        val duplicated = source.copy(
            id = "usr_${UUID.randomUUID()}",
            name = "${source.name} (Cópia)",
            category = PresetCategory.CUSTOM,
            isBuiltIn = false,
            isFavorite = false,
            sourceType = PresetSourceType.CUSTOM,
            contentHash = computePresetHash("${source.name} (Cópia)_$now", source.adjustments),
            createdAt = now
        )
        upsertCustomPreset(duplicated)
        return duplicated
    }

    suspend fun renameCustomPreset(preset: Preset, newName: String) {
        if (preset.isBuiltIn) return
        val clean = newName.trim()
        if (clean.isEmpty()) return
        upsertCustomPreset(preset.copy(name = clean))
    }

    suspend fun updateCustomPresetCategory(preset: Preset, customCategoryName: String?) {
        if (preset.isBuiltIn) return
        upsertCustomPreset(
            preset.copy(customCategoryName = customCategoryName?.trim()?.takeIf { it.isNotEmpty() })
        )
    }

    suspend fun deleteCustomPreset(presetId: String) {
        presetDao.deleteCustomPreset(presetId)
    }

    suspend fun deleteCustomPresets(presetIds: List<String>) {
        if (presetIds.isEmpty()) return
        presetDao.deleteCustomPresetsByIds(presetIds)
    }

    suspend fun toggleFavorite(preset: Preset) {
        if (preset.isBuiltIn) {
            if (preset.isFavorite) {
                presetDao.removeFavoriteBuiltIn(preset.id)
            } else {
                presetDao.addFavoriteBuiltIn(FavoriteBuiltInPresetEntity(preset.id))
            }
        } else {
            presetDao.setCustomPresetFavorite(preset.id, !preset.isFavorite)
        }
    }

    /**
     * Imports a previously analyzed [XmpCompatibilityReport] with SHA-256 deduplication and history logging.
     */
    suspend fun importXmpReport(
        report: XmpCompatibilityReport,
        customName: String? = null,
        allowDuplicate: Boolean = false
    ): Result<PresetImportOutcome> = runCatching {
        val existing = presetDao.findByContentHash(report.sourceSha256)
        if (existing != null && !allowDuplicate) {
            importHistoryDao?.insertRecord(
                ImportHistoryEntity(
                    id = "imp_${UUID.randomUUID()}",
                    itemType = "XMP",
                    itemName = existing.name,
                    sourceSummary = "Arquivo .xmp",
                    status = "DUPLICADO",
                    details = "Predefinição XMP idêntica já existe na biblioteca.",
                    importedAt = System.currentTimeMillis()
                )
            )
            return@runCatching PresetImportOutcome(
                importedCount = 0,
                duplicateCount = 1,
                presets = emptyList()
            )
        }

        val finalName = customName?.trim()?.takeIf { it.isNotEmpty() } ?: report.presetName
        val preset = report.convertedPreset.copy(
            id = "xmp_${UUID.randomUUID()}",
            name = finalName,
            sourceType = PresetSourceType.XMP_IMPORTED,
            contentHash = if (allowDuplicate) "${report.sourceSha256}_${System.currentTimeMillis()}" else report.sourceSha256,
            createdAt = System.currentTimeMillis()
        )
        upsertCustomPreset(preset)

        importHistoryDao?.insertRecord(
            ImportHistoryEntity(
                id = "imp_${UUID.randomUUID()}",
                itemType = "XMP",
                itemName = preset.name,
                sourceSummary = "Arquivo .xmp",
                status = if (report.unsupportedParameters.isEmpty()) "IMPORTADO" else "IMPORTADO_PARCIAL",
                details = "Compatibilidade ${report.compatibilityPercent}% (${report.importedParameters.size} importados, ${report.approximatedParameters.size} aproximados, ${report.unsupportedParameters.size} não suportados).",
                importedAt = System.currentTimeMillis()
            )
        )

        PresetImportOutcome(
            importedCount = 1,
            duplicateCount = 0,
            presets = listOf(preset)
        )
    }

    fun exportPresetsToJson(presets: List<Preset>): String =
        serializer.exportPresetBundle(presets)

    suspend fun importPresetsFromJson(
        json: String,
        sourceSummary: String = "Arquivo JSON"
    ): Result<Int> {
        val outcome = importPresetsWithDeduplication(json, sourceSummary)
        return outcome.map { it.importedCount }
    }

    suspend fun importPresetsWithDeduplication(
        json: String,
        sourceSummary: String = "Arquivo JSON"
    ): Result<PresetImportOutcome> {
        val parsed = serializer.importPresetBundle(json)
        return parsed.map { list ->
            val importedList = mutableListOf<Preset>()
            var duplicates = 0
            list.forEach { preset ->
                val hash = preset.contentHash ?: computePresetHash(preset.name, preset.adjustments)
                val existing = presetDao.findByContentHash(hash)
                if (existing != null) {
                    duplicates++
                } else {
                    val imported = preset.copy(
                        id = "usr_${UUID.randomUUID()}",
                        category = PresetCategory.CUSTOM,
                        isBuiltIn = false,
                        sourceType = if (preset.sourceType == PresetSourceType.XMP_IMPORTED) {
                            PresetSourceType.XMP_IMPORTED
                        } else {
                            PresetSourceType.CUSTOM
                        },
                        contentHash = hash,
                        createdAt = System.currentTimeMillis()
                    )
                    upsertCustomPreset(imported)
                    importedList += imported
                }
            }
            importHistoryDao?.insertRecord(
                ImportHistoryEntity(
                    id = "imp_${UUID.randomUUID()}",
                    itemType = "PRESET_JSON",
                    itemName = if (importedList.size == 1) importedList.first().name else "${importedList.size} predefinição(ões)",
                    sourceSummary = sourceSummary,
                    status = if (importedList.isNotEmpty()) "IMPORTADO" else "DUPLICADO",
                    details = "${importedList.size} importada(s), $duplicates duplicada(s) ignorada(s).",
                    importedAt = System.currentTimeMillis()
                )
            )
            PresetImportOutcome(
                importedCount = importedList.size,
                duplicateCount = duplicates,
                presets = importedList
            )
        }
    }

    suspend fun recordHistory(
        itemType: String,
        itemName: String,
        sourceSummary: String,
        status: String,
        details: String
    ) {
        importHistoryDao?.insertRecord(
            ImportHistoryEntity(
                id = "imp_${UUID.randomUUID()}",
                itemType = itemType,
                itemName = itemName,
                sourceSummary = sourceSummary,
                status = status,
                details = details,
                importedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun clearImportHistory() {
        importHistoryDao?.clearAll()
    }

    private fun computePresetHash(name: String, adjustments: AdjustmentSettings): String {
        val raw = "${name.lowercase()}|${serializer.serializeAdjustments(adjustments)}"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
