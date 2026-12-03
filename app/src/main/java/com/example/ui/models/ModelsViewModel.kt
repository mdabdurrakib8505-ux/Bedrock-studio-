package com.example.ui.models

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.model.AddonProject
import com.example.core.model.ModelAnimation
import com.example.core.model.ModelGeometry
import com.example.data.workspace.ProjectTemplates
import com.example.data.workspace.ProjectWorkspaceManager
import com.example.feature.viewer.AnimatedGifEncoder
import com.example.feature.viewer.BedrockModelParser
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
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import javax.inject.Inject

data class ModelsUiState(
    val activeProject: AddonProject? = null,
    val modelFiles: List<String> = emptyList(),
    val textureFiles: List<String> = emptyList(),
    val animationFiles: List<String> = emptyList(),
    val selectedModelPath: String? = null,
    val selectedTexturePath: String? = null,
    val selectedTextureDataUrl: String? = null,
    val selectedAnimationPath: String? = null,
    val rawAnimationJson: String? = null,
    val rawModelJson: String = ProjectTemplates.sampleEntityGeoJson(),
    val geometry: ModelGeometry? = null,
    val parseError: String? = null,
    val parseErrorLine: Int = 1,
    val selectedBoneIndex: Int = 0,
    val selectedCubeIndex: Int = 0,
    val wireframe: Boolean = false,
    val showGrid: Boolean = true,
    val showSteveRef: Boolean = false,
    val animations: List<ModelAnimation> = emptyList(),
    val activeAnimationIndex: Int = 0,
    val animTimeSec: Float = 0f,
    val animSpeed: Float = 1f,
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
    private val prettyJson = Json { prettyPrint = true }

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
        viewModelScope.launch {
            val allFiles = workspaceManager.listFiles(project).filter { !it.isDirectory }
            val models = allFiles.map { it.relativePath }.filter {
                it.endsWith(".geo.json", true) || it.endsWith(".bbmodel", true)
            }
            val textures = allFiles.map { it.relativePath }.filter {
                it.endsWith(".png", true) && it.contains("textures")
            }
            val anims = allFiles.map { it.relativePath }.filter {
                it.endsWith(".animation.json", true) || it.contains("/animations/")
            }
            _uiState.update {
                it.copy(
                    modelFiles = models,
                    textureFiles = textures,
                    animationFiles = anims
                )
            }
            if (_uiState.value.selectedModelPath == null && models.isNotEmpty()) {
                loadModelFile(models.first())
            }
            if (_uiState.value.selectedTexturePath == null && textures.isNotEmpty()) {
                selectTexture(textures.first())
            }
            if (_uiState.value.selectedAnimationPath == null && anims.isNotEmpty()) {
                loadAnimationFile(anims.first())
            }
        }
    }

    fun loadModelFile(relativePath: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            val text = workspaceManager.readText(proj, relativePath)
            _uiState.update { it.copy(selectedModelPath = relativePath, rawModelJson = text) }
            parseRawJson(text)
        }
    }

    fun parseRawJson(raw: String) {
        val res = modelParser.parseGeometry(raw)
        _uiState.update {
            it.copy(
                rawModelJson = raw,
                geometry = res.geometry,
                parseError = res.errorMessage,
                parseErrorLine = res.errorLine,
                selectedBoneIndex = 0,
                selectedCubeIndex = 0
            )
        }
    }

    fun selectBone(boneIndex: Int) {
        _uiState.update { it.copy(selectedBoneIndex = boneIndex, selectedCubeIndex = 0) }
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
        parseRawJson(updatedJson)
        val proj = _uiState.value.activeProject
        val path = _uiState.value.selectedModelPath
        if (proj != null && path != null) {
            viewModelScope.launch {
                workspaceManager.writeText(proj, path, updatedJson)
                _uiState.update { it.copy(statusMessage = msg) }
            }
        }
    }

    fun selectTexture(relativePath: String) {
        val proj = _uiState.value.activeProject
        viewModelScope.launch(Dispatchers.IO) {
            val dataUrl = if (proj != null) {
                val file = workspaceManager.resolveSafe(proj, relativePath)
                if (file.exists()) {
                    "data:image/png;base64," + Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
                } else null
            } else null
            _uiState.update { it.copy(selectedTexturePath = relativePath, selectedTextureDataUrl = dataUrl) }
        }
    }

    fun loadTextureBitmap(): android.graphics.Bitmap? {
        val proj = _uiState.value.activeProject ?: return null
        val texPath = _uiState.value.selectedTexturePath ?: return null
        val file = workspaceManager.resolveSafe(proj, texPath)
        return if (file.exists()) BitmapFactory.decodeFile(file.absolutePath) else null
    }

    fun loadAnimationFile(relativePath: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            val raw = workspaceManager.readText(proj, relativePath)
            val parsed = modelParser.parseAnimations(raw)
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

    fun togglePlayAnimation() {
        val next = !_uiState.value.isPlaying
        _uiState.update { it.copy(isPlaying = next) }
        playbackJob?.cancel()
        if (next) {
            playbackJob = viewModelScope.launch {
                while (true) {
                    delay(33)
                    val s = _uiState.value
                    val anim = s.animations.getOrNull(s.activeAnimationIndex)
                    val len = anim?.lengthSeconds?.coerceAtLeast(0.1f) ?: 2f
                    val nextTime = (s.animTimeSec + 0.033f * s.animSpeed) % len
                    _uiState.update { it.copy(animTimeSec = nextTime) }
                }
            }
        }
    }

    fun setAnimTime(t: Float) = _uiState.update { it.copy(animTimeSec = t) }
    fun setAnimSpeed(spd: Float) = _uiState.update { it.copy(animSpeed = spd) }
    fun toggleWireframe() = _uiState.update { it.copy(wireframe = !it.wireframe) }
    fun toggleGrid() = _uiState.update { it.copy(showGrid = !it.showGrid) }
    fun toggleSteveRef() = _uiState.update { it.copy(showSteveRef = !it.showSteveRef) }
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
            if (!isBbModel) parseRawJson(jsonStr)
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
                    selectedTextureDataUrl = dataUrl,
                    statusMessage = "Exported texture to $path"
                )
            }
            scanProjectModelAssets(proj)
        }
    }

    fun saveScreenshotBitmap(bmp: android.graphics.Bitmap, onReady: (File) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val out = File(workspaceManager.exportsDir, "model_render_${System.currentTimeMillis()}.png")
            out.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            _uiState.update { it.copy(statusMessage = "Screenshot saved: ${out.name}") }
            onReady(out)
        }
    }

    fun exportTurntableGif(frames: List<android.graphics.Bitmap>, onReady: (File) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val out = File(workspaceManager.exportsDir, "turntable_${System.currentTimeMillis()}.gif")
            out.outputStream().use { AnimatedGifEncoder().encodeTurntable(frames, 120, it) }
            _uiState.update { it.copy(statusMessage = "Turntable GIF exported: ${out.name}") }
            onReady(out)
        }
    }

    fun clearStatus() = _uiState.update { it.copy(statusMessage = null) }
}
