package com.example.ui.models

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ImageSearch
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.core.model.ModelAnimation
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.StudioSuccess
import com.example.ui.theme.StudioWarning

@Composable
fun ModelPickerDialog(
    modelFiles: List<String>,
    summaries: Map<String, ModelFileSummary>,
    selectedModelPath: String?,
    onSelectModel: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    var showEmptyFilter by remember { mutableStateOf(true) }

    val grouped = remember(modelFiles, summaries, query, showEmptyFilter) {
        modelFiles.filter { path ->
            val summary = summaries[path]
            val matchesQuery = query.isBlank() || path.contains(query, ignoreCase = true)
            val matchesEmpty = showEmptyFilter || summary?.isEmptyGeometry != true
            matchesQuery && matchesEmpty
        }.groupBy { it.substringBeforeLast('/', "root") }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxSize().padding(14.dp),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Select Model (${modelFiles.size})", style = MaterialTheme.typography.titleLarge)
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Close") }
                }

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search geometry files...") },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(
                        selected = showEmptyFilter,
                        onClick = { showEmptyFilter = !showEmptyFilter },
                        label = { Text("Include empty geometry") }
                    )
                }

                LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    grouped.forEach { (folder, files) ->
                        item(key = "hdr_$folder") {
                            Text(
                                text = folder,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)
                            )
                        }
                        items(files, key = { it }) { path ->
                            val isSel = path == selectedModelPath
                            val summary = summaries[path]
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectModel(path); onDismiss() },
                                colors = CardDefaults.cardColors(
                                    containerColor = if (isSel) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
                                )
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(Icons.Default.ViewInAr, null, modifier = Modifier.size(18.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = path.substringAfterLast('/'),
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            val meta = if (summary == null) {
                                                "Tap to inspect"
                                            } else if (summary.isEmptyGeometry) {
                                                "Empty geometry"
                                            } else {
                                                "${summary.cubeCount} cubes • ${summary.polyCount} poly_mesh"
                                            }
                                            Text(
                                                text = meta,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (summary?.isEmptyGeometry == true) StudioWarning else MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    if (isSel) Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AnimationPickerDialog(
    animationFiles: List<String>,
    selectedAnimationPath: String?,
    animations: List<ModelAnimation>,
    activeAnimationIndex: Int,
    onSelectAnimationFile: (String) -> Unit,
    onSelectAnimationIndex: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    val filteredAnims = remember(animations, query) {
        animations.mapIndexed { idx, a -> idx to a }.filter { (_, a) ->
            query.isBlank() || a.name.contains(query, ignoreCase = true)
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxSize().padding(14.dp),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Animations (${animations.size})", style = MaterialTheme.typography.titleLarge)
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Close") }
                }

                if (animationFiles.isNotEmpty()) {
                    Text("Animation Files", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        animationFiles.forEach { animPath ->
                            FilterChip(
                                selected = selectedAnimationPath == animPath,
                                onClick = { onSelectAnimationFile(animPath) },
                                label = { Text(animPath.substringAfterLast('/')) }
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Filter animation clips...") },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    item(key = "bind_pose") {
                        val isSel = activeAnimationIndex < 0
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectAnimationIndex(-1); onDismiss() },
                            colors = CardDefaults.cardColors(
                                containerColor = if (isSel) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
                            )
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("None (Bind Pose)", fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium)
                                if (isSel) Icon(Icons.Default.Check, null)
                            }
                        }
                    }
                    items(filteredAnims, key = { "${it.first}_${it.second.name}" }) { (idx, anim) ->
                        val isSel = activeAnimationIndex == idx
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectAnimationIndex(idx); onDismiss() },
                            colors = CardDefaults.cardColors(
                                containerColor = if (isSel) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
                            )
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(18.dp))
                                    Column {
                                        Text(anim.name.substringAfterLast('.'), fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium)
                                        Text("${String.format("%.2f", anim.lengthSeconds)}s • ${anim.bones.size} bones", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                                if (isSel) Icon(Icons.Default.Check, null)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun TexturePickerDialog(
    recommendedTextures: List<ResolvedEntityTexture>,
    allTextureFiles: List<String>,
    selectedTexturePath: String?,
    provenanceDetail: String,
    onPickFromGallery: () -> Unit,
    onSelectTexture: (String) -> Unit,
    onClearTexture: () -> Unit,
    onDismiss: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    val recPaths = remember(recommendedTextures) { recommendedTextures.map { it.relativePath }.toSet() }
    val otherTextures = remember(allTextureFiles, recPaths, query) {
        allTextureFiles.filter { path ->
            path !in recPaths && (query.isBlank() || path.contains(query, ignoreCase = true))
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxSize().padding(14.dp),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column {
                        Text("Pick Model Texture", style = MaterialTheme.typography.titleLarge)
                        Text(provenanceDetail, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Close") }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onPickFromGallery(); onDismiss() }) {
                        Icon(Icons.Default.ImageSearch, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(4.dp))
                        Text("Photo Picker")
                    }
                    OutlinedButton(onClick = { onClearTexture(); onDismiss() }) {
                        Text("No Texture (Solid)")
                    }
                }

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search RP textures...") },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (recommendedTextures.isNotEmpty()) {
                        item {
                            Text("Matched for this model", style = MaterialTheme.typography.labelMedium, color = StudioSuccess)
                        }
                        itemsIndexed(recommendedTextures) { _, rec ->
                            val isSel = rec.relativePath == selectedTexturePath
                            Card(
                                modifier = Modifier.fillMaxWidth().clickable { onSelectTexture(rec.relativePath); onDismiss() },
                                colors = CardDefaults.cardColors(
                                    containerColor = if (isSel) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
                                )
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(rec.relativePath.substringAfterLast('/'), fontWeight = FontWeight.SemiBold)
                                        Text("${rec.sourceLabel} (${rec.layerName}) • ${rec.relativePath}", style = MaterialTheme.typography.labelSmall)
                                    }
                                    if (isSel) Icon(Icons.Default.Check, null)
                                }
                            }
                        }
                    }

                    if (otherTextures.isNotEmpty()) {
                        item {
                            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                            Text("All Resource Pack Textures (${otherTextures.size})", style = MaterialTheme.typography.labelMedium)
                        }
                        items(otherTextures, key = { it }) { tex ->
                            val isSel = tex == selectedTexturePath
                            Card(
                                modifier = Modifier.fillMaxWidth().clickable { onSelectTexture(tex); onDismiss() },
                                colors = CardDefaults.cardColors(
                                    containerColor = if (isSel) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
                                )
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(tex, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                    if (isSel) Icon(Icons.Default.Check, null)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ModelDiagnosticsDialog(
    state: ModelsUiState,
    onEditModelCode: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    val st = state.stats
    val mesh = state.bakedMesh

    val reportText = remember(state) {
        buildString {
            appendLine("Model file: ${state.selectedModelPath ?: "(pasted JSON)"}")
            appendLine("Geometry ID: ${state.selectedGeometryId ?: mesh?.identifier ?: "N/A"}")
            appendLine("Format version: ${mesh?.formatVersion ?: "N/A"}")
            appendLine("Bones: ${mesh?.boneCount ?: 0} • Cubes: ${state.totalCubesInSource} • Polygons (poly_mesh): ${state.totalPolysInSource} • Locators: ${state.locatorsCount}")
            appendLine("Baked vertices: ${mesh?.vertexCount ?: 0} • Triangles: ${(mesh?.triangleIndexCount ?: 0) / 3}")
            appendLine("Bounds span: ${st.boundsSpanText}")
            appendLine("Geometry UV dims: ${mesh?.textureWidth ?: 0}x${mesh?.textureHeight ?: 0}")
            appendLine("Loaded texture: ${state.selectedTexturePath ?: "None"} (${st.textureWidth}x${st.textureHeight}) • Provenance: ${state.textureProvenanceDetail}")
            if (st.downsampledInfo != null) appendLine("Downsampled: ${st.downsampledInfo}")
            if (state.diagnosticsNote.isNotBlank()) appendLine("Diagnostics note: ${state.diagnosticsNote}")
            if (!state.parseError.isNullOrBlank()) appendLine("Parse error (line ${state.parseErrorLine}): ${state.parseError}")
            state.warnings.forEach { appendLine("Warning: $it") }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Model Diagnostics") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = reportText.trim(),
                        fontFamily = JetBrainsMonoFontFamily,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(10.dp)
                    )
                }
                if (copied) {
                    Text("Diagnostics copied to clipboard", color = StudioSuccess, style = MaterialTheme.typography.labelSmall)
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.selectedModelPath != null) {
                    OutlinedButton(onClick = { onDismiss(); onEditModelCode() }) {
                        Icon(Icons.Default.Code, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(4.dp))
                        Text("Edit JSON")
                    }
                }
                OutlinedButton(onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Model Diagnostics", reportText))
                    copied = true
                }) {
                    Icon(Icons.Default.ContentCopy, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.size(4.dp))
                    Text("Copy Log")
                }
                Button(onClick = onDismiss) { Text("Close") }
            }
        }
    )
}
