package com.dsh.core.protocol

import com.dsh.core.model.AccountBalanceInfo
import com.dsh.core.model.AccountProfileInfo
import com.dsh.core.model.AccountViewInfo
import com.dsh.core.model.DeepSeekWallet
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.TimeZone
import java.util.UUID

/** Аккаунт DeepSeek через Host: состояние, вход, профиль, баланс (`account/...`). */
internal class AccountClient(private val conn: HostConnection) : AccountApi {
    private val baseUrl get() = conn.baseUrl
    private val json get() = conn.json
    private val mediaTypeJson get() = conn.mediaTypeJson

    private fun accountClientMetadata(): JsonObject = buildJsonObject {
        put("version", "4.0.0")
        put("locale", "en-US")
        put(
            "timezoneOffsetSeconds",
            TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 1000,
        )
    }

    private suspend fun accountRpc(
        method: String,
        args: JsonObject,
    ): RemoteResult<JsonObject> = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("type", "client-request")
            put("rpcId", UUID.randomUUID().toString())
            put("method", method)
            put("payload", buildJsonObject { put("args", args) })
        }.toString()
        val url = HostUrls.apiUrl(baseUrl, method)
            ?: return@withContext RemoteResult.Failure("dsh/account/http", "Invalid baseUrl")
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
                        "dsh/account/http",
                        "Account request failed, HTTP ${response.code}",
                    )
                }
                val bodyStr = response.body?.string() ?: "{}"
                val root = runCatching { json.parseHostJson(bodyStr) as? JsonObject }.getOrNull()
                val result = root?.get("result") as? JsonObject
                    ?: return@use RemoteResult.Failure("dsh/account/malformed", "Malformed account response")
                if (!result.isStrictTrue("ok")) {
                    val error = result["error"] as? JsonObject
                    return@use RemoteResult.Failure(
                        error?.optString("code") ?: "dsh/account/rejected",
                        error?.optString("message") ?: "Account request was rejected by the Host",
                    )
                }
                RemoteResult.Success(result["value"] as? JsonObject ?: JsonObject(emptyMap()))
            }
        }.getOrElse { e ->
            RemoteResult.Failure("dsh/account/network", e.message ?: "Account request failed")
        }
    }

    /** AccountView Host; без `status` — null: «вышел из аккаунта» нельзя выводить из неполного ответа. */
    private fun JsonObject.parseAccountView(): AccountViewInfo? {
        val attempt = this["attempt"] as? JsonObject
        return AccountViewInfo(
            status = optString("status") ?: return null,
            attemptId = attempt?.optString("id"),
            attemptPhase = attempt?.optString("phase"),
            authorizeUrl = attempt?.optString("authorizeUrl"),
        )
    }

    override suspend fun getAccountState(hostId: String): RemoteResult<AccountViewInfo> {
        return when (val res = accountRpc("account/getState", buildJsonObject { })) {
            is RemoteResult.Success -> res.data.parseAccountView()?.let { RemoteResult.Success(it) }
                ?: RemoteResult.Failure("dsh/account/malformed", "Account state has no status")
            is RemoteResult.Failure -> res
        }
    }

    /** Подписка на поток `account/watch` поверх общего мультиплексора `/api/remote.mux`. */
    override fun watchAccount(hostId: String): Flow<AccountViewInfo> = callbackFlow {
        val handle = conn.mux.openStream(
            hostId = hostId,
            endpoint = "account/watch",
            payload = buildJsonObject { put("args", buildJsonObject { }) },
            callbacks = MuxStreamCallbacks(
                onItem = { valueEl ->
                    (valueEl as? JsonObject)?.parseAccountView()?.let { trySend(it) }
                },
                onError = { _, _ -> close() },
                onEnd = { close() },
                onTransportClosed = { err -> close(err) },
            ),
        )
        awaitClose { handle.cancel() }
    }

    override suspend fun startAccountSignIn(
        hostId: String,
        callbackOrigin: String,
    ): RemoteResult<AccountViewInfo> {
        val args = buildJsonObject {
            put("client", accountClientMetadata())
            put("callbackOrigin", callbackOrigin)
            put("loginSource", "web")
        }
        return when (val res = accountRpc("account/startSignIn", args)) {
            is RemoteResult.Success -> res.data.parseAccountView()?.let { RemoteResult.Success(it) }
                ?: RemoteResult.Failure("dsh/account/malformed", "Sign-in state has no status")
            is RemoteResult.Failure -> res
        }
    }

    override suspend fun getAccountProfile(hostId: String): RemoteResult<AccountProfileInfo?> {
        val args = buildJsonObject { put("client", accountClientMetadata()) }
        return when (val res = accountRpc("account/getProfile", args)) {
            is RemoteResult.Success -> {
                val value = res.data["value"] as? JsonObject
                if (value == null) {
                    RemoteResult.Success(null)
                } else {
                    RemoteResult.Success(
                        AccountProfileInfo(
                            id = value.optString("id"),
                            name = value.optString("name"),
                            contact = value.optString("contact"),
                            avatarUrl = value.optString("avatarUrl"),
                        ),
                    )
                }
            }
            is RemoteResult.Failure -> res
        }
    }

    override suspend fun getAccountBalance(hostId: String): RemoteResult<AccountBalanceInfo> {
        val args = buildJsonObject { put("client", accountClientMetadata()) }
        fun parseWallets(elem: JsonElement?): List<DeepSeekWallet> {
            val array = elem as? JsonArray ?: return emptyList()
            return array.mapNotNull { item ->
                val obj = item as? JsonObject ?: return@mapNotNull null
                DeepSeekWallet(
                    currency = obj.optString("currency") ?: "CNY",
                    balance = obj.optPrimitiveString("balance") ?: "0.00",
                )
            }
        }
        return when (val res = accountRpc("account/getBalance", args)) {
            is RemoteResult.Success -> RemoteResult.Success(
                AccountBalanceInfo(
                    wallets = parseWallets(res.data["value"]),
                    bonusWallets = parseWallets(res.data["bonusWallets"]),
                ),
            )
            is RemoteResult.Failure -> res
        }
    }
}
