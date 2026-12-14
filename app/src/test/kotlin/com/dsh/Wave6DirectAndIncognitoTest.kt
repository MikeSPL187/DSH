package com.dsh

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dsh.core.data.DshDatabase
import com.dsh.core.data.DshRepository
import com.dsh.core.data.getAllSessionMessagesOnce
import com.dsh.core.data.getDirectSessions
import com.dsh.core.data.getResolvedBranchMessages
import com.dsh.core.data.observeActiveBranchByParent
import com.dsh.core.data.searchOfflineMessages
import com.dsh.core.model.AppSettings
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.ChatMode
import com.dsh.core.model.DIRECT_HOST_ID
import com.dsh.core.model.HostDescriptor
import com.dsh.core.model.INCOGNITO_HOST_ID
import com.dsh.core.model.MessageBlock
import com.dsh.core.model.MessageRole
import com.dsh.core.model.QuotedReply
import com.dsh.core.model.SessionInfo
import com.dsh.core.model.Wave6CardCodec
import com.dsh.core.model.resolvedBlocks
import com.dsh.core.model.visibleText
import com.dsh.core.protocol.DeepResearchOrchestrator
import com.dsh.core.protocol.DirectChatClient
import com.dsh.core.protocol.DirectLlmProfile
import com.dsh.core.protocol.DirectLlmProtocol
import com.dsh.core.protocol.DshClientProtocol
import com.dsh.core.protocol.ImageGenClient
import com.dsh.core.protocol.RemoteResult
import com.dsh.core.protocol.SafeWebFetcher
import com.dsh.core.protocol.WebSearchClient
import com.dsh.feature.chat.ChatAttachment
import com.dsh.runtime.host.HostRuntimeManager
import com.dsh.runtime.host.RuntimeLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Wave6DirectAndIncognitoTest {

    private lateinit var ctx: Context
    private lateinit var db: DshDatabase
    private lateinit var repoScope: CoroutineScope
    private lateinit var repo: DshRepository
    private lateinit var tempDir: File
    private lateinit var layout: RuntimeLayout
    private var lastCreatedSessionTitle: String? = null

    @Before
    fun setUp() {
        IncognitoStore.clear()
        ctx = ApplicationProvider.getApplicationContext()
        tempDir = createTempDirectory("dsh_wave6_direct_test").toFile()
        layout = RuntimeLayout(File(tempDir, "runtime").apply { mkdirs() }, File(tempDir, "native").apply { mkdirs() })
        db = Room.inMemoryDatabaseBuilder(ctx, DshDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val fakeClient = Proxy.newProxyInstance(
            DshClientProtocol::class.java.classLoader,
            arrayOf(DshClientProtocol::class.java),
        ) { _, method, args ->
            when (method.name) {
                "createSession" -> {
                    val hostId = args?.getOrNull(0) as? String ?: HostDescriptor.Local().id
                    val title = args?.getOrNull(1) as? String ?: "Agent session"
                    lastCreatedSessionTitle = title
                    RemoteResult.Success(
                        SessionInfo(
                            hostId = hostId,
                            sessionId = "host-escalated-1",
                            title = title,
                            workspacePath = args?.getOrNull(2) as? String ?: "/workspace/default",
                            status = "idle",
                            updatedAt = System.currentTimeMillis(),
                        ),
                    )
                }
                "toString" -> "FakeDshClientProtocol"
                "hashCode" -> 0
                "equals" -> false
                else -> emptyFlow<Any>()
            }
        } as DshClientProtocol
        repo = DshRepository(db.dshDao(), fakeClient, repoScope)
    }

    @After
    fun tearDown() {
        IncognitoStore.clear()
        repoScope.cancel()
        db.close()
        tempDir.deleteRecursively()
    }

    private fun testProfile(id: String, provider: String, model: String): DirectLlmProfile = DirectLlmProfile(
        id = id,
        providerId = provider,
        displayName = model,
        protocol = DirectLlmProtocol.OPENAI_COMPAT,
        baseUrl = "https://api.example.com/v1/chat/completions",
        modelId = model,
        vaultRef = "OPENAI_API_KEY",
    )

    private fun sseOkHttp(responder: (okhttp3.Request) -> Pair<Int, String>): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val (code, body) = responder(req)
                val mediaType = if (code == 200 && body.contains("data:")) "text/event-stream" else "application/json"
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code == 200) "OK" else "Error")
                    .body(body.toResponseBody(mediaType.toMediaType()))
                    .build()
            })
            .build()

    private fun fixedVaultKey(token: String): VaultKeyAccessor = object : VaultKeyAccessor {
        override suspend fun <T> withFirstKey(refs: List<String>, block: suspend (String) -> T): T? = block(token)
    }

    private fun newCoordinator(ui: AppUiState, client: OkHttpClient): DirectChatCoordinator {
        val chat = DirectChatClient(client)
        val search = WebSearchClient(client)
        val fetcher = SafeWebFetcher(client)
        val img = ImageGenClient(client)
        val turnSeq = AtomicInteger(0)
        return DirectChatCoordinator(
            context = ctx,
            repository = repo,
            layout = layout,
            ui = ui,
            scope = repoScope,
            chatClient = chat,
            searchClient = search,
            deepResearchOrchestrator = DeepResearchOrchestrator(chat, search, fetcher),
            imageGenClient = img,
            keyAccessor = fixedVaultKey("sk-unit-test-token-123456"),
            profileResolver = { p, m ->
                testProfile(
                    id = "${p ?: "openai"}:${m ?: "gpt-4o"}",
                    provider = p ?: "openai",
                    model = m ?: "gpt-4o",
                ) to listOf("OPENAI_API_KEY")
            },
            searchVaultRefsResolver = { listOf("DEEPSEEK_API_KEY") },
            imageTargetResolver = { null },
        )
    }

    @Test
    fun `incognito mode writes zero rows to room or fts or disk and zeroes ram bytes on clear`() = runBlocking {
        val workspace = File(tempDir, "ws").apply { mkdirs() }
        val ui = AppUiState(AppSettings(), workspace, true).apply {
            chatMode = ChatMode.INCOGNITO
        }
        val http = sseOkHttp {
            200 to """
                data: {"choices":[{"delta":{"reasoning_content":"Think in RAM"}}]}

                data: {"choices":[{"delta":{"content":"Zero trace reply"},"finish_reason":"stop"}]}

                data: [DONE]
            """.trimIndent() + "\n\n"
        }
        val coordinator = newCoordinator(ui, http)

        val secretCsv = "account,secret\nAlice,42".toByteArray()
        assertTrue(IncognitoStore.addRamAttachment("secret.csv", "text/csv", secretCsv))
        val ramAtt = IncognitoStore.state.value.attachments.single()
        val storedBytes = ramAtt.bytes

        coordinator.analyzeAttachment(
            ChatAttachment(
                displayName = ramAtt.displayName,
                workspaceRelativePath = "ram://${ramAtt.id}",
                sizeBytes = secretCsv.size.toLong(),
                inMemoryBytes = secretCsv,
            ),
            workspaceDir = workspace,
        )
        coordinator.sendSuspend(
            text = "Analyze secret incognito budget",
            preferredProviderId = "openai",
            preferredModelId = "gpt-4o",
            attachments = emptyList(),
            workspaceDir = workspace,
        )
        // Оба вызова (takeAndClearAttachments внутри sendSuspend и clear) обязаны занулить внутренний буфер в RAM
        assertArrayEquals(ByteArray(storedBytes.size), storedBytes)

        val incState = IncognitoStore.state.value
        assertTrue(IncognitoStore.isActiveWithData())
        assertEquals(3, incState.messages.size)
        assertTrue(incState.messages.all { it.hostId == INCOGNITO_HOST_ID })
        assertTrue(incState.messages.any { it.visibleText().contains("Zero trace reply") })
        val tableCard = incState.messages.first { it.messageId.startsWith("inc_tbl_") }.resolvedBlocks()
            .filterIsInstance<MessageBlock.Card>()
            .firstOrNull { it.kind == Wave6CardCodec.CARD_DATA_TABLE }
        assertNotNull(tableCard)

        // Строгая изоляция: 0 записей в Room, FTS4 и на диске
        assertTrue(repo.getDirectSessions().first().isEmpty())
        assertTrue(repo.getAllSessionMessagesOnce(DIRECT_HOST_ID, IncognitoStore.SESSION_ID).isEmpty())
        assertTrue(repo.getAllSessionMessagesOnce(INCOGNITO_HOST_ID, IncognitoStore.SESSION_ID).isEmpty())
        assertTrue(repo.searchOfflineMessages("incognito OR Zero trace OR Alice").isEmpty())
        assertTrue(workspace.listFiles().orEmpty().isEmpty())

        // Очистка повторно гарантирует пустоту и зануление новых буферов
        assertTrue(IncognitoStore.addRamAttachment("second.csv", "text/csv", "a,b\n1,2".toByteArray()))
        val secondBytes = IncognitoStore.state.value.attachments.single().bytes
        IncognitoStore.clear()
        assertFalse(IncognitoStore.isActiveWithData())
        assertTrue(IncognitoStore.state.value.messages.isEmpty())
        assertArrayEquals(ByteArray(secondBytes.size), secondBytes)
    }

    @Test
    fun `direct chat persists in room under direct host id supports fts and branches`() = runBlocking {
        val workspace = File(tempDir, "ws_direct").apply { mkdirs() }
        val ui = AppUiState(AppSettings(), workspace, true).apply {
            chatMode = ChatMode.DIRECT
        }
        val callNum = AtomicInteger(0)
        val http = sseOkHttp {
            val n = callNum.incrementAndGet()
            200 to """
                data: {"choices":[{"delta":{"content":"Direct branch reply #$n"},"finish_reason":"stop"}]}

                data: [DONE]
            """.trimIndent() + "\n\n"
        }
        val coordinator = newCoordinator(ui, http)

        coordinator.sendSuspend(
            text = "Explain reproducible quantum cryptography",
            preferredProviderId = "openai",
            preferredModelId = "gpt-4o",
            attachments = emptyList(),
            workspaceDir = workspace,
        )

        val sid = ui.selectedSessionId
        assertNotNull(sid)
        assertTrue(sid!!.startsWith("direct-"))

        val directSessions = repo.getDirectSessions().first()
        assertEquals(1, directSessions.size)
        assertEquals(DIRECT_HOST_ID, directSessions.single().hostId)
        assertTrue(directSessions.single().isDirectChat)

        val ftsHits = repo.searchOfflineMessages("quantum")
        assertTrue(ftsHits.any { it.sessionId == sid })

        val initialBranch = repo.getResolvedBranchMessages(DIRECT_HOST_ID, sid)
        val firstAssistant = initialBranch.last().message
        assertEquals("Direct branch reply #1", firstAssistant.visibleText())

        // Генерируем 2-ю и 3-ю ветки ответа ассистента
        coordinator.regenerateAssistantReply(firstAssistant, "openai", "gpt-4o", workspace)
        val branch2Active = repo.observeActiveBranchByParent(DIRECT_HOST_ID, sid).first()
        val resolved2 = repo.getResolvedBranchMessages(DIRECT_HOST_ID, sid, branch2Active)
        val secondAssistant = resolved2.last()
        assertEquals("Direct branch reply #2", secondAssistant.message.visibleText())
        assertEquals(2, secondAssistant.siblingCount)

        coordinator.regenerateAssistantReply(secondAssistant.message, "openai", "gpt-4o", workspace)
        val branch3Active = repo.observeActiveBranchByParent(DIRECT_HOST_ID, sid).first()
        val resolved3 = repo.getResolvedBranchMessages(DIRECT_HOST_ID, sid, branch3Active)
        assertEquals("Direct branch reply #3", resolved3.last().message.visibleText())
        assertEquals(3, resolved3.last().siblingCount)
        assertEquals(2, resolved3.last().branchIndex)

        // Переключаемся обратно на ветку 0 (< 1 / 3 >)
        coordinator.switchBranch(resolved3.last().message.messageId, 0)
        val afterSwitchMap = repo.observeActiveBranchByParent(DIRECT_HOST_ID, sid).first()
        val resolvedAfter = repo.getResolvedBranchMessages(DIRECT_HOST_ID, sid, afterSwitchMap)
        assertEquals("Direct branch reply #1", resolvedAfter.last().message.visibleText())
        assertEquals(0, resolvedAfter.last().branchIndex)
    }

    @Test
    fun `arena runs models in parallel under supervisorScope and persists winner branch`() = runBlocking {
        val workspace = File(tempDir, "ws_arena").apply { mkdirs() }
        val ui = AppUiState(AppSettings(), workspace, true).apply {
            chatMode = ChatMode.DIRECT
        }
        val http = sseOkHttp { req ->
            val raw = okio.Buffer().also { req.body?.writeTo(it) }.readUtf8()
            if (raw.contains("model-a")) {
                401 to """{"error":"bad key on model A"}"""
            } else {
                200 to """
                    data: {"choices":[{"delta":{"content":"Winner answer from Model B"},"finish_reason":"stop"}]}

                    data: [DONE]
                """.trimIndent() + "\n\n"
            }
        }
        val arena = ArenaCoordinator(
            context = ctx,
            repository = repo,
            ui = ui,
            scope = repoScope,
            chatClient = DirectChatClient(http),
            keyAccessor = fixedVaultKey("sk-arena-key-123456"),
            profileResolver = { p, m ->
                testProfile("${p ?: "a"}:${m ?: "m"}", p ?: "a", m ?: "m") to listOf("KEY")
            },
        )

        arena.startComparisonSuspend(
            prompt = "Compare two approaches",
            primaryProviderId = "provA",
            primaryModelId = "model-a",
            primaryLabel = "Model A",
            secondaryProviderId = "provB",
            secondaryModelId = "model-b",
            secondaryLabel = "Model B",
        )

        val state = arena.directArenaStateFlow.value
        assertNotNull(state)
        assertTrue(state!!.slotA.finished)
        assertNotNull(state.slotA.error)
        assertTrue(state.slotB.finished)
        assertEquals("Winner answer from Model B", state.slotB.text)

        arena.selectWinner("B")
        assertNull(arena.directArenaStateFlow.value)

        val sid = ui.selectedSessionId!!
        val activeMap = repo.observeActiveBranchByParent(DIRECT_HOST_ID, sid).first()
        val resolved = repo.getResolvedBranchMessages(DIRECT_HOST_ID, sid, activeMap)
        assertEquals("Winner answer from Model B", resolved.last().message.visibleText())
        assertEquals(2, resolved.last().siblingCount)
    }

    @Test
    fun `escalation scrubs secrets transitions to agent mode and wipes incognito ram`() = runBlocking {
        val workspace = File(tempDir, "ws_esc").apply { mkdirs() }
        val runtimeUi = AppRuntimeUiState(initialOnboarding = false, initialRootfsProgress = 1f to "")
        val ui = AppUiState(AppSettings(), workspace, true).apply {
            chatMode = ChatMode.INCOGNITO
        }

        val leakedToken = "sk-live-secret-abcdef1234567890"
        IncognitoStore.appendMessage(MessageRole.USER, "Fix nginx config using key $leakedToken", quote = QuotedReply("x", "u", "q"))
        IncognitoStore.appendMessage(MessageRole.ASSISTANT, "Authorization: Bearer bearer_token_9988776655")

        val scrubbedPreview = DirectEscalation.buildScrubbedContext(IncognitoStore.state.value.messages)
        assertFalse(scrubbedPreview.contains(leakedToken))
        assertFalse(scrubbedPreview.contains("bearer_token_9988776655"))
        assertTrue(scrubbedPreview.contains("Fix nginx config"))

        val fakeRuntimeInstalled = Proxy.newProxyInstance(
            HostRuntimeManager::class.java.classLoader,
            arrayOf(HostRuntimeManager::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "isRootfsInstalled" -> java.lang.Boolean.TRUE
                "getStatus" -> com.dsh.runtime.host.RuntimeStatus(phase = com.dsh.runtime.host.RuntimePhase.RUNNING)
                "toString" -> "FakeRuntimeManagerInstalled"
                "hashCode" -> 0
                "equals" -> false
                else -> null
            }
        } as HostRuntimeManager

        val outcome = DirectEscalation.escalate(
            ui = ui,
            runtimeUi = runtimeUi,
            repository = repo,
            runtimeManager = fakeRuntimeInstalled,
            workspaceRoot = workspace,
        )

        assertEquals(ChatMode.AGENT, ui.chatMode)
        assertTrue(ui.escalatedToAgent)
        assertEquals("host-escalated-1", outcome.createdSessionId)
        assertEquals("host-escalated-1", ui.selectedSessionId)
        assertFalse(outcome.scrubbedContext.contains(leakedToken))
        assertEquals(outcome.scrubbedContext, ui.pendingComposerText)
        assertFalse(IncognitoStore.isActiveWithData())
        assertTrue(lastCreatedSessionTitle?.contains("Fix nginx config") == true)

        // Когда Linux ещё не установлен: переключает в AGENT, ставит forceRootfsInstall и переносит очищенный контекст
        val uiUninstalled = AppUiState(AppSettings(), workspace, true).apply { chatMode = ChatMode.INCOGNITO }
        val runtimeUiUninstalled = AppRuntimeUiState(initialOnboarding = false, initialRootfsProgress = 0f to "")
        IncognitoStore.appendMessage(MessageRole.USER, "Run pytest with $leakedToken")
        val fakeRuntimeUninstalled = Proxy.newProxyInstance(
            HostRuntimeManager::class.java.classLoader,
            arrayOf(HostRuntimeManager::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "isRootfsInstalled" -> java.lang.Boolean.FALSE
                "toString" -> "FakeRuntimeManagerUninstalled"
                "hashCode" -> 0
                "equals" -> false
                else -> null
            }
        } as HostRuntimeManager

        val uninstalledOutcome = DirectEscalation.escalate(
            ui = uiUninstalled,
            runtimeUi = runtimeUiUninstalled,
            repository = repo,
            runtimeManager = fakeRuntimeUninstalled,
            workspaceRoot = workspace,
        )
        assertEquals(ChatMode.AGENT, uiUninstalled.chatMode)
        assertTrue(runtimeUiUninstalled.forceRootfsInstall)
        assertNull(uninstalledOutcome.createdSessionId)
        assertFalse(uninstalledOutcome.scrubbedContext.contains(leakedToken))
        assertEquals(uninstalledOutcome.scrubbedContext, uiUninstalled.pendingComposerText)
        assertFalse(IncognitoStore.isActiveWithData())
    }

    @Test
    fun `editUserMessageAsBranch creates sibling user branch and streams new reply in direct mode`() = runBlocking {
        val workspace = File(tempDir, "ws_edit_branch").apply { mkdirs() }
        val ui = AppUiState(AppSettings(), workspace, true).apply {
            chatMode = ChatMode.DIRECT
        }
        val callNum = AtomicInteger(0)
        val http = sseOkHttp {
            val n = callNum.incrementAndGet()
            200 to """
                data: {"choices":[{"delta":{"content":"Reply for branch #$n"},"finish_reason":"stop"}]}

                data: [DONE]
            """.trimIndent() + "\n\n"
        }
        val coordinator = newCoordinator(ui, http)
        coordinator.sendSuspend("First prompt", "openai", "gpt-4o", emptyList(), workspace)
        val sid = ui.selectedSessionId!!
        val initialResolved = repo.getResolvedBranchMessages(DIRECT_HOST_ID, sid, repo.observeActiveBranchByParent(DIRECT_HOST_ID, sid).first())
        val firstUser = initialResolved.first { it.message.role == MessageRole.USER }.message

        coordinator.editUserMessageAsBranch(firstUser, "Edited prompt v2", "openai", "gpt-4o", workspace)

        val afterEdit = repo.getResolvedBranchMessages(DIRECT_HOST_ID, sid, repo.observeActiveBranchByParent(DIRECT_HOST_ID, sid).first())
        assertEquals(2, afterEdit.size)
        assertEquals("Edited prompt v2", afterEdit[0].message.visibleText())
        assertEquals(2, afterEdit[0].siblingCount)
        assertEquals(1, afterEdit[0].branchIndex)
        assertEquals("Reply for branch #2", afterEdit[1].message.visibleText())

        // Переключение обратно на ветку 0 возвращает исходный вопрос и первый ответ
        coordinator.switchBranch(afterEdit[0].message.messageId, 0)
        val backToFirst = repo.getResolvedBranchMessages(DIRECT_HOST_ID, sid, repo.observeActiveBranchByParent(DIRECT_HOST_ID, sid).first())
        assertEquals("First prompt", backToFirst[0].message.visibleText())
        assertEquals("Reply for branch #1", backToFirst[1].message.visibleText())
    }

    @Test
    fun `incognito addRamAttachmentReturningId is atomic and appendMessage never duplicates seq`() {
        val id1 = IncognitoStore.addRamAttachmentReturningId("a.csv", "text/csv", "1,2".toByteArray())
        val id2 = IncognitoStore.addRamAttachmentReturningId("b.csv", "text/csv", "3,4".toByteArray())
        assertNotNull(id1)
        assertNotNull(id2)
        assertTrue(id1 != id2)
        assertNull(IncognitoStore.addRamAttachmentReturningId("empty.csv", "text/csv", ByteArray(0)))

        val seqs = java.util.Collections.synchronizedList(mutableListOf<Long>())
        val threads = List(8) { idx ->
            Thread {
                repeat(10) { step ->
                    seqs += IncognitoStore.appendMessage(MessageRole.USER, "m-$idx-$step").seq
                }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(80, seqs.toSet().size)
    }

    @Test
    fun `analyzeAttachment failure creates no phantom session and arena reuses existing user anchor`() = runBlocking {
        val workspace = File(tempDir, "ws_phantom").apply { mkdirs() }
        val ui = AppUiState(AppSettings(), workspace, true).apply { chatMode = ChatMode.DIRECT }
        val capturedBodies = mutableListOf<String>()
        val http = sseOkHttp { req ->
            val raw = okio.Buffer().also { req.body?.writeTo(it) }.readUtf8()
            capturedBodies += raw
            if (raw.contains("model-a")) {
                401 to """{"error":"bad key"}"""
            } else {
                200 to "data: {\"choices\":[{\"delta\":{\"content\":\"Arena reply\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"
            }
        }
        val coordinator = newCoordinator(ui, http)
        coordinator.analyzeAttachment(
            ChatAttachment(displayName = "missing.csv", workspaceRelativePath = "attachments/missing.csv", sizeBytes = 10L),
            workspaceDir = workspace,
        )
        assertNull(ui.selectedSessionId)
        assertTrue(repo.getDirectSessions().first().isEmpty())
        assertNotNull(coordinator.consumeStatusNotice())

        coordinator.sendSuspend("Single user question", "openai", "gpt-4o", emptyList(), workspace)
        val sid = ui.selectedSessionId!!
        val arena = ArenaCoordinator(
            context = ctx,
            repository = repo,
            ui = ui,
            scope = repoScope,
            chatClient = DirectChatClient(http),
            keyAccessor = fixedVaultKey("sk-arena-key-123456"),
            profileResolver = { p, m ->
                testProfile("${p ?: "a"}:${m ?: "m"}", p ?: "a", m ?: "m") to listOf("KEY")
            },
        )
        arena.startComparisonSuspend(
            prompt = "Single user question",
            primaryProviderId = "provA",
            primaryModelId = "model-a",
            primaryLabel = "Model A",
            secondaryProviderId = "provB",
            secondaryModelId = "model-b",
            secondaryLabel = "Model B",
            reuseExistingAnchor = true,
        )
        val allMsgs = repo.getAllSessionMessagesOnce(DIRECT_HOST_ID, sid)
        assertEquals(1, allMsgs.count { it.role == MessageRole.USER })
        assertEquals(ctx.getString(R.string.direct_bad_key), arena.directArenaStateFlow.value?.slotA?.error)
    }

    @Test
    fun `duplex speech reader aborts speaking on early chunk error and voice duplex respects fallback`() {
        val reader = com.dsh.voice.DuplexSpeechReader(ctx)
        val ids = reader.nextUtteranceIds(3)
        // Simulate 3-chunk queued playback where chunk 0 errors before chunk 2 runs
        val field = com.dsh.voice.DuplexSpeechReader::class.java.getDeclaredField("activeLastUtteranceId").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (field.get(reader) as java.util.concurrent.atomic.AtomicReference<String?>).set(ids.last())
        reader.handleUtteranceStarted(ids.first())
        assertTrue(reader.isSpeaking)
        reader.handleUtteranceAborted(ids.first())
        assertFalse(reader.isSpeaking)

        val runtimeUi = AppRuntimeUiState(initialOnboarding = false, initialRootfsProgress = 1f to "")
        val voice = VoiceInput(
            context = ctx,
            runtimeUi = runtimeUi,
            repository = repo,
            hostId = { HostDescriptor.Local().id },
            scope = repoScope,
            recorder = com.dsh.voice.VoiceRecorder(),
            useDirectFallback = { true },
        )
        voice.beginDuplex()
        assertFalse(runtimeUi.voiceDuplexActive)
        assertFalse(runtimeUi.voiceRecording)
        assertEquals(ctx.getString(R.string.voice_service_unavailable), runtimeUi.voiceError)
        voice.dispose()
    }
}
