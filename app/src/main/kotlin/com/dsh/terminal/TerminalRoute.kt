package com.dsh.terminal

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.dsh.DshApplication
import com.dsh.R
import com.dsh.TermStatus
import com.dsh.TermTab
import com.dsh.TerminalScreen
import com.dsh.core.data.DshRepository
import com.dsh.core.designsystem.LocalCodeFontSize
import com.dsh.core.designsystem.kit.rememberToast
import com.dsh.core.model.TerminalInfo
import com.dsh.core.model.runSuspendCatching
import com.dsh.feature.settings.logic.DshUserPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Связка экрана «Терминал» с Host: список оболочек (`terminal/list`), подключение
 * к каждой вкладке (`terminal/attach`), ввод, Ctrl+C, новые и закрытые вкладки.
 *
 * @param distro имя дистрибутива для шапки («Debian 12»), если Linux на этом телефоне.
 * @param onBack «Назад» — у страницы; в боковой панели не показывается.
 */
@Composable
fun DshTerminalRoute(
    repository: DshRepository,
    hostId: String,
    sessionId: String?,
    distro: String?,
    onBack: (() -> Unit)?,
    prefill: String? = null,
    onPrefilled: () -> Unit = {},
    workspacePath: String? = null,
    applyStatusBarPadding: Boolean = (onBack != null),
    onSendToChat: ((String) -> Unit)? = null,
    activeJobsCount: Int = 0,
    onOpenJobs: (() -> Unit)? = null,
    wideIdeMode: Boolean = false,
) {
    var createdSessionId by remember(hostId, sessionId, workspacePath) {
        mutableStateOf(if (sessionId == null) TerminalHub.standaloneSession(hostId, workspacePath) else null)
    }
    val effectiveSessionId = sessionId ?: createdSessionId
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val appScope = (context.applicationContext as? DshApplication)?.applicationScope ?: scope
    val toast = rememberToast()
    val codeSize = LocalCodeFontSize.current
    var fontSize by remember(codeSize) { mutableFloatStateOf(TerminalHub.fontSize(codeSize - 0.5f)) }
    var tabs by remember(hostId, effectiveSessionId) { mutableStateOf<List<TerminalInfo>>(emptyList()) }
    var shells by remember(hostId, effectiveSessionId) { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var activeId by remember(hostId, effectiveSessionId) { mutableStateOf(effectiveSessionId?.let { TerminalHub.active(hostId, it) }) }
    var loadSerial by remember { mutableIntStateOf(0) }
    var listFailed by remember(hostId, effectiveSessionId) { mutableStateOf(false) }
    LaunchedEffect(hostId, sessionId, workspacePath, loadSerial) {
        if (sessionId == null && createdSessionId == null) {
            listFailed = false
            val existing = TerminalHub.standaloneSession(hostId, workspacePath)
            if (existing != null) {
                createdSessionId = existing
            } else {
                val made = runSuspendCatching {
                    repository.createSession(hostId, context.getString(R.string.terminal_title), workspacePath).getOrNull()
                }.getOrNull()
                if (made != null) {
                    TerminalHub.setStandaloneSession(hostId, workspacePath, made.sessionId)
                    createdSessionId = made.sessionId
                    repository.watchSession(hostId, made.sessionId)
                } else {
                    listFailed = true
                }
            }
        }
    }
    val reopen = remember(hostId, effectiveSessionId) { mutableStateMapOf<String, Int>() }
    var size by remember { mutableStateOf(80 to 24) }
    LaunchedEffect(Unit) { TermHistory.load(context) }

    fun bashPath(): String? = shells.firstOrNull { it.second.contains("bash", true) || it.first.endsWith("/bash") }?.first

    // Список вкладок; создаём первую оболочку только если список действительно пуст, а не при сетевом сбое (DSH-070).
    LaunchedEffect(hostId, effectiveSessionId, loadSerial) {
        val sid = effectiveSessionId ?: return@LaunchedEffect
        listFailed = false
        shells = runSuspendCatching { repository.terminals.listTerminalShells(hostId, sid) }.getOrDefault(emptyList())
        val initialResult = runSuspendCatching { repository.terminals.listTerminalsResult(hostId, sid) }.getOrNull()
        var list = when (initialResult) {
            is com.dsh.core.protocol.RemoteResult.Success -> initialResult.data
            else -> {
                listFailed = true
                return@LaunchedEffect
            }
        }
        if (list.isEmpty()) {
            val id = activeId ?: "main"
            val created = runSuspendCatching {
                repository.terminals.createTerminal(hostId, sid, id, bashPath(), size.first, size.second)
            }.getOrNull()
            if (created == null) { listFailed = true; return@LaunchedEffect }
            val afterCreate = runSuspendCatching { repository.terminals.listTerminalsResult(hostId, sid) }.getOrNull()
            list = (afterCreate as? com.dsh.core.protocol.RemoteResult.Success)?.data ?: listOf(created)
        }
        if (list.isEmpty()) { listFailed = true; return@LaunchedEffect }
        tabs = list
        if (list.none { it.id == activeId }) activeId = list.first().id
        activeId?.let { TerminalHub.setActive(hostId, sid, it) }
    }

    // Подключение к каждой вкладке живёт в `appScope`, чтобы смена экрана и поворот не рвали PTY.
    if (effectiveSessionId != null) for (t in tabs) key(t.id) {
        val reopenSerial = reopen[t.id] ?: 0
        LaunchedEffect(hostId, effectiveSessionId, t.id, reopenSerial) {
            TerminalHub.attach(
                appScope = appScope,
                repository = repository,
                hostId = hostId,
                sid = effectiveSessionId,
                tabId = t.id,
                cols = size.first,
                rows = size.second,
                forceReconnect = reopenSerial > 0,
            )
        }
    }

    val sid = effectiveSessionId
    val active = tabs.firstOrNull { it.id == activeId }
    val model = if (sid != null && active != null) TerminalHub.model(hostId, sid, active.id) else null
    val tabState = if (sid != null && active != null) {
        TerminalHub.stateFlow(hostId, sid, active.id).collectAsState().value
    } else {
        TabState()
    }
    val status = when {
        sid == null && listFailed -> TermStatus.Unavailable
        sid == null -> TermStatus.Connecting
        listFailed -> TermStatus.Unavailable
        active == null -> TermStatus.Connecting
        tabState.closed -> TermStatus.Closed
        tabState.failed -> TermStatus.Unavailable
        !tabState.connected -> TermStatus.Connecting
        else -> TermStatus.Ready
    }
    val connected = status == TermStatus.Ready
    val subtitle = when (status) {
        TermStatus.Ready, TermStatus.Closed -> listOfNotNull(distro, model?.cwd).joinToString(" · ").ifEmpty { null }
        TermStatus.Connecting -> context.getString(R.string.tm_sub_connecting)
        else -> context.getString(R.string.tm_sub_offline)
    }

    TerminalScreen(
        tabs = tabs.map { t ->
            val m = if (sid != null) TerminalHub.model(hostId, sid, t.id) else null
            TermTab(t.id, t.title.ifBlank { t.shellName }.ifBlank { "bash" }, m?.live != null)
        },
        activeId = activeId,
        model = model,
        status = status,
        subtitle = subtitle,
        connected = connected,
        writable = tabState.writable,
        history = TermHistory.items,
        fontSize = fontSize,
        toast = toast,
        onBack = onBack,
        applyStatusBarPadding = applyStatusBarPadding,
        wordWrap = DshUserPrefs.termWordWrap,
        onWordWrapChange = { DshUserPrefs.termWordWrap = it },
        showKeysRow = DshUserPrefs.termShowKeysRow,
        onShowKeysRowChange = { DshUserPrefs.termShowKeysRow = it },
        onFontChange = { next ->
            val clamped = next.coerceIn(11f, 16f)
            fontSize = clamped
            TerminalHub.setFontSize(clamped)
            DshUserPrefs.codeSize = kotlin.math.round(clamped).toInt()
        },
        onClearHistory = {
            TermHistory.clear(context, appScope)
            toast.show(context.getString(R.string.tm_settings_history_cleared))
        },
        onRunSecret = { rawCmd ->
            val s = sid ?: return@TerminalScreen
            val a = active ?: return@TerminalScreen
            val m = model ?: return@TerminalScreen
            if (!tabState.writable || m.live != null || !TerminalHub.isConnected(hostId, s, a.id)) return@TerminalScreen
            val cleaned = TermPaste.clean(rawCmd)
            if (cleaned.isBlank()) return@TerminalScreen
            val block = m.submit(cleaned, masked = true)
            // Ведущий пробел на каждой строке подавляет запись в bash-историю (`HISTCONTROL=ignorespace`), локальная `TermHistory` не вызывается.
            val spacePrefixed = cleaned.lines().joinToString("\n") { line -> if (line.startsWith(" ")) line else " $line" }
            if (!TerminalHub.write(hostId, s, a.id, TermPaste.toPtyPayload(spacePrefixed))) {
                m.rollbackSubmit(block)
                toast.show(context.getString(R.string.tm_send_failed))
            }
        },
        onSendToChat = onSendToChat,
        activeJobsCount = activeJobsCount,
        onOpenJobs = onOpenJobs,
        wideIdeMode = wideIdeMode,
        onFont = {
            fontSize = if (fontSize >= 14f) 11.5f else fontSize + 1.25f
            TerminalHub.setFontSize(fontSize)
            toast.show(context.getString(R.string.tm_font_toast, java.text.DecimalFormat("0.##").format(fontSize)))
        },
        onClear = { model?.clearLocal(false) },
        onSelectTab = { id -> activeId = id; sid?.let { TerminalHub.setActive(hostId, it, id) } },
        onAddTab = {
            if (sid == null) {
                toast.show(context.getString(R.string.tm_add_failed))
            } else {
                scope.launch {
                    val id = "term-" + System.currentTimeMillis()
                    val made = runSuspendCatching {
                        repository.terminals.createTerminal(hostId, sid, id, bashPath(), size.first, size.second)
                    }.getOrNull()
                    val listed = runSuspendCatching { repository.terminals.listTerminalsResult(hostId, sid) }.getOrNull()
                    if (listed is com.dsh.core.protocol.RemoteResult.Success) {
                        tabs = listed.data
                    } else if (made != null && tabs.none { it.id == made.id }) {
                        tabs = tabs + made
                    }
                    if (made != null) {
                        activeId = made.id; TerminalHub.setActive(hostId, sid, made.id)
                        toast.show(context.getString(R.string.tm_add_toast, made.shellName.ifBlank { "bash" }))
                    } else {
                        toast.show(context.getString(R.string.tm_add_failed))
                    }
                }
            }
        },
        onCloseTab = { id ->
            if (sid != null) {
                val closeFailedMsg = context.getString(R.string.tm_close_failed)
                // Закрываем PTY сначала на Host и убираем вкладку только при подтверждении (DSH-070).
                appScope.launch {
                    val res = runSuspendCatching { repository.terminals.closeTerminal(hostId, sid, id) }.getOrNull()
                    if (res is com.dsh.core.protocol.RemoteResult.Success && res.data) {
                        TerminalHub.drop(hostId, sid, id)
                        withContext(Dispatchers.Main.immediate) {
                            if (activeId == id) activeId = null
                            loadSerial++
                        }
                    } else {
                        withContext(Dispatchers.Main.immediate) { toast.show(closeFailedMsg) }
                    }
                }
            }
        },
        onRun = { rawCmd ->
            val s = sid ?: return@TerminalScreen
            val a = active ?: return@TerminalScreen
            val m = model ?: return@TerminalScreen
            if (!tabState.writable || m.live != null || !TerminalHub.isConnected(hostId, s, a.id)) return@TerminalScreen
            val cleaned = TermPaste.clean(rawCmd)
            val cmd = cleaned.trim()
            if (cmd.isEmpty()) return@TerminalScreen
            if (cmd == "clear") {
                if (TerminalHub.write(hostId, s, a.id, "clear\r")) {
                    TermHistory.add(context, cleaned, scope = appScope, echoEnabled = m.echoEnabled)
                    m.clearLocal(true)
                } else {
                    toast.show(context.getString(R.string.tm_send_failed))
                }
                return@TerminalScreen
            }
            val block = m.submit(cmd)
            if (TerminalHub.write(hostId, s, a.id, TermPaste.toPtyPayload(cleaned))) {
                TermHistory.add(context, cleaned, scope = appScope, echoEnabled = m.echoEnabled)
            } else {
                m.rollbackSubmit(block)
                toast.show(context.getString(R.string.tm_send_failed))
            }
        },
        onStdin = { text ->
            val s = sid ?: return@TerminalScreen
            val a = active ?: return@TerminalScreen
            if (!tabState.writable) return@TerminalScreen
            if (TerminalHub.write(hostId, s, a.id, TermPaste.toPtyPayload(text))) {
                model?.markStdinSubmitted()
            } else {
                toast.show(context.getString(R.string.tm_stdin_failed))
            }
        },
        onRaw = { raw ->
            val s = sid ?: return@TerminalScreen
            val a = active ?: return@TerminalScreen
            if (!tabState.writable) return@TerminalScreen
            TerminalHub.write(hostId, s, a.id, raw)
        },
        onExplain = { b ->
            val e = Explain()
            b.explain = e
            val appCtx = com.dsh.AppLanguage.wrap(context.applicationContext)
            appScope.launch { TermExplainer.explain(appCtx, b, e) }
        },
        onCopy = { b ->
            val cm = context.getSystemService(ClipboardManager::class.java)
            cm?.setPrimaryClip(ClipData.newPlainText("terminal", "$ ${b.cmd}\n${b.out.plain()}"))
            toast.show(context.getString(R.string.tm_copied))
        },
        onRetryStatus = {
            val a = active
            when {
                a == null || listFailed -> loadSerial++
                tabState.closed && sid != null -> scope.launch {
                    runSuspendCatching {
                        repository.terminals.createTerminal(hostId, sid, a.id, bashPath(), size.first, size.second)
                    }
                    TerminalHub.model(hostId, sid, a.id).reset()
                    reopen[a.id] = (reopen[a.id] ?: 0) + 1
                }
                else -> reopen[a.id] = (reopen[a.id] ?: 0) + 1
            }
        },
        prefill = prefill,
        onPrefilled = onPrefilled,
        onResize = { cols, rows ->
            size = cols to rows
            sid?.let { TerminalHub.resizeSession(hostId, it, cols, rows) }
        },
    )
}

/** Оболочка ждёт команду (а не занята программой и не пустой экран) — можно тихо настроить метки. */
internal fun looksIdle(screen: String): Boolean {
    val last = TerminalHub.stripAnsi(screen).lines().lastOrNull { it.isNotBlank() }?.trimEnd() ?: return false
    if (last.endsWith("%")) {
        val prev = last.getOrNull(last.length - 2)
        return prev == null || !prev.isDigit()
    }
    if (last.endsWith(">")) return !last.contains("</")
    return last.endsWith("$") || last.endsWith("#")
}

/** Вывод кончается приглашением bash/sh: «…$ » или «…# » (с пробелом после знака). */
internal fun looksLikeShellPrompt(output: String): Boolean {
    val last = TerminalHub.stripAnsi(output).substringAfterLast('\n')
    return last.endsWith("$ ") || last.endsWith("# ")
}
