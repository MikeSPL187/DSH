package com.dsh.ai

import com.dsh.runtime.host.SecretScrubber
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickLlmParserTest {

    @Test
    fun `parses OpenAI Chat Completions, Anthropic Messages and Google Gemini SSE deltas`() {
        val openAi = """{"choices":[{"delta":{"content":"Привет"}}]}"""
        assertEquals("Привет", QuickLlm.parseSseDelta(QuickLlm.Protocol.OPENAI_COMPAT, openAi))
        assertEquals("", QuickLlm.parseSseDelta(QuickLlm.Protocol.OPENAI_COMPAT, "[DONE]"))

        val anthropic = """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Hello Claude"}}"""
        assertEquals("Hello Claude", QuickLlm.parseSseDelta(QuickLlm.Protocol.ANTHROPIC, anthropic))
        assertEquals("", QuickLlm.parseSseDelta(QuickLlm.Protocol.ANTHROPIC, """{"type":"message_start"}"""))

        val gemini = """{"candidates":[{"content":{"parts":[{"text":"Hi "},{"text":"Gemini"}]}}]}"""
        assertEquals("Hi Gemini", QuickLlm.parseSseDelta(QuickLlm.Protocol.GEMINI, gemini))
    }

    @Test
    fun `bounded JSON parsing safely rejects deeply nested malicious SSE payloads`() {
        val nested = "[".repeat(300) + "]".repeat(300)
        assertEquals("", QuickLlm.parseSseDelta(QuickLlm.Protocol.OPENAI_COMPAT, nested))
        assertEquals("", QuickLlm.parseSseDelta(QuickLlm.Protocol.ANTHROPIC, nested))
        assertEquals("", QuickLlm.parseSseDelta(QuickLlm.Protocol.GEMINI, nested))
    }

    @Test
    fun `builds provider-specific request payloads and scrubs secrets`() {
        val scrubbed = SecretScrubber.scrub("token=ghp_1234567890abcdef1234567890abcdef1234")
        assertFalse(scrubbed.contains("ghp_1234567890abcdef1234567890abcdef1234"))

        val anthropicBody = QuickLlm.buildRequestBody(
            QuickLlm.Endpoint(QuickLlm.Protocol.ANTHROPIC, "https://api.anthropic.com/v1/messages", "claude-sonnet-4-5", "ref"),
            system = "Be concise",
            user = "Explain",
            maxTokens = 256,
        )
        assertTrue(anthropicBody.contains("\"system\":\"Be concise\""))
        assertTrue(anthropicBody.contains("\"model\":\"claude-sonnet-4-5\""))

        val geminiBody = QuickLlm.buildRequestBody(
            QuickLlm.Endpoint(QuickLlm.Protocol.GEMINI, "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:streamGenerateContent?alt=sse", "gemini-2.5-flash", "ref"),
            system = "Sys",
            user = "Prompt",
            maxTokens = 512,
        )
        assertTrue(geminiBody.contains("\"systemInstruction\""))
        assertTrue(geminiBody.contains("\"maxOutputTokens\":512"))
    }

    @Test
    fun `default endpoints use canonical ApiKeyVault provider keyRefs`() {
        val refs = QuickLlm.DEFAULT_ENDPOINTS.map { it.vaultRef }
        assertTrue(refs.contains("ANTHROPIC_API_KEY"))
        assertTrue(refs.contains("OPENAI_API_KEY"))
        assertTrue(refs.contains("GOOGLE_API_KEY"))
        assertFalse(refs.any { it.startsWith("provider_") })
    }
}
