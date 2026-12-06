package com.example.feature.viewer

import com.example.core.model.AddonProject
import com.example.core.model.ModelAnimation
import com.example.data.workspace.ProjectWorkspaceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

data class EntityMissingLink(
    val kind: String, // "Geometry", "Texture", "Render Controller", "Animation", "Anim Controller"
    val refId: String,
    val suggestedPath: String,
    val stubContent: String
)

data class RenderControllerEntry(
    val id: String,
    val conditionExpr: String? = null
)

data class RenderControllerSpec(
    val id: String,
    val filePath: String,
    val geometryExpr: String? = null,
    val textureExprs: List<String> = emptyList(),
    val materialExprs: Map<String, String> = emptyMap(),
    val partVisibility: Map<String, String> = emptyMap(),
    val arrayGeometries: Map<String, List<String>> = emptyMap(),
    val arrayTextures: Map<String, List<String>> = emptyMap()
)

data class AnimControllerStateSpec(
    val name: String,
    val animations: List<Pair<String, String?>> = emptyList(), // animShortKey -> optional condition
    val transitions: List<Pair<String, String>> = emptyList()  // targetState -> molangCondition
)

data class AnimControllerSpec(
    val id: String,
    val filePath: String,
    val initialState: String = "default",
    val states: Map<String, AnimControllerStateSpec> = emptyMap()
)

data class MaterialFlagsSpec(
    val name: String,
    val doubleSided: Boolean = false,
    val alphaCutout: Boolean = false,
    val additive: Boolean = false
)

data class EntityPreviewSpec(
    val identifier: String,
    val isAttachable: Boolean = false,
    val clientEntityFile: String,
    val bpEntityFile: String? = null,
    val geometryAliases: Map<String, String> = emptyMap(), // alias -> geometry.id
    val geometryFileById: Map<String, String> = emptyMap(), // geometry.id -> relPath
    val textureAliases: Map<String, String> = emptyMap(),   // alias -> rp textures/...
    val textureFileByAlias: Map<String, String> = emptyMap(), // alias -> relPath.png
    val materialAliases: Map<String, String> = emptyMap(),  // bonePattern -> materialName
    val animationAliases: Map<String, String> = emptyMap(), // shortKey -> animId
    val animControllerAliases: Map<String, String> = emptyMap(),
    val preAnimationScripts: List<String> = emptyList(),
    val animateEntries: List<Pair<String, String?>> = emptyList(),
    val renderControllers: List<RenderControllerEntry> = emptyList(),
    val scriptsScaleExpr: String = "1.0",
    val bpScale: Float = 1f,
    val collisionWidth: Float? = null,
    val collisionHeight: Float? = null,
    val referencedVariables: List<String> = emptyList(),
    val missingLinks: List<EntityMissingLink> = emptyList()
)

data class ResolvedEntityFrame(
    val activeGeometryAlias: String,
    val activeGeometryId: String?,
    val activeGeometryFile: String?,
    val activeTextureAlias: String,
    val activeTextureFile: String?,
    val effectiveScale: Float,
    val doubleSided: Boolean,
    val alphaCutout: Boolean,
    val hiddenBonePatterns: List<String>,
    val boneDrivenBy: Map<String, String>,
    val activeAnimationIds: List<String>
)

data class EntityPreviewCatalog(
    val entities: List<EntityPreviewSpec> = emptyList(),
    val renderControllers: Map<String, RenderControllerSpec> = emptyMap(),
    val animControllers: Map<String, AnimControllerSpec> = emptyMap(),
    val animationsById: Map<String, Pair<String, ModelAnimation>> = emptyMap(),
    val materials: Map<String, MaterialFlagsSpec> = emptyMap()
)

@Singleton
class EntityPreviewEngine @Inject constructor(
    private val workspaceManager: ProjectWorkspaceManager,
    private val modelParser: BedrockModelParser,
    private val json: Json
) {

    suspend fun loadCatalog(project: AddonProject): EntityPreviewCatalog = withContext(Dispatchers.IO) {
        val allFiles = workspaceManager.listFiles(project).filter { !it.isDirectory }
        val allPaths = allFiles.map { it.relativePath }
        val pngPaths = allPaths.filter { it.endsWith(".png", true) || it.endsWith(".tga", true) }

        val geoFileById = indexGeometryFiles(project, allPaths)
        val renderControllers = parseRenderControllers(project, allPaths)
        val animControllers = parseAnimControllers(project, allPaths)
        val animationsById = indexAnimations(project, allPaths)
        val materials = parseMaterialFlags(project, allPaths)
        val bpEntities = parseBpEntities(project, allPaths)

        val entityList = mutableListOf<EntityPreviewSpec>()
        val clientEntityFiles = allPaths.filter { rel ->
            val low = rel.lowercase()
            low.endsWith(".json") && (low.contains("${project.rpDirName.lowercase()}/entity/") ||
                low.contains("${project.rpDirName.lowercase()}/attachables/"))
        }

        for (rel in clientEntityFiles) {
            runCatching {
                val raw = workspaceManager.resolveSafe(project, rel).readText()
                val root = json.parseToJsonElement(stripComments(raw)).jsonObject
                val isAttachable = root["minecraft:attachable"] != null
                val block = root["minecraft:client_entity"]?.jsonObject
                    ?: root["minecraft:attachable"]?.jsonObject
                    ?: return@runCatching
                val desc = block["description"]?.jsonObject ?: return@runCatching
                val id = desc["identifier"]?.jsonPrimitive?.content ?: rel.substringAfterLast('/').removeSuffix(".json")

                val geoAliases = LinkedHashMap<String, String>()
                val geoFiles = LinkedHashMap<String, String>()
                desc["geometry"]?.jsonObject?.forEach { (k, v) ->
                    val gId = (v as? JsonPrimitive)?.content ?: return@forEach
                    geoAliases[k] = gId
                    resolveGeoId(gId, geoFileById)?.let { geoFiles[gId] = it }
                }

                val texAliases = LinkedHashMap<String, String>()
                val texFiles = LinkedHashMap<String, String>()
                desc["textures"]?.jsonObject?.forEach { (k, v) ->
                    val tRef = (v as? JsonPrimitive)?.content ?: return@forEach
                    texAliases[k] = tRef
                    resolveTexPath(project, tRef, pngPaths)?.let { texFiles[k] = it }
                }

                val matAliases = LinkedHashMap<String, String>()
                desc["materials"]?.jsonObject?.forEach { (k, v) ->
                    (v as? JsonPrimitive)?.content?.let { matAliases[k] = it }
                }

                val animAliases = LinkedHashMap<String, String>()
                val acAliases = LinkedHashMap<String, String>()
                desc["animations"]?.jsonObject?.forEach { (k, v) ->
                    val target = (v as? JsonPrimitive)?.content ?: return@forEach
                    if (target.startsWith("controller.")) acAliases[k] = target
                    else animAliases[k] = target
                }

                val scripts = desc["scripts"]?.jsonObject
                val preAnim = scripts?.get("pre_animation")?.jsonArray?.mapNotNull {
                    (it as? JsonPrimitive)?.content
                } ?: emptyList()
                val scaleExpr = scripts?.get("scale")?.jsonPrimitive?.content ?: "1.0"
                val animateEntries = scripts?.get("animate")?.jsonArray?.mapNotNull { el ->
                    when (el) {
                        is JsonPrimitive -> el.content to null
                        is JsonObject -> {
                            val k = el.keys.firstOrNull() ?: return@mapNotNull null
                            k to (el[k] as? JsonPrimitive)?.content
                        }
                        else -> null
                    }
                } ?: emptyList()

                val rcList = desc["render_controllers"]?.jsonArray?.mapNotNull { el ->
                    when (el) {
                        is JsonPrimitive -> RenderControllerEntry(el.content, null)
                        is JsonObject -> {
                            val k = el.keys.firstOrNull() ?: return@mapNotNull null
                            RenderControllerEntry(k, (el[k] as? JsonPrimitive)?.content)
                        }
                        else -> null
                    }
                } ?: emptyList()

                val bp = bpEntities[id]
                val vars = linkedSetOf<String>()
                collectVarsFromText(scaleExpr, vars)
                preAnim.forEach { collectVarsFromText(it, vars) }
                animateEntries.forEach { it.second?.let { cond -> collectVarsFromText(cond, vars) } }
                rcList.forEach { rc ->
                    rc.conditionExpr?.let { collectVarsFromText(it, vars) }
                    renderControllers[rc.id]?.let { spec ->
                        spec.geometryExpr?.let { collectVarsFromText(it, vars) }
                        spec.textureExprs.forEach { collectVarsFromText(it, vars) }
                        spec.partVisibility.values.forEach { collectVarsFromText(it, vars) }
                    }
                }
                acAliases.values.forEach { acId ->
                    animControllers[acId]?.states?.values?.forEach { st ->
                        st.animations.forEach { it.second?.let { c -> collectVarsFromText(c, vars) } }
                        st.transitions.forEach { collectVarsFromText(it.second, vars) }
                    }
                }

                val missing = mutableListOf<EntityMissingLink>()
                geoAliases.forEach { (_, gId) ->
                    if (gId !in geoFiles) {
                        val slug = id.substringAfter(':').ifBlank { "entity" }
                        missing += EntityMissingLink(
                            kind = "Geometry",
                            refId = gId,
                            suggestedPath = "${project.rpDirName}/models/entity/$slug.geo.json",
                            stubContent = """
                                {
                                  "format_version": "1.12.0",
                                  "minecraft:geometry": [
                                    {
                                      "description": { "identifier": "$gId", "texture_width": 64, "texture_height": 64 },
                                      "bones": [
                                        { "name": "root", "pivot": [0, 0, 0], "cubes": [{ "origin": [-4, 0, -4], "size": [8, 16, 8], "uv": [0, 0] }] }
                                      ]
                                    }
                                  ]
                                }
                            """.trimIndent() + "\n"
                        )
                    }
                }
                texAliases.forEach { (alias, tRef) ->
                    if (alias !in texFiles) {
                        val clean = tRef.removePrefix("./").removeSuffix(".png")
                        missing += EntityMissingLink(
                            kind = "Texture",
                            refId = tRef,
                            suggestedPath = "${project.rpDirName}/$clean.png",
                            stubContent = ""
                        )
                    }
                }
                rcList.forEach { rc ->
                    if (rc.id !in renderControllers) {
                        val slug = rc.id.substringAfterLast('.').ifBlank { "entity" }
                        missing += EntityMissingLink(
                            kind = "Render Controller",
                            refId = rc.id,
                            suggestedPath = "${project.rpDirName}/render_controllers/$slug.render_controllers.json",
                            stubContent = """
                                {
                                  "format_version": "1.10.0",
                                  "render_controllers": {
                                    "${rc.id}": {
                                      "geometry": "Geometry.default",
                                      "materials": [{ "*": "Material.default" }],
                                      "textures": ["Texture.default"]
                                    }
                                  }
                                }
                            """.trimIndent() + "\n"
                        )
                    }
                }

                entityList += EntityPreviewSpec(
                    identifier = id,
                    isAttachable = isAttachable,
                    clientEntityFile = rel,
                    bpEntityFile = bp?.filePath,
                    geometryAliases = geoAliases,
                    geometryFileById = geoFiles,
                    textureAliases = texAliases,
                    textureFileByAlias = texFiles,
                    materialAliases = matAliases,
                    animationAliases = animAliases,
                    animControllerAliases = acAliases,
                    preAnimationScripts = preAnim,
                    animateEntries = animateEntries,
                    renderControllers = rcList,
                    scriptsScaleExpr = scaleExpr,
                    bpScale = bp?.scale ?: 1f,
                    collisionWidth = bp?.collisionWidth,
                    collisionHeight = bp?.collisionHeight,
                    referencedVariables = vars.toList(),
                    missingLinks = missing
                )
            }
        }

        EntityPreviewCatalog(
            entities = entityList.sortedBy { it.identifier },
            renderControllers = renderControllers,
            animControllers = animControllers,
            animationsById = animationsById,
            materials = materials
        )
    }

    fun evaluateEntityFrame(
        spec: EntityPreviewSpec,
        catalog: EntityPreviewCatalog,
        molangCtx: MolangContext,
        controllerStates: Map<String, String>,
        mesh: BakedModelMesh?
    ): ResolvedEntityFrame {
        // Seed entity aliases into MolangContext so Geometry.default, Texture.default, Array.* evaluate smoothly
        val evalCtx = molangCtx.copy(variables = HashMap(molangCtx.variables))
        spec.preAnimationScripts.forEach { expr ->
            MolangEvaluator.evalFull(expr, evalCtx)
        }

        var selectedGeoAlias = spec.geometryAliases.keys.firstOrNull() ?: "default"
        var selectedTexAlias = spec.textureAliases.keys.firstOrNull() ?: "default"
        var selectedMatAlias = spec.materialAliases.values.firstOrNull() ?: "entity_alphatest"
        val hiddenPatterns = mutableListOf<String>()

        // Pick first active render controller whose Molang condition is true (or unconditional)
        val activeRcEntry = spec.renderControllers.firstOrNull { entry ->
            val cond = entry.conditionExpr
            cond.isNullOrBlank() || MolangEvaluator.evaluate(cond, evalCtx) != 0f
        } ?: spec.renderControllers.firstOrNull()

        val rcSpec = activeRcEntry?.let { catalog.renderControllers[it.id] }
        if (rcSpec != null) {
            rcSpec.geometryExpr?.let { gExpr ->
                val resolvedAlias = resolveRcAliasExpr(gExpr, spec.geometryAliases.keys, rcSpec.arrayGeometries, evalCtx)
                if (resolvedAlias != null) selectedGeoAlias = resolvedAlias
            }
            rcSpec.textureExprs.firstOrNull()?.let { tExpr ->
                val resolvedTex = resolveRcAliasExpr(tExpr, spec.textureAliases.keys, rcSpec.arrayTextures, evalCtx)
                if (resolvedTex != null) selectedTexAlias = resolvedTex
            }
            rcSpec.materialExprs["*"]?.let { mExpr ->
                val matKey = mExpr.substringAfter("Material.", "default").trim()
                spec.materialAliases[matKey]?.let { selectedMatAlias = it }
            }
            rcSpec.partVisibility.forEach { (pattern, condExpr) ->
                if (MolangEvaluator.evaluate(condExpr, evalCtx) == 0f) {
                    hiddenPatterns += pattern
                }
            }
        }

        val matFlags = catalog.materials[selectedMatAlias]
        val doubleSided = matFlags?.doubleSided ?: selectedMatAlias.contains("nocull", true)
        val alphaCutout = matFlags?.alphaCutout ?: selectedMatAlias.contains("alphatest", true)

        val geoId = spec.geometryAliases[selectedGeoAlias]
        val geoFile = geoId?.let { spec.geometryFileById[it] } ?: spec.geometryFileById.values.firstOrNull()
        val texFile = spec.textureFileByAlias[selectedTexAlias] ?: spec.textureFileByAlias.values.firstOrNull()

        val scriptScale = MolangEvaluator.evaluate(spec.scriptsScaleExpr, evalCtx).let {
            if (it <= 0.001f) 1f else it
        }
        val effectiveScale = (scriptScale * spec.bpScale).coerceIn(0.05f, 20f)

        // Collect active animation IDs from scripts.animate + active animation controller states
        val activeAnimIds = mutableListOf<String>()
        spec.animateEntries.forEach { (key, cond) ->
            if (cond.isNullOrBlank() || MolangEvaluator.evaluate(cond, evalCtx) != 0f) {
                spec.animationAliases[key]?.let { activeAnimIds += it }
                spec.animControllerAliases[key]?.let { acId ->
                    val ac = catalog.animControllers[acId]
                    val stateName = controllerStates[acId] ?: ac?.initialState
                    val state = ac?.states?.get(stateName)
                    state?.animations?.forEach { (animKey, animCond) ->
                        if (animCond.isNullOrBlank() || MolangEvaluator.evaluate(animCond, evalCtx) != 0f) {
                            spec.animationAliases[animKey]?.let { activeAnimIds += it }
                        }
                    }
                }
            }
        }
        // Fallback: include active animation controller states directly even if not listed in scripts.animate
        spec.animControllerAliases.forEach { (_, acId) ->
            val ac = catalog.animControllers[acId]
            val stateName = controllerStates[acId] ?: ac?.initialState
            ac?.states?.get(stateName)?.animations?.forEach { (animKey, animCond) ->
                if (animCond.isNullOrBlank() || MolangEvaluator.evaluate(animCond, evalCtx) != 0f) {
                    spec.animationAliases[animKey]?.let { if (it !in activeAnimIds) activeAnimIds += it }
                }
            }
        }

        // Compute per-bone "driven by" badge
        val boneDrivers = LinkedHashMap<String, String>()
        if (mesh != null) {
            for (bone in mesh.bones) {
                for (animId in activeAnimIds) {
                    val animPair = catalog.animationsById[animId] ?: continue
                    if (animPair.second.bones.containsKey(bone.name)) {
                        boneDrivers[bone.name] = animId.substringAfterLast('.')
                        break
                    }
                }
            }
        }

        return ResolvedEntityFrame(
            activeGeometryAlias = selectedGeoAlias,
            activeGeometryId = geoId,
            activeGeometryFile = geoFile,
            activeTextureAlias = selectedTexAlias,
            activeTextureFile = texFile,
            effectiveScale = effectiveScale,
            doubleSided = doubleSided,
            alphaCutout = alphaCutout,
            hiddenBonePatterns = hiddenPatterns,
            boneDrivenBy = boneDrivers,
            activeAnimationIds = activeAnimIds
        )
    }

    fun matchesPartPattern(boneName: String, patterns: List<String>): Boolean {
        if (patterns.isEmpty()) return false
        return patterns.any { pat ->
            val regexStr = Regex.escape(pat).replace("\\*", ".*")
            Regex("^$regexStr$", RegexOption.IGNORE_CASE).matches(boneName)
        }
    }

    private fun resolveRcAliasExpr(
        expr: String,
        knownAliases: Set<String>,
        arrays: Map<String, List<String>>,
        ctx: MolangContext
    ): String? {
        val trimmed = expr.trim()
        // Array lookup e.g. Array.skins[v.variant]
        val arrMatch = Regex("(Array\\.[A-Za-z0-9_]+)\\[(.*?)]", RegexOption.IGNORE_CASE).find(trimmed)
        if (arrMatch != null) {
            val arrName = arrMatch.groupValues[1]
            val idxExpr = arrMatch.groupValues[2]
            val items = arrays.entries.firstOrNull { it.key.equals(arrName, ignoreCase = true) }?.value
            if (!items.isNullOrEmpty()) {
                val idx = MolangEvaluator.evaluate(idxExpr, ctx).toInt().coerceIn(0, items.lastIndex)
                val chosen = items[idx]
                return chosen.substringAfterLast('.').takeIf { it in knownAliases } ?: chosen.substringAfterLast('.')
            }
        }
        // Conditional ternary or single alias containing Geometry.foo / Texture.foo
        if (trimmed.contains('?') && trimmed.contains(':')) {
            val qIdx = trimmed.indexOf('?')
            val cIdx = trimmed.lastIndexOf(':')
            if (qIdx > 0 && cIdx > qIdx) {
                val cond = trimmed.substring(0, qIdx)
                val branch = if (MolangEvaluator.evaluate(cond, ctx) != 0f) {
                    trimmed.substring(qIdx + 1, cIdx)
                } else {
                    trimmed.substring(cIdx + 1)
                }
                return resolveRcAliasExpr(branch, knownAliases, arrays, ctx)
            }
        }
        val alias = trimmed.substringAfter("Geometry.", "")
            .ifBlank { trimmed.substringAfter("Texture.", "") }
            .trim()
        if (alias.isNotBlank() && alias in knownAliases) return alias
        return knownAliases.firstOrNull { trimmed.contains(it, ignoreCase = true) }
    }

    private fun indexGeometryFiles(project: AddonProject, allPaths: List<String>): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        allPaths.filter {
            it.endsWith(".geo.json", true) || it.endsWith(".bbmodel", true) || it.endsWith(".geo.zip", true)
        }.forEach { rel ->
            val f = workspaceManager.resolveSafe(project, rel)
            if (rel.endsWith(".zip", true)) {
                val parsed = modelParser.parseGeometryFile(f)
                parsed.availableGeometries.forEach { gId -> map.putIfAbsent(gId, rel) }
            } else if (f.exists() && f.length() < 6L * 1024 * 1024) {
                runCatching {
                    val obj = json.parseToJsonElement(stripComments(f.readText())).jsonObject
                    obj["minecraft:geometry"]?.jsonArray?.forEach { g ->
                        g.jsonObject["description"]?.jsonObject?.get("identifier")?.jsonPrimitive?.content?.let {
                            map.putIfAbsent(it, rel)
                        }
                    }
                    obj.keys.filter { it.startsWith("geometry.") }.forEach { map.putIfAbsent(it, rel) }
                }
            }
        }
        return map
    }

    private fun resolveGeoId(geoId: String, map: Map<String, String>): String? {
        map[geoId]?.let { return it }
        val base = geoId.substringBefore(':')
        return map.entries.firstOrNull { (k, _) ->
            k.equals(geoId, true) || k.substringBefore(':').equals(base, true)
        }?.value
    }

    private fun resolveTexPath(project: AddonProject, texRef: String, pngPaths: List<String>): String? {
        val clean = texRef.removePrefix("./").removeSuffix(".png").removeSuffix(".tga")
        val direct = "${project.rpDirName}/$clean.png"
        pngPaths.firstOrNull { it.equals(direct, true) }?.let { return it }
        val stem = clean.substringAfterLast('/')
        return pngPaths.firstOrNull {
            it.substringAfterLast('/').removeSuffix(".png").removeSuffix(".tga").equals(stem, true)
        } ?: pngPaths.firstOrNull { it.contains(clean, true) }
    }

    private fun parseRenderControllers(project: AddonProject, allPaths: List<String>): Map<String, RenderControllerSpec> {
        val out = LinkedHashMap<String, RenderControllerSpec>()
        allPaths.filter { it.contains("/render_controllers/", true) && it.endsWith(".json", true) }.forEach { rel ->
            runCatching {
                val root = json.parseToJsonElement(stripComments(workspaceManager.resolveSafe(project, rel).readText())).jsonObject
                root["render_controllers"]?.jsonObject?.forEach { (id, el) ->
                    val body = el.jsonObject
                    val arraysObj = body["arrays"]?.jsonObject
                    val arrGeos = LinkedHashMap<String, List<String>>()
                    arraysObj?.get("geometries")?.jsonObject?.forEach { (k, v) ->
                        arrGeos[k] = v.jsonArray.mapNotNull { (it as? JsonPrimitive)?.content }
                    }
                    val arrTexs = LinkedHashMap<String, List<String>>()
                    arraysObj?.get("textures")?.jsonObject?.forEach { (k, v) ->
                        arrTexs[k] = v.jsonArray.mapNotNull { (it as? JsonPrimitive)?.content }
                    }
                    val matMap = LinkedHashMap<String, String>()
                    body["materials"]?.jsonArray?.forEach { item ->
                        (item as? JsonObject)?.forEach { (p, m) ->
                            (m as? JsonPrimitive)?.content?.let { matMap[p] = it }
                        }
                    }
                    val partVis = LinkedHashMap<String, String>()
                    body["part_visibility"]?.jsonArray?.forEach { item ->
                        (item as? JsonObject)?.forEach { (p, expr) ->
                            (expr as? JsonPrimitive)?.content?.let { partVis[p] = it }
                        }
                    }
                    out[id] = RenderControllerSpec(
                        id = id,
                        filePath = rel,
                        geometryExpr = (body["geometry"] as? JsonPrimitive)?.content,
                        textureExprs = body["textures"]?.jsonArray?.mapNotNull { (it as? JsonPrimitive)?.content } ?: emptyList(),
                        materialExprs = matMap,
                        partVisibility = partVis,
                        arrayGeometries = arrGeos,
                        arrayTextures = arrTexs
                    )
                }
            }
        }
        return out
    }

    private fun parseAnimControllers(project: AddonProject, allPaths: List<String>): Map<String, AnimControllerSpec> {
        val out = LinkedHashMap<String, AnimControllerSpec>()
        allPaths.filter { it.contains("/animation_controllers/", true) && it.endsWith(".json", true) }.forEach { rel ->
            runCatching {
                val root = json.parseToJsonElement(stripComments(workspaceManager.resolveSafe(project, rel).readText())).jsonObject
                root["animation_controllers"]?.jsonObject?.forEach { (id, el) ->
                    val body = el.jsonObject
                    val initState = (body["initial_state"] as? JsonPrimitive)?.content ?: "default"
                    val statesOut = LinkedHashMap<String, AnimControllerStateSpec>()
                    body["states"]?.jsonObject?.forEach { (sName, sEl) ->
                        val sObj = sEl.jsonObject
                        val anims = sObj["animations"]?.jsonArray?.mapNotNull { aEl ->
                            when (aEl) {
                                is JsonPrimitive -> aEl.content to null
                                is JsonObject -> {
                                    val k = aEl.keys.firstOrNull() ?: return@mapNotNull null
                                    k to (aEl[k] as? JsonPrimitive)?.content
                                }
                                else -> null
                            }
                        } ?: emptyList()
                        val trans = sObj["transitions"]?.jsonArray?.mapNotNull { tEl ->
                            (tEl as? JsonObject)?.entries?.firstOrNull()?.let { (k, v) ->
                                k to ((v as? JsonPrimitive)?.content ?: "1.0")
                            }
                        } ?: emptyList()
                        statesOut[sName] = AnimControllerStateSpec(sName, anims, trans)
                    }
                    out[id] = AnimControllerSpec(id, rel, initState, statesOut)
                }
            }
        }
        return out
    }

    private fun indexAnimations(project: AddonProject, allPaths: List<String>): Map<String, Pair<String, ModelAnimation>> {
        val out = LinkedHashMap<String, Pair<String, ModelAnimation>>()
        val bpPrefix = "${project.bpDirName.trimEnd('/')}/"
        allPaths.filter { rel ->
            !rel.startsWith(bpPrefix, ignoreCase = true) &&
                (rel.endsWith(".animation.json", true) || rel.contains("/animations/", true)) &&
                rel.endsWith(".json", true)
        }.forEach { rel ->
            val file = workspaceManager.resolveSafe(project, rel)
            val parsed = modelParser.parseAnimationsFile(file, sourceFile = rel)
            parsed.forEach { anim -> out[anim.name] = rel to anim }
        }
        return out
    }

    private fun parseMaterialFlags(project: AddonProject, allPaths: List<String>): Map<String, MaterialFlagsSpec> {
        val out = LinkedHashMap<String, MaterialFlagsSpec>()
        allPaths.filter { it.endsWith(".material", true) }.forEach { rel ->
            runCatching {
                val text = workspaceManager.resolveSafe(project, rel).readText()
                val obj = json.parseToJsonElement(stripComments(text)).jsonObject
                val mats = obj["materials"]?.jsonObject ?: obj
                mats.forEach { (rawName, el) ->
                    val name = rawName.substringBefore(':')
                    val mObj = el as? JsonObject ?: return@forEach
                    val states = mObj["+states"]?.jsonArray?.mapNotNull { (it as? JsonPrimitive)?.content } ?: emptyList()
                    val defines = mObj["+defines"]?.jsonArray?.mapNotNull { (it as? JsonPrimitive)?.content } ?: emptyList()
                    out[name] = MaterialFlagsSpec(
                        name = name,
                        doubleSided = "DisableCulling" in states || name.contains("nocull", true),
                        alphaCutout = "ALPHA_TEST" in defines || name.contains("alphatest", true),
                        additive = "Blending" in states || name.contains("additive", true)
                    )
                }
            }
        }
        return out
    }

    private data class BpEntityMeta(
        val filePath: String,
        val scale: Float,
        val collisionWidth: Float?,
        val collisionHeight: Float?
    )

    private fun parseBpEntities(project: AddonProject, allPaths: List<String>): Map<String, BpEntityMeta> {
        val out = LinkedHashMap<String, BpEntityMeta>()
        allPaths.filter {
            it.contains("${project.bpDirName}/entities/", ignoreCase = true) && it.endsWith(".json", true)
        }.forEach { rel ->
            runCatching {
                val root = json.parseToJsonElement(stripComments(workspaceManager.resolveSafe(project, rel).readText())).jsonObject
                val ent = root["minecraft:entity"]?.jsonObject ?: return@runCatching
                val id = ent["description"]?.jsonObject?.get("identifier")?.jsonPrimitive?.content ?: return@runCatching
                val comps = ent["components"]?.jsonObject
                val scale = comps?.get("minecraft:scale")?.jsonObject?.get("value")?.jsonPrimitive?.floatOrNull ?: 1f
                val col = comps?.get("minecraft:collision_box")?.jsonObject
                val cw = col?.get("width")?.jsonPrimitive?.floatOrNull
                val ch = col?.get("height")?.jsonPrimitive?.floatOrNull
                out[id] = BpEntityMeta(rel, scale, cw, ch)
            }
        }
        return out
    }

    private fun collectVarsFromText(expr: String, dest: MutableSet<String>) {
        Regex("(?:variable|v|query|q)\\.[A-Za-z_][A-Za-z0-9_]*", RegexOption.IGNORE_CASE).findAll(expr).forEach { m ->
            val raw = m.value.lowercase()
            if (raw !in BUILTIN_AUTO_TIME_QUERIES) {
                dest += raw
            }
        }
    }

    private fun stripComments(raw: String): String {
        val sb = StringBuilder(raw.length)
        var inStr = false
        var esc = false
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (inStr) {
                sb.append(c)
                if (esc) esc = false
                else if (c == '\\') esc = true
                else if (c == '"') inStr = false
                i++
            } else if (c == '"') {
                inStr = true; sb.append(c); i++
            } else if (c == '/' && i + 1 < raw.length && raw[i + 1] == '/') {
                while (i < raw.length && raw[i] != '\n') i++
            } else if (c == '/' && i + 1 < raw.length && raw[i + 1] == '*') {
                i += 2
                while (i + 1 < raw.length && !(raw[i] == '*' && raw[i + 1] == '/')) i++
                i += 2
            } else {
                sb.append(c); i++
            }
        }
        return sb.toString()
    }

    companion object {
        private val BUILTIN_AUTO_TIME_QUERIES = setOf("query.anim_time", "q.anim_time", "query.life_time", "q.life_time")
    }
}
