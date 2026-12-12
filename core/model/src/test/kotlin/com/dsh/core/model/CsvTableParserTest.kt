package com.dsh.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CsvTableParserTest {
    @Test
    fun `parses semicolon CSV with escaped quotes, quoted newlines, and column stats`() {
        val csv = """
            Region;Revenue;Note
            "North";"100.5";"Line 1
            Line 2"
            "South";"200.5";"Quoted ""ok"" here"
            "North";"50.0";""
        """.trimIndent()

        val payload = CsvTableParser.parse(csv, title = "Sales")
        assertEquals(listOf("Region", "Revenue", "Note"), payload.columns)
        assertEquals(3, payload.totalRows)
        assertEquals(3, payload.rows.size)
        assertEquals("Line 1\nLine 2", payload.rows[0][2])
        assertEquals("Quoted \"ok\" here", payload.rows[1][2])

        val revStat = payload.stats[1]
        assertEquals("Revenue", revStat.column)
        assertEquals(3, revStat.nonNullCount)
        assertEquals(3, revStat.distinctCount)
        assertEquals(50.0, revStat.min!!, 0.001)
        assertEquals(200.5, revStat.max!!, 0.001)
        assertEquals(117.0, revStat.mean!!, 0.001)

        assertNull(payload.stats[0].mean)
        assertNotNull(payload.chartSeries)
        assertEquals(listOf("North", "South"), payload.chartSeries!!.labels)
        assertEquals(listOf(150.5, 200.5), payload.chartSeries!!.values)
    }

    @Test
    fun `parses tab-delimited TSV and enforces 5000 row and 64 column caps`() {
        val headers = (1..70).joinToString("\t") { "C$it" }
        val row = (1..70).joinToString("\t") { "$it" }
        val tsv = buildString {
            appendLine(headers)
            repeat(5_200) { appendLine(row) }
        }
        val payload = CsvTableParser.parse(tsv, title = "Big")
        assertEquals(CsvTableParser.MAX_COLUMNS, payload.columns.size)
        assertEquals(CsvTableParser.MAX_ROWS, payload.rows.size)
        assertEquals(5_200, payload.totalRows)
        assertTrue(payload.rows[0].size == CsvTableParser.MAX_COLUMNS)
    }
}
