package com.example.ui.projects

import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.database.FilePinEntity
import com.example.core.datastore.SettingsDataStore
import com.example.core.model.AddonProject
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
import com.example.core.model.ValidationIssue
import com.example.data.archive.AddonArchiveManager
import com.example.data.history.VersionHistoryManager
import com.example.data.validation.AddonValidator
import com.example.data.validation.VersionConverter
import com.example.data.workspace.ProjectWorkspaceManager
import com.example.ui.StudioSharedState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import java.io.File
import javax.inject.Inject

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
    val importConflicts: List<ImportConflict> = emptyList(),
    val importReport: ImportReport? = null,
    val importProgress: com.example.core.model.ArchiveProgress? = null,
    val isBusy: Boolean = false,
    val statusMessage: String? = null,
    val validationIssues: List<ValidationIssue> = emptyList(),
    val snapshots: List<SnapshotRecord> = emptyList(),
    val activeSnapshotDiff: Pair<SnapshotRecord, List<FileDiffSummary>>? = null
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
    private val sharedState: StudioSharedState
) : ViewModel() {

    private val _uiState = MutableStateFlow(ProjectsUiState())
    val uiState: StateFlow<ProjectsUiState> = _uiState.asStateFlow()

    private var importJob: kotlinx.coroutines.Job? = null
    private val importCancelled = java.util.concurrent.atomic.AtomicBoolean(false)

    val settingsFlow = settingsDataStore.settingsFlow.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), com.example.core.model.StudioSettings()
    )

    init {
        viewModelScope.launch {
            combine(
                workspaceManager.observeProjects(),
                sharedState.activeProjectFlow
            ) { projects, active -> projects to active }.collect { (projects, active) ->
                _uiState.update { state ->
                    val defaultExpanded = if (state.expandedFolders.isEmpty() && active != null) {
                        setOf(active.bpDirName, active.rpDirName)
                    } else state.expandedFolders
                    state.copy(projects = projects, activeProject = active, expandedFolders = defaultExpanded)
                }
                refreshFiles()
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
            _uiState.update { it.copy(isBusy = true) }
            val created = workspaceManager.createProject(name, desc, template, mcVersion)
            historyManager.createSnapshot(created, "Initial template", isAuto = true)
            _uiState.update {
                it.copy(
                    isBusy = false,
                    expandedFolders = setOf(created.bpDirName, created.rpDirName),
                    statusMessage = "Created '${created.name}'"
                )
            }
            refreshFiles()
        }
    }

    fun deleteActiveProject() {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            workspaceManager.deleteProject(proj.id)
            _uiState.update { it.copy(statusMessage = "Deleted project '${proj.name}'") }
        }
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

    fun openInEditor(relativePath: String) {
        val proj = _uiState.value.activeProject ?: return
        sharedState.openFileInEditor(proj.id, relativePath)
    }

    fun createFileOrFolder(relativePath: String, isDir: Boolean) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            val initial = if (!isDir && relativePath.endsWith(".json", true)) "{\n  \n}\n" else ""
            workspaceManager.createFileOrFolder(proj, relativePath, isDir, initial)
            refreshFiles()
            if (!isDir) sharedState.openFileInEditor(proj.id, relativePath)
        }
    }

    fun renameFile(relativePath: String, newName: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            workspaceManager.renameFile(proj, relativePath, newName)
            refreshFiles()
        }
    }

    fun duplicateFile(relativePath: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            workspaceManager.duplicateFile(proj, relativePath)
            refreshFiles()
        }
    }

    fun copyOrMoveSelected(targetDirRelative: String, move: Boolean) {
        val proj = _uiState.value.activeProject ?: return
        val selected = _uiState.value.selectedPaths.toList()
        if (selected.isEmpty()) return
        viewModelScope.launch {
            workspaceManager.copyOrMoveFiles(proj, selected, targetDirRelative, move)
            _uiState.update { it.copy(selectedPaths = emptySet(), statusMessage = if (move) "Moved items" else "Copied items") }
            refreshFiles()
        }
    }

    fun deleteSelected() {
        val proj = _uiState.value.activeProject ?: return
        val selected = _uiState.value.selectedPaths.toList()
        if (selected.isEmpty()) return
        viewModelScope.launch {
            workspaceManager.deleteFiles(proj, selected)
            _uiState.update { it.copy(selectedPaths = emptySet(), statusMessage = "Deleted ${selected.size} item(s)") }
            refreshFiles()
        }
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
            val issues = validator.validateProject(proj)
            _uiState.update {
                it.copy(
                    validationIssues = issues,
                    statusMessage = if (issues.isEmpty()) "Validation passed (0 issues)" else "Found ${issues.size} issue(s)"
                )
            }
        }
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
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val targetProj = if (intoActiveProject) _uiState.value.activeProject else null
            val conflicts = if (targetProj != null && !displayName.endsWith(".bbmodel", true)) {
                runCatching { archiveManager.inspectConflicts(uri, targetProj) }.getOrElse { emptyList() }
            } else emptyList()

            if (conflicts.isNotEmpty()) {
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        pendingImportUri = uri,
                        pendingImportName = displayName,
                        importConflicts = conflicts
                    )
                }
            } else {
                executeImport(uri, displayName, targetProj, ConflictResolution.KEEP_BOTH)
            }
        }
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
            _uiState.update { it.copy(isBusy = true, importProgress = com.example.core.model.ArchiveProgress(0, 0L, displayName)) }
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
                        _uiState.update { it.copy(isBusy = false, importProgress = null, importReport = report) }
                        refreshFiles()
                    },
                    onFailure = { err ->
                        _uiState.update { it.copy(isBusy = false, importProgress = null, statusMessage = "Import stopped: ${err.message}") }
                    }
                )
            }
        }
    }

    fun cancelImport() {
        importCancelled.set(true)
        importJob?.cancel()
        _uiState.update { it.copy(isBusy = false, importProgress = null, statusMessage = "Import cancelled") }
    }

    fun dismissImportReport() {
        _uiState.update { it.copy(importReport = null) }
    }

    fun buildAndInstallInMinecraft(onLaunchIntent: (Intent) -> Unit) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val res = archiveManager.exportPackToFile(proj, ExportFormat.MCADDON, bumpPatchVersion = false)
            _uiState.update { it.copy(isBusy = false) }
            res.fold(
                onSuccess = { file ->
                    onLaunchIntent(workspaceManager.buildInstallIntoMinecraftIntent(file))
                },
                onFailure = { err ->
                    _uiState.update { it.copy(statusMessage = err.message) }
                }
            )
        }
    }

    fun exportToShare(format: ExportFormat, bumpVersion: Boolean, onShareFile: (File) -> Unit) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val res = archiveManager.exportPackToFile(proj, format, bumpVersion)
            _uiState.update { it.copy(isBusy = false) }
            res.fold(
                onSuccess = { onShareFile(it) },
                onFailure = { err -> _uiState.update { it.copy(statusMessage = err.message) } }
            )
        }
    }

    fun exportToSafUri(format: ExportFormat, bumpVersion: Boolean, targetUri: Uri) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val res = archiveManager.exportPackToUri(proj, format, bumpVersion, targetUri)
            _uiState.update {
                it.copy(
                    isBusy = false,
                    statusMessage = res.fold(
                        onSuccess = { "Exported ${format.label} successfully" },
                        onFailure = { "Export failed: ${it.message}" }
                    )
                )
            }
        }
    }

    fun createCloudBackup(uri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val res = archiveManager.exportCloudBackupBundle(uri)
            _uiState.update {
                it.copy(
                    isBusy = false,
                    statusMessage = res.fold(
                        onSuccess = { "Cloud backup saved ($it files)" },
                        onFailure = { "Backup error: ${it.message}" }
                    )
                )
            }
        }
    }

    fun restoreCloudBackup(uri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val res = archiveManager.restoreCloudBackupBundle(uri)
            _uiState.update {
                it.copy(
                    isBusy = false,
                    statusMessage = res.fold(
                        onSuccess = { "Restored $it project(s) from backup" },
                        onFailure = { "Restore error: ${it.message}" }
                    )
                )
            }
            refreshFiles()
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
            _uiState.update { it.copy(activeSnapshotDiff = null, statusMessage = "Restored snapshot '${snapshot.label}'") }
            refreshFiles()
        }
    }

    fun restoreSingleFileFromSnapshot(snapshot: SnapshotRecord, relativePath: String) {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            val ok = historyManager.restoreSingleFile(proj, snapshot, relativePath)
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
        viewModelScope.launch {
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
}
