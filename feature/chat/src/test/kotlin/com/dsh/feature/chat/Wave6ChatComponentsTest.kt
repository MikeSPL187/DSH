package com.dsh.feature.chat

import com.dsh.core.model.ChatMessage
import com.dsh.core.model.ChatMode
import com.dsh.core.model.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave6ChatComponentsTest {

    @Test
    fun `filterAndSortTableRows filters case-insensitively and sorts numerically`() {
        val rows = listOf(
            listOf("Alpha", "12.5"),
            listOf("Beta", "2.0"),
            listOf("Gamma", "100"),
            listOf("Delta", "3.5"),
        )
        val asc = filterAndSortTableRows(rows, filterQuery = "", sortColumn = 1, sortDir = TableSortDir.ASC)
        assertEquals(listOf("Beta", "Delta", "Alpha", "Gamma"), asc.map { it[0] })

        val desc = filterAndSortTableRows(rows, filterQuery = "", sortColumn = 1, sortDir = TableSortDir.DESC)
        assertEquals(listOf("Gamma", "Alpha", "Delta", "Beta"), desc.map { it[0] })

        val filtered = filterAndSortTableRows(rows, filterQuery = "al", sortColumn = 0, sortDir = TableSortDir.ASC)
        assertEquals(listOf("Alpha"), filtered.map { it[0] })
    }

    @Test
    fun `findChatSearchMatchMessageIds and extractChatOutlineItems work across conversation`() {
        val messages = listOf(
            ChatMessage("h", "s", "m1", MessageRole.USER, "Как настроить Nginx?", createdAt = 1L),
            ChatMessage("h", "s", "m2", MessageRole.ASSISTANT, "Установите nginx и проверьте конфиг.", createdAt = 2L),
            ChatMessage("h", "s", "m3", MessageRole.USER, "А как настроить TLS?", createdAt = 3L),
        )
        assertEquals(listOf("m1", "m2"), findChatSearchMatchMessageIds(messages, "nginx"))
        val outline = extractChatOutlineItems(messages)
        assertEquals(2, outline.size)
        assertEquals(1, outline[0].number)
        assertEquals("m1", outline[0].messageId)
        assertEquals(2, outline[1].number)
        assertEquals("m3", outline[1].messageId)
    }

    @Test
    fun `image markup fit rect and normalized mapping clamp to image bounds`() {
        val rect = computeFitRect(canvasW = 1000f, canvasH = 1000f, bmpW = 1000, bmpH = 500)
        assertEquals(0f, rect.left, 0.01f)
        assertEquals(250f, rect.top, 0.01f)
        assertEquals(1000f, rect.width, 0.01f)
        assertEquals(500f, rect.height, 0.01f)

        val center = mapScreenToNormalized(500f, 500f, rect)
        assertEquals(0.5f, center.x, 0.01f)
        assertEquals(0.5f, center.y, 0.01f)

        val clamped = mapScreenToNormalized(-50f, 999f, rect)
        assertEquals(0f, clamped.x, 0.01f)
        assertEquals(1f, clamped.y, 0.01f)
    }

    @Test
    fun `wave6 state defaults and data attachment classifier`() {
        val defaultState = ChatWave6State()
        assertEquals(ChatMode.AGENT, defaultState.chatMode)
        assertTrue(defaultState.isCodingMode)
        assertFalse(defaultState.isIncognito)

        val incognito = defaultState.copy(chatMode = ChatMode.INCOGNITO)
        assertTrue(incognito.isIncognito)

        assertTrue(ChatAttachment("sales.csv", "attachments/sales.csv", 120).isDataInterpretable())
        assertTrue(ChatAttachment("report.xlsx", "attachments/report.xlsx", 120).isDataInterpretable())
        assertTrue(ChatAttachment("paper.pdf", "attachments/paper.pdf", 120).isDataInterpretable())
        assertFalse(ChatAttachment("photo.png", "attachments/photo.png", 120).isDataInterpretable())
    }
}
