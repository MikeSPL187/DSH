package com.dsh.core.protocol

import com.dsh.core.model.ModelCatalogInfo
import com.dsh.core.model.ModelItem
import com.dsh.core.model.ModelProviderGroup
import com.dsh.core.model.ModelReasoningEffort
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID

/** Настройки Host и каталог моделей (`settings/...`, `llm/...`). */
internal class SettingsClient(private val conn: HostConnection) : SettingsApi {
    private val baseUrl get() = conn.baseUrl
    private val mediaTypeJson get() = conn.mediaTypeJson

    override suspend fun getModelCatalog(hostId: String): RemoteResult<ModelCatalogInfo> = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("type", "client-request")
            put("rpcId", UUID.randomUUID().toString())
            put("method", "session/modelCatalog")
            put("payload", buildJsonObject { put("args", buildJsonObject {}) })
        }.toString()
        val url = HostUrls.apiUrl(baseUrl, "session", "modelCatalog")
            ?: return@withContext RemoteResult.Failure("dsh/model/catalog-http", "Invalid baseUrl")
        val buildRequest = {
            Request.Builder()
                .url(url)
                .post(payload.toRequestBody(mediaTypeJson))
                .build()
        }
        runSuspendCatching {
            conn.executeWithAuth(buildRequest, retryOnAuth = true).use { response ->
                val bodyStr = response.body?.string() ?: "{}"
                if (!response.isSuccessful) {
                    if (conn.isAuthFailureCode(response.code)) return@use conn.authFailure(response.code)
                    return@use RemoteResult.Failure("dsh/model/catalog-http", "HTTP ${response.code}")
                }
                val result = conn.confirmedResult(bodyStr)
                    ?: return@use RemoteResult.Failure(
                        "dsh/model/catalog-rejected",
                        conn.extractRpcError(bodyStr) ?: "Catalog request rejected by Host",
                    )
                val value = result["value"] as? JsonObject
                    ?: return@use RemoteResult.Failure("dsh/model/catalog-malformed", "Missing catalog value")
                val groups = (value["groups"] as? JsonArray)?.mapNotNull { g ->
                    val obj = g as? JsonObject ?: return@mapNotNull null
                    val models = (obj["models"] as? JsonArray)?.mapNotNull { m ->
                        val mo = m as? JsonObject ?: return@mapNotNull null
                        val id = mo.optString("id") ?: return@mapNotNull null
                        val reasoning = mo["reasoning"] as? JsonObject
                        val efforts = (reasoning?.get("efforts") as? JsonArray)
                            ?.mapNotNull { e ->
                                val eo = e as? JsonObject ?: return@mapNotNull null
                                val eid = eo.optString("id") ?: return@mapNotNull null
                                ModelReasoningEffort(
                                    id = eid,
                                    name = eo.optString("name") ?: eid,
                                    description = eo.optString("description"),
                                )
                            } ?: emptyList()
                        ModelItem(
                            id = id,
                            name = mo.optString("name") ?: id,
                            description = mo.optString("description"),
                            reasoningEfforts = efforts,
                            defaultReasoningEffort = reasoning?.optString("defaultEffort"),
                        )
                    } ?: emptyList()
                    ModelProviderGroup(
                        id = obj.optString("id").orEmpty(),
                        name = obj.optString("name").orEmpty(),
                        models = models,
                    )
                } ?: emptyList()
                val default = value["default"] as? JsonObject
                val defaultModel = default?.optString("model").orEmpty()
                val routable = (value["routableProviders"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                    ?: emptyList()
                RemoteResult.Success(
                    ModelCatalogInfo(
                        routableProviders = routable,
                        groups = groups,
                        defaultModel = defaultModel,
                    ),
                )
            }
        }.getOrElse { e ->
            RemoteResult.Failure("dsh/model/catalog-error", e.message ?: "catalog failed")
        }
    }
}
