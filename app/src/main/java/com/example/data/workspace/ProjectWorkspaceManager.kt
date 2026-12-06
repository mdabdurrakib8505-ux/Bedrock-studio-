package com.example.data.workspace

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.example.core.database.FilePinDao
import com.example.core.database.FilePinEntity
import com.example.core.database.ProjectDao
import com.example.core.database.ProjectEntity
import com.example.core.datastore.ProjectValidationOverride
import com.example.core.datastore.SettingsDataStore
import com.example.core.model.AddonProject
import com.example.core.model.FileNode
import com.example.core.model.FileSortMode
import com.example.core.model.FileType
import com.example.core.model.FileUndoAction
import com.example.core.model.MinecraftTargetVersion
import com.example.core.model.PackSide
import com.example.core.model.ProjectTemplate
import com.example.core.model.TrashEntry
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ProjectWorkspaceManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val projectDao: ProjectDao,
    private val filePinDao: FilePinDao,
    private val settingsDataStore: SettingsDataStore,
    private val json: Json
) {
    private val undoStack = ArrayDeque<FileUndoAction>()
    private val trashMutex = Mutex()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cachedStorageBytes = ConcurrentHashMap<String, Long>()
    private val storageSizeVersion = MutableStateFlow(0L)
    @Volatile var onProjectFilesChanged: ((String) -> Unit)? = null
    private val _trashItemsFlow = MutableStateFlow<List<TrashEntry>>(emptyList())
    val trashItemsFlow: StateFlow<List<TrashEntry>> = _trashItemsFlow.asStateFlow()

    val projectsRootDir: File
        get() = File(context.filesDir, "projects").apply { mkdirs() }

    val exportsDir: File
        get() = File(context.filesDir, "exports").apply { mkdirs() }

    val snapshotsRootDir: File
        get() = File(context.filesDir, "snapshots").apply { mkdirs() }

    val trashRootDir: File
        get() = File(context.filesDir, "trash").apply { mkdirs() }

    private val trashIndexFile: File
        get() = File(trashRootDir, "trash_index.json")

    init {
        _trashItemsFlow.value = readTrashIndexUnsafe()
    }

    fun observeProjects(): Flow<List<AddonProject>> =
        combine(
            projectDao.observeAll(),
            settingsDataStore.projectValidationOverridesFlow,
            storageSizeVersion
        ) { list, overrides, _ ->
            list.forEach { entity ->
                if (!cachedStorageBytes.containsKey(entity.id)) {
                    scheduleStorageRefresh(entity.id, entity.rootPath)
                }
            }
            list.map { entity -> entity.toDomain(overrides[entity.id], cachedStorageBytes[entity.id] ?: 0L) }
        }

    fun observePins(projectId: String): Flow<List<FilePinEntity>> =
        filePinDao.observeForProject(projectId)

    suspend fun getProject(projectId: String): AddonProject? = withContext(Dispatchers.IO) {
        val overrides = settingsDataStore.projectValidationOverridesFlow.first()
        projectDao.getById(projectId)?.let { entity ->
            val size = cachedStorageBytes[entity.id] ?: calculateStorageBytes(File(entity.rootPath)).also {
                cachedStorageBytes[entity.id] = it
            }
            entity.toDomain(overrides[projectId], size)
        }
    }

    suspend fun getAllProjectsSnapshot(): List<AddonProject> = withContext(Dispatchers.IO) {
        val overrides = settingsDataStore.projectValidationOverridesFlow.first()
        projectDao.observeAll().first().map { entity ->
            val size = cachedStorageBytes[entity.id] ?: 0L
            entity.toDomain(overrides[entity.id], size)
        }
    }

    private fun scheduleStorageRefresh(projectId: String, rootPath: String) {
        ioScope.launch {
            val bytes = calculateStorageBytes(File(rootPath))
            val prev = cachedStorageBytes.put(projectId, bytes)
            if (prev != bytes) {
                storageSizeVersion.value = storageSizeVersion.value + 1
            }
        }
    }

    suspend fun createProject(
        name: String,
        description: String,
        template: ProjectTemplate,
        mcVersion: MinecraftTargetVersion
    ): AddonProject = withContext(Dispatchers.IO) {
        val cleanName = name.trim().ifBlank { "New Addon" }
        val id = "proj_${UUID.randomUUID().toString().take(8)}"
        val slug = cleanName.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifBlank { "addon" }
        val rootDir = File(projectsRootDir, id).apply { mkdirs() }
        val bpName = "${slug}_bp"
        val rpName = "${slug}_rp"
        val bpDir = File(rootDir, bpName)
        val rpDir = File(rootDir, rpName)

        ProjectTemplates.populateTemplate(bpDir, rpDir, cleanName, description.ifBlank { "Created in Bedrock Studio" }, template, mcVersion)

        val entity = ProjectEntity(
            id = id,
            name = cleanName,
            description = description.ifBlank { "Created in Bedrock Studio" },
            rootPath = rootDir.canonicalPath,
            bpDirName = bpName,
            rpDirName = rpName,
            targetMcVersion = mcVersion.name,
            updatedAt = System.currentTimeMillis()
        )
        projectDao.upsert(entity)
        cachedStorageBytes[id] = calculateStorageBytes(rootDir)
        storageSizeVersion.value = storageSizeVersion.value + 1
        settingsDataStore.setActiveProjectId(id)
        entity.toDomain(null, cachedStorageBytes[id] ?: 0L)
    }

    suspend fun renameProject(projectId: String, newName: String) = withContext(Dispatchers.IO) {
        val clean = newName.trim()
        if (clean.isEmpty()) return@withContext
        val existing = projectDao.getById(projectId) ?: return@withContext
        projectDao.upsert(existing.copy(name = clean, updatedAt = System.currentTimeMillis()))
    }

    suspend fun duplicateProject(projectId: String): AddonProject? = withContext(Dispatchers.IO) {
        val source = projectDao.getById(projectId) ?: return@withContext null
        val srcDir = File(source.rootPath)
        if (!srcDir.exists()) return@withContext null

        val newId = "proj_${UUID.randomUUID().toString().take(8)}"
        val destDir = File(projectsRootDir, newId).apply { mkdirs() }
        srcDir.copyRecursively(destDir, overwrite = true)

        val existingNames = projectDao.observeAll().first().map { it.name }.toSet()
        var copyName = "${source.name} Copy"
        var n = 2
        while (copyName in existingNames) {
            copyName = "${source.name} Copy $n"
            n++
        }

        val entity = source.copy(
            id = newId,
            name = copyName,
            rootPath = destDir.canonicalPath,
            linkedRepoOwner = null,
            linkedRepoName = null,
            linkedBranch = null,
            lastSyncedSha = null,
            updatedAt = System.currentTimeMillis()
        )
        projectDao.upsert(entity)
        cachedStorageBytes[newId] = calculateStorageBytes(destDir)
        storageSizeVersion.value = storageSizeVersion.value + 1
        settingsDataStore.setActiveProjectId(newId)
        entity.toDomain(null, cachedStorageBytes[newId] ?: 0L)
    }

    /**
     * Moves a project cleanly into the 30-day Trash bin (`files/trash/`) so Undo or Trash recovery
     * can restore all files, pack linkage, and metadata within 30 days.
     */
    suspend fun moveProjectToTrash(projectId: String, deleteExtras: Boolean = false): TrashEntry? =
        withContext(Dispatchers.IO) {
            val entity = projectDao.getById(projectId) ?: return@withContext null
            val srcDir = File(entity.rootPath)
            val trashId = "trash_${UUID.randomUUID().toString().take(10)}"
            val destDir = File(trashRootDir, trashId)

            val sizeBytes = calculateStorageBytes(srcDir)
            val fileCount = if (srcDir.exists()) srcDir.walkTopDown().count { it.isFile } else 0

            if (srcDir.exists()) {
                val moved = srcDir.renameTo(destDir)
                if (!moved) {
                    destDir.mkdirs()
                    srcDir.copyRecursively(destDir, overwrite = true)
                    srcDir.deleteRecursively()
                }
            } else {
                destDir.mkdirs()
            }

            if (deleteExtras) {
                File(snapshotsRootDir, projectId).deleteRecursively()
                settingsDataStore.clearProjectState(projectId)
            }

            val now = System.currentTimeMillis()
            val entry = TrashEntry(
                trashId = trashId,
                projectId = entity.id,
                name = entity.name,
                description = entity.description,
                bpDirName = entity.bpDirName,
                rpDirName = entity.rpDirName,
                targetMcVersion = entity.targetMcVersion,
                originalRootPath = entity.rootPath,
                trashDirPath = destDir.canonicalPath,
                deletedAt = now,
                expiresAt = now + THIRTY_DAYS_MS,
                sizeBytes = sizeBytes,
                fileCount = fileCount,
                includesExtras = deleteExtras,
                linkedRepoOwner = entity.linkedRepoOwner,
                linkedRepoName = entity.linkedRepoName,
                linkedBranch = entity.linkedBranch,
                lastSyncedSha = entity.lastSyncedSha,
                bundleId = entity.bundleId,
                bundleName = entity.bundleName
            )

            trashMutex.withLock {
                val current = readTrashIndexUnsafe().filterNot { it.trashId == trashId || it.projectId == projectId }
                writeTrashIndexUnsafe(listOf(entry) + current)
            }

            cachedStorageBytes.remove(projectId)
            onProjectFilesChanged?.invoke(projectId)
            projectDao.deleteById(projectId)
            switchActiveProjectIfNeeded(projectId)
            entry
        }

    suspend fun removeProjectFromListOnly(projectId: String) = withContext(Dispatchers.IO) {
        projectDao.getById(projectId) ?: return@withContext
        cachedStorageBytes.remove(projectId)
        onProjectFilesChanged?.invoke(projectId)
        projectDao.deleteById(projectId)
        switchActiveProjectIfNeeded(projectId)
    }

    suspend fun restoreFromTrash(trashId: String): AddonProject? = withContext(Dispatchers.IO) {
        val entry = trashMutex.withLock {
            val list = readTrashIndexUnsafe()
            val found = list.firstOrNull { it.trashId == trashId } ?: return@withContext null
            writeTrashIndexUnsafe(list.filterNot { it.trashId == trashId })
            found
        }
        val trashDir = File(entry.trashDirPath)
        val restoreDir = File(entry.originalRootPath)
        if (trashDir.exists()) {
            restoreDir.parentFile?.mkdirs()
            if (restoreDir.exists()) restoreDir.deleteRecursively()
            if (!trashDir.renameTo(restoreDir)) {
                restoreDir.mkdirs()
                trashDir.copyRecursively(restoreDir, overwrite = true)
                trashDir.deleteRecursively()
            }
        } else {
            restoreDir.mkdirs()
        }

        val entity = ProjectEntity(
            id = entry.projectId,
            name = entry.name,
            description = entry.description,
            rootPath = restoreDir.canonicalPath,
            bpDirName = entry.bpDirName,
            rpDirName = entry.rpDirName,
            targetMcVersion = entry.targetMcVersion,
            linkedRepoOwner = entry.linkedRepoOwner,
            linkedRepoName = entry.linkedRepoName,
            linkedBranch = entry.linkedBranch,
            lastSyncedSha = entry.lastSyncedSha,
            updatedAt = System.currentTimeMillis(),
            bundleId = entry.bundleId,
            bundleName = entry.bundleName
        )
        projectDao.upsert(entity)
        val restoredBytes = calculateStorageBytes(restoreDir)
        cachedStorageBytes[entity.id] = restoredBytes
        storageSizeVersion.value = storageSizeVersion.value + 1
        onProjectFilesChanged?.invoke(entity.id)
        settingsDataStore.setActiveProjectId(entity.id)
        val overrides = settingsDataStore.projectValidationOverridesFlow.first()
        entity.toDomain(overrides[entity.id], restoredBytes)
    }

    suspend fun permanentlyDeleteTrashItem(trashId: String) = withContext(Dispatchers.IO) {
        val removed = trashMutex.withLock {
            val list = readTrashIndexUnsafe()
            val target = list.firstOrNull { it.trashId == trashId }
            writeTrashIndexUnsafe(list.filterNot { it.trashId == trashId })
            target
        } ?: return@withContext
        File(removed.trashDirPath).deleteRecursively()
        File(snapshotsRootDir, removed.projectId).deleteRecursively()
        settingsDataStore.clearProjectState(removed.projectId)
    }

    suspend fun emptyTrash(): Int = withContext(Dispatchers.IO) {
        val items = trashMutex.withLock {
            val list = readTrashIndexUnsafe()
            writeTrashIndexUnsafe(emptyList())
            list
        }
        items.forEach { item ->
            File(item.trashDirPath).deleteRecursively()
            File(snapshotsRootDir, item.projectId).deleteRecursively()
            settingsDataStore.clearProjectState(item.projectId)
        }
        items.size
    }

    suspend fun purgeExpiredTrash(nowMs: Long = System.currentTimeMillis()): Int = withContext(Dispatchers.IO) {
        val expired = trashMutex.withLock {
            val list = readTrashIndexUnsafe()
            val (dead, keep) = list.partition { it.expiresAt <= nowMs }
            if (dead.isNotEmpty()) {
                writeTrashIndexUnsafe(keep)
            }
            dead
        }
        expired.forEach { item ->
            File(item.trashDirPath).deleteRecursively()
            File(snapshotsRootDir, item.projectId).deleteRecursively()
            settingsDataStore.clearProjectState(item.projectId)
        }
        expired.size
    }

    suspend fun deleteProject(projectId: String) = withContext(Dispatchers.IO) {
        val entity = projectDao.getById(projectId) ?: return@withContext
        File(entity.rootPath).deleteRecursively()
        File(snapshotsRootDir, projectId).deleteRecursively()
        settingsDataStore.clearProjectState(projectId)
        cachedStorageBytes.remove(projectId)
        onProjectFilesChanged?.invoke(projectId)
        projectDao.deleteById(projectId)
        switchActiveProjectIfNeeded(projectId)
    }

    private suspend fun switchActiveProjectIfNeeded(removedProjectId: String) {
        val active = settingsDataStore.activeProjectIdFlow.first()
        if (active == removedProjectId) {
            val next = projectDao.observeAll().first().firstOrNull()
            settingsDataStore.setActiveProjectId(next?.id)
        }
    }

    private fun readTrashIndexUnsafe(): List<TrashEntry> {
        if (!trashIndexFile.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<TrashEntry>>(trashIndexFile.readText())
        }.getOrElse { emptyList() }
    }

    private fun writeTrashIndexUnsafe(entries: List<TrashEntry>) {
        trashRootDir.mkdirs()
        trashIndexFile.writeText(json.encodeToString(entries))
        _trashItemsFlow.value = entries
    }

    suspend fun updateProjectGitLink(
        projectId: String,
        owner: String?,
        repo: String?,
        branch: String?,
        lastSyncedSha: String?
    ) {
        val existing = projectDao.getById(projectId) ?: return
        projectDao.upsert(
            existing.copy(
                linkedRepoOwner = owner,
                linkedRepoName = repo,
                linkedBranch = branch,
                lastSyncedSha = lastSyncedSha,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun updateProjectTargetVersion(projectId: String, version: MinecraftTargetVersion) {
        val existing = projectDao.getById(projectId) ?: return
        projectDao.upsert(existing.copy(targetMcVersion = version.name, updatedAt = System.currentTimeMillis()))
    }

    suspend fun listFiles(
        project: AddonProject,
        pins: List<FilePinEntity> = emptyList(),
        sortMode: FileSortMode = FileSortMode.NAME_ASC,
        filterType: FileType? = null,
        searchQuery: String = ""
    ): List<FileNode> = withContext(Dispatchers.IO) {
        val root = File(project.rootPath)
        if (!root.exists()) return@withContext emptyList()
        val pinnedSet = pins.filter { it.isPinned }.map { it.relativePath }.toSet()

        val nodes = mutableListOf<FileNode>()
        root.walkTopDown()
            .onEnter { dir ->
                val name = dir.name
                name != ".git" && name != ".studio" && name != "snapshots"
            }
            .forEach { file ->
                if (file == root) return@forEach
                val rel = file.relativeTo(root).path.replace('\\', '/')
                val depth = rel.count { it == '/' }
                val fileType = FileType.fromName(file.name, file.isDirectory)
                val side = when {
                    rel == project.bpDirName || rel.startsWith("${project.bpDirName}/") -> PackSide.BP
                    rel == project.rpDirName || rel.startsWith("${project.rpDirName}/") -> PackSide.RP
                    else -> PackSide.ROOT
                }
                nodes += FileNode(
                    relativePath = rel,
                    name = file.name,
                    isDirectory = file.isDirectory,
                    fileType = fileType,
                    packSide = side,
                    sizeBytes = if (file.isFile) file.length() else 0L,
                    lastModified = file.lastModified(),
                    depth = depth,
                    isPinned = rel in pinnedSet
                )
            }

        val filtered = nodes.filter { node ->
            val matchesQuery = searchQuery.isBlank() ||
                node.name.contains(searchQuery, ignoreCase = true) ||
                node.relativePath.contains(searchQuery, ignoreCase = true)
            val matchesType = filterType == null || node.fileType == filterType || (searchQuery.isBlank() && node.isDirectory)
            matchesQuery && matchesType
        }

        val comparator = when (sortMode) {
            FileSortMode.NAME_ASC -> compareBy<FileNode>({ !it.isDirectory }, { it.name.lowercase() })
            FileSortMode.MODIFIED_DESC -> compareBy<FileNode>({ !it.isDirectory }, { -it.lastModified })
            FileSortMode.TYPE -> compareBy<FileNode>({ !it.isDirectory }, { it.fileType.name }, { it.name.lowercase() })
            FileSortMode.SIZE_DESC -> compareBy<FileNode>({ !it.isDirectory }, { -it.sizeBytes })
        }

        if (searchQuery.isNotBlank() || filterType != null) {
            filtered.sortedWith(comparator)
        } else {
            val byParent = filtered.groupBy { it.relativePath.substringBeforeLast('/', "") }
            val ordered = ArrayList<FileNode>(filtered.size)
            fun appendChildren(parentPath: String) {
                val children = byParent[parentPath].orEmpty().sortedWith(comparator)
                for (child in children) {
                    ordered += child
                    if (child.isDirectory) {
                        appendChildren(child.relativePath)
                    }
                }
            }
            appendChildren("")
            ordered
        }
    }

    fun resolveSafe(project: AddonProject, relativePath: String): File {
        val root = File(project.rootPath).canonicalFile
        val clean = relativePath.trimStart('/').replace('\\', '/')
        val target = File(root, clean).canonicalFile
        if (target != root && !target.path.startsWith(root.path + File.separator)) {
            throw SecurityException("Path traversal blocked: $relativePath")
        }
        return target
    }

    suspend fun readText(project: AddonProject, relativePath: String): String = withContext(Dispatchers.IO) {
        val file = resolveSafe(project, relativePath)
        if (!file.exists() || !file.isFile) "" else file.readText()
    }

    suspend fun writeText(project: AddonProject, relativePath: String, content: String) = withContext(Dispatchers.IO) {
        val file = resolveSafe(project, relativePath)
        file.parentFile?.mkdirs()
        file.writeText(content)
        touchProject(project.id)
    }

    suspend fun writeBytes(project: AddonProject, relativePath: String, bytes: ByteArray) = withContext(Dispatchers.IO) {
        val file = resolveSafe(project, relativePath)
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
        touchProject(project.id)
    }

    suspend fun createFileOrFolder(
        project: AddonProject,
        relativePath: String,
        isDirectory: Boolean,
        initialContent: String = ""
    ) = withContext(Dispatchers.IO) {
        val file = resolveSafe(project, relativePath)
        if (isDirectory) {
            file.mkdirs()
        } else {
            file.parentFile?.mkdirs()
            file.writeText(initialContent)
        }
        pushUndo(FileUndoAction("Undo create ${file.name}") {
            withContext(Dispatchers.IO) { file.deleteRecursively() }
        })
        touchProject(project.id)
    }

    suspend fun renameFile(project: AddonProject, relativePath: String, newName: String): String =
        withContext(Dispatchers.IO) {
            val safeNewName = newName.trim().replace("/", "_").replace("\\", "_")
            val src = resolveSafe(project, relativePath)
            val parentRel = relativePath.substringBeforeLast('/', "")
            val destRel = if (parentRel.isEmpty()) safeNewName else "$parentRel/$safeNewName"
            val dest = resolveSafe(project, destRel)
            src.renameTo(dest)
            pushUndo(FileUndoAction("Undo rename to $safeNewName") {
                withContext(Dispatchers.IO) { dest.renameTo(src) }
            })
            touchProject(project.id)
            destRel
        }

    suspend fun copyOrMoveFiles(
        project: AddonProject,
        relativePaths: List<String>,
        targetDirRelative: String,
        move: Boolean
    ) = withContext(Dispatchers.IO) {
        val targetDir = resolveSafe(project, targetDirRelative).apply { mkdirs() }
        val movedPairs = mutableListOf<Pair<File, File>>()
        relativePaths.forEach { rel ->
            val src = resolveSafe(project, rel)
            if (!src.exists()) return@forEach
            var dest = File(targetDir, src.name).canonicalFile
            if (dest == src) {
                val base = src.nameWithoutExtension
                val ext = if (src.extension.isNotEmpty()) ".${src.extension}" else ""
                dest = File(targetDir, "${base}_copy$ext").canonicalFile
            }
            if (src.isDirectory) {
                src.copyRecursively(dest, overwrite = true)
            } else {
                src.copyTo(dest, overwrite = true)
            }
            if (move) {
                src.deleteRecursively()
                movedPairs += src to dest
            } else {
                movedPairs += src to dest
            }
        }
        pushUndo(FileUndoAction(if (move) "Undo move" else "Undo copy") {
            withContext(Dispatchers.IO) {
                movedPairs.forEach { (orig, copied) ->
                    if (move) copied.renameTo(orig) else copied.deleteRecursively()
                }
            }
        })
        touchProject(project.id)
    }

    suspend fun duplicateFile(project: AddonProject, relativePath: String) = withContext(Dispatchers.IO) {
        val src = resolveSafe(project, relativePath)
        if (!src.exists()) return@withContext
        val parent = src.parentFile ?: return@withContext
        val base = src.nameWithoutExtension
        val ext = if (src.extension.isNotEmpty()) ".${src.extension}" else ""
        var index = 1
        var candidate = File(parent, "${base}_copy$ext")
        while (candidate.exists()) {
            index++
            candidate = File(parent, "${base}_copy$index$ext")
        }
        if (src.isDirectory) src.copyRecursively(candidate) else src.copyTo(candidate)
        pushUndo(FileUndoAction("Undo duplicate ${src.name}") {
            withContext(Dispatchers.IO) { candidate.deleteRecursively() }
        })
        touchProject(project.id)
    }

    suspend fun deleteFiles(project: AddonProject, relativePaths: List<String>) = withContext(Dispatchers.IO) {
        val backupMap = mutableListOf<Pair<File, ByteArray?>>()
        relativePaths.forEach { rel ->
            val target = resolveSafe(project, rel)
            if (!target.exists()) return@forEach
            if (target.isFile) {
                backupMap += target to target.readBytes()
            } else {
                target.walkTopDown().filter { it.isFile }.forEach { child ->
                    backupMap += child to child.readBytes()
                }
            }
            target.deleteRecursively()
        }
        if (backupMap.isNotEmpty()) {
            pushUndo(FileUndoAction("Undo delete (${relativePaths.size} item(s))") {
                withContext(Dispatchers.IO) {
                    backupMap.forEach { (file, bytes) ->
                        file.parentFile?.mkdirs()
                        if (bytes != null) file.writeBytes(bytes)
                    }
                }
            })
        }
        touchProject(project.id)
    }

    fun canUndo(): Boolean = undoStack.isNotEmpty()
    fun peekUndoLabel(): String? = undoStack.lastOrNull()?.label

    suspend fun undoLast(): String? {
        val action = undoStack.removeLastOrNull() ?: return null
        action.undoBlock()
        return action.label
    }

    suspend fun togglePinFile(projectId: String, relativePath: String) {
        val current = filePinDao.observeForProject(projectId).first()
            .firstOrNull { it.relativePath == relativePath }
        filePinDao.upsert(
            FilePinEntity(
                projectId = projectId,
                relativePath = relativePath,
                isPinned = !(current?.isPinned ?: false),
                lastOpenedAt = current?.lastOpenedAt ?: System.currentTimeMillis()
            )
        )
    }

    suspend fun markFileOpened(projectId: String, relativePath: String) {
        val current = filePinDao.observeForProject(projectId).first()
            .firstOrNull { it.relativePath == relativePath }
        filePinDao.upsert(
            FilePinEntity(
                projectId = projectId,
                relativePath = relativePath,
                isPinned = current?.isPinned ?: false,
                lastOpenedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun repairPackStructure(project: AddonProject): List<String> = withContext(Dispatchers.IO) {
        val fixes = mutableListOf<String>()
        val root = File(project.rootPath)
        val bpDir = File(root, project.bpDirName).apply { if (!exists()) { mkdirs(); fixes += "Created missing BP directory" } }
        val rpDir = File(root, project.rpDirName).apply { if (!exists()) { mkdirs(); fixes += "Created missing RP directory" } }

        val rpManifestFile = File(rpDir, "manifest.json")
        var rpHeaderUuid = UUID.randomUUID().toString()
        if (!rpManifestFile.exists()) {
            rpManifestFile.writeText(
                ProjectTemplates.buildRpManifestJson(project.name, project.description, rpHeaderUuid, project.targetMcVersion)
            )
            fixes += "Generated missing RP manifest.json"
        } else {
            runCatching {
                val obj = json.parseToJsonElement(rpManifestFile.readText()).jsonObject
                rpHeaderUuid = obj["header"]?.jsonObject?.get("uuid")?.jsonPrimitive?.content ?: rpHeaderUuid
            }
        }

        val bpManifestFile = File(bpDir, "manifest.json")
        if (!bpManifestFile.exists()) {
            val hasScripts = File(bpDir, "scripts").exists()
            bpManifestFile.writeText(
                ProjectTemplates.buildBpManifestJson(project.name, project.description, rpHeaderUuid, project.targetMcVersion, hasScripts)
            )
            fixes += "Generated missing BP manifest.json"
        } else {
            runCatching {
                val obj = json.parseToJsonElement(bpManifestFile.readText()).jsonObject
                val deps = obj["dependencies"]?.jsonArray?.toMutableList() ?: mutableListOf()
                val hasRpDep = deps.any {
                    it.jsonObject["uuid"]?.jsonPrimitive?.content == rpHeaderUuid
                }
                if (!hasRpDep) {
                    val newDep = buildJsonObject {
                        put("uuid", JsonPrimitive(rpHeaderUuid))
                        put("version", buildJsonArray { add(JsonPrimitive(1)); add(JsonPrimitive(0)); add(JsonPrimitive(0)) })
                    }
                    val updated = buildJsonObject {
                        obj.forEach { (k, v) ->
                            if (k == "dependencies") {
                                put(k, JsonArray(deps + newDep))
                            } else {
                                put(k, v)
                            }
                        }
                        if (!obj.containsKey("dependencies")) {
                            put("dependencies", JsonArray(listOf(newDep)))
                        }
                    }
                    val prettyJson = Json { prettyPrint = true }
                    bpManifestFile.writeText(prettyJson.encodeToString(JsonObject.serializer(), updated))
                    fixes += "Linked BP dependency UUID to RP header"
                }
            }
        }

        val defaultIcon = ProjectTemplates.generateDefaultPackIconPng()
        if (!File(bpDir, "pack_icon.png").exists()) {
            File(bpDir, "pack_icon.png").writeBytes(defaultIcon)
            fixes += "Restored missing BP pack_icon.png"
        }
        if (!File(rpDir, "pack_icon.png").exists()) {
            File(rpDir, "pack_icon.png").writeBytes(defaultIcon)
            fixes += "Restored missing RP pack_icon.png"
        }
        touchProject(project.id)
        fixes
    }

    fun buildInstallIntoMinecraftIntent(mcaddonFile: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", mcaddonFile)
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/octet-stream")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            val minecraftPm = context.packageManager.getLaunchIntentForPackage("com.mojang.minecraftpe")
            if (minecraftPm != null) {
                setPackage("com.mojang.minecraftpe")
            }
        }
        return viewIntent
    }

    fun calculateStorageBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    suspend fun upsertImportedProject(entity: ProjectEntity, setActive: Boolean = true): AddonProject =
        withContext(Dispatchers.IO) {
            projectDao.upsert(entity)
            val bytes = calculateStorageBytes(File(entity.rootPath))
            cachedStorageBytes[entity.id] = bytes
            storageSizeVersion.value = storageSizeVersion.value + 1
            onProjectFilesChanged?.invoke(entity.id)
            if (setActive) settingsDataStore.setActiveProjectId(entity.id)
            val overrides = settingsDataStore.projectValidationOverridesFlow.first()
            entity.toDomain(overrides[entity.id], bytes)
        }

    private fun pushUndo(action: FileUndoAction) {
        if (undoStack.size >= 25) undoStack.removeFirst()
        undoStack.addLast(action)
    }

    private suspend fun touchProject(projectId: String) {
        onProjectFilesChanged?.invoke(projectId)
        projectDao.getById(projectId)?.let {
            scheduleStorageRefresh(projectId, it.rootPath)
            projectDao.upsert(it.copy(updatedAt = System.currentTimeMillis()))
        }
    }

    private fun ProjectEntity.toDomain(valOverride: ProjectValidationOverride?, cachedBytes: Long = 0L): AddonProject {
        val mcVer = runCatching { MinecraftTargetVersion.valueOf(targetMcVersion) }
            .getOrElse { MinecraftTargetVersion.MC_1_21_0 }
        return AddonProject(
            id = id,
            name = name,
            description = description,
            rootPath = rootPath,
            bpDirName = bpDirName,
            rpDirName = rpDirName,
            targetMcVersion = mcVer,
            linkedRepoOwner = linkedRepoOwner,
            linkedRepoName = linkedRepoName,
            linkedBranch = linkedBranch,
            lastSyncedSha = lastSyncedSha,
            updatedAt = updatedAt,
            storageBytes = cachedBytes,
            detectedVersionLabel = valOverride?.detectedVersionLabel?.takeIf { it.isNotBlank() },
            validationModeOverride = valOverride?.validationModeOverride,
            pinnedVersionOverride = valOverride?.pinnedVersionOverride,
            ignoredRuleCodes = valOverride?.ignoredRuleCodes ?: emptySet(),
            bundleId = bundleId,
            bundleName = bundleName
        )
    }

    companion object {
        const val THIRTY_DAYS_MS: Long = 30L * 24L * 60L * 60L * 1000L
    }
}
