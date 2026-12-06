package com.example.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Source
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Source
import androidx.compose.material.icons.outlined.ViewInAr
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.core.diagnostics.StudioDiagnostics
import com.example.core.model.ValidationTargetMode
import com.example.core.security.CrashHandler
import com.example.ui.ai.AiScreen
import com.example.ui.editor.EditorScreen
import com.example.ui.git.GitScreen
import com.example.ui.models.ModelsScreen
import com.example.ui.projects.ProjectsScreen
import com.example.ui.projects.ProjectsViewModel
import com.example.ui.settings.SettingsScreen
import com.example.ui.settings.SettingsViewModel
import com.example.ui.theme.JetBrainsMonoFontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Serializable object ProjectsRoute
@Serializable object EditorRoute
@Serializable object ModelsRoute
@Serializable object AiRoute
@Serializable object GitRoute
@Serializable object SettingsRoute

private data class NavTab(
    val routeKey: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val routeObj: Any
)

private val studioTabs = listOf(
    NavTab("projects", "Projects", Icons.Filled.Folder, Icons.Outlined.Folder, ProjectsRoute),
    NavTab("editor", "Editor", Icons.Filled.Code, Icons.Outlined.Code, EditorRoute),
    NavTab("models", "Models", Icons.Filled.ViewInAr, Icons.Outlined.ViewInAr, ModelsRoute),
    NavTab("ai", "AI", Icons.Filled.AutoAwesome, Icons.Outlined.AutoAwesome, AiRoute),
    NavTab("git", "Git", Icons.Filled.Source, Icons.Outlined.Source, GitRoute),
    NavTab("settings", "Settings", Icons.Filled.Settings, Icons.Outlined.Settings, SettingsRoute)
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BedrockStudioRoot(
    sharedState: StudioSharedState,
    projectsViewModel: ProjectsViewModel = hiltViewModel(),
    settingsViewModel: SettingsViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val currentRoute by sharedState.selectedTabRoute.collectAsStateWithLifecycle()
    val settings by settingsViewModel.settingsFlow.collectAsStateWithLifecycle()
    val keybindings by settingsViewModel.keybindingsFlow.collectAsStateWithLifecycle()
    val projectsState by projectsViewModel.uiState.collectAsStateWithLifecycle()
    val haptics = LocalHapticFeedback.current
    var showCommandPalette by remember { mutableStateOf(false) }
    var showTargetSwitcher by remember { mutableStateOf(false) }
    var crashReport by remember { mutableStateOf(CrashHandler.readLastCrashReport(context)) }
    var onboardingStep by remember { mutableIntStateOf(0) }

    SideEffect {
        StudioDiagnostics.currentScreen = currentRoute
        StudioDiagnostics.recordRecomposition(currentRoute)
    }

    DisposableEffect(Unit) {
        StudioDiagnostics.registerUiResetHandler("root_overlays") {
            showCommandPalette = false
            showTargetSwitcher = false
            crashReport = null
        }
        onDispose { }
    }

    LaunchedEffect(currentRoute) {
        StudioDiagnostics.currentScreen = currentRoute
        val dest = studioTabs.firstOrNull { it.routeKey == currentRoute }?.routeObj ?: return@LaunchedEffect
        navController.navigate(dest) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(currentRoute) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val down = event.changes.firstOrNull { it.pressed && !it.previousPressed }
                        if (down != null) {
                            val latency = (android.os.SystemClock.uptimeMillis() - down.uptimeMillis).coerceAtLeast(0L)
                            StudioDiagnostics.recordTouch(currentRoute, "pointer_down", latency)
                        }
                    }
                }
            }
    ) {
        val useRail = maxWidth >= 680.dp
        val isTabletWide = maxWidth >= 960.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text("Bedrock Studio", style = MaterialTheme.typography.titleLarge)
                            projectsState.activeProject?.let { proj ->
                                val mode = proj.validationModeOverride ?: settings.validationMode
                                val badge = when (mode) {
                                    ValidationTargetMode.AUTO -> {
                                        val det = proj.detectedVersionLabel ?: proj.targetMcVersion.displayName
                                        "Auto ($det)"
                                    }
                                    ValidationTargetMode.LATEST -> "Latest (${settingsViewModel.getLatestValidationVersion()})"
                                    ValidationTargetMode.PINNED -> {
                                        val pin = proj.pinnedVersionOverride ?: settings.pinnedValidationVersion
                                        "Pinned $pin"
                                    }
                                }
                                Text(
                                    text = "${proj.name} • $badge",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .clickable { showTargetSwitcher = true }
                                        .padding(vertical = 2.dp)
                                        .testTag("top_bar_target_subtitle")
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = { showCommandPalette = true },
                            modifier = Modifier.testTag("command_palette_btn")
                        ) {
                            Icon(Icons.Default.Search, contentDescription = "Open command palette")
                        }
                    }
                )
            },
            bottomBar = {
                if (!useRail) {
                    NavigationBar {
                        studioTabs.forEach { tab ->
                            val selected = currentRoute == tab.routeKey
                            NavigationBarItem(
                                selected = selected,
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    sharedState.navigateToTab(tab.routeKey)
                                },
                                icon = {
                                    Icon(
                                        if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.label
                                    )
                                },
                                label = { Text(tab.label, maxLines = 1) },
                                modifier = Modifier.testTag("nav_${tab.routeKey}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                if (useRail) {
                    NavigationRail(modifier = Modifier.fillMaxHeight()) {
                        studioTabs.forEach { tab ->
                            val selected = currentRoute == tab.routeKey
                            NavigationRailItem(
                                selected = selected,
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    sharedState.navigateToTab(tab.routeKey)
                                },
                                icon = {
                                    Icon(
                                        if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.label
                                    )
                                },
                                label = { Text(tab.label) },
                                modifier = Modifier.testTag("rail_${tab.routeKey}")
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    NavHost(navController = navController, startDestination = ProjectsRoute) {
                        composable<ProjectsRoute> {
                            ProjectsScreen(
                                onOpenInEditor = { projId, path, line ->
                                    sharedState.openFileInEditor(projId, path, line)
                                },
                                onAskAiFix = { projId, prompt ->
                                    sharedState.triggerAiFix(projId, prompt)
                                },
                                viewModel = projectsViewModel
                            )
                        }
                        composable<EditorRoute> {
                            if (isTabletWide && projectsState.activeProject != null) {
                                Row(modifier = Modifier.fillMaxSize()) {
                                    Surface(tonalElevation = 1.dp, modifier = Modifier.weight(0.34f).fillMaxHeight()) {
                                        ProjectsScreen(
                                            onOpenInEditor = { projId, path, line -> sharedState.openFileInEditor(projId, path, line) },
                                            onAskAiFix = { projId, prompt -> sharedState.triggerAiFix(projId, prompt) },
                                            viewModel = projectsViewModel
                                        )
                                    }
                                    Spacer(Modifier.width(1.dp).fillMaxHeight())
                                    Box(modifier = Modifier.weight(0.66f).fillMaxHeight()) { EditorScreen() }
                                }
                            } else {
                                EditorScreen()
                            }
                        }
                        composable<ModelsRoute> { ModelsScreen() }
                        composable<AiRoute> { AiScreen() }
                        composable<GitRoute> { GitScreen() }
                        composable<SettingsRoute> { SettingsScreen(viewModel = settingsViewModel) }
                    }
                }
            }
        }
    }

    if (showTargetSwitcher && projectsState.activeProject != null) {
        val proj = projectsState.activeProject!!
        val knownVersions = remember { settingsViewModel.getKnownValidationVersions() }
        val activeMode = proj.validationModeOverride ?: settings.validationMode
        val activePinned = proj.pinnedVersionOverride ?: settings.pinnedValidationVersion

        AlertDialog(
            onDismissRequest = { showTargetSwitcher = false },
            title = { Text("Validation Target Version") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        "Project: ${proj.name}",
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        "Auto mode detects '${proj.detectedVersionLabel ?: proj.targetMcVersion.displayName}' from manifests and add-on files.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ValidationTargetMode.entries.forEach { mode ->
                            FilterChip(
                                selected = activeMode == mode,
                                onClick = {
                                    settingsViewModel.setProjectValidationOverride(
                                        proj.id,
                                        mode,
                                        if (mode == ValidationTargetMode.PINNED) activePinned else null
                                    )
                                },
                                label = { Text(mode.label) }
                            )
                        }
                    }
                    if (activeMode == ValidationTargetMode.PINNED) {
                        HorizontalDivider()
                        Text("Pin Version for ${proj.name}", style = MaterialTheme.typography.labelMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            knownVersions.forEach { v ->
                                FilterChip(
                                    selected = activePinned == v,
                                    onClick = {
                                        settingsViewModel.setProjectValidationOverride(proj.id, ValidationTargetMode.PINNED, v)
                                    },
                                    label = { Text(v) }
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    showTargetSwitcher = false
                    projectsViewModel.runValidation()
                }) { Text("Apply & Validate") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        showTargetSwitcher = false
                        sharedState.navigateToTab("settings")
                    }) { Text("Validation Settings") }
                    TextButton(onClick = { showTargetSwitcher = false }) { Text("Close") }
                }
            }
        )
    }

    if (showCommandPalette) {
        var cmdQuery by remember { mutableStateOf("") }
        val activeProj = projectsState.activeProject
        val tabCommands = studioTabs.map { tab ->
            Triple("Go to ${tab.label}", "Tab") { sharedState.navigateToTab(tab.routeKey) }
        }
        val studioFeatureCommands = listOfNotNull(
            Triple("Models: 3D Viewer", "Models") { sharedState.openModelsSubMode("VIEWER") },
            Triple("Models: Entity Preview", "Models") { sharedState.openModelsSubMode("ENTITY") },
            Triple("Models: Molang Playground", "Models") { sharedState.openModelsSubMode("MOLANG") },
            Triple("Models: Dependency Graph", "Models") { sharedState.openModelsSubMode("GRAPH") },
            activeProj?.let { proj ->
                Triple("Projects: Project Overview (${proj.name})", "Project") {
                    sharedState.openProjectOverview(proj.id)
                }
            }
        )
        val aiCommands = listOf(
            Triple("AI: Explain Active File", keybindings["ai_assist"] ?: "Ctrl+K") {
                sharedState.triggerEditorAiAction("Explain", "Explain this file concisely.")
            },
            Triple("AI: Fix Errors in Active File", "AI") {
                sharedState.triggerEditorAiAction("Fix", "Fix all syntax and Bedrock schema errors in this file.")
            },
            Triple("AI: Refactor & Clean Up", "AI") {
                sharedState.triggerEditorAiAction("Refactor", "Refactor this file for clarity and valid Bedrock best practices.")
            },
            Triple("AI: Convert format_version to 1.21.60", "AI") {
                sharedState.triggerEditorAiAction("Convert", "Convert format_version and schema to Minecraft Bedrock 1.21.60.")
            },
            Triple("AI: Write Unit Tests / Validation Checks", "AI") {
                sharedState.triggerEditorAiAction("Tests", "Write unit tests or Script API checks for this file.")
            },
            Triple("Terminal: Open Task Runner & Script Logs", "Task") {
                sharedState.triggerTaskRunner()
            }
        )
        val staticCommands = remember(keybindings, activeProj?.id, activeProj?.name) {
            studioFeatureCommands + aiCommands + tabCommands
        }
        val allCommands by produceState(
            initialValue = emptyList<Triple<String, String, () -> Unit>>(),
            cmdQuery,
            staticCommands,
            projectsState.files,
            activeProj?.id
        ) {
            val fileList = projectsState.files
            value = withContext(Dispatchers.Default) {
                val fileCmds = fileList.asSequence()
                    .filter { !it.isDirectory }
                    .map {
                        Triple("Open ${it.relativePath}", "File") {
                            if (activeProj != null) sharedState.openFileInEditor(activeProj.id, it.relativePath)
                        }
                    }.toList()
                (staticCommands + fileCmds)
                    .map { cmd -> cmd to fuzzyMatchScore(cmdQuery, cmd.first) }
                    .filter { (_, score) -> cmdQuery.isBlank() || score > 0 }
                    .sortedByDescending { it.second }
                    .map { it.first }
                    .take(35)
            }
        }

        AlertDialog(
            onDismissRequest = { showCommandPalette = false },
            title = { Text("Command Palette") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = cmdQuery,
                        onValueChange = { cmdQuery = it },
                        placeholder = { Text("Search Entity Preview, Molang, Graph, files, AI...") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    LazyColumn(modifier = Modifier.height(260.dp)) {
                        items(allCommands) { (label, badge, action) ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                                    .clickable {
                                        action()
                                        showCommandPalette = false
                                    }
                                    .padding(vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                                Text(badge, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showCommandPalette = false }) { Text("Close") } }
        )
    }

    if (!settings.onboardingCompleted) {
        AlertDialog(
            onDismissRequest = { settingsViewModel.setOnboardingCompleted(true) },
            title = {
                Text(if (onboardingStep == 0) "Step 1 of 2: Connect AI Model" else "Step 2 of 2: Create First Project")
            },
            text = {
                Text(
                    if (onboardingStep == 0) {
                        "Bedrock Studio supports Gemini, OpenAI, Anthropic, OpenRouter, and custom endpoints. " +
                            "Keys are encrypted on-device in Android Keystore."
                    } else {
                        "Create a paired Behavior Pack + Resource Pack from templates, or import any .mcaddon / .mcpack / .bbmodel archive."
                    }
                )
            },
            confirmButton = {
                if (onboardingStep == 0) {
                    Button(onClick = { onboardingStep = 1 }) { Text("Next") }
                } else {
                    Button(onClick = {
                        settingsViewModel.setOnboardingCompleted(true)
                        sharedState.navigateToTab("projects")
                    }) { Text("Start Building") }
                }
            },
            dismissButton = {
                Row {
                    if (onboardingStep == 0) {
                        OutlinedButton(onClick = {
                            settingsViewModel.setOnboardingCompleted(true)
                            sharedState.navigateToTab("ai")
                        }) { Text("Add API Key") }
                    }
                    TextButton(onClick = { settingsViewModel.setOnboardingCompleted(true) }) { Text("Skip") }
                }
            }
        )
    }

    crashReport?.let { report ->
        AlertDialog(
            onDismissRequest = {
                CrashHandler.clearLastCrashReport(context)
                crashReport = null
            },
            title = { Text("Recovered From Previous Crash") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Your open tabs and autosaved workspace files remain intact. Crash details:", style = MaterialTheme.typography.bodySmall)
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            report.take(2000),
                            fontFamily = JetBrainsMonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState()).padding(8.dp)
                        )
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("Bedrock Studio Crash", report))
                }) { Text("Copy Crash Report") }
            },
            dismissButton = {
                TextButton(onClick = {
                    CrashHandler.clearLastCrashReport(context)
                    crashReport = null
                }) { Text("Dismiss") }
            }
        )
    }
}

private fun fuzzyMatchScore(query: String, target: String): Int {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return 1
    val t = target.lowercase()
    if (t.contains(q)) return 100 + q.length * 4
    var qi = 0
    for (ch in t) {
        if (ch == q[qi]) {
            qi++
            if (qi == q.length) return 40 + q.length
        }
    }
    return 0
}
