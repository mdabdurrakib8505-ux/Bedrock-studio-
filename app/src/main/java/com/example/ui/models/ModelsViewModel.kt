package com.example.ui.models

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.model.AddonProject
import com.example.core.model.ModelAnimation
import com.example.core.model.ModelGeometry
import com.example.data.workspace.ProjectTemplates
import com.example.data.workspace.ProjectWorkspaceManager
import com.example.feature.graph.DependencyGraph
import com.example.feature.graph.DependencyGraphEngine
import com.example.feature.viewer.AnimatedGifEncoder
import com.example.feature.viewer.BakedModelMesh
import com.example.feature.viewer.BedrockModelParser
import com.example.feature.viewer.DecodedTexturePayload
import com.example.feature.viewer.EntityMissingLink
import com.example.feature.viewer.EntityPreviewCatalog
import com.example.feature.viewer.EntityPreviewEngine
import com.example.feature.viewer.ViewerBackgroundPreset
import com.example.feature.viewer.ViewerDisplayMode
import com.example.feature.viewer.ViewerStatsSnapshot
import com.example.ui.MolangFinderRequest
import com.example.ui.StudioSharedState
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.FileInputStream
import javax.inject.Inject
import kotlin.math.max

enum class ModelsSubMode(val label: String) {
    VIEWER("Viewer"),
    ENTITY("Entity"),
    MOLANG("Molang"),
    GRAPH("Graph")
}

data class ResolvedEntityTexture(
    val layerName: String,
    val relativePath: String,
    val sourceLabel: String = "client_entity"
)

data class ModelFileSummary(
    val relativePath: String,
    val folderLabel: String,
    val cubeCount: Int = 0,
    val polyCount: Int = 0,
    val locatorCount: Int = 0,
    val isEmptyGeometry: Boolean = false
)

enum class TextureProvenance(val label: String) {
    NONE("No texture matched"),
    MANUAL("Manual pick"),
    CLIENT_ENTITY("client_entity"),
    RENDER_CONTROLLER("render_controller"),
    STEM("Filename match")
}

data class ModelsUiState(
    val subMode: ModelsSubMode = ModelsSubMode.VIEWER,
    val activeProject: AddonProject? = null,
    val modelFiles: List<String> = emptyList(),
    val modelSummaries: Map<String, ModelFileSummary> = emptyMap(),
    val textureFiles: List<String> = emptyList(),
    val recommendedTextures: List<ResolvedEntityTexture> = emptyList(),
    val animationFiles: List<String> = emptyList(),
    val selectedModelPath: String? = null,
    val selectedTexturePath: String? = null,
    val customTextureUriString: String? = null,
    val selectedTextureDataUrl: String? = null,
    val textureProvenance: TextureProvenance = TextureProvenance.NONE,
    val textureProvenanceDetail: String = "No texture matched",
    val selectedAnimationPath: String? = null,
    val rawAnimationJson: String? = null,
    val rawModelJson: String = ProjectTemplates.sampleEntityGeoJson(),
    val isLoadingModel: Boolean = false,
    val geometry: ModelGeometry? = null,
    val bakedMesh: BakedModelMesh? = null,
    val availableGeometries: List<String> = emptyList(),
    val selectedGeometryId: String? = null,
    val totalCubesInSource: Int = 0,
    val totalPolysInSource: Int = 0,
    val locatorsCount: Int = 0,
    val diagnosticsNote: String = "",
    val recommendSimplified: Boolean = false,
    val simplifiedView: Boolean = false,
    val warnings: List<String> = emptyList(),
    val parseError: String? = null,
    val parseErrorLine: Int = 1,
    val glError: String? = null,
    val selectedBoneIndex: Int = 0,
    val selectedCubeIndex: Int = 0,
    val hiddenBoneIndices: Set<Int> = emptySet(),
    val soloBoneIndex: Int? = null,
    val displayMode: ViewerDisplayMode = ViewerDisplayMode.TEXTURED,
    val backgroundPreset: ViewerBackgroundPreset = ViewerBackgroundPreset.OBSIDIAN,
    val doubleSided: Boolean = true,
    val alphaCutout: Boolean = true,
    val wireframeOverlay: Boolean = false,
    val showGrid: Boolean = true,
    val showSteveRef: Boolean = false,
    val showLocators: Boolean = true,
    val useMipmaps: Boolean = false,
    val showStatsHud: Boolean = true,
    val dismissedLocatorPill: Boolean = false,
    val isFullscreenViewport: Boolean = false,
    val showDiagnosticsSheet: Boolean = false,
    val stats: ViewerStatsSnapshot = ViewerStatsSnapshot(),
    val cameraResetToken: Int = 0,
    val animations: List<ModelAnimation> = emptyList(),
    val activeAnimationIndex: Int = -1, // -1 = None (Bind Pose)
    val animTimeSec: Float = 0f,
    val animSpeed: Float = 1f,
    val animLoop: Boolean = true,
    val isPlaying: Boolean = false,
    val useBlockbenchMode: Boolean = false,
    val hasUnsavedBlockbenchEdits: Boolean = false,
    val pendingMolangRequest: MolangFinderRequest? = null,
    val entityCatalog: EntityPreviewCatalog = EntityPreviewCatalog(),
    val selectedEntityId: String? = null,
    val dependencyGraph: DependencyGraph? = null,
    val isLoadingGraph: Boolean = false,
    val statusMessage: String? = null
)

@HiltViewModel
class ModelsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    val workspaceManager: ProjectWorkspaceManager,
    private val modelParser: BedrockModelParser,
    val entityPreviewEngine: EntityPreviewEngine,
    val dependencyGraphEngine: DependencyGraphEngine,
    private val sharedState: StudioSharedState,
    private val json: Json
) : ViewModel() {

    private val _uiState = MutableStateFlow(ModelsUiState())
    val uiState: StateFlow<ModelsUiState> = _uiState.asStateFlow()

    val sharedMolangVars: MutableMap<String, Float> = java.util.Collections.synchronizedMap(LinkedHashMap())

    private var playbackJob: Job? = null
    private var modelLoadJob: Job? = null
    private var scanJob: Job? = null
    private var entityLoadJob: Job? = null
    private var graphLoadJob: Job? = null
    private val prettyJson = Json { prettyPrint = true }

    // Parsed RP entity definitions: geometryId -> list of ResolvedEntityTexture
    private var entityGeometryTextures: Map<String, List<ResolvedEntityTexture>> = emptyMap()
    private val rememberedManualTextures = mutableMapOf<String, String>()
    private val rememberedAnimations = mutableMapOf<String, Pair<String?, Int>>()

    init {
        parseRawJson(_uiState.value.rawModelJson)

        viewModelScope.launch {
            sharedState.activeProjectFlow.collect { proj ->
                val changed = proj?.id != _uiState.value.activeProject?.id
                _uiState.update {
                    if (changed) {
                        it.copy(
                            activeProject = proj,
                            selectedModelPath = null,
                            selectedTexturePath = null,
                            selectedAnimationPath = null,
                            animations = emptyList(),
                            activeAnimationIndex = -1,
                            isPlaying = false,
                            modelFiles = emptyList(),
                            modelSummaries = emptyMap(),
                            textureFiles = emptyList(),
                            animationFiles = emptyList(),
                            entityCatalog = EntityPreviewCatalog(),
                            selectedEntityId = null,
                            dependencyGraph = null
                        )
                    } else it.copy(activeProject = proj)
                }
                if (proj != null) {
                    scanProjectModelAssets(proj)
                    loadEntityCatalog(proj)
                    if (_uiState.value.subMode == ModelsSubMode.GRAPH) {
                        loadDependencyGraph(proj)
                    }
                }
            }
        }

        viewModelScope.launch {
            sharedState.openModelEvents.collect { req ->
                _uiState.update { it.copy(subMode = ModelsSubMode.VIEWER, useBlockbenchMode = false) }
                loadModelFile(req.relativePath)
            }
        }

        viewModelScope.launch {
            sharedState.modelsSubModeEvents.collect { modeStr ->
                val mode = runCatching { ModelsSubMode.valueOf(modeStr) }.getOrNull() ?: ModelsSubMode.VIEWER
                setSubMode(mode)
            }
        }

        viewModelScope.launch {
            sharedState.openMolangEvents.collect { req ->
                _uiState.update {
                    it.copy(
                        subMode = ModelsSubMode.MOLANG,
                        useBlockbenchMode = false,
                        pendingMolangRequest = req
                    )
                }
            }
        }

        viewModelScope.launch {
            sharedState.projectDeletedEvents.collect { deletedId ->
                if (_uiState.value.activeProject?.id == deletedId) {
                    playbackJob?.cancel()
                    modelLoadJob?.cancel()
                    scanJob?.cancel()
                    entityLoadJob?.cancel()
                    graphLoadJob?.cancel()
                    sharedMolangVars.clear()
                    _uiState.update {
                        ModelsUiState(
                            subMode = it.subMode,
                            rawModelJson = ProjectTemplates.sampleEntityGeoJson()
                        )
                    }
                    parseRawJson(ProjectTemplates.sampleEntityGeoJson())
                }
            }
        }
    }

    fun setSubMode(mode: ModelsSubMode) {
        _uiState.update { it.copy(subMode = mode, useBlockbenchMode = false) }
        val proj = _uiState.value.activeProject ?: return
        when (mode) {
            ModelsSubMode.ENTITY -> if (_uiState.value.entityCatalog.entities.isEmpty()) loadEntityCatalog(proj)
            ModelsSubMode.GRAPH -> loadDependencyGraph(proj)
            else -> Unit
        }
    }

    fun consumePendingMolangRequest() {
        _uiState.update { it.copy(pendingMolangRequest = null) }
    }

    fun loadEntityCatalog(project: AddonProject) {
        entityLoadJob?.cancel()
        entityLoadJob = viewModelScope.launch {
            val catalog = entityPreviewEngine.loadCatalog(project)
            _uiState.update { st ->
                val keepSel = st.selectedEntityId?.takeIf { id -> catalog.entities.any { it.identifier == id } }
                st.copy(
                    entityCatalog = catalog,
                    selectedEntityId = keepSel ?: catalog.entities.firstOrNull()?.identifier
                )
            }
        }
    }

    fun selectEntityPreview(identifier: String) {
        _uiState.update { it.copy(selectedEntityId = identifier) }
    }

    fun loadEntityGeometryAndTexture(
        geoFile: String?,
        geoId: String?,
        texFile: String?,
        animId: String?
    ) {
        val st = _uiState.value
        val needsModelReload = geoFile != null && (geoFile != st.selectedModelPath || geoId != st.selectedGeometryId)
        if (needsModelReload) {
            loadModelFile(geoFile!!, targetGeometryId = geoId, skipAutoTexture = texFile != null)
        }
        if (texFile != null && texFile != st.selectedTexturePath) {
            selectTextureInternal(texFile, TextureProvenance.RENDER_CONTROLLER, "Entity RC: ${texFile.substringAfterLast('/')}")
        }
        if (animId != null) {
            val pair = st.entityCatalog.animationsById[animId]
            if (pair != null && pair.first != st.selectedAnimationPath) {
                loadAnimationFile(pair.first, autoSelectFirst = false)
            }
        }
    }

    fun fixMissingEntityLink(link: EntityMissingLink) {
        val proj = _uiState.value.activeProject ?: return
        if (link.stubContent.isBlank()) return
        viewModelScope.launch {
            workspaceManager.writeText(proj, link.suggestedPath, link.stubContent)
            dependencyGraphEngine.invalidate(proj.id)
            _uiState.update { it.copy(statusMessage = "Created stub: ${link.suggestedPath}") }
            scanProjectModelAssets(proj)
            loadEntityCatalog(proj)
        }
    }

    fun loadDependencyGraph(project: AddonProject, forceRebuild: Boolean = false) {
        graphLoadJob?.cancel()
        graphLoadJob = viewModelScope.launch {
            if (forceRebuild) dependencyGraphEngine.invalidate(project.id)
            _uiState.update { it.copy(isLoadingGraph = true) }
            val graph = dependencyGraphEngine.buildOrGetGraph(project)
            _uiState.update { it.copy(dependencyGraph = graph, isLoadingGraph = false) }
        }
    }

    fun openFileInCode(relativePath: String, line: Int = 1) {
        val proj = _uiState.value.activeProject ?: return
        sharedState.openFileInEditor(proj.id, relativePath, line)
    }

    fun openPreviewModelFromGraph(relativePath: String) {
        _uiState.update { it.copy(subMode = ModelsSubMode.VIEWER, useBlockbenchMode = false) }
        loadModelFile(relativePath)
    }

    fun askAiAboutMolang(prompt: String) {
        val proj = _uiState.value.activeProject ?: return
        sharedState.triggerAiFix(proj.id, prompt)
    }

    fun scanProjectModelAssets(project: AddonProject) {
        scanJob?.cancel()
        scanJob = viewModelScope.launch(Dispatchers.IO) {
            val allFiles = workspaceManager.listFiles(project).filter { !it.isDirectory }
            val allPaths = allFiles.map { it.relativePath }
            val models = allPaths.filter { p ->
                val low = p.lowercase()
                low.endsWith(".geo.json") ||
                    low.endsWith(".bbmodel") ||
                    low.endsWith(".geo.zip") ||
                    (low.endsWith(".zip") && low.contains("/models/"))
            }
            val textures = allPaths.filter {
                it.endsWith(".png", true) && (it.contains("textures") || it.contains(project.rpDirName))
            }
            val anims = allPaths.filter {
                it.endsWith(".animation.json", true) || it.contains("/animations/")
            }
            entityGeometryTextures = parseClientEntityMappings(project, allPaths, textures)

            val summaries = LinkedHashMap<String, ModelFileSummary>(models.size)
            for (rel in models) {
                summaries[rel] = buildQuickModelSummary(project, rel)
            }

            _uiState.update {
                it.copy(
                    modelFiles = models,
                    modelSummaries = summaries,
                    textureFiles = textures,
                    animationFiles = anims
                )
            }
            val currentModel = _uiState.value.selectedModelPath
            if (currentModel == null || currentModel !in models) {
                if (models.isNotEmpty()) {
                    loadModelFile(models.first())
                } else {
                    autoResolveTextureForCurrentModel()
                }
            } else {
                autoResolveTextureForCurrentModel()
            }
            if (_uiState.value.selectedAnimationPath == null && anims.isNotEmpty()) {
                loadAnimationFile(anims.first(), autoSelectFirst = false)
            }
        }
    }

    private fun buildQuickModelSummary(project: AddonProject, relativePath: String): ModelFileSummary {
        val folder = relativePath.substringBeforeLast('/', "")
        val f = workspaceManager.resolveSafe(project, relativePath)
        if (!f.exists() || f.length() > 6L * 1024 * 1024) {
            return ModelFileSummary(relativePath, folder)
        }
        return runCatching {
            val text = if (relativePath.endsWith(".zip", true)) "" else f.readText()
            if (text.isBlank()) {
                ModelFileSummary(relativePath, folder)
            } else {
                val cubeMatches = Regex("\"origin\"\\s*:").findAll(text).count()
                val polyMatches = Regex("\"poly_mesh\"\\s*:").findAll(text).count()
                val isEmpty = cubeMatches == 0 && polyMatches == 0 && !text.contains("\"elements\"")
                ModelFileSummary(
                    relativePath = relativePath,
                    folderLabel = folder,
                    cubeCount = cubeMatches,
                    polyCount = polyMatches,
                    isEmptyGeometry = isEmpty
                )
            }
        }.getOrElse { ModelFileSummary(relativePath, folder) }
    }

    private fun parseClientEntityMappings(
        project: AddonProject,
        allPaths: List<String>,
        pngPaths: List<String>
    ): Map<String, List<ResolvedEntityTexture>> {
        val out = LinkedHashMap<String, MutableList<ResolvedEntityTexture>>()
        val entityJsonFiles = allPaths.filter {
            (it.contains("${project.rpDirName}/entity/", ignoreCase = true) ||
                it.contains("${project.rpDirName}/attachables/", ignoreCase = true)) &&
                it.endsWith(".json", ignoreCase = true)
        }
        val rcTexRefs = parseRenderControllerTextures(project, allPaths)

        for (relPath in entityJsonFiles) {
            runCatching {
                val raw = workspaceManager.resolveSafe(project, relPath).readText()
                val root = json.parseToJsonElement(raw).jsonObject
                val section = root["minecraft:client_entity"]?.jsonObject
                    ?: root["minecraft:attachable"]?.jsonObject
                    ?: return@runCatching
                val desc = section["description"]?.jsonObject ?: return@runCatching
                val geoIds = desc["geometry"]?.jsonObject?.values
                    ?.mapNotNull { runCatching { it.jsonPrimitive.content }.getOrNull() }
                    ?: emptyList()
                val texEntries = desc["textures"]?.jsonObject?.entries
                    ?.mapNotNull { (layer, el) ->
                        val texRef = runCatching { el.jsonPrimitive.content }.getOrNull() ?: return@mapNotNull null
                        val resolved = resolveRpTexturePath(project, texRef, pngPaths) ?: return@mapNotNull null
                        val src = if (relPath.contains("/attachables/", true)) "attachable" else "client_entity"
                        ResolvedEntityTexture(layer, resolved, src)
                    } ?: emptyList()

                if (texEntries.isNotEmpty()) {
                    for (gId in geoIds) {
                        out.getOrPut(gId) { mutableListOf() }.addAll(texEntries)
                    }
                }
                // Also inspect linked render controllers if any
                val rcArr = desc["render_controllers"]?.jsonArray
                if (rcArr != null && texEntries.isNotEmpty()) {
                    for (rcEl in rcArr) {
                        val rcName = when (rcEl) {
                            is JsonPrimitive -> rcEl.content
                            is JsonObject -> rcEl.keys.firstOrNull()
                            else -> null
                        } ?: continue
                        val hintedLayers = rcTexRefs[rcName].orEmpty()
                        for (gId in geoIds) {
                            texEntries.filter { e ->
                                hintedLayers.any { it.contains("Texture.${e.layerName}") }
                            }.forEach { matchedTex ->
                                out.getOrPut(gId) { mutableListOf() }.add(0, matchedTex.copy(sourceLabel = "render_controller"))
                            }
                        }
                    }
                }
            }
        }
        return out
    }

    private fun parseRenderControllerTextures(project: AddonProject, allPaths: List<String>): Map<String, List<String>> {
        val out = mutableMapOf<String, List<String>>()
        allPaths.filter { it.contains("/render_controllers/", true) && it.endsWith(".json", true) }.forEach { rel ->
            runCatching {
                val root = json.parseToJsonElement(workspaceManager.resolveSafe(project, rel).readText()).jsonObject
                root["render_controllers"]?.jsonObject?.forEach { (id, body) ->
                    val arr = body.jsonObject["textures"]?.jsonArray?.mapNotNull {
                        runCatching { it.jsonPrimitive.content }.getOrNull()
                    } ?: emptyList()
                    out[id] = arr
                }
            }
        }
        return out
    }

    private fun resolveRpTexturePath(
        project: AddonProject,
        texRef: String,
        pngPaths: List<String>
    ): String? {
        val clean = texRef.removePrefix("./").removeSuffix(".png").removeSuffix(".tga")
        val direct = "${project.rpDirName}/$clean.png"
        if (pngPaths.any { it.equals(direct, ignoreCase = true) }) {
            return pngPaths.first { it.equals(direct, ignoreCase = true) }
        }
        val stem = clean.substringAfterLast('/')
        return pngPaths.firstOrNull {
            it.substringAfterLast('/').removeSuffix(".png").equals(stem, ignoreCase = true)
        } ?: pngPaths.firstOrNull { it.contains(clean, ignoreCase = true) }
    }

    fun loadModelFile(
        relativePath: String,
        targetGeometryId: String? = null,
        skipAutoTexture: Boolean = false
    ) {
        val proj = _uiState.value.activeProject ?: return
        modelLoadJob?.cancel()
        modelLoadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    selectedModelPath = relativePath,
                    selectedGeometryId = targetGeometryId,
                    isLoadingModel = true,
                    dismissedLocatorPill = false,
                    glError = null
                )
            }
            val file = workspaceManager.resolveSafe(proj, relativePath)
            val simplified = _uiState.value.simplifiedView
            val (res, smallRawText) = withContext(Dispatchers.IO) {
                val parsed = modelParser.parseGeometryFile(file, targetGeometryId, simplified)
                val rawSnippet = if (file.exists() && file.length() <= 2L * 1024 * 1024 && !relativePath.endsWith(".zip", true)) {
                    runCatching { file.readText() }.getOrElse { "" }
                } else ""
                parsed to rawSnippet
            }
            applyParsedModelResult(
                res = res,
                rawText = smallRawText.ifBlank { _uiState.value.rawModelJson },
                resetCam = true
            )
            // Restore remembered animation for this model if any
            rememberedAnimations[relativePath]?.let { (animPath, animIdx) ->
                if (animPath == _uiState.value.selectedAnimationPath && animIdx < _uiState.value.animations.size) {
                    _uiState.update { it.copy(activeAnimationIndex = animIdx, animTimeSec = 0f) }
                }
            }
            if (!skipAutoTexture) {
                autoResolveTextureForCurrentModel()
            }
        }
    }

    fun selectGeometryVariant(geometryId: String) {
        val path = _uiState.value.selectedModelPath
        if (path != null && _uiState.value.activeProject != null) {
            loadModelFile(path, targetGeometryId = geometryId)
        } else {
            parseRawJson(_uiState.value.rawModelJson, targetGeometryId = geometryId)
        }
    }

    fun toggleSimplifiedView() {
        val next = !_uiState.value.simplifiedView
        _uiState.update { it.copy(simplifiedView = next) }
        val path = _uiState.value.selectedModelPath
        if (path != null && _uiState.value.activeProject != null) {
            loadModelFile(path, _uiState.value.selectedGeometryId)
        } else {
            parseRawJson(_uiState.value.rawModelJson, _uiState.value.selectedGeometryId)
        }
    }

    fun parseRawJson(raw: String, targetGeometryId: String? = null) {
        modelLoadJob?.cancel()
        modelLoadJob = viewModelScope.launch {
            _uiState.update { it.copy(rawModelJson = raw, isLoadingModel = true, glError = null) }
            val simplified = _uiState.value.simplifiedView
            val res = withContext(Dispatchers.IO) {
                modelParser.parseGeometry(raw, targetGeometryId, simplified)
            }
            applyParsedModelResult(res = res, rawText = raw, resetCam = true)
            autoResolveTextureForCurrentModel()
        }
    }

    private fun applyParsedModelResult(
        res: com.example.feature.viewer.ModelParseResult,
        rawText: String,
        resetCam: Boolean
    ) {
        _uiState.update {
            it.copy(
                rawModelJson = rawText,
                isLoadingModel = false,
                geometry = res.geometry,
                bakedMesh = res.mesh,
                availableGeometries = res.availableGeometries,
                selectedGeometryId = res.selectedGeometryId ?: res.geometry?.identifier,
                totalCubesInSource = res.totalCubesInSource,
                totalPolysInSource = res.totalPolysInSource,
                locatorsCount = res.locatorsCount,
                diagnosticsNote = res.diagnosticsNote,
                recommendSimplified = res.recommendSimplified,
                warnings = res.warnings,
                parseError = res.errorMessage,
                parseErrorLine = res.errorLine,
                selectedBoneIndex = 0,
                selectedCubeIndex = 0,
                hiddenBoneIndices = emptySet(),
                soloBoneIndex = null,
                cameraResetToken = if (resetCam) it.cameraResetToken + 1 else it.cameraResetToken
            )
        }
    }

    private fun autoResolveTextureForCurrentModel() {
        val state = _uiState.value
        val modelKey = state.selectedModelPath
        val geoId = state.selectedGeometryId ?: state.geometry?.identifier

        // 1. Remembered manual pick for this model
        val manualPath = modelKey?.let { rememberedManualTextures[it] }?.takeIf { it in state.textureFiles }
        if (manualPath != null) {
            selectTextureInternal(manualPath, TextureProvenance.MANUAL, "Remembered manual pick")
            return
        }

        // 2. client_entity / render_controllers / attachable mapping (exact or normalized geoId prefix)
        val mapped = if (geoId != null) {
            entityGeometryTextures[geoId]
                ?: entityGeometryTextures.entries.firstOrNull { (k, _) ->
                    k.equals(geoId, ignoreCase = true) || k.substringBefore(':').equals(geoId.substringBefore(':'), ignoreCase = true)
                }?.value
                ?: emptyList()
        } else emptyList()

        // 3. Stem match fallback (only genuine name match, never an unrelated fallback)
        val modelStem = modelKey
            ?.substringAfterLast('/')
            ?.removeSuffix(".geo.json")
            ?.removeSuffix(".bbmodel")
            ?.removeSuffix(".geo.zip")
            ?.lowercase()
        val stemMatches = if (!modelStem.isNullOrBlank()) {
            state.textureFiles.filter {
                val texStem = it.substringAfterLast('/').removeSuffix(".png").lowercase()
                texStem == modelStem || texStem.contains(modelStem) || modelStem.contains(texStem)
            }.map { ResolvedEntityTexture("stem", it, "stem") }
        } else emptyList()

        val combined = (mapped + stemMatches).distinctBy { it.relativePath }
        _uiState.update { it.copy(recommendedTextures = combined) }

        val best = combined.firstOrNull()
        if (best != null) {
            val prov = when (best.sourceLabel) {
                "render_controller" -> TextureProvenance.RENDER_CONTROLLER
                "stem" -> TextureProvenance.STEM
                else -> TextureProvenance.CLIENT_ENTITY
            }
            selectTextureInternal(best.relativePath, prov, "${prov.label}: ${best.relativePath.substringAfterLast('/')}")
        } else {
            // Do NOT silently bind a random unrelated texture
            _uiState.update {
                it.copy(
                    selectedTexturePath = null,
                    customTextureUriString = null,
                    selectedTextureDataUrl = null,
                    textureProvenance = TextureProvenance.NONE,
                    textureProvenanceDetail = "No texture matched — Pick"
                )
            }
        }
    }

    fun selectBone(boneIndex: Int) {
        _uiState.update { it.copy(selectedBoneIndex = boneIndex, selectedCubeIndex = 0) }
    }

    fun toggleBoneVisibility(boneIndex: Int) {
        _uiState.update { s ->
            val next = s.hiddenBoneIndices.toMutableSet()
            if (next.contains(boneIndex)) next.remove(boneIndex) else next.add(boneIndex)
            s.copy(hiddenBoneIndices = next, soloBoneIndex = null)
        }
    }

    fun toggleSoloBone(boneIndex: Int) {
        _uiState.update { s ->
            val nextSolo = if (s.soloBoneIndex == boneIndex) null else boneIndex
            s.copy(soloBoneIndex = nextSolo)
        }
    }

    fun buildHiddenBoneMask(boneCount: Int): BooleanArray? {
        if (boneCount <= 0) return null
        val s = _uiState.value
        val solo = s.soloBoneIndex
        if (solo != null) {
            return BooleanArray(boneCount) { it != solo }
        }
        if (s.hiddenBoneIndices.isEmpty()) return null
        return BooleanArray(boneCount) { s.hiddenBoneIndices.contains(it) }
    }

    fun jumpToBoneJson(boneLine: Int) {
        val proj = _uiState.value.activeProject ?: return
        val path = _uiState.value.selectedModelPath ?: return
        sharedState.openFileInEditor(proj.id, path, boneLine)
    }

    fun openCurrentModelInCode() {
        val proj = _uiState.value.activeProject ?: return
        val path = _uiState.value.selectedModelPath ?: return
        sharedState.openFileInEditor(proj.id, path, 1)
    }

    fun addBoneToGeometry(name: String) {
        val state = _uiState.value
        val clean = name.trim().ifBlank { "bone_${(state.geometry?.bones?.size ?: 0) + 1}" }
        runCatching {
            val root = json.parseToJsonElement(state.rawModelJson).jsonObject.toMutableMap()
            val geoArr = root["minecraft:geometry"]?.jsonArray?.toMutableList()
                ?: throw IllegalStateException("Only minecraft:geometry 1.12+ supports structural editing")
            val geo0 = geoArr.first().jsonObject.toMutableMap()
            val bones = geo0["bones"]?.jsonArray?.toMutableList() ?: mutableListOf()
            val newBone = JsonObject(
                mapOf(
                    "name" to JsonPrimitive(clean),
                    "pivot" to JsonArray(listOf(JsonPrimitive(0f), JsonPrimitive(8f), JsonPrimitive(0f))),
                    "cubes" to JsonArray(
                        listOf(
                            JsonObject(
                                mapOf(
                                    "origin" to JsonArray(listOf(JsonPrimitive(-2f), JsonPrimitive(6f), JsonPrimitive(-2f))),
                                    "size" to JsonArray(listOf(JsonPrimitive(4f), JsonPrimitive(4f), JsonPrimitive(4f))),
                                    "uv" to JsonArray(listOf(JsonPrimitive(0), JsonPrimitive(0)))
                                )
                            )
                        )
                    )
                )
            )
            bones.add(newBone)
            geo0["bones"] = JsonArray(bones)
            geoArr[0] = JsonObject(geo0)
            root["minecraft:geometry"] = JsonArray(geoArr)
            prettyJson.encodeToString(JsonObject.serializer(), JsonObject(root)) + "\n"
        }.onSuccess { updated ->
            persistAndReloadGeometry(updated, "Added bone '$clean'")
        }.onFailure { err ->
            _uiState.update { it.copy(statusMessage = err.message) }
        }
    }

    fun addCubeToSelectedBone() {
        val state = _uiState.value
        runCatching {
            val root = json.parseToJsonElement(state.rawModelJson).jsonObject.toMutableMap()
            val geoArr = root["minecraft:geometry"]?.jsonArray?.toMutableList()
                ?: throw IllegalStateException("Only minecraft:geometry 1.12+ supports structural editing")
            val geo0 = geoArr.first().jsonObject.toMutableMap()
            val bones = geo0["bones"]?.jsonArray?.toMutableList() ?: throw IllegalStateException("No bones")
            val bIdx = state.selectedBoneIndex.coerceIn(0, bones.lastIndex)
            val bone = bones[bIdx].jsonObject.toMutableMap()
            val cubes = bone["cubes"]?.jsonArray?.toMutableList() ?: mutableListOf()
            cubes.add(
                JsonObject(
                    mapOf(
                        "origin" to JsonArray(listOf(JsonPrimitive(-2f), JsonPrimitive(0f), JsonPrimitive(-2f))),
                        "size" to JsonArray(listOf(JsonPrimitive(4f), JsonPrimitive(4f), JsonPrimitive(4f))),
                        "uv" to JsonArray(listOf(JsonPrimitive(0), JsonPrimitive(0)))
                    )
                )
            )
            bone["cubes"] = JsonArray(cubes)
            bones[bIdx] = JsonObject(bone)
            geo0["bones"] = JsonArray(bones)
            geoArr[0] = JsonObject(geo0)
            root["minecraft:geometry"] = JsonArray(geoArr)
            prettyJson.encodeToString(JsonObject.serializer(), JsonObject(root)) + "\n"
        }.onSuccess { updated ->
            persistAndReloadGeometry(updated, "Added cube to bone")
        }.onFailure { err ->
            _uiState.update { it.copy(statusMessage = err.message) }
        }
    }

    fun updateSelectedCubeTransform(pivot: List<Float>, origin: List<Float>, size: List<Float>) {
        val state = _uiState.value
        val res = modelParser.updateCubeAndBoneInJson(
            state.rawModelJson,
            state.selectedBoneIndex,
            state.selectedCubeIndex,
            pivot,
            origin,
            size
        )
        res.onSuccess { updatedJson ->
            persistAndReloadGeometry(updatedJson, "Updated bone/cube JSON")
        }.onFailure { err ->
            _uiState.update { it.copy(statusMessage = err.message) }
        }
    }

    private fun persistAndReloadGeometry(updatedJson: String, msg: String) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                modelParser.parseGeometry(updatedJson, _uiState.value.selectedGeometryId, _uiState.value.simplifiedView)
            }
            applyParsedModelResult(res = res, rawText = updatedJson, resetCam = false)
            val proj = _uiState.value.activeProject
            val path = _uiState.value.selectedModelPath
            if (proj != null && path != null && !path.endsWith(".zip", true)) {
                workspaceManager.writeText(proj, path, updatedJson)
            }
            _uiState.update { it.copy(statusMessage = msg) }
        }
    }

    fun selectTexture(relativePath: String) {
        _uiState.value.selectedModelPath?.let { modelKey ->
            rememberedManualTextures[modelKey] = relativePath
        }
        selectTextureInternal(
            relativePath = relativePath,
            provenance = TextureProvenance.MANUAL,
            detail = "Manual: ${relativePath.substringAfterLast('/')}"
        )
    }

    private fun selectTextureInternal(
        relativePath: String,
        provenance: TextureProvenance,
        detail: String
    ) {
        val proj = _uiState.value.activeProject
        viewModelScope.launch(Dispatchers.IO) {
            val dataUrl = if (proj != null) {
                val file = workspaceManager.resolveSafe(proj, relativePath)
                if (file.exists() && file.length() <= 4L * 1024 * 1024) {
                    "data:image/png;base64," + Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
                } else null
            } else null
            _uiState.update {
                it.copy(
                    selectedTexturePath = relativePath,
                    customTextureUriString = null,
                    selectedTextureDataUrl = dataUrl,
                    textureProvenance = provenance,
                    textureProvenanceDetail = detail
                )
            }
        }
    }

    fun importPickedTextureUri(uri: Uri) {
        val proj = _uiState.value.activeProject
        viewModelScope.launch(Dispatchers.IO) {
            val bytes = runCatching {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }.getOrNull()
            if (bytes != null && proj != null) {
                val destPath = "${proj.rpDirName}/textures/entity/${modelBaseName()}_picked.png"
                workspaceManager.writeBytes(proj, destPath, bytes)
                _uiState.value.selectedModelPath?.let { rememberedManualTextures[it] = destPath }
                val dataUrl = if (bytes.size <= 4 * 1024 * 1024) {
                    "data:image/png;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
                } else null
                _uiState.update {
                    it.copy(
                        selectedTexturePath = destPath,
                        customTextureUriString = null,
                        selectedTextureDataUrl = dataUrl,
                        textureProvenance = TextureProvenance.MANUAL,
                        textureProvenanceDetail = "Picked: ${destPath.substringAfterLast('/')}",
                        statusMessage = "Loaded custom texture into $destPath"
                    )
                }
                scanProjectModelAssets(proj)
            } else {
                _uiState.update {
                    it.copy(
                        selectedTexturePath = null,
                        customTextureUriString = uri.toString(),
                        textureProvenance = TextureProvenance.MANUAL,
                        textureProvenanceDetail = "Device image",
                        statusMessage = "Loaded texture from device"
                    )
                }
            }
        }
    }

    fun clearSelectedTexture() {
        _uiState.value.selectedModelPath?.let { rememberedManualTextures.remove(it) }
        _uiState.update {
            it.copy(
                selectedTexturePath = null,
                customTextureUriString = null,
                selectedTextureDataUrl = null,
                textureProvenance = TextureProvenance.NONE,
                textureProvenanceDetail = "No texture matched — Pick"
            )
        }
    }

    fun decodeTextureForGl(maxTexDim: Int): DecodedTexturePayload? {
        val state = _uiState.value
        val proj = state.activeProject
        val texPath = state.selectedTexturePath
        val customUri = state.customTextureUriString

        fun openStream() = when {
            proj != null && texPath != null -> {
                val f = workspaceManager.resolveSafe(proj, texPath)
                if (f.exists()) FileInputStream(f) else null
            }
            customUri != null -> context.contentResolver.openInputStream(Uri.parse(customUri))
            else -> null
        }

        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        openStream()?.use { BitmapFactory.decodeStream(it, null, boundsOpts) } ?: return null
        val srcW = boundsOpts.outWidth
        val srcH = boundsOpts.outHeight
        if (srcW <= 0 || srcH <= 0) return null

        var sampleSize = 1
        val maxSide = max(srcW, srcH)
        while (maxSide / sampleSize > maxTexDim) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inScaled = false
        }
        val bmp = openStream()?.use { BitmapFactory.decodeStream(it, null, decodeOpts) } ?: return null
        return DecodedTexturePayload(bitmap = bmp, sourceWidth = srcW, sourceHeight = srcH)
    }

    fun loadAnimationFile(relativePath: String, autoSelectFirst: Boolean = true) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            val file = workspaceManager.resolveSafe(proj, relativePath)
            val parsed = withContext(Dispatchers.IO) {
                modelParser.parseAnimationsFile(file)
            }
            val raw = if (file.exists() && file.length() <= 1024 * 1024) file.readText() else null
            val targetIdx = if (autoSelectFirst && parsed.isNotEmpty()) 0 else -1
            _uiState.update {
                it.copy(
                    selectedAnimationPath = relativePath,
                    rawAnimationJson = raw,
                    animations = parsed,
                    activeAnimationIndex = targetIdx,
                    animTimeSec = 0f,
                    isPlaying = targetIdx >= 0 && it.isPlaying
                )
            }
        }
    }

    fun selectAnimationIndex(index: Int) {
        val clamped = if (index < 0) -1 else index.coerceIn(0, (_uiState.value.animations.size - 1).coerceAtLeast(0))
        _uiState.value.selectedModelPath?.let { modelKey ->
            rememberedAnimations[modelKey] = _uiState.value.selectedAnimationPath to clamped
        }
        _uiState.update {
            it.copy(
                activeAnimationIndex = clamped,
                animTimeSec = 0f,
                isPlaying = if (clamped < 0) false else it.isPlaying
            )
        }
    }

    fun toggleAnimLoop() = _uiState.update { it.copy(animLoop = !it.animLoop) }

    fun togglePlayAnimation() {
        if (_uiState.value.activeAnimationIndex < 0 && _uiState.value.animations.isNotEmpty()) {
            selectAnimationIndex(0)
        }
        val next = !_uiState.value.isPlaying
        _uiState.update { it.copy(isPlaying = next) }
        playbackJob?.cancel()
        if (next) {
            playbackJob = viewModelScope.launch {
                var lastNs = System.nanoTime()
                while (isActive) {
                    delay(16)
                    val nowNs = System.nanoTime()
                    val dt = ((nowNs - lastNs) / 1_000_000_000f).coerceIn(0f, 0.08f)
                    lastNs = nowNs
                    val s = _uiState.value
                    val anim = s.animations.getOrNull(s.activeAnimationIndex) ?: break
                    val len = anim.lengthSeconds.coerceAtLeast(0.1f)
                    val advanced = s.animTimeSec + dt * s.animSpeed
                    val loop = anim.loop || s.animLoop
                    if (s.animLoop || loop) {
                        _uiState.update { it.copy(animTimeSec = advanced % len) }
                    } else if (advanced >= len) {
                        _uiState.update { it.copy(animTimeSec = len, isPlaying = false) }
                        break
                    } else {
                        _uiState.update { it.copy(animTimeSec = advanced) }
                    }
                }
            }
        }
    }

    fun setAnimTime(t: Float) = _uiState.update { it.copy(animTimeSec = t) }
    fun setAnimSpeed(spd: Float) = _uiState.update { it.copy(animSpeed = spd) }
    fun setDisplayMode(mode: ViewerDisplayMode) = _uiState.update { it.copy(displayMode = mode) }
    fun setBackgroundPreset(preset: ViewerBackgroundPreset) = _uiState.update { it.copy(backgroundPreset = preset) }
    fun toggleDoubleSided() = _uiState.update { it.copy(doubleSided = !it.doubleSided) }
    fun toggleAlphaCutout() = _uiState.update { it.copy(alphaCutout = !it.alphaCutout) }
    fun toggleWireframeOverlay() = _uiState.update { it.copy(wireframeOverlay = !it.wireframeOverlay) }
    fun toggleGrid() = _uiState.update { it.copy(showGrid = !it.showGrid) }
    fun toggleSteveRef() = _uiState.update { it.copy(showSteveRef = !it.showSteveRef) }
    fun toggleShowLocators() = _uiState.update { it.copy(showLocators = !it.showLocators) }
    fun toggleMipmaps() = _uiState.update { it.copy(useMipmaps = !it.useMipmaps) }
    fun dismissLocatorPill() = _uiState.update { it.copy(dismissedLocatorPill = true) }
    fun toggleFullscreenViewport() = _uiState.update { it.copy(isFullscreenViewport = !it.isFullscreenViewport) }
    fun setDiagnosticsSheetVisible(visible: Boolean) = _uiState.update { it.copy(showDiagnosticsSheet = visible) }
    fun toggleStatsHud() = _uiState.update { it.copy(showStatsHud = !it.showStatsHud) }
    fun triggerResetCamera() = _uiState.update { it.copy(cameraResetToken = it.cameraResetToken + 1) }
    fun updateStats(snapshot: ViewerStatsSnapshot) = _uiState.update { it.copy(stats = snapshot) }
    fun setGlError(err: String?) = _uiState.update { it.copy(glError = err) }
    fun setBlockbenchMode(enabled: Boolean) = _uiState.update { it.copy(useBlockbenchMode = enabled) }
    fun setUnsavedBlockbenchEdits(dirty: Boolean) = _uiState.update { it.copy(hasUnsavedBlockbenchEdits = dirty) }

    private fun modelBaseName(): String {
        val selected = _uiState.value.selectedModelPath?.substringAfterLast('/')
            ?.removeSuffix(".geo.json")?.removeSuffix(".bbmodel")?.removeSuffix(".geo.zip")
        if (!selected.isNullOrBlank()) return selected
        val geoId = _uiState.value.geometry?.identifier?.substringAfterLast('.')?.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        return geoId?.takeIf { it.isNotBlank() } ?: "custom_model"
    }

    fun saveFromBlockbench(jsonStr: String, isBbModel: Boolean) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            val ext = if (isBbModel) ".bbmodel" else ".geo.json"
            val path = _uiState.value.selectedModelPath?.takeIf { it.endsWith(ext, true) }
                ?: "${proj.rpDirName}/models/entity/${modelBaseName()}$ext"
            workspaceManager.writeText(proj, path, jsonStr)
            _uiState.update {
                it.copy(
                    selectedModelPath = path,
                    hasUnsavedBlockbenchEdits = false,
                    statusMessage = "Saved to RP: $path"
                )
            }
            loadModelFile(path)
            scanProjectModelAssets(proj)
        }
    }

    fun saveAnimationFromBlockbench(animJson: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            val path = _uiState.value.selectedAnimationPath
                ?: "${proj.rpDirName}/animations/${modelBaseName()}.animation.json"
            workspaceManager.writeText(proj, path, animJson)
            val parsed = modelParser.parseAnimations(animJson)
            _uiState.update {
                it.copy(
                    selectedAnimationPath = path,
                    rawAnimationJson = animJson,
                    animations = parsed,
                    statusMessage = "Exported animation to $path"
                )
            }
            scanProjectModelAssets(proj)
        }
    }

    fun saveTextureFromBlockbench(dataUrl: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val base64Part = dataUrl.substringAfter("base64,", "")
            if (base64Part.isBlank()) return@launch
            val bytes = runCatching { Base64.decode(base64Part, Base64.DEFAULT) }.getOrNull() ?: return@launch
            val path = _uiState.value.selectedTexturePath
                ?: "${proj.rpDirName}/textures/entity/${modelBaseName()}.png"
            workspaceManager.writeBytes(proj, path, bytes)
            _uiState.update {
                it.copy(
                    selectedTexturePath = path,
                    customTextureUriString = null,
                    selectedTextureDataUrl = dataUrl,
                    textureProvenance = TextureProvenance.MANUAL,
                    textureProvenanceDetail = "Blockbench: ${path.substringAfterLast('/')}",
                    statusMessage = "Exported texture to $path"
                )
            }
            scanProjectModelAssets(proj)
        }
    }

    fun saveScreenshotBitmap(bmp: Bitmap, onReady: (File) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val out = File(workspaceManager.exportsDir, "model_render_${System.currentTimeMillis()}.png")
            try {
                out.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                _uiState.update { it.copy(statusMessage = "Screenshot saved: ${out.name}") }
                withContext(Dispatchers.Main) { onReady(out) }
            } finally {
                if (!bmp.isRecycled) bmp.recycle()
            }
        }
    }

    fun exportTurntableGif(frames: List<Bitmap>, onReady: (File) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val out = File(workspaceManager.exportsDir, "turntable_${System.currentTimeMillis()}.gif")
            try {
                out.outputStream().use { AnimatedGifEncoder().encodeTurntable(frames, 120, it) }
                _uiState.update { it.copy(statusMessage = "Turntable GIF exported: ${out.name}") }
                withContext(Dispatchers.Main) { onReady(out) }
            } finally {
                frames.forEach { if (!it.isRecycled) it.recycle() }
            }
        }
    }

    fun clearStatus() = _uiState.update { it.copy(statusMessage = null) }

    override fun onCleared() {
        playbackJob?.cancel()
        modelLoadJob?.cancel()
        scanJob?.cancel()
        super.onCleared()
    }
}
