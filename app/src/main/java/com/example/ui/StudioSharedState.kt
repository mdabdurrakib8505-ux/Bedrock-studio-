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

@Singleton
class StudioSharedState @Inject constructor(
    private val workspaceManager: ProjectWorkspaceManager,
    private val settingsDataStore: SettingsDataStore
) {
    private val _selectedTabRoute = MutableStateFlow("projects")
    val selectedTabRoute: StateFlow<String> = _selectedTabRoute.asStateFlow()

    private val _openFileEvents = MutableSharedFlow<OpenFileRequest>(extraBufferCapacity = 4)
    val openFileEvents: SharedFlow<OpenFileRequest> = _openFileEvents.asSharedFlow()

    private val _openModelEvents = MutableSharedFlow<OpenFileRequest>(extraBufferCapacity = 4)
    val openModelEvents: SharedFlow<OpenFileRequest> = _openModelEvents.asSharedFlow()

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

    fun openFileInEditor(projectId: String, relativePath: String, line: Int = 1) {
        _activeEditorFilePath.value = relativePath
        _openFileEvents.tryEmit(OpenFileRequest(projectId, relativePath, line))
        _selectedTabRoute.value = "editor"
    }

    fun openModelInViewer(projectId: String, relativePath: String) {
        _openModelEvents.tryEmit(OpenFileRequest(projectId, relativePath, 1))
        _selectedTabRoute.value = "models"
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
