package com.example.ui.models

import android.opengl.GLSurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Warning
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
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.core.model.AddonProject
import com.example.feature.viewer.BedrockModelGlRenderer
import com.example.feature.viewer.EntityMissingLink
import com.example.feature.viewer.EntityPreviewCatalog
import com.example.feature.viewer.MolangContext
import com.example.ui.theme.StudioError
import com.example.ui.theme.StudioSuccess
import com.example.ui.theme.StudioWarning

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EntityPreviewPanel(
    project: AddonProject?,
    catalog: EntityPreviewCatalog,
    selectedEntityId: String?,
    onSelectEntity: (String) -> Unit,
    onLoadEntityGeometryAndTexture: (geoFile: String?, geoId: String?, texFile: String?, animId: String?) -> Unit,
    onOpenFile: (String, Int) -> Unit,
    onFixMissingLink: (EntityMissingLink) -> Unit,
    sharedVars: MutableMap<String, Float>,
    renderer: BedrockModelGlRenderer,
    bakedMesh: com.example.feature.viewer.BakedModelMesh?,
    steveRefEnabled: Boolean,
    onToggleSteveRef: () -> Unit,
    engine: com.example.feature.viewer.EntityPreviewEngine
) {
    if (project == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Create or open a project to preview entities & attachables.")
        }
        return
    }

    var filterAttachables by remember { mutableStateOf(false) }
    var showEntityMenu by remember { mutableStateOf(false) }
    var showCollisionInfo by remember { mutableStateOf(true) }
    var isPlaying by remember { mutableStateOf(false) }
    var animTime by remember { mutableFloatStateOf(0f) }

    val filteredList = remember(catalog.entities, filterAttachables) {
        catalog.entities.filter { it.isAttachable == filterAttachables }
    }
    val activeSpec = remember(filteredList, selectedEntityId) {
        filteredList.firstOrNull { it.identifier == selectedEntityId }
            ?: filteredList.firstOrNull()
            ?: catalog.entities.firstOrNull()
    }

    val controllerStates = remember(activeSpec?.identifier) { mutableStateMapOf<String, String>() }
    val localVars = remember(activeSpec?.identifier) { mutableStateMapOf<String, Float>() }

    LaunchedEffect(activeSpec?.identifier) {
        activeSpec?.animControllerAliases?.values?.forEach { acId ->
            catalog.animControllers[acId]?.initialState?.let { controllerStates.putIfAbsent(acId, it) }
        }
        activeSpec?.referencedVariables?.forEach { v ->
            val initial = sharedVars[v] ?: if (v.contains("speed")) 1f else 0f
            localVars.putIfAbsent(v, initial)
        }
    }

    val molangCtx = remember(localVars.toMap(), animTime) {
        val ctx = MolangContext(animTime = animTime, lifeTime = animTime)
        localVars.forEach { (k, v) ->
            when (k.lowercase()) {
                "query.ground_speed", "q.ground_speed" -> ctx.groundSpeed = v
                "query.is_moving", "q.is_moving" -> ctx.isMoving = v
                "query.modified_move_speed", "q.modified_move_speed" -> ctx.modifiedMoveSpeed = v
                else -> {
                    ctx.variables[k] = v
                    ctx.variables[k.removePrefix("variable.").removePrefix("v.")] = v
                }
            }
            sharedVars[k] = v
        }
        ctx
    }

    val resolvedFrame = remember(activeSpec, catalog, molangCtx, controllerStates.toMap(), bakedMesh) {
        activeSpec?.let { spec ->
            engine.evaluateEntityFrame(spec, catalog, molangCtx, controllerStates, bakedMesh)
        }
    }

    // Apply resolved geometry, texture, material flags, visibility, and active animation to GL viewport
    LaunchedEffect(
        resolvedFrame?.activeGeometryFile,
        resolvedFrame?.activeGeometryId,
        resolvedFrame?.activeTextureFile,
        resolvedFrame?.activeAnimationIds?.firstOrNull()
    ) {
        resolvedFrame?.let { frame ->
            onLoadEntityGeometryAndTexture(
                frame.activeGeometryFile,
                frame.activeGeometryId,
                frame.activeTextureFile,
                frame.activeAnimationIds.firstOrNull()
            )
        }
    }

    LaunchedEffect(resolvedFrame, bakedMesh, animTime) {
        val frame = resolvedFrame ?: return@LaunchedEffect
        renderer.doubleSided = frame.doubleSided
        renderer.alphaCutout = frame.alphaCutout
        renderer.animationTimeSec = animTime
        val firstAnim = frame.activeAnimationIds.firstOrNull()?.let { catalog.animationsById[it]?.second }
        renderer.activeAnimation = firstAnim
        if (bakedMesh != null && frame.hiddenBonePatterns.isNotEmpty()) {
            renderer.hiddenBoneMask = BooleanArray(bakedMesh.bones.size) { idx ->
                engine.matchesPartPattern(bakedMesh.bones[idx].name, frame.hiddenBonePatterns)
            }
        } else if (bakedMesh != null) {
            renderer.hiddenBoneMask = null
        }
    }

    LaunchedEffect(isPlaying) {
        if (!isPlaying) return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(32)
            animTime = (animTime + 0.032f) % 4f
        }
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Entity vs Attachables Switcher + Selector
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilterChip(
                selected = !filterAttachables,
                onClick = { filterAttachables = false },
                label = { Text("Entities (${catalog.entities.count { !it.isAttachable }})") }
            )
            FilterChip(
                selected = filterAttachables,
                onClick = { filterAttachables = true },
                label = { Text("Attachables (${catalog.entities.count { it.isAttachable }})") }
            )
            Box(modifier = Modifier.weight(1f)) {
                OutlinedButton(
                    onClick = { showEntityMenu = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        activeSpec?.identifier ?: "No entities found",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(Icons.Default.KeyboardArrowDown, null, modifier = Modifier.size(16.dp))
                }
                DropdownMenu(expanded = showEntityMenu, onDismissRequest = { showEntityMenu = false }) {
                    filteredList.forEach { ent ->
                        DropdownMenuItem(
                            text = { Text(ent.identifier) },
                            onClick = {
                                onSelectEntity(ent.identifier)
                                showEntityMenu = false
                            }
                        )
                    }
                }
            }
        }

        if (activeSpec == null) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("No ${if (filterAttachables) "attachables" else "client entities"} found in Resource Pack.")
            }
            return@Column
        }

        // 3D Live Preview Window with Scale, Collision Box & Steve Ref badges
        var glViewRef by remember { mutableStateOf<GLSurfaceView?>(null) }
        LaunchedEffect(bakedMesh, animTime, steveRefEnabled, resolvedFrame) {
            glViewRef?.requestRender()
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(210.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(14.dp))
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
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

            Surface(
                color = Color.Black.copy(alpha = 0.62f),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
            ) {
                Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                    val scaleTxt = resolvedFrame?.effectiveScale?.let { "${String.format("%.2f", it)}x" } ?: "1.0x"
                    Text(
                        text = "Geo: ${resolvedFrame?.activeGeometryAlias ?: "none"} • Tex: ${resolvedFrame?.activeTextureAlias ?: "none"} • Scale: $scaleTxt",
                        color = Color(0xFFD9F9EE),
                        style = MaterialTheme.typography.labelSmall
                    )
                    if (showCollisionInfo && activeSpec.collisionWidth != null && activeSpec.collisionHeight != null) {
                        Text(
                            text = "BP Hitbox: ${activeSpec.collisionWidth}w × ${activeSpec.collisionHeight}h",
                            color = Color(0xFFFFE082),
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            }

            Row(modifier = Modifier.align(Alignment.TopEnd).padding(4.dp)) {
                IconButton(onClick = { onToggleSteveRef() }) {
                    Icon(
                        Icons.Default.Person,
                        "Steve Reference",
                        tint = if (steveRefEnabled) MaterialTheme.colorScheme.primary else Color.White
                    )
                }
                IconButton(onClick = { renderer.fitCameraToBounds(bakedMesh); glViewRef?.requestRender() }) {
                    Icon(Icons.Default.CenterFocusStrong, "Frame Entity", tint = Color.White)
                }
            }

            Row(
                modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(color = Color.Black.copy(alpha = 0.58f), shape = RoundedCornerShape(18.dp)) {
                    IconButton(onClick = { isPlaying = !isPlaying }, modifier = Modifier.size(36.dp)) {
                        Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, "Play Entity Animation", tint = Color.White)
                    }
                }
            }
        }

        // Scrollable Entity Inspector: Missing Links, Anim Controllers, Variable Sliders, Files & Bone Drivers
        LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (activeSpec.missingLinks.isNotEmpty()) {
                item(key = "missing") {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = StudioWarning.copy(alpha = 0.14f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(Icons.Default.Warning, null, tint = StudioWarning, modifier = Modifier.size(18.dp))
                                Text("Missing Linked Assets (${activeSpec.missingLinks.size})", fontWeight = FontWeight.Bold)
                            }
                            activeSpec.missingLinks.forEach { link ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("${link.kind}: ${link.refId}", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                                        Text(link.suggestedPath, style = MaterialTheme.typography.labelSmall)
                                    }
                                    if (link.stubContent.isNotEmpty()) {
                                        OutlinedButton(onClick = { onFixMissingLink(link) }) {
                                            Icon(Icons.Default.Build, null, modifier = Modifier.size(14.dp))
                                            Spacer(Modifier.size(4.dp))
                                            Text("Fix link")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Linked BP + RP Files & Quick Open
            item(key = "files") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Linked Pack Files", style = MaterialTheme.typography.titleSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(onClick = { onOpenFile(activeSpec.clientEntityFile, 1) }) {
                                Icon(Icons.Default.Code, null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.size(4.dp))
                                Text("Client Entity")
                            }
                            activeSpec.bpEntityFile?.let { bpFile ->
                                OutlinedButton(onClick = { onOpenFile(bpFile, 1) }) {
                                    Icon(Icons.Default.Code, null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.size(4.dp))
                                    Text("BP Entity")
                                }
                            }
                            resolvedFrame?.activeGeometryFile?.let { gf ->
                                OutlinedButton(onClick = { onOpenFile(gf, 1) }) {
                                    Text("Geometry")
                                }
                            }
                            activeSpec.renderControllers.firstOrNull()?.let { rc ->
                                catalog.renderControllers[rc.id]?.filePath?.let { rcFile ->
                                    OutlinedButton(onClick = { onOpenFile(rcFile, 1) }) {
                                        Text("Render Controller")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Animation Controllers State Machine
            if (activeSpec.animControllerAliases.isNotEmpty()) {
                item(key = "controllers") {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Animation Controllers State Machine", style = MaterialTheme.typography.titleSmall)
                            activeSpec.animControllerAliases.forEach { (key, acId) ->
                                val ac = catalog.animControllers[acId]
                                Text("$key -> $acId", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                if (ac != null) {
                                    val curState = controllerStates[acId] ?: ac.initialState
                                    Row(
                                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        ac.states.keys.forEach { stName ->
                                            FilterChip(
                                                selected = curState == stName,
                                                onClick = { controllerStates[acId] = stName },
                                                label = { Text(stName) }
                                            )
                                        }
                                    }
                                    ac.states[curState]?.let { st ->
                                        if (st.animations.isNotEmpty()) {
                                            Text(
                                                "Playing: ${st.animations.joinToString { it.first }}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = StudioSuccess
                                            )
                                        }
                                        if (st.transitions.isNotEmpty()) {
                                            Text(
                                                "Transitions: ${st.transitions.joinToString { "${it.first} (${it.second})" }}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Interactive Molang Variables / Queries Sliders
            if (activeSpec.referencedVariables.isNotEmpty()) {
                item(key = "vars") {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Live Render & Controller Inputs", style = MaterialTheme.typography.titleSmall)
                            activeSpec.referencedVariables.forEach { varName ->
                                val cur = localVars[varName] ?: 0f
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(varName, style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(0.9f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Slider(
                                        value = cur,
                                        onValueChange = { localVars[varName] = it },
                                        valueRange = 0f..4f,
                                        modifier = Modifier.weight(1.1f)
                                    )
                                    Text(String.format("%.2f", cur), style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }

            // Driven Bones Badge List
            val drivers = resolvedFrame?.boneDrivenBy.orEmpty()
            if (drivers.isNotEmpty()) {
                item(key = "drivers") {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Animated Bone Drivers (${drivers.size})", style = MaterialTheme.typography.titleSmall)
                            drivers.entries.take(24).forEach { (boneName, animName) ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(boneName, style = MaterialTheme.typography.bodySmall)
                                    Text(animName, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
