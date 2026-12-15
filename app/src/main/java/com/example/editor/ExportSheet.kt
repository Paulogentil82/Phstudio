package com.example.editor

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.model.ApplicationPreferences
import com.example.domain.model.EditHistory
import com.example.domain.model.ExportFormat
import com.example.domain.model.ExportSettings
import com.example.domain.model.PhotoProject
import com.example.domain.model.ProjectVersion
import com.example.domain.model.ResolutionPreset
import com.example.domain.model.SyncCategory
import com.example.ui.theme.NumericReadoutStyle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportBottomSheet(
    project: PhotoProject,
    defaults: ApplicationPreferences,
    exportState: ExportUiState,
    onExportToGallery: (ExportSettings) -> Unit,
    onExportForShare: (ExportSettings, (Intent) -> Unit) -> Unit,
    onExportToCustomUri: (ExportSettings, android.net.Uri) -> Unit,
    onApproveReducedResolution: () -> Unit,
    onDismissInsufficientMemory: () -> Unit,
    onCancelExport: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val defaultBaseName = remember(project.original.displayName) {
        "${project.original.displayName.substringBeforeLast('.')}_PHStudio"
    }

    var settings by remember {
        mutableStateOf(
            ExportSettings(
                format = defaults.defaultExportFormat,
                quality = defaults.defaultExportQuality,
                resolutionPreset = defaults.defaultExportResolution,
                filename = defaultBaseName,
                preserveExif = defaults.preserveExifByDefault,
                stripGps = defaults.stripGpsByDefault
            )
        )
    }

    val createDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(settings.format.mimeType)
    ) { uri ->
        if (uri != null) {
            onExportToCustomUri(settings, uri)
        }
    }

    ModalBottomSheet(
        onDismissRequest = { if (!exportState.isExporting) onDismiss() },
        containerColor = MaterialTheme.colorScheme.surfaceContainer
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.export_title), style = MaterialTheme.typography.titleMedium)
                    val sourceLabel = if (project.original.isRaw) {
                        val meta = project.original.rawMetadata
                        val bits = meta?.bitDepth ?: 12
                        val fmt = meta?.format?.badgeText ?: project.original.fileFormatLabel
                        "RAW $fmt ${bits}-bit • ${project.original.width}×${project.original.height} px • Motor Float 32-bit"
                    } else {
                        "Original: ${project.original.width}×${project.original.height} px • ${project.original.fileFormatLabel} • sRGB"
                    }
                    Text(
                        text = sourceLabel,
                        style = NumericReadoutStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(onClick = onDismiss, enabled = !exportState.isExporting) {
                    Text(stringResource(R.string.action_close), maxLines = 1, softWrap = false)
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            OutlinedTextField(
                value = settings.filename,
                onValueChange = { settings = settings.copy(filename = it) },
                label = { Text(stringResource(R.string.export_filename)) },
                suffix = { Text(".${settings.format.extension}", style = NumericReadoutStyle) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            // Format
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.export_format), style = MaterialTheme.typography.labelLarge)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(ExportFormat.entries) { fmt ->
                        FilterChip(
                            selected = settings.format == fmt,
                            onClick = {
                                val allowed = fmt.supportedOutputColorSpaces()
                                val nextSpace = if (settings.outputColorSpace in allowed) {
                                    settings.outputColorSpace
                                } else {
                                    allowed.first()
                                }
                                settings = settings.copy(format = fmt, outputColorSpace = nextSpace)
                            },
                            label = { Text(fmt.label) },
                            modifier = Modifier.testTag("export_format_${fmt.name.lowercase()}")
                        )
                    }
                }
                Text(
                    text = settings.format.metadataNotePt,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Output Color Profile & ICC Embedding (strictly filtered to spaces supported by the chosen format)
            val supportedSpaces = remember(settings.format) { settings.format.supportedOutputColorSpaces() }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Perfil de cor de saída", style = MaterialTheme.typography.labelLarge)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(supportedSpaces) { space ->
                        FilterChip(
                            selected = settings.outputColorSpace == space,
                            onClick = { settings = settings.copy(outputColorSpace = space) },
                            label = { Text(space.labelPt, style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.testTag("export_space_${space.name.lowercase()}")
                        )
                    }
                }
                if (settings.format == ExportFormat.JPEG ||
                    settings.format == ExportFormat.ULTRA_HDR_JPEG ||
                    settings.format.isHighBitDepth16
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Incorporar perfil ICC", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = settings.embedIccProfile,
                            onCheckedChange = { settings = settings.copy(embedIccProfile = it) },
                            modifier = Modifier.testTag("export_embed_icc_switch")
                        )
                    }
                }
                if (settings.outputColorSpace != com.example.domain.model.HdrColorSpace.SRGB ||
                    settings.format == ExportFormat.ULTRA_HDR_JPEG
                ) {
                    Text("Intenção de mapeamento de gamut", style = MaterialTheme.typography.labelSmall)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(com.example.domain.model.GamutMappingIntent.entries) { intent ->
                            FilterChip(
                                selected = settings.gamutMappingIntent == intent,
                                onClick = { settings = settings.copy(gamutMappingIntent = intent) },
                                label = { Text(intent.labelPt, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                }
            }

            // Quality
            if (settings.format.isLossless) {
                Text(
                    text = "Compressão sem perdas (qualidade máxima preservada)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(stringResource(R.string.export_quality), style = MaterialTheme.typography.labelLarge)
                        Text("${settings.quality}%", style = NumericReadoutStyle, color = MaterialTheme.colorScheme.primary)
                    }
                    Slider(
                        value = settings.quality.toFloat(),
                        onValueChange = { settings = settings.copy(quality = it.toInt()) },
                        valueRange = 40f..100f
                    )
                }
            }

            // Resolution
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.export_resolution), style = MaterialTheme.typography.labelLarge)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(listOf(ResolutionPreset.ORIGINAL, ResolutionPreset.PX_3840, ResolutionPreset.PX_2160)) { res ->
                        FilterChip(
                            selected = settings.resolutionPreset == res,
                            onClick = { settings = settings.copy(resolutionPreset = res) },
                            label = { Text(if (res == ResolutionPreset.ORIGINAL) "Original" else "${res.maxLongEdgePx}px") }
                        )
                    }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(listOf(ResolutionPreset.PX_1440, ResolutionPreset.PX_1080, ResolutionPreset.CUSTOM)) { res ->
                        FilterChip(
                            selected = settings.resolutionPreset == res,
                            onClick = { settings = settings.copy(resolutionPreset = res) },
                            label = { Text(if (res == ResolutionPreset.CUSTOM) "Personalizada" else "${res.maxLongEdgePx}px") }
                        )
                    }
                }
                if (settings.resolutionPreset == ResolutionPreset.CUSTOM) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Lado maior máximo", style = MaterialTheme.typography.bodySmall)
                        Text("${settings.customMaxLongEdgePx} px", style = NumericReadoutStyle, color = MaterialTheme.colorScheme.primary)
                    }
                    Slider(
                        value = settings.customMaxLongEdgePx.toFloat(),
                        onValueChange = { settings = settings.copy(customMaxLongEdgePx = it.toInt()) },
                        valueRange = 512f..8000f
                    )
                }
            }

            // EXIF & GPS (only editable on formats supporting EXIF write)
            val exifSupported = settings.format.supportsExifPreservation
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.export_preserve_exif),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (exifSupported) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Switch(
                    checked = settings.preserveExif && exifSupported,
                    enabled = exifSupported,
                    onCheckedChange = { settings = settings.copy(preserveExif = it) }
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.export_strip_gps),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (exifSupported && settings.preserveExif) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Switch(
                    checked = settings.stripGps,
                    enabled = exifSupported && settings.preserveExif,
                    onCheckedChange = { settings = settings.copy(stripGps = it) }
                )
            }

            // Optional Watermark
            OutlinedTextField(
                value = settings.watermarkText,
                onValueChange = { settings = settings.copy(watermarkText = it) },
                label = { Text(stringResource(R.string.export_watermark)) },
                placeholder = { Text(stringResource(R.string.export_watermark_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            // Progress & error
            if (exportState.isExporting) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Renderizando em alta resolução…", style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = onCancelExport) { Text(stringResource(R.string.action_cancel)) }
                    }
                    LinearProgressIndicator(
                        progress = { exportState.progress },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            exportState.error?.let { err ->
                Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }

            exportState.lastResult?.let { res ->
                val extra = buildString {
                    append(" • ${res.outputColorSpaceLabel}")
                    if (res.isUltraHdrVerified) append(" • Ultra HDR verificado")
                    if (res.iccProfileEmbedded) append(" • ICC")
                }
                Text(
                    text = "Concluído: ${res.displayName} (${res.width}×${res.height} px • ${res.bitDepthPerChannel}-bit/canal$extra)",
                    style = NumericReadoutStyle,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            // Primary action buttons
            Button(
                onClick = { onExportToGallery(settings) },
                enabled = !exportState.isExporting,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("export_save_gallery_button")
            ) {
                Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.export_save_gallery))
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = {
                        createDocLauncher.launch("${settings.filename}.${settings.format.extension}")
                    },
                    enabled = !exportState.isExporting,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Escolher pasta")
                }
                OutlinedButton(
                    onClick = {
                        onExportForShare(settings) { shareIntent ->
                            context.startActivity(Intent.createChooser(shareIntent, "Compartilhar fotografia"))
                        }
                    },
                    enabled = !exportState.isExporting,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.export_share))
                }
            }
        }
    }

    exportState.insufficientMemoryError?.let { memErr ->
        AlertDialog(
            onDismissRequest = onDismissInsufficientMemory,
            title = { Text("Memória insuficiente para resolução original") },
            text = {
                Text(
                    "A fotografia original (${memErr.requestedWidth}×${memErr.requestedHeight} px) exige cerca de " +
                        "${memErr.estimatedRequiredBytes / (1024 * 1024)} MB de RAM, acima dos " +
                        "${memErr.availableHeapBytes / (1024 * 1024)} MB disponíveis no momento.\n\n" +
                        "O PH Studio nunca reduz a resolução silenciosamente. Deseja autorizar a exportação " +
                        "em resolução segura de até ${memErr.suggestedMaxEdge} px no lado maior?"
                )
            },
            confirmButton = {
                Button(
                    onClick = onApproveReducedResolution,
                    modifier = Modifier.testTag("export_approve_reduced_res_button")
                ) {
                    Text("Exportar em ${memErr.suggestedMaxEdge} px")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissInsufficientMemory) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
fun CreateCustomPresetDialog(
    hasActiveLut: Boolean = false,
    onSave: (name: String, description: String, categoryName: String?, categories: Set<SyncCategory>) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var categoryName by remember { mutableStateOf("") }
    var selectedCategories by remember(hasActiveLut) {
        mutableStateOf(
            buildSet {
                add(SyncCategory.LIGHT)
                add(SyncCategory.COLOR)
                add(SyncCategory.CURVES)
                add(SyncCategory.HSL)
                add(SyncCategory.COLOR_GRADING)
                if (hasActiveLut) add(SyncCategory.LUT)
                add(SyncCategory.EFFECTS)
                add(SyncCategory.DETAIL)
            }
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.preset_create_custom)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Nome da predefinição") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = categoryName,
                    onValueChange = { categoryName = it },
                    label = { Text("Categoria personalizada (opcional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Descrição") },
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Incluir ajustes:", style = MaterialTheme.typography.labelLarge)
                SyncCategory.entries.forEach { cat ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                selectedCategories = if (cat in selectedCategories) selectedCategories - cat else selectedCategories + cat
                            }
                    ) {
                        Checkbox(
                            checked = cat in selectedCategories,
                            onCheckedChange = { checked ->
                                selectedCategories = if (checked) selectedCategories + cat else selectedCategories - cat
                            }
                        )
                        Text(cat.labelPt, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(name, description, categoryName.ifBlank { null }, selectedCategories) },
                enabled = name.isNotBlank() && selectedCategories.isNotEmpty()
            ) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        }
    )
}

@Composable
fun HistoryAndVersionsDialog(
    history: EditHistory,
    versions: List<ProjectVersion>,
    onSelectHistoryIndex: (Int) -> Unit,
    onSaveVersion: (String) -> Unit,
    onRestoreVersion: (ProjectVersion) -> Unit,
    onDeleteVersion: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var versionName by remember { mutableStateOf("") }
    val fmt = remember { SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Histórico e Versões") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Histórico da sessão", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                LazyColumn(modifier = Modifier.heightIn(max = 160.dp)) {
                    itemsIndexed(history.entries) { idx, entry ->
                        val isCurrent = idx == history.currentIndex
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectHistoryIndex(idx) }
                                .padding(vertical = 6.dp, horizontal = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = entry.label,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = fmt.format(Date(entry.timestamp)),
                                style = NumericReadoutStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text("Versões salvas do projeto", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedTextField(
                        value = versionName,
                        onValueChange = { versionName = it },
                        label = { Text("Nome da versão") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            onSaveVersion(versionName.ifBlank { "Versão ${versions.size + 1}" })
                            versionName = ""
                        }
                    ) {
                        Text("Salvar")
                    }
                }
                LazyColumn(modifier = Modifier.heightIn(max = 130.dp)) {
                    items(versions, key = { it.id }) { ver ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onRestoreVersion(ver) }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(ver.name, style = MaterialTheme.typography.bodyMedium)
                                Text(fmt.format(Date(ver.createdAt)), style = NumericReadoutStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(onClick = { onDeleteVersion(ver.id) }) {
                                Icon(Icons.Default.Delete, contentDescription = "Remover versão", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
        }
    )
}
