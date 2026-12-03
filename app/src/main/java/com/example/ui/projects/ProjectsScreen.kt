package com.example.ui.projects

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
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
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Image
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
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.example.core.model.ConflictResolution
import com.example.core.model.ExportFormat
import com.example.core.model.FileNode
import com.example.core.model.FileSortMode
import com.example.core.model.FileType
import com.example.core.model.PackSide
import com.example.ui.assets.AssetToolsModal

@Composable
fun ProjectsScreen(
    onOpenInEditor: (String, String, Int) -> Unit,
    onAskAiFix: (String, String) -> Unit,
    viewModel: ProjectsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    var showCreateProject by remember { mutableStateOf(false) }
    var showExportDialog by remember { mutableStateOf(false) }
    var showValidatorDialog by remember { mutableStateOf(false) }
    var showHistoryDialog by remember { mutableStateOf(false) }
    var showAssetTools by remember { mutableStateOf(false) }
    var showNewFileDialog by remember { mutableStateOf<Boolean?>(null) } // true=dir, false=file
    var renameTarget by remember { mutableStateOf<FileNode?>(null) }
    var moveOrCopyMode by remember { mutableStateOf<Boolean?>(null) } // true=move, false=copy
    var pendingSafExport by remember { mutableStateOf<Pair<ExportFormat, Boolean>?>(null) }
    var sortMenuExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(state.statusMessage) {
        state.statusMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearStatusMessage()
        }
    }

    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            val name = queryDisplayName(context, uri) ?: "imported_addon.mcaddon"
            viewModel.handleIncomingImport(uri, name, intoActiveProject = false)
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
            // Project switcher + Cloud/Import actions
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Projects", style = MaterialTheme.typography.headlineSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconButton(onClick = {
                        importPicker.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                    }) {
                        Icon(Icons.Default.FileOpen, contentDescription = "Import mcaddon or zip")
                    }
                    IconButton(onClick = {
                        cloudBackupLauncher.launch("bedrock_studio_backup.bsbackup")
                    }) {
                        Icon(Icons.Default.CloudUpload, contentDescription = "Backup workspace to Google Drive or SAF")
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
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Importing ${p.processedEntries} entries • ${formatBytes(p.processedBytes)} (${p.currentFile.substringAfterLast('/')})", style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        TextButton(onClick = { viewModel.cancelImport() }) { Text("Cancel") }
                    }
                }
            } else if (state.isBusy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            if (state.projects.isEmpty()) {
                EmptyWorkspaceCard(
                    onCreate = { showCreateProject = true },
                    onImport = { importPicker.launch(arrayOf("*/*")) }
                )
                return@Column
            }

            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(state.projects, key = { it.id }) { proj ->
                    val selected = proj.id == state.activeProject?.id
                    FilterChip(
                        selected = selected,
                        onClick = { viewModel.selectProject(proj.id) },
                        label = { Text("${proj.name} (${formatBytes(proj.storageBytes)})") },
                        modifier = Modifier.testTag("project_chip_${proj.id}")
                    )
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
                        showValidatorDialog = true
                    },
                    label = { Text("Validate") },
                    leadingIcon = { Icon(Icons.Default.Verified, null, modifier = Modifier.size(16.dp)) }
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

            // Search, Sort, New File/Folder, Breadcrumbs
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

            // Multi-select batch action bar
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

            // Hierarchical File Tree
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
                        onDelete = {
                            viewModel.toggleSelectFile(node.relativePath)
                            viewModel.deleteSelected()
                        }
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

    if (state.importConflicts.isNotEmpty()) {
        ImportConflictDialog(
            conflicts = state.importConflicts,
            onResolve = { viewModel.resolveImportConflicts(it) },
            onDismiss = { viewModel.resolveImportConflicts(ConflictResolution.SKIP) }
        )
    }

    state.importReport?.let { rep ->
        ImportReportDialog(report = rep, onDismiss = { viewModel.dismissImportReport() })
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

    if (showValidatorDialog && state.activeProject != null) {
        ValidationAndConverterDialog(
            issues = state.validationIssues,
            currentMcVersion = state.activeProject!!.targetMcVersion,
            onConvertVersion = { viewModel.convertMinecraftVersion(it) },
            onAskAiFix = { issue ->
                onAskAiFix(state.activeProject!!.id, "Fix ${issue.severity} in ${issue.filePath}:${issue.line}: ${issue.message}")
            },
            onJumpToFile = { path, line ->
                onOpenInEditor(state.activeProject!!.id, path, line)
            },
            onDismiss = { showValidatorDialog = false }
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
}

@Composable
private fun EmptyWorkspaceCard(onCreate: () -> Unit, onImport: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Image(
                painter = painterResource(id = R.drawable.img_studio_hero),
                contentDescription = "Bedrock Studio workspace illustration",
                modifier = Modifier.fillMaxWidth().height(170.dp).clip(RoundedCornerShape(14.dp)),
                contentScale = ContentScale.Crop
            )
            Text("Welcome to Bedrock Studio", style = MaterialTheme.typography.headlineSmall)
            Text(
                "Create a paired Behavior + Resource Pack from templates or import an existing .mcaddon, .mcpack, or .bbmodel.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = onCreate, modifier = Modifier.testTag("empty_create_project_btn")) {
                    Text("New Project")
                }
                OutlinedButton(onClick = onImport) {
                    Text("Import Add-on")
                }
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

private fun formatBytes(bytes: Long): String = when {
    bytes < 1024 -> "${bytes}B"
    bytes < 1024 * 1024 -> "${bytes / 1024}KB"
    else -> String.format(java.util.Locale.US, "%.1fMB", bytes / (1024.0 * 1024.0))
}
