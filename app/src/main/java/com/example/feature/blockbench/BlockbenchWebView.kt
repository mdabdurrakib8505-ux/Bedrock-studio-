package com.example.feature.blockbench

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddBox
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewAssetLoader

class BlockbenchJsBridge(
    private val initialJsonProvider: () -> String,
    private val onSaveGeoJson: (String) -> Unit,
    private val onSaveBbModel: (String) -> Unit
) {
    @JavascriptInterface
    fun getInitialModelJson(): String = initialJsonProvider()

    @JavascriptInterface
    fun saveBedrockGeometry(json: String) {
        onSaveGeoJson(json)
    }

    @JavascriptInterface
    fun saveBbModel(json: String) {
        onSaveBbModel(json)
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BlockbenchWebView(
    modelJson: String,
    onSaveGeoJson: (String) -> Unit,
    onSaveBbModel: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    val assetLoader = remember(context) {
        WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
            .build()
    }

    val bridge = remember(modelJson, onSaveGeoJson, onSaveBbModel) {
        BlockbenchJsBridge(
            initialJsonProvider = { modelJson },
            onSaveGeoJson = onSaveGeoJson,
            onSaveBbModel = onSaveBbModel
        )
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.destroy()
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize().testTag("blockbench_webview"),
            factory = { ctx ->
                WebView(ctx).apply {
                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        allowFileAccess = false
                        allowContentAccess = false
                        @Suppress("DEPRECATION")
                        allowFileAccessFromFileURLs = false
                        @Suppress("DEPRECATION")
                        allowUniversalAccessFromFileURLs = false
                        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    }
                    addJavascriptInterface(bridge, "BedrockBridge")
                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): WebResourceResponse? {
                            val url = request?.url ?: return null
                            if (url.host == "appassets.androidplatform.net") {
                                return assetLoader.shouldInterceptRequest(url)
                            }
                            return WebResourceResponse("text/plain", "utf-8", null)
                        }

                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): Boolean {
                            val url: Uri = request?.url ?: return true
                            return url.host != "appassets.androidplatform.net"
                        }
                    }
                    loadUrl("https://appassets.androidplatform.net/assets/blockbench/index.html")
                    webViewRef = this
                }
            },
            update = { wv ->
                webViewRef = wv
            }
        )

        // Touch-optimized floating overlay toolbar
        Surface(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(12.dp),
            tonalElevation = 4.dp,
            shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp)
        ) {
            Row(
                modifier = Modifier.padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                FilledTonalIconButton(onClick = { webViewRef?.evaluateJavascript("addCube()", null) }) {
                    Icon(Icons.Default.AddBox, contentDescription = "Add cube in Blockbench")
                }
                FilledTonalIconButton(onClick = { webViewRef?.evaluateJavascript("resetCamera()", null) }) {
                    Icon(Icons.Default.Refresh, contentDescription = "Reset Blockbench camera")
                }
                FilledTonalIconButton(onClick = { webViewRef?.evaluateJavascript("saveToProject()", null) }) {
                    Icon(Icons.Default.Save, contentDescription = "Save model back to project")
                }
            }
        }
    }
}
