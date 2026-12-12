package com.dsh.feature.chat

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GfmAlertsAndTexTest {

    @Test
    fun `parses all five GFM alert kinds case-insensitively and preserves plain quotes`() {
        val md = """
            > [!NOTE]
            > Полезная заметка
            > на две строки.

            > [!tip] Короткий совет

            > [!IMPORTANT]
            > Важный инвариант

            > [!WARNING]
            > Осторожно с миграцией

            > [!CAUTION]
            > Необратимое действие

            > Обычная цитата без маркера
        """.trimIndent()

        val blocks = parseMarkdownBlocks(md)
        assertEquals(6, blocks.size)
        assertEquals(MarkdownBlock.Alert(MarkdownAlertKind.NOTE, "Полезная заметка\nна две строки."), blocks[0])
        assertEquals(MarkdownBlock.Alert(MarkdownAlertKind.TIP, "Короткий совет"), blocks[1])
        assertEquals(MarkdownBlock.Alert(MarkdownAlertKind.IMPORTANT, "Важный инвариант"), blocks[2])
        assertEquals(MarkdownBlock.Alert(MarkdownAlertKind.WARNING, "Осторожно с миграцией"), blocks[3])
        assertEquals(MarkdownBlock.Alert(MarkdownAlertKind.CAUTION, "Необратимое действие"), blocks[4])
        assertEquals(MarkdownBlock.Quote("Обычная цитата без маркера"), blocks[5])
    }

    @Test
    fun `parses single-line and multi-line display math blocks`() {
        val blocks = parseMarkdownBlocks(
            "Формула:\n\n$$\\alpha^2 + \\beta^2 = \\gamma^2$$\n\n$$\n\\sum_{i=1}^{n} x_i = \\frac{n(n+1)}{2}\n$$",
        )
        assertEquals(3, blocks.size)
        assertEquals(MarkdownBlock.Paragraph("Формула:"), blocks[0])
        assertEquals(MarkdownBlock.Math("\\alpha^2 + \\beta^2 = \\gamma^2"), blocks[1])
        assertEquals(MarkdownBlock.Math("\\sum_{i=1}^{n} x_i = \\frac{n(n+1)}{2}"), blocks[2])
    }

    @Test
    fun `TexUnicodeFallback renders greek letters, operators, fractions, roots, superscripts and subscripts`() {
        assertEquals("α² + βᵢ ≤ ∞", TexUnicodeFallback.render("\\alpha^2 + \\beta_i \\le \\infty"))
        assertEquals("a/b", TexUnicodeFallback.render("\\frac{a}{b}"))
        assertEquals("(x + 1)/(y - 2)", TexUnicodeFallback.render("\\frac{x + 1}{y - 2}"))
        assertEquals("√(x² + 1)", TexUnicodeFallback.render("\\sqrt{x^2 + 1}"))
        assertEquals("∑ᵢ₌₁ⁿ xᵢ → ℝ", TexUnicodeFallback.render("\\sum_{i=1}^{n} x_i \\to \\mathbb{R}"))
        assertEquals("Δx · Δp ≥ ℏ/2", TexUnicodeFallback.render("\\Delta{x} \\cdot \\Delta{p} \\ge \\frac{\\hbar}{2}"))
    }

    @Test
    fun `inline markdown applies TexUnicodeFallback for TeX constructs while keeping plain star expressions intact`() {
        val rendered = inlineMarkdownOf(
            "Уравнение: \$\\alpha^2 + \\beta_1 \\le \\infty\$ и **жирный**",
            Color.Blue,
            Color.Gray,
            Color.LightGray,
        )
        assertTrue(rendered.text.contains("α² + β₁ ≤ ∞"))
        assertTrue(rendered.text.contains("жирный"))

        // Простые ASCII-выражения без TeX-конструкций сохраняются без поломки существующего контракта.
        assertFalse(TexUnicodeFallback.hasTexConstructs("a * b * c"))
        assertTrue(TexUnicodeFallback.hasTexConstructs("\\alpha + 1"))
        assertTrue(TexUnicodeFallback.hasTexConstructs("x^2"))
        assertTrue(TexUnicodeFallback.hasTexConstructs("a_i"))
    }

    @Test
    fun `canvas languages cover html svg mermaid and latex`() {
        assertTrue("html" in CANVAS_LANGS)
        assertTrue("svg" in CANVAS_LANGS)
        assertTrue("mermaid" in CANVAS_LANGS)
        assertTrue("latex" in CANVAS_LANGS)
        assertTrue("math" in CANVAS_LANGS)
        assertFalse("kotlin" in CANVAS_LANGS)
    }

    @Test
    fun `inline dollar parser ignores currency prices and shell env vars`() {
        val prices = inlineMarkdownOf(
            "Стоимость \$0.14 за 1M токенов или \$100 в месяц и **жирный**",
            Color.Blue,
            Color.Gray,
            Color.LightGray,
        )
        assertEquals("Стоимость \$0.14 за 1M токенов или \$100 в месяц и жирный", prices.text)

        val envVars = inlineMarkdownOf(
            "Переменные \$HOME/bin и \$PATH **важны**",
            Color.Blue,
            Color.Gray,
            Color.LightGray,
        )
        assertEquals("Переменные \$HOME/bin и \$PATH важны", envVars.text)

        assertFalse(isLikelyInlineDollarMath("0.14 за 1M токенов или "))
        assertFalse(isLikelyInlineDollarMath("HOME/bin и "))
        assertTrue(isLikelyInlineDollarMath("\\alpha^2 + \\beta_1"))
        assertTrue(isLikelyInlineDollarMath("x^2 + y^2 = r^2"))
    }

    @Test
    fun `TexUnicodeFallback preserves newlines across multiline formulas`() {
        assertEquals(
            "α² + 1\nβᵢ ≤ ∞",
            TexUnicodeFallback.render("\\alpha^2 + 1\n\\beta_i \\le \\infty"),
        )
    }

    @Test
    fun `ChatAttachment asMessageReference quotes paths with spaces or special chars`() {
        val simple = ChatAttachment("photo.png", "attachments/photo.png", 1024)
        assertEquals("@attachments/photo.png", simple.asMessageReference())

        val withSpaces = ChatAttachment("my report.pdf", "attachments/my report.pdf", 2048)
        assertEquals("@\"attachments/my report.pdf\"", withSpaces.asMessageReference())

        val withSpecial = ChatAttachment("a(1).txt", "docs/a(1)\"b.txt", 512)
        assertEquals("@\"docs/a(1)\\\"b.txt\"", withSpecial.asMessageReference())
    }

    @Test
    fun `TexUnicodeFallback renders matrices cases and limit sum integral constructs`() {
        val pmatrix = TexUnicodeFallback.render("\\begin{pmatrix} a & b \\\\ c & d \\end{pmatrix}")
        assertEquals("(a, b; c, d)", pmatrix)

        val bmatrix = TexUnicodeFallback.render("\\begin{bmatrix} 1 & 0 \\\\ 0 & 1 \\end{bmatrix}")
        assertEquals("[1, 0; 0, 1]", bmatrix)

        val limExpr = TexUnicodeFallback.render("\\lim_{x \\to 0} \\frac{\\sin(x)}{x} = 1")
        assertTrue(limExpr.contains("lim"))
        assertTrue(limExpr.contains("sin"))
        assertTrue(limExpr.contains("= 1"))
    }
}
