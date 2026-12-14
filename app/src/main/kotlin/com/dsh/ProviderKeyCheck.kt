package com.dsh

import com.dsh.core.protocol.optString
import com.dsh.core.protocol.parseHostJson
import com.dsh.feature.runtime.KeyCheck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.Request
import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream

internal const val MAX_KEY_CHECK_BODY_BYTES = 1024 * 1024

/** Потоково читает тело ответа с жёстким лимитом байт против OOM; возвращает null при превышении лимита. */
internal fun readBoundedResponseText(body: ResponseBody?, maxBytes: Int = MAX_KEY_CHECK_BODY_BYTES): String? {
    if (body == null) return ""
    val contentLength = body.contentLength()
    if (contentLength > maxBytes) return null
    val out = ByteArrayOutputStream(minOf(maxBytes, 8 * 1024))
    val buf = ByteArray(8 * 1024)
    var total = 0
    body.byteStream().use { input ->
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) return null
            out.write(buf, 0, n)
        }
    }
    return out.toString(Charsets.UTF_8.name())
}

private val catalogCheckJson = Json { ignoreUnknownKeys = true }

/**
 * Проверка API-ключа провайдера каталога прямо у провайдера, до сохранения: только чтение списка моделей
 * (бесплатно, без запроса к модели). Ключ уходит лишь на официальный адрес провайдера, не сохраняется и не логируется.
 *
 * - Anthropic — `GET /v1/models`, заголовки `x-api-key` и `anthropic-version`;
 * - OpenAI — `GET /v1/models`, `Authorization: Bearer`;
 * - Google — `GET /v1beta/models`, `x-goog-api-key` (не в адресе: адрес попадает в журналы прокси);
 * - OpenRouter — `GET /api/v1/key` (проверка ключа), число моделей неизвестно.
 */
internal suspend fun checkCatalogKey(id: String, key: String): KeyCheck = withContext(Dispatchers.IO) {
    val cleanKey = key.trim()
    if (cleanKey.isEmpty()) return@withContext KeyCheck.Bad
    val request = runCatching {
        when (id) {
            "anthropic" -> Request.Builder().url("https://api.anthropic.com/v1/models?limit=100")
                .header("x-api-key", cleanKey).header("anthropic-version", "2023-06-01")
            "openai" -> Request.Builder().url("https://api.openai.com/v1/models").header("Authorization", "Bearer $cleanKey")
            "google" -> Request.Builder().url("https://generativelanguage.googleapis.com/v1beta/models?pageSize=200").header("x-goog-api-key", cleanKey)
            "openrouter" -> Request.Builder().url("https://openrouter.ai/api/v1/key").header("Authorization", "Bearer $cleanKey")
            else -> return@withContext KeyCheck.Bad
        }.get().build()
    }.getOrNull() ?: return@withContext KeyCheck.Bad
    try {
        keyClient.newCall(request).execute().use { response ->
            when {
                response.code == 400 || response.code == 401 || response.code == 403 -> KeyCheck.Bad
                !response.isSuccessful -> if (response.code >= 500 || response.code == 429) KeyCheck.Offline else KeyCheck.Bad
                else -> {
                    val body = readBoundedResponseText(response.body, MAX_KEY_CHECK_BODY_BYTES)
                        ?: return@withContext KeyCheck.Ok(models = emptyList())
                    KeyCheck.Ok(models = catalogModels(id, body))
                }
            }
        }
    } catch (e: java.io.IOException) {
        KeyCheck.Offline
    }
}

/** Модели из ответа провайдера: `data[].id` (Anthropic, OpenAI) или `models[].name` без `models/` (Google). */
internal fun catalogModels(id: String, body: String): List<String> = runCatching {
    val root = catalogCheckJson.parseHostJson(body) as? JsonObject ?: return@runCatching emptyList()
    fun ids(array: String, field: String) = (root[array] as? JsonArray).orEmpty()
        .mapNotNull { (it as? JsonObject)?.optString(field)?.takeIf(String::isNotBlank) }
    when (id) {
        "google" -> ids("models", "name").map { it.removePrefix("models/") }
        "openrouter" -> emptyList()
        else -> ids("data", "id")
    }
}.getOrDefault(emptyList())
