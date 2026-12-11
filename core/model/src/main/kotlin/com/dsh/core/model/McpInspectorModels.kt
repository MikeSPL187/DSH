package com.dsh.core.model

import androidx.compose.runtime.Immutable

/** Состояние одного подключённого MCP-сервера из `mcp/list`. */
@Immutable
data class McpLiveSummary(
    val serverName: String,
    val transport: String,
    val status: String,
    val toolCount: Int = 0,
    val connectedAt: Long? = null,
    val lastError: String? = null,
)

/** Ресурс MCP-сервера из `mcp/inspect`. */
@Immutable
data class McpResourceItem(
    val uri: String,
    val name: String,
    val description: String? = null,
    val mimeType: String? = null,
)

/** Строка журнала MCP-сервера из `mcp/inspect`. */
@Immutable
data class McpLogItem(
    val timestamp: Long,
    val level: String,
    val message: String,
)

/** Полная инспекция MCP-сервера (`mcp/inspect`): инструменты, ресурсы, логи и инструкции. */
@Immutable
data class McpLiveInspection(
    val summary: McpLiveSummary,
    val tools: List<String> = emptyList(),
    val resources: List<McpResourceItem> = emptyList(),
    val logs: List<McpLogItem> = emptyList(),
    val instructions: String = "",
)

/** Описание сервера из проектного `.mcp.json` (`mcp/reloadProject`, без секретов). */
@Immutable
data class McpProjectServerItem(
    val serverName: String,
    val transport: String,
    val command: String? = null,
    val args: List<String> = emptyList(),
    val url: String? = null,
)

/** Итог чтения/перезагрузки проектного `.mcp.json` с SHA-256 подтверждением доверия. */
@Immutable
data class McpProjectReloadInfo(
    val path: String,
    val sha256: String,
    val trusted: Boolean,
    val servers: List<McpProjectServerItem> = emptyList(),
)
