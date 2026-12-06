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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

enum class AnimationSourceCategory {
    ENTITY_LINKED,
    RP_BONE_MATCH,
    BP_SERVER_SIDE
}

data class ScopedModelAnimation(
    val animation: ModelAnimation,
    val filePath: String,
    val category: AnimationSourceCategory,
    val badgeLabel: String,
    val shortKey: String? = null,
    val linkedEntityId: String? = null,
    val controllerNames: List<String> = emptyList(),
    val matchedBoneCount: Int = 0,
    val totalModelBones: Int = 0,
    val unmatchedAnimBones: List<String> = emptyList()
) {
    val stableKey: String get() = "$filePath::${animation.name}"
}

data class LinkedAnimControllerGroup(
    val controller: AnimControllerSpec,
    val animShortKeyToId: Map<String, String>
)

data class ScopedAnimationCatalog(
    val projectId: String,
    val geometryId: String?,
    val hasEntityLinks: Boolean,
    val playableAnimations: List<ScopedModelAnimation>,
    val extraRpBoneMatches: List<ScopedModelAnimation>,
    val bpServerSideAnimations: List<ScopedModelAnimation>,
    val linkedControllers: List<LinkedAnimControllerGroup>,
    val entityIdsForGeometry: List<String>,
    val diagnosticMessages: List<String> = emptyList()
)

private data class EntityAnimLinkInfo(
    val entityId: String,
    val animShortKey: String,
    val controllerIds: List<String>
)

private data class ProjectAnimationIndex(
    val projectId: String,
    val rpDirName: String,
    val bpDirName: String,
    val rpAnimations: List<Pair<String, ModelAnimation>>,
    val rpById: Map<String, List<Pair<String, ModelAnimation>>>,
    val bpAnimations: List<Pair<String, ModelAnimation>>,
    val animControllers: Map<String, AnimControllerSpec>,
    val entityLinksByGeoId: Map<String, List<EntityGeometryAnimBundle>>
)

private data class EntityGeometryAnimBundle(
    val entityId: String,
    val shortKeyToAnimId: Map<String, String>,
    val shortKeyToControllerId: Map<String, String>,
    val controllerIds: List<String>
)

@Singleton
class AnimationRepository @Inject constructor(
    private val workspaceManager: ProjectWorkspaceManager,
    private val modelParser: BedrockModelParser,
    private val json: Json
) {
    private val projectCache = ConcurrentHashMap<String, ProjectAnimationIndex>()

    init {
        workspaceManager.onProjectFilesChanged = { projId ->
            invalidate(projId)
        }
    }

    fun invalidate(projectId: String) {
        projectCache.remove(projectId)
    }

    fun clearAll() {
        projectCache.clear()
    }

    suspend fun getAnimationsForModel(
        project: AddonProject,
        geometryId: String?,
        modelBoneNames: Set<String>
    ): ScopedAnimationCatalog = withContext(Dispatchers.IO) {
        val index = projectCache[project.id] ?: buildProjectIndex(project).also {
            projectCache[project.id] = it
        }

        val lowerModelBones = modelBoneNames.map { it.lowercase() }.toSet()
        val totalModelBones = modelBoneNames.size
        val normalizedGeoBase = geometryId?.substringBefore(':')?.lowercase()

        // Match client entity / attachable bundles bound to this geometryId in the SAME project
        val matchingBundles = if (!geometryId.isNullOrBlank()) {
            index.entityLinksByGeoId.entries
                .filter { (gId, _) ->
                    gId.equals(geometryId, ignoreCase = true) ||
                        (!normalizedGeoBase.isNullOrBlank() && gId.substringBefore(':').equals(normalizedGeoBase, ignoreCase = true))
                }
                .flatMap { it.value }
        } else emptyList()

        val diag = mutableListOf<String>()
        val linkedSeen = HashSet<String>()
        val entityLinked = ArrayList<ScopedModelAnimation>()
        val linkedControllers = ArrayList<LinkedAnimControllerGroup>()
        val controllerSeen = HashSet<String>()

        for (bundle in matchingBundles) {
            val animToControllers = LinkedHashMap<String, MutableList<String>>()
            bundle.shortKeyToControllerId.forEach { (shortKey, acId) ->
                val spec = index.animControllers[acId] ?: return@forEach
                if (controllerSeen.add(acId)) {
                    linkedControllers += LinkedAnimControllerGroup(spec, bundle.shortKeyToAnimId)
                }
                spec.states.values.forEach { st ->
                    st.animations.forEach { (animAlias, _) ->
                        val targetId = bundle.shortKeyToAnimId[animAlias] ?: animAlias
                        animToControllers.getOrPut(targetId) { mutableListOf() }.add(spec.id.substringAfterLast('.'))
                    }
                }
            }

            bundle.shortKeyToAnimId.forEach { (shortKey, animId) ->
                val matches = index.rpById[animId]
                    ?: index.rpById.entries.firstOrNull { (k, _) -> k.equals(animId, ignoreCase = true) }?.value
                if (matches.isNullOrEmpty()) {
                    diag += "Entity '${bundle.entityId}' references missing animation '$animId' (alias '$shortKey')."
                } else {
                    matches.forEach { (filePath, anim) ->
                        val key = "$filePath::${anim.name}"
                        if (linkedSeen.add(key)) {
                            val (matched, unmatched) = scoreBones(anim, lowerModelBones)
                            val acNames = animToControllers[anim.name].orEmpty().distinct()
                            val badge = if (acNames.isNotEmpty()) {
                                "Entity (${bundle.entityId.substringAfter(':')}) • AC: ${acNames.joinToString()}"
                            } else {
                                "Entity link (${bundle.entityId.substringAfter(':')})"
                            }
                            entityLinked += ScopedModelAnimation(
                                animation = anim,
                                filePath = filePath,
                                category = AnimationSourceCategory.ENTITY_LINKED,
                                badgeLabel = badge,
                                shortKey = shortKey,
                                linkedEntityId = bundle.entityId,
                                controllerNames = acNames,
                                matchedBoneCount = matched,
                                totalModelBones = totalModelBones,
                                unmatchedAnimBones = unmatched
                            )
                        }
                    }
                }
            }
        }

        // RP bone-matching animations from the SAME project
        val rpMatches = ArrayList<ScopedModelAnimation>()
        for ((filePath, anim) in index.rpAnimations) {
            val key = "$filePath::${anim.name}"
            if (key in linkedSeen) continue
            val (matched, unmatched) = scoreBones(anim, lowerModelBones)
            if (matched > 0) {
                rpMatches += ScopedModelAnimation(
                    animation = anim,
                    filePath = filePath,
                    category = AnimationSourceCategory.RP_BONE_MATCH,
                    badgeLabel = "Not linked (matches $matched of $totalModelBones bones)",
                    matchedBoneCount = matched,
                    totalModelBones = totalModelBones,
                    unmatchedAnimBones = unmatched
                )
            }
        }
        rpMatches.sortByDescending { it.matchedBoneCount }

        val bpList = index.bpAnimations.map { (filePath, anim) ->
            ScopedModelAnimation(
                animation = anim,
                filePath = filePath,
                category = AnimationSourceCategory.BP_SERVER_SIDE,
                badgeLabel = "Behavior pack (server side)",
                matchedBoneCount = 0,
                totalModelBones = totalModelBones
            )
        }

        val hasLinks = entityLinked.isNotEmpty()
        val playable = if (hasLinks) entityLinked else rpMatches
        val extraMatches = if (hasLinks) rpMatches else emptyList()

        // Summarize unmatched bone warnings for active geometry
        playable.forEach { item ->
            if (totalModelBones > 0 && item.unmatchedAnimBones.isNotEmpty() && item.matchedBoneCount == 0) {
                diag += "${item.animation.name}: none of its animated bones (${item.unmatchedAnimBones.take(4).joinToString()}) match this model."
            }
        }

        ScopedAnimationCatalog(
            projectId = project.id,
            geometryId = geometryId,
            hasEntityLinks = hasLinks,
            playableAnimations = playable,
            extraRpBoneMatches = extraMatches,
            bpServerSideAnimations = bpList,
            linkedControllers = linkedControllers,
            entityIdsForGeometry = matchingBundles.map { it.entityId }.distinct(),
            diagnosticMessages = diag.distinct()
        )
    }

    private fun scoreBones(anim: ModelAnimation, lowerModelBones: Set<String>): Pair<Int, List<String>> {
        if (lowerModelBones.isEmpty() || anim.bones.isEmpty()) return 0 to anim.bones.keys.toList()
        var matched = 0
        val unmatched = mutableListOf<String>()
        for (boneKey in anim.bones.keys) {
            if (boneKey.lowercase() in lowerModelBones) matched++ else unmatched += boneKey
        }
        return matched to unmatched
    }

    private suspend fun buildProjectIndex(project: AddonProject): ProjectAnimationIndex {
        val allPaths = workspaceManager.listFiles(project).filter { !it.isDirectory }.map { it.relativePath }
        val rpPrefix = "${project.rpDirName.trimEnd('/')}/"
        val bpPrefix = "${project.bpDirName.trimEnd('/')}/"

        val rpAnims = ArrayList<Pair<String, ModelAnimation>>()
        val bpAnims = ArrayList<Pair<String, ModelAnimation>>()
        val rpById = LinkedHashMap<String, MutableList<Pair<String, ModelAnimation>>>()

        allPaths.filter { p ->
            p.endsWith(".animation.json", true) || p.contains("/animations/", true)
        }.forEach { rel ->
            if (!rel.endsWith(".json", true)) return@forEach
            val file = workspaceManager.resolveSafe(project, rel)
            val parsed = modelParser.parseAnimationsFile(file, sourceFile = rel)
            if (parsed.isEmpty()) return@forEach

            val isBp = rel.startsWith(bpPrefix, ignoreCase = true)
            if (isBp) {
                parsed.forEach { anim -> bpAnims += rel to anim }
            } else {
                // Only RP (or explicit root-level RP files if rpDirName == "") belong in RP index
                val inRp = rel.startsWith(rpPrefix, ignoreCase = true) || project.rpDirName.isBlank()
                if (inRp) {
                    parsed.forEach { anim ->
                        val pair = rel to anim
                        rpAnims += pair
                        rpById.getOrPut(anim.name) { mutableListOf() }.add(pair)
                    }
                }
            }
        }

        // Parse RP animation controllers strictly from this project
        val acMap = LinkedHashMap<String, AnimControllerSpec>()
        allPaths.filter {
            it.startsWith(rpPrefix, ignoreCase = true) &&
                it.contains("/animation_controllers/", ignoreCase = true) &&
                it.endsWith(".json", ignoreCase = true)
        }.forEach { rel ->
            runCatching {
                val raw = stripCommentsAndBom(workspaceManager.resolveSafe(project, rel).readText())
                val root = json.parseToJsonElement(raw).jsonObject
                root["animation_controllers"]?.jsonObject?.forEach { (acId, bodyEl) ->
                    val body = bodyEl.jsonObject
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
                    acMap[acId] = AnimControllerSpec(acId, rel, initState, statesOut)
                }
            }
        }

        // Parse RP client entities & attachables strictly from this project
        val entityBundlesByGeo = LinkedHashMap<String, MutableList<EntityGeometryAnimBundle>>()
        allPaths.filter { rel ->
            rel.startsWith(rpPrefix, ignoreCase = true) &&
                rel.endsWith(".json", ignoreCase = true) &&
                (rel.contains("/entity/", ignoreCase = true) || rel.contains("/attachables/", ignoreCase = true))
        }.forEach { rel ->
            runCatching {
                val raw = stripCommentsAndBom(workspaceManager.resolveSafe(project, rel).readText())
                val root = json.parseToJsonElement(raw).jsonObject
                val section = root["minecraft:client_entity"]?.jsonObject
                    ?: root["minecraft:attachable"]?.jsonObject
                    ?: return@runCatching
                val desc = section["description"]?.jsonObject ?: return@runCatching
                val entityId = (desc["identifier"] as? JsonPrimitive)?.content
                    ?: rel.substringAfterLast('/').removeSuffix(".json")
                val geoIds = desc["geometry"]?.jsonObject?.values
                    ?.mapNotNull { (it as? JsonPrimitive)?.content }
                    ?.distinct()
                    ?: emptyList()
                if (geoIds.isEmpty()) return@runCatching

                val shortToAnim = LinkedHashMap<String, String>()
                val shortToAc = LinkedHashMap<String, String>()
                desc["animations"]?.jsonObject?.forEach { (shortKey, valEl) ->
                    val target = (valEl as? JsonPrimitive)?.content ?: return@forEach
                    if (target.startsWith("controller.", ignoreCase = true)) {
                        shortToAc[shortKey] = target
                    } else {
                        shortToAnim[shortKey] = target
                    }
                }
                val bundle = EntityGeometryAnimBundle(
                    entityId = entityId,
                    shortKeyToAnimId = shortToAnim,
                    shortKeyToControllerId = shortToAc,
                    controllerIds = shortToAc.values.toList()
                )
                geoIds.forEach { gId ->
                    entityBundlesByGeo.getOrPut(gId) { mutableListOf() }.add(bundle)
                }
            }
        }

        return ProjectAnimationIndex(
            projectId = project.id,
            rpDirName = project.rpDirName,
            bpDirName = project.bpDirName,
            rpAnimations = rpAnims,
            rpById = rpById,
            bpAnimations = bpAnims,
            animControllers = acMap,
            entityLinksByGeoId = entityBundlesByGeo
        )
    }

    private fun stripCommentsAndBom(raw: String): String {
        val clean = raw.trimStart('\uFEFF')
        val sb = StringBuilder(clean.length)
        var inStr = false
        var esc = false
        var i = 0
        while (i < clean.length) {
            val c = clean[i]
            if (inStr) {
                sb.append(c)
                if (esc) esc = false
                else if (c == '\\') esc = true
                else if (c == '"') inStr = false
                i++
            } else if (c == '"') {
                inStr = true; sb.append(c); i++
            } else if (c == '/' && i + 1 < clean.length && clean[i + 1] == '/') {
                while (i < clean.length && clean[i] != '\n') i++
            } else if (c == '/' && i + 1 < clean.length && clean[i + 1] == '*') {
                i += 2
                while (i + 1 < clean.length && !(clean[i] == '*' && clean[i + 1] == '/')) i++
                i += 2
            } else {
                sb.append(c); i++
            }
        }
        return sb.toString()
    }
}
