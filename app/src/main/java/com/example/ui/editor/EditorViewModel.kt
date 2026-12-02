package com.example.ui.editor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.datastore.SettingsDataStore
import com.example.core.model.AddonProject
import com.example.core.model.FileType
import com.example.core.model.StudioSettings
import com.example.core.model.ValidationIssue
import com.example.data.validation.AddonValidator
import com.example.data.workspace.ProjectWorkspaceManager
import com.example.feature.editor.CodeIntelligence
import com.example.feature.editor.FoldRegion
import com.example.feature.editor.SearchMatch
import com.example.ui.StudioSharedState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class EditorTab(
    val relativePath: String,
    val content: String,
    val isDirty: Boolean = false,
    val undoStack: List<String> = emptyList(),
    val redoStack: List<String> = emptyList(),
    val targetLine: Int = 1
) {
    val fileName: String get() = relativePath.substringAfterLast('/')
    val fileType: FileType get() = FileType.fromName(fileName, isDirectory = false)
}

data class EditorUiState(
    val activeProject: AddonProject? = null,
    val tabs: List<EditorTab> = emptyList(),
    val activeTabIndex: Int = -1,
    val secondaryTabIndex: Int = -1,
    val issues: List<ValidationIssue> = emptyList(),
    val foldRegions: List<FoldRegion> = emptyList(),
    val collapsedLines: Set<Int> = emptySet(),
    val suggestions: List<String> = emptyList(),
    val projectSearchResults: List<SearchMatch> = emptyList(),
    val statusMessage: String? = null
) {
    val activeTab: EditorTab? get() = tabs.getOrNull(activeTabIndex)
    val secondaryTab: EditorTab? get() = tabs.getOrNull(secondaryTabIndex)
}

@HiltViewModel
class EditorViewModel @Inject constructor(
    private val workspaceManager: ProjectWorkspaceManager,
    private val validator: AddonValidator,
    private val codeIntelligence: CodeIntelligence,
    private val settingsDataStore: SettingsDataStore,
    private val sharedState: StudioSharedState
) : ViewModel() {

    private val _uiState = MutableStateFlow(EditorUiState())
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    val settingsFlow: StateFlow<StudioSettings> = settingsDataStore.settingsFlow.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), StudioSettings()
    )

    val customSnippetsFlow = settingsDataStore.customSnippetsFlow.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap()
    )

    private var autoSaveJob: Job? = null

    init {
        viewModelScope.launch {
            sharedState.activeProjectFlow.collect { proj ->
                val changed = _uiState.value.activeProject?.id != proj?.id
                _uiState.update {
                    if (changed) EditorUiState(activeProject = proj) else it.copy(activeProject = proj)
                }
                if (changed && proj != null) {
                    val files = workspaceManager.listFiles(proj).filter { !it.isDirectory }
                    val defaultFile = files.firstOrNull { it.relativePath.endsWith("manifest.json") }
                        ?: files.firstOrNull { it.fileType == FileType.JSON || it.fileType == FileType.SCRIPT }
                    if (defaultFile != null) openFile(defaultFile.relativePath)
                }
            }
        }

        viewModelScope.launch {
            sharedState.openFileEvents.collect { req ->
                openFile(req.relativePath, req.line)
            }
        }
    }

    fun openFile(relativePath: String, line: Int = 1) {
        val proj = _uiState.value.activeProject ?: return
        val existingIdx = _uiState.value.tabs.indexOfFirst { it.relativePath == relativePath }
        if (existingIdx >= 0) {
            _uiState.update { state ->
                val updated = state.tabs.toMutableList()
                updated[existingIdx] = updated[existingIdx].copy(targetLine = line)
                state.copy(tabs = updated, activeTabIndex = existingIdx)
            }
            sharedState.updateActiveEditorPath(relativePath)
            refreshFileIntelligence()
            return
        }

        viewModelScope.launch {
            val content = workspaceManager.readText(proj, relativePath)
            val newTab = EditorTab(relativePath = relativePath, content = content, targetLine = line)
            _uiState.update { state ->
                val nextTabs = state.tabs + newTab
                state.copy(tabs = nextTabs, activeTabIndex = nextTabs.lastIndex)
            }
            sharedState.updateActiveEditorPath(relativePath)
            refreshFileIntelligence()
        }
    }

    fun selectTab(index: Int) {
        if (index !in _uiState.value.tabs.indices) return
        _uiState.update { it.copy(activeTabIndex = index, collapsedLines = emptySet()) }
        sharedState.updateActiveEditorPath(_uiState.value.tabs[index].relativePath)
        refreshFileIntelligence()
    }

    fun setSecondaryTab(index: Int) {
        _uiState.update { it.copy(secondaryTabIndex = index) }
    }

    fun closeTab(index: Int) {
        val state = _uiState.value
        val tab = state.tabs.getOrNull(index) ?: return
        if (tab.isDirty) saveTab(index)
        val nextTabs = state.tabs.toMutableList().apply { removeAt(index) }
        val nextActive = when {
            nextTabs.isEmpty() -> -1
            state.activeTabIndex >= nextTabs.size -> nextTabs.lastIndex
            else -> state.activeTabIndex
        }
        _uiState.update { it.copy(tabs = nextTabs, activeTabIndex = nextActive) }
        sharedState.updateActiveEditorPath(nextTabs.getOrNull(nextActive)?.relativePath)
    }

    fun updateActiveContent(newContent: String, cursorPos: Int = newContent.length) {
        val state = _uiState.value
        val idx = state.activeTabIndex
        val tab = state.tabs.getOrNull(idx) ?: return
        if (tab.content == newContent) return

        val nextUndo = (tab.undoStack + tab.content).takeLast(40)
        val updated = tab.copy(
            content = newContent,
            isDirty = true,
            undoStack = nextUndo,
            redoStack = emptyList()
        )
        val nextTabs = state.tabs.toMutableList().apply { set(idx, updated) }

        val prefix = extractCurrentWord(newContent, cursorPos)
        val suggestions = codeIntelligence.suggestionsForPrefix(prefix, state.activeProject)

        _uiState.update { it.copy(tabs = nextTabs, suggestions = suggestions) }
        scheduleAutoSaveAndLint(idx)
    }

    fun undoActive() {
        val state = _uiState.value
        val idx = state.activeTabIndex
        val tab = state.tabs.getOrNull(idx) ?: return
        val prev = tab.undoStack.lastOrNull() ?: return
        val updated = tab.copy(
            content = prev,
            isDirty = true,
            undoStack = tab.undoStack.dropLast(1),
            redoStack = (tab.redoStack + tab.content).takeLast(40)
        )
        val nextTabs = state.tabs.toMutableList().apply { set(idx, updated) }
        _uiState.update { it.copy(tabs = nextTabs) }
        refreshFileIntelligence()
    }

    fun redoActive() {
        val state = _uiState.value
        val idx = state.activeTabIndex
        val tab = state.tabs.getOrNull(idx) ?: return
        val next = tab.redoStack.lastOrNull() ?: return
        val updated = tab.copy(
            content = next,
            isDirty = true,
            undoStack = (tab.undoStack + tab.content).takeLast(40),
            redoStack = tab.redoStack.dropLast(1)
        )
        val nextTabs = state.tabs.toMutableList().apply { set(idx, updated) }
        _uiState.update { it.copy(tabs = nextTabs) }
        refreshFileIntelligence()
    }

    fun saveActiveFile() {
        saveTab(_uiState.value.activeTabIndex)
    }

    private fun saveTab(idx: Int) {
        val proj = _uiState.value.activeProject ?: return
        val tab = _uiState.value.tabs.getOrNull(idx) ?: return
        viewModelScope.launch {
            workspaceManager.writeText(proj, tab.relativePath, tab.content)
            _uiState.update { s ->
                val list = s.tabs.toMutableList()
                if (idx in list.indices) list[idx] = list[idx].copy(isDirty = false)
                s.copy(tabs = list, statusMessage = "Saved ${tab.fileName}")
            }
            refreshFileIntelligence()
        }
    }

    fun formatActiveFile() {
        val tab = _uiState.value.activeTab ?: return
        when (tab.fileType) {
            FileType.JSON, FileType.MODEL -> {
                codeIntelligence.formatJson(tab.content).fold(
                    onSuccess = { updateActiveContent(it) },
                    onFailure = { _uiState.update { s -> s.copy(statusMessage = "Cannot format invalid JSON: ${it.message}") } }
                )
            }
            FileType.SCRIPT -> updateActiveContent(codeIntelligence.formatJavaScript(tab.content))
            else -> _uiState.update { it.copy(statusMessage = "Formatting supported for JSON and JS") }
        }
    }

    fun toggleFold(startLine: Int) {
        _uiState.update { s ->
            val next = if (startLine in s.collapsedLines) s.collapsedLines - startLine else s.collapsedLines + startLine
            s.copy(collapsedLines = next)
        }
    }

    fun adjustFontSize(delta: Float) {
        viewModelScope.launch {
            val curr = settingsFlow.value.fontSizeSp
            settingsDataStore.setFontSize(curr + delta)
        }
    }

    fun findAndReplaceInCurrent(find: String, replace: String, useRegex: Boolean, replaceAll: Boolean) {
        val tab = _uiState.value.activeTab ?: return
        if (find.isEmpty()) return
        val updated = if (useRegex) {
            val regex = runCatching { Regex(find) }.getOrNull() ?: return
            if (replaceAll) tab.content.replace(regex, replace) else tab.content.replaceFirst(regex, replace)
        } else {
            if (replaceAll) tab.content.replace(find, replace) else tab.content.replaceFirst(find, replace)
        }
        updateActiveContent(updated)
    }

    fun searchAcrossProject(query: String, useRegex: Boolean) {
        val proj = _uiState.value.activeProject ?: return
        val matches = codeIntelligence.searchInProject(proj, query, useRegex)
        _uiState.update { it.copy(projectSearchResults = matches) }
    }

    fun replaceAcrossProject(query: String, replacement: String, useRegex: Boolean) {
        val proj = _uiState.value.activeProject ?: return
        val count = codeIntelligence.replaceAcrossProject(proj, query, replacement, useRegex)
        _uiState.update { it.copy(statusMessage = "Replaced in $count file(s)") }
        _uiState.value.activeTab?.let { reloadTabContent(it.relativePath) }
    }

    fun goToDefinition(symbol: String) {
        val proj = _uiState.value.activeProject ?: return
        val match = codeIntelligence.findDefinitionFile(proj, symbol)
        if (match != null) {
            openFile(match.filePath, match.line)
        } else {
            _uiState.update { it.copy(statusMessage = "Definition not found for '$symbol'") }
        }
    }

    fun saveCustomSnippet(name: String, body: String) {
        viewModelScope.launch {
            settingsDataStore.saveCustomSnippet(name, body)
            _uiState.update { it.copy(statusMessage = "Saved snippet '$name'") }
        }
    }

    fun applyQuickFix(issue: ValidationIssue) {
        val fix = issue.quickFixContent ?: return
        val tab = _uiState.value.activeTab ?: return
        if (issue.ruleCode == "MANIFEST_UUID_MISSING") {
            updateActiveContent(tab.content.replace("\"header\": {", "\"header\": {\n    \"uuid\": \"$fix\","))
        }
    }

    fun askAiFix(issue: ValidationIssue) {
        val proj = _uiState.value.activeProject ?: return
        sharedState.triggerAiFix(
            proj.id,
            "Fix this error in ${issue.filePath} line ${issue.line}: ${issue.message}"
        )
    }

    fun clearStatus() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    private fun reloadTabContent(relativePath: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            val fresh = workspaceManager.readText(proj, relativePath)
            _uiState.update { s ->
                val list = s.tabs.map { if (it.relativePath == relativePath) it.copy(content = fresh, isDirty = false) else it }
                s.copy(tabs = list)
            }
        }
    }

    private fun scheduleAutoSaveAndLint(tabIdx: Int) {
        autoSaveJob?.cancel()
        autoSaveJob = viewModelScope.launch {
            delay(500)
            refreshFileIntelligence()
            if (settingsFlow.value.autoSaveEnabled) {
                saveTab(tabIdx)
            }
        }
    }

    private fun refreshFileIntelligence() {
        val proj = _uiState.value.activeProject ?: return
        val tab = _uiState.value.activeTab ?: return
        val issues = validator.validateSingleFile(proj, tab.relativePath, tab.content)
        val folds = codeIntelligence.findFoldRegions(tab.content)
        _uiState.update { it.copy(issues = issues, foldRegions = folds) }
    }

    private fun extractCurrentWord(text: String, cursor: Int): String {
        val safeCursor = cursor.coerceIn(0, text.length)
        var start = safeCursor
        while (start > 0 && (text[start - 1].isLetterOrDigit() || text[start - 1] in "_:.-@")) {
            start--
        }
        return text.substring(start, safeCursor)
    }
}
