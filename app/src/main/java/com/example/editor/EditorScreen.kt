package com.example.editor

import android.content.Intent
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Camera
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.ColorLens
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.Deblur
import androidx.compose.material.icons.filled.FilterVintage
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.HdrOn
import androidx.compose.material.icons.filled.Healing
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.ShowChart
import androidx.compose.material.icons.filled.Straighten
import androidx.compose.material.icons.filled.Tonality
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.R
import com.example.core.AppContainer
import com.example.domain.model.ApplicationPreferences
import com.example.domain.model.ColorAdjustments
import com.example.domain.model.ColorGradingSettings
import com.example.domain.model.CropSettings
import com.example.domain.model.DetailSettings
import com.example.domain.model.EffectsSettings
import com.example.domain.model.GeometrySettings
import com.example.domain.model.HSLSettings
import com.example.domain.model.LightAdjustments
import com.example.domain.model.OpticalCorrectionSettings
import com.example.domain.model.ToneCurveSettings
import com.example.raw.RawDevelopmentSettings

@Composable
fun EditorScreen(
    projectId: String,
    container: AppContainer,
    onNavigateBack: () -> Unit
) {
    val editorViewModel: EditorViewModel = viewModel(
        key = "editor_$projectId",
        factory = EditorViewModel.factory(projectId, container)
    )
    val uiState by editorViewModel.uiState.collectAsStateWithLifecycle()
    val copiedAdjustments by editorViewModel.copiedAdjustments.collectAsStateWithLifecycle()
    val prefs by container.preferencesRepository.preferences.collectAsStateWithLifecycle(
        initialValue = ApplicationPreferences()
    )

    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showExportSheet by remember { mutableStateOf(false) }
    var showHistoryDialog by remember { mutableStateOf(false) }
    var showCreatePresetDialog by remember { mutableStateOf(false) }

    val relinkLutLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val displayName = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull()?.takeIf { it.isNotBlank() } ?: "LUT_revinculado.cube"
            editorViewModel.relinkMissingLut(uri, displayName)
        }
    }

    val importLensProfileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val displayName = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull()?.takeIf { it.isNotBlank() } ?: "perfil_lente.json"
            editorViewModel.importLensProfileFromUri(uri, displayName)
        }
    }

    LaunchedEffect(uiState.toastMessage) {
        val msg = uiState.toastMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            editorViewModel.clearToast()
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                editorViewModel.flushUnsavedState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Dynamically enable window COLOR_MODE_HDR only when HDR editing + HDR native preview is active,
    // and always restore COLOR_MODE_DEFAULT when leaving HDR mode or closing the editor.
    val wantWindowHdr = uiState.isHdrActive &&
        uiState.adjustments.hdr.previewMode == com.example.domain.model.HdrPreviewMode.HDR_ACTIVE &&
        uiState.hdrDisplayReport?.isHdrCapable == true
    DisposableEffect(context, wantWindowHdr) {
        val activity = context as? android.app.Activity
        if (activity != null) {
            com.example.hdr.HdrDisplayCapabilities.applyWindowHdrColorMode(activity, wantWindowHdr)
        }
        onDispose {
            if (activity != null) {
                com.example.hdr.HdrDisplayCapabilities.applyWindowHdrColorMode(activity, false)
            }
        }
    }

    fun exitEditor() {
        editorViewModel.flushUnsavedState()
        onNavigateBack()
    }

    BackHandler { exitEditor() }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = MaterialTheme.colorScheme.background
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(MaterialTheme.colorScheme.background)
        ) {
            // Top Editor Toolbar
            if (!uiState.isFullScreen) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = { exitEditor() },
                            modifier = Modifier.testTag("editor_back_button")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.editor_back))
                        }

                        Spacer(Modifier.weight(1f))

                        IconButton(
                            onClick = { editorViewModel.undo() },
                            enabled = uiState.history.canUndo,
                            modifier = Modifier.testTag("editor_undo_button")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = stringResource(R.string.editor_undo))
                        }
                        IconButton(
                            onClick = { editorViewModel.redo() },
                            enabled = uiState.history.canRedo,
                            modifier = Modifier.testTag("editor_redo_button")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = stringResource(R.string.editor_redo))
                        }
                        IconButton(
                            onClick = { showHistoryDialog = true },
                            modifier = Modifier.testTag("editor_history_button")
                        ) {
                            Icon(Icons.Default.History, contentDescription = stringResource(R.string.editor_history))
                        }
                        IconButton(
                            onClick = { editorViewModel.toggleSplitCompare() },
                            modifier = Modifier.testTag("editor_compare_button")
                        ) {
                            Icon(
                                Icons.Default.Compare,
                                contentDescription = stringResource(R.string.editor_compare),
                                tint = if (uiState.isSplitCompare) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                            )
                        }
                        IconButton(
                            onClick = {
                                editorViewModel.resetExportState()
                                showExportSheet = true
                            },
                            modifier = Modifier.testTag("editor_export_button")
                        ) {
                            Icon(
                                Icons.Default.IosShare,
                                contentDescription = stringResource(R.string.editor_export),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }

                        Box {
                            IconButton(
                                onClick = { showOverflowMenu = true },
                                modifier = Modifier.testTag("editor_more_button")
                            ) {
                                Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.editor_more))
                            }
                            DropdownMenu(
                                expanded = showOverflowMenu,
                                onDismissRequest = { showOverflowMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.editor_toggle_histogram)) },
                                    leadingIcon = { Icon(Icons.Default.BarChart, null) },
                                    onClick = {
                                        editorViewModel.toggleHistogram()
                                        showOverflowMenu = false
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.editor_fullscreen)) },
                                    leadingIcon = { Icon(Icons.Default.Fullscreen, null) },
                                    onClick = {
                                        editorViewModel.toggleFullScreen()
                                        showOverflowMenu = false
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.editor_copy_settings)) },
                                    onClick = {
                                        editorViewModel.copyCurrentSettings()
                                        showOverflowMenu = false
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.editor_paste_settings)) },
                                    enabled = copiedAdjustments != null,
                                    onClick = {
                                        editorViewModel.pasteSettings()
                                        showOverflowMenu = false
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.preset_create_custom)) },
                                    onClick = {
                                        showOverflowMenu = false
                                        showCreatePresetDialog = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.editor_reset_all), color = MaterialTheme.colorScheme.error) },
                                    onClick = {
                                        editorViewModel.resetAll()
                                        showOverflowMenu = false
                                    }
                                )
                            }
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }

            // Central Image Preview (always occupies maximum space)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                if (uiState.errorMessage != null) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = uiState.errorMessage ?: "",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(24.dp)
                        )
                    }
                } else {
                    EditorCanvas(
                        uiState = uiState,
                        onSetHoldingOriginal = { editorViewModel.setHoldingOriginal(it) },
                        onSampleEyedropper = { x, y -> editorViewModel.sampleWhiteBalanceAt(x, y) },
                        onSampleRawEyedropper = { x, y -> editorViewModel.sampleRawWhiteBalanceAt(x, y) },
                        onTapAiObject = { x, y -> editorViewModel.selectAiObjectAt(x, y) },
                        onUpdateCropInteractive = { nextCrop ->
                            editorViewModel.updateAdjustmentsInteractive { it.copy(crop = nextCrop) }
                        },
                        onCommitCrop = { editorViewModel.commitAdjustment("Corte") },
                        onBrushStroke = { x, y -> editorViewModel.addBrushStrokePoint(x, y) },
                        onBrushCommit = { editorViewModel.commitAdjustment("Traço de pincel") },
                        onRestorationStroke = { x, y -> editorViewModel.addRestorationStrokePoint(x, y) },
                        onRestorationLassoPoint = { x, y -> editorViewModel.addRestorationLassoPoint(x, y) },
                        onRestorationSpotTap = { x, y -> editorViewModel.applySpotRemovalAt(x, y) },
                        onRestorationPickSource = { x, y -> editorViewModel.setRestorationSourcePoint(x, y) },
                        onSampleDefringeEyedropper = { x, y -> editorViewModel.sampleDefringeAt(x, y) },
                        onUpdateGuideLine = { line -> editorViewModel.updateGuidedGeometryLine(line) },
                        onGpuFallback = { editorViewModel.onGpuShaderFallback() }
                    )
                }

                if (uiState.isFullScreen) {
                    IconButton(
                        onClick = { editorViewModel.toggleFullScreen() },
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .statusBarsPadding()
                            .padding(12.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.Black.copy(alpha = 0.65f))
                    ) {
                        Icon(Icons.Default.FullscreenExit, contentDescription = "Sair da tela cheia", tint = Color.White)
                    }
                }
            }

            // Explicit Missing-LUT warning banner with relink & remove controls
            if (!uiState.isFullScreen && uiState.errorMessage == null && uiState.missingLutId != null) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("editor_missing_lut_banner")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Default.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = stringResource(R.string.lut_missing_banner),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = { relinkLutLauncher.launch(arrayOf("*/*")) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.testTag("editor_relink_lut_button")
                        ) {
                            Text(
                                text = stringResource(R.string.lut_relink_action),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                        TextButton(
                            onClick = { editorViewModel.clearLut() },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.testTag("editor_remove_missing_lut_button")
                        ) {
                            Text(
                                text = stringResource(R.string.lut_remove_action),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }
            }

            // Active Tool Panel + Bottom Editing Category Bar
            AnimatedVisibility(visible = !uiState.isFullScreen && uiState.errorMessage == null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface)
                        .navigationBarsPadding()
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(216.dp)
                            .background(MaterialTheme.colorScheme.surfaceContainer)
                    ) {
                        when (uiState.selectedTool) {
                            EditorToolCategory.AUTO -> AutoToolPanel(
                                onAutoEnhance = { editorViewModel.applyFullAutoEnhance() },
                                onAutoTone = { editorViewModel.applyAutoTone() },
                                onAutoWb = { editorViewModel.applyAutoWhiteBalance() }
                            )
                            EditorToolCategory.RAW -> RawToolPanel(
                                raw = uiState.adjustments.rawDevelopment,
                                metadata = uiState.rawMetadata,
                                isRawEyedropperActive = uiState.isRawEyedropperActive,
                                hapticsEnabled = uiState.hapticFeedbackEnabled,
                                onInteractive = { nextRaw ->
                                    editorViewModel.updateAdjustmentsInteractive { it.copy(rawDevelopment = nextRaw) }
                                },
                                onCommit = { label -> editorViewModel.commitAdjustment(label) },
                                onCommitChange = { label, nextRaw ->
                                    editorViewModel.commitAdjustment(label) { it.copy(rawDevelopment = nextRaw) }
                                },
                                onToggleRawEyedropper = { editorViewModel.toggleRawEyedropper() },
                                onResetRaw = {
                                    editorViewModel.commitAdjustment("Redefinir RAW") {
                                        it.copy(rawDevelopment = RawDevelopmentSettings())
                                    }
                                }
                            )
                            EditorToolCategory.HDR -> HdrToolPanel(
                                hdr = uiState.adjustments.hdr,
                                hdrMetadata = uiState.hdrMetadata,
                                displayReport = uiState.hdrDisplayReport,
                                hdrHistogram = uiState.hdrHistogram,
                                softProofStats = uiState.softProofingStats,
                                isRawProject = uiState.isRawProject,
                                hapticsEnabled = uiState.hapticFeedbackEnabled,
                                onInteractive = { nextHdr ->
                                    editorViewModel.updateAdjustmentsInteractive { it.copy(hdr = nextHdr) }
                                },
                                onCommit = { label -> editorViewModel.commitAdjustment(label) },
                                onCommitChange = { label, nextHdr ->
                                    editorViewModel.commitAdjustment(label) { it.copy(hdr = nextHdr) }
                                },
                                onResetHdr = { editorViewModel.resetHdrSettings() }
                            )
                            EditorToolCategory.PRESETS -> PresetsToolPanel(
                                uiState = uiState,
                                onApplyPreset = { editorViewModel.applyPreset(it) },
                                onIntensityChange = { editorViewModel.updatePresetIntensityInteractive(it) },
                                onIntensityCommit = { editorViewModel.commitAdjustment("Intensidade da predefinição") },
                                onRequestThumbnails = { editorViewModel.requestPresetThumbnails(it) },
                                onCreateCustomPresetClick = { showCreatePresetDialog = true }
                            )
                            EditorToolCategory.LUTS -> LutToolPanel(
                                uiState = uiState,
                                onApplyLut = { editorViewModel.applyLut(it) },
                                onClearLut = { editorViewModel.clearLut() },
                                onIntensityChange = { editorViewModel.updateLutIntensityInteractive(it) },
                                onIntensityCommit = { editorViewModel.commitAdjustment("Intensidade do LUT") },
                                onChangeInterpolation = { editorViewModel.setLutInterpolation(it) },
                                onChangeInputProfile = { editorViewModel.setLutInputColorProfile(it) },
                                onChangeOutputProfile = { editorViewModel.setLutOutputColorProfile(it) },
                                onRelinkMissingLut = { relinkLutLauncher.launch(arrayOf("*/*")) },
                                onRequestThumbnails = { editorViewModel.requestLutThumbnails(it) }
                            )
                            EditorToolCategory.LIGHT -> LightToolPanel(
                                light = uiState.adjustments.light,
                                hapticsEnabled = uiState.hapticFeedbackEnabled,
                                onInteractive = { next -> editorViewModel.updateAdjustmentsInteractive { it.copy(light = next) } },
                                onCommit = { label -> editorViewModel.commitAdjustment(label) },
                                onResetCategory = { editorViewModel.commitAdjustment("Redefinir Luz") { it.copy(light = LightAdjustments()) } },
                                onAutoTone = { editorViewModel.applyAutoTone() }
                            )
                            EditorToolCategory.COLOR -> ColorToolPanel(
                                color = uiState.adjustments.color,
                                isEyedropperActive = uiState.isEyedropperActive,
                                hapticsEnabled = uiState.hapticFeedbackEnabled,
                                onInteractive = { next -> editorViewModel.updateAdjustmentsInteractive { it.copy(color = next) } },
                                onCommit = { label -> editorViewModel.commitAdjustment(label) },
                                onResetCategory = { editorViewModel.commitAdjustment("Redefinir Cor") { it.copy(color = ColorAdjustments()) } },
                                onAutoWb = { editorViewModel.applyAutoWhiteBalance() },
                                onToggleEyedropper = { editorViewModel.toggleEyedropper() }
                            )
                            EditorToolCategory.CURVES -> CurvesToolPanel(
                                curves = uiState.adjustments.curves,
                                histogram = uiState.histogram,
                                onInteractive = { next -> editorViewModel.updateAdjustmentsInteractive { it.copy(curves = next) } },
                                onCommit = { label -> editorViewModel.commitAdjustment(label) },
                                onResetAll = { editorViewModel.commitAdjustment("Redefinir Curvas") { it.copy(curves = ToneCurveSettings()) } }
                            )
                            EditorToolCategory.HSL -> HslToolPanel(
                                hsl = uiState.adjustments.hsl,
                                hapticsEnabled = uiState.hapticFeedbackEnabled,
                                onInteractive = { next -> editorViewModel.updateAdjustmentsInteractive { it.copy(hsl = next) } },
                                onCommit = { label -> editorViewModel.commitAdjustment(label) },
                                onResetAll = { editorViewModel.commitAdjustment("Redefinir HSL") { it.copy(hsl = HSLSettings()) } }
                            )
                            EditorToolCategory.COLOR_GRADING -> ColorGradingToolPanel(
                                grading = uiState.adjustments.colorGrading,
                                hapticsEnabled = uiState.hapticFeedbackEnabled,
                                onInteractive = { next -> editorViewModel.updateAdjustmentsInteractive { it.copy(colorGrading = next) } },
                                onCommit = { label -> editorViewModel.commitAdjustment(label) },
                                onResetAll = { editorViewModel.commitAdjustment("Redefinir Color Grading") { it.copy(colorGrading = ColorGradingSettings()) } }
                            )
                            EditorToolCategory.EFFECTS -> EffectsToolPanel(
                                effects = uiState.adjustments.effects,
                                hapticsEnabled = uiState.hapticFeedbackEnabled,
                                onInteractive = { next -> editorViewModel.updateAdjustmentsInteractive { it.copy(effects = next) } },
                                onCommit = { label -> editorViewModel.commitAdjustment(label) },
                                onResetCategory = { editorViewModel.commitAdjustment("Redefinir Efeitos") { it.copy(effects = EffectsSettings()) } }
                            )
                            EditorToolCategory.DETAIL -> DetailToolPanel(
                                detail = uiState.adjustments.detail,
                                hapticsEnabled = uiState.hapticFeedbackEnabled,
                                onInteractive = { next -> editorViewModel.updateAdjustmentsInteractive { it.copy(detail = next) } },
                                onCommit = { label -> editorViewModel.commitAdjustment(label) },
                                onResetCategory = { editorViewModel.commitAdjustment("Redefinir Detalhes") { it.copy(detail = DetailSettings()) } }
                            )
                            EditorToolCategory.OPTICS -> OpticsToolPanel(
                                optical = uiState.adjustments.optical,
                                metadataSummary = uiState.opticalMetadata,
                                matchResult = uiState.lensProfileMatch,
                                availableProfiles = uiState.availableLensProfiles,
                                isDefringeEyedropperActive = uiState.isDefringeEyedropperActive,
                                isOpticsBusy = uiState.isOpticsBusy,
                                hapticsEnabled = uiState.hapticFeedbackEnabled,
                                onInteractive = { nextOpt ->
                                    editorViewModel.updateAdjustmentsInteractive { it.copy(optical = nextOpt) }
                                },
                                onCommit = { label -> editorViewModel.commitAdjustment(label) },
                                onCommitChange = { label, nextOpt ->
                                    editorViewModel.commitAdjustment(label) { it.copy(optical = nextOpt) }
                                },
                                onToggleProfileCorrection = { editorViewModel.toggleProfileCorrection(it) },
                                onAutoEstimateCa = { editorViewModel.runAutoChromaticAberration() },
                                onSelectProfile = { editorViewModel.applyLensProfile(it) },
                                onClearProfile = { editorViewModel.clearLensProfile() },
                                onToggleDefringeEyedropper = { editorViewModel.toggleDefringeEyedropper() },
                                onRunApproximateCalibration = { editorViewModel.runApproximateLineCalibration() },
                                onSaveCustomProfileFromCurrent = { name -> editorViewModel.saveCustomLensProfileFromCurrent(name) },
                                onImportProfileClick = { importLensProfileLauncher.launch(arrayOf("*/*")) },
                                onExportProfile = { profile ->
                                    val json = editorViewModel.exportLensProfileJson(profile)
                                    if (json != null) {
                                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                            type = "application/json"
                                            putExtra(Intent.EXTRA_SUBJECT, "PH Studio Perfil de Lente: ${profile.name}")
                                            putExtra(Intent.EXTRA_TEXT, json)
                                        }
                                        context.startActivity(Intent.createChooser(shareIntent, "Exportar perfil de lente"))
                                    } else {
                                        editorViewModel.postToast("Não foi possível exportar o perfil selecionado.")
                                    }
                                },
                                onDuplicateProfile = { editorViewModel.duplicateLensProfile(it) },
                                onToggleFavoriteProfile = { editorViewModel.toggleFavoriteLensProfile(it) },
                                onDeleteCustomProfile = { editorViewModel.deleteCustomLensProfile(it) },
                                onResetOptics = {
                                    val status = uiState.lensProfileMatch?.recommendedStatus
                                        ?: uiState.adjustments.optical.correctionStatus
                                    editorViewModel.commitAdjustment("Redefinir Óptica") {
                                        it.copy(optical = OpticalCorrectionSettings(correctionStatus = status))
                                    }
                                }
                            )
                            EditorToolCategory.GEOMETRY -> GeometryToolPanel(
                                crop = uiState.adjustments.crop,
                                geometry = uiState.adjustments.geometry,
                                isGuidedModeActive = uiState.isGuidedGeometryActive,
                                isGeometryBusy = uiState.isOpticsBusy,
                                hapticsEnabled = uiState.hapticFeedbackEnabled,
                                onStraightenInteractive = { deg ->
                                    editorViewModel.updateAdjustmentsInteractive { it.copy(crop = it.crop.copy(straightenDegrees = deg)) }
                                },
                                onGeometryInteractive = { geo ->
                                    editorViewModel.updateAdjustmentsInteractive { it.copy(geometry = geo) }
                                },
                                onCommit = { label -> editorViewModel.commitAdjustment(label) },
                                onCommitGeometry = { label, geo ->
                                    editorViewModel.commitAdjustment(label) { it.copy(geometry = geo) }
                                },
                                onRunAutoGeometry = { mode -> editorViewModel.runAutoGeometry(mode) },
                                onToggleGuidedMode = { editorViewModel.toggleGuidedGeometryMode() },
                                onAddGuideLine = { orient -> editorViewModel.addGuidedGeometryLine(orient) },
                                onApplyGuidedLines = { editorViewModel.applyGuidedGeometry() },
                                onClearGuidedLines = { editorViewModel.clearGuidedGeometry() },
                                onReset = {
                                    editorViewModel.commitAdjustment("Redefinir Geometria") {
                                        it.copy(
                                            crop = it.crop.copy(straightenDegrees = 0f),
                                            geometry = GeometrySettings()
                                        )
                                    }
                                }
                            )
                            EditorToolCategory.CROP -> CropToolPanel(
                                crop = uiState.adjustments.crop,
                                hapticsEnabled = uiState.hapticFeedbackEnabled,
                                onSelectAspect = { editorViewModel.setAspectRatioPreset(it) },
                                onRotateLeft = {
                                    editorViewModel.commitAdjustment("Girar -90°") {
                                        it.copy(crop = it.crop.copy(rotationDegrees = (it.crop.rotationDegrees + 270) % 360))
                                    }
                                },
                                onRotateRight = {
                                    editorViewModel.commitAdjustment("Girar +90°") {
                                        it.copy(crop = it.crop.copy(rotationDegrees = (it.crop.rotationDegrees + 90) % 360))
                                    }
                                },
                                onFlipHorizontal = {
                                    editorViewModel.commitAdjustment("Espelhar horizontal") {
                                        it.copy(crop = it.crop.copy(flipHorizontal = !it.crop.flipHorizontal))
                                    }
                                },
                                onFlipVertical = {
                                    editorViewModel.commitAdjustment("Espelhar vertical") {
                                        it.copy(crop = it.crop.copy(flipVertical = !it.crop.flipVertical))
                                    }
                                },
                                onStraightenInteractive = { deg ->
                                    editorViewModel.updateAdjustmentsInteractive { it.copy(crop = it.crop.copy(straightenDegrees = deg)) }
                                },
                                onStraightenCommit = { editorViewModel.commitAdjustment("Nivelamento") },
                                onResetCrop = { editorViewModel.commitAdjustment("Redefinir Corte") { it.copy(crop = CropSettings()) } }
                            )
                            EditorToolCategory.MASKS -> MasksToolPanel(
                                uiState = uiState,
                                onAddManualMask = { editorViewModel.addMask(it) },
                                onCreateAiMask = { editorViewModel.createAiMask(it) },
                                onToggleAiObjectSelect = { editorViewModel.toggleAiObjectSelectMode() },
                                onCancelAiMasking = { editorViewModel.cancelAiMasking() },
                                onSelectMask = { editorViewModel.selectMask(it) },
                                onToggleOverlay = { editorViewModel.toggleMaskOverlay() },
                                onSelectOverlayMode = { editorViewModel.setMaskOverlayMode(it) },
                                onToggleRefinementBrush = { editorViewModel.setRefinementBrushActive(it) },
                                onBrushSizeChange = { editorViewModel.setBrushSize(it) },
                                onBrushEraserChange = { editorViewModel.setBrushEraser(it) },
                                onUpdateMask = { id, interactive, fn -> editorViewModel.updateMaskLayer(id, interactive, fn) },
                                onAddSubMask = { id, op, subType -> editorViewModel.addCompositeSubMask(id, op, subType) },
                                onRemoveSubMask = { id, compId -> editorViewModel.removeCompositeSubMask(id, compId) },
                                onToggleSubMaskInvert = { id, compId -> editorViewModel.toggleCompositeSubMaskInvert(id, compId) },
                                onDuplicateMask = { editorViewModel.duplicateMask(it) },
                                onDeleteMask = { editorViewModel.deleteMask(it) }
                            )
                            EditorToolCategory.RESTORATION -> RestorationToolPanel(
                                uiState = uiState,
                                onSelectToolType = { editorViewModel.selectRestorationTool(it) },
                                onSelectQuality = { editorViewModel.setRestorationQuality(it) },
                                onBrushSizeChange = { editorViewModel.setRestorationBrushSize(it) },
                                onFeatherChange = { editorViewModel.setRestorationFeather(it) },
                                onStrengthChange = { editorViewModel.setRestorationStrength(it) },
                                onOpacityChange = { editorViewModel.setRestorationOpacity(it) },
                                onColorAdaptationChange = { editorViewModel.setRestorationColorAdaptation(it) },
                                onToggleAutoSource = { editorViewModel.setRestorationAutoSource(it) },
                                onTogglePickSource = { editorViewModel.toggleRestorationPickSource() },
                                onToggleLassoMode = { editorViewModel.setRestorationLassoMode(it) },
                                onToggleEraser = { editorViewModel.setRestorationEraser(it) },
                                onUpdateCloneTransform = { editorViewModel.updateRestorationCloneTransform(it) },
                                onUpdateDamageParams = { editorViewModel.updateRestorationDamageParams(it) },
                                onUseAiMaskSelection = { id, name -> editorViewModel.useAiMaskForRestoration(id, name) },
                                onApplyRestoration = { editorViewModel.applyCurrentRestoration() },
                                onCancelRestoration = { editorViewModel.cancelRestoration() },
                                onClearDraft = { editorViewModel.clearRestorationDraft() },
                                onSelectOperation = { editorViewModel.selectRestorationOperation(it) },
                                onToggleOperationEnabled = { editorViewModel.toggleRestorationOperationEnabled(it) },
                                onUpdateOperationOpacity = { id, op, commit ->
                                    editorViewModel.updateRestorationOperationOpacity(id, op, commit)
                                },
                                onRetryOperationVariant = { editorViewModel.retryRestorationVariant(it) },
                                onMoveOperation = { id, delta -> editorViewModel.moveRestorationOperation(id, delta) },
                                onDeleteOperation = { editorViewModel.deleteRestorationOperation(it) }
                            )
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    // Horizontally scrollable bottom category bar
                    val visibleTools = remember(uiState.isRawProject) {
                        EditorToolCategory.entries.filter { it != EditorToolCategory.RAW || uiState.isRawProject }
                    }
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surface)
                            .testTag("editor_tool_bar")
                    ) {
                        items(visibleTools) { tool ->
                            val selected = uiState.selectedTool == tool
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(
                                        if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
                                    )
                                    .clickable { editorViewModel.selectTool(tool) }
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                                    .testTag("editor_tool_${tool.name.lowercase()}")
                            ) {
                                Icon(
                                    imageVector = toolIcon(tool),
                                    contentDescription = tool.labelPt,
                                    tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = tool.labelPt,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showExportSheet && uiState.project != null) {
        ExportBottomSheet(
            project = uiState.project!!,
            defaults = prefs,
            exportState = uiState.exportState,
            onExportToGallery = { editorViewModel.exportToGallery(it) },
            onExportForShare = { settings, launchChooser ->
                editorViewModel.exportForShare(settings) { result ->
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = result.format.mimeType
                        putExtra(Intent.EXTRA_STREAM, result.outputUri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    launchChooser(intent)
                }
            },
            onExportToCustomUri = { settings, uri -> editorViewModel.exportToCustomLocation(settings, uri) },
            onApproveReducedResolution = { editorViewModel.approveReducedResolutionExport() },
            onDismissInsufficientMemory = { editorViewModel.dismissInsufficientMemoryDialog() },
            onCancelExport = { editorViewModel.cancelExport() },
            onDismiss = { showExportSheet = false }
        )
    }

    if (showHistoryDialog) {
        HistoryAndVersionsDialog(
            history = uiState.history,
            versions = uiState.versions,
            onSelectHistoryIndex = { idx ->
                editorViewModel.jumpToHistory(idx)
                showHistoryDialog = false
            },
            onSaveVersion = { name -> editorViewModel.saveProjectVersion(name) },
            onRestoreVersion = { ver ->
                editorViewModel.restoreProjectVersion(ver)
                showHistoryDialog = false
            },
            onDeleteVersion = { id -> editorViewModel.deleteProjectVersion(id) },
            onDismiss = { showHistoryDialog = false }
        )
    }

    if (showCreatePresetDialog) {
        CreateCustomPresetDialog(
            hasActiveLut = !uiState.adjustments.lut.isNeutral(),
            onSave = { name, desc, cat, selectedCats ->
                editorViewModel.saveCustomPreset(name, desc, cat, selectedCats)
                showCreatePresetDialog = false
            },
            onDismiss = { showCreatePresetDialog = false }
        )
    }
}

private fun toolIcon(tool: EditorToolCategory): ImageVector = when (tool) {
    EditorToolCategory.AUTO -> Icons.Default.AutoAwesome
    EditorToolCategory.RAW -> Icons.Default.Camera
    EditorToolCategory.HDR -> Icons.Default.HdrOn
    EditorToolCategory.PRESETS -> Icons.Default.FilterVintage
    EditorToolCategory.LUTS -> Icons.Default.Tonality
    EditorToolCategory.LIGHT -> Icons.Default.WbSunny
    EditorToolCategory.COLOR -> Icons.Default.ColorLens
    EditorToolCategory.CURVES -> Icons.Default.ShowChart
    EditorToolCategory.HSL -> Icons.Default.Palette
    EditorToolCategory.COLOR_GRADING -> Icons.Default.Tune
    EditorToolCategory.EFFECTS -> Icons.Default.AutoFixHigh
    EditorToolCategory.DETAIL -> Icons.Default.Deblur
    EditorToolCategory.OPTICS -> Icons.Default.CenterFocusStrong
    EditorToolCategory.GEOMETRY -> Icons.Default.Straighten
    EditorToolCategory.CROP -> Icons.Default.Crop
    EditorToolCategory.MASKS -> Icons.Default.Brush
    EditorToolCategory.RESTORATION -> Icons.Default.Healing
}
