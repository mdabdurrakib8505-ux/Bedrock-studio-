package com.example.feature.blockbench

import android.content.Context

data class BlockbenchAssetStatus(
    val isReady: Boolean,
    val missingFiles: List<String>,
    val presentFiles: List<String>,
    val summary: String
)

object BlockbenchAssetChecker {
    private val requiredFiles = listOf(
        "blockbench/index.html",
        "blockbench/app.js",
        "blockbench/styles.css"
    )

    fun check(context: Context): BlockbenchAssetStatus {
        val missing = mutableListOf<String>()
        val present = mutableListOf<String>()
        val assetManager = context.assets

        requiredFiles.forEach { path ->
            val ok = runCatching {
                assetManager.open(path).use { stream ->
                    stream.read() != -1
                }
            }.getOrDefault(false)
            if (ok) present += path else missing += path
        }

        val summary = if (missing.isEmpty()) {
            "Offline Blockbench bundle verified (${present.size} assets)"
        } else {
            "Missing asset(s): ${missing.joinToString(", ")}"
        }
        return BlockbenchAssetStatus(
            isReady = missing.isEmpty(),
            missingFiles = missing,
            presentFiles = present,
            summary = summary
        )
    }

    fun mimeTypeForUrl(path: String): String {
        val lower = path.lowercase()
        return when {
            lower.endsWith(".html") || lower.endsWith(".htm") -> "text/html"
            lower.endsWith(".js") || lower.endsWith(".mjs") -> "application/javascript"
            lower.endsWith(".css") -> "text/css"
            lower.endsWith(".json") || lower.endsWith(".bbmodel") -> "application/json"
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            lower.endsWith(".svg") -> "image/svg+xml"
            lower.endsWith(".wasm") -> "application/wasm"
            lower.endsWith(".woff2") -> "font/woff2"
            lower.endsWith(".ttf") -> "font/ttf"
            else -> "application/octet-stream"
        }
    }
}
