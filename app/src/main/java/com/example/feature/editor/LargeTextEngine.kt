package com.example.feature.editor

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedWriter
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import kotlin.coroutines.coroutineContext

data class LineEditDelta(
    val lineIndex: Int,
    val previousText: String?,
    val newText: String?,
    val kind: Kind
) {
    enum class Kind { REPLACE, INSERT, DELETE }

    val byteWeight: Int
        get() = (previousText?.length ?: 0) + (newText?.length ?: 0) + 64
}

/**
 * Memory-bounded delta undo/redo stack.
 * Stores only modified line deltas instead of cloning full document strings (safe on 10–200 MB files).
 */
class DeltaUndoStack(
    private val maxOps: Int = 200,
    private val maxTotalChars: Int = 2 * 1024 * 1024
) {
    private val undoOps = ArrayDeque<LineEditDelta>()
    private val redoOps = ArrayDeque<LineEditDelta>()
    private var totalChars = 0

    fun record(delta: LineEditDelta) {
        undoOps.addLast(delta)
        redoOps.clear()
        totalChars += delta.byteWeight
        while ((undoOps.size > maxOps || totalChars > maxTotalChars) && undoOps.size > 1) {
            val evicted = undoOps.removeFirst()
            totalChars -= evicted.byteWeight
        }
    }

    fun popUndo(): LineEditDelta? {
        val op = undoOps.removeLastOrNull() ?: return null
        totalChars = (totalChars - op.byteWeight).coerceAtLeast(0)
        redoOps.addLast(op)
        return op
    }

    fun popRedo(): LineEditDelta? {
        val op = redoOps.removeLastOrNull() ?: return null
        undoOps.addLast(op)
        totalChars += op.byteWeight
        return op
    }

    val canUndo: Boolean get() = undoOps.isNotEmpty()
    val canRedo: Boolean get() = redoOps.isNotEmpty()
    fun clear() {
        undoOps.clear()
        redoOps.clear()
        totalChars = 0
    }
}

/**
 * Sparse line-indexed paged document supporting multi-hundred-megabyte files (10 MB / 50 MB / 200 MB+)
 * with minimal heap footprint (~1-3 MB regardless of file size), O(log N) random line seek,
 * sparse in-memory dirty-line overlay, delta undo/redo, and streamed save.
 */
class LargeTextDocument private constructor(
    private val backingFile: File?,
    val fileSizeBytes: Long,
    val isLargeFileMode: Boolean,
    private val checkpointStep: Int,
    private val lineCheckpoints: LongArray,
    initialLineCount: Int,
    private val inMemoryLines: MutableList<String>?
) : Closeable {

    private var raf: RandomAccessFile? = if (backingFile != null && inMemoryLines == null) {
        RandomAccessFile(backingFile, "r")
    } else null

    private val lineCache = object : LinkedHashMap<Int, String>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, String>?): Boolean = size > 600
    }

    // Tracks edited/inserted/deleted lines without rewriting the backing file until save()
    private val dirtyLines = HashMap<Int, String>()
    private val undoStack = DeltaUndoStack()

    var lineCount: Int = initialLineCount.coerceAtLeast(1)
        private set

    val canUndo: Boolean get() = undoStack.canUndo
    val canRedo: Boolean get() = undoStack.canRedo

    @Synchronized
    fun getLine(index: Int, maxCharsPerLine: Int = 8192): String {
        if (index !in 0 until lineCount) return ""
        dirtyLines[index]?.let { return if (it.length > maxCharsPerLine) it.take(maxCharsPerLine) else it }
        inMemoryLines?.getOrNull(index)?.let { return if (it.length > maxCharsPerLine) it.take(maxCharsPerLine) else it }
        lineCache[index]?.let { return if (it.length > maxCharsPerLine) it.take(maxCharsPerLine) else it }

        val reader = raf ?: return ""
        val cpIdx = (index / checkpointStep).coerceIn(0, lineCheckpoints.lastIndex)
        val startOffset = lineCheckpoints[cpIdx]
        var curLine = cpIdx * checkpointStep

        reader.seek(startOffset)
        val buf = ByteArray(8192)
        var pos = startOffset
        val currentLineBytes = ByteArrayCollector()

        while (true) {
            val read = reader.read(buf)
            if (read <= 0) {
                if (curLine == index) {
                    val decoded = currentLineBytes.toUtf8String(maxCharsPerLine)
                    lineCache[index] = decoded
                    return decoded
                }
                return ""
            }
            for (i in 0 until read) {
                val b = buf[i]
                if (b == '\n'.code.toByte()) {
                    if (curLine == index) {
                        val decoded = currentLineBytes.toUtf8String(maxCharsPerLine)
                        lineCache[index] = decoded
                        return decoded
                    }
                    curLine++
                    currentLineBytes.reset()
                } else if (b != '\r'.code.toByte()) {
                    if (curLine == index && currentLineBytes.size < maxCharsPerLine * 4) {
                        currentLineBytes.append(b)
                    }
                }
                pos++
            }
        }
    }

    fun getWindow(startLine: Int, count: Int, maxCharsPerLine: Int = 4096): List<Pair<Int, String>> {
        if (lineCount <= 0) return emptyList()
        val from = startLine.coerceIn(0, lineCount - 1)
        val to = (from + count).coerceAtMost(lineCount)
        val result = ArrayList<Pair<Int, String>>(to - from)
        for (i in from until to) {
            result += i to getLine(i, maxCharsPerLine)
        }
        return result
    }

    @Synchronized
    fun updateLine(lineIndex: Int, newText: String, recordUndo: Boolean = true) {
        if (lineIndex !in 0 until lineCount) return
        val prev = getLine(lineIndex, maxCharsPerLine = Int.MAX_VALUE / 4)
        if (prev == newText) return
        if (recordUndo) {
            undoStack.record(LineEditDelta(lineIndex, prev, newText, LineEditDelta.Kind.REPLACE))
        }
        if (inMemoryLines != null) {
            inMemoryLines[lineIndex] = newText
        } else {
            dirtyLines[lineIndex] = newText
            lineCache[lineIndex] = newText
        }
    }

    @Synchronized
    fun replaceAllInMemoryOrDirty(newFullText: String) {
        if (inMemoryLines != null) {
            val prevSample = inMemoryLines.joinToString("\n")
            if (prevSample.length < 2_000_000) {
                undoStack.record(LineEditDelta(0, prevSample, newFullText, LineEditDelta.Kind.REPLACE))
            }
            inMemoryLines.clear()
            inMemoryLines.addAll(newFullText.split('\n'))
            lineCount = inMemoryLines.size.coerceAtLeast(1)
        }
    }

    @Synchronized
    fun undo(): Int? {
        val op = undoStack.popUndo() ?: return null
        when (op.kind) {
            LineEditDelta.Kind.REPLACE -> {
                val target = op.previousText ?: ""
                if (inMemoryLines != null && target.contains('\n') && op.lineIndex == 0 && op.newText?.contains('\n') == true) {
                    inMemoryLines.clear()
                    inMemoryLines.addAll(target.split('\n'))
                    lineCount = inMemoryLines.size.coerceAtLeast(1)
                } else if (inMemoryLines != null && op.lineIndex in inMemoryLines.indices) {
                    inMemoryLines[op.lineIndex] = target
                } else {
                    dirtyLines[op.lineIndex] = target
                    lineCache[op.lineIndex] = target
                }
            }
            else -> Unit
        }
        return op.lineIndex
    }

    @Synchronized
    fun redo(): Int? {
        val op = undoStack.popRedo() ?: return null
        when (op.kind) {
            LineEditDelta.Kind.REPLACE -> {
                val target = op.newText ?: ""
                if (inMemoryLines != null && target.contains('\n') && op.lineIndex == 0 && op.previousText?.contains('\n') == true) {
                    inMemoryLines.clear()
                    inMemoryLines.addAll(target.split('\n'))
                    lineCount = inMemoryLines.size.coerceAtLeast(1)
                } else if (inMemoryLines != null && op.lineIndex in inMemoryLines.indices) {
                    inMemoryLines[op.lineIndex] = target
                } else {
                    dirtyLines[op.lineIndex] = target
                    lineCache[op.lineIndex] = target
                }
            }
            else -> Unit
        }
        return op.lineIndex
    }

    fun exportFullTextIfSmall(limitBytes: Long = 2 * 1024 * 1024L): String {
        if (inMemoryLines != null) return inMemoryLines.joinToString("\n")
        if (fileSizeBytes > limitBytes) {
            return getWindow(0, 400).joinToString("\n") { it.second }
        }
        val sb = StringBuilder()
        for (i in 0 until lineCount) {
            if (i > 0) sb.append('\n')
            sb.append(getLine(i))
        }
        return sb.toString()
    }

    suspend fun saveToFile(
        targetFile: File,
        lineEnding: String = "\n",
        charset: Charset = StandardCharsets.UTF_8
    ) = withContext(Dispatchers.IO) {
        targetFile.parentFile?.mkdirs()
        if (inMemoryLines != null) {
            BufferedWriter(OutputStreamWriter(FileOutputStream(targetFile), charset), 32768).use { bw ->
                inMemoryLines.forEachIndexed { idx, line ->
                    if (idx > 0) bw.write(lineEnding)
                    bw.write(line)
                }
            }
            return@withContext
        }

        val src = backingFile ?: return@withContext
        val tmp = File(targetFile.parentFile, ".${targetFile.name}.tmp_${System.currentTimeMillis()}")
        BufferedWriter(OutputStreamWriter(FileOutputStream(tmp), charset), 65536).use { bw ->
            src.bufferedReader(charset, 65536).use { br ->
                var idx = 0
                while (true) {
                    coroutineContext.ensureActive()
                    val origLine = br.readLine() ?: break
                    if (idx > 0) bw.write(lineEnding)
                    bw.write(dirtyLines[idx] ?: origLine)
                    idx++
                }
            }
        }
        close()
        if (!tmp.renameTo(targetFile)) {
            tmp.copyTo(targetFile, overwrite = true)
            tmp.delete()
        }
        raf = RandomAccessFile(targetFile, "r")
        dirtyLines.clear()
        lineCache.clear()
    }

    fun searchCancellable(
        query: String,
        useRegex: Boolean = false,
        maxMatches: Int = 500
    ): Flow<List<SearchMatch>> = flow {
        if (query.isBlank()) return@flow
        val regex = if (useRegex) runCatching { Regex(query) }.getOrNull() ?: return@flow else null
        val batch = mutableListOf<SearchMatch>()
        val pathName = backingFile?.name ?: "buffer"

        if (inMemoryLines != null) {
            inMemoryLines.forEachIndexed { idx, line ->
                coroutineContext.ensureActive()
                val range = findRangeInLine(line, query, regex)
                if (range != null) {
                    batch += SearchMatch(pathName, idx + 1, line.trim().take(120), range)
                    if (batch.size >= 25) {
                        emit(batch.toList())
                        batch.clear()
                    }
                    if (idx > maxMatches * 50) return@forEachIndexed
                }
            }
        } else if (backingFile != null && backingFile.exists()) {
            var totalEmitted = 0
            backingFile.bufferedReader(Charsets.UTF_8, 65536).use { br ->
                var idx = 0
                while (totalEmitted < maxMatches) {
                    coroutineContext.ensureActive()
                    val raw = br.readLine() ?: break
                    val line = dirtyLines[idx] ?: raw
                    val range = findRangeInLine(line, query, regex)
                    if (range != null) {
                        batch += SearchMatch(pathName, idx + 1, line.trim().take(120), range)
                        totalEmitted++
                        if (batch.size >= 25) {
                            emit(batch.toList())
                            batch.clear()
                        }
                    }
                    idx++
                }
            }
        }
        if (batch.isNotEmpty()) emit(batch.toList())
    }.flowOn(Dispatchers.IO)

    private fun findRangeInLine(line: String, query: String, regex: Regex?): IntRange? {
        return if (regex != null) {
            regex.find(line)?.range
        } else {
            val pos = line.indexOf(query, ignoreCase = true)
            if (pos >= 0) pos until (pos + query.length) else null
        }
    }

    override fun close() {
        runCatching { raf?.close() }
        raf = null
        lineCache.clear()
    }

    private class ByteArrayCollector {
        private var buf = ByteArray(256)
        var size: Int = 0
            private set

        fun append(b: Byte) {
            if (size == buf.size) buf = buf.copyOf(buf.size * 2)
            buf[size++] = b
        }

        fun reset() { size = 0 }

        fun toUtf8String(maxChars: Int): String {
            if (size == 0) return ""
            val str = String(buf, 0, size, Charsets.UTF_8)
            return if (str.length > maxChars) str.take(maxChars) else str
        }
    }

    companion object {
        const val IN_MEMORY_THRESHOLD_BYTES = 2L * 1024 * 1024 // 2 MB
        const val DEFAULT_CHECKPOINT_STEP = 128

        fun fromString(text: String): LargeTextDocument {
            val lines = text.split('\n').toMutableList()
            val bytes = text.length.toLong()
            return LargeTextDocument(
                backingFile = null,
                fileSizeBytes = bytes,
                isLargeFileMode = bytes > 512 * 1024L,
                checkpointStep = DEFAULT_CHECKPOINT_STEP,
                lineCheckpoints = longArrayOf(0L),
                initialLineCount = lines.size,
                inMemoryLines = lines
            )
        }

        suspend fun openFileStreamed(
            file: File,
            largeFileThresholdBytes: Long = 512 * 1024L,
            checkpointStep: Int = DEFAULT_CHECKPOINT_STEP,
            onProgress: (Float) -> Unit = {}
        ): LargeTextDocument = withContext(Dispatchers.IO) {
            if (!file.exists()) return@withContext fromString("")
            val len = file.length()
            if (len <= IN_MEMORY_THRESHOLD_BYTES) {
                val text = file.readText()
                onProgress(1f)
                val lines = text.split('\n').toMutableList()
                val hasVeryLongLine = lines.any { it.length > 4000 }
                return@withContext LargeTextDocument(
                    backingFile = file,
                    fileSizeBytes = len,
                    isLargeFileMode = len > largeFileThresholdBytes || hasVeryLongLine,
                    checkpointStep = checkpointStep,
                    lineCheckpoints = longArrayOf(0L),
                    initialLineCount = lines.size,
                    inMemoryLines = lines
                )
            }

            // Streamed byte indexing with sparse checkpoints so even 200 MB uses <2 MB RAM
            val checkpoints = ArrayList<Long>(4096).apply { add(0L) }
            var lineCount = 1
            var byteOffset = 0L
            val buf = ByteArray(65536)

            BufferedInputStream(FileInputStream(file), 65536).use { bis ->
                var read: Int
                var lastReported = -1
                while (bis.read(buf).also { read = it } > 0) {
                    coroutineContext.ensureActive()
                    for (i in 0 until read) {
                        if (buf[i] == '\n'.code.toByte()) {
                            if (lineCount % checkpointStep == 0) {
                                checkpoints.add(byteOffset + 1)
                            }
                            lineCount++
                        }
                        byteOffset++
                    }
                    if (len > 0) {
                        val pct = ((byteOffset * 100) / len).toInt()
                        if (pct != lastReported) {
                            lastReported = pct
                            onProgress((byteOffset.toFloat() / len.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                }
            }
            onProgress(1f)

            LargeTextDocument(
                backingFile = file,
                fileSizeBytes = len,
                isLargeFileMode = true,
                checkpointStep = checkpointStep,
                lineCheckpoints = checkpoints.toLongArray(),
                initialLineCount = lineCount,
                inMemoryLines = null
            )
        }
    }
}
