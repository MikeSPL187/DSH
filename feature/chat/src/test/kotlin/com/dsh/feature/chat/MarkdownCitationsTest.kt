package com.dsh.feature.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.LinkAnnotation
import com.dsh.core.model.CitationSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownCitationsTest {

    @Test
    fun `parses single and comma-separated citations while ignoring code blocks, inline code and links`() {
        val md = """
            Первый факт [1] и несколько источников [2, 3].

            ```kotlin
            val arr = listOf(10, 20)
            println(arr[1]) // [2]
            ```

            Встроенный код `items[1]` и ссылка [источник 1](https://example.com/1) и [1](https://example.com/a).
            Ещё один факт[3] и экранирование \[2].
        """.trimIndent()

        val hits = findCitationTokensInMarkdown(md)
        assertEquals(3, hits.size)
        assertEquals(listOf(1), hits[0].indices)
        assertEquals(listOf(2, 3), hits[1].indices)
        assertEquals(listOf(3), hits[2].indices)
    }

    @Test
    fun `inlineMarkdownOf creates clickable citation annotations and ignores code and links`() {
        val sources = listOf(
            CitationSource(index = 1, url = "https://a.example", domain = "a.example", title = "Source A"),
            CitationSource(index = 2, url = "https://b.example", domain = "b.example", title = "Source B"),
        )
        val clickedSources = mutableListOf<Int>()
        val clickedLinks = mutableListOf<String>()

        val annotated = inlineMarkdownOf(
            source = "Текст [1, 2], код `x[1]` и ссылка [Doc](https://c.example).",
            accent = Color.Blue,
            muted = Color.Gray,
            codeBg = Color.LightGray,
            onLink = { clickedLinks += it },
            citations = sources,
            accentSoft = Color.Cyan,
            citationInk = Color.Blue,
            onCitationClick = { clickedSources += it.index },
        )

        val annotations = annotated.getLinkAnnotations(0, annotated.length)
        assertEquals(3, annotations.size)
        annotations.forEach { range ->
            (range.item as LinkAnnotation.Clickable).linkInteractionListener!!.onClick(range.item)
        }
        assertEquals(listOf(1, 2), clickedSources)
        assertEquals(listOf("https://c.example"), clickedLinks)
    }

    @Test
    fun `ignores out of range zero citation and raw URLs`() {
        val hits = findCitationTokensInMarkdown("Zero [0] and URL https://example.com/page[1] and valid [1].")
        assertEquals(1, hits.size)
        assertEquals(listOf(1), hits.single().indices)
        assertTrue(findCitationTokensInMarkdown("```bash\necho [1]\n```").isEmpty())

        val source = CitationSource(index = 1, url = "https://a.example", domain = "a.example", title = "Source A")
        val clicked = mutableListOf<Int>()
        val annotated = inlineMarkdownOf(
            source = "URL https://example.com/page[1] and valid [1].",
            accent = Color.Blue,
            muted = Color.Gray,
            codeBg = Color.LightGray,
            citations = listOf(source),
            accentSoft = Color.Cyan,
            citationInk = Color.Blue,
            onCitationClick = { clicked += it.index },
        )
        val citationLinks = annotated.getLinkAnnotations(0, annotated.length)
            .filter { (it.item as? LinkAnnotation.Clickable)?.tag?.startsWith("citation:") == true }
        assertEquals(1, citationLinks.size)
        (citationLinks.single().item as LinkAnnotation.Clickable).linkInteractionListener!!.onClick(citationLinks.single().item)
        assertEquals(listOf(1), clicked)
    }

    @Test
    fun `does not turn brackets into clickable citations when citations list is empty`() {
        val clicked = mutableListOf<Int>()
        val annotated = inlineMarkdownOf(
            source = "Array index arr[1] and tuple [2] without sources.",
            accent = Color.Blue,
            muted = Color.Gray,
            codeBg = Color.LightGray,
            citations = emptyList(),
            accentSoft = Color.Cyan,
            citationInk = Color.Blue,
            onCitationClick = { clicked += it.index },
        )
        assertTrue(annotated.getLinkAnnotations(0, annotated.length).isEmpty())
        assertTrue(clicked.isEmpty())
    }

    @Test
    fun `highlights search query matches in inline markdown`() {
        val annotated = inlineMarkdownOf(
            source = "Hello Kotlin world with kotlin highlight",
            accent = Color.Blue,
            muted = Color.Gray,
            codeBg = Color.LightGray,
            accentSoft = Color.Yellow,
            highlightQuery = "kotlin",
        )
        val highlighted = annotated.spanStyles.filter { it.item.background == Color.Yellow }
        assertEquals(2, highlighted.size)
    }
}
