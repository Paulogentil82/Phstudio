package com.example.gallery

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items as lazyItems
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.HdrOn
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.R
import com.example.domain.model.LibraryFormatFilter
import com.example.domain.model.LibrarySortOrder
import com.example.domain.model.PhotoProject
import com.example.ui.theme.NumericReadoutStyle
import java.io.File

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen(
    viewModel: LibraryViewModel,
    onOpenEditor: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val hdrMergeState by viewModel.hdrMergeState.collectAsStateWithLifecycle()
    val copiedAdjustments by viewModel.copiedAdjustments.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var showSearchBar by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showBatchDialog by remember { mutableStateOf(false) }
    var showAddToAlbumDialog by remember { mutableStateOf(false) }
    var showHdrMergeDialog by remember { mutableStateOf(false) }
    var pendingCameraUri by remember { mutableStateOf<Uri?>(null) }

    val multiPhotoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 30)
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.importPhotos(uris) { singleId ->
                onOpenEditor(singleId)
            }
        }
    }

    // Zero-permission SAF picker for RAW/DNG files (Google Play compliant)
    val rawDocumentPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.importPhotos(uris) { singleId ->
                onOpenEditor(singleId)
            }
        }
    }

    val takePictureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        val uri = pendingCameraUri
        if (success && uri != null) {
            viewModel.importPhotos(listOf(uri)) { singleId ->
                onOpenEditor(singleId)
            }
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            val uri = viewModel.createCameraOutputUri(context)
            pendingCameraUri = uri
            takePictureLauncher.launch(uri)
        } else {
            viewModel.postMessage(context.getString(R.string.error_permission_camera))
        }
    }

    fun launchCamera() {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            val uri = viewModel.createCameraOutputUri(context)
            pendingCameraUri = uri
            takePictureLauncher.launch(uri)
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        if (uiState.isSelectionMode) {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.library_selected_count, uiState.selectedProjectIds.size),
                        style = MaterialTheme.typography.titleMedium
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = { viewModel.clearSelection() },
                        modifier = Modifier.testTag("library_clear_selection")
                    ) {
                        Icon(Icons.Default.Close, contentDescription = stringResource(R.string.action_cancel))
                    }
                },
                actions = {
                    IconButton(
                        onClick = { viewModel.selectAllVisible() },
                        modifier = Modifier.testTag("library_select_all")
                    ) {
                        Icon(Icons.Default.SelectAll, contentDescription = "Selecionar todas")
                    }
                    IconButton(
                        onClick = { showBatchDialog = true },
                        modifier = Modifier.testTag("library_batch_edit")
                    ) {
                        Icon(Icons.Default.AutoFixHigh, contentDescription = stringResource(R.string.action_batch_edit))
                    }
                    IconButton(
                        onClick = { viewModel.batchExportSelected() },
                        modifier = Modifier.testTag("library_batch_export")
                    ) {
                        Icon(Icons.Default.FileDownload, contentDescription = stringResource(R.string.action_export))
                    }
                    IconButton(
                        onClick = { showAddToAlbumDialog = true },
                        modifier = Modifier.testTag("library_add_album")
                    ) {
                        Icon(Icons.Default.CreateNewFolder, contentDescription = stringResource(R.string.action_add_to_album))
                    }
                    IconButton(
                        onClick = { showDeleteDialog = true },
                        modifier = Modifier.testTag("library_delete_selected")
                    ) {
                        Icon(
                            Icons.Default.Delete,
                            contentDescription = stringResource(R.string.action_delete),
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                )
            )
        } else {
            var showMoreActions by remember { mutableStateOf(false) }
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "PH",
                            maxLines = 1,
                            softWrap = false,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "STUDIO",
                            maxLines = 1,
                            softWrap = false,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = { showSearchBar = !showSearchBar },
                        modifier = Modifier.testTag("library_search_toggle")
                    ) {
                        Icon(Icons.Default.Search, contentDescription = stringResource(R.string.library_search_hint))
                    }
                    Box {
                        IconButton(
                            onClick = { showSortMenu = true },
                            modifier = Modifier.testTag("library_sort_button")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = stringResource(R.string.library_sort))
                        }
                        DropdownMenu(
                            expanded = showSortMenu,
                            onDismissRequest = { showSortMenu = false }
                        ) {
                            LibrarySortOrder.entries.forEach { order ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = order.labelPt,
                                            color = if (order == uiState.sortOrder) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            }
                                        )
                                    },
                                    onClick = {
                                        viewModel.setSortOrder(order)
                                        showSortMenu = false
                                    }
                                )
                            }
                        }
                    }
                    IconButton(
                        onClick = {
                            multiPhotoPicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        modifier = Modifier.testTag("library_import_button")
                    ) {
                        Icon(
                            Icons.Default.AddPhotoAlternate,
                            contentDescription = stringResource(R.string.library_import_photo),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    Box {
                        IconButton(onClick = { showMoreActions = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.library_more_actions))
                        }
                        DropdownMenu(expanded = showMoreActions, onDismissRequest = { showMoreActions = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.library_capture_photo)) },
                                leadingIcon = { Icon(Icons.Default.CameraAlt, contentDescription = null) },
                                modifier = Modifier.testTag("library_camera_button"),
                                onClick = { showMoreActions = false; launchCamera() }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.hdr_merge_title)) },
                                leadingIcon = { Icon(Icons.Default.HdrOn, contentDescription = null, tint = Color(0xFF38BDF8)) },
                                modifier = Modifier.testTag("library_hdr_merge_button"),
                                onClick = {
                                    showMoreActions = false
                                    viewModel.resetHdrMerge()
                                    showHdrMergeDialog = true
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.library_import_raw)) },
                                leadingIcon = { Icon(Icons.Default.FileOpen, contentDescription = null, tint = Color(0xFFF59E0B)) },
                                modifier = Modifier.testTag("library_import_raw_button"),
                                onClick = { showMoreActions = false; rawDocumentPicker.launch(arrayOf("*/*")) }
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        }

        // Collapsible search field
        AnimatedVisibility(visible = showSearchBar) {
            OutlinedTextField(
                value = uiState.searchQuery,
                onValueChange = { viewModel.updateSearch(it) },
                placeholder = { Text(stringResource(R.string.library_search_hint)) },
                singleLine = true,
                trailingIcon = {
                    if (uiState.searchQuery.isNotEmpty()) {
                        IconButton(onClick = { viewModel.updateSearch("") }) {
                            Icon(Icons.Default.Close, contentDescription = "Limpar busca")
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .testTag("library_search_input")
            )
        }

        // Compact filter bar: favorites + count
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilterChip(
                selected = !uiState.favoritesOnly,
                onClick = { viewModel.setFavoritesOnly(false) },
                label = { Text(stringResource(R.string.library_all_photos)) },
                modifier = Modifier.testTag("filter_all_chip")
            )
            FilterChip(
                selected = uiState.favoritesOnly,
                onClick = { viewModel.setFavoritesOnly(true) },
                label = { Text(stringResource(R.string.library_favorites_only)) },
                leadingIcon = {
                    Icon(
                        if (uiState.favoritesOnly) Icons.Default.Favorite else Icons.Outlined.FavoriteBorder,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                },
                modifier = Modifier.testTag("filter_favorites_chip")
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = "${uiState.projects.size} foto(s)",
                style = NumericReadoutStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Format filter chips (Todas, RAW/DNG, JPEG, HEIC, PNG)
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.testTag("library_format_filter_row")
        ) {
            lazyItems(LibraryFormatFilter.entries) { fmt ->
                FilterChip(
                    selected = uiState.formatFilter == fmt,
                    onClick = { viewModel.setFormatFilter(fmt) },
                    label = { Text(fmt.labelPt, style = MaterialTheme.typography.labelSmall) },
                    modifier = Modifier.testTag("filter_format_${fmt.name.lowercase()}")
                )
            }
        }

        if (uiState.isImporting) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        // Batch progress banner
        if (uiState.batchState.isRunning || uiState.batchState.finishedMessage != null) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                shape = RoundedCornerShape(8.dp)
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = uiState.batchState.finishedMessage ?: uiState.batchState.title,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        if (uiState.batchState.isRunning) {
                            TextButton(onClick = { viewModel.cancelBatchOperation() }) {
                                Text(stringResource(R.string.action_cancel))
                            }
                        } else {
                            TextButton(onClick = { viewModel.dismissBatchStatus() }) {
                                Text("OK")
                            }
                        }
                    }
                    if (uiState.batchState.isRunning && uiState.batchState.total > 0) {
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(
                            progress = { uiState.batchState.completed.toFloat() / uiState.batchState.total.toFloat() },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        if (uiState.projects.isEmpty() && !uiState.isImporting) {
            EmptyLibraryState(
                onImportClick = {
                    multiPhotoPicker.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                },
                onImportRawClick = { rawDocumentPicker.launch(arrayOf("*/*")) },
                onCameraClick = { launchCamera() }
            )
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 118.dp),
                contentPadding = PaddingValues(8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("library_photo_grid")
            ) {
                items(uiState.projects, key = { it.id }) { project ->
                    val isSelected = project.id in uiState.selectedProjectIds
                    PhotoGridCell(
                        project = project,
                        isSelected = isSelected,
                        isSelectionMode = uiState.isSelectionMode,
                        onClick = {
                            if (uiState.isSelectionMode) {
                                viewModel.toggleSelection(project.id)
                            } else {
                                onOpenEditor(project.id)
                            }
                        },
                        onLongClick = { viewModel.toggleSelection(project.id) },
                        onToggleFavorite = { viewModel.toggleFavorite(project) }
                    )
                }
            }
        }
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text(stringResource(R.string.delete_project_title)) },
            text = { Text(stringResource(R.string.delete_project_message)) },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteSelectedProjects()
                        showDeleteDialog = false
                    },
                    modifier = Modifier.testTag("confirm_delete_projects")
                ) {
                    Text(stringResource(R.string.action_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    if (showBatchDialog) {
        BatchEditDialog(
            selectedCount = uiState.selectedProjectIds.size,
            presets = uiState.presets,
            hasCopiedAdjustments = copiedAdjustments != null,
            onApplyPreset = { preset, categories ->
                viewModel.batchApplyPreset(preset, categories)
                showBatchDialog = false
            },
            onSyncCopied = { categories ->
                viewModel.batchSyncCopiedSettings(categories)
                showBatchDialog = false
            },
            onDismiss = { showBatchDialog = false }
        )
    }

    if (showAddToAlbumDialog) {
        AddToAlbumDialog(
            albums = uiState.albums,
            onSelectAlbum = { albumId ->
                viewModel.addSelectedToAlbum(albumId)
                showAddToAlbumDialog = false
            },
            onCreateAlbum = { name ->
                viewModel.createAlbum(name)
            },
            onDismiss = { showAddToAlbumDialog = false }
        )
    }

    if (showHdrMergeDialog) {
        HdrMergeDialog(
            state = hdrMergeState,
            onSelectUris = { viewModel.selectHdrMergeUris(it) },
            onUpdateSettings = { viewModel.updateHdrMergeSettings(it) },
            onUpdateProjectName = { viewModel.updateHdrMergeProjectName(it) },
            onRunMerge = { viewModel.runHdrMerge() },
            onCancelMerge = { viewModel.cancelHdrMerge() },
            onSaveProject = { onCreated -> viewModel.saveHdrMergeProject(onCreated) },
            onOpenCreatedProject = { newId ->
                showHdrMergeDialog = false
                onOpenEditor(newId)
            },
            onDismiss = {
                viewModel.resetHdrMerge()
                showHdrMergeDialog = false
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PhotoGridCell(
    project: PhotoProject,
    isSelected: Boolean,
    isSelectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onToggleFavorite: () -> Unit
) {
    val context = LocalContext.current
    val imageModel = remember(project.thumbnailPath, project.original.uriString) {
        val thumbFile = project.thumbnailPath?.let { File(it) }
        if (thumbFile != null && thumbFile.exists()) thumbFile else Uri.parse(project.original.uriString)
    }
    val hasEdits = !project.adjustments.isNeutral()

    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(4.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .then(
                if (isSelected) {
                    Modifier.border(2.5.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(4.dp))
                } else {
                    Modifier
                }
            )
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
            .testTag("photo_grid_item_${project.id}")
    ) {
        AsyncImage(
            model = ImageRequest.Builder(context)
                .data(imageModel)
                .crossfade(true)
                .build(),
            contentDescription = project.original.displayName,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )

        // Subtle bottom gradient scrim for metadata readability
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.65f))
                    )
                )
        )

        // Top-start RAW/DNG + Edited indicator badges
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (project.original.isRaw) {
                val badgeLabel = buildString {
                    append(project.original.rawMetadata?.format?.badgeText ?: project.original.fileFormatLabel)
                    project.original.rawMetadata?.bitDepth?.let { bits ->
                        append(" ${bits}b")
                    }
                }
                Box(
                    modifier = Modifier
                        .background(Color(0xD9F59E0B), RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = badgeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.Black
                    )
                }
            }
            val hdrMeta = project.original.hdrMetadata
            if (hdrMeta?.isUltraHdr == true ||
                hdrMeta?.sourceKind == com.example.domain.model.HdrSourceKind.HDR_MERGED_RADIANCE ||
                !project.adjustments.hdr.hdrAssetId.isNullOrBlank()
            ) {
                Box(
                    modifier = Modifier
                        .background(Color(0xD90284C7), RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = if (hdrMeta?.isUltraHdr == true) "Ultra HDR" else "HDR",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White
                    )
                }
            }
            if (hasEdits) {
                Box(
                    modifier = Modifier
                        .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                ) {
                    Icon(
                        Icons.Default.Tune,
                        contentDescription = "Editada",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(12.dp)
                    )
                }
            }
        }

        // Selection or favorite indicator
        if (isSelectionMode) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(
                        if (isSelected) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = 0.55f)
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (isSelected) {
                    Icon(
                        Icons.Default.CheckCircle,
                        contentDescription = "Selecionada",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        } else {
            IconButton(
                onClick = onToggleFavorite,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(34.dp)
            ) {
                Icon(
                    imageVector = if (project.isFavorite) Icons.Default.Favorite else Icons.Outlined.FavoriteBorder,
                    contentDescription = "Favoritar",
                    tint = if (project.isFavorite) Color(0xFFEF4444) else Color.White.copy(alpha = 0.85f),
                    modifier = Modifier.size(16.dp)
                )
            }
        }

        Text(
            text = project.original.displayName.substringBeforeLast('.'),
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(horizontal = 6.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun EmptyLibraryState(
    onImportClick: () -> Unit,
    onImportRawClick: () -> Unit,
    onCameraClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.PhotoLibrary,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(34.dp)
                )
            }
            Text(
                text = stringResource(R.string.library_empty_title),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = stringResource(R.string.library_empty_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = onImportClick,
                    modifier = Modifier.testTag("empty_import_button")
                ) {
                    Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.library_import_photo))
                }
                OutlinedButton(
                    onClick = onCameraClick,
                    modifier = Modifier.testTag("empty_camera_button")
                ) {
                    Icon(Icons.Default.CameraAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.library_capture_photo))
                }
            }
            OutlinedButton(
                onClick = onImportRawClick,
                modifier = Modifier.testTag("empty_import_raw_button")
            ) {
                Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.library_import_raw))
            }
        }
    }
}
