package com.dsh.core.bridge

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class Wave4BridgeClientTest {

    @Test
    fun `urlFor preserves remote gateway path prefix and blocks traversal or query injection`() {
        val client = BridgeClient("https://gw.example.com/prefix/dsh")
        val url = client.urlFor(BridgeProtocol.MANIFEST_PATH)
        assertEquals("https://gw.example.com/prefix/dsh/dsh-mobile/bridge/v1/manifest", url?.toString())

        assertNull(client.urlFor("/dsh-mobile/../admin"))
        assertNull(client.urlFor("/dsh-mobile/bridge/v1/manifest?token=leak"))
        assertNull(client.urlFor("/dsh-mobile/bridge/v1/manifest#frag"))
        assertNull(client.urlFor("/dsh-mobile\\escape"))
    }

    @Test
    fun `http 401 and 403 map to AUTH_REQUIRED without retry`() = runBlocking {
        for (status in listOf(401, 403)) {
            val attempts = AtomicInteger(0)
            val http = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    attempts.incrementAndGet()
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(status)
                        .message("Unauthorized")
                        .body("Unauthorized".toResponseBody())
                        .build()
                }
                .build()
            val bridge = BridgeClient("https://gw.example.com/sub", client = http)
            val res = bridge.manifest(forceRefresh = true)
            assertTrue("Expected Failure for HTTP $status", res is BridgeResult.Failure)
            assertEquals(BridgeErrorCode.AUTH_REQUIRED, (res as BridgeResult.Failure).code)
            assertEquals("AUTH_REQUIRED must never trigger transport retry", 1, attempts.get())
        }
    }

    @Test
    fun `oversized bridge response exceeding 4 MiB fails closed without retry`() = runBlocking {
        val attempts = AtomicInteger(0)
        val oversizedBytes = ByteArray(BridgeClient.MAX_BRIDGE_RESPONSE_BYTES.toInt() + 1) { 'a'.code.toByte() }
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                attempts.incrementAndGet()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(oversizedBytes.toResponseBody())
                    .build()
            }
            .build()
        val bridge = BridgeClient("https://gw.example.com/sub", client = http)
        val res = bridge.manifest(forceRefresh = true)
        assertTrue("Expected Failure for >4 MiB response", res is BridgeResult.Failure)
        assertEquals(BridgeErrorCode.TRANSPORT_DECODE_FAILED, (res as BridgeResult.Failure).code)
        assertEquals("Oversized response must not trigger transport retry", 1, attempts.get())
    }
}
