package com.example.ui.editor

import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.core.model.AiMessage
import com.example.core.model.AiProviderProfile
import com.example.core.model.DiffType
import com.example.feature.editor.PendingEditorDiff
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.StudioError
import com.example.ui.theme.StudioSuccess

private val selectionQuickActions = listOf(
    "Explain" to "Explain what this code/JSON does concisely.",
    "Fix" to "Fix bugs, invalid Bedrock schema fields, or syntax issues.",
    "Refactor" to "Refactor for clean Minecraft Bedrock add-on structure and readability.",
    "Optimize" to "Optimize performance and reduce tick/memory overhead.",
    "Add Comments" to "Add concise helpful comments explaining each section.",
    "Convert format_version" to "Upgrade format_version and components to Minecraft Bedrock 1.21.60.",
    "Generate from Selection" to "Expand or generate full valid Bedrock configuration based on this.",
    "Write Tests" to "Write unit tests or Script API verification helpers for this file."
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorAiSheet(
    filePath: String?,
    selectionText: String,
    profiles: List<AiProviderProfile>,
    activeProfile: AiProviderProfile?,
    keyReadyMap: Map<String, Boolean>,
    messages: List<AiMessage>,
    isBusy: Boolean,
    errorMessage: String?,
    pendingDiff: PendingEditorDiff?,
    onSelectProfile: (AiProviderProfile) -> Unit,
    onOpenModelManager: () -> Unit,
    onAddModel: () -> Unit,
    onRunPrompt: (prompt: String, scope: EditorAiScope, selection: String) -> Unit,
    onToggleHunk: (Int) -> Unit,
    onApplyDiff: (acceptAll: Boolean) -> Unit,
    onDismissDiff: () -> Unit,
    onDismiss: () -> Unit
) {
    var scope by remember { mutableStateOf(if (selectionText.isNotBlank()) EditorAiScope.SELECTION else EditorAiScope.FILE) }
    var prompt by remember { mutableStateOf("") }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Default.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary)
                    Column {
                        Text("Code Editor AI", style = MaterialTheme.typography.titleMedium)
                        Text(
                            filePath ?: "No open file",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedButton(onClick = onOpenModelManager) {
                        Text(activeProfile?.name?.take(14) ?: "Models")
                    }
                    TextButton(onClick = onAddModel) {
                        Icon(Icons.Default.Add, null, modifier = Modifier.size(16.dp))
                        Text("Add")
                    }
                }
            }

            // Model quick-switch chips
            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                profiles.forEach { p ->
                    val ready = keyReadyMap[p.id] == true
                    FilterChip(
                        selected = p.id == activeProfile?.id,
                        onClick = { onSelectProfile(p) },
                        label = { Text(if (ready) p.name else "${p.name} (No Key)") }
                    )
                }
            }

            // Context scope chips
            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                EditorAiScope.entries.forEach { sc ->
                    FilterChip(
                        selected = scope == sc,
                        onClick = { scope = sc },
                        label = { Text(sc.label) }
                    )
                }
            }

            // Quick Selection / File Actions
            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                selectionQuickActions.forEach { (label, instr) ->
                    AssistChip(
                        onClick = { onRunPrompt(instr, scope, selectionText) },
                        label = { Text(label, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }

            if (isBusy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())

            if (!errorMessage.isNullOrBlank()) {
                Surface(color = StudioError.copy(alpha = 0.16f), shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(errorMessage, color = StudioError, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(10.dp))
                }
            }

            // Inline Hunk Diff Preview Card
            if (pendingDiff != null) {
                InlineDiffPreviewCard(
                    diff = pendingDiff,
                    onToggleHunk = onToggleHunk,
                    onAcceptSelected = { onApplyDiff(false) },
                    onAcceptAll = { onApplyDiff(true) },
                    onReject = onDismissDiff
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 260.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (messages.isEmpty()) {
                        item {
                            Text(
                                "Ask AI about this file or tap an action chip above. Edits appear as an inline diff preview before touching your code.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        items(messages.takeLast(12), key = { it.id }) { m ->
                            val isUser = m.role == "user"
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = if (isUser) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                    else MaterialTheme.colorScheme.surfaceVariant
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text(
                                        if (isUser) "You" else (m.modelUsed ?: "AI"),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(m.content, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = prompt,
                    onValueChange = { prompt = it },
                    placeholder = { Text("Ask AI about ${filePath?.substringAfterLast('/') ?: "file"}...") },
                    modifier = Modifier.weight(1f).testTag("editor_ai_prompt_input"),
                    maxLines = 3
                )
                IconButton(
                    enabled = prompt.isNotBlank() && !isBusy,
                    onClick = {
                        val q = prompt.trim()
                        prompt = ""
                        onRunPrompt(q, scope, selectionText)
                    },
                    modifier = Modifier.testTag("editor_ai_send_btn")
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send prompt to Editor AI")
                }
            }
        }
    }
}

@Composable
private fun InlineDiffPreviewCard(
    diff: PendingEditorDiff,
    onToggleHunk: (Int) -> Unit,
    onAcceptSelected: () -> Unit,
    onAcceptAll: () -> Unit,
    onReject: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Inline Diff Preview • ${diff.hunks.size} hunk(s)", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
            LazyColumn(modifier = Modifier.heightIn(max = 220.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(diff.hunks, key = { it.id }) { hunk ->
                    val checked = hunk.id in diff.selectedHunkIds
                    Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = checked, onCheckedChange = { onToggleHunk(hunk.id) })
                                Text(hunk.header, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            }
                            hunk.lines.forEach { dl ->
                                val bg = when (dl.type) {
                                    DiffType.ADDED -> StudioSuccess.copy(alpha = 0.14f)
                                    DiffType.REMOVED -> StudioError.copy(alpha = 0.14f)
                                    DiffType.UNCHANGED -> Color.Transparent
                                }
                                val prefix = when (dl.type) {
                                    DiffType.ADDED -> "+ "
                                    DiffType.REMOVED -> "- "
                                    DiffType.UNCHANGED -> "  "
                                }
                                Text(
                                    prefix + dl.text,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.fillMaxWidth().background(bg).padding(horizontal = 4.dp)
                                )
                            }
                        }
                    }
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = onReject) {
                    Icon(Icons.Default.Close, null, modifier = Modifier.size(16.dp))
                    Text("Reject")
                }
                Spacer(Modifier.weight(1f))
                OutlinedButton(enabled = diff.selectedHunkIds.isNotEmpty(), onClick = onAcceptSelected) {
                    Text("Apply Selected (${diff.selectedHunkIds.size})")
                }
                Button(onClick = onAcceptAll) {
                    Icon(Icons.Default.Check, null, modifier = Modifier.size(16.dp))
                    Text("Accept All")
                }
            }
        }
    }
}
