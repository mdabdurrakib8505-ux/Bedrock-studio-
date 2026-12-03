package com.example.ui.editor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.database.BookmarkDao
import com.example.core.database.EditorBookmarkEntity
import com.example.core.datastore.SavedEditorSession
import com.example.core.datastore.SavedEditorTabState
import com.example.core.datastore.SettingsDataStore
import com.example.core.model.AiDiagnosticsState
import com.example.core.model.AiMessage
import com.example.core.model.AiMode
import com.example.core.model.AiProviderProfile
import com.example.core.model.FileType
import com.example.core.model.MinecraftTargetVersion
import com.example.core.model.StudioSettings
import com.example.core.model.ValidationIssue
import com.example.core.security.SecretStore
import com.example.data.ai.AgentOrchestrator
import com.example.data.ai.LlmEvent
import com.example.data.github.GitHubRepository
import com.example.data.history.DiffEngine
import com.example.data.history.VersionHistoryManager
import com.example.data.validation.AddonValidator
import com.example.data.validation.VersionConverter
import com.example.data.workspace.ProjectWorkspaceManager
import com.example.feature.editor.CodeIntelligence
import com.example.feature.editor.EditorDiffHelper
import com.example.feature.editor.EditorOperations
import com.example.feature.editor.LargeTextDocument
import com.example.ui.StudioSharedState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.UUID
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class EditorViewModel @Inject constructor(
    private val workspaceManager: ProjectWorkspaceManager,
    private val validator: AddonValidator,
    private val versionConverter: VersionConverter,
    private val codeIntelligence: CodeIntelligence,
    private val settingsDataStore: SettingsDataStore,
    private val sharedState: StudioSharedState,
    private val orchestrator: AgentOrchestrator,
    private val secretStore: SecretStore,
    private val historyManager: VersionHistoryManager,
    private val gitHubRepository: GitHubRepository,
    private val bookmarkDao: BookmarkDao,
    private val terminalRunner: EditorTerminalRunner
) : ViewModel() {

    private val _uiState = MutableStateFlow(EditorUiState())
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    val settingsFlow: StateFlow<StudioSettings> = settingsDataStore.settingsFlow.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), StudioSettings()
    )
    val customSnippetsFlow = settingsDataStore.customSnippetsFlow.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap()
    )
    val diagnosticsFlow: StateFlow<AiDiagnosticsState?> = orchestrator.diagnosticsFlow

    private val documents = HashMap<String, LargeTextDocument>()
    private val navBackStack = ArrayDeque<NavLocation>()
    private val navForwardStack = ArrayDeque<NavLocation>()
    private var currentNavLocation: NavLocation? = null

    private var fileLoadJob: Job? = null
    private var autoSaveJob: Job? = null
    private var largeSearchJob: Job? = null
    private var ghostJob: Job? = null
    private var aiJob: Job? = null
    private var pendingAiAction: PendingEditorAiAction? = null

    init {
        viewModelScope.launch {
            orchestrator.ensureDefaultProfiles()
            combine(
                orchestrator.observeProfiles(),
                sharedState.activeProjectFlow,
                settingsDataStore.chatModelMapFlow
            ) { profiles, proj, chatMap -> Triple(profiles, proj, chatMap) }.collect { (profiles, proj, chatMap) ->
                val tab = _uiState.value.activeTab
                val scopeId = if (proj != null && tab != null) "file:${proj.id}:${tab.relativePath}" else "file:global"
                val keyMap = profiles.associate { it.id to orchestrator.hasRequiredApiKey(it) }
                _uiState.update { s ->
                    val chosen = chatMap[scopeId]?.let { id -> profiles.firstOrNull { it.id == id } }
                        ?: s.activeProfile?.let { cur -> profiles.firstOrNull { it.id == cur.id } }
                        ?: profiles.firstOrNull { it.isDefault }
                        ?: profiles.firstOrNull()
                    s.copy(profiles = profiles, activeProfile = chosen, keyReadyMap = keyMap)
                }
            }
        }

        viewModelScope.launch {
            sharedState.activeProjectFlow.collect { proj ->
                val changed = _uiState.value.activeProject?.id != proj?.id
                if (changed) {
                    closeAllDocuments()
                    navBackStack.clear(); navForwardStack.clear(); currentNavLocation = null
                    _uiState.update { s ->
                        EditorUiState(
                            activeProject = proj,
                            profiles = s.profiles,
                            activeProfile = s.activeProfile,
                            keyReadyMap = s.keyReadyMap
                        )
                    }
                    if (proj != null) restoreOrOpenDefaultFiles(proj)
                } else {
                    _uiState.update { it.copy(activeProject = proj) }
                }
            }
        }

        viewModelScope.launch {
            sharedState.activeProjectFlow.flatMapLatest { proj ->
                if (proj == null) flowOf(emptyList()) else bookmarkDao.observeForProject(proj.id)
            }.collect { list -> _uiState.update { it.copy(bookmarks = list) } }
        }

        viewModelScope.launch {
            sharedState.activeProjectFlow.flatMapLatest { proj ->
                if (proj == null) flowOf(emptyList()) else historyManager.observeSnapshots(proj.id)
            }.collect { snaps -> _uiState.update { it.copy(snapshots = snaps) } }
        }

        viewModelScope.launch {
            combine(
                sharedState.activeProjectFlow,
                _uiState
            ) { proj, st ->
                val rel = st.activeTab?.relativePath
                if (proj != null && rel != null) "file:${proj.id}:$rel" else "file:global"
            }.distinctUntilChanged()
                .flatMapLatest { scope -> orchestrator.observeMessages(scope) }
                .collect { msgs -> _uiState.update { it.copy(fileAiMessages = msgs) } }
        }

        viewModelScope.launch {
            sharedState.openFileEvents.collect { req -> openFile(req.relativePath, req.line) }
        }
        viewModelScope.launch {
            sharedState.editorAiActionEvents.collect { req ->
                openAiSheet()
                runEditorAiAction(req.promptTemplate, EditorAiScope.FILE, selectionText = "")
            }
        }
        viewModelScope.launch {
            sharedState.openTaskRunnerEvents.collect { _uiState.update { it.copy(showTaskRunner = true) } }
        }
    }

    fun getDocument(relativePath: String): LargeTextDocument? = documents[relativePath]

    private suspend fun restoreOrOpenDefaultFiles(proj: com.example.core.model.AddonProject) {
        val files = workspaceManager.listFiles(proj).filter { !it.isDirectory }
        _uiState.update { it.copy(projectFiles = files) }
        val saved = settingsDataStore.editorSessionsFlow.first()[proj.id]
        val validSaved = saved?.tabs?.filter { t -> files.any { it.relativePath == t.relativePath } }.orEmpty()
        if (validSaved.isNotEmpty()) {
            validSaved.forEach { t ->
                openFileInternal(proj, t.relativePath, t.scrollLine.coerceAtLeast(1), select = false, pushHistory = false)
            }
            val activeIdx = (saved?.activeIndex ?: 0).coerceIn(0, _uiState.value.tabs.lastIndex)
            if (activeIdx >= 0) selectTab(activeIdx)
        } else {
            val defaultFile = files.firstOrNull { it.relativePath.endsWith("manifest.json") }
                ?: files.firstOrNull { it.fileType == FileType.JSON || it.fileType == FileType.SCRIPT }
            if (defaultFile != null) openFile(defaultFile.relativePath, 1, pushHistory = false)
        }
    }

    fun openFile(relativePath: String, line: Int = 1, pushHistory: Boolean = true) {
        val proj = _uiState.value.activeProject ?: return
        val existingIdx = _uiState.value.tabs.indexOfFirst { it.relativePath == relativePath }
        if (existingIdx >= 0) {
            if (pushHistory) pushNavLocation(relativePath, line)
            _uiState.update { state ->
                val updated = state.tabs.toMutableList()
                updated[existingIdx] = updated[existingIdx].copy(targetLine = line)
                state.copy(tabs = updated, activeTabIndex = existingIdx)
            }
            sharedState.updateActiveEditorPath(relativePath)
            persistSession()
            refreshFileIntelligence()
            return
        }
        fileLoadJob?.cancel()
        fileLoadJob = viewModelScope.launch {
            openFileInternal(proj, relativePath, line, select = true, pushHistory = pushHistory)
        }
    }

    private suspend fun openFileInternal(
        proj: com.example.core.model.AddonProject,
        relativePath: String,
        line: Int,
        select: Boolean,
        pushHistory: Boolean
    ) {
        val file = runCatching { workspaceManager.resolveSafe(proj, relativePath) }.getOrNull() ?: return
        if (!file.exists() || !file.isFile) return
        _uiState.update { it.copy(loadingFilePath = relativePath, loadingProgress = 0.05f) }
        val settings = settingsFlow.value
        val doc = LargeTextDocument.openFileStreamed(
            file = file,
            largeFileThresholdBytes = settings.largeFileThresholdBytes,
            onProgress = { pct -> _uiState.update { it.copy(loadingProgress = pct) } }
        )
        documents[relativePath]?.close()
        documents[relativePath] = doc
        val detectedEol = detectFileEol(file) ?: settings.defaultEol
        val previewContent = if (doc.isLargeFileMode && doc.fileSizeBytes > 2 * 1024 * 1024L) {
            doc.exportFullTextIfSmall()
        } else {
            doc.exportFullTextIfSmall()
        }
        val newTab = EditorTab(
            relativePath = relativePath,
            content = previewContent,
            targetLine = line.coerceAtLeast(1),
            eol = detectedEol,
            encoding = settings.defaultEncoding,
            isLargeFileMode = doc.isLargeFileMode,
            fileSizeBytes = doc.fileSizeBytes,
            lineCount = doc.lineCount
        )
        if (pushHistory) pushNavLocation(relativePath, line)
        _uiState.update { state ->
            val nextTabs = state.tabs + newTab
            state.copy(
                tabs = nextTabs,
                activeTabIndex = if (select || state.activeTabIndex < 0) nextTabs.lastIndex else state.activeTabIndex,
                loadingFilePath = null,
                loadingProgress = 1f
            )
        }
        sharedState.updateActiveEditorPath(relativePath)
        persistSession()
        refreshFileIntelligence()
    }

    fun cancelFileLoad() {
        fileLoadJob?.cancel()
        _uiState.update { it.copy(loadingFilePath = null, loadingProgress = 0f, statusMessage = "Cancelled opening file") }
    }

    fun selectTab(index: Int) {
        if (index !in _uiState.value.tabs.indices) return
        val tab = _uiState.value.tabs[index]
        pushNavLocation(tab.relativePath, tab.targetLine)
        _uiState.update { it.copy(activeTabIndex = index, collapsedLines = emptySet(), ghostSuggestion = null) }
        sharedState.updateActiveEditorPath(tab.relativePath)
        persistSession()
        refreshFileIntelligence()
    }

    fun setSecondaryTab(index: Int) = _uiState.update { it.copy(secondaryTabIndex = index) }

    fun closeTab(index: Int) {
        val state = _uiState.value
        val tab = state.tabs.getOrNull(index) ?: return
        if (tab.isDirty) saveTab(index)
        documents.remove(tab.relativePath)?.close()
        val nextTabs = state.tabs.toMutableList().apply { removeAt(index) }
        val nextActive = when {
            nextTabs.isEmpty() -> -1
            state.activeTabIndex >= nextTabs.size -> nextTabs.lastIndex
            else -> state.activeTabIndex
        }
        _uiState.update { it.copy(tabs = nextTabs, activeTabIndex = nextActive) }
        sharedState.updateActiveEditorPath(nextTabs.getOrNull(nextActive)?.relativePath)
        persistSession()
    }

    fun toggleLargeFileModeOverride() {
        val state = _uiState.value
        val idx = state.activeTabIndex
        val tab = state.activeTab ?: return
        if (tab.fileSizeBytes > LargeTextDocument.IN_MEMORY_THRESHOLD_BYTES) {
            _uiState.update { it.copy(statusMessage = "Files over 2 MB stay in paged Large File Mode for memory safety.") }
            return
        }
        val nextOverride = !tab.effectiveLargeFileMode
        val updated = tab.copy(manualLargeFileOverride = nextOverride)
        val nextTabs = state.tabs.toMutableList().apply { set(idx, updated) }
        _uiState.update { it.copy(tabs = nextTabs) }
    }

    fun updateActiveContent(newContent: String, cursorPos: Int = newContent.length) {
        val state = _uiState.value
        val idx = state.activeTabIndex
        val tab = state.tabs.getOrNull(idx) ?: return
        if (tab.content == newContent) return
        val doc = documents[tab.relativePath]
        doc?.replaceAllInMemoryOrDirty(newContent)
        val lineCnt = doc?.lineCount ?: (newContent.count { it == '\n' } + 1)
        val updated = tab.copy(
            content = newContent,
            isDirty = true,
            cursorOffset = cursorPos,
            lineCount = lineCnt,
            documentVersion = tab.documentVersion + 1
        )
        val nextTabs = state.tabs.toMutableList().apply { set(idx, updated) }
        val prefix = extractCurrentWord(newContent, cursorPos)
        val suggestions = codeIntelligence.suggestionsForPrefix(prefix, state.activeProject)
        _uiState.update {
            it.copy(
                tabs = nextTabs,
                suggestions = suggestions,
                canUndo = doc?.canUndo ?: false,
                canRedo = doc?.canRedo ?: false,
                ghostSuggestion = null
            )
        }
        scheduleAutoSaveAndLint(idx)
        scheduleGhostSuggestion(newContent, cursorPos)
    }

    fun updateLargeLine(lineIndex: Int, newLine: String) {
        val state = _uiState.value
        val idx = state.activeTabIndex
        val tab = state.tabs.getOrNull(idx) ?: return
        val doc = documents[tab.relativePath] ?: return
        doc.updateLine(lineIndex, newLine, recordUndo = true)
        val updated = tab.copy(
            content = if (tab.fileSizeBytes <= LargeTextDocument.IN_MEMORY_THRESHOLD_BYTES) doc.exportFullTextIfSmall() else tab.content,
            isDirty = true,
            targetLine = lineIndex + 1,
            documentVersion = tab.documentVersion + 1
        )
        val nextTabs = state.tabs.toMutableList().apply { set(idx, updated) }
        _uiState.update { it.copy(tabs = nextTabs, canUndo = doc.canUndo, canRedo = doc.canRedo) }
        scheduleAutoSaveAndLint(idx)
    }

    fun undoActive() {
        val state = _uiState.value
        val idx = state.activeTabIndex
        val tab = state.tabs.getOrNull(idx) ?: return
        val doc = documents[tab.relativePath] ?: return
        val restoredLine = doc.undo() ?: return
        val refreshed = if (tab.fileSizeBytes <= LargeTextDocument.IN_MEMORY_THRESHOLD_BYTES) doc.exportFullTextIfSmall() else tab.content
        val nextTabs = state.tabs.toMutableList().apply {
            set(idx, tab.copy(content = refreshed, isDirty = true, lineCount = doc.lineCount, targetLine = restoredLine + 1, documentVersion = tab.documentVersion + 1))
        }
        _uiState.update { it.copy(tabs = nextTabs, canUndo = doc.canUndo, canRedo = doc.canRedo) }
        refreshFileIntelligence()
    }

    fun redoActive() {
        val state = _uiState.value
        val idx = state.activeTabIndex
        val tab = state.tabs.getOrNull(idx) ?: return
        val doc = documents[tab.relativePath] ?: return
        val restoredLine = doc.redo() ?: return
        val refreshed = if (tab.fileSizeBytes <= LargeTextDocument.IN_MEMORY_THRESHOLD_BYTES) doc.exportFullTextIfSmall() else tab.content
        val nextTabs = state.tabs.toMutableList().apply {
            set(idx, tab.copy(content = refreshed, isDirty = true, lineCount = doc.lineCount, targetLine = restoredLine + 1, documentVersion = tab.documentVersion + 1))
        }
        _uiState.update { it.copy(tabs = nextTabs, canUndo = doc.canUndo, canRedo = doc.canRedo) }
        refreshFileIntelligence()
    }

    fun saveActiveFile() = saveTab(_uiState.value.activeTabIndex)

    private fun saveTab(idx: Int) {
        val proj = _uiState.value.activeProject ?: return
        val tab = _uiState.value.tabs.getOrNull(idx) ?: return
        viewModelScope.launch {
            var currentTab = tab
            if (settingsFlow.value.formatOnSave && !currentTab.effectiveLargeFileMode) {
                val formatted = when (currentTab.fileType) {
                    FileType.JSON, FileType.MODEL -> codeIntelligence.formatJson(currentTab.content).getOrNull()
                    FileType.SCRIPT -> codeIntelligence.formatJavaScript(currentTab.content)
                    else -> null
                }
                if (formatted != null && formatted != currentTab.content) {
                    documents[currentTab.relativePath]?.replaceAllInMemoryOrDirty(formatted)
                    currentTab = currentTab.copy(content = formatted, documentVersion = currentTab.documentVersion + 1)
                }
            }
            val targetFile = workspaceManager.resolveSafe(proj, currentTab.relativePath)
            val eolStr = if (currentTab.eol == "CRLF") "\r\n" else "\n"
            val charset: Charset = if (currentTab.encoding == "UTF-16") StandardCharsets.UTF_16 else StandardCharsets.UTF_8
            val doc = documents[currentTab.relativePath]
            if (doc != null) {
                doc.saveToFile(targetFile, eolStr, charset)
            } else {
                workspaceManager.writeText(proj, currentTab.relativePath, currentTab.content.replace("\n", eolStr))
            }
            _uiState.update { s ->
                val list = s.tabs.toMutableList()
                if (idx in list.indices) list[idx] = currentTab.copy(isDirty = false)
                s.copy(tabs = list, statusMessage = "Saved ${currentTab.fileName} (${currentTab.eol} • ${currentTab.encoding})")
            }
            persistSession()
            refreshFileIntelligence()
        }
    }

    fun setTabEol(eol: String) {
        val idx = _uiState.value.activeTabIndex
        val tab = _uiState.value.tabs.getOrNull(idx) ?: return
        _uiState.update { s ->
            val list = s.tabs.toMutableList().apply { set(idx, tab.copy(eol = eol, isDirty = true)) }
            s.copy(tabs = list)
        }
    }

    fun setTabEncoding(encoding: String) {
        val idx = _uiState.value.activeTabIndex
        val tab = _uiState.value.tabs.getOrNull(idx) ?: return
        _uiState.update { s ->
            val list = s.tabs.toMutableList().apply { set(idx, tab.copy(encoding = encoding, isDirty = true)) }
            s.copy(tabs = list)
        }
    }

    fun formatActiveFile() {
        val tab = _uiState.value.activeTab ?: return
        if (tab.fileSizeBytes > LargeTextDocument.IN_MEMORY_THRESHOLD_BYTES) {
            _uiState.update { it.copy(statusMessage = "Auto-format skipped for >2 MB files to preserve RAM") }
            return
        }
        when (tab.fileType) {
            FileType.JSON, FileType.MODEL -> codeIntelligence.formatJson(tab.content).fold(
                onSuccess = { updateActiveContent(it) },
                onFailure = { _uiState.update { s -> s.copy(statusMessage = "Invalid JSON: ${it.message}") } }
            )
            FileType.SCRIPT -> updateActiveContent(codeIntelligence.formatJavaScript(tab.content))
            else -> _uiState.update { it.copy(statusMessage = "Formatting supported for JSON and JS") }
        }
    }

    // --- Line & Block Ops (Part 6) ---
    fun runLineOp(opName: String, lineIndex0: Int, endLine0: Int = lineIndex0) {
        val tab = _uiState.value.activeTab ?: return
        if (tab.fileSizeBytes > LargeTextDocument.IN_MEMORY_THRESHOLD_BYTES) {
            _uiState.update { it.copy(statusMessage = "Edit single lines directly in >2 MB Large File Mode") }
            return
        }
        val updated = when (opName) {
            "up" -> EditorOperations.moveLineUp(tab.content, lineIndex0).first
            "down" -> EditorOperations.moveLineDown(tab.content, lineIndex0).first
            "dup" -> EditorOperations.duplicateLine(tab.content, lineIndex0)
            "del" -> EditorOperations.deleteLine(tab.content, lineIndex0)
            "join" -> EditorOperations.joinLines(tab.content, lineIndex0, (lineIndex0 + 1))
            "comment" -> EditorOperations.toggleCommentLine(tab.content, lineIndex0, endLine0, tab.fileType)
            "sort_asc" -> EditorOperations.sortLines(tab.content, lineIndex0, endLine0, true)
            "trim" -> EditorOperations.trimTrailingWhitespace(tab.content)
            else -> tab.content
        }
        updateActiveContent(updated)
    }

    fun applyBlockEdit(startLine1: Int, endLine1: Int, prefix: String, suffix: String, find: String, replace: String) {
        val tab = _uiState.value.activeTab ?: return
        var next = EditorOperations.applyPrefixSuffixBlock(tab.content, startLine1 - 1, endLine1 - 1, prefix, suffix)
        if (find.isNotEmpty()) {
            next = EditorOperations.replaceInLineRange(next, startLine1 - 1, endLine1 - 1, find, replace)
        }
        updateActiveContent(next)
    }

    fun renameLocalIdentifier(oldName: String, newName: String) {
        val tab = _uiState.value.activeTab ?: return
        val next = EditorOperations.renameIdentifierInFile(tab.content, oldName, newName)
        if (next != tab.content) {
            updateActiveContent(next)
            _uiState.update { it.copy(statusMessage = "Renamed '$oldName' -> '$newName'") }
        }
    }

    // --- Navigation History, Breadcrumb, Outline, Bookmarks, TODOs, Problems ---
    private fun pushNavLocation(path: String, line: Int) {
        val loc = NavLocation(path, line.coerceAtLeast(1))
        currentNavLocation?.let { prev ->
            if (prev != loc) navBackStack.addLast(prev)
            if (navBackStack.size > 40) navBackStack.removeFirst()
        }
        currentNavLocation = loc
        navForwardStack.clear()
        _uiState.update { it.copy(canNavigateBack = navBackStack.isNotEmpty(), canNavigateForward = false) }
    }

    fun navigateBack() {
        val target = navBackStack.removeLastOrNull() ?: return
        currentNavLocation?.let { navForwardStack.addLast(it) }
        currentNavLocation = target
        openFile(target.relativePath, target.line, pushHistory = false)
        _uiState.update { it.copy(canNavigateBack = navBackStack.isNotEmpty(), canNavigateForward = navForwardStack.isNotEmpty()) }
    }

    fun navigateForward() {
        val target = navForwardStack.removeLastOrNull() ?: return
        currentNavLocation?.let { navBackStack.addLast(it) }
        currentNavLocation = target
        openFile(target.relativePath, target.line, pushHistory = false)
        _uiState.update { it.copy(canNavigateBack = navBackStack.isNotEmpty(), canNavigateForward = navForwardStack.isNotEmpty()) }
    }

    fun onCursorPositionChanged(line1: Int, wordUnderCursor: String) {
        val tab = _uiState.value.activeTab ?: return
        val bc = if (!tab.effectiveLargeFileMode) EditorOperations.computeBreadcrumb(tab.content, line1, tab.fileType) else "Line $line1"
        val doc = EditorOperations.lookupQuickDoc(wordUnderCursor)
        _uiState.update { it.copy(activeCursorLine = line1, breadcrumb = bc, quickDocInfo = doc) }
    }

    fun updateFirstVisibleLine(firstVisibleLine1: Int) {
        val tab = _uiState.value.activeTab ?: return
        if (tab.effectiveLargeFileMode) return
        val sticky = EditorOperations.computeStickyScopeHeader(tab.content, firstVisibleLine1, tab.fileType)
        if (sticky != _uiState.value.stickyScopeHeader) {
            _uiState.update { it.copy(stickyScopeHeader = sticky) }
        }
    }

    fun toggleBookmarkAt(line1: Int) {
        val proj = _uiState.value.activeProject ?: return
        val tab = _uiState.value.activeTab ?: return
        viewModelScope.launch {
            val existing = _uiState.value.bookmarks.firstOrNull { it.relativePath == tab.relativePath && it.line == line1 }
            if (existing != null) {
                bookmarkDao.deleteById(existing.id)
                _uiState.update { it.copy(statusMessage = "Removed bookmark at L$line1") }
            } else {
                val preview = documents[tab.relativePath]?.getLine(line1 - 1, 60)?.trim().orEmpty()
                bookmarkDao.upsert(
                    EditorBookmarkEntity(
                        id = "${proj.id}_${tab.relativePath}_$line1",
                        projectId = proj.id,
                        relativePath = tab.relativePath,
                        line = line1,
                        label = preview.ifBlank { "Line $line1" }
                    )
                )
                _uiState.update { it.copy(statusMessage = "Bookmarked L$line1") }
            }
        }
    }

    fun scanTodos() {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val found = EditorOperations.scanTodosInProject(proj)
            _uiState.update { it.copy(todos = found) }
        }
    }

    fun scanAllProjectProblems() {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val all = validator.validateProject(proj) + EditorOperations.detectProjectHygieneIssues(proj)
            _uiState.update { it.copy(projectProblems = all) }
        }
    }

    // --- Search & JSON Tools & Compare ---
    fun searchInActiveLargeFile(query: String, useRegex: Boolean) {
        val doc = _uiState.value.activeTab?.let { documents[it.relativePath] } ?: return
        largeSearchJob?.cancel()
        largeSearchJob = viewModelScope.launch {
            _uiState.update { it.copy(isSearchingLargeFile = true, largeSearchMatches = emptyList()) }
            val acc = mutableListOf<com.example.feature.editor.SearchMatch>()
            doc.searchCancellable(query, useRegex).collect { batch ->
                acc += batch
                _uiState.update { it.copy(largeSearchMatches = acc.toList()) }
            }
            _uiState.update { it.copy(isSearchingLargeFile = false) }
        }
    }

    fun cancelLargeSearch() {
        largeSearchJob?.cancel()
        _uiState.update { it.copy(isSearchingLargeFile = false) }
    }

    fun findAndReplaceInCurrent(find: String, replace: String, useRegex: Boolean, replaceAll: Boolean) {
        val tab = _uiState.value.activeTab ?: return
        if (find.isEmpty() || tab.fileSizeBytes > LargeTextDocument.IN_MEMORY_THRESHOLD_BYTES) return
        val updated = if (useRegex) {
            val rx = runCatching { Regex(find) }.getOrNull() ?: return
            if (replaceAll) tab.content.replace(rx, replace) else tab.content.replaceFirst(rx, replace)
        } else {
            if (replaceAll) tab.content.replace(find, replace) else tab.content.replaceFirst(find, replace)
        }
        updateActiveContent(updated)
    }

    fun searchAcrossProject(query: String, useRegex: Boolean) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(projectSearchResults = codeIntelligence.searchInProject(proj, query, useRegex)) }
        }
    }

    fun replaceAcrossProject(query: String, replacement: String, useRegex: Boolean) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val count = codeIntelligence.replaceAcrossProject(proj, query, replacement, useRegex)
            _uiState.update { it.copy(statusMessage = "Replaced in $count file(s)") }
            _uiState.value.activeTab?.let {
                val fresh = workspaceManager.readText(proj, it.relativePath)
                withContext(Dispatchers.Main) { updateActiveContent(fresh) }
            }
        }
    }

    fun goToDefinition(symbol: String) {
        val proj = _uiState.value.activeProject ?: return
        val match = codeIntelligence.findDefinitionFile(proj, symbol)
        if (match != null) openFile(match.filePath, match.line)
        else _uiState.update { it.copy(statusMessage = "Definition not found for '$symbol'") }
    }

    fun evaluateJsonPath(query: String) {
        val tab = _uiState.value.activeTab ?: return
        EditorOperations.evaluateJsonPath(tab.content, query).fold(
            onSuccess = { out -> _uiState.update { it.copy(jsonPathResult = out) } },
            onFailure = { err -> _uiState.update { it.copy(jsonPathResult = "Error: ${err.message}") } }
        )
    }

    fun sortJsonKeys() {
        val tab = _uiState.value.activeTab ?: return
        EditorOperations.sortJsonKeys(tab.content).fold(
            onSuccess = { updateActiveContent(it); _uiState.update { s -> s.copy(statusMessage = "Sorted JSON keys A-Z") } },
            onFailure = { _uiState.update { s -> s.copy(statusMessage = "Invalid JSON: ${it.message}") } }
        )
    }

    fun minifyJson() {
        val tab = _uiState.value.activeTab ?: return
        EditorOperations.minifyJson(tab.content).fold(
            onSuccess = { updateActiveContent(it); _uiState.update { s -> s.copy(statusMessage = "Minified JSON") } },
            onFailure = { _uiState.update { s -> s.copy(statusMessage = "Invalid JSON: ${it.message}") } }
        )
    }

    fun convertActiveFormatVersion(target: MinecraftTargetVersion) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            val updated = versionConverter.migrateProjectToVersion(proj, target)
            _uiState.update { it.copy(statusMessage = "Migrated ${updated.size} file(s) to ${target.displayName}") }
            _uiState.value.activeTab?.let { tab ->
                val fresh = workspaceManager.readText(proj, tab.relativePath)
                updateActiveContent(fresh)
            }
        }
    }

    fun compareWithProjectFile(otherRelPath: String) {
        val proj = _uiState.value.activeProject ?: return
        val tab = _uiState.value.activeTab ?: return
        viewModelScope.launch {
            val otherText = workspaceManager.readText(proj, otherRelPath)
            val lines = DiffEngine.computeLineDiff(otherText, tab.content)
            _uiState.update { it.copy(compareDiff = CompareDiffState(otherRelPath, tab.relativePath, lines)) }
        }
    }

    fun compareWithSnapshot(snapshotId: String) {
        val tab = _uiState.value.activeTab ?: return
        val snap = _uiState.value.snapshots.firstOrNull { it.id == snapshotId } ?: return
        viewModelScope.launch {
            val old = historyManager.readSingleFileText(snap, tab.relativePath) ?: "(File did not exist in snapshot)"
            val lines = DiffEngine.computeLineDiff(old, tab.content)
            _uiState.update { it.copy(compareDiff = CompareDiffState("Snapshot: ${snap.label}", tab.relativePath, lines)) }
        }
    }

    fun compareWithGitHead() {
        val proj = _uiState.value.activeProject ?: return
        val tab = _uiState.value.activeTab ?: return
        viewModelScope.launch {
            gitHubRepository.fetchFileAtRemoteHead(proj, tab.relativePath).fold(
                onSuccess = { headText ->
                    val lines = DiffEngine.computeLineDiff(headText, tab.content)
                    _uiState.update { it.copy(compareDiff = CompareDiffState("Git HEAD", tab.relativePath, lines)) }
                },
                onFailure = { err -> _uiState.update { it.copy(statusMessage = "Git HEAD compare failed: ${err.message}") } }
            )
        }
    }

    fun closeCompareDialog() = _uiState.update { it.copy(compareDiff = null) }

    // --- Part 4: Editor AI Sheet, Selection Actions, Inline Diff Hunks, Ghost Text ---
    fun openAiSheet() = _uiState.update { it.copy(showAiSheet = true, aiErrorMessage = null) }
    fun closeAiSheet() = _uiState.update { it.copy(showAiSheet = false) }
    fun dismissApiKeyGate() { pendingAiAction = null; _uiState.update { it.copy(showApiKeyGate = false) } }

    fun selectAiProfile(profile: AiProviderProfile) {
        val proj = _uiState.value.activeProject
        val tab = _uiState.value.activeTab
        val scope = if (proj != null && tab != null) "file:${proj.id}:${tab.relativePath}" else "file:global"
        viewModelScope.launch {
            settingsDataStore.setChatModel(scope, profile.id)
            _uiState.update { it.copy(activeProfile = profile) }
        }
    }

    fun saveQuickApiKeyAndResume(profile: AiProviderProfile, apiKey: String) {
        viewModelScope.launch {
            orchestrator.saveProfile(profile, apiKey)
            _uiState.update { it.copy(showApiKeyGate = false, activeProfile = profile) }
            val pending = pendingAiAction
            pendingAiAction = null
            if (pending != null) runEditorAiAction(pending.prompt, pending.scope, pending.selectionText, pending.issue)
        }
    }

    fun runEditorAiAction(prompt: String, scope: EditorAiScope, selectionText: String = "", issue: ValidationIssue? = null) {
        val profile = _uiState.value.activeProfile ?: _uiState.value.profiles.firstOrNull() ?: return
        if (!orchestrator.hasRequiredApiKey(profile)) {
            pendingAiAction = PendingEditorAiAction(prompt, scope, selectionText, issue)
            _uiState.update { it.copy(showApiKeyGate = true) }
            return
        }
        val proj = _uiState.value.activeProject
        val tab = _uiState.value.activeTab
        val chatScope = if (proj != null && tab != null) "file:${proj.id}:${tab.relativePath}" else "file:global"
        val wantsCodeRewrite = prompt.contains("Fix", true) || prompt.contains("Refactor", true) ||
            prompt.contains("Optimize", true) || prompt.contains("comment", true) ||
            prompt.contains("Convert", true) || prompt.contains("Generate", true) || prompt.contains("tests", true)

        val fullPrompt = buildString {
            append(prompt)
            if (selectionText.isNotBlank()) append("\n\nSelected code:\n```\n$selectionText\n```")
            if (wantsCodeRewrite) append("\n\nReturn the complete updated file content inside a single fenced ``` code block so it can be previewed as an inline diff.")
        }

        aiJob?.cancel()
        aiJob = viewModelScope.launch {
            _uiState.update { it.copy(isAiBusy = true, aiErrorMessage = null) }
            val userMsg = AiMessage(UUID.randomUUID().toString(), chatScope, "user", fullPrompt)
            orchestrator.saveMessage(userMsg)
            val sys = orchestrator.buildSystemContext(
                project = if (scope == EditorAiScope.PROJECT) proj else null,
                mode = if (wantsCodeRewrite) AiMode.EDIT else AiMode.CHAT,
                activeFilePath = tab?.relativePath,
                activeFileContent = if (scope != EditorAiScope.SELECTION && tab != null) tab.content else selectionText,
                issues = _uiState.value.issues,
                baseSystemPrompt = profile.systemPrompt
            )
            val replyBuf = StringBuilder()
            var streamErr: String? = null
            var tokens = 0; var cost = 0.0
            orchestrator.streamPrompt(profile, _uiState.value.fileAiMessages + userMsg, sys, AiMode.CHAT).collect { ev ->
                when (ev) {
                    is LlmEvent.Token -> replyBuf.append(ev.text)
                    is LlmEvent.Usage -> { tokens = ev.totalTokens; cost = ev.estimatedCostUsd }
                    is LlmEvent.Error -> streamErr = ev.message
                    else -> Unit
                }
            }
            if (streamErr != null) {
                _uiState.update { it.copy(isAiBusy = false, aiErrorMessage = streamErr) }
                return@launch
            }
            val reply = replyBuf.toString().ifBlank { "No response received." }
            orchestrator.saveMessage(
                AiMessage(UUID.randomUUID().toString(), chatScope, "assistant", reply, profile.name, tokens, cost)
            )
            if (wantsCodeRewrite && tab != null && !tab.effectiveLargeFileMode) {
                val candidate = EditorDiffHelper.extractCodeBlockOrRaw(reply)
                if (candidate.isNotBlank() && candidate != tab.content) {
                    val diff = EditorDiffHelper.buildPendingDiff(tab.relativePath, prompt.take(48), tab.content, candidate)
                    _uiState.update { it.copy(isAiBusy = false, pendingEditorDiff = diff) }
                    return@launch
                }
            }
            _uiState.update { it.copy(isAiBusy = false) }
        }
    }

    fun togglePendingDiffHunk(hunkId: Int) {
        _uiState.update { s ->
            val d = s.pendingEditorDiff ?: return@update s
            val next = if (hunkId in d.selectedHunkIds) d.selectedHunkIds - hunkId else d.selectedHunkIds + hunkId
            s.copy(pendingEditorDiff = d.copy(selectedHunkIds = next))
        }
    }

    fun applyPendingDiff(acceptAll: Boolean) {
        val diff = _uiState.value.pendingEditorDiff ?: return
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            historyManager.createSnapshot(proj, "Auto before Editor AI diff (${diff.filePath.substringAfterLast('/')})", isAuto = true)
            val resultText = if (acceptAll) diff.newContent else EditorDiffHelper.applySelectedHunks(diff)
            updateActiveContent(resultText)
            _uiState.update { it.copy(pendingEditorDiff = null, statusMessage = "Applied AI diff to ${diff.filePath}") }
        }
    }

    fun dismissPendingDiff() = _uiState.update { it.copy(pendingEditorDiff = null) }

    private fun scheduleGhostSuggestion(content: String, cursorPos: Int) {
        ghostJob?.cancel()
        if (!settingsFlow.value.inlineAiSuggestions) return
        val profile = _uiState.value.activeProfile ?: return
        if (!orchestrator.hasRequiredApiKey(profile)) return
        ghostJob = viewModelScope.launch {
            delay(850)
            val safe = cursorPos.coerceIn(0, content.length)
            val snippetBefore = content.substring((safe - 500).coerceAtLeast(0), safe)
            val res = orchestrator.completeSingleTurn(
                profile = profile,
                prompt = "Continue the next 1 short line of code immediately after the cursor. Output ONLY code, no markdown.\n\n$snippetBefore",
                systemPrompt = "You provide ultra-concise 1-line Bedrock JSON/JS autocomplete continuations."
            )
            val line = res.getOrNull()?.trim()?.lineSequence()?.firstOrNull()?.take(90)
            if (!line.isNullOrBlank()) _uiState.update { it.copy(ghostSuggestion = line) }
        }
    }

    fun acceptGhostSuggestion(): String? {
        val g = _uiState.value.ghostSuggestion ?: return null
        _uiState.update { it.copy(ghostSuggestion = null) }
        return g
    }

    fun dismissGhostSuggestion() = _uiState.update { it.copy(ghostSuggestion = null) }

    // --- AI Model Manager delegates inside Editor ---
    fun setShowModelManager(show: Boolean) = _uiState.update { it.copy(showModelManager = show) }
    fun openModelEditor(profile: AiProviderProfile?) {
        _uiState.update {
            it.copy(
                editingProfile = profile ?: AiProviderProfile(
                    id = "prof_${UUID.randomUUID().toString().take(6)}",
                    name = "",
                    providerType = com.example.core.model.AiProviderType.GEMINI,
                    baseUrl = com.example.core.model.AiProviderType.GEMINI.defaultBaseUrl,
                    modelId = com.example.core.model.AiProviderType.GEMINI.defaultModel
                ),
                profileTestStatus = null, fetchedModels = emptyList(), fetchModelsError = null
            )
        }
    }
    fun dismissModelEditor() = _uiState.update { it.copy(editingProfile = null, profileTestStatus = null) }
    fun saveModelProfile(p: AiProviderProfile, k: String) = viewModelScope.launch {
        orchestrator.saveProfile(p, k)
        _uiState.update { it.copy(editingProfile = null, activeProfile = p) }
    }
    fun duplicateProfile(p: AiProviderProfile) = viewModelScope.launch { orchestrator.duplicateProfile(p) }
    fun reorderProfile(id: String, up: Boolean) = viewModelScope.launch { orchestrator.reorderProfile(id, up) }
    fun setDefaultProfile(id: String) = viewModelScope.launch { orchestrator.setDefaultProfile(id) }
    fun deleteProfile(p: AiProviderProfile) = viewModelScope.launch { orchestrator.deleteProfile(p.id) }
    fun testModelProfile(p: AiProviderProfile, keyOverride: String) = viewModelScope.launch {
        orchestrator.saveProfile(p, keyOverride)
        val res = orchestrator.testProfileConnection(p)
        _uiState.update { it.copy(profileTestStatus = res.fold({ "Connected: $it" }, { "Failed: ${it.message}" })) }
    }
    fun fetchModelsForDraft(p: AiProviderProfile, keyOverride: String) = viewModelScope.launch {
        val k = keyOverride.ifBlank { secretStore.getAiKey(p.id).orEmpty() }
        _uiState.update { it.copy(isFetchingModels = true, fetchModelsError = null) }
        orchestrator.fetchModelsForProfile(p, k).fold(
            onSuccess = { list -> _uiState.update { it.copy(isFetchingModels = false, fetchedModels = list) } },
            onFailure = { err -> _uiState.update { it.copy(isFetchingModels = false, fetchModelsError = err.message) } }
        )
    }

    // --- Task Runner, Snippets, Miscellaneous ---
    fun openTaskRunner() = _uiState.update { it.copy(showTaskRunner = true) }
    fun closeTaskRunner() = _uiState.update { it.copy(showTaskRunner = false) }
    fun runTerminalCommand(cmd: String) {
        if (cmd.trim().equals("clear", true)) {
            _uiState.update { it.copy(terminalLogs = listOf("Terminal cleared.")) }
            return
        }
        viewModelScope.launch {
            val out = terminalRunner.executeWhitelisted(cmd, _uiState.value.activeProject, _uiState.value.activeTab) { formatActiveFile() }
            _uiState.update { it.copy(terminalLogs = (it.terminalLogs + out).takeLast(200)) }
        }
    }

    fun toggleFold(startLine: Int) = _uiState.update { s ->
        val next = if (startLine in s.collapsedLines) s.collapsedLines - startLine else s.collapsedLines + startLine
        s.copy(collapsedLines = next)
    }

    fun adjustFontSize(delta: Float) = viewModelScope.launch {
        settingsDataStore.setFontSize(settingsFlow.value.fontSizeSp + delta)
    }

    fun saveCustomSnippet(name: String, body: String) = viewModelScope.launch {
        settingsDataStore.saveCustomSnippet(name, body)
        _uiState.update { it.copy(statusMessage = "Saved snippet '$name'") }
    }

    fun applyQuickFix(issue: ValidationIssue) {
        val fix = issue.quickFixContent ?: return
        val tab = _uiState.value.activeTab ?: return
        if (issue.ruleCode == "MANIFEST_UUID_MISSING") {
            updateActiveContent(tab.content.replace("\"header\": {", "\"header\": {\n    \"uuid\": \"$fix\","))
        }
    }

    fun clearStatus() = _uiState.update { it.copy(statusMessage = null) }

    private fun scheduleAutoSaveAndLint(tabIdx: Int) {
        autoSaveJob?.cancel()
        autoSaveJob = viewModelScope.launch {
            delay(500)
            refreshFileIntelligence()
            if (settingsFlow.value.autoSaveEnabled) saveTab(tabIdx)
        }
    }

    private fun refreshFileIntelligence() {
        val proj = _uiState.value.activeProject ?: return
        val tab = _uiState.value.activeTab ?: return
        if (tab.effectiveLargeFileMode) {
            _uiState.update { it.copy(issues = emptyList(), foldRegions = emptyList(), outlineItems = emptyList()) }
            return
        }
        val issues = validator.validateSingleFile(proj, tab.relativePath, tab.content)
        val folds = codeIntelligence.findFoldRegions(tab.content)
        val outline = EditorOperations.extractOutline(tab.content, tab.fileType)
        _uiState.update { it.copy(issues = issues, foldRegions = folds, outlineItems = outline) }
    }

    private fun persistSession() {
        val proj = _uiState.value.activeProject ?: return
        val state = _uiState.value
        viewModelScope.launch {
            settingsDataStore.saveEditorSession(
                SavedEditorSession(
                    projectId = proj.id,
                    tabs = state.tabs.map { SavedEditorTabState(it.relativePath, it.cursorOffset, it.targetLine) },
                    activeIndex = state.activeTabIndex
                )
            )
        }
    }

    private fun detectFileEol(file: File): String? = runCatching {
        file.inputStream().use { ins ->
            val buf = ByteArray(4096)
            val n = ins.read(buf)
            if (n <= 0) return null
            val s = String(buf, 0, n, StandardCharsets.UTF_8)
            if (s.contains("\r\n")) "CRLF" else if (s.contains('\n')) "LF" else null
        }
    }.getOrNull()

    private fun extractCurrentWord(text: String, cursor: Int): String {
        val safe = cursor.coerceIn(0, text.length)
        var s = safe
        while (s > 0 && (text[s - 1].isLetterOrDigit() || text[s - 1] in "_:.-@")) s--
        return text.substring(s, safe)
    }

    private fun closeAllDocuments() {
        documents.values.forEach { it.close() }
        documents.clear()
    }

    override fun onCleared() {
        closeAllDocuments()
        super.onCleared()
    }
}
