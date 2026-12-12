package com.dsh.core.protocol

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class ImageGenClientTest {
    @Test
    fun `generates and edits OpenAI images and decodes bounded PNG`() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val samplePng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4)
            val b64 = Base64.getEncoder().encodeToString(samplePng)
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"data":[{"b64_json":"$b64","revised_prompt":"A sleek icon"}]}"""),
            )
            val client = ImageGenClient(OkHttpClient(), allowLoopbackForTest = true)
            val gen = client.generate(
                provider = ImageGenProviderKind.OPENAI_COMPAT,
                baseUrl = server.url("/v1").toString(),
                apiKey = "sk-img",
                model = "gpt-image-1",
                prompt = "Draw an icon",
            ).getOrThrow()
            assertArrayEquals(samplePng, gen.pngBytes)
            assertEquals("A sleek icon", gen.revisedPrompt)
            val genReq = server.takeRequest()
            assertEquals("/v1/images/generations", genReq.path)
            // gpt-image-1 must NOT send response_format (API rejects it with HTTP 400).
            assertFalse(genReq.body.readUtf8().contains("response_format"))

            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"data":[{"b64_json":"$b64"}]}"""),
            )
            val edited = client.edit(
                provider = ImageGenProviderKind.OPENAI_COMPAT,
                baseUrl = server.url("/v1").toString(),
                apiKey = "sk-img",
                model = "gpt-image-1",
                prompt = "Add glow",
                imagePngBytes = samplePng,
            ).getOrThrow()
            assertArrayEquals(samplePng, edited.pngBytes)
            val editReq = server.takeRequest()
            assertEquals("/v1/images/edits", editReq.path)
            assertTrue(editReq.getHeader("Content-Type").orEmpty().startsWith("multipart/form-data"))
            assertFalse(editReq.body.readUtf8().contains("name=\"response_format\""))

            // Legacy dall-e-3 still sends response_format=b64_json.
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"data":[{"b64_json":"$b64"}]}"""),
            )
            client.generate(
                provider = ImageGenProviderKind.OPENAI_COMPAT,
                baseUrl = server.url("/v1").toString(),
                apiKey = "sk-img",
                model = "dall-e-3",
                prompt = "Draw a banner",
            ).getOrThrow()
            val dalleReq = server.takeRequest()
            assertTrue(dalleReq.body.readUtf8().contains("\"response_format\":\"b64_json\""))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `Gemini image generation sends key via header and parses inlineData`() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val samplePng = byteArrayOf(1, 2, 3, 4, 5)
            val b64 = Base64.getEncoder().encodeToString(samplePng)
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"candidates":[{"content":{"parts":[{"text":"Done"},{"inlineData":{"mimeType":"image/png","data":"$b64"}}]}}]}"""),
            )
            val client = ImageGenClient(OkHttpClient(), allowLoopbackForTest = true)
            val res = client.generate(
                provider = ImageGenProviderKind.GEMINI_IMAGEN,
                baseUrl = server.url("/v1beta").toString(),
                apiKey = "AIzaGemImgKey123",
                model = "gemini-2.0-flash-exp-image-generation",
                prompt = "Sunset",
            ).getOrThrow()

            assertArrayEquals(samplePng, res.pngBytes)
            assertEquals("Done", res.revisedPrompt)
            val req = server.takeRequest()
            assertEquals("AIzaGemImgKey123", req.getHeader("x-goog-api-key"))
            assertNull(req.requestUrl?.queryParameter("key"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `OpenRouter image generation uses chat completions modalities and decodes data URI`() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val samplePng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 7, 8, 9)
            val b64 = Base64.getEncoder().encodeToString(samplePng)
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """{"choices":[{"message":{"content":"Generated","images":[{"type":"image_url","image_url":{"url":"data:image/png;base64,$b64"}}]}}]}""",
                    ),
            )
            val client = ImageGenClient(OkHttpClient(), allowLoopbackForTest = true)
            val res = client.generate(
                provider = ImageGenProviderKind.OPENROUTER,
                baseUrl = server.url("/api/v1").toString(),
                apiKey = "sk-or-v1-test",
                model = "google/gemini-2.5-flash-image-preview",
                prompt = "Porcelain teacup",
            ).getOrThrow()

            assertArrayEquals(samplePng, res.pngBytes)
            assertEquals("image/png", res.mimeType)
            assertEquals("Generated", res.revisedPrompt)
            val req = server.takeRequest()
            assertEquals("/api/v1/chat/completions", req.path)
            assertEquals("Bearer sk-or-v1-test", req.getHeader("Authorization"))
            val body = req.body.readUtf8()
            assertTrue(body.contains("\"modalities\":[\"image\",\"text\"]"))
        } finally {
            server.shutdown()
        }
    }
}
