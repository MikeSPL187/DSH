package com.dsh

import com.dsh.core.model.HostDescriptor
import com.dsh.core.model.McpLiveInspection
import com.dsh.core.model.McpLiveSummary
import com.dsh.core.model.McpProjectReloadInfo
import com.dsh.core.model.PluginRowInfo
import com.dsh.core.model.runSuspendCatching
import com.dsh.feature.settings.logic.ApiKeyVault
import com.dsh.feature.settings.ui.McpRow
import com.dsh.feature.settings.ui.McpStatus
import com.dsh.feature.settings.ui.McpUi
import com.dsh.runtime.host.LspServers
import com.dsh.runtime.host.McpProjectTrust
import com.dsh.runtime.host.McpSecretSyncQueue
import com.dsh.runtime.host.McpServers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Операции настройки MCP- и LSP-серверов, вынесенные из [DshSettingsRoute].
 */
internal class SettingsMcpActions(
    private val d: SettingsDeps,
    private val hostId: String,
    private val mcpServers: McpServers,
    private val mcpSyncQueue: McpSecretSyncQueue,
    private val mcpProjectTrust: McpProjectTrust,
    private val lspServers: LspServers,
    private val lspInstaller: com.dsh.runtime.host.LspServerInstaller,
    private val currentMcpList: () -> List<McpServers.Server>,
    private val onMcpChanged: () -> Unit,
    private val onLspChanged: () -> Unit,
) {
    suspend fun mcpAdd(http: Boolean, name: String, where: String, token: String?): Boolean =
        mcpSave(http = http, name = name, where = where, token = token, envSecrets = emptyMap(), editing = false)

    suspend fun mcpSave(
        http: Boolean,
        name: String,
        where: String,
        token: String?,
        envSecrets: Map<String, String>,
        editing: Boolean,
    ): Boolean {
        val prev = if (editing) currentMcpList().firstOrNull { it.name == name } else null
        val mergedEnvRefs = LinkedHashMap<String, String>().apply {
            prev?.credentialEnv?.let(::putAll)
            envSecrets.keys.forEach { key ->
                if (McpServers.validEnvKey(key)) {
                    put(key, McpServers.envRefOf(name, key))
                }
            }
        }
        val server = if (http) {
            McpServers.Server(
                name = name,
                kind = McpServers.HTTP,
                url = where,
                hasToken = (token != null) || (prev?.hasToken == true),
            )
        } else {
            val (command, args) = McpServers.splitCommand(where) ?: return false
            McpServers.Server(
                name = name,
                kind = McpServers.STDIO,
                command = command,
                args = args,
                credentialEnv = mergedEnvRefs,
            )
        }
        // Сначала валидируем и сохраняем конфигурацию сервера, чтобы не оставлять «осиротевшие» секреты
        // в ApiKeyVault / очереди синхронизации при невалидном имени, URL, команде или сбое патч-слоя.
        val ok = withContext(Dispatchers.IO) { runSuspendCatching { mcpServers.put(server) }.isSuccess }
        if (!ok) return false
        // Секреты (HTTP-токен и credentialEnv) сохраняются в ApiKeyVault; если Host не запущен,
        // ставятся в McpSecretSyncQueue для отложенной синхронизации при следующем старте Host.
        val pendingSecrets = LinkedHashMap<String, String>()
        if (http && token != null) pendingSecrets[server.tokenRef] = token
        if (!http) {
            envSecrets.forEach { (key, value) ->
                val ref = mergedEnvRefs[key] ?: return@forEach
                pendingSecrets[ref] = value
            }
        }
        // Снимаем резервную копию прежних значений секретов для полного отката при сбое Keystore (DSH-084).
        val priorVaultSecrets = LinkedHashMap<String, String?>()
        withContext(Dispatchers.IO) {
            for (ref in pendingSecrets.keys) {
                val vKey = mcpSyncQueue.vaultKeyFor(ref)
                priorVaultSecrets[ref] = if (ApiKeyVault.has(vKey)) ApiKeyVault.use(vKey) { it } else null
            }
        }
        val writtenRefs = mutableListOf<String>()
        val isLocalHost = hostId == HostDescriptor.Local().id
        for ((ref, secretValue) in pendingSecrets) {
            val vKey = mcpSyncQueue.vaultKeyFor(ref)
            val savedVault = withContext(Dispatchers.IO) { ApiKeyVault.save(vKey, secretValue) }
            if (!savedVault) {
                // Откатываем все уже записанные секреты и саму запись сервера как при создании, так и при editing=true (DSH-084).
                for (rollbackRef in writtenRefs.asReversed()) {
                    val rk = mcpSyncQueue.vaultKeyFor(rollbackRef)
                    val oldVal = priorVaultSecrets[rollbackRef]
                    if (oldVal != null) {
                        withContext(Dispatchers.IO) { ApiKeyVault.save(rk, oldVal) }
                        val restoredNow = if (isLocalHost) {
                            runSuspendCatching { d.repository.plugins.setCredential(hostId, rollbackRef, oldVal) }.getOrDefault(false)
                        } else false
                        withContext(Dispatchers.IO) {
                            if (restoredNow) mcpSyncQueue.markSynced(rollbackRef)
                            else mcpSyncQueue.enqueue(rollbackRef, McpSecretSyncQueue.Action.SET)
                        }
                    } else {
                        withContext(Dispatchers.IO) { ApiKeyVault.delete(rk) }
                        val unsetNow = if (isLocalHost) {
                            runSuspendCatching { d.repository.plugins.unsetCredential(hostId, rollbackRef) }.getOrDefault(false)
                        } else false
                        withContext(Dispatchers.IO) {
                            if (unsetNow) mcpSyncQueue.markSynced(rollbackRef)
                            else mcpSyncQueue.enqueue(rollbackRef, McpSecretSyncQueue.Action.UNSET)
                        }
                    }
                }
                withContext(Dispatchers.IO) {
                    runSuspendCatching {
                        if (editing && prev != null) mcpServers.put(prev) else mcpServers.remove(name)
                    }
                }
                onMcpChanged()
                return false
            }
            writtenRefs += ref
            // Локальные секреты MCP телефона никогда не отправляются на удалённый Host:
            // если сейчас активен удалённый хост, ставим запись в очередь синхронизации для локального Host.
            val syncedNow = if (isLocalHost) {
                runSuspendCatching {
                    d.repository.plugins.setCredential(hostId, ref, secretValue)
                }.getOrDefault(false)
            } else {
                false
            }
            withContext(Dispatchers.IO) {
                if (syncedNow) mcpSyncQueue.markSynced(ref)
                else mcpSyncQueue.enqueue(ref, McpSecretSyncQueue.Action.SET)
            }
        }
        onMcpChanged()
        return true
    }

    suspend fun mcpRemove(name: String): Boolean {
        val server = currentMcpList().firstOrNull { it.name == name } ?: return false
        val ok = withContext(Dispatchers.IO) { runSuspendCatching { mcpServers.remove(name) }.isSuccess }
        if (ok) {
            val refs = buildList {
                if (server.hasToken) add(server.tokenRef)
                addAll(server.credentialEnv.values)
            }
            val isLocalHost = hostId == HostDescriptor.Local().id
            for (ref in refs) {
                withContext(Dispatchers.IO) { ApiKeyVault.delete(mcpSyncQueue.vaultKeyFor(ref)) }
                val removedNow = if (isLocalHost) {
                    runSuspendCatching { d.repository.plugins.unsetCredential(hostId, ref) }.getOrDefault(false)
                } else {
                    false
                }
                withContext(Dispatchers.IO) {
                    if (removedNow) mcpSyncQueue.markSynced(ref)
                    else mcpSyncQueue.enqueue(ref, McpSecretSyncQueue.Action.UNSET)
                }
            }
        }
        onMcpChanged()
        return ok
    }

    suspend fun mcpInspect(name: String): McpLiveInspection? =
        runSuspendCatching { d.repository.plugins.mcpInspect(hostId, name) }.getOrNull()

    suspend fun mcpReconnect(name: String): McpLiveSummary? {
        val res = runSuspendCatching { d.repository.plugins.mcpReconnect(hostId, name) }.getOrNull()
        onMcpChanged()
        return res
    }

    suspend fun mcpTrustProject(sha256: String): Boolean {
        val saved = withContext(Dispatchers.IO) {
            runSuspendCatching { mcpProjectTrust.trustProject(d.activeProjectDir, sha256) }.isSuccess
        }
        if (!saved) return false
        runSuspendCatching {
            d.repository.plugins.mcpReloadProject(hostId, "/workspace/${d.activeProjectDir.name}", sha256)
        }
        onMcpChanged()
        return true
    }

    suspend fun mcpRevokeProject(): Boolean {
        val revoked = withContext(Dispatchers.IO) {
            runSuspendCatching { mcpProjectTrust.revokeProject(d.activeProjectDir) }.isSuccess
        }
        onMcpChanged()
        return revoked
    }

    suspend fun lspSetEnabled(id: String, enabled: Boolean): Boolean {
        val ok = withContext(Dispatchers.IO) { runSuspendCatching { lspServers.setEnabled(id, enabled) }.getOrDefault(false) }
        onLspChanged()
        return ok
    }

    suspend fun lspAdd(
        id: String,
        name: String,
        command: String,
        args: List<String>,
        extensionToLanguage: Map<String, String>,
    ): Boolean {
        val ok = withContext(Dispatchers.IO) {
            runSuspendCatching {
                lspServers.put(
                    LspServers.Server(
                        id = id,
                        name = name,
                        command = command,
                        args = args,
                        extensionToLanguage = extensionToLanguage,
                        enabled = true,
                        builtin = false,
                    ),
                )
            }.isSuccess
        }
        onLspChanged()
        return ok
    }

    suspend fun lspRemove(id: String): Boolean {
        val ok = withContext(Dispatchers.IO) { runSuspendCatching { lspServers.remove(id) }.getOrDefault(false) }
        onLspChanged()
        return ok
    }

    suspend fun lspInstall(id: String): Result<Unit> {
        val res = lspInstaller.install(id)
        onLspChanged()
        return res
    }
}

/**
 * Строки «MCP-серверов»: запись `mcp-<имя>` в Host активна — «работает», упала — «ошибка», ещё нет — «после
 * перезапуска». Перезапуск нужен, когда есть сервер без записи или запись без сервера (удалён после запуска).
 */
internal fun mcpUi(
    servers: List<McpServers.Server>,
    rows: List<PluginRowInfo>,
    hostUp: Boolean,
    restartNeeded: Boolean = false,
    settled: Boolean = true,
    projectMcp: McpProjectReloadInfo? = null,
    pendingSecretSyncs: Int = 0,
): McpUi {
    val phases = rows.mapNotNull { r -> r.entryId?.substringAfterLast(':')?.takeIf { it.startsWith("mcp-") }?.let { it to r.phase } }.toMap()
    val list = servers.map { s ->
        val status = when {
            !hostUp -> McpStatus.STOPPED
            phases[s.entryId] == "active" -> McpStatus.OK
            phases[s.entryId] == "failed" -> McpStatus.ERROR
            restartNeeded -> McpStatus.PENDING
            !settled -> McpStatus.STARTING
            else -> McpStatus.ERROR
        }
        McpRow(
            name = s.name,
            http = s.kind == McpServers.HTTP,
            where = if (s.kind == McpServers.HTTP) s.url else McpServers.formatCommand(s.command, s.args),
            hasToken = s.hasToken,
            status = status,
            credentialEnvKeys = s.credentialEnv.keys.sorted(),
        )
    }
    return McpUi(
        servers = list,
        restartNeeded = restartNeeded,
        projectMcp = projectMcp,
        pendingSecretSyncs = pendingSecretSyncs,
    )
}
