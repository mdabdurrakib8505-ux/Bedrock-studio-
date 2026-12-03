package com.example

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.BedrockStudioRoot
import com.example.ui.StudioSharedState
import com.example.ui.projects.ProjectsViewModel
import com.example.ui.settings.SettingsViewModel
import com.example.ui.theme.BedrockStudioTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var sharedState: StudioSharedState
    private var incomingImportUri: Pair<Uri, String>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        incomingImportUri = extractIncomingUri(intent)

        setContent {
            val settingsVm: SettingsViewModel = hiltViewModel()
            val projectsVm: ProjectsViewModel = hiltViewModel()
            val settings by settingsVm.settingsFlow.collectAsStateWithLifecycle()

            incomingImportUri?.let { (uri, name) ->
                incomingImportUri = null
                projectsVm.handleIncomingImport(uri, name, intoActiveProject = false)
            }

            BedrockStudioTheme(
                editorTheme = settings.editorTheme,
                accentTheme = settings.accentTheme,
                dynamicColor = settings.dynamicColor
            ) {
                BedrockStudioRoot(
                    sharedState = sharedState,
                    projectsViewModel = projectsVm,
                    settingsViewModel = settingsVm
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractIncomingUri(intent)?.let { (uri, name) ->
            val projectsVm = androidx.lifecycle.ViewModelProvider(this)[ProjectsViewModel::class.java]
            projectsVm.handleIncomingImport(uri, name, intoActiveProject = false)
        }
    }

    private fun extractIncomingUri(intent: Intent?): Pair<Uri, String>? {
        if (intent?.action != Intent.ACTION_VIEW) return null
        val uri = intent.data ?: return null
        val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: uri.lastPathSegment ?: "imported.mcaddon"
        return uri to name
    }
}
