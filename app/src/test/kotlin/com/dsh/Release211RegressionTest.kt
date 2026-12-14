package com.dsh

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dsh.core.data.DshDao
import com.dsh.core.data.DshDatabase
import com.dsh.core.data.DshRepository
import com.dsh.core.data.getDirectSessions
import com.dsh.core.data.getResolvedBranchMessages
import com.dsh.core.data.observeActiveBranchByParent
import com.dsh.core.model.AppSettings
import com.dsh.core.model.ArenaComparisonState
import com.dsh.core.model.ArenaSlotState
import com.dsh.core.model.ChatMode
import com.dsh.core.model.DIRECT_HOST_ID
import com.dsh.core.model.HostDescriptor
import com.dsh.core.model.MessageBlock
import com.dsh.core.model.MessageRole
import com.dsh.core.model.ModelCatalogInfo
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
import com.dsh.feature.settings.ModelProviderUi
import com.dsh.feature.settings.logic.ApiKeyVault
import com.dsh.feature.settings.logic.DshUserPrefs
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
class Release211RegressionTest {

    private lateinit var ctx: Context
    private lateinit var db: DshDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        IncognitoStore.clear()
        ctx = ApplicationProvider.getApplicationContext()
        ApiKeyVault.init(ctx)
        ApiKeyVault.clearAll()
        DshUserPrefs.init(ctx)
        tempDir = createTempDirectory("dsh_r211_test").toFile()
        db = Room.inMemoryDatabaseBuilder(ctx, DshDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After
    fun tearDown() {
        IncognitoStore.clear()
        ApiKeyVault.clearAll()
        scope.cancel()
        db.close()
        tempDir.deleteRecursively()
    }

    @Test
    fun `LocalProviderKeySync pushes local DeepSeek key to local Host and never touches remote hosts`() = runBlocking {
        val rpcMethods = mutableListOf<String>()
        val catalogRefreshes = AtomicInteger(0)
        val client = Proxy.newProxyInstance(
            DshClientProtocol::class.java.classLoader,
            arrayOf(DshClientProtocol::class.java),
        ) { _, method, args ->
            when (method.name) {
                "rpcRaw" -> {
                    val rpc = args[1] as String
                    rpcMethods += rpc
                    when (rpc) {
                        "credentials/list" -> RemoteResult.Success("""{"result":{"keys":[]}}""")
                        "settings/list" -> RemoteResult.Success("""{"result":{"providers":[{"id":"deepseek-official","name":"DeepSeek","models":[],"declared":false,"apiKeyRef":"DEEPSEEK_API_KEY","settingsNamespace":"deepseek-official","settingsPath":["providers","deepseek"]}]}}""")
                        else -> RemoteResult.Success("""{"result":{"ok":true,"value":{}}}""")
                    }
                }
                "getModelCatalog" -> {
                    catalogRefreshes.incrementAndGet()
                    RemoteResult.Success(ModelCatalogInfo(emptyList(), emptyList(), ""))
                }
                else -> RemoteResult.Success(Unit)
            }
        } as DshClientProtocol
        val dao = Proxy.newProxyInstance(DshDao::class.java.classLoader, arrayOf(DshDao::class.java)) { _, _, _ -> Unit } as DshDao
        val repo = DshRepository(dao, client, scope)
        val providers = ModelProviders(repo) { _, _ -> true }

        // Remote host must never receive local Android vault secrets.
        val remoteSynced = LocalProviderKeySync.syncToLocalHost(
            hostId = "remote-gateway-1",
            repository = repo,
            modelProviders = providers,
            hasKey = { it == DEEPSEEK_VAULT_REF },
            useKey = { _, block -> block("sk-qa-synthetic-local-only") },
        )
        assertEquals(0, remoteSynced)
        assertTrue(rpcMethods.isEmpty())

        // Subscription token must never be synced as an API key.
        val subSynced = LocalProviderKeySync.syncToLocalHost(
            hostId = HostDescriptor.Local().id,
            repository = repo,
            modelProviders = providers,
            hasKey = { it == DEEPSEEK_VAULT_REF },
            useKey = { _, block -> block("sk-ant-oat01-synthetic-subscription") },
        )
        assertEquals(0, subSynced)

        // Valid DeepSeek API key must sync to local Host and refresh model catalog.
        val localSynced = LocalProviderKeySync.syncToLocalHost(
            hostId = HostDescriptor.Local().id,
            repository = repo,
            modelProviders = providers,
            hasKey = { it == DEEPSEEK_VAULT_REF },
            useKey = { _, block -> block("sk-qa-synthetic-deepseek-key") },
        )
        assertEquals(1, localSynced)
        assertTrue("Expected credentials/set RPC on local Host", rpcMethods.contains("credentials/set"))
        assertTrue("Expected model catalog refresh after sync", catalogRefreshes.get() >= 1)
    }

    @Test
    fun `ModelProviders deleteKey refreshes model catalog after confirmed unset`() = runBlocking {
        val catalogRefreshes = AtomicInteger(0)
        val client = Proxy.newProxyInstance(
            DshClientProtocol::class.java.classLoader,
            arrayOf(DshClientProtocol::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "rpcRaw" -> RemoteResult.Success("""{"result":{"ok":true,"value":{}}}""")
                "getModelCatalog" -> {
                    catalogRefreshes.incrementAndGet()
                    RemoteResult.Success(ModelCatalogInfo(emptyList(), emptyList(), ""))
                }
                else -> error("unexpected: ${method.name}")
            }
        } as DshClientProtocol
        val dao = Proxy.newProxyInstance(DshDao::class.java.classLoader, arrayOf(DshDao::class.java)) { _, _, _ -> Unit } as DshDao
        val repo = DshRepository(dao, client, scope)
        val mp = ModelProviders(repo) { _, _ -> true }
        assertFalse(mp.hasRefreshed)

        val p = ModelProviderUi(
            id = "openai", name = "OpenAI", models = listOf("gpt-4o"), keyRef = "OPENAI_API_KEY",
            keyConfigured = true, settingsNs = "llm-pi-ai", settingsPath = listOf("providers", "openai"),
            baseUrl = "", declared = true, configured = true,
        )
        assertTrue(mp.deleteKey(HostDescriptor.Local().id, p))
        assertTrue("deleteKey must trigger model catalog refresh", catalogRefreshes.get() >= 1)
    }

    @Test
    fun `DirectProfileResolver exposes DeepSeek V4 models and matches exact provider plus model`() {
        ctx.getSharedPreferences("dsh_key_vault", 0).edit()
            .putString("deepseek.last4", "9999").putString("deepseek.enc", "QA-FIXTURE").commit()
        val groups = DirectProfileResolver.availableDirectModelGroups()
        val dsGroup = groups.firstOrNull { it.id == "deepseek-official" }
        assertNotNull("Expected DeepSeek direct group when key is present", dsGroup)
        assertEquals("DeepSeek", dsGroup!!.name)
        val modelIds = dsGroup.models.map { it.id }
        assertTrue("Expected deepseek-flash in Direct catalog", "deepseek-flash" in modelIds)
        assertTrue("Expected deepseek-v4-pro in Direct catalog", "deepseek-v4-pro" in modelIds)
        assertTrue("Expected deepseek-chat in Direct catalog", "deepseek-chat" in modelIds)
        assertTrue("Expected deepseek-reasoner in Direct catalog", "deepseek-reasoner" in modelIds)

        val resolved = DirectProfileResolver.resolveProfile("deepseek-official", "deepseek-v4-pro")
        assertNotNull(resolved)
        assertEquals("deepseek-v4-pro", resolved!!.first.modelId)
    }

    @Test
    fun `IncognitoStore keeps plain visible content and atomically updates Arena slots`() {
        val msg = IncognitoStore.appendMessage(
            role = MessageRole.USER,
            text = "Plain visible prompt",
            blocks = listOf(MessageBlock.Text("Plain visible prompt")),
        )
        assertEquals("Plain visible prompt", msg.content)
        assertFalse("ChatMessage.content must not contain raw JSON envelope", msg.content.trimStart().startsWith("{"))

        IncognitoStore.updateArena(
            ArenaComparisonState(
                prompt = "Compare models",
                slotA = ArenaSlotState(slotId = "A", modelLabel = "M1", providerId = "p1", modelId = "m1"),
                slotB = ArenaSlotState(slotId = "B", modelLabel = "M2", providerId = "p2", modelId = "m2"),
            ),
        )
        IncognitoStore.updateArenaAtomic { cur -> cur?.copy(slotA = cur.slotA.copy(text = "Alpha")) }
        IncognitoStore.updateArenaAtomic { cur -> cur?.copy(slotB = cur.slotB.copy(reasoning = "Thinking B", text = "Beta")) }
        val arena = IncognitoStore.state.value.arenaState
        assertNotNull(arena)
        assertEquals("Alpha", arena!!.slotA.text)
        assertEquals("Thinking B", arena.slotB.reasoning)
        assertEquals("Beta", arena.slotB.text)
    }

    @Test
    fun `DirectChatCoordinator upgrades single-char session title and supports _a assistant branch regeneration`() = runBlocking {
        val workspace = File(tempDir, "ws").apply { mkdirs() }
        val layout = RuntimeLayout(File(tempDir, "rt").apply { mkdirs() }, File(tempDir, "nat").apply { mkdirs() })
        val ui = AppUiState(AppSettings(), workspace, true).apply { chatMode = ChatMode.DIRECT }
        val fakeClient = Proxy.newProxyInstance(
            DshClientProtocol::class.java.classLoader,
            arrayOf(DshClientProtocol::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "observeEvents" -> emptyFlow<Any>()
                else -> RemoteResult.Success(Unit)
            }
        } as DshClientProtocol
        val repo = DshRepository(db.dshDao(), fakeClient, scope)

        val callCount = AtomicInteger(0)
        val http = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val n = callCount.incrementAndGet()
                val body = "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"Step $n\"}}]}\n\n" +
                    "data: {\"choices\":[{\"delta\":{\"content\":\"Answer #$n\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("text/event-stream".toMediaType()))
                    .build()
            })
            .build()
        val chat = DirectChatClient(http)
        val search = WebSearchClient(http)
        val coordinator = DirectChatCoordinator(
            context = ctx,
            repository = repo,
            layout = layout,
            ui = ui,
            scope = scope,
            chatClient = chat,
            searchClient = search,
            deepResearchOrchestrator = DeepResearchOrchestrator(chat, search, SafeWebFetcher(http)),
            imageGenClient = ImageGenClient(http),
            keyAccessor = object : VaultKeyAccessor {
                override suspend fun <T> withFirstKey(refs: List<String>, block: suspend (String) -> T): T? = block("sk-qa-synthetic")
            },
            profileResolver = { _, _ ->
                DirectLlmProfile(
                    id = "deepseek:deepseek-reasoner",
                    providerId = "deepseek-official",
                    displayName = "DeepSeek R1",
                    protocol = DirectLlmProtocol.OPENAI_COMPAT,
                    baseUrl = "https://api.deepseek.com/v1",
                    modelId = "deepseek-reasoner",
                    vaultRef = "deepseek",
                ) to listOf("deepseek")
            },
            searchVaultRefsResolver = { listOf("deepseek") },
            imageTargetResolver = { null },
        )

        // Turn 1: accidental single letter "a".
        coordinator.sendSuspend("a", "deepseek-official", "deepseek-reasoner", emptyList(), workspace)
        val sid = ui.selectedSessionId!!
        assertEquals("a", repo.getDirectSessions().first().single().title)

        // Turn 2: real prompt upgrades the 1-char title automatically.
        coordinator.sendSuspend("Расскажи про архитектуру Compose", "deepseek-official", "deepseek-reasoner", emptyList(), workspace)
        val upgradedTitle = repo.getDirectSessions().first().single().title
        assertTrue("Expected title upgrade from 'a', got '$upgradedTitle'", upgradedTitle.contains("Расскажи"))

        // Regenerating using synthetic "_a" split ID must still link to the real persisted parent turn.
        val resolved1 = repo.getResolvedBranchMessages(DIRECT_HOST_ID, sid, repo.observeActiveBranchByParent(DIRECT_HOST_ID, sid).first())
        val realAssistant = resolved1.last().message
        val splitAssistant = realAssistant.copy(messageId = "${realAssistant.messageId}_a")
        coordinator.regenerateAssistantReply(splitAssistant, "deepseek-official", "deepseek-reasoner", workspace)

        val resolved2 = repo.getResolvedBranchMessages(DIRECT_HOST_ID, sid, repo.observeActiveBranchByParent(DIRECT_HOST_ID, sid).first())
        assertEquals(2, resolved2.last().siblingCount)
        assertTrue(resolved2.last().message.visibleText().contains("Answer #3"))
    }
}
