package com.example.ui.models

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.model.AddonProject
import com.example.data.workspace.ProjectWorkspaceManager
import com.example.feature.viewer.MolangContext
import com.example.feature.viewer.MolangEvaluator
import com.example.ui.MolangFinderRequest
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.StudioError
import com.example.ui.theme.StudioSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ProjectMolangMatch(
    val filePath: String,
    val line: Int,
    val contextKey: String,
    val expression: String
)

private val MOLANG_PRESETS = listOf(
    "Bobbing" to "math.sin(q.anim_time * 180) * 6.0",
    "Wing Flap" to "math.clamp(math.cos(q.anim_time * 360) * 42, -35, 35)",
    "Walk Swing" to "math.sin(q.life_time * 240) * q.ground_speed * 25",
    "Cooldown ?? Ternary" to "(v.attack_time ?? 0) > 0 ? math.sin(v.attack_time * 180) : 0",
    "Loop Sum" to "t.sum = 0; loop(5, { t.sum = t.sum + 2; }); return t.sum",
    "String State" to "q.variant == 1 ? 'titan:armored' : 'titan:normal'"
)

private val MOLANG_REFERENCE = listOf(
    "math.sin(deg) / math.cos(deg)" to "Trigonometry in degrees (Bedrock standard)",
    "math.clamp(val, min, max)" to "Clamp numeric value into [min, max]",
    "math.lerp(a, b, t) / math.lerprotate(a, b, t)" to "Linear and 360-wrap angle interpolation",
    "v.foo ?? 0" to "Null-coalescing fallback when variable is unassigned",
    "cond ? a : b" to "Ternary expression",
    "loop(count, { ... })" to "Repeat block up to count times (supports break/continue)",
    "for_each(v.item, [a, b], { ... })" to "Iterate array items into v.item",
    "q.anim_time / q.life_time / q.ground_speed" to "Entity query bindings"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MolangPlaygroundPanel(
    project: AddonProject?,
    workspaceManager: ProjectWorkspaceManager,
    pendingRequest: MolangFinderRequest?,
    onConsumeRequest: () -> Unit,
    sharedVars: MutableMap<String, Float>,
    onOpenInEditor: (String, Int) -> Unit,
    onAskAiMolang: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var expr by remember { mutableStateOf("math.sin(q.anim_time * 180) * q.ground_speed * 15") }
    var animTime by remember { mutableFloatStateOf(0.5f) }
    var lifeTime by remember { mutableFloatStateOf(1.2f) }
    var groundSpeed by remember { mutableFloatStateOf(1.0f) }
    var isBaby by remember { mutableFloatStateOf(0f) }
    var variant by remember { mutableFloatStateOf(0f) }
    var vAttack by remember { mutableFloatStateOf(0.5f) }
    var activeSubTab by remember { mutableIntStateOf(0) } // 0=Playground, 1=Finder, 2=Reference
    var finderQuery by remember { mutableStateOf("") }
    var finderMatches by remember { mutableStateOf<List<ProjectMolangMatch>>(emptyList()) }
    var statusNotice by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(pendingRequest) {
        pendingRequest?.let { req ->
            expr = req.expression
            activeSubTab = 0
            onConsumeRequest()
        }
    }

    LaunchedEffect(project?.id, activeSubTab) {
        if (project != null && activeSubTab == 1) {
            finderMatches = withContext(Dispatchers.IO) {
                scanProjectMolangMatches(project, workspaceManager)
            }
        }
    }

    val molangCtx = remember(animTime, lifeTime, groundSpeed, isBaby, variant, vAttack) {
        MolangContext(
            animTime = animTime,
            lifeTime = lifeTime,
            groundSpeed = groundSpeed
        ).apply {
            variables["q.is_baby"] = isBaby
            variables["query.is_baby"] = isBaby
            variables["q.variant"] = variant
            variables["query.variant"] = variant
            variables["v.attack_time"] = vAttack
            variables["variable.attack_time"] = vAttack
            sharedVars.forEach { (k, v) -> variables[k] = v }
        }
    }

    val evalResult = remember(expr, molangCtx) {
        MolangEvaluator.evalFull(expr, molangCtx)
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = activeSubTab == 0, onClick = { activeSubTab = 0 }, label = { Text("Evaluate & Plot") })
            FilterChip(selected = activeSubTab == 1, onClick = { activeSubTab = 1 }, label = { Text("Molang Finder") })
            FilterChip(selected = activeSubTab == 2, onClick = { activeSubTab = 2 }, label = { Text("Reference") })
        }

        if (activeSubTab == 0) {
            LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item(key = "presets") {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        MOLANG_PRESETS.forEach { (label, code) ->
                            FilterChip(
                                selected = expr == code,
                                onClick = { expr = code },
                                label = { Text(label) }
                            )
                        }
                    }
                }

                item(key = "editor") {
                    OutlinedTextField(
                        value = expr,
                        onValueChange = { expr = it },
                        label = { Text("Molang Expression") },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFontFamily),
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                item(key = "result") {
                    val isErr = evalResult.errorMessage != null
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = if (isErr) StudioError.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (isErr) {
                                Text("Syntax Error (char ${evalResult.errorPosition})", color = StudioError, fontWeight = FontWeight.Bold)
                                Text(evalResult.errorMessage!!, style = MaterialTheme.typography.bodySmall)
                            } else {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("Result (${evalResult.typeLabel})", style = MaterialTheme.typography.labelMedium)
                                    Text("${evalResult.stepsExecuted} step(s)", style = MaterialTheme.typography.labelSmall)
                                }
                                Text(
                                    text = evalResult.formattedValue,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = StudioSuccess,
                                    fontWeight = FontWeight.Bold
                                )
                                if (evalResult.mutatedVars.isNotEmpty()) {
                                    Text(
                                        text = "Variables: ${evalResult.mutatedVars.entries.joinToString { "${it.key}=${it.value}" }}",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("Molang", expr))
                                    statusNotice = "Copied Molang expression"
                                }) {
                                    Icon(Icons.Default.ContentCopy, null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.size(4.dp))
                                    Text("Copy")
                                }
                                OutlinedButton(onClick = {
                                    onAskAiMolang("Explain this Minecraft Bedrock Molang expression line-by-line and check for edge cases:\n$expr")
                                }) {
                                    Icon(Icons.Default.AutoFixHigh, null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.size(4.dp))
                                    Text(if (isErr) "Fix with AI" else "Explain w/ AI")
                                }
                                OutlinedButton(onClick = {
                                    onAskAiMolang("Write a clean Minecraft Bedrock Molang expression for: $expr")
                                }) {
                                    Text("Write w/ AI")
                                }
                            }
                            statusNotice?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = StudioSuccess) }
                        }
                    }
                }

                // Waveform Plot over q.anim_time 0..4s
                item(key = "waveform") {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Waveform over q.anim_time (0s -> 4s)", style = MaterialTheme.typography.labelMedium)
                            val samples = remember(expr, lifeTime, groundSpeed, isBaby, variant, vAttack) {
                                (0..80).map { i ->
                                    val t = i * 4f / 80f
                                    val c = molangCtx.copy(animTime = t, variables = HashMap(molangCtx.variables))
                                    MolangEvaluator.evalFull(expr, c).asFloat
                                }
                            }
                            val minY = remember(samples) { samples.minOrNull()?.coerceAtMost(0f) ?: -1f }
                            val maxY = remember(samples) {
                                val hi = samples.maxOrNull() ?: 1f
                                if (hi - minY < 0.01f) minY + 1f else hi
                            }
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Min: ${String.format("%.2f", minY)}", style = MaterialTheme.typography.labelSmall)
                                Text("Now (${String.format("%.2f", animTime)}s): ${evalResult.formattedValue}", style = MaterialTheme.typography.labelSmall)
                                Text("Max: ${String.format("%.2f", maxY)}", style = MaterialTheme.typography.labelSmall)
                            }
                            val lineCol = MaterialTheme.colorScheme.primary
                            Canvas(modifier = Modifier.fillMaxWidth().height(110.dp)) {
                                val w = size.width
                                val h = size.height
                                val span = (maxY - minY).coerceAtLeast(0.001f)
                                val zeroY = h - ((0f - minY) / span) * h
                                drawLine(Color.Gray.copy(alpha = 0.4f), Offset(0f, zeroY), Offset(w, zeroY), strokeWidth = 1.5f)
                                val path = Path()
                                samples.forEachIndexed { idx, v ->
                                    val x = (idx / 80f) * w
                                    val y = h - ((v - minY) / span) * h
                                    if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                                }
                                drawPath(path, color = lineCol, style = Stroke(width = 3f))
                                val curX = (animTime / 4f).coerceIn(0f, 1f) * w
                                drawLine(Color(0xFFFFB74D), Offset(curX, 0f), Offset(curX, h), strokeWidth = 2f)
                            }
                        }
                    }
                }

                // Live sliders
                item(key = "sliders") {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Simulation Inputs", style = MaterialTheme.typography.titleSmall)
                            MolangSliderRow("q.anim_time", animTime, 0f..4f) { animTime = it }
                            MolangSliderRow("q.life_time", lifeTime, 0f..10f) { lifeTime = it }
                            MolangSliderRow("q.ground_speed", groundSpeed, 0f..5f) { groundSpeed = it }
                            MolangSliderRow("q.variant", variant, 0f..5f) { variant = it.toInt().toFloat() }
                            MolangSliderRow("q.is_baby", isBaby, 0f..1f) { isBaby = if (it >= 0.5f) 1f else 0f }
                            MolangSliderRow("v.attack_time", vAttack, 0f..1f) { vAttack = it; sharedVars["v.attack_time"] = it }
                        }
                    }
                }
            }
        } else if (activeSubTab == 1) {
            OutlinedTextField(
                value = finderQuery,
                onValueChange = { finderQuery = it },
                placeholder = { Text("Search Molang across project...") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            val filtered = remember(finderMatches, finderQuery) {
                finderMatches.filter {
                    finderQuery.isBlank() ||
                        it.expression.contains(finderQuery, true) ||
                        it.filePath.contains(finderQuery, true)
                }
            }
            LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(filtered) { m ->
                    Card(modifier = Modifier.fillMaxWidth().clickable { expr = m.expression; activeSubTab = 0 }) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("${m.filePath}:${m.line}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                Text(m.contextKey, style = MaterialTheme.typography.labelSmall)
                            }
                            Text(m.expression, fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                TextButton(onClick = { expr = m.expression; activeSubTab = 0 }) {
                                    Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(14.dp))
                                    Text("Test in Playground")
                                }
                                TextButton(onClick = { onOpenInEditor(m.filePath, m.line) }) {
                                    Icon(Icons.Default.Code, null, modifier = Modifier.size(14.dp))
                                    Text("Open L${m.line}")
                                }
                            }
                        }
                    }
                }
            }
        } else {
            LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(MOLANG_REFERENCE) { (sig, desc) ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(sig, fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                            Text(desc, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MolangSliderRow(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(0.8f))
        Slider(value = value, onValueChange = onChange, valueRange = range, modifier = Modifier.weight(1.2f))
        Text(String.format("%.2f", value), style = MaterialTheme.typography.labelSmall)
    }
}

private suspend fun scanProjectMolangMatches(
    project: AddonProject,
    workspaceManager: ProjectWorkspaceManager
): List<ProjectMolangMatch> {
    val matches = mutableListOf<ProjectMolangMatch>()
    val files = workspaceManager.listFiles(project).filter {
        !it.isDirectory && it.relativePath.endsWith(".json", true)
    }
    val molangPattern = Regex("\"(scale|pre_animation|initialize|geometry|rotation|position|animate|[^\"\\r\\n]{1,40})\"\\s*:\\s*\"([^\"]*(?:q\\.|query\\.|v\\.|variable\\.|t\\.|temp\\.|math\\.|\\?\\s*[^:]+:|->|loop\\(|for_each\\()[^\"]*)\"")
    for (node in files) {
        val f = workspaceManager.resolveSafe(project, node.relativePath)
        if (!f.exists() || f.length() > 1024 * 1024) continue
        runCatching {
            f.readLines().forEachIndexed { idx, lineText ->
                molangPattern.findAll(lineText).forEach { m ->
                    matches += ProjectMolangMatch(
                        filePath = node.relativePath,
                        line = idx + 1,
                        contextKey = m.groupValues[1],
                        expression = m.groupValues[2]
                    )
                }
            }
        }
    }
    return matches
}
