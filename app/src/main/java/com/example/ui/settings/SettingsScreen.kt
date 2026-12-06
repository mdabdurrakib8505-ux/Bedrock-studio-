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
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.RestoreFromTrash
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.example.core.model.ValidationSeverity
import com.example.core.model.ValidationTargetMode
import com.example.ui.ai.ModelManagerSheet
import com.example.ui.ai.ModelProfileEditorSheet
import java.util.Locale
import kotlin.math.ceil

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(viewModel: SettingsViewModel = hiltViewModel()) {
    val settings by viewModel.settingsFlow.collectAsStateWithLifecycle()
    val keybindings by viewModel.keybindingsFlow.collectAsStateWithLifecycle()
    val profiles by viewModel.profilesFlow.collectAsStateWithLifecycle()
    val storageStats by viewModel.storageStatsFlow.collectAsStateWithLifecycle()
    val activeProject by viewModel.activeProjectFlow.collectAsStateWithLifecycle()
    val trashItems by viewModel.trashItemsFlow.collectAsStateWithLifecycle()
    val usage by viewModel.usageFlow.collectAsStateWithLifecycle()
    val status by viewModel.statusMessage.collectAsStateWithLifecycle()
    val editingProfile by viewModel.editingProfile.collectAsStateWithLifecycle()
    val fetchedModels by viewModel.fetchedModels.collectAsStateWithLifecycle()
    val isFetchingModels by viewModel.isFetchingModels.collectAsStateWithLifecycle()
    val fetchError by viewModel.fetchModelsError.collectAsStateWithLifecycle()
    val testStatus by viewModel.testStatus.collectAsStateWithLifecycle()
    val diagnostics by viewModel.diagnosticsFlow.collectAsStateWithLifecycle()

    var searchQuery by remember { mutableStateOf("") }
    var showModelManager by remember { mutableStateOf(false) }
    var showDiagnostics by remember { mutableStateOf(false) }

    val knownVersions = remember { viewModel.getKnownValidationVersions() }
    val latestVer = remember { viewModel.getLatestValidationVersion() }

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
            placeholder = { Text("Search settings (theme, validation, trash, ai, git, storage)...") },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("settings_search_input")
        )

        status?.let {
            Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(it, color = MaterialTheme.colorScheme.onPrimaryContainer, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = { viewModel.clearStatus() }) { Text("OK") }
                }
            }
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

        // 2. VALIDATION TARGET & DIAGNOSTIC RULES
        if (matches("validation", "version", "minecraft", "auto", "pinned", "latest", "warning", "rule", "ignore")) {
            Card(modifier = Modifier.fillMaxWidth().testTag("validation_settings_card")) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Validation & Minecraft Target Version", fontWeight = FontWeight.SemiBold)
                    Text(
                        "Default 'Auto' reads min_engine_version and format_version from each project so 1.21.90–1.26.60 add-ons import without false version warnings.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ValidationTargetMode.entries.forEach { mode ->
                            val lbl = when (mode) {
                                ValidationTargetMode.AUTO -> "Auto (Project)"
                                ValidationTargetMode.LATEST -> "Latest ($latestVer)"
                                ValidationTargetMode.PINNED -> "Pinned"
                            }
                            FilterChip(
                                selected = settings.validationMode == mode,
                                onClick = { viewModel.setValidationMode(mode) },
                                label = { Text(lbl) },
                                modifier = Modifier.testTag("validation_mode_chip_${mode.name}")
                            )
                        }
                    }

                    if (settings.validationMode == ValidationTargetMode.PINNED) {
                        Text("Pinned Minecraft Version", style = MaterialTheme.typography.labelMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            knownVersions.forEach { v ->
                                FilterChip(
                                    selected = settings.pinnedValidationVersion == v,
                                    onClick = { viewModel.setPinnedValidationVersion(v) },
                                    label = { Text(v) }
                                )
                            }
                        }
                    }

                    activeProject?.let { proj ->
                        if (proj.ignoredRuleCodes.isNotEmpty() || proj.validationModeOverride != null) {
                            HorizontalDivider()
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "Active project '${proj.name}': ${proj.ignoredRuleCodes.size} ignored rule(s)",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = { viewModel.clearActiveProjectIgnoredRules(proj.id) }) {
                                    Text("Reset")
                                }
                            }
                        }
                    }

                    HorizontalDivider()
                    Text("Diagnostic Rule Severity & Ignores", style = MaterialTheme.typography.labelMedium)
                    val configurableRules = listOf(
                        "MC_VERSION_COMPAT" to "Target Version Notices",
                        "MISSING_PACK_ICON" to "Missing pack_icon.png",
                        "MISSING_TEXTURE_REF" to "Unresolved Texture Reference",
                        "MISSING_GEOMETRY_REF" to "Unresolved Geometry Reference",
                        "MISSING_RENDER_CONTROLLER" to "Unresolved Render Controller",
                        "DEPRECATED_FIELD" to "Legacy Field Hints"
                    )
                    configurableRules.forEach { (code, title) ->
                        val isIgnored = code in settings.ignoredRulesEverywhere
                        val currentSev = settings.ruleSeverityOverrides[code] ?: when (code) {
                            "MC_VERSION_COMPAT", "DEPRECATED_FIELD" -> ValidationSeverity.INFO
                            else -> ValidationSeverity.WARNING
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(title, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                                FilterChip(
                                    selected = isIgnored,
                                    onClick = { viewModel.setRuleIgnoredEverywhere(code, !isIgnored) },
                                    label = { Text(if (isIgnored) "Ignored" else "Active") }
                                )
                            }
                            if (!isIgnored) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    ValidationSeverity.entries.forEach { sev ->
                                        FilterChip(
                                            selected = currentSev == sev,
                                            onClick = { viewModel.setRuleSeverityOverride(code, sev) },
                                            label = { Text(sev.name) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. CODE EDITOR
        if (matches("editor", "font", "spacing", "ligature", "wrap", "autosave", "format", "eol", "encoding", "indent", "rainbow", "whitespace", "hud", "keybinding")) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Code Editor", fontWeight = FontWeight.SemiBold)
                    Text("Font Size: ${settings.fontSizeSp.toInt()}sp")
                    Slider(value = settings.fontSizeSp, onValueChange = { viewModel.setFontSize(it) }, valueRange = 10f..22f)
                    Text("Line Spacing: ${String.format(Locale.US, "%.2f", settings.lineSpacingMultiplier)}x")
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

        // 4. AI MODELS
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
                        "Session Token Usage: ${usage.first} tokens (~$${String.format(Locale.US, "%.4f", usage.second)})",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // 5. GIT & NEW PROJECT DEFAULTS
        if (matches("git", "github", "token", "minecraft", "version", "language", "template")) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Git & Default New-Project Template Version", fontWeight = FontWeight.SemiBold)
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

        // 6. STORAGE, 30-DAY TRASH, BACKUP & ABOUT
        if (matches("storage", "trash", "recycle", "delete", "restore", "backup", "privacy", "about", "onboarding", "telemetry")) {
            Card(modifier = Modifier.fillMaxWidth().testTag("storage_trash_card")) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Storage, 30-Day Trash & Backup", fontWeight = FontWeight.SemiBold)
                    val mb = String.format(Locale.US, "%.2f MB", storageStats.second / (1024.0 * 1024.0))
                    val trashMb = String.format(Locale.US, "%.2f MB", trashItems.sumOf { it.sizeBytes } / (1024.0 * 1024.0))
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

                    HorizontalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Trash (${trashItems.size}) • $trashMb", fontWeight = FontWeight.SemiBold)
                            Text("Removed projects auto-purge after 30 days.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (trashItems.isNotEmpty()) {
                            OutlinedButton(
                                onClick = { viewModel.emptyTrash() },
                                modifier = Modifier.testTag("empty_trash_btn")
                            ) {
                                Text("Empty Trash")
                            }
                        }
                    }

                    if (trashItems.isEmpty()) {
                        Text("Trash is empty.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        val now = remember(trashItems) { System.currentTimeMillis() }
                        trashItems.forEach { item ->
                            val daysLeft = ceil(((item.expiresAt - now).coerceAtLeast(0L)) / (1000.0 * 60.0 * 60.0 * 24.0)).toInt()
                            val itemMb = String.format(Locale.US, "%.2f MB", item.sizeBytes / (1024.0 * 1024.0))
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                                shape = MaterialTheme.shapes.medium,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(item.name, fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyMedium)
                                        Text(
                                            "${item.fileCount} files • $itemMb • ${daysLeft}d left",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Row {
                                        IconButton(
                                            onClick = { viewModel.restoreFromTrash(item.trashId) },
                                            modifier = Modifier.testTag("restore_trash_${item.projectId}")
                                        ) {
                                            Icon(Icons.Default.RestoreFromTrash, contentDescription = "Restore ${item.name}")
                                        }
                                        IconButton(
                                            onClick = { viewModel.deleteTrashItemPermanently(item.trashId) },
                                            modifier = Modifier.testTag("purge_trash_${item.projectId}")
                                        ) {
                                            Icon(Icons.Default.DeleteForever, contentDescription = "Delete ${item.name} permanently")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 7. DIAGNOSTICS & FREEZE RECOVERY
        if (matches("diagnostics", "freeze", "stall", "memory", "watchdog", "bug", "report", "crash", "worker", "reset")) {
            Card(modifier = Modifier.fillMaxWidth().testTag("diagnostics_settings_card")) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.BugReport, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("Diagnostics & Freeze Recovery", fontWeight = FontWeight.SemiBold)
                    }
                    val latestMem = diagnostics.memoryHistory.lastOrNull()
                    val memLabel = if (latestMem != null) {
                        "Heap ${String.format(Locale.US, "%.1f", latestMem.heapUsedMb)} MB • Native ${String.format(Locale.US, "%.1f", latestMem.nativeHeapMb)} MB"
                    } else {
                        "Sampling runtime memory..."
                    }
                    Text(
                        "$memLabel • Stalls (>200ms): ${diagnostics.mainThreadStalls.size} (max ${diagnostics.maxObservedStallMs}ms) • Jobs: ${diagnostics.activeJobs.size}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(
                            onClick = { showDiagnostics = true },
                            modifier = Modifier.testTag("open_diagnostics_btn")
                        ) {
                            Text("Open Diagnostics")
                        }
                        OutlinedButton(
                            onClick = { viewModel.resetUiState() },
                            modifier = Modifier.testTag("settings_reset_ui_btn")
                        ) {
                            Text("Reset UI State")
                        }
                        OutlinedButton(
                            onClick = { viewModel.restartBackgroundWorkers() },
                            modifier = Modifier.testTag("settings_restart_workers_btn")
                        ) {
                            Text("Restart Workers")
                        }
                    }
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

    if (showDiagnostics) {
        DiagnosticsDialog(
            snapshot = diagnostics,
            onSampleNow = { viewModel.sampleDiagnostics() },
            onBuildReport = { viewModel.buildRedactedDiagnosticsReport() },
            onExportProblemZip = { viewModel.exportProblemBundleZip() },
            onResetUiState = { viewModel.resetUiState() },
            onRestartWorkers = { viewModel.restartBackgroundWorkers() },
            onDismiss = { showDiagnostics = false }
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
