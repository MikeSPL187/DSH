package com.dsh.core.protocol

import com.dsh.core.model.DeepResearchPhase
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeepResearchOrchestratorTest {
    @Test
    fun `runs decompose, deduplicated search, partial-tolerant fetch, and cited synthesis`() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/v1/chat/completions") -> {
                        val body = request.body.readUtf8()
                        if (body.contains("Decompose this user question")) {
                            MockResponse()
                                .setHeader("Content-Type", "text/event-stream")
                                .setBody("""data: {"choices":[{"delta":{"content":"[\"kotlin fts4\",\"room android fts4\"]"},"finish_reason":"stop"}]}""" + "\n\ndata: [DONE]\n\n")
                        } else {
                            MockResponse()
                                .setHeader("Content-Type", "text/event-stream")
                                .setBody("""data: {"choices":[{"delta":{"content":"Report based on [1] and [2]."},"finish_reason":"stop"}]}""" + "\n\ndata: [DONE]\n\n")
                        }
                    }
                    path.startsWith("/search") -> {
                        val base = server.url("").toString().trimEnd('/')
                        MockResponse()
                            .setHeader("Content-Type", "application/json")
                            .setBody(
                                """{"results":[
                                    {"url":"$base/page/1?utm_source=x","title":"Page 1","snippet":"First snippet"},
                                    {"url":"$base/page/1","title":"Duplicate Page 1","snippet":"Dup"},
                                    {"url":"$base/page/2","title":"Page 2","snippet":"Second snippet"},
                                    {"url":"$base/page/3","title":"Page 3 capped","snippet":"Third on same host"}
                                ]}""",
                            )
                    }
                    path.startsWith("/page/1") -> MockResponse()
                        .setHeader("Content-Type", "text/html")
                        .setBody("<html><title>Doc One</title><body><p>FTS4 works on Android API 26.</p></body></html>")
                    path.startsWith("/page/2") -> MockResponse().setResponseCode(500)
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val chatClient = DirectChatClient(OkHttpClient(), allowLoopbackOverride = true)
            val searchClient = WebSearchClient(OkHttpClient(), allowLoopbackForTest = true)
            val fetcher = SafeWebFetcher(OkHttpClient(), allowLoopbackForTest = true)
            val orchestrator = DeepResearchOrchestrator(chatClient, searchClient, fetcher)

            val profile = DirectLlmProfile(
                id = "ds",
                providerId = "deepseek",
                displayName = "DeepSeek",
                protocol = DirectLlmProtocol.OPENAI_COMPAT,
                baseUrl = server.url("/v1").toString(),
                modelId = "deepseek-chat",
                vaultRef = "llm_deepseek",
            )

            val updates = orchestrator.run(
                question = "How does Room FTS4 work on Android?",
                profile = profile,
                llmApiKey = "sk-test",
                searchProvider = WebSearchProviderKind.DEEPSEEK_SEARCH,
                searchApiKey = "sk-search",
                searchCustomUrl = server.url("/search").toString(),
            ).toList()

            val phases = updates.filterIsInstance<DeepResearchUpdate.Stage>().map { it.progress.phase }
            assertTrue(DeepResearchPhase.DECOMPOSING in phases)
            assertTrue(DeepResearchPhase.SEARCHING in phases)
            assertTrue(DeepResearchPhase.READING in phases)
            assertTrue(DeepResearchPhase.SYNTHESIZING in phases)
            assertEquals(DeepResearchPhase.DONE, phases.last())

            val completed = updates.filterIsInstance<DeepResearchUpdate.Completed>().single()
            assertEquals("Report based on [1] and [2].", completed.reportMarkdown)
            // URL deduplication + max 2 per domain keeps 2 sources, with source 1 ok and source 2 failed gracefully:
            assertEquals(2, completed.sources.size)
            assertTrue(completed.sources[0].fetchedOk)
            assertEquals("Doc One", completed.sources[0].title)
            assertEquals(false, completed.sources[1].fetchedOk)
        } finally {
            server.shutdown()
        }
    }
}
