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
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import com.example.domain.model.ColorProfile
import com.example.domain.model.LutCategory
import com.example.domain.model.LutDescriptor
import com.example.domain.model.LutInterpolationMode
import com.example.ui.theme.NumericReadoutStyle

@Composable
fun LutToolPanel(
    uiState: EditorUiState,
    onApplyLut: (LutDescriptor) -> Unit,
    onClearLut: () -> Unit,
    onIntensityChange: (Float) -> Unit,
    onIntensityCommit: () -> Unit,
    onChangeInterpolation: (LutInterpolationMode) -> Unit,
    onChangeInputProfile: (ColorProfile) -> Unit,
    onChangeOutputProfile: (ColorProfile?) -> Unit,
    onRelinkMissingLut: () -> Unit,
    onRequestThumbnails: (List<LutDescriptor>) -> Unit
) {
    var selectedCategory by remember { mutableStateOf<LutCategory?>(null) }
    var favoritesOnly by remember { mutableStateOf(false) }

    val filtered = remember(uiState.luts, selectedCategory, favoritesOnly) {
        uiState.luts.filter { lut ->
            (!favoritesOnly || lut.isFavorite) &&
                (selectedCategory == null || lut.category == selectedCategory)
        }
    }

    val activeLutSettings = uiState.adjustments.lut
    val activeDescriptor = remember(uiState.luts, activeLutSettings.lutId) {
        uiState.luts.find { it.id == activeLutSettings.lutId }
    }

    LaunchedEffect(filtered) {
        onRequestThumbnails(filtered)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(vertical = 6.dp)
    ) {
        // Category chips
        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            item {
                FilterChip(
                    selected = selectedCategory == null && !favoritesOnly,
                    onClick = {
                        selectedCategory = null
                        favoritesOnly = false
                    },
                    label = { Text("Todos (${uiState.luts.size})", style = MaterialTheme.typography.labelMedium) }
                )
            }
            item {
                FilterChip(
                    selected = favoritesOnly,
                    onClick = { favoritesOnly = !favoritesOnly },
                    label = { Text("Favoritos", style = MaterialTheme.typography.labelMedium) }
                )
            }
            items(LutCategory.entries) { cat ->
                FilterChip(
                    selected = selectedCategory == cat,
                    onClick = {
                        favoritesOnly = false
                        selectedCategory = if (selectedCategory == cat) null else cat
                    },
                    label = { Text(cat.labelPt, style = MaterialTheme.typography.labelMedium) }
                )
            }
        }

        Spacer(Modifier.height(6.dp))

        // Dynamic LUT thumbnails
        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item(key = "lut_none") {
                val isNone = activeLutSettings.lutId == null
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .width(74.dp)
                        .clickable { onClearLut() }
                        .testTag("lut_tile_none")
                ) {
                    Box(
                        modifier = Modifier
                            .size(66.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                            .then(
                                if (isNone) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(6.dp))
                                else Modifier
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.Block,
                            contentDescription = stringResource(R.string.lut_none),
                            tint = if (isNone) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = stringResource(R.string.lut_none),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isNone) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1
                    )
                }
            }

            items(filtered, key = { it.id }) { lut ->
                val isSelected = activeLutSettings.lutId == lut.id
                val thumb = uiState.lutThumbnails[lut.id]
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .width(78.dp)
                        .clickable { onApplyLut(lut) }
                        .testTag("lut_tile_${lut.id}")
                ) {
                    Box(
                        modifier = Modifier
                            .size(66.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                            .then(
                                if (isSelected) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(6.dp))
                                else Modifier
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (thumb != null) {
                            val img = remember(thumb) { thumb.asImageBitmap() }
                            Image(
                                bitmap = img,
                                contentDescription = lut.name,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Text(
                                text = lut.name.take(2).uppercase(),
                                style = NumericReadoutStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (!lut.isBuiltIn) {
                            Surface(
                                color = Color.Black.copy(alpha = 0.65f),
                                shape = RoundedCornerShape(3.dp),
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(3.dp)
                            ) {
                                Text(
                                    text = "CUBE",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFF4ADE80),
                                    modifier = Modifier.padding(horizontal = 3.dp, vertical = 1.dp)
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = lut.name,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Intensity + Technical Controls when a LUT is active
        if (activeLutSettings.lutId != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                PrecisionSlider(
                    label = stringResource(R.string.lut_intensity),
                    value = activeLutSettings.intensity,
                    valueRange = 0f..100f,
                    defaultValue = 100f,
                    formatValue = { "${it.toInt()}%" },
                    hapticsEnabled = uiState.hapticFeedbackEnabled,
                    testTagName = "lut_intensity_slider",
                    onValueChange = onIntensityChange,
                    onValueChangeFinished = onIntensityCommit
                )

                // Interpolation & Input Color Profile selectors
                Text("Interpolação e perfil de entrada", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    items(LutInterpolationMode.entries) { mode ->
                        FilterChip(
                            selected = activeLutSettings.interpolation == mode,
                            onClick = { onChangeInterpolation(mode) },
                            label = { Text(mode.labelPt, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                    items(ColorProfile.selectableLutProfiles) { profile ->
                        FilterChip(
                            selected = activeLutSettings.inputColorProfile == profile,
                            onClick = { onChangeInputProfile(profile) },
                            label = { Text("In: ${profile.shortLabel}", style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }

                // Independent Output Color Profile selector (PH Studio 1.3)
                Text(
                    text = "${stringResource(R.string.lut_output_profile)} (independente)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    item {
                        FilterChip(
                            selected = activeLutSettings.outputColorProfile == null,
                            onClick = { onChangeOutputProfile(null) },
                            label = { Text("Auto (Entrada)", style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                    items(ColorProfile.selectableLutProfiles) { profile ->
                        FilterChip(
                            selected = activeLutSettings.outputColorProfile == profile,
                            onClick = { onChangeOutputProfile(profile) },
                            label = { Text("Out: ${profile.shortLabel}", style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }

                // Explicit Missing-LUT warning or unsupported color profile / parser warning
                if (uiState.missingLutId != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                Icons.Default.Warning,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "LUT ausente (${uiState.missingLutId}).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = onRelinkMissingLut,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.lut_relink_action),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    }
                } else {
                    val warningText = when {
                        !activeLutSettings.inputColorProfile.isSupportedForProcessing ->
                            "Aviso (Entrada): ${activeLutSettings.inputColorProfile.transferSummaryPt}"
                        !activeLutSettings.effectiveOutputColorProfile.isSupportedForProcessing ->
                            "Aviso (Saída): ${activeLutSettings.effectiveOutputColorProfile.transferSummaryPt}"
                        activeDescriptor?.warnings?.isNotEmpty() == true ->
                            activeDescriptor.warnings.first()
                        else -> null
                    }
                    if (warningText != null) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f),
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    Icons.Default.Warning,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = warningText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
