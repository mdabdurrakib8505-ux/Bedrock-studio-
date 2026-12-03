package com.example.ui.editor

import androidx.compose.foundation.background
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
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.model.DiffType
import com.example.core.model.FileNode
import com.example.core.model.MinecraftTargetVersion
import com.example.core.model.SnapshotRecord
import com.example.feature.editor.LazyJsonTreeHelper
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.StudioError
import com.example.ui.theme.StudioSuccess

@Composable
fun JsonToolsDialog(
    rawJson: String,
    jsonPathResult: String?,
    onEvaluateJsonPath: (String) -> Unit,
    onSortKeys: () -> Unit,
    onMinify: () -> Unit,
    onConvertFormatVersion: (MinecraftTargetVersion) -> Unit,
    onDismiss: () -> Unit
) {
    var pathQuery by remember { mutableStateOf("$.format_version") }
    var treeSearch by remember { mutableStateOf("") }
    var expandedPaths by remember { mutableStateOf(setOf("$")) }

    val rootRes = remember(rawJson) { LazyJsonTreeHelper.parseRoot(rawJson) }
    val treeRows = remember(rootRes, expandedPaths, treeSearch) {
        rootRes.getOrNull()?.let { LazyJsonTreeHelper.flattenVisible(it, expandedPaths, treeSearch) } ?: emptyList()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("JSON Tools & Lazy Tree") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = onSortKeys) { Text("Sort Keys A-Z") }
                    OutlinedButton(onClick = onMinify) { Text("Minify JSON") }
                }
                Text("Convert Project Format Version", style = MaterialTheme.typography.labelMedium)
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MinecraftTargetVersion.entries.forEach { ver ->
                        AssistChip(onClick = { onConvertFormatVersion(ver) }, label = { Text(ver.displayName) })
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = pathQuery,
                        onValueChange = { pathQuery = it },
                        label = { Text("JSONPath query") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(onClick = { onEvaluateJsonPath(pathQuery) }) { Text("Eval") }
                }
                jsonPathResult?.let { out ->
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            out,
                            fontFamily = JetBrainsMonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(8.dp).heightIn(max = 90.dp).verticalScroll(rememberScrollState())
                        )
                    }
                }

                OutlinedTextField(
                    value = treeSearch,
                    onValueChange = { treeSearch = it },
                    label = { Text("Filter JSON tree...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (rootRes.isFailure) {
                    Text("JSON parse error: ${rootRes.exceptionOrNull()?.message}", color = StudioError, style = MaterialTheme.typography.bodySmall)
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 200.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        items(treeRows, key = { it.path }) { row ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = row.isContainer) {
                                        expandedPaths = if (row.path in expandedPaths) expandedPaths - row.path else expandedPaths + row.path
                                    }
                                    .padding(start = (row.depth * 12).dp, top = 3.dp, bottom = 3.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (row.isContainer) {
                                    Icon(
                                        if (row.path in expandedPaths) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                Text(
                                    "${row.keyLabel}: ",
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.labelSmall
                                )
                                Text(
                                    row.valuePreview,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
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
fun CompareChooserAndDiffDialog(
    activeFilePath: String?,
    projectFiles: List<FileNode>,
    snapshots: List<SnapshotRecord>,
    compareDiff: CompareDiffState?,
    onCompareFile: (String) -> Unit,
    onCompareSnapshot: (String) -> Unit,
    onCompareGitHead: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Compare ${activeFilePath?.substringAfterLast('/') ?: "File"}") },
        text = {
            if (compareDiff == null) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onCompareGitHead, modifier = Modifier.fillMaxWidth()) {
                        Text("Compare with Linked Git HEAD")
                    }
                    if (snapshots.isNotEmpty()) {
                        Text("Or compare against a Snapshot:", style = MaterialTheme.typography.labelMedium)
                        LazyColumn(modifier = Modifier.heightIn(max = 120.dp)) {
                            items(snapshots.take(10), key = { it.id }) { snap ->
                                Text(
                                    "• ${snap.label} (${snap.fileCount} files)",
                                    modifier = Modifier.fillMaxWidth().clickable { onCompareSnapshot(snap.id) }.padding(vertical = 6.dp),
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                    Text("Or compare with another file in project:", style = MaterialTheme.typography.labelMedium)
                    LazyColumn(modifier = Modifier.heightIn(max = 150.dp)) {
                        items(projectFiles.filter { !it.isDirectory && it.relativePath != activeFilePath }.take(30), key = { it.relativePath }) { f ->
                            Text(
                                f.relativePath,
                                modifier = Modifier.fillMaxWidth().clickable { onCompareFile(f.relativePath) }.padding(vertical = 6.dp),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${compareDiff.leftLabel}  ↔  ${compareDiff.rightLabel}", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                    LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                        items(compareDiff.lines.take(500)) { dl ->
                            val bg = when (dl.type) {
                                DiffType.ADDED -> StudioSuccess.copy(alpha = 0.14f)
                                DiffType.REMOVED -> StudioError.copy(alpha = 0.14f)
                                DiffType.UNCHANGED -> Color.Transparent
                            }
                            val sign = when (dl.type) {
                                DiffType.ADDED -> "+"
                                DiffType.REMOVED -> "-"
                                DiffType.UNCHANGED -> " "
                            }
                            Text(
                                "$sign ${dl.text}",
                                fontFamily = JetBrainsMonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.fillMaxWidth().background(bg).padding(horizontal = 4.dp, vertical = 1.dp)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}
