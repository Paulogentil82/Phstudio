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

