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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.dsh.core.designsystem.LocalDshPanelColors
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.InputStream

/**
 * Диагностика NodeJS (Chrome DevTools) в «Инструментах разработчика».
 *
 * Плагин `experimental-inspector` встраивает chrome-devtools-frontend в iframe `shell.bottom`
 * и проксирует CDP через Host. Нативного аналога нет, поэтому так же:
 * WebView загружает тот же фронтенд DevTools (у Host —
 * `/inspector/devtools/devtools_app.html`), cookie сессии передаются в WebView.
 *
 * Вход — вкладка в панели отладки (диагностика сессии), а не страница плагина:
 * на телефоне нет нижней панели по Ctrl/Cmd+Shift+.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun NodeJsDevToolsPane() {
    val colors = LocalDshPanelColors.current
    val context = LocalContext.current
    val app = context.applicationContext as? DshApplication
    val port = app?.localHostPort ?: 0
    var reloadKey by remember { mutableIntStateOf(0) }
    var renderGeneration by remember { mutableIntStateOf(0) }
    var crashCount by remember { mutableIntStateOf(0) }
    var renderCrashed by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.inspector_node_diagnostics), color = colors.labelPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text(
                    text = stringResource(R.string.inspector_devtools_hint),
                    color = colors.labelTertiary,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(9.dp))
                    .background(colors.bgModulePlatform)
                    .border(0.5.dp, colors.borderL2, RoundedCornerShape(9.dp))
                    .clickable {
                        crashCount = 0
                        renderCrashed = false
                        reloadKey += 1
                    }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(stringResource(R.string.inspector_reload), color = colors.labelSecondary, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(8.dp))
        when {
            port <= 0 -> Text(
                text = stringResource(R.string.inspector_host_not_running),
                color = colors.labelTertiary,
                fontSize = 12.5.sp,
            )
            renderCrashed -> Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(420.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.bgModulePlatform)
                    .border(0.5.dp, colors.borderL2, RoundedCornerShape(10.dp))
                    .clickable {
                        crashCount = 0
                        renderCrashed = false
                        renderGeneration += 1
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(R.string.inspector_reload),
                    color = colors.labelSecondary,
                    fontSize = 13.sp,
                )
            }
            else -> {
                val url = remember(port, reloadKey) {
                    "http://127.0.0.1:$port/inspector/devtools/devtools_app.html?disableLocaleInfoBar=true"
                }
                key(port, reloadKey, renderGeneration) {
                    AndroidView(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(420.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .border(0.5.dp, colors.borderL2, RoundedCornerShape(10.dp)),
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
                                // Разрешаем только целевой локальный origin (127.0.0.1:<port>) и не выставляем
                                // глобальные cookie на 127.0.0.1 в CookieManager: GET-запросы к Host идут через
                                // изолированный okHttpClient приложения с его CookieJar.
                                webViewClient = object : WebViewClient() {
                                    private fun isAllowedTarget(uri: android.net.Uri?): Boolean {
                                        if (uri == null) return false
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
                                        val okReqBuilder = Request.Builder().url(reqUrl)
                                        req.requestHeaders?.forEach { (k, v) ->
                                            if (!k.equals("Cookie", ignoreCase = true) && !k.equals("Host", ignoreCase = true)) {
                                                okReqBuilder.header(k, v)
                                            }
                                        }
                                        val response = runCatching { client.newCall(okReqBuilder.build()).execute() }.getOrNull()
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
                                            // Не сохраняем Set-Cookie в глобальный CookieManager WebView.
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
                                loadUrl(url)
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
