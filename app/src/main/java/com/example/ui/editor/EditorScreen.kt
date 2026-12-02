package com.example.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ColorLens
import androidx.compose.material.icons.filled.FindReplace
import androidx.compose.material.icons.filled.FormatAlignLeft
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Splitscreen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.model.EditorTheme
import com.example.core.model.ValidationSeverity
import com.example.feature.editor.BedrockDocsCatalog
import com.example.feature.editor.SyntaxHighlighter
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.StudioError
import com.example.ui.theme.StudioWarning
import java.util.UUID

@Composable
fun EditorScreen(
    viewModel: EditorViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val settings by viewModel.settingsFlow.collectAsStateWithLifecycle()
    val customSnippets by viewModel.customSnippetsFlow.collectAsStateWithLifecycle()

    var showFindReplace by remember { mutableStateOf(false) }
    var showProjectSearch by remember { mutableStateOf(false) }
    var showDocsDrawer by remember { mutableStateOf(false) }
    var showSnippetsDialog by remember { mutableStateOf(false) }
    var showColorPicker by remember { mutableStateOf(false) }
    var showSplitPane by remember { mutableStateOf(false) }
    var cursorSelection by remember { mutableStateOf(TextRange.Zero) }
    val clipboard = LocalClipboardManager.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.isCtrlPressed) {
                    when (ev.key) {
                        Key.S -> { viewModel.saveActiveFile(); true }
                        Key.F -> { showFindReplace = true; true }
                        Key.Z -> {
                            if (ev.isShiftPressed) viewModel.redoActive() else viewModel.undoActive()
                            true
                        }
                        else -> false
                    }
                } else false
            }
    ) {
        // Editor Top Action Bar
        Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                IconButton(onClick = { viewModel.saveActiveFile() }, modifier = Modifier.testTag("editor_save_btn")) {
                    Icon(Icons.Default.Save, contentDescription = "Save file")
                }
                IconButton(onClick = { viewModel.undoActive() }) {
                    Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Undo")
                }
                IconButton(onClick = { viewModel.redoActive() }) {
                    Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "Redo")
                }
                IconButton(onClick = { viewModel.formatActiveFile() }, modifier = Modifier.testTag("editor_format_btn")) {
                    Icon(Icons.Default.FormatAlignLeft, contentDescription = "Format JSON or JS")
                }
                IconButton(onClick = { showFindReplace = true }) {
                    Icon(Icons.Default.FindReplace, contentDescription = "Find and replace")
                }
                IconButton(onClick = { showProjectSearch = true }) {
                    Icon(Icons.Default.Search, contentDescription = "Search across project")
                }
                IconButton(onClick = { showSnippetsDialog = true }) {
                    Icon(Icons.Default.Code, contentDescription = "Snippets library")
                }
                IconButton(onClick = { showColorPicker = true }) {
                    Icon(Icons.Default.ColorLens, contentDescription = "Color picker")
                }
                IconButton(onClick = {
                    val uuid = UUID.randomUUID().toString()
                    insertAtCursor(state.activeTab, cursorSelection, uuid) { viewModel.updateActiveContent(it) }
                }) {
                    Icon(Icons.Default.Key, contentDescription = "Insert generated UUID")
                }
                IconButton(onClick = { showDocsDrawer = true }) {
                    Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = "Offline Bedrock docs")
                }
                IconButton(onClick = { showSplitPane = !showSplitPane }) {
                    Icon(Icons.Default.Splitscreen, contentDescription = "Toggle split view")
                }
            }
        }

        // Open Tabs Bar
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
                            Text(
                                (if (tab.isDirty) "• " else "") + tab.fileName,
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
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
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(msg, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { viewModel.clearStatus() }) { Text("OK") }
                }
            }
        }

        // Live Lint Strip
        if (state.issues.isNotEmpty()) {
            val first = state.issues.first()
            Surface(
                color = if (first.severity == ValidationSeverity.ERROR) StudioError.copy(alpha = 0.16f) else StudioWarning.copy(alpha = 0.16f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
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
                    TextButton(onClick = { viewModel.askAiFix(first) }) {
                        Icon(Icons.Default.AutoFixHigh, null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.size(4.dp))
                        Text("AI Fix")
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
            // Main Code Area (supports Split View on tablets/foldables)
            BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
                val canSplit = showSplitPane && maxWidth >= 600.dp && state.tabs.size > 1
                Row(modifier = Modifier.fillMaxSize()) {
                    CodePane(
                        tab = activeTab,
                        fontSizeSp = settings.fontSizeSp,
                        isLightTheme = settings.editorTheme == EditorTheme.LIGHT,
                        collapsedLines = state.collapsedLines,
                        foldableStarts = state.foldRegions.map { it.startLine }.toSet(),
                        errorLines = state.issues.map { it.line }.toSet(),
                        onToggleFold = { viewModel.toggleFold(it) },
                        onPinchZoom = { scale ->
                            if (scale > 1.03f) viewModel.adjustFontSize(0.5f)
                            else if (scale < 0.97f) viewModel.adjustFontSize(-0.5f)
                        },
                        onSelectionChange = { cursorSelection = it },
                        onContentChange = { text, cursor -> viewModel.updateActiveContent(text, cursor) },
                        modifier = Modifier.weight(1f).fillMaxHeight()
                    )
                    if (canSplit) {
                        val sec = state.secondaryTab ?: state.tabs.firstOrNull { it.relativePath != activeTab.relativePath }
                        if (sec != null) {
                            Spacer(Modifier.width(2.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outline))
                            CodePane(
                                tab = sec,
                                fontSizeSp = settings.fontSizeSp,
                                isLightTheme = settings.editorTheme == EditorTheme.LIGHT,
                                collapsedLines = emptySet(),
                                foldableStarts = emptySet(),
                                errorLines = emptySet(),
                                onToggleFold = {},
                                onPinchZoom = {},
                                onSelectionChange = {},
                                onContentChange = { _, _ -> },
                                readOnly = true,
                                modifier = Modifier.weight(1f).fillMaxHeight()
                            )
                        }
                    }
                }
            }

            // Autocomplete Suggestions Strip
            if (state.suggestions.isNotEmpty()) {
                LazyRow(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(state.suggestions) { suggestion ->
                        AssistChip(
                            onClick = {
                                insertAtCursor(activeTab, cursorSelection, suggestion) { viewModel.updateActiveContent(it) }
                            },
                            label = { Text(suggestion, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
            }

            // Symbol Accessory Bar
            Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf("{", "}", "[", "]", "\"", ":", ";", "=>", "(", ")", "  ").forEach { sym ->
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.clickable {
                                val pair = when (sym) {
                                    "{" -> "{}"
                                    "[" -> "[]"
                                    "(" -> "()"
                                    "\"" -> "\"\""
                                    else -> sym
                                }
                                insertAtCursor(activeTab, cursorSelection, pair) { viewModel.updateActiveContent(it) }
                            }
                        ) {
                            Text(
                                if (sym == "  ") "TAB" else sym,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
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
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = regex, onCheckedChange = { regex = it })
                        Text("Use Regex")
                    }
                }
            },
            confirmButton = {
                Button(onClick = { viewModel.findAndReplaceInCurrent(find, replace, regex, replaceAll = true); showFindReplace = false }) {
                    Text("Replace All")
                }
            },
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
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = useRegex, onCheckedChange = { useRegex = it })
                            Text("Regex")
                        }
                        Button(onClick = { viewModel.searchAcrossProject(query, useRegex) }) { Text("Search") }
                    }
                    LazyColumn(modifier = Modifier.height(160.dp)) {
                        items(state.projectSearchResults) { m ->
                            Text(
                                "${m.filePath}:${m.line}  ${m.preview}",
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.fillMaxWidth().clickable {
                                    viewModel.openFile(m.filePath, m.line)
                                    showProjectSearch = false
                                }.padding(vertical = 4.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                OutlinedButton(onClick = { viewModel.replaceAcrossProject(query, replace, useRegex); showProjectSearch = false }) {
                    Text("Replace All in Project")
                }
            },
            dismissButton = { TextButton(onClick = { showProjectSearch = false }) { Text("Close") } }
        )
    }

    if (showSnippetsDialog) {
        var newName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showSnippetsDialog = false },
            title = { Text("Snippet Library") },
            text = {
                LazyColumn(modifier = Modifier.height(280.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(BedrockDocsCatalog.builtInSnippets) { s ->
                        Card(modifier = Modifier.fillMaxWidth().clickable {
                            insertAtCursor(state.activeTab, cursorSelection, s.body) { viewModel.updateActiveContent(it) }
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
                            insertAtCursor(state.activeTab, cursorSelection, v) { viewModel.updateActiveContent(it) }
                            showSnippetsDialog = false
                        }) {
                            Text("Custom: $k", modifier = Modifier.padding(10.dp), fontWeight = FontWeight.SemiBold)
                        }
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
                        val filtered = BedrockDocsCatalog.docs.filter {
                            docQuery.isBlank() || it.title.contains(docQuery, true) || it.category.contains(docQuery, true)
                        }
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

@Composable
private fun CodePane(
    tab: EditorTab,
    fontSizeSp: Float,
    isLightTheme: Boolean,
    collapsedLines: Set<Int>,
    foldableStarts: Set<Int>,
    errorLines: Set<Int>,
    onToggleFold: (Int) -> Unit,
    onPinchZoom: (Float) -> Unit,
    onSelectionChange: (TextRange) -> Unit,
    onContentChange: (String, Int) -> Unit,
    readOnly: Boolean = false,
    modifier: Modifier = Modifier
) {
    var tfv by remember(tab.relativePath, tab.content) {
        mutableStateOf(TextFieldValue(tab.content, TextRange(tab.content.length)))
    }
    val lines = remember(tab.content) { tab.content.lines() }
    val vScroll = rememberScrollState()
    val hScroll = rememberScrollState()

    val visualTransformation = remember(tab.fileType, isLightTheme) {
        VisualTransformation { text ->
            TransformedText(
                SyntaxHighlighter.highlight(text.text, tab.fileType, isLightTheme),
                OffsetMapping.Identity
            )
        }
    }

    Row(
        modifier = modifier
            .background(MaterialTheme.colorScheme.background)
            .pointerInput(Unit) {
                detectTransformGestures { _, _, zoom, _ ->
                    if (zoom != 1f) onPinchZoom(zoom)
                }
            }
            .verticalScroll(vScroll)
    ) {
        // Line numbers + fold gutter
        Column(
            modifier = Modifier
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 6.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.End
        ) {
            lines.forEachIndexed { idx, _ ->
                val lineNum = idx + 1
                val isErr = lineNum in errorLines
                val isFoldable = lineNum in foldableStarts
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = if (isFoldable) Modifier.clickable { onToggleFold(lineNum) } else Modifier
                ) {
                    if (isFoldable) {
                        Text(
                            if (lineNum in collapsedLines) "+" else "-",
                            color = MaterialTheme.colorScheme.primary,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = (fontSizeSp - 1).sp
                        )
                    }
                    Text(
                        "$lineNum",
                        color = if (isErr) StudioError else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = fontSizeSp.sp,
                        lineHeight = (fontSizeSp * 1.45f).sp
                    )
                }
            }
        }

        // Code Editor Field
        BasicTextField(
            value = tfv,
            onValueChange = { next ->
                tfv = next
                onSelectionChange(next.selection)
                if (!readOnly) onContentChange(next.text, next.selection.start)
            },
            readOnly = readOnly,
            textStyle = TextStyle(
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = fontSizeSp.sp,
                lineHeight = (fontSizeSp * 1.45f).sp,
                color = MaterialTheme.colorScheme.onBackground
            ),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            visualTransformation = visualTransformation,
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(hScroll)
                .padding(10.dp)
                .testTag("code_editor_input")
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
    val updated = tab.content.substring(0, start) + insertText + tab.content.substring(end)
    apply(updated)
}
