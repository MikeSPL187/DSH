package com.dsh.runtime.host

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GitHubAuthResilienceTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `awaitToken survives 5xx and 429 with backoff and increments interval by 5s on slow_down`() = runBlocking {
        // 1) HTTP 503 (transient -> backoff)
        server.enqueue(MockResponse().setResponseCode(503).setBody("Service Unavailable"))
        // 2) HTTP 429 with Retry-After: 7
        server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "7").setBody("{}"))
        // 3) slow_down -> interval += 5s (5 -> 10s)
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"error":"slow_down"}"""))
        // 4) authorization_pending (after 10s wait)
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"error":"authorization_pending"}"""))
        // 5) success token
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"access_token":"gho_ok_123"}"""))

        val base = server.url("").toString().trimEnd('/')
        val auth = GitHubAuth(clientId = "test-client", baseUrl = base, apiUrl = base)
        val code = GitHubAuth.DeviceCode(
            deviceCode = "dev-1",
            userCode = "ABCD-1234",
            verificationUri = "https://github.com/login/device",
            expiresInSec = 900,
            intervalSec = 5,
        )

        val sleeps = mutableListOf<Long>()
        var fakeNow = 1_000_000L
        val result = auth.awaitToken(
            code = code,
            clockMs = { fakeNow },
            sleepMs = { ms ->
                sleeps += ms
                fakeNow += ms
            },
        )

        assertEquals(GitHubAuth.Poll.Token("gho_ok_123"), result)
        // Проверяем: базовый сон 5s -> 503 (backoff 2s) -> 5s -> 429 (Retry-After 7s) -> 5s -> slow_down (+5s -> 10s) -> 10s -> token
        assertEquals(listOf(5_000L, 2_000L, 5_000L, 7_000L, 5_000L, 10_000L, 10_000L), sleeps)
    }

    @Test
    fun `awaitToken fails after maxConsecutiveErrors on persistent 500`() = runBlocking {
        repeat(4) { server.enqueue(MockResponse().setResponseCode(500).setBody("boom")) }
        val base = server.url("").toString().trimEnd('/')
        val auth = GitHubAuth(clientId = "test-client", baseUrl = base, apiUrl = base)
        val code = GitHubAuth.DeviceCode("dev-2", "EFGH-5678", "https://github.com/login/device", 900, 5)
        var fakeNow = 0L
        val result = auth.awaitToken(
            code = code,
            maxConsecutiveErrors = 3,
            clockMs = { fakeNow },
            sleepMs = { fakeNow += it },
        )
        assertTrue(result is GitHubAuth.Poll.Failed)
    }
}
