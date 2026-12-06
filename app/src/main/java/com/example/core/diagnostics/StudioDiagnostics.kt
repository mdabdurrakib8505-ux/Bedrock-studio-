package com.example.core.diagnostics

import android.content.Context
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.StrictMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class MainThreadStallEvent(
    val timestampMs: Long,
    val durationMs: Long,
    val screen: String,
    val probableCause: String,
    val topFrames: List<String>
)

data class TouchTraceEvent(
    val timestampMs: Long,
    val screen: String,
    val target: String,
    val dispatchLatencyMs: Long
)

data class MemorySample(
    val timestampMs: Long,
    val heapUsedMb: Float,
    val heapMaxMb: Float,
    val nativeHeapMb: Float,
    val directBufferMb: Float,
    val activeJobs: Int
)

data class DiagnosticsSnapshot(
    val currentScreen: String = "Projects",
    val recompositionsByScreen: Map<String, Long> = emptyMap(),
    val mainThreadStalls: List<MainThreadStallEvent> = emptyList(),
    val recentTouches: List<TouchTraceEvent> = emptyList(),
    val memoryHistory: List<MemorySample> = emptyList(),
    val activeJobs: List<String> = emptyList(),
    val activeCollectors: Int = 0,
    val glVbos: Int = 0,
    val glEbos: Int = 0,
    val glTextures: Int = 0,
    val glVaos: Int = 0,
    val activeWebViews: Int = 0,
    val activeBitmaps: Int = 0,
    val directBufferBytes: Long = 0L,
    val potentialRetainedObjects: List<String> = emptyList(),
    val watchdogRunning: Boolean = false,
    val strictModeEnabled: Boolean = false,
    val maxObservedStallMs: Long = 0L,
    val trimEventsCount: Int = 0
)

/**
 * Process-wide observability & recovery registry for Bedrock Studio.
 * Zero-allocation in hot draw/recomposition paths; bounded ring buffers only.
 */
object StudioDiagnostics {
    private const val MAX_STALL_EVENTS = 50
    private const val MAX_TOUCH_EVENTS = 40
    private const val MAX_MEM_SAMPLES = 120
    const val DEFAULT_STALL_THRESHOLD_MS = 200L

    private val lock = Any()
    private val diagScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    var currentScreen: String = "Projects"

    private val recomposeMap = ConcurrentHashMap<String, AtomicLong>()
    private val activeJobNames = ConcurrentHashMap<String, Int>()
    private val collectorsCount = AtomicInteger(0)

    private val glVboCount = AtomicInteger(0)
    private val glEboCount = AtomicInteger(0)
    private val glTextureCount = AtomicInteger(0)
    private val glVaoCount = AtomicInteger(0)
    private val webViewCount = AtomicInteger(0)
    private val bitmapCount = AtomicInteger(0)
    private val directBufferBytes = AtomicLong(0L)
    private val trimEventsCount = AtomicInteger(0)
    private val maxObservedStallMs = AtomicLong(0L)

    private val stallBuffer = ArrayDeque<MainThreadStallEvent>(MAX_STALL_EVENTS)
    private val touchBuffer = ArrayDeque<TouchTraceEvent>(MAX_TOUCH_EVENTS)
    private val memoryHistory = ArrayDeque<MemorySample>(MAX_MEM_SAMPLES)

    val uiResetHandlers = ConcurrentHashMap<String, () -> Unit>()
    val workerRestartHandlers = ConcurrentHashMap<String, () -> Unit>()
    val cacheTrimHandlers = ConcurrentHashMap<String, (Int) -> Unit>()

    // WeakReference leak watcher (lightweight complement to StrictMode without external dependencies)
    private val refQueue = ReferenceQueue<Any>()
    private val watchedRefs = ConcurrentHashMap<WeakReference<Any>, Pair<String, Long>>()

    private val watchdogRunning = AtomicBoolean(false)
    private var watchdogThread: Thread? = null
    @Volatile
    private var strictModeActive = false

    private val _snapshotFlow = MutableStateFlow(DiagnosticsSnapshot())
    val snapshotFlow: StateFlow<DiagnosticsSnapshot> = _snapshotFlow.asStateFlow()

    @JvmStatic
    fun installStrictModeIfDebug(isDebug: Boolean) {
        if (!isDebug || isRunningUnderRobolectric()) {
            strictModeActive = false
            return
        }
        runCatching {
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy.Builder()
                    .detectDiskReads()
                    .detectDiskWrites()
                    .detectNetwork()
                    .penaltyLog()
                    .build()
            )
            StrictMode.setVmPolicy(
                StrictMode.VmPolicy.Builder()
                    .detectLeakedClosableObjects()
                    .detectActivityLeaks()
                    .penaltyLog()
                    .build()
            )
            strictModeActive = true
        }
    }

    @JvmStatic
    fun startWatchdog(thresholdMs: Long = DEFAULT_STALL_THRESHOLD_MS) {
        if (isRunningUnderRobolectric()) {
            // In Robolectric unit tests Looper doesn't run a real background scheduler unless pumped manually;
            // still record initial memory sample without spawning rogue sleeping daemon threads.
            sampleMemoryNow()
            refreshSnapshot()
            return
        }
        if (!watchdogRunning.compareAndSet(false, true)) return

        val mainLooper = Looper.getMainLooper()
        val mainHandler = Handler(mainLooper)
        val t = Thread({
            var memTick = 0
            while (watchdogRunning.get() && !Thread.currentThread().isInterrupted) {
                val handled = AtomicBoolean(false)
                val dispatchedAt = android.os.SystemClock.uptimeMillis()
                mainHandler.post { handled.set(true) }

                try {
                    Thread.sleep(thresholdMs)
                } catch (_: InterruptedException) {
                    break
                }

                if (!handled.get() && watchdogRunning.get()) {
                    val waitStart = dispatchedAt
                    val frames = runCatching {
                        mainLooper.thread.stackTrace
                            .take(12)
                            .map { "${it.className.substringAfterLast('.')}.${it.methodName}(:${it.lineNumber})" }
                    }.getOrDefault(emptyList())
                    val elapsed = (android.os.SystemClock.uptimeMillis() - waitStart).coerceAtLeast(thresholdMs)
                    recordStall(
                        durationMs = elapsed,
                        screen = currentScreen,
                        frames = frames
                    )
                    // Back off slightly until main thread catches up
                    try {
                        Thread.sleep(250L)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
                memTick++
                if (memTick >= 10) {
                    memTick = 0
                    sampleMemoryNow()
                    refreshSnapshot()
                }
            }
        }, "BedrockStudio-Watchdog").apply {
            isDaemon = true
            start()
        }
        watchdogThread = t
        sampleMemoryNow()
        refreshSnapshot()
    }

    @JvmStatic
    fun stopWatchdog() {
        watchdogRunning.set(false)
        watchdogThread?.interrupt()
        watchdogThread = null
    }

    fun recordRecomposition(screen: String) {
        recomposeMap.getOrPut(screen) { AtomicLong(0L) }.incrementAndGet()
    }

    fun recordTouch(screen: String, target: String, dispatchLatencyMs: Long) {
        val ev = TouchTraceEvent(
            timestampMs = System.currentTimeMillis(),
            screen = screen,
            target = target.take(48),
            dispatchLatencyMs = dispatchLatencyMs.coerceAtLeast(0L)
        )
        synchronized(lock) {
            if (touchBuffer.size >= MAX_TOUCH_EVENTS) touchBuffer.removeFirst()
            touchBuffer.addLast(ev)
        }
    }

    fun recordStall(durationMs: Long, screen: String = currentScreen, frames: List<String> = emptyList()) {
        val cause = classifyCause(frames)
        val ev = MainThreadStallEvent(
            timestampMs = System.currentTimeMillis(),
            durationMs = durationMs,
            screen = screen,
            probableCause = cause,
            topFrames = frames.take(10)
        )
        var prev = maxObservedStallMs.get()
        while (durationMs > prev && !maxObservedStallMs.compareAndSet(prev, durationMs)) {
            prev = maxObservedStallMs.get()
        }
        synchronized(lock) {
            if (stallBuffer.size >= MAX_STALL_EVENTS) stallBuffer.removeFirst()
            stallBuffer.addLast(ev)
        }
        refreshSnapshot()
    }

    private fun classifyCause(frames: List<String>): String {
        val joined = frames.joinToString("\n")
        return when {
            joined.contains("File", true) || joined.contains("InputStream", true) ||
                joined.contains("walkTopDown", true) || joined.contains("ZipInputStream", true) ->
                "Disk/File IO on main thread"
            joined.contains("SQLite", true) || joined.contains("Room", true) ->
                "Database query/lock on main thread"
            joined.contains("Json", true) || joined.contains("Gson", true) || joined.contains("ModelParser", true) ->
                "Heavy JSON parsing on main thread"
            joined.contains("Compose", true) || joined.contains("Measure", true) || joined.contains("Recomposer", true) ->
                "Heavy Compose layout/recomposition"
            joined.contains("WebView", true) || joined.contains("Chromium", true) ->
                "WebView startup/JS bridge"
            joined.contains("Bitmap", true) || joined.contains("GL", true) ->
                "Bitmap decode / GL upload"
            joined.isBlank() -> "Main thread blocked / GC pause"
            else -> "Main thread work (${frames.firstOrNull()?.substringBefore('(') ?: "unknown"})"
        }
    }

    fun trackJob(name: String) {
        activeJobNames.compute(name) { _, cur -> (cur ?: 0) + 1 }
    }

    fun finishJob(name: String) {
        activeJobNames.compute(name) { _, cur ->
            val next = (cur ?: 1) - 1
            if (next <= 0) null else next
        }
    }

    fun trackJob(name: String, job: Job): Job {
        trackJob(name)
        job.invokeOnCompletion { err ->
            finishJob(name)
            if (err != null && err !is CancellationException) {
                recordStall(0L, currentScreen, listOf("AsyncFailure[$name]: ${err.javaClass.simpleName}: ${err.message}"))
            }
        }
        return job
    }

    fun incrementCollector() { collectorsCount.incrementAndGet() }
    fun decrementCollector() { collectorsCount.updateAndGet { (it - 1).coerceAtLeast(0) } }

    fun setGlHandles(vbos: Int, ebos: Int, textures: Int, vaos: Int) {
        glVboCount.set(vbos.coerceAtLeast(0))
        glEboCount.set(ebos.coerceAtLeast(0))
        glTextureCount.set(textures.coerceAtLeast(0))
        glVaoCount.set(vaos.coerceAtLeast(0))
    }

    fun setDirectBufferBytes(bytes: Long) {
        directBufferBytes.set(bytes.coerceAtLeast(0L))
    }

    fun incrementWebView() { webViewCount.incrementAndGet() }
    fun decrementWebView() { webViewCount.updateAndGet { (it - 1).coerceAtLeast(0) } }

    fun incrementBitmap() { bitmapCount.incrementAndGet() }
    fun decrementBitmap() { bitmapCount.updateAndGet { (it - 1).coerceAtLeast(0) } }

    fun watchForLeak(target: Any, label: String) {
        drainRefQueue()
        if (watchedRefs.size > 512) {
            val oldest = watchedRefs.entries.sortedBy { it.value.second }.take(watchedRefs.size - 400)
            oldest.forEach { watchedRefs.remove(it.key) }
        }
        watchedRefs[WeakReference(target, refQueue)] = label to System.currentTimeMillis()
    }

    private fun drainRefQueue() {
        while (true) {
            val polled = refQueue.poll() ?: break
            watchedRefs.remove(polled)
        }
    }

    fun sampleMemoryNow(): MemorySample {
        drainRefQueue()
        val rt = Runtime.getRuntime()
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024f * 1024f)
        val maxMb = rt.maxMemory() / (1024f * 1024f)
        val nativeMb = runCatching { Debug.getNativeHeapAllocatedSize() / (1024f * 1024f) }.getOrDefault(0f)
        val directMb = directBufferBytes.get() / (1024f * 1024f)
        val activeJobs = activeJobNames.values.sum()
        val sample = MemorySample(
            timestampMs = System.currentTimeMillis(),
            heapUsedMb = usedMb,
            heapMaxMb = maxMb,
            nativeHeapMb = nativeMb,
            directBufferMb = directMb,
            activeJobs = activeJobs
        )
        synchronized(lock) {
            if (memoryHistory.size >= MAX_MEM_SAMPLES) memoryHistory.removeFirst()
            memoryHistory.addLast(sample)
        }
        return sample
    }

    fun refreshSnapshot(): DiagnosticsSnapshot {
        drainRefQueue()
        val now = System.currentTimeMillis()
        val staleWatchers = watchedRefs.values
            .filter { (_, ts) -> now - ts > 10_000L }
            .map { (lbl, ts) -> "$lbl (${(now - ts) / 1000L}s)" }
            .take(16)

        val snap = synchronized(lock) {
            DiagnosticsSnapshot(
                currentScreen = currentScreen,
                recomposionsSnapshot().let { it },
                mainThreadStalls = stallBuffer.toList().asReversed(),
                recentTouches = touchBuffer.toList().asReversed(),
                memoryHistory = memoryHistory.toList(),
                activeJobs = activeJobNames.entries.map { "${it.key} (${it.value})" }.sorted(),
                activeCollectors = collectorsCount.get(),
                glVbos = glVboCount.get(),
                glEbos = glEboCount.get(),
                glTextures = glTextureCount.get(),
                glVaos = glVaoCount.get(),
                activeWebViews = webViewCount.get(),
                activeBitmaps = bitmapCount.get(),
                directBufferBytes = directBufferBytes.get(),
                potentialRetainedObjects = staleWatchers,
                watchdogRunning = watchdogRunning.get(),
                strictModeEnabled = strictModeActive,
                maxObservedStallMs = maxObservedStallMs.get(),
                trimEventsCount = trimEventsCount.get()
            )
        }
        _snapshotFlow.value = snap
        return snap
    }

    private fun recomposionsSnapshot(): Map<String, Long> =
        recomposeMap.entries.associate { it.key to it.value.get() }.toSortedMap()

    fun registerUiResetHandler(key: String, handler: () -> Unit) {
        uiResetHandlers[key] = handler
    }

    fun registerWorkerRestartHandler(key: String, handler: () -> Unit) {
        workerRestartHandlers[key] = handler
    }

    fun registerCacheTrimHandler(key: String, handler: (Int) -> Unit) {
        cacheTrimHandlers[key] = handler
    }

    fun resetUiState(): Int {
        var invoked = 0
        uiResetHandlers.values.forEach { h ->
            runCatching { h.invoke(); invoked++ }
        }
        refreshSnapshot()
        return invoked
    }

    fun restartBackgroundWorkers(): Int {
        var invoked = 0
        workerRestartHandlers.values.forEach { h ->
            runCatching { h.invoke(); invoked++ }
        }
        refreshSnapshot()
        return invoked
    }

    fun onTrimMemory(level: Int) {
        trimEventsCount.incrementAndGet()
        synchronized(lock) {
            while (stallBuffer.size > 20) stallBuffer.removeFirst()
            while (touchBuffer.size > 15) touchBuffer.removeFirst()
            while (memoryHistory.size > 40) memoryHistory.removeFirst()
        }
        cacheTrimHandlers.values.forEach { h -> runCatching { h.invoke(level) } }
        sampleMemoryNow()
        refreshSnapshot()
    }

    fun resetForTest() {
        synchronized(lock) {
            stallBuffer.clear()
            touchBuffer.clear()
            memoryHistory.clear()
        }
        recomposeMap.clear()
        activeJobNames.clear()
        collectorsCount.set(0)
        glVboCount.set(0)
        glEboCount.set(0)
        glTextureCount.set(0)
        glVaoCount.set(0)
        webViewCount.set(0)
        bitmapCount.set(0)
        directBufferBytes.set(0L)
        maxObservedStallMs.set(0L)
        trimEventsCount.set(0)
        watchedRefs.clear()
        _snapshotFlow.value = DiagnosticsSnapshot()
    }

    fun buildRedactedReport(context: Context? = null): String {
        val snap = refreshSnapshot()
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val raw = buildString {
            appendLine("=== Bedrock Studio Diagnostics Report ===")
            appendLine("Generated: ${fmt.format(Date())}")
            context?.let { ctx ->
                val pkgInfo = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0) }.getOrNull()
                appendLine("App: ${ctx.packageName} v${pkgInfo?.versionName ?: "?"} (SDK ${android.os.Build.VERSION.SDK_INT})")
            }
            appendLine("Active Screen: ${snap.currentScreen} | Watchdog=${snap.watchdogRunning} | StrictMode=${snap.strictModeEnabled}")
            val latest = snap.memoryHistory.lastOrNull()
            if (latest != null) {
                appendLine(
                    "Memory: Heap ${String.format(Locale.US, "%.1f", latest.heapUsedMb)}/${String.format(Locale.US, "%.1f", latest.heapMaxMb)} MB | " +
                        "Native ${String.format(Locale.US, "%.1f", latest.nativeHeapMb)} MB | " +
                        "DirectBuf ${String.format(Locale.US, "%.2f", latest.directBufferMb)} MB"
                )
            }
            appendLine("Resources: Jobs=${snap.activeJobs.size} Collectors=${snap.activeCollectors} GL(vbo=${snap.glVbos},ebo=${snap.glEbos},tex=${snap.glTextures},vao=${snap.glVaos}) WebViews=${snap.activeWebViews} Bitmaps=${snap.activeBitmaps}")
            appendLine("Max Stall: ${snap.maxObservedStallMs}ms | Total Stalls Recorded: ${snap.mainThreadStalls.size} | TrimEvents: ${snap.trimEventsCount}")
            appendLine("--- Recompositions ---")
            snap.recomposionsMapPretty().forEach { appendLine("  $it") }
            if (snap.activeJobs.isNotEmpty()) {
                appendLine("--- Active Jobs ---")
                snap.activeJobs.forEach { appendLine("  $it") }
            }
            if (snap.mainThreadStalls.isNotEmpty()) {
                appendLine("--- Recent Main-Thread Stalls (>200ms) ---")
                snap.mainThreadStalls.take(15).forEach { st ->
                    appendLine("  [${fmt.format(Date(st.timestampMs))}] ${st.durationMs}ms @ ${st.screen} (${st.probableCause})")
                    st.topFrames.take(5).forEach { f -> appendLine("      at $f") }
                }
            }
            if (snap.recentTouches.isNotEmpty()) {
                appendLine("--- Recent Touch Trace ---")
                snap.recentTouches.take(15).forEach { t ->
                    appendLine("  [${fmt.format(Date(t.timestampMs))}] ${t.screen} -> ${t.target} (${t.dispatchLatencyMs}ms)")
                }
            }
            if (snap.potentialRetainedObjects.isNotEmpty()) {
                appendLine("--- Watched Object References ---")
                snap.potentialRetainedObjects.forEach { appendLine("  $it") }
            }
        }
        return redactSecrets(raw)
    }

    private fun DiagnosticsSnapshot.recomposionsMapPretty(): List<String> =
        recomputationsSafe(recomposions = recompositionsByScreen)

    private fun recomputationsSafe(recomposions: Map<String, Long>): List<String> =
        if (recomposions.isEmpty()) listOf("(none)") else recomposions.entries.map { "${it.key}: ${it.value}" }

    fun exportProblemBundle(exportsDir: File, context: Context? = null): File {
        exportsDir.mkdirs()
        val outFile = File(exportsDir, "bedrock_studio_diagnostics_${System.currentTimeMillis()}.zip")
        val report = buildRedactedReport(context)
        ZipOutputStream(outFile.outputStream().buffered()).use { zos ->
            zos.putNextEntry(ZipEntry("diagnostics_report.txt"))
            zos.write(report.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            context?.let { ctx ->
                val crashFile = File(ctx.filesDir, "crash_reports/last_crash.txt")
                if (crashFile.exists()) {
                    zos.putNextEntry(ZipEntry("last_crash_redacted.txt"))
                    zos.write(redactSecrets(crashFile.readText()).toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
            }
        }
        return outFile
    }

    fun redactSecrets(input: String): String {
        var out = input
        val patterns = listOf(
            Regex("AIza[0-9A-Za-z_-]{20,}"),
            Regex("sk-[A-Za-z0-9_-]{16,}"),
            Regex("gh[pou]_[A-Za-z0-9_]{16,}"),
            Regex("github_pat_[A-Za-z0-9_]{20,}"),
            Regex("Bearer\\s+[A-Za-z0-9._-]{12,}", RegexOption.IGNORE_CASE),
            Regex("(\"?(?:apiKey|token|pat|password|secret)\"?\\s*[:=]\\s*\"?)[^\"\\s,;]+", RegexOption.IGNORE_CASE)
        )
        patterns.forEachIndexed { idx, rx ->
            out = if (idx == patterns.lastIndex) {
                rx.replace(out) { m -> "${m.groupValues[1]}[REDACTED]" }
            } else {
                rx.replace(out, "[REDACTED]")
            }
        }
        return out
    }

    fun isRunningUnderRobolectric(): Boolean {
        val fp = android.os.Build.FINGERPRINT ?: ""
        return fp.contains("robolectric", ignoreCase = true)
    }

    fun launchTracked(name: String, block: suspend CoroutineScope.() -> Unit): Job {
        val j = diagScope.launch(block = block)
        return trackJob(name, j)
    }
}
