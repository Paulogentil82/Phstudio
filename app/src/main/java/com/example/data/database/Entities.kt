package com.example.data.database

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "photo_projects")
data class PhotoProjectEntity(
    @PrimaryKey val id: String,
    val originalUri: String,
    val displayName: String,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val fileSizeBytes: Long,
    val adjustmentsJson: String,
    val isFavorite: Boolean,
    val createdAt: Long,
    val modifiedAt: Long,
    val thumbnailPath: String?,
    val historyJson: String = "",
    val historyIndex: Int = -1,
    val isRaw: Boolean = false,
    val rawMetadataJson: String? = null,
    val fileFormatLabel: String = "JPEG"
)

@Entity(tableName = "albums")
data class AlbumEntity(
    @PrimaryKey val id: String,
    val name: String,
    val createdAt: Long
)

@Entity(
    tableName = "project_album_cross_ref",
    primaryKeys = ["projectId", "albumId"],
    foreignKeys = [
        ForeignKey(
            entity = PhotoProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = AlbumEntity::class,
            parentColumns = ["id"],
            childColumns = ["albumId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("albumId")]
)
data class ProjectAlbumCrossRef(
    val projectId: String,
    val albumId: String
)

@Entity(
    tableName = "project_versions",
    foreignKeys = [
        ForeignKey(
            entity = PhotoProjectEntity::class,
            parentColumns = ["id"],
            childColumns = ["projectId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("projectId")]
)
data class ProjectVersionEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val name: String,
    val createdAt: Long,
    val adjustmentsJson: String
)

@Entity(tableName = "custom_presets")
data class CustomPresetEntity(
    @PrimaryKey val id: String,
    val name: String,
    val categoryName: String,
    val customCategoryName: String?,
    val description: String,
    val presetJson: String,
    val isFavorite: Boolean,
    val createdAt: Long,
    val sourceType: String = "CUSTOM",
    val contentHash: String? = null
)

@Entity(tableName = "favorite_builtin_presets")
data class FavoriteBuiltInPresetEntity(
    @PrimaryKey val presetId: String
)

@Entity(tableName = "imported_luts")
data class ImportedLutEntity(
    @PrimaryKey val id: String,
    val name: String,
    val categoryName: String,
    val customCategoryName: String?,
    val description: String,
    val lutType: String,
    val size1D: Int,
    val size3D: Int,
    val domainMinJson: String,
    val domainMaxJson: String,
    val inputColorProfile: String,
    val filePath: String,
    val sha256: String,
    val isFavorite: Boolean,
    val warningsText: String,
    val createdAt: Long
)

@Entity(tableName = "favorite_builtin_luts")
data class FavoriteBuiltInLutEntity(
    @PrimaryKey val lutId: String
)

@Entity(tableName = "import_history")
data class ImportHistoryEntity(
    @PrimaryKey val id: String,
    val itemType: String,
    val itemName: String,
    val sourceSummary: String,
    val status: String,
    val details: String,
    val importedAt: Long
)
