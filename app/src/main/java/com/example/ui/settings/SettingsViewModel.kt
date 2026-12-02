package com.example.ui.settings

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.datastore.SettingsDataStore
import com.example.core.model.EditorTheme
import com.example.core.model.MinecraftTargetVersion
import com.example.core.model.StudioSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsDataStore: SettingsDataStore
) : ViewModel() {

    val settingsFlow: StateFlow<StudioSettings> = settingsDataStore.settingsFlow.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000), StudioSettings()
    )

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    fun setTheme(theme: EditorTheme) = viewModelScope.launch { settingsDataStore.updateTheme(theme) }
    fun setDynamicColor(enabled: Boolean) = viewModelScope.launch { settingsDataStore.setDynamicColor(enabled) }
    fun setFontSize(sizeSp: Float) = viewModelScope.launch { settingsDataStore.setFontSize(sizeSp) }
    fun setWordWrap(enabled: Boolean) = viewModelScope.launch { settingsDataStore.setWordWrap(enabled) }
    fun setAutoSave(enabled: Boolean) = viewModelScope.launch { settingsDataStore.setAutoSave(enabled) }
    fun setTargetMcVersion(v: MinecraftTargetVersion) = viewModelScope.launch { settingsDataStore.setTargetMinecraftVersion(v) }
    fun setLanguage(code: String) = viewModelScope.launch { settingsDataStore.setLanguageCode(code) }
    fun setOnboardingCompleted(done: Boolean) = viewModelScope.launch { settingsDataStore.setOnboardingCompleted(done) }

    fun toggleToolbarAction(action: String) {
        viewModelScope.launch {
            val current = settingsFlow.value.showToolbarActions
            val next = if (action in current) current - action else current + action
            settingsDataStore.setToolbarActions(next)
        }
    }

    fun exportSettings(uri: Uri) {
        viewModelScope.launch {
            runCatching {
                val json = settingsDataStore.exportBackupJson()
                context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(json) }
            }.fold(
                onSuccess = { _statusMessage.value = "Settings exported" },
                onFailure = { _statusMessage.value = "Export failed: ${it.message}" }
            )
        }
    }

    fun restoreSettings(uri: Uri) {
        viewModelScope.launch {
            runCatching {
                val raw = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: "{}"
                settingsDataStore.restoreBackupJson(raw)
            }.fold(
                onSuccess = { _statusMessage.value = "Settings restored" },
                onFailure = { _statusMessage.value = "Restore failed: ${it.message}" }
            )
        }
    }

    fun clearStatus() {
        _statusMessage.value = null
    }
}
