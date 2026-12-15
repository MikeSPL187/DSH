package com.dsh

import android.annotation.SuppressLint
import android.os.Build
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshFlatRows
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshIconButton
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshRow2
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTabs
import com.dsh.core.designsystem.dshHideBehindOverlay
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.InputStream

/**
 * Диагностика Node.js (Chrome DevTools) в Дизайн-системе 2.0 (`41-3`):
 * реальное состояние подключения (`127.0.0.1:<port>`), вкладки `DevTools / Состояние`,
 * безопасный OkHttp `CookieJar` прокси и чистое отключение/переподключение WebView.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun NodeJsDevToolsPane(modifier: Modifier = Modifier) {
    val c = Dsh.colors
    val context = LocalContext.current
    val app = context.applicationContext as? DshApplication
    val port = app?.localHostPort ?: 0
    var reloadKey by remember { mutableIntStateOf(0) }
    var renderGeneration by remember { mutableIntStateOf(0) }
    var crashCount by remember { mutableIntStateOf(0) }
    var renderCrashed by remember { mutableStateOf(false) }
    var disconnected by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableIntStateOf(0) }

    val connected = port > 0 && !disconnected
    val endpointUrl = remember(port, reloadKey) {
        if (port > 0) "http://127.0.0.1:$port/inspector/devtools/devtools_app.html?disableLocaleInfoBar=true" else ""
    }

    Column(
        modifier = modifier.fillMaxWidth().padding(bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                Box(
                    Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (connected) c.ok else c.muted),
                )
                Text(
                    text = stringResource(if (connected) R.string.inspector_connected else R.string.inspector_disconnected),
                    style = Dsh.type.callout.copy(fontWeight = FontWeight.SemiBold),
                    color = if (connected) c.ok else c.muted,
                )
                if (port > 0) {
                    Text(
                        text = "127.0.0.1:$port",
                        style = Dsh.type.code,
                        color = c.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            DshIconButton(
                icon = DshGlyphs.Redo,
                contentDescription = stringResource(R.string.inspector_reload),
                tint = c.soft,
                enabled = port > 0,
                onClick = {
                    disconnected = false
                    crashCount = 0
                    renderCrashed = false
                    reloadKey += 1
                },
            )
        }

        DshTabs(
            tabs = listOf(
                stringResource(R.string.inspector_tab_devtools),
                stringResource(R.string.inspector_tab_status),
            ),
            selectedIndex = selectedTab,
            onSelect = { selectedTab = it },
            scrollable = false,
        )

        Box(Modifier.weight(1f).fillMaxWidth()) {
            val frameShape = RoundedCornerShape(DshSpace.cardRadius)
            when {
                port <= 0 || disconnected -> Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(frameShape)
                        .background(c.low)
                        .padding(DshSpace.screenMargin),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    DshCircleBadge(size = 42.dp, bg = c.blueSoft, ink = c.accent) {
                        Icon(DshGlyphs.Server, contentDescription = null, modifier = Modifier.size(20.dp))
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = stringResource(if (port <= 0) R.string.inspector_host_not_running else R.string.inspector_disconnected),
                        style = Dsh.type.body,
                        color = c.soft,
                        textAlign = TextAlign.Center,
                    )
                }
                renderCrashed -> Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    DshNote(
                        text = stringResource(R.string.br_renderer_crashed),
                        kind = DshNoteKind.Danger,
                    )
                    DshButton(
                        text = stringResource(R.string.inspector_reload),
                        onClick = {
                            crashCount = 0
                            renderCrashed = false
                            renderGeneration += 1
                        },
                        kind = DshButtonKind.Primary,
                        icon = DshGlyphs.Redo,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                else -> {
                    key(port, reloadKey, renderGeneration) {
                        AndroidView(
                            modifier = Modifier
                                .fillMaxSize()
                                .dshHideBehindOverlay(selectedTab == 1)
                                .clip(frameShape)
                                .border(1.dp, c.line, frameShape),
                            factory = { viewContext ->
                                WebView(viewContext).apply {
                                    settings.javaScriptEnabled = true
                                    settings.domStorageEnabled = true
                                    settings.allowFileAccess = false
                                    settings.allowContentAccess = false
                                    @Suppress("DEPRECATION")
                                    settings.allowFileAccessFromFileURLs = false
                                    @Suppress("DEPRECATION")
                                    settings.allowUniversalAccessFromFileURLs = false
                                    settings.setGeolocationEnabled(false)
                                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                    if (Build.VERSION.SDK_INT >= 26) settings.safeBrowsingEnabled = true
                                    setDownloadListener { _, _, _, _, _ -> }
                                    webViewClient = object : WebViewClient() {
                                        private fun isAllowedTarget(uri: android.net.Uri?): Boolean {
                                            if (uri == null || uri.userInfo != null) return false
                                            val effectivePort = if (uri.port != -1) uri.port else 80
                                            return uri.scheme == "http" && uri.host == "127.0.0.1" && effectivePort == port
                                        }

                                        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                            return !isAllowedTarget(request?.url)
                                        }

                                        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                                            val req = request ?: return forbiddenDevToolsResponse()
                                            val reqUrl = req.url?.toString().orEmpty()
                                            if (reqUrl == "about:blank") return null
                                            val lower = reqUrl.lowercase()
                                            if (!req.isForMainFrame && (lower.startsWith("data:") || lower.startsWith("blob:"))) {
                                                return null
                                            }
                                            if (!isAllowedTarget(req.url)) {
                                                return forbiddenDevToolsResponse()
                                            }
                                            val client = app?.okHttpClient ?: return null
                                            if (!req.method.equals("GET", ignoreCase = true)) {
                                                return null
                                            }
                                            val okReq = runCatching {
                                                val builder = Request.Builder().url(reqUrl)
                                                req.requestHeaders?.forEach { (k, v) ->
                                                    if (!k.equals("Cookie", ignoreCase = true) && !k.equals("Host", ignoreCase = true)) {
                                                        runCatching { builder.header(k, v) }
                                                    }
                                                }
                                                builder.build()
                                            }.getOrNull() ?: return forbiddenDevToolsResponse()
                                            val response = runCatching { client.newCall(okReq).execute() }.getOrNull()
                                                ?: return WebResourceResponse(
                                                    "text/plain",
                                                    "utf-8",
                                                    502,
                                                    "Bad Gateway",
                                                    mapOf("X-Content-Type-Options" to "nosniff"),
                                                    ByteArrayInputStream(ByteArray(0)),
                                                )
                                            val contentType = response.header("Content-Type") ?: "application/octet-stream"
                                            val mimeType = contentType.substringBefore(';').trim().ifEmpty { "application/octet-stream" }
                                            val charset = contentType.substringAfter("charset=", "").substringBefore(';').trim().ifEmpty { null }
                                            val headers = linkedMapOf<String, String>()
                                            for (i in 0 until response.headers.size) {
                                                val name = response.headers.name(i)
                                                if (!name.equals("Set-Cookie", ignoreCase = true)) {
                                                    headers[name] = response.headers.value(i)
                                                }
                                            }
                                            val body = response.body
                                            val stream: InputStream = if (body != null) {
                                                object : FilterInputStream(body.byteStream()) {
                                                    override fun close() {
                                                        try {
                                                            super.close()
                                                        } finally {
                                                            response.close()
                                                        }
                                                    }
                                                }
                                            } else {
                                                response.close()
                                                ByteArrayInputStream(ByteArray(0))
                                            }
                                            val code = response.code.coerceIn(100, 599)
                                            val reason = response.message.ifBlank { if (code in 200..299) "OK" else "Error" }
                                            return WebResourceResponse(mimeType, charset, code, reason, headers, stream)
                                        }

                                        override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                                            runCatching { (view?.parent as? ViewGroup)?.removeView(view) }
                                            runCatching { view?.destroy() }
                                            crashCount += 1
                                            if (crashCount <= 2) {
                                                renderGeneration += 1
                                            } else {
                                                renderCrashed = true
                                            }
                                            return true
                                        }
                                    }
                                    loadUrl(endpointUrl)
                                }
                            },
                            onRelease = { view ->
                                runCatching {
                                    view.stopLoading()
                                    view.loadUrl("about:blank")
                                    view.destroy()
                                }
                            },
                        )
                    }
                }
            }
            if (selectedTab == 1) {
                NodeJsDevToolsStatusTab(
                    port = port,
                    connected = connected,
                    endpointUrl = endpointUrl,
                    crashCount = crashCount,
                    modifier = Modifier
                        .fillMaxSize()
                        .background(c.bg)
                        .pointerInput(Unit) {},
                )
            }
        }

        if (port > 0) {
            DshButton(
                text = stringResource(if (disconnected) R.string.inspector_reconnect else R.string.inspector_disconnect),
                onClick = {
                    if (disconnected) {
                        disconnected = false
                        renderCrashed = false
                        reloadKey += 1
                    } else {
                        disconnected = true
                    }
                },
                kind = DshButtonKind.Ghost,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun NodeJsDevToolsStatusTab(
    port: Int,
    connected: Boolean,
    endpointUrl: String,
    crashCount: Int,
    modifier: Modifier = Modifier,
) {
    val portLabel = stringResource(R.string.inspector_status_port)
    val phaseLabel = stringResource(R.string.inspector_status_phase)
    val endpointLabel = stringResource(R.string.inspector_status_endpoint)
    val crashesLabel = stringResource(R.string.inspector_status_crashes)
    val phaseText = stringResource(if (connected) R.string.inspector_connected else R.string.inspector_disconnected)
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        DshBox(padding = 14.dp) {
            DshFlatRows {
                row {
                    DshRow2(
                        title = phaseLabel,
                        icon = DshGlyphs.Activity,
                        trailingText = phaseText,
                        dense = true,
                    )
                }
                row {
                    DshRow2(
                        title = portLabel,
                        icon = DshGlyphs.Server,
                        trailingText = if (port > 0) port.toString() else "—",
                        dense = true,
                    )
                }
                row {
                    DshRow2(
                        title = endpointLabel,
                        icon = DshGlyphs.Globe,
                        trailingText = endpointUrl.substringBefore('?').ifBlank { "—" },
                        dense = true,
                    )
                }
                row {
                    DshRow2(
                        title = crashesLabel,
                        icon = DshGlyphs.Alert,
                        trailingText = crashCount.toString(),
                        dense = true,
                    )
                }
            }
        }
        DshNote(
            text = stringResource(R.string.inspector_status_note),
            kind = DshNoteKind.Neutral,
        )
    }
}

private fun forbiddenDevToolsResponse(): WebResourceResponse = WebResourceResponse(
    "text/plain",
    "utf-8",
    403,
    "Forbidden",
    mapOf("X-Content-Type-Options" to "nosniff"),
    ByteArrayInputStream(ByteArray(0)),
)
