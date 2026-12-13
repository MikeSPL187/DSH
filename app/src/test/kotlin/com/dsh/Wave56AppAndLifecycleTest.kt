package com.dsh

import com.dsh.core.model.ChatMessage
import com.dsh.core.model.MessageRole
import com.dsh.core.model.RunStatus
import com.dsh.terminal.TermModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class Wave56AppAndLifecycleTest {

    @Test
    fun mergeChatMessagesMatchesByRequestIdBeforeContentFallback() {
        val req1 = SavedPrompt(
            text = "ping",
            prompt = "ping",
            images = emptyList(),
            model = ModelChoice("m", "p"),
            id = "req-1",
            sessionId = "s1",
            createdAt = 1_000L,
            status = RunStatus.FAILED,
            error = "network",
        )
        val req2 = SavedPrompt(
            text = "ping",
            prompt = "ping",
            images = emptyList(),
            model = ModelChoice("m", "p"),
            id = "req-2",
            sessionId = "s1",
            createdAt = 1_500L,
            status = RunStatus.RUNNING,
        )
        val echoed = ChatMessage(
            hostId = "local-host",
            sessionId = "s1",
            messageId = "req-2",
            role = MessageRole.USER,
            content = "ping",
            createdAt = 1_510L,
            retryMessageId = "req-2",
        )
        val merged = mergeChatMessages(listOf(echoed), listOf(req1, req2))
        val msg2 = merged.first { it.retryMessageId == "req-2" }
        assertFalse("req-2 is still RUNNING so must not be marked failed", msg2.failed)
        val msg1 = merged.first { it.messageId == "req-1" }
        assertTrue("req-1 failed and was not echoed yet", msg1.failed)
    }

    @Test
    fun chatRunJournalBacksUpCorruptFileAndMarksNullSessionOrphansInterrupted() = runTest {
        val dir = Files.createTempDirectory("journal-w56").toFile()
        try {
            val corruptFile = File(dir, "chat-outbox.json")
            corruptFile.writeText("{not valid json")
            val journal = ChatRunJournal(corruptFile, backgroundScope)
            assertTrue(journal.records.value.isEmpty())
            val backups = dir.listFiles()?.filter { it.name.startsWith("chat-outbox.json.corrupt-") }.orEmpty()
            assertEquals(1, backups.size)

            val orphanFile = File(dir, "orphan-outbox.json")
            orphanFile.writeText(
                """[{"text":"hi","prompt":"hi","images":[],"model":{"modelId":"m","providerId":"p"},"id":"r-orphan","hostId":"local-host","sessionId":null,"status":"QUEUED","createdAt":100}]""",
            )
            val recovered = ChatRunJournal(orphanFile, backgroundScope)
            val item = recovered.records.value.single()
            assertEquals(RunStatus.INTERRUPTED, item.status)
            assertFalse(item.error.isNullOrBlank())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun backupExportControllerResetsBusyOnThrowable() = runTest(StandardTestDispatcher()) {
        val controller = BackupExportController(this)
        controller.start { throw AssertionError("unexpected boom") }
        runCatching { advanceUntilIdle() }
        assertFalse(controller.state.value.busy)
    }

    @Test
    fun readBoundedResponseTextRejectsOversizedBody() {
        val small = "hello".toResponseBody("text/plain".toMediaType())
        assertEquals("hello", readBoundedResponseText(small, maxBytes = 16))
        val huge = "x".repeat(64).toResponseBody("text/plain".toMediaType())
        assertNull(readBoundedResponseText(huge, maxBytes = 16))
    }

    @Test
    fun termModelEnforcesTabCharacterBudget() {
        val model = TermModel("tab-1", oscNonce = "0123456789abcdef01234567")
        val chunk = "A".repeat(800) + "\n"
        // Заполняем несколько завершённых блоков сверх MAX_TAB_CHARS, убеждаемся что старые вытесняются.
        repeat(60) { idx ->
            model.submit("cmd-$idx")
            repeat(60) { model.feed(chunk) }
            model.closed()
        }
        val totalChars = model.blocks.sumOf { it.cmd.length + it.out.charCount }
        assertTrue("totalChars=$totalChars should stay within budget", totalChars <= TermModel.MAX_TAB_CHARS + 100_000)
        assertTrue("oldest blocks must have been evicted", model.blocks.size < 60)
    }
}
