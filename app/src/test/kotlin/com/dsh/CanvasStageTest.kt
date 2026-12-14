package com.dsh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CanvasStageTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `stages and loads artifact atomically with UUID validation`() {
        val cache = tmp.newFolder("cache")
        val staged = CanvasStage.stage(
            cacheDir = cache,
            kind = "mermaid",
            code = "flowchart TD\nA[Start] --> B[Done]",
            title = "Flow",
            dark = true,
            nowMs = 1_700_000_000_000L,
        )
        assertNotNull(staged)
        assertTrue(CanvasStage.isValidId(staged!!.id))
        assertEquals("mermaid", staged.kind)
        assertEquals("Flow", staged.title)
        assertTrue(staged.dark)

        val loaded = CanvasStage.load(cache, staged.id)
        assertEquals(staged, loaded)

        // Виртуальный URL строго валидирует UUID и не принимается обычной навигацией allowed()/normalize().
        val url = BrowserUrls.canvasUrl(staged.id)
        assertTrue(BrowserUrls.isCanvasUrl(url))
        assertEquals(staged.id, BrowserUrls.parseCanvasId("/artifact/${staged.id}"))
        assertFalse(BrowserUrls.allowed(url))
        assertNull(BrowserUrls.normalize(url))
    }

    @Test
    fun `rejects oversized payload and path traversal ids`() {
        val cache = tmp.newFolder("cache-limits")
        val huge = "x".repeat(CanvasStage.MAX_PAYLOAD_BYTES + 1)
        assertNull(CanvasStage.stage(cache, "html", huge))

        assertNull(CanvasStage.load(cache, "../secret"))
        assertNull(CanvasStage.load(cache, "not-a-uuid"))
        assertNull(BrowserUrls.parseCanvasId("/artifact/../../etc/passwd"))
        assertFalse(BrowserUrls.isCanvasUrl("https://dsh.canvas/artifact/not-a-uuid"))
    }

    @Test
    fun `prunes expired and excess staged files`() {
        val cache = tmp.newFolder("cache-prune")
        val stageDir = CanvasStage.stageDir(cache).apply { mkdirs() }
        val now = 2_000_000_000_000L

        val oldFile = File(stageDir, "11111111-1111-1111-1111-111111111111.json").apply {
            writeText("{}")
            setLastModified(now - CanvasStage.MAX_STAGE_AGE_MS - 10_000L)
        }
        val staleTmp = File(stageDir, ".abandoned.tmp").apply {
            writeText("partial")
            setLastModified(now - 120_000L)
        }
        CanvasStage.prune(stageDir, nowMs = now, keepLimit = 3)
        assertFalse(oldFile.exists())
        assertFalse(staleTmp.exists())

        repeat(6) { idx ->
            val item = CanvasStage.stage(cache, "html", "<p>$idx</p>", nowMs = now + idx * 1000L)
            assertNotNull(item)
            File(stageDir, "${item!!.id}.json").setLastModified(now + idx * 1000L)
        }
        CanvasStage.prune(stageDir, nowMs = now + 10_000L, keepLimit = 3)
        val remaining = stageDir.listFiles()?.filter { it.name.endsWith(".json") }.orEmpty()
        assertEquals(3, remaining.size)
    }

    @Test
    fun `CanvasHtmlBuilder emits offline documents with color-scheme and safe escaping and strict CSP`() {
        assertTrue(CanvasStage.CANVAS_CSP.contains("default-src 'none'"))
        assertTrue(CanvasStage.CANVAS_CSP.contains("script-src 'unsafe-inline'"))
        assertTrue(CanvasStage.CANVAS_CSP.contains("style-src 'unsafe-inline'"))
        assertTrue(CanvasStage.CANVAS_CSP.contains("img-src data: blob:"))
        assertTrue(CanvasStage.CANVAS_CSP.contains("connect-src 'none'"))

        val svgDoc = CanvasHtmlBuilder.buildDocument(
            CanvasStage.StagedCanvas(
                "00000000-0000-0000-0000-000000000001",
                "svg",
                "<svg onload=\"alert(1)\"><script>alert(1)</script><foreignObject><div>x</div></foreignObject><a xlink:href=\"javascript:alert(2)\"><circle r=\"10\" onclick=\"evil()\"/></a></svg>",
                "Icon",
                true,
                0L,
            ),
        )
        assertTrue(svgDoc.contains("color-scheme"))
        assertTrue(svgDoc.contains("script-src 'none'"))
        assertTrue(svgDoc.contains("img-src data:"))
        assertFalse(svgDoc.contains("<script", ignoreCase = true))
        assertTrue(svgDoc.contains("data:image/svg+xml;base64,"))
        assertEquals(CanvasStage.SVG_CANVAS_CSP, CanvasStage.cspFor("svg"))
        assertEquals(CanvasStage.CANVAS_CSP, CanvasStage.cspFor("html"))

        val b64 = svgDoc.substringAfter("data:image/svg+xml;base64,").substringBefore("\"")
        val decodedSvg = String(java.util.Base64.getDecoder().decode(b64), Charsets.UTF_8)
        assertTrue(decodedSvg.contains("xmlns=\"http://www.w3.org/2000/svg\""))
        assertFalse(decodedSvg.contains("<script", ignoreCase = true))
        assertFalse(decodedSvg.contains("foreignObject", ignoreCase = true))
        assertFalse(decodedSvg.contains("onload", ignoreCase = true))
        assertFalse(decodedSvg.contains("onclick", ignoreCase = true))
        assertFalse(decodedSvg.contains("javascript:", ignoreCase = true))

        val latexDoc = CanvasHtmlBuilder.buildDocument(
            CanvasStage.StagedCanvas("00000000-0000-0000-0000-000000000002", "latex", "\\alpha^2 + \\frac{1}{2}", "Eq", false, 0L),
        )
        assertTrue(latexDoc.contains("α²"))
        assertTrue(latexDoc.contains("MathML"))

        val mermaidDoc = CanvasHtmlBuilder.buildDocument(
            CanvasStage.StagedCanvas("00000000-0000-0000-0000-000000000003", "mermaid", "sequenceDiagram\nA->>B: hi", "Seq", true, 0L),
        )
        assertTrue(mermaidDoc.contains("sequencediagram"))
        assertTrue(mermaidDoc.contains("100dvh"))
    }

    @Test
    fun `enforces payload and envelope limits on write and read and prunes after write`() {
        val cache = tmp.newFolder("cache-envelope")
        val stageDir = CanvasStage.stageDir(cache).apply { mkdirs() }

        // DSH-207: 900 KiB raw (< 1 MiB) с экранированием кавычек (~1.8 MiB JSON) теперь принимается.
        val quotes = "\"".repeat(900 * 1024)
        assertNotNull(CanvasStage.stage(cache, "html", quotes))

        // Raw > 1 MiB даёт StageResult.TooLarge, а нерабочий каталог — StageResult.IoError.
        val tooBig = "a".repeat(CanvasStage.MAX_PAYLOAD_BYTES + 1)
        assertEquals(CanvasStage.StageResult.TooLarge, CanvasStage.stageResult(cache, "html", tooBig))
        val blockerFile = File(tmp.root, "not-a-dir").apply { writeText("x") }
        assertTrue(CanvasStage.stageResult(blockerFile, "html", "<p>ok</p>") is CanvasStage.StageResult.IoError)

        // JSON-конверт > MAX_ENVELOPE_BYTES на чтении отклоняется.
        val oversizedId = "22222222-2222-2222-2222-222222222222"
        File(stageDir, "$oversizedId.json").writeBytes(ByteArray(CanvasStage.MAX_ENVELOPE_BYTES + 1) { ' '.code.toByte() })
        assertNull(CanvasStage.load(cache, oversizedId))

        // Запись свыше MAX_STAGED_FILES чистит лишние файлы ПОСЛЕ записи, сохраняя новый артефакт.
        val pruneCache = tmp.newFolder("cache-post-prune")
        val baseNow = 2_100_000_000_000L
        var lastId = ""
        repeat(CanvasStage.MAX_STAGED_FILES + 4) { idx ->
            val item = CanvasStage.stage(pruneCache, "html", "<p>$idx</p>", nowMs = baseNow + idx * 1000L)
            assertNotNull(item)
            lastId = item!!.id
        }
        val remaining = CanvasStage.stageDir(pruneCache).listFiles()?.filter { it.name.endsWith(".json") }.orEmpty()
        assertEquals(CanvasStage.MAX_STAGED_FILES, remaining.size)
        assertNotNull(CanvasStage.load(pruneCache, lastId))
    }

    @Test
    fun `CanvasHtmlBuilder emits Mermaid zoom toolbar classDiagram stateDiagram and extended MathML pmatrix sum int lim`() {
        val classMermaid = CanvasHtmlBuilder.buildDocument(
            CanvasStage.StagedCanvas(
                id = "00000000-0000-0000-0000-000000000010",
                kind = "mermaid",
                code = "classDiagram\nclass Animal {\n+String name\n+speak()\n}\nAnimal <|-- Dog",
                title = "Classes",
                dark = false,
                createdAt = 0L,
            ),
        )
        assertTrue(classMermaid.contains("zoomIn"))
        assertTrue(classMermaid.contains("zoomOut"))
        assertTrue(classMermaid.contains("zoomReset"))
        assertTrue(classMermaid.contains("classdiagram"))
        assertTrue(classMermaid.contains("statediagram"))

        val matrixLatex = CanvasHtmlBuilder.buildDocument(
            CanvasStage.StagedCanvas(
                id = "00000000-0000-0000-0000-000000000011",
                kind = "latex",
                code = "\\lim_{n \\to \\infty} \\sum_{i=1}^{n} \\int_{0}^{1} \\begin{pmatrix} a & b \\\\ c & d \\end{pmatrix}",
                title = "Matrix & Calculus",
                dark = true,
                createdAt = 0L,
            ),
        )
        assertTrue(matrixLatex.contains("<mtable"))
        assertTrue(matrixLatex.contains("<munderover") || matrixLatex.contains("<munder"))
        assertTrue(matrixLatex.contains("<msubsup") || matrixLatex.contains("<msub"))
    }

    @Test
    fun `CanvasHtmlBuilder preserves HTML title, localizes Mermaid toolbar, and falls back empty sequenceDiagram`() {
        val fragHtml = CanvasHtmlBuilder.buildDocument(
            CanvasStage.StagedCanvas("00000000-0000-0000-0000-000000000012", "html", "<h1>Hi</h1>", "Demo <Preview>", false, 0L),
        )
        assertTrue(fragHtml.contains("<title>Demo &lt;Preview&gt;</title>"))

        val fullHtmlNoTitle = CanvasHtmlBuilder.buildDocument(
            CanvasStage.StagedCanvas("00000000-0000-0000-0000-000000000013", "html", "<!DOCTYPE html><html><head></head><body>ok</body></html>", "Chart", true, 0L),
        )
        assertTrue(fullHtmlNoTitle.contains("<title>Chart</title>"))

        val fullHtmlWithTitle = CanvasHtmlBuilder.buildDocument(
            CanvasStage.StagedCanvas("00000000-0000-0000-0000-000000000014", "html", "<!DOCTYPE html><html><head><title>Own</title></head><body>ok</body></html>", "Ignored", true, 0L),
        )
        assertTrue(fullHtmlWithTitle.contains("<title>Own</title>"))
        assertFalse(fullHtmlWithTitle.contains("<title>Ignored</title>"))

        val prevLang = com.dsh.core.model.Tr.language
        try {
            com.dsh.core.model.Tr.language = { "ru" }
            val ruMermaid = CanvasHtmlBuilder.buildDocument(
                CanvasStage.StagedCanvas("00000000-0000-0000-0000-000000000015", "mermaid", "sequenceDiagram\n%% empty", "Seq", false, 0L),
            )
            assertTrue(ruMermaid.contains("Исходник"))
            assertTrue(ruMermaid.contains("Диаграмма"))
            assertTrue(ruMermaid.contains("Уменьшить"))
            assertTrue(ruMermaid.contains("Сбросить масштаб"))
            assertTrue(ruMermaid.contains("Увеличить"))
            assertTrue(ruMermaid.contains("aria-pressed=\"false\""))
            assertTrue(ruMermaid.contains("actors.length === 0"))
        } finally {
            com.dsh.core.model.Tr.language = prevLang
        }
    }
}
