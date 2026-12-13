package com.dsh.core.protocol

import com.dsh.core.model.PublicNetGuard
import com.dsh.core.model.SecretScrubber
import com.dsh.core.model.parseBoundedJson
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit

enum class ImageGenProviderKind {
    OPENAI_COMPAT,
    GEMINI_IMAGEN,
    OPENROUTER,
}

data class ImageGenResult(
    val pngBytes: ByteArray,
    val mimeType: String = "image/png",
    val revisedPrompt: String? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ImageGenResult) return false
        return pngBytes.contentEquals(other.pngBytes) && mimeType == other.mimeType && revisedPrompt == other.revisedPrompt
    }

    override fun hashCode(): Int {
        var result = pngBytes.contentHashCode()
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + (revisedPrompt?.hashCode() ?: 0)
        return result
    }
}

/**
 * Клиент генерации и редактирования изображений (OpenAI `/images/generations` + multipart `/images/edits`,
 * Gemini `generateContent` / `Imagen :predict`) с проверкой SSRF, без редиректов и лимитом 16 МиБ.
 */
class ImageGenClient internal constructor(
    private val baseClient: OkHttpClient,
    private val allowLoopbackForTest: Boolean,
) {
    constructor(baseClient: OkHttpClient = OkHttpClient()) : this(baseClient, false)

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    suspend fun generate(
        provider: ImageGenProviderKind,
        baseUrl: String,
        apiKey: String,
        model: String,
        prompt: String,
        size: String = "1024x1024",
    ): Result<ImageGenResult> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            val cleanPrompt = SecretScrubber.scrub(prompt.trim()).take(4000)
            require(cleanPrompt.isNotEmpty()) { "Prompt must not be empty" }
            val client = buildSafeClient()
            when (provider) {
                ImageGenProviderKind.OPENAI_COMPAT -> {
                    val url = resolveOpenAiUrl(baseUrl, "generations")
                        ?: throw IllegalArgumentException("Blocked or invalid image endpoint URL")
                    val payload = buildJsonObject {
                        put("model", model)
                        put("prompt", cleanPrompt)
                        put("n", 1)
                        put("size", size)
                        if (supportsResponseFormat(model)) {
                            put("response_format", "b64_json")
                        }
                    }
                    val req = Request.Builder()
                        .url(url)
                        .apply { if (apiKey.isNotBlank()) header("Authorization", "Bearer $apiKey") }
                        .header("Content-Type", "application/json")
                        .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                        .build()
                    executeOpenAiImageCall(client, req)
                }
                ImageGenProviderKind.OPENROUTER -> {
                    val url = resolveOpenRouterUrl(baseUrl)
                        ?: throw IllegalArgumentException("Blocked or invalid OpenRouter image URL")
                    val payload = buildJsonObject {
                        put("model", model.ifBlank { DEFAULT_OPENROUTER_IMAGE_MODEL })
                        put("modalities", buildJsonArray {
                            add(kotlinx.serialization.json.JsonPrimitive("image"))
                            add(kotlinx.serialization.json.JsonPrimitive("text"))
                        })
                        put("messages", buildJsonArray {
                            add(buildJsonObject {
                                put("role", "user")
                                put("content", cleanPrompt)
                            })
                        })
                    }
                    val req = Request.Builder()
                        .url(url)
                        .apply { if (apiKey.isNotBlank()) header("Authorization", "Bearer $apiKey") }
                        .header("HTTP-Referer", "https://github.com/MikeSPL187/DSH")
                        .header("X-Title", "DSH")
                        .header("Content-Type", "application/json")
                        .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                        .build()
                    executeOpenRouterImageCall(client, req)
                }
                ImageGenProviderKind.GEMINI_IMAGEN -> {
                    val isImagen = model.contains("imagen", ignoreCase = true)
                    val action = if (isImagen) "predict" else "generateContent"
                    val url = resolveGeminiUrl(baseUrl, model, action)
                        ?: throw IllegalArgumentException("Blocked or invalid Gemini image URL")
                    val payload = if (isImagen) {
                        buildJsonObject {
                            put("instances", buildJsonArray { add(buildJsonObject { put("prompt", cleanPrompt) }) })
                            put("parameters", buildJsonObject { put("sampleCount", 1) })
                        }
                    } else {
                        buildJsonObject {
                            put("contents", buildJsonArray {
                                add(buildJsonObject {
                                    put("parts", buildJsonArray { add(buildJsonObject { put("text", cleanPrompt) }) })
                                })
                            })
                            put("generationConfig", buildJsonObject {
                                put("responseModalities", buildJsonArray {
                                    add(kotlinx.serialization.json.JsonPrimitive("IMAGE"))
                                    add(kotlinx.serialization.json.JsonPrimitive("TEXT"))
                                })
                            })
                        }
                    }
                    val req = Request.Builder()
                        .url(url)
                        .apply { if (apiKey.isNotBlank()) header("x-goog-api-key", apiKey) }
                        .header("Content-Type", "application/json")
                        .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                        .build()
                    executeGeminiImageCall(client, req)
                }
            }
        }
    }

    suspend fun edit(
        provider: ImageGenProviderKind,
        baseUrl: String,
        apiKey: String,
        model: String,
        prompt: String,
        imagePngBytes: ByteArray,
        maskPngBytes: ByteArray? = null,
        size: String = "1024x1024",
    ): Result<ImageGenResult> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            val cleanPrompt = SecretScrubber.scrub(prompt.trim()).take(4000)
            require(cleanPrompt.isNotEmpty()) { "Prompt must not be empty" }
            require(imagePngBytes.isNotEmpty() && imagePngBytes.size <= MAX_IMAGE_BYTES) {
                "Source image exceeds 16 MiB limit or is empty"
            }
            val client = buildSafeClient()
            when (provider) {
                ImageGenProviderKind.OPENAI_COMPAT -> {
                    val url = resolveOpenAiUrl(baseUrl, "edits")
                        ?: throw IllegalArgumentException("Blocked or invalid image edits URL")
                    val multipart = MultipartBody.Builder()
                        .setType(MultipartBody.FORM)
                        .addFormDataPart("model", model)
                        .addFormDataPart("prompt", cleanPrompt)
                        .addFormDataPart("n", "1")
                        .addFormDataPart("size", size)
                        .apply {
                            if (supportsResponseFormat(model)) {
                                addFormDataPart("response_format", "b64_json")
                            }
                        }
                        .addFormDataPart("image", "image.png", imagePngBytes.toRequestBody(PNG_MEDIA_TYPE))
                        .apply {
                            if (maskPngBytes != null && maskPngBytes.isNotEmpty()) {
                                require(maskPngBytes.size <= MAX_IMAGE_BYTES) { "Mask exceeds 16 MiB limit" }
                                addFormDataPart("mask", "mask.png", maskPngBytes.toRequestBody(PNG_MEDIA_TYPE))
                            }
                        }
                        .build()
                    val req = Request.Builder()
                        .url(url)
                        .apply { if (apiKey.isNotBlank()) header("Authorization", "Bearer $apiKey") }
                        .post(multipart)
                        .build()
                    executeOpenAiImageCall(client, req)
                }
                ImageGenProviderKind.OPENROUTER -> {
                    val url = resolveOpenRouterUrl(baseUrl)
                        ?: throw IllegalArgumentException("Blocked or invalid OpenRouter image URL")
                    val imageB64 = Base64.getEncoder().encodeToString(imagePngBytes)
                    val payload = buildJsonObject {
                        put("model", model.ifBlank { DEFAULT_OPENROUTER_IMAGE_MODEL })
                        put("modalities", buildJsonArray {
                            add(kotlinx.serialization.json.JsonPrimitive("image"))
                            add(kotlinx.serialization.json.JsonPrimitive("text"))
                        })
                        put("messages", buildJsonArray {
                            add(buildJsonObject {
                                put("role", "user")
                                put("content", buildJsonArray {
                                    add(buildJsonObject {
                                        put("type", "text")
                                        put("text", cleanPrompt)
                                    })
                                    add(buildJsonObject {
                                        put("type", "image_url")
                                        put("image_url", buildJsonObject {
                                            put("url", "data:image/png;base64,$imageB64")
                                        })
                                    })
                                })
                            })
                        })
                    }
                    val req = Request.Builder()
                        .url(url)
                        .apply { if (apiKey.isNotBlank()) header("Authorization", "Bearer $apiKey") }
                        .header("HTTP-Referer", "https://github.com/MikeSPL187/DSH")
                        .header("X-Title", "DSH")
                        .header("Content-Type", "application/json")
                        .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                        .build()
                    executeOpenRouterImageCall(client, req)
                }
                ImageGenProviderKind.GEMINI_IMAGEN -> {
                    val url = resolveGeminiUrl(baseUrl, model, "generateContent")
                        ?: throw IllegalArgumentException("Blocked or invalid Gemini image URL")
                    val imageB64 = Base64.getEncoder().encodeToString(imagePngBytes)
                    val payload = buildJsonObject {
                        put("contents", buildJsonArray {
                            add(buildJsonObject {
                                put("parts", buildJsonArray {
                                    add(buildJsonObject {
                                        put("inlineData", buildJsonObject {
                                            put("mimeType", "image/png")
                                            put("data", imageB64)
                                        })
                                    })
                                    add(buildJsonObject { put("text", cleanPrompt) })
                                })
                            })
                        })
                        put("generationConfig", buildJsonObject {
                            put("responseModalities", buildJsonArray {
                                add(kotlinx.serialization.json.JsonPrimitive("IMAGE"))
                                add(kotlinx.serialization.json.JsonPrimitive("TEXT"))
                            })
                        })
                    }
                    val req = Request.Builder()
                        .url(url)
                        .apply { if (apiKey.isNotBlank()) header("x-goog-api-key", apiKey) }
                        .header("Content-Type", "application/json")
                        .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                        .build()
                    executeGeminiImageCall(client, req)
                }
            }
        }
    }

    private val safeClient: OkHttpClient by lazy {
        baseClient.newBuilder()
            .cookieJar(okhttp3.CookieJar.NO_COOKIES)
            .followRedirects(false)
            .followSslRedirects(false)
            .dns(SafePublicDns(allowLoopback = allowLoopbackForTest, delegate = baseClient.dns))
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    private fun buildSafeClient(): OkHttpClient = safeClient

    private data class ParsedImagePayload(
        val b64: String? = null,
        val remoteUrl: String? = null,
        val mimeType: String = "image/png",
        val revisedPrompt: String? = null,
    )

    private suspend fun executeOpenAiImageCall(client: OkHttpClient, request: Request): ImageGenResult {
        val extracted = parseOpenAiPayload(client, request)
        val b64 = extracted.b64
        if (!b64.isNullOrBlank()) {
            return ImageGenResult(pngBytes = decodeBoundedBase64(b64), mimeType = extracted.mimeType, revisedPrompt = extracted.revisedPrompt)
        }
        val remoteUrl = extracted.remoteUrl ?: throw IOException("Neither b64_json nor url in response")
        val bytes = downloadBoundedImage(client, remoteUrl)
        return ImageGenResult(pngBytes = bytes, mimeType = extracted.mimeType, revisedPrompt = extracted.revisedPrompt)
    }

    /** Извлекает только целевую строку base64/URL в узкой области видимости, освобождая raw JSON до декодирования (OPT-34). */
    private suspend fun parseOpenAiPayload(client: OkHttpClient, request: Request): ParsedImagePayload {
        val raw = client.newCall(request).await().use { response ->
            if (response.code in 300..399) throw IOException("Redirects are not allowed (HTTP ${response.code})")
            val text = response.body?.let { readBoundedUtf8(it, MAX_JSON_RESPONSE_BYTES) }.orEmpty()
            if (!response.isSuccessful) {
                throw IOException("Image API HTTP ${response.code}: ${SecretScrubber.scrub(text.take(240))}")
            }
            text
        }
        val root = json.parseBoundedJson(raw) as? JsonObject ?: throw IOException("Invalid image response")
        val item = (root["data"] as? JsonArray)?.firstOrNull() as? JsonObject
            ?: throw IOException("Missing image data")
        return ParsedImagePayload(
            b64 = item.optString("b64_json"),
            remoteUrl = item.optString("url"),
            revisedPrompt = item.optString("revised_prompt"),
        )
    }

    private suspend fun executeOpenRouterImageCall(client: OkHttpClient, request: Request): ImageGenResult {
        val (firstUrl, textNote) = parseOpenRouterPayload(client, request)
        return resolveDataOrRemoteImage(client, firstUrl, textNote)
    }

    private suspend fun parseOpenRouterPayload(client: OkHttpClient, request: Request): Pair<String, String?> {
        val raw = client.newCall(request).await().use { response ->
            if (response.code in 300..399) throw IOException("Redirects are not allowed (HTTP ${response.code})")
            val text = response.body?.let { readBoundedUtf8(it, MAX_JSON_RESPONSE_BYTES) }.orEmpty()
            if (!response.isSuccessful) {
                throw IOException("OpenRouter Image HTTP ${response.code}: ${SecretScrubber.scrub(text.take(240))}")
            }
            text
        }
        val root = json.parseBoundedJson(raw) as? JsonObject ?: throw IOException("Invalid OpenRouter image response")
        val message = ((root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject)
            ?.get("message") as? JsonObject
            ?: throw IOException("Missing message in OpenRouter image response")
        val textNote = message.optString("content")?.takeIf { it.isNotBlank() }

        val imageUrlCandidates = buildList {
            (message["images"] as? JsonArray)?.forEach { el ->
                val obj = el as? JsonObject ?: return@forEach
                val nested = (obj["image_url"] as? JsonObject)?.optString("url")
                    ?: (obj["imageUrl"] as? JsonObject)?.optString("url")
                    ?: obj.optString("url")
                if (!nested.isNullOrBlank()) add(nested)
            }
            (message["content"] as? JsonArray)?.forEach { el ->
                val obj = el as? JsonObject ?: return@forEach
                val nested = (obj["image_url"] as? JsonObject)?.optString("url")
                    ?: obj.optString("url")
                if (!nested.isNullOrBlank()) add(nested)
            }
        }
        val firstUrl = imageUrlCandidates.firstOrNull()
            ?: throw IOException("No image returned by OpenRouter")
        return firstUrl to textNote
    }

    private suspend fun resolveDataOrRemoteImage(
        client: OkHttpClient,
        urlOrDataUri: String,
        revisedPrompt: String?,
    ): ImageGenResult {
        val trimmed = urlOrDataUri.trim()
        if (trimmed.startsWith("data:", ignoreCase = true)) {
            val comma = trimmed.indexOf(',')
            if (comma < 0) throw IOException("Malformed data URI in image response")
            val header = trimmed.substring(5, comma)
            if (!header.contains(";base64", ignoreCase = true)) {
                throw IOException("Unsupported non-base64 image data URI")
            }
            val mime = header.substringBefore(';').ifBlank { "image/png" }
            val b64 = trimmed.substring(comma + 1)
            return ImageGenResult(pngBytes = decodeBoundedBase64(b64), mimeType = mime, revisedPrompt = revisedPrompt)
        }
        val bytes = downloadBoundedImage(client, trimmed)
        return ImageGenResult(pngBytes = bytes, revisedPrompt = revisedPrompt)
    }

    private suspend fun downloadBoundedImage(client: OkHttpClient, remoteUrl: String): ByteArray {
        val safeUrl = PublicNetGuard.validateRemoteHttpUrl(remoteUrl, allowLoopback = allowLoopbackForTest)
            ?: throw IOException("Blocked image download URL")
        val downloadReq = Request.Builder().url(safeUrl).get().build()
        return client.newCall(downloadReq).await().use { dl ->
            if (dl.code in 300..399) throw IOException("Redirects are not allowed on image URL")
            if (!dl.isSuccessful) throw IOException("Image download HTTP ${dl.code}")
            val body = dl.body ?: throw IOException("Empty image body")
            readBoundedBytes(body.byteStream(), MAX_IMAGE_BYTES + 1).also { buf ->
                if (buf.size > MAX_IMAGE_BYTES) throw IOException("Downloaded image exceeds 16 MiB")
            }
        }
    }

    private suspend fun executeGeminiImageCall(client: OkHttpClient, request: Request): ImageGenResult {
        val extracted = parseGeminiPayload(client, request)
        val b64 = extracted.b64 ?: throw IOException("No inline image returned by Gemini")
        return ImageGenResult(
            pngBytes = decodeBoundedBase64(b64),
            mimeType = extracted.mimeType,
            revisedPrompt = extracted.revisedPrompt,
        )
    }

    private suspend fun parseGeminiPayload(client: OkHttpClient, request: Request): ParsedImagePayload {
        val raw = client.newCall(request).await().use { response ->
            if (response.code in 300..399) throw IOException("Redirects are not allowed (HTTP ${response.code})")
            val text = response.body?.let { readBoundedUtf8(it, MAX_JSON_RESPONSE_BYTES) }.orEmpty()
            if (!response.isSuccessful) {
                throw IOException("Gemini Image HTTP ${response.code}: ${SecretScrubber.scrub(text.take(240))}")
            }
            text
        }
        val root = json.parseBoundedJson(raw) as? JsonObject ?: throw IOException("Invalid Gemini image response")
        // Imagen :predict формат: { predictions: [{ bytesBase64Encoded, mimeType }] }
        val prediction = (root["predictions"] as? JsonArray)?.firstOrNull() as? JsonObject
        if (prediction != null) {
            val b64 = prediction.optString("bytesBase64Encoded")
                ?: throw IOException("Missing bytesBase64Encoded in Imagen prediction")
            val mime = prediction.optString("mimeType") ?: "image/png"
            return ParsedImagePayload(b64 = b64, mimeType = mime)
        }
        // Gemini :generateContent формат: candidates[0].content.parts[*].inlineData
        val parts = (((root["candidates"] as? JsonArray)?.firstOrNull() as? JsonObject)
            ?.get("content") as? JsonObject)
            ?.get("parts") as? JsonArray
            ?: throw IOException("Missing image parts in Gemini response")

        var textNote: String? = null
        for (el in parts) {
            val part = el as? JsonObject ?: continue
            part.optString("text")?.takeIf { it.isNotBlank() }?.let { textNote = it }
            val inline = part["inlineData"] as? JsonObject ?: part["inline_data"] as? JsonObject ?: continue
            val b64 = inline.optString("data") ?: continue
            val mime = inline.optString("mimeType") ?: inline.optString("mime_type") ?: "image/png"
            return ParsedImagePayload(b64 = b64, mimeType = mime, revisedPrompt = textNote)
        }
        throw IOException("No inline image returned by Gemini")
    }

    private fun decodeBoundedBase64(b64: String): ByteArray {
        val needsTrim = b64.isNotEmpty() && (b64.first().isWhitespace() || b64.last().isWhitespace())
        val clean = if (needsTrim) b64.trim() else b64
        if (clean.length > MAX_BASE64_CHARS) {
            throw IOException("Base64 image exceeds 16 MiB limit")
        }
        val bytes = Base64.getDecoder().decode(clean)
        if (bytes.isEmpty() || bytes.size > MAX_IMAGE_BYTES) {
            throw IOException("Decoded image exceeds 16 MiB limit or is empty")
        }
        return bytes
    }

    private fun supportsResponseFormat(model: String): Boolean {
        val lower = model.trim().lowercase()
        // OpenAI gpt-image-* endpoints always return b64_json by default and return HTTP 400 on response_format.
        return lower != "gpt-image-1" && !lower.startsWith("gpt-image-")
    }

    private fun resolveOpenAiUrl(baseUrl: String, endpoint: String): String? {
        val parsed = baseUrl.trim().trimEnd('/').toHttpUrlOrNull() ?: return null
        val path = parsed.encodedPath.trimEnd('/')
        val builder = parsed.newBuilder().query(null).fragment(null)
        when {
            path.endsWith("/images/$endpoint") -> Unit
            path.endsWith("/v1") || path.endsWith("/openai") -> builder.addPathSegments("images/$endpoint")
            else -> builder.addPathSegments("v1/images/$endpoint")
        }
        return PublicNetGuard.validateRemoteHttpUrl(builder.build().toString(), allowLoopback = allowLoopbackForTest)
    }

    private fun resolveOpenRouterUrl(baseUrl: String): String? {
        val parsed = baseUrl.trim().trimEnd('/').toHttpUrlOrNull() ?: return null
        val path = parsed.encodedPath.trimEnd('/')
        val builder = parsed.newBuilder().query(null).fragment(null)
        when {
            path.endsWith("/chat/completions") -> Unit
            path.endsWith("/v1") || path.endsWith("/api/v1") -> builder.addPathSegments("chat/completions")
            else -> builder.addPathSegments("api/v1/chat/completions")
        }
        return PublicNetGuard.validateRemoteHttpUrl(builder.build().toString(), allowLoopback = allowLoopbackForTest)
    }

    private fun resolveGeminiUrl(baseUrl: String, model: String, action: String): String? {
        val parsed = baseUrl.trim().trimEnd('/').toHttpUrlOrNull() ?: return null
        val cleanModel = model.trim().removePrefix("models/").ifEmpty { "gemini-2.0-flash-exp-image-generation" }
        if ('/' in cleanModel || '?' in cleanModel || '#' in cleanModel || ".." in cleanModel || cleanModel.any { it.isISOControl() }) {
            return null
        }
        val path = parsed.encodedPath.trimEnd('/')
        val builder = parsed.newBuilder().query(null).fragment(null)
        when {
            path.endsWith(":$action") -> Unit
            path.endsWith("/v1beta") || path.endsWith("/v1") -> builder.addPathSegments("models/$cleanModel:$action")
            else -> builder.addPathSegments("v1beta/models/$cleanModel:$action")
        }
        return PublicNetGuard.validateRemoteHttpUrl(builder.build().toString(), allowLoopback = allowLoopbackForTest)
    }

    private class ExposedBuffer(initialSize: Int) : ByteArrayOutputStream(initialSize) {
        fun rawBuffer(): ByteArray = buf
        fun toExactByteArray(): ByteArray = if (count == buf.size) buf else buf.copyOf(count)
    }

    private fun readBoundedUtf8(body: okhttp3.ResponseBody, maxBytes: Int): String {
        // Без промежуточного out.toByteArray() копирования 16–24 МиБ ответа (OPT-34).
        val out = readBoundedToBuffer(body.byteStream(), maxBytes)
        return String(out.rawBuffer(), 0, out.size(), Charsets.UTF_8)
    }

    private fun readBoundedBytes(stream: java.io.InputStream, maxBytes: Int): ByteArray =
        readBoundedToBuffer(stream, maxBytes).toExactByteArray()

    private fun readBoundedToBuffer(stream: java.io.InputStream, maxBytes: Int): ExposedBuffer {
        val out = ExposedBuffer(minOf(16_384, maxBytes))
        val buf = ByteArray(8192)
        var total = 0
        while (total < maxBytes) {
            val toRead = minOf(buf.size, maxBytes - total)
            val read = stream.read(buf, 0, toRead)
            if (read <= 0) break
            out.write(buf, 0, read)
            total += read
        }
        return out
    }

    private companion object {
        const val DEFAULT_OPENROUTER_IMAGE_MODEL = "google/gemini-2.5-flash-image-preview"
        const val MAX_IMAGE_BYTES = 16 * 1024 * 1024
        const val MAX_BASE64_CHARS = 22_400_000
        const val MAX_JSON_RESPONSE_BYTES = 24 * 1024 * 1024
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        val PNG_MEDIA_TYPE = "image/png".toMediaType()
    }
}
