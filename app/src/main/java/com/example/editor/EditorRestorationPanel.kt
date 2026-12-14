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
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.AutoFixNormal
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Gesture
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.Healing
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.model.CloneTransformSettings
import com.example.domain.model.PhotoDamageRepairParams
import com.example.domain.model.RestorationOperation
import com.example.domain.model.RestorationQualityMode
import com.example.domain.model.RestorationToolType

@Composable
fun RestorationToolPanel(
    uiState: EditorUiState,
    onSelectToolType: (RestorationToolType) -> Unit,
    onSelectQuality: (RestorationQualityMode) -> Unit,
    onBrushSizeChange: (Float) -> Unit,
    onFeatherChange: (Float) -> Unit,
    onStrengthChange: (Float) -> Unit,
    onOpacityChange: (Float) -> Unit,
    onColorAdaptationChange: (Float) -> Unit,
    onToggleAutoSource: (Boolean) -> Unit,
    onTogglePickSource: () -> Unit,
    onToggleLassoMode: (Boolean) -> Unit,
    onToggleEraser: (Boolean) -> Unit,
    onUpdateCloneTransform: (CloneTransformSettings) -> Unit,
    onUpdateDamageParams: (PhotoDamageRepairParams) -> Unit,
    onUseAiMaskSelection: (String, String) -> Unit,
    onApplyRestoration: () -> Unit,
    onCancelRestoration: () -> Unit,
    onClearDraft: () -> Unit,
    onSelectOperation: (String) -> Unit,
    onToggleOperationEnabled: (String) -> Unit,
    onUpdateOperationOpacity: (String, Float, Boolean) -> Unit,
    onRetryOperationVariant: (String) -> Unit,
    onMoveOperation: (String, Int) -> Unit,
    onDeleteOperation: (String) -> Unit
) {
    val activeTool = uiState.restorationTool
    val hasDraftSelection = uiState.restorationDraftStrokes.any { !it.isEraser } ||
        uiState.restorationDraftLasso.size >= 3 ||
        !uiState.restorationDraftAiMaskId.isNullOrBlank()
    val aiMasksAvailable = uiState.adjustments.masks.layers.filter { !it.aiMaskAssetId.isNullOrBlank() }
    val operations = uiState.adjustments.restoration.operations

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 6.dp)
            .testTag("editor_restoration_panel")
    ) {
        // Processing progress banner with Cancel
        if (uiState.isRestorationProcessing) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
                    .testTag("restoration_progress_banner")
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = uiState.restorationStatusLabel ?: "Processando recuperação…",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = onCancelRestoration,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            modifier = Modifier.testTag("restoration_cancel_btn")
                        ) {
                            Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.restoration_cancel))
                        }
                    }
                    LinearProgressIndicator(
                        progress = { uiState.restorationProgress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        // Tool selector chips
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("restoration_tool_selector")
        ) {
            items(RestorationToolType.entries) { tool ->
                FilterChip(
                    selected = activeTool == tool,
                    onClick = { onSelectToolType(tool) },
                    leadingIcon = {
                        val icon = when (tool) {
                            RestorationToolType.OBJECT_REMOVAL -> Icons.Default.CleaningServices
                            RestorationToolType.HEALING_BRUSH -> Icons.Default.Healing
                            RestorationToolType.SPOT_REMOVAL -> Icons.Default.AutoFixNormal
                            RestorationToolType.CLONE_STAMP -> Icons.Default.ContentCopy
                            RestorationToolType.PATCH_REPAIR -> Icons.Default.Gesture
                            RestorationToolType.PHOTO_REPAIR -> Icons.Default.AutoFixHigh
                        }
                        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
                    },
                    label = { Text(tool.labelPt, style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.testTag("restoration_tool_${tool.name.lowercase()}")
                )
            }
        }

        Spacer(Modifier.height(6.dp))

        // Primary Action Bar (Apply / Clear / Source Pick / Lasso / Eraser)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (activeTool != RestorationToolType.SPOT_REMOVAL) {
                Button(
                    onClick = onApplyRestoration,
                    enabled = hasDraftSelection && !uiState.isRestorationProcessing,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.testTag("restoration_apply_btn")
                ) {
                    Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.restoration_apply), style = MaterialTheme.typography.labelMedium)
                }
            }

            if (hasDraftSelection) {
                OutlinedButton(
                    onClick = onClearDraft,
                    enabled = !uiState.isRestorationProcessing,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier.testTag("restoration_clear_btn")
                ) {
                    Text(stringResource(R.string.restoration_clear_selection), style = MaterialTheme.typography.labelSmall)
                }
            }

            if (activeTool in setOf(
                    RestorationToolType.CLONE_STAMP,
                    RestorationToolType.HEALING_BRUSH,
                    RestorationToolType.PATCH_REPAIR
                )
            ) {
                FilterChip(
                    selected = uiState.restorationIsPickingSource,
                    onClick = onTogglePickSource,
                    leadingIcon = { Icon(Icons.Default.GpsFixed, contentDescription = null, modifier = Modifier.size(15.dp)) },
                    label = { Text(stringResource(R.string.restoration_pick_source), style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.testTag("restoration_pick_source_chip")
                )
            }

            if (activeTool in setOf(RestorationToolType.OBJECT_REMOVAL, RestorationToolType.PATCH_REPAIR, RestorationToolType.PHOTO_REPAIR)) {
                FilterChip(
                    selected = uiState.restorationIsLassoMode,
                    onClick = { onToggleLassoMode(!uiState.restorationIsLassoMode) },
                    leadingIcon = { Icon(Icons.Default.Gesture, contentDescription = null, modifier = Modifier.size(15.dp)) },
                    label = { Text(stringResource(R.string.restoration_lasso_mode), style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.testTag("restoration_lasso_chip")
                )
            }

            if (activeTool != RestorationToolType.SPOT_REMOVAL && !uiState.restorationIsLassoMode) {
                FilterChip(
                    selected = uiState.restorationIsEraser,
                    onClick = { onToggleEraser(!uiState.restorationIsEraser) },
                    leadingIcon = { Icon(Icons.Default.Brush, contentDescription = null, modifier = Modifier.size(15.dp)) },
                    label = { Text(if (uiState.restorationIsEraser) "Borracha" else "Pincel", style = MaterialTheme.typography.labelSmall) }
                )
            }
        }

        // Reuse existing AI masks directly as Object Removal / Repair selections!
        if (aiMasksAvailable.isNotEmpty() && activeTool in setOf(
                RestorationToolType.OBJECT_REMOVAL,
                RestorationToolType.PATCH_REPAIR,
                RestorationToolType.PHOTO_REPAIR
            )
        ) {
            Spacer(Modifier.height(6.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(aiMasksAvailable, key = { it.id }) { maskLayer ->
                    val assetId = maskLayer.aiMaskAssetId ?: return@items
                    FilterChip(
                        selected = uiState.restorationDraftAiMaskId == assetId,
                        onClick = { onUseAiMaskSelection(assetId, maskLayer.name) },
                        leadingIcon = { Icon(Icons.Default.Layers, contentDescription = null, modifier = Modifier.size(15.dp)) },
                        label = { Text("Usar: ${maskLayer.name}", style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))

        // Quality Mode Selector (Genuinely distinct Fast vs Detailed offline algorithms)
        if (activeTool in setOf(
                RestorationToolType.OBJECT_REMOVAL,
                RestorationToolType.HEALING_BRUSH,
                RestorationToolType.SPOT_REMOVAL,
                RestorationToolType.PATCH_REPAIR
            )
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.restoration_quality_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                RestorationQualityMode.entries.forEach { mode ->
                    FilterChip(
                        selected = uiState.restorationQuality == mode,
                        onClick = { onSelectQuality(mode) },
                        label = { Text(mode.labelPt, style = MaterialTheme.typography.labelSmall) },
                        modifier = Modifier.testTag("restoration_quality_${mode.name.lowercase()}")
                    )
                }
            }
            Text(
                text = uiState.restorationQuality.descriptionPt,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(4.dp))
        }

        // Brush / Spot Radius & Feather Sliders
        PrecisionSlider(
            label = if (activeTool == RestorationToolType.SPOT_REMOVAL) "Raio da mancha" else stringResource(R.string.restoration_brush_size),
            value = uiState.restorationBrushSize * 100f,
            valueRange = 1f..22f,
            formatValue = { "${it.toInt()}%" },
            hapticsEnabled = uiState.hapticFeedbackEnabled,
            onValueChange = { onBrushSizeChange(it / 100f) },
            onValueChangeFinished = {}
        )
        PrecisionSlider(
            label = stringResource(R.string.restoration_feather),
            value = uiState.restorationFeather * 100f,
            valueRange = 0f..100f,
            formatValue = { "${it.toInt()}%" },
            hapticsEnabled = uiState.hapticFeedbackEnabled,
            onValueChange = { onFeatherChange(it / 100f) },
            onValueChangeFinished = {}
        )
        PrecisionSlider(
            label = stringResource(R.string.restoration_strength),
            value = uiState.restorationStrength * 100f,
            valueRange = 10f..100f,
            formatValue = { "${it.toInt()}%" },
            hapticsEnabled = uiState.hapticFeedbackEnabled,
            onValueChange = { onStrengthChange(it / 100f) },
            onValueChangeFinished = {}
        )
        PrecisionSlider(
            label = stringResource(R.string.restoration_opacity),
            value = uiState.restorationOpacity * 100f,
            valueRange = 10f..100f,
            formatValue = { "${it.toInt()}%" },
            hapticsEnabled = uiState.hapticFeedbackEnabled,
            onValueChange = { onOpacityChange(it / 100f) },
            onValueChangeFinished = {}
        )

        if (activeTool in setOf(
                RestorationToolType.OBJECT_REMOVAL,
                RestorationToolType.HEALING_BRUSH,
                RestorationToolType.SPOT_REMOVAL,
                RestorationToolType.PATCH_REPAIR
            )
        ) {
            PrecisionSlider(
                label = stringResource(R.string.restoration_color_adapt),
                value = uiState.restorationColorAdaptation * 100f,
                valueRange = 0f..100f,
                formatValue = { "${it.toInt()}%" },
                hapticsEnabled = uiState.hapticFeedbackEnabled,
                onValueChange = { onColorAdaptationChange(it / 100f) },
                onValueChangeFinished = {}
            )
        }

        // Source Auto Switch for Clone / Healing / Patch
        if (activeTool in setOf(
                RestorationToolType.CLONE_STAMP,
                RestorationToolType.HEALING_BRUSH,
                RestorationToolType.PATCH_REPAIR
            )
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.restoration_auto_source), style = MaterialTheme.typography.bodySmall)
                Switch(
                    checked = uiState.restorationAutoSource,
                    onCheckedChange = onToggleAutoSource
                )
            }
        }

        // Clone Stamp Specific Controls
        if (activeTool == RestorationToolType.CLONE_STAMP) {
            val ct = uiState.restorationCloneTransform
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.restoration_clone_aligned), style = MaterialTheme.typography.bodySmall)
                Switch(
                    checked = ct.aligned,
                    onCheckedChange = { onUpdateCloneTransform(ct.copy(aligned = it)) }
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.restoration_clone_flip), style = MaterialTheme.typography.bodySmall)
                Switch(
                    checked = ct.flipHorizontal,
                    onCheckedChange = { onUpdateCloneTransform(ct.copy(flipHorizontal = it)) }
                )
            }
            PrecisionSlider(
                label = stringResource(R.string.restoration_clone_flow),
                value = ct.flow,
                valueRange = 10f..100f,
                formatValue = { "${it.toInt()}%" },
                hapticsEnabled = uiState.hapticFeedbackEnabled,
                onValueChange = { onUpdateCloneTransform(ct.copy(flow = it)) },
                onValueChangeFinished = {}
            )
            PrecisionSlider(
                label = stringResource(R.string.restoration_clone_rotation),
                value = ct.rotationDegrees,
                valueRange = -180f..180f,
                formatValue = { "${it.toInt()}°" },
                hapticsEnabled = uiState.hapticFeedbackEnabled,
                onValueChange = { onUpdateCloneTransform(ct.copy(rotationDegrees = it)) },
                onValueChangeFinished = {}
            )
            PrecisionSlider(
                label = stringResource(R.string.restoration_clone_scale),
                value = ct.scale * 100f,
                valueRange = 50f..200f,
                formatValue = { "${it.toInt()}%" },
                hapticsEnabled = uiState.hapticFeedbackEnabled,
                onValueChange = { onUpdateCloneTransform(ct.copy(scale = it / 100f)) },
                onValueChangeFinished = {}
            )
        }

        // Localized Photo Damage Repair Controls
        if (activeTool == RestorationToolType.PHOTO_REPAIR) {
            val dp = uiState.restorationDamageParams
            PrecisionSlider(
                label = stringResource(R.string.restoration_damage_dust),
                value = dp.dustAndSpeckleReduction,
                valueRange = 0f..100f,
                formatValue = { "${it.toInt()}%" },
                hapticsEnabled = uiState.hapticFeedbackEnabled,
                onValueChange = { onUpdateDamageParams(dp.copy(dustAndSpeckleReduction = it)) },
                onValueChangeFinished = {}
            )
            PrecisionSlider(
                label = stringResource(R.string.restoration_damage_scratch),
                value = dp.scratchHealing,
                valueRange = 0f..100f,
                formatValue = { "${it.toInt()}%" },
                hapticsEnabled = uiState.hapticFeedbackEnabled,
                onValueChange = { onUpdateDamageParams(dp.copy(scratchHealing = it)) },
                onValueChangeFinished = {}
            )
            PrecisionSlider(
                label = stringResource(R.string.restoration_damage_contrast),
                value = dp.localContrastRecovery,
                valueRange = 0f..100f,
                formatValue = { "${it.toInt()}%" },
                hapticsEnabled = uiState.hapticFeedbackEnabled,
                onValueChange = { onUpdateDamageParams(dp.copy(localContrastRecovery = it)) },
                onValueChangeFinished = {}
            )
            PrecisionSlider(
                label = stringResource(R.string.restoration_damage_fade),
                value = dp.localColorFadeCorrection,
                valueRange = 0f..100f,
                formatValue = { "${it.toInt()}%" },
                hapticsEnabled = uiState.hapticFeedbackEnabled,
                onValueChange = { onUpdateDamageParams(dp.copy(localColorFadeCorrection = it)) },
                onValueChangeFinished = {}
            )
        }

        // Committed Non-Destructive Restoration Layers List
        if (operations.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(6.dp))
            Text(
                text = "${stringResource(R.string.restoration_layers_title)} (${operations.size})",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(4.dp))
            operations.forEachIndexed { idx, op ->
                RestorationOperationRow(
                    op = op,
                    isSelected = op.id == uiState.selectedRestorationOpId,
                    canMoveUp = idx > 0,
                    canMoveDown = idx < operations.lastIndex,
                    hapticsEnabled = uiState.hapticFeedbackEnabled,
                    onSelect = { onSelectOperation(op.id) },
                    onToggleEnabled = { onToggleOperationEnabled(op.id) },
                    onOpacityChange = { v, finished -> onUpdateOperationOpacity(op.id, v, finished) },
                    onRetryVariant = { onRetryOperationVariant(op.id) },
                    onMoveUp = { onMoveOperation(op.id, -1) },
                    onMoveDown = { onMoveOperation(op.id, 1) },
                    onDelete = { onDeleteOperation(op.id) }
                )
            }
        }
    }
}

@Composable
private fun RestorationOperationRow(
    op: RestorationOperation,
    isSelected: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    hapticsEnabled: Boolean,
    onSelect: () -> Unit,
    onToggleEnabled: () -> Unit,
    onOpacityChange: (Float, Boolean) -> Unit,
    onRetryVariant: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        color = if (isSelected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(6.dp),
        onClick = onSelect,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .testTag("restoration_op_row_${op.id}")
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = op.name,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val detail = op.processingNotesPt ?: "${op.toolType.labelPt} • ${op.qualityMode.labelPt}"
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = onToggleEnabled, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = if (op.enabled) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                        contentDescription = if (op.enabled) "Desativar camada" else "Ativar camada",
                        modifier = Modifier.size(18.dp)
                    )
                }
                if (op.toolType in setOf(RestorationToolType.OBJECT_REMOVAL, RestorationToolType.PATCH_REPAIR)) {
                    IconButton(onClick = onRetryVariant, modifier = Modifier.size(34.dp)) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = stringResource(R.string.restoration_try_variant),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                if (canMoveUp) {
                    IconButton(onClick = onMoveUp, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.ArrowUpward, contentDescription = "Subir", modifier = Modifier.size(16.dp))
                    }
                }
                if (canMoveDown) {
                    IconButton(onClick = onMoveDown, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.ArrowDownward, contentDescription = "Descer", modifier = Modifier.size(16.dp))
                    }
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Excluir camada",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            if (isSelected) {
                PrecisionSlider(
                    label = "Opacidade da camada",
                    value = op.opacity * 100f,
                    valueRange = 0f..100f,
                    formatValue = { "${it.toInt()}%" },
                    hapticsEnabled = hapticsEnabled,
                    onValueChange = { onOpacityChange(it / 100f, false) },
                    onValueChangeFinished = { onOpacityChange(op.opacity, true) }
                )
            }
        }
    }
}
