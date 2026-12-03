package com.example.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.model.AccentTheme
import com.example.core.model.EditorTheme
import com.example.core.model.MinecraftTargetVersion
import com.example.ui.ai.ModelManagerSheet
import com.example.ui.ai.ModelProfileEditorSheet

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(viewModel: SettingsViewModel = hiltViewModel()) {
    val settings by viewModel.settingsFlow.collectAsStateWithLifecycle()
    val keybindings by viewModel.keybindingsFlow.collectAsStateWithLifecycle()
    val profiles by viewModel.profilesFlow.collectAsStateWithLifecycle()
    val storageStats by viewModel.storageStatsFlow.collectAsStateWithLifecycle()
    val usage by viewModel.usageFlow.collectAsStateWithLifecycle()
    val status by viewModel.statusMessage.collectAsStateWithLifecycle()
    val editingProfile by viewModel.editingProfile.collectAsStateWithLifecycle()
    val fetchedModels by viewModel.fetchedModels.collectAsStateWithLifecycle()
    val isFetchingModels by viewModel.isFetchingModels.collectAsStateWithLifecycle()
    val fetchError by viewModel.fetchModelsError.collectAsStateWithLifecycle()
    val testStatus by viewModel.testStatus.collectAsStateWithLifecycle()

    var searchQuery by remember { mutableStateOf("") }
    var showModelManager by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        if (uri != null) viewModel.exportSettings(uri)
    }
    val restoreLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) viewModel.restoreSettings(uri)
    }

    fun matches(vararg keywords: String): Boolean =
        searchQuery.isBlank() || keywords.any { it.contains(searchQuery.trim(), ignoreCase = true) }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Settings & Studio Preferences", style = MaterialTheme.typography.headlineSmall)

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("Search settings (theme, ai, ligatures, eol, git, storage)...") },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("settings_search_input")
        )

        status?.let {
            Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
        }

        // 1. APPEARANCE
        if (matches("appearance", "theme", "accent", "color", "dynamic", "obsidian", "amoled", "daylight")) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Appearance & Accent Themes", fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        EditorTheme.entries.forEach { t ->
                            FilterChip(
                                selected = settings.editorTheme == t,
                                onClick = { viewModel.setTheme(t) },
                                label = { Text(t.label) },
                                modifier = Modifier.testTag("theme_chip_${t.name}")
                            )
                        }
                    }
                    Text("Accent Color", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AccentTheme.entries.forEach { acc ->
                            FilterChip(
                                selected = settings.accentTheme == acc,
                                onClick = { viewModel.setAccentTheme(acc) },
                                label = { Text(acc.label) }
                            )
                        }
                    }
                    SettingToggle("Material You Dynamic Color (Android 12+)", settings.dynamicColor) { viewModel.setDynamicColor(it) }
                }
            }
        }

        // 2. CODE EDITOR
        if (matches("editor", "font", "spacing", "ligature", "wrap", "autosave", "format", "eol", "encoding", "indent", "rainbow", "whitespace", "hud", "keybinding")) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Code Editor", fontWeight = FontWeight.SemiBold)
                    Text("Font Size: ${settings.fontSizeSp.toInt()}sp")
                    Slider(value = settings.fontSizeSp, onValueChange = { viewModel.setFontSize(it) }, valueRange = 10f..22f)
                    Text("Line Spacing: ${String.format("%.2f", settings.lineSpacingMultiplier)}x")
                    Slider(value = settings.lineSpacingMultiplier, onValueChange = { viewModel.setLineSpacing(it) }, valueRange = 1.15f..1.9f)

                    SettingToggle("Code Ligatures (JetBrains Mono)", settings.ligaturesEnabled) { viewModel.setLigatures(it) }
                    SettingToggle("Word Wrap", settings.wordWrap) { viewModel.setWordWrap(it) }
                    SettingToggle("Crash-Safe Autosave", settings.autoSaveEnabled) { viewModel.setAutoSave(it) }
                    SettingToggle("Format on Save", settings.formatOnSave) { viewModel.setFormatOnSave(it) }
                    SettingToggle("Indent Guides & 80-Col Ruler", settings.indentGuidesEnabled) { viewModel.setIndentGuides(it) }
                    SettingToggle("Rainbow Brackets", settings.rainbowBracketsEnabled) { viewModel.setRainbowBrackets(it) }
                    SettingToggle("Whitespace Markers (· / →)", settings.whitespaceMarkersEnabled) { viewModel.setWhitespaceMarkers(it) }
                    SettingToggle("Performance Monitor HUD", settings.showPerformanceHud) { viewModel.setShowPerfHud(it) }

                    Text("Default EOL & Encoding", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("LF", "CRLF").forEach { eol ->
                            FilterChip(selected = settings.defaultEol == eol, onClick = { viewModel.setDefaultEol(eol) }, label = { Text("EOL: $eol") })
                        }
                        listOf("UTF-8", "UTF-16").forEach { enc ->
                            FilterChip(selected = settings.defaultEncoding == enc, onClick = { viewModel.setDefaultEncoding(enc) }, label = { Text(enc) })
                        }
                    }

                    Text("Keyboard Shortcuts", style = MaterialTheme.typography.labelMedium)
                    keybindings.forEach { (act, combo) ->
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(act, style = MaterialTheme.typography.bodySmall)
                            Text(combo, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }

        // 3. AI MODELS
        if (matches("ai", "model", "key", "token", "fallback", "inline", "ghost", "gemini", "openai", "anthropic")) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("AI Models & Provider Profiles (${profiles.size})", fontWeight = FontWeight.SemiBold)
                        Button(onClick = { viewModel.openModelEditor(null) }, modifier = Modifier.testTag("settings_add_model_btn")) {
                            Icon(Icons.Default.Add, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.size(4.dp))
                            Text("Add model")
                        }
                    }
                    OutlinedButton(onClick = { showModelManager = true }, modifier = Modifier.fillMaxWidth()) {
                        Text("Manage Models, Reorder, Duplicate & API Keys")
                    }
                    SettingToggle("Inline AI Ghost Suggestions (Debounced)", settings.inlineAiSuggestions) { viewModel.setInlineAiSuggestions(it) }
                    SettingToggle("Auto-Switch to Fallback Model on Error", settings.autoFallbackModelEnabled) { viewModel.setAutoFallbackModel(it) }
                    Text(
                        "Session Token Usage: ${usage.first} tokens (~$${String.format("%.4f", usage.second)})",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // 4. GIT & MINECRAFT TARGET
        if (matches("git", "github", "token", "minecraft", "version", "language")) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Git & Minecraft Target Version", fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MinecraftTargetVersion.entries.forEach { v ->
                            FilterChip(selected = settings.targetMinecraftVersion == v, onClick = { viewModel.setTargetMcVersion(v) }, label = { Text(v.displayName) })
                        }
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(if (viewModel.hasGitHubToken()) "GitHub Token: Saved in Keystore" else "GitHub Token: Not configured", style = MaterialTheme.typography.bodySmall)
                        if (viewModel.hasGitHubToken()) {
                            OutlinedButton(onClick = { viewModel.clearGitHubToken() }) { Text("Clear PAT") }
                        }
                    }
                    Text("Language", fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("en" to "English", "es" to "Español", "ja" to "日本語", "pt" to "Português").forEach { (code, label) ->
                            FilterChip(selected = settings.languageCode == code, onClick = { viewModel.setLanguage(code) }, label = { Text(label) })
                        }
                    }
                }
            }
        }

        // 5. STORAGE, BACKUP & ABOUT
        if (matches("storage", "backup", "restore", "privacy", "about", "onboarding", "telemetry")) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Storage, Privacy & About", fontWeight = FontWeight.SemiBold)
                    val mb = String.format("%.2f MB", storageStats.second / (1024.0 * 1024.0))
                    Text("Workspace Usage: ${storageStats.first} project(s) • $mb", style = MaterialTheme.typography.bodySmall)
                    Text(
                        "Offline-first architecture. Telemetry disabled by default; API keys and PATs stay in Android Keystore.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { exportLauncher.launch("bedrock_studio_settings.json") }) { Text("Backup Settings") }
                        OutlinedButton(onClick = { restoreLauncher.launch(arrayOf("application/json", "*/*")) }) { Text("Restore Settings") }
                    }
                    OutlinedButton(onClick = { viewModel.setOnboardingCompleted(false) }) { Text("Replay Guided Onboarding") }
                }
            }
        }
    }

    if (showModelManager) {
        val keyMap = profiles.associate { it.id to viewModel.hasKey(it) }
        ModelManagerSheet(
            profiles = profiles,
            activeProfileId = profiles.firstOrNull { it.isDefault }?.id,
            keyReadyMap = keyMap,
            onSelect = { viewModel.setDefaultProfile(it.id) },
            onAddNew = { showModelManager = false; viewModel.openModelEditor(null) },
            onEdit = { showModelManager = false; viewModel.openModelEditor(it) },
            onDuplicate = { viewModel.duplicateProfile(it) },
            onSetDefault = { viewModel.setDefaultProfile(it) },
            onReorder = { id, up -> viewModel.reorderProfile(id, up) },
            onDelete = { viewModel.deleteProfile(it) },
            onDismiss = { showModelManager = false }
        )
    }

    editingProfile?.let { draft ->
        ModelProfileEditorSheet(
            initial = draft,
            initialKey = "",
            allProfiles = profiles,
            testStatus = testStatus,
            fetchedModels = fetchedModels,
            isFetchingModels = isFetchingModels,
            fetchError = fetchError,
            onFetchModels = { p, k -> viewModel.fetchModels(p, k) },
            onTest = { p, k -> viewModel.testProfile(p, k) },
            onSave = { p, k -> viewModel.saveProfile(p, k) },
            onDismiss = { viewModel.dismissModelEditor() }
        )
    }
}

@Composable
private fun SettingToggle(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
