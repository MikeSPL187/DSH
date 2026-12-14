package com.dsh.terminal

import com.dsh.core.data.DshRepository
import com.dsh.core.model.SecretScrubber
import com.dsh.core.model.runSuspendCatching
import com.dsh.core.protocol.TerminalConnection
import com.dsh.core.protocol.TerminalFrame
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
import kotlinx.coroutines.flow.mapNotNull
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
 * Потребляет типизированные [TerminalFrame] без двойного JSON и коалесирует [TermBlock.version] до 16 мс (`OPT-13`).
 */
object TerminalHub {
    private const val VERSION_COALESCE_MS = 16L

    private class TabSession(val key: String, val model: TermModel) {
        val state = MutableStateFlow(TabState())
        var conn: TerminalConnection? = null
        var collectJob: Job? = null
        var timeoutJob: Job? = null
        var publishJob: Job? = null
        var lastPublishAtMs: Long = 0L
        var attachSerial: Int = 0
    }

    private val lock = Any()
    private val sessions = HashMap<String, TabSession>()
    private val lastActive = HashMap<String, String>()
    private val standaloneSessions = HashMap<String, String>()
    @Volatile
    private var userFontSize: Float? = null

    private fun standaloneKey(host: String, workspacePath: String?): String = "$host|${workspacePath.orEmpty()}"

    fun standaloneSession(host: String, workspacePath: String?): String? = synchronized(lock) {
        standaloneSessions[standaloneKey(host, workspacePath)]
    }

    fun setStandaloneSession(host: String, workspacePath: String?, sid: String) = synchronized(lock) {
        standaloneSessions[standaloneKey(host, workspacePath)] = sid
    }

    fun fontSize(default: Float): Float = userFontSize ?: default

    fun setFontSize(size: Float) {
        userFontSize = size
    }

    private suspend fun <T> onMain(block: () -> T): T {
        val hasMain = runCatching { android.os.Looper.getMainLooper() != null }.getOrDefault(false)
        return if (hasMain) withContext(Dispatchers.Main.immediate) { block() } else block()
    }

    private fun runOnMainOrInline(block: () -> Unit) {
        val looper = runCatching { android.os.Looper.getMainLooper() }.getOrNull()
        if (looper == null || android.os.Looper.myLooper() == looper) {
            block()
        } else {
            android.os.Handler(looper).post(block)
        }
    }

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
            session.publishJob?.cancel()
            session.publishJob = null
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
                val frameFlow = activeConn.typedFrames ?: activeConn.frames.mapNotNull(::parseRawTerminalFrame)
                frameFlow.collect { frame ->
                    if (streamClosed) return@collect
                    onMain {
                        val current = synchronized(lock) { sessions[session.key] === session && session.attachSerial == serial }
                        if (!current || streamClosed) return@onMain
                        when (frame) {
                            is TerminalFrame.Snapshot -> {
                                flushVersionNow(session)
                                val idle = looksIdle(frame.screen)
                                frame.echo?.let { enabled ->
                                    session.model.echoEnabled = enabled
                                    if (!enabled) session.model.live?.hadMaskedInput = true
                                }
                                session.state.update { it.copy(writable = frame.writable, closed = frame.exited, failed = false) }
                                // Загружаем начальный снимок экрана, учитывая exited и пустой экран новой/занятой вкладки (DSH-195).
                                session.model.applySnapshot(frame.screen, idle = idle, exited = frame.exited)
                                if (!session.model.setupSent && idle && !frame.exited) sendSetup()
                            }
                            is TerminalFrame.Output -> {
                                val data = frame.data
                                val initialPrompt = !session.model.setupSent && session.model.blocks.isEmpty() &&
                                    looksLikeShellPrompt(data) && TerminalHub.stripAnsi(data).lines().count { it.isNotBlank() } <= 1
                                if (initialPrompt) {
                                    sendSetup()
                                } else {
                                    session.model.feed(data, deferPublish = true)
                                    scheduleVersionPublish(appScope, session, serial)
                                    if (!session.model.setupSent && looksLikeShellPrompt(data)) {
                                        flushVersionNow(session)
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
                            is TerminalFrame.State -> {
                                frame.echo?.let { enabled ->
                                    session.model.echoEnabled = enabled
                                    if (!enabled) session.model.live?.hadMaskedInput = true
                                }
                                session.state.update { it.copy(writable = frame.writable, closed = if (frame.exited) true else it.closed) }
                                if (frame.exited) {
                                    flushVersionNow(session)
                                    session.model.closed()
                                }
                            }
                            TerminalFrame.Closed -> {
                                streamClosed = true
                                flushVersionNow(session)
                                session.state.update { it.copy(connected = false, closed = true) }
                                session.model.closed()
                                // Прерываем collect, чтобы освободить collectJob (DSH-068).
                                throw TerminalStreamClosedSignal
                            }
                            is TerminalFrame.Error -> session.state.update { it.copy(failed = true) }
                        }
                    }
                }
                onMain {
                    flushVersionNow(session)
                    val stillCurrent = synchronized(lock) { sessions[session.key] === session && session.attachSerial == serial }
                    if (stillCurrent) session.state.update { it.copy(connected = false) }
                }
            } catch (_: TerminalStreamClosedSignal) {
                // Штатный выход из collect по кадру closed (DSH-068).
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                onMain {
                    flushVersionNow(session)
                    val stillCurrent = synchronized(lock) { sessions[session.key] === session && session.attachSerial == serial }
                    if (stillCurrent) {
                        session.state.update { it.copy(connected = false, failed = !it.closed) }
                        session.model.closed()
                    }
                }
            } finally {
                runCatching { conn?.close() }
                synchronized(lock) {
                    if (session.conn === conn) session.conn = null
                    if (session.attachSerial == serial) {
                        session.timeoutJob?.cancel()
                        session.timeoutJob = null
                        session.publishJob?.cancel()
                        session.publishJob = null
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

    private fun flushVersionNow(session: TabSession) {
        synchronized(lock) {
            session.publishJob?.cancel()
            session.publishJob = null
            session.lastPublishAtMs = System.currentTimeMillis()
        }
        session.model.flushPendingVersion()
    }

    private fun scheduleVersionPublish(appScope: CoroutineScope, session: TabSession, serial: Int) {
        val now = System.currentTimeMillis()
        val publishImmediately = synchronized(lock) {
            if (session.attachSerial != serial) return
            if (session.publishJob?.isActive == true) return
            if (now - session.lastPublishAtMs >= VERSION_COALESCE_MS) {
                session.lastPublishAtMs = now
                true
            } else {
                val waitMs = (VERSION_COALESCE_MS - (now - session.lastPublishAtMs)).coerceAtLeast(1L)
                session.publishJob = appScope.launch {
                    delay(waitMs)
                    onMain {
                        val active = synchronized(lock) {
                            if (sessions[session.key] === session && session.attachSerial == serial) {
                                session.publishJob = null
                                session.lastPublishAtMs = System.currentTimeMillis()
                                true
                            } else {
                                false
                            }
                        }
                        if (active) session.model.flushPendingVersion()
                    }
                }
                false
            }
        }
        if (publishImmediately) {
            session.model.flushPendingVersion()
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
                onMain {
                    val active = synchronized(lock) {
                        sessions[session.key] === session && session.attachSerial == serial
                    }
                    if (active) {
                        session.model.checkSetupTimeout()
                    }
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
        removed.publishJob?.cancel()
        runCatching { removed.conn?.close() }
        removed.conn = null
        runOnMainOrInline { removed.model.closed() }
    }

    fun dropSession(host: String, sid: String) {
        val prefix = "$host/$sid/"
        val removed = synchronized(lock) {
            lastActive.remove("$host/$sid")
            standaloneSessions.entries.removeAll { it.key.startsWith("$host|") && it.value == sid }
            val keys = sessions.keys.filter { it.startsWith(prefix) }
            keys.mapNotNull { key -> sessions.remove(key)?.also { it.attachSerial++ } }
        }
        removed.forEach { s ->
            s.collectJob?.cancel()
            s.timeoutJob?.cancel()
            s.publishJob?.cancel()
            runCatching { s.conn?.close() }
            s.conn = null
            runOnMainOrInline { s.model.closed() }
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

internal fun parseRawTerminalFrame(raw: String): TerminalFrame? {
    val frame = runCatching { Json.parseHostJson(raw) as? JsonObject }.getOrNull() ?: return null
    val type = frame.optString("type") ?: return null
    val info = frame["info"] as? JsonObject
    val infoState = info?.optString("state")
    val echo = (frame["echo"] as? JsonPrimitive)?.booleanOrNull
        ?: (info?.get("echo") as? JsonPrimitive)?.booleanOrNull
    return when (type) {
        "snapshot" -> {
            val writable = (frame["writable"] as? JsonPrimitive)?.booleanOrNull
                ?: (frame["writable"]?.toString() == "true")
            TerminalFrame.Snapshot(
                screen = frame.optString("screen").orEmpty(),
                writable = writable,
                exited = infoState == "exited",
                echo = echo,
            )
        }
        "output" -> TerminalFrame.Output(frame.optString("data").orEmpty())
        "state" -> {
            val writable = (frame["writable"] as? JsonPrimitive)?.booleanOrNull
                ?: (frame["writable"]?.toString() == "true")
            TerminalFrame.State(writable = writable, exited = infoState == "exited", echo = echo)
        }
        "closed" -> TerminalFrame.Closed
        "error" -> TerminalFrame.Error(frame.optString("message").orEmpty())
        else -> null
    }
}

private object TerminalStreamClosedSignal : CancellationException("terminal closed")

private val ANSI_CSI = Regex("\u001B\\[[0-?]*[ -/]*[@-~]")
private val ANSI_OSC = Regex("\u001B\\][^\u0007\u001B]*(?:\u0007|\u001B\\\\)")
