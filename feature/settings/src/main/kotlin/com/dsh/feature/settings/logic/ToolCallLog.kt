package com.dsh.feature.settings.logic

import com.dsh.core.model.ChatMessage
import com.dsh.core.model.MessageBlock
import com.dsh.core.model.MessageBlocksCodec
import com.dsh.core.model.MessageRole
import com.dsh.core.model.SecretScrubber
import com.dsh.core.model.resolvedBlocks
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject

/**
 * Журнал вызовов инструментов агента: из него берутся «Журнал вызовов», счётчики
 * «вызовов за неделю / ошибок / последний» и список инструментов плагина.
 *
 * Пишется по готовым сообщениям `TOOL` (`\u0002TOOL\u0002id\u0002name\u0002status\u0002body\u0002args`)
 * и по ответам на запросы одобрения. Хранится последние [MAX] записей.
 */
object ToolCallLog {
    private const val PREFS = "dsh_tool_log"
    private const val MAX = 600

    /** [status]: `ok`, `err`, `ask` (спрашивали разрешение), `deny` (отклонено). */
    data class Entry(val callId: String, val tool: String, val at: Long, val durationMs: Long?, val status: String, val result: String)

    var entries by mutableStateOf<List<Entry>>(emptyList())
        private set

    private val lock = Any()
    private var app: Context? = null
    private val started = LinkedHashMap<String, Long>()

    fun init(context: Context) {
        synchronized(lock) {
            app = context.applicationContext
            val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("log", "[]")
            entries = runCatching {
                val a = JSONArray(raw)
                (0 until a.length()).mapNotNull { i ->
                    runCatching {
                        val o = a.getJSONObject(i)
                        Entry(o.optString("id"), o.optString("t"), o.optLong("at"), o.optLong("d", -1).takeIf { it >= 0 }, o.optString("s"), o.optString("r"))
                    }.getOrNull()
                }
            }.getOrDefault(emptyList())
        }
    }

    /** Разобрать типизированное сообщение `TOOL`; возвращает true, если журнал изменился. */
    fun ingest(message: ChatMessage): Boolean {
        if (message.role != MessageRole.TOOL) return false
        val blocks = message.resolvedBlocks()
        return synchronized(lock) {
            var changed = false
            for (block in blocks) {
                when (block) {
                    is MessageBlock.ToolCall -> {
                        recordStartedLocked(block.callId, message.createdAt)
                    }
                    is MessageBlock.ToolResult -> {
                        val s = if (block.isError || block.status.equals("error", true)) "err" else "ok"
                        if (entries.none { it.callId == block.callId && it.status == s }) {
                            val start = started.remove(block.callId)
                            addLocked(Entry(block.callId, block.name, message.createdAt, start?.let { message.createdAt - it }, s, summarize(block.output)))
                            changed = true
                        }
                    }
                    else -> Unit
                }
            }
            changed
        }
    }

    /** Разобрать строковое сообщение `TOOL` (включая старый `\u0002`-формат); возвращает true, если журнал изменился. */
    fun ingest(content: String, at: Long = System.currentTimeMillis()): Boolean {
        val blocks = MessageBlocksCodec.decode(content, MessageRole.TOOL)
        return synchronized(lock) {
            var changed = false
            for (block in blocks) {
                when (block) {
                    is MessageBlock.ToolCall -> {
                        recordStartedLocked(block.callId, at)
                    }
                    is MessageBlock.ToolResult -> {
                        val s = if (block.isError || block.status.equals("error", true)) "err" else "ok"
                        if (entries.none { it.callId == block.callId && it.status == s }) {
                            val start = started.remove(block.callId)
                            addLocked(Entry(block.callId, block.name, at, start?.let { at - it }, s, summarize(block.output)))
                            changed = true
                        }
                    }
                    else -> Unit
                }
            }
            changed
        }
    }

    /** Запрос одобрения: разрешён ли и кто ответил. */
    fun approval(tool: String, approved: Boolean, byUser: Boolean, at: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            addLocked(Entry("ask-$at-$tool", tool, at, null, if (approved) "ask" else "deny", if (byUser) (if (approved) "allowed" else "denied") else (if (approved) "auto-allowed" else "auto-denied")))
        }
    }

    private fun recordStartedLocked(callId: String, at: Long) {
        started[callId] = at
        if (started.size > MAX * 2) {
            val iter = started.entries.iterator()
            while (started.size > MAX && iter.hasNext()) {
                iter.next()
                iter.remove()
            }
        }
    }

    private fun summarize(body: String): String =
        SecretScrubber.scrub(body).lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty().take(140)

    private fun addLocked(e: Entry) {
        val next = (listOf(e) + entries).take(MAX)
        entries = next
        val a = JSONArray()
        next.forEach { x -> a.put(JSONObject().put("id", x.callId).put("t", x.tool).put("at", x.at).put("d", x.durationMs ?: -1).put("s", x.status).put("r", x.result)) }
        app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putString("log", a.toString())?.apply()
    }

    fun clear() {
        synchronized(lock) {
            started.clear()
            entries = emptyList()
            app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.clear()?.apply()
        }
    }

    /**
     * Принадлежит ли инструмент [tool] плагину с именем пакета [pkg] и названием [title]:
     * по префиксу имени (`git.log`, `git_log`, `git__log` → «git»).
     */
    fun belongs(tool: String, pkg: String, title: String): Boolean {
        val t = tool.lowercase()
        val keys = buildSet {
            val short = pkg.substringAfterLast('/').lowercase().removePrefix("dsh-plugin-").removePrefix("dsh-").removePrefix("plugin-").removeSuffix("-plugin")
            add(short); add(short.replace("-", "")); add(short.substringBefore('-'))
            add(title.lowercase().substringBefore(' '))
        }.filter { it.length >= 3 }
        val prefix = t.split('.', '_', ':', '/').firstOrNull().orEmpty()
        return keys.any { k -> prefix == k || t.startsWith("$k.") || t.startsWith("${k}_") || t.startsWith("${k}__") || t.startsWith("$k:") }
    }
}

/**
 * Режимы инструментов: `auto` — разрешать без вопроса, `ask` — спрашивать, `off` — отклонять.
 * Применяются к запросам одобрения Host (см. DshRepository.approvals.approvalPolicy).
 * Опасные действия (удаление, команды вне проекта) всегда спрашиваются — это решает вызывающий.
 */
object ToolPolicy {
    private const val PREFS = "dsh_tool_policy"
    private const val PREFIX_KEY_TAG = "prefix|"
    private val lock = Any()
    private var app: Context? = null
    var modes by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    var projectPrefixes by mutableStateOf<Map<String, Set<String>>>(emptyMap())
        private set

    fun init(context: Context) {
        synchronized(lock) {
            app = context.applicationContext
            val all = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all
            val parsedModes = mutableMapOf<String, String>()
            val parsedPrefixes = mutableMapOf<String, Set<String>>()
            all.forEach { (k, v) ->
                val raw = v as? String ?: return@forEach
                if (k.startsWith(PREFIX_KEY_TAG)) {
                    val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return@forEach
                    parsedPrefixes[k.removePrefix(PREFIX_KEY_TAG)] = (0 until arr.length()).mapNotNull { i ->
                        arr.optString(i).takeIf { it.isNotBlank() }
                    }.toSet()
                } else {
                    parsedModes[k] = raw
                }
            }
            modes = parsedModes.toMap()
            projectPrefixes = parsedPrefixes.mapValues { it.value.toSet() }.toMap()
        }
    }

    fun mode(tool: String): String? = synchronized(lock) { modes[tool] }

    fun set(tool: String, mode: String) {
        synchronized(lock) {
            modes = modes + (tool to mode)
            app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putString(tool, mode)?.apply()
        }
    }

    private fun prefixBucket(projectKey: String, tool: String): String =
        "${projectKey.trim()}|${tool.trim().lowercase()}"

    fun allowProjectPrefix(projectKey: String, tool: String, prefix: String) {
        val cleanProject = projectKey.trim()
        val cleanPrefix = prefix.trim()
        if (cleanProject.isEmpty() || cleanPrefix.isEmpty()) return
        synchronized(lock) {
            val bucket = prefixBucket(cleanProject, tool)
            val next = (projectPrefixes[bucket].orEmpty() + cleanPrefix).toSet()
            projectPrefixes = projectPrefixes + (bucket to next)
            val arr = JSONArray().apply { next.sorted().forEach { put(it) } }
            app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putString(PREFIX_KEY_TAG + bucket, arr.toString())?.apply()
        }
    }

    fun allowedPrefixes(projectKey: String?, tool: String): Set<String> {
        if (projectKey.isNullOrBlank()) return emptySet()
        return synchronized(lock) {
            projectPrefixes[prefixBucket(projectKey, tool)]?.toSet().orEmpty()
        }
    }

    fun clearForTests() {
        synchronized(lock) {
            modes = emptyMap()
            projectPrefixes = emptyMap()
        }
    }
}

/**
 * Временные разрешения в рамках одной сессии (хранятся только в памяти процесса,
 * сбрасываются при закрытии сессии или остановке Host).
 */
object SessionApprovalGrants {
    private val grants = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private fun key(hostId: String, agentId: String, tool: String): String =
        "$hostId\u0000$agentId\u0000${tool.trim().lowercase()}"

    fun grant(hostId: String, agentId: String, tool: String) {
        if (hostId.isBlank() || agentId.isBlank() || tool.isBlank()) return
        grants.add(key(hostId, agentId, tool))
    }

    fun isGranted(hostId: String, agentId: String?, tool: String): Boolean {
        if (agentId.isNullOrBlank()) return false
        return grants.contains(key(hostId, agentId, tool))
    }

    fun clearSession(hostId: String, agentId: String) {
        val prefix = "$hostId\u0000$agentId\u0000"
        grants.removeIf { it.startsWith(prefix) }
    }

    fun clearHost(hostId: String) {
        val prefix = "$hostId\u0000"
        grants.removeIf { it.startsWith(prefix) }
    }

    fun clearAll() = grants.clear()
}
