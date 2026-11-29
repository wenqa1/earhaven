package com.pcxx.earhaven.nativeapp.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

// The first Room schema is version 2 on disk so Room can upgrade the SQLiteOpenHelper database.
@Database(
    entities = [
        CreatorEntity::class,
        AudioEntity::class,
        AudioLocationEntity::class,
        TagEntity::class,
        AudioTagEntity::class,
        PlaylistEntity::class,
        PlaylistEntryEntity::class,
        PlaybackProgressEntity::class,
        CoverEntity::class,
        ImportJobEntity::class,
        SleepSettingsEntity::class,
        ThemeDefinitionEntity::class,
        MediaSourceEntity::class,
        PlayerStateEntity::class,
        PlayQueueEntity::class,
    ],
    version = 3,
    exportSchema = true,
)
abstract class LibraryDatabase : RoomDatabase() {
    abstract fun libraryDao(): LibraryDao

    companion object {
        const val DATABASE_NAME = "native_library.db"

        fun create(context: Context, name: String = DATABASE_NAME): LibraryDatabase =
            Room.databaseBuilder(context.applicationContext, LibraryDatabase::class.java, name)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .build()
    }
}
