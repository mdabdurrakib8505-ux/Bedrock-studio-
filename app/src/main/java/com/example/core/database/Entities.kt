package com.example.core.database

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "projects")
data class ProjectEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String,
    val rootPath: String,
    val bpDirName: String,
    val rpDirName: String,
    val targetMcVersion: String,
    val linkedRepoOwner: String? = null,
    val linkedRepoName: String? = null,
    val linkedBranch: String? = null,
    val lastSyncedSha: String? = null,
    val updatedAt: Long = System.currentTimeMillis(),
    val bundleId: String? = null,
    val bundleName: String? = null
)

@Entity(tableName = "snapshots")
data class SnapshotEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val label: String,
    val isAuto: Boolean,
    val createdAt: Long,
    val summary: String,
    val zipPath: String,
    val fileCount: Int
)

@Entity(tableName = "ai_messages")
data class AiMessageEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val role: String,
    val content: String,
    val modelUsed: String?,
    val tokensUsed: Int,
    val estimatedCostUsd: Double,
    val timestamp: Long
)

@Entity(tableName = "provider_profiles")
data class ProviderProfileEntity(
    @PrimaryKey val id: String,
    val name: String,
    val providerType: String,
    val baseUrl: String,
    val modelId: String,
    val temperature: Float,
    val maxTokens: Int,
    val systemPrompt: String,
    val isDefault: Boolean,
    val supportsStreaming: Boolean = true,
    val supportsTools: Boolean = true,
    val sortOrder: Int = 0,
    val fallbackProfileId: String? = null
)

@Entity(tableName = "file_pins", primaryKeys = ["projectId", "relativePath"])
data class FilePinEntity(
    val projectId: String,
    val relativePath: String,
    val isPinned: Boolean,
    val lastOpenedAt: Long
)

@Entity(tableName = "editor_bookmarks")
data class EditorBookmarkEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val relativePath: String,
    val line: Int,
    val label: String,
    val createdAt: Long = System.currentTimeMillis()
)
