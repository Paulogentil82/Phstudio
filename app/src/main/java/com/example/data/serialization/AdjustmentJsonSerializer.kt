package com.example.data.serialization

import com.example.domain.model.AdjustmentSettings
import com.example.domain.model.Preset
import com.example.domain.model.PresetExportEnvelope
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory

class AdjustmentJsonSerializer {

    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val adjustmentAdapter = moshi.adapter(AdjustmentSettings::class.java)
    private val presetAdapter = moshi.adapter(Preset::class.java)
    private val envelopeAdapter = moshi.adapter(PresetExportEnvelope::class.java).indent("  ")

    fun serializeAdjustments(settings: AdjustmentSettings): String =
        adjustmentAdapter.toJson(settings)

    fun deserializeAdjustments(json: String): AdjustmentSettings {
        if (json.isBlank()) return AdjustmentSettings()
        return runCatching {
            adjustmentAdapter.fromJson(json) ?: AdjustmentSettings()
        }.getOrDefault(AdjustmentSettings())
    }

    fun serializePreset(preset: Preset): String =
        presetAdapter.toJson(preset)

    fun deserializePreset(json: String): Preset? =
        runCatching { presetAdapter.fromJson(json) }.getOrNull()

    fun exportPresetBundle(presets: List<Preset>): String =
        envelopeAdapter.toJson(PresetExportEnvelope(presets = presets))

    fun importPresetBundle(json: String): Result<List<Preset>> = runCatching {
        val trimmed = json.trim()
        if (trimmed.isEmpty()) error("Conteúdo JSON vazio")
        // Try envelope first, then single preset
        val fromEnvelope = runCatching { envelopeAdapter.fromJson(trimmed) }.getOrNull()
        if (fromEnvelope != null && fromEnvelope.presets.isNotEmpty()) {
            fromEnvelope.presets.map { it.copy(isBuiltIn = false) }
        } else {
            val single = presetAdapter.fromJson(trimmed)
                ?: error("Formato de predefinição JSON não reconhecido")
            listOf(single.copy(isBuiltIn = false))
        }
    }
}
