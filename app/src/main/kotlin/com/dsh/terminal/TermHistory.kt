package com.dsh.terminal

import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import com.dsh.core.model.parseBoundedJson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.atomic.AtomicReference

/** История команд для ↑ / ↓, Tab и подсказок `.tsug` — JSON в SharedPreferences на Dispatchers.IO, последние 100. */
object TermHistory {
    private const val PREFS = "dsh_terminal"
    private const val KEY_HISTORY_JSON = "history_json"
    private const val KEY_HISTORY_LEGACY = "history"
    private const val MAX = 100
    private val jsonCodec = Json { ignoreUnknownKeys = true }
    private val listSerializer = ListSerializer(String.serializer())
    private val writeLock = Any()
    private val pendingSnapshot = AtomicReference<List<String>?>(null)

    val items = mutableStateListOf<String>()
    @Volatile
    private var loaded = false
    @Volatile
    private var loadDeferred: CompletableDeferred<Unit>? = null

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
        val deferred = synchronized(writeLock) {
            if (loaded) return
            loadDeferred?.let { existing ->
                existing to false
            } ?: CompletableDeferred<Unit>().also { loadDeferred = it } to true
        }
        if (!deferred.second) {
            deferred.first.await()
            return
        }
        val appContext = context.applicationContext
        try {
            val restored = withContext(Dispatchers.IO) {
                loadFromPrefs(appContext)
            }
            var needResave: Pair<List<String>, Long>? = null
            withContext(Dispatchers.Main.immediate) {
                if (!loaded) {
                    loaded = true
                    val existing = items.toList()
                    items.clear()
                    val merged = (restored + existing.filter { it !in restored }).takeLast(MAX)
                    items.addAll(merged)
                    val ver = addVersion.get()
                    if (existing.isNotEmpty()) {
                        // Обновляем pendingSnapshot сразу на Main.immediate до выхода в IO, чтобы отмена не затёрла историю (P1-2).
                        pendingSnapshot.set(merged)
                        needResave = merged to ver
                    }
                }
            }
            needResave?.let { (merged, capturedVer) ->
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                    synchronized(writeLock) {
                        // Не затираем более свежую команду, добавленную через add() после loaded = true (C-32, DSH-154).
                        if (addVersion.get() == capturedVer) {
                            pendingSnapshot.set(merged)
                            saveSnapshotLocked(appContext, merged)
                        } else {
                            pendingSnapshot.get()?.let { latest -> saveSnapshotLocked(appContext, latest) }
                        }
                    }
                }
            }
        } finally {
            // Если корутина load() отменена до установки loaded = true, сбрасываем loadDeferred для повторной загрузки (C-32, DSH-154).
            synchronized(writeLock) {
                if (!loaded && loadDeferred === deferred.first) {
                    loadDeferred = null
                }
            }
            deferred.first.complete(Unit)
        }
    }

    private val addVersion = java.util.concurrent.atomic.AtomicLong(0L)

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
        addVersion.incrementAndGet()
        pendingSnapshot.set(snapshot)
        val appContext = context.applicationContext
        scope.launch(Dispatchers.IO) {
            // Дожидаемся завершения load(), чтобы первая команда не вытеснила историю с диска (DSH-154).
            loadDeferred?.await()
            synchronized(writeLock) {
                val latest = pendingSnapshot.get() ?: return@synchronized
                val toPersist = if (!loaded) {
                    val disk = loadFromPrefs(appContext)
                    (disk + latest.filter { it !in disk }).takeLast(MAX)
                } else {
                    latest
                }
                saveSnapshotLocked(appContext, toPersist)
            }
        }
    }

    fun clear(context: Context, scope: CoroutineScope) {
        loaded = true
        items.clear()
        addVersion.incrementAndGet()
        pendingSnapshot.set(emptyList())
        val appContext = context.applicationContext
        scope.launch(Dispatchers.IO) {
            loadDeferred?.await()
            synchronized(writeLock) {
                loaded = true
                val latest = pendingSnapshot.get() ?: emptyList()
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
        loadDeferred = null
        pendingSnapshot.set(null)
        items.clear()
    }
}
