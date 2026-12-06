package com.example.ui.ai

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.datastore.SettingsDataStore
import com.example.core.diagnostics.StudioDiagnostics
import com.example.core.model.AddonProject
import com.example.core.model.AiDiagnosticsState
import com.example.core.model.AiMessage
import com.example.core.model.AiMode
import com.example.core.model.AiProviderProfile
import com.example.core.model.PendingAiRequest
import com.example.core.model.PendingToolAction
import com.example.core.model.StudioSettings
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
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
    val profileKeyReadyMap: Map<String, Boolean> = emptyMap(),
    val mode: AiMode = AiMode.AGENT,
    val messages: List<AiMessage> = emptyList(),
    val streamingText: String = "",
    val isStreaming: Boolean = false,
    val trustSession: Boolean = false,
    val pendingAction: PendingToolAction? = null,
    val pendingActionQueueCount: Int = 0,
    val canRollbackAi: Boolean = false,
    val testConnectionStatus: String? = null,
    val fetchedModels: List<String> = emptyList(),
    val isFetchingModels: Boolean = false,
    val fetchModelsError: String? = null,
    val showApiKeyGate: Boolean = false,
    val pendingRequestAfterGate: PendingAiRequest? = null,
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

    val settingsFlow: StateFlow<StudioSettings> = settingsDataStore.settingsFlow.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), StudioSettings()
    )

    val usageFlow: StateFlow<Pair<Long, Double>> = settingsDataStore.totalTokensFlow.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), 0L to 0.0
    )

    val diagnosticsFlow: StateFlow<AiDiagnosticsState?> = orchestrator.diagnosticsFlow

    private var streamJob: Job? = null
    private var fetchModelsJob: Job? = null
    private var testConnJob: Job? = null
    private var snapshotTakenInSession = false
    private val pendingToolQueue = ArrayDeque<PendingToolAction>()
    private var activeLoopHistory: MutableList<AiMessage> = mutableListOf()
    private var activeLoopHop = 0

    init {
        StudioDiagnostics.uiResetHandlers["ai"] = {
            streamJob?.cancel()
            fetchModelsJob?.cancel()
            testConnJob?.cancel()
            pendingToolQueue.clear()
            _uiState.update {
                it.copy(
                    isStreaming = false,
                    streamingText = "",
                    isFetchingModels = false,
                    pendingAction = null,
                    pendingActionQueueCount = 0,
                    showApiKeyGate = false,
                    testConnectionStatus = null,
                    fetchModelsError = null
                )
            }
        }
        StudioDiagnostics.workerRestartHandlers["ai"] = { cancelStreaming() }
        StudioDiagnostics.cacheTrimHandlers["ai"] = {
            if (activeLoopHistory.size > 20) {
                activeLoopHistory = activeLoopHistory.takeLast(20).toMutableList()
            }
            _uiState.update { it.copy(fetchedModels = emptyList(), testConnectionStatus = null) }
        }
        viewModelScope.launch {
            orchestrator.ensureDefaultProfiles()
            combine(
                orchestrator.observeProfiles(),
                sharedState.activeProjectFlow,
                settingsDataStore.chatModelMapFlow
            ) { list, proj, chatModelMap ->
                Triple(list, proj, chatModelMap)
            }.collect { (list, proj, chatModelMap) ->
                val scopeId = proj?.id ?: "global"
                val rememberedId = chatModelMap[scopeId]
                val keyMap = list.associate { it.id to orchestrator.hasRequiredApiKey(it) }
                _uiState.update { s ->
                    val currentStillExists = s.activeProfile?.let { cur -> list.firstOrNull { it.id == cur.id } }
                    val resolved = rememberedId?.let { id -> list.firstOrNull { it.id == id } }
                        ?: currentStillExists
                        ?: list.firstOrNull { it.isDefault }
                        ?: list.firstOrNull()
                    s.copy(
                        activeProject = proj,
                        profiles = list,
                        activeProfile = resolved,
                        profileKeyReadyMap = keyMap
                    )
                }
            }
        }

        viewModelScope.launch {
            sharedState.activeProjectFlow.collect {
                snapshotTakenInSession = false
                pendingToolQueue.clear()
                _uiState.update { it.copy(pendingAction = null, pendingActionQueueCount = 0) }
            }
        }

        viewModelScope.launch {
            sharedState.activeProjectFlow.flatMapLatest { proj ->
                if (proj == null) orchestrator.observeMessages("global")
                else orchestrator.observeMessages(proj.id)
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
    fun getProfileApiKey(profileId: String): String = secretStore.getAiKey(profileId).orEmpty()
    fun hasApiKeyFor(profile: AiProviderProfile?): Boolean = orchestrator.hasRequiredApiKey(profile)

    fun selectProfile(profile: AiProviderProfile) {
        val scopeId = _uiState.value.activeProject?.id ?: "global"
        _uiState.update { it.copy(activeProfile = profile) }
        viewModelScope.launch { settingsDataStore.setChatModel(scopeId, profile.id) }
    }

    fun saveProfile(profile: AiProviderProfile, apiKey: String) {
        viewModelScope.launch {
            orchestrator.saveProfile(profile, apiKey)
            val scopeId = _uiState.value.activeProject?.id ?: "global"
            settingsDataStore.setChatModel(scopeId, profile.id)
            val keyMap = _uiState.value.profiles.associate { it.id to orchestrator.hasRequiredApiKey(it) } +
                (profile.id to orchestrator.hasRequiredApiKey(profile))
            val pending = _uiState.value.pendingRequestAfterGate
            _uiState.update {
                it.copy(
                    activeProfile = profile,
                    profileKeyReadyMap = keyMap,
                    showApiKeyGate = false,
                    pendingRequestAfterGate = null,
                    statusMessage = "Saved model '${profile.name}'"
                )
            }
            if (pending != null && orchestrator.hasRequiredApiKey(profile)) {
                sendPrompt(pending.prompt)
            }
        }
    }

    fun saveQuickGateApiKey(profile: AiProviderProfile, apiKey: String) {
        saveProfile(profile, apiKey)
    }

    fun dismissApiKeyGate() {
        _uiState.update { it.copy(showApiKeyGate = false, pendingRequestAfterGate = null) }
    }

    fun duplicateProfile(profile: AiProviderProfile) {
        viewModelScope.launch {
            val copy = orchestrator.duplicateProfile(profile)
            _uiState.update { it.copy(statusMessage = "Duplicated '${copy.name}'") }
        }
    }

    fun setDefaultProfile(profileId: String) {
        viewModelScope.launch {
            orchestrator.setDefaultProfile(profileId)
            _uiState.update { it.copy(statusMessage = "Updated default model") }
        }
    }

    fun reorderProfile(profileId: String, moveUp: Boolean) {
        viewModelScope.launch { orchestrator.reorderProfile(profileId, moveUp) }
    }

    fun deleteProfile(profileId: String) {
        viewModelScope.launch {
            orchestrator.deleteProfile(profileId)
            _uiState.update { it.copy(statusMessage = "Model deleted") }
        }
    }

    fun testConnection(profile: AiProviderProfile, apiKey: String) {
        testConnJob?.cancel()
        testConnJob = viewModelScope.launch {
            StudioDiagnostics.trackJob("ai_test_connection")
            try {
                secretStore.saveAiKey(profile.id, apiKey)
                _uiState.update { it.copy(testConnectionStatus = "Testing connection...") }
                val res = orchestrator.testProfileConnection(profile)
                _uiState.update {
                    it.copy(
                        testConnectionStatus = res.fold(
                            onSuccess = { msg -> msg },
                            onFailure = { err -> "Failed: ${err.message}" }
                        )
                    )
                }
            } finally {
                StudioDiagnostics.finishJob("ai_test_connection")
            }
        }
    }

    fun fetchModels(profile: AiProviderProfile, apiKey: String) {
        fetchModelsJob?.cancel()
        fetchModelsJob = viewModelScope.launch {
            StudioDiagnostics.trackJob("ai_fetch_models")
            _uiState.update { it.copy(isFetchingModels = true, fetchModelsError = null) }
            try {
                val res = orchestrator.fetchModelsForProfile(profile, apiKey)
                res.fold(
                    onSuccess = { list ->
                        _uiState.update { it.copy(isFetchingModels = false, fetchedModels = list) }
                    },
                    onFailure = { err ->
                        _uiState.update { it.copy(isFetchingModels = false, fetchModelsError = err.message) }
                    }
                )
            } finally {
                _uiState.update { it.copy(isFetchingModels = false) }
                StudioDiagnostics.finishJob("ai_fetch_models")
            }
        }
    }

    fun sendPrompt(prompt: String) {
        val clean = prompt.trim()
        if (clean.isEmpty() || _uiState.value.isStreaming) return
        val profile = _uiState.value.activeProfile ?: return

        if (!orchestrator.hasRequiredApiKey(profile)) {
            _uiState.update {
                it.copy(
                    showApiKeyGate = true,
                    pendingRequestAfterGate = PendingAiRequest(clean)
                )
            }
            return
        }

        val proj = _uiState.value.activeProject
        val projectId = proj?.id ?: "global"
        viewModelScope.launch {
            val userMsg = AiMessage(UUID.randomUUID().toString(), projectId, "user", clean)
            orchestrator.saveMessage(userMsg)
            activeLoopHistory = (_uiState.value.messages + userMsg).distinctBy { it.id }.toMutableList()
            activeLoopHop = 0
            pendingToolQueue.clear()
            runAgentLoop(profile, proj, projectId)
        }
    }

    private fun runAgentLoop(profile: AiProviderProfile, proj: AddonProject?, projectId: String) {
        if (activeLoopHop >= MAX_AGENT_HOPS) {
            _uiState.update {
                it.copy(
                    isStreaming = false,
                    streamingText = "",
                    statusMessage = "Reached max tool iterations ($MAX_AGENT_HOPS)."
                )
            }
            return
        }
        activeLoopHop++
        streamJob?.cancel()
        streamJob = viewModelScope.launch {
            StudioDiagnostics.trackJob("ai_agent_stream")
            _uiState.update { it.copy(isStreaming = true, streamingText = "") }
            try {
                val result = executeSingleModelTurn(profile, proj, projectId)

            // Fallback model retry if primary failed completely without producing output
            val usedFallback = result.hadError && result.text.isBlank() && result.toolCalls.isEmpty()
            val finalResult = if (usedFallback) {
                val fallback = findFallbackProfile(profile)
                if (fallback != null) {
                    _uiState.update { it.copy(streamingText = "Primary failed (${result.errorMessage}). Falling back to ${fallback.name}...\n") }
                    executeSingleModelTurn(fallback, proj, projectId)
                } else result
            } else result

            val usedProfileName = finalResult.modelIdUsed ?: profile.modelId
            val assistantText = finalResult.text.ifBlank {
                if (finalResult.toolCalls.isNotEmpty()) {
                    "Calling tool(s): ${finalResult.toolCalls.joinToString { it.first }}"
                } else {
                    finalResult.errorMessage?.let { "[Error] $it" } ?: "(No response from model)"
                }
            }

            val assistantMsg = AiMessage(
                id = UUID.randomUUID().toString(),
                projectId = projectId,
                role = "assistant",
                content = assistantText,
                modelUsed = usedProfileName,
                tokensUsed = finalResult.tokens,
                estimatedCostUsd = finalResult.cost
            )
            orchestrator.saveMessage(assistantMsg)
            activeLoopHistory += assistantMsg
            if (activeLoopHistory.size > 40) {
                activeLoopHistory = activeLoopHistory.takeLast(40).toMutableList()
            }
            _uiState.update { it.copy(isStreaming = false, streamingText = "") }

            if (proj != null && finalResult.toolCalls.isNotEmpty()) {
                var executedImmediateTool = false
                for ((name, args) in finalResult.toolCalls) {
                    val (resultText, pending) = orchestrator.executeReadOnlyToolOrStageWrite(proj, name, args)
                    if (pending != null) {
                        if (_uiState.value.trustSession) {
                            val applied = orchestrator.applyApprovedToolAction(proj, pending, !snapshotTakenInSession)
                            snapshotTakenInSession = true
                            _uiState.update { it.copy(canRollbackAi = true) }
                            val toolMsg = AiMessage(UUID.randomUUID().toString(), projectId, "tool", "[$name]\n$applied")
                            orchestrator.saveMessage(toolMsg)
                            activeLoopHistory += toolMsg
                            executedImmediateTool = true
                        } else {
                            pendingToolQueue.addLast(pending)
                        }
                    } else {
                        val toolMsg = AiMessage(UUID.randomUUID().toString(), projectId, "tool", "[$name]\n$resultText")
                        orchestrator.saveMessage(toolMsg)
                        activeLoopHistory += toolMsg
                        executedImmediateTool = true
                    }
                }

                if (pendingToolQueue.isNotEmpty()) {
                    val nextAction = pendingToolQueue.removeFirst()
                    _uiState.update {
                        it.copy(pendingAction = nextAction, pendingActionQueueCount = pendingToolQueue.size)
                    }
                } else if (executedImmediateTool) {
                    // Automatically feed tool outputs back to the model!
                    runAgentLoop(profile, proj, projectId)
                }
            }
            } finally {
                _uiState.update { it.copy(isStreaming = false, streamingText = "") }
                StudioDiagnostics.finishJob("ai_agent_stream")
            }
        }
    }

    private data class TurnOutcome(
        val text: String,
        val toolCalls: List<Pair<String, String>>,
        val tokens: Int,
        val cost: Double,
        val hadError: Boolean,
        val errorMessage: String?,
        val modelIdUsed: String?
    )

    private suspend fun executeSingleModelTurn(
        profile: AiProviderProfile,
        proj: AddonProject?,
        projectId: String
    ): TurnOutcome {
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
        var errorMsg: String? = null

        orchestrator.streamPrompt(profile, activeLoopHistory, systemPrompt, _uiState.value.mode)
            .collect { event ->
                when (event) {
                    is LlmEvent.Token -> {
                        responseBuf.append(event.text)
                        _uiState.update { it.copy(streamingText = responseBuf.toString()) }
                    }
                    is LlmEvent.ToolCall -> toolCalls += event.name to event.argsJson
                    is LlmEvent.Usage -> {
                        tokens = event.totalTokens
                        cost = event.estimatedCostUsd
                    }
                    is LlmEvent.Error -> {
                        errorMsg = event.message
                        if (responseBuf.isNotEmpty()) {
                            responseBuf.append("\n\n[Error] ${event.message}")
                            _uiState.update { it.copy(streamingText = responseBuf.toString()) }
                        }
                    }
                    LlmEvent.Done -> Unit
                }
            }

        return TurnOutcome(
            text = responseBuf.toString(),
            toolCalls = toolCalls,
            tokens = tokens,
            cost = cost,
            hadError = errorMsg != null,
            errorMessage = errorMsg,
            modelIdUsed = profile.modelId
        )
    }

    private fun findFallbackProfile(primary: AiProviderProfile): AiProviderProfile? {
        if (!settingsFlow.value.autoFallbackModelEnabled && primary.fallbackProfileId == null) return null
        val list = _uiState.value.profiles
        primary.fallbackProfileId?.let { fbId ->
            val explicit = list.firstOrNull { it.id == fbId && it.id != primary.id && orchestrator.hasRequiredApiKey(it) }
            if (explicit != null) return explicit
        }
        return if (settingsFlow.value.autoFallbackModelEnabled) {
            list.firstOrNull { it.id != primary.id && orchestrator.hasRequiredApiKey(it) }
        } else null
    }

    fun approvePendingAction() {
        val action = _uiState.value.pendingAction ?: return
        val proj = _uiState.value.activeProject ?: return
        val profile = _uiState.value.activeProfile
        viewModelScope.launch {
            val result = orchestrator.applyApprovedToolAction(proj, action, !snapshotTakenInSession)
            snapshotTakenInSession = true
            val toolMsg = AiMessage(UUID.randomUUID().toString(), proj.id, "tool", "[${action.toolName}]\n$result")
            orchestrator.saveMessage(toolMsg)
            activeLoopHistory += toolMsg

            if (pendingToolQueue.isNotEmpty()) {
                val next = pendingToolQueue.removeFirst()
                _uiState.update {
                    it.copy(pendingAction = next, pendingActionQueueCount = pendingToolQueue.size, canRollbackAi = true, statusMessage = result)
                }
            } else {
                _uiState.update { it.copy(pendingAction = null, pendingActionQueueCount = 0, canRollbackAi = true, statusMessage = result) }
                if (profile != null) runAgentLoop(profile, proj, proj.id)
            }
        }
    }

    fun rejectPendingAction() {
        val action = _uiState.value.pendingAction ?: return
        val proj = _uiState.value.activeProject
        val profile = _uiState.value.activeProfile
        viewModelScope.launch {
            if (proj != null) {
                val toolMsg = AiMessage(
                    UUID.randomUUID().toString(),
                    proj.id,
                    "tool",
                    "[${action.toolName}] User rejected action on ${action.path}"
                )
                orchestrator.saveMessage(toolMsg)
                activeLoopHistory += toolMsg
            }
            if (pendingToolQueue.isNotEmpty()) {
                val next = pendingToolQueue.removeFirst()
                _uiState.update {
                    it.copy(pendingAction = next, pendingActionQueueCount = pendingToolQueue.size, statusMessage = "Rejected ${action.path}")
                }
            } else {
                _uiState.update { it.copy(pendingAction = null, pendingActionQueueCount = 0, statusMessage = "Rejected ${action.path}") }
                if (proj != null && profile != null) runAgentLoop(profile, proj, proj.id)
            }
        }
    }

    fun rollbackLastAiChanges() {
        val proj = _uiState.value.activeProject ?: return
        viewModelScope.launch {
            val snaps = historyManager.observeSnapshots(proj.id).first()
            val autoSnap = snaps.firstOrNull { it.isAuto && it.label.startsWith("Auto before AI") }
            if (autoSnap != null) {
                historyManager.restoreWholeSnapshot(proj, autoSnap)
                _uiState.update { it.copy(canRollbackAi = false, statusMessage = "Rolled back AI edits") }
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
        viewModelScope.launch {
            orchestrator.clearHistory(projectId)
            activeLoopHistory.clear()
        }
    }

    fun clearStatus() = _uiState.update {
        it.copy(statusMessage = null, testConnectionStatus = null, fetchModelsError = null)
    }

    override fun onCleared() {
        streamJob?.cancel()
        fetchModelsJob?.cancel()
        testConnJob?.cancel()
        StudioDiagnostics.uiResetHandlers.remove("ai")
        StudioDiagnostics.workerRestartHandlers.remove("ai")
        StudioDiagnostics.cacheTrimHandlers.remove("ai")
        super.onCleared()
    }

    companion object {
        private const val MAX_AGENT_HOPS = 6
    }
}
