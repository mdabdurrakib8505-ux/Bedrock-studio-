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
import com.example.feature.viewer.AnimatedGifEncoder
import com.example.feature.viewer.BakedModelMesh
import com.example.feature.viewer.BedrockModelParser
import com.example.feature.viewer.DecodedTexturePayload
import com.example.feature.viewer.ViewerBackgroundPreset
import com.example.feature.viewer.ViewerDisplayMode
import com.example.feature.viewer.ViewerStatsSnapshot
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

data class ResolvedEntityTexture(
    val layerName: String,
    val relativePath: String
)

data class ModelsUiState(
    val activeProject: AddonProject? = null,
    val modelFiles: List<String> = emptyList(),
    val textureFiles: List<String> = emptyList(),
    val recommendedTextures: List<ResolvedEntityTexture> = emptyList(),
    val animationFiles: List<String> = emptyList(),
    val selectedModelPath: String? = null,
    val selectedTexturePath: String? = null,
    val customTextureUriString: String? = null,
    val selectedTextureDataUrl: String? = null,
    val selectedAnimationPath: String? = null,
    val rawAnimationJson: String? = null,
    val rawModelJson: String = ProjectTemplates.sampleEntityGeoJson(),
    val isLoadingModel: Boolean = false,
    val geometry: ModelGeometry? = null,
    val bakedMesh: BakedModelMesh? = null,
    val availableGeometries: List<String> = emptyList(),
    val selectedGeometryId: String? = null,
    val totalCubesInSource: Int = 0,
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
    val showStatsHud: Boolean = true,
    val stats: ViewerStatsSnapshot = ViewerStatsSnapshot(),
    val cameraResetToken: Int = 0,
    val animations: List<ModelAnimation> = emptyList(),
    val activeAnimationIndex: Int = 0,
    val animTimeSec: Float = 0f,
    val animSpeed: Float = 1f,
    val animLoop: Boolean = true,
    val isPlaying: Boolean = false,
    val useBlockbenchMode: Boolean = false,
    val hasUnsavedBlockbenchEdits: Boolean = false,
    val statusMessage: String? = null
)

@HiltViewModel
class ModelsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val workspaceManager: ProjectWorkspaceManager,
    private val modelParser: BedrockModelParser,
    private val sharedState: StudioSharedState,
    private val json: Json
) : ViewModel() {

    private val _uiState = MutableStateFlow(ModelsUiState())
    val uiState: StateFlow<ModelsUiState> = _uiState.asStateFlow()

    private var playbackJob: Job? = null
    private var modelLoadJob: Job? = null
    private val prettyJson = Json { prettyPrint = true }

    // Parsed RP entity definitions: geometryId -> list of ResolvedEntityTexture
    private var entityGeometryTextures: Map<String, List<ResolvedEntityTexture>> = emptyMap()

    init {
        parseRawJson(_uiState.value.rawModelJson)

        viewModelScope.launch {
            sharedState.activeProjectFlow.collect { proj ->
                _uiState.update { it.copy(activeProject = proj) }
                if (proj != null) scanProjectModelAssets(proj)
            }
        }

        viewModelScope.launch {
            sharedState.openModelEvents.collect { req ->
                loadModelFile(req.relativePath)
            }
        }
    }

    fun scanProjectModelAssets(project: AddonProject) {
        viewModelScope.launch(Dispatchers.IO) {
            val allFiles = workspaceManager.listFiles(project).filter { !it.isDirectory }
            val models = allFiles.map { it.relativePath }.filter {
                it.endsWith(".geo.json", true) || it.endsWith(".bbmodel", true)
            }
            val textures = allFiles.map { it.relativePath }.filter {
                it.endsWith(".png", true) && (it.contains("textures") || it.contains(project.rpDirName))
            }
            val anims = allFiles.map { it.relativePath }.filter {
                it.endsWith(".animation.json", true) || it.contains("/animations/")
            }
            entityGeometryTextures = parseClientEntityMappings(project, allFiles.map { it.relativePath }, textures)

            _uiState.update {
                it.copy(
                    modelFiles = models,
                    textureFiles = textures,
                    animationFiles = anims
                )
            }
            if (_uiState.value.selectedModelPath == null && models.isNotEmpty()) {
                loadModelFile(models.first())
            } else {
                autoResolveTextureForCurrentModel()
            }
            if (_uiState.value.selectedAnimationPath == null && anims.isNotEmpty()) {
                loadAnimationFile(anims.first())
            }
        }
    }

    private fun parseClientEntityMappings(
        project: AddonProject,
        allPaths: List<String>,
        pngPaths: List<String>
    ): Map<String, List<ResolvedEntityTexture>> {
        val out = LinkedHashMap<String, MutableList<ResolvedEntityTexture>>()
        val entityJsonFiles = allPaths.filter {
            it.contains("${project.rpDirName}/entity/", ignoreCase = true) && it.endsWith(".json", ignoreCase = true)
        }
        for (relPath in entityJsonFiles) {
            runCatching {
                val raw = workspaceManager.resolveSafe(project, relPath).readText()
                val root = json.parseToJsonElement(raw).jsonObject
                val clientEntity = root["minecraft:client_entity"]?.jsonObject ?: return@runCatching
                val desc = clientEntity["description"]?.jsonObject ?: return@runCatching
                val geoIds = desc["geometry"]?.jsonObject?.values
                    ?.mapNotNull { runCatching { it.jsonPrimitive.content }.getOrNull() }
                    ?: emptyList()
                val texEntries = desc["textures"]?.jsonObject?.entries
                    ?.mapNotNull { (layer, el) ->
                        val texRef = runCatching { el.jsonPrimitive.content }.getOrNull() ?: return@mapNotNull null
                        val resolved = resolveRpTexturePath(project, texRef, pngPaths) ?: return@mapNotNull null
                        ResolvedEntityTexture(layer, resolved)
                    } ?: emptyList()

                if (texEntries.isNotEmpty()) {
                    for (gId in geoIds) {
                        out.getOrPut(gId) { mutableListOf() }.addAll(texEntries)
                    }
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
        val clean = texRef.removePrefix("./").removeSuffix(".png")
        val direct = "${project.rpDirName}/$clean.png"
        if (pngPaths.any { it.equals(direct, ignoreCase = true) }) {
            return pngPaths.first { it.equals(direct, ignoreCase = true) }
        }
        val stem = clean.substringAfterLast('/')
        return pngPaths.firstOrNull {
            it.substringAfterLast('/').removeSuffix(".png").equals(stem, ignoreCase = true)
        } ?: pngPaths.firstOrNull { it.contains(clean, ignoreCase = true) }
    }

    fun loadModelFile(relativePath: String, targetGeometryId: String? = null) {
        val proj = _uiState.value.activeProject ?: return
        modelLoadJob?.cancel()
        modelLoadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    selectedModelPath = relativePath,
                    selectedGeometryId = targetGeometryId,
                    isLoadingModel = true,
                    glError = null
                )
            }
            val file = workspaceManager.resolveSafe(proj, relativePath)
            val simplified = _uiState.value.simplifiedView
            val (res, smallRawText) = withContext(Dispatchers.IO) {
                val parsed = modelParser.parseGeometryFile(file, targetGeometryId, simplified)
                // Only read full raw text into state for modest files (< 2 MB) to avoid heap bloat; Blockbench uses it when needed
                val rawSnippet = if (file.exists() && file.length() <= 2L * 1024 * 1024) {
                    runCatching { file.readText() }.getOrElse { "" }
                } else ""
                parsed to rawSnippet
            }
            applyParsedModelResult(
                res = res,
                rawText = smallRawText.ifBlank { _uiState.value.rawModelJson },
                resetCam = true
            )
            autoResolveTextureForCurrentModel()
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
        val geoId = state.selectedGeometryId ?: state.geometry?.identifier
        val mapped = if (geoId != null) entityGeometryTextures[geoId].orEmpty() else emptyList()

        val modelStem = state.selectedModelPath
            ?.substringAfterLast('/')
            ?.removeSuffix(".geo.json")
            ?.removeSuffix(".bbmodel")
            ?.lowercase()
        val stemMatches = if (!modelStem.isNullOrBlank()) {
            state.textureFiles.filter {
                it.substringAfterLast('/').removeSuffix(".png").lowercase().contains(modelStem)
            }.map { ResolvedEntityTexture("stem", it) }
        } else emptyList()

        val combined = (mapped + stemMatches).distinctBy { it.relativePath }
        val shouldAutoSelect = state.customTextureUriString == null &&
            (state.selectedTexturePath == null || !state.textureFiles.contains(state.selectedTexturePath) || combined.isNotEmpty())
        val autoPath = when {
            combined.isNotEmpty() && (state.selectedTexturePath == null || combined.none { it.relativePath == state.selectedTexturePath }) ->
                combined.first().relativePath
            state.selectedTexturePath != null && state.textureFiles.contains(state.selectedTexturePath) ->
                state.selectedTexturePath
            else -> state.textureFiles.firstOrNull()
        }

        _uiState.update { it.copy(recommendedTextures = combined) }
        if (shouldAutoSelect && autoPath != null && autoPath != state.selectedTexturePath) {
            selectTexture(autoPath)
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
            if (proj != null && path != null) {
                workspaceManager.writeText(proj, path, updatedJson)
            }
            _uiState.update { it.copy(statusMessage = msg) }
        }
    }

    fun selectTexture(relativePath: String) {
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
                    selectedTextureDataUrl = dataUrl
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
                val dataUrl = if (bytes.size <= 4 * 1024 * 1024) {
                    "data:image/png;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
                } else null
                _uiState.update {
                    it.copy(
                        selectedTexturePath = destPath,
                        customTextureUriString = null,
                        selectedTextureDataUrl = dataUrl,
                        statusMessage = "Loaded custom texture into $destPath"
                    )
                }
                scanProjectModelAssets(proj)
            } else {
                _uiState.update {
                    it.copy(
                        selectedTexturePath = null,
                        customTextureUriString = uri.toString(),
                        statusMessage = "Loaded texture from device"
                    )
                }
            }
        }
    }

    fun clearSelectedTexture() {
        _uiState.update {
            it.copy(
                selectedTexturePath = null,
                customTextureUriString = null,
                selectedTextureDataUrl = null
            )
        }
    }

    /**
     * Thread-safe texture decoder called on GL thread whenever texture changes OR EGL context recreates.
     * Downsamples textures larger than [maxTexDim] (e.g. 2048px) using `inJustDecodeBounds`.
     */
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

    fun loadAnimationFile(relativePath: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            val file = workspaceManager.resolveSafe(proj, relativePath)
            val parsed = withContext(Dispatchers.IO) {
                modelParser.parseAnimationsFile(file)
            }
            val raw = if (file.exists() && file.length() <= 1024 * 1024) file.readText() else null
            _uiState.update {
                it.copy(
                    selectedAnimationPath = relativePath,
                    rawAnimationJson = raw,
                    animations = parsed,
                    activeAnimationIndex = 0,
                    animTimeSec = 0f
                )
            }
        }
    }

    fun selectAnimationIndex(index: Int) {
        _uiState.update {
            it.copy(
                activeAnimationIndex = index.coerceIn(0, (it.animations.size - 1).coerceAtLeast(0)),
                animTimeSec = 0f
            )
        }
    }

    fun toggleAnimLoop() = _uiState.update { it.copy(animLoop = !it.animLoop) }

    fun togglePlayAnimation() {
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
                    val anim = s.animations.getOrNull(s.activeAnimationIndex)
                    val len = anim?.lengthSeconds?.coerceAtLeast(0.1f) ?: 2f
                    val advanced = s.animTimeSec + dt * s.animSpeed
                    val loop = anim?.loop ?: s.animLoop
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
    fun toggleStatsHud() = _uiState.update { it.copy(showStatsHud = !it.showStatsHud) }
    fun triggerResetCamera() = _uiState.update { it.copy(cameraResetToken = it.cameraResetToken + 1) }
    fun updateStats(snapshot: ViewerStatsSnapshot) = _uiState.update { it.copy(stats = snapshot) }
    fun setGlError(err: String?) = _uiState.update { it.copy(glError = err) }
    fun setBlockbenchMode(enabled: Boolean) = _uiState.update { it.copy(useBlockbenchMode = enabled) }
    fun setUnsavedBlockbenchEdits(dirty: Boolean) = _uiState.update { it.copy(hasUnsavedBlockbenchEdits = dirty) }

    private fun modelBaseName(): String {
        val selected = _uiState.value.selectedModelPath?.substringAfterLast('/')
            ?.removeSuffix(".geo.json")?.removeSuffix(".bbmodel")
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
        super.onCleared()
    }
}
