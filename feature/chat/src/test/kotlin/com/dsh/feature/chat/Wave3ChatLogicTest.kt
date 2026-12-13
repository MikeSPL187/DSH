package com.dsh.feature.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.MessageRole
import com.dsh.core.model.ReferenceCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Регрессионные тесты Wave 3.2: buildChatRows, Markdown, курсорный @mention, черновики по sessionId. */
class Wave3ChatLogicTest {
    private fun msg(id: String, role: MessageRole, content: String, at: Long = 1000L) =
        ChatMessage(hostId = "local", sessionId = "s", messageId = id, role = role, content = content, createdAt = at)

    @Test
    fun `buildChatRows preserves leading non-user message`() {
        val leading = msg("greet", MessageRole.ASSISTANT, "Добро пожаловать!")
        val rows = buildChatRows(listOf(leading), isThinking = false)
        assertEquals(1, rows.size)
        val single = rows.single() as ChatRow.Single
        assertEquals("greet", single.message.messageId)
        assertEquals("Добро пожаловать!", single.message.content)
    }

    @Test
    fun `buildChatRows preserves leading assistant message followed by user turn`() {
        val rows = buildChatRows(
            listOf(
                msg("sys", MessageRole.ASSISTANT, "Привет", 100L),
                msg("u1", MessageRole.USER, "Вопрос", 200L),
                msg("a1", MessageRole.ASSISTANT, "Ответ", 300L),
            ),
            isThinking = false,
        )
        assertEquals(3, rows.size)
        assertEquals("sys", (rows[0] as ChatRow.Single).message.messageId)
        assertEquals("u1", (rows[1] as ChatRow.Single).message.messageId)
        assertEquals("a1", (rows[2] as ChatRow.Single).message.messageId)
    }

    @Test
    fun `markdown parse cache stores bounded blocks and skips huge payloads`() {
        MarkdownParseCache.clear()
        val sample = "# Заголовок\n\nТекст"
        assertNull(MarkdownParseCache.get(sample))
        val parsed = parseMarkdownBlocks(sample)
        MarkdownParseCache.put(sample, parsed)
        assertSame(parsed, MarkdownParseCache.get(sample))

        val huge = "a".repeat(70_000)
        MarkdownParseCache.put(huge, parsed)
        assertNull(MarkdownParseCache.get(huge))
    }

    @Test
    fun `markdown tables support outer-pipe-free GFM, escaped pipes and normalized columns`() {
        val md = """
            Col A | Col B | Col C
            --- | :---: | ---:
            a \| 1 | b
            x | y | z
        """.trimIndent()
        val blocks = parseMarkdownBlocks(md)
        val table = blocks.single() as MarkdownBlock.Table
        assertEquals(3, table.rows.size)
        assertEquals(listOf("Col A", "Col B", "Col C"), table.rows[0])
        assertEquals(listOf("a | 1", "b", ""), table.rows[1])
        assertEquals(listOf("x", "y", "z"), table.rows[2])
    }

    @Test
    fun `markdown fenced codeblocks support longer backtick fences and tildes`() {
        val nested = "````markdown\n```kotlin\nval x = 1\n```\n````"
        val blocks1 = parseMarkdownBlocks(nested)
        val code1 = blocks1.single() as MarkdownBlock.Code
        assertEquals("markdown", code1.lang)
        assertEquals("```kotlin\nval x = 1\n```", code1.code)

        val tilde = "~~~bash\necho hi\n~~~"
        val blocks2 = parseMarkdownBlocks(tilde)
        val code2 = blocks2.single() as MarkdownBlock.Code
        assertEquals("bash", code2.lang)
        assertEquals("echo hi", code2.code)
    }

    @Test
    fun `markdown merges adjacent blockquote lines into one block`() {
        val blocks = parseMarkdownBlocks("> Первая строка\n> Вторая строка\n\nОбычный абзац")
        assertEquals(2, blocks.size)
        val quote = blocks[0] as MarkdownBlock.Quote
        assertEquals("Первая строка\nВторая строка", quote.text)
    }

    @Test
    fun `markdown inline links handle balanced parentheses and bare https autolinks while rejecting unsafe schemes`() {
        val opened = mutableListOf<String>()
        val s = inlineMarkdownOf(
            "Статья [Wiki](https://en.wikipedia.org/wiki/Foo_(bar)) и https://example.com/path_(1). [bad](javascript:alert(1))",
            Color.Blue, Color.Gray, Color.LightGray,
            onLink = { opened += it },
        )
        val links = s.getLinkAnnotations(0, s.length)
        assertEquals(2, links.size)
        links.forEach { (it.item as androidx.compose.ui.text.LinkAnnotation.Clickable).linkInteractionListener!!.onClick(it.item) }
        assertEquals(
            listOf(
                "https://en.wikipedia.org/wiki/Foo_(bar)",
                "https://example.com/path_(1)",
            ),
            opened,
        )
    }

    @Test
    fun `cursor-aware mentionAt and TextFieldValue apply preserve suffix text`() {
        val text = "fix @ap before release"
        val q = mentionAt(text, cursor = 7)
        assertNotNull(q)
        assertEquals(4, q!!.start)
        assertEquals(7, q.end)
        assertEquals("ap", q.query)

        val candidate = ReferenceCandidate(ReferenceCandidate.Kind.FILE, "app/Main.kt", "@app/Main.kt")
        val updated = applyMention(TextFieldValue(text, TextRange(7)), q, candidate)
        assertEquals("fix @app/Main.kt before release", updated.text)
        assertEquals(TextRange("fix @app/Main.kt".length), updated.selection)

        val drilled = drillMention(TextFieldValue(text, TextRange(7)), q, "app/")
        assertEquals("fix @app/ before release", drilled.text)
        assertEquals(TextRange("fix @app/".length), drilled.selection)
    }

    @Test
    fun `session draft store isolates drafts across sessions`() {
        SessionDraftStore.clear("session-a")
        SessionDraftStore.clear("session-b")
        SessionDraftStore.put("session-a", TextFieldValue("черновик A", TextRange(10)))
        SessionDraftStore.put("session-b", TextFieldValue("черновик B", TextRange(5)))

        assertEquals("черновик A", SessionDraftStore.get("session-a").text)
        assertEquals(TextRange(10), SessionDraftStore.get("session-a").selection)
        assertEquals("черновик B", SessionDraftStore.get("session-b").text)

        SessionDraftStore.clear("session-a")
        assertEquals("", SessionDraftStore.get("session-a").text)
        assertEquals("черновик B", SessionDraftStore.get("session-b").text)
        SessionDraftStore.clear("session-b")
    }
}
