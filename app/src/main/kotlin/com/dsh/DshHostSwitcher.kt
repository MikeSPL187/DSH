package com.dsh

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Транзакционное переключение активного хоста (`local-host` ⇄ удалённый HTTPS / SSH, DSH-039)
 * и фильтр WebSocket EOF для [DshApplication].
 */
internal suspend fun DshApplication.switchToHostImpl(hostId: String, workspacePath: String): Result<Unit> =
    hostSwitchMutex.withLock {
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
                withContext(NonCancellable) {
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
                val hadSsh = withContext(Dispatchers.IO) {
                    val need = sshWorkspaces.restartNeeded(null)
                    if (need) sshWorkspaces.applyActiveSsh(null)
                    need
                }
                val startRes = com.dsh.core.model.runSuspendCatching {
                    val runnerStatus = hostRunner.statusFlow.value
                    val livePort = if (runnerStatus.phase == com.dsh.runtime.host.RuntimePhase.RUNNING) runnerStatus.port else null
                    val liveToken = if (runnerStatus.phase == com.dsh.runtime.host.RuntimePhase.RUNNING) {
                        runnerStatus.token ?: localHostToken
                    } else null
                    suspend fun startAndBindLocal() {
                        val started = runtimeManager.start(workspacePath).getOrThrow()
                        val port = started.port ?: localHostPort
                        check(port > 1 && bindLocalHost(port, started.token ?: localHostToken, localId)) {
                            getString(R.string.settings_local_host_auth_failed)
                        }
                    }
                    if (hadSsh) {
                        com.dsh.core.model.runSuspendCatching { runtimeManager.stop() }
                        startAndBindLocal()
                    } else if (livePort != null && livePort > 1) {
                        if (!bindLocalHost(livePort, liveToken, localId)) {
                            startAndBindLocal()
                        }
                    } else {
                        startAndBindLocal()
                    }
                }
                if (startRes.isFailure) {
                    if (hadSsh && previousSsh != null) {
                        withContext(NonCancellable + Dispatchers.IO) {
                            com.dsh.core.model.runSuspendCatching { sshWorkspaces.applyActiveSsh(previousSsh) }
                        }
                    }
                    restorePreviousClient()
                    throw startRes.exceptionOrNull()!!
                }
                if (hadSsh) {
                    withContext(Dispatchers.IO) {
                        sshWorkspaces.markApplied(sshWorkspaces.applyActiveSsh(null))
                    }
                }
                if (!remoteHostRegistry.setActiveHost(localId)) {
                    if (hadSsh && previousSsh != null) {
                        withContext(NonCancellable + Dispatchers.IO) {
                            val rollbackFp = com.dsh.core.model.runSuspendCatching { sshWorkspaces.applyActiveSsh(previousSsh) }.getOrNull()
                            if (rollbackFp != null) sshWorkspaces.markApplied(rollbackFp)
                        }
                    }
                    restorePreviousClient()
                    error(getString(R.string.settings_host_persist_failed))
                }
                return@runSuspendCatching
            }
            val record = remoteHostRegistry.find(hostId)
                ?: error(getString(R.string.settings_host_not_found, hostId))
            com.dsh.core.model.runSuspendCatching { sshPortForwarder.stopAll() }
            if (record.transport == com.dsh.core.model.RemoteHostTransport.SSH) {
                val fp = withContext(Dispatchers.IO) {
                    sshWorkspaces.applyActiveSsh(record)
                }
                val sshStart = com.dsh.core.model.runSuspendCatching {
                    com.dsh.core.model.runSuspendCatching { runtimeManager.stop() }
                    val started = runtimeManager.start(workspacePath).getOrThrow()
                    val port = started.port ?: localHostPort
                    check(port > 1 && bindLocalHost(port, started.token ?: localHostToken, record.id)) {
                        getString(R.string.settings_ssh_host_auth_failed)
                    }
                }
                suspend fun rollbackSshRuntime() {
                    var reboundFreshLocal = false
                    withContext(NonCancellable + Dispatchers.IO) {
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
                withContext(Dispatchers.IO) { sshWorkspaces.markApplied(fp) }
                if (!remoteHostRegistry.setActiveHost(record.id)) {
                    rollbackSshRuntime()
                    error(getString(R.string.settings_host_persist_failed))
                }
            } else {
                bindRemoteHost(record, force = true).getOrThrow()
                if (!remoteHostRegistry.setActiveHost(record.id)) {
                    restorePreviousClient()
                    error(getString(R.string.settings_host_persist_failed))
                }
                withContext(Dispatchers.IO) { sshKeyManager.wipeAllMaterializedKeys() }
            }
        }
    }

/**
 * Принудительно отвязать клиент и мост от удалённого хоста (например, после удаления активного
 * удалённого хоста, когда локальный Linux не может запуститься), вернув заглушку `127.0.0.1:1`.
 */
internal suspend fun DshApplication.detachToLocalPlaceholder(
    localId: String = com.dsh.core.model.HostDescriptor.Local().id,
) = hostSwitchMutex.withLock {
    withContext(NonCancellable) {
        val placeholderUrl = "http://127.0.0.1:1"
        defaultClient.rebind(placeholderUrl, okHttpClient, localId)
        dshRepository.plugins.bindBridge(com.dsh.core.bridge.BridgeRegistry(placeholderUrl, okHttpClient))
        boundRemoteKey = null
        com.dsh.core.model.runSuspendCatching { remoteHostRegistry.setActiveHost(localId) }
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
