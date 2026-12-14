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
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit

enum class WebSearchProviderKind {
    DEEPSEEK_SEARCH,
    PERPLEXITY,
    EXA,
    TAVILY,
    SEARXNG,
}

data class WebSearchResult(
    val title: String,
    val url: String,
    val domain: String,
    val snippet: String,
    val date: String? = null,
)

/**
 * Клиент веб-поиска по 5 провайдерам (DeepSeek Search, Perplexity, Exa, Tavily, SearXNG)
 * с SSRF-валидацией URL, приватностью `sendQuestion == false` и ограниченным разбором JSON.
 */
class WebSearchClient internal constructor(
    private val baseClient: OkHttpClient,
    private val allowLoopbackForTest: Boolean,
) {
    constructor(baseClient: OkHttpClient = OkHttpClient()) : this(baseClient, false)

    private val safeClient: OkHttpClient by lazy {
        baseClient.newBuilder()
            .cookieJar(okhttp3.CookieJar.NO_COOKIES)
            .followRedirects(false)
            .followSslRedirects(false)
            .dns(SafePublicDns(allowLoopback = allowLoopbackForTest, delegate = baseClient.dns))
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    suspend fun search(
        provider: WebSearchProviderKind,
        query: String,
        apiKey: String = "",
        count: Int = 10,
        customUrl: String? = null,
        sendQuestion: Boolean = false,
        originalQuestion: String? = null,
    ): Result<List<WebSearchResult>> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            val cleanQuery = SecretScrubber.scrub(query.trim()).take(MAX_QUERY_CHARS)
            require(cleanQuery.isNotEmpty()) { "Search query must not be empty" }

            val targetUrl = resolveEndpoint(provider, cleanQuery, customUrl)
                ?: throw IllegalArgumentException("Blocked or invalid search endpoint URL")

            val client = safeClient

            val request = buildRequest(
                provider = provider,
                url = targetUrl,
                query = cleanQuery,
                apiKey = apiKey,
                count = count.coerceIn(1, 50),
                sendQuestion = sendQuestion,
                originalQuestion = originalQuestion,
            )

            client.newCall(request).await().use { response ->
                if (response.code in 300..399) {
                    throw IOException("Redirects are not allowed (HTTP ${response.code})")
                }
                val raw = response.body?.let { readBoundedUtf8(it, MAX_RESPONSE_BYTES) }.orEmpty()
                if (!response.isSuccessful) {
                    throw IOException("Search HTTP ${response.code}: ${SecretScrubber.scrub(raw.take(240))}")
                }
                parseResults(provider, raw)
            }
        }
    }

    private fun resolveEndpoint(
        provider: WebSearchProviderKind,
        query: String,
        customUrl: String?,
    ): String? {
        val rawUrl = when (provider) {
            WebSearchProviderKind.DEEPSEEK_SEARCH -> customUrl?.takeIf { it.isNotBlank() } ?: DEEPSEEK_SEARCH_URL
            WebSearchProviderKind.PERPLEXITY -> customUrl?.takeIf { it.isNotBlank() } ?: PERPLEXITY_URL
            WebSearchProviderKind.EXA -> customUrl?.takeIf { it.isNotBlank() } ?: EXA_URL
            WebSearchProviderKind.TAVILY -> customUrl?.takeIf { it.isNotBlank() } ?: TAVILY_URL
            WebSearchProviderKind.SEARXNG -> {
                val base = customUrl?.trim()?.takeIf { it.isNotBlank() } ?: return null
                val validBase = PublicNetGuard.validateRemoteHttpUrl(base, allowLoopback = allowLoopbackForTest) ?: return null
                val parsed = validBase.toHttpUrlOrNull() ?: return null
                val builder = parsed.newBuilder().query(null).fragment(null)
                if (!parsed.encodedPath.trimEnd('/').endsWith("/search")) {
                    builder.addPathSegment("search")
                }
                builder.addQueryParameter("q", query)
                builder.addQueryParameter("format", "json")
                builder.build().toString()
            }
        }
        return PublicNetGuard.validateRemoteHttpUrl(rawUrl, allowLoopback = allowLoopbackForTest)
    }

    private fun buildRequest(
        provider: WebSearchProviderKind,
        url: String,
        query: String,
        apiKey: String,
        count: Int,
        sendQuestion: Boolean,
        originalQuestion: String?,
    ): Request {
        val builder = Request.Builder().url(url).header("Accept", "application/json")
        if (provider == WebSearchProviderKind.SEARXNG) {
            if (apiKey.isNotBlank()) builder.header("Authorization", "Bearer $apiKey")
            return builder.get().build()
        }

        val payload = when (provider) {
            WebSearchProviderKind.DEEPSEEK_SEARCH -> buildJsonObject {
                put("query", query)
                put("count", count)
                put("need_content", false)
                if (sendQuestion && !originalQuestion.isNullOrBlank()) {
                    put("ori_question", SecretScrubber.scrub(originalQuestion.trim()).take(128))
                }
            }
            WebSearchProviderKind.PERPLEXITY -> buildJsonObject {
                put("model", "sonar")
                put("messages", kotlinx.serialization.json.buildJsonArray {
                    add(buildJsonObject {
                        put("role", "user")
                        put("content", query)
                    })
                })
            }
            WebSearchProviderKind.EXA -> buildJsonObject {
                put("query", query)
                put("numResults", count.coerceIn(1, 25))
                put("contents", buildJsonObject {
                    put("highlights", buildJsonObject { put("numSentences", 2) })
                })
            }
            WebSearchProviderKind.TAVILY -> buildJsonObject {
                put("query", query)
                put("max_results", count.coerceIn(1, 20))
                put("include_answer", false)
                if (apiKey.isNotBlank()) put("api_key", apiKey)
            }
            WebSearchProviderKind.SEARXNG -> JsonObject(emptyMap())
        }

        when (provider) {
            WebSearchProviderKind.EXA -> {
                if (apiKey.isNotBlank()) {
                    builder.header("x-api-key", apiKey)
                    builder.header("Authorization", "Bearer $apiKey")
                }
            }
            else -> {
                if (apiKey.isNotBlank()) {
                    builder.header("Authorization", "Bearer $apiKey")
                }
            }
        }

        return builder
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
    }

    private fun parseResults(provider: WebSearchProviderKind, raw: String): List<WebSearchResult> {
        if (raw.isBlank()) return emptyList()
        val root = json.parseBoundedJson(raw) as? JsonObject ?: return emptyList()
        val dataObj = (root["data"] as? JsonObject) ?: (root["value"] as? JsonObject) ?: root

        if (provider == WebSearchProviderKind.PERPLEXITY) {
            val searchResults = (dataObj["search_results"] as? JsonArray) ?: (root["search_results"] as? JsonArray)
            if (searchResults != null) {
                return parseResultArray(searchResults)
            }
            val citations = (root["citations"] as? JsonArray).orEmpty()
            val summarySnippet = ((root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject)
                ?.let { it["message"] as? JsonObject }
                ?.optString("content")
                .orEmpty()
            return citations.mapIndexedNotNull { idx, el ->
                val url = (el as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@mapIndexedNotNull null
                toSafeResult(
                    url = url,
                    title = domainOf(url).ifEmpty { "Source ${idx + 1}" },
                    snippet = summarySnippet.take(240),
                    date = null,
                )
            }
        }

        val array = (dataObj["results"] as? JsonArray)
            ?: (root["results"] as? JsonArray)
            ?: return emptyList()
        return parseResultArray(array)
    }

    private fun parseResultArray(array: JsonArray): List<WebSearchResult> =
        array.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val url = obj.optString("url") ?: return@mapNotNull null
            val title = obj.optString("title").orEmpty()
            val highlights = (obj["highlights"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                ?.joinToString(" … ")
                ?.takeIf { it.isNotBlank() }
            val snippet = highlights
                ?: obj.optString("snippet")
                ?: obj.optString("summary")
                ?: obj.optString("content")
                ?: obj.optString("text")
                ?: ""
            val date = obj.optString("date")
                ?: obj.optString("publishedDate")
                ?: obj.optString("published_date")
            toSafeResult(url = url, title = title, snippet = snippet, date = date)
        }

    private fun toSafeResult(
        url: String,
        title: String,
        snippet: String,
        date: String?,
    ): WebSearchResult? {
        val validUrl = PublicNetGuard.validateRemoteHttpUrl(url, allowLoopback = allowLoopbackForTest) ?: return null
        val domain = domainOf(validUrl)
        return WebSearchResult(
            title = SecretScrubber.scrub(title).trim().ifEmpty { domain }.take(240),
            url = validUrl,
            domain = domain,
            snippet = SecretScrubber.scrub(snippet).trim().take(600),
            date = date?.trim()?.takeIf { it.isNotEmpty() }?.take(64),
        )
    }

    private fun domainOf(url: String): String =
        runCatching { URI(url).host?.lowercase()?.removePrefix("www.") }.getOrNull().orEmpty()

    private fun readBoundedUtf8(body: okhttp3.ResponseBody, maxBytes: Int): String {
        val source = body.source()
        val buf = okio.Buffer()
        while (!source.exhausted() && buf.size < maxBytes.toLong()) {
            val toRead = minOf(8192L, maxBytes.toLong() - buf.size)
            val read = source.read(buf, toRead)
            if (read <= 0L) break
        }
        return buf.readUtf8()
    }

    private companion object {
        const val DEEPSEEK_SEARCH_URL = "https://api.deepseek.com/v1/tools/search"
        const val PERPLEXITY_URL = "https://api.perplexity.ai/chat/completions"
        const val EXA_URL = "https://api.exa.ai/search"
        const val TAVILY_URL = "https://api.tavily.com/search"
        const val MAX_QUERY_CHARS = 500
        const val MAX_RESPONSE_BYTES = 1024 * 1024
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
