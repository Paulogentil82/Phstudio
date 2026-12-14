package com.example.settings

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.R
import com.example.core.AppContainer
import com.example.domain.model.ApplicationPreferences
import com.example.domain.model.ExportFormat
import com.example.domain.model.LutInterpolationMode
import com.example.domain.model.PreviewQuality
import com.example.domain.model.ResolutionPreset
import com.example.domain.model.ThemeMode
import com.example.imageprocessing.RuntimeShaderPreview
import com.example.ui.theme.NumericReadoutStyle
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    container: AppContainer,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val prefs by container.preferencesRepository.preferences.collectAsStateWithLifecycle(
        initialValue = ApplicationPreferences()
    )
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var cacheBytes by remember { mutableLongStateOf(container.projectRepository.getThumbnailCacheSizeBytes()) }
    var aiMaskCacheBytes by remember { mutableLongStateOf(container.aiMaskStore.getTotalDiskUsageBytes()) }
    var restorationBytes by remember { mutableLongStateOf(container.restorationAssetStore.getTotalDiskUsageBytes()) }
    var restorationCount by remember { mutableIntStateOf(container.restorationAssetStore.getStoredAssetCount()) }
    var hdrAssetBytes by remember { mutableLongStateOf(container.hdrAssetStore.totalDiskUsageBytes()) }
    val displayHdrReport = remember(context) {
        com.example.hdr.HdrDisplayCapabilities.query(
            context = context,
            isHdrEditingActive = true,
            previewMode = com.example.domain.model.HdrPreviewMode.HDR_ACTIVE
        )
    }
    var aiCapabilities by remember { mutableStateOf(container.aiSegmentationEngine.getModelCapabilitiesStatus()) }
    var isRefreshingAi by remember { mutableStateOf(false) }
    var showPrivacyDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        isRefreshingAi = true
        aiCapabilities = container.aiSegmentationEngine.refreshModelCapabilitiesStatus()
        isRefreshingAi = false
    }

    val restorePresetsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val json = runCatching {
                    context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                }.getOrNull()
                if (json != null) {
                    container.presetRepository.importPresetsFromJson(json)
                        .onSuccess { count -> onShowMessage("$count predefinição(ões) restaurada(s).") }
                        .onFailure { onShowMessage(context.getString(R.string.error_invalid_preset)) }
                }
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        TopAppBar(
            title = { Text(stringResource(R.string.settings_title), style = MaterialTheme.typography.titleMedium) },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier
                .fillMaxSize()
                .testTag("settings_list")
        ) {
            item {
                SettingsSection(title = stringResource(R.string.settings_appearance)) {
                    Text(stringResource(R.string.settings_theme), style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThemeMode.entries.forEach { mode ->
                            FilterChip(
                                selected = prefs.themeMode == mode,
                                onClick = { scope.launch { container.preferencesRepository.updateThemeMode(mode) } },
                                label = { Text(mode.labelPt) },
                                modifier = Modifier.testTag("theme_chip_${mode.name.lowercase()}")
                            )
                        }
                    }
                }
            }

            item {
                SettingsSection(title = stringResource(R.string.settings_performance)) {
                    Text(stringResource(R.string.settings_preview_quality), style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.height(6.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        PreviewQuality.entries.forEach { quality ->
                            FilterChip(
                                selected = prefs.previewQuality == quality,
                                onClick = { scope.launch { container.preferencesRepository.updatePreviewQuality(quality) } },
                                label = { Text(quality.labelPt) }
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    SettingSwitchRow(
                        title = stringResource(R.string.settings_gpu_accel),
                        subtitle = if (RuntimeShaderPreview.isSupported()) {
                            "RuntimeShader (AGSL) ativo em ajustes de Luz e Cor; fallback automático para CPU em etapas avançadas"
                        } else {
                            "Modo CPU determinístico ativo (Android < 13 ou fallback de shader)"
                        },
                        checked = prefs.gpuAccelerationEnabled,
                        onCheckedChange = { scope.launch { container.preferencesRepository.updateGpuAcceleration(it) } }
                    )
                    SettingSwitchRow(
                        title = stringResource(R.string.settings_haptics),
                        subtitle = "Resposta tátil sutil em controles e redefinições",
                        checked = prefs.hapticFeedbackEnabled,
                        onCheckedChange = { scope.launch { container.preferencesRepository.updateHapticFeedback(it) } }
                    )
                    SettingSwitchRow(
                        title = stringResource(R.string.settings_auto_save),
                        subtitle = "Salva projetos automaticamente em armazenamento local",
                        checked = prefs.autoSaveEnabled,
                        onCheckedChange = { scope.launch { container.preferencesRepository.updateAutoSave(it) } }
                    )
                }
            }

            item {
                SettingsSection(title = stringResource(R.string.settings_color_management)) {
                    Text(stringResource(R.string.settings_lut_interpolation), style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        LutInterpolationMode.entries.forEach { mode ->
                            FilterChip(
                                selected = prefs.defaultLutInterpolation == mode,
                                onClick = { scope.launch { container.preferencesRepository.updateDefaultLutInterpolation(mode) } },
                                label = { Text(mode.labelPt) },
                                modifier = Modifier.testTag("lut_interp_chip_${mode.name.lowercase()}")
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Pipeline RAW/DNG e HDR em ponto flutuante 32-bit linear (Bayer CFA, Linear DNG, Ultra HDR e Mesclagem HDR) com espaços ProPhoto RGB, Display P3, Adobe RGB, Rec.2020 e sRGB Linear, perfis ICC v2/v4 embutidos e exportação real em JPEG Ultra HDR, PNG 16-bit e TIFF 16-bit.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Tela HDR & Ampla Gama: ${displayHdrReport.status.labelPt} — ${displayHdrReport.summaryPt}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Decodificador RAW: ${com.example.raw.NativeLibRawBackend.statusDescriptionPt}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            item {
                val allLensProfiles by container.lensProfileRepository.allProfiles.collectAsStateWithLifecycle()
                val builtInCount = allLensProfiles.count { it.isBuiltIn }
                val customCount = allLensProfiles.count { !it.isBuiltIn }
                SettingsSection(title = stringResource(R.string.settings_optics_section)) {
                    Text(
                        text = "Perfis ópticos locais (esquema XML Lensfun v2): $builtInCount de referência • $customCount personalizados",
                        style = MaterialTheme.typography.labelLarge
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Os perfis integrados são aproximações ópticas de referência empacotadas no esquema Lensfun v2 (não calibradas individualmente por banco óptico). Você pode importar arquivos XML oficiais do Lensfun ou criar calibrações personalizadas.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            item {
                SettingsSection(title = stringResource(R.string.settings_ai_section)) {
                    aiCapabilities.forEachIndexed { idx, cap ->
                        if (idx > 0) {
                            Spacer(Modifier.height(10.dp))
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = cap.featureNamePt,
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.weight(1f)
                            )
                            Surface(
                                color = if (cap.isBundledOffline ||
                                    cap.state == com.example.aimask.AiModelAvailabilityState.MODEL_AVAILABLE ||
                                    cap.state == com.example.aimask.AiModelAvailabilityState.INFERENCE_VERIFIED
                                ) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                },
                                shape = RoundedCornerShape(4.dp)
                            ) {
                                Text(
                                    text = cap.state.labelPt,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (cap.isBundledOffline ||
                                        cap.state == com.example.aimask.AiModelAvailabilityState.MODEL_AVAILABLE ||
                                        cap.state == com.example.aimask.AiModelAvailabilityState.INFERENCE_VERIFIED
                                    ) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        Text(
                            text = cap.backendNamePt,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = cap.availabilitySummaryPt,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(
                        enabled = !isRefreshingAi,
                        onClick = {
                            scope.launch {
                                isRefreshingAi = true
                                aiCapabilities = container.aiSegmentationEngine.refreshModelCapabilitiesStatus()
                                isRefreshingAi = false
                                onShowMessage("Status dos modelos locais atualizado.")
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_ai_refresh_status_btn")
                    ) {
                        Text(
                            if (isRefreshingAi) {
                                "Verificando modelos..."
                            } else {
                                stringResource(R.string.settings_ai_refresh_status)
                            }
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(Modifier.height(10.dp))
                    val aiMbText = String.format("%.2f MB", aiMaskCacheBytes / (1024f * 1024f))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_clear_ai_masks),
                                style = MaterialTheme.typography.bodyLarge
                            )
                            Text(
                                text = "Armazenamento local: $aiMbText",
                                style = NumericReadoutStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val projects = container.projectRepository.allProjects.first()
                                    val activeIds = buildSet {
                                        for (proj in projects) {
                                            addAll(proj.adjustments.masks.allReferencedAiMaskAssetIds())
                                            addAll(proj.adjustments.restoration.allReferencedAiMaskAssetIds())
                                            for (entry in proj.editHistory.entries) {
                                                addAll(entry.adjustments.masks.allReferencedAiMaskAssetIds())
                                                addAll(entry.adjustments.restoration.allReferencedAiMaskAssetIds())
                                            }
                                            val versions = container.projectRepository.observeVersions(proj.id).first()
                                            for (v in versions) {
                                                addAll(v.adjustments.masks.allReferencedAiMaskAssetIds())
                                                addAll(v.adjustments.restoration.allReferencedAiMaskAssetIds())
                                            }
                                        }
                                    }
                                    val removed = container.aiMaskStore.pruneOrphans(activeIds)
                                    aiMaskCacheBytes = container.aiMaskStore.getTotalDiskUsageBytes()
                                    onShowMessage(
                                        if (removed > 0) {
                                            "$removed máscara(s) IA órfã(s) removida(s)."
                                        } else {
                                            "Nenhuma máscara IA órfã encontrada."
                                        }
                                    )
                                }
                            },
                            modifier = Modifier.testTag("settings_prune_ai_masks_btn")
                        ) {
                            Text("Limpar")
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(Modifier.height(10.dp))
                    val restorationMbText = String.format("%.2f MB", restorationBytes / (1024f * 1024f))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_restoration_assets),
                                style = MaterialTheme.typography.bodyLarge
                            )
                            Text(
                                text = "$restorationCount arquivo(s) 32-bit • $restorationMbText (protegidos em projetos/histórico)",
                                style = NumericReadoutStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val projects = container.projectRepository.allProjects.first()
                                    val activeRestorationIds = buildSet {
                                        for (proj in projects) {
                                            addAll(proj.adjustments.restoration.allReferencedRestorationAssetIds())
                                            for (entry in proj.editHistory.entries) {
                                                addAll(entry.adjustments.restoration.allReferencedRestorationAssetIds())
                                            }
                                            val versions = container.projectRepository.observeVersions(proj.id).first()
                                            for (v in versions) {
                                                addAll(v.adjustments.restoration.allReferencedRestorationAssetIds())
                                            }
                                        }
                                    }
                                    val removed = container.restorationAssetStore.pruneOrphans(activeRestorationIds)
                                    restorationBytes = container.restorationAssetStore.getTotalDiskUsageBytes()
                                    restorationCount = container.restorationAssetStore.getStoredAssetCount()
                                    onShowMessage(
                                        if (removed > 0) {
                                            "$removed ativo(s) de restauração órfão(s) removido(s)."
                                        } else {
                                            "Nenhum ativo de restauração órfão encontrado."
                                        }
                                    )
                                }
                            },
                            modifier = Modifier.testTag("settings_prune_restoration_assets_btn")
                        ) {
                            Text("Limpar")
                        }
                    }
                }
            }

            item {
                SettingsSection(title = stringResource(R.string.settings_export_defaults)) {
                    Text(stringResource(R.string.export_format), style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.height(6.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(ExportFormat.entries) { fmt ->
                            FilterChip(
                                selected = prefs.defaultExportFormat == fmt,
                                onClick = { scope.launch { container.preferencesRepository.updateDefaultExportFormat(fmt) } },
                                label = { Text(fmt.label) }
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = prefs.defaultExportFormat.metadataNotePt,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(10.dp))
                    if (prefs.defaultExportFormat.isLossless) {
                        Text(
                            text = "Qualidade: Sem perdas (compressão lossless)",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(stringResource(R.string.export_quality), style = MaterialTheme.typography.labelLarge)
                            Text("${prefs.defaultExportQuality}%", style = NumericReadoutStyle, color = MaterialTheme.colorScheme.primary)
                        }
                        Slider(
                            value = prefs.defaultExportQuality.toFloat(),
                            onValueChange = { scope.launch { container.preferencesRepository.updateDefaultExportQuality(it.toInt()) } },
                            valueRange = 50f..100f
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(stringResource(R.string.export_resolution), style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.height(6.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(
                            listOf(
                                ResolutionPreset.ORIGINAL,
                                ResolutionPreset.PX_3840,
                                ResolutionPreset.PX_2160,
                                ResolutionPreset.PX_1440,
                                ResolutionPreset.PX_1080
                            )
                        ) { res ->
                            FilterChip(
                                selected = prefs.defaultExportResolution == res,
                                onClick = { scope.launch { container.preferencesRepository.updateDefaultExportResolution(res) } },
                                label = {
                                    Text(if (res == ResolutionPreset.ORIGINAL) "Original" else "${res.maxLongEdgePx}px")
                                }
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    SettingSwitchRow(
                        title = stringResource(R.string.export_preserve_exif),
                        subtitle = "Mantém câmera, lente, abertura e ISO em arquivos JPEG (outros formatos não gravam EXIF nesta versão)",
                        checked = prefs.preserveExifByDefault,
                        onCheckedChange = { scope.launch { container.preferencesRepository.updatePreserveExif(it) } }
                    )
                    SettingSwitchRow(
                        title = stringResource(R.string.export_strip_gps),
                        subtitle = "Remove coordenadas geográficas ao exportar JPEG com EXIF",
                        checked = prefs.stripGpsByDefault,
                        onCheckedChange = { scope.launch { container.preferencesRepository.updateStripGps(it) } }
                    )
                }
            }

            item {
                SettingsSection(title = stringResource(R.string.settings_storage)) {
                    val mbText = String.format("%.2f MB", cacheBytes / (1024f * 1024f))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.settings_clear_cache), style = MaterialTheme.typography.bodyLarge)
                            Text("Espaço usado: $mbText", style = NumericReadoutStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        OutlinedButton(onClick = {
                            scope.launch {
                                container.projectRepository.clearThumbnailCache()
                                cacheBytes = container.projectRepository.getThumbnailCacheSizeBytes()
                                onShowMessage(context.getString(R.string.msg_cache_cleared))
                            }
                        }) {
                            Text("Limpar")
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    val hdrMbText = String.format("%.2f MB", hdrAssetBytes / (1024f * 1024f))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Ativos HDR lineares órfãos", style = MaterialTheme.typography.bodyLarge)
                            Text("Espaço HDR local: $hdrMbText (projetos ativos protegidos)", style = NumericReadoutStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val refs = container.projectRepository.collectAllReferencedHdrAssetIds()
                                    val removed = container.hdrAssetStore.pruneOrphanedAssets(refs)
                                    hdrAssetBytes = container.hdrAssetStore.totalDiskUsageBytes()
                                    onShowMessage(
                                        if (removed > 0) "$removed ativo(s) HDR órfão(s) removido(s)."
                                        else "Nenhum ativo HDR órfão encontrado."
                                    )
                                }
                            },
                            modifier = Modifier.testTag("settings_prune_hdr_assets_btn")
                        ) {
                            Text("Limpar")
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val custom = container.presetRepository.allPresets.first().filter { !it.isBuiltIn }
                                    if (custom.isEmpty()) {
                                        onShowMessage("Nenhuma predefinição personalizada para backup.")
                                    } else {
                                        val json = container.presetRepository.exportPresetsToJson(custom)
                                        val intent = Intent(Intent.ACTION_SEND).apply {
                                            type = "application/json"
                                            putExtra(Intent.EXTRA_SUBJECT, "Backup Predefinições PH Studio")
                                            putExtra(Intent.EXTRA_TEXT, json)
                                        }
                                        context.startActivity(Intent.createChooser(intent, "Backup de Predefinições"))
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Backup JSON")
                        }
                        OutlinedButton(
                            onClick = { restorePresetsLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Restaurar JSON")
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = {
                        scope.launch {
                            container.preferencesRepository.resetAll()
                            onShowMessage("Preferências redefinidas para o padrão.")
                        }
                    }) {
                        Text(stringResource(R.string.settings_reset_prefs), color = MaterialTheme.colorScheme.error)
                    }
                }
            }

            item {
                SettingsSection(title = stringResource(R.string.settings_about)) {
                    Text("PH Studio — Editor Fotográfico Profissional", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Versão ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) • Motor 100% Offline",
                        style = NumericReadoutStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.settings_privacy_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                    TextButton(onClick = { showPrivacyDialog = true }) {
                        Text("Ler Política de Privacidade")
                    }
                }
            }
        }
    }

    if (showPrivacyDialog) {
        AlertDialog(
            onDismissRequest = { showPrivacyDialog = false },
            title = { Text(stringResource(R.string.settings_privacy_title)) },
            text = {
                Text(
                    "O PH Studio processa todas as fotografias exclusivamente no hardware do seu dispositivo Android.\n\n" +
                        "• Sem envio automático para nuvem ou servidores externos.\n" +
                        "• Sem telemetria, analytics ou SDKs de rastreamento.\n" +
                        "• Sem anúncios ou contas obrigatórias.\n" +
                        "• As fotos originais nunca são sobrescritas.\n" +
                        "• Remoção opcional de metadados GPS ativada por padrão na exportação."
                )
            },
            confirmButton = {
                Button(onClick = { showPrivacyDialog = false }) {
                    Text("Entendi")
                }
            }
        )
    }
}

@Composable
private fun SettingsSection(
    title: String,
    content: @Composable () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = title.uppercase(),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
