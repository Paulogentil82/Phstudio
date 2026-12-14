package com.example.gallery

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.core.AppContainer
import com.example.domain.model.AdjustmentSettings
import com.example.domain.model.Album
import com.example.domain.model.ExportSettings
import com.example.domain.model.LibraryFormatFilter
import com.example.domain.model.LibrarySortOrder
import com.example.domain.model.PhotoProject
import com.example.domain.model.Preset
import com.example.domain.model.SyncCategory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

data class BatchOperationState(
    val isRunning: Boolean = false,
    val title: String = "",
    val completed: Int = 0,
    val total: Int = 0,
    val errors: List<String> = emptyList(),
    val finishedMessage: String? = null
)

data class LibraryUiState(
    val projects: List<PhotoProject> = emptyList(),
    val albums: List<Album> = emptyList(),
    val presets: List<Preset> = emptyList(),
    val searchQuery: String = "",
    val favoritesOnly: Boolean = false,
    val formatFilter: LibraryFormatFilter = LibraryFormatFilter.ALL,
    val sortOrder: LibrarySortOrder = LibrarySortOrder.MODIFIED_DESC,
    val selectedProjectIds: Set<String> = emptySet(),
    val isImporting: Boolean = false,
    val activeAlbumId: String? = null,
    val activeAlbumName: String? = null,
    val snackbarMessage: String? = null,
    val batchState: BatchOperationState = BatchOperationState()
) {
    val isSelectionMode: Boolean get() = selectedProjectIds.isNotEmpty()
}

class LibraryViewModel(
    private val container: AppContainer
) : ViewModel() {

    private val searchQuery = MutableStateFlow("")
    private val favoritesOnly = MutableStateFlow(false)
    private val formatFilter = MutableStateFlow(LibraryFormatFilter.ALL)
    private val sortOrder = MutableStateFlow(LibrarySortOrder.MODIFIED_DESC)
    private val selectedIds = MutableStateFlow<Set<String>>(emptySet())
    private val isImporting = MutableStateFlow(false)
    private val activeAlbumId = MutableStateFlow<String?>(null)
    private val snackbarMessage = MutableStateFlow<String?>(null)
    private val batchState = MutableStateFlow(BatchOperationState())
    private val _hdrMergeState = MutableStateFlow(HdrMergeUiState())
    val hdrMergeState: StateFlow<HdrMergeUiState> = _hdrMergeState.asStateFlow()

    private var batchJob: Job? = null
    private var hdrMergeJob: Job? = null

    val copiedAdjustments: StateFlow<AdjustmentSettings?> = container.copiedAdjustments

    val uiState: StateFlow<LibraryUiState> = combine(
        container.projectRepository.allProjects,
        container.projectRepository.allAlbums,
        container.presetRepository.allPresets,
        combine(searchQuery, favoritesOnly, formatFilter, sortOrder, selectedIds) { q, fav, fmt, sort, sel ->
            FilterParams(q, fav, fmt, sort, sel)
        },
        combine(activeAlbumId, snackbarMessage, batchState, isImporting) { alb, msg, batch, imp ->
            ExtraParams(alb, msg, batch, imp)
        }
    ) { allProjects, albums, presets, filter, extra ->
        val filtered = allProjects
            .filter { proj ->
                val matchesFormat = when (filter.formatFilter) {
                    LibraryFormatFilter.ALL -> true
                    LibraryFormatFilter.RAW_DNG -> proj.original.isRaw ||
                        proj.original.fileFormatLabel.equals("DNG", ignoreCase = true) ||
                        proj.original.fileFormatLabel.equals("RAW", ignoreCase = true)
                    LibraryFormatFilter.ULTRA_HDR -> proj.original.hdrMetadata?.isUltraHdr == true ||
                        proj.original.hdrMetadata?.sourceKind == com.example.domain.model.HdrSourceKind.HDR_MERGED_RADIANCE ||
                        !proj.adjustments.hdr.hdrAssetId.isNullOrBlank()
                    LibraryFormatFilter.JPEG -> !proj.original.isRaw && (
                        proj.original.fileFormatLabel.equals("JPEG", ignoreCase = true) ||
                            proj.original.fileFormatLabel.equals("JPG", ignoreCase = true) ||
                            proj.original.mimeType.contains("jpeg", ignoreCase = true)
                        )
                    LibraryFormatFilter.HEIC -> !proj.original.isRaw && (
                        proj.original.fileFormatLabel.equals("HEIC", ignoreCase = true) ||
                            proj.original.fileFormatLabel.equals("HEIF", ignoreCase = true) ||
                            proj.original.mimeType.contains("heic", ignoreCase = true) ||
                            proj.original.mimeType.contains("heif", ignoreCase = true)
                        )
                    LibraryFormatFilter.PNG -> !proj.original.isRaw && (
                        proj.original.fileFormatLabel.equals("PNG", ignoreCase = true) ||
                            proj.original.mimeType.contains("png", ignoreCase = true)
                        )
                }
                matchesFormat &&
                    (!filter.favoritesOnly || proj.isFavorite) &&
                    (filter.searchQuery.isBlank() ||
                        proj.original.displayName.contains(filter.searchQuery, ignoreCase = true))
            }
            .let { list ->
                when (filter.sortOrder) {
                    LibrarySortOrder.MODIFIED_DESC -> list.sortedByDescending { it.modifiedAt }
                    LibrarySortOrder.CREATED_DESC -> list.sortedByDescending { it.createdAt }
                    LibrarySortOrder.NAME_ASC -> list.sortedBy { it.original.displayName.lowercase() }
                }
            }
        val activeAlbum = albums.find { it.id == extra.activeAlbumId }
        LibraryUiState(
            projects = filtered,
            albums = albums,
            presets = presets,
            searchQuery = filter.searchQuery,
            favoritesOnly = filter.favoritesOnly,
            formatFilter = filter.formatFilter,
            sortOrder = filter.sortOrder,
            selectedProjectIds = filter.selectedIds,
            isImporting = extra.isImporting,
            activeAlbumId = extra.activeAlbumId,
            activeAlbumName = activeAlbum?.name,
            snackbarMessage = extra.snackbarMessage,
            batchState = extra.batchState
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = LibraryUiState()
    )

    fun observeAlbumProjects(albumId: String): StateFlow<List<PhotoProject>> =
        container.projectRepository.observeProjectsInAlbum(albumId)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun updateSearch(query: String) {
        searchQuery.value = query
    }

    fun setFavoritesOnly(onlyFavs: Boolean) {
        favoritesOnly.value = onlyFavs
    }

    fun setFormatFilter(filter: LibraryFormatFilter) {
        formatFilter.value = filter
    }

    fun setSortOrder(order: LibrarySortOrder) {
        sortOrder.value = order
    }

    fun toggleSelection(projectId: String) {
        selectedIds.update { current ->
            if (projectId in current) current - projectId else current + projectId
        }
    }

    fun clearSelection() {
        selectedIds.value = emptySet()
    }

    fun selectAllVisible() {
        selectedIds.value = uiState.value.projects.map { it.id }.toSet()
    }

    fun clearSnackbar() {
        snackbarMessage.value = null
    }

    fun postMessage(message: String) {
        snackbarMessage.value = message
    }

    fun importPhotos(uris: List<Uri>, onSingleImported: ((String) -> Unit)? = null) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            isImporting.value = true
            try {
                val created = container.projectRepository.importPhotos(uris)
                if (created.size == 1 && onSingleImported != null) {
                    onSingleImported(created.first().id)
                } else if (created.isNotEmpty()) {
                    snackbarMessage.value = "${created.size} foto(s) importada(s) com sucesso."
                } else {
                    snackbarMessage.value = "Nenhuma fotografia pôde ser importada."
                }
            } catch (t: Throwable) {
                snackbarMessage.value = "Erro ao importar imagem: ${t.localizedMessage ?: "formato não suportado"}"
            } finally {
                isImporting.value = false
            }
        }
    }

    fun createCameraOutputUri(context: Context): Uri {
        val dir = File(context.cacheDir, "captures").apply { mkdirs() }
        val file = File(dir, "PHStudio_${System.currentTimeMillis()}.jpg")
        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }

    fun toggleFavorite(project: PhotoProject) {
        viewModelScope.launch {
            container.projectRepository.setFavorite(project.id, !project.isFavorite)
        }
    }

    fun duplicateProject(projectId: String) {
        viewModelScope.launch {
            val copy = container.projectRepository.duplicateProject(projectId)
            if (copy != null) {
                snackbarMessage.value = "Projeto duplicado."
            }
        }
    }

    fun deleteSelectedProjects() {
        val ids = selectedIds.value.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            container.projectRepository.deleteProjects(ids)
            selectedIds.value = emptySet()
            snackbarMessage.value = "${ids.size} projeto(s) excluído(s). As fotos originais foram mantidas."
        }
    }

    fun createAlbum(name: String) {
        if (name.isBlank()) return
        viewModelScope.launch {
            container.projectRepository.createAlbum(name)
            snackbarMessage.value = "Álbum \"$name\" criado."
        }
    }

    fun renameAlbum(albumId: String, newName: String) {
        if (newName.isBlank()) return
        viewModelScope.launch {
            container.projectRepository.renameAlbum(albumId, newName)
        }
    }

    fun deleteAlbum(albumId: String) {
        viewModelScope.launch {
            container.projectRepository.deleteAlbum(albumId)
            snackbarMessage.value = "Álbum removido."
        }
    }

    fun addSelectedToAlbum(albumId: String) {
        val ids = selectedIds.value.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            container.projectRepository.addProjectsToAlbum(ids, albumId)
            selectedIds.value = emptySet()
            snackbarMessage.value = "${ids.size} foto(s) adicionada(s) ao álbum."
        }
    }

    fun batchApplyPreset(preset: Preset, categories: Set<SyncCategory>) {
        val ids = selectedIds.value.toList()
        if (ids.isEmpty()) return
        batchJob?.cancel()
        batchJob = viewModelScope.launch {
            batchState.value = BatchOperationState(
                isRunning = true,
                title = "Aplicando \"${preset.name}\" em lote…",
                completed = 0,
                total = ids.size
            )
            try {
                container.projectRepository.batchApplyAdjustments(
                    projectIds = ids,
                    sourceAdjustments = preset.adjustments.copy(appliedPresetId = preset.id),
                    categories = categories
                ) { done, total ->
                    batchState.update { it.copy(completed = done, total = total) }
                }
                selectedIds.value = emptySet()
                batchState.value = BatchOperationState(
                    isRunning = false,
                    finishedMessage = "Predefinição aplicada em ${ids.size} foto(s)."
                )
            } catch (_: CancellationException) {
                batchState.value = BatchOperationState(
                    isRunning = false,
                    finishedMessage = "Operação em lote cancelada."
                )
            }
        }
    }

    fun batchSyncCopiedSettings(categories: Set<SyncCategory>) {
        val copied = container.copiedAdjustments.value ?: return
        val ids = selectedIds.value.toList()
        if (ids.isEmpty()) return
        batchJob?.cancel()
        batchJob = viewModelScope.launch {
            batchState.value = BatchOperationState(
                isRunning = true,
                title = "Sincronizando ajustes em lote…",
                completed = 0,
                total = ids.size
            )
            try {
                container.projectRepository.batchApplyAdjustments(
                    projectIds = ids,
                    sourceAdjustments = copied,
                    categories = categories
                ) { done, total ->
                    batchState.update { it.copy(completed = done, total = total) }
                }
                selectedIds.value = emptySet()
                batchState.value = BatchOperationState(
                    isRunning = false,
                    finishedMessage = "Ajustes sincronizados em ${ids.size} foto(s)."
                )
            } catch (_: CancellationException) {
                batchState.value = BatchOperationState(
                    isRunning = false,
                    finishedMessage = "Sincronização cancelada."
                )
            }
        }
    }

    fun batchExportSelected() {
        val ids = selectedIds.value.toList()
        if (ids.isEmpty()) return
        batchJob?.cancel()
        batchJob = viewModelScope.launch {
            val prefs = container.preferencesRepository.preferences.first()
            val exportSettings = ExportSettings(
                format = prefs.defaultExportFormat,
                quality = prefs.defaultExportQuality,
                resolutionPreset = prefs.defaultExportResolution,
                preserveExif = prefs.preserveExifByDefault,
                stripGps = prefs.stripGpsByDefault
            )
            batchState.value = BatchOperationState(
                isRunning = true,
                title = "Exportando ${ids.size} foto(s) para a Galeria…",
                completed = 0,
                total = ids.size
            )
            val errors = mutableListOf<String>()
            var exportedCount = 0
            try {
                ids.forEachIndexed { idx, id ->
                    coroutineContext.ensureActive()
                    val proj = container.projectRepository.getProject(id)
                    if (proj != null) {
                        val result = container.imageExporter.exportToGallery(
                            project = proj,
                            adjustments = proj.adjustments,
                            settings = exportSettings
                        )
                        result.onSuccess { exportedCount++ }
                            .onFailure { err ->
                                errors.add("${proj.original.displayName}: ${err.localizedMessage ?: "Erro"}")
                            }
                    }
                    batchState.update { it.copy(completed = idx + 1, errors = errors.toList()) }
                }
                selectedIds.value = emptySet()
                batchState.value = BatchOperationState(
                    isRunning = false,
                    completed = ids.size,
                    total = ids.size,
                    errors = errors,
                    finishedMessage = if (errors.isEmpty()) {
                        "$exportedCount foto(s) exportada(s) para Pictures/PH Studio."
                    } else {
                        "$exportedCount exportada(s), ${errors.size} com falha."
                    }
                )
            } catch (_: CancellationException) {
                batchState.value = BatchOperationState(
                    isRunning = false,
                    finishedMessage = "Exportação em lote cancelada ($exportedCount concluída(s))."
                )
            }
        }
    }

    fun cancelBatchOperation() {
        batchJob?.cancel()
    }

    fun dismissBatchStatus() {
        batchState.value = BatchOperationState()
    }

    // =========================================================================
    // PH Studio 1.7: Guided HDR Exposure Merging ("Mesclar HDR")
    // =========================================================================

    fun resetHdrMerge() {
        hdrMergeJob?.cancel()
        _hdrMergeState.value = HdrMergeUiState()
    }

    fun selectHdrMergeUris(uris: List<Uri>) {
        val limited = uris.take(5)
        _hdrMergeState.update {
            it.copy(
                selectedUris = limited,
                inspectedSources = emptyList(),
                mergeResult = null,
                errorMessage = null,
                isInspecting = limited.isNotEmpty()
            )
        }
        if (limited.isEmpty()) return
        viewModelScope.launch {
            val inspected = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                limited.mapIndexed { idx, uri ->
                    com.example.hdr.HdrExposureMergeEngine.inspectBracketMetadata(
                        context = container.appContext,
                        uri = uri,
                        displayName = "Exposição ${idx + 1}"
                    )
                }
            }
            val err = if (limited.size < 2) {
                "Selecione entre 2 e 5 fotografias da mesma cena em exposições diferentes."
            } else null
            _hdrMergeState.update {
                it.copy(
                    inspectedSources = inspected,
                    isInspecting = false,
                    errorMessage = err
                )
            }
        }
    }

    fun updateHdrMergeSettings(settings: com.example.domain.model.HdrExposureMergeSettings) {
        _hdrMergeState.update { it.copy(settings = settings, mergeResult = null, errorMessage = null) }
    }

    fun updateHdrMergeProjectName(name: String) {
        _hdrMergeState.update { it.copy(projectName = name) }
    }

    fun runHdrMerge() {
        val cur = _hdrMergeState.value
        if (cur.inspectedSources.size < 2) {
            _hdrMergeState.update { it.copy(errorMessage = "Selecione pelo menos 2 fotografias.") }
            return
        }
        hdrMergeJob?.cancel()
        hdrMergeJob = viewModelScope.launch {
            _hdrMergeState.update {
                it.copy(
                    isMerging = true,
                    progress = 0.05f,
                    statusText = "Alinhando imagens…",
                    errorMessage = null,
                    mergeResult = null
                )
            }
            try {
                val result = com.example.hdr.HdrExposureMergeEngine.mergeFromUris(
                    context = container.appContext,
                    sources = cur.inspectedSources,
                    settings = cur.settings,
                    maxLongEdge = 1600,
                    onStageProgress = { label, frac ->
                        _hdrMergeState.update { it.copy(progress = frac, statusText = label) }
                    }
                )
                val updatedSources = cur.inspectedSources.mapIndexed { idx, src ->
                    val diag = result.brackets.find { it.sourceIndex == idx }
                    if (diag != null) src.copy(relativeEv = diag.relativeEv) else src
                }
                _hdrMergeState.update {
                    it.copy(
                        isMerging = false,
                        progress = 1f,
                        statusText = "Mesclagem concluída",
                        mergeResult = result,
                        inspectedSources = updatedSources
                    )
                }
            } catch (_: CancellationException) {
                _hdrMergeState.update {
                    it.copy(
                        isMerging = false,
                        progress = 0f,
                        statusText = "",
                        errorMessage = "Mesclagem HDR cancelada."
                    )
                }
            } catch (t: Throwable) {
                _hdrMergeState.update {
                    it.copy(
                        isMerging = false,
                        progress = 0f,
                        statusText = "",
                        errorMessage = t.localizedMessage ?: "Não foi possível mesclar as exposições selecionadas."
                    )
                }
            }
        }
    }

    fun cancelHdrMerge() {
        hdrMergeJob?.cancel()
    }

    fun saveHdrMergeProject(onCreated: (String) -> Unit) {
        val cur = _hdrMergeState.value
        val result = cur.mergeResult ?: return
        viewModelScope.launch {
            try {
                val created = container.projectRepository.createProjectFromHdrMerge(
                    displayName = cur.projectName.trim().ifEmpty { "Mesclagem HDR" },
                    mergeResult = result
                )
                _hdrMergeState.value = HdrMergeUiState()
                snackbarMessage.value = "Projeto HDR \"${created.original.displayName}\" salvo."
                onCreated(created.id)
            } catch (t: Throwable) {
                _hdrMergeState.update {
                    it.copy(errorMessage = "Erro ao salvar projeto HDR: ${t.localizedMessage ?: "falha de armazenamento"}")
                }
            }
        }
    }

    private data class FilterParams(
        val searchQuery: String,
        val favoritesOnly: Boolean,
        val formatFilter: LibraryFormatFilter,
        val sortOrder: LibrarySortOrder,
        val selectedIds: Set<String>
    )

    private data class ExtraParams(
        val activeAlbumId: String?,
        val snackbarMessage: String?,
        val batchState: BatchOperationState,
        val isImporting: Boolean
    )

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    LibraryViewModel(container) as T
            }
    }
}
