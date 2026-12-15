package com.dsh

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.dshHideBehindOverlay
import com.dsh.core.designsystem.pressScale
import com.dsh.core.designsystem.kit.IconBtn
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.designsystem.kit.KSheet
import com.dsh.core.designsystem.kit.SBar
import com.dsh.core.designsystem.kit.SheetItem
import com.dsh.core.designsystem.kit.SheetList
import com.dsh.core.designsystem.kit.SheetTitle
import com.dsh.core.designsystem.kit.Spinner
import com.dsh.core.designsystem.kit.ToastHost
import com.dsh.core.designsystem.kit.ToastState
import com.dsh.terminal.BlockState
import com.dsh.terminal.TermBlock
import com.dsh.terminal.TermModel
import com.dsh.terminal.TermPaste
import com.dsh.terminal.Tone
import kotlinx.coroutines.delay
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols

/** Вкладка `.ttab`: одна оболочка Host. */
data class TermTab(val id: String, val title: String, val live: Boolean)

/** Что показывать в окне вывода, пока нет блоков (или поверх них — закрытие). */
enum class TermStatus { Connecting, Ready, NoSession, Unavailable, Closed }

/**
 * Экран «Терминал» — `#screen-terminal` прототипа: шапка с папкой, вкладки,
 * окно блоков команд (код выхода, время, «Объяснить / Копировать / Повторить»),
 * подсказки из истории, строка ввода и ряд клавиш Esc Tab Ctrl Alt ↑ ↓ | ~ / -.
 */
@OptIn(ExperimentalFoundationApi::class)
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
    /** Команда из блока кода чата: подставить в поле ввода (не запускать). */
    prefill: String? = null,
    onPrefilled: () -> Unit = {},
    applyStatusBarPadding: Boolean = (onBack != null),
) {
    val c = Dsh.colors
    // Черновик, история recall, модификаторы Ctrl/Alt и pasteConfirm изолированы по вкладке activeId (DSH-190).
    val tabKey = activeId.orEmpty()
    val latestTabKey by rememberUpdatedState(tabKey)
    val draftsByTab = remember { mutableStateMapOf<String, TabInputDraft>() }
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
    val input = draft.input
    val ctrl = draft.ctrl
    val alt = draft.alt
    val pasteConfirm = draft.pasteConfirm
    var lastPasteConfirm by remember { mutableStateOf<String?>(null) }
    if (pasteConfirm != null) lastPasteConfirm = pasteConfirm
    LaunchedEffect(pasteConfirm) {
        if (pasteConfirm == null && lastPasteConfirm != null) {
            delay(500)
            lastPasteConfirm = null
        }
    }
    var tabMenu by remember { mutableStateOf<TermTab?>(null) }
    var lastTabMenu by remember { mutableStateOf<TermTab?>(null) }
    if (tabMenu != null) lastTabMenu = tabMenu
    val busy = model?.live != null
    val secretInput = model?.maskInput == true
    val canType = writable && status == TermStatus.Ready
    val canRetry = canType && !busy
    val latestBusy by rememberUpdatedState(busy)
    val latestSecretInput by rememberUpdatedState(secretInput)
    val latestHistory by rememberUpdatedState(history)
    val latestOnRun by rememberUpdatedState(onRun)
    val latestOnStdin by rememberUpdatedState(onStdin)
    val latestOnRaw by rememberUpdatedState(onRaw)
    val latestOnClear by rememberUpdatedState(onClear)

    fun setInput(t: String) { updateDraft { it.copy(input = TextFieldValue(t, TextRange(t.length))) } }
    val prefillHint = stringResource(R.string.tm_prefilled)
    LaunchedEffect(prefill, activeId) {
        if (prefill != null && activeId != null) { setInput(prefill.trimEnd('\n')); toast.show(prefillHint); onPrefilled() }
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
            else -> latestOnRun(t)
        }
        updateDraft { it.copy(input = TextFieldValue(""), recall = -1) }
    }
    fun submit() {
        val t = currentDraft().input.text
        if (TermPaste.needsConfirm(t)) { updateDraft { it.copy(pasteConfirm = t) }; return }
        send(TermPaste.clean(t))
    }
    /** Залипшие Ctrl / Alt превращают следующую букву в управляющий код. */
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
                latestOnRaw("\u001b$added"); updateDraft { it.copy(alt = false) }
            }
            return
        }
        updateDraft { it.copy(input = v) }
    }

    Box(modifier.fillMaxSize().background(c.bg)) {
        Column(
            Modifier
                .fillMaxSize()
                .imePadding()
                .dshHideBehindOverlay(pasteConfirm != null || tabMenu != null),
        ) {
            Box(if (applyStatusBarPadding) Modifier else Modifier.consumeWindowInsets(WindowInsets.statusBars)) {
                SBar(
                    title = stringResource(R.string.tm_title),
                    subtitle = subtitle,
                    onBack = onBack,
                    backDescription = stringResource(R.string.action_back),
                    live = connected,
                ) {
                    IconBtn(DshGlyphs.Text, stringResource(R.string.tm_font), onClick = onFont)
                    IconBtn(DshGlyphs.Trash, stringResource(R.string.tm_clear), onClick = onClear)
                }
            }
            // `.ttabs`
            val closeTabLabel = stringResource(R.string.tm_tab_close)
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                tabs.forEach { t ->
                    val on = t.id == activeId
                    val bg by animateColorAsState(if (on) c.t1 else c.s2, tween(250), label = "tab")
                    val fg by animateColorAsState(if (on) c.bg else c.t2, tween(250), label = "tabT")
                    Row(
                        Modifier.height(40.dp).clip(RoundedCornerShape(11.dp)).background(bg)
                            .semantics { selected = on }
                            .combinedClickable(
                                role = Role.Tab,
                                onLongClickLabel = closeTabLabel,
                                onLongClick = { tabMenu = t },
                                onClick = { onSelectTab(t.id) },
                            )
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        if (t.live) Spinner(fg, 10.dp, 1.75.dp)
                        Text(t.title, style = mono(12.5.sp, FontWeight.Normal), color = fg, maxLines = 1)
                    }
                }
                if (status != TermStatus.NoSession) {
                    val canAddTab = status != TermStatus.Unavailable && status != TermStatus.Connecting
                    Box(
                        Modifier.size(40.dp).clip(RoundedCornerShape(11.dp)).background(c.s2)
                            .clickable(enabled = canAddTab, role = Role.Button, onClick = onAddTab)
                            .alpha(if (canAddTab) 1f else 0.45f),
                        contentAlignment = Alignment.Center,
                    ) { Icon(DshGlyphs.Plus, stringResource(R.string.tm_add), tint = c.t1, modifier = Modifier.size(15.dp)) }
                }
            }
            // `.tout`
            TermOutput(model, status, fontSize, canRetry, onExplain, onCopy, onRun = { setInput(it) }, onRetry = onRun, onRetryStatus = onRetryStatus, onResize = onResize, modifier = Modifier.weight(1f))
            // `.tdock`
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 10.dp)) {
                if (!secretInput) {
                    val sugg = listOf("help") + history.asReversed().distinct().filter { it != "help" }.take(4)
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        sugg.forEach { s ->
                            Box(
                                Modifier.height(40.dp).widthIn(max = 220.dp).clip(RoundedCornerShape(10.dp)).background(c.s1).border(1.dp, c.line, RoundedCornerShape(10.dp))
                                    .clickable(enabled = canType, role = Role.Button) { setInput(s) }.padding(horizontal = 10.dp)
                                    .alpha(if (canType) 1f else 0.5f),
                                contentAlignment = Alignment.Center,
                            ) { Text(s, style = mono(12.sp, FontWeight.Normal), color = c.t2, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                    }
                }
                // `.tin`
                val shape = RoundedCornerShape(18.dp)
                Row(
                    Modifier.padding(top = 8.dp).fillMaxWidth()
                        .shadow(14.dp, shape, clip = false, ambientColor = Color(0xFF1C1A46).copy(alpha = if (c.isDark) 0.5f else 0.10f), spotColor = Color(0xFF1C1A46).copy(alpha = if (c.isDark) 0.5f else 0.14f))
                        .clip(shape).background(c.s1).border(1.dp, c.line, shape)
                        .padding(start = 15.dp, end = 5.dp, top = 5.dp, bottom = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("❯", style = mono(13.5.sp, FontWeight.Normal), color = c.termPrompt)
                    val inputDesc = stringResource(if (secretInput) R.string.tm_input_secret else R.string.tm_input)
                    val placeholderRes = when {
                        !(writable || status != TermStatus.Ready) -> R.string.tm_placeholder_ro
                        secretInput -> R.string.tm_placeholder_secret
                        else -> R.string.tm_placeholder
                    }
                    Box(Modifier.weight(1f).height(42.dp), contentAlignment = Alignment.CenterStart) {
                        BasicTextField(
                            value = input,
                            onValueChange = { typed(it) },
                            enabled = canType,
                            singleLine = true,
                            visualTransformation = if (secretInput) PasswordVisualTransformation() else VisualTransformation.None,
                            textStyle = mono(14.5.sp, FontWeight.Normal).copy(color = c.t1),
                            cursorBrush = SolidColor(c.accent),
                            keyboardOptions = KeyboardOptions(
                                capitalization = KeyboardCapitalization.None,
                                autoCorrectEnabled = false,
                                keyboardType = if (secretInput) KeyboardType.Password else KeyboardType.Text,
                                imeAction = ImeAction.Send,
                            ),
                            keyboardActions = KeyboardActions(onSend = { submit() }, onDone = { submit() }),
                            modifier = Modifier.fillMaxWidth().semantics {
                                contentDescription = inputDesc
                                if (secretInput) password()
                            },
                            decorationBox = { inner ->
                                if (input.text.isEmpty()) Text(
                                    stringResource(placeholderRes),
                                    style = mono(14.5.sp, FontWeight.Normal), color = c.t3, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                inner()
                            },
                        )
                    }
                    val stop = busy && input.text.isEmpty()
                    val runBg by animateColorAsState(if (stop) c.t1 else c.accent, tween(250), label = "run")
                    val runFg = if (stop) c.bg else c.onAccent
                    val label = stringResource(if (stop) R.string.tm_stop else if (busy) R.string.tm_send else R.string.tm_run)
                    val ia = remember { MutableInteractionSource() }
                    Box(
                        Modifier.size(40.dp).pressScale(ia, 0.9f).clip(CircleShape).background(if (canType) runBg else lerp(c.accent, c.s1, 0.5f))
                            .clickable(ia, ripple(), enabled = canType, role = Role.Button) { submit() }
                            .semantics { contentDescription = label },
                        contentAlignment = Alignment.Center,
                    ) { Icon(if (stop) DshGlyphs.Stop else DshGlyphs.Up, null, tint = runFg, modifier = Modifier.size(22.dp)) }
                }
                // `.keys`
                Row(Modifier.padding(top = 8.dp).fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    KeyCap("Esc", enabled = canType) { if (currentDraft().input.text.isEmpty() && busy) onRaw("\u001b") else setInput("") }
                    KeyCap("Tab", enabled = canType) {
                        if (secretInput) {
                            if (busy) onRaw("\t")
                        } else {
                            val v = currentDraft().input.text
                            history.asReversed().firstOrNull { it.startsWith(v) && it != v && v.isNotEmpty() }?.let { setInput(it) }
                                ?: if (busy) onRaw("\t") else Unit
                        }
                    }
                    KeyCap("Ctrl", on = ctrl, enabled = canType, toggleable = true) {
                        updateDraft { d -> val next = !d.ctrl; d.copy(ctrl = next, alt = if (next) false else d.alt) }
                    }
                    KeyCap("Alt", on = alt, enabled = canType, toggleable = true) {
                        updateDraft { d -> val next = !d.alt; d.copy(alt = next, ctrl = if (next) false else d.ctrl) }
                    }
                    KeyCap("↑", enabled = canType) { if (busy && (currentDraft().input.text.isEmpty() || secretInput)) onRaw("\u001b[A") else recallBy(1) }
                    KeyCap("↓", enabled = canType) { if (busy && (currentDraft().input.text.isEmpty() || secretInput)) onRaw("\u001b[B") else recallBy(-1) }
                    listOf("|", "~", "/", "-").forEach { k ->
                        KeyCap(k, enabled = canType) {
                            val curIn = currentDraft().input
                            val t = curIn.text.substring(0, curIn.selection.min) + k + curIn.text.substring(curIn.selection.max)
                            updateDraft { it.copy(input = TextFieldValue(t, TextRange(curIn.selection.min + 1))) }
                        }
                    }
                }
            }
        }
        ToastHost(toast, Modifier.imePadding())
        KSheet(pasteConfirm != null, onDismiss = { updateDraft { it.copy(pasteConfirm = null) } }) {
            val shownPaste = pasteConfirm ?: lastPasteConfirm
            val lines = remember(shownPaste) { shownPaste?.let(TermPaste::lines).orEmpty() }
            SheetTitle(stringResource(R.string.tm_paste_title, lines.size))
            Text(stringResource(R.string.tm_paste_desc), style = body(14.5.sp, 21.sp), color = c.t2, modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 12.dp))
            val shown = lines.take(PASTE_PREVIEW_LINES)
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.termBg).border(1.dp, c.line, RoundedCornerShape(18.dp))
                    .horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                shown.forEach { l ->
                    val linePreview = if (secretInput) {
                        "•".repeat(l.length.coerceIn(1, 16))
                    } else {
                        l.ifEmpty { " " }
                    }
                    Row {
                        Text("❯ ", style = mono(13.sp), color = c.termPrompt)
                        Text(linePreview, style = mono(13.sp), color = c.termText, softWrap = false)
                    }
                }
                if (lines.size > shown.size) Text(stringResource(R.string.tm_paste_more, lines.size - shown.size), style = body(13.sp), color = c.termDim, modifier = Modifier.padding(top = 4.dp))
            }
            Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KBtn(stringResource(R.string.tm_paste_cancel), onClick = { updateDraft { it.copy(pasteConfirm = null) } }, modifier = Modifier.weight(1f), height = 48.dp, horizontal = 10.dp)
                KBtn(stringResource(R.string.tm_paste_run), onClick = {
                    val t = currentDraft().pasteConfirm
                    updateDraft { it.copy(pasteConfirm = null) }
                    if (t != null) send(TermPaste.clean(t))
                }, modifier = Modifier.weight(1f), kind = BtnKind.Primary, height = 48.dp, horizontal = 10.dp)
            }
        }
        KSheet(tabMenu != null, onDismiss = { tabMenu = null }) {
            val shownTab = tabMenu ?: lastTabMenu
            SheetTitle(shownTab?.title.orEmpty())
            SheetList {
                row { SheetItem(DshGlyphs.X, stringResource(R.string.tm_tab_close), stringResource(R.string.tm_tab_close_sub), iconTint = c.danger) { tabMenu?.let { onCloseTab(it.id) }; tabMenu = null } }
            }
        }
    }
}

/** Окно `.tout`: рамка 22, фон терминала, блоки команд и состояния. */
@Composable
private fun TermOutput(
    model: TermModel?,
    status: TermStatus,
    fontSize: Float,
    canRetry: Boolean,
    onExplain: (TermBlock) -> Unit,
    onCopy: (TermBlock) -> Unit,
    onRun: (String) -> Unit,
    onRetry: (String) -> Unit,
    onRetryStatus: () -> Unit,
    onResize: (Int, Int) -> Unit,
    modifier: Modifier,
) {
    val c = Dsh.colors
    val shape = RoundedCornerShape(22.dp)
    val blocks = model?.blocks.orEmpty()
    val list = key(model?.id) { rememberLazyListState() }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(
        modifier.padding(horizontal = 10.dp).fillMaxWidth().clip(shape).background(c.termBg).border(1.dp, c.line, shape),
    ) {
        // Ширина окна в символах — оболочке, чтобы `ls` раскладывал колонки по экрану.
        val charW = remember(fontSize, density) { measurer.measure("0000000000", mono(fontSize.sp, FontWeight.Normal)).size.width / 10f }
        val cols = with(density) { ((maxWidth - 28.dp).toPx() / charW).toInt().coerceIn(20, 300) }
        val rows = with(density) { (maxHeight.toPx() / (fontSize.sp.toPx() * 1.6f)).toInt().coerceIn(5, 200) }
        LaunchedEffect(cols, rows) { onResize(cols, rows) }
        // Новый вывод и открытая клавиатура — к низу, если читатель и так был внизу.
        var atEnd by remember(model?.id) { mutableStateOf(true) }
        LaunchedEffect(list) {
            snapshotFlow { list.isScrollInProgress to list.canScrollForward }.collect { (scrolling, more) -> if (scrolling) atEnd = !more }
        }
        val tail = blocks.lastOrNull()
        LaunchedEffect(model?.id, blocks.size, tail?.version, tail?.explain?.text, tail?.explain?.error, tail?.explain?.fix, tail?.folded, maxHeight) {
            if (blocks.isEmpty() || !atEnd) return@LaunchedEffect
            list.scrollToItem(list.layoutInfo.totalItemsCount.coerceAtLeast(1) - 1, Int.MAX_VALUE / 2)
        }
        if (blocks.isEmpty()) {
            TermPlaceholder(status, onRetryStatus)
        } else {
            LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(top = 4.dp, bottom = 8.dp)) {
                items(blocks, key = { it.id }) { b ->
                    BlockView(b, fontSize, canRetry, onExplain, onCopy, onFix = onRun, onRetry = onRetry)
                }
                if (status == TermStatus.Closed || status == TermStatus.Unavailable) item(key = "closed") {
                    Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(stringResource(if (status == TermStatus.Closed) R.string.tm_closed else R.string.tm_unavailable), style = body(13.5.sp), color = c.termDim, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(10.dp))
                        KBtn(stringResource(if (status == TermStatus.Closed) R.string.tm_reopen else R.string.tm_try_again), onClick = onRetryStatus)
                    }
                }
            }
        }
    }
}

@Composable
private fun TermPlaceholder(status: TermStatus, onRetry: () -> Unit) {
    val c = Dsh.colors
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        if (status == TermStatus.Connecting) {
            Spinner(c.termPrompt, 18.dp)
            Spacer(Modifier.height(12.dp))
        }
        val text = when (status) {
            TermStatus.Connecting -> R.string.tm_connecting
            TermStatus.Ready -> R.string.tm_empty
            TermStatus.NoSession -> R.string.tm_no_session
            TermStatus.Unavailable -> R.string.tm_unavailable
            TermStatus.Closed -> R.string.tm_closed
        }
        Text(stringResource(text), style = body(13.5.sp, 20.sp), color = c.termDim, textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 300.dp))
        if (status == TermStatus.Unavailable || status == TermStatus.Closed) {
            Spacer(Modifier.height(14.dp))
            KBtn(stringResource(if (status == TermStatus.Closed) R.string.tm_reopen else R.string.tm_try_again), onClick = onRetry)
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
/** Блок `.blk`: шапка 40 (❯ команда · время), вывод, действия при ошибке, объяснение. */
@Composable
private fun BlockView(
    b: TermBlock,
    fontSize: Float,
    canRetry: Boolean,
    onExplain: (TermBlock) -> Unit,
    onCopy: (TermBlock) -> Unit,
    onFix: (String) -> Unit,
    onRetry: (String) -> Unit,
) {
    val c = Dsh.colors
    val bg = when (b.state) {
        BlockState.Live -> c.termPrompt.copy(alpha = 0.05f)
        BlockState.Err -> c.termErr.copy(alpha = 0.06f)
        else -> Color.Transparent
    }
    val fs = fontSize.sp
    val lh = (fontSize * 1.6f).sp
    Column(
        Modifier.fillMaxWidth().background(bg)
            .drawBehind {
                if (b.state == BlockState.Live) drawRect(c.termPrompt, size = Size(3.dp.toPx(), size.height))
                drawRect(c.line, topLeft = Offset(0f, size.height - 1.dp.toPx()), size = Size(size.width, 1.dp.toPx()))
            }
            .padding(start = 14.dp, end = 14.dp),
    ) {
        val foldStateDesc = stringResource(if (b.folded) R.string.tm_block_collapsed else R.string.tm_block_expanded)
        Row(
            Modifier.fillMaxWidth().heightIn(min = 40.dp)
                .semantics { stateDescription = foldStateDesc }
                .clickable(interactionSource = null, indication = null, role = Role.Button) { b.folded = !b.folded },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("❯", style = mono(fs, FontWeight.Normal, lh), color = c.termPrompt)
            Text(b.cmd, style = mono(fs, FontWeight.Medium, lh), color = c.termText, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            BlockMeta(b)
            if (b.folded) Icon(DshGlyphs.Chev, contentDescription = null, tint = c.termDim, modifier = Modifier.size(14.dp))
        }
        val openUrl = LocalOpenUrl.current
        val text = remember(b.version, c.isDark, openUrl) {
            styled(b, c.termText, c.termDim, c.termOk, c.termErr, c.termWarn, c.termPrompt).withLinks(c.accent, openUrl)
        }
        if (b.folded) {
            Spacer(Modifier.height(6.dp))
        } else {
            if (text.isEmpty()) Spacer(Modifier.height(10.dp)) else {
                SelectionContainer(Modifier.pullUp(2.dp)) {
                    Text(text, style = mono(fs, FontWeight.Normal, lh), color = c.termText, modifier = Modifier.fillMaxWidth().alpha(0.86f))
                }
                b.progress?.let { p ->
                    Box(Modifier.padding(top = 8.dp, bottom = 2.dp).fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(c.termText.copy(alpha = 0.10f))) {
                        Box(Modifier.fillMaxWidth(p / 100f).height(4.dp).clip(RoundedCornerShape(2.dp)).background(c.termPrompt))
                    }
                }
            }
            if (b.state == BlockState.Err) {
                // `.blk-a`: переносится на новую строку, если не помещается
                androidx.compose.foundation.layout.FlowRow(Modifier.padding(top = 9.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (b.explain == null) Mini(DshGlyphs.Spark, stringResource(R.string.tm_explain), ai = true) { onExplain(b) }
                    Mini(DshGlyphs.Copy, stringResource(R.string.tm_copy), iconOnly = true) { onCopy(b) }
                    Mini(DshGlyphs.Redo, stringResource(R.string.tm_retry), enabled = canRetry) { onRetry(b.cmd) }
                }
            }
            b.explain?.let { e ->
                val shown = remember(e) { androidx.compose.animation.core.MutableTransitionState(false).apply { targetState = true } }
                AnimatedVisibility(shown, enter = fadeIn(com.dsh.core.designsystem.DshMotion.smooth()) + slideInVertically(com.dsh.core.designsystem.DshMotion.smooth()) { it / 8 }) {
                    val eshape = RoundedCornerShape(14.dp)
                    Column(
                        Modifier.padding(top = 10.dp).fillMaxWidth().clip(eshape).background(c.s1)
                            .border(1.dp, lerp(c.line, c.accent, 0.3f), eshape).padding(horizontal = 12.dp, vertical = 11.dp),
                    ) {
                        Row(Modifier.padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(DshGlyphs.Spark, null, tint = c.accent, modifier = Modifier.size(15.dp))
                            Text("DSH", style = body(12.sp, 16.sp, FontWeight.SemiBold).copy(letterSpacing = 0.02.em), color = c.accent)
                        }
                        when {
                            e.error != null -> {
                                Text(e.error.orEmpty(), style = body(13.5.sp, 20.sp), color = c.danger)
                                Row(Modifier.padding(top = 9.dp)) { Mini(DshGlyphs.Redo, stringResource(R.string.tm_retry)) { onExplain(b) } }
                            }
                            e.text.isEmpty() && !e.done -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Spinner(c.accent, 12.dp, 1.75.dp)
                                Text(stringResource(R.string.tm_explain_wait), style = body(13.5.sp, 20.sp), color = c.t3)
                            }
                            else -> Text(e.text, style = body(13.5.sp, 20.sp), color = c.t1)
                        }
                        e.fix?.let { fix ->
                            Row(Modifier.padding(top = 9.dp)) { Mini(DshGlyphs.Term, fix, ai = true) { onFix(fix) } }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

private data class TabInputDraft(
    val input: TextFieldValue = TextFieldValue(""),
    val recall: Int = -1,
    val ctrl: Boolean = false,
    val alt: Boolean = false,
    val pasteConfirm: String? = null,
)

/** Сколько строк вставки показать в подтверждении; остальные — «и ещё N». */
private const val PASTE_PREVIEW_LINES = 8
