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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.RotateLeft
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Flip
import androidx.compose.material.icons.filled.InvertColors
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.model.AspectRatioPreset
import com.example.domain.model.CropSettings
import com.example.domain.model.GeometrySettings
import com.example.domain.model.MaskLayer
import com.example.domain.model.MaskType

@Composable
fun GeometryToolPanel(
    crop: CropSettings,
    geometry: GeometrySettings,
    hapticsEnabled: Boolean,
    onStraightenInteractive: (Float) -> Unit,
    onGeometryInteractive: (GeometrySettings) -> Unit,
    onCommit: (String) -> Unit,
    onReset: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onReset, contentPadding = PaddingValues(horizontal = 6.dp)) {
                Icon(Icons.Default.RestartAlt, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text("Redefinir Geometria", style = MaterialTheme.typography.labelMedium)
            }
        }
        PrecisionSlider(
            label = stringResource(R.string.geo_straighten),
            value = crop.straightenDegrees,
            valueRange = -45f..45f,
            formatValue = { String.format("%.1f°", it) },
            hapticsEnabled = hapticsEnabled,
            onValueChange = onStraightenInteractive,
            onValueChangeFinished = { onCommit("Nivelamento") }
        )
        PrecisionSlider(
            label = stringResource(R.string.geo_vertical),
            value = geometry.verticalPerspective,
            valueRange = -100f..100f,
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onGeometryInteractive(geometry.copy(verticalPerspective = it)) },
            onValueChangeFinished = { onCommit("Perspectiva vertical") }
        )
        PrecisionSlider(
            label = stringResource(R.string.geo_horizontal),
            value = geometry.horizontalPerspective,
            valueRange = -100f..100f,
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onGeometryInteractive(geometry.copy(horizontalPerspective = it)) },
            onValueChangeFinished = { onCommit("Perspectiva horizontal") }
        )
    }
}

@Composable
fun CropToolPanel(
    crop: CropSettings,
    hapticsEnabled: Boolean,
    onSelectAspect: (AspectRatioPreset) -> Unit,
    onRotateLeft: () -> Unit,
    onRotateRight: () -> Unit,
    onFlipHorizontal: () -> Unit,
    onFlipVertical: () -> Unit,
    onStraightenInteractive: (Float) -> Unit,
    onStraightenCommit: () -> Unit,
    onResetCrop: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
    ) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(AspectRatioPreset.entries) { preset ->
                FilterChip(
                    selected = crop.aspectRatioPreset == preset,
                    onClick = { onSelectAspect(preset) },
                    label = { Text(preset.labelPt, style = MaterialTheme.typography.labelMedium) },
                    modifier = Modifier.testTag("aspect_chip_${preset.name.lowercase()}")
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = onRotateLeft,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier.testTag("crop_rotate_left_btn")
            ) {
                Icon(Icons.AutoMirrored.Filled.RotateLeft, contentDescription = stringResource(R.string.crop_rotate_left), modifier = Modifier.size(18.dp))
            }
            OutlinedButton(
                onClick = onRotateRight,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier.testTag("crop_rotate_right_btn")
            ) {
                Icon(Icons.AutoMirrored.Filled.RotateRight, contentDescription = stringResource(R.string.crop_rotate_right), modifier = Modifier.size(18.dp))
            }
            OutlinedButton(
                onClick = onFlipHorizontal,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Icon(Icons.Default.Flip, contentDescription = stringResource(R.string.crop_flip_h), modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("H", style = MaterialTheme.typography.labelMedium)
            }
            OutlinedButton(
                onClick = onFlipVertical,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text("V", style = MaterialTheme.typography.labelMedium)
            }
            TextButton(onClick = onResetCrop) {
                Text("Redefinir", style = MaterialTheme.typography.labelMedium)
            }
        }

        Column(modifier = Modifier.padding(horizontal = 16.dp)) {
            PrecisionSlider(
                label = stringResource(R.string.geo_straighten),
                value = crop.straightenDegrees,
                valueRange = -45f..45f,
                formatValue = { String.format("%.1f°", it) },
                hapticsEnabled = hapticsEnabled,
                onValueChange = onStraightenInteractive,
                onValueChangeFinished = onStraightenCommit
            )
        }
    }
}

@Composable
fun MasksToolPanel(
    uiState: EditorUiState,
    onAddMask: (MaskType) -> Unit,
    onSelectMask: (String) -> Unit,
    onToggleOverlay: () -> Unit,
    onBrushSizeChange: (Float) -> Unit,
    onBrushEraserChange: (Boolean) -> Unit,
    onUpdateMask: (String, Boolean, (MaskLayer) -> MaskLayer) -> Unit,
    onDuplicateMask: (String) -> Unit,
    onDeleteMask: (String) -> Unit
) {
    val layers = uiState.adjustments.masks.layers
    val active = layers.find { it.id == uiState.selectedMaskId }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        // Add mask buttons
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                FilterChip(
                    selected = false,
                    onClick = { onAddMask(MaskType.LINEAR_GRADIENT) },
                    leadingIcon = { Icon(Icons.Default.Add, null, modifier = Modifier.size(14.dp)) },
                    label = { Text("Linear", style = MaterialTheme.typography.labelMedium) }
                )
            }
            item {
                FilterChip(
                    selected = false,
                    onClick = { onAddMask(MaskType.RADIAL_GRADIENT) },
                    leadingIcon = { Icon(Icons.Default.Add, null, modifier = Modifier.size(14.dp)) },
                    label = { Text("Radial", style = MaterialTheme.typography.labelMedium) }
                )
            }
            item {
                FilterChip(
                    selected = false,
                    onClick = { onAddMask(MaskType.BRUSH) },
                    leadingIcon = { Icon(Icons.Default.Add, null, modifier = Modifier.size(14.dp)) },
                    label = { Text("Pincel", style = MaterialTheme.typography.labelMedium) }
                )
            }
            item {
                FilterChip(
                    selected = false,
                    onClick = { onAddMask(MaskType.LUMINANCE_RANGE) },
                    leadingIcon = { Icon(Icons.Default.Add, null, modifier = Modifier.size(14.dp)) },
                    label = { Text("Luminância", style = MaterialTheme.typography.labelMedium) }
                )
            }
            item {
                FilterChip(
                    selected = false,
                    onClick = { onAddMask(MaskType.COLOR_RANGE) },
                    leadingIcon = { Icon(Icons.Default.Add, null, modifier = Modifier.size(14.dp)) },
                    label = { Text("Cor", style = MaterialTheme.typography.labelMedium) }
                )
            }
        }

        if (layers.isEmpty()) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = "Adicione uma máscara acima para aplicar ajustes seletivos em regiões específicas da foto.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            return
        }

        Spacer(Modifier.height(6.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(layers, key = { it.id }) { layer ->
                FilterChip(
                    selected = layer.id == active?.id,
                    onClick = { onSelectMask(layer.id) },
                    label = { Text(layer.name, style = MaterialTheme.typography.labelMedium) }
                )
            }
        }

        if (active != null) {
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
                    IconButton(onClick = onToggleOverlay) {
                        Icon(
                            if (uiState.showMaskOverlay) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                            contentDescription = stringResource(R.string.mask_overlay),
                            tint = if (uiState.showMaskOverlay) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = { onUpdateMask(active.id, false) { it.copy(inverted = !it.inverted) } }) {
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

            if (active.type == MaskType.BRUSH) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    FilterChip(
                        selected = !uiState.isBrushEraser,
                        onClick = { onBrushEraserChange(false) },
                        label = { Text("Pintar") }
                    )
                    FilterChip(
                        selected = uiState.isBrushEraser,
                        onClick = { onBrushEraserChange(true) },
                        label = { Text(stringResource(R.string.mask_brush_eraser)) }
                    )
                    TextButton(onClick = { onUpdateMask(active.id, false) { it.copy(brushPoints = emptyList()) } }) {
                        Text("Limpar traços")
                    }
                }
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
            } else if (active.type == MaskType.LINEAR_GRADIENT) {
                PrecisionSlider(
                    label = "Alcance vertical",
                    value = active.endY * 100f,
                    valueRange = 10f..100f,
                    defaultValue = 65f,
                    formatValue = { "${it.toInt()}%" },
                    hapticsEnabled = uiState.hapticFeedbackEnabled,
                    onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(endY = v / 100f) } },
                    onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                )
            } else if (active.type == MaskType.RADIAL_GRADIENT) {
                PrecisionSlider(
                    label = "Raio da elipse",
                    value = active.radiusX * 100f,
                    valueRange = 10f..90f,
                    defaultValue = 35f,
                    formatValue = { "${it.toInt()}%" },
                    hapticsEnabled = uiState.hapticFeedbackEnabled,
                    onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(radiusX = v / 100f, radiusY = v / 100f) } },
                    onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                )
            } else if (active.type == MaskType.LUMINANCE_RANGE) {
                PrecisionSlider(
                    label = "Luminância mínima",
                    value = active.lumMin * 100f,
                    valueRange = 0f..95f,
                    defaultValue = 55f,
                    formatValue = { "${it.toInt()}%" },
                    hapticsEnabled = uiState.hapticFeedbackEnabled,
                    onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(lumMin = (v / 100f).coerceAtMost(it.lumMax - 0.05f)) } },
                    onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                )
            } else if (active.type == MaskType.COLOR_RANGE) {
                PrecisionSlider(
                    label = "Matiz alvo",
                    value = active.targetHueDeg,
                    valueRange = 0f..360f,
                    defaultValue = 210f,
                    formatValue = { "${it.toInt()}°" },
                    hapticsEnabled = uiState.hapticFeedbackEnabled,
                    onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(targetHueDeg = v) } },
                    onValueChangeFinished = { onUpdateMask(active.id, false) { it } }
                )
            }

            // Local adjustments
            val adj = active.adjustments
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
                label = "Temperatura local",
                value = adj.temperature,
                valueRange = -100f..100f,
                hapticsEnabled = uiState.hapticFeedbackEnabled,
                onValueChange = { v -> onUpdateMask(active.id, true) { it.copy(adjustments = it.adjustments.copy(temperature = v)) } },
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
    }
}
