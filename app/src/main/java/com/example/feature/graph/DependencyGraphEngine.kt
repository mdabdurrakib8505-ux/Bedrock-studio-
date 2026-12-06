package com.example.feature.graph

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import com.example.core.model.AddonProject
import com.example.data.workspace.ProjectWorkspaceManager
import kotlinx.coroutines.Dispatchers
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
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

enum class GraphNodeType(val label: String, val colorHex: Long, val cluster: String) {
    BP_MANIFEST("BP Manifest", 0xFF26A69A, "Behavior Pack"),
    RP_MANIFEST("RP Manifest", 0xFF42A5F5, "Resource Pack"),
    BP_ENTITY("BP Entity", 0xFF66BB6A, "Behavior Pack"),
    RP_CLIENT_ENTITY("Client Entity", 0xFF29B6F6, "Resource Pack"),
    GEOMETRY("Geometry", 0xFFAB47BC, "Visual Assets"),
    TEXTURE("Texture", 0xFFFFCA28, "Visual Assets"),
    ANIMATION("Animation", 0xFFEC407A, "Animations & FX"),
    ANIM_CONTROLLER("Anim Controller", 0xFFF06292, "Animations & FX"),
    RENDER_CONTROLLER("Render Controller", 0xFF7E57C2, "Resource Pack"),
    ATTACHABLE("Attachable", 0xFF5C6BC0, "Resource Pack"),
    MATERIAL("Material", 0xFF8D6E63, "Visual Assets"),
    PARTICLE("Particle", 0xFFFF7043, "Animations & FX"),
    SOUND_DEF("Sound Def", 0xFF26C6DA, "Audio & Loot"),
    AUDIO_FILE("Audio", 0xFF00ACC1, "Audio & Loot"),
    LOOT_TABLE("Loot Table", 0xFFD4E157, "Audio & Loot"),
    SPAWN_RULE("Spawn Rule", 0xFF9CCC65, "Behavior Pack"),
    RECIPE("Recipe", 0xFFFFA726, "Behavior Pack"),
    ITEM_BLOCK("Item / Block", 0xFF78909C, "Behavior Pack"),
    SCRIPT_FUNCTION("Script / Fn", 0xFF4DB6AC, "Behavior Pack")
}

data class GraphNode(
    val id: String,
    val label: String,
    val type: GraphNodeType,
    val filePath: String?,
    val bedrockId: String? = null,
    val isMissing: Boolean = false,
    val x: Float = 0f,
    val y: Float = 0f
)

data class GraphEdge(
    val fromId: String,
    val toId: String,
    val relation: String,
    val isBroken: Boolean = false
)

data class DuplicateIdInsight(
    val identifier: String,
    val nodeType: GraphNodeType,
    val filePaths: List<String>
)

data class GraphImpactReport(
    val targetPaths: Set<String>,
    val impactedNodes: List<GraphNode>,
    val brokenEdgesCount: Int
)

data class DependencyGraph(
    val projectId: String,
    val nodes: List<GraphNode>,
    val edges: List<GraphEdge>,
    val brokenEdges: List<GraphEdge>,
    val orphanNodes: List<GraphNode>,
    val duplicateIds: List<DuplicateIdInsight>,
    val cycles: List<List<String>>,
    val stamp: Long
) {
    val nodeById: Map<String, GraphNode> = nodes.associateBy { it.id }
}

@Singleton
class DependencyGraphEngine @Inject constructor(
    private val workspaceManager: ProjectWorkspaceManager,
    private val json: Json
) {
    private data class CachedEntry(val stamp: Long, val graph: DependencyGraph)
    private val cache = ConcurrentHashMap<String, CachedEntry>()

    fun invalidate(projectId: String) {
        cache.remove(projectId)
    }

    suspend fun buildOrGetGraph(project: AddonProject): DependencyGraph = withContext(Dispatchers.IO) {
        val allFiles = workspaceManager.listFiles(project).filter { !it.isDirectory }
        var stamp = 17L
        allFiles.forEach { n ->
            stamp = stamp * 31L + n.relativePath.hashCode()
            stamp = stamp * 31L + n.sizeBytes
            stamp = stamp * 31L + n.lastModified
        }
        cache[project.id]?.let { if (it.stamp == stamp) return@withContext it.graph }

        val built = computeGraph(project, allFiles.map { it.relativePath }, stamp)
        cache[project.id] = CachedEntry(stamp, built)
        built
    }

    private fun computeGraph(project: AddonProject, allPaths: List<String>, stamp: Long): DependencyGraph {
        val nodes = LinkedHashMap<String, GraphNode>()
        val rawEdges = mutableListOf<GraphEdge>()

        val idRegistry = LinkedHashMap<Pair<GraphNodeType, String>, MutableList<String>>()
        val geoIdToNodeId = LinkedHashMap<String, String>()
        val animIdToNodeId = LinkedHashMap<String, String>()
        val acIdToNodeId = LinkedHashMap<String, String>()
        val rcIdToNodeId = LinkedHashMap<String, String>()
        val particleIdToNodeId = LinkedHashMap<String, String>()
        val materialToNodeId = LinkedHashMap<String, String>()
        val bpEntityByIdentifier = LinkedHashMap<String, String>()
        val rpEntityByIdentifier = LinkedHashMap<String, String>()
        val filePathToNodeId = LinkedHashMap<String, String>()

        fun addNode(
            id: String,
            label: String,
            type: GraphNodeType,
            filePath: String?,
            bedrockId: String? = null,
            isMissing: Boolean = false
        ): GraphNode {
            val n = GraphNode(id = id, label = label, type = type, filePath = filePath, bedrockId = bedrockId, isMissing = isMissing)
            nodes[id] = n
            if (filePath != null) filePathToNodeId[filePath] = id
            if (!bedrockId.isNullOrBlank() && !isMissing) {
                idRegistry.getOrPut(type to bedrockId) { mutableListOf() }.add(filePath ?: id)
            }
            return n
        }

        // Pass 1: Register all 19 Bedrock node types
        for (rel in allPaths) {
            val low = rel.lowercase()
            val file = workspaceManager.resolveSafe(project, rel)
            val nodeId = "file:$rel"
            val shortName = rel.substringAfterLast('/')

            when {
                rel == "${project.bpDirName}/manifest.json" || (low.endsWith("/manifest.json") && low.contains(project.bpDirName.lowercase())) -> {
                    addNode(nodeId, "BP manifest.json", GraphNodeType.BP_MANIFEST, rel)
                }
                rel == "${project.rpDirName}/manifest.json" || (low.endsWith("/manifest.json") && low.contains(project.rpDirName.lowercase())) -> {
                    addNode(nodeId, "RP manifest.json", GraphNodeType.RP_MANIFEST, rel)
                }
                low.endsWith(".png") || low.endsWith(".tga") || low.endsWith(".jpg") -> {
                    addNode(nodeId, shortName, GraphNodeType.TEXTURE, rel)
                }
                low.endsWith(".ogg") || low.endsWith(".wav") || low.endsWith(".mp3") -> {
                    addNode(nodeId, shortName, GraphNodeType.AUDIO_FILE, rel)
                }
                low.endsWith(".material") -> {
                    addNode(nodeId, shortName, GraphNodeType.MATERIAL, rel)
                    parseSafeJson(file)?.let { obj ->
                        val mats = obj["materials"]?.jsonObject ?: obj
                        mats.keys.forEach { mk -> materialToNodeId[mk.substringBefore(':')] = nodeId }
                    }
                }
                low.endsWith(".geo.json") || low.endsWith(".bbmodel") || low.endsWith(".geo.zip") || low.contains("/models/") -> {
                    val obj = if (!low.endsWith(".zip")) parseSafeJson(file) else null
                    val ids = mutableListOf<String>()
                    obj?.get("minecraft:geometry")?.jsonArray?.forEach { g ->
                        g.jsonObject["description"]?.jsonObject?.get("identifier")?.jsonPrimitive?.content?.let(ids::add)
                    }
                    obj?.keys?.filter { it.startsWith("geometry.") }?.forEach(ids::add)
                    addNode(nodeId, shortName, GraphNodeType.GEOMETRY, rel, bedrockId = ids.firstOrNull())
                    ids.forEach { gid ->
                        geoIdToNodeId[gid] = nodeId
                        if (gid != ids.firstOrNull()) {
                            idRegistry.getOrPut(GraphNodeType.GEOMETRY to gid) { mutableListOf() }.add(rel)
                        }
                    }
                }
                low.contains("/animation_controllers/") && low.endsWith(".json") -> {
                    val obj = parseSafeJson(file)
                    val acIds = obj?.get("animation_controllers")?.jsonObject?.keys?.toList().orEmpty()
                    addNode(nodeId, shortName, GraphNodeType.ANIM_CONTROLLER, rel, bedrockId = acIds.firstOrNull())
                    acIds.forEach { acId -> acIdToNodeId[acId] = nodeId }
                }
                (low.endsWith(".animation.json") || low.contains("/animations/")) && low.endsWith(".json") -> {
                    val obj = parseSafeJson(file)
                    val animIds = obj?.get("animations")?.jsonObject?.keys?.toList().orEmpty()
                    addNode(nodeId, shortName, GraphNodeType.ANIMATION, rel, bedrockId = animIds.firstOrNull())
                    animIds.forEach { aId -> animIdToNodeId[aId] = nodeId }
                }
                low.contains("/render_controllers/") && low.endsWith(".json") -> {
                    val obj = parseSafeJson(file)
                    val rcIds = obj?.get("render_controllers")?.jsonObject?.keys?.toList().orEmpty()
                    addNode(nodeId, shortName, GraphNodeType.RENDER_CONTROLLER, rel, bedrockId = rcIds.firstOrNull())
                    rcIds.forEach { rcId -> rcIdToNodeId[rcId] = nodeId }
                }
                low.contains("/attachables/") && low.endsWith(".json") -> {
                    val obj = parseSafeJson(file)
                    val attId = obj?.get("minecraft:attachable")?.jsonObject?.get("description")?.jsonObject?.get("identifier")?.jsonPrimitive?.content
                    addNode(nodeId, attId ?: shortName, GraphNodeType.ATTACHABLE, rel, bedrockId = attId)
                }
                low.contains("/particles/") && low.endsWith(".json") -> {
                    val obj = parseSafeJson(file)
                    val pId = obj?.get("particle_effect")?.jsonObject?.get("description")?.jsonObject?.get("identifier")?.jsonPrimitive?.content
                    addNode(nodeId, pId ?: shortName, GraphNodeType.PARTICLE, rel, bedrockId = pId)
                    if (pId != null) particleIdToNodeId[pId] = nodeId
                }
                low.endsWith("sound_definitions.json") || low.contains("/sounds/") && low.endsWith(".json") -> {
                    addNode(nodeId, shortName, GraphNodeType.SOUND_DEF, rel)
                }
                low.contains("/loot_tables/") && low.endsWith(".json") -> {
                    addNode(nodeId, shortName, GraphNodeType.LOOT_TABLE, rel)
                }
                low.contains("/spawn_rules/") && low.endsWith(".json") -> {
                    addNode(nodeId, shortName, GraphNodeType.SPAWN_RULE, rel)
                }
                low.contains("/recipes/") && low.endsWith(".json") -> {
                    addNode(nodeId, shortName, GraphNodeType.RECIPE, rel)
                }
                low.contains("/items/") || low.contains("/blocks/") -> {
                    addNode(nodeId, shortName, GraphNodeType.ITEM_BLOCK, rel)
                }
                low.endsWith(".js") || low.endsWith(".ts") || low.endsWith(".mjs") || low.endsWith(".mcfunction") -> {
                    addNode(nodeId, shortName, GraphNodeType.SCRIPT_FUNCTION, rel)
                }
                low.contains("${project.rpDirName.lowercase()}/entity/") && low.endsWith(".json") -> {
                    val obj = parseSafeJson(file)
                    val cid = obj?.get("minecraft:client_entity")?.jsonObject?.get("description")?.jsonObject?.get("identifier")?.jsonPrimitive?.content
                    addNode(nodeId, cid ?: shortName, GraphNodeType.RP_CLIENT_ENTITY, rel, bedrockId = cid)
                    if (cid != null) rpEntityByIdentifier[cid] = nodeId
                }
                low.contains("${project.bpDirName.lowercase()}/entities/") && low.endsWith(".json") -> {
                    val obj = parseSafeJson(file)
                    val bid = obj?.get("minecraft:entity")?.jsonObject?.get("description")?.jsonObject?.get("identifier")?.jsonPrimitive?.content
                    addNode(nodeId, bid ?: shortName, GraphNodeType.BP_ENTITY, rel, bedrockId = bid)
                    if (bid != null) bpEntityByIdentifier[bid] = nodeId
                }
            }
        }

        fun resolveOrCreateMissing(targetPathCandidates: List<String>): String? =
            targetPathCandidates.firstNotNullOfOrNull { cand ->
                allPaths.firstOrNull { it.equals(cand, ignoreCase = true) }?.let { filePathToNodeId[it] }
            }

        fun addRefEdge(fromId: String, resolvedTargetId: String?, missingId: String, missingLabel: String, missingType: GraphNodeType, relation: String) {
            if (resolvedTargetId != null) {
                rawEdges += GraphEdge(fromId, resolvedTargetId, relation, isBroken = false)
            } else {
                addNode(missingId, "Missing: $missingLabel", missingType, filePath = null, bedrockId = missingLabel, isMissing = true)
                rawEdges += GraphEdge(fromId, missingId, relation, isBroken = true)
            }
        }

        // Link BP Manifest <-> RP Manifest dependencies
        val bpManId = filePathToNodeId["${project.bpDirName}/manifest.json"]
        val rpManId = filePathToNodeId["${project.rpDirName}/manifest.json"]
        if (bpManId != null && rpManId != null) {
            rawEdges += GraphEdge(bpManId, rpManId, "pack_dependency")
        }

        // Link BP Entities <-> RP Client Entities + Loot tables + Spawn rules
        bpEntityByIdentifier.forEach { (id, bpNodeId) ->
            rpEntityByIdentifier[id]?.let { rpNodeId ->
                rawEdges += GraphEdge(bpNodeId, rpNodeId, "bp_rp_entity")
            }
        }

        // Pass 2: Extract Edges cleanly
        nodes.values.toList().filter { !it.isMissing && it.filePath != null }.forEach { node ->
            val rel = node.filePath!!
            val f = workspaceManager.resolveSafe(project, rel)
            val low = rel.lowercase()

            when (node.type) {
                GraphNodeType.RP_CLIENT_ENTITY, GraphNodeType.ATTACHABLE -> {
                    val obj = parseSafeJson(f) ?: return@forEach
                    val block = obj["minecraft:client_entity"]?.jsonObject
                        ?: obj["minecraft:attachable"]?.jsonObject
                        ?: return@forEach
                    val desc = block["description"]?.jsonObject ?: return@forEach

                    desc["geometry"]?.jsonObject?.values?.forEach { gEl ->
                        val gId = (gEl as? JsonPrimitive)?.content ?: return@forEach
                        val target = geoIdToNodeId[gId]
                            ?: geoIdToNodeId.entries.firstOrNull { it.key.substringBefore(':').equals(gId.substringBefore(':'), true) }?.value
                        addRefEdge(node.id, target, "missing:geo:$gId", gId, GraphNodeType.GEOMETRY, "uses_geometry")
                    }

                    desc["textures"]?.jsonObject?.values?.forEach { tEl ->
                        val tRef = (tEl as? JsonPrimitive)?.content ?: return@forEach
                        val clean = tRef.removePrefix("./").removeSuffix(".png").removeSuffix(".tga")
                        val target = resolveOrCreateMissing(
                            listOf("${project.rpDirName}/$clean.png", "${project.rpDirName}/$clean.tga")
                        )
                        addRefEdge(node.id, target, "missing:tex:$clean", clean.substringAfterLast('/'), GraphNodeType.TEXTURE, "uses_texture")
                    }

                    desc["animations"]?.jsonObject?.values?.forEach { aEl ->
                        val aId = (aEl as? JsonPrimitive)?.content ?: return@forEach
                        if (aId.startsWith("controller.")) {
                            addRefEdge(node.id, acIdToNodeId[aId], "missing:ac:$aId", aId, GraphNodeType.ANIM_CONTROLLER, "uses_anim_controller")
                        } else {
                            addRefEdge(node.id, animIdToNodeId[aId], "missing:anim:$aId", aId, GraphNodeType.ANIMATION, "uses_animation")
                        }
                    }

                    desc["render_controllers"]?.jsonArray?.forEach { rcEl ->
                        val rcId = when (rcEl) {
                            is JsonPrimitive -> rcEl.content
                            is JsonObject -> rcEl.keys.firstOrNull()
                            else -> null
                        } ?: return@forEach
                        addRefEdge(node.id, rcIdToNodeId[rcId], "missing:rc:$rcId", rcId, GraphNodeType.RENDER_CONTROLLER, "uses_render_controller")
                    }

                    desc["materials"]?.jsonObject?.values?.forEach { mEl ->
                        val mat = (mEl as? JsonPrimitive)?.content ?: return@forEach
                        materialToNodeId[mat]?.let { rawEdges += GraphEdge(node.id, it, "uses_material") }
                    }

                    desc["particle_effects"]?.jsonObject?.values?.forEach { pEl ->
                        val pId = (pEl as? JsonPrimitive)?.content ?: return@forEach
                        addRefEdge(node.id, particleIdToNodeId[pId], "missing:particle:$pId", pId, GraphNodeType.PARTICLE, "uses_particle")
                    }
                }

                GraphNodeType.BP_ENTITY -> {
                    val raw = runCatching { f.readText() }.getOrElse { "" }
                    Regex("\"table\"\\s*:\\s*\"([^\"]+)\"").findAll(raw).forEach { m ->
                        val tbl = m.groupValues[1].removePrefix("./")
                        val target = resolveOrCreateMissing(listOf("${project.bpDirName}/$tbl"))
                        addRefEdge(node.id, target, "missing:loot:$tbl", tbl.substringAfterLast('/'), GraphNodeType.LOOT_TABLE, "uses_loot_table")
                    }
                }

                GraphNodeType.SPAWN_RULE -> {
                    val obj = parseSafeJson(f)
                    val id = obj?.get("minecraft:spawn_rules")?.jsonObject?.get("description")?.jsonObject?.get("population_control")?.jsonPrimitive?.content
                    val entId = obj?.get("minecraft:spawn_rules")?.jsonObject?.get("description")?.jsonObject?.get("identifier")?.jsonPrimitive?.content
                    if (entId != null) {
                        bpEntityByIdentifier[entId]?.let { rawEdges += GraphEdge(node.id, it, "spawns_entity") }
                    } else {
                        val unused = id
                    }
                }

                GraphNodeType.SOUND_DEF -> {
                    val raw = runCatching { f.readText() }.getOrElse { "" }
                    Regex("\"name\"\\s*:\\s*\"(sounds/[^\"]+)\"").findAll(raw).forEach { m ->
                        val sPath = m.groupValues[1]
                        val target = resolveOrCreateMissing(
                            listOf("${project.rpDirName}/$sPath.ogg", "${project.rpDirName}/$sPath.wav", "${project.rpDirName}/$sPath.fsb")
                        )
                        addRefEdge(node.id, target, "missing:audio:$sPath", sPath.substringAfterLast('/'), GraphNodeType.AUDIO_FILE, "uses_audio")
                    }
                }

                GraphNodeType.SCRIPT_FUNCTION -> {
                    val raw = runCatching { f.readText() }.getOrElse { "" }
                    if (low.endsWith(".mcfunction")) {
                        Regex("function\\s+([a-zA-Z0-9_./-]+)").findAll(raw).forEach { m ->
                            val fnPath = "${project.bpDirName}/functions/${m.groupValues[1]}.mcfunction"
                            filePathToNodeId[fnPath]?.let { rawEdges += GraphEdge(node.id, it, "calls_function") }
                        }
                    } else {
                        Regex("from\\s+['\"]\\.\\/([^'\"]+)['\"]").findAll(raw).forEach { m ->
                            val baseDir = rel.substringBeforeLast('/', "")
                            val imp = "$baseDir/${m.groupValues[1].removeSuffix(".js")}.js"
                            filePathToNodeId[imp]?.let { rawEdges += GraphEdge(node.id, it, "imports_script") }
                        }
                    }
                }

                else -> Unit
            }
        }

        val uniqueEdges = rawEdges.distinctBy { "${it.fromId}->${it.toId}:${it.relation}" }
        val brokenEdges = uniqueEdges.filter { it.isBroken }

        // Orphans: non-manifest asset files with 0 incoming references
        val incomingTargets = uniqueEdges.map { it.toId }.toSet()
        val orphanCandidateTypes = setOf(
            GraphNodeType.GEOMETRY,
            GraphNodeType.TEXTURE,
            GraphNodeType.ANIMATION,
            GraphNodeType.ANIM_CONTROLLER,
            GraphNodeType.RENDER_CONTROLLER,
            GraphNodeType.PARTICLE,
            GraphNodeType.LOOT_TABLE,
            GraphNodeType.AUDIO_FILE
        )
        val orphans = nodes.values.filter { !it.isMissing && it.type in orphanCandidateTypes && it.id !in incomingTargets }

        // Duplicates: same bedrockId declared across 2+ files
        val duplicates = idRegistry.entries
            .filter { (_, paths) -> paths.distinct().size > 1 }
            .map { (key, paths) -> DuplicateIdInsight(key.second, key.first, paths.distinct()) }

        // Cycles detection (DFS)
        val cycles = detectCycles(nodes.keys.toList(), uniqueEdges)

        // Deterministic Cluster + Force-refinement Layout
        val laidOut = computeClusteredLayout(nodes.values.toList(), uniqueEdges)

        return DependencyGraph(
            projectId = project.id,
            nodes = laidOut,
            edges = uniqueEdges,
            brokenEdges = brokenEdges,
            orphanNodes = orphans,
            duplicateIds = duplicates,
            cycles = cycles,
            stamp = stamp
        )
    }

    private fun computeClusteredLayout(nodes: List<GraphNode>, edges: List<GraphEdge>): List<GraphNode> {
        if (nodes.isEmpty()) return emptyList()
        val clusterCenters = mapOf(
            "Behavior Pack" to (-340f to -220f),
            "Resource Pack" to (340f to -220f),
            "Visual Assets" to (380f to 240f),
            "Animations & FX" to (-320f to 260f),
            "Audio & Loot" to (0f to 360f),
            "Missing" to (0f to -380f)
        )
        val groups = nodes.groupBy { if (it.isMissing) "Missing" else it.type.cluster }
        val positions = HashMap<String, FloatArray>(nodes.size)

        groups.forEach { (clusterName, list) ->
            val (cx, cy) = clusterCenters[clusterName] ?: (0f to 0f)
            val radius = (85f + sqrt(list.size.toFloat()) * 42f).coerceAtMost(320f)
            list.forEachIndexed { idx, node ->
                val angle = (idx.toFloat() / max(1, list.size)) * 2f * PI.toFloat()
                val ring = if (list.size > 16 && idx % 2 == 1) radius * 0.58f else radius
                positions[node.id] = floatArrayOf(cx + cos(angle) * ring, cy + sin(angle) * ring)
            }
        }

        // Light spring relaxation over connected nodes (capped at 12 iterations for speed)
        val edgePairs = edges.filter { it.fromId != it.toId }
        repeat(10) {
            for (e in edgePairs) {
                val pA = positions[e.fromId] ?: continue
                val pB = positions[e.toId] ?: continue
                val dx = pB[0] - pA[0]
                val dy = pB[1] - pA[1]
                val dist = sqrt(dx * dx + dy * dy).coerceAtLeast(1f)
                val ideal = 160f
                val pull = ((dist - ideal) * 0.04f) / dist
                pA[0] += dx * pull
                pA[1] += dy * pull
                pB[0] -= dx * pull
                pB[1] -= dy * pull
            }
        }

        return nodes.map { n ->
            val p = positions[n.id] ?: floatArrayOf(0f, 0f)
            n.copy(x = p[0], y = p[1])
        }
    }

    private fun detectCycles(nodeIds: List<String>, edges: List<GraphEdge>): List<List<String>> {
        val adj = edges.groupBy({ it.fromId }, { it.toId })
        val state = HashMap<String, Int>() // 0=unvisited, 1=visiting, 2=done
        val stack = ArrayList<String>()
        val found = mutableListOf<List<String>>()

        fun dfs(u: String) {
            if (found.size >= 8) return
            state[u] = 1
            stack += u
            for (v in adj[u].orEmpty()) {
                when (state[v] ?: 0) {
                    1 -> {
                        val idx = stack.indexOf(v)
                        if (idx >= 0) found += stack.subList(idx, stack.size) + v
                    }
                    0 -> dfs(v)
                }
            }
            stack.removeAt(stack.lastIndex)
            state[u] = 2
        }

        for (id in nodeIds) {
            if ((state[id] ?: 0) == 0) dfs(id)
        }
        return found
    }

    fun analyzeDeleteImpact(graph: DependencyGraph, targetFilePaths: Set<String>): GraphImpactReport {
        val targetNodeIds = graph.nodes
            .filter { it.filePath != null && it.filePath in targetFilePaths }
            .map { it.id }
            .toSet()
        val broken = graph.edges.filter { it.toId in targetNodeIds && it.fromId !in targetNodeIds }
        val impacted = broken.mapNotNull { graph.nodeById[it.fromId] }.distinctBy { it.id }
        return GraphImpactReport(targetFilePaths, impacted, broken.size)
    }

    fun buildCompactAiSummary(graph: DependencyGraph): String {
        val counts = graph.nodes.filter { !it.isMissing }.groupingBy { it.type.label }.eachCount()
        return buildString {
            append("DEPENDENCY GRAPH (${graph.nodes.size} nodes, ${graph.edges.size} edges): ")
            append(counts.entries.joinToString(", ") { "${it.key}=${it.value}" })
            if (graph.brokenEdges.isNotEmpty()) {
                append("\nBROKEN REFS (${graph.brokenEdges.size}): ")
                append(graph.brokenEdges.take(8).joinToString("; ") { e ->
                    val from = graph.nodeById[e.fromId]?.label ?: e.fromId
                    val to = graph.nodeById[e.toId]?.label ?: e.toId
                    "$from -[${e.relation}]-> $to"
                })
            }
            if (graph.orphanNodes.isNotEmpty()) {
                append("\nORPHAN ASSETS (${graph.orphanNodes.size}): ")
                append(graph.orphanNodes.take(8).joinToString(", ") { it.label })
            }
            if (graph.duplicateIds.isNotEmpty()) {
                append("\nDUPLICATE IDS (${graph.duplicateIds.size}): ")
                append(graph.duplicateIds.take(5).joinToString(", ") { it.identifier })
            }
        }
    }

    fun exportJson(graph: DependencyGraph): String {
        val obj = buildJsonObject {
            put("projectId", JsonPrimitive(graph.projectId))
            put("nodes", buildJsonArray {
                graph.nodes.forEach { n ->
                    add(buildJsonObject {
                        put("id", JsonPrimitive(n.id))
                        put("label", JsonPrimitive(n.label))
                        put("type", JsonPrimitive(n.type.name))
                        n.filePath?.let { put("filePath", JsonPrimitive(it)) }
                        put("isMissing", JsonPrimitive(n.isMissing))
                    })
                }
            })
            put("edges", buildJsonArray {
                graph.edges.forEach { e ->
                    add(buildJsonObject {
                        put("from", JsonPrimitive(e.fromId))
                        put("to", JsonPrimitive(e.toId))
                        put("relation", JsonPrimitive(e.relation))
                        put("isBroken", JsonPrimitive(e.isBroken))
                    })
                }
            })
        }
        return Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), obj)
    }

    fun exportMermaid(graph: DependencyGraph): String = buildString {
        appendLine("flowchart LR")
        val safeIds = HashMap<String, String>()
        graph.nodes.forEachIndexed { idx, n -> safeIds[n.id] = "N$idx" }
        graph.nodes.forEach { n ->
            val sid = safeIds[n.id]!!
            val cleanLabel = n.label.replace("\"", "'")
            appendLine("  $sid[\"$cleanLabel (${n.type.label})\"]")
        }
        graph.edges.forEach { e ->
            val a = safeIds[e.fromId] ?: return@forEach
            val b = safeIds[e.toId] ?: return@forEach
            val arrow = if (e.isBroken) "-. ${e.relation} (BROKEN) .->" else "-- ${e.relation} -->"
            appendLine("  $a $arrow $b")
        }
    }

    fun exportSvg(graph: DependencyGraph): String {
        if (graph.nodes.isEmpty()) return "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"800\" height=\"600\"></svg>"
        val minX = graph.nodes.minOf { it.x } - 120f
        val minY = graph.nodes.minOf { it.y } - 80f
        val maxX = graph.nodes.maxOf { it.x } + 120f
        val maxY = graph.nodes.maxOf { it.y } + 80f
        val w = max(400f, maxX - minX)
        val h = max(400f, maxY - minY)

        return buildString {
            appendLine("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"$minX $minY $w $h\">")
            appendLine("<rect x=\"$minX\" y=\"$minY\" width=\"$w\" height=\"$h\" fill=\"#0E1419\"/>")
            graph.edges.forEach { e ->
                val a = graph.nodeById[e.fromId] ?: return@forEach
                val b = graph.nodeById[e.toId] ?: return@forEach
                val col = if (e.isBroken) "#FF5C77" else "#607D8B"
                val dash = if (e.isBroken) " stroke-dasharray=\"6,4\"" else ""
                appendLine("<line x1=\"${a.x}\" y1=\"${a.y}\" x2=\"${b.x}\" y2=\"${b.y}\" stroke=\"$col\" stroke-width=\"1.5\"$dash/>")
            }
            graph.nodes.forEach { n ->
                val hex = if (n.isMissing) "#FF5C77" else String.format("#%06X", (n.type.colorHex and 0xFFFFFF))
                appendLine("<circle cx=\"${n.x}\" cy=\"${n.y}\" r=\"12\" fill=\"$hex\"/>")
                val clean = n.label.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                appendLine("<text x=\"${n.x + 15}\" y=\"${n.y + 4}\" fill=\"#E0F2F1\" font-size=\"11\" font-family=\"sans-serif\">$clean</text>")
            }
            appendLine("</svg>")
        }
    }

    fun renderPngBitmap(graph: DependencyGraph, width: Int = 1400, height: Int = 1000): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(bmp)
        canvas.drawColor(AndroidColor.rgb(14, 20, 25))
        if (graph.nodes.isEmpty()) return bmp

        val minX = graph.nodes.minOf { it.x } - 100f
        val maxX = graph.nodes.maxOf { it.x } + 100f
        val minY = graph.nodes.minOf { it.y } - 100f
        val maxY = graph.nodes.maxOf { it.y } + 100f
        val scale = min(width / max(1f, maxX - minX), height / max(1f, maxY - minY)) * 0.9f
        val cx = (minX + maxX) * 0.5f
        val cy = (minY + maxY) * 0.5f

        fun sx(wx: Float) = width * 0.5f + (wx - cx) * scale
        fun sy(wy: Float) = height * 0.5f + (wy - cy) * scale

        val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 2f }
        graph.edges.forEach { e ->
            val a = graph.nodeById[e.fromId] ?: return@forEach
            val b = graph.nodeById[e.toId] ?: return@forEach
            edgePaint.color = if (e.isBroken) AndroidColor.rgb(255, 92, 119) else AndroidColor.argb(140, 120, 150, 165)
            canvas.drawLine(sx(a.x), sy(a.y), sx(b.x), sy(b.y), edgePaint)
        }

        val nodePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.WHITE
            textSize = 20f
        }
        graph.nodes.forEach { n ->
            nodePaint.color = if (n.isMissing) AndroidColor.rgb(255, 92, 119) else n.type.colorHex.toInt()
            val px = sx(n.x)
            val py = sy(n.y)
            canvas.drawCircle(px, py, 14f, nodePaint)
            canvas.drawText(n.label, px + 18f, py + 7f, textPaint)
        }
        return bmp
    }

    private fun parseSafeJson(file: File): JsonObject? {
        if (!file.exists() || file.length() > 3L * 1024 * 1024) return null
        return runCatching {
            json.parseToJsonElement(stripComments(file.readText())).jsonObject
        }.getOrNull()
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
}
