package com.example.ui

import com.example.core.datastore.SettingsDataStore
import com.example.data.workspace.ProjectWorkspaceManager
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import javax.inject.Inject
import javax.inject.Singleton

data class OpenFileRequest(val projectId: String, val relativePath: String, val line: Int = 1)
data class AiFixRequest(val projectId: String, val prompt: String)
data class EditorAiActionRequest(val actionLabel: String, val promptTemplate: String)
data class MolangFinderRequest(val projectId: String, val expression: String, val filePath: String? = null)

@Singleton
class StudioSharedState @Inject constructor(
    private val workspaceManager: ProjectWorkspaceManager,
    private val settingsDataStore: SettingsDataStore
) {
    private val _selectedTabRoute = MutableStateFlow("projects")
    val selectedTabRoute: StateFlow<String> = _selectedTabRoute.asStateFlow()

    private val _openFileEvents = MutableSharedFlow<OpenFileRequest>(extraBufferCapacity = 8)
    val openFileEvents: SharedFlow<OpenFileRequest> = _openFileEvents.asSharedFlow()

    private val _openModelEvents = MutableSharedFlow<OpenFileRequest>(extraBufferCapacity = 8)
    val openModelEvents: SharedFlow<OpenFileRequest> = _openModelEvents.asSharedFlow()

    private val _modelsSubModeEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val modelsSubModeEvents: SharedFlow<String> = _modelsSubModeEvents.asSharedFlow()

    private val _openMolangEvents = MutableSharedFlow<MolangFinderRequest>(extraBufferCapacity = 8)
    val openMolangEvents: SharedFlow<MolangFinderRequest> = _openMolangEvents.asSharedFlow()

    private val _openProjectOverviewEvents = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val openProjectOverviewEvents: SharedFlow<String> = _openProjectOverviewEvents.asSharedFlow()

    private val _projectDeletedEvents = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val projectDeletedEvents: SharedFlow<String> = _projectDeletedEvents.asSharedFlow()

    private val _dirtyTabCounts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val dirtyTabCountsFlow: StateFlow<Map<String, Int>> = _dirtyTabCounts.asStateFlow()

    private val _aiFixEvents = MutableSharedFlow<AiFixRequest>(extraBufferCapacity = 4)
    val aiFixEvents: SharedFlow<AiFixRequest> = _aiFixEvents.asSharedFlow()

    private val _editorAiActionEvents = MutableSharedFlow<EditorAiActionRequest>(extraBufferCapacity = 4)
    val editorAiActionEvents: SharedFlow<EditorAiActionRequest> = _editorAiActionEvents.asSharedFlow()

    private val _openTaskRunnerEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val openTaskRunnerEvents: SharedFlow<Unit> = _openTaskRunnerEvents.asSharedFlow()

    private val _activeEditorFilePath = MutableStateFlow<String?>(null)
    val activeEditorFilePath: StateFlow<String?> = _activeEditorFilePath.asStateFlow()

    val activeProjectFlow = combine(
        workspaceManager.observeProjects(),
        settingsDataStore.activeProjectIdFlow
    ) { projects, activeId ->
        projects.firstOrNull { it.id == activeId } ?: projects.firstOrNull()
    }

    fun navigateToTab(route: String) {
        _selectedTabRoute.value = route
    }

    fun openModelsSubMode(modeName: String) {
        _modelsSubModeEvents.tryEmit(modeName)
        _selectedTabRoute.value = "models"
    }

    fun openMolangExpression(projectId: String, expression: String, filePath: String? = null) {
        _openMolangEvents.tryEmit(MolangFinderRequest(projectId, expression, filePath))
        _modelsSubModeEvents.tryEmit("MOLANG")
        _selectedTabRoute.value = "models"
    }

    fun openProjectOverview(projectId: String) {
        _openProjectOverviewEvents.tryEmit(projectId)
        _selectedTabRoute.value = "projects"
    }

    fun openFileInEditor(projectId: String, relativePath: String, line: Int = 1) {
        _activeEditorFilePath.value = relativePath
        _openFileEvents.tryEmit(OpenFileRequest(projectId, relativePath, line))
        _selectedTabRoute.value = "editor"
    }

    fun openModelInViewer(projectId: String, relativePath: String) {
        _openModelEvents.tryEmit(OpenFileRequest(projectId, relativePath, 1))
        _modelsSubModeEvents.tryEmit("VIEWER")
        _selectedTabRoute.value = "models"
    }

    fun notifyProjectDeleted(projectId: String) {
        _dirtyTabCounts.value = _dirtyTabCounts.value - projectId
        _projectDeletedEvents.tryEmit(projectId)
    }

    fun updateDirtyTabCount(projectId: String, count: Int) {
        _dirtyTabCounts.value = if (count <= 0) {
            _dirtyTabCounts.value - projectId
        } else {
            _dirtyTabCounts.value + (projectId to count)
        }
    }

    fun triggerAiFix(projectId: String, prompt: String) {
        _aiFixEvents.tryEmit(AiFixRequest(projectId, prompt))
        _selectedTabRoute.value = "ai"
    }

    fun triggerEditorAiAction(actionLabel: String, promptTemplate: String) {
        _editorAiActionEvents.tryEmit(EditorAiActionRequest(actionLabel, promptTemplate))
        _selectedTabRoute.value = "editor"
    }

    fun triggerTaskRunner() {
        _openTaskRunnerEvents.tryEmit(Unit)
        _selectedTabRoute.value = "editor"
    }

    fun updateActiveEditorPath(path: String?) {
        _activeEditorFilePath.value = path
    }
}
