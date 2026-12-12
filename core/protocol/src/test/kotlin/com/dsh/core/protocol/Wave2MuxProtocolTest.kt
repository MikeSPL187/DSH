package com.dsh.core.protocol

import com.dsh.core.model.BoundedLruCache
import com.dsh.core.model.SessionKey
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class Wave2MuxProtocolTest {

    @Test
    fun `multiple logical streams share one physical remote mux WebSocket and updateBaseUrl resets cleanly`() = runBlocking {
        val server1 = MockWebServer()
        val server2 = MockWebServer()
        val openedEndpoints1 = CopyOnWriteArrayList<String>()
        val openedEndpoints2 = CopyOnWriteArrayList<String>()
        val threeOpened = CountDownLatch(3)
        val server2Opened = CountDownLatch(1)

        server1.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val root = Json.parseHostJson(text) as? JsonObject ?: return
                if (root.optString("type") == "open") {
                    root.optString("endpoint")?.let { openedEndpoints1.add(it) }
                    threeOpened.countDown()
                }
            }
        }))
        server2.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val root = Json.parseHostJson(text) as? JsonObject ?: return
                if (root.optString("type") == "open") {
                    root.optString("endpoint")?.let { openedEndpoints2.add(it) }
                    server2Opened.countDown()
                }
            }
        }))
        server1.start()
        server2.start()

        val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()
        val client = RemoteClient(server1.url("/").toString().trimEnd('/'), http)
        val jobs = listOf(
            launch(Dispatchers.IO) { runSuspendCatching { client.workspaceFollow("local-host").collect {} } },
            launch(Dispatchers.IO) { runSuspendCatching { client.sessionControl("local-host").collect {} } },
        )
        try {
            client.followSession("local-host", "s-mux")
            assertTrue("expected 3 streams on mux", threeOpened.await(5, TimeUnit.SECONDS))
            assertEquals("all 3 streams must share 1 physical WS", 1, server1.requestCount)
            assertTrue(client.connectionState.value is ConnectionState.Ready)
            assertTrue(openedEndpoints1.containsAll(listOf("workspace/follow", "session/control", "session/follow")))

            // updateBaseUrl closes the old mux socket and reopens desired session/follow on the new host.
            client.updateBaseUrl(server2.url("/").toString().trimEnd('/'))
            assertTrue("expected session/follow to reopen on server2", server2Opened.await(5, TimeUnit.SECONDS))
            assertEquals(1, server2.requestCount)
            assertTrue(openedEndpoints2.contains("session/follow"))
        } finally {
            jobs.forEach { it.cancelAndJoin() }
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
            runCatching { server1.shutdown() }
            runCatching { server2.shutdown() }
        }
    }

    @Test
    fun `mux transitions to FatalAuth on 401 when credentials cannot be renewed`() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(401))
        server.start()
        val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()
        val client = RemoteClient(server.url("/").toString().trimEnd('/'), http)
        try {
            client.followSession("local-host", "s-auth")
            val deadline = System.currentTimeMillis() + 5_000
            while (client.connectionState.value !is ConnectionState.FatalAuth && System.currentTimeMillis() < deadline) {
                delay(50)
            }
            assertTrue(
                "expected FatalAuth, got ${client.connectionState.value}",
                client.connectionState.value is ConnectionState.FatalAuth,
            )
            delay(300)
            assertEquals("must not loop infinitely after FatalAuth", 1, server.requestCount)
        } finally {
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
            runCatching { server.shutdown() }
        }
    }

    @Test
    fun `parallel 401 RPCs coalesce into a single renewAuthentication call under authMutex`() = runBlocking {
        val server = MockWebServer()
        val authCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (path.startsWith("/?token=")) {
                    val count = authCalls.incrementAndGet()
                    return MockResponse()
                        .addHeader("Set-Cookie", "dsh=cookie-$count; Path=/; Max-Age=60")
                        .setBody("OK")
                }
                val cookie = request.getHeader("Cookie").orEmpty()
                if (!cookie.contains("dsh=cookie-2")) {
                    return MockResponse().setResponseCode(401)
                }
                return MockResponse().setBody("""{"result":{"ok":true,"value":{"items":[]}}}""")
            }
        }
        server.start()
        val http = OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .cookieJar(HostCookieJar())
            .build()
        val baseUrl = server.url("/").toString().trimEnd('/')
        val client = RemoteClient(baseUrl, http)
        try {
            assertTrue(client.authenticate(baseUrl, "tok-1") is RemoteResult.Success)
            assertEquals(1, authCalls.get())

            val results = (1..5).map {
                async(Dispatchers.IO) { client.listSessions("local") }
            }.awaitAll()
            assertTrue("all 5 parallel RPCs should succeed after renewal", results.all { it is RemoteResult.Success })
            assertEquals("5 concurrent 401s must renew token exactly once", 2, authCalls.get())
        } finally {
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
            runCatching { server.shutdown() }
        }
    }

    @Test
    fun `cancellable Call await cancels OkHttp Call, optString handles JsonNull, runSuspendCatching rethrows CancellationException`() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setHeadersDelay(5, TimeUnit.SECONDS).setBody("late"))
        server.start()
        val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()
        try {
            val call = http.newCall(Request.Builder().url(server.url("/slow")).build())
            val job = launch(Dispatchers.IO) {
                call.await().close()
            }
            delay(150)
            job.cancelAndJoin()
            assertTrue("OkHttp call must be cancelled when coroutine cancels", call.isCanceled())
        } finally {
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
            runCatching { server.shutdown() }
        }

        val obj = Json.parseHostJson("""{"a":null,"b":"hi \"there\"\nline2","c":42,"d":true,"e":"true"}""") as JsonObject
        assertNull(obj.optString("a"))
        assertEquals("hi \"there\"\nline2", obj.optString("b"))
        assertEquals(42, obj.optInt("c"))
        assertEquals(42L, obj.optLong("c"))
        assertEquals(true, obj.optBoolean("d"))
        assertTrue(obj.isStrictTrue("d"))
        assertFalse(obj.isStrictTrue("e"))

        try {
            runSuspendCatching { throw CancellationException("cancel me") }
            fail("runSuspendCatching must rethrow CancellationException")
        } catch (_: CancellationException) {
            // expected
        }
    }

    @Test
    fun `result ok false is rejected by PluginsClient, SettingsClient, JobsClient and TerminalClient`() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(200).setBody("""{"result":{"ok":false,"error":{"code":"denied","message":"nope"}}}""")
        }
        server.start()
        val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()
        val client = RemoteClient(server.url("/").toString().trimEnd('/'), http)
        try {
            assertTrue(client.uninstallPlugin("h", "pkg") is RemoteResult.Failure)
            assertTrue(client.setBundleEnabled("h", "pkg", true) is RemoteResult.Failure)
            assertTrue(client.setPluginEnabled("h", "e1", true) is RemoteResult.Failure)
            assertTrue(client.getModelCatalog("h") is RemoteResult.Failure)
            assertTrue(client.killJob("h", "s1", "j1") is RemoteResult.Failure)
            assertTrue(client.openTerminal("h", "s1", 80, 24) is RemoteResult.Failure)
            assertEquals(RemoteResult.Success(false), client.closeTerminal("h", "s1", "main"))
            assertTrue(client.createSession("h", "t", null) is RemoteResult.Failure)
            assertTrue(client.searchSessions("h", "q") is RemoteResult.Failure)
        } finally {
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
            runCatching { server.shutdown() }
        }
    }

    @Test
    fun `snapshot emits single HistoryBatch and BoundedLruCache evicts safely`() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val open = Json.parseHostJson(text) as? JsonObject ?: return
                val sid = open.optString("streamId") ?: return
                webSocket.send(
                    """{"type":"item","streamId":"$sid","value":{"type":"snapshot","records":[
                        {"type":"event","event":{"type":"user/message","seq":1,"time":100,"data":{"content":[{"type":"text","text":"q1"}]}}},
                        {"type":"event","event":{"type":"assistant/message","seq":2,"time":101,"data":{"message":{"id":"a1","content":[{"type":"text","text":"ans1"}]}}}}
                    ]}}""",
                )
            }
        }))
        server.start()
        val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()
        val client = RemoteClient(server.url("/").toString().trimEnd('/'), http)
        try {
            val events = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(5_000) {
                    client.subscribeEvents("local-host").takeWhile { it !is RemoteEvent.SessionSnapshot }.toList()
                }
            }
            client.followSession("local-host", "s-batch")
            val collected = events.await()
            val batches = collected.filterIsInstance<RemoteEvent.HistoryBatch>()
            assertEquals("snapshot must emit one HistoryBatch", 1, batches.size)
            assertEquals(2, batches.single().messages.size)
            assertEquals(0, collected.filterIsInstance<RemoteEvent.MessageDone>().size)
        } finally {
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
            runCatching { server.shutdown() }
        }

        val lru = BoundedLruCache<Pair<SessionKey, String>, ToolCallMeta>(maxSize = 2)
        val k1 = SessionKey("h1", "s1") to "c1"
        val k2 = SessionKey("h2", "s1") to "c1"
        val k3 = SessionKey("h1", "s2") to "c1"
        lru.put(k1, ToolCallMeta("bash", "a"))
        lru.put(k2, ToolCallMeta("read", "b"))
        assertEquals("bash", lru.get(k1)?.name) // promotes k1
        lru.put(k3, ToolCallMeta("write", "c")) // evicts k2
        assertNull(lru.get(k2))
        assertEquals("bash", lru.get(k1)?.name)
        assertEquals("write", lru.get(k3)?.name)
    }

    @Test
    fun `waterfall answer cancels pending timeout coroutine and terminal open fails on HTTP 500 or WS drop`() = runBlocking {
        val server = MockWebServer()
        val failWsUpgrade = java.util.concurrent.atomic.AtomicBoolean(false)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/api/remote.mux") {
                    if (failWsUpgrade.get()) {
                        return MockResponse().setResponseCode(500).setBody("ws rejected")
                    }
                    return MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                        override fun onMessage(webSocket: WebSocket, text: String) {
                            val frame = Json.parseHostJson(text) as? JsonObject ?: return
                            val sid = frame.optString("streamId") ?: return
                            if (frame.optString("endpoint") == "\$events") {
                                webSocket.send("""{"type":"item","streamId":"$sid","value":{"type":"ready","clientId":"cid-1"}}""")
                                webSocket.send(
                                    """{"type":"item","streamId":"$sid","value":{"type":"waterfall","eventId":"wf-1","event":"approval/request","agentId":"a1","request":{"tool":"bash"}}}""",
                                )
                            }
                        }
                    })
                }
                val body = request.body.readUtf8()
                return when {
                    body.contains("\"terminal/create\"") && body.contains("s-http500") ->
                        MockResponse().setResponseCode(500).setBody("internal error")
                    body.contains("\"terminal/create\"") ->
                        MockResponse().setResponseCode(200).setBody("""{"result":{"ok":true,"value":{"terminalId":"term-1"}}}""")
                    body.contains("\"\$events/result\"") ->
                        MockResponse().setResponseCode(200).setBody("""{"result":{"ok":true}}""")
                    else ->
                        MockResponse().setResponseCode(200).setBody("""{"result":{"ok":true}}""")
                }
            }
        }
        server.start()
        val baseUrl = server.url("/").toString().trimEnd('/')
        val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()
        val conn = HostConnection(baseUrl, http, Json { ignoreUnknownKeys = true })
        val eventsClient = HostEventsClient(conn)
        val terminalConn = HostConnection(baseUrl, http, Json { ignoreUnknownKeys = true })
        val terminalClient = TerminalClient(terminalConn)
        var eventsJob: kotlinx.coroutines.Job? = null
        try {
            // 1. Waterfall timeout регистрируется до tryEmit и отменяется при ответе.
            val wfDeferred = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(5_000) { eventsClient.forwardedWaterfalls("local-host").first() }
            }
            eventsJob = launch(Dispatchers.IO) {
                eventsClient.forwardedHostEvents("local-host").collect {}
            }
            val wf = wfDeferred.await()
            assertEquals("wf-1", wf.eventId)
            assertEquals(1, eventsClient.activeTimeoutCount())
            eventsClient.answerWaterfall("local-host", "wf-1", "{}")
            assertEquals(0, eventsClient.activeTimeoutCount())

            // 2. TerminalClient.openTerminal возвращает Failure при HTTP 500 от terminal/create.
            val http500 = terminalClient.openTerminal("local", "s-http500", 80, 24)
            assertTrue("HTTP 500 must return Failure, got $http500", http500 is RemoteResult.Failure)

            // 3. TerminalClient.openTerminal возвращает Failure при отказе WS upgrade для terminal/attach.
            failWsUpgrade.set(true)
            val wsErr = terminalClient.openTerminal("local", "s-wserr", 80, 24)
            assertTrue("WS error during attach must return Failure, got $wsErr", wsErr is RemoteResult.Failure)
        } finally {
            eventsJob?.cancelAndJoin()
            conn.updateBaseUrl("")
            terminalConn.updateBaseUrl("")
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
            runCatching { server.shutdown() }
        }
    }
}
