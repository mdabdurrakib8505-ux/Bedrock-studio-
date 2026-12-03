package com.example.ui.ai

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.model.AiMode
import com.example.core.model.AiProviderProfile
import com.example.core.model.AiProviderType
import com.example.data.history.DiffEngine
import com.example.ui.theme.StudioError
import com.example.ui.theme.StudioSuccess
import java.util.UUID

@Composable
fun AiScreen(
    viewModel: AiViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val settings by viewModel.settingsFlow.collectAsStateWithLifecycle()
    val usage by viewModel.usageFlow.collectAsStateWithLifecycle()
    val diagnostics by viewModel.diagnosticsFlow.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var promptText by remember { mutableStateOf("") }
    var editingProfile by remember { mutableStateOf<AiProviderProfile?>(null) }
    var showModelManager by remember { mutableStateOf(false) }
    var showDiagnostics by remember { mutableStateOf(false) }

    val voiceLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val spoken = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!spoken.isNullOrBlank()) promptText = spoken
        }
    }

    val micPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            }
            runCatching { voiceLauncher.launch(intent) }
        }
    }

    fun newBlankProfile(): AiProviderProfile = AiProviderProfile(
        id = "prof_${UUID.randomUUID().toString().take(6)}",
        name = "New Model",
        providerType = AiProviderType.GEMINI,
        baseUrl = AiProviderType.GEMINI.defaultBaseUrl,
        modelId = AiProviderType.GEMINI.defaultModel
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Header: Title + Prominent + Add Model + Diagnostics + Clear + Rollback
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("AI Studio Agent", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "${usage.first} tokens • ~$${String.format("%.4f", usage.second)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                AssistChip(
                    onClick = { editingProfile = newBlankProfile() },
                    label = { Text("+ Add model") },
                    leadingIcon = { Icon(Icons.Default.Add, null, modifier = Modifier.size(16.dp)) },
                    modifier = Modifier.testTag("ai_add_model_btn")
                )
                IconButton(onClick = { showDiagnostics = true }) {
                    Icon(Icons.Default.NetworkCheck, contentDescription = "AI diagnostics")
                }
                if (state.canRollbackAi) {
                    IconButton(onClick = { viewModel.rollbackLastAiChanges() }) {
                        Icon(Icons.Default.Restore, contentDescription = "Rollback last AI changes")
                    }
                }
                IconButton(onClick = { viewModel.clearChatHistory() }) {
                    Icon(Icons.Default.DeleteSweep, contentDescription = "Clear project chat history")
                }
            }
        }

        // Model Selector Bar + Modes
        val activeProf = state.activeProfile
        val activeHasKey = state.profileKeyReadyMap[activeProf?.id] == true
        Surface(
            tonalElevation = 2.dp,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showModelManager = true }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(
                        Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = if (activeHasKey) StudioSuccess else StudioError,
                        modifier = Modifier.size(16.dp)
                    )
                    Column {
                        Text(
                            activeProf?.name ?: "Select Model",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            if (activeProf != null) {
                                "${activeProf.providerType.label} • ${activeProf.modelId} • ${if (activeHasKey) "Key ready" else "Key needed"}"
                            } else "Tap to add a model",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { showModelManager = true }, modifier = Modifier.testTag("ai_provider_settings_btn")) {
                        Icon(Icons.Default.Tune, contentDescription = "Manage models")
                    }
                    Icon(Icons.Default.ArrowDropDown, contentDescription = "Choose model")
                }
            }
        }

        // Mode & Trust Bar
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AiMode.entries.forEach { mode ->
                FilterChip(
                    selected = state.mode == mode,
                    onClick = { viewModel.setMode(mode) },
                    label = { Text(mode.label) }
                )
            }
            Spacer(Modifier.size(8.dp))
            Text("Trust session", style = MaterialTheme.typography.bodySmall)
            Switch(checked = state.trustSession, onCheckedChange = { viewModel.toggleTrustSession() })
        }

        state.statusMessage?.let { msg ->
            Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth()) {
                Row(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(msg, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = { viewModel.clearStatus() }) { Text("OK") }
                }
            }
        }

        // Pending Diff Approval Card
        state.pendingAction?.let { action ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val queueNote = if (state.pendingActionQueueCount > 0) " (+${state.pendingActionQueueCount} queued)" else ""
                    Text("Approve AI File Change: ${action.path}$queueNote", fontWeight = FontWeight.Bold)
                    val diffs = remember(action.id) {
                        DiffEngine.computeLineDiff(action.oldContent.orEmpty(), action.newContent.orEmpty()).take(12)
                    }
                    diffs.forEach { dl ->
                        Text("${dl.type.name.first()}: ${dl.text}", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { viewModel.approvePendingAction() }) {
                            Icon(Icons.Default.Check, null, modifier = Modifier.size(16.dp))
                            Text("Approve")
                        }
                        OutlinedButton(onClick = { viewModel.rejectPendingAction() }) {
                            Icon(Icons.Default.Close, null, modifier = Modifier.size(16.dp))
                            Text("Reject")
                        }
                    }
                }
            }
        }

        // Conversation List
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (state.messages.isEmpty() && !state.isStreaming) {
                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Ready to assist on your Bedrock Add-on", fontWeight = FontWeight.SemiBold)
                            Text(
                                "Ask in Agent mode to inspect files, validate manifests, write entities/scripts, or build .mcaddon packages.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            items(state.messages, key = { it.id }) { msg ->
                val isUser = msg.role == "user"
                val isTool = msg.role == "tool"
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = when {
                            isUser -> MaterialTheme.colorScheme.primaryContainer
                            isTool -> MaterialTheme.colorScheme.surfaceVariant
                            else -> MaterialTheme.colorScheme.surface
                        }
                    )
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(
                                when (msg.role) {
                                    "user" -> "You"
                                    "tool" -> "Tool Output"
                                    else -> msg.modelUsed ?: "Assistant"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            if (msg.tokensUsed > 0) {
                                Text(
                                    "${msg.tokensUsed} tok • ~$${String.format("%.4f", msg.estimatedCostUsd)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Text(msg.content, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            if (state.isStreaming) {
                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(activeProf?.modelId ?: "Streaming...", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            Text(
                                state.streamingText.ifBlank { "Thinking..." },
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
            }
        }

        // Prompt Templates
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(settings.customPromptTemplates) { tmpl ->
                AssistChip(onClick = { promptText = tmpl }, label = { Text(tmpl.take(32)) })
            }
        }

        // Input Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            IconButton(onClick = {
                val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                if (granted) {
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    }
                    runCatching { voiceLauncher.launch(intent) }
                } else {
                    micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }) {
                Icon(Icons.Default.Mic, contentDescription = "Voice prompt input")
            }
            OutlinedTextField(
                value = promptText,
                onValueChange = { promptText = it },
                placeholder = { Text("Ask AI to generate entities, scripts, or fix bugs...") },
                modifier = Modifier.weight(1f).testTag("ai_prompt_input"),
                maxLines = 4
            )
            if (state.isStreaming) {
                IconButton(onClick = { viewModel.cancelStreaming() }) {
                    Icon(Icons.Default.Stop, contentDescription = "Cancel AI stream")
                }
            } else {
                IconButton(onClick = { viewModel.retryLastPrompt() }) {
                    Icon(Icons.Default.Refresh, contentDescription = "Retry last prompt")
                }
                IconButton(
                    onClick = {
                        val txt = promptText
                        promptText = ""
                        viewModel.sendPrompt(txt)
                    },
                    modifier = Modifier.testTag("ai_send_btn")
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send prompt")
                }
            }
        }
    }

    if (state.showApiKeyGate) {
        ApiKeyGateDialog(
            activeProfile = state.activeProfile,
            onSaveQuickKey = { prof, key -> viewModel.saveQuickGateApiKey(prof, key) },
            onOpenAddModel = {
                viewModel.dismissApiKeyGate()
                editingProfile = newBlankProfile()
            },
            onDismiss = { viewModel.dismissApiKeyGate() }
        )
    }

    if (showModelManager) {
        ModelManagerSheet(
            profiles = state.profiles,
            activeProfileId = state.activeProfile?.id,
            keyReadyMap = state.profileKeyReadyMap,
            onSelect = { viewModel.selectProfile(it) },
            onAddNew = { showModelManager = false; editingProfile = newBlankProfile() },
            onEdit = { showModelManager = false; editingProfile = it },
            onDuplicate = { viewModel.duplicateProfile(it) },
            onSetDefault = { viewModel.setDefaultProfile(it) },
            onReorder = { id, up -> viewModel.reorderProfile(id, up) },
            onDelete = { viewModel.deleteProfile(it.id) },
            onDismiss = { showModelManager = false }
        )
    }

    editingProfile?.let { prof ->
        ModelProfileEditorSheet(
            initial = prof,
            initialKey = viewModel.getProfileApiKey(prof.id),
            allProfiles = state.profiles,
            testStatus = state.testConnectionStatus,
            fetchedModels = state.fetchedModels,
            isFetchingModels = state.isFetchingModels,
            fetchError = state.fetchModelsError,
            onFetchModels = { p, k -> viewModel.fetchModels(p, k) },
            onTest = { p, k -> viewModel.testConnection(p, k) },
            onSave = { p, k -> viewModel.saveProfile(p, k); editingProfile = null },
            onDismiss = { viewModel.clearStatus(); editingProfile = null }
        )
    }

    if (showDiagnostics) {
        AiDiagnosticsDialog(
            diagnostics = diagnostics,
            onDismiss = { showDiagnostics = false }
        )
    }
}
