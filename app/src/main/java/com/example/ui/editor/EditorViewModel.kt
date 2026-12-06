package com.example.ui.editor

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.database.BookmarkDao
import com.example.core.database.EditorBookmarkEntity
import com.example.core.datastore.SavedEditorSession
import com.example.core.datastore.SavedEditorTabState
import com.example.core.datastore.SettingsDataStore
import com.example.core.diagnostics.StudioDiagnostics
import com.example.core.model.AddonProject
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
import com.example.feature.editor.CursorMetricsSnapshot
import com.example.feature.editor.EditorDiffHelper
import com.example.feature.editor.EditorOperations
import com.example.feature.editor.LargeTextDocument
import com.example.feature.editor.SearchMatch
import com.example.feature.editor.SoraFileStreamer
import com.example.feature.editor.SoraTabPool
import com.example.feature.editor.SoraTabSession
import com.example.ui.StudioSharedState
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.rosemoe.sora.text.Content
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
    @ApplicationContext private val context: Context,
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

    private val recoveryDir: File by lazy {
        File(context.cacheDir, "editor_eviction_recovery").apply { mkdirs() }
    }
    private val tabPool = SoraTabPool(maxCachedSessions = 5).apply {
        onEvict = { evicted ->
            if (evicted.isDirty && evicted.file != null) {
                // Flush unsaved edits to cache recovery file asynchronously on eviction so RAM stays flat
                val recoveryFile = recoveryFileFor(evicted.relativePath)
                viewModelScope.launch(Dispatchers.IO) {
                    SoraFileStreamer.saveAtomically(evicted, recoveryFile)
                }
            }
        }
    }

    private val navBackStack = ArrayDeque<NavLocation>()
    private val navForwardStack = ArrayDeque<NavLocation>()
    private var currentNavLocation: NavLocation? = null

    private var fileLoadJob: Job? = null
    private var autoSaveJob: Job? = null
    private var intelJob: Job? = null
    private var todoJob: Job? = null
    private var problemsJob: Job? = null
    private var projectSearchJob: Job? = null
    private var cursorIntelJob: Job? = null
    private var largeSearchJob: Job? = null
    private var ghostJob: Job? = null
    private var aiJob: Job? = null
    private var pendingAiAction: PendingEditorAiAction? = null

    init {
        StudioDiagnostics.uiResetHandlers["editor"] = {
            fileLoadJob?.cancel()
            largeSearchJob?.cancel()
            aiJob?.cancel()
            ghostJob?.cancel()
            intelJob?.cancel()
            _uiState.update {
                it.copy(
                    loadingFilePath = null,
                    loadingProgress = 0f,
                    isSearchingLargeFile = false,
                    isAiBusy = false,
                    isFetchingModels = false,
                    showAiSheet = false,
                    showTaskRunner = false,
                    compareDiff = null,
                    pendingEditorDiff = null,
                    ghostSuggestion = null,
                    aiErrorMessage = null
                )
            }
        }
        StudioDiagnostics.workerRestartHandlers["editor"] = { refreshFileIntelligence() }
        StudioDiagnostics.cacheTrimHandlers["editor"] = { level ->
            if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
                val activePath = _uiState.value.activeTab?.relativePath
                _uiState.value.tabs.forEach { t ->
                    if (t.relativePath != activePath && !t.isDirty) {
                        tabPool.remove(t.relativePath)
                    }
                }
                _uiState.update { it.copy(fetchedModels = emptyList(), projectSearchResults = emptyList(), largeSearchMatches = emptyList()) }
            }
        }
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
                    closeAllSessions()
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
            combine(sharedState.activeProjectFlow, _uiState) { proj, st ->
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
        viewModelScope.launch {
            sharedState.projectDeletedEvents.collect { deletedId ->
                val activeId = _uiState.value.activeProject?.id
                if (activeId == deletedId) {
                    fileLoadJob?.cancel()
                    autoSaveJob?.cancel()
                    cursorIntelJob?.cancel()
                    largeSearchJob?.cancel()
                    ghostJob?.cancel()
                    aiJob?.cancel()
                    closeAllSessions()
                    navBackStack.clear(); navForwardStack.clear(); currentNavLocation = null
                    _uiState.update { s ->
                        EditorUiState(
                            activeProject = null,
                            profiles = s.profiles,
                            activeProfile = s.activeProfile,
                            keyReadyMap = s.keyReadyMap
                        )
                    }
                    sharedState.updateActiveEditorPath(null)
                }
                clearRecoveryForProject(deletedId)
            }
        }
    }

    private fun clearRecoveryForProject(projectId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            recoveryDir.listFiles()
                ?.filter { it.name.startsWith("${projectId}_") }
                ?.forEach { it.delete() }
        }
    }

    private fun publishDirtyCount() {
        val proj = _uiState.value.activeProject ?: return
        val dirtyCount = _uiState.value.tabs.count { it.isDirty }
        sharedState.updateDirtyTabCount(proj.id, dirtyCount)
    }

    fun getSession(relativePath: String): SoraTabSession? = tabPool.get(relativePath)

    fun readActiveFullTextIfSafe(): String? {
        val tab = _uiState.value.activeTab ?: return null
        return tabPool.get(tab.relativePath)?.readFullTextIfSafe()
    }

    fun readActiveSelectedText(): String {
        val tab = _uiState.value.activeTab ?: return ""
        return tabPool.get(tab.relativePath)?.readSelectedText().orEmpty()
    }

    fun getCurrentIndent(): String {
        val tab = _uiState.value.activeTab ?: return ""
        return tabPool.get(tab.relativePath)?.getCurrentLineIndent().orEmpty()
    }

    private suspend fun restoreOrOpenDefaultFiles(proj: AddonProject) {
        val files = workspaceManager.listFiles(proj).filter { !it.isDirectory }
        _uiState.update { it.copy(projectFiles = files) }
        val saved = settingsDataStore.editorSessionsFlow.first()[proj.id]
        val validSaved = saved?.tabs?.filter { t -> files.any { it.relativePath == t.relativePath } }.orEmpty()
        if (validSaved.isNotEmpty()) {
            val idxToSelect = (saved?.activeIndex ?: 0).coerceIn(0, validSaved.lastIndex)
            // Keep metadata tabs lightweight and only hydrate active tab on startup to avoid loading 30 buffers at launch
            val placeholderTabs = validSaved.map { t ->
                val f = runCatching { workspaceManager.resolveSafe(proj, t.relativePath) }.getOrNull()
                EditorTab(
                    relativePath = t.relativePath,
                    targetLine = t.scrollLine.coerceAtLeast(1),
                    fileSizeBytes = f?.length() ?: 0L,
                    isLargeFileMode = (f?.length() ?: 0L) > settingsFlow.value.largeFileThresholdBytes
                )
            }
            _uiState.update { it.copy(tabs = placeholderTabs, activeTabIndex = idxToSelect) }
            val chosen = placeholderTabs.getOrNull(idxToSelect)
            if (chosen != null) {
                openFileInternal(proj, chosen.relativePath, chosen.targetLine, select = true, pushHistory = false)
            }
        } else {
            val defaultFile = files.firstOrNull { it.relativePath.endsWith("manifest.json") }
                ?: files.firstOrNull { it.fileType == FileType.JSON || it.fileType == FileType.SCRIPT }
            if (defaultFile != null) openFile(defaultFile.relativePath, 1, pushHistory = false)
        }
    }

    fun openFile(relativePath: String, line: Int = 1, pushHistory: Boolean = true) {
        val proj = _uiState.value.activeProject ?: return
        val existingIdx = _uiState.value.tabs.indexOfFirst { it.relativePath == relativePath }
        val existingSession = tabPool.get(relativePath)
        if (existingIdx >= 0 && existingSession != null) {
            if (pushHistory) pushNavLocation(relativePath, line)
            _uiState.update { state ->
                val updated = state.tabs.toMutableList()
                updated[existingIdx] = updated[existingIdx].copy(
                    targetLine = line.coerceAtLeast(1),
                    cursorLine = line.coerceAtLeast(1)
                )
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
        proj: AddonProject,
        relativePath: String,
        line: Int,
        select: Boolean,
        pushHistory: Boolean
    ) {
        val file = runCatching { workspaceManager.resolveSafe(proj, relativePath) }.getOrNull() ?: return
        if (!file.exists() || !file.isFile) return
        StudioDiagnostics.trackJob("editor_open_file")
        _uiState.update { it.copy(loadingFilePath = relativePath, loadingProgress = 0.03f) }
        try {
            val settings = settingsFlow.value
            val charset = if (settings.defaultEncoding == "UTF-16") StandardCharsets.UTF_16 else StandardCharsets.UTF_8

            val recoveryFile = recoveryFileFor(relativePath)
            val sourceFile = if (recoveryFile.exists()) recoveryFile else file

            val session = runCatching {
                SoraFileStreamer.openStreamed(
                    file = sourceFile,
                    relativePath = relativePath,
                    charset = charset,
                    largeFileThresholdBytes = settings.largeFileThresholdBytes,
                    onProgress = { pct -> _uiState.update { it.copy(loadingProgress = pct) } }
                )
            }.getOrElse { err ->
                if (err is kotlinx.coroutines.CancellationException) throw err
                _uiState.update {
                    it.copy(
                        loadingFilePath = null,
                        loadingProgress = 0f,
                        statusMessage = "Failed to open $relativePath: ${err.message}"
                    )
                }
                return
            }

        val finalSession = if (recoveryFile.exists()) {
            // Re-point session back to the real workspace file and mark dirty so user can save recovered edits
            SoraTabSession(
                relativePath = relativePath,
                file = file,
                fileSizeBytes = file.length(),
                content = session.content,
                largeDocument = session.largeDocument,
                windowStartLine0 = session.windowStartLine0,
                windowLineCount = session.windowLineCount,
                isWindowedLargeMode = session.isWindowedLargeMode,
                isDirty = true,
                eol = session.eol,
                encoding = session.encoding,
                isLargeFileMode = session.isLargeFileMode
            ).also {
                recoveryFile.delete()
            }
        } else {
            session
        }
        finalSession.cursorLine1 = line.coerceAtLeast(1)
        tabPool.put(finalSession)

        val newTab = EditorTab(
            relativePath = relativePath,
            isDirty = finalSession.isDirty,
            targetLine = line.coerceAtLeast(1),
            cursorLine = line.coerceAtLeast(1),
            eol = finalSession.eol,
            encoding = finalSession.encoding,
            isLargeFileMode = finalSession.isLargeFileMode,
            fileSizeBytes = finalSession.fileSizeBytes,
            lineCount = finalSession.totalLineCount,
            documentVersion = finalSession.documentVersion
        )
        if (pushHistory) pushNavLocation(relativePath, line)
        _uiState.update { state ->
            val existingIdx = state.tabs.indexOfFirst { it.relativePath == relativePath }
            val nextTabs = state.tabs.toMutableList()
            val targetIdx = if (existingIdx >= 0) {
                nextTabs[existingIdx] = newTab
                existingIdx
            } else {
                nextTabs.add(newTab)
                nextTabs.lastIndex
            }
            state.copy(
                tabs = nextTabs,
                activeTabIndex = if (select || state.activeTabIndex < 0) targetIdx else state.activeTabIndex,
                activeCursorLine = newTab.cursorLine,
                activeCursorColumn = 1,
                loadingFilePath = null,
                loadingProgress = 1f
            )
        }
        sharedState.updateActiveEditorPath(relativePath)
        persistSession()
        refreshFileIntelligence()
        } finally {
            _uiState.update { it.copy(loadingFilePath = null) }
            StudioDiagnostics.finishJob("editor_open_file")
        }
    }

    fun cancelFileLoad() {
        fileLoadJob?.cancel()
        _uiState.update { it.copy(loadingFilePath = null, loadingProgress = 0f, statusMessage = "Cancelled opening file") }
    }

    fun selectTab(index: Int) {
        val tab = _uiState.value.tabs.getOrNull(index) ?: return
        val session = tabPool.get(tab.relativePath)
        if (session == null) {
            // Re-hydrate lazily if tab was evicted from LRU pool
            openFile(tab.relativePath, tab.cursorLine.coerceAtLeast(1), pushHistory = true)
            return
        }
        pushNavLocation(tab.relativePath, tab.cursorLine)
        _uiState.update {
            it.copy(
                activeTabIndex = index,
                activeCursorLine = tab.cursorLine,
                activeCursorColumn = tab.cursorColumn,
                ghostSuggestion = null
            )
        }
        sharedState.updateActiveEditorPath(tab.relativePath)
        persistSession()
        refreshFileIntelligence()
    }

    fun setSecondaryTab(index: Int) = _uiState.update { it.copy(secondaryTabIndex = index) }

    fun closeTab(index: Int) {
        val state = _uiState.value
        val tab = state.tabs.getOrNull(index) ?: return
        val session = tabPool.get(tab.relativePath)
        val proj = state.activeProject
        if (tab.isDirty && session != null && proj != null) {
            val targetFile = runCatching { workspaceManager.resolveSafe(proj, tab.relativePath) }.getOrNull()
            if (targetFile != null) {
                viewModelScope.launch(Dispatchers.IO) {
                    SoraFileStreamer.saveAtomically(session, targetFile)
                    tabPool.remove(tab.relativePath)
                    recoveryFileFor(tab.relativePath).delete()
                }
            } else {
                tabPool.remove(tab.relativePath)
            }
        } else {
            tabPool.remove(tab.relativePath)
            recoveryFileFor(tab.relativePath).delete()
        }

        val nextTabs = state.tabs.toMutableList().apply { removeAt(index) }
        val nextActive = when {
            nextTabs.isEmpty() -> -1
            state.activeTabIndex > index -> state.activeTabIndex - 1
            state.activeTabIndex >= nextTabs.size -> nextTabs.lastIndex
            else -> state.activeTabIndex
        }
        _uiState.update { it.copy(tabs = nextTabs, activeTabIndex = nextActive) }
        val nextActiveTab = nextTabs.getOrNull(nextActive)
        sharedState.updateActiveEditorPath(nextActiveTab?.relativePath)
        if (nextActiveTab != null && tabPool.get(nextActiveTab.relativePath) == null && proj != null) {
            openFile(nextActiveTab.relativePath, nextActiveTab.cursorLine)
        }
        persistSession()
    }

    fun toggleLargeFileModeOverride() {
        val state = _uiState.value
        val idx = state.activeTabIndex
        val tab = state.activeTab ?: return
        val session = tabPool.get(tab.relativePath)
        if (session?.isWindowedLargeMode == true) {
            _uiState.update { it.copy(statusMessage = "Files exceeding heap headroom remain in Paged Window Mode for memory safety.") }
            return
        }
        val nextOverride = !tab.effectiveLargeFileMode
        session?.manualLargeFileOverride = nextOverride
        val updated = tab.copy(manualLargeFileOverride = nextOverride)
        val nextTabs = state.tabs.toMutableList().apply { set(idx, updated) }
        _uiState.update { it.copy(tabs = nextTabs) }
        refreshFileIntelligence()
    }

    fun loadWindowChunk(startLine0: Int) {
        val tab = _uiState.value.activeTab ?: return
        val session = tabPool.get(tab.relativePath) ?: return
        val idx = _uiState.value.activeTabIndex
        viewModelScope.launch {
            session.loadWindow(startLine0)
            session.documentVersion++
            _uiState.update { s ->
                val list = s.tabs.toMutableList()
                if (idx in list.indices) {
                    list[idx] = list[idx].copy(
                        targetLine = 1,
                        documentVersion = session.documentVersion
                    )
                }
                s.copy(tabs = list, statusMessage = "Loaded lines ${session.windowStartLine0 + 1}..${session.windowStartLine0 + session.windowLineCount}")
            }
        }
    }

    /**
     * Invoked from Sora [io.github.rosemoe.sora.event.ContentChangeEvent] with ONLY lightweight counters.
     * Never copies or hoists full document text into Compose state.
     */
    fun onEditorContentMutated(lineCount: Int, canUndo: Boolean, canRedo: Boolean) {
        val state = _uiState.value
        val idx = state.activeTabIndex
        val tab = state.tabs.getOrNull(idx) ?: return
        val session = tabPool.get(tab.relativePath)
        session?.isDirty = true
        val effectiveLines = if (session?.isWindowedLargeMode == true) session.totalLineCount else lineCount
        val nextTabs = state.tabs.toMutableList().apply {
            set(idx, tab.copy(isDirty = true, lineCount = effectiveLines))
        }
        _uiState.update {
            it.copy(
                tabs = nextTabs,
                canUndo = canUndo,
                canRedo = canRedo,
                ghostSuggestion = null
            )
        }
        publishDirtyCount()
        scheduleAutoSaveAndLint(idx)
        scheduleGhostSuggestion()
    }

    fun onCursorMetricsChanged(snapshot: CursorMetricsSnapshot) {
        val state = _uiState.value
        val idx = state.activeTabIndex
        val tab = state.tabs.getOrNull(idx) ?: return
        val session = tabPool.get(tab.relativePath)
        session?.cursorLine1 = snapshot.line1
        session?.cursorColumn1 = snapshot.column1

        val nextTabs = state.tabs.toMutableList()
        nextTabs[idx] = tab.copy(
            cursorLine = snapshot.line1,
            cursorColumn = snapshot.column1,
            selectionLength = snapshot.selectionLength,
            lineCount = if (session?.isWindowedLargeMode == true) session.totalLineCount else snapshot.lineCount
        )
        val doc = EditorOperations.lookupQuickDoc(snapshot.wordUnderCursor)
        val suggestions = if (!tab.effectiveLargeFileMode && snapshot.wordUnderCursor.length >= 2) {
            codeIntelligence.suggestionsForPrefix(snapshot.wordUnderCursor, state.activeProject)
        } else {
            emptyList()
        }
        _uiState.update {
            it.copy(
                tabs = nextTabs,
                activeCursorLine = snapshot.line1,
                activeCursorColumn = snapshot.column1,
                activeSelectionLength = snapshot.selectionLength,
                quickDocInfo = doc,
                suggestions = suggestions
            )
        }

        if (!tab.effectiveLargeFileMode && session != null && session.content.length <= 512_000) {
            cursorIntelJob?.cancel()
            cursorIntelJob = viewModelScope.launch(Dispatchers.Default) {
                delay(120)
                val full = session.readFullTextIfSafe(512_000) ?: return@launch
                val bc = EditorOperations.computeBreadcrumb(full, snapshot.line1, tab.fileType)
                _uiState.update { it.copy(breadcrumb = bc) }
            }
        } else {
            _uiState.update { it.copy(breadcrumb = "Ln ${snapshot.line1}, Col ${snapshot.column1}") }
        }
    }

    fun updateFirstVisibleLine(firstVisibleLine1: Int) {
        val tab = _uiState.value.activeTab ?: return
        if (tab.effectiveLargeFileMode) return
        val session = tabPool.get(tab.relativePath) ?: return
        val text = session.readFullTextIfSafe(256_000) ?: return
        val sticky = EditorOperations.computeStickyScopeHeader(text, firstVisibleLine1, tab.fileType)
        if (sticky != _uiState.value.stickyScopeHeader) {
            _uiState.update { it.copy(stickyScopeHeader = sticky) }
        }
    }

    fun replaceActiveBufferText(newText: String, controller: SoraEditorController?) {
        val state = _uiState.value
        val idx = state.activeTabIndex
        val tab = state.activeTab ?: return
        val session = tabPool.get(tab.relativePath)
        if (controller != null && controller.boundPath == tab.relativePath) {
            controller.replaceWholeContent(newText)
        } else if (session != null) {
            session.content = Content(newText)
            session.documentVersion++
            session.isDirty = true
            val nextTabs = state.tabs.toMutableList().apply {
                set(idx, tab.copy(isDirty = true, lineCount = session.content.lineCount, documentVersion = session.documentVersion))
            }
            _uiState.update { it.copy(tabs = nextTabs) }
        }
        refreshFileIntelligence()
    }

    fun saveActiveFile(controller: SoraEditorController? = null) = saveTab(_uiState.value.activeTabIndex, controller)

    private fun saveTab(idx: Int, controller: SoraEditorController? = null) {
        val proj = _uiState.value.activeProject ?: return
        val tab = _uiState.value.tabs.getOrNull(idx) ?: return
        val session = tabPool.get(tab.relativePath) ?: return
        viewModelScope.launch {
            if (settingsFlow.value.formatOnSave && !tab.effectiveLargeFileMode) {
                val raw = session.readFullTextIfSafe()
                if (raw != null) {
                    val formatted = when (tab.fileType) {
                        FileType.JSON, FileType.MODEL -> codeIntelligence.formatJson(raw).getOrNull()
                        FileType.SCRIPT -> codeIntelligence.formatJavaScript(raw)
                        else -> null
                    }
                    if (formatted != null && formatted != raw) {
                        replaceActiveBufferText(formatted, controller)
                    }
                }
            }
            val targetFile = workspaceManager.resolveSafe(proj, tab.relativePath)
            val eolStr = if (tab.eol == "CRLF") "\r\n" else "\n"
            val charset: Charset = if (tab.encoding == "UTF-16") StandardCharsets.UTF_16 else StandardCharsets.UTF_8
            SoraFileStreamer.saveAtomically(session, targetFile, eolStr, charset).onSuccess {
                recoveryFileFor(tab.relativePath).delete()
                _uiState.update { s ->
                    val list = s.tabs.toMutableList()
                    if (idx in list.indices) list[idx] = list[idx].copy(isDirty = false)
                    s.copy(tabs = list, statusMessage = "Saved ${tab.fileName} (${tab.eol} • ${tab.encoding})")
                }
                publishDirtyCount()
                persistSession()
                refreshFileIntelligence()
            }.onFailure { err ->
                _uiState.update { it.copy(statusMessage = "Save failed: ${err.message}") }
            }
        }
    }

    fun setTabEol(eol: String) {
        val idx = _uiState.value.activeTabIndex
        val tab = _uiState.value.tabs.getOrNull(idx) ?: return
        tabPool.get(tab.relativePath)?.apply { this.eol = eol; isDirty = true }
        _uiState.update { s ->
            val list = s.tabs.toMutableList().apply { set(idx, tab.copy(eol = eol, isDirty = true)) }
            s.copy(tabs = list)
        }
    }

    fun setTabEncoding(encoding: String) {
        val idx = _uiState.value.activeTabIndex
        val tab = _uiState.value.tabs.getOrNull(idx) ?: return
        tabPool.get(tab.relativePath)?.apply { this.encoding = encoding; isDirty = true }
        _uiState.update { s ->
            val list = s.tabs.toMutableList().apply { set(idx, tab.copy(encoding = encoding, isDirty = true)) }
            s.copy(tabs = list)
        }
    }

    fun formatActiveFile(controller: SoraEditorController? = null) {
        val tab = _uiState.value.activeTab ?: return
        val content = readActiveFullTextIfSafe() ?: run {
            _uiState.update { it.copy(statusMessage = "Auto-format skipped for >2 MB files to preserve RAM") }
            return
        }
        when (tab.fileType) {
            FileType.JSON, FileType.MODEL -> codeIntelligence.formatJson(content).fold(
                onSuccess = { replaceActiveBufferText(it, controller) },
                onFailure = { _uiState.update { s -> s.copy(statusMessage = "Invalid JSON: ${it.message}") } }
            )
            FileType.SCRIPT -> replaceActiveBufferText(codeIntelligence.formatJavaScript(content), controller)
            else -> _uiState.update { it.copy(statusMessage = "Formatting supported for JSON and JS") }
        }
    }

    // --- Line & Block Ops ---
    fun runLineOp(opName: String, lineIndex0: Int, endLine0: Int = lineIndex0, controller: SoraEditorController? = null) {
        val tab = _uiState.value.activeTab ?: return
        val content = readActiveFullTextIfSafe() ?: run {
            _uiState.update { it.copy(statusMessage = "Full-file line transforms paused for >2 MB files") }
            return
        }
        val updated = when (opName) {
            "up" -> EditorOperations.moveLineUp(content, lineIndex0).first
            "down" -> EditorOperations.moveLineDown(content, lineIndex0).first
            "dup" -> EditorOperations.duplicateLine(content, lineIndex0)
            "del" -> EditorOperations.deleteLine(content, lineIndex0)
            "join" -> EditorOperations.joinLines(content, lineIndex0, lineIndex0 + 1)
            "comment" -> EditorOperations.toggleCommentLine(content, lineIndex0, endLine0, tab.fileType)
            "sort_asc" -> EditorOperations.sortLines(content, lineIndex0, endLine0, true)
            "trim" -> EditorOperations.trimTrailingWhitespace(content)
            else -> content
        }
        if (updated != content) replaceActiveBufferText(updated, controller)
    }

    fun applyBlockEdit(
        startLine1: Int,
        endLine1: Int,
        prefix: String,
        suffix: String,
        find: String,
        replace: String,
        controller: SoraEditorController? = null
    ) {
        val content = readActiveFullTextIfSafe() ?: return
        var next = EditorOperations.applyPrefixSuffixBlock(content, startLine1 - 1, endLine1 - 1, prefix, suffix)
        if (find.isNotEmpty()) {
            next = EditorOperations.replaceInLineRange(next, startLine1 - 1, endLine1 - 1, find, replace)
        }
        replaceActiveBufferText(next, controller)
    }

    fun renameLocalIdentifier(oldName: String, newName: String, controller: SoraEditorController? = null) {
        val content = readActiveFullTextIfSafe() ?: return
        val next = EditorOperations.renameIdentifierInFile(content, oldName, newName)
        if (next != content) {
            replaceActiveBufferText(next, controller)
            _uiState.update { it.copy(statusMessage = "Renamed '$oldName' -> '$newName'") }
        }
    }

    // --- Navigation History, Bookmarks, TODOs, Problems ---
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

    fun toggleBookmarkAt(line1: Int) {
        val proj = _uiState.value.activeProject ?: return
        val tab = _uiState.value.activeTab ?: return
        val session = tabPool.get(tab.relativePath)
        viewModelScope.launch {
            val existing = _uiState.value.bookmarks.firstOrNull { it.relativePath == tab.relativePath && it.line == line1 }
            if (existing != null) {
                bookmarkDao.deleteById(existing.id)
                _uiState.update { it.copy(statusMessage = "Removed bookmark at L$line1") }
            } else {
                val preview = session?.let {
                    runCatching { it.content.getLineString((line1 - 1).coerceIn(0, (it.content.lineCount - 1).coerceAtLeast(0))) }.getOrNull()
                }?.trim()?.take(60).orEmpty()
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
        todoJob?.cancel()
        todoJob = viewModelScope.launch(Dispatchers.IO) {
            StudioDiagnostics.trackJob("editor_scan_todos")
            try {
                val found = EditorOperations.scanTodosInProject(proj)
                _uiState.update { it.copy(todos = found) }
            } finally {
                StudioDiagnostics.finishJob("editor_scan_todos")
            }
        }
    }

    fun scanAllProjectProblems() {
        val proj = _uiState.value.activeProject ?: return
        problemsJob?.cancel()
        problemsJob = viewModelScope.launch(Dispatchers.IO) {
            StudioDiagnostics.trackJob("editor_scan_problems")
            try {
                val st = settingsFlow.value
                val all = validator.validateProject(proj, st) + EditorOperations.detectProjectHygieneIssues(proj)
                _uiState.update { it.copy(projectProblems = all) }
            } finally {
                StudioDiagnostics.finishJob("editor_scan_problems")
            }
        }
    }

    // --- Large-File Streamed Search & Project Search & JSON Tools ---
    fun searchInActiveLargeFile(query: String, useRegex: Boolean) {
        val tab = _uiState.value.activeTab ?: return
        val session = tabPool.get(tab.relativePath) ?: return
        largeSearchJob?.cancel()
        largeSearchJob = viewModelScope.launch(Dispatchers.IO) {
            StudioDiagnostics.trackJob("editor_large_search")
            _uiState.update { it.copy(isSearchingLargeFile = true, largeSearchMatches = emptyList()) }
            try {
                val largeDoc = session.largeDocument
                if (largeDoc != null) {
                    val acc = mutableListOf<SearchMatch>()
                    largeDoc.searchCancellable(query, useRegex).collect { batch ->
                        acc += batch
                        _uiState.update { it.copy(largeSearchMatches = acc.toList()) }
                    }
                } else {
                    val acc = mutableListOf<SearchMatch>()
                    val rx = if (useRegex) runCatching { Regex(query) }.getOrNull() else null
                    val content = session.content
                    for (i in 0 until content.lineCount) {
                        val line = content.getLineString(i)
                        val range = if (rx != null) rx.find(line)?.range else {
                            val p = line.indexOf(query, ignoreCase = true)
                            if (p >= 0) p until (p + query.length) else null
                        }
                        if (range != null) {
                            acc += SearchMatch(tab.relativePath, i + 1, line.trim().take(120), range)
                            if (acc.size >= 300) break
                        }
                    }
                    _uiState.update { it.copy(largeSearchMatches = acc) }
                }
            } finally {
                _uiState.update { it.copy(isSearchingLargeFile = false) }
                StudioDiagnostics.finishJob("editor_large_search")
            }
        }
    }

    fun cancelLargeSearch() {
        largeSearchJob?.cancel()
        _uiState.update { it.copy(isSearchingLargeFile = false) }
    }

    fun searchAcrossProject(query: String, useRegex: Boolean) {
        val proj = _uiState.value.activeProject ?: return
        projectSearchJob?.cancel()
        projectSearchJob = viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(projectSearchResults = codeIntelligence.searchInProject(proj, query, useRegex)) }
        }
    }

    fun replaceAcrossProject(query: String, replacement: String, useRegex: Boolean, controller: SoraEditorController? = null) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val count = codeIntelligence.replaceAcrossProject(proj, query, replacement, useRegex)
            _uiState.update { it.copy(statusMessage = "Replaced in $count file(s)") }
            _uiState.value.activeTab?.let { tab ->
                val fresh = workspaceManager.readText(proj, tab.relativePath)
                withContext(Dispatchers.Main) { replaceActiveBufferText(fresh, controller) }
            }
        }
    }

    fun evaluateJsonPath(query: String) {
        val raw = readActiveFullTextIfSafe() ?: return
        EditorOperations.evaluateJsonPath(raw, query).fold(
            onSuccess = { out -> _uiState.update { it.copy(jsonPathResult = out) } },
            onFailure = { err -> _uiState.update { it.copy(jsonPathResult = "Error: ${err.message}") } }
        )
    }

    fun sortJsonKeys(controller: SoraEditorController? = null) {
        val raw = readActiveFullTextIfSafe() ?: return
        EditorOperations.sortJsonKeys(raw).fold(
            onSuccess = { replaceActiveBufferText(it, controller); _uiState.update { s -> s.copy(statusMessage = "Sorted JSON keys A-Z") } },
            onFailure = { _uiState.update { s -> s.copy(statusMessage = "Invalid JSON: ${it.message}") } }
        )
    }

    fun minifyJson(controller: SoraEditorController? = null) {
        val raw = readActiveFullTextIfSafe() ?: return
        EditorOperations.minifyJson(raw).fold(
            onSuccess = { replaceActiveBufferText(it, controller); _uiState.update { s -> s.copy(statusMessage = "Minified JSON") } },
            onFailure = { _uiState.update { s -> s.copy(statusMessage = "Invalid JSON: ${it.message}") } }
        )
    }

    fun convertActiveFormatVersion(target: MinecraftTargetVersion, controller: SoraEditorController? = null) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            val updated = versionConverter.migrateProjectToVersion(proj, target)
            _uiState.update { it.copy(statusMessage = "Migrated ${updated.size} file(s) to ${target.displayName}") }
            _uiState.value.activeTab?.let { tab ->
                val fresh = workspaceManager.readText(proj, tab.relativePath)
                replaceActiveBufferText(fresh, controller)
            }
        }
    }

    fun compareWithProjectFile(otherRelPath: String) {
        val proj = _uiState.value.activeProject ?: return
        val tab = _uiState.value.activeTab ?: return
        val curText = readActiveFullTextIfSafe() ?: "(File > 2 MB — open in Paged Window Mode)"
        viewModelScope.launch {
            val otherText = workspaceManager.readText(proj, otherRelPath)
            val lines = DiffEngine.computeLineDiff(otherText, curText)
            _uiState.update { it.copy(compareDiff = CompareDiffState(otherRelPath, tab.relativePath, lines)) }
        }
    }

    fun compareWithSnapshot(snapshotId: String) {
        val tab = _uiState.value.activeTab ?: return
        val snap = _uiState.value.snapshots.firstOrNull { it.id == snapshotId } ?: return
        val curText = readActiveFullTextIfSafe() ?: "(File > 2 MB)"
        viewModelScope.launch {
            val old = historyManager.readSingleFileText(snap, tab.relativePath) ?: "(File did not exist in snapshot)"
            val lines = DiffEngine.computeLineDiff(old, curText)
            _uiState.update { it.copy(compareDiff = CompareDiffState("Snapshot: ${snap.label}", tab.relativePath, lines)) }
        }
    }

    fun compareWithGitHead() {
        val proj = _uiState.value.activeProject ?: return
        val tab = _uiState.value.activeTab ?: return
        val curText = readActiveFullTextIfSafe() ?: "(File > 2 MB)"
        viewModelScope.launch {
            gitHubRepository.fetchFileAtRemoteHead(proj, tab.relativePath).fold(
                onSuccess = { headText ->
                    val lines = DiffEngine.computeLineDiff(headText, curText)
                    _uiState.update { it.copy(compareDiff = CompareDiffState("Git HEAD", tab.relativePath, lines)) }
                },
                onFailure = { err -> _uiState.update { it.copy(statusMessage = "Git HEAD compare failed: ${err.message}") } }
            )
        }
    }

    fun closeCompareDialog() = _uiState.update { it.copy(compareDiff = null) }

    // --- Editor AI Sheet & Inline Diff Preview ---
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
        val fileSnapshot = if (scope != EditorAiScope.SELECTION && tab != null) readActiveFullTextIfSafe() ?: selectionText else selectionText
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
            StudioDiagnostics.trackJob("editor_ai")
            _uiState.update { it.copy(isAiBusy = true, aiErrorMessage = null) }
            try {
                val userMsg = AiMessage(UUID.randomUUID().toString(), chatScope, "user", fullPrompt)
                orchestrator.saveMessage(userMsg)
                val sys = orchestrator.buildSystemContext(
                    project = if (scope == EditorAiScope.PROJECT) proj else null,
                    mode = if (wantsCodeRewrite) AiMode.EDIT else AiMode.CHAT,
                    activeFilePath = tab?.relativePath,
                    activeFileContent = fileSnapshot,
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
                val currentFileText = readActiveFullTextIfSafe()
                if (wantsCodeRewrite && tab != null && !tab.effectiveLargeFileMode && currentFileText != null) {
                    val candidate = EditorDiffHelper.extractCodeBlockOrRaw(reply)
                    if (candidate.isNotBlank() && candidate != currentFileText) {
                        val diff = EditorDiffHelper.buildPendingDiff(tab.relativePath, prompt.take(48), currentFileText, candidate)
                        _uiState.update { it.copy(isAiBusy = false, pendingEditorDiff = diff) }
                        return@launch
                    }
                }
                _uiState.update { it.copy(isAiBusy = false) }
            } finally {
                _uiState.update { it.copy(isAiBusy = false) }
                StudioDiagnostics.finishJob("editor_ai")
            }
        }
    }

    fun togglePendingDiffHunk(hunkId: Int) {
        _uiState.update { s ->
            val d = s.pendingEditorDiff ?: return@update s
            val next = if (hunkId in d.selectedHunkIds) d.selectedHunkIds - hunkId else d.selectedHunkIds + hunkId
            s.copy(pendingEditorDiff = d.copy(selectedHunkIds = next))
        }
    }

    fun applyPendingDiff(acceptAll: Boolean, controller: SoraEditorController? = null) {
        val diff = _uiState.value.pendingEditorDiff ?: return
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            historyManager.createSnapshot(proj, "Auto before Editor AI diff (${diff.filePath.substringAfterLast('/')})", isAuto = true)
            val resultText = if (acceptAll) diff.newContent else EditorDiffHelper.applySelectedHunks(diff)
            replaceActiveBufferText(resultText, controller)
            _uiState.update { it.copy(pendingEditorDiff = null, statusMessage = "Applied AI diff to ${diff.filePath}") }
        }
    }

    fun dismissPendingDiff() = _uiState.update { it.copy(pendingEditorDiff = null) }

    private fun scheduleGhostSuggestion() {
        ghostJob?.cancel()
        if (!settingsFlow.value.inlineAiSuggestions) return
        val tab = _uiState.value.activeTab ?: return
        if (tab.effectiveLargeFileMode) return
        val profile = _uiState.value.activeProfile ?: return
        if (!orchestrator.hasRequiredApiKey(profile)) return
        val session = tabPool.get(tab.relativePath) ?: return
        ghostJob = viewModelScope.launch {
            delay(850)
            val content = session.content
            val cursorIdx = content.cursor.left.coerceIn(0, content.length)
            val start = (cursorIdx - 500).coerceAtLeast(0)
            val snippetBefore = content.subSequence(start, cursorIdx).toString()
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
    fun runTerminalCommand(cmd: String, controller: SoraEditorController? = null) {
        if (cmd.trim().equals("clear", true)) {
            _uiState.update { it.copy(terminalLogs = listOf("Terminal cleared.")) }
            return
        }
        viewModelScope.launch {
            val out = terminalRunner.executeWhitelisted(cmd, _uiState.value.activeProject, _uiState.value.activeTab) {
                formatActiveFile(controller)
            }
            _uiState.update { it.copy(terminalLogs = (it.terminalLogs + out).takeLast(200)) }
        }
    }

    fun adjustFontSize(delta: Float) = viewModelScope.launch {
        settingsDataStore.setFontSize(settingsFlow.value.fontSizeSp + delta)
    }

    fun saveCustomSnippet(name: String, body: String) = viewModelScope.launch {
        settingsDataStore.saveCustomSnippet(name, body)
        _uiState.update { it.copy(statusMessage = "Saved snippet '$name'") }
    }

    fun applyQuickFix(issue: ValidationIssue, controller: SoraEditorController? = null) {
        val fix = issue.quickFixContent ?: return
        val content = readActiveFullTextIfSafe() ?: return
        if (issue.ruleCode == "MANIFEST_UUID_MISSING") {
            replaceActiveBufferText(content.replace("\"header\": {", "\"header\": {\n    \"uuid\": \"$fix\","), controller)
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
        intelJob?.cancel()
        if (tab.effectiveLargeFileMode) {
            _uiState.update { it.copy(issues = emptyList(), diagnosticsCount = 0, outlineItems = emptyList()) }
            return
        }
        val content = readActiveFullTextIfSafe() ?: return
        intelJob = viewModelScope.launch(Dispatchers.Default) {
            val st = settingsFlow.value
            val issues = validator.validateSingleFile(proj, tab.relativePath, content, st)
            val outline = EditorOperations.extractOutline(content, tab.fileType)
            _uiState.update { it.copy(issues = issues, diagnosticsCount = issues.size, outlineItems = outline) }
        }
    }

    private fun persistSession() {
        val proj = _uiState.value.activeProject ?: return
        val state = _uiState.value
        viewModelScope.launch {
            settingsDataStore.saveEditorSession(
                SavedEditorSession(
                    projectId = proj.id,
                    tabs = state.tabs.map { SavedEditorTabState(it.relativePath, 0, it.cursorLine) },
                    activeIndex = state.activeTabIndex
                )
            )
        }
    }

    private fun recoveryFileFor(relativePath: String): File {
        val projPrefix = _uiState.value.activeProject?.id ?: "global"
        val safeName = relativePath.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return File(recoveryDir, "${projPrefix}_${safeName}.rec")
    }

    private fun closeAllSessions() {
        tabPool.clearAll()
    }

    override fun onCleared() {
        fileLoadJob?.cancel()
        autoSaveJob?.cancel()
        intelJob?.cancel()
        todoJob?.cancel()
        problemsJob?.cancel()
        projectSearchJob?.cancel()
        cursorIntelJob?.cancel()
        largeSearchJob?.cancel()
        ghostJob?.cancel()
        aiJob?.cancel()
        StudioDiagnostics.uiResetHandlers.remove("editor")
        StudioDiagnostics.workerRestartHandlers.remove("editor")
        StudioDiagnostics.cacheTrimHandlers.remove("editor")
        closeAllSessions()
        super.onCleared()
    }
}
