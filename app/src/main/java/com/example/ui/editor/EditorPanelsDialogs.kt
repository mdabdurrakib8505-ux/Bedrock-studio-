package com.example.ui.editor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.core.database.EditorBookmarkEntity
import com.example.core.model.ValidationIssue
import com.example.core.model.ValidationSeverity
import com.example.feature.editor.OutlineItem
import com.example.feature.editor.TodoItem
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.StudioError
import com.example.ui.theme.StudioWarning

@Composable
fun OutlineDialog(
    items: List<OutlineItem>,
    onJumpToLine: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Symbol & JSON Outline (${items.size})") },
        text = {
            if (items.isEmpty()) {
                Text("No outline symbols detected in current file.")
            } else {
                LazyColumn(modifier = Modifier.heightIn(max = 300.dp)) {
                    items(items) { item ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onJumpToLine(item.line); onDismiss() }
                                .padding(start = (item.depth * 12).dp, top = 6.dp, bottom = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(item.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text("L${item.line}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
fun BookmarksAndTodosDialog(
    bookmarks: List<EditorBookmarkEntity>,
    todos: List<TodoItem>,
    onScanTodos: () -> Unit,
    onJumpTo: (relativePath: String, line: Int) -> Unit,
    onDeleteBookmark: (Int, String) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Bookmarks & TODOs") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Bookmarks (${bookmarks.size})", fontWeight = FontWeight.SemiBold)
                LazyColumn(modifier = Modifier.heightIn(max = 130.dp)) {
                    items(bookmarks, key = { it.id }) { bm ->
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { onJumpTo(bm.relativePath, bm.line); onDismiss() }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("${bm.relativePath.substringAfterLast('/')}:${bm.line}", fontWeight = FontWeight.Medium, style = MaterialTheme.typography.labelMedium)
                                Text(bm.label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(onClick = { onDeleteBookmark(bm.line, bm.relativePath) }) {
                                Icon(Icons.Default.Delete, contentDescription = "Remove bookmark", modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("TODO / FIXME (${todos.size})", fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = onScanTodos) { Text("Rescan") }
                }
                LazyColumn(modifier = Modifier.heightIn(max = 160.dp)) {
                    items(todos) { td ->
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { onJumpTo(td.filePath, td.line); onDismiss() }.padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(td.tag, color = StudioWarning, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall)
                            Text("${td.filePath.substringAfterLast('/')}:${td.line} ${td.text}", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
fun ProjectProblemsDialog(
    problems: List<ValidationIssue>,
    onRefresh: () -> Unit,
    onJumpTo: (String, Int) -> Unit,
    onFixWithAi: (ValidationIssue) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Project Problems (${problems.size})") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onRefresh) { Text("Run Full Audit") }
                    if (problems.isNotEmpty()) {
                        OutlinedButton(onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val text = problems.joinToString("\n") { "[${it.severity}] ${it.filePath}:${it.line} - ${it.message}" }
                            cm.setPrimaryClip(ClipData.newPlainText("Project Problems", text))
                        }) {
                            Icon(Icons.Default.ContentCopy, null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.size(4.dp))
                            Text("Copy details")
                        }
                    }
                }
                if (problems.isEmpty()) {
                    Text("No problems detected across manifests, entity IDs, textures, or translations.")
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 300.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(problems, key = { it.id }) { issue ->
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        "[${issue.severity}] ${issue.filePath}:${issue.line}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (issue.severity == ValidationSeverity.ERROR) StudioError else StudioWarning,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(issue.message, style = MaterialTheme.typography.bodySmall)
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        TextButton(onClick = { onJumpTo(issue.filePath, issue.line); onDismiss() }) { Text("Jump") }
                                        TextButton(onClick = { onFixWithAi(issue); onDismiss() }) {
                                            Icon(Icons.Default.AutoFixHigh, null, modifier = Modifier.size(14.dp))
                                            Spacer(Modifier.size(4.dp))
                                            Text("Fix with AI")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
fun BlockEditAndRenameDialog(
    initialLine: Int,
    onApplyBlock: (startLine: Int, endLine: Int, prefix: String, suffix: String, find: String, replace: String) -> Unit,
    onRenameIdentifier: (oldName: String, newName: String) -> Unit,
    onDismiss: () -> Unit
) {
    var startText by remember { mutableStateOf(initialLine.toString()) }
    var endText by remember { mutableStateOf((initialLine + 4).toString()) }
    var prefix by remember { mutableStateOf("") }
    var suffix by remember { mutableStateOf("") }
    var find by remember { mutableStateOf("") }
    var replace by remember { mutableStateOf("") }
    var oldId by remember { mutableStateOf("") }
    var newId by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Multi-Line Block Edit & Local Rename") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()).imePadding(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(value = startText, onValueChange = { startText = it.filter(Char::isDigit) }, label = { Text("Start Line") }, modifier = Modifier.weight(1f), singleLine = true)
                    OutlinedTextField(value = endText, onValueChange = { endText = it.filter(Char::isDigit) }, label = { Text("End Line") }, modifier = Modifier.weight(1f), singleLine = true)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(value = prefix, onValueChange = { prefix = it }, label = { Text("Line Prefix") }, modifier = Modifier.weight(1f), singleLine = true)
                    OutlinedTextField(value = suffix, onValueChange = { suffix = it }, label = { Text("Line Suffix") }, modifier = Modifier.weight(1f), singleLine = true)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(value = find, onValueChange = { find = it }, label = { Text("Block Find") }, modifier = Modifier.weight(1f), singleLine = true)
                    OutlinedTextField(value = replace, onValueChange = { replace = it }, label = { Text("Replace") }, modifier = Modifier.weight(1f), singleLine = true)
                }
                Button(
                    onClick = {
                        onApplyBlock(startText.toIntOrNull() ?: 1, endText.toIntOrNull() ?: 1, prefix, suffix, find, replace)
                        onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Apply Block Multi-Line Transform") }

                Text("Local Identifier Rename (Active File)", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(value = oldId, onValueChange = { oldId = it }, label = { Text("Old symbol") }, modifier = Modifier.weight(1f), singleLine = true)
                    OutlinedTextField(value = newId, onValueChange = { newId = it }, label = { Text("New symbol") }, modifier = Modifier.weight(1f), singleLine = true)
                }
                Button(
                    enabled = oldId.isNotBlank() && newId.isNotBlank(),
                    onClick = { onRenameIdentifier(oldId, newId); onDismiss() },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Rename All Whole-Word Matches") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
fun TaskRunnerDialog(
    logs: List<String>,
    onRunCommand: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var cmdInput by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Whitelisted Task Runner & Script Logs") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()).imePadding(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("validate", "format", "package", "git status", "logs", "help", "clear").forEach { c ->
                        AssistChip(onClick = { onRunCommand(c) }, label = { Text(c, style = MaterialTheme.typography.labelSmall) })
                    }
                }
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                    LazyColumn(modifier = Modifier.heightIn(min = 140.dp, max = 230.dp).padding(8.dp)) {
                        items(logs) { line ->
                            Text(line, fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = cmdInput,
                        onValueChange = { cmdInput = it },
                        placeholder = { Text("validate, logs, package, git status...") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = {
                        if (cmdInput.isNotBlank()) {
                            onRunCommand(cmdInput)
                            cmdInput = ""
                        }
                    }) { Icon(Icons.Default.PlayArrow, contentDescription = "Run task") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
fun PerformanceHudBanner(tab: EditorTab) {
    val rt = Runtime.getRuntime()
    val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
    val maxMb = rt.maxMemory() / (1024 * 1024)
    Surface(
        color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.88f),
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp)
    ) {
        Text(
            "HUD • Heap: ${usedMb}MB/${maxMb}MB • Lines: ${tab.lineCount} • Size: ${tab.fileSizeBytes / 1024}KB • Paged=${tab.effectiveLargeFileMode}",
            color = MaterialTheme.colorScheme.inverseOnSurface,
            fontFamily = JetBrainsMonoFontFamily,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}
