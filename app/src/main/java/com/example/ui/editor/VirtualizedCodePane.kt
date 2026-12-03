package com.example.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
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
import com.example.core.model.EditorTheme
import com.example.core.model.StudioSettings
import com.example.feature.editor.LargeTextDocument
import com.example.feature.editor.QuickDocInfo
import com.example.feature.editor.SyntaxHighlighter
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.StudioError
import com.example.ui.theme.StudioWarning

@Composable
fun VirtualizedCodePane(
    tab: EditorTab,
    document: LargeTextDocument?,
    settings: StudioSettings,
    collapsedLines: Set<Int>,
    foldableStarts: Set<Int>,
    errorLines: Set<Int>,
    bookmarkedLines: Set<Int>,
    stickyScopeHeader: String?,
    breadcrumb: String,
    activeCursorLine: Int,
    quickDocInfo: QuickDocInfo?,
    ghostSuggestion: String?,
    readOnly: Boolean = false,
    onToggleFold: (Int) -> Unit,
    onToggleBookmark: (Int) -> Unit,
    onOpenOutline: () -> Unit,
    onOpenLargeSearch: () -> Unit,
    onToggleLargeFileMode: () -> Unit,
    onFirstVisibleLineChanged: (Int) -> Unit,
    onCursorChanged: (line: Int, word: String) -> Unit,
    onPinchZoom: (Float) -> Unit,
    onSelectionChange: (TextRange) -> Unit,
    onContentChange: (String, Int) -> Unit,
    onUpdateLargeLine: (Int, String) -> Unit,
    onAcceptGhost: () -> Unit,
    onDismissGhost: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isLightTheme = settings.editorTheme == EditorTheme.LIGHT
    val fontFeature = if (settings.ligaturesEnabled) "liga" else "liga 0"

    Column(modifier = modifier.background(MaterialTheme.colorScheme.background)) {
        // Sticky scope + clickable breadcrumb bar
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
            modifier = Modifier.fillMaxWidth().clickable { onOpenOutline() }
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    stickyScopeHeader ?: breadcrumb,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    "L$activeCursorLine • ${tab.lineCount} lines",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Large file mode info & manual override bar
        if (tab.isLargeFileMode || tab.effectiveLargeFileMode) {
            Surface(color = StudioWarning.copy(alpha = 0.14f), modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        if (tab.effectiveLargeFileMode) {
                            "Large File Mode (${formatFileSize(tab.fileSizeBytes)}) • Paged & Virtualized"
                        } else {
                            "Standard Editor (Large-file protection overridden)"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    IconButton(onClick = onOpenLargeSearch, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Search, contentDescription = "Indexed large file search", modifier = Modifier.size(16.dp))
                    }
                    if (tab.fileSizeBytes <= LargeTextDocument.IN_MEMORY_THRESHOLD_BYTES) {
                        TextButton(onClick = onToggleLargeFileMode) {
                            Text(if (tab.effectiveLargeFileMode) "Full Edit" else "Paged Mode", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }

        // Quick Docs / Parameter Hint card
        if (quickDocInfo != null && !readOnly) {
            Surface(color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)) {
                    Text("${quickDocInfo.symbol}: ${quickDocInfo.signature}", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                    Text(quickDocInfo.summary, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (tab.effectiveLargeFileMode && document != null) {
                VirtualizedPagedLinesEditor(
                    tab = tab,
                    document = document,
                    settings = settings,
                    isLightTheme = isLightTheme,
                    fontFeature = fontFeature,
                    errorLines = errorLines,
                    bookmarkedLines = bookmarkedLines,
                    readOnly = readOnly,
                    onToggleBookmark = onToggleBookmark,
                    onFirstVisibleLineChanged = onFirstVisibleLineChanged,
                    onCursorChanged = onCursorChanged,
                    onPinchZoom = onPinchZoom,
                    onUpdateLargeLine = onUpdateLargeLine
                )
            } else {
                StandardCodeField(
                    tab = tab,
                    settings = settings,
                    isLightTheme = isLightTheme,
                    fontFeature = fontFeature,
                    collapsedLines = collapsedLines,
                    foldableStarts = foldableStarts,
                    errorLines = errorLines,
                    bookmarkedLines = bookmarkedLines,
                    activeCursorLine = activeCursorLine,
                    readOnly = readOnly,
                    onToggleFold = onToggleFold,
                    onToggleBookmark = onToggleBookmark,
                    onPinchZoom = onPinchZoom,
                    onCursorChanged = onCursorChanged,
                    onSelectionChange = onSelectionChange,
                    onContentChange = onContentChange
                )
            }

            // Inline Ghost Text AI Autocomplete Pill
            if (!ghostSuggestion.isNullOrBlank() && !readOnly) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    tonalElevation = 6.dp,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(12.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Default.AutoAwesome, null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                        Text(
                            ghostSuggestion,
                            fontFamily = JetBrainsMonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        IconButton(onClick = onAcceptGhost, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Default.Check, contentDescription = "Accept inline suggestion", modifier = Modifier.size(16.dp))
                        }
                        IconButton(onClick = onDismissGhost, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Default.Close, contentDescription = "Dismiss inline suggestion", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VirtualizedPagedLinesEditor(
    tab: EditorTab,
    document: LargeTextDocument,
    settings: StudioSettings,
    isLightTheme: Boolean,
    fontFeature: String,
    errorLines: Set<Int>,
    bookmarkedLines: Set<Int>,
    readOnly: Boolean,
    onToggleBookmark: (Int) -> Unit,
    onFirstVisibleLineChanged: (Int) -> Unit,
    onCursorChanged: (Int, String) -> Unit,
    onPinchZoom: (Float) -> Unit,
    onUpdateLargeLine: (Int, String) -> Unit
) {
    val listState = rememberLazyListState()
    var editingLineIndex by remember(tab.relativePath) { mutableIntStateOf(-1) }
    var editingLineBuffer by remember(tab.relativePath) { mutableStateOf("") }

    LaunchedEffect(tab.relativePath, tab.targetLine) {
        val targetIdx = (tab.targetLine - 1).coerceIn(0, (document.lineCount - 1).coerceAtLeast(0))
        listState.scrollToItem(targetIdx)
    }

    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex }.collect { idx ->
            onFirstVisibleLineChanged(idx + 1)
        }
    }

    val guideColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTransformGestures { _, _, zoom, _ ->
                    if (zoom != 1f) onPinchZoom(zoom)
                }
            }
            .testTag("large_file_virtualized_list")
    ) {
        items(
            count = document.lineCount,
            key = { idx -> idx }
        ) { idx ->
            val lineNum = idx + 1
            val lineText = remember(idx, tab.documentVersion) { document.getLine(idx, maxCharsPerLine = 2400) }
            val highlighted = remember(lineText, tab.fileType, isLightTheme, settings.rainbowBracketsEnabled, settings.whitespaceMarkersEnabled) {
                SyntaxHighlighter.highlightLineCached(
                    lineText = lineText,
                    fileType = tab.fileType,
                    isLightTheme = isLightTheme,
                    rainbowBrackets = settings.rainbowBracketsEnabled,
                    showWhitespaceMarkers = settings.whitespaceMarkersEnabled
                )
            }
            val isEditing = !readOnly && editingLineIndex == idx

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        when {
                            isEditing -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                            lineNum in errorLines -> StudioError.copy(alpha = 0.12f)
                            else -> Color.Transparent
                        }
                    )
                    .clickable(enabled = !readOnly) {
                        editingLineIndex = idx
                        editingLineBuffer = document.getLine(idx, maxCharsPerLine = 8192)
                        onCursorChanged(lineNum, editingLineBuffer.trim().take(40))
                    }
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    if (lineNum in bookmarkedLines) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                    contentDescription = "Toggle bookmark line $lineNum",
                    tint = if (lineNum in bookmarkedLines) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                    modifier = Modifier.size(14.dp).clickable { onToggleBookmark(lineNum) }
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    lineNum.toString().padStart(5),
                    color = if (lineNum in errorLines) StudioError else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = (settings.fontSizeSp - 1).sp,
                    modifier = Modifier.width(52.dp)
                )

                if (isEditing) {
                    Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        OutlinedTextField(
                            value = editingLineBuffer,
                            onValueChange = { editingLineBuffer = it },
                            textStyle = TextStyle(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = settings.fontSizeSp.sp,
                                fontFeatureSettings = fontFeature
                            ),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(onClick = {
                            onUpdateLargeLine(idx, editingLineBuffer)
                            editingLineIndex = -1
                        }) { Text("Apply") }
                        OutlinedButton(onClick = { editingLineIndex = -1 }) { Text("Cancel") }
                    }
                } else {
                    Text(
                        highlighted,
                        style = TextStyle(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = settings.fontSizeSp.sp,
                            lineHeight = (settings.fontSizeSp * settings.lineSpacingMultiplier).sp,
                            fontFeatureSettings = fontFeature,
                            color = MaterialTheme.colorScheme.onBackground
                        ),
                        maxLines = if (settings.wordWrap) 6 else 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .drawBehind {
                                if (settings.indentGuidesEnabled) {
                                    val colW = 14.dp.toPx()
                                    for (g in 1..4) {
                                        drawLine(guideColor, Offset(g * colW, 0f), Offset(g * colW, size.height), strokeWidth = 1f)
                                    }
                                }
                            }
                    )
                }
            }
        }
    }
}

@Composable
private fun StandardCodeField(
    tab: EditorTab,
    settings: StudioSettings,
    isLightTheme: Boolean,
    fontFeature: String,
    collapsedLines: Set<Int>,
    foldableStarts: Set<Int>,
    errorLines: Set<Int>,
    bookmarkedLines: Set<Int>,
    activeCursorLine: Int,
    readOnly: Boolean,
    onToggleFold: (Int) -> Unit,
    onToggleBookmark: (Int) -> Unit,
    onPinchZoom: (Float) -> Unit,
    onCursorChanged: (Int, String) -> Unit,
    onSelectionChange: (TextRange) -> Unit,
    onContentChange: (String, Int) -> Unit
) {
    var tfv by remember(tab.relativePath, tab.content) {
        val safeCursor = tab.cursorOffset.coerceIn(0, tab.content.length)
        mutableStateOf(TextFieldValue(tab.content, TextRange(safeCursor)))
    }
    val lines = remember(tab.content) { tab.content.split('\n') }
    val vScroll = rememberScrollState()
    val hScroll = rememberScrollState()
    val guideColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.22f)
    val rulerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)

    val visualTransformation = remember(tab.fileType, isLightTheme, settings.rainbowBracketsEnabled, settings.whitespaceMarkersEnabled) {
        VisualTransformation { text ->
            val src = text.text
            val displayed = if (settings.whitespaceMarkersEnabled) {
                src.replace(' ', '·')
            } else src
            val highlighted = if (displayed.length <= 80_000) {
                SyntaxHighlighter.highlight(displayed, tab.fileType, isLightTheme, settings.rainbowBracketsEnabled)
            } else {
                androidx.compose.ui.text.AnnotatedString(displayed)
            }
            TransformedText(highlighted, OffsetMapping.Identity)
        }
    }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTransformGestures { _, _, zoom, _ ->
                    if (zoom != 1f) onPinchZoom(zoom)
                }
            }
            .verticalScroll(vScroll)
    ) {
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
                val isActive = lineNum == activeCursorLine
                val isBookmarked = lineNum in bookmarkedLines
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .background(if (isActive) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else Color.Transparent)
                        .clickable { onToggleBookmark(lineNum) }
                ) {
                    if (isBookmarked) {
                        Icon(Icons.Default.Bookmark, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(11.dp))
                    }
                    if (isFoldable) {
                        Text(
                            if (lineNum in collapsedLines) "+" else "-",
                            color = MaterialTheme.colorScheme.primary,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = (settings.fontSizeSp - 1).sp,
                            modifier = Modifier.clickable { onToggleFold(lineNum) }.padding(end = 2.dp)
                        )
                    }
                    Text(
                        "$lineNum",
                        color = if (isErr) StudioError else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = settings.fontSizeSp.sp,
                        lineHeight = (settings.fontSizeSp * settings.lineSpacingMultiplier).sp
                    )
                }
            }
        }

        val editorMod = if (settings.wordWrap) Modifier.weight(1f) else Modifier.weight(1f).horizontalScroll(hScroll)
        BasicTextField(
            value = tfv,
            onValueChange = { next ->
                tfv = next
                onSelectionChange(next.selection)
                val pos = next.selection.start.coerceIn(0, next.text.length)
                val line1 = next.text.substring(0, pos).count { it == '\n' } + 1
                val word = extractWord(next.text, pos)
                onCursorChanged(line1, word)
                if (!readOnly) onContentChange(next.text, pos)
            },
            readOnly = readOnly,
            textStyle = TextStyle(
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = settings.fontSizeSp.sp,
                lineHeight = (settings.fontSizeSp * settings.lineSpacingMultiplier).sp,
                fontFeatureSettings = fontFeature,
                color = MaterialTheme.colorScheme.onBackground
            ),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            visualTransformation = visualTransformation,
            modifier = editorMod
                .drawBehind {
                    if (settings.indentGuidesEnabled) {
                        val stepPx = 15.dp.toPx()
                        for (g in 1..6) {
                            drawLine(guideColor, Offset(g * stepPx, 0f), Offset(g * stepPx, size.height), strokeWidth = 1f)
                        }
                    }
                    // 80-column ruler
                    val rulerX = (80 * settings.fontSizeSp * 0.62f).dp.toPx().coerceAtMost(size.width)
                    if (rulerX > 100f && rulerX < size.width) {
                        drawLine(rulerColor, Offset(rulerX, 0f), Offset(rulerX, size.height), strokeWidth = 1.5f)
                    }
                }
                .padding(10.dp)
                .testTag("code_editor_input")
        )
    }
}

private fun extractWord(text: String, cursor: Int): String {
    var s = cursor.coerceIn(0, text.length)
    var e = s
    while (s > 0 && (text[s - 1].isLetterOrDigit() || text[s - 1] in "_:.-")) s--
    while (e < text.length && (text[e].isLetterOrDigit() || text[e] in "_:.-")) e++
    return text.substring(s, e)
}

private fun formatFileSize(bytes: Long): String = when {
    bytes < 1024 -> "${bytes}B"
    bytes < 1024 * 1024 -> "${bytes / 1024}KB"
    else -> String.format(java.util.Locale.US, "%.1fMB", bytes / (1024.0 * 1024.0))
}
