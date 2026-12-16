package com.dsh

import android.content.Context
import android.content.Intent
import com.dsh.core.model.AppSettings
import com.dsh.core.model.HostDescriptor
import com.dsh.core.model.RemoteHostRecord
import com.dsh.core.model.RemoteHostTransport
import com.dsh.core.model.runSuspendCatching
import com.dsh.feature.hosts.RemotePairingManager
import com.dsh.feature.settings.HostPermissionPreset
import com.dsh.feature.settings.HostTheme
import com.dsh.feature.settings.UpdateCenter
import com.dsh.feature.settings.logic.ApiKeyVault
import com.dsh.feature.settings.logic.DshUserPrefs
import com.dsh.feature.settings.logic.ProviderCatalog
import com.dsh.feature.settings.logic.StorageScanner
import com.dsh.feature.settings.ui.KeyState
import com.dsh.feature.settings.ui.SettingsActions
import com.dsh.feature.settings.ui.SshKeyUi
import com.dsh.feature.settings.ui.SshTunnelUi
import com.dsh.runtime.bridge.BridgePolicy
import com.dsh.runtime.host.AgentNetworkPolicy
import com.dsh.runtime.host.HostRuntimeHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Операции управления Host (локальным и удалёнными), хранилищем, резервными копиями,
 * безопасностью и обновлениями, вынесенные из [DshSettingsRoute].
 */
internal class SettingsHostActions(
    private val context: Context,
    private val app: DshApplication,
    private val d: SettingsDeps,
    private val scope: CoroutineScope,
    private val exportController: BackupExportController,
    private val saveSettings: ((AppSettings) -> AppSettings) -> Unit,
    private val onRunningSinceUpdated: (Long) -> Unit,
    private val onStorageCleaned: () -> Unit,
    private val onRestoreRequested: () -> Unit,
    private val onAwaitingSharedAccess: () -> Unit,
    private val onSharedWorkspaceChanged: (Boolean) -> Unit,
    private val onClipboardChanged: (Boolean) -> Unit,
    private val onThirdPartyPluginsChanged: (Boolean) -> Unit,
    private val currentUpdateUrl: () -> String?,
    private val onSshChanged: () -> Unit = {},
) {
    fun setClipboard(on: Boolean) {
        BridgePolicy.setClipboardReadAllowed(context, on)
        onClipboardChanged(on)
    }

    fun setThirdPartyPlugins(on: Boolean) {
        BridgePolicy.setThirdPartyPluginsAllowed(context, on)
        onThirdPartyPluginsChanged(on)
    }

    fun setWorkspaceShared(shared: Boolean) {
        // Общая папка — только когда доступ уже выдан (G-32): раньше переключатель показывал «общая»,
        // а доступа не было. Иначе — запросить доступ и переключить, когда пользователь вернётся с ним.
        if (shared && !StorageAccess.sharedAccessGranted(context)) {
            onAwaitingSharedAccess()
            d.openAllFilesSettings()
            return
        }
        if (shared) StorageAccess.chooseSharedWorkspace(context) else StorageAccess.choosePrivateWorkspace(context)
        onSharedWorkspaceChanged(shared)
        d.onWorkspaceChanged()
    }

    suspend fun restartHost(): Boolean {
        val restart = HostRuntimeHolder.restartHost
        val ok = if (restart != null) restart().isSuccess else {
            runSuspendCatching { d.runtimeManager.stop() }
            d.runtimeManager.start(d.workspace.absolutePath).isSuccess
        }
        onRunningSinceUpdated(System.currentTimeMillis())
        return ok
    }

    suspend fun setHostRunning(run: Boolean): Boolean = withContext(Dispatchers.IO) {
        if (!run) return@withContext d.runtimeManager.stop().isSuccess
        if (!d.runtimeManager.isRootfsInstalled()) {
            withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
                d.runtimeUi.forceRootfsInstall = true
                d.ui.chatMode = com.dsh.core.model.ChatMode.AGENT
                d.ui.escalatedToAgent = true
                d.ui.activePage = ActivePage.CHAT
            }
            return@withContext true
        }
        d.runtimeManager.start(d.workspace.absolutePath).isSuccess
    }

    suspend fun selectHost(hostId: String): String? {
        val res = app.switchToHost(hostId, d.workspace.absolutePath)
        if (res.isSuccess) {
            d.ui.activeHostId = hostId
            d.ui.selectedSessionId = null
            d.runtimeUi.hostAuthFailed = false
            return null
        }
        return res.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
            ?: context.getString(com.dsh.feature.settings.R.string.st_host_switch_failed)
    }

    suspend fun addGatewayHost(
        name: String,
        baseUrl: String,
        tlsFingerprint: String,
        token: String,
        transport: RemoteHostTransport,
    ): String? {
        val rec = RemoteHostRecord(
            id = "",
            name = name,
            transport = transport,
            baseUrl = baseUrl,
            tlsFingerprint = tlsFingerprint,
        )
        return app.remoteHostRegistry.addGateway(rec, token).exceptionOrNull()?.message
    }

    suspend fun pairRemoteQr(qrJson: String, transport: RemoteHostTransport): String? {
        val pairing = RemotePairingManager(app.okHttpClient)
        val payload = pairing.parseQrCodePayload(qrJson).getOrElse {
            return it.message?.takeIf(String::isNotBlank) ?: context.getString(R.string.settings_host_qr_invalid)
        }
        val paired = pairing.executePairing(payload, android.os.Build.MODEL ?: "Android").getOrElse {
            return it.message?.takeIf(String::isNotBlank) ?: context.getString(R.string.settings_host_pair_failed)
        }
        val rec = RemoteHostRecord(
            id = paired.id,
            name = paired.name,
            transport = transport,
            baseUrl = paired.baseUrl,
            tlsFingerprint = paired.tlsFingerprint,
        )
        return app.remoteHostRegistry.addGateway(rec, paired.deviceToken).exceptionOrNull()?.message
    }

    suspend fun addSshHost(record: RemoteHostRecord): String? =
        app.remoteHostRegistry.addSsh(record).exceptionOrNull()?.message

    suspend fun replaceHostToken(hostId: String, token: String): Boolean {
        val ok = app.remoteHostRegistry.replaceToken(hostId, token)
        if (ok && d.ui.activeHostId == hostId) {
            app.remoteHostRegistry.find(hostId)?.let { rec ->
                val bound = app.bindRemoteHost(rec, force = true).isSuccess
                d.runtimeUi.hostAuthFailed = !bound
            }
        }
        return ok
    }

    suspend fun removeHost(hostId: String) {
        val wasActive = d.ui.activeHostId == hostId
        runSuspendCatching { app.sshPortForwarder.stopForHost(hostId) }
        val removed = app.remoteHostRegistry.remove(hostId)
        if (!removed) return
        withContext(Dispatchers.IO) { runCatching { app.sshKeyManager.deleteKey(hostId) } }
        onSshChanged()
        if (wasActive) {
            val localId = HostDescriptor.Local().id
            val switched = app.switchToHost(localId, d.workspace.absolutePath)
            if (switched.isFailure) {
                app.detachToLocalPlaceholder(localId)
                d.runtimeUi.localHostBound = false
            }
            d.ui.activeHostId = localId
            d.ui.selectedSessionId = null
            d.runtimeUi.hostAuthFailed = false
        }
    }

    suspend fun sshGenerateKey(hostId: String, comment: String): Result<SshKeyUi> {
        val res = app.sshKeyManager.generateEd25519(hostId, comment).map {
            SshKeyUi(it.publicKey, it.fingerprintSha256, it.comment, it.createdAt)
        }
        if (res.isSuccess && d.ui.activeHostId == hostId) {
            withContext(Dispatchers.IO) {
                val active = app.remoteHostRegistry.find(hostId)
                if (active?.transport == com.dsh.core.model.RemoteHostTransport.SSH) {
                    runSuspendCatching { app.sshWorkspaces.prepareIdentityIfPresent(active) }
                }
            }
        }
        onSshChanged()
        return res
    }

    suspend fun sshImportKey(hostId: String, pem: String): Result<SshKeyUi> {
        val res = withContext(Dispatchers.IO) { app.sshKeyManager.importPrivateKey(hostId, pem) }.map {
            SshKeyUi(it.publicKey, it.fingerprintSha256, it.comment, it.createdAt)
        }
        if (res.isSuccess && d.ui.activeHostId == hostId) {
            withContext(Dispatchers.IO) {
                val active = app.remoteHostRegistry.find(hostId)
                if (active?.transport == com.dsh.core.model.RemoteHostTransport.SSH) {
                    runSuspendCatching { app.sshWorkspaces.prepareIdentityIfPresent(active) }
                }
            }
        }
        onSshChanged()
        return res
    }

    suspend fun sshDeleteKey(hostId: String): Boolean {
        runSuspendCatching { app.sshPortForwarder.stopForHost(hostId) }
        val ok = withContext(Dispatchers.IO) { app.sshKeyManager.deleteKey(hostId) }
        if (ok && d.ui.activeHostId == hostId) {
            withContext(Dispatchers.IO) {
                val active = app.remoteHostRegistry.find(hostId)
                if (active?.transport == com.dsh.core.model.RemoteHostTransport.SSH) {
                    runSuspendCatching { app.sshWorkspaces.prepareIdentityIfPresent(active) }
                }
            }
        }
        onSshChanged()
        return ok
    }

    suspend fun sshAddKnownHost(entry: String): Boolean =
        withContext(Dispatchers.IO) { app.sshKeyManager.addKnownHostEntry(entry) }

    suspend fun sshStartForward(hostId: String, localPort: Int, remotePort: Int): Result<SshTunnelUi> {
        val record = app.remoteHostRegistry.find(hostId)
            ?: return Result.failure(IllegalArgumentException(context.getString(R.string.settings_ssh_host_not_found)))
        val res = app.sshPortForwarder.startForward(hostId, record.sshHost, localPort, remotePort).map {
            SshTunnelUi(id = it.id, hostId = it.hostId, localPort = it.localPort, remotePort = it.remotePort)
        }
        onSshChanged()
        return res
    }

    suspend fun sshStopForward(tunnelId: String): Boolean {
        val ok = app.sshPortForwarder.stopForward(tunnelId)
        onSshChanged()
        return ok
    }

    fun openLocalPortInBrowser(localPort: Int) {
        val blocked = setOf(
            app.localHostPort,
            d.runtimeManager.bridgePort,
            d.runtimeManager.proxyPort,
        ).filter { it > 0 }.toSet()
        if (localPort in 1024..65535 && localPort !in blocked) {
            d.ui.browser = BrowserTarget("http://127.0.0.1:$localPort/")
        }
    }

    fun shareHostLog() {
        scope.launch {
            shareArchive(
                context,
                d.backup.exportDiagnosticsZip(),
                context.getString(R.string.share_diagnostics_title),
                context.getString(R.string.diagnostics_failed),
            )
        }
    }

    suspend fun clean(kind: String): Long {
        val freed = withContext(Dispatchers.IO) {
            StorageScanner.clean(context, kind, d.layout.logsDir, File(d.layout.runtimeMetaDir, "checkpoints"))
        }
        onStorageCleaned()
        return freed
    }

    fun exportSessions() { exportController.start { d.backup.createUserDataBackup() } }
    fun restoreBackup() { onRestoreRequested() }
    fun setBiometric(on: Boolean) { BiometricLock.locked = false; DshUserPrefs.biometric = on }

    suspend fun wipeAll() {
        runSuspendCatching { d.runtimeManager.stop() }
        withContext(Dispatchers.IO) { ApiKeyVault.clearAll() }
        // Системная очистка данных приложения: сессии, ключи, Linux. Приложение закроется.
        (context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).clearApplicationUserData()
    }

    fun openSystemNotifications() {
        runCatching {
            context.startActivity(
                Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    suspend fun checkUpdates(): String? {
        UpdateCenter.check(context)
        if (UpdateCenter.error.value != null) return null
        return UpdateCenter.update.value?.tag?.takeIf { UpdateCenter.hasUpdate(context) }
    }

    fun whatsNew() { openWebLink(context, currentUpdateUrl() ?: com.dsh.feature.settings.DSH_RELEASES_PAGE) }
    fun licenses() { openWebLink(context, com.dsh.feature.settings.DSH_LICENSES_PAGE) }
    fun setSleep(minutes: Int) { saveSettings { it.copy(idleStopMinutes = minutes) } }
    fun setKeepBg(on: Boolean) { saveSettings { it.copy(keepAliveOnTask = on) } }
    fun setNotifDone(on: Boolean) { saveSettings { it.copy(notifyOnTurnComplete = on) } }
}

/** Сборка единого [SettingsActions] поверх модульных обработчиков MCP, Агента и Host. */
internal fun buildSettingsActions(
    context: Context,
    d: SettingsDeps,
    reasoningLevels: List<com.dsh.feature.chat.ReasoningLevel>,
    saveSettings: ((AppSettings) -> AppSettings) -> Unit,
    setLanguageTag: (String) -> Unit,
    agent: SettingsAgentActions,
    mcp: SettingsMcpActions,
    host: SettingsHostActions,
): SettingsActions = object : SettingsActions {
    override fun openPlugins() { d.onOpenPlugins(null) }
    override fun openPlugin(id: String) { d.onOpenPlugins(id) }
    override fun openAutomation() { d.onOpenAutomation() }
    override fun setDefaultModel(model: String, reasoning: Int) = saveSettings {
        it.copy(defaultModel = model, defaultReasoningLevel = reasoningLevels.getOrElse(reasoning) { reasoningLevels.first() }.name)
    }
    override fun setAutomationModel(model: String, reasoning: Int) { d.onAutomationModel(model, reasoning) }
    override suspend fun checkKey(baseUrl: String?, key: String) = agent.checkKey(baseUrl, key)
    override suspend fun saveKey(key: String) = agent.saveKey(key)
    override suspend fun addProvider(name: String, baseUrl: String, key: String) = agent.addProvider(name, baseUrl, key)
    override suspend fun checkProviderKey(id: String, key: String) = agent.checkProviderKey(id, key)
    override suspend fun addCatalogProvider(id: String, key: String) = agent.addCatalogProvider(id, key)
    override suspend fun removeProvider(id: String) = agent.removeProvider(id)
    override suspend fun setMemoryOn(on: Boolean) = agent.setMemoryOn(on)
    override suspend fun setMemoryAuto(on: Boolean) = agent.setMemoryAuto(on)
    override suspend fun saveMemory(id: Long?, text: String, target: com.dsh.feature.settings.ui.MemoryTarget) = agent.saveMemory(id, text, target)
    override suspend fun removeMemory(id: Long) = agent.removeMemory(id)
    override suspend fun clearMemory() = agent.clearMemory()
    override fun openProviderSite(id: String) { ProviderCatalog.spec(id)?.let { openWebLink(context, it.siteUrl) } }
    override fun manageKeysOnSite() { openWebLink(context, "https://platform.deepseek.com/api_keys") }
    override suspend fun deleteKey() = agent.deleteKey()
    override fun setTheme(value: String) { HostTheme.setPreference(value) }
    override fun setLanguage(tag: String) { setLanguageTag(tag) }
    override fun setCodeSize(size: Int) { DshUserPrefs.codeSize = size }
    override fun setHaptics(on: Boolean) { DshUserPrefs.haptics = on }
    override fun setTextScalePercent(percent: Int) { DshUserPrefs.textScalePercent = percent }
    override fun setHighContrast(on: Boolean) { DshUserPrefs.highContrast = on }
    override fun setReducedMotion(on: Boolean) { DshUserPrefs.reducedMotion = on }
    override fun setAnnounceSummaries(on: Boolean) { DshUserPrefs.announceSummaries = on }
    override fun setDeveloperMode(on: Boolean) { DshUserPrefs.developerMode = on }
    override suspend fun setShowCodingView(on: Boolean): Boolean {
        val prev = d.ui.currentAppSettings
        val next = prev.copy(showCodingView = on)
        d.ui.currentAppSettings = next
        val res = runSuspendCatching {
            d.settingsRepository.updateSettings { it.copy(showCodingView = on) }
        }
        if (res.isFailure) d.ui.currentAppSettings = prev
        return res.isSuccess
    }
    override fun setDirectWebSearch(provider: String, customUrl: String) {
        saveSettings { it.copy(directSearchProvider = provider, directSearchCustomUrl = customUrl) }
    }
    override fun setImageGenProvider(provider: String) {
        saveSettings { it.copy(imageGenProvider = provider) }
    }
    override fun setAutoApprove(auto: Boolean) = agent.setAutoApprove(auto)
    override suspend fun setAgentLimit(current: com.dsh.core.data.AgentLimitValue, value: Long?) = agent.setAgentLimit(current, value)
    override suspend fun gitHubBegin() = agent.gitHubBegin()
    override suspend fun gitHubAwait() = agent.gitHubAwait()
    override fun gitHubErrorOf(t: Throwable) = agent.gitHubErrorOf(t)
    override fun gitHubSignOut() = agent.gitHubSignOut()
    override suspend fun readInstruction(scope: com.dsh.feature.settings.logic.InstructionScope) = agent.readInstruction(scope)
    override suspend fun saveInstruction(scope: com.dsh.feature.settings.logic.InstructionScope, text: String) = agent.saveInstruction(scope, text)
    override suspend fun deleteInstruction(scope: com.dsh.feature.settings.logic.InstructionScope) = agent.deleteInstruction(scope)
    override suspend fun setWebSearchApi(on: Boolean) = agent.setWebSearchApi(on)
    override suspend fun setWebSendQuestion(on: Boolean) = agent.setWebSendQuestion(on)
    override fun setClipboard(on: Boolean) = host.setClipboard(on)
    override fun setThirdPartyPlugins(on: Boolean) = host.setThirdPartyPlugins(on)
    override fun setNetworkFull(on: Boolean) = AgentNetworkPolicy.setFullAccess(on)
    override fun allowNetworkHost(host: String) = AgentNetworkPolicy.allowHost(host)
    override fun removeNetworkHost(host: String) = AgentNetworkPolicy.removeHost(host)
    override fun setWorkspaceShared(shared: Boolean) = host.setWorkspaceShared(shared)
    override suspend fun mcpAdd(http: Boolean, name: String, where: String, token: String?) = mcp.mcpAdd(http, name, where, token)
    override suspend fun mcpSave(http: Boolean, name: String, where: String, token: String?, envSecrets: Map<String, String>, editing: Boolean) =
        mcp.mcpSave(http, name, where, token, envSecrets, editing)
    override suspend fun mcpRemove(name: String) = mcp.mcpRemove(name)
    override suspend fun mcpInspect(name: String) = mcp.mcpInspect(name)
    override suspend fun mcpReconnect(name: String) = mcp.mcpReconnect(name)
    override suspend fun mcpTrustProject(sha256: String) = mcp.mcpTrustProject(sha256)
    override suspend fun mcpRevokeProject() = mcp.mcpRevokeProject()
    override suspend fun saveSubagent(spec: com.dsh.feature.settings.logic.SubagentSpec) = agent.saveSubagent(spec)
    override suspend fun deleteSubagent(id: String, scope: com.dsh.feature.settings.logic.ConfigScope, fileName: String?) =
        agent.deleteSubagent(id, scope, fileName)
    override suspend fun saveHook(
        editIndex: Int?,
        rule: com.dsh.feature.settings.logic.HookRule,
        expectedFingerprint: String?,
        expectedOccurrence: Int,
        expectedRevision: String?,
    ) = agent.saveHook(editIndex, rule, expectedFingerprint, expectedOccurrence, expectedRevision)
    override suspend fun deleteHook(
        index: Int,
        scope: com.dsh.feature.settings.logic.ConfigScope,
        expectedFingerprint: String?,
        expectedOccurrence: Int,
        expectedRevision: String?,
    ) = agent.deleteHook(index, scope, expectedFingerprint, expectedOccurrence, expectedRevision)
    override suspend fun hooksTrustProject(sha256: String) = agent.hooksTrustProject(sha256)
    override suspend fun hooksRevokeProject() = agent.hooksRevokeProject()
    override suspend fun saveSkill(spec: com.dsh.feature.settings.logic.SkillSpec) = agent.saveSkill(spec)
    override suspend fun deleteSkill(id: String, scope: com.dsh.feature.settings.logic.ConfigScope, fileName: String?) =
        agent.deleteSkill(id, scope, fileName)
    override suspend fun lspSetEnabled(id: String, enabled: Boolean) = mcp.lspSetEnabled(id, enabled)
    override suspend fun lspAdd(id: String, name: String, command: String, args: List<String>, extensionToLanguage: Map<String, String>) =
        mcp.lspAdd(id, name, command, args, extensionToLanguage)
    override suspend fun lspRemove(id: String) = mcp.lspRemove(id)
    override fun setLspAutoFeedErrors(on: Boolean) { DshUserPrefs.lspAutoFeedErrors = on }
    override suspend fun lspInstall(id: String) = mcp.lspInstall(id)
    override fun setAllowLanLocalModels(on: Boolean) { DshUserPrefs.allowLanLocalModels = on }
    override suspend fun sshGenerateKey(hostId: String, comment: String) = host.sshGenerateKey(hostId, comment)
    override suspend fun sshImportKey(hostId: String, privateKeyPem: String) = host.sshImportKey(hostId, privateKeyPem)
    override suspend fun sshDeleteKey(hostId: String) = host.sshDeleteKey(hostId)
    override suspend fun sshAddKnownHost(entry: String) = host.sshAddKnownHost(entry)
    override suspend fun sshStartForward(hostId: String, localPort: Int, remotePort: Int) =
        host.sshStartForward(hostId, localPort, remotePort)
    override suspend fun sshStopForward(tunnelId: String) = host.sshStopForward(tunnelId)
    override fun openLocalPortInBrowser(localPort: Int) = host.openLocalPortInBrowser(localPort)
    override suspend fun restartHost() = host.restartHost()
    override suspend fun setHostRunning(run: Boolean) = host.setHostRunning(run)
    override fun setSleep(minutes: Int) = host.setSleep(minutes)
    override fun setKeepBg(on: Boolean) = host.setKeepBg(on)
    override suspend fun selectHost(hostId: String) = host.selectHost(hostId)
    override suspend fun addGatewayHost(name: String, baseUrl: String, tlsFingerprint: String, token: String, transport: RemoteHostTransport) =
        host.addGatewayHost(name, baseUrl, tlsFingerprint, token, transport)
    override suspend fun pairRemoteQr(qrJson: String, transport: RemoteHostTransport) = host.pairRemoteQr(qrJson, transport)
    override suspend fun addSshHost(record: RemoteHostRecord) = host.addSshHost(record)
    override suspend fun replaceHostToken(hostId: String, token: String) = host.replaceHostToken(hostId, token)
    override suspend fun removeHost(hostId: String) = host.removeHost(hostId)
    override fun openTerminal() { d.onOpenTerminal() }
    override fun shareHostLog() = host.shareHostLog()
    override suspend fun clean(kind: String) = host.clean(kind)
    override fun exportSessions() = host.exportSessions()
    override fun restoreBackup() = host.restoreBackup()
    override fun setBiometric(on: Boolean) = host.setBiometric(on)
    override suspend fun wipeAll() = host.wipeAll()
    override fun setNotifDone(on: Boolean) = host.setNotifDone(on)
    override fun setNotifAsk(on: Boolean) { DshUserPrefs.notifAsk = on }
    override fun setNotifAuto(value: String) { DshUserPrefs.notifAuto = value }
    override fun openSystemNotifications() = host.openSystemNotifications()
    override suspend fun checkUpdates() = host.checkUpdates()
    override fun reportProblem() = host.shareHostLog()
    override fun whatsNew() = host.whatsNew()
    override fun licenses() = host.licenses()
}

/** Правило одобрения из пресетов Host: true — правки в папке без вопросов. */
internal fun approveState(hostId: String? = null): Boolean? {
    PendingAutoApprove.pending?.takeIf { hostId == null || it.first == hostId }?.let { return it.second }
    val current = HostPermissionPreset.current ?: return null
    if (HostPermissionPreset.options.isEmpty()) return null
    return "workspace" in current || ("write" in current && "danger" !in current)
}

internal fun shortDate(millis: Long): String {
    val d = java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
    val pattern = if (d.year == LocalDate.now().year) "d MMM" else "d MMM yyyy"
    return DateTimeFormatter.ofPattern(pattern, Locale.getDefault()).format(d).trimEnd('.')
}

internal fun uptime(context: Context, ms: Long): String {
    val m = (ms / 60_000).coerceAtLeast(0)
    return if (m >= 60) context.getString(R.string.settings_uptime_hm, m / 60, m % 60) else context.getString(R.string.settings_uptime_m, m.coerceAtLeast(1))
}

internal fun shortFingerprint(fp: String): String {
    val parts = fp.uppercase(Locale.ROOT).split(':').filter { it.isNotBlank() }
    return if (parts.size > 4) parts.take(2).joinToString(":") + "…" + parts.last() else fp
}

/** Баланс DeepSeek: `GET /user/balance`. Возвращает состояние ключа и (сумма, знак валюты). */
internal suspend fun fetchDeepSeekBalance(key: String): Pair<KeyState, Pair<Double, String>?> = withContext(Dispatchers.IO) {
    runSuspendCatching {
        val req = okhttp3.Request.Builder()
            .url("https://api.deepseek.com/user/balance")
            .header("Authorization", "Bearer ${key.trim()}")
            .get()
            .build()
        keyClient.newCall(req).execute().use { response ->
            when {
                response.code == 401 || response.code == 403 -> KeyState.Bad to null
                response.isSuccessful -> {
                    val body = readBoundedResponseText(response.body, MAX_KEY_CHECK_BODY_BYTES)
                    val amount = body?.let { com.dsh.core.model.parseDeepSeekBalance(it) }
                    KeyState.Ok to amount?.let { it.amount.toDouble() to it.currency }
                }
                else -> KeyState.Offline to null
            }
        }
    }.getOrElse { KeyState.Offline to null }
}
