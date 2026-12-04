package com.example.ui.editor

import android.graphics.Typeface
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.res.ResourcesCompat
import com.example.R
import com.example.core.model.AddonProject
import com.example.core.model.StudioSettings
import com.example.core.model.ValidationIssue
import com.example.feature.editor.CursorMetricsSnapshot
import com.example.feature.editor.QuickDocInfo
import com.example.feature.editor.SoraFileStreamer
import com.example.feature.editor.SoraTabSession
import com.example.feature.editor.SoraTextMateSetup
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.StudioWarning
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.event.ScrollEvent
import io.github.rosemoe.sora.event.SelectionChangeEvent
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.EditorSearcher
import java.util.Locale

/**
 * Direct imperative bridge to the currently attached Sora [CodeEditor] so toolbar/AI/find actions
 * mutate or read the live text buffer only on explicit user action without hoisting full text into Compose state.
 */
class SoraEditorController {
    internal var editor: CodeEditor? = null
    internal var boundPath: String? = null

    fun insertAtCursor(text: String) {
        val ed = editor ?: return
        val cursor = ed.cursor
        val content = ed.text
        if (cursor.isSelected) {
            content.replace(
                cursor.leftLine,
                cursor.leftColumn,
                cursor.rightLine,
                cursor.rightColumn,
                text
            )
        } else {
            content.insert(cursor.leftLine, cursor.leftColumn, text)
        }
    }

    fun replaceWholeContent(newText: String) {
        val ed = editor ?: return
        val content = ed.text
        val lastLine = (content.lineCount - 1).coerceAtLeast(0)
        val lastCol = content.getColumnCount(lastLine)
        content.replace(0, 0, lastLine, lastCol, newText)
    }

    fun undo(): Boolean {
        val ed = editor ?: return false
        if (!ed.canUndo()) return false
        ed.undo()
        return true
    }

    fun redo(): Boolean {
        val ed = editor ?: return false
        if (!ed.canRedo()) return false
        ed.redo()
        return true
    }

    fun jumpToLine(line1: Int) {
        val ed = editor ?: return
        val line0 = (line1 - 1).coerceIn(0, (ed.text.lineCount - 1).coerceAtLeast(0))
        ed.jumpToLine(line0)
        ed.setSelection(line0, 0)
    }

    fun startSearch(query: String, useRegex: Boolean, caseSensitive: Boolean = false): Int {
        val ed = editor ?: return 0
        if (query.isBlank()) {
            ed.searcher.stopSearch()
            return 0
        }
        val type = if (useRegex) EditorSearcher.SearchOptions.TYPE_REGULAR_EXPRESSION else EditorSearcher.SearchOptions.TYPE_NORMAL
        ed.searcher.search(query, EditorSearcher.SearchOptions(type, !caseSensitive))
        return ed.searcher.matchedPositionCount
    }

    fun findNext(): Boolean = editor?.searcher?.gotoNext() == true
    fun findPrevious(): Boolean = editor?.searcher?.gotoPrevious() == true
    fun replaceCurrentMatch(replacement: String) {
        editor?.searcher?.replaceCurrentMatch(replacement)
    }
    fun replaceAllMatches(replacement: String, onDone: () -> Unit = {}) {
        editor?.searcher?.replaceAll(replacement, onDone)
    }
    fun stopSearch() {
        editor?.searcher?.stopSearch()
    }

    fun readFullText(): String? {
        val ed = editor ?: return null
        if (ed.text.length > 2_000_000) return null
        return ed.text.toString()
    }

    fun readSelectedText(): String {
        val ed = editor ?: return ""
        val cursor = ed.cursor
        if (!cursor.isSelected) return ""
        val s = cursor.left.coerceIn(0, ed.text.length)
        val e = cursor.right.coerceIn(s, ed.text.length)
        return ed.text.subSequence(s, e).toString()
    }

    fun canUndo(): Boolean = editor?.canUndo() == true
    fun canRedo(): Boolean = editor?.canRedo() == true
}

@Composable
fun LargeCodeEditor(
    tab: EditorTab,
    session: SoraTabSession?,
    project: AddonProject?,
    settings: StudioSettings,
    issues: List<ValidationIssue>,
    bookmarkedLines: Set<Int>,
    stickyScopeHeader: String?,
    breadcrumb: String,
    quickDocInfo: QuickDocInfo?,
    ghostSuggestion: String?,
    controller: SoraEditorController,
    readOnly: Boolean = false,
    onCursorMetricsChanged: (CursorMetricsSnapshot) -> Unit,
    onContentMutated: (lineCount: Int, canUndo: Boolean, canRedo: Boolean) -> Unit,
    onFirstVisibleLineChanged: (Int) -> Unit,
    onToggleBookmark: (Int) -> Unit,
    onOpenOutline: () -> Unit,
    onOpenLargeSearch: () -> Unit,
    onToggleLargeFileMode: () -> Unit,
    onLoadWindowChunk: (startLine0: Int) -> Unit,
    onAcceptGhost: () -> Unit,
    onDismissGhost: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        SoraTextMateSetup.ensureInitialized(context)
    }

    val jetBrainsTypeface = remember(context) {
        runCatching { ResourcesCompat.getFont(context, R.font.jetbrains_mono) }.getOrNull() ?: Typeface.MONOSPACE
    }

    // Keep ONE stable native CodeEditor instance across recompositions.
    val soraView = remember(context, readOnly) {
        SoraTextMateSetup.ensureInitialized(context)
        CodeEditor(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            isEditable = !readOnly
            isLineNumberEnabled = true
            setPinLineNumber(true)
            setScaleTextSizes(8f, 34f)
            isScalable = true
            typefaceText = jetBrainsTypeface
            typefaceLineNumber = jetBrainsTypeface
            props.apply {
                autoIndent = true
                deleteEmptyLineFast = true
                deleteMultiSpaces = 2
                overScrollEnabled = true
                scrollFling = true
                adjustToSelectionOnResize = true
            }
        }
    }

    if (!readOnly) {
        controller.editor = soraView
    }

    // Release Sora lexer threads, analyzer, and line-index caches cleanly when leaving composition.
    DisposableEffect(soraView) {
        onDispose {
            if (!readOnly && controller.editor === soraView) {
                controller.editor = null
                controller.boundPath = null
            }
            soraView.release()
        }
    }

    val latestCursorCb by rememberUpdatedState(onCursorMetricsChanged)
    val latestMutateCb by rememberUpdatedState(onContentMutated)
    val latestScrollCb by rememberUpdatedState(onFirstVisibleLineChanged)
    var suppressEventsForBind by remember { mutableStateOf(false) }

    // Subscribe Sora event listeners once on the stable CodeEditor instance.
    DisposableEffect(soraView) {
        val contentReceipt = soraView.subscribeEvent(ContentChangeEvent::class.java) { _, _ ->
            if (!suppressEventsForBind && !readOnly) {
                latestMutateCb(
                    soraView.text.lineCount,
                    soraView.canUndo(),
                    soraView.canRedo()
                )
            }
        }
        val selectionReceipt = soraView.subscribeEvent(SelectionChangeEvent::class.java) { ev, _ ->
            if (!suppressEventsForBind) {
                val left = ev.left
                val right = ev.right
                val lineIdx = left.line.coerceIn(0, (soraView.text.lineCount - 1).coerceAtLeast(0))
                val lineStr = runCatching { soraView.text.getLineString(lineIdx) }.getOrDefault("")
                val word = extractWordAtCol(lineStr, left.column)
                latestCursorCb(
                    CursorMetricsSnapshot(
                        line1 = left.line + 1,
                        column1 = left.column + 1,
                        selectionLength = (right.index - left.index).coerceAtLeast(0),
                        selectionStartOffset = left.index,
                        selectionEndOffset = right.index,
                        lineCount = soraView.text.lineCount,
                        wordUnderCursor = word
                    )
                )
            }
        }
        val scrollReceipt = soraView.subscribeEvent(ScrollEvent::class.java) { ev, _ ->
            val firstLine1 = runCatching { (soraView.firstVisibleLine + 1).coerceAtLeast(1) }.getOrDefault(1)
            latestScrollCb(firstLine1)
            session?.scrollX = ev.endX
            session?.scrollY = ev.endY
        }
        onDispose {
            contentReceipt.unsubscribe()
            selectionReceipt.unsubscribe()
            scrollReceipt.unsubscribe()
        }
    }

    // Bind streamed Content object zero-copy whenever tab or documentVersion changes.
    LaunchedEffect(tab.relativePath, tab.documentVersion, session) {
        if (session == null) return@LaunchedEffect
        suppressEventsForBind = true
        try {
            if (soraView.text !== session.content) {
                // effective = true attaches the streamed Content instance directly without copying into a giant String!
                soraView.setText(session.content, true, null)
            }
            if (!readOnly) controller.boundPath = tab.relativePath
            val safeLine0 = (tab.targetLine - 1).coerceIn(0, (soraView.text.lineCount - 1).coerceAtLeast(0))
            if (tab.targetLine > 1) {
                soraView.jumpToLine(safeLine0)
                soraView.setSelection(safeLine0, 0)
            }
            latestCursorCb(
                CursorMetricsSnapshot(
                    line1 = soraView.cursor.leftLine + 1,
                    column1 = soraView.cursor.leftColumn + 1,
                    lineCount = soraView.text.lineCount
                )
            )
        } finally {
            suppressEventsForBind = false
        }
    }

    // Apply language, large-file mode budgets, typography, theme, and editor props reactively.
    val effectiveLargeMode = tab.effectiveLargeFileMode
    LaunchedEffect(
        tab.relativePath,
        tab.fileType,
        project?.id,
        effectiveLargeMode,
        settings.editorTheme,
        settings.accentTheme,
        settings.fontSizeSp,
        settings.lineSpacingMultiplier,
        settings.ligaturesEnabled,
        settings.wordWrap,
        settings.indentGuidesEnabled,
        settings.whitespaceMarkersEnabled
    ) {
        SoraTextMateSetup.applyTheme(soraView, settings.editorTheme, settings.accentTheme)
        val lang = SoraTextMateSetup.createLanguage(
            relativePath = tab.relativePath,
            fileType = tab.fileType,
            project = project,
            largeFileMode = effectiveLargeMode
        )
        soraView.setEditorLanguage(lang)
        soraView.setTextSize(settings.fontSizeSp)
        soraView.setLineSpacing(0f, settings.lineSpacingMultiplier)
        soraView.setFontFeatureSettings(if (settings.ligaturesEnabled) "liga" else "liga 0")
        soraView.setWordwrap(settings.wordWrap && !effectiveLargeMode, true)
        soraView.isHighlightBracketPair = !effectiveLargeMode
        soraView.props.apply {
            highlightMatchingDelimiters = !effectiveLargeMode
            symbolPairAutoCompletion = !effectiveLargeMode
            autoCompletionOnComposing = !effectiveLargeMode
            drawSideBlockLine = settings.indentGuidesEnabled && !effectiveLargeMode
            stickyScroll = !effectiveLargeMode
        }
        soraView.nonPrintablePaintingFlags = if (settings.whitespaceMarkersEnabled && !effectiveLargeMode) {
            CodeEditor.FLAG_DRAW_WHITESPACE_LEADING or
                CodeEditor.FLAG_DRAW_WHITESPACE_TRAILING or
                CodeEditor.FLAG_DRAW_TAB_SAME_AS_SPACE
        } else {
            0
        }
    }

    // Apply diagnostic squiggles cleanly (disabled in Large File Mode).
    LaunchedEffect(issues, effectiveLargeMode, tab.relativePath, tab.documentVersion) {
        val currentSession = session ?: return@LaunchedEffect
        soraView.diagnostics = if (effectiveLargeMode || readOnly) {
            null
        } else {
            SoraFileStreamer.buildDiagnosticsContainer(currentSession.content, issues)
        }
    }

    Column(modifier = modifier.background(MaterialTheme.colorScheme.background)) {
        // Sticky scope + breadcrumb + bookmark bar
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
            modifier = Modifier.fillMaxWidth().clickable { onOpenOutline() }
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    stickyScopeHeader ?: breadcrumb,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (!readOnly) {
                    val isBookmarked = tab.cursorLine in bookmarkedLines
                    IconButton(
                        onClick = { onToggleBookmark(tab.cursorLine) },
                        modifier = Modifier.size(24.dp)
                    ) {
                        Icon(
                            if (isBookmarked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                            contentDescription = "Toggle bookmark line ${tab.cursorLine}",
                            tint = if (isBookmarked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                Text(
                    "Ln ${tab.cursorLine}, Col ${tab.cursorColumn} • ${tab.lineCount}L",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Large File Mode banner + "Enable full features" override + Chunk Pager (if >heap headroom)
        if (tab.isLargeFileMode || tab.effectiveLargeFileMode || session?.isWindowedLargeMode == true) {
            Surface(color = StudioWarning.copy(alpha = 0.14f), modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        when {
                            session?.isWindowedLargeMode == true ->
                                "Paged Window (${formatFileSize(tab.fileSizeBytes)}) L${session.windowStartLine0 + 1}–${session.windowStartLine0 + session.windowLineCount}"
                            tab.effectiveLargeFileMode ->
                                "Large File Mode (${formatFileSize(tab.fileSizeBytes)}) • Wrap/diagnostics off"
                            else ->
                                "Full features enabled (Large file override)"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (session?.isWindowedLargeMode == true) {
                        IconButton(
                            enabled = session.windowStartLine0 > 0,
                            onClick = {
                                val prev = (session.windowStartLine0 - SoraTabSession.WINDOW_LINES).coerceAtLeast(0)
                                onLoadWindowChunk(prev)
                            },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous file chunk", modifier = Modifier.size(16.dp))
                        }
                        IconButton(
                            enabled = session.windowStartLine0 + session.windowLineCount < session.totalLineCount,
                            onClick = {
                                val next = session.windowStartLine0 + SoraTabSession.WINDOW_LINES
                                onLoadWindowChunk(next)
                            },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next file chunk", modifier = Modifier.size(16.dp))
                        }
                    }
                    IconButton(onClick = onOpenLargeSearch, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Search, contentDescription = "Indexed large file search", modifier = Modifier.size(16.dp))
                    }
                    if (session?.isWindowedLargeMode != true) {
                        TextButton(onClick = onToggleLargeFileMode) {
                            Text(
                                if (tab.effectiveLargeFileMode) "Enable full features" else "Large File Mode",
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                }
            }
        }

        // Quick Docs / Parameter Hint bar
        if (quickDocInfo != null && !readOnly && !effectiveLargeMode) {
            Surface(color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)) {
                    Text("${quickDocInfo.symbol}: ${quickDocInfo.signature}", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                    Text(quickDocInfo.summary, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        // Bounded AndroidView container (never inside verticalScroll or LazyColumn).
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                factory = { soraView },
                update = { ed ->
                    ed.isEditable = !readOnly
                },
                modifier = Modifier
                    .fillMaxSize()
                    .testTag(if (readOnly) "sora_split_code_editor" else "sora_code_editor")
            )

            // Inline Ghost Text AI Autocomplete Pill
            if (!ghostSuggestion.isNullOrBlank() && !readOnly && !effectiveLargeMode) {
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

private fun extractWordAtCol(line: String, col: Int): String {
    if (line.isEmpty()) return ""
    var s = col.coerceIn(0, line.length)
    var e = s
    while (s > 0 && (line[s - 1].isLetterOrDigit() || line[s - 1] in "_:.-@")) s--
    while (e < line.length && (line[e].isLetterOrDigit() || line[e] in "_:.-@")) e++
    return line.substring(s, e)
}

private fun formatFileSize(bytes: Long): String = when {
    bytes < 1024 -> "${bytes}B"
    bytes < 1024 * 1024 -> "${bytes / 1024}KB"
    else -> String.format(Locale.US, "%.1fMB", bytes / (1024.0 * 1024.0))
}
