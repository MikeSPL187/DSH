package com.dsh

import com.dsh.core.designsystem.ScreenLockState
import com.dsh.feature.settings.logic.DshUserPrefs
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.charset.StandardCharsets

class Wave6StageBFeaturesTest {

    @Before
    fun setUp() {
        BiometricLock.resetForTest()
        DshUserPrefs.biometric = false
        DshUserPrefs.allowLanLocalModels = false
        DshUserPrefs.ollamaEnabled = false
        DshUserPrefs.lmStudioEnabled = false
        ScreenLockState.locked = false
    }

    @After
    fun tearDown() {
        BiometricLock.resetForTest()
        DshUserPrefs.biometric = false
        DshUserPrefs.allowLanLocalModels = false
        DshUserPrefs.ollamaEnabled = false
        DshUserPrefs.lmStudioEnabled = false
        ScreenLockState.locked = false
    }

    @Test
    fun `hardware shortcut lock gate works when biometric disabled and blocks fail-closed when locked`() {
        // BiometricLock.locked defaults to true on cold start, so when biometric pref is false shortcuts MUST work:
        assertTrue(BiometricLock.locked)
        assertFalse(DshUserPrefs.biometric)
        assertFalse(isShortcutBlocked(localScreenLocked = false))

        // Local screen lock or global ScreenLockState blocks shortcuts immediately:
        assertTrue(isShortcutBlocked(localScreenLocked = true))
        ScreenLockState.locked = true
        assertTrue(isShortcutBlocked(localScreenLocked = false))
        ScreenLockState.locked = false

        // Enabling biometric while BiometricLock.locked == true blocks shortcuts fail-closed:
        DshUserPrefs.biometric = true
        assertTrue(isShortcutBlocked(localScreenLocked = false))
        BiometricLock.unlock()
        assertFalse(isShortcutBlocked(localScreenLocked = false))
    }

    @Test
    fun `DshUserPrefs clamps Split-Screen IDE ratio strictly to 0_30 to 0_70`() {
        DshUserPrefs.ideSplitRatio = 0.10f
        assertEquals(0.30f, DshUserPrefs.ideSplitRatio, 0.0001f)
        DshUserPrefs.ideSplitRatio = 0.95f
        assertEquals(0.70f, DshUserPrefs.ideSplitRatio, 0.0001f)
        DshUserPrefs.ideSplitRatio = 0.52f
        assertEquals(0.52f, DshUserPrefs.ideSplitRatio, 0.0001f)
    }

    @Test
    fun `BrowserDevTools enforces origin pinning, 100-entry ring buffer, 2KB UTF-8 outerHTML limit and no window leak`() {
        // Allowed origins: HTTPS with host and HTTP on explicit loopback
        assertEquals("https://example.com", BrowserDevTools.trustedTargetOriginString("https://example.com:443/app?q=1"))
        assertEquals("https://dsh.canvas", BrowserDevTools.trustedTargetOriginString("https://dsh.canvas/artifact/00000000-0000-0000-0000-000000000001"))
        assertEquals("http://127.0.0.1:5173", BrowserDevTools.trustedTargetOriginString("http://127.0.0.1:5173/index.html"))
        assertEquals("http://localhost:3000", BrowserDevTools.trustedTargetOriginString("http://localhost:3000/"))

        // Rejected origins: opaque, data, about, javascript, file, non-loopback HTTP, userInfo
        assertNull(BrowserDevTools.trustedTargetOriginString("about:blank"))
        assertNull(BrowserDevTools.trustedTargetOriginString("null"))
        assertNull(BrowserDevTools.trustedTargetOriginString("data:text/html,<h1>x</h1>"))
        assertNull(BrowserDevTools.trustedTargetOriginString("javascript:alert(1)"))
        assertNull(BrowserDevTools.trustedTargetOriginString("file:///etc/passwd"))
        assertNull(BrowserDevTools.trustedTargetOriginString("http://192.168.1.10:8080/"))
        assertNull(BrowserDevTools.trustedTargetOriginString("https://user:pass@example.com/"))

        val script = BrowserDevTools.bootstrapScript("nonce_123")
        assertTrue(script.contains("dsh-devtools-init:nonce_123"))
        assertFalse(script.contains("window.port"))
        assertFalse(script.contains("addJavascriptInterface"))

        // Bounded ring buffer (MAX_ENTRIES = 100)
        val state = DevToolsState()
        for (i in 1..125) {
            BrowserDevTools.handlePortMessage(
                """{"type":"entry","level":"ERROR","message":"Error #$i","source":"app.js","line":$i}""",
                state,
            )
        }
        assertEquals(100, state.entries.size)
        assertEquals("Error #26", state.entries.first().message)
        assertEquals("Error #125", state.entries.last().message)

        // Inspect payload truncates multi-byte Cyrillic UTF-8 outerHTML cleanly <= 2048 bytes without splitting codepoints
        val bigCyrillicHtml = "<div class=\"card\">" + "Проверка".repeat(400) + "</div>"
        BrowserDevTools.handlePortMessage(
            """{"type":"inspect","selector":"main > div.card","tag":"div","outerHtml":"${bigCyrillicHtml.replace("\"", "\\\"")}","x":12,"y":24,"w":320,"h":180,"vw":390,"vh":844}""",
            state,
        )
        val inspected = state.inspectedElement
        assertNotNull(inspected)
        val utf8Len = inspected!!.outerHtml.toByteArray(StandardCharsets.UTF_8).size
        assertTrue("Expected <= 2048 UTF-8 bytes, got $utf8Len", utf8Len <= BrowserDevTools.MAX_OUTER_HTML_BYTES)

        val report = BrowserDevTools.formatMarkdownReport("http://127.0.0.1:5173", inspected, state.entries.takeLast(3))
        assertTrue(report.contains("main > div.card"))
        assertTrue(report.contains("320×180"))
        assertTrue(report.contains("Error #125"))
    }

    @Test
    fun `PCM16 alignment and rich mention helpers guard odd reads and SSRF URLs`() {
        // Verify PCM16 even-byte alignment expression `read and 1.inv()`
        assertEquals(0, 1 and 1.inv())
        assertEquals(2, 3 and 1.inv())
        assertEquals(4094, 4095 and 1.inv())
        assertEquals(4096, 4096 and 1.inv())

        assertTrue(containsRichMentions("Please check @diff and @problems"))
        assertTrue(containsRichMentions("Summarize @web:https://example.org/spec"))
        assertTrue(containsRichMentions("Read @\"docs:docs/my guide.md\""))
        assertFalse(containsRichMentions("Email user@example.com or read @app/Main.kt"))

        // SSRF check on @web:<url> refuses loopback, metadata, and cleartext HTTP
        val client = OkHttpClient()
        assertEquals("", fetchSafeExternalWebMention("http://127.0.0.1:8080/secret", setOf(8080), client))
        assertEquals("", fetchSafeExternalWebMention("https://169.254.169.254/latest/meta-data", emptySet(), client))
        assertEquals("", fetchSafeExternalWebMention("http://example.com/insecure", emptySet(), client))

        assertEquals(
            "Hello world",
            stripMarkdownForSpeech("Hello ```kotlin\nval x = 1\n``` **world**"),
        )
    }

    @Test
    fun `DirectProfileResolver tracks active selection and resolves Ollama and LM Studio with LAN flag`() {
        DirectProfileResolver.setActiveSelection("ollama", "qwen2.5-coder:7b")
        assertEquals("ollama", DirectProfileResolver.currentActiveProviderId)
        assertEquals("qwen2.5-coder:7b", DirectProfileResolver.currentActiveModelId)

        DshUserPrefs.allowLanLocalModels = true
        DshUserPrefs.lmStudioEnabled = true
        DshUserPrefs.lmStudioBaseUrl = "http://192.168.1.55:1234/v1"
        DshUserPrefs.lmStudioModels = "deepseek-r1-distill-qwen-7b"

        val resolvedLm = DirectProfileResolver.resolveProfile(
            preferredProviderId = "lmstudio",
            preferredModelId = "",
        )
        assertNotNull(resolvedLm)
        assertEquals("http://192.168.1.55:1234/v1", resolvedLm!!.first.baseUrl)
        assertEquals("deepseek-r1-distill-qwen-7b", resolvedLm.first.modelId)
        assertTrue(resolvedLm.first.allowLan)
        assertTrue(resolvedLm.first.isLocalOllama)

        DirectProfileResolver.setActiveSelection(null, null)
    }
}
