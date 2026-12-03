package com.example.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ColorLens
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.FindReplace
import androidx.compose.material.icons.filled.FormatAlignLeft
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Splitscreen
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.model.ValidationSeverity
import com.example.feature.editor.BedrockDocsCatalog
import com.example.feature.editor.EditorOperations
import com.example.ui.ai.ApiKeyGateDialog
import com.example.ui.ai.ModelManagerSheet
import com.example.ui.ai.ModelProfileEditorSheet
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.StudioError
import com.example.ui.theme.StudioWarning
import java.util.UUID

@Composable
fun EditorScreen(viewModel: EditorViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val settings by viewModel.settingsFlow.collectAsStateWithLifecycle()
    val customSnippets by viewModel.customSnippetsFlow.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current

    var showFindReplace by remember { mutableStateOf(false) }
    var showLargeSearch by remember { mutableStateOf(false) }
    var showProjectSearch by remember { mutableStateOf(false) }
    var showDocsDrawer by remember { mutableStateOf(false) }
    var showSnippetsDialog by remember { mutableStateOf(false) }
    var showColorPicker by remember { mutableStateOf(false) }
    var showJsonTools by remember { mutableStateOf(false) }
    var showCompare by remember { mutableStateOf(false) }
    var showOutline by remember { mutableStateOf(false) }
    var showBookmarksTodos by remember { mutableStateOf(false) }
    var showProblems by remember { mutableStateOf(false) }
    var showBlockRename by remember { mutableStateOf(false) }
    var showLineOpsMenu by remember { mutableStateOf(false) }
    var showSplitPane by remember { mutableStateOf(false) }
    var cursorSelection by remember { mutableStateOf(TextRange.Zero) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.isCtrlPressed) {
                    when (ev.key) {
                        Key.S -> { viewModel.saveActiveFile(); true }
                        Key.F -> { showFindReplace = true; true }
                        Key.K -> { viewModel.openAiSheet(); true }
                        Key.D -> { viewModel.runLineOp("dup", state.activeCursorLine - 1); true }
                        Key.Z -> { if (ev.isShiftPressed) viewModel.redoActive() else viewModel.undoActive(); true }
                        else -> false
                    }
                } else false
            }
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top Action Bar
            Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); viewModel.saveActiveFile() }, modifier = Modifier.testTag("editor_save_btn")) {
                        Icon(Icons.Default.Save, contentDescription = "Save file")
                    }
                    IconButton(enabled = state.canUndo, onClick = { viewModel.undoActive() }) {
                        Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Undo")
                    }
                    IconButton(enabled = state.canRedo, onClick = { viewModel.redoActive() }) {
                        Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "Redo")
                    }
                    IconButton(enabled = state.canNavigateBack, onClick = { viewModel.navigateBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Navigate back")
                    }
                    IconButton(enabled = state.canNavigateForward, onClick = { viewModel.navigateForward() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Navigate forward")
                    }
                    IconButton(onClick = { viewModel.formatActiveFile() }, modifier = Modifier.testTag("editor_format_btn")) {
                        Icon(Icons.Default.FormatAlignLeft, contentDescription = "Format")
                    }
                    IconButton(onClick = { showFindReplace = true }) {
                        Icon(Icons.Default.FindReplace, contentDescription = "Find and replace")
                    }
                    IconButton(onClick = { showProjectSearch = true }) {
                        Icon(Icons.Default.Search, contentDescription = "Project search")
                    }
                    IconButton(onClick = { showJsonTools = true }) {
                        Icon(Icons.Default.AccountTree, contentDescription = "JSON tools and lazy tree")
                    }
                    IconButton(onClick = { showCompare = true }) {
                        Icon(Icons.Default.Compare, contentDescription = "Compare file, snapshot, or Git HEAD")
                    }
                    IconButton(onClick = { showOutline = true }) {
                        Icon(Icons.AutoMirrored.Filled.List, contentDescription = "Symbol outline")
                    }
                    IconButton(onClick = { viewModel.scanTodos(); showBookmarksTodos = true }) {
                        Icon(Icons.Default.Bookmark, contentDescription = "Bookmarks and TODOs")
                    }
                    IconButton(onClick = { viewModel.scanAllProjectProblems(); showProblems = true }) {
                        Icon(Icons.Default.BugReport, contentDescription = "Project problems panel")
                    }
                    IconButton(onClick = { viewModel.openTaskRunner() }) {
                        Icon(Icons.Default.Terminal, contentDescription = "Task runner and logs")
                    }
                    IconButton(onClick = { showSnippetsDialog = true }) {
                        Icon(Icons.Default.Code, contentDescription = "Snippets")
                    }
                    IconButton(onClick = { showColorPicker = true }) {
                        Icon(Icons.Default.ColorLens, contentDescription = "Color picker")
                    }
                    IconButton(onClick = {
                        insertAtCursor(state.activeTab, cursorSelection, UUID.randomUUID().toString()) { viewModel.updateActiveContent(it) }
                    }) { Icon(Icons.Default.Key, contentDescription = "Insert UUID") }
                    IconButton(onClick = { showDocsDrawer = true }) {
                        Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = "Offline Bedrock docs")
                    }
                    IconButton(onClick = { showSplitPane = !showSplitPane }) {
                        Icon(Icons.Default.Splitscreen, contentDescription = "Toggle split pane")
                    }
                    Box {
                        IconButton(onClick = { showLineOpsMenu = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = "Line and block tools")
                        }
                        DropdownMenu(expanded = showLineOpsMenu, onDismissRequest = { showLineOpsMenu = false }) {
                            val line0 = (state.activeCursorLine - 1).coerceAtLeast(0)
                            DropdownMenuItem(text = { Text("Move Line Up") }, onClick = { viewModel.runLineOp("up", line0); showLineOpsMenu = false })
                            DropdownMenuItem(text = { Text("Move Line Down") }, onClick = { viewModel.runLineOp("down", line0); showLineOpsMenu = false })
                            DropdownMenuItem(text = { Text("Duplicate Line") }, onClick = { viewModel.runLineOp("dup", line0); showLineOpsMenu = false })
                            DropdownMenuItem(text = { Text("Delete Line") }, onClick = { viewModel.runLineOp("del", line0); showLineOpsMenu = false })
                            DropdownMenuItem(text = { Text("Join Lines") }, onClick = { viewModel.runLineOp("join", line0); showLineOpsMenu = false })
                            DropdownMenuItem(text = { Text("Toggle Comment") }, onClick = { viewModel.runLineOp("comment", line0); showLineOpsMenu = false })
                            DropdownMenuItem(text = { Text("Sort Lines A-Z") }, onClick = { viewModel.runLineOp("sort_asc", 0, (state.activeTab?.lineCount ?: 1) - 1); showLineOpsMenu = false })
                            DropdownMenuItem(text = { Text("Trim Trailing Whitespace") }, onClick = { viewModel.runLineOp("trim", 0); showLineOpsMenu = false })
                            DropdownMenuItem(text = { Text("Smart Paste (Preserve Indent)") }, leadingIcon = { Icon(Icons.Default.ContentPaste, null) }, onClick = {
                                val raw = clipboard.getText()?.text.orEmpty()
                                val indent = state.activeTab?.content?.lines()?.getOrNull(line0)?.takeWhile { it == ' ' || it == '\t' }.orEmpty()
                                val smart = EditorOperations.smartPaste(indent, raw, state.activeTab?.fileType ?: com.example.core.model.FileType.TEXT)
                                insertAtCursor(state.activeTab, cursorSelection, smart) { viewModel.updateActiveContent(it) }
                                showLineOpsMenu = false
                            })
                            DropdownMenuItem(text = { Text("Block Multi-Cursor / Local Rename") }, onClick = { showBlockRename = true; showLineOpsMenu = false })
                        }
                    }
                }
            }

            // Streamed Large File Open Progress + Cancel
            state.loadingFilePath?.let { path ->
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                    Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Indexing ${path.substringAfterLast('/')} (${(state.loadingProgress * 100).toInt()}%)", style = MaterialTheme.typography.labelSmall)
                            LinearProgressIndicator(progress = { state.loadingProgress }, modifier = Modifier.fillMaxWidth())
                        }
                        TextButton(onClick = { viewModel.cancelFileLoad() }) { Text("Cancel") }
                    }
                }
            }

            // Open Tabs Strip
            if (state.tabs.isNotEmpty()) {
                LazyRow(
                    modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)).padding(horizontal = 6.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    itemsIndexed(state.tabs, key = { _, t -> t.relativePath }) { idx, tab ->
                        val selected = idx == state.activeTabIndex
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                            modifier = Modifier.clickable { viewModel.selectTab(idx) }
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text((if (tab.isDirty) "• " else "") + tab.fileName, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                IconButton(onClick = { viewModel.closeTab(idx) }, modifier = Modifier.size(22.dp)) {
                                    Icon(Icons.Default.Close, contentDescription = "Close ${tab.fileName}", modifier = Modifier.size(14.dp))
                                }
                            }
                        }
                    }
                }
            }

            state.statusMessage?.let { msg ->
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                    Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(msg, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = { viewModel.clearStatus() }) { Text("OK") }
                    }
                }
            }

            // Live Lint Strip + "Fix with AI"
            if (state.issues.isNotEmpty()) {
                val first = state.issues.first()
                Surface(
                    color = if (first.severity == ValidationSeverity.ERROR) StudioError.copy(alpha = 0.16f) else StudioWarning.copy(alpha = 0.16f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "L${first.line}: ${first.message}",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (first.severity == ValidationSeverity.ERROR) StudioError else StudioWarning,
                            modifier = Modifier.weight(1f),
                            maxLines = 2
                        )
                        if (first.quickFixLabel != null) {
                            TextButton(onClick = { viewModel.applyQuickFix(first) }) { Text(first.quickFixLabel) }
                        }
                        TextButton(onClick = {
                            viewModel.openAiSheet()
                            viewModel.runEditorAiAction("Fix this validation error on line ${first.line}: ${first.message}", EditorAiScope.FILE, issue = first)
                        }) {
                            Icon(Icons.Default.AutoFixHigh, null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.size(4.dp))
                            Text("Fix with AI")
                        }
                    }
                }
            }

            val activeTab = state.activeTab
            if (activeTab == null) {
                Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text("Open any JSON, Script, Molang, or Lang file from Projects.", style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                if (settings.showPerformanceHud) PerformanceHudBanner(activeTab)

                val bookmarkedLines = remember(state.bookmarks, activeTab.relativePath) {
                    state.bookmarks.filter { it.relativePath == activeTab.relativePath }.map { it.line }.toSet()
                }
                BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    val canSplit = showSplitPane && maxWidth >= 600.dp && state.tabs.size > 1
                    Row(modifier = Modifier.fillMaxSize()) {
                        VirtualizedCodePane(
                            tab = activeTab,
                            document = viewModel.getDocument(activeTab.relativePath),
                            settings = settings,
                            collapsedLines = state.collapsedLines,
                            foldableStarts = state.foldRegions.map { it.startLine }.toSet(),
                            errorLines = state.issues.map { it.line }.toSet(),
                            bookmarkedLines = bookmarkedLines,
                            stickyScopeHeader = state.stickyScopeHeader,
                            breadcrumb = state.breadcrumb,
                            activeCursorLine = state.activeCursorLine,
                            quickDocInfo = state.quickDocInfo,
                            ghostSuggestion = state.ghostSuggestion,
                            onToggleFold = { viewModel.toggleFold(it) },
                            onToggleBookmark = { viewModel.toggleBookmarkAt(it) },
                            onOpenOutline = { showOutline = true },
                            onOpenLargeSearch = { showLargeSearch = true },
                            onToggleLargeFileMode = { viewModel.toggleLargeFileModeOverride() },
                            onFirstVisibleLineChanged = { viewModel.updateFirstVisibleLine(it) },
                            onCursorChanged = { line, word -> viewModel.onCursorPositionChanged(line, word) },
                            onPinchZoom = { scale ->
                                if (scale > 1.03f) viewModel.adjustFontSize(0.5f) else if (scale < 0.97f) viewModel.adjustFontSize(-0.5f)
                            },
                            onSelectionChange = { cursorSelection = it },
                            onContentChange = { text, cursor -> viewModel.updateActiveContent(text, cursor) },
                            onUpdateLargeLine = { idx, line -> viewModel.updateLargeLine(idx, line) },
                            onAcceptGhost = {
                                val g = viewModel.acceptGhostSuggestion()
                                if (g != null) insertAtCursor(activeTab, cursorSelection, g) { viewModel.updateActiveContent(it) }
                            },
                            onDismissGhost = { viewModel.dismissGhostSuggestion() },
                            modifier = Modifier.weight(1f).fillMaxHeight()
                        )
                        if (canSplit) {
                            val sec = state.secondaryTab ?: state.tabs.firstOrNull { it.relativePath != activeTab.relativePath }
                            if (sec != null) {
                                Spacer(Modifier.width(2.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outline))
                                VirtualizedCodePane(
                                    tab = sec,
                                    document = viewModel.getDocument(sec.relativePath),
                                    settings = settings,
                                    collapsedLines = emptySet(),
                                    foldableStarts = emptySet(),
                                    errorLines = emptySet(),
                                    bookmarkedLines = emptySet(),
                                    stickyScopeHeader = null,
                                    breadcrumb = sec.fileName,
                                    activeCursorLine = 1,
                                    quickDocInfo = null,
                                    ghostSuggestion = null,
                                    readOnly = true,
                                    onToggleFold = {}, onToggleBookmark = {}, onOpenOutline = {}, onOpenLargeSearch = {},
                                    onToggleLargeFileMode = {}, onFirstVisibleLineChanged = {}, onCursorChanged = { _, _ -> },
                                    onPinchZoom = {}, onSelectionChange = {}, onContentChange = { _, _ -> },
                                    onUpdateLargeLine = { _, _ -> }, onAcceptGhost = {}, onDismissGhost = {},
                                    modifier = Modifier.weight(1f).fillMaxHeight()
                                )
                            }
                        }
                    }
                }

                // Autocomplete Strip
                if (state.suggestions.isNotEmpty() && !activeTab.effectiveLargeFileMode) {
                    LazyRow(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(state.suggestions) { suggestion ->
                            AssistChip(
                                onClick = { insertAtCursor(activeTab, cursorSelection, suggestion) { viewModel.updateActiveContent(it) } },
                                label = { Text(suggestion, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                }

                // Symbol Accessory + EOL / Encoding Status Bar
                Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 3.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf("{", "}", "[", "]", "\"", ":", ";", "=>", "(", ")", "  ").forEach { sym ->
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    modifier = Modifier.clickable {
                                        val pair = when (sym) { "{" -> "{}"; "[" -> "[]"; "(" -> "()"; "\"" -> "\"\""; else -> sym }
                                        insertAtCursor(activeTab, cursorSelection, pair) { viewModel.updateActiveContent(it) }
                                    }
                                ) {
                                    Text(if (sym == "  ") "TAB" else sym, modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp), fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(activeTab.fileType.name, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(
                                    "EOL: ${activeTab.eol}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.clickable { viewModel.setTabEol(if (activeTab.eol == "LF") "CRLF" else "LF") }
                                )
                                Text(
                                    activeTab.encoding,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.clickable { viewModel.setTabEncoding(if (activeTab.encoding == "UTF-8") "UTF-16" else "UTF-8") }
                                )
                            }
                        }
                    }
                }
            }
        }

        // Floating AI Code Assistant Button
        if (state.activeTab != null) {
            FloatingActionButton(
                onClick = { viewModel.openAiSheet() },
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 14.dp, bottom = 78.dp).testTag("editor_ai_fab")
            ) {
                Icon(Icons.Default.AutoAwesome, contentDescription = "Open Editor AI assistant")
            }
        }
    }

    // --- Dialogs & Sheets ---
    if (state.showAiSheet) {
        val sel = state.activeTab?.let {
            val s = cursorSelection.start.coerceIn(0, it.content.length)
            val e = cursorSelection.end.coerceIn(s, it.content.length)
            if (e > s) it.content.substring(s, e) else ""
        }.orEmpty()
        EditorAiSheet(
            filePath = state.activeTab?.relativePath,
            selectionText = sel,
            profiles = state.profiles,
            activeProfile = state.activeProfile,
            keyReadyMap = state.keyReadyMap,
            messages = state.fileAiMessages,
            isBusy = state.isAiBusy,
            errorMessage = state.aiErrorMessage,
            pendingDiff = state.pendingEditorDiff,
            onSelectProfile = { viewModel.selectAiProfile(it) },
            onOpenModelManager = { viewModel.setShowModelManager(true) },
            onAddModel = { viewModel.openModelEditor(null) },
            onRunPrompt = { p, sc, st -> viewModel.runEditorAiAction(p, sc, st) },
            onToggleHunk = { viewModel.togglePendingDiffHunk(it) },
            onApplyDiff = { viewModel.applyPendingDiff(it) },
            onDismissDiff = { viewModel.dismissPendingDiff() },
            onDismiss = { viewModel.closeAiSheet() }
        )
    }

    if (state.showApiKeyGate) {
        ApiKeyGateDialog(
            activeProfile = state.activeProfile,
            onSaveQuickKey = { p, k -> viewModel.saveQuickApiKeyAndResume(p, k) },
            onOpenAddModel = { viewModel.dismissApiKeyGate(); viewModel.openModelEditor(null) },
            onDismiss = { viewModel.dismissApiKeyGate() }
        )
    }

    if (state.showModelManager) {
        ModelManagerSheet(
            profiles = state.profiles,
            activeProfileId = state.activeProfile?.id,
            keyReadyMap = state.keyReadyMap,
            onSelect = { viewModel.selectAiProfile(it) },
            onAddNew = { viewModel.setShowModelManager(false); viewModel.openModelEditor(null) },
            onEdit = { viewModel.setShowModelManager(false); viewModel.openModelEditor(it) },
            onDuplicate = { viewModel.duplicateProfile(it) },
            onSetDefault = { viewModel.setDefaultProfile(it) },
            onReorder = { id, up -> viewModel.reorderProfile(id, up) },
            onDelete = { viewModel.deleteProfile(it) },
            onDismiss = { viewModel.setShowModelManager(false) }
        )
    }

    state.editingProfile?.let { draft ->
        ModelProfileEditorSheet(
            initial = draft,
            initialKey = "",
            allProfiles = state.profiles,
            testStatus = state.profileTestStatus,
            fetchedModels = state.fetchedModels,
            isFetchingModels = state.isFetchingModels,
            fetchError = state.fetchModelsError,
            onFetchModels = { p, k -> viewModel.fetchModelsForDraft(p, k) },
            onTest = { p, k -> viewModel.testModelProfile(p, k) },
            onSave = { p, k -> viewModel.saveModelProfile(p, k) },
            onDismiss = { viewModel.dismissModelEditor() }
        )
    }

    if (showJsonTools && state.activeTab != null) {
        JsonToolsDialog(
            rawJson = state.activeTab!!.content,
            jsonPathResult = state.jsonPathResult,
            onEvaluateJsonPath = { viewModel.evaluateJsonPath(it) },
            onSortKeys = { viewModel.sortJsonKeys() },
            onMinify = { viewModel.minifyJson() },
            onConvertFormatVersion = { viewModel.convertActiveFormatVersion(it) },
            onDismiss = { showJsonTools = false }
        )
    }

    if (showCompare) {
        CompareChooserAndDiffDialog(
            activeFilePath = state.activeTab?.relativePath,
            projectFiles = state.projectFiles,
            snapshots = state.snapshots,
            compareDiff = state.compareDiff,
            onCompareFile = { viewModel.compareWithProjectFile(it) },
            onCompareSnapshot = { viewModel.compareWithSnapshot(it) },
            onCompareGitHead = { viewModel.compareWithGitHead() },
            onDismiss = { showCompare = false; viewModel.closeCompareDialog() }
        )
    }

    if (showOutline) {
        OutlineDialog(state.outlineItems, onJumpToLine = { line ->
            state.activeTab?.let { viewModel.openFile(it.relativePath, line) }
        }, onDismiss = { showOutline = false })
    }

    if (showBookmarksTodos) {
        BookmarksAndTodosDialog(
            bookmarks = state.bookmarks,
            todos = state.todos,
            onScanTodos = { viewModel.scanTodos() },
            onJumpTo = { p, l -> viewModel.openFile(p, l) },
            onDeleteBookmark = { l, p -> viewModel.openFile(p, l); viewModel.toggleBookmarkAt(l) },
            onDismiss = { showBookmarksTodos = false }
        )
    }

    if (showProblems) {
        ProjectProblemsDialog(
            problems = state.projectProblems,
            onRefresh = { viewModel.scanAllProjectProblems() },
            onJumpTo = { p, l -> viewModel.openFile(p, l) },
            onFixWithAi = { issue ->
                viewModel.openFile(issue.filePath, issue.line)
                viewModel.openAiSheet()
                viewModel.runEditorAiAction("Fix ${issue.severity} in ${issue.filePath}:${issue.line}: ${issue.message}", EditorAiScope.FILE, issue = issue)
            },
            onDismiss = { showProblems = false }
        )
    }

    if (showBlockRename) {
        BlockEditAndRenameDialog(
            initialLine = state.activeCursorLine,
            onApplyBlock = { s, e, p, sx, f, r -> viewModel.applyBlockEdit(s, e, p, sx, f, r) },
            onRenameIdentifier = { o, n -> viewModel.renameLocalIdentifier(o, n) },
            onDismiss = { showBlockRename = false }
        )
    }

    if (state.showTaskRunner) {
        TaskRunnerDialog(state.terminalLogs, onRunCommand = { viewModel.runTerminalCommand(it) }, onDismiss = { viewModel.closeTaskRunner() })
    }

    if (showLargeSearch) {
        var lq by remember { mutableStateOf("") }
        var rx by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showLargeSearch = false; viewModel.cancelLargeSearch() },
            title = { Text("Indexed Large-File Search") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = lq, onValueChange = { lq = it }, label = { Text("Search query") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(checked = rx, onCheckedChange = { rx = it }); Text("Regex") }
                        if (state.isSearchingLargeFile) OutlinedButton(onClick = { viewModel.cancelLargeSearch() }) { Text("Cancel") }
                        else Button(onClick = { viewModel.searchInActiveLargeFile(lq, rx) }) { Text("Search") }
                    }
                    if (state.isSearchingLargeFile) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    LazyColumn(modifier = Modifier.height(180.dp)) {
                        items(state.largeSearchMatches) { m ->
                            Text("L${m.line}: ${m.preview}", style = MaterialTheme.typography.labelSmall, modifier = Modifier.fillMaxWidth().clickable {
                                state.activeTab?.let { viewModel.openFile(it.relativePath, m.line) }
                                showLargeSearch = false
                            }.padding(vertical = 4.dp))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showLargeSearch = false; viewModel.cancelLargeSearch() }) { Text("Close") } }
        )
    }

    if (showFindReplace) {
        var find by remember { mutableStateOf("") }
        var replace by remember { mutableStateOf("") }
        var regex by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showFindReplace = false },
            title = { Text("Find & Replace") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = find, onValueChange = { find = it }, label = { Text("Find") }, singleLine = true)
                    OutlinedTextField(value = replace, onValueChange = { replace = it }, label = { Text("Replace") }, singleLine = true)
                    Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(checked = regex, onCheckedChange = { regex = it }); Text("Use Regex") }
                }
            },
            confirmButton = { Button(onClick = { viewModel.findAndReplaceInCurrent(find, replace, regex, true); showFindReplace = false }) { Text("Replace All") } },
            dismissButton = { TextButton(onClick = { showFindReplace = false }) { Text("Close") } }
        )
    }

    if (showProjectSearch) {
        var query by remember { mutableStateOf("") }
        var replace by remember { mutableStateOf("") }
        var useRegex by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showProjectSearch = false },
            title = { Text("Project-Wide Search & Replace") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text("Search query") }, singleLine = true)
                    OutlinedTextField(value = replace, onValueChange = { replace = it }, label = { Text("Replace with") }, singleLine = true)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(checked = useRegex, onCheckedChange = { useRegex = it }); Text("Regex") }
                        Button(onClick = { viewModel.searchAcrossProject(query, useRegex) }) { Text("Search") }
                    }
                    LazyColumn(modifier = Modifier.height(160.dp)) {
                        items(state.projectSearchResults) { m ->
                            Text("${m.filePath}:${m.line}  ${m.preview}", style = MaterialTheme.typography.labelSmall, modifier = Modifier.fillMaxWidth().clickable {
                                viewModel.openFile(m.filePath, m.line); showProjectSearch = false
                            }.padding(vertical = 4.dp))
                        }
                    }
                }
            },
            confirmButton = { OutlinedButton(onClick = { viewModel.replaceAcrossProject(query, replace, useRegex); showProjectSearch = false }) { Text("Replace All in Project") } },
            dismissButton = { TextButton(onClick = { showProjectSearch = false }) { Text("Close") } }
        )
    }

    if (showSnippetsDialog) {
        var newName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showSnippetsDialog = false },
            title = { Text("Snippet Library (Tab-Stop Aware)") },
            text = {
                LazyColumn(modifier = Modifier.height(280.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(BedrockDocsCatalog.builtInSnippets) { s ->
                        Card(modifier = Modifier.fillMaxWidth().clickable {
                            val (expanded, _) = EditorOperations.expandSnippetTabStops(s.body)
                            insertAtCursor(state.activeTab, cursorSelection, expanded) { viewModel.updateActiveContent(it) }
                            showSnippetsDialog = false
                        }) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(s.name, fontWeight = FontWeight.SemiBold)
                                Text(s.description, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    items(customSnippets.entries.toList()) { (k, v) ->
                        Card(modifier = Modifier.fillMaxWidth().clickable {
                            val (expanded, _) = EditorOperations.expandSnippetTabStops(v)
                            insertAtCursor(state.activeTab, cursorSelection, expanded) { viewModel.updateActiveContent(it) }
                            showSnippetsDialog = false
                        }) { Text("Custom: $k", modifier = Modifier.padding(10.dp), fontWeight = FontWeight.SemiBold) }
                    }
                    item {
                        OutlinedTextField(value = newName, onValueChange = { newName = it }, label = { Text("Save active file as snippet") }, singleLine = true)
                        TextButton(onClick = {
                            val body = state.activeTab?.content ?: ""
                            if (newName.isNotBlank() && body.isNotBlank()) viewModel.saveCustomSnippet(newName, body)
                        }) { Text("Save Current File as Snippet") }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showSnippetsDialog = false }) { Text("Close") } }
        )
    }

    if (showDocsDrawer) {
        var docQuery by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showDocsDrawer = false },
            title = { Text("Offline Bedrock Reference") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = docQuery, onValueChange = { docQuery = it }, label = { Text("Filter docs...") }, singleLine = true)
                    LazyColumn(modifier = Modifier.height(300.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val filtered = BedrockDocsCatalog.docs.filter { docQuery.isBlank() || it.title.contains(docQuery, true) || it.category.contains(docQuery, true) }
                        items(filtered) { doc ->
                            Card(modifier = Modifier.fillMaxWidth().clickable {
                                insertAtCursor(state.activeTab, cursorSelection, doc.snippet) { viewModel.updateActiveContent(it) }
                                showDocsDrawer = false
                            }) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text("${doc.title} (${doc.category})", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                                    Text(doc.summary, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showDocsDrawer = false }) { Text("Close") } }
        )
    }

    if (showColorPicker) {
        var r by remember { mutableFloatStateOf(46f) }
        var g by remember { mutableFloatStateOf(229f) }
        var b by remember { mutableFloatStateOf(157f) }
        val hex = String.format("#%02X%02X%02X", r.toInt(), g.toInt(), b.toInt())
        AlertDialog(
            onDismissRequest = { showColorPicker = false },
            title = { Text("Color Picker ($hex)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(modifier = Modifier.fillMaxWidth().height(42.dp).clip(RoundedCornerShape(8.dp)).background(Color(r.toInt(), g.toInt(), b.toInt())))
                    Text("R: ${r.toInt()}"); Slider(value = r, onValueChange = { r = it }, valueRange = 0f..255f)
                    Text("G: ${g.toInt()}"); Slider(value = g, onValueChange = { g = it }, valueRange = 0f..255f)
                    Text("B: ${b.toInt()}"); Slider(value = b, onValueChange = { b = it }, valueRange = 0f..255f)
                }
            },
            confirmButton = {
                Button(onClick = {
                    clipboard.setText(AnnotatedString(hex))
                    insertAtCursor(state.activeTab, cursorSelection, "\"$hex\"") { viewModel.updateActiveContent(it) }
                    showColorPicker = false
                }) { Text("Insert Hex") }
            },
            dismissButton = { TextButton(onClick = { showColorPicker = false }) { Text("Cancel") } }
        )
    }
}

private fun insertAtCursor(
    tab: EditorTab?,
    selection: TextRange,
    insertText: String,
    apply: (String) -> Unit
) {
    if (tab == null) return
    val start = selection.start.coerceIn(0, tab.content.length)
    val end = selection.end.coerceIn(start, tab.content.length)
    apply(tab.content.substring(0, start) + insertText + tab.content.substring(end))
}
