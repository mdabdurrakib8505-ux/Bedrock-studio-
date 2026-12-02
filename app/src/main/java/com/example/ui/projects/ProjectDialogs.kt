package com.example.ui.projects

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.core.model.ConflictResolution
import com.example.core.model.DiffType
import com.example.core.model.ExportFormat
import com.example.core.model.FileDiffSummary
import com.example.core.model.ImportConflict
import com.example.core.model.ImportReport
import com.example.core.model.MinecraftTargetVersion
import com.example.core.model.ProjectTemplate
import com.example.core.model.SnapshotRecord
import com.example.core.model.ValidationIssue
import com.example.core.model.ValidationSeverity
import com.example.ui.theme.StudioError
import com.example.ui.theme.StudioSuccess
import com.example.ui.theme.StudioWarning
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CreateProjectDialog(
    onDismiss: () -> Unit,
    onCreate: (String, String, ProjectTemplate, MinecraftTargetVersion) -> Unit
) {
    var name by remember { mutableStateOf("My Addon") }
    var desc by remember { mutableStateOf("Custom Minecraft Bedrock Add-on") }
    var template by remember { mutableStateOf(ProjectTemplate.CUSTOM_ENTITY) }
    var mcVersion by remember { mutableStateOf(MinecraftTargetVersion.MC_1_21_0) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New Add-on Project") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Project Name") },
                    modifier = Modifier.fillMaxWidth().testTag("new_project_name_input"),
                    singleLine = true
                )
                OutlinedTextField(
                    value = desc,
                    onValueChange = { desc = it },
                    label = { Text("Description") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                Text("Template", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ProjectTemplate.entries.forEach { t ->
                        FilterChip(
                            selected = template == t,
                            onClick = { template = t },
                            label = { Text(t.label) }
                        )
                    }
                }
                Text(template.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Target Minecraft Version", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MinecraftTargetVersion.entries.forEach { v ->
                        FilterChip(selected = mcVersion == v, onClick = { mcVersion = v }, label = { Text(v.displayName) })
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onCreate(name, desc, template, mcVersion) },
                modifier = Modifier.testTag("confirm_create_project_button")
            ) { Text("Create") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
fun ImportConflictDialog(
    conflicts: List<ImportConflict>,
    onResolve: (ConflictResolution) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Import File Conflicts (${conflicts.size})") },
        text = {
            LazyColumn(modifier = Modifier.height(180.dp)) {
                items(conflicts) { c ->
                    Text("• ${c.relativePath}", style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = { onResolve(ConflictResolution.SKIP) }) { Text("Skip") }
                TextButton(onClick = { onResolve(ConflictResolution.KEEP_BOTH) }) { Text("Keep Both") }
                Button(onClick = { onResolve(ConflictResolution.OVERWRITE) }) { Text("Overwrite") }
            }
        }
    )
}

@Composable
fun ImportReportDialog(report: ImportReport, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Import Report: ${report.projectName}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Detected Behavior Pack: ${if (report.detectedBp) "Yes" else "No"}")
                Text("Detected Resource Pack: ${if (report.detectedRp) "Yes" else "No"}")
                Text("Imported files: ${report.importedFilesCount}, Skipped: ${report.skippedFilesCount}")
                if (report.warnings.isNotEmpty()) {
                    HorizontalDivider()
                    Text("Diagnostics (${report.warnings.size}):", fontWeight = FontWeight.SemiBold)
                    LazyColumn(modifier = Modifier.height(150.dp)) {
                        items(report.warnings) { w ->
                            Text("• $w", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = { Button(onClick = onDismiss) { Text("Done") } }
    )
}

@Composable
fun ExportAddonDialog(
    onDismiss: () -> Unit,
    onExportShare: (ExportFormat, Boolean) -> Unit,
    onExportSaf: (ExportFormat, Boolean) -> Unit
) {
    var format by remember { mutableStateOf(ExportFormat.MCADDON) }
    var bumpVersion by remember { mutableStateOf(true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Export Add-on Package") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ExportFormat.entries.forEach { f ->
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { format = f }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        androidx.compose.material3.RadioButton(selected = format == f, onClick = { format = f })
                        Text(f.label)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = bumpVersion, onCheckedChange = { bumpVersion = it })
                    Text("Auto-bump patch version in manifest.json")
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onExportShare(format, bumpVersion) }) { Text("Share") }
                Button(onClick = { onExportSaf(format, bumpVersion) }) { Text("Save File") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ValidationAndConverterDialog(
    issues: List<ValidationIssue>,
    currentMcVersion: MinecraftTargetVersion,
    onConvertVersion: (MinecraftTargetVersion) -> Unit,
    onAskAiFix: (ValidationIssue) -> Unit,
    onJumpToFile: (String, Int) -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxSize().padding(14.dp),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Project Validator & Version Converter", style = MaterialTheme.typography.titleLarge)
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Close") }
                }

                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Upgrade / Migrate Pack Version (Current: ${currentMcVersion.displayName})", style = MaterialTheme.typography.titleSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            MinecraftTargetVersion.entries.forEach { v ->
                                FilterChip(
                                    selected = currentMcVersion == v,
                                    onClick = { onConvertVersion(v) },
                                    label = { Text("Convert to ${v.displayName}") }
                                )
                            }
                        }
                    }
                }

                if (issues.isEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.CheckCircle, null, tint = StudioSuccess)
                        Text("All manifests, JSON files, UUIDs, and references passed!", color = StudioSuccess)
                    }
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(issues, key = { it.id }) { issue ->
                            val tint = when (issue.severity) {
                                ValidationSeverity.ERROR -> StudioError
                                ValidationSeverity.WARNING -> StudioWarning
                                ValidationSeverity.INFO -> MaterialTheme.colorScheme.secondary
                            }
                            Card(modifier = Modifier.fillMaxWidth().clickable { onJumpToFile(issue.filePath, issue.line); onDismiss() }) {
                                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Icon(
                                            if (issue.severity == ValidationSeverity.ERROR) Icons.Default.Error else Icons.Default.Warning,
                                            null, tint = tint, modifier = Modifier.size(18.dp)
                                        )
                                        Text("${issue.filePath}:${issue.line}", style = MaterialTheme.typography.labelLarge, color = tint)
                                    }
                                    Text(issue.message, style = MaterialTheme.typography.bodyMedium)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TextButton(onClick = { onJumpToFile(issue.filePath, issue.line); onDismiss() }) { Text("Open Line") }
                                        OutlinedButton(onClick = { onAskAiFix(issue); onDismiss() }) {
                                            Icon(Icons.Default.AutoFixHigh, null, modifier = Modifier.size(16.dp))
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
        }
    }
}

@Composable
fun VersionHistoryDialog(
    snapshots: List<SnapshotRecord>,
    activeDiff: Pair<SnapshotRecord, List<FileDiffSummary>>?,
    onCreateCheckpoint: (String) -> Unit,
    onInspectDiff: (SnapshotRecord) -> Unit,
    onCloseDiff: () -> Unit,
    onRestoreWhole: (SnapshotRecord) -> Unit,
    onRestoreFile: (SnapshotRecord, String) -> Unit,
    onDismiss: () -> Unit
) {
    var label by remember { mutableStateOf("") }
    var sideBySide by remember { mutableStateOf(false) }
    val fmt = remember { SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxSize().padding(12.dp),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.History, null)
                        Text(if (activeDiff == null) "Version History & Snapshots" else "Diff vs ${activeDiff.first.label}", style = MaterialTheme.typography.titleLarge)
                    }
                    IconButton(onClick = { if (activeDiff != null) onCloseDiff() else onDismiss() }) {
                        Icon(Icons.Default.Close, "Close")
                    }
                }

                if (activeDiff == null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = label,
                            onValueChange = { label = it },
                            label = { Text("Checkpoint Label") },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                        Button(onClick = { onCreateCheckpoint(label.ifBlank { "Checkpoint" }); label = "" }) {
                            Text("Save")
                        }
                    }

                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(snapshots, key = { it.id }) { snap ->
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(snap.label, fontWeight = FontWeight.SemiBold)
                                        Text("${fmt.format(Date(snap.createdAt))} • ${snap.summary}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        OutlinedButton(onClick = { onInspectDiff(snap) }) { Text("Diff") }
                                        IconButton(onClick = { onRestoreWhole(snap) }) {
                                            Icon(Icons.Default.Restore, "Restore entire snapshot")
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    val (snap, diffs) = activeDiff
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = !sideBySide, onClick = { sideBySide = false }, label = { Text("Unified") })
                        FilterChip(selected = sideBySide, onClick = { sideBySide = true }, label = { Text("Side-by-Side") })
                        Button(onClick = { onRestoreWhole(snap) }) { Text("Restore All") }
                    }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(diffs, key = { it.relativePath }) { fileDiff ->
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Text("[${fileDiff.status}] ${fileDiff.relativePath}", style = MaterialTheme.typography.labelLarge)
                                        TextButton(onClick = { onRestoreFile(snap, fileDiff.relativePath) }) { Text("Restore File") }
                                    }
                                    fileDiff.lines.filter { it.type != DiffType.UNCHANGED }.take(40).forEach { dl ->
                                        val bg = when (dl.type) {
                                            DiffType.ADDED -> Color(0x332EE59D)
                                            DiffType.REMOVED -> Color(0x33FF5C77)
                                            DiffType.UNCHANGED -> Color.Transparent
                                        }
                                        if (sideBySide) {
                                            Row(modifier = Modifier.fillMaxWidth().background(bg).padding(2.dp)) {
                                                Text(
                                                    if (dl.type == DiffType.REMOVED) "${dl.oldLineNumber ?: ""}: ${dl.text}" else "",
                                                    modifier = Modifier.weight(1f),
                                                    style = MaterialTheme.typography.labelSmall
                                                )
                                                Text(
                                                    if (dl.type == DiffType.ADDED) "${dl.newLineNumber ?: ""}: ${dl.text}" else "",
                                                    modifier = Modifier.weight(1f),
                                                    style = MaterialTheme.typography.labelSmall
                                                )
                                            }
                                        } else {
                                            val prefix = if (dl.type == DiffType.ADDED) "+" else "-"
                                            Text("$prefix ${dl.text}", modifier = Modifier.fillMaxWidth().background(bg).padding(2.dp), style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
