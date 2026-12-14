package com.dsh

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshIconButton
import com.dsh.core.designsystem.DshTopBar
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Что открыть во встроенном браузере: адрес, корень рабочей папки или staged-артефакт Live Canvas. */
data class BrowserTarget(
    val url: String,
    val workspaceRoot: File? = null,
    val canvasId: String? = null,
    val canvasKind: String? = null,
)

/**
 * Встроенный браузер: страницы dev-сервера из Linux DSH (`localhost`), HTTPS-сайты и HTML из рабочей папки.
 * Безопасность: без мостов в Kotlin, без `file://` и `content://`, только http(s) по политике [BrowserUrls],
 * Safe Browsing, смешанный контент запрещён. Файлы рабочей папки отдаются только изнутри неё.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserScreen(
    target: BrowserTarget,
    onClose: () -> Unit,
    blockedPorts: Set<Int> = emptySet(),
    isolatedProcess: Boolean = true,
    skipDevToolsJs: Boolean = false,
    onSendToChat: ((String) -> Unit)? = null,
    applyStatusBarPadding: Boolean = isolatedProcess,
) {
    val c = Dsh.colors
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val focus = LocalFocusManager.current
    val devTools = remember(target) { DevToolsState() }
    val activePortRef = remember(target) { AtomicReference<android.webkit.WebMessagePort?>(null) }
    var portReady by remember(target) { mutableStateOf(false) }
    fun closeActivePort() {
        portReady = false
        val port = activePortRef.getAndSet(null) ?: return
        runCatching { port.postMessage(android.webkit.WebMessage("""{"cmd":"teardown"}""")) }
        runCatching { port.close() }
    }
    var url by remember(target) { mutableStateOf(target.url) }
    var field by remember(target) { mutableStateOf(shownAddress(target.url)) }
    var title by remember(target) { mutableStateOf("") }
    var progress by remember(target) { mutableIntStateOf(0) }
    var canBack by remember(target) { mutableStateOf(false) }
    var canForward by remember(target) { mutableStateOf(false) }
    var failed by remember(target) { mutableStateOf<String?>(null) }
    var refused by remember(target) { mutableStateOf(false) }
    var rendererCrashed by remember(target) { mutableStateOf(false) }
    var renderGeneration by remember(target) { mutableIntStateOf(0) }
    var webView by remember(target) { mutableStateOf<WebView?>(null) }
    val initialWorkspaceRoot = remember(target) {
        target.workspaceRoot?.takeIf { target.url.startsWith(BrowserUrls.WORKSPACE_ORIGIN) }
    }
    var activeWorkspaceRoot by remember(target) { mutableStateOf(initialWorkspaceRoot) }
    val workspaceRootRef = remember(target) { AtomicReference(initialWorkspaceRoot) }
    val initialCanvasId = remember(target) {
        target.canvasId?.takeIf { CanvasStage.isValidId(it) && target.url == BrowserUrls.canvasUrl(it) }
    }
    val canvasIdRef = remember(target) { AtomicReference(initialCanvasId) }
    var detectedSvgCanvas by remember(target) {
        mutableStateOf(target.canvasKind?.let(CanvasStage::normalizeKind) == "svg")
    }
    val loadedSvgCanvasRef = remember(target) { AtomicBoolean(detectedSvgCanvas) }
    val skipDevToolsJsRef = remember { AtomicBoolean(skipDevToolsJs) }
    val isDarkCanvasRef = remember { AtomicBoolean(c.isDark) }
    val blockedPortsRef = remember { AtomicReference(blockedPorts) }
    SideEffect {
        skipDevToolsJsRef.set(skipDevToolsJs)
        isDarkCanvasRef.set(c.isDark)
        blockedPortsRef.set(blockedPorts)
    }

    fun revokeWorkspaceAccess() {
        activeWorkspaceRoot = null
        workspaceRootRef.set(null)
    }

    BackHandler {
        when {
            devTools.inspectMode -> {
                devTools.inspectMode = false
                activePortRef.get()?.let { port ->
                    runCatching { port.postMessage(android.webkit.WebMessage("""{"cmd":"inspect","on":false}""")) }
                }
            }
            devTools.panelOpen -> devTools.panelOpen = false
            webView?.canGoBack() == true -> webView?.goBack()
            else -> onClose()
        }
    }
    DisposableEffect(target) {
        onDispose {
            closeActivePort()
            webView = null
        }
    }

    fun go(input: String) {
        val currentRoot = activeWorkspaceRoot
        // Путь без схемы, который есть в рабочей папке, — её файл, а не сайт.
        val inWorkspace = currentRoot?.takeIf { !input.contains("://") }?.let { r ->
            BrowserUrls.resolveWorkspace(r, input.trim())?.let { BrowserUrls.workspaceUrl(r, it) }
        }
        val next = when {
            input.startsWith(BrowserUrls.WORKSPACE_ORIGIN) -> input.takeIf { currentRoot != null }
            inWorkspace != null -> inWorkspace
            else -> BrowserUrls.normalize(input, blockedPorts)
        }
        if (next == null) { refused = true; return }
        if (!next.startsWith(BrowserUrls.WORKSPACE_ORIGIN)) {
            revokeWorkspaceAccess()
        }
        refused = false; failed = null
        focus.clearFocus()
        if (rendererCrashed) {
            url = next
            field = shownAddress(next)
            rendererCrashed = false
            renderGeneration += 1
        } else {
            webView?.loadUrl(next)
        }
    }

    val host = remember(url) { runCatching { java.net.URI(url).host }.getOrNull() }
    val local = BrowserUrls.isLoopback(host)
    val workspace = host == BrowserUrls.WORKSPACE_HOST
    val canvasMode = initialCanvasId != null && host == BrowserUrls.CANVAS_HOST
    Column(Modifier.fillMaxSize().background(c.bg).imePadding()) {
        Box(if (applyStatusBarPadding) Modifier else Modifier.consumeWindowInsets(WindowInsets.statusBars)) {
            DshTopBar(
                title = stringResource(if (canvasMode) R.string.br_canvas_title else R.string.br_title),
                subtitle = title.ifBlank {
                    when {
                        canvasMode -> stringResource(R.string.br_sub_canvas)
                        workspace -> stringResource(R.string.br_sub_workspace)
                        local -> stringResource(R.string.br_sub_local)
                        else -> host.orEmpty()
                    }
                },
                onBack = onClose,
                backDescription = stringResource(R.string.br_close),
            ) {
                // Внешний браузер видит и localhost (сервер в Linux DSH слушает сеть телефона); файлы рабочей папки и Canvas — нет.
                if (!workspace && !canvasMode) DshIconButton(DshGlyphs.Share, stringResource(R.string.br_external), tint = c.t2) {
                    runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
                }
            }
        }
        if (!canvasMode) {
        Row(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val desc = stringResource(R.string.br_address)
            Row(
                Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(14.dp)).background(c.s2).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(if (url.startsWith("https://")) DshGlyphs.Lock else DshGlyphs.Globe, null, tint = c.t3, modifier = Modifier.size(16.dp))
                BasicTextField(
                    value = field, onValueChange = { field = it }, singleLine = true,
                    textStyle = TextStyle(fontFamily = DshFonts.body, fontSize = 14.5.sp, color = c.t1), cursorBrush = SolidColor(c.accent),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go, autoCorrectEnabled = false),
                    keyboardActions = KeyboardActions(onGo = { go(field) }),
                    modifier = Modifier.weight(1f).semantics { contentDescription = desc },
                )
            }
            if (progress in 1..99) DshIconButton(DshGlyphs.X, stringResource(R.string.br_stop), tint = c.t2) { webView?.stopLoading() }
            else DshIconButton(DshGlyphs.Redo, stringResource(R.string.br_reload), tint = c.t2) {
                failed = null
                if (rendererCrashed) {
                    rendererCrashed = false
                    renderGeneration += 1
                } else {
                    webView?.reload()
                }
            }
        }
        }
        when {
            refused -> Note(stringResource(R.string.br_refused), c.warn)
            canvasMode -> Note(stringResource(R.string.br_note_canvas), c.t3)
            workspace -> Note(stringResource(R.string.br_note_workspace), c.t3)
            local -> Note(stringResource(R.string.br_note_local), c.t3)
        }
        // Тонкая полоса загрузки под адресом.
        Box(Modifier.fillMaxWidth().height(2.dp)) {
            if (progress in 1..99) Box(Modifier.fillMaxWidth(progress / 100f).height(2.dp).background(c.accent))
        }
        Box(Modifier.weight(1f).fillMaxWidth().background(if (canvasMode) c.bg else Color.White)) {
            if (!rendererCrashed) {
                key(renderGeneration, target.url, target.workspaceRoot?.absolutePath, target.canvasId) {
                    AndroidView(
                        factory = { context ->
                            WebView(context).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = !canvasMode
                                settings.allowFileAccess = false
                                settings.allowContentAccess = false
                                @Suppress("DEPRECATION")
                                settings.allowFileAccessFromFileURLs = false
                                @Suppress("DEPRECATION")
                                settings.allowUniversalAccessFromFileURLs = false
                                settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                settings.setGeolocationEnabled(false)
                                settings.mediaPlaybackRequiresUserGesture = true
                                if (android.os.Build.VERSION.SDK_INT >= 26) settings.safeBrowsingEnabled = true
                                val cookies = android.webkit.CookieManager.getInstance()
                                cookies.setAcceptThirdPartyCookies(this, false)
                                if (isolatedProcess) {
                                    cookies.setAcceptCookie(!canvasMode)
                                }
                                setDownloadListener { _, _, _, _, _ ->
                                    // Загрузки в изолированном WebView заблокированы, чтобы страницы не сохраняли
                                    // произвольные файлы и не уводили данные через внешние обработчики.
                                    refused = true
                                }
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                        val next = request.url.toString()
                                        val pinnedCanvasId = canvasIdRef.get()
                                        if (pinnedCanvasId != null) {
                                            // Live Canvas изолирован: разрешён только сам артефакт, любые внешние и loopback-переходы блокируются.
                                            return !(request.isForMainFrame && isCanvasUri(request.url) && BrowserUrls.parseCanvasId(request.url.encodedPath) == pinnedCanvasId)
                                        }
                                        if (isCanvasUri(request.url)) return true
                                        if (isWorkspaceUri(request.url)) {
                                            return workspaceRootRef.get() == null
                                        }
                                        // Другие схемы (intent:, file:, javascript:, market:), открытый HTTP вне localhost
                                        // и внутренние порты DSH (Host/Bridge/Proxy) не открываются.
                                        if (!BrowserUrls.allowed(next, blockedPortsRef.get())) return true
                                        if (request.isForMainFrame) {
                                            revokeWorkspaceAccess()
                                        }
                                        return false
                                    }

                                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                                        val reqUrl = request.url.toString()
                                        val pinnedCanvasId = canvasIdRef.get()
                                        if (pinnedCanvasId != null) {
                                            if (request.isForMainFrame && isCanvasUri(request.url) && BrowserUrls.parseCanvasId(request.url.encodedPath) == pinnedCanvasId) {
                                                val staged = CanvasStage.load(context.cacheDir, pinnedCanvasId)
                                                    ?: return notFoundResponse()
                                                val isSvg = staged.kind == "svg"
                                                loadedSvgCanvasRef.set(isSvg)
                                                view.post { detectedSvgCanvas = isSvg }
                                                val html = CanvasHtmlBuilder.buildDocument(staged, forceDark = isDarkCanvasRef.get())
                                                val bytes = html.toByteArray(Charsets.UTF_8)
                                                return WebResourceResponse(
                                                    "text/html",
                                                    "utf-8",
                                                    200,
                                                    "OK",
                                                    mapOf(
                                                        "Content-Security-Policy" to CanvasStage.cspFor(staged.kind),
                                                        "X-Content-Type-Options" to "nosniff",
                                                        "Cross-Origin-Resource-Policy" to "same-origin",
                                                        "Referrer-Policy" to "no-referrer",
                                                        "Cache-Control" to "no-store",
                                                    ),
                                                    ByteArrayInputStream(bytes),
                                                )
                                            }
                                            val lowerCanvas = reqUrl.lowercase()
                                            if (!request.isForMainFrame && (lowerCanvas.startsWith("data:") || lowerCanvas.startsWith("blob:"))) {
                                                return null
                                            }
                                            return forbiddenResponse()
                                        }
                                        if (isCanvasUri(request.url)) {
                                            return forbiddenResponse()
                                        }
                                        if (isWorkspaceUri(request.url)) {
                                            val currentRoot = workspaceRootRef.get()
                                                ?: return forbiddenResponse()
                                            if (!request.isForMainFrame && !isWorkspaceOriginHeader(request)) {
                                                return forbiddenResponse()
                                            }
                                            val file = BrowserUrls.resolveWorkspace(currentRoot, request.url.encodedPath.orEmpty())
                                                ?: return notFoundResponse()
                                            val stream = runCatching { file.inputStream() }.getOrNull()
                                                ?: return notFoundResponse()
                                            val mime = BrowserUrls.mime(file.name)
                                            val encoding = if (mime.startsWith("text/") || mime.endsWith("json")) "utf-8" else null
                                            return WebResourceResponse(
                                                mime,
                                                encoding,
                                                200,
                                                "OK",
                                                mapOf(
                                                    "Content-Security-Policy" to WORKSPACE_CSP,
                                                    "Cross-Origin-Resource-Policy" to "same-origin",
                                                    "X-Content-Type-Options" to "nosniff",
                                                    "Referrer-Policy" to "no-referrer",
                                                ),
                                                stream,
                                            )
                                        }
                                        val lower = reqUrl.lowercase()
                                        if (!request.isForMainFrame && (lower.startsWith("data:") || lower.startsWith("blob:"))) {
                                            return null
                                        }
                                        if (!request.isForMainFrame && workspaceRootRef.get() != null && isWorkspaceOriginHeader(request)) {
                                            return forbiddenResponse()
                                        }
                                        if (!BrowserUrls.allowed(reqUrl, blockedPortsRef.get())) {
                                            return forbiddenResponse()
                                        }
                                        return null
                                    }

                                    override fun onPageStarted(view: WebView, pageUrl: String, favicon: Bitmap?) {
                                        closeActivePort()
                                        devTools.resetForNavigation()
                                        if (!pageUrl.startsWith(BrowserUrls.WORKSPACE_ORIGIN)) {
                                            revokeWorkspaceAccess()
                                        }
                                        url = pageUrl; field = shownAddress(pageUrl); failed = null
                                    }

                                    override fun onPageFinished(view: WebView, pageUrl: String) {
                                        closeActivePort()
                                        val origin = if (!skipDevToolsJsRef.get() && !loadedSvgCanvasRef.get()) {
                                            BrowserDevTools.trustedTargetOrigin(pageUrl)
                                        } else {
                                            null
                                        }
                                        if (origin != null) {
                                            runCatching {
                                                val nonce = BrowserDevTools.generateNonce()
                                                val ports = view.createWebMessageChannel()
                                                val hostPort = ports[0]
                                                val pagePort = ports[1]
                                                activePortRef.set(hostPort)
                                                hostPort.setWebMessageCallback(object : android.webkit.WebMessagePort.WebMessageCallback() {
                                                    override fun onMessage(
                                                        port: android.webkit.WebMessagePort?,
                                                        message: android.webkit.WebMessage?,
                                                    ) {
                                                        val payload = message?.data ?: return
                                                        BrowserDevTools.handlePortMessage(payload, devTools)
                                                    }
                                                })
                                                view.evaluateJavascript(BrowserDevTools.bootstrapScript(nonce)) {
                                                    if (activePortRef.get() === hostPort) {
                                                        runCatching {
                                                            view.postWebMessage(
                                                                android.webkit.WebMessage("dsh-devtools-init:$nonce", arrayOf(pagePort)),
                                                                origin,
                                                            )
                                                        }.onSuccess {
                                                            portReady = true
                                                            if (devTools.inspectMode) {
                                                                runCatching {
                                                                    hostPort.postMessage(android.webkit.WebMessage("""{"cmd":"inspect","on":true}"""))
                                                                }
                                                            }
                                                        }.onFailure {
                                                            runCatching { pagePort.close() }
                                                            if (activePortRef.compareAndSet(hostPort, null)) {
                                                                portReady = false
                                                                runCatching { hostPort.close() }
                                                            }
                                                        }
                                                    } else {
                                                        runCatching { pagePort.close() }
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    override fun doUpdateVisitedHistory(view: WebView, pageUrl: String, isReload: Boolean) {
                                        canBack = view.canGoBack(); canForward = view.canGoForward()
                                    }

                                    override fun onReceivedHttpError(
                                        view: WebView,
                                        request: WebResourceRequest,
                                        errorResponse: WebResourceResponse,
                                    ) {
                                        val status = errorResponse.statusCode
                                        if (status >= 400) {
                                            val method = request.method.orEmpty().ifBlank { "GET" }
                                            val reqUrl = request.url?.toString().orEmpty()
                                            val reason = errorResponse.reasonPhrase.orEmpty()
                                            devTools.record(
                                                level = DevToolsLevel.NETWORK,
                                                message = "$method $reqUrl -> HTTP $status $reason".trim(),
                                                source = reqUrl,
                                            )
                                        }
                                    }

                                    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                                        if (request.isForMainFrame) failed = error.description?.toString().orEmpty()
                                    }

                                    override fun onRenderProcessGone(
                                        view: WebView?,
                                        detail: android.webkit.RenderProcessGoneDetail?,
                                    ): Boolean {
                                        closeActivePort()
                                        rendererCrashed = true
                                        webView = null
                                        progress = 0
                                        failed = ctx.getString(R.string.br_renderer_crashed)
                                        runCatching { (view?.parent as? android.view.ViewGroup)?.removeView(view) }
                                        runCatching { view?.destroy() }
                                        return true
                                    }
                                }
                                webChromeClient = object : android.webkit.WebChromeClient() {
                                    override fun onProgressChanged(view: WebView, newProgress: Int) { progress = newProgress }
                                    override fun onReceivedTitle(view: WebView, t: String?) {
                                        val clean = t?.trim().orEmpty()
                                        title = if (isSyntheticInternalTitle(clean)) "" else clean
                                    }
                                    override fun onConsoleMessage(consoleMessage: android.webkit.ConsoleMessage?): Boolean {
                                        val cm = consoleMessage ?: return false
                                        when (cm.messageLevel()) {
                                            android.webkit.ConsoleMessage.MessageLevel.ERROR ->
                                                devTools.record(DevToolsLevel.ERROR, cm.message().orEmpty(), cm.sourceId().orEmpty(), cm.lineNumber())
                                            android.webkit.ConsoleMessage.MessageLevel.WARNING ->
                                                devTools.record(DevToolsLevel.WARN, cm.message().orEmpty(), cm.sourceId().orEmpty(), cm.lineNumber())
                                            else -> Unit
                                        }
                                        return false
                                    }
                                }
                                webView = this
                                loadUrl(url)
                            }
                        },
                        onRelease = { view ->
                            closeActivePort()
                            runCatching {
                                view.stopLoading()
                                view.loadUrl("about:blank")
                                view.destroy()
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            if (devTools.panelOpen) {
                devTools.inspectedElement?.let { elem ->
                    BrowserInspectHighlightOverlay(element = elem)
                }
            }
            if (devTools.inspectMode) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 8.dp, start = 16.dp, end = 16.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.accent)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = stringResource(R.string.dt_inspect_hint),
                        style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.Medium, fontSize = 12.5.sp, lineHeight = 16.sp),
                        color = c.onAccent,
                    )
                }
            }
            failed?.let { reason ->
                val failedTarget = when {
                    canvasMode -> stringResource(R.string.br_canvas_title)
                    workspace -> stringResource(R.string.br_sub_workspace)
                    else -> host.orEmpty()
                }
                Column(
                    Modifier.fillMaxSize().background(c.bg).verticalScroll(rememberScrollState()).padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(DshGlyphs.Alert, null, tint = c.warn, modifier = Modifier.size(28.dp))
                    Text(
                        stringResource(if (local) R.string.br_failed_local else R.string.br_failed, failedTarget),
                        style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.Medium, fontSize = 15.sp, lineHeight = 21.sp), color = c.t1, textAlign = TextAlign.Center,
                    )
                    if (reason.isNotBlank()) Text(reason, style = TextStyle(fontFamily = DshFonts.mono, fontSize = 12.sp), color = c.t3, textAlign = TextAlign.Center)
                    Box(
                        Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(14.dp)).background(c.s2).clickable(role = Role.Button) {
                            failed = null
                            if (rendererCrashed) {
                                rendererCrashed = false
                                renderGeneration += 1
                            } else {
                                webView?.reload()
                            }
                        }.padding(horizontal = 18.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text(stringResource(R.string.br_retry), style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.Medium, fontSize = 14.5.sp), color = c.accent) }
                }
            }
        }
        if (devTools.panelOpen) {
            DevToolsMiniPanel(
                pageUrl = url,
                state = devTools,
                onSendToChat = onSendToChat,
                onClose = { devTools.panelOpen = false },
            )
        }
        val canInspect = portReady && !skipDevToolsJs && !detectedSvgCanvas && BrowserDevTools.trustedTargetOriginString(url) != null
        Row(
            Modifier.fillMaxWidth().background(c.bg).drawBehind { drawRect(c.line, size = Size(size.width, 1.dp.toPx())) }
                .navigationBarsPadding().padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!canvasMode) {
                DshIconButton(DshGlyphs.Left, stringResource(R.string.br_back), tint = c.t2, enabled = canBack) { webView?.goBack() }
                DshIconButton(DshGlyphs.Right, stringResource(R.string.br_forward), tint = c.t2, enabled = canForward) { webView?.goForward() }
                val copied = stringResource(R.string.br_copied)
                DshIconButton(DshGlyphs.Copy, stringResource(R.string.br_copy), tint = c.t2) {
                    val toCopy = if (workspace) shownAddress(url) else url
                    clipboard.setText(AnnotatedString(toCopy))
                    android.widget.Toast.makeText(ctx, copied, android.widget.Toast.LENGTH_SHORT).show()
                }
            }
            DshIconButton(
                icon = DshGlyphs.Eye,
                contentDescription = stringResource(R.string.dt_inspect),
                tint = if (devTools.inspectMode) c.accent else c.t2,
                enabled = canInspect,
            ) {
                val next = !devTools.inspectMode
                devTools.inspectMode = next
                val port = activePortRef.get()
                if (port != null) {
                    runCatching { port.postMessage(android.webkit.WebMessage("""{"cmd":"inspect","on":$next}""")) }
                }
            }
            DevToolsToolbarButton(
                active = devTools.panelOpen,
                errorCount = devTools.badgeCount,
                onClick = { devTools.panelOpen = !devTools.panelOpen },
            )
        }
    }
}

@Composable
private fun Note(text: String, color: Color) {
    Text(text, style = TextStyle(fontFamily = DshFonts.body, fontSize = 12.sp, lineHeight = 16.sp), color = color, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
}

private const val WORKSPACE_CSP =
    "default-src 'self' data: blob: 'unsafe-inline'; connect-src 'self'; frame-ancestors 'none'; base-uri 'self'; object-src 'none'; form-action 'self'"

/** Адрес для поля: без `http://` у localhost и с путём файла у рабочей папки. */
internal fun shownAddress(url: String): String = when {
    url.startsWith(BrowserUrls.WORKSPACE_ORIGIN) -> {
        val rel = url.removePrefix(BrowserUrls.WORKSPACE_ORIGIN)
        runCatching { java.net.URLDecoder.decode(rel, "UTF-8") }.getOrDefault(rel)
    }
    url.startsWith("http://") -> url.removePrefix("http://").removeSuffix("/")
    else -> url.removeSuffix("/")
}

internal fun isSyntheticInternalTitle(title: String): Boolean {
    val t = title.trim().lowercase()
    return t == "about:blank" ||
        t == BrowserUrls.CANVAS_HOST ||
        t == BrowserUrls.WORKSPACE_HOST ||
        t.startsWith(BrowserUrls.CANVAS_ORIGIN) ||
        t.startsWith(BrowserUrls.WORKSPACE_ORIGIN) ||
        t.startsWith("${BrowserUrls.CANVAS_HOST}/") ||
        t.startsWith("${BrowserUrls.WORKSPACE_HOST}/")
}

private fun isWorkspaceUri(uri: android.net.Uri): Boolean =
    uri.scheme.equals("https", ignoreCase = true) &&
        uri.host.equals(BrowserUrls.WORKSPACE_HOST, ignoreCase = true)

private fun isCanvasUri(uri: android.net.Uri): Boolean =
    uri.scheme.equals("https", ignoreCase = true) &&
        uri.host.equals(BrowserUrls.CANVAS_HOST, ignoreCase = true)

private fun notFoundResponse(): WebResourceResponse = WebResourceResponse(
    "text/plain",
    "utf-8",
    404,
    "Not Found",
    mapOf("X-Content-Type-Options" to "nosniff"),
    ByteArrayInputStream(ByteArray(0)),
)

private fun forbiddenResponse(): WebResourceResponse = WebResourceResponse(
    "text/plain",
    "utf-8",
    403,
    "Forbidden",
    mapOf("X-Content-Type-Options" to "nosniff"),
    ByteArrayInputStream(ByteArray(0)),
)

private fun isWorkspaceOriginHeader(request: WebResourceRequest): Boolean {
    val headers = request.requestHeaders ?: return false
    val origin = headers.entries.firstOrNull { it.key.equals("Origin", ignoreCase = true) }?.value
    val workspaceOriginNoSlash = BrowserUrls.WORKSPACE_ORIGIN.removeSuffix("/")
    if (origin != null) {
        return origin == workspaceOriginNoSlash || origin.startsWith(BrowserUrls.WORKSPACE_ORIGIN)
    }
    val referer = headers.entries.firstOrNull { it.key.equals("Referer", ignoreCase = true) }?.value
    return referer != null && referer.startsWith(BrowserUrls.WORKSPACE_ORIGIN)
}
