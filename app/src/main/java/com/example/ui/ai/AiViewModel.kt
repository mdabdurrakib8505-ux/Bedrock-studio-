package com.example.ui.ai

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.datastore.SettingsDataStore
import com.example.core.model.AddonProject
import com.example.core.model.AiMessage
import com.example.core.model.AiMode
import com.example.core.model.AiProviderProfile
import com.example.core.model.PendingToolAction
import com.example.core.security.SecretStore
import com.example.data.ai.AgentOrchestrator
import com.example.data.ai.LlmEvent
import com.example.data.history.VersionHistoryManager
import com.example.data.validation.AddonValidator
import com.example.data.workspace.ProjectWorkspaceManager
import com.example.ui.StudioSharedState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

data class AiUiState(
    val activeProject: AddonProject? = null,
    val profiles: List<AiProviderProfile> = emptyList(),
    val activeProfile: AiProviderProfile? = null,
    val mode: AiMode = AiMode.AGENT,
    val messages: List<AiMessage> = emptyList(),
    val streamingText: String = "",
    val isStreaming: Boolean = false,
    val trustSession: Boolean = false,
    val pendingAction: PendingToolAction? = null,
    val canRollbackAi: Boolean = false,
    val testConnectionStatus: String? = null,
    val statusMessage: String? = null
)

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@HiltViewModel
class AiViewModel @Inject constructor(
    private val orchestrator: AgentOrchestrator,
    private val secretStore: SecretStore,
    private val workspaceManager: ProjectWorkspaceManager,
    private val validator: AddonValidator,
    private val historyManager: VersionHistoryManager,
    private val settingsDataStore: SettingsDataStore,
    private val sharedState: StudioSharedState
) : ViewModel() {

    private val _uiState = MutableStateFlow(AiUiState())
    val uiState: StateFlow<AiUiState> = _uiState.asStateFlow()

    val settingsFlow = settingsDataStore.settingsFlow.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), com.example.core.model.StudioSettings()
    )

    val usageFlow = settingsDataStore.totalTokensFlow.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), 0L to 0.0
    )

    private var streamJob: Job? = null
    private var snapshotTakenInSession = false

    init {
        viewModelScope.launch {
            orchestrator.ensureDefaultProfiles()
            orchestrator.observeProfiles().collect { list ->
                _uiState.update { s ->
                    val active = s.activeProfile?.let { cur -> list.firstOrNull { it.id == cur.id } }
                        ?: list.firstOrNull { it.isDefault } ?: list.firstOrNull()
                    s.copy(profiles = list, activeProfile = active)
                }
            }
        }

        viewModelScope.launch {
            sharedState.activeProjectFlow.collect { proj ->
                _uiState.update { it.copy(activeProject = proj) }
                snapshotTakenInSession = false
            }
        }

        viewModelScope.launch {
            sharedState.activeProjectFlow.flatMapLatest { proj ->
                if (proj == null) flowOf(emptyList()) else orchestrator.observeMessages(proj.id)
            }.collect { msgs ->
                _uiState.update { it.copy(messages = msgs) }
            }
        }

        viewModelScope.launch {
            sharedState.aiFixEvents.collect { req ->
                sendPrompt(req.prompt)
            }
        }
    }

    fun setMode(mode: AiMode) = _uiState.update { it.copy(mode = mode) }
    fun toggleTrustSession() = _uiState.update { it.copy(trustSession = !it.trustSession) }
    fun selectProfile(profile: AiProviderProfile) = _uiState.update { it.copy(activeProfile = profile) }
    fun getProfileApiKey(profileId: String): String = secretStore.getAiKey(profileId).orEmpty()

    fun saveProfile(profile: AiProviderProfile, apiKey: String) {
        viewModelScope.launch {
            orchestrator.saveProfile(profile, apiKey)
            _uiState.update { it.copy(activeProfile = profile, statusMessage = "Saved profile '${profile.name}'") }
        }
    }

    fun deleteProfile(profileId: String) {
        viewModelScope.launch { orchestrator.deleteProfile(profileId) }
    }

    fun testConnection(profile: AiProviderProfile, apiKey: String) {
        viewModelScope.launch {
            secretStore.saveAiKey(profile.id, apiKey)
            _uiState.update { it.copy(testConnectionStatus = "Testing...") }
            val res = orchestrator.testProfileConnection(profile)
            _uiState.update {
                it.copy(
                    testConnectionStatus = res.fold(onSuccess = { msg -> msg }, onFailure = { err -> "Failed: ${err.message}" })
                )
            }
        }
    }

    fun sendPrompt(prompt: String) {
        val clean = prompt.trim()
        val profile = _uiState.value.activeProfile ?: return
        val proj = _uiState.value.activeProject
        val projectId = proj?.id ?: "global"
        if (clean.isEmpty() || _uiState.value.isStreaming) return

        viewModelScope.launch {
            val userMsg = AiMessage(UUID.randomUUID().toString(), projectId, "user", clean)
            orchestrator.saveMessage(userMsg)
            runStreamLoop(profile, proj, projectId)
        }
    }

    private fun runStreamLoop(profile: AiProviderProfile, proj: AddonProject?, projectId: String) {
        streamJob?.cancel()
        streamJob = viewModelScope.launch {
            _uiState.update { it.copy(isStreaming = true, streamingText = "") }
            val activePath = sharedState.activeEditorFilePath.value
            val activeContent = if (proj != null && activePath != null) {
                runCatching { workspaceManager.readText(proj, activePath) }.getOrNull()
            } else null
            val issues = proj?.let { validator.validateProject(it) } ?: emptyList()

            val systemPrompt = orchestrator.buildSystemContext(
                project = proj,
                mode = _uiState.value.mode,
                activeFilePath = activePath,
                activeFileContent = activeContent,
                issues = issues,
                baseSystemPrompt = profile.systemPrompt
            )

            val responseBuf = StringBuilder()
            val toolCalls = mutableListOf<Pair<String, String>>()
            var tokens = 0
            var cost = 0.0

            orchestrator.streamPrompt(profile, _uiState.value.messages, systemPrompt, _uiState.value.mode)
                .collect { event ->
                    when (event) {
                        is LlmEvent.Token -> {
                            responseBuf.append(event.text)
                            _uiState.update { it.copy(streamingText = responseBuf.toString()) }
                        }
                        is LlmEvent.ToolCall -> {
                            toolCalls += event.name to event.argsJson
                        }
                        is LlmEvent.Usage -> {
                            tokens = event.totalTokens
                            cost = event.estimatedCostUsd
                        }
                        is LlmEvent.Error -> {
                            responseBuf.append("\n[Error] ${event.message}")
                            _uiState.update { it.copy(streamingText = responseBuf.toString()) }
                        }
                        LlmEvent.Done -> Unit
                    }
                }

            val finalText = responseBuf.toString().ifBlank {
                if (toolCalls.isNotEmpty()) "Executing tool(s): ${toolCalls.joinToString { it.first }}" else "(No response)"
            }
            orchestrator.saveMessage(
                AiMessage(
                    id = UUID.randomUUID().toString(),
                    projectId = projectId,
                    role = "assistant",
                    content = finalText,
                    modelUsed = profile.modelId,
                    tokensUsed = tokens,
                    estimatedCostUsd = cost
                )
            )
            _uiState.update { it.copy(isStreaming = false, streamingText = "") }

            if (proj != null && toolCalls.isNotEmpty()) {
                for ((name, args) in toolCalls) {
                    val (resultText, pending) = orchestrator.executeReadOnlyToolOrStageWrite(proj, name, args)
                    if (pending != null) {
                        if (_uiState.value.trustSession) {
                            val applied = orchestrator.applyApprovedToolAction(proj, pending, !snapshotTakenInSession)
                            snapshotTakenInSession = true
                            _uiState.update { it.copy(canRollbackAi = true) }
                            orchestrator.saveMessage(AiMessage(UUID.randomUUID().toString(), projectId, "tool", applied))
                        } else {
                            _uiState.update { it.copy(pendingAction = pending) }
                            break
                        }
                    } else {
                        orchestrator.saveMessage(AiMessage(UUID.randomUUID().toString(), projectId, "tool", "[$name]\n$resultText"))
                    }
                }
            }
        }
    }

    fun approvePendingAction() {
        val action = _uiState.value.pendingAction ?: return
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            val result = orchestrator.applyApprovedToolAction(proj, action, !snapshotTakenInSession)
            snapshotTakenInSession = true
            _uiState.update { it.copy(pendingAction = null, canRollbackAi = true, statusMessage = result) }
            orchestrator.saveMessage(AiMessage(UUID.randomUUID().toString(), proj.id, "tool", result))
        }
    }

    fun rejectPendingAction() {
        val action = _uiState.value.pendingAction ?: return
        val proj = _uiState.value.activeProject
        _uiState.update { it.copy(pendingAction = null, statusMessage = "Rejected ${action.path}") }
        if (proj != null) {
            viewModelScope.launch {
                orchestrator.saveMessage(AiMessage(UUID.randomUUID().toString(), proj.id, "tool", "User rejected ${action.toolName} on ${action.path}"))
            }
        }
    }

    fun rollbackLastAiChanges() {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            historyManager.observeSnapshots(proj.id).collect { snaps ->
                val autoSnap = snaps.firstOrNull { it.isAuto && it.label.startsWith("Auto before AI") }
                if (autoSnap != null) {
                    historyManager.restoreWholeSnapshot(proj, autoSnap)
                    _uiState.update { it.copy(canRollbackAi = false, statusMessage = "Rolled back AI edits") }
                }
                return@collect
            }
        }
    }

    fun cancelStreaming() {
        streamJob?.cancel()
        _uiState.update { it.copy(isStreaming = false, streamingText = "") }
    }

    fun retryLastPrompt() {
        val lastUser = _uiState.value.messages.lastOrNull { it.role == "user" } ?: return
        sendPrompt(lastUser.content)
    }

    fun savePromptTemplate(template: String) {
        viewModelScope.launch { settingsDataStore.addPromptTemplate(template) }
    }

    fun clearChatHistory() {
        val projectId = _uiState.value.activeProject?.id ?: "global"
        viewModelScope.launch { orchestrator.clearHistory(projectId) }
    }

    fun clearStatus() = _uiState.update { it.copy(statusMessage = null, testConnectionStatus = null) }
}
