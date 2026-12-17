package com.dsh

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshIconButton
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshProgressBar
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTopBar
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
 * Встроенный браузер Дизайн-системы 2.0 (`15-4`, `41-2`, `54-1`):
 * страницы dev-сервера (`localhost`), HTTPS-сайты, файлы рабочей папки и Live Canvas.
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
    sideInspector: Boolean = false,
) {
    val c = Dsh.colors
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val focus = LocalFocusManager.current
    val devTools = remember(target) { DevToolsState() }
    val activePortRef = remember(target) { AtomicReference<WebMessagePort?>(null) }
    var portReady by remember(target) { mutableStateOf(false) }
    fun closeActivePort() {
        portReady = false
        val port = activePortRef.getAndSet(null) ?: return
        runCatching { port.postMessage(WebMessage("""{"cmd":"teardown"}""")) }
        runCatching { port.close() }
    }
    var url by remember(target) { mutableStateOf(target.url) }
    var field by remember(target) { mutableStateOf(shownAddress(target.url)) }
    var addressFocused by remember { mutableStateOf(false) }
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
                    runCatching { port.postMessage(WebMessage("""{"cmd":"inspect","on":false}""")) }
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
        refused = false
        failed = null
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

    fun reloadOrRetry() {
        failed = null
        if (rendererCrashed) {
            rendererCrashed = false
            renderGeneration += 1
        } else {
            webView?.reload()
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
                if (progress in 1..99) {
                    DshIconButton(DshGlyphs.X, stringResource(R.string.br_stop), tint = c.soft) { webView?.stopLoading() }
                } else {
                    DshIconButton(DshGlyphs.Redo, stringResource(R.string.br_reload), tint = c.soft) { reloadOrRetry() }
                }
                if (!workspace && !canvasMode) {
                    DshIconButton(DshGlyphs.Share, stringResource(R.string.br_external), tint = c.soft) {
                        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                    }
                }
            }
        }
        if (!canvasMode) {
            val desc = stringResource(R.string.br_address)
            val fieldShape = RoundedCornerShape(DshSpace.inputRadius)
            Row(
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .fillMaxWidth()
                    .heightIn(min = DshSpace.inputHeight)
                    .clip(fieldShape)
                    .background(c.low)
                    .border(if (addressFocused) 1.5.dp else 1.dp, if (addressFocused) c.accent else c.line, fieldShape)
                    .padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = if (url.startsWith("https://")) DshGlyphs.Lock else DshGlyphs.Globe,
                    contentDescription = null,
                    tint = c.muted,
                    modifier = Modifier.size(19.dp),
                )
                BasicTextField(
                    value = field,
                    onValueChange = { field = it },
                    singleLine = true,
                    textStyle = Dsh.type.body.copy(color = c.ink),
                    cursorBrush = SolidColor(c.accent),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go, autoCorrectEnabled = false),
                    keyboardActions = KeyboardActions(onGo = { go(field) }),
                    modifier = Modifier
                        .weight(1f)
                        .onFocusChanged { addressFocused = it.isFocused }
                        .semantics { contentDescription = desc },
                )
                if (addressFocused && field.isNotEmpty()) {
                    DshIconButton(
                        icon = DshGlyphs.X,
                        contentDescription = stringResource(com.dsh.core.designsystem.R.string.ds_clear),
                        tint = c.muted,
                        onClick = { field = "" },
                    )
                }
            }
        }
        val statusNote: Pair<String, DshNoteKind>? = when {
            refused -> stringResource(R.string.br_refused) to DshNoteKind.Warn
            canvasMode -> stringResource(R.string.br_note_canvas) to DshNoteKind.Neutral
            workspace -> stringResource(R.string.br_note_workspace) to DshNoteKind.Neutral
            local -> stringResource(R.string.br_note_local) to DshNoteKind.Neutral
            else -> null
        }
        if (statusNote != null) {
            DshNote(
                text = statusNote.first,
                kind = statusNote.second,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        if (progress in 1..99) {
            DshProgressBar(progress = progress / 100f, height = 3.dp)
        } else {
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        }

        val webContainer: @Composable (Modifier) -> Unit = { boxMod ->
            Box(boxMod.background(if (canvasMode) c.bg else Color.White)) {
                if (!rendererCrashed) {
                    BrowserWebViewHost(
                        target = target,
                        initialUrl = url,
                        renderGeneration = renderGeneration,
                        canvasMode = canvasMode,
                        isolatedProcess = isolatedProcess,
                        devTools = devTools,
                        activePortRef = activePortRef,
                        workspaceRootRef = workspaceRootRef,
                        canvasIdRef = canvasIdRef,
                        loadedSvgCanvasRef = loadedSvgCanvasRef,
                        skipDevToolsJsRef = skipDevToolsJsRef,
                        isDarkCanvasRef = isDarkCanvasRef,
                        blockedPortsRef = blockedPortsRef,
                        appContext = ctx,
                        onCloseActivePort = { closeActivePort() },
                        onRevokeWorkspaceAccess = { revokeWorkspaceAccess() },
                        onPortReady = { portReady = it },
                        onDetectedSvgCanvas = { detectedSvgCanvas = it },
                        onPageStarted = { pageUrl ->
                            url = pageUrl
                            field = shownAddress(pageUrl)
                            failed = null
                        },
                        onHistoryChanged = { back, fwd ->
                            canBack = back
                            canForward = fwd
                        },
                        onProgress = { progress = it },
                        onTitle = { title = it },
                        onFailed = { failed = it },
                        onRefused = { refused = true },
                        onRendererCrashed = { msg ->
                            rendererCrashed = true
                            webView = null
                            progress = 0
                            failed = msg
                        },
                        onWebViewCreated = { webView = it },
                    )
                }
                if (devTools.panelOpen) {
                    devTools.inspectedElement?.let { elem ->
                        BrowserInspectHighlightOverlay(element = elem)
                    }
                }
                if (devTools.inspectMode) {
                    DshNote(
                        text = stringResource(R.string.dt_inspect_hint),
                        kind = DshNoteKind.Info,
                        icon = DshGlyphs.Eye,
                        modifier = Modifier.align(Alignment.TopCenter).padding(12.dp),
                    )
                }
                failed?.let { reason ->
                    val failedTarget = when {
                        canvasMode -> stringResource(R.string.br_canvas_title)
                        workspace -> stringResource(R.string.br_sub_workspace)
                        else -> host.orEmpty()
                    }
                    Column(
                        Modifier
                            .fillMaxSize()
                            .background(c.bg)
                            .verticalScroll(rememberScrollState())
                            .padding(DshSpace.screenMargin),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        DshCircleBadge(size = 42.dp, bg = c.amberSoft, ink = c.warn) {
                            Icon(DshGlyphs.Alert, contentDescription = null, modifier = Modifier.size(20.dp))
                        }
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = stringResource(if (local) R.string.br_failed_local else R.string.br_failed, failedTarget),
                            style = Dsh.type.itemTitle,
                            color = c.ink,
                            textAlign = TextAlign.Center,
                        )
                        if (reason.isNotBlank()) {
                            Spacer(Modifier.height(10.dp))
                            DshBox(padding = 12.dp, modifier = Modifier.widthIn(max = 360.dp)) {
                                Text(
                                    text = reason,
                                    style = Dsh.type.code,
                                    color = c.soft,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                        Spacer(Modifier.height(18.dp))
                        DshButton(
                            text = stringResource(R.string.br_retry),
                            onClick = { reloadOrRetry() },
                            kind = DshButtonKind.Primary,
                            icon = DshGlyphs.Redo,
                            modifier = Modifier.widthIn(min = 180.dp),
                        )
                    }
                }
            }
        }

        if (sideInspector) {
            Row(Modifier.weight(1f).fillMaxWidth()) {
                webContainer(Modifier.weight(1f).fillMaxHeight())
                if (devTools.panelOpen) {
                    Box(Modifier.width(1.dp).fillMaxHeight().background(c.line))
                    DevToolsMiniPanel(
                        pageUrl = url,
                        state = devTools,
                        onSendToChat = onSendToChat,
                        onClose = { devTools.panelOpen = false },
                        sideDocked = true,
                        modifier = Modifier.width(338.dp).fillMaxHeight(),
                    )
                }
            }
        } else {
            webContainer(Modifier.weight(1f).fillMaxWidth())
            if (devTools.panelOpen) {
                DevToolsMiniPanel(
                    pageUrl = url,
                    state = devTools,
                    onSendToChat = onSendToChat,
                    onClose = { devTools.panelOpen = false },
                    sideDocked = false,
                    applyNavBarPadding = false,
                )
            }
        }

        val canInspect = portReady && !skipDevToolsJs && !detectedSvgCanvas && BrowserDevTools.trustedTargetOriginString(url) != null
        Row(
            Modifier
                .fillMaxWidth()
                .background(c.bg)
                .drawBehind { drawRect(c.line, size = Size(size.width, 1.dp.toPx())) }
                .navigationBarsPadding()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!canvasMode) {
                DshIconButton(DshGlyphs.Left, stringResource(R.string.br_back), tint = c.soft, enabled = canBack) { webView?.goBack() }
                DshIconButton(DshGlyphs.Right, stringResource(R.string.br_forward), tint = c.soft, enabled = canForward) { webView?.goForward() }
                val copied = stringResource(R.string.br_copied)
                DshIconButton(DshGlyphs.Copy, stringResource(R.string.br_copy), tint = c.soft) {
                    val toCopy = if (workspace) shownAddress(url) else url
                    clipboard.setText(AnnotatedString(toCopy))
                    Toast.makeText(ctx, copied, Toast.LENGTH_SHORT).show()
                }
            }
            DshIconButton(
                icon = DshGlyphs.Eye,
                contentDescription = stringResource(R.string.dt_inspect),
                tint = if (devTools.inspectMode) c.accent else c.soft,
                enabled = canInspect,
            ) {
                val next = !devTools.inspectMode
                devTools.inspectMode = next
                val port = activePortRef.get()
                if (port != null) {
                    runCatching { port.postMessage(WebMessage("""{"cmd":"inspect","on":$next}""")) }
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
