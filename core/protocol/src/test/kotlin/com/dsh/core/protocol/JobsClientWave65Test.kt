package com.dsh.core.protocol

import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Proxy

/** Регрессионные JVM-тесты `JobsClient.jobFollow` (C-29, DSH-133, DSH-134). */
class JobsClientWave65Test {

    @Test
    fun `jobFollow delivers final status frame before onEnd even when 1024 buffer overflows (DSH-134)`() = runBlocking {
        val server = MockWebServer()
        val allSent = CompletableDeferred<Unit>()
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val root = Json.parseHostJson(text) as? JsonObject ?: return
                if (root.optString("type") == "open" && root.optString("endpoint") == "job/follow") {
                    val sid = root.optString("streamId") ?: return
                    // Переполняем буфер callbackFlow (64) + buffer(1024) = 1088 кадров до отправки status и end.
                    repeat(1_400) { idx ->
                        webSocket.send("""{"type":"item","streamId":"$sid","value":{"type":"output","chunk":"line-$idx"}}""")
                    }
                    webSocket.send("""{"type":"item","streamId":"$sid","value":{"type":"status","status":"succeeded","exitCode":0}}""")
                    webSocket.send("""{"type":"end","streamId":"$sid"}""")
                    allSent.complete(Unit)
                }
            }
        }))
        server.start()

        val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()
        val client = RemoteClient(server.url("/").toString().trimEnd('/'), http)
        try {
            val received = mutableListOf<String>()
            var pausedOnce = false
            withTimeout(10_000) {
                client.jobFollow("local-host", "s1", "job-1").collect { frame ->
                    if (!pausedOnce) {
                        pausedOnce = true
                        allSent.await()
                        // Даём потоку чтения OkHttp доставить переполняющие кадры + status + end до разбора очереди.
                        delay(200)
                    }
                    received += frame
                }
            }
            assertTrue("Expected at least one frame before status", received.isNotEmpty())
            assertTrue(
                "Final status frame must be delivered before onEnd closes channel; last=${received.lastOrNull()}",
                received.last().contains("\"type\":\"status\"") && received.last().contains("\"status\":\"succeeded\""),
            )
        } finally {
            client.close()
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
            runCatching { server.shutdown() }
        }
    }

    @Test
    fun `jobFollow closes flow with IllegalStateException on mux error frame (DSH-133)`() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val root = Json.parseHostJson(text) as? JsonObject ?: return
                if (root.optString("type") == "open" && root.optString("endpoint") == "job/follow") {
                    val sid = root.optString("streamId") ?: return
                    webSocket.send("""{"type":"error","streamId":"$sid","error":{"code":"job/not_found","message":"unknown job"}}""")
                }
            }
        }))
        server.start()

        val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()
        val client = RemoteClient(server.url("/").toString().trimEnd('/'), http)
        try {
            val result = runSuspendCatching {
                withTimeout(5_000) {
                    client.jobFollow("local-host", "s1", "job-missing").collect {}
                }
            }
            val err = result.exceptionOrNull()
            assertTrue("Expected IllegalStateException, got $err", err is IllegalStateException)
            assertTrue("Expected error code in message, got ${err?.message}", err?.message.orEmpty().contains("job/not_found"))
            assertTrue("Expected error details in message, got ${err?.message}", err?.message.orEmpty().contains("unknown job"))
        } finally {
            client.close()
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
            runCatching { server.shutdown() }
        }
    }
}
