package com.example.data.repository

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.example.data.database.AlbumDao
import com.example.data.database.AlbumEntity
import com.example.data.database.PhotoProjectDao
import com.example.data.database.PhotoProjectEntity
import com.example.data.database.ProjectAlbumCrossRef
import com.example.data.database.ProjectVersionDao
import com.example.data.database.ProjectVersionEntity
import com.example.data.serialization.AdjustmentJsonSerializer
import com.example.domain.model.AdjustmentSettings
import com.example.domain.model.Album
import com.example.domain.model.EditHistory
import com.example.domain.model.EditHistoryEntry
import com.example.domain.model.OriginalImageReference
import com.example.domain.model.PhotoProject
import com.example.domain.model.ProjectVersion
import com.example.domain.model.SyncCategory
import com.example.imageprocessing.ImageDecoderUtil
import com.example.imageprocessing.ImageProcessingEngine
import com.example.raw.RawDevelopmentSettings
import com.example.raw.RawImageDecoder
import com.example.raw.RawProcessingEngine
import com.example.raw.UnsupportedRawFormatException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

class ProjectRepository(
    private val context: Context,
    private val projectDao: PhotoProjectDao,
    private val albumDao: AlbumDao,
    private val versionDao: ProjectVersionDao,
    private val serializer: AdjustmentJsonSerializer,
    private val engine: ImageProcessingEngine,
    private val hdrAssetStore: com.example.hdr.HdrAssetStore? = null
) {

    val allProjects: Flow<List<PhotoProject>> = projectDao.observeAllProjects().map { list ->
        list.map { it.toDomain() }
    }

    val allAlbums: Flow<List<Album>> = combine(
        albumDao.observeAllAlbums(),
        albumDao.observeAllCrossRefs(),
        projectDao.observeAllProjects()
    ) { albums, refs, projects ->
        val projectMap = projects.associateBy { it.id }
        albums.map { album ->
            val members = refs.filter { it.albumId == album.id }.mapNotNull { projectMap[it.projectId] }
            val cover = members.maxByOrNull { it.modifiedAt }?.let { it.thumbnailPath ?: it.originalUri }
            Album(
                id = album.id,
                name = album.name,
                createdAt = album.createdAt,
                photoCount = members.size,
                coverUri = cover
            )
        }
    }

    fun observeProject(projectId: String): Flow<PhotoProject?> =
        projectDao.observeProjectById(projectId).map { it?.toDomain() }

    fun observeProjectsInAlbum(albumId: String): Flow<List<PhotoProject>> =
        albumDao.observeProjectsInAlbum(albumId).map { list -> list.map { it.toDomain() } }

    fun observeVersions(projectId: String): Flow<List<ProjectVersion>> =
        versionDao.observeVersionsForProject(projectId).map { list ->
            list.map {
                ProjectVersion(
                    id = it.id,
                    projectId = it.projectId,
                    name = it.name,
                    createdAt = it.createdAt,
                    adjustments = serializer.deserializeAdjustments(it.adjustmentsJson)
                )
            }
        }

    suspend fun getProject(projectId: String): PhotoProject? =
        projectDao.getProjectById(projectId)?.toDomain()

    suspend fun importPhotos(uris: List<Uri>): List<PhotoProject> = withContext(Dispatchers.IO) {
        val created = mutableListOf<PhotoProject>()
        val now = System.currentTimeMillis()
        for (uri in uris) {
            val id = UUID.randomUUID().toString()
            val durableUri = ImageDecoderUtil.ensureDurableOriginalUri(context, uri, id)
            val basicMeta = ImageDecoderUtil.queryMetadata(context, durableUri)

            // Inspect whether this file is a RAW/DNG capture
            val maybeRaw = RawImageDecoder.isRawFilenameOrMime(basicMeta.displayName, basicMeta.mimeType) ||
                durableUri.toString().endsWith(".dng", ignoreCase = true)

            if (maybeRaw) {
                val compat = RawImageDecoder.inspectUri(context, durableUri, basicMeta.displayName)
                if (compat.isRawFile) {
                    if (!compat.isDecodable || compat.metadata == null) {
                        throw UnsupportedRawFormatException(
                            format = compat.format,
                            compression = compat.compression,
                            message = compat.unsupportedReasonPt ?: compat.summaryPt
                        )
                    }
                    val rawMeta = compat.metadata
                    val initialAdj = AdjustmentSettings(
                        rawDevelopment = RawDevelopmentSettings.fromMetadataDefaults(rawMeta)
                    )
                    val initialHistory = EditHistory(
                        entries = listOf(EditHistoryEntry(label = "Revelação RAW inicial", timestamp = now, adjustments = initialAdj)),
                        currentIndex = 0
                    )
                    val thumbPath = generateThumbnailFile(
                        projectId = id,
                        originalUri = durableUri,
                        adjustments = initialAdj,
                        isRaw = true,
                        allowFastEmbeddedLibraryThumb = true
                    )
                    val entity = PhotoProjectEntity(
                        id = id,
                        originalUri = durableUri.toString(),
                        displayName = basicMeta.displayName,
                        mimeType = basicMeta.mimeType.ifBlank { "image/x-adobe-dng" },
                        width = rawMeta.effectiveWidth,
                        height = rawMeta.effectiveHeight,
                        fileSizeBytes = basicMeta.fileSizeBytes,
                        adjustmentsJson = serializer.serializeAdjustments(initialAdj),
                        isFavorite = false,
                        createdAt = now,
                        modifiedAt = now,
                        thumbnailPath = thumbPath,
                        historyJson = serializer.serializeHistory(initialHistory),
                        historyIndex = 0,
                        isRaw = true,
                        rawMetadataJson = serializer.serializeRawMetadata(rawMeta),
                        fileFormatLabel = rawMeta.format.badgeText
                    )
                    projectDao.upsertProject(entity)
                    created.add(entity.toDomain())
                    continue
                }
            }

            if (basicMeta.width <= 0 || basicMeta.height <= 0) {
                if (durableUri != uri && durableUri.scheme == "file") {
                    durableUri.path?.let { File(it).delete() }
                }
                throw java.io.IOException("Não foi possível ler a fotografia. Verifique o formato e se o arquivo está íntegro.")
            }

            var formatLabel = inferStandardFormatLabel(basicMeta.displayName, basicMeta.mimeType)
            var initialAdj = AdjustmentSettings()

            // Inspect genuine binary Ultra HDR gain map & embedded ICC profile for JPEG files
            if (formatLabel == "JPEG") {
                val jpegBytes = runCatching {
                    ImageDecoderUtil.openStream(context, durableUri)?.use { ImageDecoderUtil.readBounded(it, 32 * 1024 * 1024) }
                }.getOrNull()
                if (jpegBytes != null && jpegBytes.isNotEmpty()) {
                    val hdrInfo = com.example.hdr.UltraHdrCodec.inspectJpegBytes(jpegBytes)
                    if (hdrInfo.isUltraHdr && hdrInfo.hasGainMap) {
                        formatLabel = "Ultra HDR"
                        initialAdj = initialAdj.copy(
                            hdr = com.example.domain.model.HdrDevelopmentSettings(
                                enabled = true,
                                mode = com.example.domain.model.HdrProcessingMode.HDR,
                                workingColorSpace = if (hdrInfo.detectedColorSpace.isWideGamut) {
                                    hdrInfo.detectedColorSpace
                                } else {
                                    com.example.domain.model.HdrColorSpace.LINEAR_EXTENDED_SRGB
                                },
                                sourceKind = com.example.domain.model.HdrSourceKind.ULTRA_HDR_GAIN_MAP
                            )
                        )
                    } else if (hdrInfo.detectedColorSpace.isWideGamut) {
                        initialAdj = initialAdj.copy(
                            hdr = initialAdj.hdr.copy(
                                workingColorSpace = hdrInfo.detectedColorSpace,
                                sourceKind = com.example.domain.model.HdrSourceKind.WIDE_GAMUT_SDR
                            )
                        )
                    }
                }
            }

            val initialHistory = EditHistory(
                entries = listOf(EditHistoryEntry(label = "Estado inicial", timestamp = now, adjustments = initialAdj)),
                currentIndex = 0
            )
            val thumbPath = generateThumbnailFile(id, durableUri, initialAdj, isRaw = false)
            val entity = PhotoProjectEntity(
                id = id,
                originalUri = durableUri.toString(),
                displayName = basicMeta.displayName,
                mimeType = basicMeta.mimeType,
                width = basicMeta.width,
                height = basicMeta.height,
                fileSizeBytes = basicMeta.fileSizeBytes,
                adjustmentsJson = serializer.serializeAdjustments(initialAdj),
                isFavorite = false,
                createdAt = now,
                modifiedAt = now,
                thumbnailPath = thumbPath,
                historyJson = serializer.serializeHistory(initialHistory),
                historyIndex = 0,
                isRaw = false,
                rawMetadataJson = null,
                fileFormatLabel = formatLabel
            )
            projectDao.upsertProject(entity)
            created.add(entity.toDomain())
        }
        created
    }

    /**
     * Persists a genuine HDR Exposure Merge result as a new non-destructive project:
     * - Stores the full unbounded 32-bit float HDR radiance buffer in [hdrAssetStore]
     * - Writes a genuine Ultra HDR JPEG master into `filesDir/originals/` so thumbnails & exports stay durable
     * - Never modifies any of the user's original bracket photographs!
     */
    suspend fun createProjectFromHdrMerge(
        mergeResult: com.example.hdr.HdrExposureMergeResult,
        displayName: String
    ): PhotoProject = withContext(Dispatchers.IO) {
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val safeBase = displayName.trim().ifEmpty { "HDR_Mesclado_${id.take(6)}" }
        val finalName = if (safeBase.endsWith(".jpg", ignoreCase = true)) safeBase else "$safeBase.jpg"

        val hdrAssetId = hdrAssetStore?.saveFloatHdrAsset(mergeResult.mergedHdrBuffer, preferredId = "hdr_merge_${id.take(10)}")
        val originalsDir = File(context.filesDir, "originals").apply { mkdirs() }
        val masterFile = File(originalsDir, "${id}_ultrahdr.jpg")
        val ultraHdrBytes = com.example.hdr.UltraHdrCodec.encodeUltraHdrJpeg(
            sdrBitmap = mergeResult.previewSdrBitmap,
            gainMap = mergeResult.regeneratedGainMap,
            quality = 95,
            iccProfile = com.example.hdr.IccProfileManager.generateIccProfile(com.example.domain.model.HdrColorSpace.DISPLAY_P3)
        )
        masterFile.writeBytes(ultraHdrBytes)

        val initialAdj = AdjustmentSettings(
            hdr = com.example.domain.model.HdrDevelopmentSettings(
                enabled = true,
                mode = com.example.domain.model.HdrProcessingMode.HDR,
                workingColorSpace = mergeResult.mergedHdrBuffer.colorSpace,
                hdrAssetId = hdrAssetId,
                sourceKind = com.example.domain.model.HdrSourceKind.HDR_MERGED_RADIANCE
            )
        )
        val initialHistory = EditHistory(
            entries = listOf(EditHistoryEntry(label = "Mesclagem HDR inicial", timestamp = now, adjustments = initialAdj)),
            currentIndex = 0
        )
        val thumbFile = File(thumbnailDir(), "${id}_${now}.jpg")
        FileOutputStream(thumbFile).use { out ->
            mergeResult.previewSdrBitmap.compress(Bitmap.CompressFormat.JPEG, 88, out)
        }

        val entity = PhotoProjectEntity(
            id = id,
            originalUri = Uri.fromFile(masterFile).toString(),
            displayName = finalName,
            mimeType = "image/jpeg",
            width = mergeResult.mergedHdrBuffer.width,
            height = mergeResult.mergedHdrBuffer.height,
            fileSizeBytes = masterFile.length(),
            adjustmentsJson = serializer.serializeAdjustments(initialAdj),
            isFavorite = false,
            createdAt = now,
            modifiedAt = now,
            thumbnailPath = thumbFile.absolutePath,
            historyJson = serializer.serializeHistory(initialHistory),
            historyIndex = 0,
            isRaw = false,
            rawMetadataJson = null,
            fileFormatLabel = "Ultra HDR"
        )
        projectDao.upsertProject(entity)
        entity.toDomain()
    }

    /**
     * Collects every HDR asset ID referenced by active projects, undo/redo history, or saved versions
     * so orphan cleanup NEVER breaks any project, history entry, version, or duplicate!
     */
    suspend fun collectAllReferencedHdrAssetIds(): Set<String> = withContext(Dispatchers.IO) {
        val ids = HashSet<String>()
        val projects = projectDao.getAllProjectsOnce()
        for (p in projects) {
            val adj = serializer.deserializeAdjustments(p.adjustmentsJson)
            adj.hdr.hdrAssetId?.takeIf { it.isNotBlank() }?.let { ids.add(it) }
            val hist = serializer.deserializeHistory(p.historyJson, p.historyIndex, adj)
            for (entry in hist.entries) {
                entry.adjustments.hdr.hdrAssetId?.takeIf { it.isNotBlank() }?.let { ids.add(it) }
            }
            val versions = versionDao.getVersionsForProjectOnce(p.id)
            for (v in versions) {
                val vAdj = serializer.deserializeAdjustments(v.adjustmentsJson)
                vAdj.hdr.hdrAssetId?.takeIf { it.isNotBlank() }?.let { ids.add(it) }
            }
        }
        ids
    }

    private fun inferStandardFormatLabel(displayName: String, mimeType: String): String {
        val ext = displayName.substringAfterLast('.', "").lowercase()
        val mime = mimeType.lowercase()
        return when {
            ext in setOf("heic", "heif") || mime.contains("heic") || mime.contains("heif") -> "HEIC"
            ext == "png" || mime.contains("png") -> "PNG"
            ext == "webp" || mime.contains("webp") -> "WebP"
            ext in setOf("tif", "tiff") || mime.contains("tiff") -> "TIFF"
            else -> "JPEG"
        }
    }

    /**
     * Immediately persists adjustment settings and undo/redo editing history to Room without
     * blocking on thumbnail rendering. Safe to invoke on every committed edit or lifecycle stop.
     */
    suspend fun saveProjectStateImmediate(
        projectId: String,
        adjustments: AdjustmentSettings,
        history: com.example.domain.model.EditHistory
    ) = withContext(Dispatchers.IO) {
        val trimmed = history.trimmed()
        projectDao.updateProjectStateAndHistory(
            id = projectId,
            adjustmentsJson = serializer.serializeAdjustments(adjustments),
            historyJson = serializer.serializeHistory(trimmed),
            historyIndex = trimmed.currentIndex,
            modifiedAt = System.currentTimeMillis()
        )
    }

    /**
     * Regenerates the library thumbnail asynchronously in the background and updates Room.
     */
    suspend fun regenerateThumbnail(
        projectId: String,
        adjustments: AdjustmentSettings
    ) = withContext(Dispatchers.IO) {
        val entity = projectDao.getProjectById(projectId) ?: return@withContext
        val thumbPath = generateThumbnailFile(
            projectId = projectId,
            originalUri = Uri.parse(entity.originalUri),
            adjustments = adjustments,
            isRaw = entity.isRaw,
            allowFastEmbeddedLibraryThumb = false
        ) ?: return@withContext
        projectDao.updateThumbnailPath(projectId, thumbPath)
    }

    suspend fun saveAdjustments(
        projectId: String,
        adjustments: AdjustmentSettings,
        regenerateThumbnail: Boolean = true
    ) = withContext(Dispatchers.IO) {
        val entity = projectDao.getProjectById(projectId) ?: return@withContext
        val thumbPath = if (regenerateThumbnail) {
            generateThumbnailFile(
                projectId = projectId,
                originalUri = Uri.parse(entity.originalUri),
                adjustments = adjustments,
                isRaw = entity.isRaw,
                allowFastEmbeddedLibraryThumb = false
            ) ?: entity.thumbnailPath
        } else {
            entity.thumbnailPath
        }
        projectDao.updateAdjustments(
            id = projectId,
            json = serializer.serializeAdjustments(adjustments),
            modifiedAt = System.currentTimeMillis(),
            thumbnailPath = thumbPath
        )
    }

    suspend fun setFavorite(projectId: String, isFavorite: Boolean) {
        projectDao.setFavorite(projectId, isFavorite)
    }

    suspend fun duplicateProject(projectId: String): PhotoProject? = withContext(Dispatchers.IO) {
        val src = projectDao.getProjectById(projectId) ?: return@withContext null
        val newId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val adjustments = serializer.deserializeAdjustments(src.adjustmentsJson)
        val thumb = generateThumbnailFile(
            projectId = newId,
            originalUri = Uri.parse(src.originalUri),
            adjustments = adjustments,
            isRaw = src.isRaw,
            allowFastEmbeddedLibraryThumb = false
        )
        val copyEntity = src.copy(
            id = newId,
            displayName = "${src.displayName.substringBeforeLast('.')} (Cópia)",
            createdAt = now,
            modifiedAt = now,
            thumbnailPath = thumb
        )
        projectDao.upsertProject(copyEntity)
        copyEntity.toDomain()
    }

    /**
     * Deletes editing projects ONLY. Never touches the user's original gallery photographs.
     */
    suspend fun deleteProjects(ids: List<String>) = withContext(Dispatchers.IO) {
        val dir = thumbnailDir()
        for (id in ids) {
            dir.listFiles { f -> f.name == "$id.jpg" || f.name.startsWith("${id}_") }
                ?.forEach { it.delete() }
        }
        projectDao.deleteProjectsByIds(ids)
    }

    suspend fun batchApplyAdjustments(
        projectIds: List<String>,
        sourceAdjustments: AdjustmentSettings,
        categories: Set<SyncCategory>,
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ) = withContext(Dispatchers.IO) {
        projectIds.forEachIndexed { index, id ->
            coroutineContext.ensureActive()
            val entity = projectDao.getProjectById(id)
            if (entity != null) {
                val current = serializer.deserializeAdjustments(entity.adjustmentsJson)
                val merged = current.applySelectedCategories(sourceAdjustments, categories)
                val thumb = generateThumbnailFile(
                    projectId = id,
                    originalUri = Uri.parse(entity.originalUri),
                    adjustments = merged,
                    isRaw = entity.isRaw,
                    allowFastEmbeddedLibraryThumb = false
                ) ?: entity.thumbnailPath
                projectDao.updateAdjustments(
                    id = id,
                    json = serializer.serializeAdjustments(merged),
                    modifiedAt = System.currentTimeMillis(),
                    thumbnailPath = thumb
                )
            }
            onProgress(index + 1, projectIds.size)
        }
    }

    suspend fun saveVersion(projectId: String, name: String, adjustments: AdjustmentSettings) {
        versionDao.insertVersion(
            ProjectVersionEntity(
                id = UUID.randomUUID().toString(),
                projectId = projectId,
                name = name.ifBlank { "Versão" },
                createdAt = System.currentTimeMillis(),
                adjustmentsJson = serializer.serializeAdjustments(adjustments)
            )
        )
    }

    suspend fun deleteVersion(versionId: String) {
        versionDao.deleteVersion(versionId)
    }

    suspend fun createAlbum(name: String): Album {
        val entity = AlbumEntity(
            id = UUID.randomUUID().toString(),
            name = name.trim(),
            createdAt = System.currentTimeMillis()
        )
        albumDao.upsertAlbum(entity)
        return Album(id = entity.id, name = entity.name, createdAt = entity.createdAt)
    }

    suspend fun renameAlbum(albumId: String, name: String) {
        albumDao.renameAlbum(albumId, name.trim())
    }

    suspend fun deleteAlbum(albumId: String) {
        albumDao.deleteAlbum(albumId)
    }

    suspend fun addProjectsToAlbum(projectIds: List<String>, albumId: String) {
        albumDao.addProjectsToAlbum(projectIds.map { ProjectAlbumCrossRef(it, albumId) })
    }

    suspend fun removeProjectFromAlbum(projectId: String, albumId: String) {
        albumDao.removeProjectFromAlbum(projectId, albumId)
    }

    suspend fun clearThumbnailCache(): Long = withContext(Dispatchers.IO) {
        val dir = thumbnailDir()
        var freed = 0L
        dir.listFiles()?.forEach { file ->
            freed += file.length()
            file.delete()
        }
        freed
    }

    fun getThumbnailCacheSizeBytes(): Long =
        thumbnailDir().listFiles()?.sumOf { it.length() } ?: 0L

    private fun thumbnailDir(): File = File(context.cacheDir, "edited_thumbs").apply { mkdirs() }

    private suspend fun generateThumbnailFile(
        projectId: String,
        originalUri: Uri,
        adjustments: AdjustmentSettings,
        isRaw: Boolean = false,
        allowFastEmbeddedLibraryThumb: Boolean = false
    ): String? = runCatching {
        val processed: Bitmap = if (isRaw) {
            // Fast library thumbnail ONLY on neutral initial import when embedded preview exists.
            // Whenever edits exist, develop genuine RAW sensor data at 480 px so the library reflects real RAW edits.
            val fastThumb = if (allowFastEmbeddedLibraryThumb && adjustments.isNeutral()) {
                RawImageDecoder.extractEmbeddedThumbnailBitmapOnly(context, originalUri, maxLongEdge = 480)
            } else null

            if (fastThumb != null) {
                fastThumb
            } else {
                val frame = RawImageDecoder.decodeFromUri(context, originalUri)
                val developed = RawProcessingEngine.develop(
                    frame = frame,
                    settings = adjustments.rawDevelopment,
                    maxLongEdge = 480
                )
                val finalFloat = engine.processFloatBuffer(
                    source = developed,
                    settings = adjustments,
                    applyCropAndGeometry = true
                )
                finalFloat.toDisplayBitmap8Bit()
            }
        } else {
            val decoded = ImageDecoderUtil.decodeBitmap(context, originalUri, maxLongEdge = 480)
                ?: return@runCatching null
            if (adjustments.isNeutral()) {
                decoded
            } else {
                val out = engine.processBitmap(decoded, adjustments, applyCropAndGeometry = true)
                decoded.recycle()
                out
            }
        }
        val file = File(thumbnailDir(), "${projectId}_${System.currentTimeMillis()}.jpg")
        // Clean previous thumbs for this project so Coil reloads freshly
        thumbnailDir().listFiles { f -> f.name.startsWith("${projectId}_") || f.name == "$projectId.jpg" }
            ?.forEach { it.delete() }
        FileOutputStream(file).use { out ->
            processed.compress(Bitmap.CompressFormat.JPEG, 86, out)
        }
        processed.recycle()
        file.absolutePath
    }.getOrNull()

    private fun PhotoProjectEntity.toDomain(): PhotoProject {
        val adj = serializer.deserializeAdjustments(adjustmentsJson)
        val restoredHistory = serializer.deserializeHistory(historyJson, historyIndex, adj)
        val rawMeta = serializer.deserializeRawMetadata(rawMetadataJson)
        return PhotoProject(
            id = id,
            original = OriginalImageReference(
                uriString = originalUri,
                displayName = displayName,
                mimeType = mimeType,
                width = width,
                height = height,
                fileSizeBytes = fileSizeBytes,
                isRaw = isRaw,
                rawMetadata = rawMeta,
                fileFormatLabel = fileFormatLabel
            ),
            adjustments = adj,
            isFavorite = isFavorite,
            createdAt = createdAt,
            modifiedAt = modifiedAt,
            thumbnailPath = thumbnailPath,
            editHistory = restoredHistory
        )
    }
}
