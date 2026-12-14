package com.dsh.core.protocol

import com.dsh.core.model.QuotedReply
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectChatClientTest {
    @Test
    fun `streams multi-turn OpenAI reasoning and content deltas with quote and scrubbed secret`() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "text/event-stream")
                    .setBody(
                        listOf(
                            """data: {"choices":[{"delta":{"reasoning_content":"Think 1"}}]}""",
                            "",
                            """data: {"choices":[{"delta":{"content":"Hello "}}]}""",
                            "",
                            """data: {"choices":[{"delta":{"content":"world"},"finish_reason":"stop"}]}""",
                            "",
                            "data: [DONE]",
                            "",
                        ).joinToString("\n"),
                    ),
            )
            val client = DirectChatClient(OkHttpClient(), allowLoopbackOverride = true)
            val profile = DirectLlmProfile(
                id = "ds-r1",
                providerId = "deepseek",
                displayName = "DeepSeek R1",
                protocol = DirectLlmProtocol.OPENAI_COMPAT,
                baseUrl = server.url("/v1").toString(),
                modelId = "deepseek-reasoner",
                vaultRef = "llm_deepseek",
            )
            val events = client.streamChat(
                profile = profile,
                apiKey = "sk-test-secret-key",
                messages = listOf(
                    DirectTurnMessage(role = "user", text = "Hi"),
                    DirectTurnMessage(role = "assistant", text = "Hey"),
                    DirectTurnMessage(
                        role = "user",
                        text = "Use Bearer sk-1234567890abcdef please",
                        quote = QuotedReply("m1", "DSH", "previous snippet"),
                    ),
                ),
            ).toList()

            assertEquals(
                listOf(
                    DirectStreamEvent.ThinkingDelta("Think 1"),
                    DirectStreamEvent.TextDelta("Hello "),
                    DirectStreamEvent.TextDelta("world"),
                    DirectStreamEvent.Completed("stop"),
                ),
                events,
            )

            val recorded = server.takeRequest()
            assertEquals("/v1/chat/completions", recorded.path)
            assertEquals("Bearer sk-test-secret-key", recorded.getHeader("Authorization"))
            val body = recorded.body.readUtf8()
            assertFalse(body.contains("sk-1234567890abcdef"))
            assertTrue(body.contains("previous snippet"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `streams Anthropic thinking_delta and text_delta with version header`() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "text/event-stream")
                    .setBody(
                        listOf(
                            "event: content_block_delta",
                            """data: {"type":"content_block_delta","delta":{"type":"thinking_delta","thinking":"Plan"}}""",
                            "",
                            "event: content_block_delta",
                            """data: {"type":"content_block_delta","delta":{"type":"text_delta","text":"Done"}}""",
                            "",
                            "event: message_stop",
                            """data: {"type":"message_stop"}""",
                            "",
                        ).joinToString("\n"),
                    ),
            )
            val client = DirectChatClient(OkHttpClient(), allowLoopbackOverride = true)
            val profile = DirectLlmProfile(
                id = "claude",
                providerId = "anthropic",
                displayName = "Claude",
                protocol = DirectLlmProtocol.ANTHROPIC,
                baseUrl = server.url("/").toString(),
                modelId = "claude-sonnet-4-5",
                vaultRef = "llm_anthropic",
            )
            val events = client.streamChat(
                profile = profile,
                apiKey = "ant-key-123",
                messages = listOf(DirectTurnMessage(role = "user", text = "Hello")),
            ).toList()

            assertEquals(
                listOf(
                    DirectStreamEvent.ThinkingDelta("Plan"),
                    DirectStreamEvent.TextDelta("Done"),
                    DirectStreamEvent.Completed(null),
                ),
                events,
            )
            val req = server.takeRequest()
            assertEquals("/v1/messages", req.path)
            assertEquals("ant-key-123", req.getHeader("x-api-key"))
            assertEquals("2023-06-01", req.getHeader("anthropic-version"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `Gemini passes key strictly in x-goog-api-key header and parses thought parts`() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "text/event-stream")
                    .setBody(
                        listOf(
                            """data: {"candidates":[{"content":{"parts":[{"text":"Reasoning","thought":true},{"text":"Answer"}]}}]}""",
                            "",
                            """data: {"candidates":[{"finishReason":"STOP","content":{"parts":[]}}]}""",
                            "",
                        ).joinToString("\n"),
                    ),
            )
            val client = DirectChatClient(OkHttpClient(), allowLoopbackOverride = true)
            val profile = DirectLlmProfile(
                id = "gem",
                providerId = "gemini",
                displayName = "Gemini",
                protocol = DirectLlmProtocol.GEMINI,
                baseUrl = server.url("/v1beta").toString(),
                modelId = "gemini-2.5-flash",
                vaultRef = "llm_gemini",
            )
            val events = client.streamChat(
                profile = profile,
                apiKey = "AIzaTestKeyNeverInUrl1234567890",
                messages = listOf(DirectTurnMessage(role = "user", text = "Hi")),
            ).toList()

            assertEquals(
                listOf(
                    DirectStreamEvent.ThinkingDelta("Reasoning"),
                    DirectStreamEvent.TextDelta("Answer"),
                    DirectStreamEvent.Completed("STOP"),
                ),
                events,
            )
            val req = server.takeRequest()
            assertEquals("AIzaTestKeyNeverInUrl1234567890", req.getHeader("x-goog-api-key"))
            assertNull(req.requestUrl?.queryParameter("key"))
            assertFalse(req.path.orEmpty().contains("AIza"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `rejects HTTP redirects and oversized SSE lines`() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .setHeader("Location", "https://evil.example/steal"),
            )
            val client = DirectChatClient(OkHttpClient(), allowLoopbackOverride = true)
            val profile = DirectLlmProfile(
                id = "ds",
                providerId = "deepseek",
                displayName = "DS",
                protocol = DirectLlmProtocol.OPENAI_COMPAT,
                baseUrl = server.url("/v1").toString(),
                modelId = "deepseek-chat",
                vaultRef = "llm_deepseek",
            )
            val redirectEvents = client.streamChat(
                profile = profile,
                apiKey = "sk-123",
                messages = listOf(DirectTurnMessage(role = "user", text = "Hi")),
            ).toList()
            assertTrue(redirectEvents.single() is DirectStreamEvent.Failed)
            assertEquals(302, (redirectEvents.single() as DirectStreamEvent.Failed).httpCode)

            // Oversized SSE line (> 131_072 bytes):
            val hugeLine = "data: " + "x".repeat(BoundedSseReader.DEFAULT_MAX_LINE_BYTES + 64) + "\n\n"
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "text/event-stream")
                    .setBody(hugeLine),
            )
            val oversizedEvents = client.streamChat(
                profile = profile,
                apiKey = "sk-123",
                messages = listOf(DirectTurnMessage(role = "user", text = "Hi")),
            ).toList()
            assertTrue(oversizedEvents.last() is DirectStreamEvent.Failed)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `merges consecutive user turns for OpenAI-compatible endpoints and allows multi-megabyte SSE streams`() = runBlocking {
        assertTrue(
            "SSE total cap must accommodate long reasoning streams",
            BoundedSseReader.DEFAULT_MAX_TOTAL_CHARS >= 8 * 1024 * 1024,
        )
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "text/event-stream")
                    .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"OK\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"),
            )
            val client = DirectChatClient(OkHttpClient(), allowLoopbackOverride = true)
            val profile = DirectLlmProfile(
                id = "ds-r1",
                providerId = "deepseek",
                displayName = "DeepSeek R1",
                protocol = DirectLlmProtocol.OPENAI_COMPAT,
                baseUrl = server.url("/v1").toString(),
                modelId = "deepseek-reasoner",
                vaultRef = "deepseek",
            )
            val events = client.streamChat(
                profile = profile,
                apiKey = "sk-test",
                messages = listOf(
                    DirectTurnMessage(role = "user", text = "First question"),
                    DirectTurnMessage(role = "user", text = "Follow-up after failed reply"),
                ),
            ).toList()
            assertTrue(events.any { it is DirectStreamEvent.TextDelta && it.text == "OK" })
            val payload = server.takeRequest().body.readUtf8()
            val root = Json.parseToJsonElement(payload).jsonObject
            val messages = root.getValue("messages").jsonArray
            val userMessages = messages.filter { it.jsonObject["role"]?.jsonPrimitive?.content == "user" }
            assertEquals("Consecutive user turns must be merged into one user turn", 1, userMessages.size)
            val merged = userMessages[0].jsonObject.getValue("content").jsonPrimitive.content
            assertTrue(merged.contains("First question"))
            assertTrue(merged.contains("Follow-up after failed reply"))
        } finally {
            server.shutdown()
        }
    }
}
