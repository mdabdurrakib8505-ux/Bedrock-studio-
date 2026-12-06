package com.example.feature.blockbench

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.DownloadListener
import android.webkit.JavascriptInterface
import android.webkit.JsResult
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddBox
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.webkit.WebViewAssetLoader
import com.example.core.diagnostics.StudioDiagnostics
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.StudioError
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicReference

class BlockbenchJsBridge(
    private val context: Context,
    private val mainHandler: Handler = Handler(Looper.getMainLooper())
) {
    val initialJsonRef = AtomicReference("{}")
    val initialTextureRef = AtomicReference<String?>(null)
    val initialAnimationRef = AtomicReference<String?>(null)
    val onSaveGeoRef = AtomicReference<(String) -> Unit>({})
    val onSaveBbRef = AtomicReference<(String) -> Unit>({})
    val onSaveAnimRef = AtomicReference<(String) -> Unit>({})
    val onSaveTextureRef = AtomicReference<(String) -> Unit>({})
    val onLogRef = AtomicReference<(String) -> Unit>({})
    val onDirtyRef = AtomicReference<(Boolean) -> Unit>({})

    @JavascriptInterface
    fun getInitialModelJson(): String = initialJsonRef.get()

    @JavascriptInterface
    fun getInitialTextureDataUrl(): String = initialTextureRef.get().orEmpty()

    @JavascriptInterface
    fun getInitialAnimationJson(): String = initialAnimationRef.get().orEmpty()

    @JavascriptInterface
    fun saveBedrockGeometry(json: String) {
        mainHandler.post { onSaveGeoRef.get().invoke(json) }
    }

    @JavascriptInterface
    fun saveBbModel(json: String) {
        mainHandler.post { onSaveBbRef.get().invoke(json) }
    }

    @JavascriptInterface
    fun saveAnimationJson(json: String) {
        mainHandler.post { onSaveAnimRef.get().invoke(json) }
    }

    @JavascriptInterface
    fun saveTexturePngBase64(dataUrl: String) {
        mainHandler.post { onSaveTextureRef.get().invoke(dataUrl) }
    }

    @JavascriptInterface
    fun copyText(text: String) {
        mainHandler.post {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("Blockbench JSON", text))
        }
    }

    @JavascriptInterface
    fun logMessage(level: String, message: String) {
        mainHandler.post { onLogRef.get().invoke("[$level] $message") }
    }

    @JavascriptInterface
    fun notifyDirty(dirty: Boolean) {
        mainHandler.post { onDirtyRef.get().invoke(dirty) }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BlockbenchWebView(
    modelJson: String,
    textureDataUrl: String?,
    animationJson: String?,
    onSaveGeoJson: (String) -> Unit,
    onSaveBbModel: (String) -> Unit,
    onSaveAnimationJson: (String) -> Unit,
    onSaveTextureDataUrl: (String) -> Unit,
    onSwitchToNativeEditor: () -> Unit,
    onDirtyChange: (Boolean) -> Unit = {},
    visible: Boolean = true,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val assetCheck = remember(context) { BlockbenchAssetChecker.check(context) }

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var lastVisible by remember { mutableStateOf(visible) }
    var isLoading by remember { mutableStateOf(true) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var pageLoaded by remember { mutableStateOf(false) }
    var loadError by remember {
        mutableStateOf(
            if (!assetCheck.isReady) assetCheck.summary else null
        )
    }
    var canGoBack by remember { mutableStateOf(false) }
    var showConsole by remember { mutableStateOf(false) }
    var jsAlertMsg by remember { mutableStateOf<Pair<String, JsResult>?>(null) }
    val debugLogs = remember { mutableStateListOf<String>() }

    fun appendLog(entry: String) {
        if (debugLogs.size > 200) debugLogs.removeAt(0)
        debugLogs += entry
    }

    var pendingFileCallback by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    val fileChooserLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        pendingFileCallback?.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
        pendingFileCallback = null
    }

    val bridge = remember(context) { BlockbenchJsBridge(context) }
    bridge.initialJsonRef.set(modelJson)
    bridge.initialTextureRef.set(textureDataUrl)
    bridge.initialAnimationRef.set(animationJson)
    bridge.onSaveGeoRef.set(onSaveGeoJson)
    bridge.onSaveBbRef.set(onSaveBbModel)
    bridge.onSaveAnimRef.set(onSaveAnimationJson)
    bridge.onSaveTextureRef.set(onSaveTextureDataUrl)
    bridge.onDirtyRef.set(onDirtyChange)
    bridge.onLogRef.set { msg -> appendLog(msg) }

    val assetLoader = remember(context) {
        WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
            .build()
    }

    LaunchedEffect(assetCheck) {
        appendLog("[CHECK] ${assetCheck.summary}")
    }

    LaunchedEffect(visible) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (visible) {
            wv.visibility = View.VISIBLE
            wv.onResume()
            wv.requestLayout()
            wv.invalidate()
            wv.evaluateJavascript("window.dispatchEvent(new Event('resize'))", null)
        } else {
            wv.onPause()
            wv.visibility = View.GONE
        }
        lastVisible = visible
    }

    // Push model/texture/animation updates cleanly whenever project selection changes after load
    LaunchedEffect(pageLoaded, modelJson) {
        if (pageLoaded && modelJson.isNotBlank()) {
            webViewRef?.evaluateJavascript("window.loadModelFromHost(${JSONObject.quote(modelJson)})", null)
        }
    }
    LaunchedEffect(pageLoaded, textureDataUrl) {
        if (pageLoaded && !textureDataUrl.isNullOrBlank()) {
            webViewRef?.evaluateJavascript("window.loadTextureFromHost(${JSONObject.quote(textureDataUrl)})", null)
        }
    }
    LaunchedEffect(pageLoaded, animationJson) {
        if (pageLoaded && !animationJson.isNullOrBlank()) {
            webViewRef?.evaluateJavascript("window.loadAnimationFromHost(${JSONObject.quote(animationJson)})", null)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> if (lastVisible) webViewRef?.onResume()
                Lifecycle.Event.ON_PAUSE -> webViewRef?.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            pendingFileCallback?.onReceiveValue(null)
            pendingFileCallback = null
            webViewRef?.let { wv ->
                StudioDiagnostics.watchForLeak(wv, "BlockbenchWebView")
                StudioDiagnostics.decrementWebView()
                wv.stopLoading()
                wv.removeJavascriptInterface("BedrockBridge")
                wv.destroy()
            }
            webViewRef = null
        }
    }

    BackHandler(enabled = visible && (canGoBack || showConsole)) {
        when {
            showConsole -> showConsole = false
            webViewRef?.canGoBack() == true -> webViewRef?.goBack()
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        if (assetCheck.isReady && loadError == null) {
            AndroidView(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("blockbench_webview"),
                factory = { ctx ->
                    StudioDiagnostics.incrementWebView()
                    WebView(ctx).apply {
                        layoutParams = android.view.ViewGroup.LayoutParams(
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        // Use default LAYER_TYPE_NONE so Chromium hardware compositing is never masked by Compose layers
                        setLayerType(View.LAYER_TYPE_NONE, null)
                        setBackgroundColor(android.graphics.Color.parseColor("#0B1014"))
                        isFocusable = true
                        isFocusableInTouchMode = true
                        visibility = if (visible) View.VISIBLE else View.GONE
                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            @Suppress("DEPRECATION")
                            databaseEnabled = true
                            useWideViewPort = true
                            loadWithOverviewMode = false
                            builtInZoomControls = true
                            displayZoomControls = false
                            allowFileAccess = false
                            allowContentAccess = false
                            @Suppress("DEPRECATION")
                            allowFileAccessFromFileURLs = false
                            @Suppress("DEPRECATION")
                            allowUniversalAccessFromFileURLs = false
                            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        }
                        addJavascriptInterface(bridge, "BedrockBridge")
                        setDownloadListener(DownloadListener { url, _, _, mime, _ ->
                            appendLog("[DOWNLOAD] $mime (${url.take(64)})")
                            if (url.startsWith("data:image/png")) {
                                onSaveTextureDataUrl(url)
                            }
                        })
                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                loadProgress = newProgress
                                if (newProgress >= 100) isLoading = false
                            }

                            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                                val cm = consoleMessage ?: return false
                                appendLog("[${cm.messageLevel().name}] ${cm.message()} (L${cm.lineNumber()})")
                                return true
                            }

                            override fun onShowFileChooser(
                                webView: WebView?,
                                filePathCallback: ValueCallback<Array<Uri>>?,
                                fileChooserParams: FileChooserParams?
                            ): Boolean {
                                pendingFileCallback?.onReceiveValue(null)
                                pendingFileCallback = filePathCallback
                                fileChooserLauncher.launch(arrayOf("*/*"))
                                return true
                            }

                            override fun onJsAlert(
                                view: WebView?,
                                url: String?,
                                message: String?,
                                result: JsResult?
                            ): Boolean {
                                if (result != null && message != null) {
                                    jsAlertMsg = message to result
                                    return true
                                }
                                return false
                            }
                        }
                        webViewClient = object : WebViewClient() {
                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): WebResourceResponse? {
                                val url = request?.url ?: return null
                                if (url.host == "appassets.androidplatform.net") {
                                    val path = url.path.orEmpty()
                                    val explicitMime = BlockbenchAssetChecker.mimeTypeForUrl(path)
                                    val resp = assetLoader.shouldInterceptRequest(url) ?: run {
                                        val relAsset = path.removePrefix("/assets/").trimStart('/')
                                        runCatching {
                                            WebResourceResponse(
                                                explicitMime,
                                                "utf-8",
                                                ctx.assets.open(relAsset)
                                            )
                                        }.getOrNull()
                                    }
                                    if (resp != null) {
                                        if (explicitMime != "application/octet-stream") {
                                            resp.mimeType = explicitMime
                                        }
                                        val headers = (resp.responseHeaders ?: emptyMap()).toMutableMap()
                                        headers["Access-Control-Allow-Origin"] = "*"
                                        resp.responseHeaders = headers
                                    }
                                    return resp
                                }
                                return WebResourceResponse(
                                    "text/plain",
                                    "utf-8",
                                    ByteArrayInputStream("Blocked external request: $url".toByteArray())
                                )
                            }

                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): Boolean {
                                val url: Uri = request?.url ?: return true
                                return url.host != "appassets.androidplatform.net"
                            }

                            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                                isLoading = true
                                pageLoaded = false
                                loadError = null
                                appendLog("[LOAD] Started $url")
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                isLoading = false
                                pageLoaded = true
                                canGoBack = view?.canGoBack() == true
                                appendLog("[LOAD] Finished $url")
                                view?.post {
                                    view.requestLayout()
                                    view.invalidate()
                                }
                                view?.evaluateJavascript(
                                    "(function(){ window.dispatchEvent(new Event('resize')); return document.getElementById('app') ? 'OK' : 'NO_APP'; })()"
                                ) { domState ->
                                    appendLog("[DOM] $domState")
                                }
                            }

                            override fun onReceivedError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                error: WebResourceError?
                            ) {
                                if (request?.isForMainFrame == true) {
                                    val desc = error?.description?.toString() ?: "Unknown WebView error"
                                    val code = error?.errorCode ?: -1
                                    loadError = "WebView load error ($code): $desc"
                                    isLoading = false
                                    appendLog("[ERROR] $loadError")
                                }
                            }

                            override fun onReceivedHttpError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                errorResponse: WebResourceResponse?
                            ) {
                                if (request?.isForMainFrame == true) {
                                    loadError = "HTTP ${errorResponse?.statusCode}: ${errorResponse?.reasonPhrase}"
                                    isLoading = false
                                    appendLog("[HTTP ERROR] $loadError")
                                }
                            }

                            override fun onRenderProcessGone(
                                view: WebView?,
                                detail: RenderProcessGoneDetail?
                            ): Boolean {
                                loadError = "WebView renderer crashed (didCrash=${detail?.didCrash()})"
                                appendLog("[CRASH] $loadError")
                                isLoading = false
                                return true
                            }
                        }
                        loadUrl("https://appassets.androidplatform.net/assets/blockbench/index.html")
                        webViewRef = this
                    }
                },
                update = { wv ->
                    webViewRef = wv
                    val targetVis = if (visible) View.VISIBLE else View.GONE
                    if (wv.visibility != targetVis) {
                        wv.visibility = targetVis
                        if (visible) {
                            wv.onResume()
                            wv.requestLayout()
                            wv.invalidate()
                        } else {
                            wv.onPause()
                        }
                    }
                }
            )
        }

        if (visible && isLoading && loadError == null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
            ) {
                LinearProgressIndicator(
                    progress = { (loadProgress / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        // Visible Error Recovery Screen
        if (visible) {
            loadError?.let { err ->
                Card(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(16.dp)
                        .fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = StudioError)
                            Text("Blockbench Failed to Load", fontWeight = FontWeight.Bold, color = StudioError)
                        }
                        Text(err, style = MaterialTheme.typography.bodySmall)
                        if (!assetCheck.isReady) {
                            Text(
                                "Drop upstream Blockbench Web bundle (index.html, js/css assets) into app/src/main/assets/blockbench/ or use the built-in Native Model Editor.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                loadError = null
                                isLoading = true
                                webViewRef?.reload()
                            }) {
                                Icon(Icons.Default.Refresh, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.size(4.dp))
                                Text("Retry")
                            }
                            OutlinedButton(onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                val logBody = buildString {
                                    appendLine("Asset check: ${assetCheck.summary}")
                                    appendLine("Error: $err")
                                    appendLine("--- Console ---")
                                    debugLogs.forEach { appendLine(it) }
                                }
                                cm?.setPrimaryClip(ClipData.newPlainText("Blockbench Debug Log", logBody))
                            }) {
                                Icon(Icons.Default.ContentCopy, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.size(4.dp))
                                Text("Copy Log")
                            }
                            OutlinedButton(onClick = onSwitchToNativeEditor) {
                                Text("Native Editor")
                            }
                        }
                    }
                }
            }

            // Touch-optimized floating overlay toolbar
            Surface(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp),
                tonalElevation = 4.dp,
                shape = RoundedCornerShape(14.dp)
            ) {
                Row(
                    modifier = Modifier.padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    FilledTonalIconButton(onClick = { webViewRef?.evaluateJavascript("window.addCube && addCube()", null) }) {
                        Icon(Icons.Default.AddBox, contentDescription = "Add cube in Blockbench")
                    }
                    FilledTonalIconButton(onClick = { webViewRef?.evaluateJavascript("window.resetCamera && resetCamera()", null) }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Reset Blockbench camera")
                    }
                    FilledTonalIconButton(onClick = { webViewRef?.evaluateJavascript("window.saveToProject && saveToProject()", null) }) {
                        Icon(Icons.Default.Save, contentDescription = "Save model back to project")
                    }
                    FilledTonalIconButton(onClick = { showConsole = !showConsole }) {
                        Icon(Icons.Default.BugReport, contentDescription = "Toggle WebView console")
                    }
                }
            }

            if (showConsole) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(170.dp)
                        .padding(8.dp),
                    tonalElevation = 6.dp,
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("WebView Debug Console (${debugLogs.size})", style = MaterialTheme.typography.labelLarge)
                            Row {
                                TextButton(onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cm?.setPrimaryClip(ClipData.newPlainText("BB Console", debugLogs.joinToString("\n")))
                                }) { Text("Copy") }
                                TextButton(onClick = { debugLogs.clear() }) { Text("Clear") }
                                TextButton(onClick = { showConsole = false }) { Text("Close") }
                            }
                        }
                        LazyColumn(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background, RoundedCornerShape(6.dp)).padding(6.dp)) {
                            items(debugLogs) { line ->
                                Text(line, fontFamily = JetBrainsMonoFontFamily, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }
    }

    jsAlertMsg?.let { (msg, res) ->
        AlertDialog(
            onDismissRequest = { res.cancel(); jsAlertMsg = null },
            title = { Text("Blockbench") },
            text = { Text(msg) },
            confirmButton = {
                Button(onClick = { res.confirm(); jsAlertMsg = null }) { Text("OK") }
            }
        )
    }
}
