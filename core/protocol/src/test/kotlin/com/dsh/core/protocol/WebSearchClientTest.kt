package com.dsh.core.protocol

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebSearchClientTest {
    @Test
    fun `parses DeepSeek search results and honors sendQuestion false privacy`() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """{
                          "results":[
                            {"url":"https://kotlinlang.org/docs","title":"Kotlin Docs","snippet":"Coroutines guide","date":"2026-01-01"},
                            {"url":"http://127.0.0.1/secret","title":"Blocked local","snippet":"Should be filtered unless loopback"}
                          ]
                        }""",
                    ),
            )
            val client = WebSearchClient(OkHttpClient(), allowLoopbackForTest = true)
            val res = client.search(
                provider = WebSearchProviderKind.DEEPSEEK_SEARCH,
                query = "kotlin coroutines",
                apiKey = "ds-key",
                customUrl = server.url("/v1/tools/search").toString(),
                sendQuestion = false,
                originalQuestion = "my private question secret",
            ).getOrThrow()

            assertTrue(res.any { it.url == "https://kotlinlang.org/docs" && it.domain == "kotlinlang.org" })
            val reqBody = server.takeRequest().body.readUtf8()
            assertFalse(reqBody.contains("ori_question"))
            assertFalse(reqBody.contains("my private question"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `parses Perplexity and Exa search payloads and rejects invalid custom URL`() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """{
                          "search_results":[
                            {"url":"https://www.example.com/a","title":"Example A","snippet":"Snippet A"}
                          ]
                        }""",
                    ),
            )
            val client = WebSearchClient(OkHttpClient(), allowLoopbackForTest = true)
            val pplx = client.search(
                provider = WebSearchProviderKind.PERPLEXITY,
                query = "example",
                apiKey = "pplx-key",
                customUrl = server.url("/chat/completions").toString(),
            ).getOrThrow()
            assertEquals("example.com", pplx.single().domain)

            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """{
                          "results":[
                            {"url":"https://exa.ai/post","title":"Exa Post","highlights":["Highlight 1"],"publishedDate":"2026-02-01"}
                          ]
                        }""",
                    ),
            )
            val exa = client.search(
                provider = WebSearchProviderKind.EXA,
                query = "exa",
                apiKey = "exa-key",
                customUrl = server.url("/search").toString(),
            ).getOrThrow()
            assertEquals("Highlight 1", exa.single().snippet)

            val prodClient = WebSearchClient(OkHttpClient())
            val ssrf = prodClient.search(
                provider = WebSearchProviderKind.SEARXNG,
                query = "test",
                customUrl = "http://192.168.1.10/search",
            )
            assertTrue(ssrf.isFailure)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `parses DeepSeek search summary field when snippet is absent`() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """{"results":[{"url":"https://deepseek.com/news","title":"DeepSeek News","summary":"Summary-only body from live search"}]}""",
                    ),
            )
            val client = WebSearchClient(OkHttpClient(), allowLoopbackForTest = true)
            val res = client.search(
                provider = WebSearchProviderKind.DEEPSEEK_SEARCH,
                query = "deepseek",
                apiKey = "ds-key",
                customUrl = server.url("/v1/tools/search").toString(),
            ).getOrThrow()
            assertEquals(1, res.size)
            assertEquals("Summary-only body from live search", res.single().snippet)
        } finally {
            server.shutdown()
        }
    }
}
