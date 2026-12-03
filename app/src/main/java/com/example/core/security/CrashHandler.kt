package com.example.core.security

import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object CrashHandler {
    private const val CRASH_FILE_NAME = "last_crash.txt"

    fun install(context: Context) {
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                val report = buildString {
                    appendLine("Bedrock Studio Crash Report ($ts)")
                    appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, SDK ${Build.VERSION.SDK_INT})")
                    appendLine("Thread: ${thread.name}")
                    appendLine("Error: ${throwable::class.java.name}: ${throwable.message}")
                    appendLine()
                    appendLine(sw.toString().take(8000))
                }
                File(appContext.filesDir, CRASH_FILE_NAME).writeText(report)
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    fun readLastCrashReport(context: Context): String? {
        val f = File(context.applicationContext.filesDir, CRASH_FILE_NAME)
        return if (f.exists() && f.length() > 0) runCatching { f.readText() }.getOrNull() else null
    }

    fun clearLastCrashReport(context: Context) {
        runCatching { File(context.applicationContext.filesDir, CRASH_FILE_NAME).delete() }
    }
}
