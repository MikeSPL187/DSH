package com.dsh.feature.hosts

import com.dsh.core.model.HostDescriptor
import com.dsh.core.model.PairPayload
import com.dsh.core.model.runSuspendCatching
import com.dsh.core.protocol.HostTransportFactory
import com.dsh.core.protocol.HostUrls
import com.dsh.core.protocol.parseHostJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/**
 * Сопряжение с удалённым шлюзом и учётные данные нескольких Host.
 */
class RemotePairingManager(
    private val client: OkHttpClient = OkHttpClient(),
    private val allowLoopback: Boolean = false,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val mediaTypeJson = "application/json; charset=utf-8".toMediaType()

    fun parseQrCodePayload(qrContent: String): Result<PairPayload> {
        if (qrContent.length > MAX_QR_BYTES) {
            return Result.failure(IllegalArgumentException("Pairing QR payload too large"))
        }
        if (com.dsh.core.model.jsonTooDeep(qrContent)) {
            return Result.failure(IllegalArgumentException("Pairing QR JSON too deep"))
        }
        return try {
            val payload = json.decodeFromString<PairPayload>(qrContent)
            if (payload.exp > 0 && payload.exp < System.currentTimeMillis()) {
                Result.failure(IllegalArgumentException("Pairing code has expired"))
            } else {
                Result.success(payload)
            }
        } catch (e: Exception) {
            Result.failure(IllegalArgumentException("Invalid pairing QR format: ${e.message}"))
        }
    }

    /**
     * Выполнить сопряжение.
     *
     * Безопасность (fail-closed):
     * - запрет loopback-SSRF (по умолчанию `allowLoopback = false`: QR не может направить запрос `/pair` на локальный Host/Bridge);
     * - не loopback — только HTTPS И обязательный SHA-256 отпечаток сертификата (`fp`);
     * - редиректы отключены (`followRedirects(false).followSslRedirects(false)`) — код сопряжения не уходит на сторонний хост;
     * - размер ответа `/pair` ограничен [MAX_PAIR_RESPONSE_BYTES];
     * - токен должен вернуть шлюз, сами мы его не придумываем (аудит N-06).
     */
    suspend fun executePairing(payload: PairPayload, deviceName: String): Result<HostDescriptor.Remote> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            val baseUrl = payload.url.trim().trimEnd('/')
            val httpUrl = baseUrl.toHttpUrlOrNull()
                ?: throw IllegalArgumentException("Invalid gateway URL")
            val loopback = HostTransportFactory.isLoopbackHost(httpUrl.host)
            if (loopback && !allowLoopback) {
                throw IllegalArgumentException("Loopback gateway URL is not permitted for remote pairing")
            }
            if (!httpUrl.isHttps && !loopback) {
                throw IllegalArgumentException("Remote pairing requires an HTTPS gateway URL")
            }
            val pin = PairingFingerprint.parse(payload.fp)
            if (!loopback && pin == null) {
                throw IllegalArgumentException("Remote pairing requires a pinned SHA-256 TLS fingerprint")
            }
            val pairingClient = if (pin != null && httpUrl.isHttps) {
                PairingTls.pinnedClient(client, pin)
            } else {
                client.newBuilder().followRedirects(false).followSslRedirects(false).build()
            }

            val pairUrl = HostUrls.pathUrl(baseUrl, "pair")
                ?: throw IllegalArgumentException("Invalid gateway pair URL")

            val requestBody = buildJsonObject {
                put("pairCode", payload.pair)
                put("deviceName", deviceName)
            }.toString()

            val req = Request.Builder()
                .url(pairUrl)
                .post(requestBody.toRequestBody(mediaTypeJson))
                .build()

            pairingClient.newCall(req).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("Pairing rejected by gateway (HTTP ${response.code})")
                }

                val body = response.body
                val bodyStr = if (body == null) {
                    ""
                } else {
                    val source = body.source()
                    source.request(MAX_PAIR_RESPONSE_BYTES + 1L)
                    if (source.buffer.size > MAX_PAIR_RESPONSE_BYTES) {
                        throw IOException("Pairing response exceeds $MAX_PAIR_RESPONSE_BYTES bytes")
                    }
                    source.readUtf8()
                }
                val jsonObject = runCatching { json.parseHostJson(bodyStr) }.getOrNull()
                val token = ((jsonObject as? JsonObject)?.get("token") as? JsonPrimitive)
                    ?.takeIf { it.isString }
                    ?.content
                    ?.takeIf { isValidToken(it) }
                    ?: throw IOException("Gateway did not return a valid device token")

                HostDescriptor.Remote(
                    id = "host_" + sha256Hex(baseUrl).take(16),
                    name = payload.name,
                    baseUrl = baseUrl,
                    deviceToken = token,
                    tlsFingerprint = pin?.canonicalHex() ?: payload.fp.takeIf { it.isNotBlank() }
                )
            }
        }
    }

    private fun isValidToken(token: String): Boolean =
        token.length in 16..4096 && token.none { it.isWhitespace() || it.isISOControl() }

    private fun sha256Hex(text: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }

    companion object {
        private const val MAX_QR_BYTES = 16 * 1024
        private const val MAX_PAIR_RESPONSE_BYTES = 64L * 1024
    }
}
