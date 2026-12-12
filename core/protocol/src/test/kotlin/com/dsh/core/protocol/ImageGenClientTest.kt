package com.dsh.core.protocol

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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
            assertEquals("/v1/images/generations", server.takeRequest().path)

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
}
