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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FilterCenterFocus
import androidx.compose.material.icons.filled.Flip
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Gif
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.ImageSearch
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Place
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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.model.ModelAnimation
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
import kotlinx.coroutines.flow.StateFlow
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
    var showModelPicker by remember { mutableStateOf(false) }
    var showAnimPicker by remember { mutableStateOf(false) }
    var showTexturePicker by remember { mutableStateOf(false) }
    var showDisplayMenu by remember { mutableStateOf(false) }
    var showGeoVariantMenu by remember { mutableStateOf(false) }
    var showMoreToolsMenu by remember { mutableStateOf(false) }
    var boneTreeExpanded by remember { mutableStateOf(true) }
    var blockbenchInitialized by remember { mutableStateOf(false) }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) viewModel.importPickedTextureUri(uri)
    }

    if (state.useBlockbenchMode) blockbenchInitialized = true

    LaunchedEffect(state.bakedMesh, state.cameraResetToken) {
        renderer.setBakedMesh(state.bakedMesh, resetCamera = state.cameraResetToken > 0)
        glViewRef?.requestRender()
    }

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
        state.showLocators,
        state.useMipmaps,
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
        renderer.showLocators = state.showLocators
        renderer.useMipmaps = state.useMipmaps
        glViewRef?.requestRender()
    }

    LaunchedEffect(state.selectedTexturePath, state.customTextureUriString) {
        val hasSrc = state.selectedTexturePath != null || state.customTextureUriString != null
        renderer.setTextureLoader(
            if (hasSrc) { maxDim -> viewModel.decodeTextureForGl(maxDim) } else null
        )
        glViewRef?.requestRender()
    }

    LaunchedEffect(state.activeScopedAnimation, state.activeAnimationIndex, state.isPlaying) {
        val activeAnim = state.activeScopedAnimation?.animation
            ?: if (state.activeAnimationIndex >= 0) state.animations.getOrNull(state.activeAnimationIndex) else null
        renderer.activeAnimation = activeAnim
        glViewRef?.let { gv ->
            gv.renderMode = if (state.isPlaying && activeAnim != null) {
                GLSurfaceView.RENDERMODE_CONTINUOUSLY
            } else {
                GLSurfaceView.RENDERMODE_WHEN_DIRTY
            }
            if (!state.isPlaying || activeAnim == null) gv.requestRender()
        }
    }

    DisposableEffect(renderer) {
        viewModel.attachGlRenderer(renderer)
        onDispose { viewModel.attachGlRenderer(null) }
    }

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
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Sub-mode switcher + Blockbench & Paste JSON actions
        if (!state.isFullscreenViewport) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SingleChoiceSegmentedButtonRow {
                    ModelsSubMode.entries.forEachIndexed { idx, mode ->
                        SegmentedButton(
                            selected = !state.useBlockbenchMode && state.subMode == mode,
                            onClick = { viewModel.setSubMode(mode) },
                            shape = SegmentedButtonDefaults.itemShape(idx, ModelsSubMode.entries.size)
                        ) {
                            Text(mode.label, maxLines = 1)
                        }
                    }
                }

                FilterChip(
                    selected = state.useBlockbenchMode,
                    onClick = { viewModel.setBlockbenchMode(!state.useBlockbenchMode) },
                    label = {
                        Text(
                            if (state.hasUnsavedBlockbenchEdits) "Blockbench (Unsaved)" else "Blockbench",
                            color = if (state.hasUnsavedBlockbenchEdits) StudioWarning else Color.Unspecified,
                            maxLines = 1
                        )
                    }
                )
                OutlinedButton(onClick = { showPasteModal = true }) { Text("Paste JSON") }
            }
        }

        state.statusMessage?.let { msg ->
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(msg, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f), maxLines = 2)
                    TextButton(onClick = { viewModel.clearStatus() }) { Text("OK") }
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
                when (state.subMode) {
                    ModelsSubMode.ENTITY -> {
                        EntityPreviewPanel(
                            project = state.activeProject,
                            catalog = state.entityCatalog,
                            selectedEntityId = state.selectedEntityId,
                            onSelectEntity = { viewModel.selectEntityPreview(it) },
                            onLoadEntityGeometryAndTexture = { gFile, gId, tFile, aId ->
                                viewModel.loadEntityGeometryAndTexture(gFile, gId, tFile, aId)
                            },
                            onOpenFile = { path, line -> viewModel.openFileInCode(path, line) },
                            onFixMissingLink = { viewModel.fixMissingEntityLink(it) },
                            sharedVars = viewModel.sharedMolangVars,
                            renderer = renderer,
                            bakedMesh = state.bakedMesh,
                            steveRefEnabled = state.showSteveRef,
                            onToggleSteveRef = { viewModel.toggleSteveRef() },
                            engine = viewModel.entityPreviewEngine
                        )
                    }
                    ModelsSubMode.MOLANG -> {
                        MolangPlaygroundPanel(
                            project = state.activeProject,
                            workspaceManager = viewModel.workspaceManager,
                            pendingRequest = state.pendingMolangRequest,
                            onConsumeRequest = { viewModel.consumePendingMolangRequest() },
                            sharedVars = viewModel.sharedMolangVars,
                            onOpenInEditor = { path, line -> viewModel.openFileInCode(path, line) },
                            onAskAiMolang = { prompt -> viewModel.askAiAboutMolang(prompt) }
                        )
                    }
                    ModelsSubMode.GRAPH -> {
                        DependencyGraphPanel(
                            project = state.activeProject,
                            graph = state.dependencyGraph,
                            engine = viewModel.dependencyGraphEngine,
                            exportsDir = viewModel.workspaceManager.exportsDir,
                            onOpenFile = { path, line -> viewModel.openFileInCode(path, line) },
                            onPreviewModel = { path -> viewModel.openPreviewModelFromGraph(path) }
                        )
                    }
                    ModelsSubMode.VIEWER -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.background),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            // 1 Searchable Model Picker + Geometry Variant Picker + Locators Pill
                            if (!state.isFullscreenViewport) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    OutlinedButton(
                                        onClick = { showModelPicker = true },
                                        modifier = Modifier.weight(1f).testTag("open_model_picker_btn")
                                    ) {
                                        Icon(Icons.Default.ViewInAr, null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.size(6.dp))
                                        val labelName = state.selectedModelPath?.substringAfterLast('/') ?: "Select Model"
                                        val primCount = state.bakedMesh?.primitiveCount ?: (state.totalCubesInSource + state.totalPolysInSource)
                                        Text(
                                            text = "$labelName ($primCount)",
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Icon(Icons.Default.KeyboardArrowDown, null, modifier = Modifier.size(16.dp))
                                    }

                                    if (state.availableGeometries.size > 1) {
                                        Box {
                                            OutlinedButton(onClick = { showGeoVariantMenu = true }) {
                                                Text(
                                                    state.selectedGeometryId?.substringAfter("geometry.") ?: "Variant",
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Icon(Icons.Default.KeyboardArrowDown, null, modifier = Modifier.size(16.dp))
                                            }
                                            DropdownMenu(
                                                expanded = showGeoVariantMenu,
                                                onDismissRequest = { showGeoVariantMenu = false }
                                            ) {
                                                state.availableGeometries.forEach { gId ->
                                                    DropdownMenuItem(
                                                        text = { Text(gId.substringAfter("geometry.")) },
                                                        onClick = {
                                                            viewModel.selectGeometryVariant(gId)
                                                            showGeoVariantMenu = false
                                                        }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                // Errors & Dismissible Locators Pill
                                state.parseError?.let { err ->
                                    Card(
                                        modifier = Modifier.fillMaxWidth(),
                                        colors = CardDefaults.cardColors(containerColor = StudioError.copy(alpha = 0.14f))
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(10.dp).fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text("Model Issue (Line ${state.parseErrorLine})", color = StudioError, fontWeight = FontWeight.Bold)
                                                Text(err, style = MaterialTheme.typography.bodySmall)
                                            }
                                            TextButton(onClick = { viewModel.setDiagnosticsSheetVisible(true) }) {
                                                Text("Diagnostics")
                                            }
                                        }
                                    }
                                }

                                state.glError?.let { glErr ->
                                    Surface(
                                        color = StudioError.copy(alpha = 0.14f),
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(glErr, color = StudioError, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                            TextButton(onClick = { viewModel.setGlError(null) }) { Text("Dismiss") }
                                        }
                                    }
                                }

                                if (state.locatorsCount > 0 && !state.dismissedLocatorPill) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.secondaryContainer,
                                        shape = RoundedCornerShape(20.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .clickable { viewModel.toggleShowLocators() },
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Icon(Icons.Default.Place, null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                                                Text(
                                                    text = "${state.locatorsCount} bone locator(s) • 3D markers ${if (state.showLocators) "ON" else "OFF"} (tap)",
                                                    style = MaterialTheme.typography.labelSmall
                                                )
                                            }
                                            IconButton(onClick = { viewModel.dismissLocatorPill() }, modifier = Modifier.size(28.dp)) {
                                                Icon(Icons.Default.Close, "Dismiss locator pill", modifier = Modifier.size(14.dp))
                                            }
                                        }
                                    }
                                }
                            }

                            // Adaptive layout: side-by-side in wide/landscape, stacked in portrait
                            BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                val isWideLandscape = maxWidth >= 680.dp && !state.isFullscreenViewport
                                val viewportModifier = if (state.isFullscreenViewport) {
                                    Modifier.fillMaxSize()
                                } else {
                                    Modifier.fillMaxWidth().height(260.dp)
                                }

                                if (isWideLandscape) {
                                    Row(modifier = Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        ViewportBox(
                                            modifier = Modifier.weight(1.25f).fillMaxHeight(),
                                            state = state,
                                            renderer = renderer,
                                            glViewRef = glViewRef,
                                            onSetGlView = { glViewRef = it },
                                            inertiaJob = inertiaJob,
                                            onSetInertiaJob = { inertiaJob = it },
                                            showMoreToolsMenu = showMoreToolsMenu,
                                            onSetMoreToolsMenu = { showMoreToolsMenu = it },
                                            viewModel = viewModel
                                        )
                                        Column(
                                            modifier = Modifier.weight(1f).fillMaxHeight(),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            ControlsAndInspectorColumn(
                                                modifier = Modifier.weight(1f),
                                                state = state,
                                                viewModel = viewModel,
                                                showDisplayMenu = showDisplayMenu,
                                                onSetDisplayMenu = { showDisplayMenu = it },
                                                onOpenTexturePicker = { showTexturePicker = true },
                                                onOpenAnimPicker = { showAnimPicker = true },
                                                boneTreeExpanded = boneTreeExpanded,
                                                onToggleBoneTree = { boneTreeExpanded = !boneTreeExpanded }
                                            )
                                        }
                                    }
                                } else {
                                    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        ViewportBox(
                                            modifier = viewportModifier,
                                            state = state,
                                            renderer = renderer,
                                            glViewRef = glViewRef,
                                            onSetGlView = { glViewRef = it },
                                            inertiaJob = inertiaJob,
                                            onSetInertiaJob = { inertiaJob = it },
                                            showMoreToolsMenu = showMoreToolsMenu,
                                            onSetMoreToolsMenu = { showMoreToolsMenu = it },
                                            viewModel = viewModel
                                        )
                                        if (!state.isFullscreenViewport) {
                                            ControlsAndInspectorColumn(
                                                modifier = Modifier.weight(1f),
                                                state = state,
                                                viewModel = viewModel,
                                                showDisplayMenu = showDisplayMenu,
                                                onSetDisplayMenu = { showDisplayMenu = it },
                                                onOpenTexturePicker = { showTexturePicker = true },
                                                onOpenAnimPicker = { showAnimPicker = true },
                                                boneTreeExpanded = boneTreeExpanded,
                                                onToggleBoneTree = { boneTreeExpanded = !boneTreeExpanded }
                                            )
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

    if (showModelPicker) {
        ModelPickerDialog(
            modelFiles = state.modelFiles,
            summaries = state.modelSummaries,
            selectedModelPath = state.selectedModelPath,
            onSelectModel = { viewModel.loadModelFile(it) },
            onDismiss = { showModelPicker = false }
        )
    }

    if (showAnimPicker) {
        AnimationPickerDialog(
            catalog = state.scopedAnimationCatalog,
            activeScopedAnimation = state.activeScopedAnimation,
            onSelectScopedAnimation = { viewModel.selectScopedAnimation(it) },
            onOpenBpAnimationInEditor = { path -> viewModel.openFileInCode(path, 1) },
            onDismiss = { showAnimPicker = false }
        )
    }

    if (showTexturePicker) {
        TexturePickerDialog(
            recommendedTextures = state.recommendedTextures,
            allTextureFiles = state.textureFiles,
            selectedTexturePath = state.selectedTexturePath,
            provenanceDetail = state.textureProvenanceDetail,
            onPickFromGallery = {
                photoPickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
            onSelectTexture = { viewModel.selectTexture(it) },
            onClearTexture = { viewModel.clearSelectedTexture() },
            onDismiss = { showTexturePicker = false }
        )
    }

    if (state.showDiagnosticsSheet) {
        ModelDiagnosticsDialog(
            state = state,
            onEditModelCode = { viewModel.openCurrentModelInCode() },
            onDismiss = { viewModel.setDiagnosticsSheetVisible(false) }
        )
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

@Composable
private fun ViewportBox(
    modifier: Modifier,
    state: ModelsUiState,
    renderer: BedrockModelGlRenderer,
    glViewRef: GLSurfaceView?,
    onSetGlView: (GLSurfaceView) -> Unit,
    inertiaJob: Job?,
    onSetInertiaJob: (Job?) -> Unit,
    showMoreToolsMenu: Boolean,
    onSetMoreToolsMenu: (Boolean) -> Unit,
    viewModel: ModelsViewModel
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    Box(
        modifier = modifier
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
                            renderer.distance = (renderer.distance / zoom.coerceIn(0.6f, 1.5f))
                                .coerceIn(renderer.minZoomDistance, renderer.maxZoomDistance)
                            val yawRad = Math.toRadians(renderer.yawDeg.toDouble())
                            val rightX = cos(yawRad).toFloat()
                            val rightZ = -sin(yawRad).toFloat()
                            val panScale = renderer.panSensitivity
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
                        val picked = renderer.pickBoneAtScreen(downPos.x, downPos.y)
                        if (picked != null) viewModel.selectBone(picked)
                    } else if (abs(lastVelX) > 0.25f || abs(lastVelY) > 0.25f) {
                        renderer.velYaw = lastVelX.coerceIn(-8f, 8f)
                        renderer.velPitch = lastVelY.coerceIn(-8f, 8f)
                        onSetInertiaJob(
                            scope.launch {
                                while (isActive && renderer.stepCameraInertia()) {
                                    glViewRef?.requestRender()
                                    delay(16)
                                }
                            }
                        )
                    }
                }
            }
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize().testTag("opengl_model_viewport"),
            factory = { ctx ->
                GLSurfaceView(ctx).apply {
                    setEGLContextClientVersion(3)
                    setEGLConfigChooser(8, 8, 8, 8, 16, 0)
                    setRenderer(renderer)
                    renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                    onSetGlView(this)
                }
            },
            update = { onSetGlView(it) }
        )

        if (state.isLoadingModel) {
            Box(
                modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)),
                contentAlignment = Alignment.Center
            ) { CircularProgressIndicator() }
        } else if (state.parseError == null && state.bakedMesh != null && state.bakedMesh.triangleIndexCount == 0) {
            Surface(
                color = Color.Black.copy(alpha = 0.72f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.align(Alignment.Center).padding(16.dp)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("0 triangles baked", color = Color.White, fontWeight = FontWeight.Bold)
                    Text(
                        state.diagnosticsNote.ifBlank { "No renderable cubes or poly_mesh faces found." },
                        color = Color(0xFFD9F9EE),
                        style = MaterialTheme.typography.bodySmall
                    )
                    Button(onClick = { viewModel.setDiagnosticsSheetVisible(true) }) {
                        Text("Model Diagnostics")
                    }
                }
            }
        }

        // Top-End Compact Viewport Toolbar (zero overlap with Bottom-Start Stats HUD)
        Surface(
            color = Color.Black.copy(alpha = 0.45f),
            shape = RoundedCornerShape(22.dp),
            modifier = Modifier.align(Alignment.TopEnd).padding(6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { viewModel.triggerResetCamera() }, modifier = Modifier.size(38.dp)) {
                    Icon(Icons.Default.CenterFocusStrong, "Frame model", tint = Color.White, modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = { viewModel.toggleWireframeOverlay() }, modifier = Modifier.size(38.dp)) {
                    Icon(
                        Icons.Default.ViewInAr, "Wireframe overlay",
                        tint = if (state.wireframeOverlay) MaterialTheme.colorScheme.primary else Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(onClick = { viewModel.setDiagnosticsSheetVisible(true) }, modifier = Modifier.size(38.dp)) {
                    Icon(Icons.Default.BugReport, "Model Diagnostics", tint = Color.White, modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = { viewModel.toggleFullscreenViewport() }, modifier = Modifier.size(38.dp)) {
                    Icon(
                        if (state.isFullscreenViewport) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                        "Toggle fullscreen",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Box {
                    IconButton(onClick = { onSetMoreToolsMenu(true) }, modifier = Modifier.size(38.dp)) {
                        Icon(Icons.Default.MoreVert, "More viewer tools", tint = Color.White, modifier = Modifier.size(18.dp))
                    }
                    DropdownMenu(expanded = showMoreToolsMenu, onDismissRequest = { onSetMoreToolsMenu(false) }) {
                        DropdownMenuItem(
                            text = { Text("Double-Sided") },
                            trailingIcon = { Checkbox(checked = state.doubleSided, onCheckedChange = null) },
                            onClick = { viewModel.toggleDoubleSided() }
                        )
                        DropdownMenuItem(
                            text = { Text("Alpha Cutout") },
                            trailingIcon = { Checkbox(checked = state.alphaCutout, onCheckedChange = null) },
                            onClick = { viewModel.toggleAlphaCutout() }
                        )
                        DropdownMenuItem(
                            text = { Text("Grid") },
                            trailingIcon = { Checkbox(checked = state.showGrid, onCheckedChange = null) },
                            onClick = { viewModel.toggleGrid() }
                        )
                        DropdownMenuItem(
                            text = { Text("Steve Scale Ref") },
                            trailingIcon = { Checkbox(checked = state.showSteveRef, onCheckedChange = null) },
                            onClick = { viewModel.toggleSteveRef() }
                        )
                        DropdownMenuItem(
                            text = { Text("3D Bone Locators") },
                            trailingIcon = { Checkbox(checked = state.showLocators, onCheckedChange = null) },
                            onClick = { viewModel.toggleShowLocators() }
                        )
                        DropdownMenuItem(
                            text = { Text("Texture Mipmaps") },
                            trailingIcon = { Checkbox(checked = state.useMipmaps, onCheckedChange = null) },
                            onClick = { viewModel.toggleMipmaps() }
                        )
                        DropdownMenuItem(
                            text = { Text("Stats HUD") },
                            trailingIcon = { Checkbox(checked = state.showStatsHud, onCheckedChange = null) },
                            onClick = { viewModel.toggleStatsHud() }
                        )
                        ViewerBackgroundPreset.entries.forEach { bg ->
                            DropdownMenuItem(
                                text = { Text("BG: ${bg.label}") },
                                leadingIcon = { Icon(Icons.Default.Palette, null, modifier = Modifier.size(16.dp)) },
                                onClick = { viewModel.setBackgroundPreset(bg); onSetMoreToolsMenu(false) }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Screenshot PNG") },
                            leadingIcon = { Icon(Icons.Default.CameraAlt, null, modifier = Modifier.size(16.dp)) },
                            onClick = {
                                onSetMoreToolsMenu(false)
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
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Turntable GIF") },
                            leadingIcon = { Icon(Icons.Default.Gif, null, modifier = Modifier.size(16.dp)) },
                            onClick = {
                                onSetMoreToolsMenu(false)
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
                            }
                        )
                    }
                }
            }
        }

        // Bottom-Start Stats HUD (strictly separated from Top-End toolbar -> zero overlap)
        if (state.showStatsHud && state.bakedMesh != null) {
            val st = state.stats
            Surface(
                color = Color.Black.copy(alpha = 0.62f),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp)
            ) {
                val texLabel = if (st.textureWidth > 0) "${st.textureWidth}x${st.textureHeight}" else "NoTex"
                val primSummary = if (st.polyCount > 0) "${st.cubeCount}c/${st.polyCount}p" else "${st.cubeCount}c"
                Text(
                    text = "${st.fps}fps • $primSummary • ${st.triangleCount}tri • $texLabel • ${st.parseBakeMs}ms",
                    color = Color(0xFFD9F9EE),
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun ControlsAndInspectorColumn(
    modifier: Modifier,
    state: ModelsUiState,
    viewModel: ModelsViewModel,
    showDisplayMenu: Boolean,
    onSetDisplayMenu: (Boolean) -> Unit,
    onOpenTexturePicker: () -> Unit,
    onOpenAnimPicker: () -> Unit,
    boneTreeExpanded: Boolean,
    onToggleBoneTree: () -> Unit
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // Consolidated 1-row Display Mode + Texture Provenance + Add Bone/Cube
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box {
                OutlinedButton(onClick = { onSetDisplayMenu(true) }) {
                    Text(state.displayMode.label)
                    Icon(Icons.Default.KeyboardArrowDown, null, modifier = Modifier.size(16.dp))
                }
                DropdownMenu(expanded = showDisplayMenu, onDismissRequest = { onSetDisplayMenu(false) }) {
                    ViewerDisplayMode.entries.forEach { mode ->
                        DropdownMenuItem(
                            text = { Text(mode.label) },
                            onClick = { viewModel.setDisplayMode(mode); onSetDisplayMenu(false) }
                        )
                    }
                }
            }

            FilterChip(
                selected = state.textureProvenance != TextureProvenance.NONE,
                onClick = onOpenTexturePicker,
                leadingIcon = { Icon(Icons.Default.ImageSearch, null, modifier = Modifier.size(16.dp)) },
                label = {
                    Text(
                        text = state.textureProvenanceDetail,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            )

            OutlinedButton(onClick = { viewModel.addBoneToGeometry("") }) {
                Icon(Icons.Default.Add, null, modifier = Modifier.size(15.dp))
                Text("Bone")
            }
            OutlinedButton(onClick = { viewModel.addCubeToSelectedBone() }) {
                Icon(Icons.Default.Add, null, modifier = Modifier.size(15.dp))
                Text("Cube")
            }
        }

        // Scoped Animation Picker + Playback Bar + Controller States (isolated recomposition)
        val catalog = state.scopedAnimationCatalog
        val hasAnyCatalogAnims = catalog != null && (
            catalog.playableAnimations.isNotEmpty() ||
                catalog.extraRpBoneMatches.isNotEmpty() ||
                catalog.bpServerSideAnimations.isNotEmpty()
            )
        if (hasAnyCatalogAnims || state.animations.isNotEmpty()) {
            val anim = state.activeScopedAnimation?.animation
                ?: if (state.activeAnimationIndex >= 0) state.animations.getOrNull(state.activeAnimationIndex) else null
            val playableCount = catalog?.playableAnimations?.size ?: state.animations.size

            ScopedAnimationPlaybackBar(
                activeAnimation = anim,
                playableCount = playableCount,
                isPlaying = state.isPlaying,
                animSpeed = state.animSpeed,
                animLoop = state.animLoop,
                animTimeFlow = viewModel.animTimeFlow,
                onOpenAnimPicker = onOpenAnimPicker,
                onTogglePlay = { viewModel.togglePlayAnimation() },
                onSeekTime = { viewModel.setAnimTime(it) },
                onCycleSpeed = {
                    val next = if (state.animSpeed >= 2f) 0.5f else state.animSpeed + 0.5f
                    viewModel.setAnimSpeed(next)
                },
                onToggleLoop = { viewModel.toggleAnimLoop() }
            )

            // Animation controller state chips (entity-linked controllers)
            if (catalog != null && catalog.linkedControllers.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    catalog.linkedControllers.forEach { group ->
                        val activeSt = state.activeControllerStates[group.controller.id] ?: group.controller.initialState
                        val ctrlShort = group.controller.id.substringAfterLast('.')
                        Text("$ctrlShort:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        group.controller.states.keys.forEach { stName ->
                            FilterChip(
                                selected = activeSt == stName,
                                onClick = { viewModel.selectControllerState(group.controller.id, stName) },
                                label = { Text(stName, maxLines = 1) }
                            )
                        }
                    }
                }
            }

            // Bone mismatch or animation parse warnings pill
            val activeScoped = state.activeScopedAnimation
            val warnSummary = when {
                activeScoped != null && activeScoped.animation.warnings.isNotEmpty() -> activeScoped.animation.warnings.first()
                activeScoped != null && activeScoped.unmatchedAnimBones.isNotEmpty() ->
                    "Anim targets ${activeScoped.unmatchedAnimBones.size} bone(s) missing from this geometry"
                else -> null
            }
            if (warnSummary != null) {
                Surface(
                    color = StudioWarning.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { viewModel.setDiagnosticsSheetVisible(true) }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Default.Warning, null, tint = StudioWarning, modifier = Modifier.size(14.dp))
                        Text(
                            warnSummary,
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioWarning,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        // Collapsible Bone Tree + Transform Inspector
        val mesh = state.bakedMesh
        val geo = state.geometry
        if (mesh != null) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleBoneTree)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Bones (${mesh.boneCount}) • ${mesh.cubeCount}c • ${mesh.polyCount}p • UV ${mesh.textureWidth}×${mesh.textureHeight}",
                        style = MaterialTheme.typography.titleSmall
                    )
                    Icon(
                        if (boneTreeExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (boneTreeExpanded) "Collapse bones" else "Expand bones"
                    )
                }
            }

            if (boneTreeExpanded) {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    itemsIndexed(mesh.bones) { bIdx, boneMeta ->
                        val isSel = bIdx == state.selectedBoneIndex
                        val isHidden = boneMeta.neverRender ||
                            state.hiddenBoneIndices.contains(bIdx) ||
                            (state.soloBoneIndex != null && state.soloBoneIndex != bIdx)
                        val isSolo = state.soloBoneIndex == bIdx

                        Card(
                            modifier = Modifier.fillMaxWidth().clickable { viewModel.selectBone(bIdx) }
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "${boneMeta.name} (${boneMeta.cubeCount}c / ${boneMeta.polyCount}p)",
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
                                    }) { Text("Write Changes to JSON") }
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
private fun ScopedAnimationPlaybackBar(
    activeAnimation: ModelAnimation?,
    playableCount: Int,
    isPlaying: Boolean,
    animSpeed: Float,
    animLoop: Boolean,
    animTimeFlow: StateFlow<Float>,
    onOpenAnimPicker: () -> Unit,
    onTogglePlay: () -> Unit,
    onSeekTime: (Float) -> Unit,
    onCycleSpeed: () -> Unit,
    onToggleLoop: () -> Unit
) {
    val animTimeSec by animTimeFlow.collectAsStateWithLifecycle()
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        OutlinedButton(onClick = onOpenAnimPicker) {
            Text(
                text = activeAnimation?.name?.substringAfterLast('.') ?: "Bind Pose ($playableCount)",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Icon(Icons.Default.KeyboardArrowDown, null, modifier = Modifier.size(16.dp))
        }
        IconButton(
            onClick = onTogglePlay,
            enabled = playableCount > 0 || activeAnimation != null
        ) {
            Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, "Play/Pause animation")
        }
        Slider(
            value = animTimeSec.coerceIn(0f, activeAnimation?.lengthSeconds?.coerceAtLeast(0.5f) ?: 2f),
            onValueChange = onSeekTime,
            valueRange = 0f..(activeAnimation?.lengthSeconds?.coerceAtLeast(0.5f) ?: 2f),
            enabled = activeAnimation != null,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = "${String.format("%.1f", animSpeed)}x",
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.clickable(onClick = onCycleSpeed)
        )
        IconButton(onClick = onToggleLoop) {
            Icon(
                Icons.Default.Repeat,
                "Toggle loop",
                tint = if (animLoop) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
