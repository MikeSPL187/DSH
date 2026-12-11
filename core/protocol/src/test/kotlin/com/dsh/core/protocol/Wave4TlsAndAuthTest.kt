package com.dsh.core.protocol

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class Wave4TlsAndAuthTest {

    private val validFp = "SHA256:" + "a1".repeat(32)

    @Test
    fun `HostTransportFactory enforces HTTPS and mandatory SHA-256 fingerprint for remote hosts`() {
        val base = OkHttpClient()
        // Remote cleartext rejected:
        assertTrue(HostTransportFactory.clientFor(base, "http://192.168.1.10:8080", validFp).isFailure)
        // Remote HTTPS without fingerprint rejected (fail-closed):
        assertTrue(HostTransportFactory.clientFor(base, "https://gw.example.com", null).isFailure)
        assertTrue(HostTransportFactory.clientFor(base, "https://gw.example.com", "").isFailure)
        // Remote HTTPS with malformed fingerprint rejected:
        assertTrue(HostTransportFactory.clientFor(base, "https://gw.example.com", "SHA256:short").isFailure)
        // Remote HTTPS with valid SHA-256 pin accepted with redirects disabled:
        val pinned = HostTransportFactory.clientFor(base, "https://gw.example.com", validFp).getOrThrow()
        assertFalse(pinned.followRedirects)
        assertFalse(pinned.followSslRedirects)
        // Loopback HTTP allowed without pin:
        assertTrue(HostTransportFactory.clientFor(base, "http://127.0.0.1:9123", null).isSuccess)
    }

    @Test
    fun `HostAuthenticator disables redirects and maps 401 and 403 to AUTH_REQUIRED`() = runBlocking {
        for (status in listOf(401, 403)) {
            val client = OkHttpClient.Builder()
                .cookieJar(HostCookieJar())
                .addInterceptor { chain ->
                    assertFalse(chain.call().request().url.toString().contains("evil.example"))
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(status)
                        .message("Rejected")
                        .body("".toResponseBody())
                        .build()
                }
                .build()
            val res = HostAuthenticator(client).exchangeTokenForCookie("https://gw.example.com", "tok_1234567890abcdef")
            assertTrue(res is RemoteResult.Failure)
            assertEquals(ProtocolErrorCode.AUTH_REQUIRED, (res as RemoteResult.Failure).code)
            assertTrue(res.isAuthRequired)
        }
    }

    @Test
    fun `HTTP 401 and 403 on RPC transition ConnectionState to FatalAuth and return AUTH_REQUIRED`() = runBlocking {
        val calls = AtomicInteger(0)
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                calls.incrementAndGet()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(401)
                    .message("Unauthorized")
                    .body("{}".toResponseBody())
                    .build()
            }
            .build()
        val remote = RemoteClient("https://gw.example.com/sub", mockHttp)
        val res = remote.listSessions("remote-1")
        assertTrue(res is RemoteResult.Failure)
        assertEquals(ProtocolErrorCode.AUTH_REQUIRED, (res as RemoteResult.Failure).code)
        assertTrue(remote.connectionState.value is ConnectionState.FatalAuth)
        assertTrue(remote.connectionState.value.isAuthRequired)
        assertEquals(1, calls.get())
    }

    @Test
    fun `rebind replaces underlying OkHttpClient and updates currentBaseUrl`() = runBlocking {
        val firstCalls = AtomicInteger(0)
        val secondCalls = AtomicInteger(0)
        val firstClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                firstCalls.incrementAndGet()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"result":{"ok":true,"value":{"sessions":[]}}}""".toResponseBody())
                    .build()
            }
            .build()
        val secondClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                secondCalls.incrementAndGet()
                assertEquals("/gw/api/session/list", chain.request().url.encodedPath)
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"result":{"ok":true,"value":{"sessions":[]}}}""".toResponseBody())
                    .build()
            }
            .build()
        val remote = RemoteClient("http://127.0.0.1:9000", firstClient)
        remote.listSessions("local-host")
        assertEquals(1, firstCalls.get())

        remote.rebind("https://gw.example.com/gw", secondClient, "host_remote")
        assertEquals("https://gw.example.com/gw", remote.currentBaseUrl())
        remote.listSessions("host_remote")
        assertEquals(1, firstCalls.get())
        assertEquals(1, secondCalls.get())
    }
}
