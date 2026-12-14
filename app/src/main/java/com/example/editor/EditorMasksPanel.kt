package com.example.editor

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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BlurOn
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FilterBAndW
import androidx.compose.material.icons.filled.InvertColors
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.WbCloudy
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.model.LocalMaskAdjustments
import com.example.domain.model.MaskCompositionOp
import com.example.domain.model.MaskLayer
import com.example.domain.model.MaskOverlayMode
import com.example.domain.model.MaskRefinementSettings
import com.example.domain.model.MaskType

private enum class MaskDetailTab(val labelPt: String) {
    ADJUST("Ajustes"),
    BLUR("Desfoque"),
    REFINE("Refinar"),
    COMPOSE("Compor")
}

@Composable
fun MasksToolPanel(
    uiState: EditorUiState,
    onAddManualMask: (MaskType) -> Unit,
    onCreateAiMask: (MaskType) -> Unit,
    onToggleAiObjectSelect: () -> Unit,
    onCancelAiMasking: () -> Unit,
    onSelectMask: (String) -> Unit,
    onToggleOverlay: () -> Unit,
    onSelectOverlayMode: (MaskOverlayMode) -> Unit,
    onToggleRefinementBrush: (Boolean) -> Unit,
    onBrushSizeChange: (Float) -> Unit,
    onBrushEraserChange: (Boolean) -> Unit,
    onUpdateMask: (String, Boolean, (MaskLayer) -> MaskLayer) -> Unit,
    onAddSubMask: (String, MaskCompositionOp, MaskType) -> Unit,
    onRemoveSubMask: (String, String) -> Unit,
    onToggleSubMaskInvert: (String, String) -> Unit,
    onDuplicateMask: (String) -> Unit,
    onDeleteMask: (String) -> Unit
) {
    val layers = uiState.adjustments.masks.layers
    val active = layers.find { it.id == uiState.selectedMaskId }
    var activeTab by remember { mutableStateOf(MaskDetailTab.ADJUST) }
    var selectedComposeOp by remember { mutableStateOf(MaskCompositionOp.ADD) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .testTag("editor_masks_panel")
    ) {
        // AI Segmentation Progress Banner
        if (uiState.isAiMaskingInProgress) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
                    .testTag("mask_ai_progress_banner")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                    Text(
                        text = uiState.aiMaskingLabel ?: stringResource(R.string.mask_ai_processing),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = onCancelAiMasking,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                    ) {
                        Text("Cancelar", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }

        // Row 1: On-Device AI Intelligent Selection Chips
        Text(
            text = stringResource(R.string.mask_ai_section_title),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.height(4.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                FilterChip(
                    selected = false,
                    enabled = !uiState.isAiMaskingInProgress,
                    onClick = { onCreateAiMask(MaskType.AI_SUBJECT) },
                    leadingIcon = { Icon(Icons.Default.AutoAwesome, null, modifier = Modifier.size(15.dp)) },
                    label = { Text(stringResource(R.string.mask_ai_subject), style = MaterialTheme.typography.labelMedium) },
                    modifier = Modifier.testTag("mask_ai_subject_chip")
                )
            }
            item {
                FilterChip(
                    selected = false,
                    enabled = !uiState.isAiMaskingInProgress,
                    onClick = { onCreateAiMask(MaskType.AI_PERSON) },
                    leadingIcon = { Icon(Icons.Default.Person, null, modifier = Modifier.size(15.dp)) },
                    label = { Text(stringResource(R.string.mask_ai_person), style = MaterialTheme.typography.labelMedium) },
                    modifier = Modifier.testTag("mask_ai_person_chip")
                )
            }
            item {
                FilterChip(
                    selected = false,
                    enabled = !uiState.isAiMaskingInProgress,
                    onClick = { onCreateAiMask(MaskType.AI_BACKGROUND) },
                    leadingIcon = { Icon(Icons.Default.BlurOn, null, modifier = Modifier.size(15.dp)) },
                    label = { Text(stringResource(R.string.mask_ai_background), style = MaterialTheme.typography.labelMedium) },
                    modifier = Modifier.testTag("mask_ai_background_chip")
                )
            }
            item {
                FilterChip(
                    selected = false,
                    enabled = !uiState.isAiMaskingInProgress,
                    onClick = { onCreateAiMask(MaskType.AI_SKY) },
                    leadingIcon = { Icon(Icons.Default.WbCloudy, null, modifier = Modifier.size(15.dp)) },
                    label = { Text(stringResource(R.string.mask_ai_sky), style = MaterialTheme.typography.labelMedium) },
                    modifier = Modifier.testTag("mask_ai_sky_chip")
                )
            }
            item {
                FilterChip(
                    selected = uiState.isAiObjectSelectActive,
                    enabled = !uiState.isAiMaskingInProgress,
                    onClick = onToggleAiObjectSelect,
                    leadingIcon = { Icon(Icons.Default.TouchApp, null, modifier = Modifier.size(15.dp)) },
                    label = { Text(stringResource(R.string.mask_ai_object), style = MaterialTheme.typography.labelMedium) },
                    modifier = Modifier.testTag("mask_ai_object_chip")
                )
            }
        }

        // Row 2: Classic Parametric Masks
        Spacer(Modifier.height(4.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                FilterChip(
                    selected = false,
                    onClick = { onAddManualMask(MaskType.LINEAR_GRADIENT) },
                    leadingIcon = { Icon(Icons.Default.Add, null, modifier = Modifier.size(14.dp)) },
                    label = { Text("Linear", style = MaterialTheme.typography.labelMedium) }
                )
            }
            item {
                FilterChip(
                    selected = false,
                    onClick = { onAddManualMask(MaskType.RADIAL_GRADIENT) },
                    leadingIcon = { Icon(Icons.Default.Add, null, modifier = Modifier.size(14.dp)) },
                    label = { Text("Radial", style = MaterialTheme.typography.labelMedium) }
                )
            }
            item {
                FilterChip(
                    selected = false,
                    onClick = { onAddManualMask(MaskType.BRUSH) },
                    leadingIcon = { Icon(Icons.Default.Add, null, modifier = Modifier.size(14.dp)) },
                    label = { Text("Pincel", style = MaterialTheme.typography.labelMedium) }
                )
            }
            item {
                FilterChip(
                    selected = false,
                    onClick = { onAddManualMask(MaskType.LUMINANCE_RANGE) },
                    leadingIcon = { Icon(Icons.Default.Add, null, modifier = Modifier.size(14.dp)) },
                    label = { Text("Luminância", style = MaterialTheme.typography.labelMedium) }
                )
            }
            item {
                FilterChip(
                    selected = false,
                    onClick = { onAddManualMask(MaskType.COLOR_RANGE) },
                    leadingIcon = { Icon(Icons.Default.Add, null, modifier = Modifier.size(14.dp)) },
                    label = { Text("Cor", style = MaterialTheme.typography.labelMedium) }
                )
            }
        }

        if (layers.isEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Selecione Assunto, Pessoa, Fundo, Céu ou Objeto com IA no dispositivo — ou adicione uma máscara manual acima.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            return
        }

        // Layer Strip
        Spacer(Modifier.height(6.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(layers, key = { it.id }) { layer ->
                val covSuffix = layer.aiMaskCoveragePercent?.let { " ($it%)" } ?: ""
                FilterChip(
                    selected = layer.id == active?.id,
                    onClick = { onSelectMask(layer.id) },
                    leadingIcon = {
                        Icon(
                            if (layer.type.isAiMask) Icons.Default.AutoAwesome else Icons.Default.Layers,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp)
                        )
                    },
                    label = {
                        Text(
                            text = "${layer.name}$covSuffix",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                )
            }
        }

        if (active != null) {
            if (!active.aiMaskSourceLabel.isNullOrBlank()) {
                Text(
                    text = "Origem: ${active.aiMaskSourceLabel}" +
                        if (active.components.isNotEmpty()) " • ${active.components.size} submáscara(s)" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }

            // Active Layer Controls Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Ativa", style = MaterialTheme.typography.labelMedium)
                    Spacer(Modifier.width(4.dp))
                    Switch(
                        checked = active.enabled,
                        onCheckedChange = { enabled ->
                            onUpdateMask(active.id, false) { it.copy(enabled = enabled) }
                        }
                    )
                }
                Row {
                    IconButton(onClick = onToggleOverlay, modifier = Modifier.testTag("mask_toggle_overlay_btn")) {
                        Icon(
                            if (uiState.showMaskOverlay) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                            contentDescription = stringResource(R.string.mask_overlay),
                            tint = if (uiState.showMaskOverlay) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = { onUpdateMask(active.id, false) { it.copy(inverted = !it.inverted) } },
                        modifier = Modifier.testTag("mask_invert_btn")
                    ) {
                        Icon(
                            Icons.Default.InvertColors,
                            contentDescription = stringResource(R.string.mask_invert),
                            tint = if (active.inverted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = { onDuplicateMask(active.id) }) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "Duplicar máscara")
                    }
                    IconButton(onClick = { onDeleteMask(active.id) }) {
                        Icon(Icons.Default.Delete, contentDescription = "Excluir máscara", tint = MaterialTheme.colorScheme.error)
                    }
                }
            }

            // Overlay visualization mode chips when overlay is visible
            if (uiState.showMaskOverlay) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(MaskOverlayMode.entries) { mode ->
                        FilterChip(
                            selected = uiState.maskOverlayMode == mode,
                            onClick = { onSelectOverlayMode(mode) },
                            leadingIcon = if (mode == MaskOverlayMode.BLACK_WHITE_ALPHA) {
                                { Icon(Icons.Default.FilterBAndW, null, modifier = Modifier.size(13.dp)) }
                            } else null,
                            label = { Text(mode.labelPt, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
            }

            // 4 Sub-tabs: Ajustes | Desfoque | Refinar | Compor
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                MaskDetailTab.entries.forEach { tab ->
                    FilterChip(
                        selected = activeTab == tab,
                        onClick = { activeTab = tab },
                        label = { Text(tab.labelPt, style = MaterialTheme.typography.labelMedium) },
                        modifier = Modifier.testTag("mask_tab_${tab.name.lowercase()}")
                    )
                }
            }

            Spacer(Modifier.height(4.dp))

            when (activeTab) {
                MaskDetailTab.ADJUST -> {
                    val adj = active.adjustments
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(
                            onClick = {
                                onUpdateMask(active.id, false) {
                                    it.copy(
                                        adjustments = LocalMaskAdjustments(
                                            backgroundBlur = it.adjustments.backgroundBlur,
                                            bokehHighlightBoost = it.adjustments.bokehHighlightBoost,
                                            blurEdgeProtection = it.adjustments.blurEdgeProtection
                                        )
                                    )
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 6.dp)
                        ) {
                            Icon(Icons.Default.RestartAlt, null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Redefinir ajustes", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    PrecisionSlider(
                        label = "Exposição local",
                        value = adj.exposure,
                        valueRange = -4f..4f,
                        formatValue = { String.format("%+.2f EV", it) },
                        hapticsEnabled = uiState.hapticFeedbackEnabled,
                        onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(adjustments = it.adjustments.copy(exposure = v)) } },
                        onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                    )
                    PrecisionSlider(
                        label = "Contraste local",
                        value = adj.contrast,
                        valueRange = -100f..100f,
                        hapticsEnabled = uiState.hapticFeedbackEnabled,
                        onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(adjustments = it.adjustments.copy(contrast = v)) } },
                        onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                    )
                    PrecisionSlider(
                        label = "Realces locais",
                        value = adj.highlights,
                        valueRange = -100f..100f,
                        hapticsEnabled = uiState.hapticFeedbackEnabled,
                        onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(adjustments = it.adjustments.copy(highlights = v)) } },
                        onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                    )
                    PrecisionSlider(
                        label = "Sombras locais",
                        value = adj.shadows,
                        valueRange = -100f..100f,
                        hapticsEnabled = uiState.hapticFeedbackEnabled,
                        onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(adjustments = it.adjustments.copy(shadows = v)) } },
                        onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                    )
                    PrecisionSlider(
                        label = "Brancos locais",
                        value = adj.whites,
                        valueRange = -100f..100f,
                        hapticsEnabled = uiState.hapticFeedbackEnabled,
                        onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(adjustments = it.adjustments.copy(whites = v)) } },
                        onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                    )
                    PrecisionSlider(
                        label = "Pretos locais",
                        value = adj.blacks,
                        valueRange = -100f..100f,
                        hapticsEnabled = uiState.hapticFeedbackEnabled,
                        onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(adjustments = it.adjustments.copy(blacks = v)) } },
                        onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                    )
                    PrecisionSlider(
                        label = "Temperatura local",
                        value = adj.temperature,
                        valueRange = -100f..100f,
                        hapticsEnabled = uiState.hapticFeedbackEnabled,
                        onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(adjustments = it.adjustments.copy(temperature = v)) } },
                        onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                    )
                    PrecisionSlider(
                        label = "Matiz local",
                        value = adj.tint,
                        valueRange = -100f..100f,
                        hapticsEnabled = uiState.hapticFeedbackEnabled,
                        onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(adjustments = it.adjustments.copy(tint = v)) } },
                        onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                    )
                    PrecisionSlider(
                        label = "Vibração local",
                        value = adj.vibrance,
                        valueRange = -100f..100f,
                        hapticsEnabled = uiState.hapticFeedbackEnabled,
                        onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(adjustments = it.adjustments.copy(vibrance = v)) } },
                        onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                    )
                    PrecisionSlider(
                        label = "Saturação local",
                        value = adj.saturation,
                        valueRange = -100f..100f,
                        hapticsEnabled = uiState.hapticFeedbackEnabled,
                        onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(adjustments = it.adjustments.copy(saturation = v)) } },
                        onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                    )
                    PrecisionSlider(
                        label = "Claridade local",
                        value = adj.clarity,
                        valueRange = -100f..100f,
                        hapticsEnabled = uiState.hapticFeedbackEnabled,
                        onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(adjustments = it.adjustments.copy(clarity = v)) } },
                        onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                    )
                    PrecisionSlider(
                        label = "Desembaçar local",
                        value = adj.dehaze,
                        valueRange = -100f..100f,
                        hapticsEnabled = uiState.hapticFeedbackEnabled,
                        onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(adjustments = it.adjustments.copy(dehaze = v)) } },
                        onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                    )
                    PrecisionSlider(
                        label = "Nitidez local",
                        value = adj.sharpness,
                        valueRange = 0f..100f,
                        hapticsEnabled = uiState.hapticFeedbackEnabled,
                        onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(adjustments = it.adjustments.copy(sharpness = v)) } },
                        onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                    )
                    PrecisionSlider(
                        label = stringResource(R.string.mask_opacity),
                        value = active.opacity * 100f,
                        valueRange = 0f..100f,
                        defaultValue = 100f,
                        formatValue = { "${it.toInt()}%" },
                        hapticsEnabled = uiState.hapticFeedbackEnabled,
                        onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(opacity = v / 100f) } },
                        onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                    )
                }

                MaskDetailTab.BLUR -> {
                    val adj = active.adjustments
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = {
                                onUpdateMask(active.id, false) {
                                    it.copy(
                                        adjustments = it.adjustments.copy(
                                            backgroundBlur = 45f,
                                            bokehHighlightBoost = 40f,
                                            blurEdgeProtection = 90f
                                        )
                                    )
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.testTag("mask_portrait_bokeh_preset_btn")
                        ) {
                            Icon(Icons.Default.BlurOn, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Bokeh Retrato f/2.0", style = MaterialTheme.typography.labelMedium)
                        }
                        TextButton(
                            onClick = {
                                onUpdateMask(active.id, false) {
                                    it.copy(adjustments = it.adjustments.copy(backgroundBlur = 0f))
                                }
                            }
                        ) {
                            Text("Zerar", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    PrecisionSlider(
                        label = stringResource(R.string.mask_bg_blur),
                        value = adj.backgroundBlur,
                        valueRange = 0f..100f,
                        formatValue = { "${it.toInt()}%" },
                        hapticsEnabled = uiState.hapticFeedbackEnabled,
                        onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(adjustments = it.adjustments.copy(backgroundBlur = v)) } },
                        onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                    )
                    PrecisionSlider(
                        label = stringResource(R.string.mask_bokeh_highlights),
                        value = adj.bokehHighlightBoost,
                        valueRange = 0f..100f,
                        defaultValue = 25f,
                        formatValue = { "${it.toInt()}%" },
                        hapticsEnabled = uiState.hapticFeedbackEnabled,
                        onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(adjustments = it.adjustments.copy(bokehHighlightBoost = v)) } },
                        onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                    )
                    PrecisionSlider(
                        label = stringResource(R.string.mask_blur_edge_protect),
                        value = adj.blurEdgeProtection,
                        valueRange = 0f..100f,
                        defaultValue = 80f,
                        formatValue = { "${it.toInt()}%" },
                        hapticsEnabled = uiState.hapticFeedbackEnabled,
                        onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(adjustments = it.adjustments.copy(blurEdgeProtection = v)) } },
                        onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                    )
                }

                MaskDetailTab.REFINE -> {
                    val ref = active.refinement
                    // Direct canvas brush touch-up controls (works on both BRUSH and any AI mask!)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val brushOn = active.type == MaskType.BRUSH || uiState.isRefinementBrushActive
                        FilterChip(
                            selected = brushOn && !uiState.isBrushEraser,
                            onClick = {
                                onToggleRefinementBrush(true)
                                onBrushEraserChange(false)
                            },
                            leadingIcon = { Icon(Icons.Default.Brush, null, modifier = Modifier.size(14.dp)) },
                            label = { Text("Pintar (+)", style = MaterialTheme.typography.labelSmall) }
                        )
                        FilterChip(
                            selected = brushOn && uiState.isBrushEraser,
                            onClick = {
                                onToggleRefinementBrush(true)
                                onBrushEraserChange(true)
                            },
                            label = { Text("Apagar (−)", style = MaterialTheme.typography.labelSmall) }
                        )
                        if (active.type != MaskType.BRUSH && uiState.isRefinementBrushActive) {
                            FilterChip(
                                selected = false,
                                onClick = { onToggleRefinementBrush(false) },
                                label = { Text("Parar", style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        if (active.brushPoints.isNotEmpty() || active.refinementBrushPoints.isNotEmpty()) {
                            TextButton(
                                onClick = {
                                    onUpdateMask(active.id, false) {
                                        it.copy(brushPoints = emptyList(), refinementBrushPoints = emptyList())
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 4.dp)
                            ) {
                                Text("Limpar", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }

                    if (active.type == MaskType.BRUSH || uiState.isRefinementBrushActive) {
                        PrecisionSlider(
                            label = stringResource(R.string.mask_brush_size),
                            value = uiState.brushSize * 100f,
                            valueRange = 2f..25f,
                            defaultValue = 8f,
                            formatValue = { "${it.toInt()}%" },
                            hapticsEnabled = uiState.hapticFeedbackEnabled,
                            onValueChange = { onBrushSizeChange(it / 100f) },
                            onValueChangeFinished = {}
                        )
                    }

                    // Parametric geometry sliders when classic mask is selected
                    when (active.type) {
                        MaskType.LINEAR_GRADIENT -> PrecisionSlider(
                            label = "Alcance vertical",
                            value = active.endY * 100f,
                            valueRange = 10f..100f,
                            defaultValue = 65f,
                            formatValue = { "${it.toInt()}%" },
                            hapticsEnabled = uiState.hapticFeedbackEnabled,
                            onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(endY = v / 100f) } },
                            onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                        )
                        MaskType.RADIAL_GRADIENT -> PrecisionSlider(
                            label = "Raio da elipse",
                            value = active.radiusX * 100f,
                            valueRange = 10f..90f,
                            defaultValue = 35f,
                            formatValue = { "${it.toInt()}%" },
                            hapticsEnabled = uiState.hapticFeedbackEnabled,
                            onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(radiusX = v / 100f, radiusY = v / 100f) } },
                            onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                        )
                        MaskType.LUMINANCE_RANGE -> PrecisionSlider(
                            label = "Luminância mínima",
                            value = active.lumMin * 100f,
                            valueRange = 0f..95f,
                            defaultValue = 55f,
                            formatValue = { "${it.toInt()}%" },
                            hapticsEnabled = uiState.hapticFeedbackEnabled,
                            onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(lumMin = (v / 100f).coerceAtMost(it.lumMax - 0.05f)) } },
                            onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                        )
                        MaskType.COLOR_RANGE -> PrecisionSlider(
                            label = "Matiz alvo",
                            value = active.targetHueDeg,
                            valueRange = 0f..360f,
                            defaultValue = 210f,
                            formatValue = { "${it.toInt()}°" },
                            hapticsEnabled = uiState.hapticFeedbackEnabled,
                            onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(targetHueDeg = v) } },
                            onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                        )
                        else -> Unit
                    }

                    // Professional matte refinement controls
                    PrecisionSlider(
                        label = stringResource(R.string.mask_refine_feather),
                        value = ref.featherRadius,
                        valueRange = 0f..24f,
                        formatValue = { "${it.toInt()} px" },
                        hapticsEnabled = uiState.hapticFeedbackEnabled,
                        onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(refinement = it.refinement.copy(featherRadius = v)) } },
                        onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                    )
                    PrecisionSlider(
                        label = stringResource(R.string.mask_refine_expand),
                        value = ref.expandContract,
                        valueRange = -12f..12f,
                        formatValue = { String.format("%+.0f px", it) },
                        hapticsEnabled = uiState.hapticFeedbackEnabled,
                        onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(refinement = it.refinement.copy(expandContract = v)) } },
                        onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                    )
                    PrecisionSlider(
                        label = stringResource(R.string.mask_refine_edge_smooth),
                        value = ref.edgeSmoothness,
                        valueRange = 0f..100f,
                        formatValue = { "${it.toInt()}%" },
                        hapticsEnabled = uiState.hapticFeedbackEnabled,
                        onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(refinement = it.refinement.copy(edgeSmoothness = v)) } },
                        onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                    )
                    PrecisionSlider(
                        label = stringResource(R.string.mask_refine_contrast),
                        value = ref.contrast,
                        valueRange = -100f..100f,
                        hapticsEnabled = uiState.hapticFeedbackEnabled,
                        onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(refinement = it.refinement.copy(contrast = v)) } },
                        onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                    )
                    PrecisionSlider(
                        label = stringResource(R.string.mask_refine_threshold),
                        value = ref.threshold * 100f,
                        valueRange = 5f..95f,
                        defaultValue = 50f,
                        formatValue = { "${it.toInt()}%" },
                        hapticsEnabled = uiState.hapticFeedbackEnabled,
                        onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(refinement = it.refinement.copy(threshold = v / 100f)) } },
                        onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                    )
                    PrecisionSlider(
                        label = stringResource(R.string.mask_refine_density),
                        value = ref.density,
                        valueRange = 0f..100f,
                        defaultValue = 100f,
                        formatValue = { "${it.toInt()}%" },
                        hapticsEnabled = uiState.hapticFeedbackEnabled,
                        onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(refinement = it.refinement.copy(density = v)) } },
                        onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(
                            onClick = { onUpdateMask(active.id, false) { it.copy(refinement = MaskRefinementSettings()) } }
                        ) {
                            Text("Redefinir refino", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }

                MaskDetailTab.COMPOSE -> {
                    Text(
                        text = "Combine esta máscara com submáscaras usando Somar (+), Subtrair (−) ou Interseção (∩):",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MaskCompositionOp.entries.forEach { op ->
                            FilterChip(
                                selected = selectedComposeOp == op,
                                onClick = { selectedComposeOp = op },
                                label = { Text("${op.symbol} ${op.labelPt}", style = MaterialTheme.typography.labelMedium) }
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val subTypes = listOf(
                            MaskType.LINEAR_GRADIENT,
                            MaskType.RADIAL_GRADIENT,
                            MaskType.LUMINANCE_RANGE,
                            MaskType.COLOR_RANGE,
                            MaskType.AI_SUBJECT,
                            MaskType.AI_PERSON,
                            MaskType.AI_BACKGROUND,
                            MaskType.AI_SKY
                        )
                        items(subTypes) { subType ->
                            FilterChip(
                                selected = false,
                                enabled = !uiState.isAiMaskingInProgress,
                                onClick = { onAddSubMask(active.id, selectedComposeOp, subType) },
                                leadingIcon = {
                                    Text(selectedComposeOp.symbol, style = MaterialTheme.typography.labelMedium)
                                },
                                label = { Text(subType.displayLabelPt, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                    if (active.components.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        active.components.forEach { comp ->
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                shape = RoundedCornerShape(6.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 2.dp)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "${comp.operation.symbol} ${comp.name}" + if (comp.inverted) " (Inv.)" else "",
                                        style = MaterialTheme.typography.labelMedium,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(
                                        onClick = { onToggleSubMaskInvert(active.id, comp.id) },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(Icons.Default.InvertColors, contentDescription = "Inverter submáscara", modifier = Modifier.size(16.dp))
                                    }
                                    IconButton(
                                        onClick = { onRemoveSubMask(active.id, comp.id) },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(Icons.Default.Close, contentDescription = "Remover submáscara", modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
