package com.dsh.feature.files

import androidx.compose.ui.graphics.Color
import com.dsh.core.designsystem.DiffHighlight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiffHighlightTest {

    @Test
    fun `compute highlights only changed tokens inside modified line`() {
        val old = "val timeoutMs = 5000L"
        val new = "val timeoutMs = 15000L"
        val diff = DiffHighlight.compute(old, new)

        assertEquals(listOf(16..20), diff.oldChanged)
        assertEquals(listOf(16..21), diff.newChanged)
        assertEquals("5000L", old.substring(diff.oldChanged.single()))
        assertEquals("15000L", new.substring(diff.newChanged.single()))
    }

    @Test
    fun `pairAdjacentLines pairs adjacent deletions and additions in hunk`() {
        val lines = listOf(
            ' ' to "fun greet() {",
            '-' to "    println(\"hello\")",
            '+' to "    println(\"world\")",
            ' ' to "}",
        )
        val paired = DiffHighlight.pairAdjacentLines(lines)
        assertTrue(1 in paired)
        assertTrue(2 in paired)
        assertEquals("hello", lines[1].second.substring(paired[1]!!.single()))
        assertEquals("world", lines[2].second.substring(paired[2]!!.single()))

        val rendered = DiffHighlight.renderLine(
            line = lines[2].second,
            changedRanges = paired[2]!!,
            baseColor = Color.Green,
            highlightBg = Color.Yellow,
            prefix = "+ ",
        )
        assertEquals("+     println(\"world\")", rendered.text)
        assertTrue(rendered.spanStyles.any { it.item.background == Color.Yellow })
    }

    @Test
    fun `handles identical lines and huge minified lines without quadratic blowup`() {
        val same = DiffHighlight.compute("same line", "same line")
        assertTrue(same.oldChanged.isEmpty() && same.newChanged.isEmpty())

        val longA = "a=".repeat(200) + "old;" + "b=".repeat(200)
        val longB = "a=".repeat(200) + "new;" + "b=".repeat(200)
        val fallback = DiffHighlight.compute(longA, longB)
        assertTrue(fallback.oldChanged.isNotEmpty() && fallback.newChanged.isNotEmpty())
    }

    @Test
    fun `formatDiffReviewCommentsPrompt formats structured review prompt for chat`() {
        val prompt = formatDiffReviewCommentsPrompt(
            listOf(
                DiffLineComment("src/Main.kt", 42, "val x = null", "Avoid nullable here"),
                DiffLineComment("src/Api.kt", 10, "return 0", "Return proper status"),
            ),
        )
        assertTrue(prompt.contains("`src/Main.kt:42`"))
        assertTrue(prompt.contains("Avoid nullable here"))
        assertTrue(prompt.contains("`src/Api.kt:10`"))
    }
}
