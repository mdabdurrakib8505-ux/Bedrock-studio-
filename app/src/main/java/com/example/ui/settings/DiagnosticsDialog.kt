package com.example.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.example.core.diagnostics.DiagnosticsSnapshot
import com.example.core.diagnostics.MemorySample
import com.example.ui.theme.JetBrainsMonoFontFamily
import kotlinx.coroutines.delay
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DiagnosticsDialog(
    snapshot: DiagnosticsSnapshot,
    onSampleNow: () -> Unit,
    onBuildReport: () -> String,
    onExportProblemZip: () -> File?,
    onResetUiState: () -> Unit,
    onRestartWorkers: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var actionNote by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        while (true) {
            onSampleNow()
            delay(2000L)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp, vertical = 16.dp)
                .widthIn(max = 780.dp)
                .navigationBarsPadding()
                .imePadding()
                .testTag("diagnostics_dialog"),
            shape = RoundedCornerShape(18.dp),
            tonalElevation = 4.dp
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.BugReport, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Column {
                            Text("Runtime Diagnostics & Freeze Recovery", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Text(
                                "Screen: ${snapshot.currentScreen} • Watchdog: ${if (snapshot.watchdogRunning) "ON" else "IDLE"} • StrictMode: ${if (snapshot.strictModeEnabled) "ON" else "OFF"}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.testTag("diagnostics_close_btn")) {
                        Icon(Icons.Default.Close, contentDescription = "Close diagnostics")
                    }
                }

                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = onSampleNow, modifier = Modifier.testTag("diag_sample_btn")) {
                        Icon(Icons.Default.Refresh, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(4.dp))
                        Text("Sample Now")
                    }
                    Button(
                        onClick = {
                            val report = onBuildReport()
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("Bedrock Studio Diagnostics", report))
                            actionNote = "Copied redacted diagnostics report to clipboard"
                        },
                        modifier = Modifier.testTag("diag_copy_report_btn")
                    ) {
                        Icon(Icons.Default.ContentCopy, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(4.dp))
                        Text("Copy Report")
                    }
                    OutlinedButton(
                        onClick = {
                            val zip = onExportProblemZip()
                            if (zip != null && zip.exists()) {
                                runCatching {
                                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", zip)
                                    val share = Intent(Intent.ACTION_SEND).apply {
                                        type = "application/zip"
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        putExtra(Intent.EXTRA_SUBJECT, "Bedrock Studio Diagnostics Bundle")
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(share, "Share Diagnostics Bundle"))
                                    actionNote = "Prepared redacted bundle: ${zip.name}"
                                }.onFailure { err ->
                                    actionNote = "Saved ${zip.name}; Share failed: ${err.message}"
                                }
                            } else {
                                actionNote = "Failed to export diagnostics bundle"
                            }
                        },
                        modifier = Modifier.testTag("diag_report_problem_btn")
                    ) {
                        Icon(Icons.Default.Share, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(4.dp))
                        Text("Report a Problem")
                    }
                    OutlinedButton(
                        onClick = {
                            onResetUiState()
                            actionNote = "UI overlays and dialogs reset"
                        },
                        modifier = Modifier.testTag("diag_reset_ui_btn")
                    ) {
                        Icon(Icons.Default.RestartAlt, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(4.dp))
                        Text("Reset UI State")
                    }
                    OutlinedButton(
                        onClick = {
                            onRestartWorkers()
                            actionNote = "Background workers restarted"
                        },
                        modifier = Modifier.testTag("diag_restart_workers_btn")
                    ) {
                        Text("Restart Workers")
                    }
                }

                actionNote?.let { msg ->
                    Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.weight(1f))
                            TextButton(onClick = { actionNote = null }) { Text("OK") }
                        }
                    }
                }

                LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Live Heap & Native Memory Trend", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                val latest = snapshot.memoryHistory.lastOrNull()
                                if (latest != null) {
                                    Text(
                                        "Heap ${String.format(Locale.US, "%.1f", latest.heapUsedMb)}/${String.format(Locale.US, "%.1f", latest.heapMaxMb)} MB • " +
                                            "Native ${String.format(Locale.US, "%.1f", latest.nativeHeapMb)} MB • " +
                                            "Direct ${String.format(Locale.US, "%.2f", latest.directBufferMb)} MB",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMonoFontFamily
                                    )
                                }
                                MemoryChart(
                                    samples = snapshot.memoryHistory,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(110.dp)
                                        .background(MaterialTheme.colorScheme.background, RoundedCornerShape(8.dp))
                                        .padding(6.dp)
                                )
                            }
                        }
                    }

                    item {
                        Card {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Resource & Lifecycle Counters", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                val lines = listOf(
                                    "Active Coroutines: ${snapshot.activeJobs.size} (${snapshot.activeJobs.joinToString().ifBlank { "none" }})",
                                    "Active Flow Collectors: ${snapshot.activeCollectors}",
                                    "GL Handles: VBO=${snapshot.glVbos}, EBO=${snapshot.glEbos}, Textures=${snapshot.glTextures}, VAO=${snapshot.glVaos}",
                                    "Direct ByteBuffers: ${snapshot.directBufferBytes / 1024} KB • Bitmaps: ${snapshot.activeBitmaps} • WebViews: ${snapshot.activeWebViews}",
                                    "Max Observed Stall: ${snapshot.maxObservedStallMs} ms • Trim Events: ${snapshot.trimEventsCount}"
                                )
                                lines.forEach { ln ->
                                    Text(ln, style = MaterialTheme.typography.bodySmall, fontFamily = JetBrainsMonoFontFamily)
                                }
                                if (snapshot.potentialRetainedObjects.isNotEmpty()) {
                                    HorizontalDivider()
                                    Text(
                                        "Watched references >10s: ${snapshot.potentialRetainedObjects.joinToString()}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }

                    item {
                        Card {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Screen Recomposition Counts", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                if (snapshot.recompositionsByScreen.isEmpty()) {
                                    Text("No recomposition samples yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                } else {
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        snapshot.recompositionsByScreen.forEach { (scr, count) ->
                                            Text("$scr: $count", style = MaterialTheme.typography.labelMedium, fontFamily = JetBrainsMonoFontFamily)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item {
                        Text(
                            "Main-Thread Stalls >200ms (${snapshot.mainThreadStalls.size})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    if (snapshot.mainThreadStalls.isEmpty()) {
                        item {
                            Text(
                                "No main-thread stalls recorded in this session.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        items(snapshot.mainThreadStalls.take(25)) { stall ->
                            val timeStr = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(stall.timestampMs))
                            Surface(color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        "[$timeStr] ${stall.durationMs}ms @ ${stall.screen} • ${stall.probableCause}",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    stall.topFrames.take(4).forEach { frame ->
                                        Text("at $frame", style = MaterialTheme.typography.labelSmall, fontFamily = JetBrainsMonoFontFamily)
                                    }
                                }
                            }
                        }
                    }

                    item {
                        Text(
                            "Recent Touch Trace (${snapshot.recentTouches.size})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    if (snapshot.recentTouches.isEmpty()) {
                        item {
                            Text("No touch events recorded yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    } else {
                        items(snapshot.recentTouches.take(15)) { touch ->
                            val timeStr = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(touch.timestampMs))
                            Text(
                                "[$timeStr] ${touch.screen} -> ${touch.target} (${touch.dispatchLatencyMs}ms)",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMonoFontFamily
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MemoryChart(samples: List<MemorySample>, modifier: Modifier = Modifier) {
    val heapColor = MaterialTheme.colorScheme.primary
    val nativeColor = MaterialTheme.colorScheme.tertiary
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas

        for (i in 1..3) {
            val y = h * i / 4f
            drawLine(gridColor, Offset(0f, y), Offset(w, y), strokeWidth = 1f)
        }
        if (samples.size < 2) return@Canvas

        val maxMb = samples.maxOf { maxOf(it.heapUsedMb, it.nativeHeapMb, 32f) } * 1.15f
        val stepX = w / (samples.size - 1).coerceAtLeast(1)

        fun buildSeriesPath(extractor: (MemorySample) -> Float): Path {
            val path = Path()
            samples.forEachIndexed { idx, s ->
                val x = idx * stepX
                val y = (h - (extractor(s) / maxMb) * h).coerceIn(2f, h - 2f)
                if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            return path
        }

        drawPath(buildSeriesPath { it.heapUsedMb }, color = heapColor, style = Stroke(width = 3f))
        drawPath(buildSeriesPath { it.nativeHeapMb }, color = nativeColor, style = Stroke(width = 2.5f))
    }
}
