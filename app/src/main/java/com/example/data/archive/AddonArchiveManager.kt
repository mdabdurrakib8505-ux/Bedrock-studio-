package com.example.data.archive

import android.content.Context
import android.net.Uri
import com.example.core.database.ProjectEntity
import com.example.core.datastore.SettingsDataStore
import com.example.core.model.AddonProject
import com.example.core.model.ArchiveProgress
import com.example.core.model.ConflictResolution
import com.example.core.model.ExportFormat
import com.example.core.model.ImportConflict
import com.example.core.model.ImportReport
import com.example.core.model.MinecraftTargetVersion
import com.example.core.model.ValidationSeverity
import com.example.data.validation.AddonValidator
import com.example.data.workspace.ProjectWorkspaceManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AddonArchiveManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val workspaceManager: ProjectWorkspaceManager,
    private val validator: AddonValidator,
    private val settingsDataStore: SettingsDataStore,
    private val json: Json
) {
    init {
        validator.loadCatalogFromAssets(context)
    }

    fun unzipSafely(
        input: InputStream,
        destDir: File,
        maxBytes: Long = DEFAULT_MAX_BYTES,
        isCancelled: () -> Boolean = { false },
        onProgress: ((ArchiveProgress) -> Unit)? = null
    ) {
        val canonicalDest = destDir.canonicalFile
        canonicalDest.mkdirs()
        var totalBytes = 0L
        var entryCount = 0

        try {
            ZipInputStream(input.buffered(65536)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (isCancelled()) throw IOException("Archive import cancelled by user")
                    val entryName = entry.name.replace('\\', '/')
                    if (entryName.startsWith("/") || entryName.contains("..")) {
                        throw SecurityException("Blocked zip-slip entry: ${entry.name}")
                    }
                    val outFile = File(canonicalDest, entryName).canonicalFile
                    if (outFile != canonicalDest && !outFile.path.startsWith(canonicalDest.path + File.separator)) {
                        throw SecurityException("Blocked zip-slip entry: ${entry.name}")
                    }

                    entryCount++
                    onProgress?.invoke(ArchiveProgress(entryCount, totalBytes, entryName))

                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        outFile.outputStream().buffered(32768).use { out ->
                            val buf = ByteArray(16384)
                            var n: Int
                            while (zis.read(buf).also { n = it } > 0) {
                                if (isCancelled()) throw IOException("Archive import cancelled by user")
                                totalBytes += n
                                if (totalBytes > maxBytes) {
                                    throw IOException("Archive exceeds max size limit (${maxBytes / (1024 * 1024)} MB)")
                                }
                                out.write(buf, 0, n)
                            }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        } catch (e: ZipException) {
            throw IOException("Corrupt or invalid zip archive: ${e.message}", e)
        }
    }

    suspend fun inspectConflicts(
        uri: Uri,
        targetProject: AddonProject?
    ): List<ImportConflict> = withContext(Dispatchers.IO) {
        if (targetProject == null) return@withContext emptyList()
        val tempDir = File(context.cacheDir, "import_probe_${UUID.randomUUID().toString().take(6)}")
        try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                unzipSafely(stream, tempDir)
            } ?: throw IOException("Unable to open selected file")

            val targetRoot = File(targetProject.rootPath)
            val conflicts = mutableListOf<ImportConflict>()
            tempDir.walkTopDown().filter { it.isFile }.forEach { incoming ->
                val rel = incoming.relativeTo(tempDir).path.replace('\\', '/')
                val existing = File(targetRoot, rel)
                if (existing.exists()) {
                    conflicts += ImportConflict(rel, existing.length(), incoming.length())
                }
            }
            conflicts
        } finally {
            tempDir.deleteRecursively()
        }
    }

    fun importArchiveAsProject(
        uri: Uri,
        displayName: String,
        targetProject: AddonProject? = null,
        conflictResolution: ConflictResolution = ConflictResolution.KEEP_BOTH,
        isCancelled: () -> Boolean = { false },
        onProgress: ((ArchiveProgress) -> Unit)? = null
    ): Flow<Result<ImportReport>> = flow {
        val tempDir = File(context.cacheDir, "import_stage_${UUID.randomUUID().toString().take(8)}")
        try {
            val lowerName = displayName.lowercase()
            if (lowerName.endsWith(".bbmodel")) {
                val proj = targetProject ?: workspaceManager.createProject(
                    name = displayName.substringBeforeLast('.'),
                    description = "Imported Blockbench model",
                    template = com.example.core.model.ProjectTemplate.BLANK,
                    mcVersion = MinecraftTargetVersion.MC_1_21_0
                )
                val content = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: throw IOException("Could not read .bbmodel file")
                val safeName = displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                val targetPath = "${proj.rpDirName}/models/entity/$safeName"
                workspaceManager.writeText(proj, targetPath, content)
                emit(
                    Result.success(
                        ImportReport(
                            projectId = proj.id,
                            projectName = proj.name,
                            detectedBp = true,
                            detectedRp = true,
                            importedFilesCount = 1,
                            skippedFilesCount = 0,
                            warnings = emptyList(),
                            missingFiles = emptyList()
                        )
                    )
                )
                return@flow
            }

            onProgress?.invoke(ArchiveProgress(0, 0L, displayName, phase = "Unpacking"))
            context.contentResolver.openInputStream(uri)?.use { input ->
                unzipSafely(input, tempDir, isCancelled = isCancelled, onProgress = onProgress)
            } ?: throw IOException("Unable to read archive stream")

            // Handle nested .mcpack / .zip inside .mcaddon (recursive depth <= 2, preserving .geo.zip inside models/)
            onProgress?.invoke(ArchiveProgress(0, 0L, "Checking nested packs...", phase = "Detecting packs"))
            tempDir.walkTopDown().maxDepth(3)
                .filter { f ->
                    f.isFile &&
                        (f.name.endsWith(".mcpack", true) || f.name.endsWith(".zip", true)) &&
                        !f.name.endsWith(".geo.zip", true) &&
                        !f.path.replace('\\', '/').contains("/models/")
                }
                .toList()
                .forEach { nested ->
                    if (isCancelled()) throw IOException("Archive import cancelled by user")
                    val subDir = File(nested.parentFile, nested.nameWithoutExtension)
                    nested.inputStream().use { unzipSafely(it, subDir, isCancelled = isCancelled, onProgress = onProgress) }
                    nested.delete()
                }

            val manifests = tempDir.walkTopDown().filter { it.isFile && it.name.equals("manifest.json", ignoreCase = true) }.toList()
            val warnings = mutableListOf<String>()
            var bpSourceDir: File? = null
            var rpSourceDir: File? = null

            manifests.forEach { mf ->
                val obj = runCatching { json.parseToJsonElement(mf.readText()).jsonObject }.getOrNull()
                val modules = obj?.get("modules")?.jsonArray
                val types = modules?.mapNotNull { it.jsonObject["type"]?.jsonPrimitive?.content } ?: emptyList()
                when {
                    types.any { it == "data" || it == "script" } && bpSourceDir == null -> bpSourceDir = mf.parentFile
                    types.any { it == "resources" } && rpSourceDir == null -> rpSourceDir = mf.parentFile
                    else -> warnings += "Unclassified pack manifest at ${mf.relativeTo(tempDir).path}"
                }
            }

            if (manifests.isEmpty()) {
                warnings += "No manifest.json found; imported files into workspace root."
            }

            onProgress?.invoke(ArchiveProgress(0, 0L, "Copying pack files...", phase = "Indexing"))
            val projId = targetProject?.id ?: "proj_${UUID.randomUUID().toString().take(8)}"
            val cleanTitle = displayName.substringBeforeLast('.').ifBlank { "Imported Addon" }
            val projRoot = targetProject?.let { File(it.rootPath) }
                ?: File(workspaceManager.projectsRootDir, projId).apply { mkdirs() }
            val bpName = targetProject?.bpDirName ?: "behavior_pack"
            val rpName = targetProject?.rpDirName ?: "resource_pack"

            var importedCount = 0
            var skippedCount = 0

            fun copyPack(src: File, dest: File) {
                src.walkTopDown().filter { it.isFile }.forEach { f ->
                    val rel = f.relativeTo(src).path
                    val destFile = File(dest, rel)
                    if (destFile.exists()) {
                        when (conflictResolution) {
                            ConflictResolution.SKIP -> {
                                skippedCount++
                                return@forEach
                            }
                            ConflictResolution.KEEP_BOTH -> {
                                val alt = File(destFile.parentFile, "${destFile.nameWithoutExtension}_imported.${destFile.extension}")
                                alt.parentFile?.mkdirs()
                                f.copyTo(alt, overwrite = true)
                                importedCount++
                                return@forEach
                            }
                            ConflictResolution.OVERWRITE -> Unit
                        }
                    }
                    destFile.parentFile?.mkdirs()
                    f.copyTo(destFile, overwrite = true)
                    importedCount++
                }
            }

            bpSourceDir?.let { copyPack(it, File(projRoot, bpName)) }
            rpSourceDir?.let { copyPack(it, File(projRoot, rpName)) }
            if (bpSourceDir == null && rpSourceDir == null) {
                copyPack(tempDir, projRoot)
            }

            val savedBase = targetProject ?: workspaceManager.upsertImportedProject(
                ProjectEntity(
                    id = projId,
                    name = cleanTitle,
                    description = "Imported from $displayName",
                    rootPath = projRoot.canonicalPath,
                    bpDirName = bpName,
                    rpDirName = rpName,
                    targetMcVersion = MinecraftTargetVersion.MC_1_21_0.name
                )
            )

            onProgress?.invoke(ArchiveProgress(importedCount, 0L, "Running Bedrock checks...", phase = "Validating"))
            val detectedVer = validator.detectProjectTargetVersion(savedBase)
            settingsDataStore.updateProjectValidationOverride(savedBase.id) { prev ->
                prev.copy(detectedVersionLabel = detectedVer)
            }
            val savedProject = savedBase.copy(detectedVersionLabel = detectedVer)
            val currentSettings = settingsDataStore.settingsFlow.first()
            val issues = validator.validateProject(savedProject, currentSettings)
            val groups = validator.groupDiagnostics(issues)
            val contentCounts = validator.countAddonContent(savedProject)
            val (bpPackName, rpPackName) = validator.readPackDisplayNames(savedProject)
            val uuidHealthy = issues.none { it.ruleCode.contains("UUID") }
            val missing = issues.filter { it.ruleCode.contains("MISSING") }.map { "${it.filePath}: ${it.message}" }
            val hasActionable = warnings.isNotEmpty() || issues.any {
                it.severity == ValidationSeverity.ERROR || it.severity == ValidationSeverity.WARNING
            }

            emit(
                Result.success(
                    ImportReport(
                        projectId = savedProject.id,
                        projectName = savedProject.name,
                        detectedBp = bpSourceDir != null || File(projRoot, bpName).exists(),
                        detectedRp = rpSourceDir != null || File(projRoot, rpName).exists(),
                        importedFilesCount = importedCount,
                        skippedFilesCount = skippedCount,
                        warnings = warnings + issues.map { "[${it.severity}] ${it.filePath}: ${it.message}" },
                        missingFiles = missing,
                        detectedVersionLabel = "Auto ($detectedVer)",
                        bpPackName = bpPackName,
                        rpPackName = rpPackName,
                        uuidHealthy = uuidHealthy,
                        entityCount = (contentCounts["Entities (BP)"] ?: 0) + (contentCounts["Client Entities (RP)"] ?: 0),
                        modelCount = contentCounts["Models"] ?: 0,
                        textureCount = contentCounts["Textures"] ?: 0,
                        scriptCount = contentCounts["Scripts"] ?: 0,
                        soundCount = File(File(projRoot, rpName), "sounds").let { sd ->
                            if (sd.exists()) sd.walkTopDown().count { it.isFile } else 0
                        },
                        contentCounts = contentCounts,
                        issues = issues,
                        diagnosticGroups = groups,
                        hasActionableProblems = hasActionable
                    )
                )
            )
        } catch (t: Throwable) {
            emit(Result.failure(t))
        } finally {
            tempDir.deleteRecursively()
        }
    }.flowOn(Dispatchers.IO)

    suspend fun exportPackToFile(
        project: AddonProject,
        format: ExportFormat,
        bumpPatchVersion: Boolean,
        ignoreWarnings: Boolean = true
    ): Result<File> = withContext(Dispatchers.IO) {
        val currentSettings = settingsDataStore.settingsFlow.first()
        val issues = validator.validateProject(project, currentSettings)
        val errors = issues.filter { it.severity == ValidationSeverity.ERROR }
        if (errors.isNotEmpty()) {
            return@withContext Result.failure(
                IllegalStateException("Export blocked by ${errors.size} validation error(s): ${errors.first().message}")
            )
        }
        if (!ignoreWarnings && issues.isNotEmpty()) {
            return@withContext Result.failure(
                IllegalStateException("Export paused on ${issues.size} warning(s)")
            )
        }

        if (bumpPatchVersion) {
            bumpManifestPatchVersion(File(project.rootPath, "${project.bpDirName}/manifest.json"))
            bumpManifestPatchVersion(File(project.rootPath, "${project.rpDirName}/manifest.json"))
        }

        val slug = project.name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifBlank { "addon" }
        val outFile = File(workspaceManager.exportsDir, "$slug${format.extension}")
        outFile.outputStream().use { out ->
            writeProjectArchive(project, format, out)
        }
        Result.success(outFile)
    }

    suspend fun exportPackToUri(
        project: AddonProject,
        format: ExportFormat,
        bumpPatchVersion: Boolean,
        targetUri: Uri
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val fileResult = exportPackToFile(project, format, bumpPatchVersion)
        fileResult.fold(
            onSuccess = { file ->
                context.contentResolver.openOutputStream(targetUri)?.use { out ->
                    file.inputStream().use { it.copyTo(out) }
                } ?: return@withContext Result.failure(IOException("Unable to open SAF output stream"))
                Result.success(Unit)
            },
            onFailure = { Result.failure(it) }
        )
    }

    fun writeProjectArchive(project: AddonProject, format: ExportFormat, out: OutputStream) {
        val root = File(project.rootPath)
        val bpDir = File(root, project.bpDirName)
        val rpDir = File(root, project.rpDirName)

        ZipOutputStream(BufferedOutputStream(out)).use { zip ->
            fun addDir(dir: File, prefix: String) {
                if (!dir.exists()) return
                dir.walkTopDown()
                    .filter { file ->
                        file.isFile &&
                            !file.path.contains("${File.separator}.studio${File.separator}") &&
                            !file.path.contains("${File.separator}.git${File.separator}") &&
                            !file.path.contains("${File.separator}snapshots${File.separator}") &&
                            file.name != ".DS_Store"
                    }
                    .forEach { file ->
                        val rel = file.relativeTo(dir).path.replace('\\', '/')
                        val entryPath = if (prefix.isEmpty()) rel else "$prefix/$rel"
                        zip.putNextEntry(ZipEntry(entryPath))
                        file.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
            }

            when (format) {
                ExportFormat.MCADDON -> {
                    addDir(bpDir, bpDir.name)
                    addDir(rpDir, rpDir.name)
                }
                ExportFormat.MCPACK_BP -> addDir(bpDir, "")
                ExportFormat.MCPACK_RP -> addDir(rpDir, "")
                ExportFormat.ZIP -> addDir(root, "")
            }
        }
    }

    suspend fun exportCloudBackupBundle(uri: Uri): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            var count = 0
            context.contentResolver.openOutputStream(uri)?.use { out ->
                ZipOutputStream(BufferedOutputStream(out)).use { zip ->
                    val root = workspaceManager.projectsRootDir
                    root.walkTopDown().filter { it.isFile }.forEach { f ->
                        val rel = f.relativeTo(root).path.replace('\\', '/')
                        zip.putNextEntry(ZipEntry("projects/$rel"))
                        f.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                        count++
                    }
                }
            } ?: throw IOException("Unable to write backup bundle")
            count
        }
    }

    suspend fun restoreCloudBackupBundle(uri: Uri): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val stage = File(context.cacheDir, "restore_${UUID.randomUUID().toString().take(6)}")
            try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    unzipSafely(input, stage)
                } ?: throw IOException("Unable to open backup bundle")

                val projectsDir = File(stage, "projects")
                var restoredProjects = 0
                projectsDir.listFiles()?.filter { it.isDirectory }?.forEach { projDir ->
                    val dest = File(workspaceManager.projectsRootDir, projDir.name)
                    projDir.copyRecursively(dest, overwrite = true)
                    val bpName = dest.listFiles()?.firstOrNull { it.isDirectory && it.name.endsWith("_bp") }?.name
                        ?: dest.listFiles()?.firstOrNull { it.isDirectory && File(it, "manifest.json").exists() }?.name
                        ?: "behavior_pack"
                    val rpName = dest.listFiles()?.firstOrNull { it.isDirectory && it.name.endsWith("_rp") }?.name
                        ?: dest.listFiles()?.firstOrNull { it.isDirectory && it.name != bpName && File(it, "manifest.json").exists() }?.name
                        ?: "resource_pack"
                    workspaceManager.upsertImportedProject(
                        ProjectEntity(
                            id = projDir.name,
                            name = projDir.name.removePrefix("proj_").ifBlank { "Restored Addon" },
                            description = "Restored from cloud backup",
                            rootPath = dest.canonicalPath,
                            bpDirName = bpName,
                            rpDirName = rpName,
                            targetMcVersion = MinecraftTargetVersion.MC_1_21_0.name
                        )
                    )
                    restoredProjects++
                }
                restoredProjects
            } finally {
                stage.deleteRecursively()
            }
        }
    }

    private fun bumpManifestPatchVersion(manifestFile: File) {
        if (!manifestFile.exists()) return
        runCatching {
            val obj = json.parseToJsonElement(manifestFile.readText()).jsonObject
            val header = obj["header"]?.jsonObject ?: return
            val versionArr = header["version"]?.jsonArray ?: return
            if (versionArr.size < 3) return
            val major = versionArr[0].jsonPrimitive.intOrNull ?: 1
            val minor = versionArr[1].jsonPrimitive.intOrNull ?: 0
            val patch = (versionArr[2].jsonPrimitive.intOrNull ?: 0) + 1
            val newVersion = JsonArray(listOf(JsonPrimitive(major), JsonPrimitive(minor), JsonPrimitive(patch)))

            val updatedHeader = JsonObject(header.toMutableMap().apply { put("version", newVersion) })
            val updatedRoot = JsonObject(obj.toMutableMap().apply { put("header", updatedHeader) })
            val pretty = Json { prettyPrint = true }
            manifestFile.writeText(pretty.encodeToString(JsonObject.serializer(), updatedRoot))
        }
    }

    companion object {
        const val DEFAULT_MAX_BYTES = 200L * 1024 * 1024
    }
}
