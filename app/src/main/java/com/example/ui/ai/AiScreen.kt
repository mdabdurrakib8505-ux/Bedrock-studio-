package com.example.ui.ai

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.model.AiMode
import com.example.core.model.AiProviderProfile
import com.example.core.model.AiProviderType
import com.example.data.history.DiffEngine
import com.example.ui.theme.StudioSuccess
import java.util.UUID

@Composable
fun AiScreen(
    viewModel: AiViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val settings by viewModel.settingsFlow.collectAsStateWithLifecycle()
    val usage by viewModel.usageFlow.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var promptText by remember { mutableStateOf("") }
    var editingProfile by remember { mutableStateOf<AiProviderProfile?>(null) }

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

    Column(modifier = Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Header: Profile + Mode + Usage
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column {
                Text("AI Studio Agent", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "${usage.first} tokens • ~$${String.format("%.4f", usage.second)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row {
                if (state.canRollbackAi) {
                    IconButton(onClick = { viewModel.rollbackLastAiChanges() }) {
                        Icon(Icons.Default.Restore, contentDescription = "Rollback last AI changes")
                    }
                }
                IconButton(onClick = { viewModel.clearChatHistory() }) {
                    Icon(Icons.Default.DeleteSweep, contentDescription = "Clear project chat history")
                }
                IconButton(onClick = {
                    editingProfile = state.activeProfile ?: AiProviderProfile(
                        id = "prof_${UUID.randomUUID().toString().take(6)}",
                        name = "Custom Provider",
                        providerType = AiProviderType.OPENAI,
                        baseUrl = AiProviderType.OPENAI.defaultBaseUrl,
                        modelId = AiProviderType.OPENAI.defaultModel
                    )
                }, modifier = Modifier.testTag("ai_provider_settings_btn")) {
                    Icon(Icons.Default.Settings, contentDescription = "Configure AI providers")
                }
            }
        }

        // Profiles + Mode selector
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
            state.profiles.forEach { prof ->
                FilterChip(
                    selected = state.activeProfile?.id == prof.id,
                    onClick = { viewModel.selectProfile(prof) },
                    label = { Text(prof.name) }
                )
            }
            AssistChip(
                onClick = {
                    editingProfile = AiProviderProfile(
                        id = "prof_${UUID.randomUUID().toString().take(6)}",
                        name = "New Provider",
                        providerType = AiProviderType.OPENROUTER,
                        baseUrl = AiProviderType.OPENROUTER.defaultBaseUrl,
                        modelId = AiProviderType.OPENROUTER.defaultModel
                    )
                },
                label = { Text("+ Profile") },
                leadingIcon = { Icon(Icons.Default.Add, null, modifier = Modifier.size(16.dp)) }
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Trust this session (auto-approve writes)", style = MaterialTheme.typography.bodySmall)
            Switch(checked = state.trustSession, onCheckedChange = { viewModel.toggleTrustSession() })
        }

        // Pending Diff Approval Card
        state.pendingAction?.let { action ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Approve AI File Change: ${action.path}", fontWeight = FontWeight.Bold)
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
                        Text(
                            when (msg.role) {
                                "user" -> "You"
                                "tool" -> "Tool Result"
                                else -> msg.modelUsed ?: "Assistant"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(msg.content, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            if (state.isStreaming && state.streamingText.isNotEmpty()) {
                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Text(state.streamingText, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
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

    editingProfile?.let { prof ->
        ProviderProfileDialog(
            initial = prof,
            initialKey = viewModel.getProfileApiKey(prof.id),
            testStatus = state.testConnectionStatus,
            onTest = { p, k -> viewModel.testConnection(p, k) },
            onSave = { p, k -> viewModel.saveProfile(p, k); editingProfile = null },
            onDelete = { viewModel.deleteProfile(prof.id); editingProfile = null },
            onDismiss = { viewModel.clearStatus(); editingProfile = null }
        )
    }
}

@Composable
private fun ProviderProfileDialog(
    initial: AiProviderProfile,
    initialKey: String,
    testStatus: String?,
    onTest: (AiProviderProfile, String) -> Unit,
    onSave: (AiProviderProfile, String) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf(initial.name) }
    var providerType by remember { mutableStateOf(initial.providerType) }
    var baseUrl by remember { mutableStateOf(initial.baseUrl) }
    var modelId by remember { mutableStateOf(initial.modelId) }
    var apiKey by remember { mutableStateOf(initialKey) }
    var sysPrompt by remember { mutableStateOf(initial.systemPrompt) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("AI Provider Profile") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AiProviderType.entries.forEach { t ->
                        FilterChip(
                            selected = providerType == t,
                            onClick = {
                                providerType = t
                                baseUrl = t.defaultBaseUrl
                                modelId = t.defaultModel
                            },
                            label = { Text(t.label) }
                        )
                    }
                }
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Profile Name") }, singleLine = true)
                OutlinedTextField(value = baseUrl, onValueChange = { baseUrl = it }, label = { Text("Base URL") }, singleLine = true)
                OutlinedTextField(value = modelId, onValueChange = { modelId = it }, label = { Text("Model ID") }, singleLine = true)
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("API Key (Encrypted)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true
                )
                OutlinedTextField(value = sysPrompt, onValueChange = { sysPrompt = it }, label = { Text("System Prompt") }, maxLines = 3)
                if (testStatus != null) {
                    Text(testStatus, style = MaterialTheme.typography.bodySmall, color = StudioSuccess)
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val built = initial.copy(
                    name = name,
                    providerType = providerType,
                    baseUrl = baseUrl,
                    modelId = modelId,
                    systemPrompt = sysPrompt,
                    isDefault = true
                )
                OutlinedButton(onClick = { onTest(built, apiKey) }) { Text("Test") }
                Button(onClick = { onSave(built, apiKey) }) { Text("Save") }
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onDelete) { Text("Delete") }
                TextButton(onClick = onDismiss) { Text("Close") }
            }
        }
    )
}
