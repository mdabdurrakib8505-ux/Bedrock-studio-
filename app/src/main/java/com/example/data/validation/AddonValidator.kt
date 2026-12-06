package com.example.data.validation

import android.content.Context
import com.example.core.model.AddonProject
import com.example.core.model.ImportDiagnosticGroup
import com.example.core.model.MinecraftTargetVersion
import com.example.core.model.StudioSettings
import com.example.core.model.ValidationIssue
import com.example.core.model.ValidationSeverity
import com.example.core.model.ValidationTargetMode
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class MinecraftVersionCatalogEntry(
    val version: String,
    val label: String = "",
    val channel: String = "stable"
)

@Serializable
data class MinecraftVersionCatalog(
    @SerialName("schema_version") val schemaVersion: Int = 1,
    @SerialName("latest_stable") val latestStable: String = "1.26.60",
    @SerialName("treat_unknown_newer_as_valid") val treatUnknownNewerAsValid: Boolean = true,
    val versions: List<MinecraftVersionCatalogEntry> = listOf(
        MinecraftVersionCatalogEntry("1.20.80", "1.20.80", "stable"),
        MinecraftVersionCatalogEntry("1.21.0", "1.21.0", "stable"),
        MinecraftVersionCatalogEntry("1.21.50", "1.21.50", "stable"),
        MinecraftVersionCatalogEntry("1.21.60", "1.21.60", "stable"),
        MinecraftVersionCatalogEntry("1.21.90", "1.21.90", "stable"),
        MinecraftVersionCatalogEntry("1.26.0", "1.26.0", "stable"),
        MinecraftVersionCatalogEntry("1.26.60", "1.26.60", "latest")
    )
)

@Singleton
class AddonValidator @Inject constructor(
    private val json: Json
) {
    private val uuidRegex = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

    @Volatile
    private var catalog: MinecraftVersionCatalog = MinecraftVersionCatalog()

    fun loadCatalogFromAssets(context: Context) {
        runCatching {
            val raw = context.assets.open("validation/minecraft_versions.json").bufferedReader().use { it.readText() }
            catalog = json.decodeFromString(MinecraftVersionCatalog.serializer(), raw)
        }
    }

    fun getKnownVersions(): List<String> = catalog.versions.map { it.version }.ifEmpty { listOf("1.21.0", "1.26.60") }

    fun getLatestKnownVersion(): String = catalog.latestStable.ifBlank { "1.26.60" }

    fun detectProjectTargetVersion(project: AddonProject): String {
        val root = File(project.rootPath)
        if (!root.exists()) return getLatestKnownVersion()
        var highest: List<Int>? = null

        root.walkTopDown()
            .onEnter { it.name != ".git" && it.name != ".studio" && it.name != "snapshots" }
            .filter { it.isFile && it.extension.equals("json", ignoreCase = true) }
            .forEach { file ->
                runCatching {
                    val obj = json.parseToJsonElement(stripJsonComments(file.readText())).jsonObject
                    if (file.name == "manifest.json") {
                        val minVer = obj["header"]?.jsonObject?.get("min_engine_version")
                            ?.jsonArray?.mapNotNull { it.jsonPrimitive.intOrNull }
                        if (minVer != null && minVer.size >= 3) {
                            if (highest == null || compareSemver(minVer, highest!!) > 0) {
                                highest = minVer.take(3)
                            }
                        }
                    } else {
                        val fv = obj["format_version"]?.jsonPrimitive?.content
                        val parts = fv?.split('.')?.mapNotNull { it.toIntOrNull() }
                        if (parts != null && parts.size >= 3) {
                            if (highest == null || compareSemver(parts, highest!!) > 0) {
                                highest = parts.take(3)
                            }
                        }
                    }
                }
            }

        return highest?.joinToString(".") ?: getLatestKnownVersion()
    }

    fun resolveEffectiveTargetDisplay(project: AddonProject, settings: StudioSettings): Pair<ValidationTargetMode, String> {
        val mode = project.validationModeOverride ?: settings.validationMode
        val label = when (mode) {
            ValidationTargetMode.AUTO -> {
                val detected = project.detectedVersionLabel?.takeIf { it.isNotBlank() } ?: detectProjectTargetVersion(project)
                "Auto ($detected)"
            }
            ValidationTargetMode.LATEST -> "Latest (${getLatestKnownVersion()})"
            ValidationTargetMode.PINNED -> {
                val pinned = (project.pinnedVersionOverride ?: settings.pinnedValidationVersion)
                    .ifBlank { project.targetMcVersion.displayName }
                "Pinned $pinned"
            }
        }
        return mode to label
    }

    fun countAddonContent(project: AddonProject): Map<String, Int> {
        val root = File(project.rootPath)
        if (!root.exists()) return emptyMap()
        val bpDir = File(root, project.bpDirName)
        val rpDir = File(root, project.rpDirName)

        fun countFiles(dir: File, vararg exts: String): Int {
            if (!dir.exists()) return 0
            return dir.walkTopDown().count { f ->
                f.isFile && (exts.isEmpty() || exts.any { ext -> f.name.endsWith(ext, ignoreCase = true) })
            }
        }

        val map = LinkedHashMap<String, Int>()
        val bpEntities = countFiles(File(bpDir, "entities"), ".json")
        val rpEntities = countFiles(File(rpDir, "entity"), ".json")
        val models = countFiles(File(rpDir, "models"), ".json", ".bbmodel", ".zip")
        val textures = countFiles(File(rpDir, "textures"), ".png", ".tga", ".jpg")
        val animations = countFiles(File(rpDir, "animations"), ".json") + countFiles(File(bpDir, "animations"), ".json")
        val animControllers = countFiles(File(rpDir, "animation_controllers"), ".json") + countFiles(File(bpDir, "animation_controllers"), ".json")
        val renderControllers = countFiles(File(rpDir, "render_controllers"), ".json")
        val attachables = countFiles(File(rpDir, "attachables"), ".json")
        val items = countFiles(File(bpDir, "items"), ".json") + countFiles(File(rpDir, "items"), ".json")
        val blocks = countFiles(File(bpDir, "blocks"), ".json")
        val functions = countFiles(File(bpDir, "functions"), ".mcfunction")
        val scripts = countFiles(File(bpDir, "scripts"), ".js", ".ts")

        if (bpEntities > 0) map["Entities (BP)"] = bpEntities
        if (rpEntities > 0) map["Client Entities (RP)"] = rpEntities
        if (models > 0) map["Models"] = models
        if (textures > 0) map["Textures"] = textures
        if (animations > 0) map["Animations"] = animations
        if (animControllers > 0) map["Anim Controllers"] = animControllers
        if (renderControllers > 0) map["Render Controllers"] = renderControllers
        if (attachables > 0) map["Attachables"] = attachables
        if (items > 0) map["Items"] = items
        if (blocks > 0) map["Blocks"] = blocks
        if (functions > 0) map["Functions"] = functions
        if (scripts > 0) map["Scripts"] = scripts
        return map
    }

    fun readPackDisplayNames(project: AddonProject): Pair<String?, String?> {
        val root = File(project.rootPath)
        fun readName(dirName: String): String? {
            val f = File(File(root, dirName), "manifest.json")
            if (!f.exists()) return null
            return runCatching {
                json.parseToJsonElement(stripJsonComments(f.readText())).jsonObject["header"]
                    ?.jsonObject?.get("name")?.jsonPrimitive?.content
            }.getOrNull()
        }
        return readName(project.bpDirName) to readName(project.rpDirName)
    }

    fun validateProject(project: AddonProject): List<ValidationIssue> =
        validateProject(project, StudioSettings())

    fun validateProject(project: AddonProject, settings: StudioSettings): List<ValidationIssue> {
        val root = File(project.rootPath)
        if (!root.exists()) return emptyList()
        val rawIssues = mutableListOf<ValidationIssue>()

        val effectiveMode = project.validationModeOverride ?: settings.validationMode
        val pinnedSemver = parseSemver(
            (project.pinnedVersionOverride ?: settings.pinnedValidationVersion)
                .ifBlank { project.targetMcVersion.displayName }
        )

        val bpDir = File(root, project.bpDirName)
        val rpDir = File(root, project.rpDirName)

        val bpManifest = File(bpDir, "manifest.json")
        val rpManifest = File(rpDir, "manifest.json")

        val seenUuids = mutableMapOf<String, String>()

        if (!bpManifest.exists() && bpDir.exists()) {
            rawIssues += ValidationIssue(
                id = "missing_bp_manifest",
                severity = ValidationSeverity.ERROR,
                filePath = "${project.bpDirName}/manifest.json",
                message = "Behavior Pack manifest.json is missing.",
                ruleCode = "MANIFEST_MISSING"
            )
        } else if (bpManifest.exists()) {
            rawIssues += lintManifestFile(
                bpManifest,
                "${project.bpDirName}/manifest.json",
                bpDir,
                seenUuids,
                effectiveMode,
                pinnedSemver
            )
        }

        if (!rpManifest.exists() && rpDir.exists()) {
            rawIssues += ValidationIssue(
                id = "missing_rp_manifest",
                severity = ValidationSeverity.WARNING,
                filePath = "${project.rpDirName}/manifest.json",
                message = "Resource Pack manifest.json is missing.",
                ruleCode = "MANIFEST_MISSING"
            )
        } else if (rpManifest.exists()) {
            rawIssues += lintManifestFile(
                rpManifest,
                "${project.rpDirName}/manifest.json",
                rpDir,
                seenUuids,
                effectiveMode,
                pinnedSemver
            )
        }

        if (bpDir.exists() && !File(bpDir, "pack_icon.png").exists()) {
            rawIssues += ValidationIssue(
                id = "missing_bp_icon",
                severity = ValidationSeverity.WARNING,
                filePath = "${project.bpDirName}/pack_icon.png",
                message = "Behavior Pack is missing pack_icon.png.",
                ruleCode = "MISSING_PACK_ICON"
            )
        }
        if (rpDir.exists() && !File(rpDir, "pack_icon.png").exists()) {
            rawIssues += ValidationIssue(
                id = "missing_rp_icon",
                severity = ValidationSeverity.WARNING,
                filePath = "${project.rpDirName}/pack_icon.png",
                message = "Resource Pack is missing pack_icon.png.",
                ruleCode = "MISSING_PACK_ICON"
            )
        }

        val knownGeoIds = collectGeometryIds(rpDir)
        val knownRenderControllers = collectRenderControllerIds(rpDir)

        root.walkTopDown()
            .onEnter { it.name != ".git" && it.name != ".studio" && it.name != "snapshots" }
            .filter { it.isFile && it.extension.equals("json", ignoreCase = true) }
            .forEach { file ->
                val rel = file.relativeTo(root).path.replace('\\', '/')
                if (file.name == "manifest.json") return@forEach
                val text = file.readText()
                val parsed = parseJsonWithLine(text, rel)
                if (parsed.error != null) {
                    rawIssues += parsed.error
                } else if (parsed.obj != null) {
                    rawIssues += validateBedrockJson(
                        relativePath = rel,
                        obj = parsed.obj,
                        rpDir = rpDir,
                        knownGeoIds = knownGeoIds,
                        knownRenderControllers = knownRenderControllers,
                        mode = effectiveMode,
                        pinnedSemver = pinnedSemver,
                        targetVersion = project.targetMcVersion
                    )
                }
            }

        return applyUserRules(rawIssues, project, settings)
    }

    fun validateSingleFile(
        project: AddonProject,
        relativePath: String,
        content: String,
        settings: StudioSettings = StudioSettings()
    ): List<ValidationIssue> {
        if (!relativePath.endsWith(".json", ignoreCase = true)) return emptyList()
        val parsed = parseJsonWithLine(content, relativePath)
        if (parsed.error != null) return applyUserRules(listOf(parsed.error), project, settings)
        val obj = parsed.obj ?: return emptyList()

        val effectiveMode = project.validationModeOverride ?: settings.validationMode
        val pinnedSemver = parseSemver(
            (project.pinnedVersionOverride ?: settings.pinnedValidationVersion)
                .ifBlank { project.targetMcVersion.displayName }
        )

        val raw = if (relativePath.endsWith("/manifest.json") || relativePath == "manifest.json") {
            lintManifestObject(
                obj,
                relativePath,
                File(project.rootPath, relativePath).parentFile,
                mutableMapOf(),
                effectiveMode,
                pinnedSemver
            )
        } else {
            val rpDir = File(project.rootPath, project.rpDirName)
            validateBedrockJson(
                relativePath = relativePath,
                obj = obj,
                rpDir = rpDir,
                knownGeoIds = collectGeometryIds(rpDir),
                knownRenderControllers = collectRenderControllerIds(rpDir),
                mode = effectiveMode,
                pinnedSemver = pinnedSemver,
                targetVersion = project.targetMcVersion
            )
        }
        return applyUserRules(raw, project, settings)
    }

    fun lintManifest(jsonObj: JsonObject): List<ValidationIssue> =
        lintManifestObject(
            obj = jsonObj,
            relPath = "manifest.json",
            packDir = null,
            seenUuids = mutableMapOf(),
            mode = ValidationTargetMode.AUTO,
            pinnedSemver = listOf(1, 26, 60)
        )

    fun groupDiagnostics(issues: List<ValidationIssue>): List<ImportDiagnosticGroup> {
        return issues.groupBy { it.ruleCode }
            .map { (code, list) ->
                val maxSev = when {
                    list.any { it.severity == ValidationSeverity.ERROR } -> ValidationSeverity.ERROR
                    list.any { it.severity == ValidationSeverity.WARNING } -> ValidationSeverity.WARNING
                    else -> ValidationSeverity.INFO
                }
                val title = when (code) {
                    "MC_VERSION_COMPAT" -> "Target Version Notices"
                    "MISSING_PACK_ICON" -> "Missing Pack Icons"
                    "MISSING_TEXTURE_REF" -> "Unresolved Texture References"
                    "MISSING_GEOMETRY_REF" -> "Unresolved Geometry References"
                    "MISSING_RENDER_CONTROLLER" -> "Unresolved Render Controllers"
                    "JSON_SYNTAX_ERROR" -> "JSON Syntax Errors"
                    "UUID_CLASH" -> "Duplicate Manifest UUIDs"
                    "MANIFEST_MISSING" -> "Missing Manifest Files"
                    else -> code.lowercase().split('_').joinToString(" ") { part ->
                        part.replaceFirstChar { ch -> ch.uppercaseChar() }
                    }
                }
                ImportDiagnosticGroup(
                    ruleCode = code,
                    severity = maxSev,
                    summary = title,
                    items = list
                )
            }
            .sortedWith(compareBy<ImportDiagnosticGroup> { it.severity.ordinal }.thenByDescending { it.count })
    }

    private fun applyUserRules(
        issues: List<ValidationIssue>,
        project: AddonProject,
        settings: StudioSettings
    ): List<ValidationIssue> {
        val ignored = settings.ignoredRulesEverywhere + project.ignoredRuleCodes
        return issues.mapNotNull { issue ->
            if (issue.ruleCode in ignored) return@mapNotNull null
            val overriddenSev = settings.ruleSeverityOverrides[issue.ruleCode]
            if (overriddenSev != null) issue.copy(severity = overriddenSev) else issue
        }
    }

    private fun lintManifestFile(
        file: File,
        relPath: String,
        packDir: File,
        seenUuids: MutableMap<String, String>,
        mode: ValidationTargetMode,
        pinnedSemver: List<Int>
    ): List<ValidationIssue> {
        val parsed = parseJsonWithLine(file.readText(), relPath)
        if (parsed.error != null) return listOf(parsed.error)
        val obj = parsed.obj ?: return emptyList()
        return lintManifestObject(obj, relPath, packDir, seenUuids, mode, pinnedSemver)
    }

    private fun lintManifestObject(
        obj: JsonObject,
        relPath: String,
        packDir: File?,
        seenUuids: MutableMap<String, String>,
        mode: ValidationTargetMode,
        pinnedSemver: List<Int>
    ): List<ValidationIssue> = buildList {
        val formatVer = obj["format_version"]?.jsonPrimitive?.intOrNull
        if (formatVer != 2) {
            add(
                ValidationIssue(
                    id = "${relPath}_fmt",
                    severity = ValidationSeverity.WARNING,
                    filePath = relPath,
                    message = "manifest.json format_version should be 2.",
                    ruleCode = "MANIFEST_FORMAT_VERSION"
                )
            )
        }
        val header = obj["header"]?.jsonObject
        if (header == null) {
            add(
                ValidationIssue(
                    id = "${relPath}_no_header",
                    severity = ValidationSeverity.ERROR,
                    filePath = relPath,
                    message = "manifest.json is missing required 'header' object.",
                    ruleCode = "MANIFEST_HEADER_MISSING"
                )
            )
            return@buildList
        }

        val headerUuid = header["uuid"]?.jsonPrimitive?.content
        if (headerUuid.isNullOrBlank()) {
            add(
                ValidationIssue(
                    id = "${relPath}_no_uuid",
                    severity = ValidationSeverity.ERROR,
                    filePath = relPath,
                    message = "header.uuid is missing.",
                    ruleCode = "MANIFEST_UUID_MISSING",
                    quickFixLabel = "Generate UUID",
                    quickFixContent = UUID.randomUUID().toString()
                )
            )
        } else {
            if (!uuidRegex.matches(headerUuid)) {
                add(
                    ValidationIssue(
                        id = "${relPath}_bad_uuid",
                        severity = ValidationSeverity.ERROR,
                        filePath = relPath,
                        message = "header.uuid '$headerUuid' is not a valid UUID v4.",
                        ruleCode = "MANIFEST_UUID_INVALID"
                    )
                )
            }
            val prev = seenUuids.put(headerUuid, relPath)
            if (prev != null) {
                add(
                    ValidationIssue(
                        id = "${relPath}_dup_uuid",
                        severity = ValidationSeverity.ERROR,
                        filePath = relPath,
                        message = "Duplicate UUID $headerUuid (also used in $prev).",
                        ruleCode = "UUID_CLASH"
                    )
                )
            }
        }

        // Only compare min_engine_version when user explicitly chose PINNED mode, and emit as INFO
        if (mode == ValidationTargetMode.PINNED) {
            val minEngine = header["min_engine_version"]?.jsonArray?.mapNotNull { it.jsonPrimitive.intOrNull }
            if (minEngine != null && minEngine.size >= 3 && compareSemver(minEngine, pinnedSemver) > 0) {
                add(
                    ValidationIssue(
                        id = "${relPath}_mc_ver",
                        severity = ValidationSeverity.INFO,
                        filePath = relPath,
                        message = "min_engine_version ${minEngine.joinToString(".")} exceeds pinned target ${pinnedSemver.joinToString(".")}.",
                        ruleCode = "MC_VERSION_COMPAT"
                    )
                )
            }
        }

        val modules = obj["modules"]?.jsonArray
        if (modules == null || modules.isEmpty()) {
            add(
                ValidationIssue(
                    id = "${relPath}_no_modules",
                    severity = ValidationSeverity.ERROR,
                    filePath = relPath,
                    message = "manifest.json must declare at least one module.",
                    ruleCode = "MANIFEST_MODULES_EMPTY"
                )
            )
        } else {
            modules.forEachIndexed { idx, elem ->
                val modObj = elem.jsonObject
                val modUuid = modObj["uuid"]?.jsonPrimitive?.content
                if (modUuid.isNullOrBlank()) {
                    add(
                        ValidationIssue(
                            id = "${relPath}_mod_${idx}_uuid",
                            severity = ValidationSeverity.ERROR,
                            filePath = relPath,
                            message = "Module #$idx is missing uuid.",
                            ruleCode = "MANIFEST_MODULE_UUID_MISSING"
                        )
                    )
                } else {
                    val prev = seenUuids.put(modUuid, "$relPath module[$idx]")
                    if (prev != null) {
                        add(
                            ValidationIssue(
                                id = "${relPath}_mod_${idx}_dup",
                                severity = ValidationSeverity.ERROR,
                                filePath = relPath,
                                message = "Duplicate UUID $modUuid (also used in $prev).",
                                ruleCode = "UUID_CLASH"
                            )
                        )
                    }
                }
                if (modObj["type"]?.jsonPrimitive?.content == "script") {
                    val entry = modObj["entry"]?.jsonPrimitive?.content
                    if (entry.isNullOrBlank()) {
                        add(
                            ValidationIssue(
                                id = "${relPath}_script_entry",
                                severity = ValidationSeverity.ERROR,
                                filePath = relPath,
                                message = "Script module is missing 'entry' path.",
                                ruleCode = "SCRIPT_ENTRY_MISSING"
                            )
                        )
                    } else if (packDir != null && !File(packDir, entry).exists()) {
                        add(
                            ValidationIssue(
                                id = "${relPath}_script_missing_file",
                                severity = ValidationSeverity.ERROR,
                                filePath = relPath,
                                message = "Script entry file '$entry' does not exist.",
                                ruleCode = "MISSING_SCRIPT_ENTRY"
                            )
                        )
                    }
                }
            }
        }
    }

    private fun validateBedrockJson(
        relativePath: String,
        obj: JsonObject,
        rpDir: File,
        knownGeoIds: Set<String>,
        knownRenderControllers: Set<String>,
        mode: ValidationTargetMode,
        pinnedSemver: List<Int>,
        targetVersion: MinecraftTargetVersion
    ): List<ValidationIssue> = buildList {
        // Version notice ONLY in PINNED mode, NEVER in AUTO or LATEST, and at INFO severity
        if (mode == ValidationTargetMode.PINNED) {
            val formatVer = obj["format_version"]?.jsonPrimitive?.content
            if (formatVer != null && formatVer.contains(".")) {
                val parts = formatVer.split(".").mapNotNull { it.toIntOrNull() }
                if (parts.size >= 3 && compareSemver(parts, pinnedSemver) > 0) {
                    add(
                        ValidationIssue(
                            id = "${relativePath}_fmt_compat",
                            severity = ValidationSeverity.INFO,
                            filePath = relativePath,
                            message = "format_version $formatVer is newer than pinned target ${pinnedSemver.joinToString(".")}.",
                            ruleCode = "MC_VERSION_COMPAT"
                        )
                    )
                }
            }
        }

        // Entity BP check (never flag unknown components/events)
        obj["minecraft:entity"]?.jsonObject?.let { entity ->
            val id = entity["description"]?.jsonObject?.get("identifier")?.jsonPrimitive?.content
            if (id.isNullOrBlank() || !id.contains(":")) {
                add(
                    ValidationIssue(
                        id = "${relativePath}_ent_id",
                        severity = ValidationSeverity.ERROR,
                        filePath = relativePath,
                        message = "Entity identifier must use 'namespace:name' format.",
                        ruleCode = "INVALID_IDENTIFIER"
                    )
                )
            }
        }

        // Item BP check
        obj["minecraft:item"]?.jsonObject?.let { item ->
            val id = item["description"]?.jsonObject?.get("identifier")?.jsonPrimitive?.content
            if (id.isNullOrBlank() || !id.contains(":")) {
                add(
                    ValidationIssue(
                        id = "${relativePath}_item_id",
                        severity = ValidationSeverity.ERROR,
                        filePath = relativePath,
                        message = "Item identifier must use 'namespace:name' format.",
                        ruleCode = "INVALID_IDENTIFIER"
                    )
                )
            }
            val iconEl = item["components"]?.jsonObject?.get("minecraft:icon")
            if (iconEl is JsonPrimitive && targetVersion.minEngineVersion[1] >= 21) {
                add(
                    ValidationIssue(
                        id = "${relativePath}_item_icon_dep",
                        severity = ValidationSeverity.INFO,
                        filePath = relativePath,
                        message = "minecraft:icon string syntax is legacy in 1.21+; {\"textures\": {\"default\": \"...\"}} is preferred.",
                        ruleCode = "DEPRECATED_FIELD"
                    )
                )
            }
        }

        // Client entity RP cross-reference checks (tolerant geometry matching)
        obj["minecraft:client_entity"]?.jsonObject?.let { ce ->
            val desc = ce["description"]?.jsonObject
            desc?.get("textures")?.jsonObject?.forEach { (_, texEl) ->
                val texPath = (texEl as? JsonPrimitive)?.content ?: return@forEach
                val png = File(rpDir, "$texPath.png")
                val tga = File(rpDir, "$texPath.tga")
                if (rpDir.exists() && !png.exists() && !tga.exists()) {
                    add(
                        ValidationIssue(
                            id = "${relativePath}_tex_$texPath",
                            severity = ValidationSeverity.WARNING,
                            filePath = relativePath,
                            message = "Referenced texture '$texPath.png' not found in Resource Pack.",
                            ruleCode = "MISSING_TEXTURE_REF"
                        )
                    )
                }
            }
            desc?.get("geometry")?.jsonObject?.forEach { (_, geoEl) ->
                val geoId = (geoEl as? JsonPrimitive)?.content ?: return@forEach
                val matched = geoId in knownGeoIds ||
                    knownGeoIds.any { it.equals(geoId, ignoreCase = true) || it.substringBefore(':').equals(geoId.substringBefore(':'), ignoreCase = true) }
                if (knownGeoIds.isNotEmpty() && !matched) {
                    add(
                        ValidationIssue(
                            id = "${relativePath}_geo_$geoId",
                            severity = ValidationSeverity.WARNING,
                            filePath = relativePath,
                            message = "Geometry '$geoId' was not found in RP/models/.",
                            ruleCode = "MISSING_GEOMETRY_REF"
                        )
                    )
                }
            }
            desc?.get("render_controllers")?.jsonArray?.forEach { rcEl ->
                val rcId = when (rcEl) {
                    is JsonPrimitive -> rcEl.content
                    is JsonObject -> rcEl.keys.firstOrNull()
                    else -> null
                } ?: return@forEach
                if (knownRenderControllers.isNotEmpty() && rcId !in knownRenderControllers) {
                    add(
                        ValidationIssue(
                            id = "${relativePath}_rc_$rcId",
                            severity = ValidationSeverity.WARNING,
                            filePath = relativePath,
                            message = "Render controller '$rcId' not found in RP/render_controllers/.",
                            ruleCode = "MISSING_RENDER_CONTROLLER"
                        )
                    )
                }
            }
        }
    }

    private data class JsonParseResult(val obj: JsonObject?, val error: ValidationIssue?)

    private fun parseJsonWithLine(text: String, relPath: String): JsonParseResult {
        return try {
            val cleaned = stripJsonComments(text)
            val element = json.parseToJsonElement(cleaned)
            JsonParseResult(element as? JsonObject, null)
        } catch (e: SerializationException) {
            val lineMatch = Regex("line\\s+(\\d+)", RegexOption.IGNORE_CASE).find(e.message ?: "")
            val line = lineMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
            JsonParseResult(
                null,
                ValidationIssue(
                    id = "${relPath}_json_err",
                    severity = ValidationSeverity.ERROR,
                    filePath = relPath,
                    line = line,
                    message = e.message?.lineSequence()?.firstOrNull() ?: "Invalid JSON syntax",
                    ruleCode = "JSON_SYNTAX_ERROR"
                )
            )
        } catch (e: Throwable) {
            JsonParseResult(
                null,
                ValidationIssue(
                    id = "${relPath}_json_err",
                    severity = ValidationSeverity.ERROR,
                    filePath = relPath,
                    line = 1,
                    message = e.message ?: "JSON parse error",
                    ruleCode = "JSON_SYNTAX_ERROR"
                )
            )
        }
    }

    private fun stripJsonComments(raw: String): String {
        val sb = StringBuilder(raw.length)
        var inString = false
        var escape = false
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (inString) {
                sb.append(c)
                if (escape) escape = false
                else if (c == '\\') escape = true
                else if (c == '"') inString = false
                i++
            } else {
                if (c == '"') {
                    inString = true
                    sb.append(c)
                    i++
                } else if (c == '/' && i + 1 < raw.length && raw[i + 1] == '/') {
                    while (i < raw.length && raw[i] != '\n') i++
                } else if (c == '/' && i + 1 < raw.length && raw[i + 1] == '*') {
                    i += 2
                    while (i + 1 < raw.length && !(raw[i] == '*' && raw[i + 1] == '/')) i++
                    i += 2
                } else {
                    sb.append(c)
                    i++
                }
            }
        }
        return sb.toString()
    }

    private fun collectGeometryIds(rpDir: File): Set<String> {
        val modelsDir = File(rpDir, "models")
        if (!modelsDir.exists()) return emptySet()
        val ids = mutableSetOf<String>()
        modelsDir.walkTopDown().filter { it.isFile && it.name.endsWith(".json", true) }.forEach { f ->
            runCatching {
                val obj = json.parseToJsonElement(stripJsonComments(f.readText())).jsonObject
                obj["minecraft:geometry"]?.jsonArray?.forEach { g ->
                    g.jsonObject["description"]?.jsonObject?.get("identifier")?.jsonPrimitive?.content?.let(ids::add)
                }
                obj.keys.filter { it.startsWith("geometry.") }.forEach(ids::add)
            }
        }
        return ids
    }

    private fun collectRenderControllerIds(rpDir: File): Set<String> {
        val rcDir = File(rpDir, "render_controllers")
        if (!rcDir.exists()) return emptySet()
        val ids = mutableSetOf<String>()
        rcDir.walkTopDown().filter { it.isFile && it.name.endsWith(".json", true) }.forEach { f ->
            runCatching {
                val obj = json.parseToJsonElement(stripJsonComments(f.readText())).jsonObject
                obj["render_controllers"]?.jsonObject?.keys?.forEach(ids::add)
            }
        }
        return ids
    }

    private fun parseSemver(raw: String): List<Int> {
        val parts = raw.trim().split(".").mapNotNull { it.toIntOrNull() }
        return listOf(parts.getOrElse(0) { 1 }, parts.getOrElse(1) { 21 }, parts.getOrElse(2) { 0 })
    }

    private fun compareSemver(a: List<Int>, b: List<Int>): Int {
        for (i in 0 until 3) {
            val av = a.getOrElse(i) { 0 }
            val bv = b.getOrElse(i) { 0 }
            if (av != bv) return av.compareTo(bv)
        }
        return 0
    }
}
