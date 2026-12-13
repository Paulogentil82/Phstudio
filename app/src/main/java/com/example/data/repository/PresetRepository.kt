package com.example.data.repository

import com.example.data.database.CustomPresetEntity
import com.example.data.database.FavoriteBuiltInPresetEntity
import com.example.data.database.PresetDao
import com.example.data.serialization.AdjustmentJsonSerializer
import com.example.domain.model.AdjustmentSettings
import com.example.domain.model.Preset
import com.example.domain.model.PresetCategory
import com.example.domain.model.SyncCategory
import com.example.presets.BuiltInPresetsLibrary
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import java.util.UUID

class PresetRepository(
    private val presetDao: PresetDao,
    private val serializer: AdjustmentJsonSerializer
) {

    val allPresets: Flow<List<Preset>> = combine(
        presetDao.observeCustomPresets(),
        presetDao.observeFavoriteBuiltInIds()
    ) { customEntities, favBuiltInIds ->
        val favSet = favBuiltInIds.toSet()
        val builtIns = BuiltInPresetsLibrary.all.map { preset ->
            preset.copy(isFavorite = preset.id in favSet)
        }
        val customs = customEntities.mapNotNull { entity ->
            serializer.deserializePreset(entity.presetJson)?.copy(
                id = entity.id,
                name = entity.name,
                customCategoryName = entity.customCategoryName,
                description = entity.description,
                isFavorite = entity.isFavorite,
                isBuiltIn = false
            )
        }
        customs + builtIns
    }

    suspend fun createCustomPreset(
        name: String,
        description: String,
        customCategoryName: String?,
        adjustments: AdjustmentSettings,
        includedCategories: Set<SyncCategory>
    ): Preset {
        val filtered = AdjustmentSettings().applySelectedCategories(adjustments, includedCategories)
        val preset = Preset(
            id = "usr_${UUID.randomUUID()}",
            name = name.trim(),
            category = PresetCategory.CUSTOM,
            customCategoryName = customCategoryName?.trim()?.takeIf { it.isNotEmpty() },
            description = description.trim().ifEmpty { "Predefinição personalizada criada no PH Studio." },
            adjustments = filtered,
            isBuiltIn = false,
            isFavorite = false,
            includedCategories = includedCategories
        )
        upsertCustomPreset(preset)
        return preset
    }

    suspend fun upsertCustomPreset(preset: Preset) {
        val normalized = preset.copy(isBuiltIn = false)
        presetDao.upsertCustomPreset(
            CustomPresetEntity(
                id = normalized.id,
                name = normalized.name,
                categoryName = normalized.category.name,
                customCategoryName = normalized.customCategoryName,
                description = normalized.description,
                presetJson = serializer.serializePreset(normalized),
                isFavorite = normalized.isFavorite,
                createdAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun duplicatePreset(source: Preset): Preset {
        val duplicated = source.copy(
            id = "usr_${UUID.randomUUID()}",
            name = "${source.name} (Cópia)",
            category = PresetCategory.CUSTOM,
            isBuiltIn = false,
            isFavorite = false
        )
        upsertCustomPreset(duplicated)
        return duplicated
    }

    suspend fun renameCustomPreset(preset: Preset, newName: String) {
        if (preset.isBuiltIn) return
        upsertCustomPreset(preset.copy(name = newName.trim()))
    }

    suspend fun deleteCustomPreset(presetId: String) {
        presetDao.deleteCustomPreset(presetId)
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

    fun exportPresetsToJson(presets: List<Preset>): String =
        serializer.exportPresetBundle(presets)

    suspend fun importPresetsFromJson(json: String): Result<Int> {
        val parsed = serializer.importPresetBundle(json)
        return parsed.map { list ->
            list.forEach { preset ->
                val imported = preset.copy(
                    id = "usr_${UUID.randomUUID()}",
                    category = PresetCategory.CUSTOM,
                    isBuiltIn = false
                )
                upsertCustomPreset(imported)
            }
            list.size
        }
    }
}
