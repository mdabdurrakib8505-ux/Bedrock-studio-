package com.example

import android.app.Application
import com.example.core.security.CrashHandler
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class BedrockStudioApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashHandler.install(this)
    }
}
