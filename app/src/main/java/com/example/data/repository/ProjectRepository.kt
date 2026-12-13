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
    private val engine: ImageProcessingEngine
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
            val meta = ImageDecoderUtil.queryMetadata(context, durableUri)
            val initialAdj = AdjustmentSettings()
            val initialHistory = EditHistory(
                entries = listOf(EditHistoryEntry(label = "Estado inicial", timestamp = now, adjustments = initialAdj)),
                currentIndex = 0
            )
            val thumbPath = generateThumbnailFile(id, durableUri, initialAdj)
            val entity = PhotoProjectEntity(
                id = id,
                originalUri = durableUri.toString(),
                displayName = meta.displayName,
                mimeType = meta.mimeType,
                width = meta.width,
                height = meta.height,
                fileSizeBytes = meta.fileSizeBytes,
                adjustmentsJson = serializer.serializeAdjustments(initialAdj),
                isFavorite = false,
                createdAt = now,
                modifiedAt = now,
                thumbnailPath = thumbPath,
                historyJson = serializer.serializeHistory(initialHistory),
                historyIndex = 0
            )
            projectDao.upsertProject(entity)
            created.add(entity.toDomain())
        }
        created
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
        val thumbPath = generateThumbnailFile(projectId, Uri.parse(entity.originalUri), adjustments)
            ?: return@withContext
        projectDao.updateThumbnailPath(projectId, thumbPath)
    }

    suspend fun saveAdjustments(
        projectId: String,
        adjustments: AdjustmentSettings,
        regenerateThumbnail: Boolean = true
    ) = withContext(Dispatchers.IO) {
        val entity = projectDao.getProjectById(projectId) ?: return@withContext
        val thumbPath = if (regenerateThumbnail) {
            generateThumbnailFile(projectId, Uri.parse(entity.originalUri), adjustments) ?: entity.thumbnailPath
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
        val thumb = generateThumbnailFile(newId, Uri.parse(src.originalUri), adjustments)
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
                val thumb = generateThumbnailFile(id, Uri.parse(entity.originalUri), merged) ?: entity.thumbnailPath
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
        adjustments: AdjustmentSettings
    ): String? = runCatching {
        val decoded = ImageDecoderUtil.decodeBitmap(context, originalUri, maxLongEdge = 480)
            ?: return@runCatching null
        val processed = if (adjustments.isNeutral()) {
            decoded
        } else {
            val out = engine.processBitmap(decoded, adjustments, applyCropAndGeometry = true)
            decoded.recycle()
            out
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
        return PhotoProject(
            id = id,
            original = OriginalImageReference(
                uriString = originalUri,
                displayName = displayName,
                mimeType = mimeType,
                width = width,
                height = height,
                fileSizeBytes = fileSizeBytes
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
