package com.example.ui.models

import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.example.core.model.AddonProject
import com.example.feature.graph.DependencyGraph
import com.example.feature.graph.DependencyGraphEngine
import com.example.feature.graph.GraphNode
import com.example.feature.graph.GraphNodeType
import com.example.ui.theme.StudioError
import com.example.ui.theme.StudioWarning
import java.io.File
import kotlin.math.hypot

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DependencyGraphPanel(
    project: AddonProject?,
    graph: DependencyGraph?,
    engine: DependencyGraphEngine,
    exportsDir: File,
    onOpenFile: (String, Int) -> Unit,
    onPreviewModel: (String) -> Unit
) {
    if (project == null || graph == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(if (project == null) "Create or open a project to inspect dependencies." else "Indexing dependency graph...")
        }
        return
    }

    val context = LocalContext.current
    var scale by remember(graph.stamp) { mutableFloatStateOf(0.85f) }
    var panX by remember(graph.stamp) { mutableFloatStateOf(0f) }
    var panY by remember(graph.stamp) { mutableFloatStateOf(0f) }
    var searchQuery by remember { mutableStateOf("") }
    var filterCategory by remember { mutableStateOf("All") }
    var selectedNode by remember(graph.stamp) { mutableStateOf<GraphNode?>(null) }
    var isolatedNodeId by remember(graph.stamp) { mutableStateOf<String?>(null) }
    var showInsightsSheet by remember { mutableStateOf(false) }
    var showExportMenu by remember { mutableStateOf(false) }

    val visibleNodes = remember(graph, filterCategory, searchQuery, isolatedNodeId) {
        val base = graph.nodes.filter { n ->
            val catOk = when (filterCategory) {
                "All" -> true
                "Entities" -> n.type in setOf(GraphNodeType.BP_ENTITY, GraphNodeType.RP_CLIENT_ENTITY, GraphNodeType.RENDER_CONTROLLER, GraphNodeType.ATTACHABLE)
                "Models" -> n.type == GraphNodeType.GEOMETRY
                "Textures" -> n.type == GraphNodeType.TEXTURE
                "Anims" -> n.type in setOf(GraphNodeType.ANIMATION, GraphNodeType.ANIM_CONTROLLER)
                "Broken" -> n.isMissing || graph.brokenEdges.any { it.fromId == n.id || it.toId == n.id }
                else -> true
            }
            val qOk = searchQuery.isBlank() ||
                n.label.contains(searchQuery, true) ||
                (n.filePath?.contains(searchQuery, true) == true)
            catOk && qOk
        }
        val iso = isolatedNodeId
        if (iso != null) {
            val neighborIds = graph.edges.filter { it.fromId == iso || it.toId == iso }
                .flatMap { listOf(it.fromId, it.toId) }
                .toSet() + iso
            base.filter { it.id in neighborIds }
        } else base
    }
    val visibleIdSet = remember(visibleNodes) { visibleNodes.map { it.id }.toSet() }
    val visibleEdges = remember(graph, visibleIdSet) {
        graph.edges.filter { it.fromId in visibleIdSet && it.toId in visibleIdSet }
    }

    fun focusOnNode(node: GraphNode) {
        selectedNode = node
        scale = 1.45f
        panX = -node.x * scale
        panY = -node.y * scale
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // Top Search + Insights + Export row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search nodes/files...") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            val problemBadge = graph.brokenEdges.size + graph.orphanNodes.size + graph.duplicateIds.size + graph.cycles.size
            OutlinedButton(onClick = { showInsightsSheet = true }) {
                Icon(Icons.Default.Insights, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.size(4.dp))
                Text("Insights ($problemBadge)")
            }
            Box {
                IconButton(onClick = { showExportMenu = true }) {
                    Icon(Icons.Default.Share, "Export graph")
                }
                DropdownMenu(expanded = showExportMenu, onDismissRequest = { showExportMenu = false }) {
                    DropdownMenuItem(text = { Text("Export PNG") }, onClick = {
                        showExportMenu = false
                        val out = File(exportsDir, "dep_graph_${System.currentTimeMillis()}.png")
                        val bmp = engine.renderPngBitmap(graph)
                        out.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                        bmp.recycle()
                        shareFile(context, out, "image/png")
                    })
                    DropdownMenuItem(text = { Text("Export SVG") }, onClick = {
                        showExportMenu = false
                        val out = File(exportsDir, "dep_graph_${System.currentTimeMillis()}.svg")
                        out.writeText(engine.exportSvg(graph))
                        shareFile(context, out, "image/svg+xml")
                    })
                    DropdownMenuItem(text = { Text("Export Mermaid (.mmd)") }, onClick = {
                        showExportMenu = false
                        val out = File(exportsDir, "dep_graph_${System.currentTimeMillis()}.mmd")
                        out.writeText(engine.exportMermaid(graph))
                        shareFile(context, out, "text/plain")
                    })
                    DropdownMenuItem(text = { Text("Export JSON") }, onClick = {
                        showExportMenu = false
                        val out = File(exportsDir, "dep_graph_${System.currentTimeMillis()}.json")
                        out.writeText(engine.exportJson(graph))
                        shareFile(context, out, "application/json")
                    })
                }
            }
        }

        // Filter Chips
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf("All", "Entities", "Models", "Textures", "Anims", "Broken").forEach { cat ->
                FilterChip(
                    selected = filterCategory == cat,
                    onClick = { filterCategory = cat },
                    label = {
                        Text(if (cat == "Broken") "Broken (${graph.brokenEdges.size})" else cat)
                    }
                )
            }
            if (isolatedNodeId != null) {
                FilterChip(
                    selected = true,
                    onClick = { isolatedNodeId = null },
                    label = { Text("Exit Isolate") }
                )
            }
        }

        // Interactive Pan/Zoom Dependency Graph Canvas with LOD Labels
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color(0xFF0E1419), RoundedCornerShape(14.dp))
                .pointerInput(visibleNodes, scale, panX, panY) {
                    detectTapGestures { offset ->
                        val cx = size.width * 0.5f + panX
                        val cy = size.height * 0.5f + panY
                        val hit = visibleNodes.minByOrNull { n ->
                            val sx = cx + n.x * scale
                            val sy = cy + n.y * scale
                            hypot(sx - offset.x, sy - offset.y)
                        }
                        if (hit != null) {
                            val sx = cx + hit.x * scale
                            val sy = cy + hit.y * scale
                            if (hypot(sx - offset.x, sy - offset.y) <= (32f * scale).coerceIn(22f, 52f)) {
                                selectedNode = hit
                            }
                        }
                    }
                }
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        scale = (scale * zoom).coerceIn(0.25f, 4.0f)
                        panX += pan.x
                        panY += pan.y
                    }
                }
        ) {
            val labelPaint = remember {
                android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    color = android.graphics.Color.WHITE
                    textSize = 26f
                }
            }
            Canvas(modifier = Modifier.fillMaxSize()) {
                val cx = size.width * 0.5f + panX
                val cy = size.height * 0.5f + panY

                visibleEdges.forEach { e ->
                    val a = graph.nodeById[e.fromId] ?: return@forEach
                    val b = graph.nodeById[e.toId] ?: return@forEach
                    val pA = Offset(cx + a.x * scale, cy + a.y * scale)
                    val pB = Offset(cx + b.x * scale, cy + b.y * scale)
                    val isSelectedEdge = selectedNode?.id == e.fromId || selectedNode?.id == e.toId
                    drawLine(
                        color = when {
                            e.isBroken -> Color(0xFFFF5C77)
                            isSelectedEdge -> Color(0xFF4DD0E1)
                            else -> Color(0x5580A0B0)
                        },
                        start = pA,
                        end = pB,
                        strokeWidth = if (isSelectedEdge || e.isBroken) 3f else 1.5f,
                        pathEffect = if (e.isBroken) PathEffect.dashPathEffect(floatArrayOf(10f, 6f), 0f) else null
                    )
                }

                visibleNodes.forEach { n ->
                    val center = Offset(cx + n.x * scale, cy + n.y * scale)
                    val r = (10f * scale).coerceIn(6f, 22f)
                    val color = if (n.isMissing) Color(0xFFFF5C77) else Color(n.type.colorHex)
                    drawCircle(color = color, radius = r, center = center)
                    if (selectedNode?.id == n.id) {
                        drawCircle(color = Color.White, radius = r + 5f, center = center, style = Stroke(width = 3f))
                    }
                    // LOD: only draw text labels when zoomed in enough or selected/missing
                    if (scale >= 0.72f || selectedNode?.id == n.id || n.isMissing) {
                        labelPaint.textSize = (22f * scale).coerceIn(18f, 34f)
                        drawContext.canvas.nativeCanvas.drawText(
                            n.label.take(26),
                            center.x + r + 6f,
                            center.y + 6f,
                            labelPaint
                        )
                    }
                }
            }

            Surface(
                color = Color.Black.copy(alpha = 0.55f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
            ) {
                Text(
                    text = "${visibleNodes.size} nodes • ${visibleEdges.size} edges • Zoom ${(scale * 100).toInt()}%",
                    color = Color(0xFFD9F9EE),
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }

            IconButton(
                onClick = { scale = 0.85f; panX = 0f; panY = 0f },
                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp)
            ) {
                Icon(Icons.Default.CenterFocusStrong, "Reset Graph Camera", tint = Color.White)
            }
        }

        // Selected Node Detail Card
        selectedNode?.let { node ->
            val outgoing = graph.edges.filter { it.fromId == node.id }
            val incoming = graph.edges.filter { it.toId == node.id }
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("${node.label} (${node.type.label})", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(node.filePath ?: "(unresolved reference)", style = MaterialTheme.typography.labelSmall)
                        }
                        IconButton(onClick = { selectedNode = null }, modifier = Modifier.size(30.dp)) {
                            Icon(Icons.Default.Close, "Close node", modifier = Modifier.size(16.dp))
                        }
                    }
                    Text("Uses: ${outgoing.size} • Used by: ${incoming.size}", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        node.filePath?.let { fp ->
                            if (node.type != GraphNodeType.TEXTURE && node.type != GraphNodeType.AUDIO_FILE) {
                                OutlinedButton(onClick = { onOpenFile(fp, 1) }) {
                                    Icon(Icons.Default.Code, null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.size(4.dp))
                                    Text("Open")
                                }
                            }
                            if (node.type == GraphNodeType.GEOMETRY) {
                                OutlinedButton(onClick = { onPreviewModel(fp) }) {
                                    Icon(Icons.Default.ViewInAr, null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.size(4.dp))
                                    Text("3D View")
                                }
                            }
                        }
                        OutlinedButton(onClick = {
                            isolatedNodeId = if (isolatedNodeId == node.id) null else node.id
                        }) {
                            Text(if (isolatedNodeId == node.id) "Show All" else "Isolate")
                        }
                    }
                }
            }
        }
    }

    if (showInsightsSheet) {
        var insightTab by remember { mutableIntStateOf(0) }
        AlertDialog(
            onDismissRequest = { showInsightsSheet = false },
            title = { Text("Graph Insights") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(selected = insightTab == 0, onClick = { insightTab = 0 }, label = { Text("Broken (${graph.brokenEdges.size})") })
                        FilterChip(selected = insightTab == 1, onClick = { insightTab = 1 }, label = { Text("Orphans (${graph.orphanNodes.size})") })
                        FilterChip(selected = insightTab == 2, onClick = { insightTab = 2 }, label = { Text("Duplicates (${graph.duplicateIds.size})") })
                        FilterChip(selected = insightTab == 3, onClick = { insightTab = 3 }, label = { Text("Cycles (${graph.cycles.size})") })
                    }
                    LazyColumn(modifier = Modifier.weight(1f, fill = false).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        when (insightTab) {
                            0 -> items(graph.brokenEdges) { edge ->
                                val src = graph.nodeById[edge.fromId]
                                val dst = graph.nodeById[edge.toId]
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = StudioError.copy(alpha = 0.12f)),
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        src?.let { focusOnNode(it) }
                                        showInsightsSheet = false
                                    }
                                ) {
                                    Column(modifier = Modifier.padding(8.dp)) {
                                        Text("${src?.label ?: edge.fromId} -> ${dst?.label ?: edge.toId}", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                                        Text("${edge.relation} (${src?.filePath ?: ""})", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                            1 -> items(graph.orphanNodes) { n ->
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = StudioWarning.copy(alpha = 0.12f)),
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        focusOnNode(n)
                                        showInsightsSheet = false
                                    }
                                ) {
                                    Column(modifier = Modifier.padding(8.dp)) {
                                        Text(n.label, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                                        Text(n.filePath ?: n.type.label, style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                            2 -> items(graph.duplicateIds) { dup ->
                                Card(modifier = Modifier.fillMaxWidth()) {
                                    Column(modifier = Modifier.padding(8.dp)) {
                                        Text("${dup.identifier} (${dup.nodeType.label})", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                                        dup.filePaths.forEach { Text("• $it", style = MaterialTheme.typography.labelSmall) }
                                    }
                                }
                            }
                            else -> items(graph.cycles) { cyc ->
                                Card(modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        text = cyc.joinToString(" -> ") { graph.nodeById[it]?.label ?: it },
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.padding(8.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { Button(onClick = { showInsightsSheet = false }) { Text("Close") } }
        )
    }
}

private fun shareFile(context: android.content.Context, file: File, mime: String) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val share = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(share, "Share Dependency Graph"))
}
