package com.example.data.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface PhotoProjectDao {
    @Query("SELECT * FROM photo_projects ORDER BY modifiedAt DESC")
    fun observeAllProjects(): Flow<List<PhotoProjectEntity>>

    @Query("SELECT * FROM photo_projects ORDER BY modifiedAt DESC")
    suspend fun getAllProjectsOnce(): List<PhotoProjectEntity>

    @Query("SELECT * FROM photo_projects WHERE id = :id LIMIT 1")
    suspend fun getProjectById(id: String): PhotoProjectEntity?

    @Query("SELECT * FROM photo_projects WHERE id = :id LIMIT 1")
    fun observeProjectById(id: String): Flow<PhotoProjectEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProject(project: PhotoProjectEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProjects(projects: List<PhotoProjectEntity>)

    @Update
    suspend fun updateProject(project: PhotoProjectEntity)

    @Query("UPDATE photo_projects SET isFavorite = :isFavorite WHERE id = :id")
    suspend fun setFavorite(id: String, isFavorite: Boolean)

    @Query("UPDATE photo_projects SET adjustmentsJson = :json, modifiedAt = :modifiedAt, thumbnailPath = :thumbnailPath WHERE id = :id")
    suspend fun updateAdjustments(id: String, json: String, modifiedAt: Long, thumbnailPath: String?)

    @Query(
        """
        UPDATE photo_projects
        SET adjustmentsJson = :adjustmentsJson,
            historyJson = :historyJson,
            historyIndex = :historyIndex,
            modifiedAt = :modifiedAt
        WHERE id = :id
        """
    )
    suspend fun updateProjectStateAndHistory(
        id: String,
        adjustmentsJson: String,
        historyJson: String,
        historyIndex: Int,
        modifiedAt: Long
    )

    @Query("UPDATE photo_projects SET thumbnailPath = :thumbnailPath WHERE id = :id")
    suspend fun updateThumbnailPath(id: String, thumbnailPath: String?)

    @Query("DELETE FROM photo_projects WHERE id IN (:ids)")
    suspend fun deleteProjectsByIds(ids: List<String>)
}

@Dao
interface AlbumDao {
    @Query("SELECT * FROM albums ORDER BY createdAt DESC")
    fun observeAllAlbums(): Flow<List<AlbumEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAlbum(album: AlbumEntity)

    @Query("UPDATE albums SET name = :name WHERE id = :id")
    suspend fun renameAlbum(id: String, name: String)

    @Query("DELETE FROM albums WHERE id = :id")
    suspend fun deleteAlbum(id: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addProjectsToAlbum(refs: List<ProjectAlbumCrossRef>)

    @Query("DELETE FROM project_album_cross_ref WHERE projectId = :projectId AND albumId = :albumId")
    suspend fun removeProjectFromAlbum(projectId: String, albumId: String)

    @Query(
        """
        SELECT p.* FROM photo_projects p
        INNER JOIN project_album_cross_ref r ON p.id = r.projectId
        WHERE r.albumId = :albumId
        ORDER BY p.modifiedAt DESC
        """
    )
    fun observeProjectsInAlbum(albumId: String): Flow<List<PhotoProjectEntity>>

    @Query("SELECT * FROM project_album_cross_ref")
    fun observeAllCrossRefs(): Flow<List<ProjectAlbumCrossRef>>
}

@Dao
interface ProjectVersionDao {
    @Query("SELECT * FROM project_versions WHERE projectId = :projectId ORDER BY createdAt DESC")
    fun observeVersionsForProject(projectId: String): Flow<List<ProjectVersionEntity>>

    @Query("SELECT * FROM project_versions WHERE projectId = :projectId ORDER BY createdAt DESC")
    suspend fun getVersionsForProjectOnce(projectId: String): List<ProjectVersionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertVersion(version: ProjectVersionEntity)

    @Query("DELETE FROM project_versions WHERE id = :id")
    suspend fun deleteVersion(id: String)
}

@Dao
interface PresetDao {
    @Query("SELECT * FROM custom_presets ORDER BY createdAt DESC")
    fun observeCustomPresets(): Flow<List<CustomPresetEntity>>

    @Query("SELECT * FROM custom_presets ORDER BY createdAt DESC")
    suspend fun getAllCustomPresetsOnce(): List<CustomPresetEntity>

    @Query("SELECT * FROM custom_presets WHERE contentHash = :hash LIMIT 1")
    suspend fun findByContentHash(hash: String): CustomPresetEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCustomPreset(entity: CustomPresetEntity)

    @Query("DELETE FROM custom_presets WHERE id = :id")
    suspend fun deleteCustomPreset(id: String)

    @Query("DELETE FROM custom_presets WHERE id IN (:ids)")
    suspend fun deleteCustomPresetsByIds(ids: List<String>)

    @Query("UPDATE custom_presets SET isFavorite = :favorite WHERE id = :id")
    suspend fun setCustomPresetFavorite(id: String, favorite: Boolean)

    @Query("SELECT presetId FROM favorite_builtin_presets")
    fun observeFavoriteBuiltInIds(): Flow<List<String>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addFavoriteBuiltIn(entity: FavoriteBuiltInPresetEntity)

    @Query("DELETE FROM favorite_builtin_presets WHERE presetId = :presetId")
    suspend fun removeFavoriteBuiltIn(presetId: String)
}

@Dao
interface LutDao {
    @Query("SELECT * FROM imported_luts ORDER BY createdAt DESC")
    fun observeImportedLuts(): Flow<List<ImportedLutEntity>>

    @Query("SELECT * FROM imported_luts ORDER BY createdAt DESC")
    suspend fun getAllImportedLutsOnce(): List<ImportedLutEntity>

    @Query("SELECT * FROM imported_luts WHERE id = :id LIMIT 1")
    suspend fun getImportedLutById(id: String): ImportedLutEntity?

    @Query("SELECT * FROM imported_luts WHERE sha256 = :sha256 LIMIT 1")
    suspend fun findImportedLutBySha256(sha256: String): ImportedLutEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertImportedLut(entity: ImportedLutEntity)

    @Query("UPDATE imported_luts SET name = :name WHERE id = :id")
    suspend fun renameImportedLut(id: String, name: String)

    @Query("UPDATE imported_luts SET categoryName = :categoryName, customCategoryName = :customCategoryName WHERE id = :id")
    suspend fun updateImportedLutCategory(id: String, categoryName: String, customCategoryName: String?)

    @Query("UPDATE imported_luts SET isFavorite = :favorite WHERE id = :id")
    suspend fun setImportedLutFavorite(id: String, favorite: Boolean)

    @Query("DELETE FROM imported_luts WHERE id = :id")
    suspend fun deleteImportedLut(id: String)

    @Query("DELETE FROM imported_luts WHERE id IN (:ids)")
    suspend fun deleteImportedLutsByIds(ids: List<String>)

    @Query("SELECT lutId FROM favorite_builtin_luts")
    fun observeFavoriteBuiltInLutIds(): Flow<List<String>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addFavoriteBuiltInLut(entity: FavoriteBuiltInLutEntity)

    @Query("DELETE FROM favorite_builtin_luts WHERE lutId = :lutId")
    suspend fun removeFavoriteBuiltInLut(lutId: String)
}

@Dao
interface ImportHistoryDao {
    @Query("SELECT * FROM import_history ORDER BY importedAt DESC LIMIT 100")
    fun observeRecentImports(): Flow<List<ImportHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRecord(entity: ImportHistoryEntity)

    @Query("DELETE FROM import_history")
    suspend fun clearAll()
}
