package com.dsh

import androidx.compose.ui.graphics.Color
import com.dsh.core.model.SessionInfo
import com.dsh.core.protocol.HostJobInfo
import com.dsh.terminal.TermModel
import com.dsh.terminal.TerminalHub
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class Wave5Design2LogicTest {

    @Test
    fun `TermModel masked submit redacts command and excludes block from TerminalHub sharing`() {
        val host = "wave5-test-host"
        val sid = "wave5-test-session"
        val tabId = "tab-secret"
        try {
            val model = TerminalHub.model(host, sid, tabId)
            model.setupLine()
            model.feed("\u001b]133;D;${model.oscNonce};0;/workspace;/root\u0007")

            val secretBlock = model.submit("export API_KEY=sk-live-secret-1234", masked = true)
            assertEquals(TermModel.MASKED_CMD_PLACEHOLDER, secretBlock.cmd)
            assertTrue(secretBlock.hadMaskedInput)
            model.feed("export API_KEY=sk-live-secret-1234\r\npermission denied\r\n\u001b]133;D;${model.oscNonce};1;/workspace;/root\u0007")

            assertNull(TerminalHub.lastFailed(host, sid))
            assertTrue(TerminalHub.recentShareableBlocks(host, sid).isEmpty())

            val publicBlock = model.submit("pnpm test")
            assertEquals("pnpm test", publicBlock.cmd)
            assertFalse(publicBlock.hadMaskedInput)
            model.feed("pnpm test\r\n1 failed\r\n\u001b]133;D;${model.oscNonce};1;/workspace;/root\u0007")

            assertEquals("pnpm test", TerminalHub.lastFailed(host, sid)?.cmd)
            assertEquals(listOf("pnpm test"), TerminalHub.recentShareableBlocks(host, sid).map { it.cmd })
        } finally {
            TerminalHub.drop(host, sid, tabId)
        }
    }

    @Test
    fun `extractLocalDevUrl allows safe loopback dev servers and blocks internal ports and external http`() {
        val blocked = setOf(18080, 18081, 18082)
        assertEquals(
            "http://localhost:5173",
            extractLocalDevUrl("VITE ready in 210 ms -> localhost:5173/", blockedPorts = blocked),
        )
        assertEquals(
            "http://127.0.0.1:3000/app",
            extractLocalDevUrl("Listening on http://127.0.0.1:3000/app.", blockedPorts = blocked),
        )
        assertNull(extractLocalDevUrl("Host on http://127.0.0.1:18080/api", blockedPorts = blocked))
        assertNull(extractLocalDevUrl("Bridge on localhost:18081", blockedPorts = blocked))
        assertNull(extractLocalDevUrl("Proxy on http://127.0.0.1:18082", blockedPorts = blocked))
        assertNull(extractLocalDevUrl("http://192.168.1.5:5173/index.html", blockedPorts = blocked))
        assertNull(extractLocalDevUrl("https://evil-localhost:5173/index.html", blockedPorts = blocked))
        assertNull(extractLocalDevUrl("https://foo.localhost:5173/index.html", blockedPorts = blocked))
        assertNull(extractLocalDevUrl("no urls here", blockedPorts = blocked))
    }

    @Test
    fun `parseProgressFraction and formatTaskElapsed handle valid and invalid inputs`() {
        assertEquals(12f / 18f, parseProgressFraction("12 из 18")!!, 0.0001f)
        assertEquals(0.5f, parseProgressFraction("3/6")!!, 0.0001f)
        assertEquals(0.67f, parseProgressFraction("67%")!!, 0.0001f)
        assertNull(parseProgressFraction("0/0"))
        assertNull(parseProgressFraction(""))
        assertNull(parseProgressFraction("running"))

        assertEquals("02:18", formatTaskElapsed(1_000L, 139_000L, 200_000L))
        assertEquals("1:01:05", formatTaskElapsed(0L + 1_000L, 3_666_000L, 4_000_000L))
        assertEquals("", formatTaskElapsed(0L, null, 10_000L))
    }

    @Test
    fun `buildBackgroundTaskItems aggregates sessions automations dev servers and shell jobs`() {
        val blocked = setOf(18080)
        val jobs = listOf(
            HostJobInfo("j1", "shell", "pnpm dev", null, "running", null, "http://localhost:5173", 1_000L, null),
            HostJobInfo("j2", "shell", "host-internal", null, "running", "50%", "http://127.0.0.1:18080", 2_000L, null),
            HostJobInfo("j3", "build", "gradle check", null, "completed", "100%", "exit 0", 1_000L, 61_000L),
        )
        val sessions = listOf(
            SessionInfo("local", "s1", "Refactor terminal", workspacePath = "/ws", status = "running", updatedAt = 5_000L),
        )
        val items = buildBackgroundTaskItems(
            hostJobs = jobs,
            runningSessions = sessions,
            activeAutomations = listOf("a1" to "Nightly checks"),
            workspaceLabel = "dsh",
            blockedPorts = blocked,
            nowMs = 65_000L,
        )
        assertEquals(5, items.size)
        val dev = items.first { it.id == "job:j1" }
        assertEquals(BackgroundTaskKind.DEV_SERVER, dev.kind)
        assertEquals("http://localhost:5173", dev.devServerUrl)

        val internalJob = items.first { it.id == "job:j2" }
        assertEquals(BackgroundTaskKind.SHELL_JOB, internalJob.kind)
        assertNull(internalJob.devServerUrl)
        assertEquals(0.5f, internalJob.progressFraction!!, 0.0001f)

        val done = items.first { it.id == "job:j3" }
        assertFalse(done.active)
        assertEquals("01:00", done.elapsedText)
    }

    @Test
    fun `BrowserDevTools parses computed fontSize and color while preserving UTF-8 limit and closure isolation`() {
        val script = BrowserDevTools.bootstrapScript("w5_nonce")
        assertTrue(script.contains("getComputedStyle"))
        assertFalse(script.contains("window.port"))
        assertFalse(script.contains("addJavascriptInterface"))

        val state = DevToolsState()
        BrowserDevTools.handlePortMessage(
            """{"type":"inspect","selector":"button.primary","tag":"button","outerHtml":"<button>Go</button>","x":10,"y":20,"w":120,"h":52,"vw":390,"vh":844,"fontSize":"15px","color":"rgb(29, 75, 250)"}""",
            state,
        )
        val elem = state.inspectedElement
        assertNotNull(elem)
        assertEquals("15px", elem!!.fontSize)
        assertEquals("rgb(29, 75, 250)", elem.color)
        assertTrue(elem.outerHtml.toByteArray(StandardCharsets.UTF_8).size <= BrowserDevTools.MAX_OUTER_HTML_BYTES)

        assertEquals(Color(29, 75, 250), parseCssColorOrNull("rgb(29, 75, 250)"))
        assertEquals(Color(0xFF1D4BFA), parseCssColorOrNull("#1D4BFA"))
        assertNull(parseCssColorOrNull("not-a-color"))
    }
}
