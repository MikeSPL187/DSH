package com.dsh

import android.app.Application
import com.dsh.runtime.host.DefaultHostRuntimeManager
import com.dsh.runtime.host.HostProcessRunner
import com.dsh.runtime.host.HostRuntimeHolder
import com.dsh.runtime.host.HostRuntimeManager
import com.dsh.runtime.host.RuntimeLayout
import androidx.room.Room
import androidx.room.RoomDatabase
import com.dsh.core.data.DefaultSettingsRepository
import com.dsh.core.data.DshDatabase
import com.dsh.core.data.DshRepository
import com.dsh.core.data.backfillFtsIfNeeded
import com.dsh.core.protocol.HostCookieJar
import com.dsh.core.protocol.LoopbackProxySelector
import com.dsh.core.protocol.RemoteClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class DshApplication : Application() {

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        AppLanguage.refreshLegacyResources(this)
    }

    /**
     * Защита от EOF строго в потоках чтения OkHttp WebSocket.
     *
     * Когда система останавливает Host, долгие соединения кончаются EOF, а поток чтения OkHttp 4
     * в редкой гонке при закрытии выбрасывает `EOFException` наружу, и процесс падает.
     * Сужаем фильтр до потоков `OkHttp*` и/или фреймов `okhttp3.internal.ws`, чтобы не скрывать чужие `EOFException`.
     */
    private fun installTransportEofGuard() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            if (isOkHttpWebSocketEof(thread, error)) {
                val cause = generateSequence(error) { it.cause }.lastOrNull() ?: error
                android.util.Log.w(
                    "DshTransport",
                    "websocket closed abruptly on ${thread.name}: ${cause.message}",
                )
            } else {
                previous?.uncaughtException(thread, error)
            }
        }
    }

    private fun installDebugStrictMode() {
        if (!BuildConfig.DEBUG) return
        android.os.StrictMode.setThreadPolicy(
            android.os.StrictMode.ThreadPolicy.Builder()
                .detectAll()
                .penaltyLog()
                .build(),
        )
        android.os.StrictMode.setVmPolicy(
            android.os.StrictMode.VmPolicy.Builder()
                .detectAll()
                .penaltyLog()
                .build(),
        )
    }

    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val backupExport by lazy { BackupExportController(applicationScope) }
    val chatRunJournal by lazy { ChatRunJournal(java.io.File(filesDir, "chat-outbox-v1.json"), applicationScope) }
    val remoteHostRegistry by lazy {
        com.dsh.feature.hosts.RemoteHostRegistry(
            java.io.File(runtimeLayout.runtimeMetaDir, "remote-hosts.json"),
            com.dsh.feature.settings.logic.ApiKeyVault,
        )
    }
    val sshKeyManager by lazy {
        com.dsh.runtime.host.SshKeyManager(
            layout = runtimeLayout,
            tokenStore = com.dsh.feature.settings.logic.ApiKeyVault,
        )
    }
    val sshWorkspaces by lazy { com.dsh.runtime.host.SshWorkspaces(runtimeLayout, sshKeyManager) }
    val sshPortForwarder by lazy {
        com.dsh.runtime.host.SshPortForwarder(
            layout = runtimeLayout,
            keyManager = sshKeyManager,
            activeHostIdProvider = { remoteHostRegistry.state.value.activeHostId },
            blockedPortsProvider = {
                setOf(
                    localHostPort,
                    hostRunner.statusFlow.value.port ?: 0,
                    runtimeManager.bridgePort,
                    runtimeManager.proxyPort,
                ).filter { it in 1..65535 }.toSet()
            },
        )
    }
    val lspServerInstaller by lazy { com.dsh.runtime.host.LspServerInstaller(runtimeLayout, okHttpClient) }
    private val _mcpOAuthSavedTick = kotlinx.coroutines.flow.MutableStateFlow(0)
    val mcpOAuthSavedTick: kotlinx.coroutines.flow.StateFlow<Int> = _mcpOAuthSavedTick

    lateinit var runtimeLayout: RuntimeLayout
        private set

    val hostRunner = HostProcessRunner()

    lateinit var runtimeManager: HostRuntimeManager
        private set

    val database: DshDatabase by lazy {
        Room.databaseBuilder(
            applicationContext,
            DshDatabase::class.java,
            "dsh_app.db"
        )
            // Явные миграции вместо «молча удалить базу» (аудит F-03/N-13). Разрушающая пересборка —
            // только с базы разработки v1 без известной схемы; дальше каждая версия — с Migration.
            .addMigrations(*com.dsh.core.data.DshMigrations.ALL)
            .addCallback(
                object : RoomDatabase.Callback() {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL(com.dsh.core.data.DshMigrations.CREATE_MESSAGES_FTS_DELETE_TRIGGER_SQL)
                    }

                    override fun onOpen(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL(com.dsh.core.data.DshMigrations.CREATE_MESSAGES_FTS_DELETE_TRIGGER_SQL)
                    }
                },
            )
            .fallbackToDestructiveMigrationFrom(true, 1)
            .build()
    }

    val cookieJar by lazy { HostCookieJar() }

    val okHttpClient by lazy {
        OkHttpClient.Builder()
            .cookieJar(cookieJar)
            .proxySelector(LoopbackProxySelector(java.net.ProxySelector.getDefault()))
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .pingInterval(25, TimeUnit.SECONDS)
            .build()
    }

    fun createRemoteClient(baseUrl: String): RemoteClient {
        return RemoteClient(baseUrl = baseUrl, client = okHttpClient)
    }

    val defaultClient: RemoteClient by lazy {
        createRemoteClient("http://127.0.0.1:1")
    }

    /**
     * Порт loopback и токен запуска работающего локального Host.
     *
     * WebView-островки шлют запросы сами (RPC и ресурсы плагинов) и не могут взять сессию
     * OkHttp приложения, поэтому пара хранится здесь: островок меняет `?token=` на тот же cookie
     * и видит тот же Host и ту же сессию. Пока Host не привязан — 0/null.
     */
    @Volatile
    var localHostPort: Int = 0
        private set

    @Volatile
    var localHostToken: String? = null
        private set

    /**
     * Привязать клиент репозитория к порту loopback, который сообщил локальный Host, и обменять
     * токен запуска на cookie; дальше все запросы интерфейса идут по этому адресу.
     * @return false — Host не принял вход (G-19): без сессии все вызовы падали бы по одному с 401/403.
     */
    suspend fun bindLocalHost(
        port: Int,
        token: String?,
        hostId: String = com.dsh.core.model.HostDescriptor.Local().id,
    ): Boolean = hostBindMutex.withLock {
        // Порт 1 — заглушка, Host ещё не готов: не привязываем, иначе все запросы и потоки
        // ушли бы на адрес, который заведомо отклонит соединение.
        if (port <= 1) return@withLock false
        val baseUrl = com.dsh.core.protocol.HostUrls.loopbackUrl(port).toString().trimEnd('/')
        val prevUrl = defaultClient.currentBaseUrl()
        val prevHttp = defaultClient.currentHttpClient()
        val prevHostId = defaultClient.currentActiveHostId()
        val prevRemoteKey = boundRemoteKey
        val prevLocalPort = localHostPort
        val prevLocalToken = localHostToken

        fun rollbackLocalBind() {
            localHostPort = prevLocalPort
            localHostToken = prevLocalToken
            boundRemoteKey = prevRemoteKey
            if (prevUrl.isNotBlank()) {
                defaultClient.rebind(prevUrl, prevHttp, prevHostId)
                dshRepository.plugins.bindBridge(com.dsh.core.bridge.BridgeRegistry(prevUrl, prevHttp))
            }
        }

        localHostPort = port
        localHostToken = token
        boundRemoteKey = null
        defaultClient.rebind(baseUrl, okHttpClient, hostId)
        // Мост и Remote API делят один адрес loopback и CookieJar сессии: сначала адрес,
        // потом обмен токена — так первый запрос моста уже идёт с сессией.
        dshRepository.plugins.bindBridge(com.dsh.core.bridge.BridgeRegistry(baseUrl, okHttpClient))
        if (token.isNullOrBlank()) return@withLock true
        try {
            // Сразу после запуска Host может ещё не принимать вход: две повторные попытки с паузой.
            repeat(3) { attempt ->
                if (defaultClient.authenticate(baseUrl, token) is com.dsh.core.protocol.RemoteResult.Success) {
                    // Состояние входа — в системный CookieManager для WebView и WebIslandContainer.
                    runCatching { android.webkit.CookieManager.getInstance().setAcceptCookie(true) }
                    return@withLock true
                }
                if (attempt < 2) kotlinx.coroutines.delay(700L * (attempt + 1))
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            rollbackLocalBind()
            throw ce
        }
        // Транзакционный откат при сбое локальной аутентификации (DSH-039, P1-4).
        rollbackLocalBind()
        false
    }

    /**
     * Открыть выделенный локальный [RemoteClient] + [DshRepository] для фоновой автоматизации,
     * не перепривязывая глобальный [defaultClient] и не срывая открытый удалённый чат (DSH-038).
     */
    suspend fun openDedicatedLocalRepository(
        port: Int,
        token: String?,
        scope: CoroutineScope,
    ): Pair<RemoteClient, DshRepository>? {
        if (port <= 1) return null
        val baseUrl = com.dsh.core.protocol.HostUrls.loopbackUrl(port).toString().trimEnd('/')
        val dedicatedHttp = okHttpClient.newBuilder()
            .cookieJar(HostCookieJar())
            .build()
        val dedicatedClient = RemoteClient(baseUrl = baseUrl, client = dedicatedHttp)
        if (!token.isNullOrBlank()) {
            var authed = false
            repeat(3) { attempt ->
                if (!authed && dedicatedClient.authenticate(baseUrl, token) is com.dsh.core.protocol.RemoteResult.Success) {
                    authed = true
                }
                if (!authed && attempt < 2) kotlinx.coroutines.delay(700L * (attempt + 1))
            }
            if (!authed) {
                dedicatedClient.close()
                return null
            }
        }
        val dedicatedRepo = DshRepository(
            dao = database.dshDao(),
            client = dedicatedClient,
            scope = scope,
        ).also { repo ->
            repo.approvals.approvalPolicy = { waterfall ->
                toolApprovalPolicy(
                    w = waterfall,
                    lookupArgs = { h, s, c -> repo.findToolArgs(h, s, c) },
                    lookupProjectKey = { h, s -> repo.sessionProjectKey(h, s) },
                )
            }
        }
        return dedicatedClient to dedicatedRepo
    }

    private val hostBindMutex = kotlinx.coroutines.sync.Mutex()
    private val hostSwitchMutex = kotlinx.coroutines.sync.Mutex()
    @Volatile private var boundRemoteKey: Triple<String, String, String>? = null

    /**
     * Подключиться к удалённому HTTPS/облачному Host с обязательным SHA-256 TLS-пиннингом
     * и токеном устройства из Keystore (`ApiKeyVault`). Fail-closed при отсутствии отпечатка.
     * Транзакционно: при сбое аутентификации прежнее соединение [defaultClient] не разрывается (DSH-039).
     */
    suspend fun bindRemoteHost(
        record: com.dsh.core.model.RemoteHostRecord,
        force: Boolean = false,
    ): Result<Unit> = hostBindMutex.withLock {
        com.dsh.core.model.runSuspendCatching {
            val key = Triple(record.id, record.baseUrl.trimEnd('/'), record.tlsFingerprint.orEmpty().trim().lowercase())
            if (!force && boundRemoteKey == key && defaultClient.currentBaseUrl() == key.second) {
                return@runSuspendCatching
            }
            val pinnedClient = com.dsh.core.protocol.HostTransportFactory
                .clientFor(okHttpClient, record.baseUrl, record.tlsFingerprint)
                .getOrThrow()
            val token = remoteHostRegistry.withToken(record.id) { it }
                ?: error("Device token is missing in Keystore")
            val probe = RemoteClient(baseUrl = record.baseUrl, client = pinnedClient)
            try {
                when (val preAuth = probe.authenticate(record.baseUrl, token)) {
                    is com.dsh.core.protocol.RemoteResult.Success -> Unit
                    is com.dsh.core.protocol.RemoteResult.Failure -> error(preAuth.message)
                }
            } finally {
                probe.close()
            }
            val prevUrl = defaultClient.currentBaseUrl()
            val prevHttp = defaultClient.currentHttpClient()
            val prevHostId = defaultClient.currentActiveHostId()
            val prevRemoteKey = boundRemoteKey
            defaultClient.rebind(record.baseUrl, pinnedClient, record.id)
            dshRepository.plugins.bindBridge(com.dsh.core.bridge.BridgeRegistry(record.baseUrl, pinnedClient))
            when (val auth = defaultClient.authenticate(record.baseUrl, token)) {
                is com.dsh.core.protocol.RemoteResult.Success -> boundRemoteKey = key
                is com.dsh.core.protocol.RemoteResult.Failure -> {
                    defaultClient.rebind(prevUrl, prevHttp, prevHostId)
                    dshRepository.plugins.bindBridge(com.dsh.core.bridge.BridgeRegistry(prevUrl, prevHttp))
                    boundRemoteKey = prevRemoteKey
                    error(auth.message)
                }
            }
        }
    }

    /** Переключить активный хост: Телефон (local-host) ⇄ Удалённый ПК / Облако (HTTPS) / SSH (транзакционно, DSH-039). */
    suspend fun switchToHost(hostId: String, workspacePath: String): Result<Unit> = hostSwitchMutex.withLock {
        com.dsh.core.model.runSuspendCatching {
            val localId = com.dsh.core.model.HostDescriptor.Local().id
            val previousActiveId = remoteHostRegistry.state.value.activeHostId
            val previousRecord = remoteHostRegistry.find(previousActiveId)
            val previousSsh = previousRecord?.takeIf { it.transport == com.dsh.core.model.RemoteHostTransport.SSH }
            val prevUrl = defaultClient.currentBaseUrl()
            val prevHttp = defaultClient.currentHttpClient()
            val prevHostId = defaultClient.currentActiveHostId()
            val prevRemoteKey = boundRemoteKey

            suspend fun restorePreviousClient() {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    if (previousRecord != null && previousRecord.transport != com.dsh.core.model.RemoteHostTransport.SSH) {
                        bindRemoteHost(previousRecord, force = true)
                    } else if (prevUrl.isNotBlank()) {
                        defaultClient.rebind(prevUrl, prevHttp, prevHostId)
                        dshRepository.plugins.bindBridge(com.dsh.core.bridge.BridgeRegistry(prevUrl, prevHttp))
                        boundRemoteKey = prevRemoteKey
                    }
                }
            }

            if (hostId == localId) {
                com.dsh.core.model.runSuspendCatching { sshPortForwarder.stopAll() }
                val hadSsh = kotlinx.coroutines.withContext(Dispatchers.IO) {
                    val need = sshWorkspaces.restartNeeded(null)
                    if (need) sshWorkspaces.applyActiveSsh(null)
                    need
                }
                val startRes = com.dsh.core.model.runSuspendCatching {
                    if (hadSsh) {
                        com.dsh.core.model.runSuspendCatching { runtimeManager.stop() }
                        val started = runtimeManager.start(workspacePath).getOrThrow()
                        val port = started.port ?: localHostPort
                        check(port > 1 && bindLocalHost(port, started.token ?: localHostToken, localId)) {
                            "Local Host authentication failed"
                        }
                    } else if (localHostPort > 1) {
                        check(bindLocalHost(localHostPort, localHostToken, localId)) {
                            "Local Host authentication failed"
                        }
                    } else {
                        val started = runtimeManager.start(workspacePath).getOrThrow()
                        val port = started.port ?: localHostPort
                        check(port > 1 && bindLocalHost(port, started.token ?: localHostToken, localId)) {
                            "Local Host authentication failed"
                        }
                    }
                }
                if (startRes.isFailure) {
                    if (hadSsh && previousSsh != null) {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                            com.dsh.core.model.runSuspendCatching { sshWorkspaces.applyActiveSsh(previousSsh) }
                        }
                    }
                    restorePreviousClient()
                    throw startRes.exceptionOrNull()!!
                }
                if (hadSsh) {
                    kotlinx.coroutines.withContext(Dispatchers.IO) {
                        sshWorkspaces.markApplied(sshWorkspaces.applyActiveSsh(null))
                    }
                }
                if (!remoteHostRegistry.setActiveHost(localId)) {
                    if (hadSsh && previousSsh != null) {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                            val rollbackFp = com.dsh.core.model.runSuspendCatching { sshWorkspaces.applyActiveSsh(previousSsh) }.getOrNull()
                            if (rollbackFp != null) sshWorkspaces.markApplied(rollbackFp)
                        }
                    }
                    restorePreviousClient()
                    error("Failed to persist active host")
                }
                return@runSuspendCatching
            }
            val record = remoteHostRegistry.find(hostId)
                ?: error("Host not found: $hostId")
            com.dsh.core.model.runSuspendCatching { sshPortForwarder.stopAll() }
            if (record.transport == com.dsh.core.model.RemoteHostTransport.SSH) {
                val fp = kotlinx.coroutines.withContext(Dispatchers.IO) {
                    sshWorkspaces.applyActiveSsh(record)
                }
                val sshStart = com.dsh.core.model.runSuspendCatching {
                    com.dsh.core.model.runSuspendCatching { runtimeManager.stop() }
                    val started = runtimeManager.start(workspacePath).getOrThrow()
                    val port = started.port ?: localHostPort
                    check(port > 1 && bindLocalHost(port, started.token ?: localHostToken, record.id)) {
                        "SSH Host authentication failed"
                    }
                }
                suspend fun rollbackSshRuntime() {
                    var reboundFreshLocal = false
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                        val rollbackFp = com.dsh.core.model.runSuspendCatching { sshWorkspaces.applyActiveSsh(previousSsh) }.getOrNull()
                        if (rollbackFp != null) sshWorkspaces.markApplied(rollbackFp)
                        if (previousActiveId == localId || previousSsh != null) {
                            com.dsh.core.model.runSuspendCatching { runtimeManager.stop() }
                            val restarted = com.dsh.core.model.runSuspendCatching { runtimeManager.start(workspacePath).getOrNull() }.getOrNull()
                            val p = restarted?.port ?: localHostPort
                            if (p > 1) {
                                reboundFreshLocal = bindLocalHost(p, restarted?.token ?: localHostToken, previousActiveId)
                            }
                        }
                    }
                    // Не перетираем свежеперезапущенный локальный/SSH Host старым мёртвым портом prevUrl (P0-4).
                    if (!reboundFreshLocal) {
                        restorePreviousClient()
                    }
                }
                if (sshStart.isFailure) {
                    rollbackSshRuntime()
                    throw sshStart.exceptionOrNull()!!
                }
                kotlinx.coroutines.withContext(Dispatchers.IO) { sshWorkspaces.markApplied(fp) }
                if (!remoteHostRegistry.setActiveHost(record.id)) {
                    rollbackSshRuntime()
                    error("Failed to persist active host")
                }
            } else {
                bindRemoteHost(record, force = true).getOrThrow()
                if (!remoteHostRegistry.setActiveHost(record.id)) {
                    restorePreviousClient()
                    error("Failed to persist active host")
                }
                kotlinx.coroutines.withContext(Dispatchers.IO) { sshKeyManager.wipeAllMaterializedKeys() }
            }
        }
    }

    val dshRepository: DshRepository by lazy {
        DshRepository(
            dao = database.dshDao(),
            client = defaultClient,
            scope = applicationScope
        ).also { repo ->
            repo.approvals.approvalPolicy = { waterfall ->
                toolApprovalPolicy(
                    w = waterfall,
                    lookupArgs = { h, s, c -> repo.findToolArgs(h, s, c) },
                    lookupProjectKey = { h, s -> repo.sessionProjectKey(h, s) },
                )
            }
        }
    }

    val settingsRepository: DefaultSettingsRepository by lazy {
        DefaultSettingsRepository(
            dao = database.dshDao(),
            scope = applicationScope,
            secretCipher = com.dsh.core.data.SecretCipher.androidKeystore(),
            context = applicationContext,
        )
    }

    override fun attachBaseContext(base: android.content.Context) {
        super.attachBaseContext(AppLanguage.wrap(base))
    }

    override fun onCreate() {
        val processName = currentProcessName()
        if (processName.endsWith(":browser")) {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                android.webkit.WebView.setDataDirectorySuffix("browser")
            }
            super.onCreate()
            AppLanguage.applySaved(this)
            com.dsh.feature.settings.logic.DshUserPrefs.init(this)
            com.dsh.feature.settings.HostTheme.init(this)
            com.dsh.core.model.Tr.language = {
                AppLanguage.selection(this).takeUnless { it == "system" }
                    ?: resources.configuration.locales[0]?.language ?: java.util.Locale.getDefault().language
            }
            return
        }
        // Сначала запись сбоев, поверх — защита от EOF: проглоченный разрыв не даёт отчёта о сбое.
        TestCrashRecorder.install(this)
        installTransportEofGuard()
        installDebugStrictMode()
        super.onCreate()
        com.dsh.runtime.host.HostStrings.init(this)
        com.dsh.feature.settings.logic.ApiKeyVault.init(this)
        com.dsh.feature.settings.logic.DshUserPrefs.init(this)
        com.dsh.feature.settings.HostTheme.init(this)
        com.dsh.feature.settings.logic.ToolCallLog.init(this)
        com.dsh.feature.settings.logic.ToolPolicy.init(this)
        com.dsh.plugin.nativehost.NativePluginAuditLog.init(this)
        com.dsh.runtime.host.AgentNetworkPolicy.init(this)
        com.dsh.feature.settings.logic.AutomationStore.init(this)
        AutomationScheduler.rescheduleAll(this)
        // Тексты из модулей без Context следуют за языком интерфейса, а не только за системным.
        com.dsh.core.model.Tr.language = {
            AppLanguage.selection(this).takeUnless { it == "system" }
                ?: resources.configuration.locales[0]?.language ?: java.util.Locale.getDefault().language
        }
        runtimeLayout = RuntimeLayout(
            baseDir = filesDir,
            nativeLibraryDir = java.io.File(applicationInfo.nativeLibraryDir ?: filesDir.absolutePath)
        )
        runtimeManager = DefaultHostRuntimeManager(
            context = applicationContext,
            layout = runtimeLayout,
            runner = hostRunner
        )
        HostRuntimeHolder.manager = runtimeManager
        HostRuntimeHolder.hasRunningTasks = {
            AutomationRunner.hasActiveRuns() ||
                dshRepository.hasRunningSessionsOnAnyHost() ||
                chatRunJournal.records.value.any { it.status in ChatRunJournal.ACTIVE } ||
                dshRepository.tasks.jobsFlow.value.any { it.finishedAt == null } ||
                dshRepository.approvals.pendingQuestionsFlow.value.isNotEmpty() ||
                com.dsh.terminal.TerminalHub.anyLive()
        }
        HostRuntimeHolder.isUiVisible = { UserActivity.isForeground }
        HostRuntimeHolder.isUiInteractive = {
            UserActivity.isForeground && (!com.dsh.feature.settings.logic.DshUserPrefs.biometric || !BiometricLock.locked)
        }
        HostRuntimeHolder.onBeforeHostStart = {
            val loaded = remoteHostRegistry.load()
            val active = loaded.hosts.firstOrNull { it.id == loaded.activeHostId }
            if (active?.transport == com.dsh.core.model.RemoteHostTransport.SSH) {
                com.dsh.core.model.runSuspendCatching { sshWorkspaces.prepareIdentityIfPresent(active) }
            } else {
                sshKeyManager.wipeAllMaterializedKeys()
            }
        }
        HostRuntimeHolder.onAfterHostStop = {
            com.dsh.core.model.runSuspendCatching { sshPortForwarder.stopAll() }
            sshKeyManager.wipeAllMaterializedKeys()
            runCatching {
                chatRunJournal.markOrphanedActiveInterrupted(com.dsh.core.model.HostDescriptor.Local().id)
                remoteHostRegistry.state.value.hosts
                    .filter { it.transport == com.dsh.core.model.RemoteHostTransport.SSH }
                    .forEach { chatRunJournal.markOrphanedActiveInterrupted(it.id) }
            }
        }
        // Host прогревается при открытии интерфейса (MainAppHost, StartupGate), а не здесь (G-39): процесс поднимается
        // и ради JobScheduler в фоне, где foreground-служба запрещена (Android 12+), — proot и Node работали бы без
        // службы и уведомления. Миграция папки Default — там же, перед прогревом. Автоматизации запускают Host сами.
        applicationScope.launch(Dispatchers.IO) { dshRepository.pruneMessageCache() }
        applicationScope.launch(Dispatchers.IO) {
            val prefs = getSharedPreferences("dsh_app_meta", MODE_PRIVATE)
            if (prefs.getBoolean("fts_backfill_v6_done", false)) return@launch
            com.dsh.core.model.runSuspendCatching {
                dshRepository.backfillFtsIfNeeded()
                prefs.edit().putBoolean("fts_backfill_v6_done", true).apply()
            }.onFailure { err ->
                android.util.Log.w("DshApp", "backfillFtsIfNeeded failed: ${err.message}")
            }
        }
        applicationScope.launch(Dispatchers.IO) {
            dshRepository.runningSessionIdsFlow.collect {
                com.dsh.core.model.runSuspendCatching { HostRuntimeHolder.onTaskActivityChanged?.invoke() }
            }
        }
        applicationScope.launch(Dispatchers.IO) {
            dshRepository.tasks.jobsFlow.collect {
                com.dsh.core.model.runSuspendCatching { HostRuntimeHolder.onTaskActivityChanged?.invoke() }
            }
        }
        applicationScope.launch(Dispatchers.IO) {
            dshRepository.approvals.pendingQuestionsFlow.collect {
                com.dsh.core.model.runSuspendCatching { HostRuntimeHolder.onTaskActivityChanged?.invoke() }
            }
        }
        applicationScope.launch(Dispatchers.IO) {
            while (true) {
                val res = com.dsh.core.model.runSuspendCatching {
                    dshRepository.sessionEvents.collect { (host, event) ->
                        com.dsh.core.model.runSuspendCatching {
                            chatRunJournal.onEvent(host, event)
                        }.onFailure { err ->
                            android.util.Log.w("DshApp", "chatRunJournal.onEvent failed: ${err.message}")
                        }
                        com.dsh.core.model.runSuspendCatching {
                            HostRuntimeHolder.onTaskActivityChanged?.invoke()
                        }
                        if (event is com.dsh.core.protocol.RemoteEvent.UsageReported) {
                            com.dsh.core.model.runSuspendCatching {
                                com.dsh.feature.settings.logic.UsageLedger.parse(host, event.sessionId, event.at, event.data)?.let {
                                    com.dsh.feature.settings.logic.UsageLedger.record(this@DshApplication, it)
                                }
                            }.onFailure { err ->
                                android.util.Log.w("DshApp", "UsageLedger.record failed: ${err.message}")
                            }
                        }
                    }
                }
                if (res.isSuccess) break
                android.util.Log.w("DshApp", "sessionEvents collector failed, restarting: ${res.exceptionOrNull()?.message}")
                kotlinx.coroutines.delay(500L)
            }
        }
        // Память агента: факты — в личных файлах, для агента — блок в ~/.agents/AGENTS.md (если Linux уже установлен).
        applicationScope.launch(Dispatchers.IO) {
            com.dsh.core.data.AgentMemory.init(java.io.File(filesDir, "agent-memory.json"), java.io.File(runtimeLayout.agentsHomeDir, "AGENTS.md"))
        }
        applicationScope.launch(Dispatchers.IO) {
            val loaded = remoteHostRegistry.load()
            val active = loaded.hosts.firstOrNull { it.id == loaded.activeHostId }
            if (active?.transport != com.dsh.core.model.RemoteHostTransport.SSH) {
                sshKeyManager.wipeAllMaterializedKeys()
            }
        }
        // Страхующий фоновый приёмник MCP OAuth 2.1 PKCE: если пользователь вернулся из браузера, когда лист
        // McpOAuthSheet уже закрыт, завершаем обмен кода на токен и сохраняем секрет в ApiKeyVault + McpSecretSyncQueue.
        applicationScope.launch(Dispatchers.IO) {
            com.dsh.feature.settings.logic.McpOAuthClient.incomingCallbacks.collect { rawUri ->
                kotlinx.coroutines.delay(350L)
                if (!com.dsh.feature.settings.logic.McpOAuthClient.hasPendingAuth()) return@collect
                val outcome = com.dsh.feature.settings.logic.McpOAuthClient.handleCallbackAndExchange(rawUri, okHttpClient).getOrNull()
                    ?: return@collect
                try {
                    val servers = com.dsh.runtime.host.McpServers(runtimeLayout)
                    val syncQueue = com.dsh.runtime.host.McpSecretSyncQueue(runtimeLayout)
                    val server = com.dsh.runtime.host.McpServers.Server(
                        name = outcome.serverName,
                        kind = com.dsh.runtime.host.McpServers.HTTP,
                        url = outcome.serverUrl,
                        hasToken = true,
                    )
                    val savedCfg = com.dsh.core.model.runSuspendCatching { servers.put(server) }.isSuccess
                    if (savedCfg && com.dsh.feature.settings.logic.ApiKeyVault.save(syncQueue.vaultKeyFor(server.tokenRef), outcome.accessToken)) {
                        val localId = com.dsh.core.model.HostDescriptor.Local().id
                        val synced = if (remoteHostRegistry.state.value.activeHostId == localId && localHostPort > 1) {
                            com.dsh.core.model.runSuspendCatching {
                                dshRepository.plugins.setCredential(localId, server.tokenRef, outcome.accessToken)
                            }.getOrDefault(false)
                        } else false
                        if (synced) syncQueue.markSynced(server.tokenRef)
                        else syncQueue.enqueue(server.tokenRef, com.dsh.runtime.host.McpSecretSyncQueue.Action.SET)
                        _mcpOAuthSavedTick.value += 1
                    }
                } finally {
                    com.dsh.feature.settings.logic.McpOAuthClient.acknowledgeCompleted()
                }
            }
        }
    }

    private fun currentProcessName(): String {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            return Application.getProcessName().orEmpty()
        }
        return runCatching {
            java.io.File("/proc/self/cmdline").readText().substringBefore('\u0000').trim()
        }.getOrDefault("")
    }
}

/**
 * Проверяет, относится ли необработанное `EOFException` именно к WebSocket-потоку OkHttp
 * (имя потока начинается с `"OkHttp"` или в стеке есть кадры `okhttp3.internal.ws`), чтобы
 * не проглатывать чужие `EOFException` из Room, файлов или других библиотек.
 */
internal fun isOkHttpWebSocketEof(thread: Thread, error: Throwable): Boolean {
    val chain = generateSequence(error) { it.cause }.toList()
    if (chain.none { it is java.io.EOFException }) return false
    if (thread.name.startsWith("OkHttp")) return true
    return chain.any { t ->
        t.stackTrace.any { frame -> frame.className.startsWith("okhttp3.internal.ws.") }
    }
}




