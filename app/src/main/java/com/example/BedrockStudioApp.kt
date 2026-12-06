package com.example

import android.app.Application
import com.example.core.diagnostics.StudioDiagnostics
import com.example.core.security.CrashHandler
import com.example.data.validation.AddonValidator
import com.example.data.workspace.ProjectWorkspaceManager
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class BedrockStudioApp : Application() {
    @Inject lateinit var addonValidator: AddonValidator
    @Inject lateinit var workspaceManager: ProjectWorkspaceManager

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        CrashHandler.install(this)
        StudioDiagnostics.installStrictModeIfDebug(BuildConfig.DEBUG)
        StudioDiagnostics.startWatchdog()
        addonValidator.loadCatalogFromAssets(this)
        StudioDiagnostics.trackJob(
            "StartupPurgeTrash",
            appScope.launch {
                runCatching { workspaceManager.purgeExpiredTrash() }
            }
        )
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        StudioDiagnostics.onTrimMemory(level)
    }
}
