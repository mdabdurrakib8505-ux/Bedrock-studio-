package com.example.data.history

import com.example.core.database.SnapshotDao
import com.example.core.database.SnapshotEntity
import com.example.core.model.AddonProject
import com.example.core.model.FileDiffSummary
import com.example.core.model.SnapshotRecord
import com.example.data.archive.AddonArchiveManager
import com.example.data.workspace.ProjectWorkspaceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class VersionHistoryManager @Inject constructor(
    private val snapshotDao: SnapshotDao,
    private val workspaceManager: ProjectWorkspaceManager,
    private val archiveManager: AddonArchiveManager
) {

    fun observeSnapshots(projectId: String): Flow<List<SnapshotRecord>> =
        snapshotDao.observeForProject(projectId).map { list ->
            list.map {
                SnapshotRecord(
                    id = it.id,
                    projectId = it.projectId,
                    label = it.label,
                    isAuto = it.isAuto,
                    createdAt = it.createdAt,
                    summary = it.summary,
                    zipPath = it.zipPath,
                    fileCount = it.fileCount
                )
            }
        }

    suspend fun createSnapshot(
        project: AddonProject,
        label: String,
        isAuto: Boolean = false,
        summary: String = ""
    ): SnapshotRecord = withContext(Dispatchers.IO) {
        val snapId = "snap_${UUID.randomUUID().toString().take(8)}"
        val snapDir = File(workspaceManager.snapshotsRootDir, project.id).apply { mkdirs() }
        val zipFile = File(snapDir, "$snapId.zip")
        val root = File(project.rootPath)
        var count = 0

        ZipOutputStream(BufferedOutputStream(zipFile.outputStream())).use { zip ->
            root.walkTopDown()
                .onEnter { it.name != ".git" && it.name != "snapshots" }
                .filter { it.isFile }
                .forEach { file ->
                    val rel = file.relativeTo(root).path.replace('\\', '/')
                    zip.putNextEntry(ZipEntry(rel))
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                    count++
                }
        }

        val entity = SnapshotEntity(
            id = snapId,
            projectId = project.id,
            label = label.ifBlank { if (isAuto) "Auto-snapshot" else "Checkpoint" },
            isAuto = isAuto,
            createdAt = System.currentTimeMillis(),
            summary = summary.ifBlank { "$count files captured" },
            zipPath = zipFile.canonicalPath,
            fileCount = count
        )
        snapshotDao.insert(entity)
        SnapshotRecord(
            id = entity.id,
            projectId = entity.projectId,
            label = entity.label,
            isAuto = entity.isAuto,
            createdAt = entity.createdAt,
            summary = entity.summary,
            zipPath = entity.zipPath,
            fileCount = entity.fileCount
        )
    }

    suspend fun compareSnapshotWithCurrent(
        project: AddonProject,
        snapshot: SnapshotRecord
    ): List<FileDiffSummary> = withContext(Dispatchers.IO) {
        val zipFile = File(snapshot.zipPath)
        if (!zipFile.exists()) return@withContext emptyList()

        val snapFiles = mutableMapOf<String, ByteArray>()
        ZipInputStream(zipFile.inputStream()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    snapFiles[entry.name.replace('\\', '/')] = zis.readBytes()
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val root = File(project.rootPath)
        val currentFiles = mutableMapOf<String, ByteArray>()
        root.walkTopDown()
            .onEnter { it.name != ".git" && it.name != "snapshots" }
            .filter { it.isFile }
            .forEach { f ->
                currentFiles[f.relativeTo(root).path.replace('\\', '/')] = f.readBytes()
            }

        val allPaths = (snapFiles.keys + currentFiles.keys).sorted()
        val summaries = mutableListOf<FileDiffSummary>()
        allPaths.forEach { path ->
            val oldBytes = snapFiles[path]
            val newBytes = currentFiles[path]
            if (oldBytes != null && newBytes != null && oldBytes.contentEquals(newBytes)) return@forEach

            val status = when {
                oldBytes == null -> "ADDED"
                newBytes == null -> "DELETED"
                else -> "MODIFIED"
            }
            val isText = isLikelyText(path)
            val diffLines = if (isText) {
                DiffEngine.computeLineDiff(
                    oldBytes?.decodeToString() ?: "",
                    newBytes?.decodeToString() ?: ""
                )
            } else emptyList()

            summaries += FileDiffSummary(path, status, diffLines)
        }
        summaries
    }

    suspend fun restoreWholeSnapshot(project: AddonProject, snapshot: SnapshotRecord) = withContext(Dispatchers.IO) {
        val zipFile = File(snapshot.zipPath)
        if (!zipFile.exists()) return@withContext
        createSnapshot(project, "Auto before restore (${snapshot.label})", isAuto = true)
        val root = File(project.rootPath)
        root.listFiles()?.filter { it.name != ".git" && it.name != ".studio" }?.forEach { it.deleteRecursively() }
        zipFile.inputStream().use { archiveManager.unzipSafely(it, root) }
    }

    suspend fun restoreSingleFile(
        project: AddonProject,
        snapshot: SnapshotRecord,
        relativePath: String
    ): Boolean = withContext(Dispatchers.IO) {
        val zipFile = File(snapshot.zipPath)
        if (!zipFile.exists()) return@withContext false
        ZipInputStream(zipFile.inputStream()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (entry.name.replace('\\', '/') == relativePath) {
                    workspaceManager.writeBytes(project, relativePath, zis.readBytes())
                    return@withContext true
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        false
    }

    suspend fun readSingleFileText(
        snapshot: SnapshotRecord,
        relativePath: String
    ): String? = withContext(Dispatchers.IO) {
        val zipFile = File(snapshot.zipPath)
        if (!zipFile.exists()) return@withContext null
        ZipInputStream(zipFile.inputStream()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && entry.name.replace('\\', '/') == relativePath) {
                    return@withContext zis.readBytes().decodeToString()
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        null
    }

    suspend fun deleteSnapshot(snapshot: SnapshotRecord) = withContext(Dispatchers.IO) {
        File(snapshot.zipPath).delete()
        snapshotDao.deleteById(snapshot.id)
    }

    private fun isLikelyText(path: String): Boolean {
        val lower = path.lowercase()
        return lower.endsWith(".json") || lower.endsWith(".js") || lower.endsWith(".ts") ||
            lower.endsWith(".lang") || lower.endsWith(".mcfunction") || lower.endsWith(".md") ||
            lower.endsWith(".txt") || lower.endsWith(".yml") || lower.endsWith(".yaml")
    }
}
