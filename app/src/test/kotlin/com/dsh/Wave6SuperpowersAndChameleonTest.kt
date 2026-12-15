package com.dsh

import android.app.Application
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import com.dsh.core.model.AppSettings
import com.dsh.core.model.ChatMode
import com.dsh.core.model.SessionInfo
import com.dsh.core.protocol.ForwardedWaterfall
import com.dsh.feature.runtime.OnboardingKey
import com.dsh.feature.runtime.OnboardingProvider
import com.dsh.feature.settings.logic.DshUserPrefs
import com.dsh.tile.DshQuickTileService
import com.dsh.widget.DshQuickWidgetProvider
import androidx.test.core.app.ApplicationProvider
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Wave6SuperpowersAndChameleonTest {

    private lateinit var ctx: Context
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        tempDir = createTempDirectory("dsh_wave6_sp_test").toFile()
        DshUserPrefs.init(ctx)
        DshUserPrefs.biometric = false
        BiometricLock.unlock()
        IncomingShare.pending.value = null
    }

    @After
    fun tearDown() {
        BiometricLock.unlock()
        DshUserPrefs.biometric = false
        DshUserPrefs.ollamaEnabled = false
        IncomingShare.pending.value = null
        tempDir.deleteRecursively()
    }

    @Test
    fun `notification action token rejects bad nonces and live notification hides approval when locked`() {
        val validNonce = NotificationActionToken.token
        assertTrue(NotificationActionToken.verify(validNonce))
        assertFalse(NotificationActionToken.verify("forged-nonce"))
        assertFalse(NotificationActionToken.verify(""))
        assertFalse(NotificationActionToken.verify(null))

        val receiver = NotificationActionReceiver()
        val forgedIntent = Intent(NotificationActionReceiver.ACTION_APPROVE).apply {
            putExtra(NotificationActionReceiver.EXTRA_NONCE, "forged-nonce")
            putExtra(NotificationActionReceiver.EXTRA_HOST_ID, "local-host")
            putExtra(NotificationActionReceiver.EXTRA_EVENT_ID, "ev-1")
        }
        // Не падает и игнорирует без DshApplication/с чужим токеном
        receiver.onReceive(ctx, forgedIntent)

        val km = ctx.getSystemService(KeyguardManager::class.java)
        shadowOf(km).setKeyguardLocked(true)
        val lockedApprove = Intent(NotificationActionReceiver.ACTION_APPROVE).apply {
            putExtra(NotificationActionReceiver.EXTRA_NONCE, validNonce)
            putExtra(NotificationActionReceiver.EXTRA_HOST_ID, "local-host")
            putExtra(NotificationActionReceiver.EXTRA_EVENT_ID, "ev-1")
        }
        receiver.onReceive(ctx, lockedApprove)

        // Проверяем Notification при screenLocked = true vs false
        val nm = ctx.getSystemService(NotificationManager::class.java)
        DshNotifications.showLiveProgress(
            context = ctx,
            hostId = "local-host",
            sessionId = "s-1",
            title = "Sensitive Project",
            statusText = "rm -rf /tmp/sensitive",
            approvalEventId = "ev-1",
            approvalToolName = "Bash",
            screenLocked = true,
        )
        val lockedNotif = shadowOf(nm).getNotification(DshNotifications.PROGRESS_NOTIFICATION_ID)
        assertNotNull(lockedNotif)
        assertTrue(lockedNotif.actions.isNullOrEmpty())

        DshNotifications.showLiveProgress(
            context = ctx,
            hostId = "local-host",
            sessionId = "s-1",
            title = "Sensitive Project",
            statusText = "git status",
            approvalEventId = "ev-2",
            approvalToolName = "Bash",
            screenLocked = false,
        )
        val unlockedNotif = shadowOf(nm).getNotification(DshNotifications.PROGRESS_NOTIFICATION_ID)
        assertNotNull(unlockedNotif)
        assertEquals(2, unlockedNotif.actions.size)
        assertNotNull(unlockedNotif.extras.getCharSequence(androidx.core.app.NotificationCompat.EXTRA_BIG_TEXT))
        val approveActionIntent = shadowOf(unlockedNotif.actions[0].actionIntent).savedIntent
        assertEquals(NotificationActionReceiver.ACTION_APPROVE, approveActionIntent.action)
        assertEquals(validNonce, approveActionIntent.getStringExtra(NotificationActionReceiver.EXTRA_NONCE))

        // Неизвестное имя глифа безопасно деградирует к info вместо NoSuchElementException
        assertEquals(
            com.dsh.core.designsystem.DshGlyphs.Info,
            com.dsh.core.designsystem.DshGlyphs.get("nonexistent_legacy_glyph"),
        )

        DshNotifications.cancelProgress(ctx)
        assertNull(shadowOf(nm).getNotification(DshNotifications.PROGRESS_NOTIFICATION_ID))
    }

    @Test
    fun `resolveLiveProgressState prioritizes approval over question and running and filters automation`() {
        val autoApproval = ForwardedWaterfall("h", "approval/request", "ev-auto", "auto-1", buildJsonObject { })
        val userApproval = ForwardedWaterfall(
            "h",
            "approval/request",
            "ev-user",
            "sess-1",
            buildJsonObject {
                put("toolName", "Bash")
                put("reason", "Run unit tests")
            },
        )
        val question = ForwardedWaterfall("h", "user-questions/request", "q-1", "sess-1", buildJsonObject { })
        val sessions = listOf(SessionInfo(hostId = "h", sessionId = "sess-1", title = "My task"))

        val withApproval = resolveLiveProgressState(
            notificationsEnabled = true,
            activeHostId = "h",
            selectedSessionId = "sess-1",
            runningSessionIds = setOf("sess-1"),
            pendingApprovals = listOf(autoApproval, userApproval),
            pendingQuestions = listOf(question),
            sessions = sessions,
            isAutomationSession = { _, sid -> sid == "auto-1" },
            screenLocked = true,
            defaultRunningTitle = "Running",
            defaultQuestionStatus = "Needs answer",
        )
        assertTrue(withApproval.active)
        assertEquals("ev-user", withApproval.approvalEventId)
        assertEquals("Bash", withApproval.approvalToolName)
        assertTrue(withApproval.screenLocked)

        val withQuestion = resolveLiveProgressState(
            notificationsEnabled = true,
            activeHostId = "h",
            selectedSessionId = "sess-1",
            runningSessionIds = setOf("sess-1"),
            pendingApprovals = emptyList(),
            pendingQuestions = listOf(question),
            sessions = sessions,
            isAutomationSession = { _, _ -> false },
            screenLocked = false,
            defaultRunningTitle = "Running",
            defaultQuestionStatus = "Needs answer",
        )
        assertTrue(withQuestion.active)
        assertNull(withQuestion.approvalEventId)
        assertEquals("Needs answer", withQuestion.statusText)

        val disabled = resolveLiveProgressState(
            notificationsEnabled = false,
            activeHostId = "h",
            selectedSessionId = "sess-1",
            runningSessionIds = setOf("sess-1"),
            pendingApprovals = listOf(userApproval),
            pendingQuestions = emptyList(),
            sessions = sessions,
            isAutomationSession = { _, _ -> false },
            screenLocked = false,
            defaultRunningTitle = "Running",
            defaultQuestionStatus = "Needs answer",
        )
        assertFalse(disabled.active)
    }

    @Test
    fun `incoming shortcuts widget process text and tile reject spoofs and preserve trusted targets`() {
        // Внешний спуфинг без внутреннего токена отклонён
        assertFalse(IncomingShare.fromShortcut(Intent(IncomingShare.ACTION_VOICE), ctx))
        assertNull(IncomingShare.pending.value)
        assertFalse(IncomingShare.fromShortcut(Intent(IncomingShare.ACTION_INCOGNITO), ctx))
        assertFalse(IncomingShare.fromShortcut(Intent(IncomingShare.ACTION_CODE), ctx))

        val trustedToken = IncomingShare.internalToken(ctx)
        assertTrue(
            IncomingShare.fromShortcut(
                Intent(IncomingShare.ACTION_VOICE).putExtra(IncomingShare.EXTRA_INTERNAL_TOKEN, trustedToken),
                ctx,
            ),
        )
        assertEquals(Incoming.Target.VOICE, IncomingShare.pending.value?.target)

        assertTrue(
            IncomingShare.fromShortcut(
                Intent(IncomingShare.ACTION_INCOGNITO).putExtra(IncomingShare.EXTRA_INTERNAL_TOKEN, trustedToken),
                ctx,
            ),
        )
        assertEquals(Incoming.Target.INCOGNITO, IncomingShare.pending.value?.target)

        assertTrue(
            IncomingShare.fromShortcut(
                Intent(IncomingShare.ACTION_CODE).putExtra(IncomingShare.EXTRA_INTERNAL_TOKEN, trustedToken),
                ctx,
            ),
        )
        assertEquals(Incoming.Target.CODE, IncomingShare.pending.value?.target)

        // Сохраняем уже подготовленный ProcessTextActivity.onOpenInDsh текст, если ACTION_NEW_CHAT без EXTRA_TEXT
        IncomingShare.pending.value = Incoming(text = "Explain: val x = 1", target = Incoming.Target.NEW_CHAT)
        assertTrue(
            IncomingShare.fromShortcut(
                Intent(IncomingShare.ACTION_NEW_CHAT).putExtra(IncomingShare.EXTRA_INTERNAL_TOKEN, trustedToken),
                ctx,
            ),
        )
        assertEquals("Explain: val x = 1", IncomingShare.pending.value?.text)

        // ACTION_PROCESS_TEXT (публичное системное меню выделенного текста)
        val processTextIntent = Intent(Intent.ACTION_PROCESS_TEXT).apply {
            putExtra(Intent.EXTRA_PROCESS_TEXT, "Rust ownership model")
        }
        assertTrue(IncomingShare.fromShortcut(processTextIntent, ctx))
        assertEquals(Incoming.Target.NEW_CHAT, IncomingShare.pending.value?.target)
        assertEquals("Rust ownership model", IncomingShare.pending.value?.text)

        // QuickAction пресеты непустые и уникальные (включая 5-й пресет EXPLAIN_CODE)
        val actions = ProcessTextActivity.QuickAction.entries
        assertEquals(5, actions.size)
        assertTrue(actions.contains(ProcessTextActivity.QuickAction.EXPLAIN_CODE))
        assertTrue(actions.all { it.instruction.isNotBlank() && ctx.getString(it.labelRes).isNotBlank() })

        // ACTION_CAMERA требует доверенный внутренний токен и переводит в Target.CAMERA
        IncomingShare.pending.value = null
        assertFalse(IncomingShare.fromShortcut(Intent(IncomingShare.ACTION_CAMERA), ctx))
        assertNull(IncomingShare.pending.value)
        assertTrue(
            IncomingShare.fromShortcut(
                Intent(IncomingShare.ACTION_CAMERA).putExtra(IncomingShare.EXTRA_INTERNAL_TOKEN, trustedToken),
                ctx,
            ),
        )
        assertEquals(Incoming.Target.CAMERA, IncomingShare.pending.value?.target)

        // Быстрый виджет строит RemoteViews без исключений
        val views = DshQuickWidgetProvider.buildRemoteViews(ctx)
        assertNotNull(views)

        // TileService создаётся корректно
        val tile = Robolectric.setupService(DshQuickTileService::class.java)
        assertNotNull(tile)
    }

    @Test
    fun `chameleon hides coding UI in direct and incognito and enables zero-ms direct onboarding`() {
        val workspace = File(tempDir, "project").apply { mkdirs() }
        val ui = AppUiState(
            initialSettings = AppSettings(showCodingView = false),
            initialWorkspace = workspace,
            initialAllFilesAccess = true,
        )

        // Обычный чат: ни IDE-панели, ни Linux runtime не требуются
        ui.chatMode = ChatMode.DIRECT
        ui.isCodingWorkspace = false
        assertFalse(ui.effectiveCodingMode)
        assertFalse(ui.requiresLinuxRuntime)
        assertEquals(com.dsh.core.model.DIRECT_HOST_ID, ui.effectiveChatHostId)

        // Инкогнито: даже в кодовой папке строгий Хамелеон скрывает инженерный UI
        ui.isCodingWorkspace = true
        ui.chatMode = ChatMode.INCOGNITO
        assertFalse(ui.effectiveCodingMode)
        assertFalse(ui.requiresLinuxRuntime)
        assertEquals(com.dsh.core.model.INCOGNITO_HOST_ID, ui.effectiveChatHostId)

        // Эскалация к Агенту: включаются и режим разработки, и Linux runtime
        ui.chatMode = ChatMode.AGENT
        ui.escalatedToAgent = true
        assertTrue(ui.effectiveCodingMode)
        assertTrue(ui.requiresLinuxRuntime)
        assertEquals(ui.activeHostId, ui.effectiveChatHostId)

        // Страницы PLUGINS и AUTOMATION требуют Linux runtime даже из Direct
        ui.chatMode = ChatMode.DIRECT
        ui.activePage = ActivePage.PLUGINS
        assertTrue(ui.requiresLinuxRuntime)
        ui.activePage = ActivePage.AUTOMATION
        assertTrue(ui.requiresLinuxRuntime)
        ui.activePage = ActivePage.MORE
        assertFalse(ui.requiresLinuxRuntime)
        ui.activePage = ActivePage.CHAT
        assertFalse(ui.requiresLinuxRuntime)

        // 0ms подключение локальной Ollama без Host через applyKeyDirectOnly
        val oauthManager = com.dsh.core.protocol.DeepSeekOAuthManager()
        assertFalse(com.dsh.feature.runtime.isLocalOllamaBaseUrl("http://localhost.evil.com"))
        assertFalse(com.dsh.feature.runtime.isLocalOllamaBaseUrl("http://localhost:11434@evil.com"))
        assertTrue(com.dsh.feature.runtime.isLocalOllamaBaseUrl("http://127.0.0.1:11434/v1"))
        applyKeyDirectOnly(
            key = OnboardingKey(
                provider = OnboardingProvider.CUSTOM,
                baseUrl = "http://127.0.0.1:11434/v1",
                key = "",
                models = listOf("qwen2.5:7b"),
            ),
            oauthManager = oauthManager,
        )
        assertTrue(DshUserPrefs.ollamaEnabled)
        assertEquals("http://127.0.0.1:11434/v1", DshUserPrefs.ollamaBaseUrl)

        val resolvedOllama = DirectProfileResolver.resolveProfile("ollama-local", "qwen2.5:7b")
        assertNotNull(resolvedOllama)
        assertTrue(resolvedOllama!!.first.isLocalOllama)

        // Каталожные ключи сопоставляются корректно
        assertEquals("ANTHROPIC_API_KEY", catalogVaultRefFor("anthropic"))
        assertEquals("OPENAI_API_KEY", catalogVaultRefFor("openai"))
        assertEquals("GOOGLE_API_KEY", catalogVaultRefFor("google"))
        assertEquals(DEEPSEEK_VAULT_REF, catalogVaultRefFor("deepseek"))
    }
}
