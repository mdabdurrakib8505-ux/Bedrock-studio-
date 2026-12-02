package com.example.ui.models

import android.content.Context
import android.graphics.BitmapFactory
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
import java.io.File
import javax.inject.Inject

data class ModelsUiState(
    val activeProject: AddonProject? = null,
    val modelFiles: List<String> = emptyList(),
    val textureFiles: List<String> = emptyList(),
    val animationFiles: List<String> = emptyList(),
    val selectedModelPath: String? = null,
    val selectedTexturePath: String? = null,
    val selectedAnimationPath: String? = null,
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
    val statusMessage: String? = null
)

@HiltViewModel
class ModelsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val workspaceManager: ProjectWorkspaceManager,
    private val modelParser: BedrockModelParser,
    private val sharedState: StudioSharedState
) : ViewModel() {

    private val _uiState = MutableStateFlow(ModelsUiState())
    val uiState: StateFlow<ModelsUiState> = _uiState.asStateFlow()

    private var playbackJob: Job? = null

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
            parseRawJson(updatedJson)
            val proj = state.activeProject
            val path = state.selectedModelPath
            if (proj != null && path != null) {
                viewModelScope.launch {
                    workspaceManager.writeText(proj, path, updatedJson)
                }
            }
        }.onFailure { err ->
            _uiState.update { it.copy(statusMessage = err.message) }
        }
    }

    fun selectTexture(relativePath: String) {
        _uiState.update { it.copy(selectedTexturePath = relativePath) }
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

    fun saveFromBlockbench(json: String, isBbModel: Boolean) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            val ext = if (isBbModel) ".bbmodel" else ".geo.json"
            val path = _uiState.value.selectedModelPath?.takeIf { it.endsWith(ext, true) }
                ?: "${proj.rpDirName}/models/entity/custom_model$ext"
            workspaceManager.writeText(proj, path, json)
            _uiState.update { it.copy(selectedModelPath = path, statusMessage = "Saved $path") }
            if (!isBbModel) parseRawJson(json)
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
