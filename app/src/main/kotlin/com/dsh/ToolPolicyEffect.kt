package com.dsh

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.dsh.core.data.DshRepository
import kotlinx.coroutines.launch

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
        val perm = AutomationRunner.permissionOf(w.hostId, w.agentId)
        if (perm != "edit") return false
        if (reason.startsWith("[android-consent-required]")) return false
        if (tier == com.dsh.feature.chat.ApprovalTier.DESTRUCTIVE) return false
        return tool.lowercase() in AUTOMATION_EDIT_ALLOWED_TOOLS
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
