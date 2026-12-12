package com.dsh.runtime.host

import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Менеджер локального SSH Port Forwarding (`ssh -N -T -L 127.0.0.1:<localPort>:127.0.0.1:<remotePort>`)
 * поверх `proot` OpenSSH для предпросмотра веб-серверов удалённого SSH-воркспейса в браузере телефона.
 */
class SshPortForwarder(
    private val layout: RuntimeLayout,
    private val keyManager: SshKeyManager? = null,
    private val activeHostIdProvider: () -> String? = { null },
    private val blockedPortsProvider: () -> Set<Int> = { emptySet() },
) {
    data class TunnelInfo(
        val id: String,
        val hostId: String,
        val sshHost: String,
        val localPort: Int,
        val remotePort: Int,
        val startedAtMs: Long,
    ) {
        val browserUrl: String get() = "http://127.0.0.1:$localPort"
    }

    private data class RunningTunnel(
        val info: TunnelInfo,
        val process: Process,
    )

    private val mutex = Mutex()
    private val watcherScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = LinkedHashMap<String, RunningTunnel>()
    private val _tunnelsFlow = MutableStateFlow<List<TunnelInfo>>(emptyList())
    val tunnelsFlow: StateFlow<List<TunnelInfo>> = _tunnelsFlow.asStateFlow()

    suspend fun startForward(
        hostId: String,
        sshHost: String,
        localPort: Int,
        remotePort: Int,
    ): Result<TunnelInfo> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            val cleanHostId = SshKeyManager.requireValidHostId(hostId)
            val cleanSshHost = sshHost.trim()
            val blocked = blockedPortsProvider()

            mutex.withLock {
                require(running.values.none { it.info.localPort == localPort }) {
                    "Local port $localPort is already forwarded"
                }
                check(layout.prootBinary.isFile && SshWorkspaces(layout).sshBinaryAvailable()) {
                    "OpenSSH client is not installed in Linux rootfs"
                }

                runCatching { layout.ensureIdentityOverlays() }
                File(layout.rootfsDir, "root/.ssh").mkdirs()

                val hasKey = if (keyManager?.hasKey(cleanHostId) == true) {
                    keyManager.materializeForSession(cleanHostId, cleanSshHost).getOrThrow()
                    true
                } else {
                    false
                }

                val argv = buildForwardArgv(
                    hostId = cleanHostId,
                    sshHost = cleanSshHost,
                    localPort = localPort,
                    remotePort = remotePort,
                    hasIdentityKey = hasKey,
                    blockedPorts = blocked,
                )
                val exec = ProotCommandBuilder.buildExec(
                    layout = layout,
                    argv = argv,
                )
                val pb = ProcessBuilder(exec.command)
                pb.directory(layout.baseDir)
                pb.environment().putAll(exec.environment)
                pb.redirectErrorStream(true)
                val proc = pb.start()
                val stderrBuf = ByteArrayOutputStream()

                // Фоновое чтение вывода ssh, чтобы не блокировался pipe и сохранялась причина отказа.
                val readerThread = Thread(
                    {
                        runCatching {
                            proc.inputStream.use { stream ->
                                val buf = ByteArray(2048)
                                while (true) {
                                    val n = stream.read(buf)
                                    if (n < 0) break
                                    synchronized(stderrBuf) {
                                        if (stderrBuf.size() < MAX_STDERR_BYTES) {
                                            val keep = minOf(n, MAX_STDERR_BYTES - stderrBuf.size())
                                            stderrBuf.write(buf, 0, keep)
                                        }
                                    }
                                }
                            }
                        }
                    },
                    "dsh-ssh-fwd-log",
                ).apply {
                    isDaemon = true
                    start()
                }

                delay(STARTUP_GRACE_MS)
                if (!proc.isAlive) {
                    readerThread.join(300L)
                    val rawErr = synchronized(stderrBuf) { stderrBuf.toString(Charsets.UTF_8.name()) }
                    val cleanErr = SecretScrubber.scrub(rawErr.trim()).take(260)
                    maybeWipeKeyIfIdleLocked(cleanHostId)
                    error(cleanErr.ifEmpty { "SSH tunnel exited with code ${proc.exitValue()}" })
                }

                val info = TunnelInfo(
                    id = UUID.randomUUID().toString(),
                    hostId = cleanHostId,
                    sshHost = cleanSshHost,
                    localPort = localPort,
                    remotePort = remotePort,
                    startedAtMs = System.currentTimeMillis(),
                )
                running[info.id] = RunningTunnel(info, proc)
                publishLocked()

                watcherScope.launch {
                    runCatching { proc.waitFor() }
                    mutex.withLock {
                        if (running.remove(info.id) != null) {
                            publishLocked()
                            maybeWipeKeyIfIdleLocked(cleanHostId)
                        }
                    }
                }
                info
            }
        }
    }

    suspend fun stopForward(tunnelId: String): Boolean = withContext(Dispatchers.IO) {
        val entry = mutex.withLock {
            val removed = running.remove(tunnelId) ?: return@withLock null
            publishLocked()
            removed
        } ?: return@withContext false

        terminateProcess(entry.process)
        mutex.withLock {
            maybeWipeKeyIfIdleLocked(entry.info.hostId)
        }
        true
    }

    suspend fun stopForHost(hostId: String) = withContext(Dispatchers.IO) {
        val clean = hostId.trim()
        val toStop = mutex.withLock {
            val matched = running.values.filter { it.info.hostId == clean }
            matched.forEach { running.remove(it.info.id) }
            if (matched.isNotEmpty()) publishLocked()
            matched
        }
        toStop.forEach { terminateProcess(it.process) }
        mutex.withLock {
            maybeWipeKeyIfIdleLocked(clean)
        }
    }

    suspend fun stopAll() = withContext(Dispatchers.IO) {
        val all = mutex.withLock {
            val copy = running.values.toList()
            running.clear()
            publishLocked()
            copy
        }
        all.forEach { terminateProcess(it.process) }
        mutex.withLock {
            all.map { it.info.hostId }.distinct().forEach { maybeWipeKeyIfIdleLocked(it) }
        }
    }

    private fun publishLocked() {
        _tunnelsFlow.value = running.values.map { it.info }
    }

    private fun maybeWipeKeyIfIdleLocked(hostId: String) {
        if (keyManager == null) return
        val stillHasTunnel = running.values.any { it.info.hostId == hostId }
        val isActiveHost = activeHostIdProvider() == hostId
        if (!stillHasTunnel && !isActiveHost) {
            keyManager.wipeMaterializedKey(hostId)
        }
    }

    private fun terminateProcess(process: Process) {
        runCatching {
            if (process.isAlive) {
                process.destroy()
                if (!process.waitFor(500L, TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly()
                    process.waitFor(500L, TimeUnit.MILLISECONDS)
                }
            }
        }
    }

    companion object {
        const val MIN_UNPRIVILEGED_PORT = 1024
        const val MAX_PORT = 65535
        private const val STARTUP_GRACE_MS = 450L
        private const val MAX_STDERR_BYTES = 8 * 1024
        private val HOST_USER_HOST_REGEX = Regex("^(?:[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}@)?[A-Za-z0-9][A-Za-z0-9._-]{0,253}$")

        internal fun buildForwardArgv(
            hostId: String,
            sshHost: String,
            localPort: Int,
            remotePort: Int,
            hasIdentityKey: Boolean,
            blockedPorts: Set<Int> = emptySet(),
        ): List<String> {
            val cleanHostId = SshKeyManager.requireValidHostId(hostId)
            val cleanSshHost = sshHost.trim()
            require(localPort in MIN_UNPRIVILEGED_PORT..MAX_PORT) {
                "Local port must be between $MIN_UNPRIVILEGED_PORT and $MAX_PORT"
            }
            require(remotePort in MIN_UNPRIVILEGED_PORT..MAX_PORT) {
                "Remote port must be between $MIN_UNPRIVILEGED_PORT and $MAX_PORT"
            }
            require(localPort !in blockedPorts) {
                "Local port $localPort is reserved by DSH runtime"
            }
            require(
                HOST_USER_HOST_REGEX.matches(cleanSshHost) &&
                    ".." !in cleanSshHost &&
                    !cleanSshHost.startsWith("-") &&
                    !cleanSshHost.endsWith("-"),
            ) {
                "Invalid SSH host alias"
            }
            return buildList {
                add("/usr/bin/ssh")
                add("-N")
                add("-T")
                add("-L")
                add("127.0.0.1:$localPort:127.0.0.1:$remotePort")
                add("-o")
                add("BatchMode=yes")
                add("-o")
                add("ExitOnForwardFailure=yes")
                add("-o")
                add("GatewayPorts=no")
                add("-o")
                add("ForwardAgent=no")
                add("-o")
                add("StrictHostKeyChecking=accept-new")
                add("-o")
                add("UserKnownHostsFile=/root/.ssh/known_hosts")
                add("-o")
                add("ServerAliveInterval=30")
                add("-o")
                add("ServerAliveCountMax=3")
                if (hasIdentityKey) {
                    add("-i")
                    add("/root/.dsh/tmp/ssh-id/$cleanHostId.key")
                    add("-o")
                    add("IdentitiesOnly=yes")
                }
                add("--")
                add(cleanSshHost)
            }
        }
    }
}
