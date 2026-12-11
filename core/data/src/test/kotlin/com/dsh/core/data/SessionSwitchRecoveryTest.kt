package com.dsh.core.data

import com.dsh.core.model.ChatMessage
import com.dsh.core.model.MessageBlock
import com.dsh.core.model.MessageBlocksCodec
import com.dsh.core.model.MessageRole
import com.dsh.core.protocol.ChangesSummaryInfo
import com.dsh.core.protocol.PresentedFileInfo
import com.dsh.core.protocol.RemoteEvent
import com.dsh.core.protocol.RemoteResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class SessionSwitchRecoveryTest {
    @Test
    fun `switching A to B and back to A instantly restores streams and all six projections`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val eventsIn = Channel<RemoteEvent>(Channel.UNLIMITED)
        val eventsDone = Channel<RemoteEvent>(Channel.UNLIMITED)
        val controlIn = Channel<String>(Channel.UNLIMITED)
        val controlDone = Channel<String>(Channel.UNLIMITED)

        val summaryA = ChangesSummaryInfo(
            turn = 1,
            seq = 42L,
            files = emptyList(),
            total = 1,
            added = 3,
            deleted = 1,
        )
        val repo = RepositoryFakes { method, _ ->
            when (method) {
                "subscribeEvents" -> flow<RemoteEvent> {
                    for (e in eventsIn) {
                        emit(e)
                        eventsDone.send(e)
                    }
                }
                "sessionControl" -> flow<String> {
                    for (frame in controlIn) {
                        emit(frame)
                        controlDone.send(frame)
                    }
                }
                "fetchChangesSummary" -> RemoteResult.Success(summaryA)
                else -> emptyFlow<Nothing>()
            }
        }.repository(scope)

        suspend fun sendEvent(e: RemoteEvent) {
            eventsIn.send(e)
            withTimeout(5000) { assertEquals(e, eventsDone.receive()) }
        }

        suspend fun sendControl(frame: String) {
            controlIn.send(frame)
            withTimeout(5000) { assertEquals(frame, controlDone.receive()) }
        }

        try {
            repo.subscribeRemoteEvents("host")
            repo.markSessionViewed("host", "A")

            sendControl(
                """{"type":"baseline","value":{"projections":{"A":{"values":{
                    "todos":[{"content":"Ship Wave 2","status":"in_progress"}],
                    "goal":{"goal":{"objective":"Harden protocol","phase":"active","id":"g1","revision":1},"roundsStarted":1,"maxGoalRounds":5},
                    "subagentCatalog":[{"id":"sub1","label":"Architect","mode":"one-shot"}],
                    "inbox":{"next-turn":[{"id":"q1","content":[{"type":"text","text":"Next prompt"}]}]}
                }}}}}""",
            )
            sendEvent(RemoteEvent.MessageDelta("A", "hello "))
            sendEvent(RemoteEvent.ReasoningDelta("A", "thinking A "))
            sendEvent(RemoteEvent.DeliverablesPresented("A", listOf(PresentedFileInfo("report.md", "Report"))))
            sendEvent(RemoteEvent.ChangesAnnounced("A", seq = 42L, turn = 1))
            withTimeout(5000) { repo.changesFlow.first { it != null } }

            // Переключаемся на сессию B, пока в фоне в A доходят новые дельты.
            repo.markSessionViewed("host", "B")
            assertEquals("", repo.streamingTextFlow.value)
            assertTrue(repo.todosFlow.value.isEmpty())
            assertEquals(null, repo.goalFlow.value)
            assertTrue(repo.subagentsFlow.value.isEmpty())
            assertTrue(repo.queuedMessagesFlow.value.isEmpty())
            assertTrue(repo.deliverablesFlow.value.isEmpty())
            assertEquals(null, repo.changesFlow.value)

            sendEvent(RemoteEvent.MessageDelta("B", "stream B"))
            sendEvent(RemoteEvent.MessageDelta("A", "world"))
            sendEvent(RemoteEvent.ReasoningDelta("A", "more"))

            // Возвращаемся на A: стримы и все 6 проекций восстанавливаются мгновенно.
            repo.markSessionViewed("host", "A")
            assertEquals("hello world", repo.streamingTextFlow.value)
            assertEquals("thinking A more", repo.streamingReasoningFlow.value)
            assertEquals(1, repo.todosFlow.value.size)
            assertEquals("Harden protocol", repo.goalFlow.value?.objective)
            assertEquals(1, repo.subagentsFlow.value.size)
            assertEquals(1, repo.queuedMessagesFlow.value.size)
            assertEquals(listOf("report.md"), repo.deliverablesFlow.value.map { it.path })
            assertNotNull(repo.changesFlow.value)
        } finally {
            scope.cancel()
            eventsIn.close(); eventsDone.close()
            controlIn.close(); controlDone.close()
        }
    }

    @Test
    fun `historyBatch does not touchSession and sessionPreviews strips thinking blocks`() = runBlocking {
        var touchCalls = 0
        val inserted = mutableListOf<MessageEntity>()
        val rawAssistant = MessageBlocksCodec.encode(
            listOf(
                MessageBlock.Thinking("HIDDEN_REASONING"),
                MessageBlock.Text("Visible summary line"),
            ),
        )
        val dao = Proxy.newProxyInstance(DshDao::class.java.classLoader, arrayOf(DshDao::class.java)) { _, m, args ->
            when (m.name) {
                "touchSession" -> {
                    touchCalls++
                    Unit
                }
                "insertMessages", "insertHistoryBatch" -> {
                    @Suppress("UNCHECKED_CAST")
                    inserted += args?.firstOrNull() as? List<MessageEntity> ?: emptyList()
                    Unit
                }
                "lastAssistantMessages" -> flowOf(listOf(SessionPreviewRow("s1", rawAssistant)))
                else -> Unit
            }
        } as DshDao

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val eventsIn = Channel<RemoteEvent>(Channel.UNLIMITED)
        val eventsDone = Channel<RemoteEvent>(Channel.UNLIMITED)
        val client = RepositoryFakes { method, _ ->
            if (method == "subscribeEvents") {
                flow<RemoteEvent> {
                    for (e in eventsIn) {
                        emit(e)
                        eventsDone.send(e)
                    }
                }
            } else {
                emptyFlow<Any>()
            }
        }.client
        val repo = DshRepository(dao, client, scope)
        try {
            repo.subscribeRemoteEvents("host")
            val batch = RemoteEvent.HistoryBatch(
                sessionId = "s1",
                messages = listOf(
                    ChatMessage("host", "s1", "m1", MessageRole.USER, "Hi", seq = 1, createdAt = 100),
                    ChatMessage(
                        "host",
                        "s1",
                        "m2",
                        MessageRole.ASSISTANT,
                        "Visible summary line",
                        seq = 2,
                        createdAt = 200,
                        blocks = listOf(MessageBlock.Thinking("HIDDEN_REASONING"), MessageBlock.Text("Visible summary line")),
                    ),
                ),
            )
            eventsIn.send(batch)
            withTimeout(5000) { assertEquals(batch, eventsDone.receive()) }
            assertEquals(0, touchCalls)
            assertEquals(2, inserted.size)

            val previews = repo.sessionPreviews("host").first()
            assertEquals("Visible summary line", previews["s1"])
            assertFalse(previews["s1"].orEmpty().contains("HIDDEN_REASONING"))
        } finally {
            scope.cancel()
            eventsIn.close(); eventsDone.close()
        }
    }
}
