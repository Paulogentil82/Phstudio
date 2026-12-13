package com.example.xmp

import com.example.domain.model.AdjustmentSettings
import com.example.domain.model.Preset

enum class XmpParameterStatus(val labelPt: String) {
    IMPORTED("Importado"),
    APPROXIMATED("Aproximado"),
    UNSUPPORTED("Não suportado"),
    IGNORED_METADATA("Metadado ignorado")
}

data class XmpParameterReportItem(
    val xmpKey: String,
    val labelPt: String,
    val rawValue: String,
    val status: XmpParameterStatus,
    val notePt: String = ""
)

/**
 * Transparent compatibility report generated before importing an XMP preset into PH Studio.
 * Never silently hides unsupported features or overstates compatibility.
 */
data class XmpCompatibilityReport(
    val presetName: String,
    val groupName: String?,
    val sourceSha256: String,
    val importedParameters: List<XmpParameterReportItem>,
    val approximatedParameters: List<XmpParameterReportItem>,
    val unsupportedParameters: List<XmpParameterReportItem>,
    val ignoredMetadata: List<XmpParameterReportItem>,
    val missingDependencies: List<String>,
    val warnings: List<String>,
    val convertedAdjustments: AdjustmentSettings,
    val convertedPreset: Preset
) {
    /**
     * Total creative/development parameters detected (excluding non-visual XMP metadata).
     */
    val totalDevelopParameters: Int
        get() = importedParameters.size + approximatedParameters.size + unsupportedParameters.size

    /**
     * Transparent weighted compatibility percentage:
     * - Imported parameter = 1.0
     * - Approximated parameter = 0.65
     * - Unsupported parameter = 0.0
     * Returns 0 if no development parameters were found.
     */
    val compatibilityPercent: Int
        get() {
            val total = totalDevelopParameters
            if (total == 0) return 0
            val score = importedParameters.size * 1.0 + approximatedParameters.size * 0.65
            return ((score / total) * 100.0).toInt().coerceIn(0, 100)
        }
}

class XmpParseException(message: String) : Exception(message)
