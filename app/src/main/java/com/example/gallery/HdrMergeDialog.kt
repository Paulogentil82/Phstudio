package com.example.gallery

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.HdrOn
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.domain.model.HdrExposureMergeSettings
import com.example.domain.model.HdrMergeSourceInfo
import com.example.hdr.HdrExposureMergeResult
import com.example.ui.theme.NumericReadoutStyle
import kotlin.math.hypot

data class HdrMergeUiState(
    val selectedUris: List<Uri> = emptyList(),
    val inspectedSources: List<HdrMergeSourceInfo> = emptyList(),
    val settings: HdrExposureMergeSettings = HdrExposureMergeSettings(),
    val projectName: String = "Mesclagem HDR",
    val isInspecting: Boolean = false,
    val isMerging: Boolean = false,
    val progress: Float = 0f,
    val statusText: String = "",
    val errorMessage: String? = null,
    val mergeResult: HdrExposureMergeResult? = null
)

/**
 * Guided modal workflow for PH Studio 1.7 HDR Exposure Merging ("Mesclar HDR"):
 * 1. Selecionar fotos (2–5 exposições via Photo Picker ou SAF)
 * 2. Analisar exposição (leitura EXIF EV / abertura / ISO / tempo)
 * 3. Alinhar imagens & Remover fantasmas (com progresso e cancelamento)
 * 4. Revisar resultado HDR & Salvar projeto não-destrutivo
 */
@Composable
fun HdrMergeDialog(
    state: HdrMergeUiState,
    onSelectUris: (List<Uri>) -> Unit,
    onUpdateSettings: (HdrExposureMergeSettings) -> Unit,
    onUpdateProjectName: (String) -> Unit,
    onRunMerge: () -> Unit,
    onCancelMerge: () -> Unit,
    onSaveProject: (onCreated: (String) -> Unit) -> Unit,
    onOpenCreatedProject: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 5)
    ) { uris ->
        if (uris.isNotEmpty()) onSelectUris(uris)
    }

    val safPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) onSelectUris(uris.take(5))
    }

    var isSaving by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!state.isMerging && !isSaving) onDismiss() },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.HdrOn, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text("Mesclar HDR", style = MaterialTheme.typography.titleMedium)
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .testTag("hdr_merge_dialog_body"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Combine de 2 a 5 fotos da mesma cena capturadas em exposições diferentes para reconstruir radiância HDR linear de 32 bits.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // Step 1: Select exposure brackets
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        enabled = !state.isMerging && !isSaving,
                        onClick = {
                            photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("hdr_merge_pick_photos_btn")
                    ) {
                        Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Selecionar fotos", style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(
                        enabled = !state.isMerging && !isSaving,
                        onClick = { safPicker.launch(arrayOf("image/*")) },
                        modifier = Modifier.testTag("hdr_merge_pick_saf_btn")
                    ) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                }

                // Step 2: Inspect EXIF exposures
                if (state.isInspecting) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text("Analisando metadados EXIF de exposição…", style = MaterialTheme.typography.bodySmall)
                }

                if (state.inspectedSources.isNotEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "Exposições analisadas (${state.inspectedSources.size})",
                                style = MaterialTheme.typography.labelLarge
                            )
                            state.inspectedSources.forEachIndexed { idx, src ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "${idx + 1}. ${src.displayName.take(22)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.weight(1f)
                                    )
                                    val estimated = !src.metadataComplete
                                    val evLabel = buildString {
                                        append(String.format("%+.1f EV", src.relativeEv))
                                        if (estimated) append(" (est.)")
                                    }
                                    Text(
                                        text = evLabel,
                                        style = NumericReadoutStyle,
                                        color = if (estimated) Color(0xFFF59E0B) else MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                            if (state.inspectedSources.any { !it.metadataComplete }) {
                                Text(
                                    text = "Algumas fotos não continham EXIF completo; o EV relativo foi estimado pela luminância.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFFF59E0B)
                                )
                            }
                        }
                    }

                    // Merge Options
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Alinhamento automático", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = state.settings.autoAlign,
                            enabled = !state.isMerging,
                            onCheckedChange = { onUpdateSettings(state.settings.copy(autoAlign = it)) }
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Remoção de fantasmas", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = state.settings.enableDeghosting,
                            enabled = !state.isMerging,
                            onCheckedChange = { onUpdateSettings(state.settings.copy(enableDeghosting = it)) }
                        )
                    }

                    OutlinedTextField(
                        value = state.projectName,
                        onValueChange = onUpdateProjectName,
                        label = { Text("Nome do projeto HDR") },
                        singleLine = true,
                        enabled = !state.isMerging && !isSaving,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                // Step 3: Progress
                if (state.isMerging) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Text(
                        text = state.statusText.ifBlank { "Reconstruindo radiância HDR…" },
                        style = MaterialTheme.typography.bodyMedium
                    )
                    LinearProgressIndicator(
                        progress = { state.progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                // Error banner
                state.errorMessage?.let { err ->
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.size(16.dp))
                            Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
                        }
                    }
                }

                // Step 4: Review merged HDR result
                state.mergeResult?.let { res ->
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = Color(0xFF22C55E), modifier = Modifier.size(18.dp))
                        Text("Revisar resultado HDR", style = MaterialTheme.typography.labelLarge, color = Color(0xFF22C55E))
                    }
                    val bmp = remember(res.previewSdrBitmap) { res.previewSdrBitmap.asImageBitmap() }
                    Image(
                        bitmap = bmp,
                        contentDescription = "Prévia da mesclagem HDR",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(150.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.Black)
                    )
                    val maxShift = res.brackets.maxOfOrNull { hypot(it.shiftX.toFloat(), it.shiftY.toFloat()) } ?: 0f
                    val avgGhosted = res.brackets.map { it.ghostedPixelPercent.toDouble() }.average().takeIf { it.isFinite() } ?: 0.0
                    Text(
                        text = "Amplitude: ${String.format("%.1f", res.exposureSpreadEv)} EV • " +
                            "Headroom: +${String.format("%.2f", res.peakHeadroomStops)} EV • " +
                            "Desloc.: ${String.format("%.1f", maxShift)} px • " +
                            "Fantasmas: ${String.format("%.1f%%", avgGhosted)}",
                        style = NumericReadoutStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    res.warningNotePt?.let { note ->
                        Text(
                            text = note,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFF59E0B)
                        )
                    }
                }
            }
        },
        confirmButton = {
            when {
                state.isMerging -> {
                    TextButton(onClick = onCancelMerge) { Text("Cancelar") }
                }
                state.mergeResult != null -> {
                    Button(
                        enabled = !isSaving,
                        onClick = {
                            isSaving = true
                            onSaveProject { newProjectId ->
                                isSaving = false
                                onOpenCreatedProject(newProjectId)
                            }
                        },
                        modifier = Modifier.testTag("hdr_merge_save_project_btn")
                    ) {
                        Text(if (isSaving) "Salvando…" else "Salvar projeto")
                    }
                }
                else -> {
                    Button(
                        enabled = state.selectedUris.size in 2..5 && !state.isInspecting,
                        onClick = onRunMerge,
                        modifier = Modifier.testTag("hdr_merge_run_btn")
                    ) {
                        Text("Mesclar HDR")
                    }
                }
            }
        },
        dismissButton = {
            if (!state.isMerging && !isSaving) {
                TextButton(onClick = onDismiss) { Text("Fechar") }
            }
        }
    )
}
