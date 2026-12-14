package com.example.data.serialization

import com.example.domain.model.AdjustmentSettings
import com.example.domain.model.EditHistory
import com.example.domain.model.EditHistoryEntry
import com.example.domain.model.Preset
import com.example.domain.model.PresetExportEnvelope
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory

class AdjustmentJsonSerializer {

    internal val moshiInstance: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val moshi: Moshi get() = moshiInstance

    private val adjustmentAdapter = moshi.adapter(AdjustmentSettings::class.java)
    private val historyAdapter = moshi.adapter(EditHistory::class.java)
    private val presetAdapter = moshi.adapter(Preset::class.java)
    private val envelopeAdapter = moshi.adapter(PresetExportEnvelope::class.java).indent("  ")
    private val rawMetadataAdapter = moshi.adapter(com.example.raw.RawImageMetadata::class.java)

    fun serializeAdjustments(settings: AdjustmentSettings): String =
        adjustmentAdapter.toJson(settings)

    fun deserializeAdjustments(json: String): AdjustmentSettings {
        if (json.isBlank()) return AdjustmentSettings()
        return runCatching {
            adjustmentAdapter.fromJson(json) ?: AdjustmentSettings()
        }.getOrDefault(AdjustmentSettings())
    }

    fun serializeHistory(history: EditHistory): String =
        historyAdapter.toJson(history.trimmed())

    fun deserializeHistory(
        json: String,
        savedIndex: Int,
        fallbackAdjustments: AdjustmentSettings
    ): EditHistory {
        if (json.isBlank()) {
            return EditHistory(
                entries = listOf(EditHistoryEntry("Estado inicial", adjustments = fallbackAdjustments)),
                currentIndex = 0
            )
        }
        return runCatching {
            val parsed = historyAdapter.fromJson(json)
            if (parsed == null || parsed.entries.isEmpty()) {
                EditHistory(
                    entries = listOf(EditHistoryEntry("Estado inicial", adjustments = fallbackAdjustments)),
                    currentIndex = 0
                )
            } else {
                val safeIdx = (if (savedIndex >= 0) savedIndex else parsed.currentIndex)
                    .coerceIn(0, parsed.entries.lastIndex)
                parsed.copy(currentIndex = safeIdx).trimmed()
            }
        }.getOrElse {
            EditHistory(
                entries = listOf(EditHistoryEntry("Estado inicial", adjustments = fallbackAdjustments)),
                currentIndex = 0
            )
        }
    }

    fun serializeRawMetadata(metadata: com.example.raw.RawImageMetadata): String =
        rawMetadataAdapter.toJson(metadata)

    fun deserializeRawMetadata(json: String?): com.example.raw.RawImageMetadata? {
        if (json.isNullOrBlank()) return null
        return runCatching { rawMetadataAdapter.fromJson(json) }.getOrNull()
    }

    fun serializePreset(preset: Preset): String =
        presetAdapter.toJson(preset)

    fun deserializePreset(json: String): Preset? =
        runCatching { presetAdapter.fromJson(json) }.getOrNull()

    fun exportPresetBundle(presets: List<Preset>): String =
        envelopeAdapter.toJson(PresetExportEnvelope(presets = presets))

    fun importPresetBundle(json: String): Result<List<Preset>> = runCatching {
        val trimmed = json.trim()
        if (trimmed.isEmpty()) error("Arquivo JSON vazio.")
        val fromEnvelope = runCatching { envelopeAdapter.fromJson(trimmed) }.getOrNull()
        if (fromEnvelope != null) {
            if (fromEnvelope.format != "ph_studio_preset_bundle") {
                error("Formato de pacote de predefinições incompatível: ${fromEnvelope.format}")
            }
            if (fromEnvelope.version > MAX_SUPPORTED_PRESET_BUNDLE_VERSION || fromEnvelope.version < 1) {
                error("Versão de formato não suportada (v${fromEnvelope.version}). Atualize o PH Studio.")
            }
            if (fromEnvelope.presets.isEmpty()) {
                error("O arquivo JSON não contém predefinições.")
            }
            fromEnvelope.presets.map { validateAndSanitizePreset(it) }
        } else {
            val single = presetAdapter.fromJson(trimmed)
                ?: error("Arquivo JSON inválido ou não reconhecido.")
            listOf(validateAndSanitizePreset(single))
        }
    }

    private fun validateAndSanitizePreset(preset: Preset): Preset {
        if (preset.schemaVersion > MAX_SUPPORTED_PRESET_SCHEMA_VERSION || preset.schemaVersion < 1) {
            error("Versão de predefinição não suportada (v${preset.schemaVersion}).")
        }
        val safeName = preset.name.trim()
        if (safeName.isEmpty()) {
            error("Predefinição sem nome válido.")
        }
        return preset.copy(
            name = safeName,
            isBuiltIn = false
        )
    }

    companion object {
        const val MAX_SUPPORTED_PRESET_BUNDLE_VERSION = 1
        const val MAX_SUPPORTED_PRESET_SCHEMA_VERSION = 1
    }
}
