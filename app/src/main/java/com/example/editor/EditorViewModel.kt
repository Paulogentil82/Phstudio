package com.example.editor

import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.core.AppContainer
import com.example.domain.model.AdjustmentSettings
import com.example.domain.model.AspectRatioPreset
import com.example.domain.model.BrushPoint
import com.example.domain.model.ColorProfile
import com.example.domain.model.EditHistory
import com.example.domain.model.EditHistoryEntry
import com.example.domain.model.ExportSettings
import com.example.domain.model.LutDescriptor
import com.example.domain.model.LutInterpolationMode
import com.example.domain.model.LutSettings
import com.example.domain.model.MaskCompositionOp
import com.example.domain.model.MaskLayer
import com.example.domain.model.MaskOverlayMode
import com.example.domain.model.MaskSubComponent
import com.example.domain.model.MaskType
import com.example.domain.model.NormalizedPoint
import com.example.domain.model.PhotoDamageRepairParams
import com.example.domain.model.PhotoProject
import com.example.domain.model.Preset
import com.example.domain.model.ProjectVersion
import com.example.domain.model.ResolutionPreset
import com.example.domain.model.RestorationOperation
import com.example.domain.model.RestorationQualityMode
import com.example.domain.model.RestorationStrokePoint
import com.example.domain.model.RestorationToolType
import com.example.domain.model.CloneTransformSettings
import com.example.domain.model.GeometryGuideLine
import com.example.domain.model.GuideLineOrientation
import com.example.domain.model.OpticalCorrectionSettings
import com.example.domain.model.OpticalCorrectionStatus
import com.example.domain.model.OpticalDistortionModel
import com.example.domain.model.OpticalResamplingQuality
import com.example.domain.model.SyncCategory
import com.example.export.ExportResult
import com.example.histogram.HistogramAnalyzer
import com.example.histogram.HistogramData
import com.example.imageprocessing.ColorMath
import com.example.imageprocessing.ImageDecoderUtil
import com.example.imageprocessing.InsufficientMemoryForDecodeException
import com.example.imageprocessing.RuntimeShaderPreview
import com.example.optics.AutomaticGeometryAnalyzer
import com.example.optics.ChromaticAberrationProcessor
import com.example.optics.DefringeProcessor
import com.example.optics.DistortionCalibrationPoint
import com.example.optics.LensCalibrationEngine
import com.example.optics.LensProfile
import com.example.optics.LensProfileMatchResult
import com.example.optics.LensProfileMatcher
import com.example.optics.OpticalMetadataAnalyzer
import com.example.optics.OpticalMetadataSummary
import com.example.optics.PerspectiveCorrectionEngine
import com.example.optics.TcaCalibrationPoint
import com.example.optics.VignetteCalibrationPoint
import com.example.raw.FloatRgbBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

enum class EditorToolCategory(val labelPt: String) {
    AUTO("Auto"),
    RAW("RAW"),
    HDR("HDR"),
    PRESETS("Predefinições"),
    LUTS("LUTs"),
    LIGHT("Luz"),
    COLOR("Cor"),
    CURVES("Curvas"),
    HSL("Mistura HSL"),
    COLOR_GRADING("Color Grading"),
    EFFECTS("Efeitos"),
    DETAIL("Detalhes"),
    OPTICS("Óptica"),
    GEOMETRY("Geometria"),
    CROP("Corte"),
    MASKS("Máscaras"),
    RESTORATION("Recuperação")
}

data class ExportUiState(
    val isExporting: Boolean = false,
    val progress: Float = 0f,
    val lastResult: ExportResult? = null,
    val error: String? = null,
    val insufficientMemoryError: InsufficientMemoryForDecodeException? = null
)

data class EditorUiState(
    val isLoading: Boolean = true,
    val errorMessage: String? = null,
    val project: PhotoProject? = null,
    val adjustments: AdjustmentSettings = AdjustmentSettings(),
    val basePresetAdjustments: AdjustmentSettings? = null,
    val originalBitmap: Bitmap? = null,
    val processedBitmap: Bitmap? = null,
    val isRendering: Boolean = false,
    val gpuAccelerationEnabled: Boolean = true,
    val isGpuPreviewActive: Boolean = false,
    val histogram: HistogramData = HistogramData(),
    val showHistogram: Boolean = false,
    val isSplitCompare: Boolean = false,
    val isHoldingOriginal: Boolean = false,
    val isFullScreen: Boolean = false,
    val isEyedropperActive: Boolean = false,
    val isRawEyedropperActive: Boolean = false,
    val isRawProject: Boolean = false,
    val rawMetadata: com.example.raw.RawImageMetadata? = null,
    val isShowingTemporaryEmbeddedPreview: Boolean = false,
    val missingLutId: String? = null,
    val selectedTool: EditorToolCategory = EditorToolCategory.LIGHT,
    val history: EditHistory = EditHistory(),
    val versions: List<ProjectVersion> = emptyList(),
    val presets: List<Preset> = emptyList(),
    val presetThumbnails: Map<String, Bitmap> = emptyMap(),
    val luts: List<LutDescriptor> = emptyList(),
    val lutThumbnails: Map<String, Bitmap> = emptyMap(),
    val defaultLutInterpolation: LutInterpolationMode = LutInterpolationMode.TETRAHEDRAL,
    val selectedMaskId: String? = null,
    val showMaskOverlay: Boolean = true,
    val maskOverlayMode: MaskOverlayMode = MaskOverlayMode.RED_TINT,
    val isAiMaskingInProgress: Boolean = false,
    val aiMaskingLabel: String? = null,
    val isAiObjectSelectActive: Boolean = false,
    val isRefinementBrushActive: Boolean = false,
    val brushSize: Float = 0.08f,
    val isBrushEraser: Boolean = false,
    // PH Studio 1.5: Restoration ("Recuperação") state
    val restorationTool: RestorationToolType = RestorationToolType.OBJECT_REMOVAL,
    val restorationQuality: RestorationQualityMode = RestorationQualityMode.DETAILED,
    val restorationBrushSize: Float = 0.055f,
    val restorationFeather: Float = 0.35f,
    val restorationStrength: Float = 1.0f,
    val restorationOpacity: Float = 1.0f,
    val restorationColorAdaptation: Float = 0.85f,
    val restorationAutoSource: Boolean = true,
    val restorationSourceX: Float? = null,
    val restorationSourceY: Float? = null,
    val restorationIsPickingSource: Boolean = false,
    val restorationIsLassoMode: Boolean = false,
    val restorationIsEraser: Boolean = false,
    val restorationCloneTransform: CloneTransformSettings = CloneTransformSettings(),
    val restorationDamageParams: PhotoDamageRepairParams = PhotoDamageRepairParams(),
    val restorationDraftStrokes: List<RestorationStrokePoint> = emptyList(),
    val restorationDraftLasso: List<NormalizedPoint> = emptyList(),
    val restorationDraftAiMaskId: String? = null,
    val selectedRestorationOpId: String? = null,
    val isRestorationProcessing: Boolean = false,
    val restorationProgress: Float = 0f,
    val restorationStatusLabel: String? = null,
    // PH Studio 1.6: Optics, Lens Profiles & Guided Geometry state
    val opticalMetadata: OpticalMetadataSummary? = null,
    val lensProfileMatch: LensProfileMatchResult? = null,
    val availableLensProfiles: List<LensProfile> = emptyList(),
    val isDefringeEyedropperActive: Boolean = false,
    val isOpticsBusy: Boolean = false,
    val isGuidedGeometryActive: Boolean = false,
    // PH Studio 1.7: HDR, Ultra HDR, Wide-Gamut & Soft Proofing state
    val hdrMetadata: com.example.domain.model.HdrImageMetadata? = null,
    val hdrDisplayReport: com.example.hdr.HdrDisplayReport? = null,
    val hdrHistogram: com.example.hdr.HdrHistogramData? = null,
    val softProofingStats: com.example.hdr.SoftProofingStats? = null,
    val isHdrActive: Boolean = false,
    val hapticFeedbackEnabled: Boolean = true,
    val exportState: ExportUiState = ExportUiState(),
    val toastMessage: String? = null
)

@OptIn(ExperimentalCoroutinesApi::class)
class EditorViewModel(
    private val projectId: String,
    private val container: AppContainer
) : ViewModel() {

    private enum class PendingExportTarget { GALLERY, SHARE, CUSTOM_URI }

    private val _uiState = MutableStateFlow(EditorUiState())
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    val copiedAdjustments: StateFlow<AdjustmentSettings?> = container.copiedAdjustments

    private var fastSourceBitmap: Bitmap? = null
    private var highResSourceBitmap: Bitmap? = null
    private var presetSourceBitmap: Bitmap? = null

    // Separate RAW sensor & developed float preview caches so Light/Color/HSL/LUT edits never re-demosaic
    private var cachedRawFrame: com.example.raw.RawDecodedFrame? = null
    private var cachedRawPreviewMaxEdge: Int = 1440
    private var hdrPreviewMaxEdge: Int = 1080
    private var cachedDevelopedFastKey: com.example.raw.RawDevelopmentSettings? = null
    private var cachedDevelopedFastFloat: com.example.raw.FloatRgbBuffer? = null
    private var cachedDevelopedHqKey: com.example.raw.RawDevelopmentSettings? = null
    private var cachedDevelopedHqFloat: com.example.raw.FloatRgbBuffer? = null

    // PH Studio 1.7: Cached scene-linear HDR buffers (fast + HQ) so HDR edits never re-decode GainMap/file
    private var cachedHdrHqLinear: com.example.hdr.HdrImageBuffer? = null
    private var cachedHdrFastLinear: com.example.hdr.HdrImageBuffer? = null
    private var cachedHdrRawFastKey: com.example.raw.RawDevelopmentSettings? = null
    private var cachedHdrRawHqKey: com.example.raw.RawDevelopmentSettings? = null
    private var cachedHdrRawHqLinear: com.example.hdr.HdrImageBuffer? = null
    private var cachedHdrRawFastLinear: com.example.hdr.HdrImageBuffer? = null

    private var renderJob: Job? = null
    private val renderMutex = Mutex()
    private var aiMaskJob: Job? = null
    private var restorationJob: Job? = null
    private var thumbPersistJob: Job? = null
    private var exportJob: Job? = null
    private var presetThumbJob: Job? = null
    private var lutThumbJob: Job? = null
    private val presetThumbDispatcher = Dispatchers.Default.limitedParallelism(2)
    private val thumbCache = LinkedHashMap<String, Bitmap>(64, 0.75f, true)
    private val lutThumbCache = LinkedHashMap<String, Bitmap>(48, 0.75f, true)

    private var pendingExportTarget: PendingExportTarget? = null
    private var pendingExportSettings: ExportSettings? = null
    private var pendingShareCallback: ((ExportResult) -> Unit)? = null
    private var pendingCustomUri: Uri? = null

    init {
        observePresetsAndVersions()
        loadProject()
    }

    private fun observePresetsAndVersions() {
        viewModelScope.launch {
            container.presetRepository.allPresets.collect { list ->
                _uiState.update { it.copy(presets = list) }
            }
        }
        viewModelScope.launch {
            container.lutRepository.allLuts.collect { list ->
                _uiState.update { it.copy(luts = list) }
            }
        }
        viewModelScope.launch {
            container.lensProfileRepository.allProfiles.collect { list ->
                _uiState.update { it.copy(availableLensProfiles = list) }
            }
        }
        viewModelScope.launch {
            container.projectRepository.observeVersions(projectId).collect { list ->
                _uiState.update { it.copy(versions = list) }
            }
        }
        viewModelScope.launch {
            container.preferencesRepository.preferences.collect { prefs ->
                val prevGpu = _uiState.value.gpuAccelerationEnabled
                _uiState.update {
                    it.copy(
                        hapticFeedbackEnabled = prefs.hapticFeedbackEnabled,
                        gpuAccelerationEnabled = prefs.gpuAccelerationEnabled,
                        defaultLutInterpolation = prefs.defaultLutInterpolation
                    )
                }
                if (prevGpu != prefs.gpuAccelerationEnabled && highResSourceBitmap != null) {
                    triggerRender(_uiState.value.adjustments, interactive = false)
                }
            }
        }
    }

    private fun loadProject() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            try {
                val project = container.projectRepository.getProject(projectId)
                if (project == null) {
                    _uiState.update {
                        it.copy(isLoading = false, errorMessage = "Projeto não encontrado.")
                    }
                    return@launch
                }

                val prefs = container.preferencesRepository.preferences.first()
                val uri = Uri.parse(project.original.uriString)
                cachedRawPreviewMaxEdge = prefs.previewQuality.maxLongEdgePx
                hdrPreviewMaxEdge = com.example.hdr.HdrMemoryEstimator.computeAdaptivePreviewEdge(
                    project.original.width, project.original.height, minOf(1440, prefs.previewQuality.maxLongEdgePx)
                )

                val restoredHistory = if (project.editHistory.entries.isNotEmpty()) {
                    project.editHistory
                } else {
                    EditHistory(
                        entries = listOf(EditHistoryEntry("Estado inicial", adjustments = project.adjustments)),
                        currentIndex = 0
                    )
                }

                val initialMissingLut = resolveMissingLutId(project.adjustments)

                if (project.original.isRaw) {
                    // Optional temporary embedded preview strictly while decoding real sensor data
                    val tempEmbedded = withContext(Dispatchers.IO) {
                        com.example.raw.RawImageDecoder.extractEmbeddedThumbnailBitmapOnly(
                            container.appContext,
                            uri,
                            maxLongEdge = 1080
                        )
                    }
                    if (tempEmbedded != null) {
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                project = project,
                                isRawProject = true,
                                rawMetadata = project.original.rawMetadata,
                                isShowingTemporaryEmbeddedPreview = true,
                                originalBitmap = tempEmbedded,
                                processedBitmap = tempEmbedded,
                                adjustments = project.adjustments,
                                history = restoredHistory,
                                selectedTool = EditorToolCategory.RAW,
                                missingLutId = initialMissingLut
                            )
                        }
                    }

                    val rawFrameResult = withContext(Dispatchers.IO) {
                        runCatching {
                            com.example.raw.RawImageDecoder.decodeFromUri(container.appContext, uri)
                        }
                    }
                    val rawFrame = rawFrameResult.getOrNull()
                    if (rawFrame == null) {
                        val err = rawFrameResult.exceptionOrNull()?.localizedMessage
                            ?: "Não foi possível decodificar o arquivo RAW/DNG original."
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                isShowingTemporaryEmbeddedPreview = false,
                                errorMessage = err
                            )
                        }
                        return@launch
                    }

                    cachedRawFrame = rawFrame
                    val neutralRawSettings = com.example.raw.RawDevelopmentSettings.fromMetadataDefaults(rawFrame.metadata)
                    val baselineFloat = com.example.raw.RawProcessingEngine.develop(
                        frame = rawFrame,
                        settings = neutralRawSettings,
                        maxLongEdge = prefs.previewQuality.maxLongEdgePx
                    )
                    val baselineBmp = withContext(Dispatchers.Default) { baselineFloat.toDisplayBitmap8Bit() }
                    val fastBaseline = withContext(Dispatchers.Default) { scaleDownForMaxEdge(baselineBmp, 640) }
                    val thumbSrc = withContext(Dispatchers.Default) { scaleDownForMaxEdge(fastBaseline, 136) }

                    highResSourceBitmap = baselineBmp
                    fastSourceBitmap = fastBaseline
                    presetSourceBitmap = thumbSrc

                    val optMeta = withContext(Dispatchers.IO) {
                        OpticalMetadataAnalyzer.analyzePhoto(
                            context = container.appContext,
                            uri = uri,
                            mimeType = project.original.mimeType,
                            width = rawFrame.metadata.effectiveWidth.takeIf { it > 0 } ?: baselineBmp.width,
                            height = rawFrame.metadata.effectiveHeight.takeIf { it > 0 } ?: baselineBmp.height,
                            rawMetadata = rawFrame.metadata
                        )
                    }
                    val optMatch = withContext(Dispatchers.Default) {
                        container.lensProfileRepository.matchForMetadata(optMeta)
                    }
                    val initialAdjustments = if (project.adjustments.optical.correctionStatus == OpticalCorrectionStatus.NOT_ANALYZED) {
                        project.adjustments.copy(
                            optical = project.adjustments.optical.copy(
                                correctionStatus = optMatch.recommendedStatus
                            )
                        )
                    } else {
                        project.adjustments
                    }

                    val displayReport = com.example.hdr.HdrDisplayCapabilities.query(
                        context = container.appContext,
                        isHdrEditingActive = !initialAdjustments.hdr.isNeutral(),
                        previewMode = initialAdjustments.hdr.previewMode
                    )

                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            project = project,
                            isRawProject = true,
                            rawMetadata = rawFrame.metadata,
                            isShowingTemporaryEmbeddedPreview = false,
                            adjustments = initialAdjustments,
                            originalBitmap = baselineBmp,
                            gpuAccelerationEnabled = prefs.gpuAccelerationEnabled,
                            isGpuPreviewActive = false,
                            history = restoredHistory,
                            selectedTool = EditorToolCategory.RAW,
                            missingLutId = initialMissingLut,
                            selectedMaskId = initialAdjustments.masks.layers.firstOrNull()?.id,
                            opticalMetadata = optMeta,
                            lensProfileMatch = optMatch,
                            hdrMetadata = project.original.hdrMetadata,
                            hdrDisplayReport = displayReport,
                            isHdrActive = !initialAdjustments.hdr.isNeutral()
                        )
                    }

                    triggerRender(initialAdjustments, interactive = false)
                    return@launch
                }

                // PH Studio 1.7: Check for persisted merged HDR asset or Ultra HDR JPEG source
                val persistedHdrAssetId = project.adjustments.hdr.hdrAssetId
                var loadedHdrMeta = project.original.hdrMetadata
                if (!persistedHdrAssetId.isNullOrBlank() && container.hdrAssetStore.hasAsset(persistedHdrAssetId)) {
                    val loadedLinear = withContext(Dispatchers.IO) {
                        container.hdrAssetStore.loadFloatHdrAsset(persistedHdrAssetId, hdrPreviewMaxEdge)
                    }
                    if (loadedLinear != null) {
                        cachedHdrHqLinear = loadedLinear
                        cachedHdrFastLinear = downsampleHdrBuffer(loadedLinear, 640)
                    }
                } else {
                    // Inspect for genuine Ultra HDR JPEG gain map
                    val ultraDecoded = withContext(Dispatchers.IO) {
                        runCatching {
                            val bytes = ImageDecoderUtil.openStream(container.appContext, uri)?.use { ImageDecoderUtil.readBounded(it, 32 * 1024 * 1024) }
                            if (bytes != null && bytes.size <= 32 * 1024 * 1024) {
                                val meta = com.example.hdr.UltraHdrCodec.inspectJpegBytes(bytes)
                                if (meta.isUltraHdr && meta.hasGainMap) {
                                    com.example.hdr.UltraHdrCodec.decodeUltraHdrJpeg(
                                        jpegBytes = bytes,
                                        maxLongEdge = hdrPreviewMaxEdge
                                    )
                                } else {
                                    if (loadedHdrMeta == null) loadedHdrMeta = meta
                                    null
                                }
                            } else null
                        }.getOrNull()
                    }
                    if (ultraDecoded != null) {
                        loadedHdrMeta = ultraDecoded.metadata
                        val sdrLin = withContext(Dispatchers.Default) {
                            com.example.hdr.HdrImageBuffer.fromSdrBitmapLinear(
                                ultraDecoded.sdrBitmap,
                                sourceSpace = ultraDecoded.metadata.detectedColorSpace
                            )
                        }
                        val hdrLin = withContext(Dispatchers.Default) {
                            com.example.hdr.GainMapProcessor.reconstructHdr(sdrLin, ultraDecoded.gainMap)
                        }
                        cachedHdrHqLinear = hdrLin
                        cachedHdrFastLinear = withContext(Dispatchers.Default) { downsampleHdrBuffer(hdrLin, 640) }
                        ultraDecoded.sdrBitmap.recycle()
                    }
                }

                val highRes = withContext(Dispatchers.IO) {
                    ImageDecoderUtil.decodeBitmap(container.appContext, uri, prefs.previewQuality.maxLongEdgePx)
                }
                if (highRes == null) {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = "Não foi possível carregar a imagem original. Verifique se o arquivo ainda existe."
                        )
                    }
                    return@launch
                }

                val fast = withContext(Dispatchers.Default) {
                    scaleDownForMaxEdge(highRes, 640)
                }
                val thumbSrc = withContext(Dispatchers.Default) {
                    scaleDownForMaxEdge(fast, 136)
                }

                highResSourceBitmap = highRes
                fastSourceBitmap = fast
                presetSourceBitmap = thumbSrc

                val optMeta = withContext(Dispatchers.IO) {
                    OpticalMetadataAnalyzer.analyzePhoto(
                        context = container.appContext,
                        uri = uri,
                        mimeType = project.original.mimeType,
                        width = project.original.width.takeIf { it > 0 } ?: highRes.width,
                        height = project.original.height.takeIf { it > 0 } ?: highRes.height,
                        rawMetadata = null
                    )
                }
                val optMatch = withContext(Dispatchers.Default) {
                    container.lensProfileRepository.matchForMetadata(optMeta)
                }
                val initialAdjustments = if (project.adjustments.optical.correctionStatus == OpticalCorrectionStatus.NOT_ANALYZED) {
                    project.adjustments.copy(
                        optical = project.adjustments.optical.copy(
                            correctionStatus = optMatch.recommendedStatus
                        )
                    )
                } else {
                    project.adjustments
                }

                val displayReport = com.example.hdr.HdrDisplayCapabilities.query(
                    context = container.appContext,
                    isHdrEditingActive = !initialAdjustments.hdr.isNeutral(),
                    previewMode = initialAdjustments.hdr.previewMode
                )

                _uiState.update {
                    it.copy(
                        isLoading = false,
                        project = project,
                        isRawProject = false,
                        rawMetadata = null,
                        adjustments = initialAdjustments,
                        originalBitmap = highRes,
                        gpuAccelerationEnabled = prefs.gpuAccelerationEnabled,
                        history = restoredHistory,
                        missingLutId = initialMissingLut,
                        selectedMaskId = initialAdjustments.masks.layers.firstOrNull()?.id,
                        opticalMetadata = optMeta,
                        lensProfileMatch = optMatch,
                        hdrMetadata = loadedHdrMeta,
                        hdrDisplayReport = displayReport,
                        isHdrActive = !initialAdjustments.hdr.isNeutral()
                    )
                }

                triggerRender(initialAdjustments, interactive = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: OutOfMemoryError) {
                _uiState.update { it.copy(isLoading = false, errorMessage = "Memória insuficiente para abrir a foto. Reduza a qualidade da prévia nas configurações.") }
            } catch (failure: Exception) {
                _uiState.update { it.copy(isLoading = false, errorMessage = failure.localizedMessage ?: "Não foi possível abrir o projeto.") }
            }
        }
    }

    private fun resolveMissingLutId(settings: AdjustmentSettings): String? {
        if (settings.lut.isNeutral()) return null
        val id = settings.lut.lutId ?: return null
        return if (container.lutEngine.isLutResolvable(id)) null else id
    }

    fun selectTool(tool: EditorToolCategory) {
        _uiState.update {
            it.copy(
                selectedTool = tool,
                isEyedropperActive = if (tool != EditorToolCategory.COLOR) false else it.isEyedropperActive,
                isRawEyedropperActive = if (tool != EditorToolCategory.RAW) false else it.isRawEyedropperActive,
                isAiObjectSelectActive = if (tool != EditorToolCategory.MASKS) false else it.isAiObjectSelectActive,
                isRefinementBrushActive = if (tool != EditorToolCategory.MASKS) false else it.isRefinementBrushActive,
                restorationIsPickingSource = if (tool != EditorToolCategory.RESTORATION) false else it.restorationIsPickingSource,
                isDefringeEyedropperActive = if (tool != EditorToolCategory.OPTICS) false else it.isDefringeEyedropperActive,
                isGuidedGeometryActive = if (tool != EditorToolCategory.GEOMETRY) false else it.isGuidedGeometryActive
            )
        }
        // Re-render when entering/leaving Crop (crop shows full uncropped canvas with crop handles)
        // or Masks (mask overlay toggle)
        triggerRender(_uiState.value.adjustments, interactive = false)
    }

    fun updateAdjustmentsInteractive(transform: (AdjustmentSettings) -> AdjustmentSettings) {
        val next = transform(_uiState.value.adjustments)
        _uiState.update { it.copy(adjustments = next) }
        triggerRender(next, interactive = true)
    }

    fun commitAdjustment(label: String, transform: ((AdjustmentSettings) -> AdjustmentSettings)? = null) {
        val next = if (transform != null) transform(_uiState.value.adjustments) else _uiState.value.adjustments
        pushHistory(label, next)
        triggerRender(next, interactive = false)
        persistStateAndScheduleThumbnail(next, _uiState.value.history)
    }

    private fun pushHistory(label: String, settings: AdjustmentSettings) {
        _uiState.update { state ->
            val currentList = state.history.entries.take(state.history.currentIndex + 1)
            if (currentList.lastOrNull()?.adjustments == settings) {
                return@update state.copy(adjustments = settings)
            }
            val updated = (currentList + EditHistoryEntry(label = label, adjustments = settings)).takeLast(35)
            state.copy(
                adjustments = settings,
                history = EditHistory(entries = updated, currentIndex = updated.lastIndex)
            )
        }
    }

    fun undo() {
        val hist = _uiState.value.history
        if (!hist.canUndo) return
        val newIdx = hist.currentIndex - 1
        val target = hist.entries[newIdx].adjustments
        val nextHistory = hist.copy(currentIndex = newIdx)
        _uiState.update {
            it.copy(
                adjustments = target,
                history = nextHistory
            )
        }
        triggerRender(target, interactive = false)
        persistStateAndScheduleThumbnail(target, nextHistory)
    }

    fun redo() {
        val hist = _uiState.value.history
        if (!hist.canRedo) return
        val newIdx = hist.currentIndex + 1
        val target = hist.entries[newIdx].adjustments
        val nextHistory = hist.copy(currentIndex = newIdx)
        _uiState.update {
            it.copy(
                adjustments = target,
                history = nextHistory
            )
        }
        triggerRender(target, interactive = false)
        persistStateAndScheduleThumbnail(target, nextHistory)
    }

    fun jumpToHistory(index: Int) {
        val hist = _uiState.value.history
        if (index !in hist.entries.indices) return
        val target = hist.entries[index].adjustments
        val nextHistory = hist.copy(currentIndex = index)
        _uiState.update {
            it.copy(
                adjustments = target,
                history = nextHistory
            )
        }
        triggerRender(target, interactive = false)
        persistStateAndScheduleThumbnail(target, nextHistory)
    }

    fun resetAll() {
        val rawMeta = _uiState.value.rawMetadata
        val neutral = if (_uiState.value.isRawProject && rawMeta != null) {
            AdjustmentSettings(
                rawDevelopment = com.example.raw.RawDevelopmentSettings.fromMetadataDefaults(rawMeta)
            )
        } else {
            AdjustmentSettings()
        }
        _uiState.update { it.copy(basePresetAdjustments = null, selectedMaskId = null) }
        pushHistory("Restaurar original", neutral)
        triggerRender(neutral, interactive = false)
        persistStateAndScheduleThumbnail(neutral, _uiState.value.history)
    }

    fun resetRawDevelopment() {
        val rawMeta = _uiState.value.rawMetadata
        val defaults = if (rawMeta != null) {
            com.example.raw.RawDevelopmentSettings.fromMetadataDefaults(rawMeta)
        } else {
            com.example.raw.RawDevelopmentSettings()
        }
        commitAdjustment("Restaurar revelação RAW") { it.copy(rawDevelopment = defaults) }
    }

    fun resetHdrSettings() {
        val existingAssetId = _uiState.value.adjustments.hdr.hdrAssetId
        val nextHdr = if (!existingAssetId.isNullOrBlank()) {
            com.example.domain.model.HdrDevelopmentSettings(
                enabled = true,
                mode = com.example.domain.model.HdrProcessingMode.HDR,
                hdrAssetId = existingAssetId
            )
        } else {
            com.example.domain.model.HdrDevelopmentSettings()
        }
        commitAdjustment("Restaurar ajustes HDR") { it.copy(hdr = nextHdr) }
    }

    fun toggleQuickSdrPreview() {
        val cur = _uiState.value.adjustments.hdr
        val nextMode = if (cur.previewMode == com.example.domain.model.HdrPreviewMode.SDR_TONE_MAPPED) {
            com.example.domain.model.HdrPreviewMode.HDR_ACTIVE
        } else {
            com.example.domain.model.HdrPreviewMode.SDR_TONE_MAPPED
        }
        commitAdjustment("Alternar prévia ${nextMode.labelPt}") {
            it.copy(hdr = it.hdr.copy(previewMode = nextMode))
        }
    }

    fun applyAutoTone() {
        val src = fastSourceBitmap ?: return
        viewModelScope.launch(Dispatchers.Default) {
            val autoLight = ColorMath.analyzeAutoTone(src)
            withContext(Dispatchers.Main) {
                commitAdjustment("Ajuste Tonal Auto") { it.copy(light = autoLight) }
                postToast("Ajuste tonal automático aplicado.")
            }
        }
    }

    fun applyAutoWhiteBalance() {
        val src = fastSourceBitmap ?: return
        viewModelScope.launch(Dispatchers.Default) {
            val (temp, tint) = ColorMath.analyzeAutoWhiteBalance(src)
            withContext(Dispatchers.Main) {
                commitAdjustment("Balanço de Branco Auto") {
                    it.copy(color = it.color.copy(temperature = temp, tint = tint))
                }
                postToast("Balanço de branco automático aplicado.")
            }
        }
    }

    fun applyFullAutoEnhance() {
        val src = fastSourceBitmap ?: return
        viewModelScope.launch(Dispatchers.Default) {
            val autoLight = ColorMath.analyzeAutoTone(src)
            val (temp, tint) = ColorMath.analyzeAutoWhiteBalance(src)
            withContext(Dispatchers.Main) {
                commitAdjustment("Melhoria Automática") { current ->
                    current.copy(
                        light = autoLight,
                        color = current.color.copy(
                            temperature = temp,
                            tint = tint,
                            vibrance = 14f
                        ),
                        effects = current.effects.copy(clarity = 10f),
                        detail = current.detail.copy(sharpening = 18f)
                    )
                }
                postToast("Melhoria automática concluída.")
            }
        }
    }

    fun toggleEyedropper() {
        _uiState.update { it.copy(isEyedropperActive = !it.isEyedropperActive, isRawEyedropperActive = false) }
    }

    fun toggleRawEyedropper() {
        _uiState.update { it.copy(isRawEyedropperActive = !it.isRawEyedropperActive, isEyedropperActive = false) }
    }

    fun sampleRawWhiteBalanceAt(normalizedX: Float, normalizedY: Float) {
        val frame = cachedRawFrame ?: return
        viewModelScope.launch(Dispatchers.Default) {
            val multipliers = com.example.raw.RawProcessingEngine.sampleRawWhiteBalanceMultipliers(
                frame = frame,
                normalizedX = normalizedX,
                normalizedY = normalizedY
            )
            val meta = frame.metadata
            val (kelvin, tint) = com.example.raw.RawColorScience.estimateKelvinAndTintFromNeutral(
                asShotNeutral = listOf(
                    1f / multipliers[0].coerceAtLeast(1e-4f),
                    1f / multipliers[1].coerceAtLeast(1e-4f),
                    1f / multipliers[2].coerceAtLeast(1e-4f)
                ),
                colorMatrix1 = meta.colorMatrix1,
                colorMatrix2 = meta.colorMatrix2,
                illum1 = meta.calibrationIlluminant1,
                illum2 = meta.calibrationIlluminant2
            )
            withContext(Dispatchers.Main) {
                _uiState.update { it.copy(isRawEyedropperActive = false) }
                commitAdjustment("Conta-gotas WB RAW") { adj ->
                    adj.copy(
                        rawDevelopment = adj.rawDevelopment.copy(
                            whiteBalanceMode = com.example.raw.RawWhiteBalanceMode.CUSTOM,
                            kelvin = kelvin,
                            tint = tint,
                            customWbR = multipliers[0],
                            customWbG = multipliers[1],
                            customWbB = multipliers[2]
                        )
                    )
                }
                postToast("Balanço de branco RAW ajustado (~$kelvin K).")
            }
        }
    }

    fun sampleWhiteBalanceAt(normalizedX: Float, normalizedY: Float) {
        val bmp = highResSourceBitmap ?: return
        val px = (normalizedX.coerceIn(0f, 1f) * (bmp.width - 1)).toInt()
        val py = (normalizedY.coerceIn(0f, 1f) * (bmp.height - 1)).toInt()
        // Sample 5x5 average around tap point for stable neutral pick
        var sumR = 0f
        var sumG = 0f
        var sumB = 0f
        var count = 0
        for (dy in -2..2) {
            for (dx in -2..2) {
                val sx = (px + dx).coerceIn(0, bmp.width - 1)
                val sy = (py + dy).coerceIn(0, bmp.height - 1)
                val c = bmp.getPixel(sx, sy)
                sumR += ((c shr 16) and 0xFF) / 255f
                sumG += ((c shr 8) and 0xFF) / 255f
                sumB += (c and 0xFF) / 255f
                count++
            }
        }
        val (temp, tint) = ColorMath.computeNeutralizingWb(sumR / count, sumG / count, sumB / count, 0.9f)
        _uiState.update { it.copy(isEyedropperActive = false) }
        commitAdjustment("Conta-gotas WB") {
            it.copy(color = it.color.copy(temperature = temp, tint = tint))
        }
        postToast("Ponto neutro aplicado ao balanço de branco.")
    }

    fun applyPreset(preset: Preset) {
        val state = _uiState.value
        val current = state.adjustments
        var base = current.applySelectedCategories(preset.adjustments, preset.includedCategories)
            .copy(
                appliedPresetId = preset.id,
                presetIntensity = 100f
            )

        // When applying an XMP preset with absolute Kelvin Temperature to a RAW photo,
        // route directly to RAW development WB and zero relative color temperature/tint to avoid double correction!
        val xmpKelvin = preset.adjustments.xmpRawKelvin
        if (state.isRawProject && xmpKelvin != null && SyncCategory.COLOR in preset.includedCategories) {
            val xmpTint = preset.adjustments.xmpRawTint ?: base.rawDevelopment.tint
            base = base.copy(
                rawDevelopment = base.rawDevelopment.copy(
                    whiteBalanceMode = com.example.raw.RawWhiteBalanceMode.CUSTOM,
                    kelvin = xmpKelvin,
                    tint = xmpTint,
                    customWbR = null,
                    customWbG = null,
                    customWbB = null
                ),
                color = base.color.copy(temperature = 0f, tint = 0f)
            )
        }

        _uiState.update { it.copy(basePresetAdjustments = preset.adjustments) }
        pushHistory("Predefinição: ${preset.name}", base)
        triggerRender(base, interactive = false)
        persistStateAndScheduleThumbnail(base, _uiState.value.history)
    }

    fun updatePresetIntensityInteractive(intensityPercent: Float) {
        val basePreset = _uiState.value.basePresetAdjustments ?: run {
            val activeId = _uiState.value.adjustments.appliedPresetId
            _uiState.value.presets.find { it.id == activeId }?.adjustments
        } ?: return

        val scaled = basePreset.scaledForPreset(intensityPercent)
        val current = _uiState.value.adjustments
        val merged = current.copy(
            light = scaled.light,
            color = scaled.color,
            curves = scaled.curves,
            hsl = scaled.hsl,
            colorGrading = scaled.colorGrading,
            lut = if (basePreset.lut.lutId != null) scaled.lut else current.lut,
            effects = scaled.effects,
            detail = scaled.detail,
            presetIntensity = intensityPercent
        )
        _uiState.update { it.copy(adjustments = merged, basePresetAdjustments = basePreset) }
        triggerRender(merged, interactive = true)
    }

    fun applyLut(descriptor: LutDescriptor) {
        val currentLut = _uiState.value.adjustments.lut
        val nextLut = LutSettings(
            lutId = descriptor.id,
            intensity = if (currentLut.lutId == descriptor.id && currentLut.intensity > 0f) currentLut.intensity else 100f,
            interpolation = _uiState.value.defaultLutInterpolation,
            inputColorProfile = descriptor.inputColorProfile
        )
        commitAdjustment("LUT: ${descriptor.name}") { it.copy(lut = nextLut) }
        if (!descriptor.inputColorProfile.isSupportedForProcessing) {
            postToast("Aviso: este LUT foi marcado para curva ${descriptor.inputColorProfile.shortLabel} (não suportada).")
        }
    }

    fun clearLut() {
        if (_uiState.value.adjustments.lut.lutId == null) return
        commitAdjustment("Remover LUT") { it.copy(lut = LutSettings()) }
    }

    fun updateLutIntensityInteractive(intensityPercent: Float) {
        val clamped = intensityPercent.coerceIn(0f, 100f)
        updateAdjustmentsInteractive { it.copy(lut = it.lut.copy(intensity = clamped)) }
    }

    fun setLutInterpolation(mode: LutInterpolationMode) {
        commitAdjustment("Interpolação LUT: ${mode.labelPt}") {
            it.copy(lut = it.lut.copy(interpolation = mode))
        }
    }

    fun setLutInputColorProfile(profile: ColorProfile) {
        commitAdjustment("Perfil Entrada LUT: ${profile.shortLabel}") {
            it.copy(lut = it.lut.copy(inputColorProfile = profile))
        }
    }

    fun setLutOutputColorProfile(profile: ColorProfile?) {
        val label = profile?.shortLabel ?: "Mesmo da entrada"
        commitAdjustment("Perfil Saída LUT: $label") {
            it.copy(lut = it.lut.copy(outputColorProfile = profile))
        }
    }

    fun relinkMissingLut(uri: Uri, displayName: String) {
        val missingId = _uiState.value.missingLutId ?: return
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                container.appContext.contentResolver.openInputStream(uri)?.use { stream ->
                    container.lutRepository.relinkImportedLut(missingId, stream, displayName)
                } ?: Result.failure(IllegalStateException("Não foi possível abrir o arquivo .cube."))
            }
            res.onSuccess { desc ->
                _uiState.update { it.copy(missingLutId = null) }
                triggerRender(_uiState.value.adjustments, interactive = false)
                postToast("LUT \"${desc.name}\" revinculado com sucesso.")
            }.onFailure { err ->
                postToast(err.localizedMessage ?: "Falha ao revincular o arquivo .cube.")
            }
        }
    }

    fun requestLutThumbnails(luts: List<LutDescriptor>) {
        val src = presetSourceBitmap ?: return
        val missing = luts.filter { !lutThumbCache.containsKey(it.id) }.take(12)
        if (missing.isEmpty()) return

        lutThumbJob?.cancel()
        lutThumbJob = viewModelScope.launch(presetThumbDispatcher) {
            val newlyRendered = mutableMapOf<String, Bitmap>()
            for (lut in missing) {
                if (lutThumbCache.containsKey(lut.id)) continue
                val previewSettings = AdjustmentSettings(
                    lut = LutSettings(
                        lutId = lut.id,
                        intensity = 100f,
                        interpolation = LutInterpolationMode.TRILINEAR,
                        inputColorProfile = lut.inputColorProfile
                    )
                )
                val rendered = container.engine.processBitmap(
                    source = src,
                    settings = previewSettings,
                    applyCropAndGeometry = false
                )
                newlyRendered[lut.id] = rendered
            }
            if (newlyRendered.isNotEmpty()) {
                withContext(Dispatchers.Main) {
                    lutThumbCache.putAll(newlyRendered)
                    while (lutThumbCache.size > 48) {
                        val oldestKey = lutThumbCache.keys.firstOrNull() ?: break
                        lutThumbCache.remove(oldestKey)
                    }
                    _uiState.update { it.copy(lutThumbnails = lutThumbCache.toMap()) }
                }
            }
        }
    }

    fun requestPresetThumbnails(presets: List<Preset>) {
        val src = presetSourceBitmap ?: return
        val missing = presets.filter { !thumbCache.containsKey(it.id) }.take(12)
        if (missing.isEmpty()) return

        presetThumbJob?.cancel()
        presetThumbJob = viewModelScope.launch(presetThumbDispatcher) {
            val newlyRendered = mutableMapOf<String, Bitmap>()
            for (preset in missing) {
                if (thumbCache.containsKey(preset.id)) continue
                val rendered = container.engine.processBitmap(
                    source = src,
                    settings = preset.adjustments,
                    applyCropAndGeometry = false
                )
                newlyRendered[preset.id] = rendered
            }
            if (newlyRendered.isNotEmpty()) {
                withContext(Dispatchers.Main) {
                    thumbCache.putAll(newlyRendered)
                    while (thumbCache.size > 64) {
                        val oldestKey = thumbCache.keys.firstOrNull() ?: break
                        thumbCache.remove(oldestKey)
                    }
                    _uiState.update { it.copy(presetThumbnails = thumbCache.toMap()) }
                }
            }
        }
    }

    fun saveCustomPreset(name: String, description: String, categoryName: String?, categories: Set<SyncCategory>) {
        if (name.isBlank()) return
        viewModelScope.launch {
            container.presetRepository.createCustomPreset(
                name = name,
                description = description,
                customCategoryName = categoryName,
                adjustments = _uiState.value.adjustments,
                includedCategories = categories
            )
            postToast("Predefinição \"$name\" salva.")
        }
    }

    fun setAspectRatioPreset(preset: AspectRatioPreset) {
        val bmp = highResSourceBitmap ?: return
        val imgAspect = bmp.width.toFloat() / bmp.height.toFloat().coerceAtLeast(1f)
        val targetRatio = preset.ratio
        if (targetRatio == null) {
            commitAdjustment("Proporção ${preset.labelPt}") {
                it.copy(
                    crop = it.crop.copy(
                        left = 0f,
                        top = 0f,
                        right = 1f,
                        bottom = 1f,
                        aspectRatioPreset = preset
                    )
                )
            }
            return
        }
        val (cropW, cropH) = if (targetRatio > imgAspect) {
            1f to (imgAspect / targetRatio).coerceIn(0.1f, 1f)
        } else {
            (targetRatio / imgAspect).coerceIn(0.1f, 1f) to 1f
        }
        val left = (1f - cropW) * 0.5f
        val top = (1f - cropH) * 0.5f
        commitAdjustment("Proporção ${preset.labelPt}") {
            it.copy(
                crop = it.crop.copy(
                    left = left,
                    top = top,
                    right = left + cropW,
                    bottom = top + cropH,
                    aspectRatioPreset = preset
                )
            )
        }
    }

    fun addMask(type: MaskType) {
        val count = _uiState.value.adjustments.masks.layers.size + 1
        val label = "${type.displayLabelPt} $count"
        val layer = MaskLayer(id = UUID.randomUUID().toString(), name = label, type = type)
        _uiState.update {
            it.copy(
                selectedMaskId = layer.id,
                showMaskOverlay = true,
                isAiObjectSelectActive = false,
                isRefinementBrushActive = false
            )
        }
        commitAdjustment("Nova máscara: $label") { adj ->
            adj.copy(masks = adj.masks.copy(layers = adj.masks.layers + layer))
        }
    }

    fun createAiMask(type: MaskType) {
        val src = highResSourceBitmap ?: _uiState.value.originalBitmap ?: return
        aiMaskJob?.cancel()
        val progressLabel = when (type) {
            MaskType.AI_SUBJECT -> "Detectando assunto principal (IA)..."
            MaskType.AI_PERSON -> "Detectando pessoa / retrato (IA Offline)..."
            MaskType.AI_BACKGROUND -> "Segmentando fundo automaticamente..."
            MaskType.AI_SKY -> "Analisando céu com exclusão de assunto..."
            else -> "Processando máscara inteligente..."
        }
        aiMaskJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isAiMaskingInProgress = true,
                    aiMaskingLabel = progressLabel,
                    isAiObjectSelectActive = false
                )
            }
            try {
                val result = when (type) {
                    MaskType.AI_SUBJECT -> container.aiSegmentationEngine.segmentSubject(src)
                    MaskType.AI_PERSON -> container.aiSegmentationEngine.segmentPerson(src)
                    MaskType.AI_BACKGROUND -> container.aiSegmentationEngine.segmentBackground(src)
                    MaskType.AI_SKY -> container.aiSegmentationEngine.segmentSky(src)
                    else -> container.aiSegmentationEngine.segmentSubject(src)
                }
                result.onSuccess { seg ->
                    val assetId = withContext(Dispatchers.IO) {
                        container.aiMaskStore.saveMask(seg.mask)
                    }
                    val count = _uiState.value.adjustments.masks.layers.size + 1
                    val label = "${type.displayLabelPt} $count"
                    val layer = MaskLayer(
                        id = UUID.randomUUID().toString(),
                        name = label,
                        type = type,
                        aiMaskAssetId = assetId,
                        aiMaskSourceLabel = seg.sourceLabelPt,
                        aiMaskCoveragePercent = seg.coveragePercent
                    )
                    _uiState.update {
                        it.copy(
                            isAiMaskingInProgress = false,
                            aiMaskingLabel = null,
                            selectedMaskId = layer.id,
                            showMaskOverlay = true,
                            isRefinementBrushActive = false
                        )
                    }
                    commitAdjustment("Máscara IA: $label") { adj ->
                        adj.copy(masks = adj.masks.copy(layers = adj.masks.layers + layer))
                    }
                    val toast = seg.warningMessagePt
                        ?: "$label criada (${seg.sourceLabelPt} • ${seg.coveragePercent}% da foto)."
                    postToast(toast)
                }.onFailure { err ->
                    _uiState.update { it.copy(isAiMaskingInProgress = false, aiMaskingLabel = null) }
                    postToast(err.localizedMessage ?: "Não foi possível gerar a máscara inteligente.")
                }
            } catch (_: CancellationException) {
                _uiState.update { it.copy(isAiMaskingInProgress = false, aiMaskingLabel = null) }
                postToast("Segmentação IA cancelada.")
            }
        }
    }

    fun toggleAiObjectSelectMode() {
        _uiState.update {
            it.copy(
                isAiObjectSelectActive = !it.isAiObjectSelectActive,
                isRefinementBrushActive = false
            )
        }
    }

    fun selectAiObjectAt(normalizedX: Float, normalizedY: Float) {
        val src = highResSourceBitmap ?: _uiState.value.originalBitmap ?: return
        aiMaskJob?.cancel()
        aiMaskJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isAiObjectSelectActive = false,
                    isAiMaskingInProgress = true,
                    aiMaskingLabel = "Selecionando objeto tocado..."
                )
            }
            try {
                val res = container.aiSegmentationEngine.segmentInteractiveObject(src, normalizedX, normalizedY)
                res.onSuccess { seg ->
                    val assetId = withContext(Dispatchers.IO) {
                        container.aiMaskStore.saveMask(seg.mask)
                    }
                    val count = _uiState.value.adjustments.masks.layers.size + 1
                    val label = "Objeto IA $count"
                    val layer = MaskLayer(
                        id = UUID.randomUUID().toString(),
                        name = label,
                        type = MaskType.AI_OBJECT,
                        aiMaskAssetId = assetId,
                        aiMaskSourceLabel = seg.sourceLabelPt,
                        aiMaskCoveragePercent = seg.coveragePercent
                    )
                    _uiState.update {
                        it.copy(
                            isAiMaskingInProgress = false,
                            aiMaskingLabel = null,
                            selectedMaskId = layer.id,
                            showMaskOverlay = true
                        )
                    }
                    commitAdjustment("Máscara IA: $label") { adj ->
                        adj.copy(masks = adj.masks.copy(layers = adj.masks.layers + layer))
                    }
                    postToast("$label selecionado (${seg.sourceLabelPt} • ${seg.coveragePercent}%).")
                }.onFailure { err ->
                    _uiState.update { it.copy(isAiMaskingInProgress = false, aiMaskingLabel = null) }
                    postToast(err.localizedMessage ?: "Não foi possível isolar o objeto tocado.")
                }
            } catch (_: CancellationException) {
                _uiState.update { it.copy(isAiMaskingInProgress = false, aiMaskingLabel = null) }
                postToast("Seleção de objeto cancelada.")
            }
        }
    }

    fun cancelAiMasking() {
        aiMaskJob?.cancel()
        _uiState.update { it.copy(isAiMaskingInProgress = false, aiMaskingLabel = null) }
    }

    fun selectMask(maskId: String?) {
        _uiState.update {
            it.copy(
                selectedMaskId = maskId,
                isRefinementBrushActive = false
            )
        }
        triggerRender(_uiState.value.adjustments, interactive = false)
    }

    fun toggleMaskOverlay() {
        _uiState.update { it.copy(showMaskOverlay = !it.showMaskOverlay) }
        triggerRender(_uiState.value.adjustments, interactive = false)
    }

    fun setMaskOverlayMode(mode: MaskOverlayMode) {
        _uiState.update { it.copy(maskOverlayMode = mode, showMaskOverlay = true) }
        triggerRender(_uiState.value.adjustments, interactive = false)
    }

    fun setRefinementBrushActive(active: Boolean) {
        _uiState.update {
            it.copy(
                isRefinementBrushActive = active,
                isAiObjectSelectActive = if (active) false else it.isAiObjectSelectActive,
                showMaskOverlay = if (active) true else it.showMaskOverlay
            )
        }
        triggerRender(_uiState.value.adjustments, interactive = false)
    }

    fun setBrushSize(size: Float) {
        _uiState.update { it.copy(brushSize = size.coerceIn(0.02f, 0.25f)) }
    }

    fun setBrushEraser(isEraser: Boolean) {
        _uiState.update { it.copy(isBrushEraser = isEraser) }
    }

    fun addBrushStrokePoint(nx: Float, ny: Float) {
        val activeId = _uiState.value.selectedMaskId ?: return
        val state = _uiState.value
        val point = BrushPoint(
            x = nx.coerceIn(0f, 1f),
            y = ny.coerceIn(0f, 1f),
            radius = state.brushSize,
            feather = 0.55f,
            isEraser = state.isBrushEraser
        )
        updateAdjustmentsInteractive { adj ->
            adj.copy(
                masks = adj.masks.copy(
                    layers = adj.masks.layers.map { layer ->
                        if (layer.id != activeId) {
                            layer
                        } else if (layer.type == MaskType.BRUSH) {
                            layer.copy(brushPoints = (layer.brushPoints + point).takeLast(220))
                        } else if (state.isRefinementBrushActive) {
                            layer.copy(refinementBrushPoints = (layer.refinementBrushPoints + point).takeLast(220))
                        } else {
                            layer
                        }
                    }
                )
            )
        }
    }

    fun addCompositeSubMask(targetMaskId: String, operation: MaskCompositionOp, subType: MaskType) {
        if (!subType.isAiMask) {
            val comp = MaskSubComponent(
                id = UUID.randomUUID().toString(),
                name = subType.displayLabelPt,
                type = subType,
                operation = operation
            )
            commitAdjustment("Compor máscara (${operation.labelPt} ${subType.displayLabelPt})") { adj ->
                adj.copy(
                    masks = adj.masks.copy(
                        layers = adj.masks.layers.map { layer ->
                            if (layer.id == targetMaskId) {
                                layer.copy(components = layer.components + comp)
                            } else layer
                        }
                    )
                )
            }
            return
        }

        val src = highResSourceBitmap ?: _uiState.value.originalBitmap ?: return
        aiMaskJob?.cancel()
        aiMaskJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isAiMaskingInProgress = true,
                    aiMaskingLabel = "Compondo ${operation.labelPt.lowercase()}: ${subType.displayLabelPt}..."
                )
            }
            try {
                val res = when (subType) {
                    MaskType.AI_SUBJECT -> container.aiSegmentationEngine.segmentSubject(src)
                    MaskType.AI_PERSON -> container.aiSegmentationEngine.segmentPerson(src)
                    MaskType.AI_BACKGROUND -> container.aiSegmentationEngine.segmentBackground(src)
                    MaskType.AI_SKY -> container.aiSegmentationEngine.segmentSky(src)
                    else -> container.aiSegmentationEngine.segmentSubject(src)
                }
                res.onSuccess { seg ->
                    val assetId = withContext(Dispatchers.IO) {
                        container.aiMaskStore.saveMask(seg.mask)
                    }
                    val comp = MaskSubComponent(
                        id = UUID.randomUUID().toString(),
                        name = subType.displayLabelPt,
                        type = subType,
                        operation = operation,
                        aiMaskAssetId = assetId
                    )
                    _uiState.update { it.copy(isAiMaskingInProgress = false, aiMaskingLabel = null) }
                    commitAdjustment("Compor máscara (${operation.labelPt} ${subType.displayLabelPt})") { adj ->
                        adj.copy(
                            masks = adj.masks.copy(
                                layers = adj.masks.layers.map { layer ->
                                    if (layer.id == targetMaskId) {
                                        layer.copy(components = layer.components + comp)
                                    } else layer
                                }
                            )
                        )
                    }
                    postToast("${operation.labelPt}: ${subType.displayLabelPt} aplicado à máscara.")
                }.onFailure { err ->
                    _uiState.update { it.copy(isAiMaskingInProgress = false, aiMaskingLabel = null) }
                    postToast(err.localizedMessage ?: "Falha ao gerar sub-máscara IA.")
                }
            } catch (_: CancellationException) {
                _uiState.update { it.copy(isAiMaskingInProgress = false, aiMaskingLabel = null) }
            }
        }
    }

    fun removeCompositeSubMask(targetMaskId: String, componentId: String) {
        commitAdjustment("Remover sub-máscara") { adj ->
            adj.copy(
                masks = adj.masks.copy(
                    layers = adj.masks.layers.map { layer ->
                        if (layer.id == targetMaskId) {
                            layer.copy(components = layer.components.filterNot { it.id == componentId })
                        } else layer
                    }
                )
            )
        }
    }

    fun toggleCompositeSubMaskInvert(targetMaskId: String, componentId: String) {
        commitAdjustment("Inverter sub-máscara") { adj ->
            adj.copy(
                masks = adj.masks.copy(
                    layers = adj.masks.layers.map { layer ->
                        if (layer.id == targetMaskId) {
                            layer.copy(
                                components = layer.components.map { c ->
                                    if (c.id == componentId) c.copy(inverted = !c.inverted) else c
                                }
                            )
                        } else layer
                    }
                )
            )
        }
    }

    fun updateMaskLayer(maskId: String, interactive: Boolean, transform: (MaskLayer) -> MaskLayer) {
        val updater: (AdjustmentSettings) -> AdjustmentSettings = { adj ->
            adj.copy(
                masks = adj.masks.copy(
                    layers = adj.masks.layers.map { if (it.id == maskId) transform(it) else it }
                )
            )
        }
        if (interactive) updateAdjustmentsInteractive(updater) else commitAdjustment("Ajuste de máscara", updater)
    }

    fun duplicateMask(maskId: String) {
        val target = _uiState.value.adjustments.masks.layers.find { it.id == maskId } ?: return
        val copy = target.copy(id = UUID.randomUUID().toString(), name = "${target.name} (Cópia)")
        _uiState.update { it.copy(selectedMaskId = copy.id) }
        commitAdjustment("Duplicar máscara") { adj ->
            adj.copy(masks = adj.masks.copy(layers = adj.masks.layers + copy))
        }
    }

    fun deleteMask(maskId: String) {
        val remaining = _uiState.value.adjustments.masks.layers.filterNot { it.id == maskId }
        _uiState.update {
            it.copy(
                selectedMaskId = remaining.lastOrNull()?.id,
                isRefinementBrushActive = false
            )
        }
        commitAdjustment("Remover máscara") { adj ->
            adj.copy(masks = adj.masks.copy(layers = remaining))
        }
    }

    // -------------------------------------------------------------------------
    // PH Studio 1.5: Professional Object Removal, Healing, Cloning & Restoration
    // -------------------------------------------------------------------------

    fun selectRestorationTool(tool: RestorationToolType) {
        _uiState.update {
            it.copy(
                restorationTool = tool,
                restorationIsPickingSource = false,
                restorationIsLassoMode = if (tool == RestorationToolType.PATCH_REPAIR) true else false,
                restorationIsEraser = false,
                restorationDraftStrokes = emptyList(),
                restorationDraftLasso = emptyList(),
                restorationDraftAiMaskId = null
            )
        }
    }

    fun setRestorationQuality(mode: RestorationQualityMode) {
        _uiState.update { it.copy(restorationQuality = mode) }
    }

    fun setRestorationBrushSize(size: Float) {
        _uiState.update { it.copy(restorationBrushSize = size.coerceIn(0.01f, 0.25f)) }
    }

    fun setRestorationFeather(feather: Float) {
        _uiState.update { it.copy(restorationFeather = feather.coerceIn(0f, 1f)) }
    }

    fun setRestorationStrength(strength: Float) {
        _uiState.update { it.copy(restorationStrength = strength.coerceIn(0.1f, 1f)) }
    }

    fun setRestorationOpacity(opacity: Float) {
        _uiState.update { it.copy(restorationOpacity = opacity.coerceIn(0.1f, 1f)) }
    }

    fun setRestorationColorAdaptation(adapt: Float) {
        _uiState.update { it.copy(restorationColorAdaptation = adapt.coerceIn(0f, 1f)) }
    }

    fun setRestorationAutoSource(auto: Boolean) {
        _uiState.update { it.copy(restorationAutoSource = auto) }
    }

    fun toggleRestorationPickSource() {
        _uiState.update {
            it.copy(
                restorationIsPickingSource = !it.restorationIsPickingSource,
                restorationAutoSource = if (!it.restorationIsPickingSource) false else it.restorationAutoSource
            )
        }
    }

    fun setRestorationSourcePoint(nx: Float, ny: Float) {
        _uiState.update {
            it.copy(
                restorationSourceX = nx.coerceIn(0f, 1f),
                restorationSourceY = ny.coerceIn(0f, 1f),
                restorationAutoSource = false,
                restorationIsPickingSource = false
            )
        }
        postToast("Ponto de origem definido. Agora pinte sobre a área de destino.")
    }

    fun setRestorationLassoMode(enabled: Boolean) {
        _uiState.update {
            it.copy(
                restorationIsLassoMode = enabled,
                restorationIsEraser = false,
                restorationDraftLasso = if (enabled) it.restorationDraftLasso else emptyList()
            )
        }
    }

    fun setRestorationEraser(enabled: Boolean) {
        _uiState.update { it.copy(restorationIsEraser = enabled, restorationIsLassoMode = false) }
    }

    fun updateRestorationCloneTransform(transform: CloneTransformSettings) {
        _uiState.update { it.copy(restorationCloneTransform = transform) }
    }

    fun updateRestorationDamageParams(params: PhotoDamageRepairParams) {
        _uiState.update { it.copy(restorationDamageParams = params) }
    }

    fun useAiMaskForRestoration(assetId: String, label: String) {
        _uiState.update {
            val nextId = if (it.restorationDraftAiMaskId == assetId) null else assetId
            it.copy(
                restorationDraftAiMaskId = nextId,
                restorationDraftStrokes = emptyList(),
                restorationDraftLasso = emptyList()
            )
        }
        if (_uiState.value.restorationDraftAiMaskId != null) {
            postToast("Máscara \"$label\" selecionada. Toque em Aplicar para reconstruir.")
        }
    }

    fun addRestorationStrokePoint(nx: Float, ny: Float) {
        val state = _uiState.value
        val pt = RestorationStrokePoint(
            x = nx.coerceIn(0f, 1f),
            y = ny.coerceIn(0f, 1f),
            radius = state.restorationBrushSize,
            feather = state.restorationFeather,
            isEraser = state.restorationIsEraser
        )
        _uiState.update { it.copy(restorationDraftStrokes = (it.restorationDraftStrokes + pt).takeLast(320)) }
    }

    fun addRestorationLassoPoint(nx: Float, ny: Float) {
        val pt = NormalizedPoint(nx.coerceIn(0f, 1f), ny.coerceIn(0f, 1f))
        _uiState.update { it.copy(restorationDraftLasso = (it.restorationDraftLasso + pt).takeLast(240)) }
    }

    fun clearRestorationDraft() {
        _uiState.update {
            it.copy(
                restorationDraftStrokes = emptyList(),
                restorationDraftLasso = emptyList(),
                restorationDraftAiMaskId = null
            )
        }
    }

    /**
     * Single-tap immediate Spot Removal ("Remover manchas"): creates a radial spot selection
     * at `(nx, ny)` and commits it immediately with automatic nearby texture/color matching.
     */
    fun applySpotRemovalAt(nx: Float, ny: Float) {
        val state = _uiState.value
        val spot = RestorationStrokePoint(
            x = nx.coerceIn(0f, 1f),
            y = ny.coerceIn(0f, 1f),
            radius = state.restorationBrushSize,
            feather = state.restorationFeather,
            isEraser = false
        )
        val count = state.adjustments.restoration.operations.size + 1
        val op = RestorationOperation(
            id = UUID.randomUUID().toString(),
            name = "Mancha $count",
            toolType = RestorationToolType.SPOT_REMOVAL,
            qualityMode = state.restorationQuality,
            seed = 15001L + count * 37L,
            strokes = listOf(spot),
            autoSource = true,
            feather = state.restorationFeather,
            opacity = state.restorationOpacity,
            strength = state.restorationStrength,
            colorAdaptation = state.restorationColorAdaptation
        )
        executeRestorationOperation(op, replaceExistingId = null)
    }

    fun applyCurrentRestoration() {
        val state = _uiState.value
        val count = state.adjustments.restoration.operations.size + 1
        val op = RestorationOperation(
            id = UUID.randomUUID().toString(),
            name = "${state.restorationTool.shortLabelPt} $count",
            toolType = state.restorationTool,
            qualityMode = state.restorationQuality,
            seed = 15001L + count * 97L,
            strokes = state.restorationDraftStrokes,
            lassoPoints = state.restorationDraftLasso,
            sourceAiMaskAssetId = state.restorationDraftAiMaskId,
            autoSource = state.restorationAutoSource,
            sourceX = state.restorationSourceX,
            sourceY = state.restorationSourceY,
            cloneTransform = state.restorationCloneTransform,
            feather = state.restorationFeather,
            opacity = state.restorationOpacity,
            strength = state.restorationStrength,
            colorAdaptation = state.restorationColorAdaptation,
            damageRepairParams = state.restorationDamageParams
        )
        if (!op.hasValidSelection()) {
            postToast("Selecione uma área na fotografia antes de aplicar.")
            return
        }
        executeRestorationOperation(op, replaceExistingId = null)
    }

    fun retryRestorationVariant(opId: String) {
        val target = _uiState.value.adjustments.restoration.operations.find { it.id == opId } ?: return
        val nextVariant = target.copy(seed = target.seed + 131L)
        executeRestorationOperation(nextVariant, replaceExistingId = opId)
    }

    private fun executeRestorationOperation(
        operation: RestorationOperation,
        replaceExistingId: String?
    ) {
        val state = _uiState.value
        val rawFloat = if (state.isRawProject) cachedDevelopedHqFloat else null
        val srcBmp = highResSourceBitmap ?: state.originalBitmap
        if (rawFloat == null && srcBmp == null) return

        restorationJob?.cancel()
        restorationJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isRestorationProcessing = true,
                    restorationProgress = 0.04f,
                    restorationStatusLabel = "${operation.toolType.labelPt} (${operation.qualityMode.labelPt})…"
                )
            }
            try {
                val priorOps = if (replaceExistingId != null) {
                    state.adjustments.restoration.operations.takeWhile { it.id != replaceExistingId }
                } else {
                    state.adjustments.restoration.operations
                }

                val res = if (rawFloat != null) {
                    container.restorationEngine.executeAndCommitFloat(
                        source = rawFloat,
                        operation = operation,
                        priorCommittedOperations = priorOps
                    ) { p ->
                        _uiState.update { it.copy(restorationProgress = p) }
                    }
                } else {
                    container.restorationEngine.executeAndCommitBitmap(
                        sourceBitmap = srcBmp!!,
                        operation = operation,
                        priorCommittedOperations = priorOps
                    ) { p ->
                        _uiState.update { it.copy(restorationProgress = p) }
                    }
                }

                res.onSuccess { committed ->
                    _uiState.update {
                        it.copy(
                            isRestorationProcessing = false,
                            restorationProgress = 1f,
                            restorationStatusLabel = null,
                            restorationDraftStrokes = emptyList(),
                            restorationDraftLasso = emptyList(),
                            restorationDraftAiMaskId = null,
                            selectedRestorationOpId = committed.updatedOperation.id
                        )
                    }
                    commitAdjustment(committed.updatedOperation.name) { adj ->
                        val updatedList = if (replaceExistingId != null) {
                            adj.restoration.operations.map { existing ->
                                if (existing.id == replaceExistingId) committed.updatedOperation else existing
                            }
                        } else {
                            adj.restoration.operations + committed.updatedOperation
                        }
                        adj.copy(restoration = adj.restoration.copy(operations = updatedList))
                    }
                    postToast("${committed.updatedOperation.name} aplicada (${committed.elapsedMs} ms).")
                }.onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isRestorationProcessing = false,
                            restorationProgress = 0f,
                            restorationStatusLabel = null
                        )
                    }
                    postToast(err.localizedMessage ?: "Falha ao executar restauração.")
                }
            } catch (_: CancellationException) {
                _uiState.update {
                    it.copy(
                        isRestorationProcessing = false,
                        restorationProgress = 0f,
                        restorationStatusLabel = null
                    )
                }
                postToast("Operação de recuperação cancelada.")
            }
        }
    }

    fun cancelRestoration() {
        restorationJob?.cancel()
        _uiState.update {
            it.copy(
                isRestorationProcessing = false,
                restorationProgress = 0f,
                restorationStatusLabel = null
            )
        }
    }

    fun selectRestorationOperation(opId: String) {
        _uiState.update { it.copy(selectedRestorationOpId = opId) }
    }

    fun toggleRestorationOperationEnabled(opId: String) {
        commitAdjustment("Alternar camada de recuperação") { adj ->
            adj.copy(
                restoration = adj.restoration.copy(
                    operations = adj.restoration.operations.map { op ->
                        if (op.id == opId) op.copy(enabled = !op.enabled) else op
                    }
                )
            )
        }
    }

    fun updateRestorationOperationOpacity(opId: String, opacity: Float, commit: Boolean) {
        val clamped = opacity.coerceIn(0f, 1f)
        val transform: (AdjustmentSettings) -> AdjustmentSettings = { adj ->
            adj.copy(
                restoration = adj.restoration.copy(
                    operations = adj.restoration.operations.map { op ->
                        if (op.id == opId) op.copy(opacity = clamped) else op
                    }
                )
            )
        }
        if (commit) commitAdjustment("Opacidade da recuperação", transform) else updateAdjustmentsInteractive(transform)
    }

    fun moveRestorationOperation(opId: String, delta: Int) {
        val list = _uiState.value.adjustments.restoration.operations.toMutableList()
        val idx = list.indexOfFirst { it.id == opId }
        val newIdx = idx + delta
        if (idx < 0 || newIdx !in list.indices) return
        val item = list.removeAt(idx)
        list.add(newIdx, item)
        commitAdjustment("Reordenar recuperação") { adj ->
            adj.copy(restoration = adj.restoration.copy(operations = list))
        }
    }

    fun deleteRestorationOperation(opId: String) {
        val remaining = _uiState.value.adjustments.restoration.operations.filterNot { it.id == opId }
        _uiState.update { it.copy(selectedRestorationOpId = remaining.lastOrNull()?.id) }
        commitAdjustment("Remover camada de recuperação") { adj ->
            adj.copy(restoration = adj.restoration.copy(operations = remaining))
        }
    }

    // --- PH Studio 1.6: Optics, Lens Profiles, Defringe, Calibration & Guided Geometry ---

    fun toggleProfileCorrection(enabled: Boolean) {
        val state = _uiState.value
        val cur = state.adjustments.optical
        if (!enabled) {
            commitAdjustment("Desativar correção de perfil") { adj ->
                adj.copy(
                    optical = adj.optical.copy(
                        useProfileCorrection = false,
                        enabled = !adj.optical.copy(useProfileCorrection = false).isNeutral()
                    )
                )
            }
            return
        }
        val selected = cur.selectedProfileId?.let { container.lensProfileRepository.findProfileById(it) }
            ?: state.lensProfileMatch?.profile
        if (selected != null) {
            applyLensProfile(selected, triggeredFromAutoToggle = true)
        } else {
            commitAdjustment("Ativar correções ópticas") { adj ->
                adj.copy(optical = adj.optical.copy(enabled = true, useProfileCorrection = false))
            }
            postToast("Nenhum perfil automático compatível. Selecione um perfil manualmente ou use os controles manuais.")
        }
    }

    fun applyLensProfile(profile: LensProfile, triggeredFromAutoToggle: Boolean = false) {
        val meta = _uiState.value.opticalMetadata
        val focal = meta?.focalLengthMm ?: profile.minFocalMm.takeIf { it > 0f } ?: 35f
        val aperture = meta?.apertureFNumber ?: 4.0f
        val focusDist = meta?.focusDistanceMeters ?: 1000f
        val interp = LensProfileMatcher.interpolateCalibration(profile, focal, aperture, focusDist)

        val warnDouble = meta?.initialCorrectionStatus == OpticalCorrectionStatus.LIKELY_ALREADY_CORRECTED ||
            meta?.initialCorrectionStatus == OpticalCorrectionStatus.EXPLICITLY_CORRECTED

        commitAdjustment("Perfil de lente: ${profile.name}") { adj ->
            val opt = adj.optical
            val nextDist = opt.distortion.copy(
                model = interp.distortionModel,
                k1 = interp.k1,
                k2 = interp.k2,
                k3 = interp.k3,
                p1 = interp.p1,
                p2 = interp.p2
            )
            val nextCa = if (interp.hasTca) {
                opt.chromaticAberration.copy(
                    enabled = true,
                    vr0 = interp.vr0,
                    vr1 = interp.vr1,
                    vr2 = interp.vr2,
                    vb0 = interp.vb0,
                    vb1 = interp.vb1,
                    vb2 = interp.vb2
                )
            } else {
                opt.chromaticAberration
            }
            val nextVig = if (interp.hasVignette) {
                opt.vignette.copy(
                    enabled = true,
                    k1 = interp.vigK1,
                    k2 = interp.vigK2,
                    k3 = interp.vigK3
                )
            } else {
                opt.vignette
            }
            adj.copy(
                optical = opt.copy(
                    enabled = true,
                    useProfileCorrection = true,
                    selectedProfileId = profile.id,
                    selectedProfileName = profile.name,
                    selectedProfileVersion = profile.formatVersion,
                    selectedProfileChecksum = profile.checksumSha256,
                    correctionStatus = OpticalCorrectionStatus.MANUAL_SELECTED,
                    distortion = nextDist,
                    chromaticAberration = nextCa,
                    vignette = nextVig
                )
            )
        }
        val msg = if (warnDouble && triggeredFromAutoToggle) {
            "Perfil \"${profile.name}\" aplicado manualmente. Atenção: foto pode já conter correção da câmera."
        } else {
            "Perfil \"${profile.name}\" aplicado (${String.format("%.0f mm • f/%.1f", focal, aperture)})."
        }
        postToast(msg)
    }

    fun clearLensProfile() {
        val recStatus = _uiState.value.lensProfileMatch?.recommendedStatus ?: OpticalCorrectionStatus.STATUS_UNKNOWN
        commitAdjustment("Remover perfil de lente") { adj ->
            adj.copy(
                optical = adj.optical.copy(
                    useProfileCorrection = false,
                    selectedProfileId = null,
                    selectedProfileName = null,
                    selectedProfileChecksum = null,
                    correctionStatus = recStatus,
                    distortion = adj.optical.distortion.copy(k1 = 0f, k2 = 0f, k3 = 0f, p1 = 0f, p2 = 0f),
                    chromaticAberration = adj.optical.chromaticAberration.copy(
                        vr0 = 1f, vr1 = 0f, vr2 = 0f, vb0 = 1f, vb1 = 0f, vb2 = 0f
                    ),
                    vignette = adj.optical.vignette.copy(k1 = 0f, k2 = 0f, k3 = 0f)
                )
            )
        }
        postToast("Perfil de lente removido.")
    }

    fun runAutoChromaticAberration() {
        val srcBmp = highResSourceBitmap ?: fastSourceBitmap ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isOpticsBusy = true) }
            val estimate = withContext(Dispatchers.Default) {
                val scaled = scaleDownForMaxEdge(srcBmp, 720)
                val fbuf = FloatRgbBuffer.fromBitmap(scaled)
                if (scaled !== srcBmp) scaled.recycle()
                ChromaticAberrationProcessor.estimateAutoLateralCa(
                    src = fbuf,
                    opticalCenterX = _uiState.value.adjustments.optical.distortion.opticalCenterX,
                    opticalCenterY = _uiState.value.adjustments.optical.distortion.opticalCenterY
                )
            }
            _uiState.update { it.copy(isOpticsBusy = false) }
            if (estimate.sampledEdgeCount < 8) {
                postToast("Bordas periféricas insuficientes para estimar aberração cromática lateral.")
                return@launch
            }
            commitAdjustment("Aberração cromática automática") { adj ->
                adj.copy(
                    optical = adj.optical.copy(
                        enabled = true,
                        chromaticAberration = adj.optical.chromaticAberration.copy(
                            enabled = true,
                            autoMode = true,
                            redCyan = estimate.redCyanSlider,
                            blueYellow = estimate.blueYellowSlider,
                            autoConfidence = estimate.confidence,
                            lowConfidenceWarning = estimate.lowConfidence
                        )
                    )
                )
            }
            val pct = (estimate.confidence * 100f).toInt()
            val note = if (estimate.lowConfidence) {
                "AC lateral estimada (confiança baixa: $pct%). Revise o resultado manualmente."
            } else {
                "Aberração cromática lateral corrigida automaticamente (confiança $pct%)."
            }
            postToast(note)
        }
    }

    fun toggleDefringeEyedropper() {
        _uiState.update {
            it.copy(
                isDefringeEyedropperActive = !it.isDefringeEyedropperActive,
                isEyedropperActive = false,
                isRawEyedropperActive = false
            )
        }
    }

    fun sampleDefringeAt(normalizedX: Float, normalizedY: Float) {
        val bmp = _uiState.value.processedBitmap ?: highResSourceBitmap ?: return
        val px = (normalizedX.coerceIn(0f, 1f) * (bmp.width - 1)).toInt()
        val py = (normalizedY.coerceIn(0f, 1f) * (bmp.height - 1)).toInt()
        var sumR = 0f
        var sumG = 0f
        var sumB = 0f
        var count = 0
        for (dy in -1..1) {
            for (dx in -1..1) {
                val sx = (px + dx).coerceIn(0, bmp.width - 1)
                val sy = (py + dy).coerceIn(0, bmp.height - 1)
                val c = bmp.getPixel(sx, sy)
                sumR += ((c shr 16) and 0xFF) / 255f
                sumG += ((c shr 8) and 0xFF) / 255f
                sumB += (c and 0xFF) / 255f
                count++
            }
        }
        val (nextDefringe, message) = DefringeProcessor.sampleAndConfigureFromPixel(
            r = sumR / count,
            g = sumG / count,
            b = sumB / count,
            current = _uiState.value.adjustments.optical.defringe
        )
        _uiState.update { it.copy(isDefringeEyedropperActive = false) }
        commitAdjustment("Conta-gotas de franja") { adj ->
            adj.copy(
                optical = adj.optical.copy(
                    enabled = true,
                    defringe = nextDefringe
                )
            )
        }
        postToast(message)
    }

    fun runApproximateLineCalibration() {
        val srcBmp = highResSourceBitmap ?: fastSourceBitmap ?: return
        val meta = _uiState.value.opticalMetadata
        viewModelScope.launch {
            _uiState.update { it.copy(isOpticsBusy = true) }
            val result = withContext(Dispatchers.Default) {
                LensCalibrationEngine.calibrateFromStraightLines(
                    bitmap = srcBmp,
                    cameraMake = meta?.cameraMake,
                    cameraModel = meta?.cameraModel,
                    lensModel = meta?.lensModel,
                    focalMm = meta?.focalLengthMm ?: 24f,
                    fitTwoParams = true
                )
            }
            _uiState.update { it.copy(isOpticsBusy = false) }
            if (!result.success) {
                postToast(result.messagePt)
                return@launch
            }
            val savedProfile = result.suggestedProfile?.let {
                withContext(Dispatchers.IO) {
                    container.lensProfileRepository.saveCustomProfile(it, allowUpdateExistingId = true).getOrNull()
                }
            }
            if (savedProfile != null) {
                applyLensProfile(savedProfile)
            } else {
                commitAdjustment("Calibração aproximada por linhas") { adj ->
                    adj.copy(
                        optical = adj.optical.copy(
                            enabled = true,
                            distortion = adj.optical.distortion.copy(
                                model = OpticalDistortionModel.BROWN_CONRADY,
                                k1 = result.k1,
                                k2 = result.k2,
                                k3 = 0f,
                                p1 = 0f,
                                p2 = 0f
                            )
                        )
                    )
                }
            }
            postToast(result.messagePt)
        }
    }

    fun saveCustomLensProfileFromCurrent(name: String) {
        if (name.isBlank()) return
        val opt = _uiState.value.adjustments.optical
        val meta = _uiState.value.opticalMetadata
        val focal = meta?.focalLengthMm ?: 35f
        val aperture = meta?.apertureFNumber ?: 4.0f
        val k1Eff = if (kotlin.math.abs(opt.distortion.k1) > 1e-5f) {
            opt.distortion.k1
        } else {
            -(opt.distortion.manualDistortion / 100f) * 0.28f
        }
        val profile = LensProfile(
            id = "custom_${UUID.randomUUID().toString().take(8)}",
            name = name.trim(),
            maker = meta?.lensMake?.takeIf { it.isNotBlank() } ?: meta?.cameraMake?.takeIf { it.isNotBlank() } ?: "Personalizado",
            lensModel = name.trim(),
            mount = "Custom",
            cropFactor = meta?.cropFactor ?: 1.0f,
            minFocalMm = focal,
            maxFocalMm = focal,
            distortionPoints = listOf(
                DistortionCalibrationPoint(
                    focalMm = focal,
                    model = opt.distortion.model,
                    k1 = k1Eff,
                    k2 = opt.distortion.k2,
                    k3 = opt.distortion.k3,
                    p1 = opt.distortion.p1,
                    p2 = opt.distortion.p2
                )
            ),
            tcaPoints = if (!opt.chromaticAberration.isNeutral()) {
                listOf(
                    TcaCalibrationPoint(
                        focalMm = focal,
                        vr0 = opt.chromaticAberration.vr0 + (opt.chromaticAberration.redCyan / 100f) * 0.008f,
                        vr1 = opt.chromaticAberration.vr1,
                        vr2 = opt.chromaticAberration.vr2,
                        vb0 = opt.chromaticAberration.vb0 + (opt.chromaticAberration.blueYellow / 100f) * 0.008f,
                        vb1 = opt.chromaticAberration.vb1,
                        vb2 = opt.chromaticAberration.vb2
                    )
                )
            } else emptyList(),
            vignettePoints = if (!opt.vignette.isNeutral()) {
                listOf(
                    VignetteCalibrationPoint(
                        focalMm = focal,
                        aperture = aperture,
                        distanceMeters = 1000f,
                        k1 = if (kotlin.math.abs(opt.vignette.k1) > 1e-5f) opt.vignette.k1 else -(opt.vignette.amount / 100f) * 0.45f,
                        k2 = opt.vignette.k2,
                        k3 = opt.vignette.k3
                    )
                )
            } else emptyList(),
            sourceAttribution = "Perfil personalizado criado no PH Studio",
            license = "User Custom",
            isBuiltIn = false,
            isApproximateCalibration = true
        )
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                container.lensProfileRepository.saveCustomProfile(profile, allowUpdateExistingId = false)
            }
            res.onSuccess { saved ->
                postToast("Perfil \"${saved.name}\" salvo com sucesso.")
            }.onFailure { err ->
                postToast(err.localizedMessage ?: "Falha ao salvar perfil personalizado.")
            }
        }
    }

    fun importLensProfileFromUri(uri: Uri, displayName: String) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val content = container.appContext.contentResolver.openInputStream(uri)
                        ?.bufferedReader(Charsets.UTF_8)
                        ?.use { it.readText() }
                        ?: throw IllegalStateException("Não foi possível ler o arquivo de perfil.")
                    val trimmed = content.trimStart()
                    if (displayName.endsWith(".xml", ignoreCase = true) || trimmed.startsWith("<")) {
                        container.lensProfileRepository.importFromLensfunXml(content).getOrThrow()
                    } else {
                        container.lensProfileRepository.importFromJson(content).getOrThrow()
                    }
                }
            }
            res.onSuccess { imported ->
                postToast("${imported.size} perfil(is) de lente importado(s) com sucesso.")
            }.onFailure { err ->
                postToast(err.localizedMessage ?: "Arquivo de perfil inválido ou incompatível.")
            }
        }
    }

    fun exportLensProfileJson(profile: LensProfile): String? =
        container.lensProfileRepository.exportCustomProfileToJson(profile.id).getOrNull()

    fun duplicateLensProfile(profile: LensProfile) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                container.lensProfileRepository.duplicateProfile(profile.id)
            }
            res.onSuccess { copy ->
                postToast("Perfil duplicado: \"${copy.name}\".")
            }.onFailure { err ->
                postToast(err.localizedMessage ?: "Falha ao duplicar perfil.")
            }
        }
    }

    fun toggleFavoriteLensProfile(profileId: String) {
        container.lensProfileRepository.toggleFavorite(profileId)
    }

    fun deleteCustomLensProfile(profileId: String) {
        viewModelScope.launch {
            val referenced = buildSet {
                _uiState.value.adjustments.optical.selectedProfileId?.let { add(it) }
                _uiState.value.history.entries.forEach { e ->
                    e.adjustments.optical.selectedProfileId?.let { add(it) }
                }
                _uiState.value.versions.forEach { v ->
                    v.adjustments.optical.selectedProfileId?.let { add(it) }
                }
            }
            val res = withContext(Dispatchers.IO) {
                container.lensProfileRepository.deleteCustomProfile(profileId, referenced)
            }
            res.onSuccess {
                postToast("Perfil personalizado excluído.")
            }.onFailure { err ->
                postToast(err.localizedMessage ?: "Não foi possível excluir o perfil.")
            }
        }
    }

    fun runAutoGeometry(mode: AutomaticGeometryAnalyzer.AutoGeometryMode) {
        val srcBmp = highResSourceBitmap ?: fastSourceBitmap ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isOpticsBusy = true) }
            val result = withContext(Dispatchers.Default) {
                AutomaticGeometryAnalyzer.analyze(srcBmp, mode)
            }
            _uiState.update { it.copy(isOpticsBusy = false) }
            if (!result.applied) {
                postToast(result.messagePt)
                return@launch
            }
            commitAdjustment("Geometria Auto: ${mode.labelPt}") { adj ->
                val nextCrop = if (mode == AutomaticGeometryAnalyzer.AutoGeometryMode.LEVEL ||
                    mode == AutomaticGeometryAnalyzer.AutoGeometryMode.FULL
                ) {
                    adj.crop.copy(straightenDegrees = result.straightenDegrees)
                } else adj.crop
                val nextGeo = when (mode) {
                    AutomaticGeometryAnalyzer.AutoGeometryMode.LEVEL -> adj.geometry
                    AutomaticGeometryAnalyzer.AutoGeometryMode.VERTICAL ->
                        adj.geometry.copy(verticalPerspective = result.verticalPerspective, guidedHomography = emptyList())
                    AutomaticGeometryAnalyzer.AutoGeometryMode.HORIZONTAL ->
                        adj.geometry.copy(horizontalPerspective = result.horizontalPerspective, guidedHomography = emptyList())
                    AutomaticGeometryAnalyzer.AutoGeometryMode.FULL ->
                        adj.geometry.copy(
                            verticalPerspective = result.verticalPerspective,
                            horizontalPerspective = result.horizontalPerspective,
                            guidedHomography = emptyList()
                        )
                }
                adj.copy(crop = nextCrop, geometry = nextGeo)
            }
            postToast(result.messagePt)
        }
    }

    fun toggleGuidedGeometryMode() {
        _uiState.update { it.copy(isGuidedGeometryActive = !it.isGuidedGeometryActive) }
        triggerRender(_uiState.value.adjustments, interactive = false)
    }

    fun addGuidedGeometryLine(orientation: GuideLineOrientation) {
        val existing = _uiState.value.adjustments.geometry.guidedLines
        val sameOrientationCount = existing.count { it.orientation == orientation }
        if (sameOrientationCount >= 2) {
            postToast("Máximo de 2 guias ${if (orientation == GuideLineOrientation.VERTICAL) "verticais" else "horizontais"} atingido.")
            return
        }
        val newLine = if (orientation == GuideLineOrientation.VERTICAL) {
            val x = if (sameOrientationCount == 0) 0.25f else 0.75f
            GeometryGuideLine(
                id = UUID.randomUUID().toString(),
                orientation = orientation,
                x1 = x,
                y1 = 0.15f,
                x2 = x,
                y2 = 0.85f
            )
        } else {
            val y = if (sameOrientationCount == 0) 0.25f else 0.75f
            GeometryGuideLine(
                id = UUID.randomUUID().toString(),
                orientation = orientation,
                x1 = 0.15f,
                y1 = y,
                x2 = 0.85f,
                y2 = y
            )
        }
        _uiState.update { it.copy(isGuidedGeometryActive = true) }
        commitAdjustment("Adicionar linha guia") { adj ->
            adj.copy(geometry = adj.geometry.copy(guidedLines = adj.geometry.guidedLines + newLine))
        }
    }

    fun updateGuidedGeometryLine(updated: GeometryGuideLine) {
        _uiState.update { state ->
            val nextLines = state.adjustments.geometry.guidedLines.map { line ->
                if (line.id == updated.id) updated else line
            }
            state.copy(
                adjustments = state.adjustments.copy(
                    geometry = state.adjustments.geometry.copy(guidedLines = nextLines)
                )
            )
        }
    }

    fun applyGuidedGeometry() {
        val bmp = highResSourceBitmap ?: fastSourceBitmap ?: return
        val lines = _uiState.value.adjustments.geometry.guidedLines
        val result = PerspectiveCorrectionEngine.solveGuidedHomography(lines, bmp.width, bmp.height)
        if (!result.success || result.forwardHomography == null) {
            postToast(result.messagePt)
            return
        }
        _uiState.update { it.copy(isGuidedGeometryActive = false) }
        commitAdjustment("Retificação por guias") { adj ->
            adj.copy(
                geometry = adj.geometry.copy(
                    guidedHomography = result.forwardHomography.toFloatList()
                )
            )
        }
        postToast(result.messagePt)
    }

    fun clearGuidedGeometry() {
        _uiState.update { it.copy(isGuidedGeometryActive = false) }
        commitAdjustment("Limpar geometria guiada") { adj ->
            adj.copy(
                geometry = adj.geometry.copy(
                    guidedLines = emptyList(),
                    guidedHomography = emptyList()
                )
            )
        }
    }

    fun toggleSplitCompare() {
        _uiState.update { it.copy(isSplitCompare = !it.isSplitCompare) }
        triggerRender(_uiState.value.adjustments, interactive = false)
    }

    fun onGpuShaderFallback() {
        if (!_uiState.value.isGpuPreviewActive) return
        _uiState.update { it.copy(isGpuPreviewActive = false) }
        triggerRender(_uiState.value.adjustments, interactive = false)
    }

    fun setHoldingOriginal(holding: Boolean) {
        _uiState.update { it.copy(isHoldingOriginal = holding) }
    }

    fun toggleHistogram() {
        _uiState.update { it.copy(showHistogram = !it.showHistogram) }
    }

    fun toggleFullScreen() {
        _uiState.update { it.copy(isFullScreen = !it.isFullScreen) }
    }

    fun copyCurrentSettings() {
        container.copyAdjustments(_uiState.value.adjustments)
        postToast("Ajustes copiados.")
    }

    fun pasteSettings() {
        val copied = container.copiedAdjustments.value ?: return
        commitAdjustment("Colar ajustes") { copied }
        postToast("Ajustes colados com sucesso.")
    }

    fun saveProjectVersion(name: String) {
        viewModelScope.launch {
            container.projectRepository.saveVersion(projectId, name, _uiState.value.adjustments)
            postToast("Versão \"$name\" salva.")
        }
    }

    fun restoreProjectVersion(version: ProjectVersion) {
        commitAdjustment("Versão: ${version.name}") { version.adjustments }
        postToast("Versão \"${version.name}\" restaurada.")
    }

    fun deleteProjectVersion(versionId: String) {
        viewModelScope.launch {
            container.projectRepository.deleteVersion(versionId)
        }
    }

    fun exportToGallery(settings: ExportSettings) {
        val project = _uiState.value.project ?: return
        exportJob?.cancel()
        clearPendingExport()
        exportJob = viewModelScope.launch {
            _uiState.update { it.copy(exportState = ExportUiState(isExporting = true, progress = 0.05f)) }
            try {
                val res = container.imageExporter.exportToGallery(
                    project = project,
                    adjustments = _uiState.value.adjustments,
                    settings = settings
                ) { p ->
                    _uiState.update { it.copy(exportState = it.exportState.copy(progress = p)) }
                }
                res.onSuccess { result ->
                    _uiState.update {
                        it.copy(
                            exportState = ExportUiState(isExporting = false, progress = 1f, lastResult = result),
                            toastMessage = "Exportada em Pictures/PH Studio (${result.width}×${result.height})"
                        )
                    }
                }.onFailure { err ->
                    handleExportFailure(err, PendingExportTarget.GALLERY, settings, null, null)
                }
            } catch (_: CancellationException) {
                _uiState.update { it.copy(exportState = ExportUiState(isExporting = false, error = "Exportação cancelada.")) }
            }
        }
    }

    fun exportForShare(settings: ExportSettings, onReady: (ExportResult) -> Unit) {
        val project = _uiState.value.project ?: return
        exportJob?.cancel()
        clearPendingExport()
        exportJob = viewModelScope.launch {
            _uiState.update { it.copy(exportState = ExportUiState(isExporting = true, progress = 0.05f)) }
            try {
                val res = container.imageExporter.exportToShareUri(
                    project = project,
                    adjustments = _uiState.value.adjustments,
                    settings = settings
                ) { p ->
                    _uiState.update { it.copy(exportState = it.exportState.copy(progress = p)) }
                }
                res.onSuccess { result ->
                    _uiState.update { it.copy(exportState = ExportUiState(isExporting = false, progress = 1f, lastResult = result)) }
                    onReady(result)
                }.onFailure { err ->
                    handleExportFailure(err, PendingExportTarget.SHARE, settings, onReady, null)
                }
            } catch (_: CancellationException) {
                _uiState.update { it.copy(exportState = ExportUiState(isExporting = false)) }
            }
        }
    }

    fun exportToCustomLocation(settings: ExportSettings, uri: Uri) {
        val project = _uiState.value.project ?: return
        exportJob?.cancel()
        clearPendingExport()
        exportJob = viewModelScope.launch {
            _uiState.update { it.copy(exportState = ExportUiState(isExporting = true, progress = 0.05f)) }
            try {
                val res = container.imageExporter.exportToCustomUri(
                    project = project,
                    adjustments = _uiState.value.adjustments,
                    settings = settings,
                    destinationUri = uri
                ) { p ->
                    _uiState.update { it.copy(exportState = it.exportState.copy(progress = p)) }
                }
                res.onSuccess { result ->
                    _uiState.update {
                        it.copy(
                            exportState = ExportUiState(isExporting = false, progress = 1f, lastResult = result),
                            toastMessage = "Fotografia salva no destino escolhido (${result.width}×${result.height})."
                        )
                    }
                }.onFailure { err ->
                    handleExportFailure(err, PendingExportTarget.CUSTOM_URI, settings, null, uri)
                }
            } catch (_: CancellationException) {
                _uiState.update { it.copy(exportState = ExportUiState(isExporting = false)) }
            }
        }
    }

    private fun handleExportFailure(
        err: Throwable,
        target: PendingExportTarget,
        settings: ExportSettings,
        shareCallback: ((ExportResult) -> Unit)?,
        customUri: Uri?
    ) {
        if (err is InsufficientMemoryForDecodeException) {
            pendingExportTarget = target
            pendingExportSettings = settings
            pendingShareCallback = shareCallback
            pendingCustomUri = customUri
            _uiState.update {
                it.copy(
                    exportState = ExportUiState(
                        isExporting = false,
                        error = err.localizedMessage,
                        insufficientMemoryError = err
                    )
                )
            }
        } else {
            _uiState.update {
                it.copy(
                    exportState = ExportUiState(
                        isExporting = false,
                        error = err.localizedMessage ?: "Erro na exportação"
                    )
                )
            }
        }
    }

    /**
     * Re-runs the failed original-resolution export at the suggested reduced resolution
     * ONLY after explicit user approval in the confirmation dialog.
     */
    fun approveReducedResolutionExport() {
        val memErr = _uiState.value.exportState.insufficientMemoryError ?: return
        val target = pendingExportTarget ?: return
        val baseSettings = pendingExportSettings ?: return
        val shareCb = pendingShareCallback
        val customUri = pendingCustomUri
        clearPendingExport()

        val approvedSettings = baseSettings.copy(
            resolutionPreset = ResolutionPreset.CUSTOM,
            customMaxLongEdgePx = memErr.suggestedMaxEdge
        )
        when (target) {
            PendingExportTarget.GALLERY -> exportToGallery(approvedSettings)
            PendingExportTarget.SHARE -> if (shareCb != null) exportForShare(approvedSettings, shareCb)
            PendingExportTarget.CUSTOM_URI -> if (customUri != null) exportToCustomLocation(approvedSettings, customUri)
        }
    }

    fun dismissInsufficientMemoryDialog() {
        clearPendingExport()
        _uiState.update {
            it.copy(exportState = it.exportState.copy(insufficientMemoryError = null))
        }
    }

    private fun clearPendingExport() {
        pendingExportTarget = null
        pendingExportSettings = null
        pendingShareCallback = null
        pendingCustomUri = null
    }

    fun cancelExport() {
        exportJob?.cancel()
    }

    fun resetExportState() {
        clearPendingExport()
        _uiState.update { it.copy(exportState = ExportUiState()) }
    }

    fun postToast(message: String) {
        _uiState.update { it.copy(toastMessage = message) }
    }

    fun clearToast() {
        _uiState.update { it.copy(toastMessage = null) }
    }

    /**
     * Lifecycle-safe persistence flush executed on [AppContainer.applicationScope] so leaving the
     * editor, backgrounding the app, or process suspension never loses adjustments or Undo/Redo history.
     */
    fun flushUnsavedState() {
        val state = _uiState.value
        if (state.project == null) return
        val currentAdj = state.adjustments
        val currentHist = state.history
        thumbPersistJob?.cancel()
        container.applicationScope.launch {
            container.projectRepository.saveProjectStateImmediate(projectId, currentAdj, currentHist)
            container.projectRepository.regenerateThumbnail(projectId, currentAdj)
        }
    }

    fun saveNowSync() {
        flushUnsavedState()
    }

    private fun triggerRender(settings: AdjustmentSettings, interactive: Boolean) {
        renderJob?.cancel()
        renderJob = viewModelScope.launch {
            renderMutex.withLock {
                try {
                val state = _uiState.value
                val applyCrop = state.selectedTool != EditorToolCategory.CROP &&
                    state.selectedTool != EditorToolCategory.RESTORATION &&
                    !state.isGuidedGeometryActive
                val overlayMaskId = if (state.selectedTool == EditorToolCategory.MASKS && state.showMaskOverlay) {
                    state.selectedMaskId
                } else null

                val missingLut = resolveMissingLutId(settings)
                if (state.missingLutId != missingLut) {
                    _uiState.update { it.copy(missingLutId = missingLut) }
                }

                val hdrActive = !settings.hdr.isNeutral()
                val displayReport = com.example.hdr.HdrDisplayCapabilities.query(
                    context = container.appContext,
                    isHdrEditingActive = hdrActive,
                    previewMode = settings.hdr.previewMode
                )
                if (state.isHdrActive != hdrActive || state.hdrDisplayReport?.status != displayReport.status) {
                    _uiState.update { it.copy(isHdrActive = hdrActive, hdrDisplayReport = displayReport) }
                }

                // PH Studio 1.7: Genuine extended-range HDR & Wide-Gamut Soft Proofing pipeline
                if (hdrActive) {
                    _uiState.update { it.copy(isGpuPreviewActive = false) }
                    val rawFrame = cachedRawFrame
                    val displaySpace = if (displayReport.isWideColorGamut) {
                        com.example.domain.model.HdrColorSpace.DISPLAY_P3
                    } else {
                        com.example.domain.model.HdrColorSpace.SRGB
                    }

                    if (interactive) {
                        val fastLin = acquireLinearHdrPreviewBuffer(
                            rawFrame = rawFrame,
                            settings = settings,
                            fast = true
                        )
                        if (fastLin != null) {
                            val fastRes = com.example.hdr.HdrProcessingEngine.process(
                                sourceLinear = fastLin,
                                settings = settings,
                                creativeEngine = container.engine,
                                displaySpace = displaySpace,
                                applyCropAndGeometry = applyCrop,
                                overlayMaskId = overlayMaskId,
                                overlayMode = state.maskOverlayMode,
                                resamplingQuality = OpticalResamplingQuality.BILINEAR_FAST,
                                regenerateGainMap = false
                            )
                            _uiState.update {
                                it.copy(
                                    processedBitmap = fastRes.previewBitmap,
                                    hdrHistogram = fastRes.histogram,
                                    softProofingStats = fastRes.softProofingStats,
                                    isRendering = true
                                )
                            }
                            delay(180)
                        }
                    }

                    _uiState.update { it.copy(isRendering = true) }
                    val hqLin = acquireLinearHdrPreviewBuffer(
                        rawFrame = rawFrame,
                        settings = settings,
                        fast = false
                    ) ?: return@launch

                    val hqRes = com.example.hdr.HdrProcessingEngine.process(
                        sourceLinear = hqLin,
                        settings = settings,
                        creativeEngine = container.engine,
                        displaySpace = displaySpace,
                        applyCropAndGeometry = applyCrop,
                        overlayMaskId = overlayMaskId,
                        overlayMode = state.maskOverlayMode,
                        resamplingQuality = OpticalResamplingQuality.BICUBIC_REFINED,
                        regenerateGainMap = displayReport.isHdrCapable &&
                            settings.hdr.previewMode == com.example.domain.model.HdrPreviewMode.HDR_ACTIVE
                    )

                    val presentedBitmap = when (settings.hdr.previewMode) {
                        com.example.domain.model.HdrPreviewMode.ORIGINAL_SOURCE -> {
                            highResSourceBitmap ?: hqRes.previewBitmap
                        }
                        com.example.domain.model.HdrPreviewMode.SDR_COMPATIBILITY,
                        com.example.domain.model.HdrPreviewMode.SDR_TONE_MAPPED -> {
                            hqRes.previewBitmap
                        }
                        com.example.domain.model.HdrPreviewMode.HDR_ACTIVE -> {
                            if (hqRes.softProofingStats != null ||
                                settings.hdr.showClippingOverlay ||
                                settings.hdr.showOutOfGamutOverlay
                            ) {
                                hqRes.previewBitmap
                            } else {
                                com.example.hdr.HdrDisplayCapabilities.buildDisplayBitmap(
                                    sdrBitmap = hqRes.sdrBitmap,
                                    hdrBuffer = hqRes.hdrLinearBuffer,
                                    gainMap = hqRes.regeneratedGainMap,
                                    report = displayReport,
                                    previewMode = settings.hdr.previewMode
                                )
                            }
                        }
                    }
                    val sdrHist = withContext(Dispatchers.Default) { HistogramAnalyzer.analyze(hqRes.sdrBitmap) }
                    _uiState.update {
                        it.copy(
                            processedBitmap = presentedBitmap,
                            histogram = sdrHist,
                            hdrHistogram = hqRes.histogram,
                            softProofingStats = hqRes.softProofingStats,
                            isRendering = false
                        )
                    }
                    return@launch
                }

                // Genuine high-bit-depth RAW preview pipeline with separate RAW development cache
                val rawFrame = cachedRawFrame
                if (state.isRawProject && rawFrame != null) {
                    _uiState.update { it.copy(isGpuPreviewActive = false) }
                    if (interactive) {
                        val fastRawSettings = settings.rawDevelopment.copy(
                            demosaicMethod = com.example.raw.RawDemosaicMethod.BILINEAR_FAST
                        )
                        val fastDeveloped = if (cachedDevelopedFastKey == fastRawSettings && cachedDevelopedFastFloat != null) {
                            cachedDevelopedFastFloat!!
                        } else {
                            com.example.raw.RawProcessingEngine.develop(
                                frame = rawFrame,
                                settings = fastRawSettings,
                                maxLongEdge = 640
                            ).also {
                                cachedDevelopedFastKey = fastRawSettings
                                cachedDevelopedFastFloat = it
                            }
                        }
                        val fastProcessed = container.engine.processFloatBuffer(
                            source = fastDeveloped,
                            settings = settings,
                            applyCropAndGeometry = applyCrop,
                            overlayMaskId = overlayMaskId,
                            overlayMode = state.maskOverlayMode,
                            resamplingQuality = OpticalResamplingQuality.BILINEAR_FAST
                        )
                        val fastBmp = withContext(Dispatchers.Default) { fastProcessed.toDisplayBitmap8Bit() }
                        _uiState.update { it.copy(processedBitmap = fastBmp, isRendering = true) }
                        delay(180)
                    }

                    _uiState.update { it.copy(isRendering = true) }
                    val hqDeveloped = if (cachedDevelopedHqKey == settings.rawDevelopment && cachedDevelopedHqFloat != null) {
                        cachedDevelopedHqFloat!!
                    } else {
                        com.example.raw.RawProcessingEngine.develop(
                            frame = rawFrame,
                            settings = settings.rawDevelopment,
                            maxLongEdge = cachedRawPreviewMaxEdge
                        ).also {
                            cachedDevelopedHqKey = settings.rawDevelopment
                            cachedDevelopedHqFloat = it
                        }
                    }
                    val hqProcessed = container.engine.processFloatBuffer(
                        source = hqDeveloped,
                        settings = settings,
                        applyCropAndGeometry = applyCrop,
                        overlayMaskId = overlayMaskId,
                        overlayMode = state.maskOverlayMode,
                        resamplingQuality = OpticalResamplingQuality.BICUBIC_REFINED
                    )
                    val hqBmp = withContext(Dispatchers.Default) { hqProcessed.toDisplayBitmap8Bit() }
                    val hist = withContext(Dispatchers.Default) { HistogramAnalyzer.analyze(hqBmp) }
                    _uiState.update {
                        it.copy(
                            processedBitmap = hqBmp,
                            histogram = hist,
                            hdrHistogram = null,
                            softProofingStats = null,
                            isRendering = false
                        )
                    }
                    return@launch
                }

                val canUseGpu = state.gpuAccelerationEnabled &&
                    RuntimeShaderPreview.supportsFullSettingsOnGpu(settings, isRaw = state.isRawProject) &&
                    !state.isSplitCompare &&
                    overlayMaskId == null &&
                    highResSourceBitmap != null

                if (canUseGpu) {
                    // GPU RuntimeShader renders directly on originalBitmap in EditorCanvas —
                    // never apply adjustments twice!
                    _uiState.update { it.copy(isGpuPreviewActive = true, isRendering = false, hdrHistogram = null, softProofingStats = null) }
                    if (interactive) {
                        delay(180)
                    }
                    val fastSrc = fastSourceBitmap ?: return@launch
                    val histSample = container.engine.processBitmap(fastSrc, settings, applyCropAndGeometry = false)
                    val hist = withContext(Dispatchers.Default) { HistogramAnalyzer.analyze(histSample) }
                    histSample.recycle()
                    _uiState.update { it.copy(histogram = hist) }
                    return@launch
                }

                _uiState.update { it.copy(isGpuPreviewActive = false) }

                if (interactive) {
                    // Fast responsive pass while dragging
                    val fastSrc = fastSourceBitmap ?: return@launch
                    val fastOut = container.engine.processBitmap(
                        source = fastSrc,
                        settings = settings,
                        applyCropAndGeometry = applyCrop,
                        overlayMaskId = overlayMaskId,
                        overlayMode = state.maskOverlayMode,
                        resamplingQuality = OpticalResamplingQuality.BILINEAR_FAST
                    )
                    _uiState.update { it.copy(processedBitmap = fastOut, isRendering = true) }
                    // Progressive refinement pass after brief settle
                    delay(180)
                }

                val hqSrc = highResSourceBitmap ?: return@launch
                _uiState.update { it.copy(isRendering = true) }
                val hqOut = container.engine.processBitmap(
                    source = hqSrc,
                    settings = settings,
                    applyCropAndGeometry = applyCrop,
                    overlayMaskId = overlayMaskId,
                    overlayMode = state.maskOverlayMode,
                    resamplingQuality = OpticalResamplingQuality.BICUBIC_REFINED
                )
                val hist = withContext(Dispatchers.Default) { HistogramAnalyzer.analyze(hqOut) }
                _uiState.update {
                    it.copy(
                        processedBitmap = hqOut,
                        histogram = hist,
                        hdrHistogram = null,
                        softProofingStats = null,
                        isRendering = false
                    )
                }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: OutOfMemoryError) {
                    _uiState.update { it.copy(isRendering = false, toastMessage = "Memória insuficiente para atualizar a prévia. Reduza a qualidade da prévia nas configurações.") }
                } catch (failure: Exception) {
                    _uiState.update { it.copy(isRendering = false, toastMessage = failure.localizedMessage ?: "Não foi possível atualizar a prévia.") }
                }
            }
        }
    }

    private suspend fun acquireLinearHdrPreviewBuffer(
        rawFrame: com.example.raw.RawDecodedFrame?,
        settings: AdjustmentSettings,
        fast: Boolean
    ): com.example.hdr.HdrImageBuffer? {
        if (rawFrame != null) {
            val rawSettings = if (fast) {
                settings.rawDevelopment.copy(demosaicMethod = com.example.raw.RawDemosaicMethod.BILINEAR_FAST)
            } else {
                settings.rawDevelopment
            }
            if (fast && cachedHdrRawFastKey == rawSettings && cachedHdrRawFastLinear != null) {
                return cachedHdrRawFastLinear
            }
            if (!fast && cachedHdrRawHqKey == rawSettings && cachedHdrRawHqLinear != null) {
                return cachedHdrRawHqLinear
            }
            val developed = com.example.raw.RawProcessingEngine.develop(
                frame = rawFrame,
                settings = rawSettings,
                maxLongEdge = if (fast) minOf(640, hdrPreviewMaxEdge) else hdrPreviewMaxEdge,
                preserveExtendedHdrHeadroom = true
            )
            val linear = com.example.hdr.HdrImageBuffer.fromFloatRgbBuffer(
                developed,
                com.example.domain.model.HdrTransferFunction.LINEAR
            )
            if (fast) {
                cachedHdrRawFastKey = rawSettings
                cachedHdrRawFastLinear = linear
            } else {
                cachedHdrRawHqKey = rawSettings
                cachedHdrRawHqLinear = linear
            }
            return linear
        }

        if (fast && cachedHdrFastLinear != null) return cachedHdrFastLinear
        if (!fast && cachedHdrHqLinear != null) return cachedHdrHqLinear

        val srcBmp = (if (fast) fastSourceBitmap else highResSourceBitmap) ?: return null
        val detectedSpace = _uiState.value.hdrMetadata?.detectedColorSpace ?: com.example.domain.model.HdrColorSpace.SRGB
        return withContext(Dispatchers.Default) {
            val safeEdge = if (fast) minOf(640, hdrPreviewMaxEdge) else hdrPreviewMaxEdge
            val safeBitmap = if (maxOf(srcBmp.width, srcBmp.height) > safeEdge)
                scaleDownForMaxEdge(srcBmp, safeEdge) else srcBmp
            try {
                com.example.hdr.HdrImageBuffer.fromSdrBitmapLinear(safeBitmap, sourceSpace = detectedSpace)
            } finally {
                if (safeBitmap !== srcBmp) safeBitmap.recycle()
            }
        }.also { buf ->
            if (fast) cachedHdrFastLinear = buf else cachedHdrHqLinear = buf
        }
    }

    private fun downsampleHdrBuffer(src: com.example.hdr.HdrImageBuffer, maxEdge: Int): com.example.hdr.HdrImageBuffer {
        val longEdge = maxOf(src.width, src.height)
        if (longEdge <= maxEdge) return src.copy()
        val scale = maxEdge.toFloat() / longEdge.toFloat()
        val nw = (src.width * scale).toInt().coerceAtLeast(1)
        val nh = (src.height * scale).toInt().coerceAtLeast(1)
        val dst = com.example.hdr.HdrImageBuffer.allocate(
            width = nw,
            height = nh,
            colorSpace = src.colorSpace,
            transferFunction = src.transferFunction,
            isSceneReferred = src.isSceneReferred,
            sdrWhiteReference = src.sdrWhiteReference,
            sourceBitDepth = src.sourceBitDepth
        )
        for (y in 0 until nh) {
            val sy = ((y + 0.5f) * src.height / nh - 0.5f).toInt().coerceIn(0, src.height - 1)
            val dRow = y * nw
            val sRow = sy * src.width
            for (x in 0 until nw) {
                val sx = ((x + 0.5f) * src.width / nw - 0.5f).toInt().coerceIn(0, src.width - 1)
                dst.r[dRow + x] = src.r[sRow + sx]
                dst.g[dRow + x] = src.g[sRow + sx]
                dst.b[dRow + x] = src.b[sRow + sx]
            }
        }
        return dst
    }

    private fun persistStateAndScheduleThumbnail(settings: AdjustmentSettings, history: EditHistory) {
        container.applicationScope.launch {
            val prefs = container.preferencesRepository.preferences.first()
            if (!prefs.autoSaveEnabled) return@launch
            container.projectRepository.saveProjectStateImmediate(projectId, settings, history)
        }
        thumbPersistJob?.cancel()
        thumbPersistJob = container.applicationScope.launch {
            val prefs = container.preferencesRepository.preferences.first()
            if (!prefs.autoSaveEnabled) return@launch
            delay(650)
            container.projectRepository.regenerateThumbnail(projectId, settings)
        }
    }

    private fun scaleDownForMaxEdge(src: Bitmap, maxEdge: Int): Bitmap {
        val longEdge = maxOf(src.width, src.height)
        if (longEdge <= maxEdge) return src.copy(Bitmap.Config.ARGB_8888, false)
        val ratio = maxEdge.toFloat() / longEdge.toFloat()
        val w = (src.width * ratio).toInt().coerceAtLeast(1)
        val h = (src.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, w, h, true)
    }

    override fun onCleared() {
        flushUnsavedState()
        super.onCleared()
        renderJob?.cancel()
        aiMaskJob?.cancel()
        restorationJob?.cancel()
        exportJob?.cancel()
        presetThumbJob?.cancel()
        lutThumbJob?.cancel()
    }

    companion object {
        fun factory(projectId: String, container: AppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    EditorViewModel(projectId, container) as T
            }
    }
}
