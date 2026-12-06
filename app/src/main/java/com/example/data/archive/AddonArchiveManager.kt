package com.example.data.archive

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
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
import kotlinx.serialization.encodeToString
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

enum class DetectedPackType(val label: String) {
    BEHAVIOR("Behavior Pack"),
    RESOURCE("Resource Pack"),
    SKIN_PACK("Skin Pack"),
    WORLD_TEMPLATE("World Template"),
    SCRIPT_ONLY("Script API")
}

enum class DuplicateUuidAction(val label: String) {
    KEEP_BOTH("Keep both (new UUIDs)"),
    REPLACE("Replace existing"),
    SKIP("Skip")
}

data class DetectedPackItem(
    val id: String,
    val name: String,
    val description: String,
    val relativeRoot: String,
    val packType: DetectedPackType,
    val headerUuid: String?,
    val versionString: String,
    val dependenciesUuids: List<String>,
    val hasScripts: Boolean,
    val fileCount: Int,
    val totalBytes: Long,
    val selected: Boolean = true,
    val conflictingProjectId: String? = null,
    val conflictingProjectName: String? = null,
    val duplicateAction: DuplicateUuidAction = DuplicateUuidAction.KEEP_BOTH
)

data class ScannedArchivePair(
    val pairId: String,
    val title: String,
    val bpPackId: String? = null,
    val rpPackId: String? = null,
    val standalonePackId: String? = null,
    val pairedBy: String = "UUID match",
    val selected: Boolean = true
)

data class IgnoredArchiveEntry(
    val relativePath: String,
    val reason: String
)

data class ArchiveScanResult(
    val scanId: String,
    val sourceLabel: String,
    val stagedRootDir: File,
    val packs: List<DetectedPackItem>,
    val pairs: List<ScannedArchivePair>,
    val ignoredFiles: List<IgnoredArchiveEntry>,
    val warnings: List<String>,
    val createAsBundleByDefault: Boolean,
    val totalFilesScanned: Int,
    val totalUnpackedBytes: Long
) {
    val requiresUserPreview: Boolean
        get() = packs.size > 2 || pairs.size > 1 || packs.any { it.conflictingProjectId != null } || ignoredFiles.isNotEmpty()
}

data class BatchImportReport(
    val reports: List<ImportReport>,
    val bundleId: String?,
    val bundleName: String?,
    val skippedPacksCount: Int = 0
) {
    val primaryReport: ImportReport? get() = reports.firstOrNull()
    val totalFilesImported: Int get() = reports.sumOf { it.importedFilesCount }
    val hasAnyActionableProblems: Boolean get() = reports.any { it.hasActionableProblems }
}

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

    private data class ExtractCounters(
        var entries: Int = 0,
        var bytes: Long = 0L
    )

    fun unzipSafely(
        input: InputStream,
        destDir: File,
        maxBytes: Long = DEFAULT_MAX_BYTES,
        maxEntries: Int = DEFAULT_MAX_ENTRIES,
        isCancelled: () -> Boolean = { false },
        onProgress: ((ArchiveProgress) -> Unit)? = null
    ) {
        val counters = ExtractCounters()
        unzipSafelyInternal(
            input = input,
            destDir = destDir,
            maxBytes = maxBytes,
            maxEntries = maxEntries,
            counters = counters,
            isCancelled = isCancelled,
            onProgress = onProgress
        )
    }

    private fun unzipSafelyInternal(
        input: InputStream,
        destDir: File,
        maxBytes: Long,
        maxEntries: Int,
        counters: ExtractCounters,
        isCancelled: () -> Boolean,
        onProgress: ((ArchiveProgress) -> Unit)?
    ) {
        val canonicalDest = destDir.canonicalFile
        canonicalDest.mkdirs()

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

                    counters.entries++
                    if (counters.entries > maxEntries) {
                        throw IOException("Archive exceeds max entry limit ($maxEntries entries)")
                    }
                    onProgress?.invoke(ArchiveProgress(counters.entries, counters.bytes, entryName, phase = "Unpacking"))

                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        var entryBytes = 0L
                        val compressed = entry.compressedSize
                        outFile.outputStream().buffered(32768).use { out ->
                            val buf = ByteArray(16384)
                            var n: Int
                            while (zis.read(buf).also { n = it } > 0) {
                                if (isCancelled()) throw IOException("Archive import cancelled by user")
                                entryBytes += n
                                counters.bytes += n
                                if (counters.bytes > maxBytes) {
                                    throw IOException("Archive exceeds max size limit (${maxBytes / (1024 * 1024)} MB)")
                                }
                                if (compressed > 0 && entryBytes > compressed * MAX_COMPRESSION_RATIO && entryBytes > RATIO_GRACE_BYTES) {
                                    throw IOException("Blocked zip-bomb compression ratio (> $MAX_COMPRESSION_RATIO:1) on ${entry.name}")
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

    private fun unpackNestedArchivesRecursively(
        rootDir: File,
        maxDepth: Int = MAX_NESTED_DEPTH,
        maxBytes: Long = DEFAULT_MAX_BYTES,
        maxEntries: Int = DEFAULT_MAX_ENTRIES,
        counters: ExtractCounters,
        ignoredFiles: MutableList<IgnoredArchiveEntry>,
        isCancelled: () -> Boolean,
        onProgress: ((ArchiveProgress) -> Unit)?
    ) {
        var depth = 0
        while (depth < maxDepth) {
            if (isCancelled()) throw IOException("Archive import cancelled by user")
            val candidates = rootDir.walkTopDown()
                .filter { f -> f.isFile && isNestedAddonArchive(rootDir, f) }
                .toList()
            if (candidates.isEmpty()) break

            onProgress?.invoke(
                ArchiveProgress(counters.entries, counters.bytes, "Unpacking depth ${depth + 1} (${candidates.size})", phase = "Detecting packs")
            )
            candidates.forEach { nested ->
                if (isCancelled()) throw IOException("Archive import cancelled by user")
                val rel = nested.relativeTo(rootDir).path.replace('\\', '/')
                val subDir = uniqueSubDir(nested.parentFile ?: rootDir, nested.nameWithoutExtension)
                val res = runCatching {
                    nested.inputStream().use { stream ->
                        unzipSafelyInternal(stream, subDir, maxBytes, maxEntries, counters, isCancelled, onProgress)
                    }
                }
                if (res.isFailure) {
                    subDir.deleteRecursively()
                    val ex = res.exceptionOrNull()
                    if (ex is SecurityException || ex?.message?.contains("max ", true) == true || ex?.message?.contains("ratio", true) == true || ex?.message?.contains("cancelled", true) == true) {
                        throw ex
                    }
                    ignoredFiles += IgnoredArchiveEntry(rel, "Failed to unpack nested archive: ${ex?.message ?: "corrupt"}")
                } else {
                    nested.delete()
                }
            }
            depth++
        }

        // Flag any deeper archives beyond maxDepth cleanly
        rootDir.walkTopDown()
            .filter { f -> f.isFile && isNestedAddonArchive(rootDir, f) }
            .forEach { remaining ->
                val rel = remaining.relativeTo(rootDir).path.replace('\\', '/')
                ignoredFiles += IgnoredArchiveEntry(rel, "Nested archive depth exceeds limit ($maxDepth)")
            }
    }

    private fun isNestedAddonArchive(rootDir: File, f: File): Boolean {
        val low = f.name.lowercase()
        val isArchiveExt = low.endsWith(".zip") ||
            low.endsWith(".mcpack") ||
            low.endsWith(".mcaddon") ||
            low.endsWith(".mcworld") ||
            low.endsWith(".mctemplate")
        if (!isArchiveExt) return false
        if (low.endsWith(".geo.zip")) return false
        val rel = f.relativeTo(rootDir).path.replace('\\', '/').lowercase()
        if (rel.contains("/models/") || rel.startsWith("models/")) return false
        return true
    }

    private fun uniqueSubDir(parent: File, baseName: String): File {
        val clean = baseName.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "pack" }
        var candidate = File(parent, clean)
        var i = 2
        while (candidate.exists()) {
            candidate = File(parent, "${clean}_$i")
            i++
        }
        return candidate
    }

    suspend fun inspectArchive(
        uri: Uri,
        displayName: String,
        maxBytes: Long = DEFAULT_MAX_BYTES,
        maxEntries: Int = DEFAULT_MAX_ENTRIES,
        isCancelled: () -> Boolean = { false },
        onProgress: ((ArchiveProgress) -> Unit)? = null
    ): Result<ArchiveScanResult> = withContext(Dispatchers.IO) {
        val scanId = "scan_${UUID.randomUUID().toString().take(8)}"
        val stageDir = File(context.cacheDir, scanId)
        val ignored = mutableListOf<IgnoredArchiveEntry>()
        val counters = ExtractCounters()
        try {
            onProgress?.invoke(ArchiveProgress(0, 0L, displayName, phase = "Unpacking"))
            context.contentResolver.openInputStream(uri)?.use { stream ->
                unzipSafelyInternal(stream, stageDir, maxBytes, maxEntries, counters, isCancelled, onProgress)
            } ?: return@withContext Result.failure(IOException("Unable to open archive stream"))

            unpackNestedArchivesRecursively(stageDir, MAX_NESTED_DEPTH, maxBytes, maxEntries, counters, ignored, isCancelled, onProgress)
            val result = scanStagedDirectory(scanId, displayName, stageDir, ignored, counters)
            Result.success(result)
        } catch (t: Throwable) {
            stageDir.deleteRecursively()
            Result.failure(t)
        }
    }

    suspend fun inspectArchiveFile(
        archiveFile: File,
        displayName: String = archiveFile.name,
        maxBytes: Long = DEFAULT_MAX_BYTES,
        maxEntries: Int = DEFAULT_MAX_ENTRIES,
        isCancelled: () -> Boolean = { false },
        onProgress: ((ArchiveProgress) -> Unit)? = null
    ): Result<ArchiveScanResult> = withContext(Dispatchers.IO) {
        val scanId = "scan_${UUID.randomUUID().toString().take(8)}"
        val stageDir = File(context.cacheDir, scanId)
        val ignored = mutableListOf<IgnoredArchiveEntry>()
        val counters = ExtractCounters()
        try {
            onProgress?.invoke(ArchiveProgress(0, 0L, displayName, phase = "Unpacking"))
            archiveFile.inputStream().use { stream ->
                unzipSafelyInternal(stream, stageDir, maxBytes, maxEntries, counters, isCancelled, onProgress)
            }
            unpackNestedArchivesRecursively(stageDir, MAX_NESTED_DEPTH, maxBytes, maxEntries, counters, ignored, isCancelled, onProgress)
            val result = scanStagedDirectory(scanId, displayName, stageDir, ignored, counters)
            Result.success(result)
        } catch (t: Throwable) {
            stageDir.deleteRecursively()
            Result.failure(t)
        }
    }

    suspend fun inspectFolderTree(
        treeUri: Uri,
        isCancelled: () -> Boolean = { false },
        onProgress: ((ArchiveProgress) -> Unit)? = null
    ): Result<ArchiveScanResult> = withContext(Dispatchers.IO) {
        val scanId = "scan_${UUID.randomUUID().toString().take(8)}"
        val stageDir = File(context.cacheDir, scanId).apply { mkdirs() }
        val ignored = mutableListOf<IgnoredArchiveEntry>()
        val counters = ExtractCounters()
        try {
            val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
                ?: return@withContext Result.failure(IOException("Unable to access selected folder"))
            val folderLabel = rootDoc.name ?: "Imported Folder"

            fun copyDocRecursive(doc: DocumentFile, destDir: File, depth: Int) {
                if (isCancelled()) throw IOException("Folder import cancelled by user")
                if (depth > 20) return
                for (child in doc.listFiles()) {
                    if (isCancelled()) throw IOException("Folder import cancelled by user")
                    val name = child.name ?: continue
                    if (name == ".git" || name == ".DS_Store" || name == "__MACOSX") continue
                    if (child.isDirectory) {
                        val sub = File(destDir, name).apply { mkdirs() }
                        copyDocRecursive(child, sub, depth + 1)
                    } else if (child.isFile) {
                        val target = File(destDir, name)
                        target.parentFile?.mkdirs()
                        context.contentResolver.openInputStream(child.uri)?.use { input ->
                            target.outputStream().buffered(32768).use { out ->
                                val buf = ByteArray(16384)
                                var n: Int
                                while (input.read(buf).also { n = it } > 0) {
                                    if (isCancelled()) throw IOException("Folder import cancelled by user")
                                    counters.bytes += n
                                    if (counters.bytes > DEFAULT_MAX_BYTES) {
                                        throw IOException("Selected folder exceeds size cap (${DEFAULT_MAX_BYTES / (1024 * 1024)} MB)")
                                    }
                                    out.write(buf, 0, n)
                                }
                            }
                        }
                        counters.entries++
                        onProgress?.invoke(ArchiveProgress(counters.entries, counters.bytes, name, phase = "Unpacking"))
                    }
                }
            }

            copyDocRecursive(rootDoc, stageDir, 0)
            unpackNestedArchivesRecursively(
                stageDir,
                MAX_NESTED_DEPTH,
                DEFAULT_MAX_BYTES,
                DEFAULT_MAX_ENTRIES,
                counters,
                ignored,
                isCancelled,
                onProgress
            )
            val result = scanStagedDirectory(scanId, folderLabel, stageDir, ignored, counters)
            Result.success(result)
        } catch (t: Throwable) {
            stageDir.deleteRecursively()
            Result.failure(t)
        }
    }

    fun cleanupScan(scanResult: ArchiveScanResult?) {
        scanResult?.stagedRootDir?.deleteRecursively()
    }

    private suspend fun scanStagedDirectory(
        scanId: String,
        sourceLabel: String,
        stageDir: File,
        ignored: MutableList<IgnoredArchiveEntry>,
        counters: ExtractCounters
    ): ArchiveScanResult {
        val warnings = mutableListOf<String>()
        val existingUuidOwners = collectExistingProjectManifestUuids()

        val manifestFiles = stageDir.walkTopDown()
            .filter { f ->
                f.isFile &&
                    f.name.equals("manifest.json", ignoreCase = true) &&
                    !f.path.replace('\\', '/').contains("/__MACOSX/")
            }
            .sortedBy { it.relativeTo(stageDir).path.length }
            .toList()

        // Keep top-most pack roots (skip nested manifest.json inside an already detected pack root if any)
        val packRoots = mutableListOf<File>()
        val detectedPacks = mutableListOf<DetectedPackItem>()

        for (mf in manifestFiles) {
            val dir = mf.parentFile ?: continue
            val isInsideKnownPack = packRoots.any { parent ->
                dir.canonicalPath.startsWith(parent.canonicalPath + File.separator)
            }
            if (isInsideKnownPack) continue

            val relDir = dir.relativeTo(stageDir).path.replace('\\', '/').ifBlank { "." }
            val parsed = parseManifestTolerant(mf)
            if (parsed == null) {
                ignored += IgnoredArchiveEntry(mf.relativeTo(stageDir).path.replace('\\', '/'), "Invalid or empty manifest.json")
                continue
            }

            val packType = classifyPack(dir, parsed.moduleTypes)
            if (packType == null) {
                ignored += IgnoredArchiveEntry(relDir, "Unsupported manifest module types (${parsed.moduleTypes.joinToString()})")
                continue
            }

            packRoots += dir
            val files = dir.walkTopDown().filter { it.isFile }.toList()
            val totalSize = files.sumOf { it.length() }
            val uuidOwner = parsed.headerUuid?.let { existingUuidOwners[it.lowercase()] }
            val fallbackName = if (relDir == ".") sourceLabel.substringBeforeLast('.') else dir.name

            detectedPacks += DetectedPackItem(
                id = "pack_${detectedPacks.size}_${UUID.randomUUID().toString().take(6)}",
                name = parsed.name.takeIf { it.isNotBlank() && !it.startsWith("pack.") } ?: fallbackName,
                description = parsed.description,
                relativeRoot = relDir,
                packType = packType,
                headerUuid = parsed.headerUuid,
                versionString = parsed.versionString,
                dependenciesUuids = parsed.depUuids,
                hasScripts = "script" in parsed.moduleTypes || File(dir, "scripts").exists(),
                fileCount = files.size,
                totalBytes = totalSize,
                selected = true,
                conflictingProjectId = uuidOwner?.first,
                conflictingProjectName = uuidOwner?.second,
                duplicateAction = if (uuidOwner != null) DuplicateUuidAction.KEEP_BOTH else DuplicateUuidAction.KEEP_BOTH
            )
        }

        // Flag orphan top-level files not inside any detected pack root
        stageDir.walkTopDown().filter { it.isFile }.forEach { f ->
            val rel = f.relativeTo(stageDir).path.replace('\\', '/')
            if (rel.startsWith("__MACOSX/") || f.name == ".DS_Store") {
                ignored += IgnoredArchiveEntry(rel, "OS metadata file")
                return@forEach
            }
            val insidePack = packRoots.any { r ->
                f.canonicalPath == r.canonicalPath || f.canonicalPath.startsWith(r.canonicalPath + File.separator)
            }
            if (!insidePack && detectedPacks.isNotEmpty()) {
                val low = rel.lowercase()
                val reason = when {
                    low.endsWith(".txt") || low.endsWith(".md") -> "Readme / documentation outside pack"
                    low.endsWith(".png") || low.endsWith(".jpg") -> "Cover image outside pack"
                    else -> "File outside any manifest.json pack root"
                }
                ignored += IgnoredArchiveEntry(rel, reason)
            }
        }

        if (detectedPacks.isEmpty()) {
            warnings += "No valid manifest.json pack found in archive; files will be copied into workspace root."
        }

        val pairs = buildAutoPairings(detectedPacks, sourceLabel.substringBeforeLast('.'))
        val isMultiAddon = pairs.size > 1 || detectedPacks.size > 2

        return ArchiveScanResult(
            scanId = scanId,
            sourceLabel = sourceLabel,
            stagedRootDir = stageDir,
            packs = detectedPacks,
            pairs = pairs,
            ignoredFiles = ignored.take(80),
            warnings = warnings,
            createAsBundleByDefault = isMultiAddon,
            totalFilesScanned = counters.entries.coerceAtLeast(stageDir.walkTopDown().count { it.isFile }),
            totalUnpackedBytes = counters.bytes.coerceAtLeast(stageDir.walkTopDown().filter { it.isFile }.sumOf { it.length() })
        )
    }

    private data class ParsedManifest(
        val name: String,
        val description: String,
        val headerUuid: String?,
        val versionString: String,
        val moduleTypes: Set<String>,
        val depUuids: List<String>
    )

    private fun parseManifestTolerant(manifestFile: File): ParsedManifest? {
        return runCatching {
            val clean = stripBomCommentsAndTrailingCommas(manifestFile.readText())
            val obj = json.parseToJsonElement(clean).jsonObject
            val header = obj["header"]?.jsonObject ?: return null
            val name = (header["name"] as? JsonPrimitive)?.content ?: ""
            val desc = (header["description"] as? JsonPrimitive)?.content ?: ""
            val uuid = (header["uuid"] as? JsonPrimitive)?.content
            val verArr = header["version"] as? JsonArray
            val verStr = verArr?.joinToString(".") { (it as? JsonPrimitive)?.content ?: "0" } ?: "1.0.0"

            val modules = obj["modules"] as? JsonArray
            val types = modules?.mapNotNull { el ->
                ((el as? JsonObject)?.get("type") as? JsonPrimitive)?.content?.lowercase()
            }?.toSet() ?: emptySet()

            val deps = obj["dependencies"] as? JsonArray
            val depUuids = deps?.mapNotNull { el ->
                ((el as? JsonObject)?.get("uuid") as? JsonPrimitive)?.content
            } ?: emptyList()

            ParsedManifest(name, desc, uuid, verStr, types, depUuids)
        }.getOrNull()
    }

    private fun classifyPack(dir: File, moduleTypes: Set<String>): DetectedPackType? {
        return when {
            "skin_pack" in moduleTypes || (File(dir, "skins.json").exists() && "resources" !in moduleTypes) -> DetectedPackType.SKIN_PACK
            "world_template" in moduleTypes -> DetectedPackType.WORLD_TEMPLATE
            "data" in moduleTypes -> DetectedPackType.BEHAVIOR
            "resources" in moduleTypes -> DetectedPackType.RESOURCE
            "script" in moduleTypes -> {
                val hasBpContent = listOf("entities", "items", "blocks", "recipes", "loot_tables", "functions")
                    .any { File(dir, it).exists() }
                if (hasBpContent) DetectedPackType.BEHAVIOR else DetectedPackType.SCRIPT_ONLY
            }
            else -> null
        }
    }

    fun buildAutoPairings(
        packs: List<DetectedPackItem>,
        fallbackBaseTitle: String
    ): List<ScannedArchivePair> {
        val bps = packs.filter { it.packType == DetectedPackType.BEHAVIOR || it.packType == DetectedPackType.SCRIPT_ONLY }
        val rps = packs.filter { it.packType == DetectedPackType.RESOURCE }
        val others = packs.filter { it.packType == DetectedPackType.SKIN_PACK || it.packType == DetectedPackType.WORLD_TEMPLATE }

        val usedBp = HashSet<String>()
        val usedRp = HashSet<String>()
        val out = mutableListOf<ScannedArchivePair>()

        val byUuid = packs.mapNotNull { p -> p.headerUuid?.lowercase()?.let { it to p } }.toMap()

        // 1. Exact manifest UUID dependency matching
        for (bp in bps) {
            val matchedRp = bp.dependenciesUuids
                .mapNotNull { byUuid[it.lowercase()] }
                .firstOrNull { it.packType == DetectedPackType.RESOURCE && it.id !in usedRp }
                ?: rps.firstOrNull { rp ->
                    rp.id !in usedRp && rp.dependenciesUuids.any { it.equals(bp.headerUuid, ignoreCase = true) }
                }
            if (matchedRp != null) {
                usedBp += bp.id
                usedRp += matchedRp.id
                out += ScannedArchivePair(
                    pairId = "pair_${out.size}",
                    title = cleanPackTitle(bp.name, fallbackBaseTitle),
                    bpPackId = bp.id,
                    rpPackId = matchedRp.id,
                    pairedBy = "UUID match"
                )
            }
        }

        // 2. Folder/name stem similarity matching for remaining packs
        val remainingBps = bps.filter { it.id !in usedBp }
        val remainingRps = rps.filter { it.id !in usedRp }

        for (bp in remainingBps) {
            val bpStem = normalizePackStem(bp.relativeRoot, bp.name)
            var bestRp: DetectedPackItem? = null
            var bestScore = 0.0
            for (rp in remainingRps) {
                if (rp.id in usedRp) continue
                val rpStem = normalizePackStem(rp.relativeRoot, rp.name)
                val score = stemSimilarity(bpStem, rpStem)
                if (score > bestScore) {
                    bestScore = score
                    bestRp = rp
                }
            }
            val singlePairFallback = bps.size == 1 && rps.size == 1 && bestScore >= 0.2
            if (bestRp != null && (bestScore >= 0.55 || singlePairFallback)) {
                usedBp += bp.id
                usedRp += bestRp.id
                out += ScannedArchivePair(
                    pairId = "pair_${out.size}",
                    title = cleanPackTitle(bp.name, fallbackBaseTitle),
                    bpPackId = bp.id,
                    rpPackId = bestRp.id,
                    pairedBy = if (bestScore >= 0.55) "Folder name" else "Single BP+RP pair"
                )
            }
        }

        // 3. Remaining unpaired BP, RP, Skin, World Template items
        bps.filter { it.id !in usedBp }.forEach { bp ->
            out += ScannedArchivePair(
                pairId = "pair_${out.size}",
                title = cleanPackTitle(bp.name, fallbackBaseTitle),
                bpPackId = bp.id,
                pairedBy = "Standalone"
            )
        }
        rps.filter { it.id !in usedRp }.forEach { rp ->
            out += ScannedArchivePair(
                pairId = "pair_${out.size}",
                title = cleanPackTitle(rp.name, fallbackBaseTitle),
                rpPackId = rp.id,
                pairedBy = "Standalone"
            )
        }
        others.forEach { oth ->
            out += ScannedArchivePair(
                pairId = "pair_${out.size}",
                title = cleanPackTitle(oth.name, fallbackBaseTitle),
                standalonePackId = oth.id,
                pairedBy = oth.packType.label
            )
        }
        return out
    }

    private fun cleanPackTitle(rawName: String, fallback: String): String {
        val cleaned = rawName.trim()
            .replace(Regex("(?i)\\s*[-_]?\\b(behavior_pack|resource_pack|behaviour|behavior|resource|bp|rp|\\[b]|\\[r]|\\(bp\\)|\\(rp\\))\\b"), "")
            .trim(' ', '-', '_')
        return cleaned.ifBlank { fallback.ifBlank { "Imported Pack" } }
    }

    private fun normalizePackStem(relRoot: String, name: String): String {
        val folderLeaf = relRoot.substringAfterLast('/').takeIf { it != "." && it.isNotBlank() } ?: name
        return folderLeaf.lowercase()
            .replace(Regex("(_|-)?(behavior_pack|behaviour_pack|resource_pack|behavior|behaviour|resource|bp|rp|\\[b]|\\[r]|\\(bp\\)|\\(rp\\))$"), "")
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
    }

    private fun stemSimilarity(a: String, b: String): Double {
        if (a.isBlank() || b.isBlank()) return 0.0
        if (a == b) return 1.0
        val ta = a.split(' ').filter { it.isNotBlank() }.toSet()
        val tb = b.split(' ').filter { it.isNotBlank() }.toSet()
        if (ta.isEmpty() || tb.isEmpty()) return 0.0
        val inter = ta.intersect(tb).size.toDouble()
        val union = ta.union(tb).size.toDouble()
        return inter / union
    }

    private suspend fun collectExistingProjectManifestUuids(): Map<String, Pair<String, String>> {
        val out = LinkedHashMap<String, Pair<String, String>>()
        workspaceManager.getAllProjectsSnapshot().forEach { proj ->
            val root = File(proj.rootPath)
            listOf(proj.bpDirName, proj.rpDirName).distinct().forEach { sub ->
                val mf = File(root, "$sub/manifest.json")
                if (mf.exists()) {
                    parseManifestTolerant(mf)?.headerUuid?.lowercase()?.let { uuid ->
                        out[uuid] = proj.id to proj.name
                    }
                }
            }
        }
        return out
    }

    suspend fun importScannedArchive(
        scan: ArchiveScanResult,
        pairs: List<ScannedArchivePair> = scan.pairs,
        packs: List<DetectedPackItem> = scan.packs,
        createAsBundle: Boolean = scan.createAsBundleByDefault,
        bundleName: String = scan.sourceLabel.substringBeforeLast('.').ifBlank { "Addon Bundle" },
        isCancelled: () -> Boolean = { false },
        onProgress: ((ArchiveProgress) -> Unit)? = null
    ): Result<BatchImportReport> = withContext(Dispatchers.IO) {
        try {
            val packById = packs.associateBy { it.id }
            val selectedPairs = pairs.filter { it.selected }
            val reports = mutableListOf<ImportReport>()
            var skippedCount = 0

            val activeUnits = mutableListOf<Pair<ScannedArchivePair, Pair<DetectedPackItem?, DetectedPackItem?>>>()
            selectedPairs.forEach { pair ->
                val primary = pair.bpPackId?.let { packById[it] } ?: pair.standalonePackId?.let { packById[it] }
                val secondary = pair.rpPackId?.let { packById[it] }
                val effectiveBp = if (primary?.duplicateAction == DuplicateUuidAction.SKIP) {
                    skippedCount++; null
                } else primary
                val effectiveRp = if (secondary?.duplicateAction == DuplicateUuidAction.SKIP) {
                    skippedCount++; null
                } else secondary
                if (effectiveBp != null || effectiveRp != null) {
                    activeUnits += pair to (effectiveBp to effectiveRp)
                }
            }

            if (activeUnits.isEmpty() && packs.isEmpty()) {
                // Fallback import when archive had zero manifest.json files
                val single = createProjectFromStagedPackDirs(
                    title = scan.sourceLabel.substringBeforeLast('.').ifBlank { "Imported Addon" },
                    description = "Imported from ${scan.sourceLabel}",
                    sourceLabel = scan.sourceLabel,
                    bpDir = scan.stagedRootDir,
                    rpDir = null,
                    bundleId = null,
                    bundleName = null,
                    regenerateUuids = false,
                    replaceProjectId = null
                )
                return@withContext Result.success(BatchImportReport(listOf(single), null, null, skippedCount))
            }

            val useBundle = createAsBundle && activeUnits.size > 1
            val finalBundleId = if (useBundle) "bundle_${UUID.randomUUID().toString().take(8)}" else null
            val finalBundleName = if (useBundle) bundleName.trim().ifBlank { "Addon Bundle" } else null

            activeUnits.forEachIndexed { idx, (pair, pairPacks) ->
                if (isCancelled()) throw IOException("Archive import cancelled by user")
                val (bpItem, rpItem) = pairPacks
                onProgress?.invoke(
                    ArchiveProgress(idx + 1, 0L, pair.title, phase = "Indexing")
                )

                val bpDir = bpItem?.let { resolvePackDir(scan.stagedRootDir, it.relativeRoot) }
                val rpDir = rpItem?.let { resolvePackDir(scan.stagedRootDir, it.relativeRoot) }

                val replaceTargetId = when {
                    bpItem?.conflictingProjectId != null && bpItem.duplicateAction == DuplicateUuidAction.REPLACE -> bpItem.conflictingProjectId
                    rpItem?.conflictingProjectId != null && rpItem.duplicateAction == DuplicateUuidAction.REPLACE -> rpItem.conflictingProjectId
                    else -> null
                }
                val keepBothWithNewUuids =
                    (bpItem?.conflictingProjectId != null && bpItem.duplicateAction == DuplicateUuidAction.KEEP_BOTH) ||
                        (rpItem?.conflictingProjectId != null && rpItem.duplicateAction == DuplicateUuidAction.KEEP_BOTH)

                val report = createProjectFromStagedPackDirs(
                    title = pair.title,
                    description = bpItem?.description?.ifBlank { rpItem?.description ?: "" } ?: "Imported from ${scan.sourceLabel}",
                    sourceLabel = scan.sourceLabel,
                    bpDir = bpDir,
                    rpDir = rpDir,
                    bundleId = finalBundleId,
                    bundleName = finalBundleName,
                    regenerateUuids = keepBothWithNewUuids,
                    replaceProjectId = replaceTargetId
                )
                reports += report
            }

            // Set first imported child project as active cleanly
            reports.firstOrNull()?.let { first ->
                settingsDataStore.setActiveProjectId(first.projectId)
            }

            Result.success(
                BatchImportReport(
                    reports = reports,
                    bundleId = finalBundleId,
                    bundleName = finalBundleName,
                    skippedPacksCount = skippedCount
                )
            )
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            scan.stagedRootDir.deleteRecursively()
        }
    }

    private fun resolvePackDir(stageDir: File, relativeRoot: String): File {
        return if (relativeRoot == "." || relativeRoot.isBlank()) stageDir else File(stageDir, relativeRoot)
    }

    private suspend fun createProjectFromStagedPackDirs(
        title: String,
        description: String,
        sourceLabel: String,
        bpDir: File?,
        rpDir: File?,
        bundleId: String?,
        bundleName: String?,
        regenerateUuids: Boolean,
        replaceProjectId: String?
    ): ImportReport {
        val existingProj = replaceProjectId?.let { workspaceManager.getProject(it) }
        val projId = existingProj?.id ?: "proj_${UUID.randomUUID().toString().take(8)}"
        val projRoot = existingProj?.let { File(it.rootPath) }
            ?: File(workspaceManager.projectsRootDir, projId).apply { mkdirs() }
        val bpName = existingProj?.bpDirName ?: "behavior_pack"
        val rpName = existingProj?.rpDirName ?: "resource_pack"

        var importedCount = 0
        fun copyPackFiles(src: File, dest: File) {
            if (existingProj != null && dest.exists()) dest.deleteRecursively()
            dest.mkdirs()
            src.walkTopDown().filter { it.isFile }.forEach { f ->
                val rel = f.relativeTo(src).path
                val out = File(dest, rel)
                out.parentFile?.mkdirs()
                f.copyTo(out, overwrite = true)
                importedCount++
            }
        }

        val bpDest = File(projRoot, bpName)
        val rpDest = File(projRoot, rpName)
        bpDir?.let { copyPackFiles(it, bpDest) }
        rpDir?.let { copyPackFiles(it, rpDest) }

        if (regenerateUuids) {
            regenerateManifestUuidsForPair(
                File(bpDest, "manifest.json"),
                File(rpDest, "manifest.json")
            )
        }

        val savedBase = workspaceManager.upsertImportedProject(
            ProjectEntity(
                id = projId,
                name = existingProj?.name ?: title,
                description = description.ifBlank { "Imported from $sourceLabel" },
                rootPath = projRoot.canonicalPath,
                bpDirName = bpName,
                rpDirName = rpName,
                targetMcVersion = existingProj?.targetMcVersion?.name ?: MinecraftTargetVersion.MC_1_21_0.name,
                bundleId = bundleId ?: existingProj?.bundleId,
                bundleName = bundleName ?: existingProj?.bundleName
            ),
            setActive = false
        )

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
        val hasActionable = issues.any {
            it.severity == ValidationSeverity.ERROR || it.severity == ValidationSeverity.WARNING
        }

        return ImportReport(
            projectId = savedProject.id,
            projectName = savedProject.name,
            detectedBp = bpDest.exists() && File(bpDest, "manifest.json").exists(),
            detectedRp = rpDest.exists() && File(rpDest, "manifest.json").exists(),
            importedFilesCount = importedCount,
            skippedFilesCount = 0,
            warnings = issues.map { "[${it.severity}] ${it.filePath}: ${it.message}" },
            missingFiles = missing,
            detectedVersionLabel = "Auto ($detectedVer)",
            bpPackName = bpPackName,
            rpPackName = rpPackName,
            uuidHealthy = uuidHealthy,
            entityCount = (contentCounts["Entities (BP)"] ?: 0) + (contentCounts["Client Entities (RP)"] ?: 0),
            modelCount = contentCounts["Models"] ?: 0,
            textureCount = contentCounts["Textures"] ?: 0,
            scriptCount = contentCounts["Scripts"] ?: 0,
            soundCount = File(rpDest, "sounds").let { sd -> if (sd.exists()) sd.walkTopDown().count { it.isFile } else 0 },
            contentCounts = contentCounts,
            issues = issues,
            diagnosticGroups = groups,
            hasActionableProblems = hasActionable
        )
    }

    private fun regenerateManifestUuidsForPair(bpManifest: File, rpManifest: File) {
        val oldRpUuid = if (rpManifest.exists()) parseManifestTolerant(rpManifest)?.headerUuid else null
        val newRpUuid = if (rpManifest.exists()) rewriteManifestUuids(rpManifest, null, null) else null
        val oldBpUuid = if (bpManifest.exists()) parseManifestTolerant(bpManifest)?.headerUuid else null
        if (bpManifest.exists()) {
            rewriteManifestUuids(bpManifest, oldRpUuid, newRpUuid)
            if (rpManifest.exists() && oldBpUuid != null && newRpUuid != null) {
                // Keep RP header UUID clean; BP dependency already updated
            }
        }
    }

    private fun rewriteManifestUuids(
        manifestFile: File,
        replaceDepUuid: String?,
        withDepUuid: String?
    ): String? {
        return runCatching {
            val clean = stripBomCommentsAndTrailingCommas(manifestFile.readText())
            val obj = json.parseToJsonElement(clean).jsonObject.toMutableMap()
            val header = obj["header"]?.jsonObject?.toMutableMap() ?: return null
            val newHeaderUuid = UUID.randomUUID().toString()
            header["uuid"] = JsonPrimitive(newHeaderUuid)
            obj["header"] = JsonObject(header)

            (obj["modules"] as? JsonArray)?.let { mods ->
                obj["modules"] = JsonArray(
                    mods.map { el ->
                        val m = (el as? JsonObject)?.toMutableMap() ?: return@map el
                        m["uuid"] = JsonPrimitive(UUID.randomUUID().toString())
                        JsonObject(m)
                    }
                )
            }
            if (!replaceDepUuid.isNullOrBlank() && !withDepUuid.isNullOrBlank()) {
                (obj["dependencies"] as? JsonArray)?.let { deps ->
                    obj["dependencies"] = JsonArray(
                        deps.map { el ->
                            val d = (el as? JsonObject)?.toMutableMap() ?: return@map el
                            val u = (d["uuid"] as? JsonPrimitive)?.content
                            if (u.equals(replaceDepUuid, ignoreCase = true)) {
                                d["uuid"] = JsonPrimitive(withDepUuid)
                            }
                            JsonObject(d)
                        }
                    )
                }
            }
            val pretty = Json { prettyPrint = true }
            manifestFile.writeText(pretty.encodeToString(JsonObject.serializer(), JsonObject(obj)) + "\n")
            newHeaderUuid
        }.getOrNull()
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

            if (targetProject == null) {
                val scanRes = inspectArchive(uri, displayName, isCancelled = isCancelled, onProgress = onProgress)
                val scan = scanRes.getOrElse { throw it }
                val batchRes = importScannedArchive(
                    scan = scan,
                    pairs = scan.pairs,
                    packs = scan.packs,
                    createAsBundle = scan.createAsBundleByDefault,
                    isCancelled = isCancelled,
                    onProgress = onProgress
                )
                val batch = batchRes.getOrElse { throw it }
                val primary = batch.primaryReport ?: throw IOException("No packs imported")
                emit(Result.success(primary))
                return@flow
            }

            onProgress?.invoke(ArchiveProgress(0, 0L, displayName, phase = "Unpacking"))
            val counters = ExtractCounters()
            val ignored = mutableListOf<IgnoredArchiveEntry>()
            context.contentResolver.openInputStream(uri)?.use { input ->
                unzipSafelyInternal(input, tempDir, DEFAULT_MAX_BYTES, DEFAULT_MAX_ENTRIES, counters, isCancelled, onProgress)
            } ?: throw IOException("Unable to read archive stream")

            unpackNestedArchivesRecursively(tempDir, MAX_NESTED_DEPTH, DEFAULT_MAX_BYTES, DEFAULT_MAX_ENTRIES, counters, ignored, isCancelled, onProgress)

            val manifests = tempDir.walkTopDown().filter { it.isFile && it.name.equals("manifest.json", ignoreCase = true) }.toList()
            val warnings = mutableListOf<String>()
            var bpSourceDir: File? = null
            var rpSourceDir: File? = null

            manifests.forEach { mf ->
                val parsed = parseManifestTolerant(mf)
                val types = parsed?.moduleTypes ?: emptySet()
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
            val projRoot = File(targetProject.rootPath)
            val bpName = targetProject.bpDirName
            val rpName = targetProject.rpDirName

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

            onProgress?.invoke(ArchiveProgress(importedCount, 0L, "Running Bedrock checks...", phase = "Validating"))
            val savedProject = targetProject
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
                        detectedVersionLabel = "Auto (${savedProject.detectedVersionLabel ?: savedProject.targetMcVersion.displayName})",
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
            val clean = stripBomCommentsAndTrailingCommas(manifestFile.readText())
            val obj = json.parseToJsonElement(clean).jsonObject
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
        const val DEFAULT_MAX_BYTES = 750L * 1024L * 1024L
        const val DEFAULT_MAX_ENTRIES = 25_000
        const val MAX_NESTED_DEPTH = 4
        const val MAX_COMPRESSION_RATIO = 100L
        const val RATIO_GRACE_BYTES = 10L * 1024L * 1024L

        fun stripBomCommentsAndTrailingCommas(raw: String): String {
            val clean = raw.trimStart('\uFEFF')
            val noComments = StringBuilder(clean.length)
            var inStr = false
            var esc = false
            var i = 0
            while (i < clean.length) {
                val c = clean[i]
                if (inStr) {
                    noComments.append(c)
                    if (esc) esc = false
                    else if (c == '\\') esc = true
                    else if (c == '"') inStr = false
                    i++
                } else if (c == '"') {
                    inStr = true; noComments.append(c); i++
                } else if (c == '/' && i + 1 < clean.length && clean[i + 1] == '/') {
                    while (i < clean.length && clean[i] != '\n') i++
                } else if (c == '/' && i + 1 < clean.length && clean[i + 1] == '*') {
                    i += 2
                    while (i + 1 < clean.length && !(clean[i] == '*' && clean[i + 1] == '/')) i++
                    i += 2
                } else {
                    noComments.append(c); i++
                }
            }
            // Strip trailing commas outside strings
            val src = noComments.toString()
            val out = StringBuilder(src.length)
            inStr = false
            esc = false
            i = 0
            while (i < src.length) {
                val c = src[i]
                if (inStr) {
                    out.append(c)
                    if (esc) esc = false
                    else if (c == '\\') esc = true
                    else if (c == '"') inStr = false
                    i++
                } else if (c == '"') {
                    inStr = true; out.append(c); i++
                } else if (c == ',') {
                    var j = i + 1
                    while (j < src.length && src[j].isWhitespace()) j++
                    if (j < src.length && (src[j] == '}' || src[j] == ']')) {
                        i++ // skip trailing comma
                    } else {
                        out.append(c); i++
                    }
                } else {
                    out.append(c); i++
                }
            }
            return out.toString()
        }
    }
}
