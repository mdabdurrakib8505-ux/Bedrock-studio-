package com.example.ui.assets

import android.content.Context
import android.graphics.Color
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.model.AddonProject
import com.example.data.workspace.ProjectWorkspaceManager
import com.example.feature.assets.AssetToolsEngine
import com.example.feature.assets.LangEntryRow
import com.example.feature.assets.PixelLayer
import com.example.feature.assets.PixelTool
import com.example.ui.StudioSharedState
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.UUID
import javax.inject.Inject

data class EntityBehaviorSummary(
    val identifier: String,
    val goals: List<Pair<Int, String>>,
    val componentGroups: List<String>,
    val events: List<String>
)

data class AssetToolsUiState(
    val activeProject: AddonProject? = null,
    val canvasSize: Int = 16,
    val layers: List<PixelLayer> = listOf(PixelLayer("layer_1", "Base", true, IntArray(16 * 16))),
    val activeLayerIndex: Int = 0,
    val selectedTool: PixelTool = PixelTool.PENCIL,
    val selectedColor: Int = Color.parseColor("#2EE59D"),
    val mirrorHorizontal: Boolean = false,
    val mirrorVertical: Boolean = false,
    val langRows: List<LangEntryRow> = emptyList(),
    val audioSampleRate: Int = 44100,
    val audioPcm: ShortArray = ShortArray(0),
    val trimStart: Float = 0f,
    val trimEnd: Float = 1f,
    val entityBehaviors: List<EntityBehaviorSummary> = emptyList(),
    val scriptLogLines: List<String> = listOf("[ScriptAPI] Ready — waiting for Minecraft behavior pack events"),
    val statusMessage: String? = null
)

@HiltViewModel
class AssetToolsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val assetEngine: AssetToolsEngine,
    private val workspaceManager: ProjectWorkspaceManager,
    private val sharedState: StudioSharedState,
    private val json: Json
) : ViewModel() {

    private val _uiState = MutableStateFlow(AssetToolsUiState())
    val uiState: StateFlow<AssetToolsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            sharedState.activeProjectFlow.collect { proj ->
                _uiState.update { it.copy(activeProject = proj) }
                if (proj != null) {
                    reloadLang(proj)
                    scanEntityBehaviors(proj)
                    scanScriptApiLogs(proj)
                }
            }
        }
    }

    fun setCanvasSize(size: Int) {
        val clean = size.coerceIn(8, 32)
        _uiState.update {
            it.copy(
                canvasSize = clean,
                layers = listOf(PixelLayer("layer_1", "Base", true, IntArray(clean * clean))),
                activeLayerIndex = 0
            )
        }
    }

    fun selectTool(tool: PixelTool) = _uiState.update { it.copy(selectedTool = tool) }
    fun selectColor(color: Int) = _uiState.update { it.copy(selectedColor = color) }
    fun toggleMirrorH() = _uiState.update { it.copy(mirrorHorizontal = !it.mirrorHorizontal) }
    fun toggleMirrorV() = _uiState.update { it.copy(mirrorVertical = !it.mirrorVertical) }
    fun selectLayer(idx: Int) = _uiState.update { it.copy(activeLayerIndex = idx) }

    fun addLayer() {
        val sz = _uiState.value.canvasSize
        _uiState.update { s ->
            val next = s.layers + PixelLayer(UUID.randomUUID().toString(), "Layer ${s.layers.size + 1}", true, IntArray(sz * sz))
            s.copy(layers = next, activeLayerIndex = next.lastIndex)
        }
    }

    fun toggleLayerVisibility(idx: Int) {
        _uiState.update { s ->
            val next = s.layers.mapIndexed { i, l -> if (i == idx) l.copy(visible = !l.visible) else l }
            s.copy(layers = next)
        }
    }

    fun applyPixelTap(x: Int, y: Int) {
        val s = _uiState.value
        val sz = s.canvasSize
        if (x !in 0 until sz || y !in 0 until sz) return
        val layer = s.layers.getOrNull(s.activeLayerIndex) ?: return

        if (s.selectedTool == PixelTool.EYEDROPPER) {
            val c = layer.pixels[y * sz + x]
            if (c != 0) _uiState.update { it.copy(selectedColor = c, selectedTool = PixelTool.PENCIL) }
            return
        }

        val updatedPixels = when (s.selectedTool) {
            PixelTool.FILL -> assetEngine.floodFill(layer.pixels, sz, sz, x, y, s.selectedColor)
            PixelTool.PENCIL, PixelTool.ERASER -> {
                val color = if (s.selectedTool == PixelTool.ERASER) Color.TRANSPARENT else s.selectedColor
                layer.pixels.copyOf().also { arr ->
                    arr[y * sz + x] = color
                    if (s.mirrorHorizontal) arr[y * sz + (sz - 1 - x)] = color
                    if (s.mirrorVertical) arr[(sz - 1 - y) * sz + x] = color
                    if (s.mirrorHorizontal && s.mirrorVertical) arr[(sz - 1 - y) * sz + (sz - 1 - x)] = color
                }
            }
            PixelTool.EYEDROPPER -> layer.pixels
        }

        _uiState.update { st ->
            val nextLayers = st.layers.toMutableList()
            nextLayers[st.activeLayerIndex] = layer.copy(pixels = updatedPixels)
            st.copy(layers = nextLayers)
        }
    }

    fun savePixelTextureToProject(fileName: String) {
        val proj = _uiState.value.activeProject ?: return
        val s = _uiState.value
        viewModelScope.launch(Dispatchers.IO) {
            val bmp = assetEngine.flattenLayers(s.canvasSize, s.canvasSize, s.layers)
            val png = assetEngine.encodePng(bmp)
            bmp.recycle()
            val cleanName = fileName.trim().removeSuffix(".png").ifBlank { "custom_texture" } + ".png"
            val rel = "${proj.rpDirName}/textures/items/$cleanName"
            workspaceManager.writeBytes(proj, rel, png)
            _uiState.update { it.copy(statusMessage = "Saved texture to $rel") }
        }
    }

    fun generateAndSavePackIcon(title: String, bgHex: Int, accentHex: Int) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val png = assetEngine.generatePackIcon(title.ifBlank { proj.name }, bgHex, accentHex)
            workspaceManager.writeBytes(proj, "${proj.bpDirName}/pack_icon.png", png)
            workspaceManager.writeBytes(proj, "${proj.rpDirName}/pack_icon.png", png)
            _uiState.update { it.copy(statusMessage = "Updated pack_icon.png in BP & RP") }
        }
    }

    fun reloadLang(proj: AddonProject) {
        viewModelScope.launch {
            val raw = workspaceManager.readText(proj, "${proj.rpDirName}/texts/en_US.lang")
            val rows = assetEngine.parseLangAndDetectMissing(proj, raw)
            _uiState.update { it.copy(langRows = rows) }
        }
    }

    fun updateLangEntry(key: String, value: String) {
        _uiState.update { s ->
            s.copy(langRows = s.langRows.map { if (it.key == key) it.copy(value = value, isMissing = value.isBlank()) else it })
        }
    }

    fun saveLangFile() {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            val text = assetEngine.serializeLang(_uiState.value.langRows)
            workspaceManager.writeText(proj, "${proj.rpDirName}/texts/en_US.lang", text)
            _uiState.update { it.copy(statusMessage = "Saved en_US.lang") }
        }
    }

    fun importAudio(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { assetEngine.decodeAudioToPcm16(context, uri) }.fold(
                onSuccess = { (rate, pcm) ->
                    _uiState.update {
                        it.copy(
                            audioSampleRate = rate,
                            audioPcm = pcm,
                            trimStart = 0f,
                            trimEnd = 1f,
                            statusMessage = "Decoded ${pcm.size / rate.coerceAtLeast(1)}s audio @ ${rate}Hz"
                        )
                    }
                },
                onFailure = { err -> _uiState.update { it.copy(statusMessage = "Audio decode failed: ${err.message}") } }
            )
        }
    }

    fun updateAudioTrim(start: Float, end: Float) = _uiState.update { it.copy(trimStart = start, trimEnd = end) }

    fun previewTrimmedAudio() {
        val s = _uiState.value
        if (s.audioPcm.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val trimmed = assetEngine.trimPcm(s.audioPcm, s.trimStart, s.trimEnd)
            assetEngine.playPcmPreview(s.audioSampleRate, trimmed)
        }
    }

    fun exportTrimmedAudioToProject(soundName: String) {
        val proj = _uiState.value.activeProject ?: return
        val s = _uiState.value
        if (s.audioPcm.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val trimmed = assetEngine.trimPcm(s.audioPcm, s.trimStart, s.trimEnd)
            val oggBytes = assetEngine.encodePcmAsOggVorbisStubOrWav(s.audioSampleRate, trimmed, asOggContainer = true)
            val clean = soundName.trim().removeSuffix(".ogg").ifBlank { "custom_sound" } + ".ogg"
            val rel = "${proj.rpDirName}/sounds/custom/$clean"
            workspaceManager.writeBytes(proj, rel, oggBytes)
            _uiState.update { it.copy(statusMessage = "Saved sound to $rel") }
        }
    }

    fun saveVisualRecipe(identifier: String, patternRow1: String, patternRow2: String, patternRow3: String, ingredientItem: String, resultItem: String) {
        val proj = _uiState.value.activeProject ?: return
        val cleanId = identifier.ifBlank { "studio:custom_recipe" }
        val fileSlug = cleanId.substringAfter(':').ifBlank { "custom_recipe" }
        val jsonBody = """{
  "format_version": "1.20.10",
  "minecraft:recipe_shaped": {
    "description": { "identifier": "$cleanId" },
    "tags": ["crafting_table"],
    "pattern": [
      "${patternRow1.padEnd(3).take(3)}",
      "${patternRow2.padEnd(3).take(3)}",
      "${patternRow3.padEnd(3).take(3)}"
    ],
    "key": {
      "X": { "item": "${ingredientItem.ifBlank { "minecraft:emerald" }}" }
    },
    "result": { "item": "${resultItem.ifBlank { "studio:serum" }}", "count": 1 }
  }
}
"""
        viewModelScope.launch {
            val rel = "${proj.bpDirName}/recipes/$fileSlug.json"
            workspaceManager.writeText(proj, rel, jsonBody)
            _uiState.update { it.copy(statusMessage = "Saved recipe to $rel") }
        }
    }

    fun saveVisualLootTable(name: String, itemId: String, minCount: Int, maxCount: Int, weight: Int) {
        val proj = _uiState.value.activeProject ?: return
        val slug = name.trim().removeSuffix(".json").ifBlank { "custom_loot" }
        val body = """{
  "pools": [
    {
      "rolls": 1,
      "entries": [
        {
          "type": "item",
          "name": "${itemId.ifBlank { "minecraft:emerald" }}",
          "weight": ${weight.coerceAtLeast(1)},
          "functions": [
            { "function": "set_count", "count": { "min": $minCount, "max": ${maxCount.coerceAtLeast(minCount)} } }
          ]
        }
      ]
    }
  ]
}
"""
        viewModelScope.launch {
            val rel = "${proj.bpDirName}/loot_tables/entities/$slug.json"
            workspaceManager.writeText(proj, rel, body)
            _uiState.update { it.copy(statusMessage = "Saved loot table to $rel") }
        }
    }

    private fun scanEntityBehaviors(proj: AddonProject) {
        viewModelScope.launch(Dispatchers.IO) {
            val entitiesDir = File(proj.rootPath, "${proj.bpDirName}/entities")
            if (!entitiesDir.exists()) {
                _uiState.update { it.copy(entityBehaviors = emptyList()) }
                return@launch
            }
            val list = entitiesDir.listFiles()?.filter { it.isFile && it.extension.equals("json", true) }?.mapNotNull { file ->
                runCatching {
                    val obj = json.parseToJsonElement(file.readText()).jsonObject["minecraft:entity"]?.jsonObject ?: return@mapNotNull null
                    val id = obj["description"]?.jsonObject?.get("identifier")?.jsonPrimitive?.content ?: file.nameWithoutExtension
                    val goals = obj["components"]?.jsonObject?.entries
                        ?.filter { it.key.startsWith("minecraft:behavior.") }
                        ?.map { (k, v) ->
                            val prio = runCatching { v.jsonObject["priority"]?.jsonPrimitive?.content?.toIntOrNull() }.getOrNull() ?: 99
                            prio to k.removePrefix("minecraft:behavior.")
                        }?.sortedBy { it.first } ?: emptyList()
                    val groups = obj["component_groups"]?.jsonObject?.keys?.toList() ?: emptyList()
                    val events = obj["events"]?.jsonObject?.keys?.toList() ?: emptyList()
                    EntityBehaviorSummary(id, goals, groups, events)
                }.getOrNull()
            } ?: emptyList()
            _uiState.update { it.copy(entityBehaviors = list) }
        }
    }

    private fun scanScriptApiLogs(proj: AddonProject) {
        viewModelScope.launch(Dispatchers.IO) {
            val mainJs = File(proj.rootPath, "${proj.bpDirName}/scripts/main.js")
            val lines = mutableListOf("[ScriptAPI] Target: ${proj.targetMcVersion.displayName} (@minecraft/server ${proj.targetMcVersion.scriptServerVersion})")
            if (mainJs.exists()) {
                val content = mainJs.readText()
                val hooks = Regex("world\\.(?:afterEvents|beforeEvents)\\.([a-zA-Z0-9_]+)").findAll(content).map { it.groupValues[1] }.toList()
                lines += "[ScriptAPI] Entry: scripts/main.js (${content.lines().size} lines)"
                if (hooks.isNotEmpty()) lines += "[ScriptAPI] Registered event hooks: ${hooks.joinToString(", ")}"
                if (content.contains("system.runInterval")) lines += "[ScriptAPI] Periodic system.runInterval ticker detected"
            } else {
                lines += "[ScriptAPI] No scripts/main.js found in BP."
            }
            _uiState.update { it.copy(scriptLogLines = lines) }
        }
    }

    fun clearStatus() = _uiState.update { it.copy(statusMessage = null) }
}
