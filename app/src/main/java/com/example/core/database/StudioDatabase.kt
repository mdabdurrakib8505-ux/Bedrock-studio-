package com.example.core.database

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ProjectEntity::class,
        SnapshotEntity::class,
        AiMessageEntity::class,
        ProviderProfileEntity::class,
        FilePinEntity::class,
        EditorBookmarkEntity::class
    ],
    version = 3,
    exportSchema = false
)
abstract class StudioDatabase : RoomDatabase() {
    abstract fun projectDao(): ProjectDao
    abstract fun snapshotDao(): SnapshotDao
    abstract fun aiMessageDao(): AiMessageDao
    abstract fun providerProfileDao(): ProviderProfileDao
    abstract fun filePinDao(): FilePinDao
    abstract fun bookmarkDao(): BookmarkDao

    companion object {
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE projects ADD COLUMN bundleId TEXT")
                db.execSQL("ALTER TABLE projects ADD COLUMN bundleName TEXT")
            }
        }
    }
}
