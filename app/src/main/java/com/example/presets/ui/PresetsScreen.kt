package com.example.presets.ui

import android.content.Intent
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.AppContainer
import com.example.domain.model.LutCategory
import com.example.domain.model.LutDependencyUsage
import com.example.domain.model.LutDescriptor
import com.example.domain.model.Preset
import com.example.domain.model.PresetCategory
import com.example.domain.model.PresetSourceType
import com.example.ui.theme.NumericReadoutStyle
import com.example.xmp.XmpCompatibilityReport
import com.example.xmp.XmpPresetParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class LibrarySection(val labelPt: String) {
    NATIVE("Nativas"),
    CUSTOM("Personalizadas"),
    XMP("XMP"),
    LUTS("LUTs"),
    FAVORITES("Favoritos")
}

private enum class LibraryItemSort(val labelPt: String) {
    NAME_ASC("Nome A–Z"),
    RECENT("Mais recentes"),
    FAVORITES_FIRST("Favoritos")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PresetsScreen(
    container: AppContainer,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val allPresets by container.presetRepository.allPresets.collectAsStateWithLifecycle(initialValue = emptyList())
    val allLuts by container.lutRepository.allLuts.collectAsStateWithLifecycle(initialValue = emptyList())
    val importHistory by container.presetRepository.importHistory.collectAsStateWithLifecycle(initialValue = emptyList())
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var activeSection by remember { mutableStateOf(LibrarySection.NATIVE) }
    var searchQuery by remember { mutableStateOf("") }
    var sortMode by remember { mutableStateOf(LibraryItemSort.NAME_ASC) }
    var selectedPresetCategory by remember { mutableStateOf<PresetCategory?>(null) }
    var selectedLutCategory by remember { mutableStateOf<LutCategory?>(null) }

    var showImportMenu by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    var showHistoryDialog by remember { mutableStateOf(false) }

    var pendingXmpReport by remember { mutableStateOf<XmpCompatibilityReport?>(null) }
    var infoLutTarget by remember { mutableStateOf<LutDescriptor?>(null) }
    var renamePresetTarget by remember { mutableStateOf<Preset?>(null) }
    var deletePresetTarget by remember { mutableStateOf<Preset?>(null) }
    var renameLutTarget by remember { mutableStateOf<LutDescriptor?>(null) }
    var deleteLutTarget by remember { mutableStateOf<LutDescriptor?>(null) }

    // Batch selection for user-owned presets/LUTs
    var batchSelectionMode by remember { mutableStateOf(false) }
    var selectedBatchIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    fun queryDisplayName(uri: android.net.Uri, fallback: String): String {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: fallback
    }

    val importCubeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            var imported = 0
            var duplicated = 0
            var firstError: String? = null
            uris.forEach { uri ->
                val name = queryDisplayName(uri, "LUT.cube")
                val res = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        container.lutRepository.importCubeLut(stream, displayName = name)
                    } ?: Result.failure(IllegalStateException("Não foi possível abrir o arquivo $name."))
                }
                res.onSuccess { outcome ->
                    if (outcome.wasDuplicate) duplicated++ else imported++
                }.onFailure { err ->
                    if (firstError == null) firstError = err.localizedMessage
                }
            }
            activeSection = LibrarySection.LUTS
            val msg = buildString {
                if (imported > 0) append("$imported LUT(s) importado(s). ")
                if (duplicated > 0) append("$duplicated duplicado(s) ignorado(s). ")
                if (firstError != null) append("Erro: $firstError")
            }.trim().ifEmpty { "Nenhum LUT importado." }
            onShowMessage(msg)
        }
    }

    val importXmpLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val fileName = queryDisplayName(uri, "Preset.xmp")
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        ?: error("Não foi possível ler o arquivo XMP.")
                    XmpPresetParser.parse(text, fallbackName = fileName)
                }
            }
            result.onSuccess { report ->
                pendingXmpReport = report
            }.onFailure { err ->
                onShowMessage(err.localizedMessage ?: "Arquivo XMP inválido.")
            }
        }
    }

    val importPackageLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    container.presetPackageManager.importPackageFromStream(stream)
                } ?: Result.failure(IllegalStateException("Não foi possível ler o pacote .zip."))
            }
            res.onSuccess { outcome ->
                onShowMessage(
                    "Pacote importado: ${outcome.presetsImported} predefinição(ões) e ${outcome.lutsImported} LUT(s)."
                )
            }.onFailure { err ->
                onShowMessage(err.localizedMessage ?: "Pacote PH Studio inválido.")
            }
        }
    }

    val importJsonLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val json = runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            }.getOrNull()
            if (json != null) {
                container.presetRepository.importPresetsWithDeduplication(json)
                    .onSuccess { out ->
                        onShowMessage("${out.importedCount} predefinição(ões) importada(s), ${out.duplicateCount} duplicada(s).")
                    }
                    .onFailure { onShowMessage(context.getString(R.string.error_invalid_preset)) }
            } else {
                onShowMessage(context.getString(R.string.error_invalid_preset))
            }
        }
    }

    val queryLower = searchQuery.trim().lowercase()

    val visiblePresets = remember(allPresets, activeSection, selectedPresetCategory, queryLower, sortMode) {
        val base = when (activeSection) {
            LibrarySection.NATIVE -> allPresets.filter { it.sourceType == PresetSourceType.NATIVE }
            LibrarySection.CUSTOM -> allPresets.filter { it.sourceType == PresetSourceType.CUSTOM }
            LibrarySection.XMP -> allPresets.filter { it.sourceType == PresetSourceType.XMP_IMPORTED }
            LibrarySection.FAVORITES -> allPresets.filter { it.isFavorite }
            LibrarySection.LUTS -> emptyList()
        }.filter { preset ->
            (selectedPresetCategory == null || activeSection != LibrarySection.NATIVE || preset.category == selectedPresetCategory) &&
                (queryLower.isEmpty() ||
                    preset.name.lowercase().contains(queryLower) ||
                    preset.description.lowercase().contains(queryLower) ||
                    (preset.customCategoryName?.lowercase()?.contains(queryLower) == true))
        }
        when (sortMode) {
            LibraryItemSort.NAME_ASC -> base.sortedBy { it.name.lowercase() }
            LibraryItemSort.RECENT -> base.sortedByDescending { it.createdAt }
            LibraryItemSort.FAVORITES_FIRST -> base.sortedByDescending { it.isFavorite }
        }
    }

    val visibleLuts = remember(allLuts, activeSection, selectedLutCategory, queryLower, sortMode) {
        val base = when (activeSection) {
            LibrarySection.LUTS -> allLuts
            LibrarySection.FAVORITES -> allLuts.filter { it.isFavorite }
            else -> emptyList()
        }.filter { lut ->
            (selectedLutCategory == null || activeSection != LibrarySection.LUTS || lut.category == selectedLutCategory) &&
                (queryLower.isEmpty() ||
                    lut.name.lowercase().contains(queryLower) ||
                    lut.description.lowercase().contains(queryLower) ||
                    lut.category.labelPt.lowercase().contains(queryLower))
        }
        when (sortMode) {
            LibraryItemSort.NAME_ASC -> base.sortedBy { it.name.lowercase() }
            LibraryItemSort.RECENT -> base.sortedByDescending { it.createdAt }
            LibraryItemSort.FAVORITES_FIRST -> base.sortedByDescending { it.isFavorite }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        TopAppBar(
            title = {
                Column {
                    Text(
                        text = if (batchSelectionMode) "${selectedBatchIds.size} selecionado(s)"
                        else stringResource(R.string.presets_luts_hub_title),
                        style = MaterialTheme.typography.titleMedium
                    )
                    if (!batchSelectionMode) {
                        Text(
                            text = "${allPresets.size} predefinições • ${allLuts.size} LUTs",
                            style = NumericReadoutStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            actions = {
                if (batchSelectionMode) {
                    IconButton(
                        onClick = {
                            scope.launch {
                                val ids = selectedBatchIds.toList()
                                if (activeSection == LibrarySection.LUTS) {
                                    container.lutRepository.deleteImportedLuts(ids)
                                } else {
                                    container.presetRepository.deleteCustomPresets(ids)
                                }
                                selectedBatchIds = emptySet()
                                batchSelectionMode = false
                                onShowMessage("${ids.size} item(ns) excluído(s).")
                            }
                        },
                        enabled = selectedBatchIds.isNotEmpty()
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = "Excluir selecionados", tint = MaterialTheme.colorScheme.error)
                    }
                    IconButton(onClick = {
                        batchSelectionMode = false
                        selectedBatchIds = emptySet()
                    }) {
                        Icon(Icons.Default.Close, contentDescription = "Sair da seleção")
                    }
                } else {
                    Box {
                        IconButton(onClick = { showSortMenu = true }) {
                            Icon(Icons.Default.Sort, contentDescription = "Ordenar")
                        }
                        DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                            LibraryItemSort.entries.forEach { mode ->
                                DropdownMenuItem(
                                    text = { Text(mode.labelPt) },
                                    onClick = {
                                        sortMode = mode
                                        showSortMenu = false
                                    }
                                )
                            }
                        }
                    }

                    IconButton(onClick = { showHistoryDialog = true }) {
                        Icon(Icons.Default.History, contentDescription = stringResource(R.string.import_history_title))
                    }

                    Box {
                        IconButton(
                            onClick = { showImportMenu = true },
                            modifier = Modifier.testTag("presets_import_menu_button")
                        ) {
                            Icon(Icons.Default.Add, contentDescription = "Importar ou Exportar")
                        }
                        DropdownMenu(expanded = showImportMenu, onDismissRequest = { showImportMenu = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.lut_import_cube)) },
                                leadingIcon = { Icon(Icons.Default.FileOpen, null) },
                                onClick = {
                                    showImportMenu = false
                                    importCubeLauncher.launch(arrayOf("*/*"))
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.preset_import_xmp)) },
                                leadingIcon = { Icon(Icons.Default.FileOpen, null) },
                                onClick = {
                                    showImportMenu = false
                                    importXmpLauncher.launch(arrayOf("*/*"))
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.package_import_zip)) },
                                leadingIcon = { Icon(Icons.Default.Inventory2, null) },
                                onClick = {
                                    showImportMenu = false
                                    importPackageLauncher.launch(arrayOf("application/zip", "*/*"))
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.package_export_zip)) },
                                leadingIcon = { Icon(Icons.Default.Share, null) },
                                onClick = {
                                    showImportMenu = false
                                    scope.launch {
                                        val userPresets = allPresets.filter { !it.isBuiltIn }.ifEmpty { allPresets.take(5) }
                                        val userLuts = allLuts.filter { !it.isBuiltIn }
                                        container.presetPackageManager.exportPackageToCacheFile(
                                            presets = userPresets,
                                            luts = userLuts
                                        ).onSuccess { zipFile ->
                                            val uri = FileProvider.getUriForFile(
                                                context,
                                                "${context.packageName}.fileprovider",
                                                zipFile
                                            )
                                            val intent = Intent(Intent.ACTION_SEND).apply {
                                                type = "application/zip"
                                                putExtra(Intent.EXTRA_STREAM, uri)
                                                putExtra(Intent.EXTRA_SUBJECT, "Pacote Portátil PH Studio")
                                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            }
                                            context.startActivity(Intent.createChooser(intent, "Exportar Pacote PH Studio"))
                                        }.onFailure { err ->
                                            onShowMessage(err.localizedMessage ?: "Falha ao exportar pacote.")
                                        }
                                    }
                                }
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.preset_import_json)) },
                                onClick = {
                                    showImportMenu = false
                                    importJsonLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.preset_export_json)) },
                                onClick = {
                                    showImportMenu = false
                                    val toExport = allPresets.filter { !it.isBuiltIn }.ifEmpty { allPresets.take(10) }
                                    val json = container.presetRepository.exportPresetsToJson(toExport)
                                    val intent = Intent(Intent.ACTION_SEND).apply {
                                        type = "application/json"
                                        putExtra(Intent.EXTRA_SUBJECT, "Predefinições PH Studio (JSON)")
                                        putExtra(Intent.EXTRA_TEXT, json)
                                    }
                                    context.startActivity(Intent.createChooser(intent, "Compartilhar Predefinições JSON"))
                                }
                            )
                            if (activeSection == LibrarySection.CUSTOM || activeSection == LibrarySection.XMP || activeSection == LibrarySection.LUTS) {
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text("Seleção em lote") },
                                    onClick = {
                                        showImportMenu = false
                                        batchSelectionMode = true
                                        selectedBatchIds = emptySet()
                                    }
                                )
                            }
                        }
                    }
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
        )

        // Search input
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("Buscar predefinições, XMP ou LUTs…") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = if (searchQuery.isNotEmpty()) {
                {
                    IconButton(onClick = { searchQuery = "" }) {
                        Icon(Icons.Default.Close, contentDescription = "Limpar busca")
                    }
                }
            } else null,
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .testTag("presets_search_input")
        )

        // Primary 5 unified sections
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(LibrarySection.entries) { section ->
                val count = when (section) {
                    LibrarySection.NATIVE -> allPresets.count { it.sourceType == PresetSourceType.NATIVE }
                    LibrarySection.CUSTOM -> allPresets.count { it.sourceType == PresetSourceType.CUSTOM }
                    LibrarySection.XMP -> allPresets.count { it.sourceType == PresetSourceType.XMP_IMPORTED }
                    LibrarySection.LUTS -> allLuts.size
                    LibrarySection.FAVORITES -> allPresets.count { it.isFavorite } + allLuts.count { it.isFavorite }
                }
                FilterChip(
                    selected = activeSection == section,
                    onClick = {
                        activeSection = section
                        batchSelectionMode = false
                        selectedBatchIds = emptySet()
                    },
                    label = { Text("${section.labelPt} ($count)") },
                    modifier = Modifier.testTag("section_chip_${section.name.lowercase()}")
                )
            }
        }

        // Secondary category chips for Native Presets or LUTs
        if (activeSection == LibrarySection.NATIVE) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                item {
                    FilterChip(
                        selected = selectedPresetCategory == null,
                        onClick = { selectedPresetCategory = null },
                        label = { Text("Todas categorias", style = MaterialTheme.typography.labelSmall) }
                    )
                }
                items(PresetCategory.entries.filter { it != PresetCategory.CUSTOM }) { cat ->
                    FilterChip(
                        selected = selectedPresetCategory == cat,
                        onClick = { selectedPresetCategory = if (selectedPresetCategory == cat) null else cat },
                        label = { Text(cat.labelPt, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }
        } else if (activeSection == LibrarySection.LUTS) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                item {
                    FilterChip(
                        selected = selectedLutCategory == null,
                        onClick = { selectedLutCategory = null },
                        label = { Text("Todas categorias", style = MaterialTheme.typography.labelSmall) }
                    )
                }
                items(LutCategory.entries) { cat ->
                    FilterChip(
                        selected = selectedLutCategory == cat,
                        onClick = { selectedLutCategory = if (selectedLutCategory == cat) null else cat },
                        label = { Text(cat.labelPt, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxSize()
                .testTag("presets_list")
        ) {
            if (visiblePresets.isEmpty() && visibleLuts.isEmpty()) {
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text("Nenhum item encontrado", style = MaterialTheme.typography.titleSmall)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "Use o botão + no topo para importar LUTs .cube, presets .xmp ou pacotes .zip.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            items(visiblePresets, key = { "p_${it.id}" }) { preset ->
                val canBatchSelect = batchSelectionMode && !preset.isBuiltIn
                PresetLibraryRow(
                    preset = preset,
                    selectable = canBatchSelect,
                    selected = preset.id in selectedBatchIds,
                    onToggleSelect = {
                        selectedBatchIds = if (preset.id in selectedBatchIds) selectedBatchIds - preset.id else selectedBatchIds + preset.id
                    },
                    onToggleFavorite = { scope.launch { container.presetRepository.toggleFavorite(preset) } },
                    onDuplicate = {
                        scope.launch {
                            container.presetRepository.duplicatePreset(preset)
                            onShowMessage("Cópia personalizada criada.")
                        }
                    },
                    onShareJson = {
                        val json = container.presetRepository.exportPresetsToJson(listOf(preset))
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "Predefinição PH Studio: ${preset.name}")
                            putExtra(Intent.EXTRA_TEXT, json)
                        }
                        context.startActivity(Intent.createChooser(intent, "Compartilhar Predefinição"))
                    },
                    onRename = if (!preset.isBuiltIn) ({ renamePresetTarget = preset }) else null,
                    onDelete = if (!preset.isBuiltIn) ({ deletePresetTarget = preset }) else null
                )
            }

            items(visibleLuts, key = { "l_${it.id}" }) { lut ->
                val canBatchSelect = batchSelectionMode && !lut.isBuiltIn
                LutLibraryRow(
                    lut = lut,
                    selectable = canBatchSelect,
                    selected = lut.id in selectedBatchIds,
                    onToggleSelect = {
                        selectedBatchIds = if (lut.id in selectedBatchIds) selectedBatchIds - lut.id else selectedBatchIds + lut.id
                    },
                    onToggleFavorite = { scope.launch { container.lutRepository.toggleFavorite(lut) } },
                    onInfo = { infoLutTarget = lut },
                    onShareCube = {
                        scope.launch {
                            container.lutRepository.exportLutToCacheFile(lut)
                                .onSuccess { cubeFile ->
                                    val uri = FileProvider.getUriForFile(
                                        context,
                                        "${context.packageName}.fileprovider",
                                        cubeFile
                                    )
                                    val intent = Intent(Intent.ACTION_SEND).apply {
                                        type = "application/octet-stream"
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        putExtra(Intent.EXTRA_SUBJECT, "LUT PH Studio: ${lut.name}")
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(intent, "Exportar LUT .cube"))
                                }
                                .onFailure { onShowMessage(it.localizedMessage ?: "Falha ao exportar LUT.") }
                        }
                    },
                    onRename = if (!lut.isBuiltIn) ({ renameLutTarget = lut }) else null,
                    onDelete = if (!lut.isBuiltIn) ({ deleteLutTarget = lut }) else null
                )
            }
        }
    }

    // XMP Compatibility Review Dialog before confirming import
    pendingXmpReport?.let { report ->
        XmpCompatibilityReportDialog(
            report = report,
            onConfirmImport = { customName ->
                scope.launch {
                    container.presetRepository.importXmpReport(report, customName = customName)
                        .onSuccess { out ->
                            activeSection = LibrarySection.XMP
                            if (out.duplicateCount > 0) {
                                onShowMessage("Predefinição XMP idêntica já existe na biblioteca.")
                            } else {
                                onShowMessage("Preset XMP \"$customName\" importado (${report.compatibilityPercent}% compatível).")
                            }
                        }
                        .onFailure { onShowMessage(it.localizedMessage ?: "Erro ao salvar preset XMP.") }
                }
                pendingXmpReport = null
            },
            onDismiss = { pendingXmpReport = null }
        )
    }

    infoLutTarget?.let { lut ->
        LutInfoDialog(
            lut = lut,
            onChangeCategory = if (!lut.isBuiltIn) { newCat ->
                scope.launch {
                    container.lutRepository.updateImportedLutCategory(lut.id, newCat)
                    infoLutTarget = lut.copy(category = newCat)
                }
            } else null,
            onDismiss = { infoLutTarget = null }
        )
    }

    if (showHistoryDialog) {
        ImportHistoryDialog(
            records = importHistory,
            onClearHistory = { scope.launch { container.presetRepository.clearImportHistory() } },
            onDismiss = { showHistoryDialog = false }
        )
    }

    renamePresetTarget?.let { target ->
        var text by remember(target.id) { mutableStateOf(target.name) }
        AlertDialog(
            onDismissRequest = { renamePresetTarget = null },
            title = { Text("Renomear predefinição") },
            text = { OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true, label = { Text("Nome") }) },
            confirmButton = {
                Button(
                    onClick = {
                        scope.launch { container.presetRepository.renameCustomPreset(target, text) }
                        renamePresetTarget = null
                    },
                    enabled = text.isNotBlank()
                ) { Text(stringResource(R.string.action_save)) }
            },
            dismissButton = { TextButton(onClick = { renamePresetTarget = null }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }

    deletePresetTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deletePresetTarget = null },
            title = { Text("Excluir \"${target.name}\"?") },
            text = { Text("Esta ação remove a predefinição permanentemente.") },
            confirmButton = {
                Button(onClick = {
                    scope.launch { container.presetRepository.deleteCustomPreset(target.id) }
                    deletePresetTarget = null
                }) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = { TextButton(onClick = { deletePresetTarget = null }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }

    renameLutTarget?.let { target ->
        var text by remember(target.id) { mutableStateOf(target.name) }
        AlertDialog(
            onDismissRequest = { renameLutTarget = null },
            title = { Text("Renomear LUT") },
            text = { OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true, label = { Text("Nome") }) },
            confirmButton = {
                Button(
                    onClick = {
                        scope.launch { container.lutRepository.renameImportedLut(target.id, text) }
                        renameLutTarget = null
                    },
                    enabled = text.isNotBlank()
                ) { Text(stringResource(R.string.action_save)) }
            },
            dismissButton = { TextButton(onClick = { renameLutTarget = null }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }

    deleteLutTarget?.let { target ->
        var usage by remember(target.id) { mutableStateOf<LutDependencyUsage?>(null) }
        LaunchedEffect(target.id) {
            usage = container.lutRepository.findLutDependents(
                lutId = target.id,
                projectDao = container.database.photoProjectDao(),
                presetDao = container.database.presetDao(),
                serializer = container.serializer
            )
        }
        val dep = usage
        val warningMessage = buildString {
            append("O arquivo .cube armazenado localmente será removido.")
            if (dep != null && dep.isInUse) {
                append("\n\nAtenção: este LUT está em uso por ")
                val parts = buildList {
                    if (dep.referencingProjectNames.isNotEmpty()) {
                        add("${dep.referencingProjectNames.size} projeto(s): ${dep.referencingProjectNames.take(5).joinToString(", ")}")
                    }
                    if (dep.referencingPresetNames.isNotEmpty()) {
                        add("${dep.referencingPresetNames.size} predefinição(ões): ${dep.referencingPresetNames.take(5).joinToString(", ")}")
                    }
                }
                append(parts.joinToString(" e "))
                append(".\n\nAo excluir, esses itens exibirão aviso de LUT ausente e exigirão revinculação antes de exportar.")
            }
        }
        AlertDialog(
            onDismissRequest = { deleteLutTarget = null },
            title = { Text("Excluir LUT \"${target.name}\"?") },
            text = { Text(warningMessage) },
            confirmButton = {
                Button(onClick = {
                    scope.launch { container.lutRepository.deleteImportedLut(target.id) }
                    deleteLutTarget = null
                }) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = { TextButton(onClick = { deleteLutTarget = null }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }
}

@Composable
private fun PresetLibraryRow(
    preset: Preset,
    selectable: Boolean,
    selected: Boolean,
    onToggleSelect: () -> Unit,
    onToggleFavorite: () -> Unit,
    onDuplicate: () -> Unit,
    onShareJson: () -> Unit,
    onRename: (() -> Unit)?,
    onDelete: (() -> Unit)?
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .then(if (selectable) Modifier.clickable { onToggleSelect() } else Modifier)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (selectable) {
                    Icon(
                        imageVector = if (selected) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(end = 8.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(preset.name, style = MaterialTheme.typography.titleSmall)
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            shape = RoundedCornerShape(4.dp)
                        ) {
                            Text(
                                text = preset.sourceType.labelPt,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (preset.sourceType == PresetSourceType.XMP_IMPORTED) Color(0xFF38BDF8) else MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = preset.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onToggleFavorite) {
                    Icon(
                        imageVector = if (preset.isFavorite) Icons.Default.Favorite else Icons.Outlined.FavoriteBorder,
                        contentDescription = "Favoritar predefinição",
                        tint = if (preset.isFavorite) Color(0xFFEF4444) else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onDuplicate, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Duplicar", style = MaterialTheme.typography.labelMedium)
                }
                TextButton(onClick = onShareJson, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("JSON", style = MaterialTheme.typography.labelMedium)
                }
                if (onRename != null) {
                    TextButton(onClick = onRename, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                        Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Renomear", style = MaterialTheme.typography.labelMedium)
                    }
                }
                if (onDelete != null) {
                    TextButton(onClick = onDelete, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                        Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Excluir", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun LutLibraryRow(
    lut: LutDescriptor,
    selectable: Boolean,
    selected: Boolean,
    onToggleSelect: () -> Unit,
    onToggleFavorite: () -> Unit,
    onInfo: () -> Unit,
    onShareCube: () -> Unit,
    onRename: (() -> Unit)?,
    onDelete: (() -> Unit)?
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .then(if (selectable) Modifier.clickable { onToggleSelect() } else Modifier)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (selectable) {
                    Icon(
                        imageVector = if (selected) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(end = 8.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(lut.name, style = MaterialTheme.typography.titleSmall)
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            shape = RoundedCornerShape(4.dp)
                        ) {
                            Text(
                                text = lut.dimensionsLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFF4ADE80),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = "${lut.category.labelPt} • ${lut.inputColorProfile.shortLabel} • ${lut.description}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onToggleFavorite) {
                    Icon(
                        imageVector = if (lut.isFavorite) Icons.Default.Favorite else Icons.Outlined.FavoriteBorder,
                        contentDescription = "Favoritar LUT",
                        tint = if (lut.isFavorite) Color(0xFFEF4444) else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onInfo, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                    Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Detalhes", style = MaterialTheme.typography.labelMedium)
                }
                TextButton(onClick = onShareCube, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(".cube", style = MaterialTheme.typography.labelMedium)
                }
                if (onRename != null) {
                    TextButton(onClick = onRename, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                        Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Renomear", style = MaterialTheme.typography.labelMedium)
                    }
                }
                if (onDelete != null) {
                    TextButton(onClick = onDelete, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                        Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Excluir", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}
