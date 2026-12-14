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
import androidx.compose.material.icons.filled.Flip
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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

@Composable
fun GeometryToolPanel(
    crop: CropSettings,
    geometry: GeometrySettings,
    isGuidedModeActive: Boolean,
    isGeometryBusy: Boolean,
    hapticsEnabled: Boolean,
    onStraightenInteractive: (Float) -> Unit,
    onGeometryInteractive: (GeometrySettings) -> Unit,
    onCommit: (String) -> Unit,
    onCommitGeometry: (String, GeometrySettings) -> Unit,
    onRunAutoGeometry: (com.example.optics.AutomaticGeometryAnalyzer.AutoGeometryMode) -> Unit,
    onToggleGuidedMode: () -> Unit,
    onAddGuideLine: (com.example.domain.model.GuideLineOrientation) -> Unit,
    onApplyGuidedLines: () -> Unit,
    onClearGuidedLines: () -> Unit,
    onReset: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .testTag("geometry_tool_panel")
    ) {
        // Automatic Perspective & Leveling row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Correção automática", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            TextButton(onClick = onReset, contentPadding = PaddingValues(horizontal = 6.dp)) {
                Icon(Icons.Default.RestartAlt, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text("Redefinir", style = MaterialTheme.typography.labelMedium)
            }
        }
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            items(com.example.optics.AutomaticGeometryAnalyzer.AutoGeometryMode.entries) { mode ->
                OutlinedButton(
                    onClick = { onRunAutoGeometry(mode) },
                    enabled = !isGeometryBusy,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.testTag("geo_auto_${mode.name.lowercase()}_btn")
                ) {
                    Text(mode.labelPt, style = MaterialTheme.typography.labelSmall)
                }
            }
        }

        Spacer(Modifier.height(6.dp))

        // Guided Geometry ("Geometria guiada") controls
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilterChip(
                selected = isGuidedModeActive,
                onClick = onToggleGuidedMode,
                label = { Text(stringResource(R.string.geo_guided), style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.testTag("geo_guided_mode_chip")
            )
            if (isGuidedModeActive) {
                OutlinedButton(
                    onClick = { onAddGuideLine(com.example.domain.model.GuideLineOrientation.VERTICAL) },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.testTag("geo_add_v_guide_btn")
                ) {
                    Text("+ Vertical", style = MaterialTheme.typography.labelSmall)
                }
                OutlinedButton(
                    onClick = { onAddGuideLine(com.example.domain.model.GuideLineOrientation.HORIZONTAL) },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.testTag("geo_add_h_guide_btn")
                ) {
                    Text("+ Horiz.", style = MaterialTheme.typography.labelSmall)
                }
            }
        }

        if (isGuidedModeActive && geometry.guidedLines.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${geometry.guidedLines.size} guia(s) ativa(s)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    onClick = onApplyGuidedLines,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    modifier = Modifier.testTag("geo_apply_guides_btn")
                ) {
                    Text("Retificar", style = MaterialTheme.typography.labelSmall)
                }
                TextButton(
                    onClick = onClearGuidedLines,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text("Limpar", style = MaterialTheme.typography.labelSmall)
                }
            }
        }

        Spacer(Modifier.height(4.dp))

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
            valueRange = -45f..45f,
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onGeometryInteractive(geometry.copy(verticalPerspective = it)) },
            onValueChangeFinished = { onCommit("Perspectiva vertical") }
        )
        PrecisionSlider(
            label = stringResource(R.string.geo_horizontal),
            value = geometry.horizontalPerspective,
            valueRange = -45f..45f,
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onGeometryInteractive(geometry.copy(horizontalPerspective = it)) },
            onValueChangeFinished = { onCommit("Perspectiva horizontal") }
        )
        PrecisionSlider(
            label = stringResource(R.string.geo_aspect),
            value = geometry.aspectRatioCorrection,
            valueRange = -100f..100f,
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onGeometryInteractive(geometry.copy(aspectRatioCorrection = it)) },
            onValueChangeFinished = { onCommit("Proporção geométrica") }
        )
        PrecisionSlider(
            label = stringResource(R.string.geo_shift_x),
            value = geometry.horizontalShift,
            valueRange = -100f..100f,
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onGeometryInteractive(geometry.copy(horizontalShift = it)) },
            onValueChangeFinished = { onCommit("Deslocamento X") }
        )
        PrecisionSlider(
            label = stringResource(R.string.geo_shift_y),
            value = geometry.verticalShift,
            valueRange = -100f..100f,
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onGeometryInteractive(geometry.copy(verticalShift = it)) },
            onValueChangeFinished = { onCommit("Deslocamento Y") }
        )
        PrecisionSlider(
            label = stringResource(R.string.geo_scale),
            value = geometry.scale * 100f,
            valueRange = 70f..160f,
            formatValue = { "${it.toInt()}%" },
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onGeometryInteractive(geometry.copy(scale = it / 100f)) },
            onValueChangeFinished = { onCommit("Escala geométrica") }
        )
        PrecisionSlider(
            label = stringResource(R.string.geo_grid_opacity),
            value = geometry.gridOpacity * 100f,
            valueRange = 0f..100f,
            formatValue = { "${it.toInt()}%" },
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onGeometryInteractive(geometry.copy(gridOpacity = it / 100f)) },
            onValueChangeFinished = { onCommit("Opacidade da grade") }
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(stringResource(R.string.geo_auto_crop), style = MaterialTheme.typography.bodySmall)
            androidx.compose.material3.Switch(
                checked = geometry.autoCrop,
                onCheckedChange = { checked ->
                    onCommitGeometry("Auto-corte geométrico", geometry.copy(autoCrop = checked))
                }
            )
        }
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

