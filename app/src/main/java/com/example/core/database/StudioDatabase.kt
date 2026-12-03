package com.example.core.database

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [
        ProjectEntity::class,
        SnapshotEntity::class,
        AiMessageEntity::class,
        ProviderProfileEntity::class,
        FilePinEntity::class,
        EditorBookmarkEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class StudioDatabase : RoomDatabase() {
    abstract fun projectDao(): ProjectDao
    abstract fun snapshotDao(): SnapshotDao
    abstract fun aiMessageDao(): AiMessageDao
    abstract fun providerProfileDao(): ProviderProfileDao
    abstract fun filePinDao(): FilePinDao
    abstract fun bookmarkDao(): BookmarkDao
}
