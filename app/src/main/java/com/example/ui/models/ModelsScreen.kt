package com.example.ui.models

import android.content.Intent
import android.graphics.Bitmap
import android.opengl.GLSurfaceView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.FilterCenterFocus
import androidx.compose.material.icons.filled.Flip
import androidx.compose.material.icons.filled.Gif
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.ImageSearch
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.feature.blockbench.BlockbenchWebView
import com.example.feature.viewer.BedrockModelGlRenderer
import com.example.feature.viewer.ViewerBackgroundPreset
import com.example.feature.viewer.ViewerDisplayMode
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.StudioError
import com.example.ui.theme.StudioWarning
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun ModelsScreen(
    onOpenJsonPaste: () -> Unit = {},
    viewModel: ModelsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val renderer = remember {
        BedrockModelGlRenderer(
            onGlError = { err -> viewModel.setGlError(err) },
            onStatsUpdate = { snap -> viewModel.updateStats(snap) }
        )
    }
    var glViewRef by remember { mutableStateOf<GLSurfaceView?>(null) }
    var inertiaJob by remember { mutableStateOf<Job?>(null) }
    var showPasteModal by remember { mutableStateOf(false) }
    var blockbenchInitialized by remember { mutableStateOf(false) }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            viewModel.importPickedTextureUri(uri)
        }
    }

    if (state.useBlockbenchMode) blockbenchInitialized = true

    // Upload baked mesh whenever parsed mesh or reset token changes
    LaunchedEffect(state.bakedMesh, state.cameraResetToken) {
        renderer.setBakedMesh(state.bakedMesh, resetCamera = state.cameraResetToken > 0)
        glViewRef?.requestRender()
    }

    // Sync lightweight renderer properties without recreating GLSurfaceView
    LaunchedEffect(
        state.selectedBoneIndex,
        state.hiddenBoneIndices,
        state.soloBoneIndex,
        state.displayMode,
        state.backgroundPreset,
        state.doubleSided,
        state.alphaCutout,
        state.wireframeOverlay,
        state.showGrid,
        state.showSteveRef,
        state.bakedMesh
    ) {
        val boneCount = state.bakedMesh?.boneCount ?: 0
        renderer.selectedBoneIndex = state.selectedBoneIndex
        renderer.hiddenBoneMask = viewModel.buildHiddenBoneMask(boneCount)
        renderer.displayMode = state.displayMode
        renderer.backgroundPreset = state.backgroundPreset
        renderer.doubleSided = state.doubleSided
        renderer.alphaCutout = state.alphaCutout
        renderer.wireframeOverlay = state.wireframeOverlay
        renderer.showGrid = state.showGrid
        renderer.showSteveReference = state.showSteveRef
        glViewRef?.requestRender()
    }

    // Texture source loader (retained across backgrounding / GL context recreation)
    LaunchedEffect(state.selectedTexturePath, state.customTextureUriString) {
        val hasSrc = state.selectedTexturePath != null || state.customTextureUriString != null
        renderer.setTextureLoader(
            if (hasSrc) { maxDim -> viewModel.decodeTextureForGl(maxDim) } else null
        )
        glViewRef?.requestRender()
    }

    // Animation sync + continuous render mode during playback
    LaunchedEffect(state.animations, state.activeAnimationIndex, state.animTimeSec, state.isPlaying) {
        renderer.activeAnimation = state.animations.getOrNull(state.activeAnimationIndex)
        renderer.animationTimeSec = state.animTimeSec
        glViewRef?.let { gv ->
            gv.renderMode = if (state.isPlaying) {
                GLSurfaceView.RENDERMODE_CONTINUOUSLY
            } else {
                GLSurfaceView.RENDERMODE_WHEN_DIRTY
            }
            if (!state.isPlaying) gv.requestRender()
        }
    }

    // GL lifecycle observer (pause/resume + native resource cleanup)
    DisposableEffect(lifecycleOwner, glViewRef) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> glViewRef?.onResume()
                Lifecycle.Event.ON_PAUSE -> glViewRef?.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            inertiaJob?.cancel()
            glViewRef?.queueEvent { renderer.releaseGlResources() }
        }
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
                ) { Text("Native Viewer") }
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

        // Model selector chips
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
                    visible = state.useBlockbenchMode,
                    modifier = Modifier.fillMaxSize()
                )
            }

            if (!state.useBlockbenchMode) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    // Errors / Warnings / Simplified fallback banner
                    state.parseError?.let { err ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = StudioError.copy(alpha = 0.14f))
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("Model Parse Error (Line ${state.parseErrorLine})", color = StudioError, fontWeight = FontWeight.Bold)
                                Text(err, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }

                    state.glError?.let { glErr ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = StudioError.copy(alpha = 0.14f))
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp).fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(glErr, color = StudioError, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                TextButton(onClick = { viewModel.setGlError(null) }) { Text("Dismiss") }
                            }
                        }
                    }

                    if (state.recommendSimplified || state.warnings.isNotEmpty()) {
                        Surface(
                            color = StudioWarning.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(Icons.Default.Warning, null, tint = StudioWarning, modifier = Modifier.size(16.dp))
                                val summary = buildString {
                                    if (state.recommendSimplified) {
                                        append("Large model (${state.totalCubesInSource} cubes). ")
                                    }
                                    if (state.warnings.isNotEmpty()) {
                                        append(state.warnings.first())
                                    }
                                }
                                Text(summary, style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
                                if (state.recommendSimplified || state.simplifiedView) {
                                    TextButton(onClick = { viewModel.toggleSimplifiedView() }) {
                                        Text(if (state.simplifiedView) "Full Detail" else "Simplified View")
                                    }
                                }
                            }
                        }
                    }

                    // Multi-geometry variant switcher
                    if (state.availableGeometries.size > 1) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(state.availableGeometries) { gId ->
                                FilterChip(
                                    selected = state.selectedGeometryId == gId,
                                    onClick = { viewModel.selectGeometryVariant(gId) },
                                    label = { Text(gId.substringAfter("geometry.")) }
                                )
                            }
                        }
                    }

                    // OpenGL ES 3.0 3D Viewport with Orbit / 2-Finger Pan & Zoom / Tap Bone Pick / Inertia
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(255.dp)
                            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(14.dp))
                            .pointerInput(state.bakedMesh) {
                                awaitEachGesture {
                                    val firstDown = awaitFirstDown(requireUnconsumed = false)
                                    inertiaJob?.cancel()
                                    val downPos = firstDown.position
                                    var maxDist = 0f
                                    var lastVelX = 0f
                                    var lastVelY = 0f

                                    do {
                                        val event = awaitPointerEvent()
                                        val pressed = event.changes.count { it.pressed }
                                        if (pressed == 0) break

                                        val centroid = event.calculateCentroid(useCurrent = true)
                                        val dx = centroid.x - downPos.x
                                        val dy = centroid.y - downPos.y
                                        val d = kotlin.math.sqrt(dx * dx + dy * dy)
                                        if (d > maxDist) maxDist = d

                                        val pan = event.calculatePan()
                                        val zoom = event.calculateZoom()

                                        if (pressed >= 2) {
                                            // 2-finger pinch zoom + view-space pan
                                            renderer.distance = (renderer.distance / zoom.coerceIn(0.6f, 1.5f)).coerceIn(4f, 400f)
                                            val yawRad = Math.toRadians(renderer.yawDeg.toDouble())
                                            val rightX = cos(yawRad).toFloat()
                                            val rightZ = -sin(yawRad).toFloat()
                                            val panScale = renderer.distance * 0.0018f
                                            renderer.targetX -= rightX * pan.x * panScale
                                            renderer.targetZ -= rightZ * pan.x * panScale
                                            renderer.targetY += pan.y * panScale
                                            glViewRef?.requestRender()
                                            event.changes.forEach { it.consume() }
                                        } else if (pan.x != 0f || pan.y != 0f) {
                                            val dyaw = pan.x * 0.36f
                                            val dpitch = pan.y * 0.36f
                                            renderer.yawDeg += dyaw
                                            renderer.pitchDeg = (renderer.pitchDeg + dpitch).coerceIn(-86f, 86f)
                                            lastVelX = dyaw
                                            lastVelY = dpitch
                                            glViewRef?.requestRender()
                                            event.changes.forEach { it.consume() }
                                        }
                                    } while (true)

                                    if (maxDist < 12f) {
                                        // Tap-to-pick bone
                                        val picked = renderer.pickBoneAtScreen(downPos.x, downPos.y)
                                        if (picked != null) {
                                            viewModel.selectBone(picked)
                                        }
                                    } else if (abs(lastVelX) > 0.25f || abs(lastVelY) > 0.25f) {
                                        renderer.velYaw = lastVelX.coerceIn(-8f, 8f)
                                        renderer.velPitch = lastVelY.coerceIn(-8f, 8f)
                                        inertiaJob = scope.launch {
                                            while (isActive && renderer.stepCameraInertia()) {
                                                glViewRef?.requestRender()
                                                delay(16)
                                            }
                                        }
                                    }
                                }
                            }
                    ) {
                        AndroidView(
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("opengl_model_viewport"),
                            factory = { ctx ->
                                GLSurfaceView(ctx).apply {
                                    setEGLContextClientVersion(3)
                                    setEGLConfigChooser(8, 8, 8, 8, 16, 0)
                                    setRenderer(renderer)
                                    renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                                    glViewRef = this
                                }
                            },
                            update = { glViewRef = it }
                        )

                        if (state.isLoadingModel) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color.Black.copy(alpha = 0.45f)),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator()
                            }
                        }

                        // Live Stats HUD
                        if (state.showStatsHud && state.bakedMesh != null) {
                            val st = state.stats
                            Surface(
                                color = Color.Black.copy(alpha = 0.58f),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(8.dp)
                            ) {
                                val texLabel = if (st.textureWidth > 0) "${st.textureWidth}x${st.textureHeight}" else "NoTex"
                                Text(
                                    text = "${st.fps}fps • ${st.cubeCount}c • ${st.vertexCount}v • ${st.drawCalls}dc • $texLabel • ${String.format("%.1f", st.nativeGpuMb)}MB • ${st.parseBakeMs}ms",
                                    color = Color(0xFFD9F9EE),
                                    fontFamily = JetBrainsMonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }

                        // Viewport Quick Toolbar
                        Row(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(0.dp)
                        ) {
                            IconButton(onClick = { viewModel.triggerResetCamera() }) {
                                Icon(Icons.Default.CenterFocusStrong, "Reset camera")
                            }
                            IconButton(onClick = { viewModel.toggleWireframeOverlay() }) {
                                Icon(Icons.Default.ViewInAr, "Toggle wireframe overlay")
                            }
                            IconButton(onClick = { viewModel.toggleDoubleSided() }) {
                                Icon(Icons.Default.Flip, "Toggle double-sided faces")
                            }
                            IconButton(onClick = { viewModel.toggleGrid() }) {
                                Icon(Icons.Default.GridOn, "Toggle grid")
                            }
                            IconButton(onClick = { viewModel.toggleSteveRef() }) {
                                Icon(Icons.Default.Person, "Toggle Steve scale reference")
                            }
                            IconButton(onClick = { viewModel.toggleStatsHud() }) {
                                Icon(Icons.Default.Analytics, "Toggle stats HUD")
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
                                        val def = CompletableDeferred<Bitmap>()
                                        renderer.pendingScreenshotCallback = { def.complete(it) }
                                        glViewRef?.requestRender()
                                        withTimeoutOrNull(450L) { def.await() }?.let { frames += it }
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

                    // Display Modes & Background Presets
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ViewerDisplayMode.entries.forEach { mode ->
                            FilterChip(
                                selected = state.displayMode == mode,
                                onClick = { viewModel.setDisplayMode(mode) },
                                label = { Text(mode.label) }
                            )
                        }
                        ViewerBackgroundPreset.entries.forEach { bg ->
                            FilterChip(
                                selected = state.backgroundPreset == bg,
                                onClick = { viewModel.setBackgroundPreset(bg) },
                                label = { Text("BG: ${bg.label}") }
                            )
                        }
                    }

                    // Texture Picker (client_entity layers + Photo Picker + RP textures) & Bone/Cube Tools
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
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
                        OutlinedButton(onClick = {
                            photoPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        }) {
                            Icon(Icons.Default.ImageSearch, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.size(4.dp))
                            Text("Pick Texture")
                        }
                        if (state.selectedTexturePath != null || state.customTextureUriString != null) {
                            FilterChip(
                                selected = false,
                                onClick = { viewModel.clearSelectedTexture() },
                                label = { Text("No Tex") }
                            )
                        }
                        state.recommendedTextures.forEach { rec ->
                            FilterChip(
                                selected = state.selectedTexturePath == rec.relativePath,
                                onClick = { viewModel.selectTexture(rec.relativePath) },
                                label = { Text("${rec.layerName}: ${rec.relativePath.substringAfterLast('/')}") }
                            )
                        }
                        val recPaths = state.recommendedTextures.map { it.relativePath }.toSet()
                        state.textureFiles.filterNot { recPaths.contains(it) }.forEach { tex ->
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

                    // Animations Selector + Playback Bar
                    if (state.animations.isNotEmpty()) {
                        if (state.animations.size > 1) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                itemsIndexed(state.animations) { idx, anim ->
                                    FilterChip(
                                        selected = state.activeAnimationIndex == idx,
                                        onClick = { viewModel.selectAnimationIndex(idx) },
                                        label = { Text(anim.name.substringAfterLast('.')) }
                                    )
                                }
                            }
                        }
                        val anim = state.animations.getOrNull(state.activeAnimationIndex)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
                            IconButton(onClick = { viewModel.toggleAnimLoop() }) {
                                Icon(
                                    Icons.Default.Repeat,
                                    "Toggle animation loop",
                                    tint = if (state.animLoop) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    // Bone Tree (backed by BakedModelMesh.bones so even 25k-cube models list all bones smoothly)
                    val mesh = state.bakedMesh
                    val geo = state.geometry
                    if (mesh != null) {
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            item {
                                Text(
                                    "Bones (${mesh.boneCount}) • ${mesh.cubeCount} cubes • UV ${mesh.textureWidth}x${mesh.textureHeight}",
                                    style = MaterialTheme.typography.titleSmall
                                )
                            }
                            itemsIndexed(mesh.bones) { bIdx, boneMeta ->
                                val isSel = bIdx == state.selectedBoneIndex
                                val isHidden = boneMeta.neverRender ||
                                    state.hiddenBoneIndices.contains(bIdx) ||
                                    (state.soloBoneIndex != null && state.soloBoneIndex != bIdx)
                                val isSolo = state.soloBoneIndex == bIdx

                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { viewModel.selectBone(bIdx) }
                                ) {
                                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "${boneMeta.name} (${boneMeta.cubeCount} cubes)",
                                                    fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                                                    color = if (isSel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                                )
                                                if (boneMeta.parentName != null) {
                                                    Text(
                                                        text = "parent: ${boneMeta.parentName}",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                IconButton(onClick = { viewModel.toggleBoneVisibility(bIdx) }) {
                                                    Icon(
                                                        if (isHidden) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                                        contentDescription = "Toggle bone visibility"
                                                    )
                                                }
                                                IconButton(onClick = { viewModel.toggleSoloBone(bIdx) }) {
                                                    Icon(
                                                        Icons.Default.FilterCenterFocus,
                                                        contentDescription = "Solo bone",
                                                        tint = if (isSolo) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                                TextButton(onClick = { viewModel.jumpToBoneJson(boneMeta.jsonLine) }) {
                                                    Icon(Icons.Default.Code, null, modifier = Modifier.size(16.dp))
                                                    Text("L${boneMeta.jsonLine}")
                                                }
                                            }
                                        }

                                        val uiBone = geo?.bones?.getOrNull(bIdx)
                                        if (isSel && uiBone != null && uiBone.cubes.isNotEmpty()) {
                                            val cube = uiBone.cubes.first()
                                            var pivY by remember(boneMeta.name) { mutableFloatStateOf(uiBone.pivot.getOrElse(1) { 0f }) }
                                            var origY by remember(boneMeta.name) { mutableFloatStateOf(cube.origin.getOrElse(1) { 0f }) }
                                            var sizeX by remember(boneMeta.name) { mutableFloatStateOf(cube.size.getOrElse(0) { 4f }) }

                                            Text(
                                                "Pivot Y: ${pivY.toInt()} | Origin Y: ${origY.toInt()} | Width: ${sizeX.toInt()}",
                                                style = MaterialTheme.typography.bodySmall
                                            )
                                            Slider(value = pivY, onValueChange = { pivY = it }, valueRange = -16f..48f)
                                            Slider(value = origY, onValueChange = { origY = it }, valueRange = -16f..48f)
                                            Slider(value = sizeX, onValueChange = { sizeX = it }, valueRange = 1f..32f)
                                            Button(onClick = {
                                                val newPiv = listOf(uiBone.pivot.getOrElse(0) { 0f }, pivY, uiBone.pivot.getOrElse(2) { 0f })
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
