package com.dsh

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshDark
import com.dsh.core.designsystem.DshDarkHighContrast
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshIconButton
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.LocalDshColors
import com.dsh.core.designsystem.LocalHighContrast
import com.dsh.core.designsystem.dshHideBehindOverlay
import com.dsh.core.designsystem.kit.SBar
import com.dsh.core.designsystem.kit.ToastHost
import com.dsh.core.designsystem.kit.ToastState
import com.dsh.terminal.TermBlock
import com.dsh.terminal.TermModel
import com.dsh.terminal.TermPaste
import kotlinx.coroutines.delay

/** Вкладка `.tab`: одна оболочка Host. */
data class TermTab(val id: String, val title: String, val live: Boolean)

/** Что показывать в окне вывода, пока нет блоков (или поверх них — закрытие). */
enum class TermStatus { Connecting, Ready, NoSession, Unavailable, Closed }

/**
 * Экран «Терминал» Дизайн-системы 2.0 (`01-4`, `22-1..23-4`, `53-1`, `59-1`, `59-2`):
 * тёмное пространство `#14171F` в обеих темах, плоские вкладки `.tab`, блоки команд,
 * реальный скрытый ввод `59-2` на `ProtectedTextField`, лист настроек `22-4` и спецклавиши `.chip`.
 */
@Composable
fun TerminalScreen(
    tabs: List<TermTab>,
    activeId: String?,
    model: TermModel?,
    status: TermStatus,
    subtitle: String?,
    connected: Boolean,
    writable: Boolean,
    history: List<String>,
    fontSize: Float,
    toast: ToastState,
    onBack: (() -> Unit)?,
    onFont: () -> Unit,
    onClear: () -> Unit,
    onSelectTab: (String) -> Unit,
    onAddTab: () -> Unit,
    onCloseTab: (String) -> Unit,
    onRun: (String) -> Unit,
    onStdin: (String) -> Unit,
    onRaw: (String) -> Unit,
    onExplain: (TermBlock) -> Unit,
    onCopy: (TermBlock) -> Unit,
    onRetryStatus: () -> Unit,
    onResize: (cols: Int, rows: Int) -> Unit,
    modifier: Modifier = Modifier,
    prefill: String? = null,
    onPrefilled: () -> Unit = {},
    applyStatusBarPadding: Boolean = (onBack != null),
    wordWrap: Boolean = true,
    onWordWrapChange: ((Boolean) -> Unit)? = null,
    showKeysRow: Boolean = true,
    onShowKeysRowChange: ((Boolean) -> Unit)? = null,
    onFontChange: ((Float) -> Unit)? = null,
    onClearHistory: (() -> Unit)? = null,
    onRunSecret: ((String) -> Unit)? = null,
    onSendToChat: ((String) -> Unit)? = null,
    activeJobsCount: Int = 0,
    onOpenJobs: (() -> Unit)? = null,
    wideIdeMode: Boolean = false,
) {
    val outer = Dsh.colors
    val highContrast = LocalHighContrast.current
    val terminalColors = remember(outer.termBg, highContrast) {
        if (highContrast) {
            DshDarkHighContrast.copy(bg = outer.termBg, s1 = outer.termBg)
        } else {
            DshDark.copy(bg = outer.termBg, s1 = outer.termBg)
        }
    }
    val view = LocalView.current
    val latestIsDark by rememberUpdatedState(outer.isDark)
    val screenLocked = com.dsh.core.designsystem.LocalScreenLocked.current
    DisposableEffect(view, applyStatusBarPadding, outer.isDark, screenLocked) {
        if (applyStatusBarPadding && !screenLocked) {
            val controller = runCatching {
                findHostActivity(view.context)?.window?.let { WindowCompat.getInsetsController(it, view) }
            }.getOrNull()
            runCatching {
                controller?.isAppearanceLightStatusBars = false
                controller?.isAppearanceLightNavigationBars = false
            }
            onDispose {
                runCatching {
                    controller?.isAppearanceLightStatusBars = !latestIsDark
                    controller?.isAppearanceLightNavigationBars = !latestIsDark
                }
            }
        } else {
            onDispose { }
        }
    }

    CompositionLocalProvider(LocalDshColors provides terminalColors) {
        val c = Dsh.colors
        val tabKey = activeId.orEmpty()
        val latestTabKey by rememberUpdatedState(tabKey)
        val draftsByTab = remember { mutableStateMapOf<String, TabInputDraft>() }
        var prevTabKey by remember { mutableStateOf(tabKey) }
        LaunchedEffect(tabKey) {
            if (prevTabKey != tabKey) {
                draftsByTab[prevTabKey]?.let { old ->
                    if (old.secretRevealed) draftsByTab[prevTabKey] = old.copy(secretRevealed = false)
                }
                prevTabKey = tabKey
            }
        }
        LaunchedEffect(tabs) {
            val validKeys = tabs.mapTo(HashSet()) { it.id } + ""
            draftsByTab.keys.retainAll(validKeys)
        }
        fun currentDraft(): TabInputDraft = draftsByTab[latestTabKey] ?: TabInputDraft()
        val draft = draftsByTab[tabKey] ?: TabInputDraft()
        fun updateDraft(transform: (TabInputDraft) -> TabInputDraft) {
            val key = latestTabKey
            draftsByTab[key] = transform(draftsByTab[key] ?: TabInputDraft())
        }

        var localWordWrap by remember(wordWrap) { mutableStateOf(wordWrap) }
        var localShowKeysRow by remember(showKeysRow) { mutableStateOf(showKeysRow) }
        val effectiveWordWrap = if (onWordWrapChange != null) wordWrap else localWordWrap
        val effectiveShowKeysRow = if (onShowKeysRowChange != null) showKeysRow else localShowKeysRow

        var settingsOpen by remember { mutableStateOf(false) }
        var termCols by remember { mutableIntStateOf(80) }
        var termRows by remember { mutableIntStateOf(24) }
        var lastPasteConfirm by remember { mutableStateOf<String?>(null) }
        if (draft.pasteConfirm != null) lastPasteConfirm = draft.pasteConfirm
        LaunchedEffect(draft.pasteConfirm) {
            if (draft.pasteConfirm == null && lastPasteConfirm != null) {
                delay(500)
                lastPasteConfirm = null
            }
        }
        var tabMenu by remember { mutableStateOf<Pair<TermTab, Int>?>(null) }
        var lastTabMenu by remember { mutableStateOf<Pair<TermTab, Int>?>(null) }
        if (tabMenu != null) lastTabMenu = tabMenu

        val busy = model?.live != null
        val ptySecret = model?.maskInput == true
        val effectiveSecretInput = ptySecret || draft.manualSecretInput
        var wasSecretInput by remember(tabKey) { mutableStateOf(effectiveSecretInput) }
        LaunchedEffect(tabKey, effectiveSecretInput) {
            if (wasSecretInput && !effectiveSecretInput) {
                updateDraft { it.copy(input = TextFieldValue(""), secretRevealed = false, manualSecretInput = false) }
            }
            wasSecretInput = effectiveSecretInput
        }
        val canType = writable && status == TermStatus.Ready
        val canRetry = canType && !busy

        val latestBusy by rememberUpdatedState(busy)
        val latestSecretInput by rememberUpdatedState(effectiveSecretInput)
        val latestHistory by rememberUpdatedState(history)
        val latestOnRun by rememberUpdatedState(onRun)
        val latestOnRunSecret by rememberUpdatedState(onRunSecret)
        val latestOnStdin by rememberUpdatedState(onStdin)
        val latestOnRaw by rememberUpdatedState(onRaw)
        val latestOnClear by rememberUpdatedState(onClear)

        fun setInput(t: String) { updateDraft { it.copy(input = TextFieldValue(t, TextRange(t.length))) } }
        val prefillHint = stringResource(R.string.tm_prefilled)
        LaunchedEffect(prefill, activeId) {
            if (prefill != null && activeId != null) {
                setInput(prefill.trimEnd('\n'))
                toast.show(prefillHint)
                onPrefilled()
            }
        }
        fun recallBy(d: Int) {
            val hist = latestHistory
            if (latestSecretInput || hist.isEmpty()) return
            val cur = currentDraft()
            val nextRecall = (cur.recall + d).coerceIn(-1, hist.lastIndex)
            val nextText = if (nextRecall < 0) "" else hist[hist.lastIndex - nextRecall]
            updateDraft { it.copy(recall = nextRecall, input = TextFieldValue(nextText, TextRange(nextText.length))) }
        }
        fun send(t: String) {
            when {
                latestBusy && t.isEmpty() -> { latestOnRaw("\u0003"); toast.show("^C") }
                latestBusy -> latestOnStdin(t)
                t.isBlank() -> return
                latestSecretInput -> (latestOnRunSecret ?: latestOnRun).invoke(t)
                else -> latestOnRun(t)
            }
            updateDraft { it.copy(input = TextFieldValue(""), recall = -1, manualSecretInput = false, secretRevealed = false) }
        }
        fun submit() {
            val t = currentDraft().input.text
            if (TermPaste.needsConfirm(t)) {
                updateDraft { it.copy(pasteConfirm = t) }
                return
            }
            send(TermPaste.clean(t))
        }
        fun typed(v: TextFieldValue) {
            val cur = currentDraft()
            val curText = cur.input.text
            val added = if (v.text.length == curText.length + 1 && v.text.startsWith(curText)) v.text.last() else null
            if (added != null && (cur.ctrl || cur.alt)) {
                if (cur.ctrl) {
                    when (added.lowercaseChar()) {
                        'c', 'с' -> { latestOnRaw("\u0003"); toast.show("^C") }
                        'l', 'д' -> latestOnClear()
                        else -> {
                            val ch = added.lowercaseChar()
                            if (ch in 'a'..'z') latestOnRaw(((ch - 'a') + 1).toChar().toString())
                        }
                    }
                    updateDraft { it.copy(ctrl = false) }
                } else {
                    latestOnRaw("\u001b$added")
                    updateDraft { it.copy(alt = false) }
                }
                return
            }
            updateDraft { it.copy(input = v) }
        }

        val activeTabIdx = tabs.indexOfFirst { it.id == activeId }.coerceAtLeast(0)
        val activeTab = tabs.getOrNull(activeTabIdx)
        val overlayOpen = draft.pasteConfirm != null || tabMenu != null || settingsOpen

        Box(modifier.fillMaxSize().background(c.bg)) {
            Column(
                Modifier
                    .fillMaxSize()
                    .imePadding()
                    .dshHideBehindOverlay(overlayOpen),
            ) {
                Box(if (applyStatusBarPadding) Modifier else Modifier.consumeWindowInsets(WindowInsets.statusBars)) {
                    SBar(
                        title = stringResource(R.string.tm_title),
                        subtitle = subtitle,
                        onBack = onBack,
                        backDescription = stringResource(R.string.action_back),
                        live = connected,
                    ) {
                        DshIconButton(
                            icon = DshGlyphs.Lock,
                            contentDescription = stringResource(R.string.tm_secret_mode_toggle),
                            tint = if (effectiveSecretInput) c.accent else c.soft,
                            enabled = !ptySecret && canType,
                            onClick = {
                                updateDraft { d ->
                                    val next = !d.manualSecretInput
                                    if (next) {
                                        d.copy(manualSecretInput = true)
                                    } else {
                                        d.copy(input = TextFieldValue(""), manualSecretInput = false, secretRevealed = false)
                                    }
                                }
                            },
                        )
                        if (onOpenJobs != null && activeJobsCount > 0) {
                            DshIconButton(
                                icon = DshGlyphs.Activity,
                                contentDescription = stringResource(R.string.jobs_title),
                                tint = c.accent,
                                onClick = onOpenJobs,
                            )
                        }
                        DshIconButton(
                            icon = DshGlyphs.Sliders,
                            contentDescription = stringResource(R.string.tm_settings_title),
                            tint = c.soft,
                            onClick = { settingsOpen = true },
                        )
                        DshIconButton(
                            icon = DshGlyphs.Trash,
                            contentDescription = stringResource(R.string.tm_clear),
                            tint = c.soft,
                            onClick = onClear,
                        )
                    }
                }
                TerminalTabsBar(
                    tabs = tabs,
                    activeId = activeId,
                    status = status,
                    onSelectTab = onSelectTab,
                    onAddTab = onAddTab,
                    onRequestCloseTab = { tab, idx -> tabMenu = tab to idx },
                )
                TermOutput(
                    model = model,
                    status = status,
                    fontSize = fontSize,
                    wordWrap = effectiveWordWrap,
                    history = history,
                    canType = canType,
                    canRetry = canRetry,
                    secretInput = effectiveSecretInput,
                    onExplain = onExplain,
                    onCopy = onCopy,
                    onRun = { setInput(it) },
                    onRetry = onRun,
                    onRetryStatus = onRetryStatus,
                    onSendToChat = onSendToChat,
                    onResize = { cols, rows ->
                        termCols = cols
                        termRows = rows
                        onResize(cols, rows)
                    },
                    modifier = Modifier.weight(1f).clipToBounds(),
                )
                Column(
                    Modifier
                        .fillMaxWidth()
                        .then(if (!wideIdeMode) Modifier.navigationBarsPadding() else Modifier)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    val liveBlock = model?.live
                    if (liveBlock != null && !effectiveSecretInput) {
                        TermRunningBar(block = liveBlock) {
                            onRaw("\u0003")
                            toast.show("^C")
                        }
                    }
                    if (!effectiveSecretInput) {
                        val sugg = listOf("help") + history.asReversed().distinct().filter { it != "help" }.take(4)
                        Row(
                            Modifier.fillMaxWidth().padding(top = 6.dp).horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            sugg.forEach { s ->
                                Box(
                                    Modifier
                                        .heightIn(min = 48.dp)
                                        .widthIn(max = 220.dp)
                                        .clip(RoundedCornerShape(DshSpace.chipRadius))
                                        .background(c.low)
                                        .border(1.dp, c.line, RoundedCornerShape(DshSpace.chipRadius))
                                        .clickable(enabled = canType, role = Role.Button) { setInput(s) }
                                        .padding(horizontal = 10.dp)
                                        .alpha(if (canType) 1f else 0.5f),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(s, style = mono(12.sp, FontWeight.Normal), color = c.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                    val placeholderRes = when {
                        !(writable || status != TermStatus.Ready) -> R.string.tm_placeholder_ro
                        effectiveSecretInput -> R.string.tm_placeholder_secret
                        else -> R.string.tm_placeholder
                    }
                    if (effectiveSecretInput) {
                        TerminalSecretInputDock(
                            inputText = draft.input.text,
                            revealed = draft.secretRevealed,
                            canType = canType,
                            busy = busy,
                            canExitManual = draft.manualSecretInput && !ptySecret,
                            placeholderRes = placeholderRes,
                            onSecretValueChange = { next -> typed(TextFieldValue(next, TextRange(next.length))) },
                            onToggleReveal = { updateDraft { it.copy(secretRevealed = !it.secretRevealed) } },
                            onExitManual = { updateDraft { it.copy(input = TextFieldValue(""), manualSecretInput = false, secretRevealed = false) } },
                            onSubmit = { submit() },
                        )
                    } else {
                        TerminalCommandInputDock(
                            input = draft.input,
                            canType = canType,
                            busy = busy,
                            placeholderRes = placeholderRes,
                            onValueChange = { typed(it) },
                            onSubmit = { submit() },
                        )
                    }
                    if (effectiveShowKeysRow) {
                        TerminalKeysRow(
                            ctrl = draft.ctrl,
                            alt = draft.alt,
                            canType = canType,
                            busy = busy,
                            secretInput = effectiveSecretInput,
                            onEsc = { if (currentDraft().input.text.isEmpty() && busy) onRaw("\u001b") else setInput("") },
                            onCtrl = { updateDraft { d -> val n = !d.ctrl; d.copy(ctrl = n, alt = if (n) false else d.alt) } },
                            onAlt = { updateDraft { d -> val n = !d.alt; d.copy(alt = n, ctrl = if (n) false else d.ctrl) } },
                            onTab = {
                                if (effectiveSecretInput) {
                                    if (busy) onRaw("\t")
                                } else {
                                    val v = currentDraft().input.text
                                    history.asReversed().firstOrNull { it.startsWith(v) && it != v && v.isNotEmpty() }?.let { setInput(it) }
                                        ?: if (busy) onRaw("\t") else Unit
                                }
                            },
                            onUp = { if (busy && (currentDraft().input.text.isEmpty() || effectiveSecretInput)) onRaw("\u001b[A") else recallBy(1) },
                            onDown = { if (busy && (currentDraft().input.text.isEmpty() || effectiveSecretInput)) onRaw("\u001b[B") else recallBy(-1) },
                            onEnter = { submit() },
                            onInsertChar = { k ->
                                val curIn = currentDraft().input
                                val t = curIn.text.substring(0, curIn.selection.min) + k + curIn.text.substring(curIn.selection.max)
                                updateDraft { it.copy(input = TextFieldValue(t, TextRange(curIn.selection.min + 1))) }
                            },
                        )
                    }
                }
                if (wideIdeMode) {
                    TermWideIdeFooter(
                        connected = connected,
                        activeTitle = activeTab?.title.orEmpty(),
                        cwd = model?.cwd,
                        cols = termCols,
                        rows = termRows,
                    )
                }
            }
            ToastHost(toast, Modifier.imePadding())
            TerminalPasteConfirmSheet(
                visible = draft.pasteConfirm != null,
                pasteText = draft.pasteConfirm ?: lastPasteConfirm,
                secretInput = effectiveSecretInput,
                activeTabLabel = activeTab?.let { "${it.title} · ${activeTabIdx + 1}" },
                onDismiss = { updateDraft { it.copy(pasteConfirm = null) } },
                onConfirm = {
                    val t = currentDraft().pasteConfirm
                    updateDraft { it.copy(pasteConfirm = null) }
                    if (t != null) send(TermPaste.clean(t))
                },
            )
            TerminalSettingsSheet(
                visible = settingsOpen,
                fontSize = fontSize,
                wordWrap = effectiveWordWrap,
                showKeysRow = effectiveShowKeysRow,
                history = history,
                onFontChange = { next ->
                    if (onFontChange != null) onFontChange(next) else onFont()
                },
                onWordWrapChange = { next ->
                    localWordWrap = next
                    onWordWrapChange?.invoke(next)
                },
                onShowKeysRowChange = { next ->
                    localShowKeysRow = next
                    onShowKeysRowChange?.invoke(next)
                },
                onSelectHistory = { cmd -> setInput(cmd) },
                onClearHistory = onClearHistory,
                onDismiss = { settingsOpen = false },
            )
            val shownTabPair = tabMenu ?: lastTabMenu
            TerminalCloseTabSheet(
                visible = tabMenu != null,
                tabTitle = shownTabPair?.let { "${it.first.title} ${it.second + 1}" }.orEmpty(),
                subtitle = subtitle,
                onDismiss = { tabMenu = null },
                onConfirmClose = {
                    tabMenu?.first?.let { onCloseTab(it.id) }
                    tabMenu = null
                },
            )
        }
    }
}

@Composable
private fun TermOutput(
    model: TermModel?,
    status: TermStatus,
    fontSize: Float,
    wordWrap: Boolean,
    history: List<String>,
    canType: Boolean,
    canRetry: Boolean,
    secretInput: Boolean,
    onExplain: (TermBlock) -> Unit,
    onCopy: (TermBlock) -> Unit,
    onRun: (String) -> Unit,
    onRetry: (String) -> Unit,
    onRetryStatus: () -> Unit,
    onSendToChat: ((String) -> Unit)?,
    onResize: (Int, Int) -> Unit,
    modifier: Modifier,
) {
    val c = Dsh.colors
    val blocks = model?.blocks.orEmpty()
    val list = key(model?.id) { rememberLazyListState() }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(modifier.fillMaxWidth().background(c.termBg)) {
        val charW = remember(fontSize, density) { measurer.measure("0000000000", mono(fontSize.sp, FontWeight.Normal)).size.width / 10f }
        val cols = with(density) { ((maxWidth - 28.dp).toPx() / charW).toInt().coerceIn(20, 300) }
        val rows = with(density) { (maxHeight.toPx() / (fontSize.sp.toPx() * 1.6f)).toInt().coerceIn(5, 200) }
        LaunchedEffect(cols, rows) { onResize(cols, rows) }
        var atEnd by remember(model?.id) { mutableStateOf(true) }
        LaunchedEffect(list) {
            snapshotFlow { list.isScrollInProgress to list.canScrollForward }.collect { (scrolling, more) -> if (scrolling) atEnd = !more }
        }
        val tail = blocks.lastOrNull()
        LaunchedEffect(model?.id, blocks.size, tail?.version, tail?.explain?.text, tail?.explain?.error, tail?.explain?.fix, tail?.folded, maxHeight) {
            if (blocks.isEmpty() || !atEnd) return@LaunchedEffect
            list.scrollToItem(list.layoutInfo.totalItemsCount.coerceAtLeast(1) - 1, Int.MAX_VALUE / 2)
        }
        when {
            blocks.isEmpty() && status == TermStatus.Ready && !secretInput ->
                TermEmptyQuickRows(model?.cwd, history, canType, onPick = onRun)
            blocks.isEmpty() ->
                TermPlaceholder(status, onRetryStatus)
            else -> LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(top = 4.dp, bottom = 8.dp)) {
                items(blocks, key = { it.id }) { b ->
                    BlockView(
                        b = b,
                        fontSize = fontSize,
                        wordWrap = wordWrap,
                        canRetry = canRetry,
                        onExplain = onExplain,
                        onCopy = onCopy,
                        onFix = onRun,
                        onRetry = onRetry,
                        onSendToChat = onSendToChat,
                    )
                }
                if (status == TermStatus.Closed || status == TermStatus.Unavailable) item(key = "closed") {
                    Column(
                        Modifier.fillMaxWidth().padding(DshSpace.screenMargin),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = stringResource(if (status == TermStatus.Closed) R.string.tm_closed else R.string.tm_unavailable),
                            style = Dsh.type.callout,
                            color = c.termDim,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(12.dp))
                        DshButton(
                            text = stringResource(if (status == TermStatus.Closed) R.string.tm_reopen else R.string.tm_try_again),
                            onClick = onRetryStatus,
                            kind = DshButtonKind.Ghost,
                            icon = DshGlyphs.Redo,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

private fun findHostActivity(context: Context): Activity? {
    var cur: Context? = context
    while (cur is ContextWrapper) {
        if (cur is Activity) return cur
        cur = cur.baseContext
    }
    return cur as? Activity
}

private data class TabInputDraft(
    val input: TextFieldValue = TextFieldValue(""),
    val recall: Int = -1,
    val ctrl: Boolean = false,
    val alt: Boolean = false,
    val pasteConfirm: String? = null,
    val manualSecretInput: Boolean = false,
    val secretRevealed: Boolean = false,
)
