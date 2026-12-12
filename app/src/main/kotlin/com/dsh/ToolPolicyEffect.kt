package com.dsh

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.dsh.core.data.DshRepository
import com.dsh.core.model.WorkspacePathGuard
import com.dsh.core.model.parseBoundedJson
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File

/**
 * Режимы инструментов из «Плагинов» («Сразу / Спросить / Выкл.») для запросов агента
 * и журнал вызовов инструментов. Удаление и опасные команды спрашиваются всегда.
 */
@Composable
internal fun ToolPolicyEffect(repository: DshRepository) {
    LaunchedEffect(repository) {
        launch {
            repository.approvals.approvalOutcomes.collect { (w, approved, byUser) ->
                val tool = (w.request["toolName"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return@collect
                com.dsh.feature.settings.logic.ToolCallLog.approval(tool, approved, byUser)
            }
        }
        repository.doneMessages.collect { m ->
            if (m.role == com.dsh.core.model.MessageRole.TOOL) com.dsh.feature.settings.logic.ToolCallLog.ingest(m)
        }
    }
}

/**
 * Ответ на запрос одобрения по режиму инструмента: true — «Сразу», false — «Выкл.», null — спросить.
 * Ставится в [DshApplication] (H-7): раньше — из эффекта экрана, и автоматизация в фоне без интерфейса
 * не отклоняла «Выкл.» и ждала 10 минут на «Сразу».
 */
internal fun toolApprovalPolicy(
    w: com.dsh.core.protocol.ForwardedWaterfall,
    lookupArgs: (hostId: String, sessionId: String?, callId: String?) -> String? = { _, _, _ -> null },
    lookupProjectKey: (hostId: String, sessionId: String?) -> String? = { _, _ -> null },
): Boolean? {
    val tool = (w.request["toolName"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return null
    // Режим "off" проверяется ПЕРВЫМ — до автоматизаций, [android-consent-required], SessionApprovalGrants и префиксов.
    if (com.dsh.feature.settings.logic.ToolPolicy.mode(tool) == "off") return false
    val reason = (w.request["reason"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
    val callId = (w.request["callId"] as? kotlinx.serialization.json.JsonPrimitive)?.content
    val args = toolArgsText(w.request["args"] ?: w.request["arguments"])
        ?: lookupArgs(w.hostId, w.agentId, callId)
    val tier = com.dsh.feature.chat.approvalTier(tool, args)
    if (AutomationRunner.ownsSession(w.hostId, w.agentId)) {
        val activeRun = AutomationRunner.activeRunOf(w.hostId, w.agentId)
        if (activeRun?.perm != "edit") return false
        if (reason.startsWith("[android-consent-required]")) return false
        if (tier == com.dsh.feature.chat.ApprovalTier.DESTRUCTIVE) return false
        if (tool.lowercase() !in AUTOMATION_EDIT_ALLOWED_TOOLS) return false
        return isAutomationWritePathSafe(args, activeRun)
    }
    // Удаление, опасные и нераспознанные shell-команды всегда спрашиваются.
    if (tier == com.dsh.feature.chat.ApprovalTier.DESTRUCTIVE) return null
    val projectKey = lookupProjectKey(w.hostId, w.agentId)
    if (com.dsh.feature.chat.isShellTool(tool)) {
        // Для shell-инструментов разрешается только гранулярный безопасный префикс проекта (не глобальный bash=auto).
        val prefixes = com.dsh.feature.settings.logic.ToolPolicy.allowedPrefixes(projectKey, tool)
        if (prefixes.any { com.dsh.feature.chat.matchesCommandPrefix(tool, args, it) }) return true
        return null
    }
    if (reason.startsWith("[android-consent-required]")) return null
    if (com.dsh.feature.settings.logic.SessionApprovalGrants.isGranted(w.hostId, w.agentId, tool)) return true
    return when (com.dsh.feature.settings.logic.ToolPolicy.mode(tool)) {
        "auto" -> true
        "off" -> false
        else -> null
    }
}

private val AUTOMATION_EDIT_ALLOWED_TOOLS = setOf("write", "edit", "write_file", "edit_file", "create")
private val AUTOMATION_PATH_KEYS = listOf("path", "file_path", "filePath", "target", "targetPath", "destination", "dest")
private val AUTOMATION_SENSITIVE_SEGMENTS = setOf(".git", ".dsh", ".claude", ".agents", ".github")

/**
 * Проверить канонический путь записи фоновой автоматизации внутри рабочего проекта ([WorkspacePathGuard]).
 * Fail-closed: без извлекаемых путей или при выходе за пределы проекта / симлинке возвращает `false`.
 */
internal fun isAutomationWritePathSafe(args: String?, activeRun: AutomationRunner.ActiveRun): Boolean {
    if (args.isNullOrBlank()) return false
    val obj = runCatching { Json.parseBoundedJson(args) as? JsonObject }.getOrNull() ?: return false
    val paths = mutableListOf<String>()
    for (key in AUTOMATION_PATH_KEYS) {
        (obj[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let(paths::add)
    }
    (obj["paths"] as? JsonArray)?.forEach { el ->
        (el as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let(paths::add)
    }
    if (paths.isEmpty()) return false
    val projectDir = activeRun.projectDir
    val guestRoot = activeRun.guestWorkspacePath.trimEnd('/')
    for (raw in paths) {
        if ('\u0000' in raw || '\\' in raw) return false
        val relOrAbs = when {
            raw == guestRoot -> return false
            raw.startsWith("$guestRoot/") -> raw.removePrefix("$guestRoot/")
            raw.startsWith("/workspace/") && guestRoot == "/workspace" -> raw.removePrefix("/workspace/")
            else -> raw
        }
        val segments = relOrAbs.trim('/').split('/').filter { it.isNotEmpty() }
        if (segments.any { it == ".." || it.lowercase() in AUTOMATION_SENSITIVE_SEGMENTS }) return false
        if (projectDir != null) {
            val ok = if (relOrAbs.startsWith('/')) {
                WorkspacePathGuard.contains(projectDir, File(relOrAbs), allowRoot = false)
            } else {
                WorkspacePathGuard.resolveInside(projectDir, relOrAbs, allowRoot = false) != null
            }
            if (!ok) return false
        } else if (relOrAbs.startsWith('/')) {
            return false
        }
    }
    return true
}

/** Аргументы вызова как JSON-текст; если Host прислал их строкой — сама строка, без экранирования. */
internal fun toolArgsText(element: kotlinx.serialization.json.JsonElement?): String? = when {
    element == null || element is kotlinx.serialization.json.JsonNull -> null
    element is kotlinx.serialization.json.JsonPrimitive && element.isString -> element.content
    else -> element.toString()
}

/**
 * Права нового чата в проекте с клонированным чужим кодом (G-50): «Только чтение», если чата ещё нет и
 * пользователь не выбрал права сам; иначе null — ничего не менять.
 */
internal fun clonedProjectPreset(cloned: Boolean, sessionId: String?, pending: String?): String? =
    if (cloned && sessionId == null && pending == null) READ_ONLY_PRESET else null

/** Пресет прав Host «Только чтение». */
internal const val READ_ONLY_PRESET = "read-only"

/** Безопасный пресет прав новой сессии по умолчанию. */
internal const val DEFAULT_PERMISSION_PRESET = "workspace-write"
