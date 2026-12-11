package com.dsh.feature.chat

import com.dsh.core.model.ChatMessage
import com.dsh.core.model.MessageBlock
import com.dsh.core.model.MessageRole
import com.dsh.core.model.thinkingText
import com.dsh.core.model.visibleText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReasoningLeakRegressionTest {
    @Test
    fun `thinking block never leaks into visibleText, final row, or shared transcript`() {
        val user = ChatMessage("local", "s1", "u1", MessageRole.USER, "Explain fix", seq = 1, createdAt = 1000)
        val assistant = ChatMessage(
            hostId = "local",
            sessionId = "s1",
            messageId = "a1",
            role = MessageRole.ASSISTANT,
            content = "Here is the fix.",
            seq = 2,
            createdAt = 2000,
            blocks = listOf(
                MessageBlock.Thinking("INTERNAL_REASONING_TOKEN_NEVER_LEAK"),
                MessageBlock.Text("Here is the fix."),
            ),
        )
        assertEquals("Here is the fix.", assistant.visibleText())
        assertEquals("INTERNAL_REASONING_TOKEN_NEVER_LEAK", assistant.thinkingText())

        val rows = buildChatRows(listOf(user, assistant), isThinking = false)
        val finalRow = rows.last() as ChatRow.Single
        assertEquals("Here is the fix.", finalRow.message.visibleText())
        assertFalse(finalRow.message.content.contains("INTERNAL_REASONING_TOKEN_NEVER_LEAK"))
        assertFalse(finalRow.message.visibleText().contains("INTERNAL_REASONING_TOKEN_NEVER_LEAK"))

        val workRow = rows.filterIsInstance<ChatRow.Work>().single()
        assertEquals("INTERNAL_REASONING_TOKEN_NEVER_LEAK", workRow.items.single().thinkingText())

        val transcript = SessionTranscript.markdown(
            title = "Fix",
            header = "DSH",
            messages = listOf(user, assistant),
            withSteps = true,
            labels = SessionTranscript.Labels("You", "DSH", "error"),
        )
        assertTrue(transcript.contains("Here is the fix."))
        assertFalse(transcript.contains("INTERNAL_REASONING_TOKEN_NEVER_LEAK"))
    }

    @Test
    fun `legacy assistant message with u0001 also hides reasoning in transcript and visibleText`() {
        val legacy = ChatMessage("local", "s1", "a2", MessageRole.ASSISTANT, "SECRET_THOUGHT\u0001Public Answer", seq = 1)
        assertEquals("Public Answer", legacy.visibleText())
        val md = SessionTranscript.markdown(
            title = "T",
            header = "H",
            messages = listOf(legacy),
            withSteps = false,
            labels = SessionTranscript.Labels("You", "DSH", "err"),
        )
        assertTrue(md.contains("Public Answer"))
        assertFalse(md.contains("SECRET_THOUGHT"))
    }
}
