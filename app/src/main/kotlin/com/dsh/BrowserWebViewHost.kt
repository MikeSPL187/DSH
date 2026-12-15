package com.dsh

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Изолированный `AndroidView(WebView)` встроенного браузера со строгой политикой безопасности:
 * без JS-мостов, без `file://`/`content://`, Safe Browsing, `MIXED_CONTENT_NEVER_ALLOW`,
 * `WORKSPACE_CSP` для файлов проекта, `CanvasStage.cspFor` для Live Canvas и `WebMessagePort`
 * для `DevTools Mini` без утечки на `window`.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun BrowserWebViewHost(
    target: BrowserTarget,
    initialUrl: String,
    renderGeneration: Int,
    canvasMode: Boolean,
    isolatedProcess: Boolean,
    devTools: DevToolsState,
    activePortRef: AtomicReference<WebMessagePort?>,
    workspaceRootRef: AtomicReference<File?>,
    canvasIdRef: AtomicReference<String?>,
    loadedSvgCanvasRef: AtomicBoolean,
    skipDevToolsJsRef: AtomicBoolean,
    isDarkCanvasRef: AtomicBoolean,
    blockedPortsRef: AtomicReference<Set<Int>>,
    appContext: Context,
    onCloseActivePort: () -> Unit,
    onRevokeWorkspaceAccess: () -> Unit,
    onPortReady: (Boolean) -> Unit,
    onDetectedSvgCanvas: (Boolean) -> Unit,
    onPageStarted: (String) -> Unit,
    onHistoryChanged: (canBack: Boolean, canForward: Boolean) -> Unit,
    onProgress: (Int) -> Unit,
    onTitle: (String) -> Unit,
    onFailed: (String?) -> Unit,
    onRefused: () -> Unit,
    onRendererCrashed: (String) -> Unit,
    onWebViewCreated: (WebView) -> Unit,
) {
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
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    settings.setGeolocationEnabled(false)
                    settings.mediaPlaybackRequiresUserGesture = true
                    if (Build.VERSION.SDK_INT >= 26) settings.safeBrowsingEnabled = true
                    val cookies = CookieManager.getInstance()
                    cookies.setAcceptThirdPartyCookies(this, false)
                    if (isolatedProcess) {
                        cookies.setAcceptCookie(!canvasMode)
                    }
                    setDownloadListener { _, _, _, _, _ -> onRefused() }
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            val next = request.url.toString()
                            val pinnedCanvasId = canvasIdRef.get()
                            if (pinnedCanvasId != null) {
                                return !(request.isForMainFrame && isCanvasUri(request.url) && BrowserUrls.parseCanvasId(request.url.encodedPath) == pinnedCanvasId)
                            }
                            if (isCanvasUri(request.url)) return true
                            if (isWorkspaceUri(request.url)) {
                                return workspaceRootRef.get() == null
                            }
                            if (!BrowserUrls.allowed(next, blockedPortsRef.get())) return true
                            if (request.isForMainFrame) {
                                onRevokeWorkspaceAccess()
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
                                    view.post { onDetectedSvgCanvas(isSvg) }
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
                            onCloseActivePort()
                            devTools.resetForNavigation()
                            if (!pageUrl.startsWith(BrowserUrls.WORKSPACE_ORIGIN)) {
                                onRevokeWorkspaceAccess()
                            }
                            onPageStarted(pageUrl)
                        }

                        override fun onPageFinished(view: WebView, pageUrl: String) {
                            onCloseActivePort()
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
                                    hostPort.setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
                                        override fun onMessage(port: WebMessagePort?, message: WebMessage?) {
                                            val payload = message?.data ?: return
                                            BrowserDevTools.handlePortMessage(payload, devTools)
                                        }
                                    })
                                    view.evaluateJavascript(BrowserDevTools.bootstrapScript(nonce)) {
                                        if (activePortRef.get() === hostPort) {
                                            runCatching {
                                                view.postWebMessage(
                                                    WebMessage("dsh-devtools-init:$nonce", arrayOf(pagePort)),
                                                    origin,
                                                )
                                            }.onSuccess {
                                                onPortReady(true)
                                                if (devTools.inspectMode) {
                                                    runCatching {
                                                        hostPort.postMessage(WebMessage("""{"cmd":"inspect","on":true}"""))
                                                    }
                                                }
                                            }.onFailure {
                                                runCatching { pagePort.close() }
                                                if (activePortRef.compareAndSet(hostPort, null)) {
                                                    onPortReady(false)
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
                            onHistoryChanged(view.canGoBack(), view.canGoForward())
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
                            if (request.isForMainFrame) onFailed(error.description?.toString().orEmpty())
                        }

                        override fun onRenderProcessGone(
                            view: WebView?,
                            detail: RenderProcessGoneDetail?,
                        ): Boolean {
                            onCloseActivePort()
                            onRendererCrashed(appContext.getString(R.string.br_renderer_crashed))
                            runCatching { (view?.parent as? ViewGroup)?.removeView(view) }
                            runCatching { view?.destroy() }
                            return true
                        }
                    }
                    webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(view: WebView, newProgress: Int) { onProgress(newProgress) }
                        override fun onReceivedTitle(view: WebView, t: String?) {
                            val clean = t?.trim().orEmpty()
                            onTitle(if (isSyntheticInternalTitle(clean)) "" else clean)
                        }
                        override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                            val cm = consoleMessage ?: return false
                            when (cm.messageLevel()) {
                                ConsoleMessage.MessageLevel.ERROR ->
                                    devTools.record(DevToolsLevel.ERROR, cm.message().orEmpty(), cm.sourceId().orEmpty(), cm.lineNumber())
                                ConsoleMessage.MessageLevel.WARNING ->
                                    devTools.record(DevToolsLevel.WARN, cm.message().orEmpty(), cm.sourceId().orEmpty(), cm.lineNumber())
                                else -> Unit
                            }
                            return false
                        }
                    }
                    onWebViewCreated(this)
                    loadUrl(initialUrl)
                }
            },
            onRelease = { view ->
                onCloseActivePort()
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

internal const val WORKSPACE_CSP =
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
