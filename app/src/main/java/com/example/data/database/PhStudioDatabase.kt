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
        FavoriteBuiltInPresetEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class PhStudioDatabase : RoomDatabase() {
    abstract fun photoProjectDao(): PhotoProjectDao
    abstract fun albumDao(): AlbumDao
    abstract fun projectVersionDao(): ProjectVersionDao
    abstract fun presetDao(): PresetDao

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

        @Volatile
        private var instance: PhStudioDatabase? = null

        fun getInstance(context: Context): PhStudioDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    PhStudioDatabase::class.java,
                    "ph_studio_database.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { instance = it }
            }
    }
}
