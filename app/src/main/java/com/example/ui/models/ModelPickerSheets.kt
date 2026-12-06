package com.example.ui.models

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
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
import com.example.core.model.AnimationLoopMode
import com.example.feature.viewer.AnimationSourceCategory
import com.example.feature.viewer.ScopedAnimationCatalog
import com.example.feature.viewer.ScopedModelAnimation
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
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .imePadding()
                .padding(14.dp),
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

@Composable
fun AnimationPickerDialog(
    catalog: ScopedAnimationCatalog?,
    activeScopedAnimation: ScopedModelAnimation?,
    onSelectScopedAnimation: (ScopedModelAnimation?) -> Unit,
    onOpenBpAnimationInEditor: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    var extraRpExpanded by remember { mutableStateOf(false) }
    var bpExpanded by remember { mutableStateOf(false) }
    val collapsedFileGroups = remember { mutableStateMapOf<String, Boolean>() }

    val playable = catalog?.playableAnimations.orEmpty()
    val filteredPlayableByFile = remember(playable, query) {
        playable.filter { item ->
            query.isBlank() ||
                item.animation.name.contains(query, ignoreCase = true) ||
                item.filePath.contains(query, ignoreCase = true) ||
                item.shortKey?.contains(query, ignoreCase = true) == true
        }.groupBy { it.filePath }
    }
    val filteredExtra = remember(catalog?.extraRpBoneMatches, query) {
        catalog?.extraRpBoneMatches.orEmpty().filter { item ->
            query.isBlank() ||
                item.animation.name.contains(query, ignoreCase = true) ||
                item.filePath.contains(query, ignoreCase = true)
        }
    }
    val filteredBp = remember(catalog?.bpServerSideAnimations, query) {
        catalog?.bpServerSideAnimations.orEmpty().filter { item ->
            query.isBlank() ||
                item.animation.name.contains(query, ignoreCase = true) ||
                item.filePath.contains(query, ignoreCase = true)
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .imePadding()
                .padding(14.dp),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Animations (${playable.size})", style = MaterialTheme.typography.titleLarge)
                        val subtitle = when {
                            catalog == null -> "No model loaded"
                            catalog.hasEntityLinks -> "Entity-linked (${catalog.entityIdsForGeometry.joinToString { it.substringAfter(':') }})"
                            playable.isNotEmpty() -> "Resource pack animations matching model bones"
                            else -> "No matching RP animations for this model"
                        }
                        Text(
                            subtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Close") }
                }

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search animation clips or RP files...") },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    item(key = "bind_pose") {
                        val isSel = activeScopedAnimation == null
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectScopedAnimation(null); onDismiss() },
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

                    if (filteredPlayableByFile.isEmpty() && playable.isEmpty()) {
                        item(key = "no_playable_notice") {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "No Resource Pack animations linked to this entity or matching its bone names were found.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }
                    } else {
                        filteredPlayableByFile.forEach { (filePath, clips) ->
                            val isCollapsed = collapsedFileGroups[filePath] == true
                            item(key = "hdr_$filePath") {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { collapsedFileGroups[filePath] = !isCollapsed }
                                        .padding(top = 6.dp, bottom = 2.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "${filePath.substringAfterLast('/')} (${clips.size})",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Icon(
                                        if (isCollapsed) Icons.Default.ExpandMore else Icons.Default.ExpandLess,
                                        contentDescription = "Toggle group",
                                        modifier = Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                            if (!isCollapsed) {
                                items(clips, key = { it.stableKey }) { item ->
                                    ScopedAnimationRow(
                                        item = item,
                                        isSelected = activeScopedAnimation?.stableKey == item.stableKey,
                                        onClick = { onSelectScopedAnimation(item); onDismiss() }
                                    )
                                }
                            }
                        }
                    }

                    if (filteredExtra.isNotEmpty()) {
                        item(key = "extra_rp_hdr") {
                            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { extraRpExpanded = !extraRpExpanded }
                                    .padding(vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "Other RP bone-matching (${filteredExtra.size})",
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                    Text(
                                        "Not listed on the client entity, but share bone names in this project",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Icon(
                                    if (extraRpExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = "Toggle unlinked RP animations"
                                )
                            }
                        }
                        if (extraRpExpanded) {
                            items(filteredExtra, key = { "extra_${it.stableKey}" }) { item ->
                                ScopedAnimationRow(
                                    item = item,
                                    isSelected = activeScopedAnimation?.stableKey == item.stableKey,
                                    onClick = { onSelectScopedAnimation(item); onDismiss() }
                                )
                            }
                        }
                    }

                    if (filteredBp.isNotEmpty()) {
                        item(key = "bp_hdr") {
                            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { bpExpanded = !bpExpanded }
                                    .padding(vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "Behavior pack (server side) (${filteredBp.size})",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        "Server-side timeline triggers (commands/events) — open in Code Editor to view",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Icon(
                                    if (bpExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = "Toggle BP animations"
                                )
                            }
                        }
                        if (bpExpanded) {
                            items(filteredBp, key = { "bp_${it.stableKey}" }) { item ->
                                Card(
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(10.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(item.animation.name.substringAfterLast('.'), fontWeight = FontWeight.Medium)
                                            Text(
                                                "${item.filePath} • Behavior pack (server side)",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        OutlinedButton(onClick = { onOpenBpAnimationInEditor(item.filePath); onDismiss() }) {
                                            Icon(Icons.Default.Code, null, modifier = Modifier.size(15.dp))
                                            Spacer(Modifier.size(4.dp))
                                            Text("Open JSON")
                                        }
                                    }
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
private fun ScopedAnimationRow(
    item: ScopedModelAnimation,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val anim = item.animation
    val modeLabel = when (anim.loopMode) {
        AnimationLoopMode.LOOP -> "Loop"
        AnimationLoopMode.HOLD_ON_LAST_FRAME -> "Hold last"
        AnimationLoopMode.NONE -> "Once"
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(11.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(18.dp))
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val title = if (item.shortKey != null) {
                        "${item.shortKey} (${anim.name.substringAfterLast('.')})"
                    } else {
                        anim.name.substringAfterLast('.')
                    }
                    Text(
                        title,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "${String.format("%.2f", anim.lengthSeconds)}s • ${anim.bones.size} bones • $modeLabel" +
                            if (anim.overridePreviousAnimation) " • Override" else "",
                        style = MaterialTheme.typography.labelSmall
                    )
                    Text(
                        item.badgeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (item.category == AnimationSourceCategory.ENTITY_LINKED) StudioSuccess else StudioWarning,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (item.unmatchedAnimBones.isNotEmpty()) {
                        Text(
                            "${item.unmatchedAnimBones.size} bone(s) not in model: ${item.unmatchedAnimBones.take(3).joinToString()}",
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioWarning,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (anim.warnings.isNotEmpty()) {
                        Text(
                            anim.warnings.first(),
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioWarning,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            if (isSelected) Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary)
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
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .imePadding()
                .padding(14.dp),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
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
    val activeAnim = state.activeScopedAnimation
    val animCatalog = state.scopedAnimationCatalog

    val reportText = remember(state) {
        buildString {
            appendLine("Project: ${state.activeProject?.name ?: "None"} (${state.activeProject?.id ?: "-"})")
            appendLine("Model file: ${state.selectedModelPath ?: "(pasted JSON)"}")
            appendLine("Geometry ID: ${state.selectedGeometryId ?: mesh?.identifier ?: "N/A"}")
            appendLine("Format version: ${mesh?.formatVersion ?: "N/A"}")
            appendLine("Bones: ${mesh?.boneCount ?: 0} • Cubes: ${state.totalCubesInSource} • Polygons (poly_mesh): ${state.totalPolysInSource} • Locators: ${state.locatorsCount}")
            appendLine("Baked vertices: ${mesh?.vertexCount ?: 0} • Triangles: ${(mesh?.triangleIndexCount ?: 0) / 3}")
            appendLine("Bounds span: ${st.boundsSpanText}")
            appendLine("Geometry UV dims: ${mesh?.textureWidth ?: 0}x${mesh?.textureHeight ?: 0}")
            appendLine("Loaded texture: ${state.selectedTexturePath ?: "None"} (${st.textureWidth}x${st.textureHeight}) • Provenance: ${state.textureProvenanceDetail}")
            if (st.downsampledInfo != null) appendLine("Downsampled: ${st.downsampledInfo}")
            if (activeAnim != null) {
                appendLine("Active animation: ${activeAnim.animation.name} (${activeAnim.filePath})")
                appendLine("Animation bones matched: ${activeAnim.matchedBoneCount}/${activeAnim.totalModelBones}")
                if (activeAnim.unmatchedAnimBones.isNotEmpty()) {
                    appendLine("Unmatched anim bones: ${activeAnim.unmatchedAnimBones.joinToString()}")
                }
                activeAnim.animation.warnings.forEach { appendLine("Animation warning: $it") }
            }
            animCatalog?.diagnosticMessages?.forEach { appendLine("Anim catalog: $it") }
            if (state.diagnosticsNote.isNotBlank()) appendLine("Diagnostics note: ${state.diagnosticsNote}")
            if (!state.parseError.isNullOrBlank()) appendLine("Parse error (line ${state.parseErrorLine}): ${state.parseError}")
            state.warnings.forEach { appendLine("Warning: $it") }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.imePadding().navigationBarsPadding(),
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
                    Text("Copy details")
                }
                Button(onClick = onDismiss) { Text("Close") }
            }
        }
    )
}
