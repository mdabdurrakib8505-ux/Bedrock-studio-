package com.example.ui.projects

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.core.model.AddonProject
import com.example.core.model.ConflictResolution
import com.example.core.model.DiffType
import com.example.core.model.ExportFormat
import com.example.core.model.FileDiffSummary
import com.example.core.model.ImportConflict
import com.example.core.model.ImportDiagnosticGroup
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
    var mcVersion by remember { mutableStateOf(MinecraftTargetVersion.MC_1_21_60) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New Add-on Project") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ImportReportDialog(
    report: ImportReport,
    onOpenProject: () -> Unit,
    onViewInProblems: () -> Unit,
    onJumpToFile: (String, Int) -> Unit,
    onAskAiFix: (ValidationIssue) -> Unit,
    onIgnoreRuleInProject: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var selectedSeverity by remember { mutableStateOf<ValidationSeverity?>(null) }
    var expandedRules by remember { mutableStateOf(setOf<String>()) }
    var copiedNotice by remember { mutableStateOf(false) }

    val errorCount = remember(report.issues) { report.issues.count { it.severity == ValidationSeverity.ERROR } }
    val warnCount = remember(report.issues) { report.issues.count { it.severity == ValidationSeverity.WARNING } }
    val infoCount = remember(report.issues) { report.issues.count { it.severity == ValidationSeverity.INFO } }

    val visibleGroups: List<ImportDiagnosticGroup> = remember(report.diagnosticGroups, selectedSeverity) {
        report.diagnosticGroups.mapNotNull { grp ->
            val items = if (selectedSeverity == null) grp.items else grp.items.filter { it.severity == selectedSeverity }
            if (items.isEmpty()) null else grp.copy(items = items)
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .imePadding()
                .padding(14.dp)
                .testTag("import_report_dialog"),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 3.dp
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // Header: unclipped up to 2 lines
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Import Report: ${report.projectName}",
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Target: ${report.detectedVersionLabel} • ${report.importedFilesCount} imported",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close report")
                    }
                }

                // Summary Card
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = buildString {
                                append("BP: ")
                                append(if (report.detectedBp) (report.bpPackName ?: "Detected") else "None")
                                append("  |  RP: ")
                                append(if (report.detectedRp) (report.rpPackName ?: "Detected") else "None")
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                if (report.uuidHealthy) Icons.Default.CheckCircle else Icons.Default.Warning,
                                contentDescription = null,
                                tint = if (report.uuidHealthy) StudioSuccess else StudioWarning,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = if (report.uuidHealthy) "Manifest UUIDs & pack links valid" else "Manifest UUID issue detected",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        if (report.contentCounts.isNotEmpty()) {
                            Text(
                                text = report.contentCounts.entries.joinToString(" • ") { "${it.key}: ${it.value}" },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                // Severity Filter Chips
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = selectedSeverity == null,
                        onClick = { selectedSeverity = null },
                        label = { Text("All (${report.issues.size})") }
                    )
                    FilterChip(
                        selected = selectedSeverity == ValidationSeverity.ERROR,
                        onClick = { selectedSeverity = ValidationSeverity.ERROR },
                        label = { Text("Errors ($errorCount)") }
                    )
                    FilterChip(
                        selected = selectedSeverity == ValidationSeverity.WARNING,
                        onClick = { selectedSeverity = ValidationSeverity.WARNING },
                        label = { Text("Warnings ($warnCount)") }
                    )
                    FilterChip(
                        selected = selectedSeverity == ValidationSeverity.INFO,
                        onClick = { selectedSeverity = ValidationSeverity.INFO },
                        label = { Text("Info ($infoCount)") }
                    )
                }

                // Collapsible ruleCode groups
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (visibleGroups.isEmpty()) {
                        item {
                            Row(
                                modifier = Modifier.padding(vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Default.CheckCircle, null, tint = StudioSuccess)
                                Text("No matching diagnostics in this filter.", color = StudioSuccess)
                            }
                        }
                    } else {
                        items(visibleGroups, key = { it.ruleCode }) { group ->
                            val isExpanded = group.ruleCode in expandedRules || visibleGroups.size <= 2
                            val sevColor = when (group.severity) {
                                ValidationSeverity.ERROR -> StudioError
                                ValidationSeverity.WARNING -> StudioWarning
                                ValidationSeverity.INFO -> MaterialTheme.colorScheme.secondary
                            }
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                expandedRules = if (isExpanded) expandedRules - group.ruleCode else expandedRules + group.ruleCode
                                            },
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            modifier = Modifier.weight(1f),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Icon(
                                                when (group.severity) {
                                                    ValidationSeverity.ERROR -> Icons.Default.Error
                                                    ValidationSeverity.WARNING -> Icons.Default.Warning
                                                    ValidationSeverity.INFO -> Icons.Default.Info
                                                },
                                                contentDescription = null,
                                                tint = sevColor,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "${group.summary} (${group.count})",
                                                    style = MaterialTheme.typography.titleSmall,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = "${group.ruleCode} • ${group.severity.name}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = sevColor
                                                )
                                            }
                                        }
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            TextButton(onClick = { onIgnoreRuleInProject(group.ruleCode) }) {
                                                Text("Ignore")
                                            }
                                            Icon(
                                                if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                                contentDescription = if (isExpanded) "Collapse" else "Expand"
                                            )
                                        }
                                    }

                                    if (isExpanded) {
                                        HorizontalDivider()
                                        group.items.take(40).forEach { issue ->
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable { onJumpToFile(issue.filePath, issue.line) }
                                                    .padding(vertical = 4.dp),
                                                verticalArrangement = Arrangement.spacedBy(3.dp)
                                            ) {
                                                Text(
                                                    text = "${issue.filePath}:${issue.line}",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = sevColor
                                                )
                                                Text(issue.message, style = MaterialTheme.typography.bodySmall)
                                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    TextButton(onClick = { onJumpToFile(issue.filePath, issue.line) }) {
                                                        Text("Open File")
                                                    }
                                                    TextButton(onClick = { onAskAiFix(issue) }) {
                                                        Text("Ask AI")
                                                    }
                                                }
                                            }
                                        }
                                        if (group.items.size > 40) {
                                            Text(
                                                "...and ${group.items.size - 40} more in ${group.ruleCode}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (copiedNotice) {
                    Text("Report copied to clipboard", style = MaterialTheme.typography.labelSmall, color = StudioSuccess)
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val text = buildString {
                            appendLine("Bedrock Studio Import Report: ${report.projectName}")
                            appendLine("Target: ${report.detectedVersionLabel}")
                            appendLine("BP: ${report.bpPackName ?: report.detectedBp}, RP: ${report.rpPackName ?: report.detectedRp}")
                            appendLine("Files imported: ${report.importedFilesCount}, Skipped: ${report.skippedFilesCount}")
                            report.issues.forEach {
                                appendLine("[${it.severity}] (${it.ruleCode}) ${it.filePath}:${it.line} - ${it.message}")
                            }
                        }
                        cm.setPrimaryClip(ClipData.newPlainText("Import Report", text))
                        copiedNotice = true
                    }) {
                        Icon(Icons.Default.ContentCopy, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(4.dp))
                        Text("Copy report")
                    }
                    OutlinedButton(onClick = onViewInProblems) { Text("View in Problems") }
                    OutlinedButton(onClick = onOpenProject) { Text("Open project") }
                    Button(onClick = onDismiss) { Text("Done") }
                }
            }
        }
    }
}

@Composable
fun RemoveProjectDialog(
    projects: List<AddonProject>,
    activeProjectId: String?,
    fileCounts: Map<String, Int>,
    storageBytes: Map<String, Long>,
    dirtyTabCounts: Map<String, Int>,
    onDeleteToTrash: (Boolean) -> Unit,
    onRemoveFromListOnly: () -> Unit,
    onExportBackupThenDelete: (AddonProject, ExportFormat, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    if (projects.isEmpty()) return
    val isBatch = projects.size > 1
    val single = projects.first()
    val totalFiles = projects.sumOf { fileCounts[it.id] ?: 0 }
    val totalBytes = projects.sumOf { storageBytes[it.id] ?: it.storageBytes }
    val totalDirty = projects.sumOf { dirtyTabCounts[it.id] ?: 0 }
    val hasGitLink = projects.any { !it.linkedRepoName.isNullOrBlank() }
    val isActiveIncluded = projects.any { it.id == activeProjectId }
    val requiresTypeConfirmation = totalDirty > 0 || hasGitLink
    val expectedPhrase = if (isBatch) "REMOVE" else single.name

    var deleteExtras by remember { mutableStateOf(false) }
    var typedConfirmation by remember { mutableStateOf("") }
    var selectedBackupFmt by remember { mutableStateOf(ExportFormat.MCADDON) }
    val fmt = remember { SimpleDateFormat("MMM d, yyyy HH:mm", Locale.getDefault()) }

    val confirmed = !requiresTypeConfirmation || typedConfirmation.trim() == expectedPhrase

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (isBatch) "Remove ${projects.size} projects?" else "Remove \"${single.name}\"?",
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Size: ${formatDialogBytes(totalBytes)} • $totalFiles files", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                        if (!isBatch) {
                            Text("Modified: ${fmt.format(Date(single.updatedAt))}", style = MaterialTheme.typography.bodySmall)
                        }
                        if (isActiveIncluded) {
                            Text("Currently Active project — workspace will switch to another project.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                        if (hasGitLink) {
                            val repo = single.linkedRepoOwner?.let { "$it/${single.linkedRepoName}" } ?: "GitHub repo"
                            Text("Linked to GitHub ($repo). Unpushed local commits stay only in Trash.", style = MaterialTheme.typography.labelSmall, color = StudioWarning)
                        }
                        if (totalDirty > 0) {
                            Text("$totalDirty unsaved editor tab(s) will be discarded!", style = MaterialTheme.typography.labelSmall, color = StudioError, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                if (requiresTypeConfirmation) {
                    OutlinedTextField(
                        value = typedConfirmation,
                        onValueChange = { typedConfirmation = it },
                        label = { Text("Type \"$expectedPhrase\" to enable delete") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("confirm_remove_name_input")
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth().clickable { deleteExtras = !deleteExtras },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = deleteExtras, onCheckedChange = { deleteExtras = it })
                    Text("Also delete snapshots, history and AI chats", style = MaterialTheme.typography.bodySmall)
                }

                if (!isBatch) {
                    HorizontalDivider()
                    Text("Optional backup before deleting:", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = selectedBackupFmt == ExportFormat.MCADDON,
                            onClick = { selectedBackupFmt = ExportFormat.MCADDON },
                            label = { Text(".mcaddon") }
                        )
                        FilterChip(
                            selected = selectedBackupFmt == ExportFormat.ZIP,
                            onClick = { selectedBackupFmt = ExportFormat.ZIP },
                            label = { Text(".zip") }
                        )
                    }
                    OutlinedButton(
                        onClick = { onExportBackupThenDelete(single, selectedBackupFmt, deleteExtras) },
                        enabled = confirmed,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Archive, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(6.dp))
                        Text("Export backup (${selectedBackupFmt.extension}) then delete")
                    }
                }

                HorizontalDivider()
                OutlinedButton(
                    onClick = onRemoveFromListOnly,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Remove from list only (keep files)")
                }
                Text(
                    "Keeps files on device; hidden from list. \"Delete project and files\" moves files to Trash for 30 days.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onDeleteToTrash(deleteExtras) },
                enabled = confirmed,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.testTag("confirm_delete_project_btn")
            ) {
                Icon(Icons.Default.Delete, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.size(4.dp))
                Text("Delete project and files")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProjectOverviewDialog(
    summary: ProjectOverviewSummary,
    onValidate: () -> Unit,
    onExport: () -> Unit,
    onRunInMc: () -> Unit,
    onOpenDependencyGraph: () -> Unit,
    onDismiss: () -> Unit
) {
    val proj = summary.project
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(proj.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(proj.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Behavior Pack: ${summary.bpPackName ?: proj.bpDirName}", style = MaterialTheme.typography.bodySmall)
                        Text("Resource Pack: ${summary.rpPackName ?: proj.rpDirName}", style = MaterialTheme.typography.bodySmall)
                        Text("Detected MC: ${summary.detectedVersionLabel} (${summary.effectiveTargetLabel})", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        Text("Storage: ${formatDialogBytes(summary.storageBytes)} • ${summary.fileCount} files • ${summary.snapshotCount} snapshots", style = MaterialTheme.typography.bodySmall)
                        if (proj.linkedRepoName != null) {
                            Text("GitHub: ${proj.linkedRepoOwner}/${proj.linkedRepoName} (${proj.linkedBranch ?: "main"})", style = MaterialTheme.typography.bodySmall)
                        }
                        if (summary.dirtyTabCount > 0) {
                            Text("Unsaved tabs: ${summary.dirtyTabCount}", style = MaterialTheme.typography.labelSmall, color = StudioWarning)
                        }
                    }
                }
                if (summary.contentCounts.isNotEmpty()) {
                    Text("Contents", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        summary.contentCounts.forEach { (k, v) ->
                            Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(8.dp)) {
                                Text("$k: $v", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                            }
                        }
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { onDismiss(); onValidate() }) {
                        Icon(Icons.Default.Verified, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(4.dp))
                        Text("Validate")
                    }
                    OutlinedButton(onClick = { onDismiss(); onExport() }) {
                        Icon(Icons.Default.Archive, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(4.dp))
                        Text("Export")
                    }
                    OutlinedButton(onClick = { onDismiss(); onRunInMc() }) {
                        Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(4.dp))
                        Text("Run in MC")
                    }
                    OutlinedButton(onClick = { onDismiss(); onOpenDependencyGraph() }) {
                        Icon(Icons.Default.AccountTree, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(4.dp))
                        Text("Graph")
                    }
                }
            }
        },
        confirmButton = { Button(onClick = onDismiss) { Text("Close") } }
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
                        RadioButton(selected = format == f, onClick = { format = f })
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
    effectiveTargetLabel: String,
    onConvertVersion: (MinecraftTargetVersion) -> Unit,
    onIgnoreRule: (String) -> Unit,
    onOpenValidationSettings: () -> Unit,
    onAskAiFix: (ValidationIssue) -> Unit,
    onJumpToFile: (String, Int) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxSize().navigationBarsPadding().imePadding().padding(14.dp),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Project Validator & Version Converter", style = MaterialTheme.typography.titleLarge)
                        Text("Target: $effectiveTargetLabel", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                    if (issues.isNotEmpty()) {
                        IconButton(onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val text = issues.joinToString("\n") {
                                "[${it.severity}] (${it.ruleCode}) ${it.filePath}:${it.line} - ${it.message}"
                            }
                            cm.setPrimaryClip(ClipData.newPlainText("Validation Issues", text))
                        }) { Icon(Icons.Default.ContentCopy, "Copy details") }
                    }
                    IconButton(onClick = onOpenValidationSettings) { Icon(Icons.Default.Settings, "Validation settings") }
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
                    LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                                            when (issue.severity) {
                                                ValidationSeverity.ERROR -> Icons.Default.Error
                                                ValidationSeverity.WARNING -> Icons.Default.Warning
                                                ValidationSeverity.INFO -> Icons.Default.Info
                                            },
                                            null, tint = tint, modifier = Modifier.size(18.dp)
                                        )
                                        Text("${issue.filePath}:${issue.line} (${issue.ruleCode})", style = MaterialTheme.typography.labelLarge, color = tint)
                                    }
                                    Text(issue.message, style = MaterialTheme.typography.bodyMedium)
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TextButton(onClick = { onJumpToFile(issue.filePath, issue.line); onDismiss() }) { Text("Open Line") }
                                        TextButton(onClick = { onIgnoreRule(issue.ruleCode) }) { Text("Ignore Rule") }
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
            modifier = Modifier.fillMaxSize().navigationBarsPadding().imePadding().padding(12.dp),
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

                    LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                    LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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

@Composable
fun DependencyImpactDialog(
    pending: PendingGraphImpact,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.Warning, null, tint = StudioWarning)
                Text(pending.actionTitle)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "This change will break ${pending.impact.brokenEdgesCount} reference(s) in ${pending.impact.impactedNodes.size} dependent file(s):",
                    style = MaterialTheme.typography.bodySmall
                )
                LazyColumn(modifier = Modifier.heightIn(max = 200.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(pending.impact.impactedNodes) { node ->
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                            Column(modifier = Modifier.padding(8.dp).fillMaxWidth()) {
                                Text(node.label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                                node.filePath?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
            ) { Text("Proceed") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

private fun formatDialogBytes(bytes: Long): String = when {
    bytes < 1024 -> "${bytes}B"
    bytes < 1024 * 1024 -> "${bytes / 1024}KB"
    else -> String.format(Locale.US, "%.1fMB", bytes / (1024.0 * 1024.0))
}
