package com.dsh.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import com.dsh.core.model.SecretScrubber
import com.dsh.core.model.TerminalInfo
import com.dsh.core.model.runSuspendCatching
import com.dsh.core.protocol.TerminalConnection
import com.dsh.core.protocol.optString
import com.dsh.core.protocol.parseHostJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** Состояние подключения одной вкладки терминала. */
data class TabState(
    val connected: Boolean = false,
    val writable: Boolean = false,
    val closed: Boolean = false,
    val failed: Boolean = false,
)

/**
 * Process-scoped менеджер вкладок терминала (`applicationScope`): уход со страницы
 * и поворот экрана не разрывают поток PTY и не теряют вывод выполняющейся команды.
 */
object TerminalHub {
    private class TabSession(val key: String, val model: TermModel) {
        val state = MutableStateFlow(TabState())
        var conn: TerminalConnection? = null
        var collectJob: Job? = null
        var timeoutJob: Job? = null
        var attachSerial: Int = 0
    }

    private val lock = Any()
    private val sessions = HashMap<String, TabSession>()
    private val lastActive = HashMap<String, String>()

    private fun keyFor(host: String, sid: String, id: String): String = "$host/$sid/$id"

    private fun sessionLocked(host: String, sid: String, id: String): TabSession =
        sessions.getOrPut(keyFor(host, sid, id)) { TabSession(keyFor(host, sid, id), TermModel(id)) }

    fun model(host: String, sid: String, id: String): TermModel = synchronized(lock) {
        sessionLocked(host, sid, id).model
    }

    fun stateFlow(host: String, sid: String, id: String): StateFlow<TabState> = synchronized(lock) {
        sessionLocked(host, sid, id).state.asStateFlow()
    }

    fun isConnected(host: String, sid: String, id: String): Boolean = synchronized(lock) {
        val s = sessions[keyFor(host, sid, id)] ?: return false
        s.conn != null && s.state.value.connected
    }

    fun attach(
        appScope: CoroutineScope,
        repository: DshRepository,
        hostId: String,
        sid: String,
        tabId: String,
        cols: Int,
        rows: Int,
        forceReconnect: Boolean = false,
    ) {
        val session: TabSession
        val serial: Int
        synchronized(lock) {
            session = sessionLocked(hostId, sid, tabId)
            if (!forceReconnect && session.collectJob?.isActive == true) {
                return
            }
            session.collectJob?.cancel()
            session.timeoutJob?.cancel()
            session.timeoutJob = null
            runCatching { session.conn?.close() }
            session.conn = null
            serial = ++session.attachSerial
            session.state.value = TabState()
        }

        val job = appScope.launch {
            val conn = runSuspendCatching {
                repository.terminals.openTerminal(hostId, sid, cols, rows, tabId)
            }.getOrNull()

            val accepted = synchronized(lock) {
                val current = sessions[session.key] === session && session.attachSerial == serial
                if (current && conn != null) {
                    session.conn = conn
                    session.state.value = TabState(connected = true)
                    true
                } else {
                    if (current && conn == null) {
                        session.state.value = TabState(failed = true)
                    }
                    false
                }
            }
            if (!accepted) {
                if (conn != null) runCatching { conn.close() }
                return@launch
            }

            try {
                var streamClosed = false
                val activeConn = conn!!
                fun sendSetup() {
                    activeConn.write(session.model.setupLine())
                    scheduleSetupTimeout(appScope, session, serial)
                }
                activeConn.frames.collect { raw ->
                    if (streamClosed) return@collect
                    val frame = runCatching { Json.parseHostJson(raw) as? JsonObject }.getOrNull() ?: return@collect
                    val type = frame.optString("type") ?: return@collect
                    val info = frame["info"] as? JsonObject
                    val infoState = info?.optString("state")
                    val echo = (frame["echo"] as? JsonPrimitive)?.booleanOrNull
                        ?: (info?.get("echo") as? JsonPrimitive)?.booleanOrNull
                    when (type) {
                        "snapshot" -> {
                            val writable = (frame["writable"] as? JsonPrimitive)?.booleanOrNull
                                ?: (frame["writable"]?.toString() == "true")
                            val exited = infoState == "exited"
                            val screen = frame.optString("screen").orEmpty()
                            val idle = looksIdle(screen)
                            echo?.let { enabled ->
                                session.model.echoEnabled = enabled
                                if (!enabled) session.model.live?.hadMaskedInput = true
                            }
                            session.state.update { it.copy(writable = writable, closed = exited, failed = false) }
                            // Загружаем начальный снимок экрана, учитывая exited и пустой экран новой/занятой вкладки (DSH-195).
                            session.model.applySnapshot(screen, idle = idle, exited = exited)
                            if (!session.model.setupSent && idle && !exited) sendSetup()
                        }
                        "output" -> {
                            val data = frame.optString("data").orEmpty()
                            val initialPrompt = !session.model.setupSent && session.model.blocks.isEmpty() &&
                                looksLikeShellPrompt(data) && TerminalHub.stripAnsi(data).lines().count { it.isNotBlank() } <= 1
                            if (initialPrompt) {
                                sendSetup()
                            } else {
                                session.model.feed(data)
                                if (!session.model.setupSent && looksLikeShellPrompt(data)) {
                                    session.model.finishAttachedLiveBlock()
                                    sendSetup()
                                }
                            }
                            if (session.model.integrated) {
                                synchronized(lock) {
                                    if (session.attachSerial == serial) {
                                        session.timeoutJob?.cancel()
                                        session.timeoutJob = null
                                    }
                                }
                            }
                        }
                        "state" -> {
                            val writable = (frame["writable"] as? JsonPrimitive)?.booleanOrNull
                                ?: (frame["writable"]?.toString() == "true")
                            val exited = infoState == "exited"
                            echo?.let { enabled ->
                                session.model.echoEnabled = enabled
                                if (!enabled) session.model.live?.hadMaskedInput = true
                            }
                            session.state.update { it.copy(writable = writable, closed = if (exited) true else it.closed) }
                            if (exited) session.model.closed()
                        }
                        "closed" -> {
                            streamClosed = true
                            session.state.update { it.copy(connected = false, closed = true) }
                            session.model.closed()
                            // Прерываем collect, чтобы освободить collectJob (DSH-068).
                            throw TerminalStreamClosedSignal
                        }
                        "error" -> session.state.update { it.copy(failed = true) }
                    }
                }
                val stillCurrent = synchronized(lock) { sessions[session.key] === session && session.attachSerial == serial }
                if (stillCurrent) session.state.update { it.copy(connected = false) }
            } catch (_: TerminalStreamClosedSignal) {
                // Штатный выход из collect по кадру closed (DSH-068).
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                val stillCurrent = synchronized(lock) { sessions[session.key] === session && session.attachSerial == serial }
                if (stillCurrent) {
                    session.state.update { it.copy(connected = false, failed = !it.closed) }
                    session.model.closed()
                }
            } finally {
                runCatching { conn?.close() }
                synchronized(lock) {
                    if (session.conn === conn) session.conn = null
                    if (session.attachSerial == serial) {
                        session.timeoutJob?.cancel()
                        session.timeoutJob = null
                    }
                }
            }
        }
        synchronized(lock) {
            if (sessions[session.key] === session && session.attachSerial == serial) {
                session.collectJob = job
            } else {
                job.cancel()
            }
        }
    }

    private fun scheduleSetupTimeout(
        appScope: CoroutineScope,
        session: TabSession,
        serial: Int,
    ) {
        synchronized(lock) {
            if (session.attachSerial != serial || session.model.integrated || !session.model.setupSent) return
            if (session.timeoutJob?.isActive == true) return
            session.timeoutJob = appScope.launch {
                delay(TermModel.SETUP_TIMEOUT_MS + 100L)
                val active = synchronized(lock) {
                    sessions[session.key] === session && session.attachSerial == serial
                }
                if (active) {
                    session.model.checkSetupTimeout()
                }
            }
        }
    }

    fun write(hostId: String, sid: String, tabId: String, data: String): Boolean {
        val conn = synchronized(lock) { sessions[keyFor(hostId, sid, tabId)]?.conn } ?: return false
        return conn.write(data)
    }

    fun resize(hostId: String, sid: String, tabId: String, cols: Int, rows: Int) {
        val conn = synchronized(lock) { sessions[keyFor(hostId, sid, tabId)]?.conn } ?: return
        conn.resize(cols, rows)
    }

    fun resizeSession(hostId: String, sid: String, cols: Int, rows: Int) {
        val prefix = "$hostId/$sid/"
        val conns = synchronized(lock) {
            sessions.entries.filter { it.key.startsWith(prefix) }.mapNotNull { it.value.conn }
        }
        conns.forEach { it.resize(cols, rows) }
    }

    fun drop(host: String, sid: String, id: String) {
        val removed = synchronized(lock) {
            val s = sessions.remove(keyFor(host, sid, id))
            if (s != null) s.attachSerial++
            if (lastActive["$host/$sid"] == id) lastActive.remove("$host/$sid")
            s
        } ?: return
        removed.collectJob?.cancel()
        removed.timeoutJob?.cancel()
        runCatching { removed.conn?.close() }
        removed.conn = null
        removed.model.closed()
    }

    fun dropSession(host: String, sid: String) {
        val prefix = "$host/$sid/"
        val removed = synchronized(lock) {
            lastActive.remove("$host/$sid")
            val keys = sessions.keys.filter { it.startsWith(prefix) }
            keys.mapNotNull { key -> sessions.remove(key)?.also { it.attachSerial++ } }
        }
        removed.forEach { s ->
            s.collectJob?.cancel()
            s.timeoutJob?.cancel()
            runCatching { s.conn?.close() }
            s.conn = null
            s.model.closed()
        }
    }

    /** Закрыть все PTY вкладки сессии на Host (без утечки процессов) и очистить локальные подключения. */
    fun closeAndDropSession(
        appScope: CoroutineScope,
        repository: DshRepository,
        host: String,
        sid: String,
    ) {
        val prefix = "$host/$sid/"
        val tabIds = synchronized(lock) {
            sessions.entries
                .filter { it.key.startsWith(prefix) }
                .map { it.value.model.id }
        }
        dropSession(host, sid)
        if (tabIds.isNotEmpty()) {
            appScope.launch(Dispatchers.IO) {
                tabIds.forEach { tabId ->
                    runSuspendCatching { repository.terminals.closeTerminal(host, sid, tabId) }
                }
            }
        }
    }

    fun active(host: String, sid: String): String? = synchronized(lock) { lastActive["$host/$sid"] }

    /**
     * Последняя команда с ошибкой в активной вкладке (или других вкладках этой же сессии) — для `@terminal`.
     * Строго изолирована по `(host, sid)` и исключает блоки с паролями, скрытым вводом или секретами.
     */
    fun lastFailed(host: String, sid: String): TermBlock? {
        val prefix = "$host/$sid/"
        val activeTabId: String?
        val activeModel: TermModel?
        val otherModels: List<TermModel>
        synchronized(lock) {
            activeTabId = lastActive["$host/$sid"]
            activeModel = activeTabId?.let { sessions[keyFor(host, sid, it)]?.model }
            otherModels = sessions.entries
                .filter { it.key.startsWith(prefix) && it.value.model !== activeModel }
                .map { it.value.model }
        }
        fun TermBlock.isShareableFailed(): Boolean {
            if (state != BlockState.Err) return false
            return isShareableBlock()
        }
        activeModel?.blocks?.filter { it.isShareableFailed() }?.maxByOrNull { it.startedAt }?.let { return it }
        return otherModels.flatMap { it.blocks }.filter { it.isShareableFailed() }.maxByOrNull { it.startedAt }
    }

    fun stripAnsi(text: String): String =
        text.replace(ANSI_CSI, "").replace(ANSI_OSC, "").replace("\r", "")

    private fun TermBlock.isShareableBlock(): Boolean {
        if (cmd.isBlank() || hadMaskedInput) return false
        if (TermHistory.containsSensitiveSecret(cmd)) return false
        if (TermHistory.containsSensitiveSecret(stripAnsi(out.plain()))) return false
        return true
    }

    /**
     * Последние безопасные для отправки блоки терминала сессии `(host, sid)` — для `@terminal`.
     * Исключает блоки со скрытым вводом (`hadMaskedInput`) и секретами, очищая ANSI-последовательности.
     */
    fun recentShareableBlocks(host: String, sid: String, limit: Int = 5): List<TermBlock> {
        if (limit <= 0) return emptyList()
        val prefix = "$host/$sid/"
        val models: List<TermModel> = synchronized(lock) {
            val activeTabId = lastActive["$host/$sid"]
            val activeModel = activeTabId?.let { sessions[keyFor(host, sid, it)]?.model }
            val others = sessions.entries
                .filter { it.key.startsWith(prefix) && it.value.model !== activeModel }
                .map { it.value.model }
            listOfNotNull(activeModel) + others
        }
        return models
            .flatMap { it.blocks.toList() }
            .filter { it.isShareableBlock() }
            .sortedBy { it.startedAt }
            .takeLast(limit)
    }

    /** Сформировать очищенный от ANSI и секретов текст последних блоков `@terminal`. */
    fun formatShareableContext(host: String, sid: String, limit: Int = 5, maxChars: Int = 6_000): String {
        val blocks = recentShareableBlocks(host, sid, limit)
        if (blocks.isEmpty()) return ""
        val sb = StringBuilder()
        for (b in blocks) {
            val cleanCmd = SecretScrubber.scrub(stripAnsi(b.cmd).trim())
            val cleanOut = SecretScrubber.scrub(stripAnsi(b.out.plain()).trim())
            val exitTag = b.code?.let { " (exit $it)" }.orEmpty()
            sb.append("$ ").append(cleanCmd).append(exitTag).append('\n')
            if (cleanOut.isNotEmpty()) sb.append(cleanOut).append('\n')
            sb.append('\n')
        }
        val rendered = sb.toString().trim()
        return if (rendered.length <= maxChars) rendered else rendered.takeLast(maxChars)
    }

    fun setActive(host: String, sid: String, id: String) = synchronized(lock) {
        lastActive["$host/$sid"] = id
    }

    /** Идёт ли сейчас команда в любой вкладке (`npm run dev`, `./gradlew build`) — авто-сон её не обрывает (G-13). */
    fun anyLive(): Boolean = synchronized(lock) {
        sessions.values.any { s -> s.model.live != null }
    }
}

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
) {
    var createdSessionId by androidx.compose.runtime.saveable.rememberSaveable(hostId, sessionId) { mutableStateOf<String?>(null) }
    val effectiveSessionId = sessionId ?: createdSessionId
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val appScope = (context.applicationContext as? DshApplication)?.applicationScope ?: scope
    val toast = rememberToast()
    val codeSize = LocalCodeFontSize.current
    var fontSize by remember(codeSize) { mutableStateOf(codeSize - 0.5f) }
    var tabs by remember(hostId, effectiveSessionId) { mutableStateOf<List<TerminalInfo>>(emptyList()) }
    var shells by remember(hostId, effectiveSessionId) { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var activeId by remember(hostId, effectiveSessionId) { mutableStateOf(effectiveSessionId?.let { TerminalHub.active(hostId, it) }) }
    var loadSerial by remember { mutableIntStateOf(0) }
    var listFailed by remember(hostId, effectiveSessionId) { mutableStateOf(false) }
    LaunchedEffect(hostId, sessionId, loadSerial) {
        if (sessionId == null && createdSessionId == null) {
            val made = runSuspendCatching {
                repository.createSession(hostId, context.getString(R.string.terminal_title), workspacePath).getOrNull()
            }.getOrNull()
            createdSessionId = made?.sessionId
            if (made == null) listFailed = true else repository.watchSession(hostId, made.sessionId)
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
        onFont = {
            fontSize = if (fontSize >= 14f) 11.5f else fontSize + 1.25f
            toast.show(context.getString(R.string.tm_font_toast, java.text.DecimalFormat("0.##").format(fontSize)))
        },
        onClear = { model?.clearLocal(false) },
        onSelectTab = { id -> activeId = id; sid?.let { TerminalHub.setActive(hostId, it, id) } },
        onAddTab = {
            if (sid != null) scope.launch {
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
                }
            }
        },
        onCloseTab = { id ->
            if (sid != null) {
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
                        val msg = com.dsh.core.model.Tr.t("Couldn't close terminal", "Не удалось закрыть терминал")
                        withContext(Dispatchers.Main.immediate) { toast.show(msg) }
                    }
                }
            }
        },
        onRun = { rawCmd ->
            val s = sid ?: return@TerminalScreen
            val a = active ?: return@TerminalScreen
            val m = model ?: return@TerminalScreen
            if (!TerminalHub.isConnected(hostId, s, a.id)) return@TerminalScreen
            val cleaned = TermPaste.clean(rawCmd)
            val cmd = cleaned.trim()
            if (cmd.isEmpty()) return@TerminalScreen
            if (cmd == "clear") {
                if (TerminalHub.write(hostId, s, a.id, "clear\r")) {
                    TermHistory.add(context, cleaned, scope = appScope, echoEnabled = m.echoEnabled)
                    m.clearLocal(true)
                } else {
                    toast.show(com.dsh.core.model.Tr.t("Command wasn't sent", "Команда не отправлена"))
                }
                return@TerminalScreen
            }
            val block = m.submit(cmd)
            if (TerminalHub.write(hostId, s, a.id, TermPaste.toPtyPayload(cleaned))) {
                TermHistory.add(context, cleaned, scope = appScope, echoEnabled = m.echoEnabled)
            } else {
                m.rollbackSubmit(block)
                toast.show(com.dsh.core.model.Tr.t("Command wasn't sent", "Команда не отправлена"))
            }
        },
        onStdin = { text ->
            val s = sid ?: return@TerminalScreen
            val a = active ?: return@TerminalScreen
            if (TerminalHub.write(hostId, s, a.id, TermPaste.toPtyPayload(text))) {
                model?.markStdinSubmitted()
            } else {
                toast.show(com.dsh.core.model.Tr.t("Input wasn't sent", "Ввод не отправлен"))
            }
        },
        onRaw = { raw ->
            val s = sid ?: return@TerminalScreen
            val a = active ?: return@TerminalScreen
            TerminalHub.write(hostId, s, a.id, raw)
        },
        onExplain = { b ->
            val e = Explain()
            b.explain = e
            scope.launch { TermExplainer.explain(context, b, e) }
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

private object TerminalStreamClosedSignal : CancellationException("terminal closed")

private val ANSI_CSI = Regex("\u001B\\[[0-?]*[ -/]*[@-~]")
private val ANSI_OSC = Regex("\u001B\\][^\u0007\u001B]*(?:\u0007|\u001B\\\\)")
