package com.dsh

import com.dsh.ai.CommitMessageWriter
import com.dsh.feature.chat.ChatAttachment
import com.dsh.feature.chat.VoiceVad
import com.dsh.terminal.BlockState
import com.dsh.terminal.TermModel
import com.dsh.terminal.TermPaste
import com.dsh.terminal.TerminalHub
import com.dsh.terminal.looksIdle
import com.dsh.voice.DuplexVoiceController
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.EOFException

/**
 * Unit-тесты Wave 5.7 для `app/`:
 * - CommitMessageWriter.clean (многострочные коммиты и markdown-ограждения)
 * - VoiceVad защита от отрицательных длин AudioRecord.read
 * - TermPaste многострочная вставка, TermModel.submit, looksIdle и изоляция @terminal
 * - UserQuestionDialog уникальные ключи `q_$index`
 * - ChatRoute.extractBtwPrompt до прикрепления вложений
 * - DshApplication.isOkHttpWebSocketEof фильтрация потоков и стеков OkHttp WebSocket
 */
class Wave57AppTests {

    // ── 1. CommitMessageWriter.clean ─────────────────────────────────────────

    @Test
    fun commitMessageCleanPreservesMultilineAndInnerBackticks() {
        val raw = "```text\nfeat(app): decompose MainAppHost\n\n- keep ```code``` intact\n- fix strict mode\n```"
        assertEquals(
            "feat(app): decompose MainAppHost\n\n- keep ```code``` intact\n- fix strict mode",
            CommitMessageWriter.clean(raw),
        )
    }

    @Test
    fun commitMessageCleanHandlesUnclosedLeadingFenceWithoutTruncatingBody() {
        val raw = "```markdown\nfix: preserve body\n\nMentions ```inline``` without closing fence"
        assertEquals(
            "fix: preserve body\n\nMentions ```inline``` without closing fence",
            CommitMessageWriter.clean(raw),
        )
    }

    @Test
    fun commitMessageCleanHandlesSingleLineFenceAndFourBacktickFence() {
        assertEquals("fix: single line fence", CommitMessageWriter.clean("```fix: single line fence```"))
        val fourTick = "````md\nTitle\n\n```kotlin\nval x = 1\n```\n````"
        assertEquals("Title\n\n```kotlin\nval x = 1\n```", CommitMessageWriter.clean(fourTick))
        assertNull(CommitMessageWriter.clean("```\n```"))
    }

    // ── 2. VoiceVad negative length guard ────────────────────────────────────

    @Test
    fun duplexVadGuardRejectsNegativeAudioRecordErrorCodes() {
        val vad = VoiceVad(sampleRate = 16_000, frameMs = 20)
        val buf = ByteArray(vad.frameBytes)

        val errInvalidOp = DuplexVoiceController.safeProcessPcm16(vad, buf, length = -3, ttsPlaying = true)
        assertFalse(errInvalidOp.speechActive)
        assertFalse(errInvalidOp.bargeInTriggered)
        assertEquals(0.0, errInvalidOp.rms, 1e-9)

        val errBadValue = DuplexVoiceController.safeProcessPcm16(vad, buf, length = -2, ttsPlaying = false)
        assertFalse(errBadValue.speechActive)

        val zeroLen = DuplexVoiceController.safeProcessPcm16(vad, buf, length = 0, ttsPlaying = false)
        assertFalse(zeroLen.speechActive)
    }

    // ── 3. TermPaste multiline, TermModel.submit, looksIdle, @terminal ───────

    @Test
    fun termPasteNormalizesAllNewlinesAndBuildsPtyPayload() {
        assertTrue(TermPaste.needsConfirm("echo a\necho b"))
        assertTrue(TermPaste.needsConfirm("echo a\r\necho b"))
        assertTrue(TermPaste.needsConfirm("echo a\u2028echo b"))
        assertTrue(TermPaste.needsConfirm("echo a\u2029echo b"))
        assertTrue(TermPaste.needsConfirm("echo a\u0085echo b"))
        assertFalse(TermPaste.needsConfirm("echo single\n"))
        assertEquals(listOf("echo a", "echo b"), TermPaste.lines("echo a\r\necho b\r\n"))
        assertEquals(emptyList<String>(), TermPaste.lines("\n\r\n"))
        assertEquals("echo a\recho b\r", TermPaste.toPtyPayload("echo a\r\necho b\n"))
    }

    @Test
    fun termModelSubmitMultilineSkipsUpfrontEchoWithoutDroppingOutput() {
        val nonce = "a1b2c3d4e5f60708a1b2c3d4"
        val model = TermModel("tab-ml", clock = { 1000L }, oscNonce = nonce)
        model.setupLine()
        model.feed("\u001b]133;D;$nonce;0;/r;/r\u0007")

        val blk = model.submit("echo 1\r\necho 2\n")
        assertEquals("echo 1\necho 2", blk.cmd)
        // Эмуляция немедленного эха двух строк ядром PTY перед выводом команды:
        model.feed("echo 1\r\necho 2\r\n1\r\n2\r\n\u001b]133;D;$nonce;0;/r;/r\u0007")
        assertEquals(BlockState.Ok, blk.state)
        assertEquals("1\n2", blk.out.plain())
    }

    @Test
    fun looksIdleRejectsBlankScreenAndProgressBars() {
        assertFalse(looksIdle(""))
        assertFalse(looksIdle("   \r\n  "))
        assertFalse(looksIdle("Downloading 45%"))
        assertFalse(looksIdle("<div>hello</div>"))
        assertTrue(looksIdle("user@host:~\$ "))
        assertTrue(looksIdle("root@vm:/# "))
        assertTrue(looksIdle("user@mac ~ % "))
    }

    @Test
    fun terminalHubLastFailedIsolatesSessionsAndExcludesMaskedOrSecretBlocks() {
        val nonce = "a1b2c3d4e5f60708a1b2c3d4"
        try {
            val m1 = TerminalHub.model("h1", "s1", "t1")
            TerminalHub.setActive("h1", "s1", "t1")
            m1.setupLine()
            m1.feed("\u001b]133;D;$nonce;0;/r;/r\u0007")

            // Обычная ошибка — доступна для @terminal в своей сессии.
            val okErr = m1.submit("make build")
            m1.feed("make build\r\ncompile error\r\n\u001b]133;D;$nonce;2;/r;/r\u0007")
            assertEquals(BlockState.Err, okErr.state)

            // Ошибка с паролем/маскировкой — НЕ должна утекать в @terminal.
            val secretErr = m1.submit("sudo deploy")
            m1.feed("sudo deploy\r\n[sudo] password for root: ")
            m1.markStdinSubmitted()
            m1.feed("\r\nAuthentication failure\r\n\u001b]133;D;$nonce;1;/r;/r\u0007")
            assertTrue(secretErr.hadMaskedInput)

            // Ошибка с токеном в команде — тоже НЕ должна утекать в @terminal.
            m1.submit("curl -H 'Authorization: Bearer sk-secret999999' https://api.test")
            m1.feed("curl\r\n401\r\n\u001b]133;D;$nonce;22;/r;/r\u0007")

            val picked = TerminalHub.lastFailed("h1", "s1")
            assertNotNull(picked)
            assertEquals("make build", picked!!.cmd)
            // Чужая сессия не видит ошибки s1:
            assertNull(TerminalHub.lastFailed("h1", "s2"))
        } finally {
            TerminalHub.dropSession("h1", "s1")
            TerminalHub.dropSession("h1", "s2")
        }
    }

    // ── 4. UserQuestionDialog unique keys `q_$index` ─────────────────────────

    @Test
    fun userQuestionsUseUniqueIndexKeysEvenWhenTitlesOrIdsCollide() {
        val questionsJson = buildJsonArray {
            add(buildJsonObject {
                put("id", "same")
                put("question", "Choose mode")
                put("options", buildJsonArray {
                    add(buildJsonObject { put("label", "Fast") })
                    add(buildJsonObject { put("label", "Deep") })
                })
            })
            add(buildJsonObject {
                put("id", "same")
                put("question", "Choose mode")
                put("options", buildJsonArray {
                    add(buildJsonObject { put("label", "Local") })
                    add(buildJsonObject { put("label", "Cloud") })
                })
            })
            add(buildJsonObject {
                put("id", "")
                put("question", "Notes")
            })
        }
        val parsed = parseUserQuestions(questionsJson)
        assertEquals(listOf("q_0", "q_1", "q_2"), parsed.map { it.key })
        assertNotEquals(parsed[0].key, parsed[1].key)

        val rawAnswers = buildUserQuestionAnswersJson(
            parsed = parsed,
            selection = mapOf("q_0" to setOf("Fast"), "q_1" to setOf("Cloud")),
            custom = mapOf("q_2" to "extra"),
        )
        val root = Json.parseToJsonElement(rawAnswers) as JsonObject
        val answers = root["answers"] as JsonArray
        assertEquals(3, answers.size)
        val a0 = answers[0] as JsonObject
        val a1 = answers[1] as JsonObject
        val a2 = answers[2] as JsonObject
        assertEquals("same", (a0["id"] as JsonPrimitive).content)
        assertEquals(listOf("Fast"), (a0["selected"] as JsonArray).map { (it as JsonPrimitive).content })
        assertEquals("same", (a1["id"] as JsonPrimitive).content)
        assertEquals(listOf("Cloud"), (a1["selected"] as JsonArray).map { (it as JsonPrimitive).content })
        assertEquals("q_2", (a2["id"] as JsonPrimitive).content)
        assertEquals("extra", (a2["custom"] as JsonPrimitive).content)
    }

    // ── 5. ChatRoute /btw extraction before attachments ──────────────────────

    @Test
    fun extractBtwPromptInterceptsBeforeAttachmentPrefix() {
        val attachments = listOf(
            ChatAttachment(displayName = "notes.md", workspaceRelativePath = "proj/notes.md", sizeBytes = 42),
            ChatAttachment(displayName = "shot.png", workspaceRelativePath = "proj/shot.png", sizeBytes = 100),
        )
        assertEquals("что это?", extractBtwPrompt("/btw что это?", attachments))
        assertEquals("как работает?", extractBtwPrompt("@proj/notes.md\n\n/btw как работает?", attachments))
        assertNull(extractBtwPrompt("@proj/notes.md\n\nобычный запрос", attachments))
    }

    // ── 6. DshApplication EOF guard thread/stack filtering ───────────────────

    @Test
    fun eofGuardOnlyCatchesOkHttpWebSocketThreadsOrFrames() {
        val okHttpThread = Thread("OkHttp WebSocket http://127.0.0.1:8080/")
        val mainThread = Thread("main")
        val workerThread = Thread("DefaultDispatcher-worker-1")

        val plainEof = EOFException("socket closed").apply {
            stackTrace = arrayOf(StackTraceElement("com.dsh.SomeStorage", "read", "SomeStorage.kt", 42))
        }
        val wsFrameEof = EOFException("unexpected end of stream").apply {
            stackTrace = arrayOf(
                StackTraceElement("okhttp3.internal.ws.WebSocketReader", "readHeader", "WebSocketReader.kt", 119),
            )
        }
        val otherError = IllegalStateException("bug")

        // OkHttp thread + EOF -> caught
        assertTrue(isOkHttpWebSocketEof(okHttpThread, plainEof))
        // Non-OkHttp thread + okhttp3.internal.ws stack frame + EOF -> caught
        assertTrue(isOkHttpWebSocketEof(workerThread, wsFrameEof))
        // Non-OkHttp thread + non-WS EOF (e.g. Room / file I/O) -> NOT swallowed!
        assertFalse(isOkHttpWebSocketEof(mainThread, plainEof))
        assertFalse(isOkHttpWebSocketEof(workerThread, plainEof))
        // OkHttp thread + non-EOF error -> NOT swallowed!
        assertFalse(isOkHttpWebSocketEof(okHttpThread, otherError))
    }
}
