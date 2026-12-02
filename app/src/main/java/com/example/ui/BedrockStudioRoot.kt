package com.example.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.ui.ai.AiScreen
import com.example.ui.editor.EditorScreen
import com.example.ui.git.GitScreen
import com.example.ui.models.ModelsScreen
import com.example.ui.projects.ProjectsScreen
import com.example.ui.projects.ProjectsViewModel
import com.example.ui.settings.SettingsScreen
import com.example.ui.settings.SettingsViewModel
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BedrockStudioRoot(
    sharedState: StudioSharedState,
    projectsViewModel: ProjectsViewModel = hiltViewModel(),
    settingsViewModel: SettingsViewModel = hiltViewModel()
) {
    val navController = rememberNavController()
    val currentRoute by sharedState.selectedTabRoute.collectAsStateWithLifecycle()
    val settings by settingsViewModel.settingsFlow.collectAsStateWithLifecycle()
    val projectsState by projectsViewModel.uiState.collectAsStateWithLifecycle()
    val haptics = LocalHapticFeedback.current
    var showCommandPalette by remember { mutableStateOf(false) }

    LaunchedEffect(currentRoute) {
        val dest = studioTabs.firstOrNull { it.routeKey == currentRoute }?.routeObj ?: return@LaunchedEffect
        navController.navigate(dest) {
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 680.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text("Bedrock Studio", style = MaterialTheme.typography.titleLarge)
                            projectsState.activeProject?.let {
                                Text(
                                    "${it.name} • MC ${it.targetMcVersion.displayName}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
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
                        composable<EditorRoute> { EditorScreen() }
                        composable<ModelsRoute> { ModelsScreen() }
                        composable<AiRoute> { AiScreen() }
                        composable<GitRoute> { GitScreen() }
                        composable<SettingsRoute> { SettingsScreen(viewModel = settingsViewModel) }
                    }
                }
            }
        }
    }

    if (showCommandPalette) {
        var cmdQuery by remember { mutableStateOf("") }
        val activeProj = projectsState.activeProject
        val fileCommands = projectsState.files.filter { !it.isDirectory }.map {
            "Open ${it.relativePath}" to {
                if (activeProj != null) sharedState.openFileInEditor(activeProj.id, it.relativePath)
            }
        }
        val tabCommands = studioTabs.map { tab ->
            "Go to ${tab.label}" to { sharedState.navigateToTab(tab.routeKey) }
        }
        val allCommands = (tabCommands + fileCommands).filter {
            cmdQuery.isBlank() || it.first.contains(cmdQuery, ignoreCase = true)
        }.take(25)

        AlertDialog(
            onDismissRequest = { showCommandPalette = false },
            title = { Text("Command Palette") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = cmdQuery,
                        onValueChange = { cmdQuery = it },
                        placeholder = { Text("Jump to file or screen...") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    LazyColumn(modifier = Modifier.height(220.dp)) {
                        items(allCommands) { (label, action) ->
                            Text(
                                label,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        action()
                                        showCommandPalette = false
                                    }
                                    .padding(vertical = 8.dp),
                                style = MaterialTheme.typography.bodyMedium
                            )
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
            title = { Text("Welcome to Bedrock Studio") },
            text = {
                Text(
                    "Build Minecraft Bedrock add-ons end-to-end on mobile: paired BP+RP projects, syntax-highlighted code IDE, " +
                        "OpenGL 3D viewer & offline Blockbench, GitHub sync + Actions APK builds, and a multi-provider AI agent."
                )
            },
            confirmButton = {
                Button(onClick = { settingsViewModel.setOnboardingCompleted(true) }) {
                    Text("Get Started")
                }
            }
        )
    }
}
