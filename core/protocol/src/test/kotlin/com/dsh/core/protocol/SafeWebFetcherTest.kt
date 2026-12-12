package com.dsh.core.protocol

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafeWebFetcherTest {
    @Test
    fun `strips scripts and html tags, scrubs secrets, and caps body size at 512 KiB`() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val hugeBody = buildString {
                append("<html><head><title>Test &amp; Title</title><style>body{color:red}</style></head><body>")
                append("<script>alert('xss')</script>")
                append("<p>Hello <b>world</b>! Token Bearer sk-1234567890abcdef</p>")
                append("<div>")
                append("A".repeat(SafeWebFetcher.MAX_BODY_BYTES + 4096))
                append("</div></body></html>")
            }
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "text/html; charset=utf-8")
                    .setBody(hugeBody),
            )
            val fetcher = SafeWebFetcher(OkHttpClient(), allowLoopbackForTest = true)
            val page = fetcher.fetch(server.url("/page").toString()).getOrThrow()

            assertEquals("Test & Title", page.title)
            assertTrue(page.text.contains("Hello world!"))
            assertFalse(page.text.contains("alert('xss')"))
            assertFalse(page.text.contains("color:red"))
            assertFalse(page.text.contains("sk-1234567890abcdef"))
            assertTrue(page.text.length <= SafeWebFetcher.MAX_TEXT_CHARS)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `blocks redirect to loopback or private address in production mode`() = runBlocking {
        var requests = 0
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                requests++
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(302)
                    .message("Found")
                    .header("Location", "http://127.0.0.1:8080/internal-admin")
                    .body("".toResponseBody())
                    .build()
            }
            .build()

        val fetcher = SafeWebFetcher(mockHttp)
        val res = fetcher.fetch("https://example.com/start")
        assertTrue(res.isFailure)
        assertEquals(1, requests)
        assertTrue(fetcher.fetch("http://169.254.169.254/latest/meta-data").isFailure)
    }

    @Test
    fun `enforces max 3 redirect hops`() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            repeat(4) { i ->
                server.enqueue(
                    MockResponse()
                        .setResponseCode(302)
                        .setHeader("Location", "/hop/${i + 1}"),
                )
            }
            val fetcher = SafeWebFetcher(OkHttpClient(), allowLoopbackForTest = true)
            val res = fetcher.fetch(server.url("/hop/0").toString())
            assertTrue(res.isFailure)
        } finally {
            server.shutdown()
        }
    }
}
