package com.example.ui.projects

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DataObject
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.model.AddonProject
import com.example.core.model.ConflictResolution
import com.example.core.model.ExportFormat
import com.example.core.model.FileNode
import com.example.core.model.FileSortMode
import com.example.core.model.FileType
import com.example.core.model.PackSide
import com.example.core.model.ValidationTargetMode
import com.example.ui.assets.AssetToolsModal
import kotlinx.coroutines.delay

@Composable
fun ProjectsScreen(
    onOpenInEditor: (String, String, Int) -> Unit,
    onAskAiFix: (String, String) -> Unit,
    viewModel: ProjectsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val settings by viewModel.settingsFlow.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    var showCreateProject by remember { mutableStateOf(false) }
    var showExportDialog by remember { mutableStateOf(false) }
    var showHistoryDialog by remember { mutableStateOf(false) }
    var showAssetTools by remember { mutableStateOf(false) }
    var showNewFileDialog by remember { mutableStateOf<Boolean?>(null) }
    var renameTarget by remember { mutableStateOf<FileNode?>(null) }
    var moveOrCopyMode by remember { mutableStateOf<Boolean?>(null) }
    var pendingSafExport by remember { mutableStateOf<Pair<ExportFormat, Boolean>?>(null) }
    var pendingBackupDelete by remember { mutableStateOf<Triple<AddonProject, ExportFormat, Boolean>?>(null) }
    var sortMenuExpanded by remember { mutableStateOf(false) }
    var expandedBundles by remember { mutableStateOf<Set<String>>(emptySet()) }

    LaunchedEffect(state.activeProject?.bundleId) {
        val activeBundleId = state.activeProject?.bundleId
        if (!activeBundleId.isNullOrBlank()) {
            expandedBundles = expandedBundles + activeBundleId
        }
    }

    LaunchedEffect(state.statusMessage) {
        state.statusMessage?.let { msg ->
            val hasCleanReport = state.lastCompletedImportReport?.hasActionableProblems == false &&
                msg.startsWith("Imported ")
            val res = snackbarHostState.showSnackbar(
                message = msg,
                actionLabel = if (hasCleanReport) "Summary" else null,
                duration = SnackbarDuration.Short
            )
            if (res == SnackbarResult.ActionPerformed && hasCleanReport) {
                viewModel.reopenLastImportReport()
            }
            viewModel.clearStatusMessage()
        }
    }

    LaunchedEffect(state.undoTrashPrompt?.trashId) {
        val entry = state.undoTrashPrompt ?: return@LaunchedEffect
        val snackResult = kotlinx.coroutines.withTimeoutOrNull(10_000L) {
            snackbarHostState.showSnackbar(
                message = "Moved '${entry.name}' to Trash (30 days)",
                actionLabel = "Undo",
                duration = SnackbarDuration.Indefinite
            )
        }
        if (snackResult == null) {
            snackbarHostState.currentSnackbarData?.dismiss()
        }
        if (snackResult == SnackbarResult.ActionPerformed) {
            viewModel.undoLastTrashProject()
        } else {
            viewModel.clearTrashUndoPrompt()
        }
    }

    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            val name = queryDisplayName(context, uri) ?: "imported_addon.mcaddon"
            viewModel.handleIncomingImport(uri, name, intoActiveProject = false)
        }
    }

    val folderImportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            viewModel.handleIncomingFolderTree(uri)
        }
    }

    val safExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri: Uri? ->
        val req = pendingSafExport
        if (uri != null && req != null) {
            viewModel.exportToSafUri(req.first, req.second, uri)
        }
        pendingSafExport = null
    }

    val backupBeforeDeleteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri: Uri? ->
        val req = pendingBackupDelete
        if (uri != null && req != null) {
            viewModel.exportBackupAndMoveToTrash(req.first, req.second, uri, req.third)
        }
        pendingBackupDelete = null
    }

    val cloudBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri: Uri? ->
        if (uri != null) viewModel.createCloudBackup(uri)
    }

    val cloudRestoreLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) viewModel.restoreCloudBackup(uri)
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showCreateProject = true },
                modifier = Modifier.testTag("create_project_fab")
            ) {
                Icon(Icons.Default.Add, contentDescription = "Create new add-on project")
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Projects", style = MaterialTheme.typography.headlineSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    IconButton(
                        onClick = { importPicker.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
                        modifier = Modifier.testTag("import_archive_btn")
                    ) {
                        Icon(Icons.Default.FileOpen, contentDescription = "Import mcaddon or zip")
                    }
                    IconButton(
                        onClick = { folderImportLauncher.launch(null) },
                        modifier = Modifier.testTag("import_folder_btn")
                    ) {
                        Icon(Icons.Default.FolderOpen, contentDescription = "Import folder")
                    }
                    IconButton(onClick = {
                        cloudBackupLauncher.launch("bedrock_studio_backup.bsbackup")
                    }) {
                        Icon(Icons.Default.CloudUpload, contentDescription = "Backup workspace")
                    }
                    IconButton(onClick = {
                        cloudRestoreLauncher.launch(arrayOf("*/*"))
                    }) {
                        Icon(Icons.Default.CloudDownload, contentDescription = "Restore workspace from backup")
                    }
                }
            }

            if (state.importProgress != null) {
                val p = state.importProgress!!
                val phases = listOf("Unpacking", "Detecting packs", "Indexing", "Validating")
                val activeStep = phases.indexOfFirst { it.equals(p.phase, ignoreCase = true) }.coerceAtLeast(0)
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${p.phase} • ${p.processedEntries} entries • ${formatBytes(p.processedBytes)}",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = p.currentFile.substringAfterLast('/'),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            TextButton(onClick = { viewModel.cancelImport() }) { Text("Cancel") }
                        }
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            phases.forEachIndexed { idx, label ->
                                val active = idx <= activeStep
                                Text(
                                    text = if (idx == activeStep) "• $label" else label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = if (idx == activeStep) FontWeight.Bold else FontWeight.Normal
                                )
                            }
                        }
                    }
                }
            } else if (state.isBusy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            if (state.projects.isEmpty()) {
                EmptyWorkspaceCard(
                    onCreate = { showCreateProject = true },
                    onImport = { importPicker.launch(arrayOf("*/*")) },
                    onImportFolder = { folderImportLauncher.launch(null) }
                )
                return@Column
            }

            // Multi-select project batch bar
            if (state.projectMultiSelectMode) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("${state.selectedProjectIds.size} project(s) selected", style = MaterialTheme.typography.labelLarge)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(
                                onClick = { viewModel.requestRemoveSelectedProjects() },
                                enabled = state.selectedProjectIds.isNotEmpty()
                            ) { Text("Delete Selected") }
                            TextButton(onClick = { viewModel.toggleProjectMultiSelect() }) { Text("Cancel") }
                        }
                    }
                }
            }

            // Project & Bundle Selector Strip (bundles render as expandable headers with independent children)
            val selectorEntries = remember(state.projects) { buildProjectSelectorEntries(state.projects) }
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                selectorEntries.forEach { entry ->
                    when (entry) {
                        is ProjectSelectorEntry.Standalone -> {
                            item(key = "proj_${entry.project.id}") {
                                ProjectSelectorCard(
                                    proj = entry.project,
                                    selected = entry.project.id == state.activeProject?.id,
                                    multiSelectMode = state.projectMultiSelectMode,
                                    checked = entry.project.id in state.selectedProjectIds,
                                    onSelect = { viewModel.selectProject(entry.project.id) },
                                    onToggleSelect = { viewModel.toggleSelectProjectId(entry.project.id) },
                                    onOverview = { viewModel.openProjectOverview(entry.project.id) },
                                    onRename = { viewModel.openRenameProject(entry.project) },
                                    onDuplicate = { viewModel.duplicateProject(entry.project.id) },
                                    onSelectMultiple = {
                                        if (!state.projectMultiSelectMode) viewModel.toggleProjectMultiSelect()
                                        viewModel.toggleSelectProjectId(entry.project.id)
                                    },
                                    onRemove = { viewModel.requestRemoveProject(entry.project) }
                                )
                            }
                        }
                        is ProjectSelectorEntry.Bundle -> {
                            item(key = "bundle_${entry.bundleId}") {
                                val isExpanded = entry.bundleId in expandedBundles
                                val hasActiveChild = entry.children.any { it.id == state.activeProject?.id }
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
                                    border = if (hasActiveChild) BorderStroke(1.2.dp, MaterialTheme.colorScheme.primary) else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier.testTag("bundle_card_${entry.bundleId}")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = MaterialTheme.colorScheme.secondaryContainer,
                                            modifier = Modifier
                                                .clickable {
                                                    expandedBundles = if (isExpanded) {
                                                        expandedBundles - entry.bundleId
                                                    } else {
                                                        expandedBundles + entry.bundleId
                                                    }
                                                }
                                                .testTag("bundle_toggle_${entry.bundleId}")
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Icon(Icons.Default.Inventory2, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                                                Column {
                                                    Text(
                                                        text = entry.bundleName,
                                                        style = MaterialTheme.typography.labelLarge,
                                                        fontWeight = FontWeight.Bold,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                    Text(
                                                        text = "Bundle • ${entry.children.size} add-on(s)",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                                Icon(
                                                    if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                                    contentDescription = if (isExpanded) "Collapse bundle" else "Expand bundle",
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }
                                        if (isExpanded) {
                                            entry.children.forEach { child ->
                                                ProjectSelectorCard(
                                                    proj = child,
                                                    selected = child.id == state.activeProject?.id,
                                                    multiSelectMode = state.projectMultiSelectMode,
                                                    checked = child.id in state.selectedProjectIds,
                                                    onSelect = { viewModel.selectProject(child.id) },
                                                    onToggleSelect = { viewModel.toggleSelectProjectId(child.id) },
                                                    onOverview = { viewModel.openProjectOverview(child.id) },
                                                    onRename = { viewModel.openRenameProject(child) },
                                                    onDuplicate = { viewModel.duplicateProject(child.id) },
                                                    onSelectMultiple = {
                                                        if (!state.projectMultiSelectMode) viewModel.toggleProjectMultiSelect()
                                                        viewModel.toggleSelectProjectId(child.id)
                                                    },
                                                    onRemove = { viewModel.requestRemoveProject(child) }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            val project = state.activeProject ?: return@Column

            // Quick Action Bar for active project
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                AssistChip(
                    onClick = {
                        viewModel.buildAndInstallInMinecraft { intent ->
                            runCatching { context.startActivity(Intent.createChooser(intent, "Open in Minecraft")) }
                        }
                    },
                    label = { Text("Run in MC") },
                    leadingIcon = { Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(16.dp)) },
                    modifier = Modifier.testTag("run_minecraft_chip")
                )
                AssistChip(
                    onClick = { showExportDialog = true },
                    label = { Text("Export") },
                    leadingIcon = { Icon(Icons.Default.Archive, null, modifier = Modifier.size(16.dp)) }
                )
                AssistChip(
                    onClick = {
                        viewModel.runValidation()
                        viewModel.setValidatorDialogVisible(true)
                    },
                    label = { Text("Validate") },
                    leadingIcon = { Icon(Icons.Default.Verified, null, modifier = Modifier.size(16.dp)) }
                )
                AssistChip(
                    onClick = { viewModel.openDependencyGraph() },
                    label = { Text("Graph") },
                    leadingIcon = { Icon(Icons.Default.AccountTree, null, modifier = Modifier.size(16.dp)) }
                )
                AssistChip(
                    onClick = { viewModel.openProjectOverview(project.id) },
                    label = { Text("Overview") },
                    leadingIcon = { Icon(Icons.Default.Info, null, modifier = Modifier.size(16.dp)) }
                )
                AssistChip(
                    onClick = { showHistoryDialog = true },
                    label = { Text("Snapshots (${state.snapshots.size})") },
                    leadingIcon = { Icon(Icons.Default.History, null, modifier = Modifier.size(16.dp)) }
                )
                AssistChip(
                    onClick = { showAssetTools = true },
                    label = { Text("Assets") },
                    leadingIcon = { Icon(Icons.Default.Palette, null, modifier = Modifier.size(16.dp)) }
                )
                AssistChip(
                    onClick = { viewModel.repairStructure() },
                    label = { Text("Repair Pack") },
                    leadingIcon = { Icon(Icons.Default.Build, null, modifier = Modifier.size(16.dp)) }
                )
                if (state.canUndo) {
                    AssistChip(
                        onClick = { viewModel.undoLastFileOp() },
                        label = { Text(state.undoLabel ?: "Undo") },
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.Undo, null, modifier = Modifier.size(16.dp)) }
                    )
                }
            }

            // Pinned & Recent Files strip
            val pinnedOrRecent = remember(state.pins) { state.pins.take(6) }
            if (pinnedOrRecent.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(pinnedOrRecent, key = { it.relativePath }) { pin ->
                        AssistChip(
                            onClick = { viewModel.openInEditor(pin.relativePath) },
                            label = { Text(pin.relativePath.substringAfterLast('/')) },
                            leadingIcon = {
                                if (pin.isPinned) Icon(Icons.Default.PushPin, null, modifier = Modifier.size(14.dp))
                            }
                        )
                    }
                }
            }

            // Search, Sort, New File/Folder
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedTextField(
                    value = state.searchQuery,
                    onValueChange = { viewModel.setSearchQuery(it) },
                    placeholder = { Text("Search files...") },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    modifier = Modifier.weight(1f).testTag("file_search_input"),
                    singleLine = true
                )
                Box {
                    IconButton(onClick = { sortMenuExpanded = true }) {
                        Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "Sort files")
                    }
                    DropdownMenu(expanded = sortMenuExpanded, onDismissRequest = { sortMenuExpanded = false }) {
                        FileSortMode.entries.forEach { mode ->
                            DropdownMenuItem(
                                text = { Text(mode.label) },
                                onClick = { viewModel.setSortMode(mode); sortMenuExpanded = false }
                            )
                        }
                    }
                }
                IconButton(onClick = { showNewFileDialog = false }, modifier = Modifier.testTag("new_file_button")) {
                    Icon(Icons.Default.Add, contentDescription = "New file")
                }
                IconButton(onClick = { showNewFileDialog = true }) {
                    Icon(Icons.Default.CreateNewFolder, contentDescription = "New folder")
                }
            }

            // File-type filter chips
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(selected = state.filterType == null, onClick = { viewModel.setFilterType(null) }, label = { Text("All") })
                listOf(FileType.JSON, FileType.SCRIPT, FileType.MODEL, FileType.IMAGE, FileType.LANG).forEach { ft ->
                    FilterChip(selected = state.filterType == ft, onClick = { viewModel.setFilterType(ft) }, label = { Text(ft.name) })
                }
            }

            if (state.selectedPaths.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("${state.selectedPaths.size} selected", fontWeight = FontWeight.SemiBold)
                        Row {
                            IconButton(onClick = { moveOrCopyMode = false }) {
                                Icon(Icons.Default.ContentCopy, contentDescription = "Copy selected")
                            }
                            IconButton(onClick = { moveOrCopyMode = true }) {
                                Icon(Icons.Default.DriveFileMove, contentDescription = "Move selected")
                            }
                            IconButton(onClick = { viewModel.deleteSelected() }) {
                                Icon(Icons.Default.Delete, contentDescription = "Delete selected")
                            }
                            TextButton(onClick = { viewModel.clearSelection() }) { Text("Clear") }
                        }
                    }
                }
            }

            val visibleNodes = remember(state.files, state.expandedFolders, state.searchQuery, state.filterType) {
                if (state.searchQuery.isNotBlank() || state.filterType != null) {
                    state.files.filter { !it.isDirectory }
                } else {
                    state.files.filter { node ->
                        val parent = node.relativePath.substringBeforeLast('/', "")
                        parent.isEmpty() || isAllAncestorsExpanded(parent, state.expandedFolders)
                    }
                }
            }

            LazyColumn(
                modifier = Modifier.weight(1f).testTag("project_file_tree"),
                contentPadding = PaddingValues(bottom = 80.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                items(visibleNodes, key = { it.relativePath }) { node ->
                    FileTreeRow(
                        node = node,
                        isExpanded = node.relativePath in state.expandedFolders,
                        isSelected = node.relativePath in state.selectedPaths,
                        onClick = { viewModel.openNode(node) },
                        onToggleSelect = { viewModel.toggleSelectFile(node.relativePath) },
                        onPin = { viewModel.togglePin(node.relativePath) },
                        onRename = { renameTarget = node },
                        onDuplicate = { viewModel.duplicateFile(node.relativePath) },
                        onDelete = { viewModel.deleteFile(node.relativePath) }
                    )
                }
            }
        }
    }

    if (showCreateProject) {
        CreateProjectDialog(
            onDismiss = { showCreateProject = false },
            onCreate = { name, desc, tmpl, ver ->
                showCreateProject = false
                viewModel.createProject(name, desc, tmpl, ver)
            }
        )
    }

    state.pendingArchiveScan?.let { scan ->
        ArchiveContentsDialog(
            scan = scan,
            onImport = { updatedPairs, updatedPacks, createBundle, bundleName ->
                viewModel.confirmArchiveScanImport(scan, updatedPairs, updatedPacks, createBundle, bundleName)
            },
            onCancel = { viewModel.cancelArchiveScanImport() }
        )
    }

    if (state.importConflicts.isNotEmpty()) {
        ImportConflictDialog(
            conflicts = state.importConflicts,
            onResolve = { viewModel.resolveImportConflicts(it) },
            onDismiss = { viewModel.resolveImportConflicts(ConflictResolution.SKIP) }
        )
    }

    state.importReport?.let { rep ->
        ImportReportDialog(
            report = rep,
            onOpenProject = {
                viewModel.selectProject(rep.projectId)
                viewModel.dismissImportReport()
            },
            onViewInProblems = { viewModel.openProblemsFromReport(rep) },
            onJumpToFile = { path, line ->
                viewModel.openFileFromReport(rep.projectId, path, line)
            },
            onAskAiFix = { issue ->
                viewModel.dismissImportReport()
                onAskAiFix(rep.projectId, "Fix ${issue.severity} in ${issue.filePath}:${issue.line}: ${issue.message}")
            },
            onIgnoreRuleInProject = { code -> viewModel.ignoreRuleInActiveProject(code) },
            onDismiss = { viewModel.dismissImportReport() }
        )
    }

    if (state.removeDialogProjects.isNotEmpty()) {
        RemoveProjectDialog(
            projects = state.removeDialogProjects,
            activeProjectId = state.activeProject?.id,
            fileCounts = state.removeDialogFileCounts,
            storageBytes = state.removeDialogStorageBytes,
            dirtyTabCounts = state.dirtyTabCounts,
            onDeleteToTrash = { extras -> viewModel.confirmMoveToTrash(extras) },
            onRemoveFromListOnly = { viewModel.confirmRemoveFromListOnly() },
            onExportBackupThenDelete = { proj, fmt, extras ->
                pendingBackupDelete = Triple(proj, fmt, extras)
                val outName = proj.name.lowercase().replace(" ", "_") + fmt.extension
                backupBeforeDeleteLauncher.launch(outName)
            },
            onDismiss = { viewModel.dismissRemoveDialog() }
        )
    }

    state.renameProjectTarget?.let { proj ->
        var editedName by remember(proj.id) { mutableStateOf(proj.name) }
        AlertDialog(
            onDismissRequest = { viewModel.dismissRenameProject() },
            title = { Text("Rename Project") },
            text = {
                OutlinedTextField(
                    value = editedName,
                    onValueChange = { editedName = it },
                    label = { Text("Project name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.renameProject(proj.id, editedName) },
                    enabled = editedName.isNotBlank()
                ) { Text("Rename") }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissRenameProject() }) { Text("Cancel") }
            }
        )
    }

    state.overviewSummary?.let { summary ->
        ProjectOverviewDialog(
            summary = summary,
            onValidate = {
                viewModel.runValidation()
                viewModel.setValidatorDialogVisible(true)
            },
            onExport = { showExportDialog = true },
            onRunInMc = {
                viewModel.buildAndInstallInMinecraft { intent ->
                    runCatching { context.startActivity(Intent.createChooser(intent, "Open in Minecraft")) }
                }
            },
            onOpenDependencyGraph = { viewModel.openDependencyGraph() },
            onDismiss = { viewModel.dismissProjectOverview() }
        )
    }

    if (showExportDialog) {
        ExportAddonDialog(
            onDismiss = { showExportDialog = false },
            onExportShare = { fmt, bump ->
                showExportDialog = false
                viewModel.exportToShare(fmt, bump) { file ->
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                    val share = Intent(Intent.ACTION_SEND).apply {
                        type = "application/octet-stream"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(share, "Share Add-on"))
                }
            },
            onExportSaf = { fmt, bump ->
                showExportDialog = false
                pendingSafExport = fmt to bump
                val name = (state.activeProject?.name ?: "addon").lowercase().replace(" ", "_") + fmt.extension
                safExportLauncher.launch(name)
            }
        )
    }

    if (state.showValidatorSheet && state.activeProject != null) {
        val proj = state.activeProject!!
        val effMode = proj.validationModeOverride ?: settings.validationMode
        val effBadge = when (effMode) {
            ValidationTargetMode.AUTO -> "Auto (${proj.detectedVersionLabel ?: proj.targetMcVersion.displayName})"
            ValidationTargetMode.LATEST -> "Latest"
            ValidationTargetMode.PINNED -> "Pinned ${proj.pinnedVersionOverride ?: settings.pinnedValidationVersion}"
        }
        ValidationAndConverterDialog(
            issues = state.validationIssues,
            currentMcVersion = proj.targetMcVersion,
            effectiveTargetLabel = effBadge,
            onConvertVersion = { viewModel.convertMinecraftVersion(it) },
            onIgnoreRule = { viewModel.ignoreRuleInActiveProject(it) },
            onOpenValidationSettings = { viewModel.openValidationSettings() },
            onAskAiFix = { issue ->
                onAskAiFix(proj.id, "Fix ${issue.severity} in ${issue.filePath}:${issue.line}: ${issue.message}")
            },
            onJumpToFile = { path, line ->
                onOpenInEditor(proj.id, path, line)
            },
            onDismiss = { viewModel.setValidatorDialogVisible(false) }
        )
    }

    if (showHistoryDialog) {
        VersionHistoryDialog(
            snapshots = state.snapshots,
            activeDiff = state.activeSnapshotDiff,
            onCreateCheckpoint = { viewModel.createCheckpoint(it) },
            onInspectDiff = { viewModel.inspectSnapshotDiff(it) },
            onCloseDiff = { viewModel.closeSnapshotDiff() },
            onRestoreWhole = { viewModel.restoreWholeSnapshot(it) },
            onRestoreFile = { snap, path -> viewModel.restoreSingleFileFromSnapshot(snap, path) },
            onDismiss = { showHistoryDialog = false }
        )
    }

    if (showAssetTools) {
        AssetToolsModal(onDismiss = {
            showAssetTools = false
            viewModel.refreshFiles()
        })
    }

    showNewFileDialog?.let { isDir ->
        var relPath by remember {
            val base = state.breadcrumbPath.ifBlank { state.activeProject?.bpDirName ?: "" }
            mutableStateOf(if (isDir) "$base/new_folder" else "$base/new_file.json")
        }
        AlertDialog(
            onDismissRequest = { showNewFileDialog = null },
            title = { Text(if (isDir) "Create Folder" else "Create File") },
            text = {
                OutlinedTextField(
                    value = relPath,
                    onValueChange = { relPath = it },
                    label = { Text("Path relative to project root") },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.createFileOrFolder(relPath, isDir)
                    showNewFileDialog = null
                }) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { showNewFileDialog = null }) { Text("Cancel") } }
        )
    }

    renameTarget?.let { node ->
        var newName by remember { mutableStateOf(node.name) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename ${node.name}") },
            text = { OutlinedTextField(value = newName, onValueChange = { newName = it }, singleLine = true) },
            confirmButton = {
                Button(onClick = { viewModel.renameFile(node.relativePath, newName); renameTarget = null }) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancel") } }
        )
    }

    moveOrCopyMode?.let { isMove ->
        var destDir by remember { mutableStateOf(state.activeProject?.bpDirName ?: "") }
        AlertDialog(
            onDismissRequest = { moveOrCopyMode = null },
            title = { Text(if (isMove) "Move Selected To" else "Copy Selected To") },
            text = {
                OutlinedTextField(
                    value = destDir,
                    onValueChange = { destDir = it },
                    label = { Text("Target directory path") },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.copyOrMoveSelected(destDir, move = isMove)
                    moveOrCopyMode = null
                }) { Text(if (isMove) "Move" else "Copy") }
            },
            dismissButton = { TextButton(onClick = { moveOrCopyMode = null }) { Text("Cancel") } }
        )
    }

    state.pendingGraphImpact?.let { pending ->
        DependencyImpactDialog(
            pending = pending,
            onConfirm = { viewModel.confirmPendingGraphImpact() },
            onDismiss = { viewModel.dismissPendingGraphImpact() }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EmptyWorkspaceCard(onCreate: () -> Unit, onImport: () -> Unit, onImportFolder: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Image(
                painter = painterResource(id = R.drawable.img_studio_hero),
                contentDescription = "Bedrock Studio workspace illustration",
                modifier = Modifier.fillMaxWidth().height(170.dp).clip(RoundedCornerShape(14.dp)),
                contentScale = ContentScale.Crop
            )
            Text("Welcome to Bedrock Studio", style = MaterialTheme.typography.headlineSmall)
            Text(
                "Create a paired Behavior + Resource Pack from templates or import an existing .mcaddon, .mcpack, folder, or .bbmodel.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(onClick = onCreate, modifier = Modifier.testTag("empty_create_project_btn")) {
                    Text("New Project")
                }
                OutlinedButton(onClick = onImport) {
                    Text("Import Archive")
                }
                OutlinedButton(onClick = onImportFolder) {
                    Text("Import Folder")
                }
            }
        }
    }
}

private sealed interface ProjectSelectorEntry {
    data class Standalone(val project: AddonProject) : ProjectSelectorEntry
    data class Bundle(val bundleId: String, val bundleName: String, val children: List<AddonProject>) : ProjectSelectorEntry
}

private fun buildProjectSelectorEntries(projects: List<AddonProject>): List<ProjectSelectorEntry> {
    val result = mutableListOf<ProjectSelectorEntry>()
    val seenBundles = mutableSetOf<String>()
    val byBundle = projects.filter { !it.bundleId.isNullOrBlank() }.groupBy { it.bundleId!! }
    projects.forEach { proj ->
        val bId = proj.bundleId?.takeIf { it.isNotBlank() }
        if (bId == null) {
            result.add(ProjectSelectorEntry.Standalone(proj))
        } else if (seenBundles.add(bId)) {
            val children = byBundle[bId].orEmpty()
            val label = children.firstNotNullOfOrNull { it.bundleName?.takeIf(String::isNotBlank) } ?: "Addon Bundle"
            result.add(ProjectSelectorEntry.Bundle(bId, label, children))
        }
    }
    return result
}

@Composable
private fun ProjectSelectorCard(
    proj: AddonProject,
    selected: Boolean,
    multiSelectMode: Boolean,
    checked: Boolean,
    onSelect: () -> Unit,
    onToggleSelect: () -> Unit,
    onOverview: () -> Unit,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onSelectMultiple: () -> Unit,
    onRemove: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        border = if (selected) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = Modifier.testTag("project_chip_${proj.id}")
    ) {
        Row(
            modifier = Modifier.padding(start = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (multiSelectMode) {
                IconButton(
                    onClick = onToggleSelect,
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Icon(
                        if (checked) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank,
                        contentDescription = "Select ${proj.name}"
                    )
                }
            }
            Column(
                modifier = Modifier
                    .clickable {
                        if (multiSelectMode) onToggleSelect() else onSelect()
                    }
                    .padding(vertical = 6.dp, horizontal = 4.dp)
            ) {
                Text(
                    text = proj.name,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${formatBytes(proj.storageBytes)}${if (proj.linkedRepoName != null) " • Git" else ""}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Box {
                IconButton(
                    onClick = { menuOpen = true },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("project_menu_${proj.id}")
                ) {
                    Icon(Icons.Default.MoreVert, contentDescription = "Options for ${proj.name}", modifier = Modifier.size(18.dp))
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("Overview") },
                        leadingIcon = { Icon(Icons.Default.Info, null) },
                        onClick = { menuOpen = false; onOverview() }
                    )
                    DropdownMenuItem(
                        text = { Text("Rename") },
                        leadingIcon = { Icon(Icons.Default.DriveFileRenameOutline, null) },
                        onClick = { menuOpen = false; onRename() }
                    )
                    DropdownMenuItem(
                        text = { Text("Duplicate") },
                        leadingIcon = { Icon(Icons.Default.ContentCopy, null) },
                        onClick = { menuOpen = false; onDuplicate() }
                    )
                    DropdownMenuItem(
                        text = { Text("Select Multiple") },
                        leadingIcon = { Icon(Icons.Default.CheckBox, null) },
                        onClick = { menuOpen = false; onSelectMultiple() }
                    )
                    DropdownMenuItem(
                        text = { Text("Remove") },
                        leadingIcon = { Icon(Icons.Default.Delete, null) },
                        onClick = { menuOpen = false; onRemove() }
                    )
                }
            }
            IconButton(
                onClick = onRemove,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("remove_project_${proj.id}")
            ) {
                Icon(Icons.Default.Close, contentDescription = "Remove ${proj.name}", modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun FileTreeRow(
    node: FileNode,
    isExpanded: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onToggleSelect: () -> Unit,
    onPin: () -> Unit,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    val icon = when (node.fileType) {
        FileType.FOLDER -> Icons.Default.Folder
        FileType.JSON -> Icons.Default.DataObject
        FileType.SCRIPT -> Icons.Default.Code
        FileType.IMAGE -> Icons.Default.Image
        FileType.MODEL -> Icons.Default.ViewInAr
        FileType.LANG -> Icons.Default.Translate
        FileType.MCFUNCTION -> Icons.Default.Terminal
        FileType.AUDIO -> Icons.Default.AudioFile
        else -> Icons.AutoMirrored.Filled.InsertDriveFile
    }
    val tint = when {
        node.isDirectory -> MaterialTheme.colorScheme.primary
        node.fileType == FileType.MODEL -> MaterialTheme.colorScheme.secondary
        node.fileType == FileType.SCRIPT -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(start = (8 + node.depth * 14).dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (node.isDirectory) {
            Icon(
                if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
        } else {
            Spacer(Modifier.width(18.dp))
        }
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(node.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                if (node.depth == 0 && node.packSide != PackSide.ROOT) {
                    Surface(
                        color = if (node.packSide == PackSide.BP) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        Text(node.packSide.name, modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
        IconButton(onClick = onToggleSelect, modifier = Modifier.size(36.dp)) {
            Icon(
                if (isSelected) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank,
                contentDescription = "Select ${node.name}",
                modifier = Modifier.size(18.dp)
            )
        }
        Box {
            IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Default.MoreVert, contentDescription = "File options", modifier = Modifier.size(18.dp))
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(text = { Text(if (node.isPinned) "Unpin" else "Pin") }, onClick = { onPin(); menuOpen = false })
                DropdownMenuItem(text = { Text("Rename") }, leadingIcon = { Icon(Icons.Default.DriveFileRenameOutline, null) }, onClick = { onRename(); menuOpen = false })
                DropdownMenuItem(text = { Text("Duplicate") }, leadingIcon = { Icon(Icons.Default.ContentCopy, null) }, onClick = { onDuplicate(); menuOpen = false })
                DropdownMenuItem(text = { Text("Delete") }, leadingIcon = { Icon(Icons.Default.Delete, null) }, onClick = { onDelete(); menuOpen = false })
            }
        }
    }
}

private fun isAllAncestorsExpanded(parentPath: String, expanded: Set<String>): Boolean {
    val parts = parentPath.split('/')
    var acc = ""
    for (p in parts) {
        acc = if (acc.isEmpty()) p else "$acc/$p"
        if (acc !in expanded) return false
    }
    return true
}

private fun queryDisplayName(context: android.content.Context, uri: Uri): String? {
    return context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    }
}

internal fun formatBytes(bytes: Long): String = when {
    bytes < 1024 -> "${bytes}B"
    bytes < 1024 * 1024 -> "${bytes / 1024}KB"
    else -> String.format(java.util.Locale.US, "%.1fMB", bytes / (1024.0 * 1024.0))
}
