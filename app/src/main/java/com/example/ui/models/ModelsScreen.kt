package com.example.ui.models

import android.content.Intent
import android.graphics.Bitmap
import android.opengl.GLSurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Gif
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.core.content.FileProvider
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.feature.blockbench.BlockbenchWebView
import com.example.feature.viewer.BedrockModelGlRenderer
import com.example.ui.theme.StudioError
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun ModelsScreen(
    onOpenJsonPaste: () -> Unit = {},
    viewModel: ModelsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val renderer = remember { BedrockModelGlRenderer() }
    var glViewRef by remember { mutableStateOf<GLSurfaceView?>(null) }
    var showPasteModal by remember { mutableStateOf(false) }
    var blockbenchInitialized by remember { mutableStateOf(false) }

    if (state.useBlockbenchMode) blockbenchInitialized = true

    LaunchedEffect(state.geometry, state.selectedBoneIndex, state.wireframe, state.showGrid, state.showSteveRef) {
        renderer.geometry = state.geometry
        renderer.selectedBoneName = state.geometry?.bones?.getOrNull(state.selectedBoneIndex)?.name
        renderer.wireframeMode = state.wireframe
        renderer.showGrid = state.showGrid
        renderer.showSteveReference = state.showSteveRef
        glViewRef?.requestRender()
    }

    LaunchedEffect(state.selectedTexturePath) {
        renderer.setTextureBitmap(viewModel.loadTextureBitmap())
        glViewRef?.requestRender()
    }

    LaunchedEffect(state.animations, state.activeAnimationIndex, state.animTimeSec) {
        renderer.activeAnimation = state.animations.getOrNull(state.activeAnimationIndex)
        renderer.animationTimeSec = state.animTimeSec
        glViewRef?.requestRender()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SingleChoiceSegmentedButtonRow {
                SegmentedButton(
                    selected = !state.useBlockbenchMode,
                    onClick = { viewModel.setBlockbenchMode(false) },
                    shape = SegmentedButtonDefaults.itemShape(0, 2)
                ) { Text("Native Editor") }
                SegmentedButton(
                    selected = state.useBlockbenchMode,
                    onClick = { viewModel.setBlockbenchMode(true) },
                    shape = SegmentedButtonDefaults.itemShape(1, 2)
                ) { Text(if (state.hasUnsavedBlockbenchEdits) "Blockbench *" else "Blockbench") }
            }
            OutlinedButton(onClick = { showPasteModal = true }) { Text("Paste JSON") }
        }

        state.statusMessage?.let { msg ->
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(msg, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = { viewModel.clearStatus() }) { Text("OK") }
                }
            }
        }

        // Model selector chips work in BOTH Blockbench & Native Editor modes
        if (state.modelFiles.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(state.modelFiles) { _, path ->
                    FilterChip(
                        selected = state.selectedModelPath == path,
                        onClick = { viewModel.loadModelFile(path) },
                        label = { Text(path.substringAfterLast('/')) }
                    )
                }
            }
        }

        // Keep BlockbenchWebView alive once initialized so switching between Native Editor and Blockbench keeps state!
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (blockbenchInitialized) {
                BlockbenchWebView(
                    modelJson = state.rawModelJson,
                    textureDataUrl = state.selectedTextureDataUrl,
                    animationJson = state.rawAnimationJson,
                    onSaveGeoJson = { viewModel.saveFromBlockbench(it, isBbModel = false) },
                    onSaveBbModel = { viewModel.saveFromBlockbench(it, isBbModel = true) },
                    onSaveAnimationJson = { viewModel.saveAnimationFromBlockbench(it) },
                    onSaveTextureDataUrl = { viewModel.saveTextureFromBlockbench(it) },
                    onSwitchToNativeEditor = { viewModel.setBlockbenchMode(false) },
                    onDirtyChange = { viewModel.setUnsavedBlockbenchEdits(it) },
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(if (state.useBlockbenchMode) 2f else 0f)
                        .alpha(if (state.useBlockbenchMode) 1f else 0f)
                )
            }

            if (!state.useBlockbenchMode) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                        .zIndex(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (state.parseError != null) {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Parse Error (Line ${state.parseErrorLine})", color = StudioError, fontWeight = FontWeight.Bold)
                                Text(state.parseError!!, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }

                    // OpenGL ES 3D Viewport
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(250.dp)
                            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(14.dp))
                            .pointerInput(Unit) {
                                detectTransformGestures { _, pan, zoom, _ ->
                                    renderer.yawDeg += pan.x * 0.35f
                                    renderer.pitchDeg = (renderer.pitchDeg + pan.y * 0.35f).coerceIn(-85f, 85f)
                                    renderer.distance = (renderer.distance / zoom).coerceIn(10f, 120f)
                                    glViewRef?.requestRender()
                                }
                            }
                    ) {
                        AndroidView(
                            modifier = Modifier.fillMaxSize().testTag("opengl_model_viewport"),
                            factory = { ctx ->
                                GLSurfaceView(ctx).apply {
                                    setEGLContextClientVersion(2)
                                    setRenderer(renderer)
                                    renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                                    glViewRef = this
                                }
                            },
                            update = { glViewRef = it }
                        )

                        Row(
                            modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            IconButton(onClick = { viewModel.toggleWireframe() }) {
                                Icon(Icons.Default.ViewInAr, "Toggle wireframe")
                            }
                            IconButton(onClick = { viewModel.toggleGrid() }) {
                                Icon(Icons.Default.GridOn, "Toggle grid")
                            }
                            IconButton(onClick = { viewModel.toggleSteveRef() }) {
                                Icon(Icons.Default.Person, "Toggle Steve scale reference")
                            }
                            IconButton(onClick = {
                                renderer.pendingScreenshotCallback = { bmp ->
                                    viewModel.saveScreenshotBitmap(bmp) { file ->
                                        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                                        val share = Intent(Intent.ACTION_SEND).apply {
                                            type = "image/png"
                                            putExtra(Intent.EXTRA_STREAM, uri)
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        context.startActivity(Intent.createChooser(share, "Share Model Render"))
                                    }
                                }
                                glViewRef?.requestRender()
                            }) {
                                Icon(Icons.Default.CameraAlt, "Capture screenshot")
                            }
                            IconButton(onClick = {
                                scope.launch {
                                    val frames = mutableListOf<Bitmap>()
                                    val origYaw = renderer.yawDeg
                                    for (step in 0 until 12) {
                                        renderer.yawDeg = origYaw + step * 30f
                                        var captured: Bitmap? = null
                                        renderer.pendingScreenshotCallback = { captured = it }
                                        glViewRef?.requestRender()
                                        delay(60)
                                        captured?.let { frames += it }
                                    }
                                    renderer.yawDeg = origYaw
                                    glViewRef?.requestRender()
                                    if (frames.isNotEmpty()) {
                                        viewModel.exportTurntableGif(frames) { gif ->
                                            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", gif)
                                            val share = Intent(Intent.ACTION_SEND).apply {
                                                type = "image/gif"
                                                putExtra(Intent.EXTRA_STREAM, uri)
                                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            }
                                            context.startActivity(Intent.createChooser(share, "Share Turntable GIF"))
                                        }
                                    }
                                }
                            }) {
                                Icon(Icons.Default.Gif, "Export turntable GIF")
                            }
                        }
                    }

                    // Texture & Animation Controls + Bone/Cube Tools
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(onClick = { viewModel.addBoneToGeometry("") }) {
                            Icon(Icons.Default.Add, null, modifier = Modifier.size(16.dp))
                            Text("Bone")
                        }
                        OutlinedButton(onClick = { viewModel.addCubeToSelectedBone() }) {
                            Icon(Icons.Default.Add, null, modifier = Modifier.size(16.dp))
                            Text("Cube")
                        }
                        state.textureFiles.forEach { tex ->
                            FilterChip(
                                selected = state.selectedTexturePath == tex,
                                onClick = { viewModel.selectTexture(tex) },
                                label = { Text("Tex: ${tex.substringAfterLast('/')}") }
                            )
                        }
                        state.animationFiles.forEach { animPath ->
                            FilterChip(
                                selected = state.selectedAnimationPath == animPath,
                                onClick = { viewModel.loadAnimationFile(animPath) },
                                label = { Text("Anim: ${animPath.substringAfterLast('/')}") }
                            )
                        }
                    }

                    if (state.animations.isNotEmpty()) {
                        val anim = state.animations.getOrNull(state.activeAnimationIndex)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            IconButton(onClick = { viewModel.togglePlayAnimation() }) {
                                Icon(if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, "Play/Pause animation")
                            }
                            Slider(
                                value = state.animTimeSec,
                                onValueChange = { viewModel.setAnimTime(it) },
                                valueRange = 0f..(anim?.lengthSeconds?.coerceAtLeast(0.5f) ?: 2f),
                                modifier = Modifier.weight(1f)
                            )
                            Text("${String.format("%.1f", state.animSpeed)}x", modifier = Modifier.clickable {
                                val next = if (state.animSpeed >= 2f) 0.5f else state.animSpeed + 0.5f
                                viewModel.setAnimSpeed(next)
                            })
                        }
                    }

                    val geo = state.geometry
                    if (geo != null) {
                        LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            item {
                                Text(
                                    "Bones (${geo.bones.size}) • UV ${geo.textureWidth}x${geo.textureHeight}",
                                    style = MaterialTheme.typography.titleSmall
                                )
                            }
                            itemsIndexed(geo.bones) { bIdx, bone ->
                                val isSel = bIdx == state.selectedBoneIndex
                                Card(
                                    modifier = Modifier.fillMaxWidth().clickable { viewModel.selectBone(bIdx) }
                                ) {
                                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                "${bone.name} (${bone.cubes.size} cubes)",
                                                fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                                                color = if (isSel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                            )
                                            TextButton(onClick = { viewModel.jumpToBoneJson(bone.jsonLine) }) {
                                                Icon(Icons.Default.Code, null, modifier = Modifier.size(16.dp))
                                                Text("L${bone.jsonLine}")
                                            }
                                        }
                                        if (isSel && bone.cubes.isNotEmpty()) {
                                            val cube = bone.cubes.first()
                                            var pivY by remember(bone.name) { mutableFloatStateOf(bone.pivot.getOrElse(1) { 0f }) }
                                            var origY by remember(bone.name) { mutableFloatStateOf(cube.origin.getOrElse(1) { 0f }) }
                                            var sizeX by remember(bone.name) { mutableFloatStateOf(cube.size.getOrElse(0) { 4f }) }

                                            Text(
                                                "Pivot Y: ${pivY.toInt()} | Origin Y: ${origY.toInt()} | Width: ${sizeX.toInt()}",
                                                style = MaterialTheme.typography.bodySmall
                                            )
                                            Slider(value = pivY, onValueChange = { pivY = it }, valueRange = -16f..48f)
                                            Slider(value = origY, onValueChange = { origY = it }, valueRange = -16f..48f)
                                            Slider(value = sizeX, onValueChange = { sizeX = it }, valueRange = 1f..32f)
                                            Button(onClick = {
                                                val newPiv = listOf(bone.pivot.getOrElse(0) { 0f }, pivY, bone.pivot.getOrElse(2) { 0f })
                                                val newOrig = listOf(cube.origin.getOrElse(0) { 0f }, origY, cube.origin.getOrElse(2) { 0f })
                                                val newSize = listOf(sizeX, cube.size.getOrElse(1) { 4f }, cube.size.getOrElse(2) { 4f })
                                                viewModel.updateSelectedCubeTransform(newPiv, newOrig, newSize)
                                            }) {
                                                Text("Write Changes to JSON")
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

    if (showPasteModal) {
        var pasted by remember { mutableStateOf(state.rawModelJson) }
        AlertDialog(
            onDismissRequest = { showPasteModal = false },
            title = { Text("Paste Bedrock Geometry JSON") },
            text = {
                OutlinedTextField(
                    value = pasted,
                    onValueChange = { pasted = it },
                    modifier = Modifier.fillMaxWidth().height(220.dp)
                )
            },
            confirmButton = {
                Button(onClick = { viewModel.parseRawJson(pasted); showPasteModal = false }) { Text("Render") }
            },
            dismissButton = {
                TextButton(onClick = { showPasteModal = false }) { Text("Cancel") }
            }
        )
    }
}
