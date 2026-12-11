package com.dsh.core.protocol

import com.dsh.core.model.AgentTeamMember
import com.dsh.core.model.AgentTeamSummary
import com.dsh.core.model.AgentTeamTask
import com.dsh.core.model.AutomationTaskItem
import com.dsh.core.model.TeamTaskItem
import com.dsh.core.model.Tr
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID

/** Команда агента и задачи: команда сессии, общие задачи, автоматизации Host. */
internal class TeamClient(private val conn: HostConnection) : TeamApi {
    private val baseUrl get() = conn.baseUrl
    private val mediaTypeJson get() = conn.mediaTypeJson

    private fun confirmedValue(body: String): JsonElement? =
        conn.confirmedResult(body)?.let { it["value"] ?: JsonNull }

    override suspend fun getAgentTeam(
        hostId: String,
        sessionId: String,
    ): RemoteResult<AgentTeamSummary?> = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("type", "client-request")
            put("rpcId", UUID.randomUUID().toString())
            put("method", "session/projections")
            put("payload", buildJsonObject {
                put("args", buildJsonObject { put("request", buildJsonObject { put("sessionId", sessionId) }) })
            })
        }.toString()
        val url = HostUrls.apiUrl(baseUrl, "session", "projections")
            ?: return@withContext RemoteResult.Failure("dsh/team/unavailable", "Invalid baseUrl")
        val buildRequest = {
            Request.Builder()
                .url(url)
                .post(payload.toRequestBody(mediaTypeJson))
                .build()
        }
        runSuspendCatching {
            conn.executeWithAuth(buildRequest, retryOnAuth = true).use { response ->
                if (!response.isSuccessful) {
                    if (conn.isAuthFailureCode(response.code)) return@use conn.authFailure(response.code)
                    return@use RemoteResult.Failure(
                        "dsh/team/unavailable",
                        "session projections failed: ${response.code}",
                    )
                }
                val bodyStr = response.body?.string().orEmpty()
                val values = (confirmedValue(bodyStr)
                    ?: return@use RemoteResult.Failure(
                        "dsh/team/unavailable",
                        conn.extractRpcError(bodyStr) ?: "session projections were rejected",
                    )
                    ).let { (it as? JsonObject)?.get("values") }
                val team = (values as? JsonObject)?.get("agentTeam") as? JsonObject
                    ?: return@use RemoteResult.Success(null)
                val members = (team["members"] as? JsonArray).orEmpty().mapNotNull { element ->
                    val obj = element as? JsonObject ?: return@mapNotNull null
                    val id = obj.optString("id") ?: return@mapNotNull null
                    AgentTeamMember(
                        id = id,
                        name = obj.optString("name") ?: Tr.t("Member", "Участник"),
                        role = obj.optString("role") ?: "teammate",
                        phase = obj.optString("phase") ?: "active",
                        error = obj.optString("error"),
                    )
                }
                val tasks = (team["tasks"] as? JsonArray).orEmpty().mapNotNull { element ->
                    val obj = element as? JsonObject ?: return@mapNotNull null
                    val id = obj.optString("id") ?: return@mapNotNull null
                    fun strings(key: String): List<String> =
                        (obj[key] as? JsonArray).orEmpty()
                            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    AgentTeamTask(
                        id = id,
                        subject = obj.optString("subject") ?: Tr.t("Task", "Задача"),
                        description = obj.optString("description").orEmpty(),
                        status = obj.optString("status") ?: "pending",
                        ownerName = obj.optString("ownerName"),
                        blockedBy = strings("blockedBy"),
                        writeScopes = strings("writeScopes"),
                        ready = obj.optBoolean("ready") != false,
                        writeScopeWarnings = strings("writeScopeWarnings"),
                    )
                }
                RemoteResult.Success(
                    AgentTeamSummary(
                        members = members,
                        tasks = tasks,
                        failure = team.optString("failure"),
                    ),
                )
            }
        }.getOrElse { e ->
            RemoteResult.Failure("dsh/team/unavailable", e.message ?: "session projections failed")
        }
    }

    override suspend fun getAutomationTasks(
        hostId: String,
    ): RemoteResult<List<AutomationTaskItem>> = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("type", "client-request")
            put("rpcId", UUID.randomUUID().toString())
            put("method", "schedule/catalog")
            put("payload", buildJsonObject {
                put("args", buildJsonObject {})
            })
        }.toString()
        val url = HostUrls.apiUrl(baseUrl, "schedule", "catalog")
            ?: return@withContext RemoteResult.Failure("dsh/schedule/unavailable", "Invalid baseUrl")
        val buildRequest = {
            Request.Builder()
                .url(url)
                .post(payload.toRequestBody(mediaTypeJson))
                .build()
        }
        runSuspendCatching {
            conn.executeWithAuth(buildRequest, retryOnAuth = true).use { response ->
                if (!response.isSuccessful) {
                    if (conn.isAuthFailureCode(response.code)) return@use conn.authFailure(response.code)
                    return@use RemoteResult.Failure("dsh/schedule/unavailable", "schedule/catalog: HTTP ${response.code}")
                }
                val bodyStr = response.body?.string().orEmpty()
                val items = confirmedValue(bodyStr) as? JsonArray
                    ?: return@use RemoteResult.Failure(
                        "dsh/schedule/rejected",
                        conn.extractRpcError(bodyStr) ?: "schedule/catalog was rejected",
                    )
                val list = items.mapNotNull { item ->
                    val obj = item as? JsonObject ?: return@mapNotNull null
                    val id = obj.optString("id") ?: return@mapNotNull null
                    val title = obj.optString("title") ?: Tr.t("Scheduled automation", "Автоматическая задача по расписанию")
                    val prompt = obj.optString("prompt").orEmpty()
                    val status = obj.optString("status") ?: "active"
                    val timing = obj.optPrimitiveString("at")
                        ?: obj.optPrimitiveString("cron")
                        ?: obj.optPrimitiveString("every_seconds")
                        ?: Tr.t("Runs on schedule", "По расписанию")
                    AutomationTaskItem(
                        id = id,
                        title = title,
                        summary = "$timing · $prompt",
                        inactive = status != "active",
                        prompt = prompt,
                    )
                }
                RemoteResult.Success(list)
            }
        }.getOrElse { e ->
            RemoteResult.Failure("dsh/schedule/unavailable", e.message ?: "schedule/catalog failed")
        }
    }

    override suspend fun getTeamTasks(
        hostId: String,
    ): RemoteResult<List<TeamTaskItem>> = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("type", "client-request")
            put("rpcId", UUID.randomUUID().toString())
            put("method", "team/listTasks")
            put("payload", buildJsonObject {
                put("args", buildJsonObject {})
            })
        }.toString()
        val url = HostUrls.apiUrl(baseUrl, "team", "listTasks")
            ?: return@withContext RemoteResult.Failure("dsh/team/tasks-unavailable", "Invalid baseUrl")
        val buildRequest = {
            Request.Builder()
                .url(url)
                .post(payload.toRequestBody(mediaTypeJson))
                .build()
        }
        runSuspendCatching {
            conn.executeWithAuth(buildRequest, retryOnAuth = true).use { response ->
                if (!response.isSuccessful) {
                    if (conn.isAuthFailureCode(response.code)) return@use conn.authFailure(response.code)
                    return@use RemoteResult.Failure("dsh/team/tasks-unavailable", "team/listTasks: HTTP ${response.code}")
                }
                val body = response.body?.string().orEmpty()
                val items = confirmedValue(body) as? JsonArray
                    ?: return@use RemoteResult.Failure(
                        "dsh/team/tasks-rejected",
                        conn.extractRpcError(body) ?: "team/listTasks was rejected",
                    )
                val list = items.mapNotNull { item ->
                    val obj = item as? JsonObject ?: return@mapNotNull null
                    TeamTaskItem(
                        id = obj.optString("id") ?: return@mapNotNull null,
                        subject = obj.optString("subject") ?: obj.optString("title") ?: Tr.t("Task", "Задача"),
                        description = obj.optString("description").orEmpty(),
                        status = obj.optString("status") ?: "pending",
                        ownerName = obj.optString("ownerName"),
                    )
                }
                RemoteResult.Success(list)
            }
        }.getOrElse { e ->
            RemoteResult.Failure("dsh/team/tasks-unavailable", e.message ?: "team/listTasks failed")
        }
    }
}
