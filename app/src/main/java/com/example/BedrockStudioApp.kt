package com.example

import android.app.Application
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
        addonValidator.loadCatalogFromAssets(this)
        appScope.launch {
            runCatching { workspaceManager.purgeExpiredTrash() }
        }
    }
}
