package com.dsh

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.dsh.core.data.DshRepository
import com.dsh.core.protocol.DeepSeekOAuthManager
import com.dsh.feature.settings.HostPermissionPreset
import com.dsh.feature.settings.HostSessionLogUpload
import com.dsh.feature.settings.HostTheme
import com.dsh.runtime.host.RuntimeStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay

/**
 * Данные Host для приложения: первая загрузка, привязка к порту запущенного Host, вход в аккаунт,
 * подписки на события, настройки Host и поток открытой сессии.
 *
 * Пока Host не привязан, его адрес — заглушка `127.0.0.1:1`: потоки и настройки ждут привязки
 * ([AppRuntimeUiState.localHostBound]), иначе девять WebSocket просто не подключились бы.
 */
@Composable
internal fun HostDataSync(
    ui: AppUiState,
    runtimeUi: AppRuntimeUiState,
    repository: DshRepository,
    modelProviders: ModelProviders,
    oauthManager: DeepSeekOAuthManager,
    application: DshApplication,
    status: RuntimeStatus,
    scope: CoroutineScope,
) {
    val hostId = ui.activeHostId
    val registryState by application.remoteHostRegistry.state.collectAsState()
    val activeRecord = registryState.hosts.firstOrNull { it.id == hostId }
    val remote = activeRecord != null && activeRecord.transport != com.dsh.core.model.RemoteHostTransport.SSH
    val bound = !runtimeUi.hostAuthFailed && (runtimeUi.localHostBound || remote)
    val account by oauthManager.accountFlow.collectAsState()
    val connState by application.defaultClient.connectionState.collectAsState()

    // Восстанавливаем признак наличия DeepSeek API-ключа при холодном старте без чтения секрета
    // и разово очищаем устаревший legacy-флаг remoteHostUrl, чтобы он не блокировал local-host.
    LaunchedEffect(Unit) {
        val hasDeepSeekKey = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.dsh.feature.settings.logic.ApiKeyVault.has(DEEPSEEK_VAULT_REF)
        }
        if (!account.hasApiKey && hasDeepSeekKey) {
            oauthManager.markHasApiKey(true)
        }
        if (ui.currentAppSettings.remoteHostUrl.isNotBlank()) {
            com.dsh.core.model.runSuspendCatching {
                application.settingsRepository.updateSettings {
                    if (it.remoteHostUrl.isNotBlank()) it.copy(remoteHostUrl = "") else it
                }
            }
        }
    }

    LaunchedEffect(connState) {
        if (connState is com.dsh.core.protocol.ConnectionState.FatalAuth) {
            runtimeUi.hostAuthFailed = true
        } else if (connState is com.dsh.core.protocol.ConnectionState.Ready) {
            runtimeUi.hostAuthFailed = false
        }
    }

    // Изолируем каталог расписаний по активному Host немедленно, даже если биндинг нового Host упадёт (DSH-127).
    LaunchedEffect(hostId) {
        repository.tasks.setActiveHost(hostId)
    }

    // Удалённый HTTPS / Облачный Host: TLS-pinned транспорт и обновление данных (строго при remote == true).
    LaunchedEffect(hostId, remote, activeRecord?.baseUrl, activeRecord?.tlsFingerprint) {
        if (!remote) return@LaunchedEffect
        val rec = activeRecord ?: return@LaunchedEffect
        runtimeUi.localHostBound = false
        val boundOk = application.bindRemoteHost(rec).isSuccess
        runtimeUi.hostAuthFailed = !boundOk
        if (!boundOk) return@LaunchedEffect
        repository.subscribeRemoteEvents(hostId)
        repository.refreshSessions(hostId)
        modelProviders.refresh(hostId)
        repository.hostSettings.refreshModelCatalog(hostId)
        repository.plugins.refreshPluginInventory(hostId)
        // Каталог моста — слоты и значки, список Host — запас, если моста нет.
        repository.plugins.refreshBridgePluginCatalog()
        repository.plugins.refreshPluginSettingsPages()
        repository.tasks.refreshAutomationTasks(hostId)
        repository.tasks.refreshTeamTasks(hostId)
    }

    // Локальный Host запущен: привязать клиент к его порту и токену и перечитать всё (строго при !remote).
    LaunchedEffect(status.phase, status.port, status.token, hostId, remote) {
        if (remote) return@LaunchedEffect
        val port = status.port
        if (status.phase != com.dsh.runtime.host.RuntimePhase.RUNNING || port == null) {
            runtimeUi.localHostBound = false
            return@LaunchedEffect
        }
        // Host не принял вход — сказать один раз и предложить перезапуск, а не сыпать отказами (G-19).
        val accepted = application.bindLocalHost(port, status.token, hostId)
        runtimeUi.hostAuthFailed = !accepted
        if (!accepted) {
            runtimeUi.localHostBound = false
            return@LaunchedEffect
        }
        val baseUrl = application.defaultClient.currentBaseUrl()
        if (baseUrl.endsWith(":1")) {
            android.util.Log.w("DSH", "Host not bound yet, skip remote streams: $baseUrl")
            runtimeUi.localHostBound = false
            return@LaunchedEffect
        }
        // Сразу публикуем привязку локального Host и открываем поток событий, не заставляя UI/шторку ждать 4с hydrateAccount.
        runtimeUi.localHostBound = true
        // Дальше состояние аккаунта приходит по account/watch.
        repository.subscribeRemoteEvents(hostId)
        repository.refreshSessions(hostId)
        modelProviders.refresh(hostId)
        // Пробрасываем локально сохранённые API-ключи (Direct-онбординг / Настройки) в локальный Host.
        LocalProviderKeySync.syncToLocalHost(hostId, repository, modelProviders)
        repository.hostSettings.refreshModelCatalog(hostId)
        repository.plugins.refreshPluginInventory(hostId)
        // Аккаунт — параллельно с каталогом плагинов: они независимы.
        val accountJob = async { if (!runtimeUi.accountHydrated) runtimeUi.accountHydrated = hydrateAccount(repository, oauthManager, hostId) }
        repository.plugins.refreshBridgePluginCatalog()
        repository.plugins.refreshPluginSettingsPages()
        accountJob.await()
        runtimeUi.pluginsHydrated = true
        repository.tasks.refreshAutomationTasks(hostId)
        repository.tasks.refreshTeamTasks(hostId)
        repository.hostSettings.syncHostLocale(hostId)
        // Отложенная синхронизация секретов MCP (`credentialEnv` / токены) и проектных пресетов `.dsh/agents/<id>.md`
        // выполняется ТОЛЬКО для локального Host, чтобы локальные ключи телефона никогда не уходили на удалённый сервер.
        com.dsh.core.model.runSuspendCatching {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val queue = com.dsh.runtime.host.McpSecretSyncQueue(application.runtimeLayout)
                queue.flush(
                    vault = com.dsh.feature.settings.logic.ApiKeyVault,
                    setCredential = { ref, value -> repository.plugins.setCredential(hostId, ref, value) },
                    unsetCredential = { ref -> repository.plugins.unsetCredential(hostId, ref) },
                )
            }
            repository.plugins.syncAgentPresets(hostId, "/workspace/${runtimeUi.activeWorkspaceName}")
        }
    }

    // Настройки Host нужны и без открытой сессии — как только Host доступен и реально привязан к hostId (DSH-127).
    LaunchedEffect(hostId, bound, runtimeUi.hostAuthFailed) {
        if (!bound || runtimeUi.hostAuthFailed) return@LaunchedEffect
        if (application.defaultClient.currentActiveHostId() != hostId) return@LaunchedEffect
        HostSchedules.wire(repository, hostId, scope)
        HostSessionLogUpload.wire(repository, hostId, scope)
        HostPermissionPreset.wire(repository, hostId, scope)
        HostTheme.wire(repository, hostId, scope)
    }

    // Применяем отложенный выбор правила одобрения правок, как только Host прислал каталог пресетов.
    LaunchedEffect(hostId, HostPermissionPreset.options, PendingAutoApprove.pending) {
        PendingAutoApprove.applyIfReady(hostId)
    }

    // Открытая сессия: фоновые процессы и поток follow (только для Agent-сессий при привязанном Host).
    LaunchedEffect(hostId, ui.selectedSessionId, ui.chatMode, bound) {
        val sid = ui.selectedSessionId
        val isAgentSession = ui.chatMode == com.dsh.core.model.ChatMode.AGENT &&
            !sid.isNullOrBlank() &&
            !sid.startsWith("direct-")
        if (isAgentSession && bound) {
            repository.tasks.watchJobs(hostId, sid!!)
            repository.watchSession(hostId, sid)
        } else {
            repository.tasks.unwatchJobs()
        }
    }

    // Слэш-команды и навыки — по открытой агентской сессии при привязанном Host.
    LaunchedEffect(hostId, ui.selectedSessionId, ui.chatMode, bound) {
        val sid = ui.selectedSessionId ?: return@LaunchedEffect
        if (!bound || ui.chatMode != com.dsh.core.model.ChatMode.AGENT || sid.startsWith("direct-")) return@LaunchedEffect
        repository.commands.refreshHostCommands(hostId, sid)
        repository.commands.refreshHostSkills(hostId, sid)
    }

    // Вошли в аккаунт или задали ключ — провайдеры, каталог моделей и плагины меняются (только при привязанном Host).
    LaunchedEffect(account.isSignedIn, account.hasApiKey, hostId, bound) {
        if (!bound || (!account.isSignedIn && !account.hasApiKey)) return@LaunchedEffect
        delay(600)
        modelProviders.refresh(hostId)
        if (!remote) {
            LocalProviderKeySync.syncToLocalHost(hostId, repository, modelProviders)
        }
        repository.hostSettings.refreshModelCatalog(hostId)
        repository.plugins.refreshPluginInventory(hostId)
    }
}

/**
 * Прочитать состояние аккаунта у только что запущенного Host. Готово только при ясном ответе
 * signed-in или signed-out: пока Host поднимается, чтение повторяется — иначе первый экран
 * мигнул бы «Не вошли» перед «Вошли».
 * @return получен ли ясный ответ за 4 секунды.
 */
private suspend fun hydrateAccount(repository: DshRepository, oauthManager: DeepSeekOAuthManager, hostId: String): Boolean {
    val deadline = System.currentTimeMillis() + 4_000
    while (System.currentTimeMillis() < deadline) {
        val state = repository.account.getAccountState(hostId).getOrNull()
        if (state != null) {
            if (state.status == "credential-stored") {
                oauthManager.applyHostAccount(
                    repository.account.getAccountProfile(hostId).getOrNull(),
                    repository.account.getAccountBalance(hostId).getOrNull(),
                )
            } else if (state.status == "signed-out" && oauthManager.accountFlow.value.isSignedIn) {
                oauthManager.signOut()
            }
            return true
        }
        delay(150)
    }
    return false
}
