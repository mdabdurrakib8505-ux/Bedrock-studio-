package com.example.data.validation

import com.example.core.model.AddonProject
import com.example.core.model.MinecraftTargetVersion
import com.example.core.model.ValidationIssue
import com.example.core.model.ValidationSeverity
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

@Singleton
class AddonValidator @Inject constructor(
    private val json: Json
) {
    private val uuidRegex = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

    fun validateProject(project: AddonProject): List<ValidationIssue> {
        val root = File(project.rootPath)
        if (!root.exists()) return emptyList()
        val issues = mutableListOf<ValidationIssue>()

        val bpDir = File(root, project.bpDirName)
        val rpDir = File(root, project.rpDirName)

        val bpManifest = File(bpDir, "manifest.json")
        val rpManifest = File(rpDir, "manifest.json")

        val seenUuids = mutableMapOf<String, String>()

        if (!bpManifest.exists()) {
            issues += ValidationIssue(
                id = "missing_bp_manifest",
                severity = ValidationSeverity.ERROR,
                filePath = "${project.bpDirName}/manifest.json",
                message = "Behavior Pack manifest.json is missing.",
                ruleCode = "MANIFEST_MISSING"
            )
        } else {
            issues += lintManifestFile(bpManifest, "${project.bpDirName}/manifest.json", bpDir, seenUuids, project.targetMcVersion)
        }

        if (!rpManifest.exists()) {
            issues += ValidationIssue(
                id = "missing_rp_manifest",
                severity = ValidationSeverity.WARNING,
                filePath = "${project.rpDirName}/manifest.json",
                message = "Resource Pack manifest.json is missing.",
                ruleCode = "MANIFEST_MISSING"
            )
        } else {
            issues += lintManifestFile(rpManifest, "${project.rpDirName}/manifest.json", rpDir, seenUuids, project.targetMcVersion)
        }

        if (bpDir.exists() && !File(bpDir, "pack_icon.png").exists()) {
            issues += ValidationIssue(
                id = "missing_bp_icon",
                severity = ValidationSeverity.WARNING,
                filePath = "${project.bpDirName}/pack_icon.png",
                message = "Behavior Pack is missing pack_icon.png.",
                ruleCode = "MISSING_PACK_ICON"
            )
        }
        if (rpDir.exists() && !File(rpDir, "pack_icon.png").exists()) {
            issues += ValidationIssue(
                id = "missing_rp_icon",
                severity = ValidationSeverity.WARNING,
                filePath = "${project.rpDirName}/pack_icon.png",
                message = "Resource Pack is missing pack_icon.png.",
                ruleCode = "MISSING_PACK_ICON"
            )
        }

        // Collect known RP geometry & render controller identifiers
        val knownGeoIds = collectGeometryIds(rpDir)
        val knownRenderControllers = collectRenderControllerIds(rpDir)

        // Validate all JSON files in project
        root.walkTopDown()
            .onEnter { it.name != ".git" && it.name != ".studio" && it.name != "snapshots" }
            .filter { it.isFile && it.extension.equals("json", ignoreCase = true) }
            .forEach { file ->
                val rel = file.relativeTo(root).path.replace('\\', '/')
                if (file.name == "manifest.json") return@forEach
                val text = file.readText()
                val parsed = parseJsonWithLine(text, rel)
                if (parsed.error != null) {
                    issues += parsed.error
                } else if (parsed.obj != null) {
                    issues += validateBedrockJson(rel, parsed.obj, rpDir, knownGeoIds, knownRenderControllers, project.targetMcVersion)
                }
            }

        return issues
    }

    fun validateSingleFile(project: AddonProject, relativePath: String, content: String): List<ValidationIssue> {
        if (!relativePath.endsWith(".json", ignoreCase = true)) return emptyList()
        val parsed = parseJsonWithLine(content, relativePath)
        if (parsed.error != null) return listOf(parsed.error)
        val obj = parsed.obj ?: return emptyList()

        if (relativePath.endsWith("/manifest.json") || relativePath == "manifest.json") {
            return lintManifestObject(obj, relativePath, File(project.rootPath, relativePath).parentFile, mutableMapOf(), project.targetMcVersion)
        }
        val rpDir = File(project.rootPath, project.rpDirName)
        return validateBedrockJson(
            relativePath = relativePath,
            obj = obj,
            rpDir = rpDir,
            knownGeoIds = collectGeometryIds(rpDir),
            knownRenderControllers = collectRenderControllerIds(rpDir),
            targetVersion = project.targetMcVersion
        )
    }

    fun lintManifest(jsonObj: JsonObject): List<ValidationIssue> =
        lintManifestObject(jsonObj, "manifest.json", null, mutableMapOf(), MinecraftTargetVersion.MC_1_21_0)

    private fun lintManifestFile(
        file: File,
        relPath: String,
        packDir: File,
        seenUuids: MutableMap<String, String>,
        targetVersion: MinecraftTargetVersion
    ): List<ValidationIssue> {
        val parsed = parseJsonWithLine(file.readText(), relPath)
        if (parsed.error != null) return listOf(parsed.error)
        val obj = parsed.obj ?: return emptyList()
        return lintManifestObject(obj, relPath, packDir, seenUuids, targetVersion)
    }

    private fun lintManifestObject(
        obj: JsonObject,
        relPath: String,
        packDir: File?,
        seenUuids: MutableMap<String, String>,
        targetVersion: MinecraftTargetVersion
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

        val minEngine = header["min_engine_version"]?.jsonArray?.mapNotNull { it.jsonPrimitive.intOrNull }
        if (minEngine != null && minEngine.size >= 3) {
            if (compareSemver(minEngine, targetVersion.minEngineVersion) > 0) {
                add(
                    ValidationIssue(
                        id = "${relPath}_mc_ver",
                        severity = ValidationSeverity.WARNING,
                        filePath = relPath,
                        message = "min_engine_version ${minEngine.joinToString(".")} exceeds target Minecraft ${targetVersion.displayName}.",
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
        targetVersion: MinecraftTargetVersion
    ): List<ValidationIssue> = buildList {
        val formatVer = obj["format_version"]?.jsonPrimitive?.content
        if (formatVer != null && formatVer.contains(".")) {
            val parts = formatVer.split(".").mapNotNull { it.toIntOrNull() }
            if (parts.size >= 3 && compareSemver(parts, targetVersion.minEngineVersion) > 0) {
                add(
                    ValidationIssue(
                        id = "${relativePath}_fmt_compat",
                        severity = ValidationSeverity.WARNING,
                        filePath = relativePath,
                        message = "format_version $formatVer is newer than target ${targetVersion.displayName}.",
                        ruleCode = "MC_VERSION_COMPAT"
                    )
                )
            }
        }

        // Entity BP check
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

        // Item BP check (deprecated 1.21 minecraft:icon string)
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
                        severity = ValidationSeverity.WARNING,
                        filePath = relativePath,
                        message = "minecraft:icon string syntax is deprecated in 1.21+; use {\"textures\": {\"default\": \"...\"}}.",
                        ruleCode = "DEPRECATED_FIELD"
                    )
                )
            }
        }

        // Client entity RP cross-reference checks
        obj["minecraft:client_entity"]?.jsonObject?.let { ce ->
            val desc = ce["description"]?.jsonObject
            desc?.get("textures")?.jsonObject?.forEach { (_, texEl) ->
                val texPath = texEl.jsonPrimitive.content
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
                val geoId = geoEl.jsonPrimitive.content
                if (knownGeoIds.isNotEmpty() && geoId !in knownGeoIds) {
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
                val rcId = (rcEl as? JsonPrimitive)?.content ?: return@forEach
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

    private fun compareSemver(a: List<Int>, b: List<Int>): Int {
        for (i in 0 until 3) {
            val av = a.getOrElse(i) { 0 }
            val bv = b.getOrElse(i) { 0 }
            if (av != bv) return av.compareTo(bv)
        }
        return 0
    }
}
