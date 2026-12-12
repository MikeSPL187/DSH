package com.dsh.core.data

import com.dsh.core.model.HostCommandInfo
import com.dsh.core.model.HostCommandResult
import com.dsh.core.model.SkillInfo
import com.dsh.core.protocol.parseHostJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Типизированный исход выполнения слэш-команды (различает неизвестную команду и сбой транспорта, DSH-058). */
sealed interface CommandExecuteOutcome {
    data class Executed(val result: HostCommandResult) : CommandExecuteOutcome
    data object UnknownCommand : CommandExecuteOutcome
    data class TransportError(val message: String) : CommandExecuteOutcome
}

/** Слэш-команды и навыки сессии (`commands/...`, `skills/list`). */
class CommandsRepository internal constructor(private val calls: HostCalls) {

    private val _hostCommandsFlow = MutableStateFlow<List<HostCommandInfo>>(emptyList())
    val hostCommandsFlow: StateFlow<List<HostCommandInfo>> = _hostCommandsFlow.asStateFlow()

    /** Навыки сессии, которые может вызвать человек. */
    private val _hostSkillsFlow = MutableStateFlow<List<SkillInfo>>(emptyList())
    val hostSkillsFlow: StateFlow<List<SkillInfo>> = _hostSkillsFlow.asStateFlow()

    /** Перечитать слэш-команды сессии (`commands/list`). */
    suspend fun refreshHostCommands(hostId: String, sessionId: String) {
        val items = calls.value(hostId, "commands/list", buildJsonObject { put("agentId", sessionId) })
            as? JsonArray ?: return
        _hostCommandsFlow.value = items.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val input = obj["input"] as? JsonObject
            HostCommandInfo(
                name = obj.str("name") ?: return@mapNotNull null,
                description = obj.str("description").orEmpty(),
                inputHint = input?.str("hint"),
                acceptsAttachments = input?.get("attachments")?.toString() == "true",
            )
        }
    }

    /**
     * Выполнить слэш-команду (`commands/execute`) с различением транспортного сбоя и неизвестной команды (DSH-058).
     */
    suspend fun executeHostCommandOutcome(hostId: String, sessionId: String, line: String): CommandExecuteOutcome {
        val args = buildJsonObject {
            put("agentId", sessionId)
            put("line", line)
            put("submittedAttachments", JsonArray(emptyList()))
        }
        val raw = calls.rpc(hostId, "commands/execute", args).getOrElse { err ->
            return CommandExecuteOutcome.TransportError(err.message ?: "Host unavailable")
        }
        val root = runCatching { hostJson.parseHostJson(raw) as? JsonObject }.getOrNull()
            ?: return CommandExecuteOutcome.TransportError("Malformed Host response")
        val envelope = root["result"] as? JsonObject
            ?: return CommandExecuteOutcome.TransportError("Missing result in Host response")
        val ok = (envelope["ok"] as? JsonPrimitive)?.booleanOrNull
        if (ok != true) {
            if (ok == null) {
                return CommandExecuteOutcome.TransportError("Malformed ok flag in Host response")
            }
            val errObj = envelope["error"] as? JsonObject
            val code = errObj?.str("code").orEmpty()
            val msg = errObj?.str("message").orEmpty()
            val isNotCommandScope = code.startsWith("session/", ignoreCase = true) ||
                code.startsWith("agent/", ignoreCase = true) ||
                code.startsWith("workspace/", ignoreCase = true)
            val isUnknown = !isNotCommandScope && (
                code.contains("not-found", ignoreCase = true) ||
                    code.contains("not_found", ignoreCase = true) ||
                    code.contains("unknown", ignoreCase = true)
                )
            return if (isUnknown) CommandExecuteOutcome.UnknownCommand
            else CommandExecuteOutcome.TransportError(msg.ifBlank { code.ifBlank { "Host rejected command" } })
        }
        val value = envelope["value"] as? JsonObject
        val result = value?.get("result") as? JsonObject ?: return CommandExecuteOutcome.UnknownCommand
        return CommandExecuteOutcome.Executed(
            HostCommandResult(kind = result.str("kind").orEmpty(), text = result.str("text")),
        )
    }

    /**
     * Выполнить слэш-команду (`commands/execute`).
     * @return null — Host не знает такой команды или не ответил.
     */
    suspend fun executeHostCommand(hostId: String, sessionId: String, line: String): HostCommandResult? =
        (executeHostCommandOutcome(hostId, sessionId, line) as? CommandExecuteOutcome.Executed)?.result

    /** Навыки сессии (`skills/list`; агент не активируется). */
    suspend fun listSkills(hostId: String, sessionId: String): List<SkillInfo> =
        fetchSkills(hostId, sessionId).orEmpty()

    /** Перечитать навыки в [hostSkillsFlow]; при ошибке остаются прежние. */
    suspend fun refreshHostSkills(hostId: String, sessionId: String) {
        fetchSkills(hostId, sessionId)?.let { _hostSkillsFlow.value = it }
    }

    private suspend fun fetchSkills(hostId: String, sessionId: String): List<SkillInfo>? {
        val args = buildJsonObject { put("request", buildJsonObject { put("sessionId", sessionId) }) }
        val skills = (calls.value(hostId, "skills/list", args) as? JsonObject)?.get("skills")
            as? JsonArray ?: return null
        return skills.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            SkillInfo(
                name = obj.str("name") ?: return@mapNotNull null,
                description = obj.str("description").orEmpty(),
                whenToUse = obj.str("whenToUse"),
                modelInvocable = obj.str("modelInvocable") == "true",
            )
        }
    }
}
