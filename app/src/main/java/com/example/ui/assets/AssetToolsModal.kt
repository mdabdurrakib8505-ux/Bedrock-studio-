package com.example.ui.assets

import android.graphics.Color as AndroidColor
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Colorize
import androidx.compose.material.icons.filled.FormatColorFill
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.feature.assets.PixelTool

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AssetToolsModal(
    onDismiss: () -> Unit,
    viewModel: AssetToolsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var selectedTab by remember { mutableIntStateOf(0) }
    val tabs = listOf("Texture PNG", "Pack Icon", "Lang", "Sound/OGG", "Recipe & Loot", "Entity & Script")

    val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) viewModel.importAudio(uri)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize().padding(12.dp),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Asset & Visual Studio", style = MaterialTheme.typography.titleLarge)
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close Asset Studio")
                    }
                }

                state.statusMessage?.let { msg ->
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            msg,
                            modifier = Modifier.padding(8.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }

                ScrollableTabRow(selectedTabIndex = selectedTab, edgePadding = 12.dp) {
                    tabs.forEachIndexed { idx, title ->
                        Tab(selected = selectedTab == idx, onClick = { selectedTab = idx }, text = { Text(title) })
                    }
                }

                when (selectedTab) {
                    0 -> PixelEditorTab(state, viewModel)
                    1 -> PackIconTab(state, viewModel)
                    2 -> LangEditorTab(state, viewModel)
                    3 -> AudioToolsTab(state, viewModel) { audioPicker.launch(arrayOf("audio/*")) }
                    4 -> RecipeLootTab(viewModel)
                    5 -> EntityAndScriptTab(state)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PixelEditorTab(state: AssetToolsUiState, viewModel: AssetToolsViewModel) {
    var textureName by remember { mutableStateOf("custom_item") }
    val palette = listOf(
        AndroidColor.parseColor("#2EE59D"),
        AndroidColor.parseColor("#38BDF8"),
        AndroidColor.parseColor("#FBBF24"),
        AndroidColor.parseColor("#FF5C77"),
        AndroidColor.parseColor("#FFFFFF"),
        AndroidColor.parseColor("#0E191F"),
        AndroidColor.parseColor("#8B5CF6"),
        AndroidColor.parseColor("#94A3B8")
    )

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = state.selectedTool == PixelTool.PENCIL,
                onClick = { viewModel.selectTool(PixelTool.PENCIL) },
                label = { Text("Pencil") },
                leadingIcon = { Icon(Icons.Default.Brush, null, modifier = Modifier.size(16.dp)) }
            )
            FilterChip(
                selected = state.selectedTool == PixelTool.FILL,
                onClick = { viewModel.selectTool(PixelTool.FILL) },
                label = { Text("Fill") },
                leadingIcon = { Icon(Icons.Default.FormatColorFill, null, modifier = Modifier.size(16.dp)) }
            )
            FilterChip(
                selected = state.selectedTool == PixelTool.ERASER,
                onClick = { viewModel.selectTool(PixelTool.ERASER) },
                label = { Text("Eraser") }
            )
            FilterChip(
                selected = state.selectedTool == PixelTool.EYEDROPPER,
                onClick = { viewModel.selectTool(PixelTool.EYEDROPPER) },
                label = { Text("Pick") },
                leadingIcon = { Icon(Icons.Default.Colorize, null, modifier = Modifier.size(16.dp)) }
            )
            FilterChip(
                selected = state.mirrorHorizontal,
                onClick = { viewModel.toggleMirrorH() },
                label = { Text("Mirror H") }
            )
            FilterChip(
                selected = state.mirrorVertical,
                onClick = { viewModel.toggleMirrorV() },
                label = { Text("Mirror V") }
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            palette.forEach { argb ->
                val selected = state.selectedColor == argb
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(Color(argb))
                        .border(if (selected) 3.dp else 1.dp, if (selected) Color.White else Color.Gray, CircleShape)
                        .clickable { viewModel.selectColor(argb) }
                )
            }
        }

        val sz = state.canvasSize
        Box(
            modifier = Modifier
                .fillMaxWidth(0.88f)
                .aspectRatio(1f)
                .align(Alignment.CenterHorizontally)
                .border(1.dp, MaterialTheme.colorScheme.outline)
                .pointerInput(sz, state.selectedTool, state.selectedColor, state.activeLayerIndex) {
                    detectTapGestures { offset ->
                        val px = ((offset.x / size.width) * sz).toInt().coerceIn(0, sz - 1)
                        val py = ((offset.y / size.height) * sz).toInt().coerceIn(0, sz - 1)
                        viewModel.applyPixelTap(px, py)
                    }
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val cellW = size.width / sz
                val cellH = size.height / sz
                for (y in 0 until sz) {
                    for (x in 0 until sz) {
                        val checker = if ((x + y) % 2 == 0) Color(0xFF141D24) else Color(0xFF1B2630)
                        drawRect(checker, Offset(x * cellW, y * cellH), Size(cellW, cellH))
                        state.layers.filter { it.visible }.forEach { layer ->
                            val c = layer.pixels.getOrElse(y * sz + x) { 0 }
                            if (((c ushr 24) and 0xFF) > 0) {
                                drawRect(Color(c), Offset(x * cellW, y * cellH), Size(cellW, cellH))
                            }
                        }
                        drawRect(Color(0x22FFFFFF), Offset(x * cellW, y * cellH), Size(cellW, cellH), style = androidx.compose.ui.graphics.drawscope.Stroke(0.5f))
                    }
                }
            }
        }

        // Layer controls
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Default.Layers, contentDescription = null)
            Text("Layers:", style = MaterialTheme.typography.titleSmall)
            OutlinedButton(onClick = { viewModel.addLayer() }) { Text("+ Layer") }
            listOf(16, 32).forEach { s ->
                FilterChip(selected = sz == s, onClick = { viewModel.setCanvasSize(s) }, label = { Text("${s}x$s") })
            }
        }
        state.layers.forEachIndexed { idx, layer ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (idx == state.activeLayerIndex) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f) else Color.Transparent)
                    .clickable { viewModel.selectLayer(idx) }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(layer.name, style = MaterialTheme.typography.bodyMedium)
                IconButton(onClick = { viewModel.toggleLayerVisibility(idx) }) {
                    Icon(if (layer.visible) Icons.Default.Visibility else Icons.Default.VisibilityOff, "Toggle layer")
                }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = textureName,
                onValueChange = { textureName = it },
                label = { Text("PNG Filename") },
                modifier = Modifier.weight(1f),
                singleLine = true
            )
            Button(onClick = { viewModel.savePixelTextureToProject(textureName) }) {
                Icon(Icons.Default.Save, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.size(6.dp))
                Text("Save PNG")
            }
        }
    }
}

@Composable
private fun PackIconTab(state: AssetToolsUiState, viewModel: AssetToolsViewModel) {
    var title by remember(state.activeProject?.name) { mutableStateOf(state.activeProject?.name ?: "Addon") }
    var accent by remember { mutableIntStateOf(AndroidColor.parseColor("#2EE59D")) }
    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Generate pack_icon.png for BP & RP", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Badge Label") }, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("#2EE59D", "#38BDF8", "#FBBF24", "#FF5C77").forEach { hex ->
                val c = AndroidColor.parseColor(hex)
                FilterChip(selected = accent == c, onClick = { accent = c }, label = { Text(hex) })
            }
        }
        Button(onClick = { viewModel.generateAndSavePackIcon(title, AndroidColor.parseColor("#0E191F"), accent) }) {
            Text("Generate & Save pack_icon.png")
        }
    }
}

@Composable
private fun LangEditorTab(state: AssetToolsUiState, viewModel: AssetToolsViewModel) {
    Column(modifier = Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Default.Translate, null)
                Text("en_US.lang (${state.langRows.count { it.isMissing }} missing)", style = MaterialTheme.typography.titleSmall)
            }
            Button(onClick = { viewModel.saveLangFile() }) { Text("Save Lang") }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(state.langRows, key = { it.key }) { row ->
                OutlinedTextField(
                    value = row.value,
                    onValueChange = { viewModel.updateLangEntry(row.key, it) },
                    label = {
                        Text(
                            if (row.isMissing) "${row.key} (MISSING)" else row.key,
                            color = if (row.isMissing) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
            }
        }
    }
}

@Composable
private fun AudioToolsTab(state: AssetToolsUiState, viewModel: AssetToolsViewModel, onPickAudio: () -> Unit) {
    var soundName by remember { mutableStateOf("custom_effect") }
    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Sound Importer, Trimmer & OGG Converter", style = MaterialTheme.typography.titleMedium)
        Button(onClick = onPickAudio) {
            Icon(Icons.Default.MusicNote, null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.size(6.dp))
            Text("Import Audio File")
        }
        if (state.audioPcm.isNotEmpty()) {
            Text("Trim Window: ${(state.trimStart * 100).toInt()}% – ${(state.trimEnd * 100).toInt()}%")
            RangeSlider(
                value = state.trimStart..state.trimEnd,
                onValueChange = { viewModel.updateAudioTrim(it.start, it.endInclusive) }
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { viewModel.previewTrimmedAudio() }) {
                    Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(16.dp))
                    Text("Preview")
                }
                OutlinedTextField(value = soundName, onValueChange = { soundName = it }, label = { Text("OGG Name") }, modifier = Modifier.weight(1f))
                Button(onClick = { viewModel.exportTrimmedAudioToProject(soundName) }) { Text("Save .ogg") }
            }
        }
    }
}

@Composable
private fun RecipeLootTab(viewModel: AssetToolsViewModel) {
    var recipeId by remember { mutableStateOf("studio:emerald_blade") }
    var row1 by remember { mutableStateOf(" X ") }
    var row2 by remember { mutableStateOf(" X ") }
    var row3 by remember { mutableStateOf(" S ") }
    var ingredient by remember { mutableStateOf("minecraft:emerald") }
    var resultItem by remember { mutableStateOf("studio:serum") }
    var lootName by remember { mutableStateOf("titan_drops") }
    var lootItem by remember { mutableStateOf("minecraft:diamond") }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("Visual Shaped Recipe Editor", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(value = recipeId, onValueChange = { recipeId = it }, label = { Text("Recipe ID") }, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = row1, onValueChange = { row1 = it }, label = { Text("Row 1") }, modifier = Modifier.weight(1f))
            OutlinedTextField(value = row2, onValueChange = { row2 = it }, label = { Text("Row 2") }, modifier = Modifier.weight(1f))
            OutlinedTextField(value = row3, onValueChange = { row3 = it }, label = { Text("Row 3") }, modifier = Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = ingredient, onValueChange = { ingredient = it }, label = { Text("Key X Item") }, modifier = Modifier.weight(1f))
            OutlinedTextField(value = resultItem, onValueChange = { resultItem = it }, label = { Text("Result Item") }, modifier = Modifier.weight(1f))
        }
        Button(onClick = { viewModel.saveVisualRecipe(recipeId, row1, row2, row3, ingredient, resultItem) }) {
            Text("Save Recipe JSON")
        }

        HorizontalDivider()
        Text("Visual Loot Table Editor", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = lootName, onValueChange = { lootName = it }, label = { Text("Table Name") }, modifier = Modifier.weight(1f))
            OutlinedTextField(value = lootItem, onValueChange = { lootItem = it }, label = { Text("Drop Item") }, modifier = Modifier.weight(1f))
        }
        Button(onClick = { viewModel.saveVisualLootTable(lootName, lootItem, 1, 3, 10) }) {
            Text("Save Loot Table JSON")
        }
    }
}

@Composable
private fun EntityAndScriptTab(state: AssetToolsUiState) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Text("Entity Behavior Visualizer", style = MaterialTheme.typography.titleMedium)
        }
        if (state.entityBehaviors.isEmpty()) {
            item { Text("No BP/entities/*.json found in active project.", style = MaterialTheme.typography.bodySmall) }
        } else {
            items(state.entityBehaviors) { entity ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(entity.identifier, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        if (entity.goals.isNotEmpty()) {
                            Text("AI Priority Stack:", style = MaterialTheme.typography.labelMedium)
                            entity.goals.forEach { (prio, name) ->
                                Text("  P$prio -> $name", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        if (entity.componentGroups.isNotEmpty()) {
                            Text("Groups: ${entity.componentGroups.joinToString()}", style = MaterialTheme.typography.bodySmall)
                        }
                        if (entity.events.isNotEmpty()) {
                            Text("Events: ${entity.events.joinToString()}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
        item {
            HorizontalDivider()
            Text("Script API Inspector & Logs", style = MaterialTheme.typography.titleMedium)
        }
        items(state.scriptLogLines) { line ->
            Text(line, style = MaterialTheme.typography.labelSmall)
        }
    }
}
