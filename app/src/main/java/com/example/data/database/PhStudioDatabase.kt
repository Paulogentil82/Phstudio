package com.example.data.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        PhotoProjectEntity::class,
        AlbumEntity::class,
        ProjectAlbumCrossRef::class,
        ProjectVersionEntity::class,
        CustomPresetEntity::class,
        FavoriteBuiltInPresetEntity::class,
        ImportedLutEntity::class,
        FavoriteBuiltInLutEntity::class,
        ImportHistoryEntity::class
    ],
    version = 4,
    exportSchema = false
)
abstract class PhStudioDatabase : RoomDatabase() {
    abstract fun photoProjectDao(): PhotoProjectDao
    abstract fun albumDao(): AlbumDao
    abstract fun projectVersionDao(): ProjectVersionDao
    abstract fun presetDao(): PresetDao
    abstract fun lutDao(): LutDao
    abstract fun importHistoryDao(): ImportHistoryDao

    companion object {
        /**
         * Non-destructive migration from schema v1 -> v2 adding persistent editing history
         * columns while preserving all existing user projects, albums, versions, and presets.
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE photo_projects ADD COLUMN historyJson TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "ALTER TABLE photo_projects ADD COLUMN historyIndex INTEGER NOT NULL DEFAULT -1"
                )
            }
        }

        /**
         * Non-destructive migration from schema v2 -> v3 adding LUT catalog, XMP/custom source
         * metadata on custom_presets, favorite built-in LUTs, and import history logging.
         */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE custom_presets ADD COLUMN sourceType TEXT NOT NULL DEFAULT 'CUSTOM'"
                )
                db.execSQL(
                    "ALTER TABLE custom_presets ADD COLUMN contentHash TEXT"
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `imported_luts` (
                        `id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `categoryName` TEXT NOT NULL,
                        `customCategoryName` TEXT,
                        `description` TEXT NOT NULL,
                        `lutType` TEXT NOT NULL,
                        `size1D` INTEGER NOT NULL,
                        `size3D` INTEGER NOT NULL,
                        `domainMinJson` TEXT NOT NULL,
                        `domainMaxJson` TEXT NOT NULL,
                        `inputColorProfile` TEXT NOT NULL,
                        `filePath` TEXT NOT NULL,
                        `sha256` TEXT NOT NULL,
                        `isFavorite` INTEGER NOT NULL,
                        `warningsText` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `favorite_builtin_luts` (
                        `lutId` TEXT NOT NULL,
                        PRIMARY KEY(`lutId`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `import_history` (
                        `id` TEXT NOT NULL,
                        `itemType` TEXT NOT NULL,
                        `itemName` TEXT NOT NULL,
                        `sourceSummary` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `details` TEXT NOT NULL,
                        `importedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        /**
         * Non-destructive migration from schema v3 -> v4 adding RAW/DNG photo flags, serialized
         * sensor/EXIF metadata, and format labels while preserving all existing projects, albums,
         * editing history, presets, and LUTs.
         */
        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE photo_projects ADD COLUMN isRaw INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE photo_projects ADD COLUMN rawMetadataJson TEXT"
                )
                db.execSQL(
                    "ALTER TABLE photo_projects ADD COLUMN fileFormatLabel TEXT NOT NULL DEFAULT 'JPEG'"
                )
            }
        }

        @Volatile
        private var instance: PhStudioDatabase? = null

        fun getInstance(context: Context): PhStudioDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    PhStudioDatabase::class.java,
                    "ph_studio_database.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                    .build()
                    .also { instance = it }
            }
    }
}
