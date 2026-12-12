package com.dsh.core.protocol

import com.dsh.core.model.RunStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class Wave56ProtocolAndOomTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `RemoteStreamMux reset passes IOException instead of CancellationException and ignores frames without streamId`() = runBlocking {
        val server = MockWebServer()
        val openedLatch = CountDownLatch(1)
        val receivedItems = CopyOnWriteArrayList<String>()
        val closedError = AtomicReference<Throwable?>(null)
        val closedLatch = CountDownLatch(1)

        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val root = Json.parseHostJson(text) as? JsonObject ?: return
                val sid = root.optString("streamId") ?: return
                if (root.optString("type") == "open") {
                    // Frame WITHOUT streamId must be dropped even when streams.size == 1.
                    webSocket.send("""{"type":"item","value":{"text":"spoof-no-sid"}}""")
                    // Valid frame WITH streamId must be delivered.
                    webSocket.send("""{"type":"item","streamId":"$sid","value":{"text":"legit"}}""")
                    openedLatch.countDown()
                }
            }
        }))
        server.start()
        val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()
        val conn = HostConnection(server.url("/").toString().trimEnd('/'), http)
        try {
            val itemLatch = CountDownLatch(1)
            conn.mux.openStream(
                hostId = "local-host",
                endpoint = "workspace/follow",
                payload = buildJsonObject {},
                callbacks = MuxStreamCallbacks(
                    onItem = { el ->
                        el?.toString()?.let {
                            receivedItems.add(it)
                            itemLatch.countDown()
                        }
                    },
                    onTransportClosed = { err ->
                        closedError.set(err)
                        closedLatch.countDown()
                    },
                ),
            )
            assertTrue(openedLatch.await(5, TimeUnit.SECONDS))
            assertTrue(itemLatch.await(5, TimeUnit.SECONDS))
            assertEquals(1, receivedItems.size)
            assertTrue(receivedItems.single().contains("legit"))

            conn.mux.reset("switching host")
            assertTrue(closedLatch.await(5, TimeUnit.SECONDS))
            val err = closedError.get()
            assertTrue("reset() must emit IOException, got $err", err is IOException)
            assertFalse("reset() must NOT emit CancellationException", err is CancellationException)
            assertTrue(err!!.message.orEmpty().contains("Mux reset: switching host"))
        } finally {
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
            runCatching { server.shutdown() }
        }
    }

    @Test
    fun `stale authenticate cannot overwrite credentials or authEpoch after rebind`() = runBlocking {
        val authStarted = CountDownLatch(1)
        val allowAuthFinish = CountDownLatch(1)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                authStarted.countDown()
                allowAuthFinish.await(5, TimeUnit.SECONDS)
                return MockResponse()
                    .setResponseCode(200)
                    .addHeader("Set-Cookie", "dsh=old-cookie; Path=/; Max-Age=60")
                    .setBody("OK")
            }
        }
        server.start()
        val oldBaseUrl = server.url("/").toString().trimEnd('/')
        val oldClient = OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .cookieJar(HostCookieJar())
            .build()
        val newClient = OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .cookieJar(HostCookieJar())
            .build()
        val conn = HostConnection(oldBaseUrl, oldClient)
        try {
            assertEquals("local-host", conn.currentActiveHostId())

            val authDeferred = async(Dispatchers.IO) {
                conn.authenticate(oldBaseUrl, "old-token")
            }
            assertTrue(authStarted.await(5, TimeUnit.SECONDS))
            val epochBeforeRebind = conn.currentAuthEpoch()

            conn.rebind("https://new.example.com", newClient, "host_new")
            assertEquals("host_new", conn.currentActiveHostId())
            allowAuthFinish.countDown()

            val staleResult = authDeferred.await()
            assertTrue("Stale authenticate must fail with dsh/auth/stale, got $staleResult", staleResult is RemoteResult.Failure)
            assertEquals("dsh/auth/stale", (staleResult as RemoteResult.Failure).code)
            assertEquals("Stale authenticate must not bump authEpoch", epochBeforeRebind, conn.currentAuthEpoch())
        } finally {
            oldClient.dispatcher.executorService.shutdownNow()
            oldClient.connectionPool.evictAll()
            newClient.dispatcher.executorService.shutdownNow()
            newClient.connectionPool.evictAll()
            runCatching { server.shutdown() }
        }
    }

    @Test
    fun `rpcRaw rejects responses exceeding 8 MiB to prevent OOM`() = runBlocking {
        val oversized = ByteArray(HostConnection.MAX_RPC_RESPONSE_BYTES.toInt() + 1) { 'x'.code.toByte() }
        val unknownLengthBody = object : okhttp3.ResponseBody() {
            override fun contentType() = null
            override fun contentLength(): Long = -1L
            override fun source(): okio.BufferedSource = okio.Buffer().write(oversized)
        }
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(unknownLengthBody)
                    .build()
            }
            .build()
        val conn = HostConnection("http://127.0.0.1:9999", http)
        val res = conn.rpcRaw("local-host", "session/list", "{}")
        assertTrue(res is RemoteResult.Failure)
        assertEquals("dsh/rpc-too-large", (res as RemoteResult.Failure).code)
    }

    @Test
    fun `rebind to new host does not reopen old host session follows or forwarded event streams`() = runBlocking {
        val serverA = MockWebServer()
        val serverB = MockWebServer()
        val serverAOpened = CountDownLatch(2)
        val serverBRequests = CopyOnWriteArrayList<String>()

        serverA.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val root = Json.parseHostJson(text) as? JsonObject ?: return
                if (root.optString("type") == "open") {
                    serverAOpened.countDown()
                }
            }
        }))
        serverB.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                serverBRequests.add(text)
            }
        }))
        serverA.start()
        serverB.start()

        val httpA = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()
        val httpB = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()
        val client = RemoteClient(serverA.url("/").toString().trimEnd('/'), httpA)
        val eventsJob = launch(Dispatchers.IO) {
            client.forwardedHostEvents("local-host").collect {}
        }
        try {
            client.followSession("local-host", "session-a")
            assertTrue("Expected both follow and \$events on serverA", serverAOpened.await(5, TimeUnit.SECONDS))

            client.rebind(serverB.url("/").toString().trimEnd('/'), httpB, "remote-b")
            delay(350)
            assertEquals("Switching host must not reopen old host streams on serverB", 0, serverB.requestCount)
            assertTrue(serverBRequests.isEmpty())
        } finally {
            eventsJob.cancelAndJoin()
            client.updateBaseUrl("")
            httpA.dispatcher.executorService.shutdownNow()
            httpA.connectionPool.evictAll()
            httpB.dispatcher.executorService.shutdownNow()
            httpB.connectionPool.evictAll()
            runCatching { serverA.shutdown() }
            runCatching { serverB.shutdown() }
        }
    }

    @Test
    fun `SessionsClient delivers TurnCompleted even after burst overflow of MessageDelta`() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val open = Json.parseHostJson(text) as? JsonObject ?: return
                val sid = open.optString("streamId") ?: return
                if (open.optString("type") == "open") {
                    // Burst > 512 deltas to saturate eventBus buffer before turn/end.
                    repeat(650) { i ->
                        webSocket.send(
                            """{"type":"item","streamId":"$sid","value":{"type":"assistant-stream","frame":{"type":"chunk","chunk":{"type":"text-delta","text":"d$i"}}}}""",
                        )
                    }
                    webSocket.send(
                        """{"type":"item","streamId":"$sid","value":{"type":"event","event":{"type":"turn/end","seq":700,"time":2000,"data":{"reason":{"kind":"completed"}}}}}""",
                    )
                }
            }
        }))
        server.start()
        val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()
        val client = RemoteClient(server.url("/").toString().trimEnd('/'), http)
        try {
            val completed = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(5_000) {
                    client.subscribeEvents("local-host").first { it is RemoteEvent.TurnCompleted } as RemoteEvent.TurnCompleted
                }
            }
            client.followSession("local-host", "s-burst")
            val turn = completed.await()
            assertEquals("s-burst", turn.sessionId)
            assertEquals(RunStatus.SUCCEEDED, turn.state.status)
            assertEquals(700L, turn.state.seq)
        } finally {
            client.updateBaseUrl("")
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
            runCatching { server.shutdown() }
        }
    }

    @Test
    fun `PluginsClient sets isExperimental accurately for official optional vs experimental bundles`() = runBlocking {
        val body = """
            {"result":{"ok":true,"value":[
                {"name":"@deepseek-ai/dsh-voice-stable","official":true,"optional":true,"enabled":true},
                {"name":"@deepseek-ai/dsh-experimental-terminal-bundle","official":true,"optional":true,"enabled":false},
                {"name":"@community/beta-tools","official":false,"optional":true,"meta":{"beta":true},"enabled":true}
            ]}}
        """.trimIndent()
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody())
                    .build()
            }
            .build()
        val client = RemoteClient("http://127.0.0.1:9000", http)
        val snapshot = (client.getPluginManagerSnapshot("local-host") as RemoteResult.Success).data

        val stable = snapshot.installedBundles.firstOrNull { it.packageName == "@deepseek-ai/dsh-voice-stable" }
        assertNotNull("Official optional stable bundle must appear in installedBundles", stable)
        assertFalse("Official optional non-experimental bundle must not be marked experimental", stable!!.isExperimental)

        val expOfficial = snapshot.experimentalBundles.firstOrNull { it.packageName == "@deepseek-ai/dsh-experimental-terminal-bundle" }
        assertNotNull(expOfficial)
        assertTrue(expOfficial!!.isExperimental)

        val betaCommunity = snapshot.experimentalBundles.firstOrNull { it.packageName == "@community/beta-tools" }
        assertNotNull(betaCommunity)
        assertTrue(betaCommunity!!.isExperimental)
    }

    @Test
    fun `ChangesClient downloadSessionExportToFile streams zip directly to file`() = runBlocking {
        val payload = ByteArray(128 * 1024) { (it % 251).toByte() }
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(200).setBody(okio.Buffer().write(payload))
        }
        server.start()
        val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()
        val client = RemoteClient(server.url("/").toString().trimEnd('/'), http)
        try {
            val target = File(tmp.root, "exports/session.zip")
            val res = client.downloadSessionExportToFile("local-host", "s-1", target)
            assertTrue(res is RemoteResult.Success)
            assertEquals(payload.size.toLong(), (res as RemoteResult.Success).data)
            assertTrue(target.isFile)
            assertTrue(payload.contentEquals(target.readBytes()))
        } finally {
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
            runCatching { server.shutdown() }
        }
    }
}
