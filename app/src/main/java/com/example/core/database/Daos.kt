package com.example.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ProjectDao {
    @Query("SELECT * FROM projects ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<ProjectEntity>>

    @Query("SELECT * FROM projects WHERE id = :id")
    suspend fun getById(id: String): ProjectEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(project: ProjectEntity)

    @Query("DELETE FROM projects WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface SnapshotDao {
    @Query("SELECT * FROM snapshots WHERE projectId = :projectId ORDER BY createdAt DESC")
    fun observeForProject(projectId: String): Flow<List<SnapshotEntity>>

    @Query("SELECT * FROM snapshots WHERE id = :id")
    suspend fun getById(id: String): SnapshotEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(snapshot: SnapshotEntity)

    @Query("DELETE FROM snapshots WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface AiMessageDao {
    @Query("SELECT * FROM ai_messages WHERE projectId = :projectId ORDER BY timestamp ASC")
    fun observeForProject(projectId: String): Flow<List<AiMessageEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(message: AiMessageEntity)

    @Query("DELETE FROM ai_messages WHERE projectId = :projectId")
    suspend fun clearForProject(projectId: String)
}

@Dao
interface ProviderProfileDao {
    @Query("SELECT * FROM provider_profiles ORDER BY sortOrder ASC, isDefault DESC, name ASC")
    fun observeAll(): Flow<List<ProviderProfileEntity>>

    @Query("SELECT * FROM provider_profiles ORDER BY sortOrder ASC, isDefault DESC, name ASC")
    suspend fun getAll(): List<ProviderProfileEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(profile: ProviderProfileEntity)

    @Query("UPDATE provider_profiles SET isDefault = 0")
    suspend fun clearDefault()

    @Query("DELETE FROM provider_profiles WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface FilePinDao {
    @Query("SELECT * FROM file_pins WHERE projectId = :projectId ORDER BY lastOpenedAt DESC")
    fun observeForProject(projectId: String): Flow<List<FilePinEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(pin: FilePinEntity)

    @Query("DELETE FROM file_pins WHERE projectId = :projectId AND relativePath = :relativePath")
    suspend fun delete(projectId: String, relativePath: String)
}

@Dao
interface BookmarkDao {
    @Query("SELECT * FROM editor_bookmarks WHERE projectId = :projectId ORDER BY relativePath ASC, line ASC")
    fun observeForProject(projectId: String): Flow<List<EditorBookmarkEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(bookmark: EditorBookmarkEntity)

    @Query("DELETE FROM editor_bookmarks WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM editor_bookmarks WHERE projectId = :projectId AND relativePath = :relativePath AND line = :line")
    suspend fun deleteAt(projectId: String, relativePath: String, line: Int)
}
