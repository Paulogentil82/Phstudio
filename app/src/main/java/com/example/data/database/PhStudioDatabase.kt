package com.example.data.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        PhotoProjectEntity::class,
        AlbumEntity::class,
        ProjectAlbumCrossRef::class,
        ProjectVersionEntity::class,
        CustomPresetEntity::class,
        FavoriteBuiltInPresetEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class PhStudioDatabase : RoomDatabase() {
    abstract fun photoProjectDao(): PhotoProjectDao
    abstract fun albumDao(): AlbumDao
    abstract fun projectVersionDao(): ProjectVersionDao
    abstract fun presetDao(): PresetDao

    companion object {
        @Volatile
        private var instance: PhStudioDatabase? = null

        fun getInstance(context: Context): PhStudioDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    PhStudioDatabase::class.java,
                    "ph_studio_database.db"
                ).build().also { instance = it }
            }
    }
}
