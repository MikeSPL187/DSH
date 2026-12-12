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
import androidx.compose.runtime.mutableStateListOf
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
import com.dsh.core.model.parseBoundedJson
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
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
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
                conn!!.frames.collect { raw ->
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
                            echo?.let { enabled ->
                                session.model.echoEnabled = enabled
                                if (!enabled) session.model.live?.hadMaskedInput = true
                            }
                            session.state.update {
                                it.copy(writable = writable, closed = exited, failed = false)
                            }
                            if (!session.model.setupSent && looksIdle(frame.optString("screen").orEmpty())) {
                                conn.write(session.model.setupLine())
                                scheduleSetupTimeout(appScope, session, serial)
                            }
                        }
                        "output" -> {
                            val data = frame.optString("data").orEmpty()
                            session.model.feed(data)
                            if (!session.model.setupSent && session.model.blocks.isEmpty() && looksLikeShellPrompt(data)) {
                                conn.write(session.model.setupLine())
                                scheduleSetupTimeout(appScope, session, serial)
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
                            session.state.update {
                                it.copy(writable = writable, closed = if (exited) true else it.closed)
                            }
                            if (exited) session.model.closed()
                        }
                        "closed" -> {
                            session.state.update { it.copy(connected = false, closed = true) }
                            session.model.closed()
                        }
                        "error" -> {
                            session.state.update { it.copy(failed = true) }
                        }
                    }
                }
                val stillCurrent = synchronized(lock) {
                    sessions[session.key] === session && session.attachSerial == serial
                }
                if (stillCurrent) {
                    session.state.update { it.copy(connected = false) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                val stillCurrent = synchronized(lock) {
                    sessions[session.key] === session && session.attachSerial == serial
                }
                if (stillCurrent) {
                    session.state.update { it.copy(connected = false, failed = !it.closed) }
                    session.model.closed()
                }
            } finally {
                runCatching { conn?.close() }
                synchronized(lock) {
                    if (session.conn === conn) {
                        session.conn = null
                    }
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
        conn.write(data)
        return true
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
            if (hadMaskedInput) return false
            if (TermHistory.containsSensitiveSecret(cmd)) return false
            if (TermHistory.containsSensitiveSecret(out.plain())) return false
            return true
        }
        activeModel?.blocks?.filter { it.isShareableFailed() }?.maxByOrNull { it.startedAt }?.let { return it }
        return otherModels.flatMap { it.blocks }.filter { it.isShareableFailed() }.maxByOrNull { it.startedAt }
    }

    fun setActive(host: String, sid: String, id: String) = synchronized(lock) {
        lastActive["$host/$sid"] = id
    }

    /** Идёт ли сейчас команда в любой вкладке (`npm run dev`, `./gradlew build`) — авто-сон её не обрывает (G-13). */
    fun anyLive(): Boolean = synchronized(lock) {
        sessions.values.any { s -> s.model.live != null }
    }
}

/** История команд для ↑ / ↓, Tab и подсказок `.tsug` — JSON в SharedPreferences на Dispatchers.IO, последние 100. */
object TermHistory {
    private const val PREFS = "dsh_terminal"
    private const val KEY_HISTORY_JSON = "history_json"
    private const val KEY_HISTORY_LEGACY = "history"
    private const val MAX = 100
    private val jsonCodec = Json { ignoreUnknownKeys = true }
    private val listSerializer = ListSerializer(String.serializer())
    private val writeLock = Any()
    private val pendingSnapshot = java.util.concurrent.atomic.AtomicReference<List<String>?>(null)

    val items = mutableStateListOf<String>()
    @Volatile
    private var loaded = false

    private val TOKEN_REGEX = Regex(
        """(?<![A-Za-z0-9_-])(?:sk-[A-Za-z0-9_-]{4,}|(?:ghp|gho|ghu|ghs|ghr|github_pat|glpat)_[A-Za-z0-9_-]{6,}|AIza[0-9A-Za-z_-]{10,}|AKIA[0-9A-Z]{8,})|(?i)\bBearer\s+\S{4,}|-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----""",
    )
    private val ASSIGN_SECRET_REGEX = Regex(
        """(?i)(?:password|passwd|pwd|secret|token|api[_-]?key|access[_-]?key|client[_-]?secret)\s*[:=]\s*\S+""",
    )
    private val URL_CREDS_REGEX = Regex("""https?://[^:\s/@]+:[^@\s]+@""")
    private val CLI_FLAG_REGEX = Regex(
        """(?i)(?:^|\s)(?:--password|--passwd|--token|--secret|--api-key)(?:=|\s+)\S+""",
    )
    private val TOOL_P_FLAG_REGEX = Regex(
        """(?i)(?:^|[\s;|&])(?:mysql|mariadb|mysqldump|unzip|7z|7za|sqlite3|psql)\b[^\n]*\s-p(?:=|\s*)\S+""",
    )
    private val SUDO_STDIN_REGEX = Regex("""(?i)\bsudo\b[^\n]*\s-S(?:\s|$)""")

    internal fun containsSensitiveSecret(cmd: String): Boolean =
        TOKEN_REGEX.containsMatchIn(cmd) ||
            ASSIGN_SECRET_REGEX.containsMatchIn(cmd) ||
            URL_CREDS_REGEX.containsMatchIn(cmd) ||
            CLI_FLAG_REGEX.containsMatchIn(cmd) ||
            TOOL_P_FLAG_REGEX.containsMatchIn(cmd) ||
            SUDO_STDIN_REGEX.containsMatchIn(cmd)

    internal fun shouldRecord(
        cmd: String,
        isStdin: Boolean = false,
        echoEnabled: Boolean = true,
    ): Boolean {
        if (isStdin || !echoEnabled) return false
        if (cmd.isBlank()) return false
        if (cmd.first().isWhitespace()) return false
        if (containsSensitiveSecret(cmd)) return false
        return true
    }

    internal fun encodeJson(history: List<String>): String =
        jsonCodec.encodeToString(listSerializer, history)

    internal fun decodeJson(raw: String): List<String> {
        val arr = runCatching { jsonCodec.parseBoundedJson(raw) as? JsonArray }.getOrNull() ?: return emptyList()
        return arr.mapNotNull { el ->
            (el as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
        }
    }

    internal fun loadFromPrefs(context: Context): List<String> = synchronized(writeLock) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val rawJson = prefs.getString(KEY_HISTORY_JSON, null)
        if (rawJson != null) {
            return@synchronized decodeJson(rawJson).filter { shouldRecord(it) }.takeLast(MAX)
        }
        val legacy = prefs.getString(KEY_HISTORY_LEGACY, null)
        if (legacy == null) return@synchronized emptyList()
        val migrated = legacy.split('\n')
            .filter { shouldRecord(it) }
            .takeLast(MAX)
        prefs.edit()
            .putString(KEY_HISTORY_JSON, encodeJson(migrated))
            .remove(KEY_HISTORY_LEGACY)
            .commit()
        migrated
    }

    internal fun saveSnapshot(context: Context, snapshot: List<String>) = synchronized(writeLock) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_HISTORY_JSON, encodeJson(snapshot))
            .remove(KEY_HISTORY_LEGACY)
            .commit()
    }

    suspend fun load(context: Context) {
        if (loaded) return
        val appContext = context.applicationContext
        val restored = withContext(Dispatchers.IO) {
            loadFromPrefs(appContext)
        }
        withContext(Dispatchers.Main.immediate) {
            if (!loaded) {
                loaded = true
                val existing = items.toList()
                items.clear()
                val merged = (restored + existing.filter { it !in restored }).takeLast(MAX)
                items.addAll(merged)
            }
        }
    }

    fun add(
        context: Context,
        rawCmd: String,
        scope: CoroutineScope,
        isStdin: Boolean = false,
        echoEnabled: Boolean = true,
    ) {
        if (!shouldRecord(rawCmd, isStdin = isStdin, echoEnabled = echoEnabled)) return
        val cmd = rawCmd.trim()
        if (items.lastOrNull() != cmd) items.add(cmd)
        while (items.size > MAX) items.removeAt(0)
        val snapshot = items.toList()
        pendingSnapshot.set(snapshot)
        val appContext = context.applicationContext
        scope.launch(Dispatchers.IO) {
            synchronized(writeLock) {
                val latest = pendingSnapshot.get() ?: return@synchronized
                saveSnapshotLocked(appContext, latest)
            }
        }
    }

    private fun saveSnapshotLocked(context: Context, snapshot: List<String>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_HISTORY_JSON, encodeJson(snapshot))
            .remove(KEY_HISTORY_LEGACY)
            .commit()
    }

    internal fun resetForTest() {
        loaded = false
        pendingSnapshot.set(null)
        items.clear()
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

    // Список вкладок; пустой — создаём первую оболочку.
    LaunchedEffect(hostId, effectiveSessionId, loadSerial) {
        val sid = effectiveSessionId ?: return@LaunchedEffect
        listFailed = false
        shells = runSuspendCatching { repository.terminals.listTerminalShells(hostId, sid) }.getOrDefault(emptyList())
        var list = runSuspendCatching { repository.terminals.listTerminals(hostId, sid) }.getOrDefault(emptyList())
        if (list.isEmpty()) {
            val id = activeId ?: "main"
            runSuspendCatching {
                repository.terminals.createTerminal(hostId, sid, id, bashPath(), size.first, size.second)
            }
            list = runSuspendCatching { repository.terminals.listTerminals(hostId, sid) }.getOrDefault(emptyList())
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
                tabs = runSuspendCatching { repository.terminals.listTerminals(hostId, sid) }.getOrDefault(tabs)
                if (made != null) {
                    activeId = made.id; TerminalHub.setActive(hostId, sid, made.id)
                    toast.show(context.getString(R.string.tm_add_toast, made.shellName.ifBlank { "bash" }))
                }
            }
        },
        onCloseTab = { id ->
            if (sid != null) {
                TerminalHub.drop(hostId, sid, id)
                if (activeId == id) activeId = null
                // Закрываем PTY на appScope, чтобы уход с экрана не отменил запрос и не оставил процесс в Host.
                appScope.launch {
                    runSuspendCatching { repository.terminals.closeTerminal(hostId, sid, id) }
                    withContext(Dispatchers.Main.immediate) { loadSerial++ }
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
            TermHistory.add(context, cleaned, scope = appScope, echoEnabled = m.echoEnabled)
            if (cmd == "clear") {
                m.clearLocal(true)
                TerminalHub.write(hostId, s, a.id, "clear\r")
                return@TerminalScreen
            }
            m.submit(cmd)
            TerminalHub.write(hostId, s, a.id, TermPaste.toPtyPayload(cleaned))
        },
        onStdin = { text ->
            val s = sid ?: return@TerminalScreen
            val a = active ?: return@TerminalScreen
            if (TerminalHub.write(hostId, s, a.id, TermPaste.toPtyPayload(text))) {
                model?.markStdinSubmitted()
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
    // Без escape-последовательностей: bash печатает `ESC[?2004h` (bracketed paste) вокруг приглашения,
    // и строка «…# ESC[?2004h» не считалась ожиданием — настройка меток не уходила, у блоков не было кода.
    val plain = screen.replace(ANSI_CSI, "").replace(ANSI_OSC, "").replace("\r", "")
    val last = plain.lines().lastOrNull { it.isNotBlank() }?.trimEnd() ?: return false
    if (last.endsWith("%")) {
        // Прогресс-бары вроде «Downloading 45%» — не приглашение zsh.
        val prev = last.getOrNull(last.length - 2)
        if (prev != null && prev.isDigit()) return false
        return true
    }
    if (last.endsWith(">")) {
        // HTML/XML-теги (`</div>`) — не приглашение оболочки.
        if (last.contains("</")) return false
        return true
    }
    return last.endsWith("$") || last.endsWith("#")
}

/** Вывод кончается приглашением bash/sh: «…$ » или «…# » (с пробелом после знака). */
internal fun looksLikeShellPrompt(output: String): Boolean {
    val plain = output.replace(ANSI_CSI, "").replace(ANSI_OSC, "").replace("\r", "")
    val last = plain.substringAfterLast('\n')
    return last.endsWith("$ ") || last.endsWith("# ")
}

private val ANSI_CSI = Regex("\u001B\\[[0-?]*[ -/]*[@-~]")
private val ANSI_OSC = Regex("\u001B\\][^\u0007\u001B]*(?:\u0007|\u001B\\\\)")
