package com.example.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.domain.model.GamutMappingIntent
import com.example.domain.model.HdrColorSpace
import com.example.domain.model.HdrDevelopmentSettings
import com.example.domain.model.HdrDisplayStatus
import com.example.domain.model.HdrImageMetadata
import com.example.domain.model.HdrLutPolicy
import com.example.domain.model.HdrPreviewMode
import com.example.domain.model.HdrProcessingMode
import com.example.domain.model.ToneMappingAlgorithm
import com.example.hdr.HdrDisplayReport
import com.example.hdr.HdrHistogramData
import com.example.hdr.SoftProofingEngine
import com.example.hdr.SoftProofingStats
import com.example.ui.theme.NumericReadoutStyle

/**
 * PH Studio 1.7 — Dedicated HDR, Tone Mapping, Wide-Gamut Color Management & Soft Proofing Panel.
 * Follows the exact PH Studio darkroom Material 3 palette and typography in Brazilian Portuguese.
 */
@Composable
fun HdrToolPanel(
    hdr: HdrDevelopmentSettings,
    hdrMetadata: HdrImageMetadata?,
    displayReport: HdrDisplayReport?,
    hdrHistogram: HdrHistogramData?,
    softProofStats: SoftProofingStats?,
    isRawProject: Boolean,
    hapticsEnabled: Boolean,
    onInteractive: (HdrDevelopmentSettings) -> Unit,
    onCommit: (String) -> Unit,
    onCommitChange: (String, HdrDevelopmentSettings) -> Unit,
    onResetHdr: () -> Unit,
    modifier: Modifier = Modifier
) {
    var activeTab by remember { mutableIntStateOf(0) } // 0 = HDR, 1 = Prévia, 2 = Cor & Prova
    val hasTrueHdrSource = (hdrMetadata?.isUltraHdr == true) ||
        (hdrMetadata?.sourceKind == com.example.domain.model.HdrSourceKind.HDR_MERGED_RADIANCE) ||
        !hdr.hdrAssetId.isNullOrBlank() ||
        isRawProject

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .testTag("hdr_tool_panel"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Sub-tab switcher + Reset
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf("HDR & Tons", "Prévia", "Cor & Prova").forEachIndexed { idx, label ->
                FilterChip(
                    selected = activeTab == idx,
                    onClick = { activeTab = idx },
                    label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.testTag("hdr_tab_$idx")
                )
            }
            Spacer(Modifier.weight(1f))
            TextButton(
                onClick = onResetHdr,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                modifier = Modifier.testTag("hdr_reset_button")
            ) {
                Icon(Icons.Default.RestartAlt, contentDescription = "Restaurar ajustes HDR", modifier = Modifier.size(16.dp))
            }
        }

        when (activeTab) {
            0 -> HdrDevelopmentTab(
                hdr = hdr,
                hasTrueHdrSource = hasTrueHdrSource,
                hdrHistogram = hdrHistogram,
                hapticsEnabled = hapticsEnabled,
                onInteractive = onInteractive,
                onCommit = onCommit,
                onCommitChange = onCommitChange
            )
            1 -> HdrPreviewTab(
                hdr = hdr,
                hdrMetadata = hdrMetadata,
                displayReport = displayReport,
                hdrHistogram = hdrHistogram,
                onCommitChange = onCommitChange
            )
            2 -> HdrColorAndProofTab(
                hdr = hdr,
                softProofStats = softProofStats,
                onCommitChange = onCommitChange
            )
        }
    }
}

@Composable
private fun HdrDevelopmentTab(
    hdr: HdrDevelopmentSettings,
    hasTrueHdrSource: Boolean,
    hdrHistogram: HdrHistogramData?,
    hapticsEnabled: Boolean,
    onInteractive: (HdrDevelopmentSettings) -> Unit,
    onCommit: (String) -> Unit,
    onCommitChange: (String, HdrDevelopmentSettings) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Ativar edição HDR",
                style = MaterialTheme.typography.labelLarge
            )
            val statusSub = when {
                !hdr.enabled -> "Pipeline SDR padrão ativo (sem alteração)"
                hasTrueHdrSource -> "Cabeçalhos lineares estendidos (>1.0) preservados em float 32-bit"
                else -> "Origem SDR: use Expansão Criativa apenas para efeito sintético"
            }
            Text(
                text = statusSub,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = hdr.enabled,
            onCheckedChange = { enabled ->
                val targetMode = if (enabled && hdr.mode == HdrProcessingMode.SDR) {
                    if (hasTrueHdrSource) HdrProcessingMode.HDR else HdrProcessingMode.CREATIVE_SDR_TONEMAP
                } else if (!enabled) {
                    HdrProcessingMode.SDR
                } else {
                    hdr.mode
                }
                onCommitChange(
                    if (enabled) "Ativar edição HDR" else "Desativar edição HDR",
                    hdr.copy(enabled = enabled, mode = targetMode)
                )
            },
            modifier = Modifier.testTag("hdr_enable_switch")
        )
    }

    // Mode selector chips
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(HdrProcessingMode.entries) { mode ->
            FilterChip(
                selected = hdr.mode == mode,
                onClick = {
                    val enable = mode != HdrProcessingMode.SDR
                    onCommitChange("Modo ${mode.labelPt}", hdr.copy(enabled = enable, mode = mode))
                },
                label = { Text(mode.labelPt, style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.testTag("hdr_mode_${mode.name.lowercase()}")
            )
        }
    }

    if (hdr.enabled && hdr.mode == HdrProcessingMode.CREATIVE_SDR_TONEMAP && !hasTrueHdrSource) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(6.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Info, contentDescription = null, tint = Color(0xFFF59E0B), modifier = Modifier.size(16.dp))
                Text(
                    text = "Expansão sintética a partir de origem SDR (não equivale a captura HDR nativa).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    if (hdr.enabled) {
        hdrHistogram?.let { hist ->
            Text(
                text = "Pico relativo estimado: +${String.format("%.2f", hist.maxStopsAboveSdrWhite)} EV acima do branco SDR • Clipping HDR: ${String.format("%.1f%%", hist.hdrClippingPercent)}",
                style = NumericReadoutStyle,
                color = MaterialTheme.colorScheme.primary
            )
        }

        PrecisionSlider(
            label = "Exposição HDR",
            value = hdr.hdrExposureEv,
            valueRange = -3.0f..3.0f,
            defaultValue = 0f,
            formatValue = { String.format("%+.2f EV", it) },
            hapticsEnabled = hapticsEnabled,
            testTagName = "hdr_exposure_slider",
            onValueChange = { onInteractive(hdr.copy(hdrExposureEv = it)) },
            onValueChangeFinished = { onCommit("Exposição HDR") }
        )

        PrecisionSlider(
            label = "Realces HDR",
            value = hdr.hdrHighlights,
            valueRange = -100f..100f,
            defaultValue = 0f,
            hapticsEnabled = hapticsEnabled,
            testTagName = "hdr_highlights_slider",
            onValueChange = { onInteractive(hdr.copy(hdrHighlights = it)) },
            onValueChangeFinished = { onCommit("Realces HDR") }
        )

        PrecisionSlider(
            label = "Intensidade dos realces",
            value = hdr.highlightIntensity,
            valueRange = 0f..200f,
            defaultValue = 100f,
            formatValue = { "${it.toInt()}%" },
            hapticsEnabled = hapticsEnabled,
            testTagName = "hdr_intensity_slider",
            onValueChange = { onInteractive(hdr.copy(highlightIntensity = it)) },
            onValueChangeFinished = { onCommit("Intensidade dos realces") }
        )

        PrecisionSlider(
            label = "Recuperação de realces",
            value = hdr.highlightRecovery,
            valueRange = 0f..100f,
            defaultValue = 0f,
            formatValue = { "${it.toInt()}%" },
            hapticsEnabled = hapticsEnabled,
            testTagName = "hdr_recovery_slider",
            onValueChange = { onInteractive(hdr.copy(highlightRecovery = it)) },
            onValueChangeFinished = { onCommit("Recuperação de realces") }
        )

        PrecisionSlider(
            label = "Compressão tonal",
            value = hdr.toneCompression,
            valueRange = 0f..100f,
            defaultValue = 35f,
            formatValue = { "${it.toInt()}%" },
            hapticsEnabled = hapticsEnabled,
            testTagName = "hdr_compression_slider",
            onValueChange = { onInteractive(hdr.copy(toneCompression = it)) },
            onValueChangeFinished = { onCommit("Compressão tonal") }
        )

        PrecisionSlider(
            label = "Branco SDR",
            value = hdr.sdrWhitePoint,
            valueRange = 0.70f..1.30f,
            defaultValue = 1.0f,
            formatValue = { String.format("%.2fx", it) },
            hapticsEnabled = hapticsEnabled,
            testTagName = "hdr_sdr_white_slider",
            onValueChange = { onInteractive(hdr.copy(sdrWhitePoint = it)) },
            onValueChangeFinished = { onCommit("Branco SDR") }
        )

        PrecisionSlider(
            label = "Equilíbrio HDR/SDR",
            value = hdr.hdrSdrBalance,
            valueRange = -100f..100f,
            defaultValue = 0f,
            hapticsEnabled = hapticsEnabled,
            testTagName = "hdr_balance_slider",
            onValueChange = { onInteractive(hdr.copy(hdrSdrBalance = it)) },
            onValueChangeFinished = { onCommit("Equilíbrio HDR/SDR") }
        )

        PrecisionSlider(
            label = "Limite de luminosidade",
            value = hdr.maxLuminanceStops,
            valueRange = 0.5f..4.0f,
            defaultValue = 2.0f,
            formatValue = { String.format("+%.1f EV", it) },
            hapticsEnabled = hapticsEnabled,
            testTagName = "hdr_max_stops_slider",
            onValueChange = { onInteractive(hdr.copy(maxLuminanceStops = it)) },
            onValueChangeFinished = { onCommit("Limite de luminosidade") }
        )

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text("Mapeamento tonal", style = MaterialTheme.typography.labelMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(ToneMappingAlgorithm.entries) { alg ->
                FilterChip(
                    selected = hdr.toneMappingAlgorithm == alg,
                    onClick = { onCommitChange("Mapeamento ${alg.labelPt}", hdr.copy(toneMappingAlgorithm = alg)) },
                    label = { Text(alg.labelPt, style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.testTag("hdr_tonemap_${alg.name.lowercase()}")
                )
            }
        }

        PrecisionSlider(
            label = "Contraste local HDR",
            value = hdr.localContrast,
            valueRange = -50f..100f,
            defaultValue = 0f,
            hapticsEnabled = hapticsEnabled,
            testTagName = "hdr_local_contrast_slider",
            onValueChange = { onInteractive(hdr.copy(localContrast = it)) },
            onValueChangeFinished = { onCommit("Contraste local HDR") }
        )

        PrecisionSlider(
            label = "Preservação de cores",
            value = hdr.colorPreservation,
            valueRange = 0f..100f,
            defaultValue = 80f,
            formatValue = { "${it.toInt()}%" },
            hapticsEnabled = hapticsEnabled,
            testTagName = "hdr_color_preservation_slider",
            onValueChange = { onInteractive(hdr.copy(colorPreservation = it)) },
            onValueChangeFinished = { onCommit("Preservação de cores") }
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Proteção contra clipping", style = MaterialTheme.typography.bodyMedium)
            Switch(
                checked = hdr.clipProtection,
                onCheckedChange = { onCommitChange("Proteção contra clipping", hdr.copy(clipProtection = it)) }
            )
        }
    }
}

@Composable
private fun HdrPreviewTab(
    hdr: HdrDevelopmentSettings,
    hdrMetadata: HdrImageMetadata?,
    displayReport: HdrDisplayReport?,
    hdrHistogram: HdrHistogramData?,
    onCommitChange: (String, HdrDevelopmentSettings) -> Unit
) {
    // Truthful Hardware Display Status Banner
    val status = displayReport?.status ?: HdrDisplayStatus.HDR_UNAVAILABLE
    val statusColor = when (status) {
        HdrDisplayStatus.HDR_ACTIVE -> Color(0xFF22C55E)
        HdrDisplayStatus.SDR_PREVIEW -> Color(0xFF38BDF8)
        HdrDisplayStatus.HDR_UNAVAILABLE -> Color(0xFFF59E0B)
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Default.Visibility, contentDescription = null, tint = statusColor, modifier = Modifier.size(16.dp))
                Text(status.labelPt, style = MaterialTheme.typography.labelLarge, color = statusColor)
            }
            Text(
                text = displayReport?.summaryPt ?: "Consultando capacidades HDR da tela…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            hdrMetadata?.let { meta ->
                Text(
                    text = "Origem: ${meta.sourceKind.labelPt} • Perfil: ${meta.detectedColorSpace.labelPt}" +
                        if (meta.estimatedHeadroomStops > 0.05f) {
                            " • Faixa: +${String.format("%.2f", meta.estimatedHeadroomStops)} EV"
                        } else "",
                    style = NumericReadoutStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    Text("Modo de pré-visualização", style = MaterialTheme.typography.labelMedium)
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(HdrPreviewMode.entries) { pm ->
            FilterChip(
                selected = hdr.previewMode == pm,
                onClick = { onCommitChange("Prévia: ${pm.labelPt}", hdr.copy(previewMode = pm)) },
                label = { Text(pm.labelPt, style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.testTag("hdr_preview_${pm.name.lowercase()}")
            )
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("Aviso de clipping (HDR/Sombras)", style = MaterialTheme.typography.bodyMedium)
        Switch(
            checked = hdr.showClippingOverlay,
            onCheckedChange = {
                onCommitChange(
                    "Aviso de clipping",
                    hdr.copy(enabled = true, showClippingOverlay = it)
                )
            },
            modifier = Modifier.testTag("hdr_clipping_overlay_switch")
        )
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("Aviso fora de gamut", style = MaterialTheme.typography.bodyMedium)
        Switch(
            checked = hdr.showOutOfGamutOverlay,
            onCheckedChange = {
                onCommitChange(
                    "Aviso fora de gamut",
                    hdr.copy(enabled = true, showOutOfGamutOverlay = it)
                )
            },
            modifier = Modifier.testTag("hdr_oog_overlay_switch")
        )
    }

    hdrHistogram?.let { h ->
        Text(
            text = "Sombras: ${String.format("%.1f%%", h.shadowClippingPercent)} • Acima SDR: ${String.format("%.1f%%", h.sdrHighlightPercent)} • Fora de gamut: ${String.format("%.1f%%", h.outOfGamutPercent)}",
            style = NumericReadoutStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun HdrColorAndProofTab(
    hdr: HdrDevelopmentSettings,
    softProofStats: SoftProofingStats?,
    onCommitChange: (String, HdrDevelopmentSettings) -> Unit
) {
    Text("Espaço de trabalho linear", style = MaterialTheme.typography.labelMedium)
    val workingSpaces = listOf(
        HdrColorSpace.LINEAR_EXTENDED_SRGB,
        HdrColorSpace.DISPLAY_P3,
        HdrColorSpace.ADOBE_RGB,
        HdrColorSpace.PROPHOTO_RGB,
        HdrColorSpace.REC_2020
    )
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(workingSpaces) { space ->
            FilterChip(
                selected = hdr.workingColorSpace == space,
                onClick = {
                    onCommitChange(
                        "Espaço ${space.labelPt}",
                        hdr.copy(enabled = true, workingColorSpace = space)
                    )
                },
                label = { Text(space.labelPt, style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.testTag("hdr_work_space_${space.name.lowercase()}")
            )
        }
    }

    Text("Política de LUT em HDR", style = MaterialTheme.typography.labelMedium)
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(HdrLutPolicy.entries) { policy ->
            FilterChip(
                selected = hdr.lutPolicy == policy,
                onClick = { onCommitChange("Política LUT HDR", hdr.copy(lutPolicy = policy)) },
                label = { Text(policy.labelPt, style = MaterialTheme.typography.labelSmall) }
            )
        }
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("Prova de cores (Soft Proofing)", style = MaterialTheme.typography.labelLarge)
            Text(
                text = "Simula o perfil de saída na tela sem alterar os dados da imagem",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = hdr.softProofing.enabled,
            onCheckedChange = { enabled ->
                onCommitChange(
                    if (enabled) "Ativar Prova de cores" else "Desativar Prova de cores",
                    hdr.copy(
                        enabled = true,
                        softProofing = hdr.softProofing.copy(enabled = enabled)
                    )
                )
            },
            modifier = Modifier.testTag("soft_proofing_switch")
        )
    }

    if (hdr.softProofing.enabled) {
        Text("Perfil de destino", style = MaterialTheme.typography.labelSmall)
        val proofTargets = listOf(
            HdrColorSpace.SRGB,
            HdrColorSpace.DISPLAY_P3,
            HdrColorSpace.ADOBE_RGB,
            HdrColorSpace.REC_709,
            HdrColorSpace.REC_2020
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(proofTargets) { target ->
                FilterChip(
                    selected = hdr.softProofing.targetColorSpace == target,
                    onClick = {
                        onCommitChange(
                            "Prova: ${target.labelPt}",
                            hdr.copy(softProofing = hdr.softProofing.copy(targetColorSpace = target))
                        )
                    },
                    label = { Text(target.labelPt, style = MaterialTheme.typography.labelSmall) }
                )
            }
        }

        Text("Intenção de mapeamento de gamut", style = MaterialTheme.typography.labelSmall)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(GamutMappingIntent.entries) { intent ->
                FilterChip(
                    selected = hdr.softProofing.renderingIntent == intent,
                    onClick = {
                        onCommitChange(
                            "Gamut: ${intent.labelPt}",
                            hdr.copy(
                                gamutMappingIntent = intent,
                                softProofing = hdr.softProofing.copy(renderingIntent = intent)
                            )
                        )
                    },
                    label = { Text(intent.labelPt, style = MaterialTheme.typography.labelSmall) }
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Destacar cores fora de gamut", style = MaterialTheme.typography.bodySmall)
            Switch(
                checked = hdr.softProofing.showGamutWarning,
                onCheckedChange = {
                    onCommitChange(
                        "Destaque fora de gamut",
                        hdr.copy(softProofing = hdr.softProofing.copy(showGamutWarning = it))
                    )
                }
            )
        }

        softProofStats?.let { stats ->
            Text(
                text = "Fora de gamut (${stats.targetColorSpace.labelPt}): ${String.format("%.2f%%", stats.outOfGamutPercent)} dos pixels",
                style = NumericReadoutStyle,
                color = if (stats.outOfGamutPercent > 1f) Color(0xFFF59E0B) else MaterialTheme.colorScheme.primary
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(6.dp))
                .padding(8.dp)
        ) {
            Text(
                text = SoftProofingEngine.DISPLAY_SIMULATION_DISCLAIMER_PT,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
