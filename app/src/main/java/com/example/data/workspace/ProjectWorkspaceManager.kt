package com.example.data.workspace

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.example.core.database.FilePinDao
import com.example.core.database.FilePinEntity
import com.example.core.database.ProjectDao
import com.example.core.database.ProjectEntity
import com.example.core.datastore.SettingsDataStore
import com.example.core.model.AddonProject
import com.example.core.model.FileNode
import com.example.core.model.FileSortMode
import com.example.core.model.FileType
import com.example.core.model.FileUndoAction
import com.example.core.model.MinecraftTargetVersion
import com.example.core.model.PackSide
import com.example.core.model.ProjectTemplate
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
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

    val projectsRootDir: File
        get() = File(context.filesDir, "projects").apply { mkdirs() }

    val exportsDir: File
        get() = File(context.filesDir, "exports").apply { mkdirs() }

    val snapshotsRootDir: File
        get() = File(context.filesDir, "snapshots").apply { mkdirs() }

    fun observeProjects(): Flow<List<AddonProject>> =
        projectDao.observeAll().combine(settingsDataStore.settingsFlow) { list, _ ->
            list.map { entity -> entity.toDomain() }
        }

    fun observePins(projectId: String): Flow<List<FilePinEntity>> =
        filePinDao.observeForProject(projectId)

    suspend fun getProject(projectId: String): AddonProject? =
        projectDao.getById(projectId)?.toDomain()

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
        settingsDataStore.setActiveProjectId(id)
        entity.toDomain()
    }

    suspend fun deleteProject(projectId: String) = withContext(Dispatchers.IO) {
        val entity = projectDao.getById(projectId) ?: return@withContext
        File(entity.rootPath).deleteRecursively()
        File(snapshotsRootDir, projectId).deleteRecursively()
        projectDao.deleteById(projectId)
        val active = settingsDataStore.activeProjectIdFlow.first()
        if (active == projectId) {
            val next = projectDao.observeAll().first().firstOrNull()
            settingsDataStore.setActiveProjectId(next?.id)
        }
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

    suspend fun upsertImportedProject(entity: ProjectEntity): AddonProject {
        projectDao.upsert(entity)
        settingsDataStore.setActiveProjectId(entity.id)
        return entity.toDomain()
    }

    private fun pushUndo(action: FileUndoAction) {
        if (undoStack.size >= 25) undoStack.removeFirst()
        undoStack.addLast(action)
    }

    private suspend fun touchProject(projectId: String) {
        projectDao.getById(projectId)?.let {
            projectDao.upsert(it.copy(updatedAt = System.currentTimeMillis()))
        }
    }

    private fun ProjectEntity.toDomain(): AddonProject {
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
            storageBytes = calculateStorageBytes(File(rootPath))
        )
    }
}
