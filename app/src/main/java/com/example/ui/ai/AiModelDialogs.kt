package com.example.ui.ai

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.core.model.AiDiagnosticsState
import com.example.core.model.AiProviderProfile
import com.example.core.model.AiProviderType
import com.example.ui.theme.StudioError
import com.example.ui.theme.StudioSuccess
import java.util.UUID

@Composable
fun ApiKeyGateDialog(
    activeProfile: AiProviderProfile?,
    onSaveQuickKey: (AiProviderProfile, String) -> Unit,
    onOpenAddModel: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var selectedProvider by remember(activeProfile) {
        mutableStateOf(activeProfile?.providerType ?: AiProviderType.GEMINI)
    }
    var apiKey by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Key, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text("Add an API Key to Use AI") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Your API key is encrypted in Android Keystore on this device and never logged or shared.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AiProviderType.entries.forEach { t ->
                        FilterChip(
                            selected = selectedProvider == t,
                            onClick = { selectedProvider = t },
                            label = { Text(t.label) }
                        )
                    }
                }
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("${selectedProvider.label} API Key") },
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        Row {
                            IconButton(onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                                if (!clip.isNullOrBlank()) apiKey = clip.trim()
                            }) { Icon(Icons.Default.ContentPaste, contentDescription = "Paste API key") }
                            IconButton(onClick = { showKey = !showKey }) {
                                Icon(if (showKey) Icons.Default.VisibilityOff else Icons.Default.Visibility, contentDescription = "Toggle key visibility")
                            }
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("api_key_gate_input")
                )
                TextButton(onClick = onOpenAddModel) {
                    Icon(Icons.Default.Add, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.size(4.dp))
                    Text("Or configure full custom model & base URL")
                }
            }
        },
        confirmButton = {
            Button(
                enabled = apiKey.isNotBlank() || selectedProvider == AiProviderType.CUSTOM,
                onClick = {
                    val target = if (activeProfile != null && activeProfile.providerType == selectedProvider) {
                        activeProfile
                    } else {
                        AiProviderProfile(
                            id = "prof_${UUID.randomUUID().toString().take(6)}",
                            name = "${selectedProvider.label} (${selectedProvider.defaultModel})",
                            providerType = selectedProvider,
                            baseUrl = selectedProvider.defaultBaseUrl,
                            modelId = selectedProvider.defaultModel,
                            isDefault = true
                        )
                    }
                    onSaveQuickKey(target, apiKey)
                }
            ) {
                Text("Save & Continue")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelManagerSheet(
    profiles: List<AiProviderProfile>,
    activeProfileId: String?,
    keyReadyMap: Map<String, Boolean>,
    onSelect: (AiProviderProfile) -> Unit,
    onAddNew: () -> Unit,
    onEdit: (AiProviderProfile) -> Unit,
    onDuplicate: (AiProviderProfile) -> Unit,
    onSetDefault: (String) -> Unit,
    onReorder: (String, Boolean) -> Unit,
    onDelete: (AiProviderProfile) -> Unit,
    onDismiss: () -> Unit
) {
    var confirmDelete by remember { mutableStateOf<AiProviderProfile?>(null) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("AI Models (${profiles.size})", style = MaterialTheme.typography.titleLarge)
                Button(onClick = onAddNew, modifier = Modifier.testTag("sheet_add_model_btn")) {
                    Icon(Icons.Default.Add, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(4.dp))
                    Text("Add model")
                }
            }

            LazyColumn(
                modifier = Modifier.heightIn(max = 380.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(profiles, key = { it.id }) { prof ->
                    val isActive = prof.id == activeProfileId
                    val hasKey = keyReadyMap[prof.id] == true
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = if (isActive) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                            else MaterialTheme.colorScheme.surfaceVariant
                        ),
                        modifier = Modifier.fillMaxWidth().clickable { onSelect(prof); onDismiss() }
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(prof.name, fontWeight = FontWeight.Bold)
                                        if (prof.isDefault) {
                                            Icon(Icons.Default.Star, "Default", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                                        }
                                        Icon(
                                            Icons.Default.CheckCircle,
                                            contentDescription = if (hasKey) "Key configured" else "Key missing",
                                            tint = if (hasKey) StudioSuccess else StudioError,
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                    Text(
                                        "${prof.providerType.label} • ${prof.modelId} • ${if (hasKey) "Ready" else "Missing key"}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(onClick = { onReorder(prof.id, true) }) {
                                    Icon(Icons.Default.ArrowUpward, "Move up")
                                }
                                IconButton(onClick = { onReorder(prof.id, false) }) {
                                    Icon(Icons.Default.ArrowDownward, "Move down")
                                }
                                IconButton(onClick = { onSetDefault(prof.id) }) {
                                    Icon(Icons.Default.Star, "Set default")
                                }
                                IconButton(onClick = { onDuplicate(prof) }) {
                                    Icon(Icons.Default.ContentCopy, "Duplicate model")
                                }
                                IconButton(onClick = { onEdit(prof) }) {
                                    Icon(Icons.Default.Edit, "Edit model")
                                }
                                if (profiles.size > 1) {
                                    IconButton(onClick = { confirmDelete = prof }) {
                                        Icon(Icons.Default.Delete, "Delete model", tint = StudioError)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    confirmDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete Model Profile?") },
            text = { Text("Remove '${target.name}' (${target.modelId}) and its stored API key?") },
            confirmButton = {
                Button(onClick = { onDelete(target); confirmDelete = null }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = null }) { Text("Cancel") }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelProfileEditorSheet(
    initial: AiProviderProfile,
    initialKey: String,
    allProfiles: List<AiProviderProfile>,
    testStatus: String?,
    fetchedModels: List<String>,
    isFetchingModels: Boolean,
    fetchError: String?,
    onFetchModels: (AiProviderProfile, String) -> Unit,
    onTest: (AiProviderProfile, String) -> Unit,
    onSave: (AiProviderProfile, String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var name by remember(initial.id) { mutableStateOf(initial.name) }
    var providerType by remember(initial.id) { mutableStateOf(initial.providerType) }
    var baseUrl by remember(initial.id) { mutableStateOf(initial.baseUrl) }
    var modelId by remember(initial.id) { mutableStateOf(initial.modelId) }
    var apiKey by remember(initial.id) { mutableStateOf(initialKey) }
    var showKey by remember { mutableStateOf(false) }
    var temperature by remember(initial.id) { mutableFloatStateOf(initial.temperature) }
    var maxTokensText by remember(initial.id) { mutableStateOf(initial.maxTokens.toString()) }
    var sysPrompt by remember(initial.id) { mutableStateOf(initial.systemPrompt) }
    var isDefault by remember(initial.id) { mutableStateOf(initial.isDefault) }
    var supportsStreaming by remember(initial.id) { mutableStateOf(initial.supportsStreaming) }
    var supportsTools by remember(initial.id) { mutableStateOf(initial.supportsTools) }
    var fallbackId by remember(initial.id) { mutableStateOf(initial.fallbackProfileId) }

    fun currentDraft(): AiProviderProfile = initial.copy(
        name = name.trim().ifBlank { "$modelId (${providerType.label})" },
        providerType = providerType,
        baseUrl = baseUrl.trim(),
        modelId = modelId.trim(),
        temperature = temperature,
        maxTokens = maxTokensText.toIntOrNull()?.coerceIn(64, 128000) ?: 4096,
        systemPrompt = sysPrompt.ifBlank { AiProviderProfile.DEFAULT_AI_SYSTEM_PROMPT },
        isDefault = isDefault,
        supportsStreaming = supportsStreaming,
        supportsTools = supportsTools,
        fallbackProfileId = fallbackId
    )

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Configure AI Model", style = MaterialTheme.typography.titleLarge)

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

            OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Display Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = baseUrl, onValueChange = { baseUrl = it }, label = { Text("Base URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = modelId,
                    onValueChange = { modelId = it },
                    label = { Text("Model ID") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    enabled = !isFetchingModels,
                    onClick = { onFetchModels(currentDraft(), apiKey) }
                ) {
                    if (isFetchingModels) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Default.Refresh, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.size(4.dp))
                    Text("Fetch")
                }
            }

            if (fetchError != null) {
                Text(fetchError, color = StudioError, style = MaterialTheme.typography.labelSmall)
            }
            if (fetchedModels.isNotEmpty()) {
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    fetchedModels.take(20).forEach { m ->
                        FilterChip(selected = modelId == m, onClick = { modelId = m }, label = { Text(m) })
                    }
                }
            }

            OutlinedTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                label = { Text("API Key (Encrypted)") },
                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    Row {
                        IconButton(onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                            if (!clip.isNullOrBlank()) apiKey = clip.trim()
                        }) { Icon(Icons.Default.ContentPaste, "Paste API key") }
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(if (showKey) Icons.Default.VisibilityOff else Icons.Default.Visibility, "Show/hide API key")
                        }
                    }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Temperature: ${String.format("%.2f", temperature)}", style = MaterialTheme.typography.labelMedium)
                    Slider(value = temperature, onValueChange = { temperature = it }, valueRange = 0f..1.5f)
                }
                OutlinedTextField(
                    value = maxTokensText,
                    onValueChange = { maxTokensText = it.filter { ch -> ch.isDigit() } },
                    label = { Text("Max Tokens") },
                    singleLine = true,
                    modifier = Modifier.weight(0.6f)
                )
            }

            OutlinedTextField(
                value = sysPrompt,
                onValueChange = { sysPrompt = it },
                label = { Text("System Prompt Override (optional)") },
                maxLines = 3,
                modifier = Modifier.fillMaxWidth()
            )

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Streaming (SSE)", style = MaterialTheme.typography.bodyMedium)
                Switch(checked = supportsStreaming, onCheckedChange = { supportsStreaming = it })
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Supports Tool Calling", style = MaterialTheme.typography.bodyMedium)
                Switch(checked = supportsTools, onCheckedChange = { supportsTools = it })
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Set as Default Model", style = MaterialTheme.typography.bodyMedium)
                Switch(checked = isDefault, onCheckedChange = { isDefault = it })
            }

            val others = allProfiles.filter { it.id != initial.id }
            if (others.isNotEmpty()) {
                Text("Auto-Fallback Model on Error", style = MaterialTheme.typography.labelMedium)
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = fallbackId == null, onClick = { fallbackId = null }, label = { Text("Auto / None") })
                    others.forEach { cand ->
                        FilterChip(selected = fallbackId == cand.id, onClick = { fallbackId = cand.id }, label = { Text(cand.name) })
                    }
                }
            }

            testStatus?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (it.startsWith("Failed")) StudioError else StudioSuccess
                )
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onDismiss) { Text("Cancel") }
                Spacer(Modifier.weight(1f))
                OutlinedButton(onClick = { onTest(currentDraft(), apiKey) }) { Text("Test Connection") }
                Button(onClick = { onSave(currentDraft(), apiKey) }) { Text("Save") }
            }
        }
    }
}

@Composable
fun AiDiagnosticsDialog(
    diagnostics: AiDiagnosticsState?,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("AI Connection Diagnostics") },
        text = {
            if (diagnostics == null) {
                Text("No AI requests have been sent yet in this session.")
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Provider: ${diagnostics.providerName}", fontWeight = FontWeight.SemiBold)
                    Text("Model: ${diagnostics.modelId}", style = MaterialTheme.typography.bodySmall)
                    Text("Endpoint: ${diagnostics.endpointUrl}", style = MaterialTheme.typography.bodySmall)
                    Text("HTTP Status: ${diagnostics.httpStatus ?: "N/A"} • Latency: ${diagnostics.latencyMs}ms", style = MaterialTheme.typography.bodySmall)
                    Text(
                        "Outcome: ${diagnostics.detail}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (diagnostics.success) StudioSuccess else StudioError
                    )
                    Text(
                        "Note: API keys are redacted and never appear in diagnostics.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}
