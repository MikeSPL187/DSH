package com.dsh.core.protocol

import com.dsh.core.model.AgentPresetGroupInfo
import com.dsh.core.model.BuiltInPluginInfo
import com.dsh.core.model.PluginBundleItem
import com.dsh.core.model.PluginComponentInfo
import com.dsh.core.model.PluginConfigItem
import com.dsh.core.model.PluginInventorySnapshotInfo
import com.dsh.core.model.PluginManagerSnapshot
import com.dsh.core.model.PluginRowInfo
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
import kotlinx.serialization.json.put
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Locale
import java.util.UUID

/** Плагины Host: инвентарь, менеджер, строки, установка, включение, RPC плагина. */
internal class PluginsClient(private val conn: HostConnection) : PluginsApi {
    private val baseUrl get() = conn.baseUrl
    private val json get() = conn.json
    private val mediaTypeJson get() = conn.mediaTypeJson

    override suspend fun getPluginInventorySnapshot(
        hostId: String,
    ): RemoteResult<PluginInventorySnapshotInfo> = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("type", "client-request")
            put("rpcId", UUID.randomUUID().toString())
            put("method", "pluginInventory/list")
            put("payload", buildJsonObject {
                put("args", buildJsonObject {})
            })
        }.toString()

        val url = HostUrls.apiUrl(baseUrl, "pluginInventory", "list")
            ?: return@withContext RemoteResult.Failure("dsh/plugin/inventory", "Invalid baseUrl")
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
                    return@use RemoteResult.Failure("dsh/plugin/inventory", "HTTP ${response.code}")
                }
                val result = conn.confirmedResult(bodyStr)
                    ?: return@use RemoteResult.Failure(
                        "dsh/plugin/inventory-rejected",
                        conn.extractRpcError(bodyStr) ?: "pluginInventory/list rejected by Host",
                    )
                val snapshotObj = result["value"] as? JsonObject
                    ?: return@use RemoteResult.Failure("dsh/plugin/inventory-malformed", "Missing inventory value")

                val entriesArr = snapshotObj["entries"] as? JsonArray
                val parsedEntries = entriesArr?.mapNotNull { item ->
                    val obj = item as? JsonObject ?: return@mapNotNull null
                    val moduleName = obj.optString("moduleName") ?: return@mapNotNull null
                    val entryId = obj.optString("entryId")
                    val meta = obj["meta"] as? JsonObject
                    val title = localizedJsonText(meta?.get("title"))
                        ?: localizedJsonText(meta?.get("name"))
                        ?: moduleName.substringAfterLast("/")
                    val description = localizedJsonText(meta?.get("description"))
                        ?: Tr.t("Global system plugins", "Глобальные системные плагины")
                    BuiltInPluginInfo(
                        title = title,
                        packageName = moduleName,
                        description = description,
                        enabled = obj.optBoolean("enabled") ?: true,
                        phase = obj.optString("fiberPhase") ?: "active",
                        entryId = entryId,
                    )
                } ?: emptyList()

                val presetsArr = snapshotObj["agentPresets"] as? JsonArray
                val parsedPresets = presetsArr?.mapNotNull { presetItem ->
                    val obj = presetItem as? JsonObject ?: return@mapNotNull null
                    val id = obj.optString("id") ?: return@mapNotNull null
                    val name = obj.optString("name") ?: id
                    val rows = (obj["rows"] as? JsonArray)?.mapNotNull { rowItem ->
                        val rowObj = rowItem as? JsonObject ?: return@mapNotNull null
                        val mod = rowObj.optString("moduleName") ?: return@mapNotNull null
                        val rMeta = rowObj["meta"] as? JsonObject
                        BuiltInPluginInfo(
                            title = localizedJsonText(rMeta?.get("title"))
                                ?: localizedJsonText(rMeta?.get("name"))
                                ?: mod.substringAfterLast("/"),
                            packageName = mod,
                            description = localizedJsonText(rMeta?.get("description"))
                                ?: Tr.t("Composed per session by the agent preset", "Собирается для каждой сессии пресетом агента"),
                            enabled = rowObj.optBoolean("enabled") ?: true,
                            phase = rowObj.optString("fiberPhase") ?: "active",
                            entryId = rowObj.optString("entryId"),
                            presetId = id,
                            condition = rowObj.optString("condition"),
                        )
                    } ?: emptyList()

                    AgentPresetGroupInfo(
                        id = id,
                        name = name,
                        description = localizedJsonText(obj["description"]),
                        model = obj.optString("model"),
                        isDefault = obj.optBoolean("isDefault") ?: false,
                        broken = obj.optString("broken"),
                        rows = rows,
                    )
                } ?: emptyList()

                RemoteResult.Success(
                    PluginInventorySnapshotInfo(
                        managementAvailable = snapshotObj.optBoolean("managementAvailable") ?: false,
                        entries = parsedEntries,
                        agentPresets = parsedPresets,
                    ),
                )
            }
        }.getOrElse { e ->
            RemoteResult.Failure("dsh/plugin/inventory-network", e.message ?: "inventory failed")
        }
    }

    override suspend fun getPluginManagerSnapshot(
        hostId: String,
    ): RemoteResult<PluginManagerSnapshot> = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("type", "client-request")
            put("rpcId", UUID.randomUUID().toString())
            put("method", "pluginManager/listBundles")
            put("payload", buildJsonObject {
                put("args", buildJsonObject {})
            })
        }.toString()

        val url = HostUrls.apiUrl(baseUrl, "pluginManager", "listBundles")
            ?: return@withContext RemoteResult.Failure("dsh/plugin/bundles", "Invalid baseUrl")
        val buildRequest = {
            Request.Builder()
                .url(url)
                .post(payload.toRequestBody(mediaTypeJson))
                .build()
        }

        val basicConfigs = emptyList<PluginConfigItem>()

        runSuspendCatching {
            conn.executeWithAuth(buildRequest, retryOnAuth = true).use { response ->
                val bodyStr = response.body?.string() ?: "{}"
                if (!response.isSuccessful) {
                    if (conn.isAuthFailureCode(response.code)) return@use conn.authFailure(response.code)
                    return@use RemoteResult.Failure("dsh/plugin/bundles", "HTTP ${response.code}")
                }
                val result = conn.confirmedResult(bodyStr)
                    ?: return@use RemoteResult.Failure(
                        "dsh/plugin/bundles-rejected",
                        conn.extractRpcError(bodyStr) ?: "pluginManager/listBundles rejected by Host",
                    )
                val bundles = result["value"] as? JsonArray
                    ?: return@use RemoteResult.Failure("dsh/plugin/bundles-malformed", "Missing bundles array")

                val experimentalList = mutableListOf<PluginBundleItem>()
                val installedList = mutableListOf<PluginBundleItem>()

                bundles.forEach { bElem ->
                    val obj = bElem as? JsonObject ?: return@forEach
                    val name = obj.optString("name") ?: return@forEach
                    val meta = obj["meta"] as? JsonObject
                    val title = localizedJsonText(meta?.get("title"))
                        ?: localizedJsonText(meta?.get("name"))
                        ?: localizedJsonText(obj["title"])
                        ?: name.substringAfterLast("/")
                    val description = localizedJsonText(meta?.get("description"))
                        ?: localizedJsonText(obj["description"])
                        ?: ""
                    val enabled = obj.optBoolean("enabled") ?: false
                    val official = obj.optBoolean("official") ?: false
                    val optional = obj.optBoolean("optional") ?: false
                    val isExperimental = obj.optBoolean("experimental")
                        ?: meta?.optBoolean("experimental")
                        ?: (name.contains("experimental") || (meta?.optBoolean("beta") == true))

                    val componentRows = (obj["rows"] as? JsonArray)?.mapNotNull { row ->
                        val rowObj = row as? JsonObject ?: return@mapNotNull null
                        val module = rowObj.optString("moduleName") ?: return@mapNotNull null
                        val rowMeta = rowObj["meta"] as? JsonObject
                        val entryId = rowObj.optString("entryId")
                        PluginComponentInfo(
                            rowId = rowObj.optString("rowId") ?: module,
                            moduleName = module,
                            title = localizedJsonText(rowMeta?.get("title"))
                                ?: localizedJsonText(rowMeta?.get("name"))
                                ?: module.substringAfterLast("/"),
                            description = localizedJsonText(rowMeta?.get("description")).orEmpty(),
                            enabled = entryId != null && rowObj["entryId"] !is JsonNull,
                            phase = "active",
                            entryId = entryId,
                        )
                    }.orEmpty()

                    val item = PluginBundleItem(
                        packageName = name,
                        title = title,
                        description = description,
                        isExperimental = isExperimental,
                        enabled = enabled,
                        iconKey = when {
                            name.contains("team") -> "team"
                            name.contains("voice") -> "voice"
                            name.contains("auto-review") -> "shield"
                            name.contains("inspector") -> "debug"
                            else -> "default"
                        },
                        version = obj.optString("version"),
                        official = official,
                        installed = obj.optBoolean("installed") ?: false,
                        availability = obj.optString("availability").orEmpty(),
                        removable = obj.optBoolean("removable") != false,
                        error = (obj["error"] as? JsonObject)?.optString("code"),
                        rows = componentRows,
                        iconData = localizedJsonText(meta?.get("icon")),
                    )
                    val isBuiltinProfile = name in setOf(
                        "@deepseek-ai/dsh-base", "@deepseek-ai/dsh-web-app",
                        "@deepseek-ai/dsh-headless", "@deepseek-ai/dsh-sdk-app",
                        "@deepseek-ai/dsh-acp-app", "@deepseek-ai/dsh-sdk-minimal",
                    )
                    if (isExperimental) {
                        experimentalList.add(item)
                    } else if ((!official || optional) && !isBuiltinProfile) {
                        installedList.add(item)
                    }
                }

                RemoteResult.Success(
                    PluginManagerSnapshot(
                        basicConfigs = basicConfigs,
                        experimentalBundles = experimentalList,
                        installedBundles = installedList,
                    ),
                )
            }
        }.getOrElse { e ->
            RemoteResult.Failure("dsh/plugin/bundles-network", e.message ?: "listBundles failed")
        }
    }

    override suspend fun getPluginRows(hostId: String): RemoteResult<List<PluginRowInfo>> =
        withContext(Dispatchers.IO) {
            val payload = buildJsonObject {
                put("type", "client-request")
                put("rpcId", UUID.randomUUID().toString())
                put("method", "pluginManager/listPlugins")
                put("payload", buildJsonObject { put("args", buildJsonObject {}) })
            }.toString()
            val url = HostUrls.apiUrl(baseUrl, "pluginManager", "listPlugins")
                ?: return@withContext RemoteResult.Failure("dsh/plugin/list", "Invalid baseUrl")
            val buildRequest = {
                Request.Builder()
                    .url(url)
                    .post(payload.toRequestBody(mediaTypeJson))
                    .build()
            }
            runSuspendCatching {
                conn.executeWithAuth(buildRequest, retryOnAuth = true).use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        if (conn.isAuthFailureCode(response.code)) return@use conn.authFailure(response.code)
                        return@use RemoteResult.Failure("dsh/plugin/list", "HTTP ${response.code}")
                    }
                    val result = conn.confirmedResult(body)
                        ?: return@use RemoteResult.Failure(
                            "dsh/plugin/list-rejected",
                            conn.extractRpcError(body) ?: "pluginManager/listPlugins rejected by Host",
                        )
                    val arr = result["value"] as? JsonArray
                        ?: return@use RemoteResult.Success(emptyList())
                    val rows = arr.mapNotNull { item ->
                        val obj = item as? JsonObject ?: return@mapNotNull null
                        val module = obj.optString("moduleName") ?: return@mapNotNull null
                        val meta = obj["meta"] as? JsonObject
                        PluginRowInfo(
                            entryId = obj.optString("entryId"),
                            moduleName = module,
                            title = localizedJsonText(meta?.get("title"))
                                ?: localizedJsonText(meta?.get("name"))
                                ?: module.substringAfterLast("/"),
                            description = localizedJsonText(meta?.get("description")).orEmpty(),
                            enabled = obj.optBoolean("enabled") != false,
                            phase = obj.optString("phase") ?: obj.optString("fiberPhase") ?: "active",
                            iconData = localizedJsonText(meta?.get("icon")),
                        )
                    }
                    RemoteResult.Success(rows)
                }
            }.getOrElse { e ->
                RemoteResult.Failure("dsh/plugin/list", e.message ?: "list failed")
            }
        }

    override suspend fun installPlugin(
        hostId: String,
        packageName: String,
        requestId: String?,
    ): RemoteResult<Boolean> = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("type", "client-request")
            put("rpcId", UUID.randomUUID().toString())
            put("method", "pluginManager/installBundle")
            put("payload", buildJsonObject {
                put("args", buildJsonObject {
                    put("spec", packageName)
                    if (requestId != null) {
                        put("options", buildJsonObject { put("requestId", requestId) })
                    }
                })
            })
        }.toString()

        val url = HostUrls.apiUrl(baseUrl, "pluginManager", "installBundle")
            ?: return@withContext RemoteResult.Failure("dsh/plugin/install-failed", "Invalid baseUrl")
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
                    return@use RemoteResult.Failure("dsh/plugin/install-failed", "HTTP ${response.code}")
                }
                val resultObj = conn.confirmedResult(bodyStr)
                val valueObj = resultObj?.get("value") as? JsonObject
                val errorObj = valueObj?.get("error") as? JsonObject
                val application = valueObj?.optString("application")
                val failed = resultObj == null || errorObj != null || application == "failed"
                if (failed) {
                    val diag = errorObj?.optString("diagnostic")?.takeIf { it.isNotBlank() }
                        ?: errorObj?.optString("message")?.takeIf { it.isNotBlank() }
                        ?: errorObj?.optString("code")?.takeIf { it.isNotBlank() }
                        ?: conn.extractRpcError(bodyStr)
                        ?: Tr.t("Installation failed", "Установка не удалась")
                    RemoteResult.Failure("dsh/plugin/install-failed", diag)
                } else {
                    RemoteResult.Success(true)
                }
            }
        }.getOrElse { e ->
            RemoteResult.Failure(
                "dsh/plugin/install-error",
                e.message ?: Tr.t("Network error while installing the plugin", "Сетевая ошибка при установке плагина"),
            )
        }
    }

    override suspend fun uninstallPlugin(
        hostId: String,
        packageName: String,
    ): RemoteResult<Boolean> = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("type", "client-request")
            put("rpcId", UUID.randomUUID().toString())
            put("method", "pluginManager/removeBundle")
            put("payload", buildJsonObject {
                put("args", buildJsonObject {
                    put("name", packageName)
                })
            })
        }.toString()

        val url = HostUrls.apiUrl(baseUrl, "pluginManager", "removeBundle")
            ?: return@withContext RemoteResult.Failure("dsh/plugin/uninstall-failed", "Invalid baseUrl")
        val buildRequest = {
            Request.Builder()
                .url(url)
                .post(payload.toRequestBody(mediaTypeJson))
                .build()
        }

        runSuspendCatching {
            conn.executeWithAuth(buildRequest, retryOnAuth = true).use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    if (conn.isAuthFailureCode(response.code)) return@use conn.authFailure(response.code)
                    return@use RemoteResult.Failure("dsh/plugin/uninstall-failed", "HTTP ${response.code}")
                }
                val resultObj = conn.confirmedResult(bodyStr)
                val valueObj = resultObj?.get("value") as? JsonObject
                val errorObj = valueObj?.get("error") as? JsonObject
                val application = valueObj?.optString("application")
                if (resultObj == null || errorObj != null || application == "failed") {
                    val msg = errorObj?.optString("message")
                        ?: errorObj?.optString("code")
                        ?: conn.extractRpcError(bodyStr)
                        ?: "removeBundle rejected by Host"
                    RemoteResult.Failure("dsh/plugin/uninstall-failed", msg)
                } else {
                    RemoteResult.Success(true)
                }
            }
        }.getOrElse { e ->
            RemoteResult.Failure(
                "dsh/plugin/uninstall-error",
                e.message ?: Tr.t("Network error while removing the plugin", "Сетевая ошибка при удалении плагина"),
            )
        }
    }

    override suspend fun setBundleEnabled(
        hostId: String,
        packageName: String,
        enabled: Boolean,
    ): RemoteResult<Boolean> = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("type", "client-request")
            put("rpcId", UUID.randomUUID().toString())
            put("method", "pluginManager/setBundleEnabled")
            put("payload", buildJsonObject {
                put("args", buildJsonObject {
                    put("name", packageName)
                    put("enabled", enabled)
                })
            })
        }.toString()

        val url = HostUrls.apiUrl(baseUrl, "pluginManager", "setBundleEnabled")
            ?: return@withContext RemoteResult.Failure("dsh/plugin/set-bundle-enabled", "Invalid baseUrl")
        val buildRequest = {
            Request.Builder()
                .url(url)
                .post(payload.toRequestBody(mediaTypeJson))
                .build()
        }

        runSuspendCatching {
            conn.executeWithAuth(buildRequest, retryOnAuth = true).use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    if (conn.isAuthFailureCode(response.code)) return@use conn.authFailure(response.code)
                    return@use RemoteResult.Failure("dsh/plugin/set-bundle-enabled", "HTTP ${response.code}")
                }
                val result = conn.confirmedResult(body)
                val valueObj = result?.get("value") as? JsonObject
                val errorObj = valueObj?.get("error") as? JsonObject
                val application = valueObj?.optString("application")
                if (result == null || errorObj != null || application == "failed") {
                    RemoteResult.Failure(
                        "dsh/plugin/set-bundle-enabled",
                        errorObj?.optString("message") ?: conn.extractRpcError(body) ?: "setBundleEnabled rejected",
                    )
                } else {
                    RemoteResult.Success(true)
                }
            }
        }.getOrElse { e ->
            RemoteResult.Failure("dsh/plugin/set-bundle-enabled", e.message ?: "network error")
        }
    }

    override suspend fun setPluginEnabled(
        hostId: String,
        entryId: String,
        enabled: Boolean,
    ): RemoteResult<Boolean> = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("type", "client-request")
            put("rpcId", UUID.randomUUID().toString())
            put("method", "pluginManager/setPluginEnabled")
            put("payload", buildJsonObject {
                put("args", buildJsonObject {
                    put("id", entryId)
                    put("enabled", enabled)
                })
            })
        }.toString()

        val url = HostUrls.apiUrl(baseUrl, "pluginManager", "setPluginEnabled")
            ?: return@withContext RemoteResult.Failure("dsh/plugin/set-enabled-failed", "Invalid baseUrl")
        val buildRequest = {
            Request.Builder()
                .url(url)
                .post(payload.toRequestBody(mediaTypeJson))
                .build()
        }

        runSuspendCatching {
            conn.executeWithAuth(buildRequest, retryOnAuth = true).use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    if (conn.isAuthFailureCode(response.code)) return@use conn.authFailure(response.code)
                    return@use RemoteResult.Failure("dsh/plugin/set-enabled-failed", "HTTP ${response.code}")
                }
                val result = conn.confirmedResult(body)
                val valueObj = result?.get("value") as? JsonObject
                val errorObj = valueObj?.get("error") as? JsonObject
                val application = valueObj?.optString("application")
                if (result == null || errorObj != null || application == "failed") {
                    RemoteResult.Failure(
                        "dsh/plugin/set-enabled-failed",
                        errorObj?.optString("message") ?: conn.extractRpcError(body) ?: body.take(300).ifBlank { "rejected" },
                    )
                } else {
                    RemoteResult.Success(true)
                }
            }
        }.getOrElse { error ->
            RemoteResult.Failure("dsh/plugin/set-enabled-error", error.message ?: Tr.t("Network error", "Сетевая ошибка"))
        }
    }

    override suspend fun pluginRpc(
        hostId: String,
        method: String,
        payloadJson: String,
    ): RemoteResult<String> = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("type", "client-request")
            put("rpcId", UUID.randomUUID().toString())
            put("method", method)
            put(
                "payload",
                runCatching { json.parseHostJson(payloadJson) }.getOrNull() ?: buildJsonObject {},
            )
        }.toString()
        val url = HostUrls.apiUrl(baseUrl, method)
            ?: return@withContext RemoteResult.Failure("dsh/rpc-failed", "Invalid baseUrl or method")
        val buildRequest = {
            Request.Builder()
                .url(url)
                .post(body.toRequestBody(mediaTypeJson))
                .build()
        }
        runSuspendCatching {
            conn.executeWithAuth(buildRequest, retryOnAuth = true).use { response ->
                val text = response.body?.string().orEmpty()
                when {
                    response.isSuccessful -> RemoteResult.Success(text)
                    conn.isAuthFailureCode(response.code) -> conn.authFailure(response.code, conn.extractRpcError(text))
                    else -> RemoteResult.Failure("dsh/rpc-failed", "HTTP ${response.code}: ${text.take(200)}")
                }
            }
        }.getOrElse { e ->
            RemoteResult.Failure("dsh/rpc-network", e.message ?: "plugin rpc failed")
        }
    }
}

/** Текст из JSON: строка или словарь `{язык: текст}` (язык устройства, затем en). */
private fun localizedJsonText(element: JsonElement?): String? = when (element) {
    is JsonPrimitive -> element.takeIf { it.isString }?.content
    is JsonObject -> {
        listOf(Locale.getDefault().language, "en").firstNotNullOfOrNull { key ->
            element.optString(key)
        }
    }
    else -> null
}
