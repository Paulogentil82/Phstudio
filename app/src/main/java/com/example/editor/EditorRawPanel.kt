package com.example.editor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Colorize
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.raw.RawCameraProfile
import com.example.raw.RawDemosaicMethod
import com.example.raw.RawDevelopmentSettings
import com.example.raw.RawHighlightRecoveryMode
import com.example.raw.RawImageMetadata
import com.example.raw.RawToneMappingMode
import com.example.raw.RawWhiteBalanceMode
import com.example.raw.RawWorkingColorSpace
import com.example.ui.theme.NumericReadoutStyle

@Composable
fun RawToolPanel(
    raw: RawDevelopmentSettings,
    metadata: RawImageMetadata?,
    isRawEyedropperActive: Boolean,
    hapticsEnabled: Boolean,
    onInteractive: (RawDevelopmentSettings) -> Unit,
    onCommit: (String) -> Unit,
    onCommitChange: (String, RawDevelopmentSettings) -> Unit,
    onToggleRawEyedropper: () -> Unit,
    onResetRaw: () -> Unit
) {
    var showAdvanced by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .testTag("editor_raw_panel"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Sensor & EXIF summary header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                val badge = buildString {
                    append(metadata?.format?.badgeText ?: "RAW")
                    if (metadata != null) {
                        append(" • ${metadata.bitDepth}-bit")
                        append(if (metadata.isLinearDng) " Linear" else " ${metadata.bayerPattern.name}")
                    }
                }
                Text(
                    text = badge,
                    style = NumericReadoutStyle,
                    color = MaterialTheme.colorScheme.primary
                )
                metadata?.let { meta ->
                    val summary = meta.cameraSummaryPt
                    if (summary.isNotEmpty()) {
                        Text(
                            text = summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            TextButton(
                onClick = onResetRaw,
                modifier = Modifier.testTag("raw_reset_button")
            ) {
                Text(stringResource(R.string.action_reset))
            }
        }

        // 1. Scene-linear RAW Exposure (EV)
        PrecisionSlider(
            label = stringResource(R.string.raw_exposure_ev),
            value = raw.exposureEv,
            valueRange = -4f..4f,
            defaultValue = 0f,
            formatValue = { String.format("%+.2f EV", it) },
            hapticsEnabled = hapticsEnabled,
            testTagName = "raw_exposure_slider",
            onValueChange = { onInteractive(raw.copy(exposureEv = it)) },
            onValueChangeFinished = { onCommit("Exposição RAW") }
        )

        // 2. RAW White Balance presets + Eyedropper
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(stringResource(R.string.raw_white_balance), style = MaterialTheme.typography.labelMedium)
            OutlinedButton(
                onClick = onToggleRawEyedropper,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                modifier = Modifier.testTag("raw_eyedropper_button")
            ) {
                Icon(Icons.Default.Colorize, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                    text = if (isRawEyedropperActive) "Cancelar conta-gotas" else stringResource(R.string.raw_eyedropper),
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }

        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(RawWhiteBalanceMode.entries) { mode ->
                FilterChip(
                    selected = raw.whiteBalanceMode == mode,
                    onClick = {
                        val updated = if (mode.presetKelvin != null) {
                            raw.copy(
                                whiteBalanceMode = mode,
                                kelvin = mode.presetKelvin,
                                tint = mode.presetTint ?: 0f,
                                customWbR = null,
                                customWbG = null,
                                customWbB = null
                            )
                        } else {
                            raw.copy(
                                whiteBalanceMode = mode,
                                customWbR = if (mode == RawWhiteBalanceMode.AS_SHOT) null else raw.customWbR,
                                customWbG = if (mode == RawWhiteBalanceMode.AS_SHOT) null else raw.customWbG,
                                customWbB = if (mode == RawWhiteBalanceMode.AS_SHOT) null else raw.customWbB
                            )
                        }
                        onCommitChange("WB RAW: ${mode.labelPt}", updated)
                    },
                    label = { Text(mode.labelPt, style = MaterialTheme.typography.labelSmall) }
                )
            }
        }

        PrecisionSlider(
            label = stringResource(R.string.raw_temperature_kelvin),
            value = raw.kelvin.toFloat(),
            valueRange = 2000f..12000f,
            defaultValue = 5500f,
            formatValue = { "${it.toInt()} K" },
            hapticsEnabled = hapticsEnabled,
            testTagName = "raw_kelvin_slider",
            onValueChange = {
                onInteractive(
                    raw.copy(
                        whiteBalanceMode = RawWhiteBalanceMode.CUSTOM,
                        kelvin = it.toInt(),
                        customWbR = null,
                        customWbG = null,
                        customWbB = null
                    )
                )
            },
            onValueChangeFinished = { onCommit("Temperatura RAW (K)") }
        )

        PrecisionSlider(
            label = stringResource(R.string.raw_tint),
            value = raw.tint,
            valueRange = -100f..100f,
            defaultValue = 0f,
            formatValue = { String.format("%+.0f", it) },
            hapticsEnabled = hapticsEnabled,
            testTagName = "raw_tint_slider",
            onValueChange = {
                onInteractive(
                    raw.copy(
                        whiteBalanceMode = RawWhiteBalanceMode.CUSTOM,
                        tint = it,
                        customWbR = null,
                        customWbG = null,
                        customWbB = null
                    )
                )
            },
            onValueChangeFinished = { onCommit("Matiz RAW") }
        )

        // 3. PH Camera Profiles
        Text(stringResource(R.string.raw_camera_profile), style = MaterialTheme.typography.labelMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(RawCameraProfile.entries) { profile ->
                FilterChip(
                    selected = raw.cameraProfile == profile,
                    onClick = { onCommitChange("Perfil RAW: ${profile.labelPt}", raw.copy(cameraProfile = profile)) },
                    label = { Text(profile.labelPt, style = MaterialTheme.typography.labelSmall) }
                )
            }
        }

        // 4. Highlight Recovery & Linear RAW Noise Reduction
        PrecisionSlider(
            label = stringResource(R.string.raw_highlight_recovery),
            value = raw.highlightRecovery,
            valueRange = 0f..100f,
            defaultValue = 25f,
            formatValue = { "${it.toInt()}%" },
            hapticsEnabled = hapticsEnabled,
            testTagName = "raw_highlight_recovery_slider",
            onValueChange = { onInteractive(raw.copy(highlightRecovery = it)) },
            onValueChangeFinished = { onCommit("Recuperação de realces RAW") }
        )

        PrecisionSlider(
            label = stringResource(R.string.raw_luminance_nr),
            value = raw.rawLuminanceNoiseReduction,
            valueRange = 0f..100f,
            defaultValue = 0f,
            formatValue = { "${it.toInt()}%" },
            hapticsEnabled = hapticsEnabled,
            testTagName = "raw_lum_nr_slider",
            onValueChange = { onInteractive(raw.copy(rawLuminanceNoiseReduction = it)) },
            onValueChangeFinished = { onCommit("Ruído luminância RAW") }
        )

        PrecisionSlider(
            label = stringResource(R.string.raw_color_nr),
            value = raw.rawColorNoiseReduction,
            valueRange = 0f..100f,
            defaultValue = 15f,
            formatValue = { "${it.toInt()}%" },
            hapticsEnabled = hapticsEnabled,
            testTagName = "raw_color_nr_slider",
            onValueChange = { onInteractive(raw.copy(rawColorNoiseReduction = it)) },
            onValueChangeFinished = { onCommit("Ruído cromático RAW") }
        )

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        // Collapsible Advanced Section
        TextButton(
            onClick = { showAdvanced = !showAdvanced },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("raw_advanced_toggle")
        ) {
            Text(
                text = if (showAdvanced) "Ocultar controles avançados" else "Avançado (Demosaicing, Tons, Espaço de Cor)",
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = if (showAdvanced) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
        }

        AnimatedVisibility(visible = showAdvanced) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // Demosaicing method
                Text(stringResource(R.string.raw_demosaic_method), style = MaterialTheme.typography.labelMedium)
                if (metadata?.isLinearDng == true) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "Linear DNG detectado (3 canais RGB já interpolados) — demosaicing ignorado automaticamente.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                } else {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(RawDemosaicMethod.entries) { method ->
                            FilterChip(
                                selected = raw.demosaicMethod == method,
                                onClick = {
                                    onCommitChange("Demosaicing: ${method.labelPt}", raw.copy(demosaicMethod = method))
                                },
                                label = { Text(method.labelPt, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                }

                // Highlight reconstruction mode
                Text("Modo de reconstrução de realces", style = MaterialTheme.typography.labelMedium)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(RawHighlightRecoveryMode.entries) { mode ->
                        FilterChip(
                            selected = raw.highlightRecoveryMode == mode,
                            onClick = {
                                onCommitChange("Modo realces: ${mode.labelPt}", raw.copy(highlightRecoveryMode = mode))
                            },
                            label = { Text(mode.labelPt, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }

                // Black level offset
                PrecisionSlider(
                    label = "Ajuste fino de nível de preto",
                    value = raw.blackLevelOffset,
                    valueRange = -50f..50f,
                    defaultValue = 0f,
                    formatValue = { String.format("%+.0f", it) },
                    hapticsEnabled = hapticsEnabled,
                    testTagName = "raw_black_level_slider",
                    onValueChange = { onInteractive(raw.copy(blackLevelOffset = it)) },
                    onValueChangeFinished = { onCommit("Nível de preto RAW") }
                )

                // Tone mapping
                Text(stringResource(R.string.raw_tone_mapping), style = MaterialTheme.typography.labelMedium)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(RawToneMappingMode.entries) { mode ->
                        FilterChip(
                            selected = raw.toneMappingMode == mode,
                            onClick = {
                                onCommitChange("Tons RAW: ${mode.labelPt}", raw.copy(toneMappingMode = mode))
                            },
                            label = { Text(mode.labelPt, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }

                // Working color space
                Text(stringResource(R.string.raw_working_space), style = MaterialTheme.typography.labelMedium)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(RawWorkingColorSpace.entries) { space ->
                        FilterChip(
                            selected = raw.workingColorSpace == space,
                            onClick = {
                                onCommitChange("Espaço RAW: ${space.labelPt}", raw.copy(workingColorSpace = space))
                            },
                            label = { Text(space.labelPt, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }

                metadata?.let { meta ->
                    Text(
                        text = "Sensor: ${meta.rawWidth}×${meta.rawHeight} • Preto: ${meta.blackLevels.firstOrNull()?.toInt() ?: 0} • Branco: ${meta.whiteLevels.firstOrNull()?.toInt() ?: 0}",
                        style = NumericReadoutStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(4.dp))
            }
        }
    }
}
