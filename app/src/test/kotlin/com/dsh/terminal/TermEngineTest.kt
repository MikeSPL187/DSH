package com.dsh.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Блоки из настоящей записи bash в PTY (`bash-session.json`: что отправили → что пришло). */
class TermEngineTest {
    private var now = 0L
    private val testNonce = "a1b2c3d4e5f60708a1b2c3d4"
    private val model = TermModel("t", { now }, oscNonce = testNonce)

    private fun done(code: Int, pwd: String = "/r", home: String = "/r", st: Boolean = false): String =
        if (st) "\u001b]133;D;$testNonce;$code;$pwd;$home\u001b\\" else "\u001b]133;D;$testNonce;$code;$pwd;$home\u0007"

    private fun session(): List<Pair<String, String>> {
        val raw = javaClass.getResource("/terminal/bash-session.json")!!.readText()
        val arr = kotlinx.serialization.json.Json.parseToJsonElement(raw) as kotlinx.serialization.json.JsonArray
        return arr.map {
            val pair = it as kotlinx.serialization.json.JsonArray
            val sent = (pair[0] as kotlinx.serialization.json.JsonPrimitive).content
            val got = (pair[1] as kotlinx.serialization.json.JsonPrimitive).content
                .replace("\u001b]133;D;", "\u001b]133;D;$testNonce;")
            sent to got
        }
    }

    private fun replay() {
        for ((sent, got) in session()) {
            now += 1000
            when {
                sent.isEmpty() -> Unit
                sent.startsWith(" [ -n \"\$BASH_VERSION\"") -> assertEquals(TermModel.setupLineFor(testNonce), model.setupLine())
                sent == "\u0003" -> Unit
                else -> model.submit(sent.removeSuffix("\r"))
            }
            model.feed(got)
        }
    }

    @Test
    fun setupLineIsHiddenAndBlocksGetCodes() {
        replay()
        assertTrue(model.integrated)
        val b = model.blocks
        assertEquals(listOf("echo hello", "ls --color=always /", "nosuchcmd", "cd /tmp", "printf \"a 10%%\\rb 50%%\\r\\033[Kdone\\n\"", "sleep 5", "exit"), b.map { it.cmd })
        assertEquals("hello", b[0].out.plain())
        assertEquals(BlockState.Ok, b[0].state)
        assertEquals(0, b[0].code)
        assertEquals(BlockState.Err, b[2].state)
        assertEquals(127, b[2].code)
        assertTrue(b[2].out.plain().contains("command not found"))
        assertEquals("", b[3].out.plain())
        assertEquals("done", b[4].out.plain())
        assertEquals(130, b[5].code)
        assertEquals("/tmp", model.cwd)
        // приглашение и эхо команд в вывод не попадают
        assertFalse(b.any { it.out.plain().contains("user@phone") })
    }

    @Test
    fun colorsMapToTones() {
        replay()
        val ls = model.blocks[1].out.lines
        val first = ls.first()
        val at = first.first.indexOf("dev")
        assertEquals(Tone.Pr, first.second[at])
        assertTrue(model.blocks[2].out.lines.first().second.all { it == Tone.Plain })
    }

    @Test
    fun cwdUsesTildeForHome() {
        model.setupLine()
        model.feed(done(0, "/root/workspace", "/root"))
        assertEquals("~/workspace", model.cwd)
    }

    @Test
    fun splitEscapeAcrossFrames() {
        model.setupLine()
        model.feed(done(0))
        val blk = model.submit("make")
        model.feed("make\r\n\u001b[3")
        model.feed("1merr\u001b[0m 42%\r\n\u001b]133;")
        assertEquals(42, blk.progress)
        model.feed("D;$testNonce;2;/r;/r\u0007")
        assertEquals(BlockState.Err, blk.state)
        assertEquals("err 42%", blk.out.plain())
        assertEquals(Tone.Err, blk.out.lines[0].second[0])
        assertNull(blk.progress)
    }

    @Test
    fun withoutMarkersBlocksStayPlain() {
        model.setupLine()
        model.feed("$ setup echo\r\n$ ")
        now += TermModel.SETUP_TIMEOUT_MS + 1
        model.checkSetupTimeout()
        val blk = model.submit("ls")
        model.feed("ls\r\na b\r\n$ ")
        assertFalse(model.integrated)
        assertEquals(BlockState.Plain, blk.state)
        assertEquals("a b\n$", blk.out.plain())
    }

    /** Блок с метками: вывод после эха команды идёт в него. */
    private fun liveBlock(): TermBlock {
        model.setupLine()
        model.feed(done(0))
        val blk = model.submit("cat x")
        model.feed("cat x\r\n")
        return blk
    }

    @Test
    fun cursorFarToTheRightDoesNotGrowTheLine() {
        val blk = liveBlock()
        // Курсор на 5 млн колонок вправо (а `ESC [ 2147483647 G` — OutOfMemoryError).
        model.feed("\u001b[5000000Gx\u001b[2147483647Cy\t\t\r\n")
        assertTrue(blk.out.lines.all { it.first.length <= TermLines.MAX_COLS })
    }

    @Test
    fun veryLongLineIsWrappedNotKeptWhole() {
        val blk = liveBlock()
        model.feed("a".repeat(100_000) + "\r\n")
        assertTrue(blk.out.lines.all { it.first.length <= TermLines.MAX_COLS })
        assertEquals(100_000, blk.out.plain().count { it == 'a' })
    }

    @Test
    fun unterminatedOscDoesNotSwallowLaterOutput() {
        val blk = liveBlock()
        model.feed("\u001b]" + "z".repeat(50_000))
        model.feed("\r\nhello\r\n")
        assertTrue(blk.out.plain().endsWith("hello"))
    }

    @Test
    fun forgedOrNoncelessOsc133DIsIgnored() {
        val blk = liveBlock()
        // Подделка без nonce и с чужим nonce из вывода команды:
        model.feed("\u001b]133;D;0;/evil;/root\u0007")
        model.feed("\u001b]133;D;wrongnonce999999;0;/evil;/root\u0007")
        assertEquals(BlockState.Live, blk.state)
        assertEquals("~", model.cwd)
        assertNull(blk.code)

        // Валидный маркер завершает блок штатно:
        model.feed(done(7, "/r/ok", "/r"))
        assertEquals(BlockState.Err, blk.state)
        assertEquals(7, blk.code)
        assertEquals("~/ok", model.cwd)
    }

    @Test
    fun randomNoncePerModelAndNoncelessBeforeSetupIgnored() {
        val a = TermModel("a")
        val b = TermModel("b")
        assertNotEquals(a.oscNonce, b.oscNonce)
        assertTrue(a.oscNonce.length >= 16)

        a.setupLine()
        a.feed("\u001b]133;D;0;/spoof;/root\u0007")
        assertFalse(a.integrated)
        assertNull(a.cwd)
    }

    @Test
    fun strictStParserHandlesSplitStAndEscCsiInterrupt() {
        val blk = liveBlock()
        // ESC [ внутри незакрытого OSC прерывает OSC и не проглатывает '[':
        model.feed("\u001b]0;broken-title\u001b[31mred\u001b[0m\r\n")
        assertEquals("red", blk.out.plain())
        assertEquals(Tone.Err, blk.out.lines[0].second[0])

        // ST (`ESC \`), разорванный на границе двух чанков feed():
        model.feed("\u001b]133;D;$testNonce;0;/r/st;/r\u001b")
        assertEquals(BlockState.Live, blk.state)
        model.feed("\\")
        assertEquals(BlockState.Ok, blk.state)
        assertEquals("~/st", model.cwd)
    }

    @Test
    fun maskInputTracksEchoFlagAndPasswordPromptHeuristic() {
        val blk = liveBlock()
        assertFalse(model.maskInput)

        // 1. Детектор запроса пароля без переключения termios.ECHO:
        model.feed("[sudo] password for user: ")
        assertTrue(model.passwordPrompt)
        assertTrue(model.maskInput)

        // Отправка stdin сбрасывает эвристику:
        model.markStdinSubmitted()
        assertFalse(model.passwordPrompt)
        assertFalse(model.maskInput)

        // Повторный запрос пароля после неудачной попытки:
        model.feed("\r\nSorry, try again.\r\nВведите пароль: ")
        assertTrue(model.passwordPrompt)
        assertTrue(model.maskInput)

        // Завершение с переводом строки обычным текстом сбрасывает эвристику:
        model.feed("\r\nAccess granted\r\n")
        assertFalse(model.passwordPrompt)
        assertFalse(model.maskInput)

        // 2. Явный флаг echoEnabled = false от Host:
        model.echoEnabled = false
        assertTrue(model.maskInput)
        model.feed(done(0))
        // После завершения живого блока echoEnabled и maskInput сразу сбрасываются:
        assertEquals(BlockState.Ok, blk.state)
        assertTrue(model.echoEnabled)
        assertFalse(model.maskInput)

        // 3. Без shell integration (!integrated) echoEnabled = false всё равно маскирует ввод:
        val plain = TermModel("sh", { now }, oscNonce = testNonce)
        plain.submit("passwd")
        assertNull(plain.live)
        plain.echoEnabled = false
        assertTrue(plain.maskInput)
        plain.echoEnabled = true
        assertFalse(plain.maskInput)
    }

    @Test
    fun emptyBusySnapshotDefersLiveBlockUntilOutputAndSetupLineCancelsIt() {
        // DSH-195: пустой snapshot новой вкладки не создаёт ложный Live-блок.
        model.applySnapshot("", idle = false, exited = false)
        assertTrue(model.blocks.isEmpty())
        assertNull(model.live)

        // Управляющий ANSI-кадр (например, bracketed paste или title) до промта не создаёт ложный Live-блок.
        model.feed("\u001b[?2004h\u001b]0;bash\u0007")
        assertTrue(model.blocks.isEmpty())
        assertNull(model.live)

        // Если после пустого snapshot пришёл стартовый промт и вызван setupLine(), awaitingAttachOutput сбрасывается.
        model.setupLine()
        model.feed("setup echo\r\n")
        assertTrue(model.blocks.isEmpty())
        assertNull(model.live)
        model.feed(done(0, "/workspace", "/root"))
        assertTrue(model.integrated)
        assertTrue(model.blocks.isEmpty())
    }

    @Test
    fun busySnapshotLazyAndEagerLiveBlocksFinishToPlainOnPromptReturn() {
        // 1. Пустой snapshot + реальный вывод команды -> лениво создаёт Live, затем finishAttachedLiveBlock -> Plain.
        val lazyModel = TermModel("lazy", { now }, oscNonce = testNonce)
        lazyModel.applySnapshot("", idle = false, exited = false)
        assertNull(lazyModel.live)
        lazyModel.feed("building step 1\r\n")
        assertEquals(1, lazyModel.blocks.size)
        assertEquals(BlockState.Live, lazyModel.blocks.single().state)
        assertTrue(lazyModel.blocks.single().out.plain().contains("building step 1"))
        lazyModel.finishAttachedLiveBlock()
        assertNull(lazyModel.live)
        assertEquals(BlockState.Plain, lazyModel.blocks.single().state)

        // 2. Непустой busy-snapshot -> сразу Live с текстом экрана, затем finishAttachedLiveBlock -> Plain.
        val busyModel = TermModel("busy", { now }, oscNonce = testNonce)
        busyModel.applySnapshot("compiling...\r\n", idle = false, exited = false)
        assertEquals(1, busyModel.blocks.size)
        assertEquals(BlockState.Live, busyModel.blocks.single().state)
        assertEquals("compiling...", busyModel.blocks.single().out.plain())
        busyModel.feed("done\r\nroot@vm:/workspace# ")
        busyModel.finishAttachedLiveBlock()
        assertNull(busyModel.live)
        assertEquals(BlockState.Plain, busyModel.blocks.single().state)
        assertTrue(busyModel.blocks.single().out.plain().contains("done"))
    }
}

/** H-3: память и пересборка вывода терминала ограничены. */
class TermLimitsTest {
    @Test
    fun blocksPerTabAreCapped() {
        val model = TermModel("t", { 0L })
        repeat(TermModel.MAX_BLOCKS + 50) { model.submit("echo $it") }
        assertEquals(TermModel.MAX_BLOCKS, model.blocks.size)
        assertEquals("echo ${TermModel.MAX_BLOCKS + 49}", model.blocks.last().cmd)
    }

    @Test
    fun tailAndLastLineDoNotNeedWholeOutput() {
        val out = TermLines()
        repeat(1000) { out.put('a'); out.lf() }
        "progress 42%".forEach { out.put(it) }
        out.lf()
        assertEquals(10, out.tail(10).size)
        assertEquals("progress 42%", out.lastNonBlank())
        assertEquals(42, TermModel.lastPercent(out))
    }
}
