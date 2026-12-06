package com.example.ui.models

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.datastore.SettingsDataStore
import com.example.core.diagnostics.StudioDiagnostics
import com.example.core.model.AddonProject
import com.example.core.model.AnimationLoopMode
import com.example.core.model.ModelAnimation
import com.example.core.model.ModelGeometry
import com.example.data.workspace.ProjectTemplates
import com.example.data.workspace.ProjectWorkspaceManager
import com.example.feature.graph.DependencyGraph
import com.example.feature.graph.DependencyGraphEngine
import com.example.feature.viewer.AnimatedGifEncoder
import com.example.feature.viewer.AnimationRepository
import com.example.feature.viewer.AnimationSourceCategory
import com.example.feature.viewer.BakedModelMesh
import com.example.feature.viewer.BedrockModelGlRenderer
import com.example.feature.viewer.BedrockModelParser
import com.example.feature.viewer.DecodedTexturePayload
import com.example.feature.viewer.EntityMissingLink
import com.example.feature.viewer.EntityPreviewCatalog
import com.example.feature.viewer.EntityPreviewEngine
import com.example.feature.viewer.MolangContext
import com.example.feature.viewer.MolangEvaluator
import com.example.feature.viewer.ScopedAnimationCatalog
import com.example.feature.viewer.ScopedModelAnimation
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
import kotlinx.coroutines.flow.first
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
    val scopedAnimationCatalog: ScopedAnimationCatalog? = null,
    val activeScopedAnimation: ScopedModelAnimation? = null,
    val activeControllerStates: Map<String, String> = emptyMap(),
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
    val animationRepository: AnimationRepository,
    val entityPreviewEngine: EntityPreviewEngine,
    val dependencyGraphEngine: DependencyGraphEngine,
    private val settingsDataStore: SettingsDataStore,
    private val sharedState: StudioSharedState,
    private val json: Json
) : ViewModel() {

    private val _uiState = MutableStateFlow(ModelsUiState())
    val uiState: StateFlow<ModelsUiState> = _uiState.asStateFlow()

    // Dedicated lightweight playback time flow (updated ~15fps during playback so ModelsUiState doesn't churn 60fps)
    private val _animTimeFlow = MutableStateFlow(0f)
    val animTimeFlow: StateFlow<Float> = _animTimeFlow.asStateFlow()

    val sharedMolangVars: MutableMap<String, Float> = java.util.Collections.synchronizedMap(LinkedHashMap())

    @Volatile private var attachedRenderer: BedrockModelGlRenderer? = null
    @Volatile private var currentRenderAnimTimeSec: Float = 0f
    @Volatile private var activeBlendAnimation: ModelAnimation? = null
    @Volatile private var prevBlendAnimation: ModelAnimation? = null
    @Volatile private var prevBlendTimeSec: Float = 0f
    @Volatile private var currentBlendWeight: Float = 1f

    private var playbackJob: Job? = null
    private var blendJob: Job? = null
    private var modelLoadJob: Job? = null
    private var scanJob: Job? = null
    private var animRefreshJob: Job? = null
    private var entityLoadJob: Job? = null
    private var graphLoadJob: Job? = null
    private val prettyJson = Json { prettyPrint = true }

    // Per-project cached RP entity definitions: geometryId -> list of ResolvedEntityTexture
    private var entityGeometryTextures: Map<String, List<ResolvedEntityTexture>> = emptyMap()
    private val rememberedManualTextures = mutableMapOf<String, String>()
    private val rememberedAnimations = mutableMapOf<String, Pair<String, String>>() // modelPath -> (file, animName)

    init {
        parseRawJson(_uiState.value.rawModelJson)

        StudioDiagnostics.uiResetHandlers["models_viewer"] = {
            playbackJob?.cancel()
            blendJob?.cancel()
            _animTimeFlow.value = 0f
            currentRenderAnimTimeSec = 0f
            _uiState.update {
                it.copy(
                    isLoadingModel = false,
                    isLoadingGraph = false,
                    isFullscreenViewport = false,
                    showDiagnosticsSheet = false,
                    isPlaying = false,
                    glError = null,
                    statusMessage = null
                )
            }
            pushAnimToRenderer()
        }
        StudioDiagnostics.workerRestartHandlers["models_viewer"] = {
            _uiState.value.activeProject?.let { proj ->
                animationRepository.invalidate(proj.id)
                scanProjectModelAssets(proj)
                loadEntityCatalog(proj)
            }
        }
        StudioDiagnostics.cacheTrimHandlers["models_viewer"] = {
            animationRepository.clearAll()
            rememberedManualTextures.clear()
            rememberedAnimations.clear()
            _uiState.update { it.copy(selectedTextureDataUrl = null) }
        }

        viewModelScope.launch {
            sharedState.activeProjectFlow.collect { proj ->
                val changed = proj?.id != _uiState.value.activeProject?.id
                if (changed) {
                    playbackJob?.cancel()
                    blendJob?.cancel()
                    modelLoadJob?.cancel()
                    scanJob?.cancel()
                    animRefreshJob?.cancel()
                    entityLoadJob?.cancel()
                    graphLoadJob?.cancel()
                    rememberedManualTextures.clear()
                    rememberedAnimations.clear()
                    entityGeometryTextures = emptyMap()
                    activeBlendAnimation = null
                    prevBlendAnimation = null
                    currentRenderAnimTimeSec = 0f
                    _animTimeFlow.value = 0f
                    attachedRenderer?.apply {
                        activeAnimation = null
                        previousAnimation = null
                        animationTimeSec = 0f
                        blendWeight = 1f
                    }
                }
                _uiState.update {
                    if (changed) {
                        it.copy(
                            activeProject = proj,
                            selectedModelPath = null,
                            selectedTexturePath = null,
                            selectedTextureDataUrl = null,
                            customTextureUriString = null,
                            selectedAnimationPath = null,
                            rawAnimationJson = null,
                            scopedAnimationCatalog = null,
                            activeScopedAnimation = null,
                            activeControllerStates = emptyMap(),
                            animations = emptyList(),
                            activeAnimationIndex = -1,
                            animTimeSec = 0f,
                            isPlaying = false,
                            modelFiles = emptyList(),
                            modelSummaries = emptyMap(),
                            textureFiles = emptyList(),
                            animationFiles = emptyList(),
                            recommendedTextures = emptyList(),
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
                animationRepository.invalidate(deletedId)
                dependencyGraphEngine.invalidate(deletedId)
                if (_uiState.value.activeProject?.id == deletedId) {
                    playbackJob?.cancel()
                    blendJob?.cancel()
                    modelLoadJob?.cancel()
                    scanJob?.cancel()
                    animRefreshJob?.cancel()
                    entityLoadJob?.cancel()
                    graphLoadJob?.cancel()
                    sharedMolangVars.clear()
                    rememberedManualTextures.clear()
                    rememberedAnimations.clear()
                    entityGeometryTextures = emptyMap()
                    activeBlendAnimation = null
                    prevBlendAnimation = null
                    currentRenderAnimTimeSec = 0f
                    _animTimeFlow.value = 0f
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

    fun attachGlRenderer(renderer: BedrockModelGlRenderer?) {
        attachedRenderer = renderer
        pushAnimToRenderer()
    }

    private fun pushAnimToRenderer() {
        attachedRenderer?.apply {
            activeAnimation = activeBlendAnimation
            previousAnimation = prevBlendAnimation
            previousTimeSec = prevBlendTimeSec
            blendWeight = currentBlendWeight
            animationTimeSec = currentRenderAnimTimeSec
            if (sharedMolangVars.isNotEmpty()) {
                synchronized(sharedMolangVars) {
                    updateMolangVariables(sharedMolangVars)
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
            StudioDiagnostics.trackJob("models_entity_catalog")
            try {
                val catalog = entityPreviewEngine.loadCatalog(project)
                _uiState.update { st ->
                    if (st.activeProject?.id != project.id) return@update st
                    val keepSel = st.selectedEntityId?.takeIf { id -> catalog.entities.any { it.identifier == id } }
                    st.copy(
                        entityCatalog = catalog,
                        selectedEntityId = keepSel ?: catalog.entities.firstOrNull()?.identifier
                    )
                }
            } finally {
                StudioDiagnostics.finishJob("models_entity_catalog")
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
            val catalog = _uiState.value.scopedAnimationCatalog
            val match = catalog?.playableAnimations?.firstOrNull {
                it.animation.name.equals(animId, ignoreCase = true)
            } ?: catalog?.extraRpBoneMatches?.firstOrNull {
                it.animation.name.equals(animId, ignoreCase = true)
            }
            if (match != null) {
                selectScopedAnimation(match)
            }
        }
    }

    fun fixMissingEntityLink(link: EntityMissingLink) {
        val proj = _uiState.value.activeProject ?: return
        if (link.stubContent.isBlank()) return
        viewModelScope.launch {
            workspaceManager.writeText(proj, link.suggestedPath, link.stubContent)
            animationRepository.invalidate(proj.id)
            dependencyGraphEngine.invalidate(proj.id)
            _uiState.update { it.copy(statusMessage = "Created stub: ${link.suggestedPath}") }
            scanProjectModelAssets(proj)
            loadEntityCatalog(proj)
        }
    }

    fun loadDependencyGraph(project: AddonProject, forceRebuild: Boolean = false) {
        graphLoadJob?.cancel()
        graphLoadJob = viewModelScope.launch {
            StudioDiagnostics.trackJob("models_dep_graph")
            _uiState.update { it.copy(isLoadingGraph = true) }
            try {
                if (forceRebuild) dependencyGraphEngine.invalidate(project.id)
                val graph = dependencyGraphEngine.buildOrGetGraph(project)
                _uiState.update { it.copy(dependencyGraph = graph, isLoadingGraph = false) }
            } finally {
                _uiState.update { it.copy(isLoadingGraph = false) }
                StudioDiagnostics.finishJob("models_dep_graph")
            }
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
            StudioDiagnostics.trackJob("models_scan_assets")
            try {
                val allFiles = workspaceManager.listFiles(project).filter { !it.isDirectory }
                val allPaths = allFiles.map { it.relativePath }
                val rpPrefix = "${project.rpDirName.trimEnd('/')}/"
                val bpPrefix = "${project.bpDirName.trimEnd('/')}/"

                val models = allPaths.filter { p ->
                    val low = p.lowercase()
                    low.endsWith(".geo.json") ||
                        low.endsWith(".bbmodel") ||
                        low.endsWith(".geo.zip") ||
                        (low.endsWith(".zip") && low.contains("/models/"))
                }
                val textures = allPaths.filter {
                    it.endsWith(".png", true) && (it.contains("textures") || it.startsWith(rpPrefix, ignoreCase = true))
                }
                // Show RP animation file paths for quick reference (never mix BP into RP file list)
                val rpAnimPaths = allPaths.filter { p ->
                    !p.startsWith(bpPrefix, ignoreCase = true) &&
                        (p.endsWith(".animation.json", true) || p.contains("/animations/", true)) &&
                        p.endsWith(".json", true)
                }
                entityGeometryTextures = parseClientEntityMappings(project, allPaths, textures)

                val summaries = LinkedHashMap<String, ModelFileSummary>(models.size)
                for (rel in models) {
                    summaries[rel] = buildQuickModelSummary(project, rel)
                }

                // Re-hydrate persisted viewer state for this project
                val savedState = runCatching { settingsDataStore.modelViewerStatesFlow.first()[project.id] }.getOrNull()
                if (savedState != null) {
                    rememberedManualTextures.putAll(savedState.textureByModel)
                    rememberedAnimations.putAll(savedState.animationByModel)
                }

                _uiState.update { st ->
                    if (st.activeProject?.id != project.id) return@update st
                    st.copy(
                        modelFiles = models,
                        modelSummaries = summaries,
                        textureFiles = textures,
                        animationFiles = rpAnimPaths,
                        activeControllerStates = if (savedState?.controllerStates?.isNotEmpty() == true) {
                            savedState.controllerStates
                        } else st.activeControllerStates
                    )
                }

                val currentModel = _uiState.value.selectedModelPath
                val targetModel = when {
                    currentModel != null && currentModel in models -> currentModel
                    savedState?.selectedModelPath != null && savedState.selectedModelPath in models -> savedState.selectedModelPath
                    models.isNotEmpty() -> models.first()
                    else -> null
                }

                if (targetModel != null && targetModel != currentModel) {
                    withContext(Dispatchers.Main) {
                        loadModelFile(targetModel)
                    }
                } else {
                    autoResolveTextureForCurrentModel()
                    refreshScopedAnimations(project, _uiState.value.selectedGeometryId, _uiState.value.geometry)
                }
            } finally {
                StudioDiagnostics.finishJob("models_scan_assets")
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
            StudioDiagnostics.trackJob("models_load_geo")
            try {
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
                persistViewerSelection(proj.id) { it.copy(selectedModelPath = relativePath) }

                if (!skipAutoTexture) {
                    autoResolveTextureForCurrentModel()
                }
                refreshScopedAnimations(proj, res.selectedGeometryId ?: res.geometry?.identifier, res.geometry)
            } finally {
                _uiState.update { it.copy(isLoadingModel = false) }
                StudioDiagnostics.finishJob("models_load_geo")
            }
        }
    }

    private fun refreshScopedAnimations(
        project: AddonProject,
        geometryId: String?,
        geometry: ModelGeometry?
    ) {
        animRefreshJob?.cancel()
        animRefreshJob = viewModelScope.launch {
            StudioDiagnostics.trackJob("models_scoped_anims")
            try {
                val boneNames = geometry?.bones?.map { it.name }?.toSet().orEmpty()
                val catalog = animationRepository.getAnimationsForModel(project, geometryId, boneNames)
                if (_uiState.value.activeProject?.id != project.id) return@launch

                val modelPath = _uiState.value.selectedModelPath
                val remembered = modelPath?.let { rememberedAnimations[it] }
                val restoredItem = if (remembered != null) {
                    (catalog.playableAnimations + catalog.extraRpBoneMatches).firstOrNull {
                        it.filePath == remembered.first && it.animation.name == remembered.second
                    }
                } else null

                val initialCtrlStates = _uiState.value.activeControllerStates.toMutableMap()
                catalog.linkedControllers.forEach { grp ->
                    if (grp.controller.id !in initialCtrlStates) {
                        initialCtrlStates[grp.controller.id] = grp.controller.initialState
                    }
                }

                val playableModels = catalog.playableAnimations.map { it.animation }
                val matchedIdx = if (restoredItem != null) {
                    catalog.playableAnimations.indexOfFirst { it.stableKey == restoredItem.stableKey }
                } else -1

                val rawAnim = restoredItem?.filePath?.let { fp ->
                    withContext(Dispatchers.IO) {
                        val f = workspaceManager.resolveSafe(project, fp)
                        if (f.exists() && f.length() <= 1024 * 1024) runCatching { f.readText() }.getOrNull() else null
                    }
                }

                activeBlendAnimation = restoredItem?.animation
                prevBlendAnimation = null
                currentBlendWeight = 1f
                currentRenderAnimTimeSec = 0f
                _animTimeFlow.value = 0f
                if (restoredItem == null) {
                    playbackJob?.cancel()
                }
                pushAnimToRenderer()

                _uiState.update { st ->
                    if (st.activeProject?.id != project.id) return@update st
                    st.copy(
                        scopedAnimationCatalog = catalog,
                        animations = playableModels,
                        activeScopedAnimation = restoredItem,
                        activeAnimationIndex = matchedIdx,
                        selectedAnimationPath = restoredItem?.filePath,
                        rawAnimationJson = rawAnim,
                        activeControllerStates = initialCtrlStates,
                        animLoop = restoredItem?.animation?.loopMode == AnimationLoopMode.LOOP || restoredItem == null,
                        animTimeSec = 0f,
                        isPlaying = if (restoredItem == null) false else st.isPlaying
                    )
                }
            } finally {
                StudioDiagnostics.finishJob("models_scoped_anims")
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
            _uiState.value.activeProject?.let { proj ->
                refreshScopedAnimations(proj, res.selectedGeometryId ?: res.geometry?.identifier, res.geometry)
            }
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

        val manualPath = modelKey?.let { rememberedManualTextures[it] }?.takeIf { it in state.textureFiles }
        if (manualPath != null) {
            selectTextureInternal(manualPath, TextureProvenance.MANUAL, "Remembered manual pick")
            return
        }

        val mapped = if (geoId != null) {
            entityGeometryTextures[geoId]
                ?: entityGeometryTextures.entries.firstOrNull { (k, _) ->
                    k.equals(geoId, ignoreCase = true) || k.substringBefore(':').equals(geoId.substringBefore(':'), ignoreCase = true)
                }?.value
                ?: emptyList()
        } else emptyList()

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
                animationRepository.invalidate(proj.id)
                refreshScopedAnimations(proj, res.selectedGeometryId ?: res.geometry?.identifier, res.geometry)
            }
            _uiState.update { it.copy(statusMessage = msg) }
        }
    }

    fun selectTexture(relativePath: String) {
        val proj = _uiState.value.activeProject
        _uiState.value.selectedModelPath?.let { modelKey ->
            rememberedManualTextures[modelKey] = relativePath
            if (proj != null) {
                persistViewerSelection(proj.id) { st ->
                    st.copy(textureByModel = st.textureByModel + (modelKey to relativePath))
                }
            }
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
        val needBlockbenchUrl = _uiState.value.useBlockbenchMode
        viewModelScope.launch(Dispatchers.IO) {
            val dataUrl = if (needBlockbenchUrl && proj != null) {
                encodePngDataUrl(proj, relativePath)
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

    private fun encodePngDataUrl(project: AddonProject, relativePath: String): String? {
        val file = workspaceManager.resolveSafe(project, relativePath)
        return if (file.exists() && file.length() <= 4L * 1024 * 1024) {
            runCatching { "data:image/png;base64," + Base64.encodeToString(file.readBytes(), Base64.NO_WRAP) }.getOrNull()
        } else null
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
                _uiState.value.selectedModelPath?.let { modelKey ->
                    rememberedManualTextures[modelKey] = destPath
                    persistViewerSelection(proj.id) { st ->
                        st.copy(textureByModel = st.textureByModel + (modelKey to destPath))
                    }
                }
                val dataUrl = if (_uiState.value.useBlockbenchMode && bytes.size <= 4 * 1024 * 1024) {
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
        val proj = _uiState.value.activeProject
        _uiState.value.selectedModelPath?.let { modelKey ->
            rememberedManualTextures.remove(modelKey)
            if (proj != null) {
                persistViewerSelection(proj.id) { st ->
                    st.copy(textureByModel = st.textureByModel - modelKey)
                }
            }
        }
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

    fun selectScopedAnimation(item: ScopedModelAnimation?) {
        val proj = _uiState.value.activeProject
        val prevAnim = activeBlendAnimation
        val prevTime = currentRenderAnimTimeSec
        val overridePrev = item?.animation?.overridePreviousAnimation == true

        if (item == null) {
            _uiState.value.selectedModelPath?.let { modelKey ->
                rememberedAnimations.remove(modelKey)
                if (proj != null) {
                    persistViewerSelection(proj.id) { st ->
                        st.copy(animationByModel = st.animationByModel - modelKey)
                    }
                }
            }
            playbackJob?.cancel()
            activeBlendAnimation = null
            currentRenderAnimTimeSec = 0f
            _animTimeFlow.value = 0f
            startCrossfadeFrom(if (!overridePrev) prevAnim else null, prevTime)
            _uiState.update {
                it.copy(
                    activeScopedAnimation = null,
                    activeAnimationIndex = -1,
                    selectedAnimationPath = null,
                    rawAnimationJson = null,
                    animTimeSec = 0f,
                    isPlaying = false
                )
            }
            return
        }

        if (item.category == AnimationSourceCategory.BP_SERVER_SIDE) {
            // Never play BP animations on the client 3D viewer; open JSON in editor instead
            openFileInCode(item.filePath, 1)
            return
        }

        _uiState.value.selectedModelPath?.let { modelKey ->
            rememberedAnimations[modelKey] = item.filePath to item.animation.name
            if (proj != null) {
                persistViewerSelection(proj.id) { st ->
                    st.copy(animationByModel = st.animationByModel + (modelKey to (item.filePath to item.animation.name)))
                }
            }
        }

        val catalog = _uiState.value.scopedAnimationCatalog
        val idxInPlayable = catalog?.playableAnimations?.indexOfFirst { it.stableKey == item.stableKey } ?: -1

        activeBlendAnimation = item.animation
        currentRenderAnimTimeSec = 0f
        _animTimeFlow.value = 0f
        startCrossfadeFrom(if (!overridePrev) prevAnim else null, prevTime)

        _uiState.update { st ->
            st.copy(
                activeScopedAnimation = item,
                activeAnimationIndex = idxInPlayable,
                selectedAnimationPath = item.filePath,
                animLoop = item.animation.loopMode == AnimationLoopMode.LOOP,
                animTimeSec = 0f,
                isPlaying = st.isPlaying
            )
        }

        if (proj != null) {
            viewModelScope.launch(Dispatchers.IO) {
                val f = workspaceManager.resolveSafe(proj, item.filePath)
                val raw = if (f.exists() && f.length() <= 1024 * 1024) runCatching { f.readText() }.getOrNull() else null
                _uiState.update { st ->
                    if (st.activeScopedAnimation?.stableKey == item.stableKey) st.copy(rawAnimationJson = raw) else st
                }
            }
        }
    }

    fun selectControllerState(controllerId: String, stateName: String) {
        val state = _uiState.value
        val catalog = state.scopedAnimationCatalog ?: return
        val group = catalog.linkedControllers.firstOrNull { it.controller.id == controllerId } ?: return
        val stSpec = group.controller.states[stateName] ?: return

        val nextCtrlMap = state.activeControllerStates.toMutableMap().apply { put(controllerId, stateName) }
        _uiState.update { it.copy(activeControllerStates = nextCtrlMap) }
        state.activeProject?.let { proj ->
            persistViewerSelection(proj.id) { it.copy(controllerStates = nextCtrlMap) }
        }

        val molangCtx = MolangContext(animTime = currentRenderAnimTimeSec)
        synchronized(sharedMolangVars) {
            molangCtx.variables.putAll(sharedMolangVars)
        }

        // Find first state animation entry whose condition evaluates true (or unconditional)
        val chosenEntry = stSpec.animations.firstOrNull { (_, cond) ->
            cond.isNullOrBlank() || MolangEvaluator.evaluate(cond, molangCtx) != 0f
        } ?: stSpec.animations.firstOrNull()

        if (chosenEntry != null) {
            val animAlias = chosenEntry.first
            val targetAnimId = group.animShortKeyToId[animAlias] ?: animAlias
            val match = (catalog.playableAnimations + catalog.extraRpBoneMatches).firstOrNull {
                it.animation.name.equals(targetAnimId, ignoreCase = true) ||
                    it.shortKey?.equals(animAlias, ignoreCase = true) == true
            }
            if (match != null) {
                selectScopedAnimation(match)
                if (!_uiState.value.isPlaying) togglePlayAnimation()
            }
        }
    }

    private fun startCrossfadeFrom(previous: ModelAnimation?, prevTime: Float) {
        blendJob?.cancel()
        if (previous == null) {
            prevBlendAnimation = null
            currentBlendWeight = 1f
            pushAnimToRenderer()
            return
        }
        prevBlendAnimation = previous
        prevBlendTimeSec = prevTime
        currentBlendWeight = 0f
        pushAnimToRenderer()
        blendJob = viewModelScope.launch {
            val durationMs = 200L
            val startMs = System.currentTimeMillis()
            while (isActive) {
                val elapsed = System.currentTimeMillis() - startMs
                val w = (elapsed.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                currentBlendWeight = w
                attachedRenderer?.blendWeight = w
                if (w >= 1f) break
                delay(16)
            }
            prevBlendAnimation = null
            currentBlendWeight = 1f
            pushAnimToRenderer()
        }
    }

    fun selectAnimationIndex(index: Int) {
        if (index < 0) {
            selectScopedAnimation(null)
            return
        }
        val catalog = _uiState.value.scopedAnimationCatalog
        val scoped = catalog?.playableAnimations?.getOrNull(index)
        if (scoped != null) {
            selectScopedAnimation(scoped)
        } else {
            val rawAnim = _uiState.value.animations.getOrNull(index) ?: return
            activeBlendAnimation = rawAnim
            currentRenderAnimTimeSec = 0f
            _animTimeFlow.value = 0f
            pushAnimToRenderer()
            _uiState.update { it.copy(activeAnimationIndex = index, animTimeSec = 0f) }
        }
    }

    fun toggleAnimLoop() = _uiState.update { it.copy(animLoop = !it.animLoop) }

    fun togglePlayAnimation() {
        if (_uiState.value.activeScopedAnimation == null && _uiState.value.activeAnimationIndex < 0) {
            val first = _uiState.value.scopedAnimationCatalog?.playableAnimations?.firstOrNull()
            if (first != null) {
                selectScopedAnimation(first)
            } else if (_uiState.value.animations.isNotEmpty()) {
                selectAnimationIndex(0)
            }
        }
        val animNow = activeBlendAnimation
            ?: _uiState.value.activeScopedAnimation?.animation
            ?: _uiState.value.animations.getOrNull(_uiState.value.activeAnimationIndex)
        if (animNow == null) {
            _uiState.update { it.copy(isPlaying = false) }
            return
        }

        val next = !_uiState.value.isPlaying
        _uiState.update { it.copy(isPlaying = next) }
        playbackJob?.cancel()
        if (next) {
            // Restart from 0 if scrubbing was at the very end of a one-shot/hold clip
            val lenStart = animNow.lengthSeconds.coerceAtLeast(0.1f)
            if (currentRenderAnimTimeSec >= lenStart && !_uiState.value.animLoop && animNow.loopMode != AnimationLoopMode.LOOP) {
                currentRenderAnimTimeSec = 0f
                _animTimeFlow.value = 0f
            }
            playbackJob = viewModelScope.launch {
                var lastNs = System.nanoTime()
                var lastUiPushMs = 0L
                while (isActive) {
                    delay(16)
                    val nowNs = System.nanoTime()
                    val dt = ((nowNs - lastNs) / 1_000_000_000f).coerceIn(0f, 0.08f)
                    lastNs = nowNs

                    val s = _uiState.value
                    val anim = activeBlendAnimation
                        ?: s.activeScopedAnimation?.animation
                        ?: s.animations.getOrNull(s.activeAnimationIndex)
                        ?: break
                    val len = anim.lengthSeconds.coerceAtLeast(0.1f)
                    val speed = s.animSpeed
                    val advanced = currentRenderAnimTimeSec + dt * speed
                    val shouldLoop = s.animLoop || anim.loopMode == AnimationLoopMode.LOOP

                    if (shouldLoop) {
                        currentRenderAnimTimeSec = advanced % len
                        attachedRenderer?.animationTimeSec = currentRenderAnimTimeSec
                    } else if (advanced >= len) {
                        val finalTime = if (anim.loopMode == AnimationLoopMode.HOLD_ON_LAST_FRAME) len else 0f
                        currentRenderAnimTimeSec = finalTime
                        attachedRenderer?.animationTimeSec = finalTime
                        _animTimeFlow.value = finalTime
                        _uiState.update { it.copy(animTimeSec = finalTime, isPlaying = false) }
                        break
                    } else {
                        currentRenderAnimTimeSec = advanced
                        attachedRenderer?.animationTimeSec = advanced
                    }

                    val nowMs = System.currentTimeMillis()
                    if (nowMs - lastUiPushMs >= 66L) { // ~15fps for Compose Slider without 60fps UiState churn
                        lastUiPushMs = nowMs
                        _animTimeFlow.value = currentRenderAnimTimeSec
                    }
                }
            }
        } else {
            _animTimeFlow.value = currentRenderAnimTimeSec
            _uiState.update { it.copy(animTimeSec = currentRenderAnimTimeSec) }
        }
    }

    fun setAnimTime(t: Float) {
        currentRenderAnimTimeSec = t
        _animTimeFlow.value = t
        attachedRenderer?.animationTimeSec = t
        _uiState.update { it.copy(animTimeSec = t) }
    }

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
    fun setUnsavedBlockbenchEdits(dirty: Boolean) = _uiState.update { it.copy(hasUnsavedBlockbenchEdits = dirty) }

    fun setBlockbenchMode(enabled: Boolean) {
        _uiState.update { it.copy(useBlockbenchMode = enabled) }
        if (enabled && _uiState.value.selectedTextureDataUrl == null) {
            val proj = _uiState.value.activeProject ?: return
            val tex = _uiState.value.selectedTexturePath ?: return
            viewModelScope.launch(Dispatchers.IO) {
                val url = encodePngDataUrl(proj, tex)
                if (url != null) {
                    _uiState.update { it.copy(selectedTextureDataUrl = url) }
                }
            }
        }
    }

    private fun persistViewerSelection(
        projectId: String,
        updater: (com.example.core.datastore.SavedModelViewerState) -> com.example.core.datastore.SavedModelViewerState
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { settingsDataStore.updateModelViewerState(projectId, updater) }
        }
    }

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
            animationRepository.invalidate(proj.id)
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
            animationRepository.invalidate(proj.id)
            _uiState.update {
                it.copy(
                    selectedAnimationPath = path,
                    rawAnimationJson = animJson,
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
                    selectedTextureDataUrl = if (it.useBlockbenchMode) dataUrl else null,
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
        blendJob?.cancel()
        modelLoadJob?.cancel()
        scanJob?.cancel()
        animRefreshJob?.cancel()
        entityLoadJob?.cancel()
        graphLoadJob?.cancel()
        StudioDiagnostics.uiResetHandlers.remove("models_viewer")
        StudioDiagnostics.workerRestartHandlers.remove("models_viewer")
        StudioDiagnostics.cacheTrimHandlers.remove("models_viewer")
        super.onCleared()
    }
}
