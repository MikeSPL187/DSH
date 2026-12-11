package com.dsh.runtime.host

import com.dsh.core.model.parseBoundedJson
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Вход в GitHub по одноразовому коду (OAuth device flow): приложение получает код, пользователь вводит его на
 * github.com/login/device, приложение ждёт токен. Пароль GitHub приложение не видит; токен — только в памяти,
 * сохраняет его вызывающий (Android Keystore).
 *
 * @param clientId client id OAuth App владельца сборки; пустой — вход не настроен.
 */
class GitHubAuth(
    private val clientId: String,
    private val http: OkHttpClient = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build(),
    private val baseUrl: String = "https://github.com",
    private val apiUrl: String = "https://api.github.com",
) {
    /** Код для пользователя и то, чем его ждать. [intervalSec] — не чаще этого спрашивать GitHub. */
    data class DeviceCode(val deviceCode: String, val userCode: String, val verificationUri: String, val expiresInSec: Int, val intervalSec: Int)

    /** Ответ на очередной опрос. */
    sealed interface Poll {
        data object Pending : Poll
        /** GitHub просит опрашивать реже: интервал +5 с. */
        data object SlowDown : Poll
        /** Транзиентная ошибка сети / HTTP 429 / 5xx — нужно повторить с экспоненциальным backoff. */
        data class Retryable(val message: String, val retryAfterSec: Int? = null) : Poll
        data class Token(val token: String) : Poll
        data object Denied : Poll
        data object Expired : Poll
        data class Failed(val message: String) : Poll
    }

    private val jsonParser = Json { ignoreUnknownKeys = true; isLenient = true }

    val configured: Boolean get() = clientId.isNotBlank()

    /** Начать вход: код для пользователя. Права — `repo` (отправка и запросы на слияние, в том числе в закрытые). */
    suspend fun start(scope: String = "repo"): Result<DeviceCode> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            check(configured) { "GitHub sign-in is not configured in this build" }
            val body = FormBody.Builder().add("client_id", clientId).add("scope", scope).build()
            val (code, json, _) = post("$baseUrl/login/device/code", body)
            if (code !in 200..299) error("GitHub HTTP $code")
            parseDeviceCode(json) ?: error(json["error_description"]?.jsonPrimitive?.contentOrNull ?: "GitHub did not return a code")
        }
    }

    /** Один опрос: выдан ли токен по [code]; отличает транзиентные 5xx/429/IOException от фатальных ошибок. */
    suspend fun poll(code: DeviceCode): Poll = withContext(Dispatchers.IO) {
        runSuspendCatching {
            val body = FormBody.Builder()
                .add("client_id", clientId)
                .add("device_code", code.deviceCode)
                .add("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
                .build()
            val (httpCode, json, retryAfter) = post("$baseUrl/login/oauth/access_token", body)
            when {
                httpCode == 429 || httpCode in 500..599 -> Poll.Retryable("HTTP $httpCode", retryAfter)
                httpCode !in 200..299 -> Poll.Failed("HTTP $httpCode")
                else -> parsePoll(json)
            }
        }.getOrElse { err ->
            if (err is IOException) Poll.Retryable(err.message ?: "network error")
            else Poll.Failed(err.message.orEmpty())
        }
    }

    /**
     * Устойчивый цикл ожидания Device Flow:
     * - на `slow_down` увеличивает интервал опроса строго на `+5s`;
     * - на `5xx` / `429` / `IOException` применяет экспоненциальный backoff (с учётом `Retry-After`)
     *   до [maxConsecutiveErrors] ошибок подряд.
     */
    suspend fun awaitToken(
        code: DeviceCode,
        maxConsecutiveErrors: Int = 6,
        clockMs: () -> Long = System::currentTimeMillis,
        sleepMs: suspend (Long) -> Unit = { delay(it) },
    ): Poll {
        var intervalSec = code.intervalSec.coerceAtLeast(5)
        var transientErrors = 0
        var backoffSec = 2
        val deadline = clockMs() + code.expiresInSec * 1000L
        while (clockMs() < deadline) {
            sleepMs(intervalSec * 1000L)
            when (val res = poll(code)) {
                is Poll.Token, Poll.Denied, Poll.Expired, is Poll.Failed -> return res
                Poll.Pending -> {
                    transientErrors = 0
                    backoffSec = 2
                }
                Poll.SlowDown -> {
                    transientErrors = 0
                    backoffSec = 2
                    intervalSec += 5
                }
                is Poll.Retryable -> {
                    transientErrors++
                    if (transientErrors >= maxConsecutiveErrors) {
                        return Poll.Failed(res.message)
                    }
                    val waitSec = maxOf(backoffSec, res.retryAfterSec ?: 0).coerceAtMost(60)
                    backoffSec = (backoffSec * 2).coerceAtMost(60)
                    sleepMs(waitSec * 1000L)
                }
            }
        }
        return Poll.Expired
    }

    /** Логин владельца токена — подпись «@login» в настройках. */
    suspend fun login(token: String): Result<String> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            val request = Request.Builder().url("$apiUrl/user")
                .header("Authorization", "Bearer $token").header("Accept", "application/vnd.github+json").build()
            http.newCall(request).execute().use { r ->
                check(r.isSuccessful) { "GitHub ${r.code}" }
                jsonParser.parseBoundedJson(r.body?.string().orEmpty()).jsonObject["login"]?.jsonPrimitive?.contentOrNull ?: error("no login")
            }
        }
    }

    private fun post(url: String, body: FormBody): Triple<Int, JsonObject, Int?> {
        val request = Request.Builder().url(url).header("Accept", "application/json").post(body).build()
        return http.newCall(request).execute().use { r ->
            val retryAfter = r.header("Retry-After")?.trim()?.toIntOrNull()?.takeIf { it > 0 }
            val text = r.body?.string().orEmpty().ifBlank { "{}" }
            val parsed = runCatching { jsonParser.parseBoundedJson(text).jsonObject }.getOrElse { JsonObject(emptyMap()) }
            Triple(r.code, parsed, retryAfter)
        }
    }

    companion object {
        /** Ответ `login/device/code`; null — кода нет (ошибка в ответе). */
        fun parseDeviceCode(json: JsonObject): DeviceCode? {
            fun s(k: String) = json[k]?.jsonPrimitive?.contentOrNull
            fun i(k: String) = json[k]?.jsonPrimitive?.intOrNull
            return DeviceCode(
                deviceCode = s("device_code") ?: return null,
                userCode = s("user_code") ?: return null,
                verificationUri = s("verification_uri")?.takeIf { it.startsWith("https://github.com/") } ?: "https://github.com/login/device",
                expiresInSec = i("expires_in") ?: 900,
                intervalSec = (i("interval") ?: 5).coerceAtLeast(5),
            )
        }

        /** Ответ `login/oauth/access_token` по правилам device flow. */
        fun parsePoll(json: JsonObject): Poll {
            json["access_token"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { return Poll.Token(it) }
            return when (val e = json["error"]?.jsonPrimitive?.contentOrNull) {
                "authorization_pending" -> Poll.Pending
                "slow_down" -> Poll.SlowDown
                "access_denied" -> Poll.Denied
                "expired_token" -> Poll.Expired
                else -> Poll.Failed(json["error_description"]?.jsonPrimitive?.contentOrNull ?: e ?: "unknown")
            }
        }
    }
}
