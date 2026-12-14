package com.dsh.core.protocol

import com.dsh.core.model.CitationSource
import com.dsh.core.model.DeepResearchPhase
import com.dsh.core.model.DeepResearchProgress
import com.dsh.core.model.SecretScrubber
import com.dsh.core.model.Tr
import com.dsh.core.model.parseBoundedJson
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import java.net.URI
import java.util.Locale

sealed interface DeepResearchUpdate {
    data class Stage(val progress: DeepResearchProgress) : DeepResearchUpdate
    data class Delta(val text: String) : DeepResearchUpdate
    data class Completed(val reportMarkdown: String, val sources: List<CitationSource>) : DeepResearchUpdate
    data class Failed(val message: String) : DeepResearchUpdate
}

/**
 * Многоэтапный оркестратор Deep Research:
 * 1) Декомпозиция вопроса на 3–5 подзапросов через [DirectChatClient]
 * 2) Параллельный поиск (`Semaphore(3)`) и дедупликация URL (макс. 2/домен, до 15–20 источников)
 * 3) Параллельное чтение страниц (`Semaphore(4)`) через [SafeWebFetcher]
 * 4) Потоковый синтез ответа с инлайновыми ссылками `[1]..[N]`.
 */
class DeepResearchOrchestrator(
    private val chatClient: DirectChatClient,
    private val searchClient: WebSearchClient,
    private val webFetcher: SafeWebFetcher,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun run(
        question: String,
        profile: DirectLlmProfile,
        llmApiKey: String,
        searchProvider: WebSearchProviderKind,
        searchApiKey: String,
        searchCustomUrl: String? = null,
        sendQuestionToSearch: Boolean = false,
        maxSources: Int = DEFAULT_MAX_SOURCES,
    ): Flow<DeepResearchUpdate> = channelFlow {
        val cleanQuestion = SecretScrubber.scrub(question.trim())
        if (cleanQuestion.isEmpty()) {
            send(DeepResearchUpdate.Failed(Tr.t("Question is empty", "Вопрос пуст")))
            return@channelFlow
        }

        try {
            send(
                DeepResearchUpdate.Stage(
                    DeepResearchProgress(
                        phase = DeepResearchPhase.DECOMPOSING,
                        message = Tr.t("Breaking down the question…", "Разбиваю вопрос на подзапросы…"),
                    ),
                ),
            )

            val subQueries = decomposeQuestion(cleanQuestion, profile, llmApiKey)

            send(
                DeepResearchUpdate.Stage(
                    DeepResearchProgress(
                        phase = DeepResearchPhase.SEARCHING,
                        queries = subQueries,
                        message = Tr.t("Searching the web…", "Ищу источники в интернете…"),
                    ),
                ),
            )

            val searchHits = searchAllQueries(
                queries = subQueries,
                provider = searchProvider,
                apiKey = searchApiKey,
                customUrl = searchCustomUrl,
                sendQuestion = sendQuestionToSearch,
                originalQuestion = cleanQuestion,
            )

            val selected = deduplicateAndCap(searchHits, maxSources.coerceIn(1, 20))
            if (selected.isEmpty()) {
                val msg = Tr.t("No usable web sources found", "Не удалось найти подходящие веб-источники")
                send(DeepResearchUpdate.Stage(DeepResearchProgress(DeepResearchPhase.FAILED, queries = subQueries, message = msg)))
                send(DeepResearchUpdate.Failed(msg))
                return@channelFlow
            }

            val total = selected.size
            send(
                DeepResearchUpdate.Stage(
                    DeepResearchProgress(
                        phase = DeepResearchPhase.READING,
                        queries = subQueries,
                        completedSources = 0,
                        totalSources = total,
                        activeDomains = selected.take(4).map { it.domain }.distinct(),
                        message = Tr.t("Reading sources 0/$total…", "Изучаю источники 0/$total…"),
                    ),
                ),
            )

            val fetched = readSources(selected, subQueries) { progress ->
                send(DeepResearchUpdate.Stage(progress))
            }

            val citations = fetched.mapIndexed { idx, entry ->
                CitationSource(
                    index = idx + 1,
                    url = entry.search.url,
                    domain = entry.search.domain,
                    title = entry.page?.title?.takeIf { it.isNotBlank() } ?: entry.search.title,
                    snippet = entry.search.snippet,
                    fetchedOk = entry.page != null,
                )
            }

            send(
                DeepResearchUpdate.Stage(
                    DeepResearchProgress(
                        phase = DeepResearchPhase.SYNTHESIZING,
                        queries = subQueries,
                        completedSources = total,
                        totalSources = total,
                        message = Tr.t("Synthesizing cited report…", "Составляю итоговый отчёт со ссылками…"),
                    ),
                ),
            )

            val synthesisPrompt = buildSynthesisPrompt(cleanQuestion, citations, fetched)
            val report = StringBuilder()
            var streamFailure: String? = null

            chatClient.streamChat(
                profile = profile,
                apiKey = llmApiKey,
                messages = listOf(DirectTurnMessage(role = "user", text = synthesisPrompt)),
                systemPrompt = SYNTHESIS_SYSTEM_PROMPT,
            ).collect { ev ->
                when (ev) {
                    is DirectStreamEvent.TextDelta -> {
                        report.append(ev.text)
                        send(DeepResearchUpdate.Delta(ev.text))
                    }
                    is DirectStreamEvent.ThinkingDelta -> Unit
                    is DirectStreamEvent.Completed -> Unit
                    is DirectStreamEvent.Failed -> streamFailure = "HTTP ${ev.httpCode}: ${ev.message}"
                }
            }

            if (streamFailure != null) {
                val msg = streamFailure!!
                send(DeepResearchUpdate.Stage(DeepResearchProgress(DeepResearchPhase.FAILED, queries = subQueries, completedSources = total, totalSources = total, message = msg)))
                send(DeepResearchUpdate.Failed(msg))
                return@channelFlow
            }

            send(
                DeepResearchUpdate.Stage(
                    DeepResearchProgress(
                        phase = DeepResearchPhase.DONE,
                        queries = subQueries,
                        completedSources = total,
                        totalSources = total,
                        message = Tr.t("Research complete", "Исследование завершено"),
                    ),
                ),
            )
            send(DeepResearchUpdate.Completed(reportMarkdown = report.toString(), sources = citations))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val msg = SecretScrubber.scrub(e.message ?: "Deep research failed")
            send(DeepResearchUpdate.Stage(DeepResearchProgress(DeepResearchPhase.FAILED, message = msg)))
            send(DeepResearchUpdate.Failed(msg))
        }
    }

    private suspend fun decomposeQuestion(
        question: String,
        profile: DirectLlmProfile,
        apiKey: String,
    ): List<String> {
        val prompt = buildString {
            appendLine("Decompose this user question into 3 to 5 concise, diverse web search queries.")
            appendLine("Return ONLY a JSON array of strings, e.g. [\"query 1\", \"query 2\", \"query 3\"].")
            appendLine()
            append("Question: ").append(question.take(1000))
        }
        // Для рассуждающих моделей DeepSeek при малом max_tokens бюджет уходит в reasoning_content,
        // оставляя content пустым; используем быстрый deepseek-chat для декомпозиции запросов.
        val decomposeProfile = if (profile.providerId.contains("deepseek", ignoreCase = true) &&
            profile.modelId in setOf("deepseek-reasoner", "deepseek-v4-pro", "deepseek-flash")
        ) {
            profile.copy(modelId = "deepseek-chat")
        } else {
            profile
        }
        val raw = chatClient.completeOnce(
            profile = decomposeProfile,
            apiKey = apiKey,
            messages = listOf(DirectTurnMessage(role = "user", text = prompt)),
            systemPrompt = "You generate focused web search queries. Reply with a JSON array of strings only.",
            maxTokens = 320,
        ).getOrNull()

        val parsed = raw?.let { parseQueriesFromResponse(it) }.orEmpty()
        return parsed.ifEmpty { listOf(question.take(200)) }.take(5)
    }

    private fun parseQueriesFromResponse(raw: String): List<String> {
        val cleaned = raw.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val array = runCatching {
            val start = cleaned.indexOf('[')
            val end = cleaned.lastIndexOf(']')
            if (start >= 0 && end > start) {
                json.parseBoundedJson(cleaned.substring(start, end + 1)) as? JsonArray
            } else null
        }.getOrNull()

        if (array != null) {
            val fromJson = array.mapNotNull { el ->
                (el as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
            }.distinct().take(5)
            if (fromJson.isNotEmpty()) return fromJson
        }

        return cleaned.lines()
            .map { line -> line.trim().replace(BULLET_PREFIX_REGEX, "").trim('"', '\'', ' ') }
            .filter { it.length >= 3 }
            .distinct()
            .take(5)
    }

    private suspend fun searchAllQueries(
        queries: List<String>,
        provider: WebSearchProviderKind,
        apiKey: String,
        customUrl: String?,
        sendQuestion: Boolean,
        originalQuestion: String,
    ): List<WebSearchResult> = coroutineScope {
        val sem = Semaphore(3)
        val perQueryCount = if (queries.size <= 2) 10 else 6
        queries.map { q ->
            async {
                sem.withPermit {
                    runSuspendCatching {
                        searchClient.search(
                            provider = provider,
                            query = q,
                            apiKey = apiKey,
                            count = perQueryCount,
                            customUrl = customUrl,
                            sendQuestion = sendQuestion,
                            originalQuestion = originalQuestion,
                        ).getOrDefault(emptyList())
                    }.getOrDefault(emptyList())
                }
            }
        }.awaitAll().flatten()
    }

    private fun deduplicateAndCap(results: List<WebSearchResult>, maxSources: Int): List<WebSearchResult> {
        val seenUrls = HashSet<String>(results.size)
        val domainCounts = HashMap<String, Int>()
        val selected = ArrayList<WebSearchResult>(maxSources)
        for (item in results) {
            val norm = normalizeUrl(item.url)
            if (!seenUrls.add(norm)) continue
            val domain = item.domain.lowercase(Locale.ROOT)
            val count = domainCounts[domain] ?: 0
            if (domain.isNotEmpty() && count >= MAX_PER_DOMAIN) continue
            domainCounts[domain] = count + 1
            selected.add(item)
            if (selected.size >= maxSources) break
        }
        return selected
    }

    private data class FetchedEntry(
        val search: WebSearchResult,
        val page: FetchedWebPage?,
    )

    private suspend fun readSources(
        selected: List<WebSearchResult>,
        queries: List<String>,
        onProgress: suspend (DeepResearchProgress) -> Unit,
    ): List<FetchedEntry> = coroutineScope {
        val sem = Semaphore(4)
        val mutex = Mutex()
        var completed = 0
        val activeDomains = LinkedHashSet<String>()
        val total = selected.size

        selected.mapIndexed { idx, item ->
            async {
                sem.withPermit {
                    mutex.withLock { activeDomains.add(item.domain) }
                    val page = try {
                        withTimeoutOrNull(PER_SOURCE_TIMEOUT_MS) {
                            webFetcher.fetch(item.url).getOrNull()
                        }
                    } finally {
                        val snapshot: Pair<Int, List<String>> = mutex.withLock {
                            activeDomains.remove(item.domain)
                            completed++
                            completed to activeDomains.toList()
                        }
                        onProgress(
                            DeepResearchProgress(
                                phase = DeepResearchPhase.READING,
                                queries = queries,
                                completedSources = snapshot.first,
                                totalSources = total,
                                activeDomains = snapshot.second,
                                message = Tr.t(
                                    "Reading sources ${snapshot.first}/$total…",
                                    "Изучаю источники ${snapshot.first}/$total…",
                                ),
                            ),
                        )
                    }
                    idx to FetchedEntry(item, page)
                }
            }
        }.awaitAll().sortedBy { it.first }.map { it.second }
    }

    private fun buildSynthesisPrompt(
        question: String,
        citations: List<CitationSource>,
        fetched: List<FetchedEntry>,
    ): String = buildString {
        appendLine("User question: $question")
        appendLine()
        appendLine("Sources (cite inline using [1], [2], ... corresponding strictly to these numbers):")
        var budget = MAX_SYNTHESIS_CONTEXT_CHARS
        for (i in citations.indices) {
            val cit = citations[i]
            val bodyText = fetched[i].page?.text?.takeIf { it.isNotBlank() } ?: cit.snippet
            val excerpt = bodyText.take(minOf(PER_SOURCE_EXCERPT_CHARS, budget.coerceAtLeast(200)))
            budget = (budget - excerpt.length).coerceAtLeast(0)
            appendLine("[${cit.index}] ${cit.title} (${cit.url})")
            appendLine(excerpt)
            appendLine()
            if (budget <= 0) break
        }
        appendLine("Write a well-structured Markdown report answering the user question in the same language as the question.")
        appendLine("Cite supporting claims inline with [n] (e.g. [1], [2]). Do not invent source indices beyond [1]..[${citations.size}].")
    }

    internal companion object {
        const val DEFAULT_MAX_SOURCES = 18
        const val MAX_PER_DOMAIN = 2
        const val PER_SOURCE_TIMEOUT_MS = 10_000L
        const val PER_SOURCE_EXCERPT_CHARS = 2_400
        const val MAX_SYNTHESIS_CONTEXT_CHARS = 32_000

        private val BULLET_PREFIX_REGEX = Regex("""^(?:[-*•]|\d+[.)])\s*""")
        private val TRACKING_PARAMS = setOf("fbclid", "gclid", "mc_cid", "mc_eid", "ref", "source")

        private const val SYNTHESIS_SYSTEM_PROMPT =
            "You are a thorough research analyst. Synthesize accurate, well-cited answers from the provided sources only."

        fun normalizeUrl(raw: String): String {
            val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return raw.trim()
            val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return raw.trim()
            val host = uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.") ?: return raw.trim()
            val port = if (uri.port == -1 || (scheme == "https" && uri.port == 443) || (scheme == "http" && uri.port == 80)) {
                ""
            } else {
                ":${uri.port}"
            }
            val path = (uri.rawPath ?: "/").let { p ->
                if (p.length > 1) p.trimEnd('/') else if (p.isEmpty()) "/" else p
            }
            val filteredQuery = uri.rawQuery
                ?.split('&')
                ?.filter { pair ->
                    val key = pair.substringBefore('=').lowercase(Locale.ROOT)
                    key.isNotEmpty() && !key.startsWith("utm_") && key !in TRACKING_PARAMS
                }
                ?.sorted()
                ?.joinToString("&")
                ?.takeIf { it.isNotEmpty() }
            return buildString {
                append(scheme).append("://").append(host).append(port).append(path)
                if (filteredQuery != null) append('?').append(filteredQuery)
            }
        }
    }
}
