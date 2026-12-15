package com.dsh

import androidx.compose.ui.graphics.toArgb
import android.os.Build


import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.dsh.core.designsystem.DshTheme
import com.dsh.feature.files.WorkspaceManager
import com.dsh.plugin.surface.SurfaceCatalogStore
import com.dsh.runtime.host.HostProcessRunner
import com.dsh.runtime.host.HostRuntimeManager
import java.io.File

class MainActivity : ComponentActivity() {
    /** Внешняя папка приложения: proot на Android 11+ надёжно читает и пишет её (без MANAGE_EXTERNAL_STORAGE). */
    private val visibleWorkspaceDir: File by lazy {
        StorageAccess.workspaceRoot(this)
    }



    private val app: DshApplication get() = application as DshApplication
    private val runtimeManager: HostRuntimeManager get() = app.runtimeManager
    private val runner: HostProcessRunner get() = app.hostRunner
    private val surfaceCatalogStore = SurfaceCatalogStore()
    private val deepseekOAuthManager = com.dsh.core.protocol.DeepSeekOAuthManager()
    private lateinit var workspaceManager: WorkspaceManager

    /** Сигнал пересканировать APK-компаньоны: растёт в onResume (после установки или удаления). */
    private val nativePluginRescanFlow = kotlinx.coroutines.flow.MutableStateFlow(0)
    private var nativePackageReceiver: android.content.BroadcastReceiver? = null

    override fun onUserInteraction() {
        super.onUserInteraction()
        UserActivity.touch()
    }

    override fun onPause() {
        UserActivity.isForeground = false
        BiometricLock.onPause()
        com.dsh.feature.settings.logic.UsageLedger.flushPending()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        UserActivity.isForeground = true
        BiometricLock.refreshAvailability(this)
        BiometricLock.onResume()
        UserActivity.touch()
        nativePluginRescanFlow.value += 1
    }

    /** Ярлык, «Поделиться» или OAuth callback `app.dsh.mobile://oauth/mcp`, когда DSH уже открыт. */
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        if (consumeMcpOAuthCallback(intent)) {
            setIntent(android.content.Intent(this, MainActivity::class.java))
            return
        }
        setIntent(intent)
        IncomingShare.fromShortcut(intent, applicationContext)
    }

    private fun consumeMcpOAuthCallback(intent: android.content.Intent?): Boolean {
        if (intent?.action != android.content.Intent.ACTION_VIEW) return false
        val rawUri = intent.dataString ?: return false
        if (!com.dsh.feature.settings.logic.McpOAuthClient.isMatchingRedirectCallback(rawUri)) return false
        intent.data = null
        return com.dsh.feature.settings.logic.McpOAuthClient.deliverCallbackUri(rawUri)
    }

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Всегда edge-to-edge: клавиатура приходит только через WindowInsets.ime, окно система
        // не сжимает. Иначе некоторые прошивки (например, MIUI) и сжимают, и сообщают отступ IME —
        // поле ввода чата поднималось дважды. На старых системах enableEdgeToEdge совместим.
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        // Ярлык на иконке («Новая сессия», «Терминал», «Файлы»), OAuth callback MCP и сами ярлыки.
        if (consumeMcpOAuthCallback(intent)) {
            setIntent(android.content.Intent(this, MainActivity::class.java))
        } else if (savedInstanceState == null) {
            IncomingShare.fromShortcut(intent, applicationContext)
        }
        IncomingShare.publishShortcuts(applicationContext)

        workspaceManager = WorkspaceManager(
            preferredPublicDir = visibleWorkspaceDir,
            appPrivateDir = filesDir
        )
        nativePackageReceiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
                if (intent?.action == android.content.Intent.ACTION_PACKAGE_REMOVED &&
                    !intent.getBooleanExtra(android.content.Intent.EXTRA_REPLACING, false)
                ) {
                    intent.data?.schemeSpecificPart?.let(NativePackageEvents::notifyPackageRemoved)
                }
                nativePluginRescanFlow.value += 1
            }
        }
        val packageFilter = android.content.IntentFilter().apply {
            addAction(android.content.Intent.ACTION_PACKAGE_ADDED)
            addAction(android.content.Intent.ACTION_PACKAGE_REMOVED)
            addAction(android.content.Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        androidx.core.content.ContextCompat.registerReceiver(
            this,
            nativePackageReceiver,
            packageFilter,
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        // Сначала язык интерфейса, потом интерфейс — чтобы первый кадр был на нужном языке.
        AppLanguage.applySaved(this)

        // Плагинов заранее нет: список — только из Host и установок пользователя.
        setContent {
            val app = application as DshApplication
            // Светлая или тёмная тема — по настройке ui-theme в Host (та же, что в браузере),
            // без Host — как в системе.
            val effectiveDark = when (com.dsh.feature.settings.HostTheme.preference) {
                "dark" -> true
                "light" -> false
                else -> androidx.compose.foundation.isSystemInDarkTheme()
            }
            // Хост нативных плагинов и снимок темы создаются внутри DshTheme: PluginTheme
            // строится из MaterialTheme и цветов панели, и снаружи темы всегда получал бы
            // светлые токены (из-за этого текст тёмных страниц плагинов был нечитаем).
            DshTheme(
                darkTheme = effectiveDark,
                highContrast = com.dsh.feature.settings.logic.DshUserPrefs.highContrast,
                reducedMotion = com.dsh.feature.settings.logic.DshUserPrefs.reducedMotion,
                textScalePercent = com.dsh.feature.settings.logic.DshUserPrefs.textScalePercent,
            ) {
                val nativeTheme = com.dsh.plugin.nativehost.rememberPluginTheme()
                val nativeHost = com.dsh.plugin.nativehost.rememberNativeHostApi(
                    dispatcher = { componentId, event, payload ->
                        app.dshRepository.plugins.bridge()?.dispatchUiEvent(componentId, event, payload)
                    },
                )
                androidx.compose.runtime.CompositionLocalProvider(
                    com.dsh.plugin.nativehost.NativeHost.LocalHost provides nativeHost,
                    com.dsh.plugin.nativehost.NativeHost.LocalTheme provides nativeTheme,
                    com.dsh.core.designsystem.LocalConversationFontSize provides
                        (com.dsh.feature.settings.HostTheme.fontSize ?: 16),
                    // «Настройки → Оформление»: размер шрифта кода и вибрация при действиях.
                    com.dsh.core.designsystem.LocalCodeFontSize provides com.dsh.feature.settings.logic.DshUserPrefs.codeSize,
                    androidx.compose.ui.platform.LocalHapticFeedback provides
                        (if (com.dsh.feature.settings.logic.DshUserPrefs.haptics) androidx.compose.ui.platform.LocalHapticFeedback.current else SilentHaptics),
                ) {
                    // Значки системных панелей — по теме приложения: тёмному экрану нужны светлые.
                    val barBackground = com.dsh.core.designsystem.Dsh.colors.bg.toArgb()
                    androidx.compose.runtime.SideEffect {
                        @Suppress("DEPRECATION")
                        window.statusBarColor = android.graphics.Color.TRANSPARENT
                        @Suppress("DEPRECATION")
                        window.navigationBarColor = barBackground
                        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
                        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
                            isAppearanceLightStatusBars = !effectiveDark
                            isAppearanceLightNavigationBars = !effectiveDark
                        }
                    }
                    val locked = biometricGateActive()
                    val incognitoState by IncognitoStore.state.collectAsState()
                    var incognitoModeActive by remember { mutableStateOf(false) }
                    val hasIncognitoData = incognitoState.messages.isNotEmpty() ||
                        incognitoState.attachments.isNotEmpty() ||
                        incognitoState.isStreaming ||
                        incognitoState.arenaState != null
                    val protectRecents = com.dsh.feature.settings.logic.DshUserPrefs.biometric ||
                        incognitoModeActive || hasIncognitoData
                    // Миниатюра в «Недавних» при включённой блокировке или активном Инкогнито не показывает переписку:
                    // Android 13+ (API 33) — setRecentsScreenshotEnabled, Android 8–12 (API 26–32) — FLAG_SECURE.
                    androidx.compose.runtime.SideEffect {
                        applyRecentsProtection(this@MainActivity, protectRecents)
                    }
                    LockedContent(locked) {
                    MainAppHost(
                        context = applicationContext,
                        runtimeManager = runtimeManager,
                        runner = runner,
                        surfaceStore = surfaceCatalogStore,
                        oauthManager = deepseekOAuthManager,
                        workspaceManager = workspaceManager,
                        layout = app.runtimeLayout,
                        dshRepository = app.dshRepository,
                        settingsRepository = app.settingsRepository,
                        nativePluginRescanFlow = nativePluginRescanFlow,
                        onIncognitoModeChanged = { incognitoModeActive = it },
                    )
                    // Отстающий bridge-плагин — окно после запуска; необязательное обновление rootfs — только в настройках.
                    BridgeUpdatePrompt()
                    }
                    BiometricGate()
                }
            }
        }
    }

    override fun onDestroy() {
        nativePackageReceiver?.let { runCatching { unregisterReceiver(it) } }
        nativePackageReceiver = null
        if (isFinishing) {
            val app = application as DshApplication
            if (com.dsh.runtime.host.HostService.shouldKeepHostInBackground(this)) {
                // Идёт задача агента и включена «защита долгих задач»: не обрываем её,
                // сервис остановит Host сам, когда задачи закончатся.
                runCatching {
                    startService(
                        android.content.Intent(this, com.dsh.runtime.host.HostService::class.java)
                            .setAction(com.dsh.runtime.host.HostService.ACTION_KEEP_WHILE_TASKS),
                    )
                }
            } else {
                Thread {
                    kotlinx.coroutines.runBlocking {
                        if (!UserActivity.isForeground) {
                            com.dsh.core.model.runSuspendCatching {
                                app.runtimeManager.stop(com.dsh.runtime.host.HostStopReason.UI_CLOSED)
                            }
                        }
                    }
                }.start()
            }
        }
        super.onDestroy()
    }
}

internal fun applyRecentsProtection(activity: android.app.Activity, protect: Boolean) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        activity.setRecentsScreenshotEnabled(!protect)
        activity.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
    } else if (protect) {
        activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
    } else {
        activity.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
    }
}

internal fun wireProtocolFor(providerId: String): String = when {
    providerId.contains("anthropic", ignoreCase = true) -> "anthropic-messages"
    providerId.contains("google", ignoreCase = true) -> "google-generative-ai"
    providerId.contains("openai-responses", ignoreCase = true) -> "openai-responses"
    else -> "openai-completions"
}

/** Вибрация выключена в настройках: отклики касания ничего не делают. */
private object SilentHaptics : androidx.compose.ui.hapticfeedback.HapticFeedback {
    override fun performHapticFeedback(hapticFeedbackType: androidx.compose.ui.hapticfeedback.HapticFeedbackType) = Unit
}
