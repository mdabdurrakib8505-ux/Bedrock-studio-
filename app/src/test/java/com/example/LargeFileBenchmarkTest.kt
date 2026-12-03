package com.example

import com.example.feature.editor.LargeTextDocument
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files

@RunWith(JUnit4::class)
class LargeFileBenchmarkTest {

    private fun createRepeatingLineFile(targetBytes: Long, tag: String): File {
        val file = Files.createTempFile("bedrock_bench_${tag}_", ".json").toFile()
        val sampleLine = "  \"minecraft:entry_000000\": { \"damage\": 42, \"loot_table\": \"loot_tables/entities/titan.json\", \"enabled\": true },\n"
            .toByteArray(Charsets.UTF_8)
        BufferedOutputStream(FileOutputStream(file), 65536).use { bos ->
            var written = 0L
            while (written + sampleLine.size < targetBytes) {
                bos.write(sampleLine)
                written += sampleLine.size
            }
            val remaining = (targetBytes - written).toInt().coerceAtLeast(0)
            if (remaining > 1) {
                bos.write("// END".padEnd(remaining - 1, '_').toByteArray(Charsets.UTF_8))
                bos.write('\n'.code)
            }
        }
        return file
    }

    private fun usedHeapMb(): Double {
        System.gc()
        Thread.sleep(20)
        val rt = Runtime.getRuntime()
        return (rt.totalMemory() - rt.freeMemory()) / (1024.0 * 1024.0)
    }

    private fun runBenchmarkForSize(sizeMb: Int) = runBlocking {
        val targetBytes = sizeMb.toLong() * 1024L * 1024L
        val file = createRepeatingLineFile(targetBytes, "${sizeMb}mb")
        try {
            val heapBefore = usedHeapMb()
            val tOpenStart = System.nanoTime()
            var lastProgress = 0f
            val doc = LargeTextDocument.openFileStreamed(file) { pct ->
                lastProgress = pct
            }
            val openMs = (System.nanoTime() - tOpenStart) / 1_000_000.0
            val heapAfter = usedHeapMb()
            val heapDeltaMb = (heapAfter - heapBefore).coerceAtLeast(0.0)

            assertTrue("Expected LargeFileMode for ${sizeMb}MB", doc.isLargeFileMode)
            assertTrue("Expected progress=1.0, was $lastProgress", lastProgress >= 0.99f)
            assertTrue("Expected many lines for ${sizeMb}MB", doc.lineCount > 50_000)
            assertTrue(
                "Heap delta for ${sizeMb}MB too high: ${heapDeltaMb}MB",
                heapDeltaMb < 48.0
            )

            // Random access seek near start, middle, and EOF
            val tSeekStart = System.nanoTime()
            val headWindow = doc.getWindow(0, 15)
            val midWindow = doc.getWindow(doc.lineCount / 2, 15)
            val tailWindow = doc.getWindow((doc.lineCount - 20).coerceAtLeast(0), 15)
            val seekMs = (System.nanoTime() - tSeekStart) / 1_000_000.0

            assertEquals(15, headWindow.size)
            assertEquals(15, midWindow.size)
            assertEquals(15, tailWindow.size)
            assertTrue(tailWindow.first().second.contains("minecraft:entry_"))

            // Edit near EOF + delta undo/redo + streamed save
            val editIdx = (doc.lineCount - 5).coerceAtLeast(0)
            val originalLine = doc.getLine(editIdx)
            doc.updateLine(editIdx, "// EDITED_NEAR_EOF")
            assertEquals("// EDITED_NEAR_EOF", doc.getLine(editIdx))
            assertTrue(doc.canUndo)

            doc.undo()
            assertEquals(originalLine, doc.getLine(editIdx))
            assertTrue(doc.canRedo)

            doc.redo()
            assertEquals("// EDITED_NEAR_EOF", doc.getLine(editIdx))

            doc.saveToFile(file)
            assertEquals("// EDITED_NEAR_EOF", doc.getLine(editIdx))

            // Streamed cancellable search stopping after first batch
            var batches = 0
            try {
                doc.searchCancellable("minecraft:entry_").take(1).collect { batch ->
                    batches++
                    assertTrue(batch.isNotEmpty())
                }
            } catch (_: CancellationException) {
                // Flow.take(1) cancels upstream cleanly
            }
            assertEquals(1, batches)

            println(
                "[BENCH ${sizeMb}MB] lines=${doc.lineCount}, open=${"%.1f".format(openMs)}ms, " +
                    "seek45=${"%.2f".format(seekMs)}ms, heapDelta=${"%.2f".format(heapDeltaMb)}MB"
            )
            doc.close()
        } finally {
            file.delete()
        }
    }

    @Test
    fun `benchmark 10MB file open seek edit undo and cancel search`() {
        runBenchmarkForSize(10)
    }

    @Test
    fun `benchmark 50MB file open seek edit undo and cancel search`() {
        runBenchmarkForSize(50)
    }

    @Test
    fun `benchmark 200MB file open seek edit undo and cancel search`() {
        runBenchmarkForSize(200)
    }
}
