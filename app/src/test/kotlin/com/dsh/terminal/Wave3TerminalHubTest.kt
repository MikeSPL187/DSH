package com.dsh.terminal

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.dsh.core.data.DshDao
import com.dsh.core.data.DshRepository
import com.dsh.core.protocol.DshClientProtocol
import com.dsh.core.protocol.RemoteResult
import com.dsh.core.protocol.TerminalConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Регрессионные тесты Wave 3.4: process-scoped TerminalHub, JSON TermHistory и фильтр секретов. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Wave3TerminalHubTest {

    private lateinit var app: Application
    private lateinit var appScope: CoroutineScope

    private class FakeTerminalConnection : TerminalConnection {
        val stream = MutableSharedFlow<String>(replay = 8, extraBufferCapacity = 64)
        val written = CopyOnWriteArrayList<String>()
        val resizes = CopyOnWriteArrayList<Pair<Int, Int>>()
        val closed = AtomicBoolean(false)

        override val frames: Flow<String> = stream
        override fun write(data: String): Boolean { written += data; return true }
        override fun resize(cols: Int, rows: Int) { resizes += cols to rows }
        override fun close() { closed.set(true) }
    }

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        app.getSharedPreferences("dsh_terminal", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        TermHistory.resetForTest()
        TerminalHub.dropSession("local-host", "s-term-1")
        TerminalHub.dropSession("local-host", "s-term-2")
    }

    @After
    fun tearDown() {
        TerminalHub.dropSession("local-host", "s-term-1")
        TerminalHub.dropSession("local-host", "s-term-2")
        TermHistory.resetForTest()
        appScope.cancel()
    }

    private suspend fun pumpUntil(done: () -> Boolean) = withTimeout(5_000) {
        while (!done()) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            delay(10)
        }
    }

    private fun fakeRepo(openBlock: () -> RemoteResult<TerminalConnection>): DshRepository {
        val client = Proxy.newProxyInstance(
            DshClientProtocol::class.java.classLoader,
            arrayOf(DshClientProtocol::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "openTerminal" -> openBlock()
                "closeTerminal" -> RemoteResult.Success(true)
                else -> error("Unexpected call ${method.name}")
            }
        } as DshClientProtocol
        val dao = Proxy.newProxyInstance(
            DshDao::class.java.classLoader,
            arrayOf(DshDao::class.java),
        ) { _, _, _ -> Unit } as DshDao
        return DshRepository(dao, client, appScope)
    }

    @Test
    fun `terminal hub keeps collecting on appScope after UI leaves and updates anyLive and echoEnabled`() = runBlocking {
        val openCount = AtomicInteger(0)
        val conn = FakeTerminalConnection()
        val repo = fakeRepo {
            openCount.incrementAndGet()
            RemoteResult.Success(conn)
        }

        val stateFlow = TerminalHub.stateFlow("local-host", "s-term-1", "main")
        TerminalHub.attach(appScope, repo, "local-host", "s-term-1", "main", 80, 24)
        pumpUntil { stateFlow.value.connected }

        // Повторный attach (возврат на экран) при активном collectJob не переподключается:
        TerminalHub.attach(appScope, repo, "local-host", "s-term-1", "main", 80, 24, forceReconnect = false)
        assertEquals(1, openCount.get())

        val model = TerminalHub.model("local-host", "s-term-1", "main")
        conn.stream.emit("""{"type":"snapshot","writable":true,"echo":true,"screen":"user@phone:~# "}""")
        pumpUntil { stateFlow.value.writable && model.setupSent }
        assertTrue(conn.written.any { it.contains(model.oscNonce) })

        // Завершаем setup с валидным nonce:
        conn.stream.emit("""{"type":"output","data":"\u001b]133;D;${model.oscNonce};0;/root;/root\u0007"}""")
        pumpUntil { model.integrated }

        // Запускаем команду — anyLive() становится true:
        model.submit("sudo id")
        assertTrue(TerminalHub.anyLive())

        // Передаём состояние echo=false через фрейм state — maskInput включается:
        conn.stream.emit("""{"type":"state","writable":true,"echo":false}""")
        pumpUntil { !model.echoEnabled }
        assertTrue(model.maskInput)

        // Даже без активного экрана поток на appScope принимает вывод и завершает anyLive():
        conn.stream.emit("""{"type":"output","data":"sudo id\r\nuid=0(root)\r\n\u001b]133;D;${model.oscNonce};0;/root;/root\u0007"}""")
        pumpUntil { !TerminalHub.anyLive() }
        assertEquals(BlockState.Ok, model.blocks.last().state)
        assertEquals("uid=0(root)", model.blocks.last().out.plain())

        // resize и dropSession:
        TerminalHub.resizeSession("local-host", "s-term-1", 100, 40)
        assertEquals(listOf(100 to 40), conn.resizes)

        TerminalHub.dropSession("local-host", "s-term-1")
        assertTrue(conn.closed.get())
        assertFalse(TerminalHub.isConnected("local-host", "s-term-1", "main"))
    }

    @Test
    fun `terminal hub reports failed state when openTerminal fails and reconnects on forceReconnect`() = runBlocking {
        val openCount = AtomicInteger(0)
        val conn = FakeTerminalConnection()
        val repo = fakeRepo {
            if (openCount.incrementAndGet() == 1) {
                RemoteResult.Failure("dsh/err", "offline")
            } else {
                RemoteResult.Success(conn)
            }
        }
        val stateFlow = TerminalHub.stateFlow("local-host", "s-term-2", "tab1")
        TerminalHub.attach(appScope, repo, "local-host", "s-term-2", "tab1", 80, 24)
        pumpUntil { stateFlow.value.failed }
        assertFalse(stateFlow.value.connected)

        TerminalHub.attach(appScope, repo, "local-host", "s-term-2", "tab1", 80, 24, forceReconnect = true)
        pumpUntil { stateFlow.value.connected && !stateFlow.value.failed }
        assertEquals(2, openCount.get())
    }

    @Test
    fun `empty snapshot on new tab sends setupLine on initial prompt without false Live block (DSH-195)`() = runBlocking {
        val conn = FakeTerminalConnection()
        val repo = fakeRepo { RemoteResult.Success(conn) }

        val stateFlow = TerminalHub.stateFlow("local-host", "s-term-1", "new-tab")
        val model = TerminalHub.model("local-host", "s-term-1", "new-tab")
        TerminalHub.attach(appScope, repo, "local-host", "s-term-1", "new-tab", 80, 24)
        pumpUntil { stateFlow.value.connected }

        // Новая вкладка: bash ещё не вывел промт, screen пустой.
        conn.stream.emit("""{"type":"snapshot","writable":true,"echo":true,"screen":""}""")
        pumpUntil { stateFlow.value.writable }
        assertTrue("Empty snapshot must not create a false Live block", model.blocks.isEmpty())
        assertFalse("anyLive() must stay false on an empty new tab", TerminalHub.anyLive())
        assertFalse("setupLine() waits until shell prompt appears", model.setupSent)

        // Приходит стартовый промт bash: setupLine отправляется, экран остаётся чистым, anyLive() == false.
        conn.stream.emit("""{"type":"output","data":"root@vm:/workspace# "}""")
        pumpUntil { model.setupSent }
        assertTrue("Initial prompt must not pollute blocks", model.blocks.isEmpty())
        assertFalse("anyLive() must stay false after initial prompt", TerminalHub.anyLive())
        assertTrue("setupLine with nonce must be written", conn.written.any { it.contains(model.oscNonce) })

        // После OSC 133;D включается shell integration.
        conn.stream.emit("""{"type":"output","data":"\u001b]133;D;${model.oscNonce};0;/workspace;/root\u0007"}""")
        pumpUntil { model.integrated }
        assertFalse(TerminalHub.anyLive())
    }

    @Test
    fun `busy snapshot transitions Live block to Plain and sends setupLine when command returns to prompt (DSH-195)`() = runBlocking {
        val conn = FakeTerminalConnection()
        val repo = fakeRepo { RemoteResult.Success(conn) }

        val stateFlow = TerminalHub.stateFlow("local-host", "s-term-2", "busy-tab")
        val model = TerminalHub.model("local-host", "s-term-2", "busy-tab")
        TerminalHub.attach(appScope, repo, "local-host", "s-term-2", "busy-tab", 80, 24)
        pumpUntil { stateFlow.value.connected }

        // Подключение к занятому терминалу с непустым экраном.
        conn.stream.emit("""{"type":"snapshot","writable":true,"echo":true,"screen":"building project...\r\n"}""")
        pumpUntil { model.live != null }
        assertTrue("Busy snapshot must mark tab live", TerminalHub.anyLive())
        assertFalse("setupLine must not be injected while command is running", model.setupSent)

        // Команда завершилась и оболочка вернула промт: блок становится Plain, anyLive() == false, PTY остаётся живым.
        conn.stream.emit("""{"type":"output","data":"build complete\r\nroot@vm:/workspace# "}""")
        pumpUntil { model.setupSent && !TerminalHub.anyLive() }
        assertEquals(1, model.blocks.size)
        assertEquals(BlockState.Plain, model.blocks.single().state)
        assertTrue(model.blocks.single().out.plain().contains("build complete"))
        assertFalse("PTY is still alive, tab must not be marked closed", stateFlow.value.closed)
        assertTrue(conn.written.any { it.contains(model.oscNonce) })
    }

    @Test
    fun `term history stores multiline commands as bounded JSON and migrates legacy key while scrubbing secrets`() = runBlocking {
        val prefs = app.getSharedPreferences("dsh_terminal", android.content.Context.MODE_PRIVATE)
        prefs.edit()
            .putString(
                "history",
                listOf(
                    "git status",
                    "export OPENAI_API_KEY=sk-1234567890abcdef",
                    " leading-space-secret",
                    "curl https://alice:secret@example.com/api",
                    "ls -la",
                ).joinToString("\n"),
            )
            .commit()

        TermHistory.load(app)
        assertEquals(listOf("git status", "ls -la"), TermHistory.items.toList())
        // Старый ключ удалён, новый JSON записан:
        assertNull(prefs.getString("history", null))
        val savedJson = prefs.getString("history_json", null)
        assertTrue(savedJson != null && savedJson.startsWith("["))

        // Многострочная команда сохраняется целиком и восстанавливается без разрыва по '\n':
        val multiline = "echo line1\necho line2"
        TermHistory.add(app, multiline, scope = appScope)
        // Запрещённые команды не попадают в историю:
        TermHistory.add(app, " secret_cmd", scope = appScope)
        TermHistory.add(app, "my-secret-pass", scope = appScope, isStdin = true)
        TermHistory.add(app, "hidden-echo", scope = appScope, echoEnabled = false)
        TermHistory.add(app, "export TOKEN=ghp_1234567890abcdef", scope = appScope)
        pumpUntil { TermHistory.loadFromPrefs(app).contains(multiline) }

        TermHistory.resetForTest()
        TermHistory.load(app)
        assertEquals(listOf("git status", "ls -la", multiline), TermHistory.items.toList())
    }

    @Test
    fun `term history secret filter blocks credentials while allowing safe commands`() {
        assertFalse(TermHistory.shouldRecord("", isStdin = false, echoEnabled = true))
        assertFalse(TermHistory.shouldRecord("   ", isStdin = false, echoEnabled = true))
        assertFalse(TermHistory.shouldRecord(" echo hi", isStdin = false, echoEnabled = true))
        assertFalse(TermHistory.shouldRecord("ls", isStdin = true, echoEnabled = true))
        assertFalse(TermHistory.shouldRecord("ls", isStdin = false, echoEnabled = false))
        assertFalse(TermHistory.shouldRecord("export DEEPSEEK_KEY=sk-live123456"))
        assertFalse(TermHistory.shouldRecord("git clone https://user:pass123@github.com/org/repo.git"))
        assertFalse(TermHistory.shouldRecord("curl -H 'Authorization: Bearer mytoken1234' https://api.test"))
        assertFalse(TermHistory.shouldRecord("cli --password=hunter2"))
        assertFalse(TermHistory.shouldRecord("cli --token secret_val"))
        assertFalse(TermHistory.shouldRecord("echo mypass | sudo -S apt update"))
        assertFalse(TermHistory.shouldRecord("mysql -u root -pMySecret"))
        assertFalse(TermHistory.shouldRecord("password=12345 ./run.sh"))

        assertTrue(TermHistory.shouldRecord("git status"))
        assertTrue(TermHistory.shouldRecord("mkdir -p build/output"))
        assertTrue(TermHistory.shouldRecord("ssh -p 2222 user@host"))
        assertTrue(TermHistory.shouldRecord("echo 'disk-info'"))
    }

    @Test
    fun `terminal hub caches standalone session per workspace and clears on dropSession, and TermLines is thread-safe`() {
        TerminalHub.setStandaloneSession("local-host", "/workspace/app", "s-term-1")
        assertEquals("s-term-1", TerminalHub.standaloneSession("local-host", "/workspace/app"))
        assertNull(TerminalHub.standaloneSession("local-host", "/workspace/other"))
        TerminalHub.dropSession("local-host", "s-term-1")
        assertNull(TerminalHub.standaloneSession("local-host", "/workspace/app"))

        TerminalHub.setFontSize(13.75f)
        assertEquals(13.75f, TerminalHub.fontSize(12.0f), 0.001f)

        val lines = TermLines(maxLines = 64)
        val failed = AtomicBoolean(false)
        val writer = Thread {
            runCatching {
                for (i in 1..400) {
                    "line-$i".forEach { lines.put(it) }
                    lines.lf()
                    if (i % 50 == 0) lines.eraseLine(0)
                }
            }.onFailure { failed.set(true) }
        }
        val reader = Thread {
            runCatching {
                repeat(400) {
                    lines.plain()
                    lines.lineSnapshots()
                    lines.tailSnapshots(20)
                }
            }.onFailure { failed.set(true) }
        }
        writer.start()
        reader.start()
        writer.join(5_000)
        reader.join(5_000)
        assertFalse("Concurrent TermLines access must not throw", failed.get())
    }
}
