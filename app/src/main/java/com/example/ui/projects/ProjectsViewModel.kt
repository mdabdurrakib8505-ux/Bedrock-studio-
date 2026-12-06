package com.example.ui.projects

import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.database.FilePinEntity
import com.example.core.datastore.SettingsDataStore
import com.example.core.diagnostics.StudioDiagnostics
import com.example.core.model.AddonProject
import com.example.core.model.ArchiveProgress
import com.example.core.model.ConflictResolution
import com.example.core.model.ExportFormat
import com.example.core.model.FileDiffSummary
import com.example.core.model.FileNode
import com.example.core.model.FileSortMode
import com.example.core.model.FileType
import com.example.core.model.ImportConflict
import com.example.core.model.ImportReport
import com.example.core.model.MinecraftTargetVersion
import com.example.core.model.ProjectTemplate
import com.example.core.model.SnapshotRecord
import com.example.core.model.StudioSettings
import com.example.core.model.TrashEntry
import com.example.core.model.ValidationIssue
import com.example.data.archive.AddonArchiveManager
import com.example.data.archive.ArchiveScanResult
import com.example.data.archive.DetectedPackItem
import com.example.data.archive.ScannedArchivePair
import com.example.data.history.VersionHistoryManager
import com.example.data.validation.AddonValidator
import com.example.data.validation.VersionConverter
import com.example.data.workspace.ProjectWorkspaceManager
import com.example.feature.graph.DependencyGraphEngine
import com.example.feature.graph.GraphImpactReport
import com.example.ui.StudioSharedState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

data class ProjectOverviewSummary(
    val project: AddonProject,
    val bpPackName: String?,
    val rpPackName: String?,
    val contentCounts: Map<String, Int>,
    val detectedVersionLabel: String,
    val effectiveTargetLabel: String,
    val fileCount: Int,
    val storageBytes: Long,
    val dirtyTabCount: Int,
    val snapshotCount: Int
)

data class PendingGraphImpact(
    val actionTitle: String,
    val targetPaths: List<String>,
    val impact: GraphImpactReport,
    val renamePair: Pair<String, String>? = null
)

data class ProjectsUiState(
    val projects: List<AddonProject> = emptyList(),
    val activeProject: AddonProject? = null,
    val files: List<FileNode> = emptyList(),
    val pins: List<FilePinEntity> = emptyList(),
    val expandedFolders: Set<String> = emptySet(),
    val selectedPaths: Set<String> = emptySet(),
    val sortMode: FileSortMode = FileSortMode.NAME_ASC,
    val filterType: FileType? = null,
    val searchQuery: String = "",
    val breadcrumbPath: String = "",
    val canUndo: Boolean = false,
    val undoLabel: String? = null,
    val pendingImportUri: Uri? = null,
    val pendingImportName: String? = null,
    val pendingArchiveScan: ArchiveScanResult? = null,
    val importConflicts: List<ImportConflict> = emptyList(),
    val importReport: ImportReport? = null,
    val lastCompletedImportReport: ImportReport? = null,
    val importProgress: ArchiveProgress? = null,
    val isBusy: Boolean = false,
    val statusMessage: String? = null,
    val validationIssues: List<ValidationIssue> = emptyList(),
    val snapshots: List<SnapshotRecord> = emptyList(),
    val activeSnapshotDiff: Pair<SnapshotRecord, List<FileDiffSummary>>? = null,
    // Project removal, multi-select, Trash & Overview
    val dirtyTabCounts: Map<String, Int> = emptyMap(),
    val projectMultiSelectMode: Boolean = false,
    val selectedProjectIds: Set<String> = emptySet(),
    val removeDialogProjects: List<AddonProject> = emptyList(),
    val removeDialogFileCounts: Map<String, Int> = emptyMap(),
    val removeDialogStorageBytes: Map<String, Long> = emptyMap(),
    val undoTrashPrompt: TrashEntry? = null,
    val renameProjectTarget: AddonProject? = null,
    val overviewSummary: ProjectOverviewSummary? = null,
    val showValidatorSheet: Boolean = false,
    val pendingGraphImpact: PendingGraphImpact? = null
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ProjectsViewModel @Inject constructor(
    private val workspaceManager: ProjectWorkspaceManager,
    private val archiveManager: AddonArchiveManager,
    private val validator: AddonValidator,
    private val versionConverter: VersionConverter,
    private val historyManager: VersionHistoryManager,
    private val settingsDataStore: SettingsDataStore,
    private val sharedState: StudioSharedState,
    private val dependencyGraphEngine: DependencyGraphEngine
) : ViewModel() {

    constructor(
        workspaceManager: ProjectWorkspaceManager,
        archiveManager: AddonArchiveManager,
        validator: AddonValidator,
        versionConverter: VersionConverter,
        historyManager: VersionHistoryManager,
        settingsDataStore: SettingsDataStore,
        sharedState: StudioSharedState
    ) : this(
        workspaceManager, archiveManager, validator, versionConverter,
        historyManager, settingsDataStore, sharedState,
        DependencyGraphEngine(workspaceManager, kotlinx.serialization.json.Json { ignoreUnknownKeys = true; isLenient = true })
    )

    private val _uiState = MutableStateFlow(ProjectsUiState())
    val uiState: StateFlow<ProjectsUiState> = _uiState.asStateFlow()

    private var importJob: Job? = null
    private var refreshFilesJob: Job? = null
    private val importCancelled = AtomicBoolean(false)

    val settingsFlow = settingsDataStore.settingsFlow.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), StudioSettings()
    )

    init {
        StudioDiagnostics.uiResetHandlers["projects"] = {
            importCancelled.set(true)
            importJob?.cancel()
            archiveManager.cleanupScan(_uiState.value.pendingArchiveScan)
            _uiState.update {
                it.copy(
                    isBusy = false,
                    importProgress = null,
                    pendingArchiveScan = null,
                    removeDialogProjects = emptyList(),
                    pendingGraphImpact = null,
                    overviewSummary = null,
                    showValidatorSheet = false,
                    importReport = null,
                    statusMessage = null
                )
            }
        }
        StudioDiagnostics.workerRestartHandlers["projects"] = { refreshFiles() }
        viewModelScope.launch {
            combine(
                workspaceManager.observeProjects(),
                sharedState.activeProjectFlow
            ) { projects, active -> projects to active }.collect { (projects, active) ->
                _uiState.update { state ->
                    val defaultExpanded = if (state.expandedFolders.isEmpty() && active != null) {
                        setOf(active.bpDirName, active.rpDirName)
                    } else state.expandedFolders
                    val prunedSelection = state.selectedProjectIds.intersect(projects.map { it.id }.toSet())
                    state.copy(
                        projects = projects,
                        activeProject = active,
                        expandedFolders = defaultExpanded,
                        selectedProjectIds = prunedSelection,
                        projectMultiSelectMode = state.projectMultiSelectMode && projects.isNotEmpty()
                    )
                }
                refreshFiles()
            }
        }

        viewModelScope.launch {
            sharedState.dirtyTabCountsFlow.collect { map ->
                _uiState.update { it.copy(dirtyTabCounts = map) }
            }
        }

        viewModelScope.launch {
            sharedState.openProjectOverviewEvents.collect { projId ->
                openProjectOverview(projId)
            }
        }

        viewModelScope.launch {
            sharedState.activeProjectFlow.flatMapLatest { proj ->
                if (proj == null) flowOf(emptyList()) else workspaceManager.observePins(proj.id)
            }.collect { pins ->
                _uiState.update { it.copy(pins = pins) }
                refreshFiles()
            }
        }

        viewModelScope.launch {
            sharedState.activeProjectFlow.flatMapLatest { proj ->
                if (proj == null) flowOf(emptyList()) else historyManager.observeSnapshots(proj.id)
            }.collect { snaps ->
                _uiState.update { it.copy(snapshots = snaps) }
            }
        }
    }

    fun selectProject(projectId: String) {
        viewModelScope.launch {
            settingsDataStore.setActiveProjectId(projectId)
            _uiState.update { it.copy(selectedPaths = emptySet(), expandedFolders = emptySet(), breadcrumbPath = "") }
        }
    }

    fun createProject(name: String, desc: String, template: ProjectTemplate, mcVersion: MinecraftTargetVersion) {
        viewModelScope.launch {
            StudioDiagnostics.trackJob("projects_create")
            _uiState.update { it.copy(isBusy = true) }
            try {
                val created = workspaceManager.createProject(name, desc, template, mcVersion)
                historyManager.createSnapshot(created, "Initial template", isAuto = true)
                _uiState.update {
                    it.copy(
                        expandedFolders = setOf(created.bpDirName, created.rpDirName),
                        statusMessage = "Created '${created.name}'"
                    )
                }
                refreshFiles()
            } finally {
                _uiState.update { it.copy(isBusy = false) }
                StudioDiagnostics.finishJob("projects_create")
            }
        }
    }

    fun openRenameProject(project: AddonProject) {
        _uiState.update { it.copy(renameProjectTarget = project) }
    }

    fun dismissRenameProject() {
        _uiState.update { it.copy(renameProjectTarget = null) }
    }

    fun renameProject(projectId: String, newName: String) {
        viewModelScope.launch {
            workspaceManager.renameProject(projectId, newName)
            _uiState.update { it.copy(renameProjectTarget = null, statusMessage = "Renamed project to '${newName.trim()}'") }
        }
    }

    fun duplicateProject(projectId: String) {
        viewModelScope.launch {
            StudioDiagnostics.trackJob("projects_duplicate")
            _uiState.update { it.copy(isBusy = true) }
            try {
                val copy = workspaceManager.duplicateProject(projectId)
                _uiState.update {
                    it.copy(
                        statusMessage = if (copy != null) "Duplicated as '${copy.name}'" else "Duplicate failed"
                    )
                }
            } finally {
                _uiState.update { it.copy(isBusy = false) }
                StudioDiagnostics.finishJob("projects_duplicate")
            }
        }
    }

    fun toggleProjectMultiSelect() {
        _uiState.update { s ->
            val next = !s.projectMultiSelectMode
            s.copy(
                projectMultiSelectMode = next,
                selectedProjectIds = if (!next) emptySet() else s.selectedProjectIds
            )
        }
    }

    fun toggleSelectProjectId(projectId: String) {
        _uiState.update { s ->
            val next = if (projectId in s.selectedProjectIds) s.selectedProjectIds - projectId else s.selectedProjectIds + projectId
            s.copy(selectedProjectIds = next)
        }
    }

    fun requestRemoveProject(project: AddonProject) {
        prepareRemoveDialog(listOf(project))
    }

    fun requestRemoveSelectedProjects() {
        val selectedIds = _uiState.value.selectedProjectIds
        val list = _uiState.value.projects.filter { it.id in selectedIds }
        if (list.isNotEmpty()) prepareRemoveDialog(list)
    }

    private fun prepareRemoveDialog(targets: List<AddonProject>) {
        viewModelScope.launch {
            val (counts, bytes) = withContext(Dispatchers.IO) {
                val cMap = mutableMapOf<String, Int>()
                val bMap = mutableMapOf<String, Long>()
                targets.forEach { proj ->
                    val root = File(proj.rootPath)
                    var fc = 0
                    var sz = 0L
                    if (root.exists()) {
                        root.walkTopDown().filter { it.isFile }.forEach { f ->
                            fc++
                            sz += f.length()
                        }
                    }
                    cMap[proj.id] = fc
                    bMap[proj.id] = sz
                }
                cMap to bMap
            }
            _uiState.update {
                it.copy(
                    removeDialogProjects = targets,
                    removeDialogFileCounts = counts,
                    removeDialogStorageBytes = bytes
                )
            }
        }
    }

    fun dismissRemoveDialog() {
        _uiState.update { it.copy(removeDialogProjects = emptyList()) }
    }

    fun confirmMoveToTrash(deleteExtras: Boolean) {
        val targets = _uiState.value.removeDialogProjects
        if (targets.isEmpty()) return
        _uiState.update {
            it.copy(
                removeDialogProjects = emptyList(),
                projectMultiSelectMode = false,
                selectedProjectIds = emptySet(),
                isBusy = true
            )
        }
        viewModelScope.launch {
            StudioDiagnostics.trackJob("projects_trash")
            try {
                val moved = mutableListOf<TrashEntry>()
                for (proj in targets) {
                    val entry = workspaceManager.moveProjectToTrash(proj.id, deleteExtras = deleteExtras)
                    if (entry != null) moved += entry
                    sharedState.notifyProjectDeleted(proj.id)
                }
                val singleUndo = if (moved.size == 1) moved.first() else null
                _uiState.update {
                    it.copy(
                        undoTrashPrompt = singleUndo,
                        statusMessage = if (moved.size > 1) {
                            "Moved ${moved.size} projects to Trash (30-day recovery in Settings)"
                        } else null
                    )
                }
            } finally {
                _uiState.update { it.copy(isBusy = false) }
                StudioDiagnostics.finishJob("projects_trash")
            }
        }
    }

    fun confirmRemoveFromListOnly() {
        val targets = _uiState.value.removeDialogProjects
        if (targets.isEmpty()) return
        _uiState.update {
            it.copy(
                removeDialogProjects = emptyList(),
                projectMultiSelectMode = false,
                selectedProjectIds = emptySet(),
                isBusy = true
            )
        }
        viewModelScope.launch {
            try {
                targets.forEach { proj ->
                    workspaceManager.removeProjectFromListOnly(proj.id)
                    sharedState.notifyProjectDeleted(proj.id)
                }
                _uiState.update {
                    it.copy(
                        statusMessage = if (targets.size == 1) {
                            "Removed '${targets.first().name}' from list (files kept on device)"
                        } else {
                            "Removed ${targets.size} projects from list (files kept on device)"
                        }
                    )
                }
            } finally {
                _uiState.update { it.copy(isBusy = false) }
            }
        }
    }

    fun exportBackupAndMoveToTrash(project: AddonProject, format: ExportFormat, targetUri: Uri, deleteExtras: Boolean) {
        _uiState.update { it.copy(removeDialogProjects = emptyList(), isBusy = true) }
        viewModelScope.launch {
            StudioDiagnostics.trackJob("projects_backup_delete")
            try {
                val res = archiveManager.exportPackToUri(project, format, bumpPatchVersion = false, targetUri = targetUri)
                res.fold(
                    onSuccess = {
                        val entry = workspaceManager.moveProjectToTrash(project.id, deleteExtras = deleteExtras)
                        sharedState.notifyProjectDeleted(project.id)
                        _uiState.update {
                            it.copy(
                                undoTrashPrompt = entry,
                                statusMessage = "Backup saved; moved '${project.name}' to Trash"
                            )
                        }
                    },
                    onFailure = { err ->
                        _uiState.update {
                            it.copy(statusMessage = "Backup failed (${err.message}); project was NOT deleted")
                        }
                    }
                )
            } finally {
                _uiState.update { it.copy(isBusy = false) }
                StudioDiagnostics.finishJob("projects_backup_delete")
            }
        }
    }

    fun undoLastTrashProject() {
        val entry = _uiState.value.undoTrashPrompt ?: return
        _uiState.update { it.copy(undoTrashPrompt = null) }
        viewModelScope.launch {
            val restored = workspaceManager.restoreFromTrash(entry.trashId)
            _uiState.update {
                it.copy(statusMessage = if (restored != null) "Restored '${restored.name}'" else "Trash entry no longer available")
            }
        }
    }

    fun clearTrashUndoPrompt() {
        _uiState.update { it.copy(undoTrashPrompt = null) }
    }

    fun deleteActiveProject() {
        val proj = _uiState.value.activeProject ?: return
        requestRemoveProject(proj)
    }

    fun openProjectOverview(projectId: String? = _uiState.value.activeProject?.id) {
        val proj = projectId?.let { id -> _uiState.value.projects.firstOrNull { it.id == id } }
            ?: _uiState.value.activeProject ?: return
        viewModelScope.launch {
            val summary = withContext(Dispatchers.IO) {
                val (bpName, rpName) = validator.readPackDisplayNames(proj)
                val counts = validator.countAddonContent(proj)
                val detected = proj.detectedVersionLabel?.takeIf { it.isNotBlank() }
                    ?: validator.detectProjectTargetVersion(proj)
                val (_, effectiveLabel) = validator.resolveEffectiveTargetDisplay(proj, settingsFlow.value)
                val root = File(proj.rootPath)
                var fc = 0
                var sz = 0L
                if (root.exists()) {
                    root.walkTopDown()
                        .onEnter { it.name != ".git" && it.name != ".studio" && it.name != "snapshots" }
                        .filter { it.isFile }
                        .forEach { f -> fc++; sz += f.length() }
                }
                ProjectOverviewSummary(
                    project = proj,
                    bpPackName = bpName,
                    rpPackName = rpName,
                    contentCounts = counts,
                    detectedVersionLabel = detected,
                    effectiveTargetLabel = effectiveLabel,
                    fileCount = fc,
                    storageBytes = sz,
                    dirtyTabCount = _uiState.value.dirtyTabCounts[proj.id] ?: 0,
                    snapshotCount = historyManager.observeSnapshotsSnapshotCount(proj.id)
                )
            }
            _uiState.update { it.copy(overviewSummary = summary) }
        }
    }

    private suspend fun VersionHistoryManager.observeSnapshotsSnapshotCount(projectId: String): Int {
        return _uiState.value.snapshots.count { it.projectId == projectId }
    }

    fun dismissProjectOverview() {
        _uiState.update { it.copy(overviewSummary = null) }
    }

    fun openDependencyGraph() {
        sharedState.openModelsSubMode("GRAPH")
    }

    fun toggleFolderExpanded(relativePath: String) {
        _uiState.update { s ->
            val next = if (relativePath in s.expandedFolders) s.expandedFolders - relativePath else s.expandedFolders + relativePath
            s.copy(expandedFolders = next, breadcrumbPath = relativePath)
        }
    }

    fun setSortMode(mode: FileSortMode) {
        _uiState.update { it.copy(sortMode = mode) }
        refreshFiles()
    }

    fun setFilterType(type: FileType?) {
        _uiState.update { it.copy(filterType = type) }
        refreshFiles()
    }

    fun setSearchQuery(q: String) {
        _uiState.update { it.copy(searchQuery = q) }
        refreshFiles()
    }

    fun toggleSelectFile(path: String) {
        _uiState.update { s ->
            val next = if (path in s.selectedPaths) s.selectedPaths - path else s.selectedPaths + path
            s.copy(selectedPaths = next)
        }
    }

    fun clearSelection() {
        _uiState.update { it.copy(selectedPaths = emptySet()) }
    }

    fun openNode(node: FileNode) {
        val proj = _uiState.value.activeProject ?: return
        if (node.isDirectory) {
            toggleFolderExpanded(node.relativePath)
            return
        }
        viewModelScope.launch {
            workspaceManager.markFileOpened(proj.id, node.relativePath)
            when (node.fileType) {
                FileType.MODEL -> sharedState.openModelInViewer(proj.id, node.relativePath)
                else -> sharedState.openFileInEditor(proj.id, node.relativePath)
            }
        }
    }

    fun openInEditor(relativePath: String, line: Int = 1) {
        val proj = _uiState.value.activeProject ?: return
        sharedState.openFileInEditor(proj.id, relativePath, line)
    }

    fun openFileFromReport(projectId: String, relativePath: String, line: Int = 1) {
        _uiState.update { it.copy(importReport = null) }
        sharedState.openFileInEditor(projectId, relativePath, line)
    }

    fun createFileOrFolder(relativePath: String, isDir: Boolean) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            val initial = if (!isDir && relativePath.endsWith(".json", true)) "{\n  \n}\n" else ""
            workspaceManager.createFileOrFolder(proj, relativePath, isDir, initial)
            dependencyGraphEngine?.invalidate(proj.id)
            refreshFiles()
            if (!isDir) sharedState.openFileInEditor(proj.id, relativePath)
        }
    }

    fun renameFile(relativePath: String, newName: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            val impact = computeImpactIfAvailable(proj, listOf(relativePath))
            if (impact != null && impact.brokenEdgesCount > 0) {
                _uiState.update {
                    it.copy(
                        pendingGraphImpact = PendingGraphImpact(
                            actionTitle = "Rename to '$newName'?",
                            targetPaths = listOf(relativePath),
                            impact = impact,
                            renamePair = relativePath to newName
                        )
                    )
                }
            } else {
                executeRenameFile(proj, relativePath, newName)
            }
        }
    }

    private suspend fun executeRenameFile(proj: AddonProject, relativePath: String, newName: String) {
        workspaceManager.renameFile(proj, relativePath, newName)
        dependencyGraphEngine?.invalidate(proj.id)
        refreshFiles()
    }

    fun duplicateFile(relativePath: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            workspaceManager.duplicateFile(proj, relativePath)
            dependencyGraphEngine?.invalidate(proj.id)
            refreshFiles()
        }
    }

    fun copyOrMoveSelected(targetDirRelative: String, move: Boolean) {
        val proj = _uiState.value.activeProject ?: return
        val selected = _uiState.value.selectedPaths.toList()
        if (selected.isEmpty()) return
        viewModelScope.launch {
            workspaceManager.copyOrMoveFiles(proj, selected, targetDirRelative, move)
            dependencyGraphEngine?.invalidate(proj.id)
            _uiState.update { it.copy(selectedPaths = emptySet(), statusMessage = if (move) "Moved items" else "Copied items") }
            refreshFiles()
        }
    }

    fun deleteFile(relativePath: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            val impact = computeImpactIfAvailable(proj, listOf(relativePath))
            if (impact != null && impact.brokenEdgesCount > 0) {
                _uiState.update {
                    it.copy(
                        pendingGraphImpact = PendingGraphImpact(
                            actionTitle = "Delete '${relativePath.substringAfterLast('/')}'?",
                            targetPaths = listOf(relativePath),
                            impact = impact
                        )
                    )
                }
            } else {
                executeDeleteFiles(proj, listOf(relativePath))
            }
        }
    }

    fun deleteSelected() {
        val proj = _uiState.value.activeProject ?: return
        val selected = _uiState.value.selectedPaths.toList()
        if (selected.isEmpty()) return
        viewModelScope.launch {
            val impact = computeImpactIfAvailable(proj, selected)
            if (impact != null && impact.brokenEdgesCount > 0) {
                _uiState.update {
                    it.copy(
                        pendingGraphImpact = PendingGraphImpact(
                            actionTitle = "Delete ${selected.size} file(s)?",
                            targetPaths = selected,
                            impact = impact
                        )
                    )
                }
            } else {
                executeDeleteFiles(proj, selected)
            }
        }
    }

    private suspend fun executeDeleteFiles(proj: AddonProject, paths: List<String>) {
        workspaceManager.deleteFiles(proj, paths)
        dependencyGraphEngine?.invalidate(proj.id)
        _uiState.update { it.copy(selectedPaths = emptySet(), statusMessage = "Deleted ${paths.size} item(s)") }
        refreshFiles()
    }

    fun confirmPendingGraphImpact() {
        val pending = _uiState.value.pendingGraphImpact ?: return
        val proj = _uiState.value.activeProject ?: return
        _uiState.update { it.copy(pendingGraphImpact = null) }
        viewModelScope.launch {
            if (pending.renamePair != null) {
                executeRenameFile(proj, pending.renamePair.first, pending.renamePair.second)
            } else {
                executeDeleteFiles(proj, pending.targetPaths)
            }
        }
    }

    fun dismissPendingGraphImpact() {
        _uiState.update { it.copy(pendingGraphImpact = null, selectedPaths = emptySet()) }
    }

    private suspend fun computeImpactIfAvailable(proj: AddonProject, paths: List<String>): GraphImpactReport? {
        val engine = dependencyGraphEngine ?: return null
        return runCatching {
            val graph = engine.buildOrGetGraph(proj)
            // Expand directory prefixes into constituent file paths
            val expanded = paths.flatMap { p ->
                val f = workspaceManager.resolveSafe(proj, p)
                if (f.isDirectory) {
                    workspaceManager.listFiles(proj)
                        .filter { !it.isDirectory && (it.relativePath == p || it.relativePath.startsWith("$p/")) }
                        .map { it.relativePath }
                } else listOf(p)
            }.toSet()
            engine.analyzeDeleteImpact(graph, expanded)
        }.getOrNull()
    }

    fun undoLastFileOp() {
        viewModelScope.launch {
            val label = workspaceManager.undoLast()
            _uiState.update { it.copy(statusMessage = label ?: "Nothing to undo") }
            refreshFiles()
        }
    }

    fun togglePin(relativePath: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch { workspaceManager.togglePinFile(proj.id, relativePath) }
    }

    fun repairStructure() {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            val fixes = workspaceManager.repairPackStructure(proj)
            _uiState.update {
                it.copy(
                    statusMessage = if (fixes.isEmpty()) "Pack structure is healthy" else "Repaired: ${fixes.joinToString(", ")}"
                )
            }
            refreshFiles()
        }
    }

    fun runValidation() {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            val issues = withContext(Dispatchers.IO) {
                validator.validateProject(proj, settingsFlow.value)
            }
            _uiState.update {
                it.copy(
                    validationIssues = issues,
                    statusMessage = if (issues.isEmpty()) "Validation passed (0 issues)" else "Found ${issues.size} issue(s)"
                )
            }
        }
    }

    fun openProblemsFromReport(report: ImportReport) {
        _uiState.update {
            it.copy(
                importReport = null,
                validationIssues = report.issues,
                showValidatorSheet = true
            )
        }
    }

    fun setValidatorDialogVisible(visible: Boolean) {
        _uiState.update { it.copy(showValidatorSheet = visible) }
    }

    fun ignoreRuleInActiveProject(ruleCode: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            settingsDataStore.updateProjectValidationOverride(proj.id) { cur ->
                cur.copy(ignoredRuleCodes = cur.ignoredRuleCodes + ruleCode)
            }
            val updatedProj = workspaceManager.getProject(proj.id) ?: proj.copy(ignoredRuleCodes = proj.ignoredRuleCodes + ruleCode)
            val refreshedIssues = withContext(Dispatchers.IO) { validator.validateProject(updatedProj, settingsFlow.value) }
            val updatedReport = _uiState.value.importReport?.let { rep ->
                val filtered = rep.issues.filterNot { it.ruleCode == ruleCode }
                rep.copy(
                    issues = filtered,
                    diagnosticGroups = validator.groupDiagnostics(filtered),
                    warnings = filtered.take(120).map { "[${it.severity}] ${it.filePath}: ${it.message}" },
                    hasActionableProblems = filtered.isNotEmpty()
                )
            }
            _uiState.update {
                it.copy(
                    validationIssues = refreshedIssues,
                    importReport = updatedReport,
                    statusMessage = "Ignored rule $ruleCode in ${proj.name}"
                )
            }
        }
    }

    fun openValidationSettings() {
        _uiState.update { it.copy(importReport = null, showValidatorSheet = false) }
        sharedState.navigateToTab("settings")
    }

    fun convertMinecraftVersion(target: MinecraftTargetVersion) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            val updated = versionConverter.migrateProjectToVersion(proj, target)
            _uiState.update { it.copy(statusMessage = "Migrated ${updated.size} file(s) to ${target.displayName}") }
            runValidation()
        }
    }

    fun handleIncomingImport(uri: Uri, displayName: String, intoActiveProject: Boolean) {
        importJob?.cancel()
        importCancelled.set(false)
        importJob = viewModelScope.launch {
            StudioDiagnostics.trackJob("projects_import_inspect")
            _uiState.update { it.copy(isBusy = true, importProgress = ArchiveProgress(0, 0L, displayName, "Unpacking")) }
            try {
                val targetProj = if (intoActiveProject) _uiState.value.activeProject else null
                if (targetProj != null || displayName.endsWith(".bbmodel", true)) {
                    val conflicts = if (targetProj != null && !displayName.endsWith(".bbmodel", true)) {
                        runCatching { archiveManager.inspectConflicts(uri, targetProj) }.getOrElse { emptyList() }
                    } else emptyList()
                    if (conflicts.isNotEmpty()) {
                        _uiState.update {
                            it.copy(
                                isBusy = false,
                                importProgress = null,
                                pendingImportUri = uri,
                                pendingImportName = displayName,
                                importConflicts = conflicts
                            )
                        }
                    } else {
                        executeImport(uri, displayName, targetProj, ConflictResolution.KEEP_BOTH)
                    }
                    return@launch
                }

                val scanRes = archiveManager.inspectArchive(
                    uri = uri,
                    displayName = displayName,
                    isCancelled = { importCancelled.get() },
                    onProgress = { prog -> _uiState.update { it.copy(importProgress = prog) } }
                )
                scanRes.fold(
                    onSuccess = { scan ->
                        if (scan.requiresUserPreview) {
                            _uiState.update {
                                it.copy(
                                    isBusy = false,
                                    importProgress = null,
                                    pendingArchiveScan = scan
                                )
                            }
                        } else {
                            confirmArchiveScanImport(
                                scan = scan,
                                pairs = scan.pairs,
                                packs = scan.packs,
                                createBundle = false,
                                bundleName = scan.sourceLabel.substringBeforeLast('.')
                            )
                        }
                    },
                    onFailure = { err ->
                        _uiState.update {
                            it.copy(isBusy = false, importProgress = null, statusMessage = "Import failed: ${err.message}")
                        }
                    }
                )
            } finally {
                _uiState.update { it.copy(isBusy = false, importProgress = null) }
                StudioDiagnostics.finishJob("projects_import_inspect")
            }
        }
    }

    fun handleIncomingFolderTree(treeUri: Uri) {
        importJob?.cancel()
        importCancelled.set(false)
        importJob = viewModelScope.launch {
            StudioDiagnostics.trackJob("projects_folder_inspect")
            _uiState.update { it.copy(isBusy = true, importProgress = ArchiveProgress(0, 0L, "Scanning folder...", "Unpacking")) }
            try {
                val res = archiveManager.inspectFolderTree(
                    treeUri = treeUri,
                    isCancelled = { importCancelled.get() },
                    onProgress = { prog -> _uiState.update { it.copy(importProgress = prog) } }
                )
                res.fold(
                    onSuccess = { scan ->
                        _uiState.update { it.copy(isBusy = false, importProgress = null, pendingArchiveScan = scan) }
                    },
                    onFailure = { err ->
                        _uiState.update { it.copy(isBusy = false, importProgress = null, statusMessage = "Folder import failed: ${err.message}") }
                    }
                )
            } finally {
                _uiState.update { it.copy(isBusy = false, importProgress = null) }
                StudioDiagnostics.finishJob("projects_folder_inspect")
            }
        }
    }

    fun confirmArchiveScanImport(
        scan: ArchiveScanResult,
        pairs: List<ScannedArchivePair>,
        packs: List<DetectedPackItem>,
        createBundle: Boolean,
        bundleName: String
    ) {
        _uiState.update { it.copy(pendingArchiveScan = null, isBusy = true) }
        importJob?.cancel()
        importCancelled.set(false)
        importJob = viewModelScope.launch {
            StudioDiagnostics.trackJob("projects_import_scanned")
            try {
                _uiState.update { it.copy(isBusy = true, importProgress = ArchiveProgress(0, 0L, scan.sourceLabel, "Indexing")) }
                val res = archiveManager.importScannedArchive(
                    scan = scan,
                    pairs = pairs,
                    packs = packs,
                    createAsBundle = createBundle,
                    bundleName = bundleName,
                    isCancelled = { importCancelled.get() },
                    onProgress = { prog -> _uiState.update { it.copy(importProgress = prog) } }
                )
                res.fold(
                    onSuccess = { batch ->
                        batch.reports.forEach { dependencyGraphEngine.invalidate(it.projectId) }
                        val primary = batch.primaryReport
                        val summaryMsg = when {
                            batch.reports.size > 1 && batch.bundleName != null ->
                                "Imported bundle '${batch.bundleName}' (${batch.reports.size} projects, ${batch.totalFilesImported} files)"
                            batch.reports.size > 1 ->
                                "Imported ${batch.reports.size} projects (${batch.totalFilesImported} files)"
                            primary != null ->
                                "Imported ${primary.importedFilesCount} files into '${primary.projectName}'" +
                                    if (!primary.hasActionableProblems) ", no problems found" else ""
                            else -> "Skipped all packs in archive (${batch.skippedPacksCount} skipped)"
                        }
                        _uiState.update {
                            it.copy(
                                isBusy = false,
                                importProgress = null,
                                importReport = if (primary?.hasActionableProblems == true) primary else null,
                                lastCompletedImportReport = primary,
                                statusMessage = summaryMsg
                            )
                        }
                        refreshFiles()
                    },
                    onFailure = { err ->
                        _uiState.update {
                            it.copy(isBusy = false, importProgress = null, statusMessage = "Import failed: ${err.message}")
                        }
                    }
                )
            } finally {
                _uiState.update { it.copy(isBusy = false, importProgress = null) }
                StudioDiagnostics.finishJob("projects_import_scanned")
            }
        }
    }

    fun cancelArchiveScanImport() {
        val scan = _uiState.value.pendingArchiveScan
        archiveManager.cleanupScan(scan)
        _uiState.update { it.copy(pendingArchiveScan = null, isBusy = false, importProgress = null) }
    }

    fun resolveImportConflicts(resolution: ConflictResolution) {
        val uri = _uiState.value.pendingImportUri ?: return
        val name = _uiState.value.pendingImportName ?: "addon.mcaddon"
        val target = _uiState.value.activeProject
        _uiState.update { it.copy(pendingImportUri = null, pendingImportName = null, importConflicts = emptyList()) }
        executeImport(uri, name, target, resolution)
    }

    private fun executeImport(uri: Uri, displayName: String, target: AddonProject?, resolution: ConflictResolution) {
        importJob?.cancel()
        importCancelled.set(false)
        importJob = viewModelScope.launch {
            StudioDiagnostics.trackJob("projects_import_exec")
            try {
                _uiState.update { it.copy(isBusy = true, importProgress = ArchiveProgress(0, 0L, displayName, "Unpacking")) }
                archiveManager.importArchiveAsProject(
                    uri = uri,
                    displayName = displayName,
                    targetProject = target,
                    conflictResolution = resolution,
                    isCancelled = { importCancelled.get() },
                    onProgress = { prog -> _uiState.update { it.copy(importProgress = prog) } }
                ).collect { res ->
                    res.fold(
                        onSuccess = { report ->
                            if (report.hasActionableProblems) {
                                _uiState.update {
                                    it.copy(
                                        importReport = report,
                                        lastCompletedImportReport = report
                                    )
                                }
                            } else {
                                _uiState.update {
                                    it.copy(
                                        importReport = null,
                                        lastCompletedImportReport = report,
                                        statusMessage = "Imported ${report.importedFilesCount} files into '${report.projectName}', no problems found"
                                    )
                                }
                            }
                            dependencyGraphEngine.invalidate(report.projectId)
                            refreshFiles()
                        },
                        onFailure = { err ->
                            _uiState.update { it.copy(statusMessage = "Import stopped: ${err.message}") }
                        }
                    )
                }
            } finally {
                _uiState.update { it.copy(isBusy = false, importProgress = null) }
                StudioDiagnostics.finishJob("projects_import_exec")
            }
        }
    }

    fun reopenLastImportReport() {
        _uiState.value.lastCompletedImportReport?.let { rep ->
            _uiState.update { it.copy(importReport = rep) }
        }
    }

    fun cancelImport() {
        importCancelled.set(true)
        importJob?.cancel()
        archiveManager.cleanupScan(_uiState.value.pendingArchiveScan)
        _uiState.update { it.copy(isBusy = false, importProgress = null, pendingArchiveScan = null, statusMessage = "Import cancelled") }
    }

    fun dismissImportReport() {
        _uiState.update { it.copy(importReport = null) }
    }

    fun buildAndInstallInMinecraft(onLaunchIntent: (Intent) -> Unit) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            StudioDiagnostics.trackJob("projects_run_mc")
            _uiState.update { it.copy(isBusy = true) }
            try {
                val res = archiveManager.exportPackToFile(proj, ExportFormat.MCADDON, bumpPatchVersion = false)
                res.fold(
                    onSuccess = { file ->
                        onLaunchIntent(workspaceManager.buildInstallIntoMinecraftIntent(file))
                    },
                    onFailure = { err ->
                        _uiState.update { it.copy(statusMessage = err.message) }
                    }
                )
            } finally {
                _uiState.update { it.copy(isBusy = false) }
                StudioDiagnostics.finishJob("projects_run_mc")
            }
        }
    }

    fun exportToShare(format: ExportFormat, bumpVersion: Boolean, onShareFile: (File) -> Unit) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            StudioDiagnostics.trackJob("projects_export_share")
            _uiState.update { it.copy(isBusy = true) }
            try {
                val res = archiveManager.exportPackToFile(proj, format, bumpVersion)
                res.fold(
                    onSuccess = { onShareFile(it) },
                    onFailure = { err -> _uiState.update { it.copy(statusMessage = err.message) } }
                )
            } finally {
                _uiState.update { it.copy(isBusy = false) }
                StudioDiagnostics.finishJob("projects_export_share")
            }
        }
    }

    fun exportToSafUri(format: ExportFormat, bumpVersion: Boolean, targetUri: Uri) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            StudioDiagnostics.trackJob("projects_export_saf")
            _uiState.update { it.copy(isBusy = true) }
            try {
                val res = archiveManager.exportPackToUri(proj, format, bumpVersion, targetUri)
                _uiState.update {
                    it.copy(
                        statusMessage = res.fold(
                            onSuccess = { "Exported ${format.label} successfully" },
                            onFailure = { "Export failed: ${it.message}" }
                        )
                    )
                }
            } finally {
                _uiState.update { it.copy(isBusy = false) }
                StudioDiagnostics.finishJob("projects_export_saf")
            }
        }
    }

    fun createCloudBackup(uri: Uri) {
        viewModelScope.launch {
            StudioDiagnostics.trackJob("projects_cloud_backup")
            _uiState.update { it.copy(isBusy = true) }
            try {
                val res = archiveManager.exportCloudBackupBundle(uri)
                _uiState.update {
                    it.copy(
                        statusMessage = res.fold(
                            onSuccess = { "Cloud backup saved ($it files)" },
                            onFailure = { "Backup error: ${it.message}" }
                        )
                    )
                }
            } finally {
                _uiState.update { it.copy(isBusy = false) }
                StudioDiagnostics.finishJob("projects_cloud_backup")
            }
        }
    }

    fun restoreCloudBackup(uri: Uri) {
        viewModelScope.launch {
            StudioDiagnostics.trackJob("projects_cloud_restore")
            _uiState.update { it.copy(isBusy = true) }
            try {
                val res = archiveManager.restoreCloudBackupBundle(uri)
                _uiState.update {
                    it.copy(
                        statusMessage = res.fold(
                            onSuccess = { "Restored $it project(s) from backup" },
                            onFailure = { "Restore error: ${it.message}" }
                        )
                    )
                }
                refreshFiles()
            } finally {
                _uiState.update { it.copy(isBusy = false) }
                StudioDiagnostics.finishJob("projects_cloud_restore")
            }
        }
    }

    fun createCheckpoint(label: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            historyManager.createSnapshot(proj, label, isAuto = false)
            _uiState.update { it.copy(statusMessage = "Checkpoint '$label' created") }
        }
    }

    fun inspectSnapshotDiff(snapshot: SnapshotRecord) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            val diffs = historyManager.compareSnapshotWithCurrent(proj, snapshot)
            _uiState.update { it.copy(activeSnapshotDiff = snapshot to diffs) }
        }
    }

    fun closeSnapshotDiff() {
        _uiState.update { it.copy(activeSnapshotDiff = null) }
    }

    fun restoreWholeSnapshot(snapshot: SnapshotRecord) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            historyManager.restoreWholeSnapshot(proj, snapshot)
            dependencyGraphEngine.invalidate(proj.id)
            _uiState.update { it.copy(activeSnapshotDiff = null, statusMessage = "Restored snapshot '${snapshot.label}'") }
            refreshFiles()
        }
    }

    fun restoreSingleFileFromSnapshot(snapshot: SnapshotRecord, relativePath: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            val ok = historyManager.restoreSingleFile(proj, snapshot, relativePath)
            dependencyGraphEngine.invalidate(proj.id)
            _uiState.update { it.copy(statusMessage = if (ok) "Restored $relativePath" else "File not in snapshot") }
            refreshFiles()
        }
    }

    fun askAiToFixIssue(issue: ValidationIssue) {
        val proj = _uiState.value.activeProject ?: return
        sharedState.triggerAiFix(
            proj.id,
            "Fix this Bedrock validation ${issue.severity} in ${issue.filePath} (line ${issue.line}): ${issue.message}"
        )
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    fun refreshFiles() {
        val proj = _uiState.value.activeProject ?: return
        refreshFilesJob?.cancel()
        refreshFilesJob = viewModelScope.launch {
            val list = workspaceManager.listFiles(
                project = proj,
                pins = _uiState.value.pins,
                sortMode = _uiState.value.sortMode,
                filterType = _uiState.value.filterType,
                searchQuery = _uiState.value.searchQuery
            )
            _uiState.update {
                it.copy(
                    files = list,
                    canUndo = workspaceManager.canUndo(),
                    undoLabel = workspaceManager.peekUndoLabel()
                )
            }
        }
    }

    override fun onCleared() {
        importJob?.cancel()
        refreshFilesJob?.cancel()
        StudioDiagnostics.uiResetHandlers.remove("projects")
        StudioDiagnostics.workerRestartHandlers.remove("projects")
        super.onCleared()
    }
}
