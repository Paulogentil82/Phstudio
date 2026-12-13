package com.example.editor

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Colorize
import androidx.compose.material.icons.filled.Contrast
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.model.ColorAdjustments
import com.example.domain.model.LightAdjustments
import com.example.domain.model.Preset
import com.example.domain.model.PresetCategory
import com.example.domain.model.PresetSourceType
import com.example.ui.theme.NumericReadoutStyle

@Composable
fun AutoToolPanel(
    onAutoEnhance: () -> Unit,
    onAutoTone: () -> Unit,
    onAutoWb: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = "Correções Inteligentes Locais (Offline)",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Button(
            onClick = onAutoEnhance,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("auto_enhance_button")
        ) {
            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Melhoria Fotográfica Completa")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = onAutoTone,
                modifier = Modifier
                    .weight(1f)
                    .testTag("auto_tone_button")
            ) {
                Icon(Icons.Default.Contrast, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Luz Auto")
            }
            OutlinedButton(
                onClick = onAutoWb,
                modifier = Modifier
                    .weight(1f)
                    .testTag("auto_wb_button")
            ) {
                Icon(Icons.Default.WbSunny, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Balanço Branco")
            }
        }
    }
}

@Composable
fun PresetsToolPanel(
    uiState: EditorUiState,
    onApplyPreset: (Preset) -> Unit,
    onIntensityChange: (Float) -> Unit,
    onIntensityCommit: () -> Unit,
    onRequestThumbnails: (List<Preset>) -> Unit,
    onCreateCustomPresetClick: () -> Unit
) {
    var selectedFilter by remember { mutableStateOf("NATURAL") }
    val filtered = remember(uiState.presets, selectedFilter) {
        when (selectedFilter) {
            "FAVORITES" -> uiState.presets.filter { it.isFavorite }
            "XMP" -> uiState.presets.filter { it.sourceType == PresetSourceType.XMP_IMPORTED }
            "CUSTOM" -> uiState.presets.filter { it.sourceType == PresetSourceType.CUSTOM }
            else -> {
                val cat = runCatching { PresetCategory.valueOf(selectedFilter) }.getOrNull()
                if (cat != null) uiState.presets.filter { it.category == cat } else uiState.presets
            }
        }
    }

    LaunchedEffect(filtered) {
        onRequestThumbnails(filtered)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                item {
                    FilterChip(
                        selected = selectedFilter == "FAVORITES",
                        onClick = { selectedFilter = "FAVORITES" },
                        label = { Text("Favoritas", style = MaterialTheme.typography.labelMedium) }
                    )
                }
                item {
                    FilterChip(
                        selected = selectedFilter == "CUSTOM",
                        onClick = { selectedFilter = "CUSTOM" },
                        label = { Text("Personalizadas", style = MaterialTheme.typography.labelMedium) }
                    )
                }
                item {
                    FilterChip(
                        selected = selectedFilter == "XMP",
                        onClick = { selectedFilter = "XMP" },
                        label = { Text("XMP", style = MaterialTheme.typography.labelMedium) }
                    )
                }
                items(PresetCategory.entries.filter { it != PresetCategory.CUSTOM }) { cat ->
                    FilterChip(
                        selected = selectedFilter == cat.name,
                        onClick = { selectedFilter = cat.name },
                        label = { Text(cat.labelPt, style = MaterialTheme.typography.labelMedium) }
                    )
                }
            }
            Spacer(Modifier.width(4.dp))
            TextButton(
                onClick = onCreateCustomPresetClick,
                contentPadding = PaddingValues(horizontal = 8.dp)
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Text("Salvar", style = MaterialTheme.typography.labelMedium)
            }
        }

        Spacer(Modifier.height(6.dp))

        if (filtered.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(86.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Nenhuma predefinição nesta categoria.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filtered, key = { it.id }) { preset ->
                    val isSelected = uiState.adjustments.appliedPresetId == preset.id
                    val thumb = uiState.presetThumbnails[preset.id]
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .width(78.dp)
                            .clickable { onApplyPreset(preset) }
                            .testTag("preset_tile_${preset.id}")
                    ) {
                        Box(
                            modifier = Modifier
                                .size(72.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                                .then(
                                    if (isSelected) {
                                        Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(6.dp))
                                    } else Modifier
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            if (thumb != null) {
                                val img = remember(thumb) { thumb.asImageBitmap() }
                                Image(
                                    bitmap = img,
                                    contentDescription = preset.name,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Text(
                                    text = preset.name.take(2).uppercase(),
                                    style = NumericReadoutStyle,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (preset.sourceType == PresetSourceType.XMP_IMPORTED) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(3.dp)
                                        .clip(RoundedCornerShape(3.dp))
                                        .background(Color.Black.copy(alpha = 0.7f))
                                        .padding(horizontal = 3.dp, vertical = 1.dp)
                                ) {
                                    Text("XMP", style = MaterialTheme.typography.labelSmall, color = Color(0xFF38BDF8))
                                }
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = preset.name,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        if (uiState.adjustments.appliedPresetId != null) {
            Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                PrecisionSlider(
                    label = stringResource(R.string.preset_intensity),
                    value = uiState.adjustments.presetIntensity,
                    valueRange = 0f..200f,
                    defaultValue = 100f,
                    formatValue = { "${it.toInt()}%" },
                    hapticsEnabled = uiState.hapticFeedbackEnabled,
                    testTagName = "preset_intensity_slider",
                    onValueChange = onIntensityChange,
                    onValueChangeFinished = onIntensityCommit
                )
            }
        }
    }
}

@Composable
fun LightToolPanel(
    light: LightAdjustments,
    hapticsEnabled: Boolean,
    onInteractive: (LightAdjustments) -> Unit,
    onCommit: (String) -> Unit,
    onResetCategory: () -> Unit,
    onAutoTone: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onAutoTone, contentPadding = PaddingValues(horizontal = 6.dp)) {
                Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text("Auto Luz", style = MaterialTheme.typography.labelMedium)
            }
            TextButton(onClick = onResetCategory, contentPadding = PaddingValues(horizontal = 6.dp)) {
                Icon(Icons.Default.RestartAlt, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text("Redefinir Luz", style = MaterialTheme.typography.labelMedium)
            }
        }
        PrecisionSlider(
            label = stringResource(R.string.adj_exposure),
            value = light.exposure,
            valueRange = -5f..5f,
            defaultValue = 0f,
            formatValue = { v ->
                val sign = if (v > 0.005f) "+" else ""
                "$sign${String.format("%.2f", v)} EV"
            },
            hapticsEnabled = hapticsEnabled,
            testTagName = "slider_exposure",
            onValueChange = { onInteractive(light.copy(exposure = it)) },
            onValueChangeFinished = { onCommit("Exposição") }
        )
        PrecisionSlider(
            label = stringResource(R.string.adj_contrast),
            value = light.contrast,
            valueRange = -100f..100f,
            hapticsEnabled = hapticsEnabled,
            testTagName = "slider_contrast",
            onValueChange = { onInteractive(light.copy(contrast = it)) },
            onValueChangeFinished = { onCommit("Contraste") }
        )
        PrecisionSlider(
            label = stringResource(R.string.adj_highlights),
            value = light.highlights,
            valueRange = -100f..100f,
            hapticsEnabled = hapticsEnabled,
            testTagName = "slider_highlights",
            onValueChange = { onInteractive(light.copy(highlights = it)) },
            onValueChangeFinished = { onCommit("Realces") }
        )
        PrecisionSlider(
            label = stringResource(R.string.adj_shadows),
            value = light.shadows,
            valueRange = -100f..100f,
            hapticsEnabled = hapticsEnabled,
            testTagName = "slider_shadows",
            onValueChange = { onInteractive(light.copy(shadows = it)) },
            onValueChangeFinished = { onCommit("Sombras") }
        )
        PrecisionSlider(
            label = stringResource(R.string.adj_whites),
            value = light.whites,
            valueRange = -100f..100f,
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onInteractive(light.copy(whites = it)) },
            onValueChangeFinished = { onCommit("Brancos") }
        )
        PrecisionSlider(
            label = stringResource(R.string.adj_blacks),
            value = light.blacks,
            valueRange = -100f..100f,
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onInteractive(light.copy(blacks = it)) },
            onValueChangeFinished = { onCommit("Pretos") }
        )
        PrecisionSlider(
            label = stringResource(R.string.adj_brightness),
            value = light.brightness,
            valueRange = -100f..100f,
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onInteractive(light.copy(brightness = it)) },
            onValueChangeFinished = { onCommit("Brilho") }
        )
        PrecisionSlider(
            label = stringResource(R.string.adj_gamma),
            value = light.gamma,
            valueRange = -100f..100f,
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onInteractive(light.copy(gamma = it)) },
            onValueChangeFinished = { onCommit("Gama") }
        )
    }
}

@Composable
fun ColorToolPanel(
    color: ColorAdjustments,
    isEyedropperActive: Boolean,
    hapticsEnabled: Boolean,
    onInteractive: (ColorAdjustments) -> Unit,
    onCommit: (String) -> Unit,
    onResetCategory: () -> Unit,
    onAutoWb: () -> Unit,
    onToggleEyedropper: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = isEyedropperActive,
                    onClick = onToggleEyedropper,
                    label = { Text(stringResource(R.string.adj_wb_eyedropper), style = MaterialTheme.typography.labelMedium) },
                    leadingIcon = { Icon(Icons.Default.Colorize, contentDescription = null, modifier = Modifier.size(15.dp)) }
                )
                FilterChip(
                    selected = false,
                    onClick = onAutoWb,
                    label = { Text("Auto WB", style = MaterialTheme.typography.labelMedium) }
                )
            }
            TextButton(onClick = onResetCategory, contentPadding = PaddingValues(horizontal = 6.dp)) {
                Icon(Icons.Default.RestartAlt, contentDescription = null, modifier = Modifier.size(15.dp))
                Text("Redefinir", style = MaterialTheme.typography.labelMedium)
            }
        }
        PrecisionSlider(
            label = stringResource(R.string.adj_temperature),
            value = color.temperature,
            valueRange = -100f..100f,
            hapticsEnabled = hapticsEnabled,
            testTagName = "slider_temperature",
            onValueChange = { onInteractive(color.copy(temperature = it)) },
            onValueChangeFinished = { onCommit("Temperatura") }
        )
        PrecisionSlider(
            label = stringResource(R.string.adj_tint),
            value = color.tint,
            valueRange = -100f..100f,
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onInteractive(color.copy(tint = it)) },
            onValueChangeFinished = { onCommit("Matiz") }
        )
        PrecisionSlider(
            label = stringResource(R.string.adj_vibrance),
            value = color.vibrance,
            valueRange = -100f..100f,
            hapticsEnabled = hapticsEnabled,
            onValueChange = { onInteractive(color.copy(vibrance = it)) },
            onValueChangeFinished = { onCommit("Vibração") }
        )
        PrecisionSlider(
            label = stringResource(R.string.adj_saturation),
            value = color.saturation,
            valueRange = -100f..100f,
            hapticsEnabled = hapticsEnabled,
            testTagName = "slider_saturation",
            onValueChange = { onInteractive(color.copy(saturation = it)) },
            onValueChangeFinished = { onCommit("Saturação") }
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(stringResource(R.string.adj_bw_mode), style = MaterialTheme.typography.bodyMedium)
            Switch(
                checked = color.isBlackAndWhite,
                onCheckedChange = {
                    onInteractive(color.copy(isBlackAndWhite = it))
                    onCommit(if (it) "Preto e Branco" else "Colorido")
                }
            )
        }
    }
}
