package com.example.ui.settings

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.datastore.SettingsDataStore
import com.example.core.diagnostics.DiagnosticsSnapshot
import com.example.core.diagnostics.StudioDiagnostics
import com.example.core.model.AccentTheme
import com.example.core.model.AddonProject
import com.example.core.model.AiProviderProfile
import com.example.core.model.AiProviderType
import com.example.core.model.EditorTheme
import com.example.core.model.MinecraftTargetVersion
import com.example.core.model.StudioSettings
import com.example.core.model.TrashEntry
import com.example.core.model.ValidationSeverity
import com.example.core.model.ValidationTargetMode
import com.example.core.security.SecretStore
import com.example.data.ai.AgentOrchestrator
import com.example.data.validation.AddonValidator
import com.example.data.workspace.ProjectWorkspaceManager
import com.example.ui.StudioSharedState
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsDataStore: SettingsDataStore,
    private val orchestrator: AgentOrchestrator,
    private val secretStore: SecretStore,
    private val workspaceManager: ProjectWorkspaceManager,
    private val validator: AddonValidator,
    private val sharedState: StudioSharedState
) : ViewModel() {

    val settingsFlow: StateFlow<StudioSettings> = settingsDataStore.settingsFlow.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), StudioSettings()
    )
    val keybindingsFlow: StateFlow<Map<String, String>> = settingsDataStore.keybindingsFlow.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap()
    )
    val profilesFlow: StateFlow<List<AiProviderProfile>> = orchestrator.observeProfiles().stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList()
    )
    val activeProjectFlow: StateFlow<AddonProject?> = sharedState.activeProjectFlow.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), null
    )
    val trashItemsFlow: StateFlow<List<TrashEntry>> = workspaceManager.trashItemsFlow
    val storageStatsFlow: StateFlow<Pair<Int, Long>> = workspaceManager.observeProjects()
        .map { list -> list.size to workspaceManager.calculateStorageBytes(workspaceManager.projectsRootDir) }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0 to 0L)

    val diagnosticsFlow: StateFlow<DiagnosticsSnapshot> = StudioDiagnostics.snapshotFlow

    val usageFlow: StateFlow<Pair<Long, Double>> = settingsDataStore.totalTokensFlow.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), 0L to 0.0
    )

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _editingProfile = MutableStateFlow<AiProviderProfile?>(null)
    val editingProfile: StateFlow<AiProviderProfile?> = _editingProfile.asStateFlow()
    private val _fetchedModels = MutableStateFlow<List<String>>(emptyList())
    val fetchedModels: StateFlow<List<String>> = _fetchedModels.asStateFlow()
    private val _isFetchingModels = MutableStateFlow(false)
    val isFetchingModels: StateFlow<Boolean> = _isFetchingModels.asStateFlow()
    private val _fetchModelsError = MutableStateFlow<String?>(null)
    val fetchModelsError: StateFlow<String?> = _fetchModelsError.asStateFlow()
    private val _testStatus = MutableStateFlow<String?>(null)
    val testStatus: StateFlow<String?> = _testStatus.asStateFlow()

    fun getKnownValidationVersions(): List<String> = validator.getKnownVersions()
    fun getLatestValidationVersion(): String = validator.getLatestKnownVersion()

    fun hasKey(profile: AiProviderProfile): Boolean = orchestrator.hasRequiredApiKey(profile)
    fun hasGitHubToken(): Boolean = !secretStore.getGitHubToken().isNullOrBlank()

    fun setTheme(theme: EditorTheme) = viewModelScope.launch { settingsDataStore.updateTheme(theme) }
    fun setAccentTheme(accent: AccentTheme) = viewModelScope.launch { settingsDataStore.setAccentTheme(accent) }
    fun setDynamicColor(enabled: Boolean) = viewModelScope.launch { settingsDataStore.setDynamicColor(enabled) }
    fun setFontSize(sizeSp: Float) = viewModelScope.launch { settingsDataStore.setFontSize(sizeSp) }
    fun setLineSpacing(mult: Float) = viewModelScope.launch { settingsDataStore.setLineSpacing(mult) }
    fun setLigatures(enabled: Boolean) = viewModelScope.launch { settingsDataStore.setLigatures(enabled) }
    fun setWordWrap(enabled: Boolean) = viewModelScope.launch { settingsDataStore.setWordWrap(enabled) }
    fun setAutoSave(enabled: Boolean) = viewModelScope.launch { settingsDataStore.setAutoSave(enabled) }
    fun setFormatOnSave(enabled: Boolean) = viewModelScope.launch { settingsDataStore.setFormatOnSave(enabled) }
    fun setDefaultEol(eol: String) = viewModelScope.launch { settingsDataStore.setDefaultEol(eol) }
    fun setDefaultEncoding(enc: String) = viewModelScope.launch { settingsDataStore.setDefaultEncoding(enc) }
    fun setIndentGuides(enabled: Boolean) = viewModelScope.launch { settingsDataStore.setIndentGuides(enabled) }
    fun setRainbowBrackets(enabled: Boolean) = viewModelScope.launch { settingsDataStore.setRainbowBrackets(enabled) }
    fun setWhitespaceMarkers(enabled: Boolean) = viewModelScope.launch { settingsDataStore.setWhitespaceMarkers(enabled) }
    fun setInlineAiSuggestions(enabled: Boolean) = viewModelScope.launch { settingsDataStore.setInlineAiSuggestions(enabled) }
    fun setAutoFallbackModel(enabled: Boolean) = viewModelScope.launch { settingsDataStore.setAutoFallbackModel(enabled) }
    fun setShowPerfHud(enabled: Boolean) = viewModelScope.launch { settingsDataStore.setShowPerfHud(enabled) }
    fun setTargetMcVersion(v: MinecraftTargetVersion) = viewModelScope.launch { settingsDataStore.setTargetMinecraftVersion(v) }
    fun setLanguage(code: String) = viewModelScope.launch { settingsDataStore.setLanguageCode(code) }
    fun setOnboardingCompleted(done: Boolean) = viewModelScope.launch { settingsDataStore.setOnboardingCompleted(done) }
    fun saveKeybinding(action: String, combo: String) = viewModelScope.launch { settingsDataStore.saveKeybinding(action, combo) }

    // Validation & per-rule settings
    fun setValidationMode(mode: ValidationTargetMode) = viewModelScope.launch {
        settingsDataStore.setValidationMode(mode)
        _statusMessage.value = "Validation target set to ${mode.label}"
    }

    fun setPinnedValidationVersion(ver: String) = viewModelScope.launch {
        settingsDataStore.setPinnedValidationVersion(ver)
        settingsDataStore.setValidationMode(ValidationTargetMode.PINNED)
        _statusMessage.value = "Pinned validation target to MC $ver"
    }

    fun setProjectValidationOverride(projectId: String, mode: ValidationTargetMode?, pinnedVer: String?) = viewModelScope.launch {
        settingsDataStore.updateProjectValidationOverride(projectId) { prev ->
            prev.copy(validationModeOverride = mode, pinnedVersionOverride = pinnedVer)
        }
        _statusMessage.value = "Updated project validation target"
    }

    fun setRuleSeverityOverride(ruleCode: String, severity: ValidationSeverity?) = viewModelScope.launch {
        settingsDataStore.setRuleSeverityOverride(ruleCode, severity)
    }

    fun setRuleIgnoredEverywhere(ruleCode: String, ignored: Boolean) = viewModelScope.launch {
        settingsDataStore.setRuleIgnoredEverywhere(ruleCode, ignored)
    }

    fun clearActiveProjectIgnoredRules(projectId: String) = viewModelScope.launch {
        settingsDataStore.updateProjectValidationOverride(projectId) { prev ->
            prev.copy(ignoredRuleCodes = emptySet())
        }
        _statusMessage.value = "Cleared per-project ignored validation rules"
    }

    // 30-day Trash management
    fun restoreFromTrash(trashId: String) = viewModelScope.launch {
        val restored = workspaceManager.restoreFromTrash(trashId)
        _statusMessage.value = if (restored != null) "Restored '${restored.name}' from Trash" else "Trash entry not found"
    }

    fun deleteTrashItemPermanently(trashId: String) = viewModelScope.launch {
        workspaceManager.permanentlyDeleteTrashItem(trashId)
        _statusMessage.value = "Permanently deleted item from Trash"
    }

    fun emptyTrash() = viewModelScope.launch {
        val count = workspaceManager.emptyTrash()
        _statusMessage.value = "Emptied Trash ($count item(s) permanently deleted)"
    }

    fun toggleToolbarAction(action: String) = viewModelScope.launch {
        val current = settingsFlow.value.showToolbarActions
        val next = if (action in current) current - action else current + action
        settingsDataStore.setToolbarActions(next)
    }

    fun openModelEditor(profile: AiProviderProfile?) {
        _editingProfile.value = profile ?: AiProviderProfile(
            id = "prof_${UUID.randomUUID().toString().take(6)}",
            name = "",
            providerType = AiProviderType.GEMINI,
            baseUrl = AiProviderType.GEMINI.defaultBaseUrl,
            modelId = AiProviderType.GEMINI.defaultModel
        )
        _testStatus.value = null
        _fetchedModels.value = emptyList()
        _fetchModelsError.value = null
    }

    fun dismissModelEditor() { _editingProfile.value = null }
    fun saveProfile(p: AiProviderProfile, key: String) = viewModelScope.launch {
        orchestrator.saveProfile(p, key)
        _editingProfile.value = null
        _statusMessage.value = "Saved AI model '${p.name}'"
    }
    fun duplicateProfile(p: AiProviderProfile) = viewModelScope.launch { orchestrator.duplicateProfile(p) }
    fun reorderProfile(id: String, up: Boolean) = viewModelScope.launch { orchestrator.reorderProfile(id, up) }
    fun setDefaultProfile(id: String) = viewModelScope.launch { orchestrator.setDefaultProfile(id) }
    fun deleteProfile(p: AiProviderProfile) = viewModelScope.launch { orchestrator.deleteProfile(p.id) }
    fun testProfile(p: AiProviderProfile, key: String) = viewModelScope.launch {
        orchestrator.saveProfile(p, key)
        val res = orchestrator.testProfileConnection(p)
        _testStatus.value = res.fold({ "Connected: $it" }, { "Failed: ${it.message}" })
    }
    fun fetchModels(p: AiProviderProfile, key: String) = viewModelScope.launch {
        val k = key.ifBlank { secretStore.getAiKey(p.id).orEmpty() }
        _isFetchingModels.value = true; _fetchModelsError.value = null
        orchestrator.fetchModelsForProfile(p, k).fold(
            onSuccess = { _isFetchingModels.value = false; _fetchedModels.value = it },
            onFailure = { _isFetchingModels.value = false; _fetchModelsError.value = it.message }
        )
    }

    fun clearGitHubToken() {
        secretStore.clearGitHubToken()
        _statusMessage.value = "Cleared saved GitHub PAT token"
    }

    fun exportSettings(uri: Uri) = viewModelScope.launch {
        runCatching {
            val json = settingsDataStore.exportBackupJson()
            context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(json) }
        }.fold(
            onSuccess = { _statusMessage.value = "Settings exported" },
            onFailure = { _statusMessage.value = "Export failed: ${it.message}" }
        )
    }

    fun restoreSettings(uri: Uri) = viewModelScope.launch {
        runCatching {
            val raw = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: "{}"
            settingsDataStore.restoreBackupJson(raw)
        }.fold(
            onSuccess = { _statusMessage.value = "Settings restored" },
            onFailure = { _statusMessage.value = "Restore failed: ${it.message}" }
        )
    }

    fun sampleDiagnostics() {
        StudioDiagnostics.sampleMemoryNow()
        StudioDiagnostics.refreshSnapshot()
    }

    fun buildRedactedDiagnosticsReport(): String = StudioDiagnostics.buildRedactedReport(context)

    fun exportProblemBundleZip(): File? = runCatching {
        StudioDiagnostics.exportProblemBundle(File(context.filesDir, "exports"), context)
    }.getOrNull()

    fun resetUiState() {
        val count = StudioDiagnostics.resetUiState()
        _statusMessage.value = "Reset UI overlays across $count handler(s)"
    }

    fun restartBackgroundWorkers() {
        val count = StudioDiagnostics.restartBackgroundWorkers()
        _statusMessage.value = "Restarted $count background worker group(s)"
    }

    fun clearStatus() { _statusMessage.value = null }
}
