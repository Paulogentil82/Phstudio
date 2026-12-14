package com.example.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Colorize
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Straighten
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.model.OpticalCorrectionSettings
import com.example.domain.model.OpticalCorrectionStatus
import com.example.domain.model.OpticalDistortionModel
import com.example.optics.LensProfile
import com.example.optics.LensProfileMatchResult
import com.example.optics.OpticalMetadataSummary

/**
 * PH Studio 1.6 **Óptica** editing panel organized into 4 focused sections:
 * 1. Correções automáticas
 * 2. Perfil de lente
 * 3. Correções manuais
 * 4. Ferramentas avançadas
 */
@Composable
fun OpticsToolPanel(
    optical: OpticalCorrectionSettings,
    metadataSummary: OpticalMetadataSummary?,
    matchResult: LensProfileMatchResult?,
    availableProfiles: List<LensProfile>,
    isDefringeEyedropperActive: Boolean,
    isOpticsBusy: Boolean,
    hapticsEnabled: Boolean,
    onInteractive: (OpticalCorrectionSettings) -> Unit,
    onCommit: (String) -> Unit,
    onCommitChange: (String, OpticalCorrectionSettings) -> Unit,
    onToggleProfileCorrection: (Boolean) -> Unit,
    onAutoEstimateCa: () -> Unit,
    onSelectProfile: (LensProfile) -> Unit,
    onClearProfile: () -> Unit,
    onToggleDefringeEyedropper: () -> Unit,
    onRunApproximateCalibration: () -> Unit,
    onSaveCustomProfileFromCurrent: (String) -> Unit,
    onImportProfileClick: () -> Unit,
    onExportProfile: (LensProfile) -> Unit,
    onDuplicateProfile: (LensProfile) -> Unit,
    onToggleFavoriteProfile: (String) -> Unit,
    onDeleteCustomProfile: (String) -> Unit,
    onResetOptics: () -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var showProfilePicker by remember { mutableStateOf(false) }
    var showCreateCustomDialog by remember { mutableStateOf(false) }

    val tabs = listOf(
        stringResource(R.string.optics_tab_auto),
        stringResource(R.string.optics_tab_profile),
        stringResource(R.string.optics_tab_manual),
        stringResource(R.string.optics_tab_advanced)
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 6.dp)
            .testTag("optics_tool_panel")
    ) {
        // Section selector tabs + Reset
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                items(tabs.indices.toList()) { idx ->
                    FilterChip(
                        selected = selectedTab == idx,
                        onClick = { selectedTab = idx },
                        label = { Text(tabs[idx], style = MaterialTheme.typography.labelSmall) },
                        modifier = Modifier.testTag("optics_tab_$idx")
                    )
                }
            }
            IconButton(
                onClick = onResetOptics,
                modifier = Modifier
                    .size(36.dp)
                    .testTag("optics_reset_btn")
            ) {
                Icon(
                    Icons.Default.RestartAlt,
                    contentDescription = "Redefinir Óptica",
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        // Double-correction status / warning banner when applicable
        val status = optical.correctionStatus
        val warningText = metadataSummary?.doubleCorrectionWarningPt
        if (warningText != null && (status == OpticalCorrectionStatus.LIKELY_ALREADY_CORRECTED ||
                status == OpticalCorrectionStatus.EXPLICITLY_CORRECTED)
        ) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .testTag("optics_double_correction_banner")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        Icons.Default.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = warningText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }
        }

        when (selectedTab) {
            // 1. Correções automáticas
            0 -> {
                OpticsSwitchRow(
                    title = stringResource(R.string.optics_enable),
                    subtitle = "Status: ${status.labelPt}",
                    checked = optical.enabled,
                    testTag = "optics_master_switch",
                    onCheckedChange = { enabled ->
                        onCommitChange(
                            if (enabled) "Ativar Óptica" else "Desativar Óptica",
                            optical.copy(enabled = enabled)
                        )
                    }
                )
                OpticsSwitchRow(
                    title = stringResource(R.string.optics_use_profile),
                    subtitle = optical.selectedProfileName
                        ?: matchResult?.profile?.name
                        ?: "Nenhum perfil automático selecionado",
                    checked = optical.useProfileCorrection,
                    testTag = "optics_profile_switch",
                    onCheckedChange = onToggleProfileCorrection
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onAutoEstimateCa,
                        enabled = !isOpticsBusy,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("optics_auto_ca_btn")
                    ) {
                        Icon(Icons.Default.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (isOpticsBusy) "Analisando…" else stringResource(R.string.optics_auto_ca),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    OutlinedButton(
                        onClick = { showProfilePicker = true },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("optics_open_picker_quick_btn")
                    ) {
                        Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Perfis", style = MaterialTheme.typography.labelSmall)
                    }
                }
                if (optical.chromaticAberration.lowConfidenceWarning) {
                    Text(
                        text = "Aviso: baixa confiança na detecção automática de aberração cromática (${(optical.chromaticAberration.autoConfidence * 100).toInt()}%). Ajuste manualmente se necessário.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }

            // 2. Perfil de lente
            1 -> {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text(
                            text = metadataSummary?.displayCameraLabelPt ?: "Câmera não identificada",
                            style = MaterialTheme.typography.labelLarge
                        )
                        val lensLine = buildString {
                            append(metadataSummary?.displayLensLabelPt ?: "Lente não identificada")
                            metadataSummary?.focalLengthMm?.let { append(" • ${String.format("%.1f", it)}mm") }
                            metadataSummary?.apertureFNumber?.let { append(" • f/${String.format("%.1f", it)}") }
                        }
                        Text(
                            text = lensLine,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (matchResult != null) {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = matchResult.matchReasonPt,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        metadataSummary?.camera2CalibrationNotePt?.let { note ->
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = note,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Button(
                        onClick = { showProfilePicker = true },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("optics_select_profile_btn")
                    ) {
                        Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = optical.selectedProfileName ?: stringResource(R.string.optics_select_profile),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (optical.selectedProfileId != null) {
                        OutlinedButton(
                            onClick = onClearProfile,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Text("Limpar", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(
                        onClick = { showCreateCustomDialog = true },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Salvar perfil", style = MaterialTheme.typography.labelSmall)
                    }
                    OutlinedButton(
                        onClick = onImportProfileClick,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("optics_import_profile_btn")
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Importar XML/JSON", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            // 3. Correções manuais
            2 -> {
                PrecisionSlider(
                    label = stringResource(R.string.optics_distortion),
                    value = optical.distortion.manualDistortion,
                    valueRange = -100f..100f,
                    hapticsEnabled = hapticsEnabled,
                    onValueChange = { v ->
                        onInteractive(
                            optical.copy(
                                enabled = true,
                                distortion = optical.distortion.copy(manualDistortion = v)
                            )
                        )
                    },
                    onValueChangeFinished = { onCommit("Distorção óptica") }
                )
                PrecisionSlider(
                    label = stringResource(R.string.optics_scale),
                    value = optical.distortion.scale * 100f,
                    valueRange = 75f..135f,
                    formatValue = { "${it.toInt()}%" },
                    hapticsEnabled = hapticsEnabled,
                    onValueChange = { v ->
                        onInteractive(
                            optical.copy(
                                enabled = true,
                                distortion = optical.distortion.copy(scale = v / 100f)
                            )
                        )
                    },
                    onValueChangeFinished = { onCommit("Escala óptica") }
                )
                PrecisionSlider(
                    label = stringResource(R.string.optics_vignette),
                    value = optical.vignette.amount,
                    valueRange = -100f..100f,
                    hapticsEnabled = hapticsEnabled,
                    onValueChange = { v ->
                        onInteractive(
                            optical.copy(
                                enabled = true,
                                vignette = optical.vignette.copy(enabled = true, amount = v)
                            )
                        )
                    },
                    onValueChangeFinished = { onCommit("Vinheta óptica") }
                )
                PrecisionSlider(
                    label = stringResource(R.string.optics_vignette_midpoint),
                    value = optical.vignette.midpoint,
                    valueRange = 5f..95f,
                    hapticsEnabled = hapticsEnabled,
                    onValueChange = { v ->
                        onInteractive(
                            optical.copy(
                                enabled = true,
                                vignette = optical.vignette.copy(enabled = true, midpoint = v)
                            )
                        )
                    },
                    onValueChangeFinished = { onCommit("Ponto médio vinheta óptica") }
                )
                PrecisionSlider(
                    label = stringResource(R.string.optics_ca_red_cyan),
                    value = optical.chromaticAberration.redCyan,
                    valueRange = -100f..100f,
                    hapticsEnabled = hapticsEnabled,
                    onValueChange = { v ->
                        onInteractive(
                            optical.copy(
                                enabled = true,
                                chromaticAberration = optical.chromaticAberration.copy(enabled = true, redCyan = v)
                            )
                        )
                    },
                    onValueChangeFinished = { onCommit("Aberração Vermelho/Ciano") }
                )
                PrecisionSlider(
                    label = stringResource(R.string.optics_ca_blue_yellow),
                    value = optical.chromaticAberration.blueYellow,
                    valueRange = -100f..100f,
                    hapticsEnabled = hapticsEnabled,
                    onValueChange = { v ->
                        onInteractive(
                            optical.copy(
                                enabled = true,
                                chromaticAberration = optical.chromaticAberration.copy(enabled = true, blueYellow = v)
                            )
                        )
                    },
                    onValueChangeFinished = { onCommit("Aberração Azul/Amarelo") }
                )

                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(
                        selected = isDefringeEyedropperActive,
                        onClick = onToggleDefringeEyedropper,
                        leadingIcon = {
                            Icon(Icons.Default.Colorize, contentDescription = null, modifier = Modifier.size(16.dp))
                        },
                        label = { Text(stringResource(R.string.optics_defringe_eyedropper), style = MaterialTheme.typography.labelSmall) },
                        modifier = Modifier.testTag("optics_defringe_eyedropper_btn")
                    )
                    FilterChip(
                        selected = optical.defringe.showAffectedOverlay,
                        onClick = {
                            onCommitChange(
                                "Prévia de franjas",
                                optical.copy(
                                    enabled = true,
                                    defringe = optical.defringe.copy(
                                        enabled = true,
                                        showAffectedOverlay = !optical.defringe.showAffectedOverlay
                                    )
                                )
                            )
                        },
                        label = { Text("Destacar", style = MaterialTheme.typography.labelSmall) }
                    )
                }

                PrecisionSlider(
                    label = stringResource(R.string.optics_defringe_purple),
                    value = optical.defringe.purpleAmount,
                    valueRange = 0f..100f,
                    hapticsEnabled = hapticsEnabled,
                    onValueChange = { v ->
                        onInteractive(
                            optical.copy(
                                enabled = true,
                                defringe = optical.defringe.copy(enabled = true, purpleAmount = v)
                            )
                        )
                    },
                    onValueChangeFinished = { onCommit("Remover franjas roxas") }
                )
                PrecisionSlider(
                    label = stringResource(R.string.optics_defringe_green),
                    value = optical.defringe.greenAmount,
                    valueRange = 0f..100f,
                    hapticsEnabled = hapticsEnabled,
                    onValueChange = { v ->
                        onInteractive(
                            optical.copy(
                                enabled = true,
                                defringe = optical.defringe.copy(enabled = true, greenAmount = v)
                            )
                        )
                    },
                    onValueChangeFinished = { onCommit("Remover franjas verdes") }
                )
            }

            // 4. Ferramentas avançadas
            else -> {
                Text("Modelo matemático de distorção", style = MaterialTheme.typography.labelMedium)
                Spacer(Modifier.height(4.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(OpticalDistortionModel.entries) { model ->
                        FilterChip(
                            selected = optical.distortion.model == model,
                            onClick = {
                                onCommitChange(
                                    "Modelo óptico",
                                    optical.copy(
                                        enabled = true,
                                        distortion = optical.distortion.copy(model = model)
                                    )
                                )
                            },
                            label = { Text(model.name.replace("LENSFUN_", ""), style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
                OpticsSwitchRow(
                    title = "Auto-corte óptico (evitar bordas pretas)",
                    subtitle = "Ajusta escala inscrita automaticamente ao corrigir distorção",
                    checked = optical.distortion.autoCrop,
                    testTag = "optics_autocrop_switch",
                    onCheckedChange = { checked ->
                        onCommitChange(
                            "Auto-corte óptico",
                            optical.copy(distortion = optical.distortion.copy(autoCrop = checked))
                        )
                    }
                )
                PrecisionSlider(
                    label = "Intensidade da distorção (%)",
                    value = optical.distortion.intensity,
                    valueRange = 0f..200f,
                    formatValue = { "${it.toInt()}%" },
                    hapticsEnabled = hapticsEnabled,
                    onValueChange = { v ->
                        onInteractive(optical.copy(enabled = true, distortion = optical.distortion.copy(intensity = v)))
                    },
                    onValueChangeFinished = { onCommit("Intensidade da distorção") }
                )
                PrecisionSlider(
                    label = "Centro óptico X",
                    value = optical.distortion.opticalCenterX * 100f,
                    valueRange = 35f..65f,
                    formatValue = { "${it.toInt()}%" },
                    hapticsEnabled = hapticsEnabled,
                    onValueChange = { v ->
                        onInteractive(optical.copy(enabled = true, distortion = optical.distortion.copy(opticalCenterX = v / 100f)))
                    },
                    onValueChangeFinished = { onCommit("Centro óptico X") }
                )
                PrecisionSlider(
                    label = "Centro óptico Y",
                    value = optical.distortion.opticalCenterY * 100f,
                    valueRange = 35f..65f,
                    formatValue = { "${it.toInt()}%" },
                    hapticsEnabled = hapticsEnabled,
                    onValueChange = { v ->
                        onInteractive(optical.copy(enabled = true, distortion = optical.distortion.copy(opticalCenterY = v / 100f)))
                    },
                    onValueChangeFinished = { onCommit("Centro óptico Y") }
                )
                Spacer(Modifier.height(4.dp))
                OutlinedButton(
                    onClick = onRunApproximateCalibration,
                    enabled = !isOpticsBusy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("optics_calibrate_lines_btn")
                ) {
                    Icon(Icons.Default.Straighten, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.optics_calibrate_lines), style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }

    if (showProfilePicker) {
        LensProfilePickerDialog(
            profiles = availableProfiles,
            selectedProfileId = optical.selectedProfileId,
            onDismiss = { showProfilePicker = false },
            onSelect = { profile ->
                onSelectProfile(profile)
                showProfilePicker = false
            },
            onToggleFavorite = onToggleFavoriteProfile,
            onDuplicate = onDuplicateProfile,
            onExport = onExportProfile,
            onDelete = onDeleteCustomProfile
        )
    }

    if (showCreateCustomDialog) {
        var name by remember {
            mutableStateOf(metadataSummary?.displayLensLabelPt ?: "Meu perfil óptico")
        }
        AlertDialog(
            onDismissRequest = { showCreateCustomDialog = false },
            title = { Text("Salvar perfil de lente personalizado") },
            text = {
                Column {
                    Text(
                        "Os coeficientes atuais de distorção, aberração cromática e vinheta óptica serão salvos localmente em formato JSON.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Nome do perfil") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onSaveCustomProfileFromCurrent(name.trim().ifBlank { "Perfil Personalizado" })
                        showCreateCustomDialog = false
                    }
                ) {
                    Text(stringResource(R.string.action_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateCustomDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun OpticsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}

@Composable
private fun LensProfilePickerDialog(
    profiles: List<LensProfile>,
    selectedProfileId: String?,
    onDismiss: () -> Unit,
    onSelect: (LensProfile) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onDuplicate: (LensProfile) -> Unit,
    onExport: (LensProfile) -> Unit,
    onDelete: (String) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var favoritesOnly by remember { mutableStateOf(false) }

    val filtered = remember(profiles, query, favoritesOnly) {
        val q = query.trim().lowercase()
        profiles.filter { p ->
            (!favoritesOnly || p.isFavorite) && (
                q.isEmpty() ||
                    p.name.lowercase().contains(q) ||
                    p.maker.lowercase().contains(q) ||
                    p.lensModel.lowercase().contains(q) ||
                    p.mount.lowercase().contains(q)
                )
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Perfis de Lente (${filtered.size})") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Buscar fabricante, lente ou baioneta…") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("lens_profile_search_input")
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = !favoritesOnly,
                        onClick = { favoritesOnly = false },
                        label = { Text("Todos", style = MaterialTheme.typography.labelSmall) }
                    )
                    FilterChip(
                        selected = favoritesOnly,
                        onClick = { favoritesOnly = true },
                        label = { Text("Favoritos", style = MaterialTheme.typography.labelSmall) }
                    )
                }
                Spacer(Modifier.height(6.dp))
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(filtered, key = { it.id }) { profile ->
                        val isSelected = profile.id == selectedProfileId
                        Surface(
                            color = if (isSelected) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(profile) }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = profile.name,
                                        style = MaterialTheme.typography.labelLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val badge = when {
                                        profile.isApproximateCalibration -> "Aproximado (Local)"
                                        profile.isBuiltIn -> "Lensfun • ${profile.mount}"
                                        else -> "Personalizado • ${profile.mount}"
                                    }
                                    Text(
                                        text = "$badge • ${profile.distortionPoints.size} dist • ${profile.tcaPoints.size} CA • ${profile.vignettePoints.size} vinheta",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                IconButton(
                                    onClick = { onToggleFavorite(profile.id) },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        if (profile.isFavorite) Icons.Default.Star else Icons.Default.StarBorder,
                                        contentDescription = "Favoritar",
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                IconButton(
                                    onClick = { onDuplicate(profile) },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = "Duplicar", modifier = Modifier.size(16.dp))
                                }
                                IconButton(
                                    onClick = { onExport(profile) },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(Icons.Default.Upload, contentDescription = "Exportar", modifier = Modifier.size(16.dp))
                                }
                                if (!profile.isBuiltIn) {
                                    IconButton(
                                        onClick = { onDelete(profile.id) },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.Delete,
                                            contentDescription = "Excluir",
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close))
            }
        }
    )
}
