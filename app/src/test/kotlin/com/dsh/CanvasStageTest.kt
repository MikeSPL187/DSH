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
            CanvasStage.StagedCanvas("00000000-0000-0000-0000-000000000001", "svg", "<svg><script>alert(1)</script></svg>", "Icon", true, 0L),
        )
        assertTrue(svgDoc.contains("color-scheme"))
        assertFalse(svgDoc.contains("</script><script>alert(1)"))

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
}
