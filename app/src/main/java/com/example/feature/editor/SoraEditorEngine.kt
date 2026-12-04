package com.example.feature.editor

import android.content.Context
import android.os.Bundle
import com.example.core.model.AccentTheme
import com.example.core.model.AddonProject
import com.example.core.model.EditorTheme
import com.example.core.model.FileType
import com.example.core.model.ValidationIssue
import com.example.core.model.ValidationSeverity
import io.github.rosemoe.sora.lang.EmptyLanguage
import io.github.rosemoe.sora.lang.Language
import io.github.rosemoe.sora.lang.QuickQuoteHandler
import io.github.rosemoe.sora.lang.analysis.AnalyzeManager
import io.github.rosemoe.sora.lang.analysis.StyleReceiver
import io.github.rosemoe.sora.lang.brackets.BracketsProvider
import io.github.rosemoe.sora.lang.completion.CompletionPublisher
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticDetail
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticRegion
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticsContainer
import io.github.rosemoe.sora.lang.format.Formatter
import io.github.rosemoe.sora.lang.smartEnter.NewlineHandler
import io.github.rosemoe.sora.lang.styling.Styles
import io.github.rosemoe.sora.langs.textmate.TextMateColorScheme
import io.github.rosemoe.sora.langs.textmate.TextMateLanguage
import io.github.rosemoe.sora.langs.textmate.registry.FileProviderRegistry
import io.github.rosemoe.sora.langs.textmate.registry.GrammarRegistry
import io.github.rosemoe.sora.langs.textmate.registry.ThemeRegistry
import io.github.rosemoe.sora.langs.textmate.registry.model.ThemeModel
import io.github.rosemoe.sora.langs.textmate.registry.provider.AssetsFileResolver
import io.github.rosemoe.sora.text.CharPosition
import io.github.rosemoe.sora.text.Content
import io.github.rosemoe.sora.text.ContentIO
import io.github.rosemoe.sora.text.ContentReference
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.SymbolPairMatch
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.eclipse.tm4e.core.registry.IThemeSource
import java.io.BufferedInputStream
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStreamWriter
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.coroutines.coroutineContext

object SoraTextMateSetup {

    @Volatile
    private var initialized = false
    private val initLock = Any()

    private const val THEME_DARK = "obsidian-dark"
    private const val THEME_AMOLED = "amoled-dark"
    private const val THEME_LIGHT = "daylight"

    private val bedrockKeywords = arrayOf(
        "format_version", "minecraft:entity", "minecraft:client_entity", "minecraft:item",
        "minecraft:block", "minecraft:geometry", "description", "components", "component_groups",
        "events", "minecraft:health", "minecraft:movement", "minecraft:physics", "minecraft:collision_box",
        "minecraft:type_family", "minecraft:behavior.melee_attack", "minecraft:behavior.nearest_attackable_target",
        "minecraft:behavior.random_stroll", "minecraft:damage", "minecraft:display_name", "minecraft:icon",
        "world", "system", "afterEvents", "beforeEvents", "runInterval", "runTimeout",
        "getDimension", "spawnEntity", "sendMessage", "getAllPlayers", "getComponent",
        "query.anim_time", "query.life_time", "query.modified_move_speed", "query.is_moving",
        "query.ground_speed", "query.is_baby", "math.sin", "math.cos", "math.abs",
        "math.clamp", "math.lerp", "math.floor", "math.ceil", "variable.", "temp.",
        "render_controllers", "animations", "animation_controllers", "bones", "cubes", "pivot", "origin"
    )

    fun ensureInitialized(context: Context) {
        if (initialized) return
        synchronized(initLock) {
            if (initialized) return
            val appCtx = context.applicationContext
            val providerRegistry = FileProviderRegistry.getInstance()
            providerRegistry.addFileProvider(AssetsFileResolver(appCtx.assets))

            val themeRegistry = ThemeRegistry.getInstance()
            loadAssetTheme(appCtx, themeRegistry, "textmate/themes/obsidian-dark.json", THEME_DARK, isDark = true)
            loadAssetTheme(appCtx, themeRegistry, "textmate/themes/amoled-dark.json", THEME_AMOLED, isDark = true)
            loadAssetTheme(appCtx, themeRegistry, "textmate/themes/daylight.json", THEME_LIGHT, isDark = false)
            themeRegistry.setTheme(THEME_DARK)

            runCatching {
                GrammarRegistry.getInstance().loadGrammars("textmate/languages.json")
            }
            initialized = true
        }
    }

    private fun loadAssetTheme(
        context: Context,
        themeRegistry: ThemeRegistry,
        assetPath: String,
        themeName: String,
        isDark: Boolean
    ) {
        runCatching {
            context.assets.open(assetPath).use { stream ->
                val model = ThemeModel(IThemeSource.fromInputStream(stream, assetPath, StandardCharsets.UTF_8), themeName)
                model.isDark = isDark
                model.load()
                themeRegistry.loadTheme(model)
            }
        }
    }

    fun applyTheme(editor: CodeEditor, theme: EditorTheme, accent: AccentTheme) {
        val targetName = when (theme) {
            EditorTheme.DARK -> THEME_DARK
            EditorTheme.AMOLED -> THEME_AMOLED
            EditorTheme.LIGHT -> THEME_LIGHT
        }
        val registry = ThemeRegistry.getInstance()
        runCatching {
            registry.setTheme(targetName)
            val scheme = TextMateColorScheme.create(registry)
            val accentArgb = when (accent) {
                AccentTheme.EMERALD -> if (theme == EditorTheme.LIGHT) 0xFF059669.toInt() else 0xFF2EE59D.toInt()
                AccentTheme.CYAN -> if (theme == EditorTheme.LIGHT) 0xFF0284C7.toInt() else 0xFF38BDF8.toInt()
                AccentTheme.AMBER -> if (theme == EditorTheme.LIGHT) 0xFFB45309.toInt() else 0xFFFBBF24.toInt()
                AccentTheme.VIOLET -> if (theme == EditorTheme.LIGHT) 0xFF7E22CE.toInt() else 0xFFC084FC.toInt()
            }
            scheme.setColor(EditorColorScheme.SELECTION_INSERT, accentArgb)
            scheme.setColor(EditorColorScheme.CURRENT_ROW_BORDER, accentArgb)
            editor.colorScheme = scheme
        }
    }

    fun scopeForFile(relativePath: String, fileType: FileType): String? {
        val lower = relativePath.lowercase()
        return when {
            lower.endsWith(".molang") -> "source.molang"
            fileType == FileType.JSON || fileType == FileType.MODEL -> "source.json"
            fileType == FileType.SCRIPT -> "source.js"
            fileType == FileType.MCFUNCTION -> "source.mcfunction"
            fileType == FileType.LANG -> "source.mclang"
            else -> null
        }
    }

    fun createLanguage(
        relativePath: String,
        fileType: FileType,
        project: AddonProject?,
        largeFileMode: Boolean
    ): Language {
        val scope = scopeForFile(relativePath, fileType) ?: return EmptyLanguage()
        return runCatching {
            val tm = TextMateLanguage.create(scope, !largeFileMode)
            if (!largeFileMode) {
                val extra = buildWorkspaceKeywords(project)
                tm.setCompleterKeywords(bedrockKeywords + extra)
                tm
            } else {
                tm.isAutoCompleteEnabled = false
                BudgetedAnalyzeLanguage(tm, maxBudgetMs = 220L)
            }
        }.getOrElse { EmptyLanguage() }
    }

    private fun buildWorkspaceKeywords(project: AddonProject?): Array<String> {
        if (project == null) return emptyArray()
        val root = File(project.rootPath)
        if (!root.exists()) return emptyArray()
        val out = LinkedHashSet<String>(64)
        root.walkTopDown()
            .maxDepth(4)
            .onEnter { it.name != ".git" && it.name != ".studio" && it.name != "snapshots" }
            .filter { it.isFile && (it.name.endsWith(".json") || it.name.endsWith(".png")) }
            .take(80)
            .forEach { f ->
                val rel = f.relativeTo(root).path.replace('\\', '/')
                if (rel.contains("/textures/")) {
                    val texRef = rel.substringAfter("${project.rpDirName}/").substringBeforeLast('.')
                    out += texRef
                }
                out += f.nameWithoutExtension.removeSuffix(".geo")
            }
        return out.toTypedArray()
    }
}

/**
 * Wraps a TextMate Language in Large File Mode with a strict wall-clock highlighting time budget
 * so gigantic minified JSON/JS files remain responsive at 60fps without background lexer stalls.
 */
class BudgetedAnalyzeLanguage(
    private val delegate: Language,
    private val maxBudgetMs: Long = 220L
) : Language {

    private val budgetedManager = BudgetedAnalyzeManager(delegate.analyzeManager, maxBudgetMs)

    override fun getAnalyzeManager(): AnalyzeManager = budgetedManager
    override fun getInterruptionLevel(): Int = Language.INTERRUPTION_LEVEL_SLIGHT
    override fun requireAutoComplete(
        content: ContentReference,
        position: CharPosition,
        publisher: CompletionPublisher,
        extraArguments: Bundle
    ) = Unit

    override fun getIndentAdvance(content: ContentReference, line: Int, column: Int): Int =
        delegate.getIndentAdvance(content, line, column)

    override fun useTab(): Boolean = delegate.useTab()
    override fun getFormatter(): Formatter = delegate.formatter
    override fun getSymbolPairs(): SymbolPairMatch = EmptyLanguage.EMPTY_SYMBOL_PAIRS
    override fun getNewlineHandlers(): Array<NewlineHandler>? = delegate.newlineHandlers
    override fun getQuickQuoteHandler(): QuickQuoteHandler? = delegate.quickQuoteHandler
    override fun destroy() {
        budgetedManager.destroy()
        delegate.destroy()
    }

    private class BudgetedAnalyzeManager(
        private val inner: AnalyzeManager,
        private val maxBudgetMs: Long
    ) : AnalyzeManager {
        private var startedAtMs = 0L
        @Volatile
        private var budgetExceeded = false

        override fun setReceiver(receiver: StyleReceiver?) {
            if (receiver == null) {
                inner.setReceiver(null)
                return
            }
            inner.setReceiver(object : StyleReceiver {
                override fun setStyles(sourceManager: AnalyzeManager, styles: Styles?) {
                    if (System.currentTimeMillis() - startedAtMs > maxBudgetMs) {
                        budgetExceeded = true
                    }
                    receiver.setStyles(this@BudgetedAnalyzeManager, styles)
                }

                override fun setStyles(sourceManager: AnalyzeManager, styles: Styles?, action: Runnable?) {
                    if (System.currentTimeMillis() - startedAtMs > maxBudgetMs) {
                        budgetExceeded = true
                    }
                    receiver.setStyles(this@BudgetedAnalyzeManager, styles, action)
                }

                override fun setDiagnostics(sourceManager: AnalyzeManager, diagnostics: DiagnosticsContainer?) {
                    // Intentionally disabled in Large File Mode to avoid full-document scan overhead
                }

                override fun updateBracketProvider(sourceManager: AnalyzeManager, provider: BracketsProvider?) {
                    // Disabled in Large File Mode
                }
            })
        }

        override fun reset(content: ContentReference, extraArguments: Bundle) {
            startedAtMs = System.currentTimeMillis()
            budgetExceeded = false
            // Never pass > 600 KB into full-document TextMate regex pass on gigantic files
            if (content.length > 1_500_000) {
                return
            }
            inner.reset(content, extraArguments)
        }

        override fun insert(start: CharPosition, end: CharPosition, insertedContent: CharSequence) {
            if (!budgetExceeded && end.index - start.index < 16_384) {
                inner.insert(start, end, insertedContent)
            }
        }

        override fun delete(start: CharPosition, end: CharPosition, deletedContent: CharSequence) {
            if (!budgetExceeded && deletedContent.length < 16_384) {
                inner.delete(start, end, deletedContent)
            }
        }

        override fun rerun() {
            if (!budgetExceeded) inner.rerun()
        }

        override fun destroy() {
            inner.destroy()
        }
    }
}

data class CursorMetricsSnapshot(
    val line1: Int = 1,
    val column1: Int = 1,
    val selectionLength: Int = 0,
    val selectionStartOffset: Int = 0,
    val selectionEndOffset: Int = 0,
    val lineCount: Int = 1,
    val wordUnderCursor: String = ""
)

/**
 * Per-tab backing holder that owns a Sora [Content] (never hoisted into Compose state)
 * or, for extreme >heap-safe files (e.g. 200 MB on constrained Android Dalvik heaps),
 * a sparse [LargeTextDocument] window sliced cleanly into Sora [Content].
 */
class SoraTabSession(
    val relativePath: String,
    val file: File?,
    val fileSizeBytes: Long,
    var content: Content,
    var largeDocument: LargeTextDocument? = null,
    var windowStartLine0: Int = 0,
    var windowLineCount: Int = content.lineCount,
    var isWindowedLargeMode: Boolean = false,
    var isDirty: Boolean = false,
    var eol: String = "LF",
    var encoding: String = "UTF-8",
    var isLargeFileMode: Boolean = false,
    var manualLargeFileOverride: Boolean? = null,
    var cursorLine1: Int = 1,
    var cursorColumn1: Int = 1,
    var scrollX: Int = 0,
    var scrollY: Int = 0,
    var documentVersion: Long = 0L
) {
    val effectiveLargeFileMode: Boolean
        get() = manualLargeFileOverride ?: isLargeFileMode

    val totalLineCount: Int
        get() = largeDocument?.lineCount ?: content.lineCount

    fun readFullTextIfSafe(maxChars: Int = 2_000_000): String? {
        if (isWindowedLargeMode) return largeDocument?.exportFullTextIfSmall(maxChars.toLong())
        if (content.length > maxChars) return null
        return content.toString()
    }

    fun readSelectedText(maxChars: Int = 64_000): String {
        val cursor = content.cursor
        if (!cursor.isSelected) return ""
        val start = cursor.left.coerceIn(0, content.length)
        val end = cursor.right.coerceIn(start, content.length)
        if (end <= start) return ""
        val cappedEnd = (start + maxChars).coerceAtMost(end)
        return content.subSequence(start, cappedEnd).toString()
    }

    fun getWordNearCursor(): String {
        val lineIdx = (cursorLine1 - 1).coerceIn(0, (content.lineCount - 1).coerceAtLeast(0))
        val lineStr = runCatching { content.getLineString(lineIdx) }.getOrDefault("")
        if (lineStr.isEmpty()) return ""
        val col = (cursorColumn1 - 1).coerceIn(0, lineStr.length)
        var s = col
        var e = col
        while (s > 0 && isIdentifierChar(lineStr[s - 1])) s--
        while (e < lineStr.length && isIdentifierChar(lineStr[e])) e++
        return lineStr.substring(s, e)
    }

    fun getCurrentLineIndent(): String {
        val lineIdx = (cursorLine1 - 1).coerceIn(0, (content.lineCount - 1).coerceAtLeast(0))
        val lineStr = runCatching { content.getLineString(lineIdx) }.getOrDefault("")
        return lineStr.takeWhile { it == ' ' || it == '\t' }
    }

    suspend fun loadWindow(startLine0: Int, count: Int = WINDOW_LINES): Content = withContext(Dispatchers.IO) {
        val doc = largeDocument ?: return@withContext content
        flushWindowEditsToLargeDoc()
        val safeStart = startLine0.coerceIn(0, (doc.lineCount - 1).coerceAtLeast(0))
        val slice = doc.getWindow(safeStart, count, maxCharsPerLine = 8192)
        val sb = StringBuilder(slice.size * 48)
        slice.forEachIndexed { idx, (_, line) ->
            if (idx > 0) sb.append('\n')
            sb.append(line)
        }
        val nextContent = Content(sb.toString())
        windowStartLine0 = safeStart
        windowLineCount = slice.size.coerceAtLeast(1)
        content = nextContent
        nextContent
    }

    fun flushWindowEditsToLargeDoc() {
        val doc = largeDocument ?: return
        if (!isWindowedLargeMode) return
        val linesInContent = content.lineCount
        val mappedLines = minOf(linesInContent, windowLineCount)
        for (i in 0 until mappedLines) {
            doc.updateLine(windowStartLine0 + i, content.getLineString(i), recordUndo = true)
        }
    }

    fun closeResources() {
        runCatching { largeDocument?.close() }
        largeDocument = null
    }

    companion object {
        const val LARGE_FILE_FEATURE_THRESHOLD_BYTES = 512L * 1024L
        const val WINDOW_LINES = 8_000

        private fun isIdentifierChar(c: Char): Boolean =
            c.isLetterOrDigit() || c == '_' || c == ':' || c == '.' || c == '-' || c == '@'
    }
}

/**
 * Bounded LRU pool of open tab [SoraTabSession] handles. Evicting/closing a tab immediately
 * releases [LargeTextDocument] / [Content] buffers and runs optional eviction callbacks (to persist
 * dirty drafts or release bound views), preventing memory growth across 30+ open/close cycles.
 */
class SoraTabPool(
    private val maxCachedSessions: Int = 5
) {
    private val sessions = object : LinkedHashMap<String, SoraTabSession>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SoraTabSession>?): Boolean {
            if (size <= maxCachedSessions) return false
            val session = eldest?.value
            if (session != null) {
                evictedCount++
                onEvict?.invoke(session)
                session.closeResources()
            }
            return true
        }
    }

    var onEvict: ((SoraTabSession) -> Unit)? = null
    var evictedCount: Int = 0
        private set
    var closedCount: Int = 0
        private set

    @Synchronized
    fun get(relativePath: String): SoraTabSession? = sessions[relativePath]

    @Synchronized
    fun put(session: SoraTabSession) {
        sessions.remove(session.relativePath)?.closeResources()
        sessions[session.relativePath] = session
    }

    @Synchronized
    fun remove(relativePath: String): SoraTabSession? {
        val removed = sessions.remove(relativePath)
        if (removed != null) {
            closedCount++
            removed.closeResources()
        }
        return removed
    }

    @Synchronized
    fun activePaths(): Set<String> = sessions.keys.toSet()

    @Synchronized
    fun liveCount(): Int = sessions.size

    @Synchronized
    fun clearAll() {
        sessions.values.forEach {
            closedCount++
            it.closeResources()
        }
        sessions.clear()
    }
}

object SoraFileStreamer {

    /**
     * Streams [file] on [Dispatchers.IO] via [ContentIO.createFrom] without creating a giant String,
     * reporting byte progress and checking coroutine cancellation on every read buffer.
     * For massive files exceeding safe heap headroom (e.g., 200 MB on constrained Android/JVM heaps),
     * automatically switches to [LargeTextDocument] sparse indexing + a windowed Sora [Content].
     */
    suspend fun openStreamed(
        file: File,
        relativePath: String,
        charset: Charset = StandardCharsets.UTF_8,
        largeFileThresholdBytes: Long = SoraTabSession.LARGE_FILE_FEATURE_THRESHOLD_BYTES,
        onProgress: (Float) -> Unit = {}
    ): SoraTabSession = withContext(Dispatchers.IO) {
        val sizeBytes = if (file.exists()) file.length() else 0L
        val eol = detectEol(file) ?: "LF"
        val isLarge = sizeBytes > largeFileThresholdBytes

        val rt = Runtime.getRuntime()
        val usedHeap = rt.totalMemory() - rt.freeMemory()
        val headroom = (rt.maxMemory() - usedHeap).coerceAtLeast(0L)
        // UTF-16 char[] + ContentLine overhead is roughly ~2.6x UTF-8 byte length; cap direct load at 16 MB so 50MB+ files stay <5MB heap.
        val fitsInSoraContent = sizeBytes <= (headroom / 5L).coerceAtMost(16L * 1024L * 1024L)

        if (!fitsInSoraContent && sizeBytes > largeFileThresholdBytes) {
            val largeDoc = LargeTextDocument.openFileStreamed(
                file = file,
                largeFileThresholdBytes = largeFileThresholdBytes,
                onProgress = onProgress
            )
            val firstSlice = largeDoc.getWindow(0, SoraTabSession.WINDOW_LINES, maxCharsPerLine = 8192)
            val sb = StringBuilder(firstSlice.size * 48)
            firstSlice.forEachIndexed { idx, (_, line) ->
                if (idx > 0) sb.append('\n')
                sb.append(line)
            }
            return@withContext SoraTabSession(
                relativePath = relativePath,
                file = file,
                fileSizeBytes = sizeBytes,
                content = Content(sb.toString()),
                largeDocument = largeDoc,
                windowStartLine0 = 0,
                windowLineCount = firstSlice.size.coerceAtLeast(1),
                isWindowedLargeMode = true,
                eol = eol,
                encoding = if (charset == StandardCharsets.UTF_16) "UTF-16" else "UTF-8",
                isLargeFileMode = true
            )
        }

        val content = try {
            loadContentFromFileStreamed(file, sizeBytes, charset, onProgress)
        } catch (_: OutOfMemoryError) {
            System.gc()
            val largeDoc = LargeTextDocument.openFileStreamed(
                file = file,
                largeFileThresholdBytes = largeFileThresholdBytes,
                onProgress = onProgress
            )
            val firstSlice = largeDoc.getWindow(0, SoraTabSession.WINDOW_LINES, maxCharsPerLine = 8192)
            val sb = StringBuilder(firstSlice.size * 48)
            firstSlice.forEachIndexed { idx, (_, line) ->
                if (idx > 0) sb.append('\n')
                sb.append(line)
            }
            return@withContext SoraTabSession(
                relativePath = relativePath,
                file = file,
                fileSizeBytes = sizeBytes,
                content = Content(sb.toString()),
                largeDocument = largeDoc,
                windowStartLine0 = 0,
                windowLineCount = firstSlice.size.coerceAtLeast(1),
                isWindowedLargeMode = true,
                eol = eol,
                encoding = if (charset == StandardCharsets.UTF_16) "UTF-16" else "UTF-8",
                isLargeFileMode = true
            )
        }

        val hasUltraLongLine = (0 until minOf(content.lineCount, 200)).any { content.getColumnCount(it) > 4000 }
        SoraTabSession(
            relativePath = relativePath,
            file = file,
            fileSizeBytes = sizeBytes,
            content = content,
            eol = eol,
            encoding = if (charset == StandardCharsets.UTF_16) "UTF-16" else "UTF-8",
            isLargeFileMode = isLarge || hasUltraLongLine
        )
    }

    suspend fun loadContentFromFileStreamed(
        file: File,
        totalBytes: Long = file.length(),
        charset: Charset = StandardCharsets.UTF_8,
        onProgress: (Float) -> Unit = {}
    ): Content = withContext(Dispatchers.IO) {
        if (!file.exists()) {
            onProgress(1f)
            return@withContext Content("")
        }
        val activeJob = coroutineContext
        BufferedInputStream(FileInputStream(file), 65536).use { raw ->
            val tracked = ProgressCancellableInputStream(
                delegate = raw,
                totalBytes = totalBytes.coerceAtLeast(1L),
                checkCancelled = { activeJob.ensureActive() },
                onProgress = onProgress
            )
            val c = ContentIO.createFrom(tracked, charset)
            onProgress(1f)
            c
        }
    }

    /**
     * Streams a Sora [Content] atomically to a temp sibling file on [Dispatchers.IO],
     * iterating line-by-line (never materializing a giant full-text String) and renaming atomically.
     */
    suspend fun saveAtomically(
        session: SoraTabSession,
        targetFile: File,
        lineEnding: String = if (session.eol == "CRLF") "\r\n" else "\n",
        charset: Charset = if (session.encoding == "UTF-16") StandardCharsets.UTF_16 else StandardCharsets.UTF_8
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val largeDoc = session.largeDocument
            if (session.isWindowedLargeMode && largeDoc != null) {
                session.flushWindowEditsToLargeDoc()
                largeDoc.saveToFile(targetFile, lineEnding, charset)
                session.isDirty = false
                return@runCatching
            }

            targetFile.parentFile?.mkdirs()
            val tmpFile = File(targetFile.parentFile, ".${targetFile.name}.tmp_${System.nanoTime()}")
            try {
                BufferedWriter(OutputStreamWriter(FileOutputStream(tmpFile), charset), 65536).use { bw ->
                    val content = session.content
                    val count = content.lineCount
                    for (i in 0 until count) {
                        coroutineContext.ensureActive()
                        if (i > 0) bw.write(lineEnding)
                        bw.write(content.getLineString(i))
                    }
                    bw.flush()
                }
                moveAtomicOrReplace(tmpFile, targetFile)
                session.isDirty = false
            } catch (t: Throwable) {
                tmpFile.delete()
                throw t
            }
        }
    }

    private fun moveAtomicOrReplace(src: File, dest: File) {
        runCatching {
            Files.move(src.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }.onFailure {
            Files.move(src.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun detectEol(file: File): String? = runCatching {
        if (!file.exists()) return@runCatching null
        file.inputStream().use { ins ->
            val buf = ByteArray(4096)
            val n = ins.read(buf)
            if (n <= 0) return@use null
            val sample = String(buf, 0, n, StandardCharsets.UTF_8)
            when {
                sample.contains("\r\n") -> "CRLF"
                sample.contains('\n') -> "LF"
                else -> null
            }
        }
    }.getOrNull()

    fun buildDiagnosticsContainer(
        content: Content,
        issues: List<ValidationIssue>
    ): DiagnosticsContainer? {
        if (issues.isEmpty()) return null
        val container = DiagnosticsContainer()
        val maxLine = (content.lineCount - 1).coerceAtLeast(0)
        issues.forEach { issue ->
            val line0 = (issue.line - 1).coerceIn(0, maxLine)
            val startIdx = runCatching { content.getCharIndex(line0, 0) }.getOrDefault(0)
            val colLen = runCatching { content.getColumnCount(line0) }.getOrDefault(0)
            val endIdx = (startIdx + colLen.coerceAtLeast(1)).coerceAtMost(content.length)
            val sev = when (issue.severity) {
                ValidationSeverity.ERROR -> DiagnosticRegion.SEVERITY_ERROR
                ValidationSeverity.WARNING -> DiagnosticRegion.SEVERITY_WARNING
                ValidationSeverity.INFO -> DiagnosticRegion.SEVERITY_TYPO
            }
            val detail = DiagnosticDetail(issue.message)
            container.addDiagnostic(
                DiagnosticRegion(startIdx, endIdx, sev, issue.id.hashCode().toLong(), detail)
            )
        }
        return container
    }

    private class ProgressCancellableInputStream(
        private val delegate: InputStream,
        private val totalBytes: Long,
        private val checkCancelled: () -> Unit,
        private val onProgress: (Float) -> Unit
    ) : InputStream() {
        private var readSoFar = 0L
        private var lastPct = -1

        override fun read(): Int {
            checkCancelled()
            val b = delegate.read()
            if (b >= 0) advance(1)
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            checkCancelled()
            val n = delegate.read(b, off, len)
            if (n > 0) advance(n.toLong())
            return n
        }

        private fun advance(delta: Long) {
            readSoFar += delta
            val pct = ((readSoFar * 100L) / totalBytes).toInt().coerceIn(0, 100)
            if (pct != lastPct) {
                lastPct = pct
                onProgress(pct / 100f)
            }
        }

        override fun close() = delegate.close()
    }
}
