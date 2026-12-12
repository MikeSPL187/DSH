package com.dsh.core.protocol

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class SnapshotRecoveryTest {
    private fun replay(records: String, active: String = "null"): List<RemoteEvent> = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val open = Json.parseHostJson(text) as? JsonObject ?: return
                val sid = open.optString("streamId") ?: return
                webSocket.send("""{"type":"item","streamId":"$sid","value":{"type":"snapshot","records":$records,"assistantStream":{"activeAttempt":$active}}}""")
            }
        }))
        server.start()
        try {
            val client = RemoteClient(server.url("/").toString().trimEnd('/'), OkHttpClient())
            val events = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(5_000) { client.subscribeEvents("local-host").takeWhile { it !is RemoteEvent.SessionSnapshot }.toList() }
            }
            client.followSession("local-host", "s1")
            events.await()
        } finally { server.shutdown() }
    }

    @Test fun historySettlesBeforeCurrentStreamAndBaselineReplacesPartial() {
        val events = replay("""[{"type":"event","event":{"type":"turn/end","seq":2,"time":100,"data":{"reason":{"kind":"completed"}}}}]""",
            """{"stream":[{"chunk":{"type":"text-delta","text":"current"}}]}""")
        val baseline = events.filterIsInstance<RemoteEvent.MessageDelta>().single()
        assertTrue(baseline.baseline)
        assertEquals("current", baseline.delta)
        assertTrue(events.indexOf(baseline) > events.indexOfFirst { it is RemoteEvent.SessionRunning && !it.running })
    }

    @Test fun transportFailureHasAnActionableRunState() {
        val events = replay("""[{"type":"event","event":{"type":"turn/end","seq":2,"time":100,"data":{"reason":{"kind":"error","error":{"code":"TRANSPORT","message":"DeepSeek Messages transport failed"}}}}}]""")
        val failure = events.filterIsInstance<RemoteEvent.TurnCompleted>().single().state
        assertEquals(com.dsh.core.model.RunStatus.FAILED, failure.status)
        assertFalse(failure.message.orEmpty().contains("TRANSPORT"))
        assertFalse(failure.message.orEmpty().contains("transport failed"))
        assertFalse(failure.message.isNullOrBlank())
    }

    @Test fun structuredSandboxErrorAndConsentDenialHaveDistinctFailures() {
        for ((detail, code) in listOf("no read-only sandbox backend" to "sandbox/read-only-unavailable", "[android-consent-required] Not approved" to "approval/required")) {
            val events = replay("""[{"type":"event","event":{"type":"tool/result","seq":3,"time":100,"data":{"callId":"c1","error":{"message":"$detail"}}}}]""")
            assertEquals(code, events.filterIsInstance<RemoteEvent.TurnCompleted>().single().state.errorCode)
        }
    }
}
