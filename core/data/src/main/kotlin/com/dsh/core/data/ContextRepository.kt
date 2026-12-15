package com.dsh.core.data

import com.dsh.core.model.GoalInfo
import com.dsh.core.model.ReferenceCandidate
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Контекст сообщения: ссылки «@» на файлы и сессии (`fileReferences/list`,
 * `sessionReferenceResolver/candidates`) и изменения цели сессии (`goals/pause`, `goals/edit` и другие).
 * Ссылка — обычный текст сообщения; разворачивает её Host при отправке.
 */
class ContextRepository internal constructor(private val calls: HostCalls) {

    /** Кандидаты ответа «@»: файлы и папки, затем сессии; [failed] — ни один список не пришёл. */
    data class Candidates(val items: List<ReferenceCandidate>, val failed: Boolean)

    /**
     * Кандидаты для `@query`. Файлы и сессии запрашиваются вместе; отказ одного списка не прячет другой.
     * @param filesOnly открыта кавычка `@"…` или запрос — путь внутри папки: сессии не нужны.
     */
    suspend fun candidates(hostId: String, sessionId: String, query: String, filesOnly: Boolean): Candidates = coroutineScope {
        val args = buildJsonObject { put("agentId", sessionId); put("query", query) }
        val files = async { calls.valueOrThrow(hostId, "fileReferences/list", args) }
        val sessions = async { if (filesOnly) null else calls.valueOrThrow(hostId, "sessionReferenceResolver/candidates", args) }
        val fileResult = files.await()
        val sessionResult = sessions.await()
        val items = fileResult.getOrNull().fileCandidates() + sessionResult?.getOrNull().sessionCandidates()
        Candidates(items, failed = fileResult.isFailure && (sessionResult == null || sessionResult.isFailure))
    }

    /** Поставить цель на паузу: агент не продолжит её сам. */
    suspend fun pauseGoal(hostId: String, sessionId: String, goal: GoalInfo): Result<Unit> = goalCall(hostId, sessionId, goal, "pause")

    /** Продолжить цель на паузе, остановленную или снова включить активную. */
    suspend fun resumeGoal(hostId: String, sessionId: String, goal: GoalInfo): Result<Unit> = goalCall(hostId, sessionId, goal, "resume")

    /** Отметить цель выполненной. */
    suspend fun completeGoal(hostId: String, sessionId: String, goal: GoalInfo): Result<Unit> = goalCall(hostId, sessionId, goal, "complete")

    /** Убрать цель из сессии. */
    suspend fun clearGoal(hostId: String, sessionId: String, goal: GoalInfo): Result<Unit> = goalCall(hostId, sessionId, goal, "clear")

    /** Заменить текст цели. */
    suspend fun editGoal(hostId: String, sessionId: String, goal: GoalInfo, objective: String): Result<Unit> =
        goalCall(hostId, sessionId, goal, "edit") { putJsonObject("request") { put("objective", objective) } }

    /**
     * Сообщение продолжаемому субагенту (`subagents/prompt`): встаёт в его очередь, родитель — сессия,
     * из которой субагента открыли. [requestId] создаётся до вызова, чтобы повтор не задвоил сообщение.
     */
    suspend fun promptSubagent(
        hostId: String,
        parentSessionId: String,
        childSessionId: String,
        text: String,
        requestId: String = java.util.UUID.randomUUID().toString(),
        delivery: String = com.dsh.core.model.PromptDeliveryMode.QUEUE.wireValue,
    ): Result<Unit> = calls.valueOrThrow(hostId, "subagents/prompt", buildJsonObject {
        putJsonObject("request") {
            put("requestId", requestId)
            put("parentSessionId", parentSessionId)
            put("childSessionId", childSessionId)
            put("mode", "continuable")
            put("delivery", com.dsh.core.model.PromptDeliveryMode.fromWire(delivery).wireValue)
            put("content", kotlinx.serialization.json.buildJsonArray {
                add(buildJsonObject { put("type", "text"); put("text", text) })
            })
        }
    }).map { }

    /** Остановить ход продолжаемого субагента (`subagents/interruptByParent`). */
    suspend fun stopSubagent(hostId: String, parentSessionId: String, childSessionId: String): Result<Unit> =
        calls.valueOrThrow(hostId, "subagents/interruptByParent", buildJsonObject {
            put("childSessionId", childSessionId)
            put("parentSessionId", parentSessionId)
            put("mode", "continuable")
        }).map { }

    private suspend fun goalCall(
        hostId: String,
        sessionId: String,
        goal: GoalInfo,
        action: String,
        extra: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {},
    ): Result<Unit> {
        if (goal.id.isEmpty()) return Result.failure(IllegalStateException("goal/no-ref"))
        val args = buildJsonObject {
            put("agentId", sessionId)
            putJsonObject("ref") { put("id", goal.id); put("revision", goal.revision) }
            extra()
        }
        return calls.valueOrThrow(hostId, "goals/$action", args).map { }
    }
}

/** Строка ссылки на путь: с пробелами или кавычками — в кавычках с экранированием, как в грамматике `@path` Host. */
fun fileMention(path: String): String =
    if (path.any { it.isWhitespace() || it == '"' || it == '\'' || it == '\\' }) {
        val escaped = path.replace("\\", "\\\\").replace("\"", "\\\"")
        "@\"$escaped\""
    } else {
        "@$path"
    }

private fun JsonElement?.fileCandidates(): List<ReferenceCandidate> = (this as? JsonArray).orEmpty().mapNotNull { item ->
    val obj = item as? JsonObject ?: return@mapNotNull null
    val path = obj.str("path")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
    val dir = obj.str("kind") == "directory"
    val shown = if (dir) path.trimEnd('/') + "/" else path
    ReferenceCandidate(
        kind = if (dir) ReferenceCandidate.Kind.DIRECTORY else ReferenceCandidate.Kind.FILE,
        title = shown,
        mention = fileMention(shown),
    )
}

private fun JsonElement?.sessionCandidates(): List<ReferenceCandidate> = (this as? JsonArray).orEmpty().mapNotNull { item ->
    val obj = item as? JsonObject ?: return@mapNotNull null
    val mention = obj.str("mention")?.takeIf { it.startsWith("@[") } ?: return@mapNotNull null
    val same = (obj["sameWorkspace"] as? JsonPrimitive)?.booleanOrNull ?: true
    ReferenceCandidate(
        kind = ReferenceCandidate.Kind.SESSION,
        title = obj.str("displayTitle") ?: obj.str("label") ?: return@mapNotNull null,
        mention = mention,
        detail = if (same) "" else obj.str("cwd").orEmpty(),
        createdAt = obj.str("createdAt")?.toDoubleOrNull()?.toLong() ?: 0,
    )
}

/**
 * Кандидаты «@» из рабочей папки на устройстве — для нового чата, пока у Host нет сессии.
 * Папка запроса (`app/src/`) должна оставаться внутри [root] (без `..` и ссылок наружу);
 * `.git` пропускается, папки идут первыми, затем совпадения с начала имени.
 */
fun localFileCandidates(root: java.io.File, query: String, limit: Int = 50): List<ReferenceCandidate> {
    val dirPart = query.substring(0, query.lastIndexOf('/') + 1)
    val needle = query.substring(dirPart.length)
    val base = runCatching { root.canonicalFile }.getOrNull() ?: return emptyList()
    val dir = com.dsh.core.model.WorkspacePathGuard.resolveInside(base, dirPart.trimEnd('/'), allowRoot = true)
        ?: return emptyList()
    val children = com.dsh.core.model.WorkspacePathGuard.listSafeChildren(base, dir)
        .filterTo(ArrayList()) { stat ->
            stat.file.name != ".git" && stat.file.name.contains(needle, ignoreCase = true)
        }
    children.sortWith(
        compareBy<com.dsh.core.model.SafeChildStat>(
            { !it.isDirectory },
            { !it.file.name.startsWith(needle, ignoreCase = true) },
            { it.lowerName },
        ),
    )
    return children
        .take(limit)
        .map { stat ->
            val path = dirPart + stat.file.name + if (stat.isDirectory) "/" else ""
            ReferenceCandidate(
                kind = if (stat.isDirectory) ReferenceCandidate.Kind.DIRECTORY else ReferenceCandidate.Kind.FILE,
                title = path,
                mention = fileMention(path),
            )
        }
}

/**
 * Базовые кандидаты богатых `@`-источников контекста (все 7: `@diff`, `@commit`, `@terminal`,
 * `@problems`, `@web`, `@docs`, `@clipboard`), отфильтрованные по [query].
 * Важно: `@clipboard` здесь НИКОГДА не обращается к `ClipboardManager` (чтение буфера только по явному выбору/отправке).
 */
fun richContextBaseCandidates(
    query: String,
    diffDetail: String = "",
    commitDetail: String = "",
    terminalDetail: String = "",
    problemsDetail: String = "",
    docsDetail: String = "",
): List<ReferenceCandidate> {
    val q = query.trim().removePrefix("@")
    val qLower = q.lowercase()
    val out = mutableListOf<ReferenceCandidate>()

    fun matches(token: String): Boolean = qLower.isEmpty() || token.startsWith(qLower)

    if (matches("diff")) {
        out += ReferenceCandidate(
            kind = ReferenceCandidate.Kind.DIFF,
            title = "@diff",
            mention = "@diff",
            detail = diffDetail,
        )
    }
    if (matches("commit")) {
        out += ReferenceCandidate(
            kind = ReferenceCandidate.Kind.COMMIT,
            title = "@commit",
            mention = "@commit",
            detail = commitDetail,
        )
    }
    if (matches("terminal")) {
        out += ReferenceCandidate(
            kind = ReferenceCandidate.Kind.TERMINAL,
            title = "@terminal",
            mention = "@terminal",
            detail = terminalDetail,
        )
    }
    if (matches("problems")) {
        out += ReferenceCandidate(
            kind = ReferenceCandidate.Kind.PROBLEMS,
            title = "@problems",
            mention = "@problems",
            detail = problemsDetail,
        )
    }
    if (qLower.startsWith("web:")) {
        val target = q.substringAfter("web:").trim()
        if (target.isNotEmpty() && !target.any { it.isWhitespace() }) {
            out += ReferenceCandidate(
                kind = ReferenceCandidate.Kind.WEB,
                title = "@web:$target",
                mention = "@web:$target",
                detail = target,
                payload = target,
            )
        } else {
            out += ReferenceCandidate(
                kind = ReferenceCandidate.Kind.WEB,
                title = "@web:<url>",
                mention = "@web:",
                payload = "drill",
            )
        }
    } else if (matches("web")) {
        out += ReferenceCandidate(
            kind = ReferenceCandidate.Kind.WEB,
            title = "@web:",
            mention = "@web:",
            payload = "drill",
        )
    }
    if (matches("docs") || qLower.startsWith("docs:")) {
        out += ReferenceCandidate(
            kind = ReferenceCandidate.Kind.DOCS,
            title = "@docs",
            mention = "@docs",
            detail = docsDetail,
        )
    }
    if (matches("clipboard")) {
        out += ReferenceCandidate(
            kind = ReferenceCandidate.Kind.CLIPBOARD,
            title = "@clipboard",
            mention = "@clipboard",
        )
    }
    return out
}

/**
 * Кандидаты документации рабочей папки (`@docs:<path>`) для Markdown-файлов (`README*`, `AGENTS.md`, `CLAUDE.md`, `docs/**/*.md`)
 * с проверкой симлинков и границ [root] через [com.dsh.core.model.WorkspacePathGuard] (до глубины 3).
 */
fun localDocCandidates(root: java.io.File, query: String, limit: Int = 12): List<ReferenceCandidate> {
    val q = query.trim().removePrefix("@")
    val filterPrefix = when {
        q.startsWith("docs:", ignoreCase = true) -> q.substringAfter(':').trim()
        q.isEmpty() || "docs".startsWith(q.lowercase()) -> ""
        else -> return emptyList()
    }
    val base = runCatching { root.canonicalFile }.getOrNull() ?: return emptyList()
    if (!base.isDirectory) return emptyList()
    val found = mutableListOf<String>()

    fun walk(dir: java.io.File, relPrefix: String, depth: Int) {
        if (depth > 3 || found.size >= limit * 3) return
        val children = com.dsh.core.model.WorkspacePathGuard.listSafeChildren(base, dir)
            .sortedBy { it.lowerName }
        for (stat in children) {
            if (found.size >= limit * 3) break
            val name = stat.file.name
            if (stat.isHidden || name == "node_modules" || name == "build") continue
            val rel = if (relPrefix.isEmpty()) name else "$relPrefix/$name"
            if (stat.isDirectory) {
                if (depth == 0 && (name.equals("docs", ignoreCase = true) || name.equals("doc", ignoreCase = true)) || depth > 0) {
                    walk(stat.file, rel, depth + 1)
                }
            } else if (stat.isRegularFile && (name.endsWith(".md", ignoreCase = true) || name.startsWith("README", ignoreCase = true))) {
                if (filterPrefix.isEmpty() || rel.contains(filterPrefix, ignoreCase = true)) {
                    found += rel
                }
            }
        }
    }

    walk(base, "", 0)
    return found.take(limit).map { rel ->
        val safeRel = rel.replace("\\", "/")
        ReferenceCandidate(
            kind = ReferenceCandidate.Kind.DOCS,
            title = "@docs:$safeRel",
            mention = if (safeRel.any { it.isWhitespace() }) "@\"docs:$safeRel\"" else "@docs:$safeRel",
            detail = safeRel,
            payload = safeRel,
        )
    }
}
