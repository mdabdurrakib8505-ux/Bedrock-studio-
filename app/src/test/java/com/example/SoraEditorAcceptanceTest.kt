package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.database.StudioDatabase
import com.example.core.datastore.SettingsDataStore
import com.example.data.archive.AddonArchiveManager
import com.example.data.validation.AddonValidator
import com.example.data.workspace.ProjectWorkspaceManager
import com.example.feature.editor.SoraFileStreamer
import com.example.feature.editor.SoraTabPool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SoraEditorAcceptanceTest {

    private lateinit var context: Context
    private lateinit var db: StudioDatabase
    private lateinit var archiveManager: AddonArchiveManager

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        val json = Json { ignoreUnknownKeys = true; isLenient = true }
        db = Room.inMemoryDatabaseBuilder(context, StudioDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val settingsStore = SettingsDataStore(context, json)
        val workspaceManager = ProjectWorkspaceManager(context, db.projectDao(), db.filePinDao(), settingsStore, json)
        val validator = AddonValidator(json)
        archiveManager = AddonArchiveManager(context, workspaceManager, validator, settingsStore, json)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun createLargeTestFile(sizeMb: Int, ext: String): File {
        val file = Files.createTempFile("sora_accept_${sizeMb}mb_", ext).toFile()
        val sampleLine = if (ext == ".js") {
            "export function tickTitanBehavior(entity, dt) { const spd = Math.sin(dt) * 0.42; return entity.isValid() ? spd : 0; }\n"
        } else {
            "  \"minecraft:component_entry\": { \"value\": 42, \"script\": \"q.anim_time * 90\", \"enabled\": true },\n"
        }.toByteArray(Charsets.UTF_8)
        val targetBytes = sizeMb.toLong() * 1024L * 1024L
        BufferedOutputStream(FileOutputStream(file), 65536).use { bos ->
            var written = 0L
            while (written + sampleLine.size < targetBytes) {
                bos.write(sampleLine)
                written += sampleLine.size
            }
        }
        return file
    }

    private fun usedHeapMb(): Double {
        System.gc()
        Thread.sleep(25)
        val rt = Runtime.getRuntime()
        return (rt.totalMemory() - rt.freeMemory()) / (1024.0 * 1024.0)
    }

    private fun runSoraLargeFileBenchmark(sizeMb: Int, ext: String) = runBlocking {
        val file = createLargeTestFile(sizeMb, ext)
        try {
            val heapBefore = usedHeapMb()
            val tOpen = System.nanoTime()
            var maxProgress = 0f
            val session = SoraFileStreamer.openStreamed(
                file = file,
                relativePath = "bench/file_${sizeMb}mb$ext",
                onProgress = { if (it > maxProgress) maxProgress = it }
            )
            val openMs = (System.nanoTime() - tOpen) / 1_000_000.0
            val heapAfter = usedHeapMb()
            val heapDeltaMb = (heapAfter - heapBefore).coerceAtLeast(0.0)

            assertTrue("Expected LargeFileMode for ${sizeMb}MB$ext", session.isLargeFileMode)
            assertTrue("Expected progress >= 0.99, got $maxProgress", maxProgress >= 0.99f)
            assertTrue("Heap delta ${heapDeltaMb}MB too high for ${sizeMb}MB$ext", heapDeltaMb < 72.0)

            // Type & scroll/window jump near start & middle, then atomic save
            val initialLines = session.totalLineCount
            assertTrue("Expected > 40k lines, got $initialLines", initialLines > 40_000)

            if (session.isWindowedLargeMode) {
                session.loadWindow(initialLines / 2)
                assertTrue(session.content.lineCount > 10)
            }
            session.content.insert(0, 0, "// SORA_ACCEPTANCE_EDIT\n")
            session.isDirty = true

            val tSave = System.nanoTime()
            val saveRes = SoraFileStreamer.saveAtomically(session, file)
            val saveMs = (System.nanoTime() - tSave) / 1_000_000.0
            assertTrue("Save failed: ${saveRes.exceptionOrNull()?.message}", saveRes.isSuccess)
            assertTrue(!session.isDirty)

            println(
                "[SORA ${sizeMb}MB$ext] windowed=${session.isWindowedLargeMode}, lines=$initialLines, " +
                    "open=${"%.1f".format(openMs)}ms, save=${"%.1f".format(saveMs)}ms, heapDelta=${"%.2f".format(heapDeltaMb)}MB"
            )
            session.closeResources()
        } finally {
            file.delete()
        }
    }

    @Test
    fun `benchmark 10MB JSON open edit and atomic save in Sora`() {
        runSoraLargeFileBenchmark(10, ".json")
    }

    @Test
    fun `benchmark 50MB JS open edit and atomic save in Sora`() {
        runSoraLargeFileBenchmark(50, ".js")
    }

    @Test
    fun `benchmark 200MB JSON streamed open window seek and atomic save in Sora`() {
        runSoraLargeFileBenchmark(200, ".json")
    }

    @Test
    fun `streamed file open can be cancelled mid-read cleanly`() = runBlocking {
        val file = createLargeTestFile(25, ".json")
        try {
            var sawCancellation = false
            val job = async {
                SoraFileStreamer.loadContentFromFileStreamed(file) { pct ->
                    if (pct >= 0.15f) throw CancellationException("User cancelled")
                }
            }
            try {
                job.await()
            } catch (_: CancellationException) {
                sawCancellation = true
            }
            assertTrue("Expected CancellationException on mid-stream abort", sawCancellation)
        } finally {
            file.delete()
        }
    }

    @Test
    fun `saf archive streamed import reports progress and supports cancel`() {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            val payload = ByteArray(16384) { (it % 97 + 32).toByte() }
            for (i in 0 until 20) {
                zos.putNextEntry(ZipEntry("pack_rp/textures/entity/tile_$i.png"))
                zos.write(payload)
                zos.closeEntry()
            }
        }
        val dest = Files.createTempDirectory("saf_import_bench").toFile()
        try {
            var lastEntryCount = 0
            val cancelFlag = AtomicBoolean(false)
            var aborted = false
            try {
                archiveManager.unzipSafely(
                    input = ByteArrayInputStream(baos.toByteArray()),
                    destDir = dest,
                    isCancelled = { cancelFlag.get() },
                    onProgress = { prog ->
                        lastEntryCount = prog.processedEntries
                        if (prog.processedEntries >= 5) {
                            cancelFlag.set(true)
                        }
                    }
                )
            } catch (_: IOException) {
                aborted = true
            }
            assertTrue("Expected streamed import to abort on cancel", aborted)
            assertEquals(5, lastEntryCount)
        } finally {
            dest.deleteRecursively()
        }
    }

    @Test
    fun `opening and closing 30 tabs bounds LRU pool and leaks zero sessions`() = runBlocking {
        val dir = Files.createTempDirectory("sora_30_tabs").toFile()
        val pool = SoraTabPool(maxCachedSessions = 5)
        val evictedPaths = mutableListOf<String>()
        pool.onEvict = { evictedPaths += it.relativePath }

        try {
            val heapStart = usedHeapMb()
            for (i in 0 until 30) {
                val rel = "bp/scripts/mod_$i.js"
                val f = File(dir, "mod_$i.js").apply {
                    writeText("export const index = $i;\n".repeat(40))
                }
                val session = SoraFileStreamer.openStreamed(f, rel)
                pool.put(session)
                assertTrue("Live pool exceeded cap: ${pool.liveCount()}", pool.liveCount() <= 5)
            }
            assertEquals(5, pool.liveCount())
            assertEquals(25, pool.evictedCount)
            assertEquals(25, evictedPaths.size)
            assertNotNull(pool.get("bp/scripts/mod_29.js"))

            // Close remaining 5 tabs
            pool.activePaths().forEach { path -> pool.remove(path) }
            assertEquals(0, pool.liveCount())
            pool.clearAll()

            val heapEnd = usedHeapMb()
            val delta = (heapEnd - heapStart).coerceAtLeast(0.0)
            println("[SORA 30-TAB LRU] evicted=${pool.evictedCount}, live=${pool.liveCount()}, heapDelta=${"%.2f".format(delta)}MB")
            assertTrue("30-tab cycle leaked too much heap: ${delta}MB", delta < 30.0)
        } finally {
            dir.deleteRecursively()
        }
    }
}
