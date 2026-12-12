package com.dsh.feature.hosts

import com.dsh.core.model.HostDescriptor
import com.dsh.core.model.RemoteHostRecord
import com.dsh.core.model.RemoteHostRegistrySnapshot
import com.dsh.core.model.RemoteHostTransport
import com.dsh.core.model.SecretTokenStore
import com.dsh.core.model.WorkspacePathGuard
import com.dsh.core.model.parseBoundedJson
import com.dsh.core.protocol.HostTransportFactory
import com.dsh.core.protocol.TlsFingerprint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/**
 * Реестр удалённых хостов (`remote-hosts.json` + Keystore [SecretTokenStore]).
 *
 * Инварианты:
 * - На диск попадают ТОЛЬКО метаданные ([RemoteHostRecord]); токены живут исключительно в [tokenStore].
 * - Удалённые HTTPS/Cloud хосты обязаны иметь валидный HTTPS URL и SHA-256 [RemoteHostRecord.tlsFingerprint] (fail-closed).
 * - Сохранение токена в [tokenStore] выполняется до записи метаданных; при сбое Keystore запись не добавляется.
 */
class RemoteHostRegistry(
    private val file: File,
    private val tokenStore: SecretTokenStore,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val mutex = Mutex()
    private val _state = MutableStateFlow(RemoteHostRegistrySnapshot())
    val state: StateFlow<RemoteHostRegistrySnapshot> = _state.asStateFlow()

    @Volatile
    private var loaded = false

    @Volatile
    var isCorrupted: Boolean = false
        private set

    @Volatile
    var lastCorruptBackup: File? = null
        private set

    suspend fun load(): RemoteHostRegistrySnapshot = mutex.withLock {
        if (loaded) return@withLock _state.value
        val snapshot = withContext(Dispatchers.IO) { readSnapshot() }
        _state.value = snapshot
        loaded = true
        snapshot
    }

    /** Явный сброс блокировки записи после ручного восстановления/подтверждения пользователем. */
    suspend fun resetCorruptedState() = mutex.withLock {
        isCorrupted = false
    }

    suspend fun addGateway(record: RemoteHostRecord, token: String): Result<RemoteHostRecord> = mutex.withLock {
        ensureLoadedLocked()
        if (isCorrupted) return@withLock Result.failure(IllegalStateException("Remote host registry is corrupted"))
        val validationError = validateGateway(record, token)
        if (validationError != null) return@withLock Result.failure(IllegalArgumentException(validationError))

        val canonicalFp = TlsFingerprint.parse(record.tlsFingerprint)?.canonicalHex()
        val normalizedUrl = record.baseUrl.trim().trimEnd('/')
        val resolvedId = record.id.trim().ifBlank { "host_" + sha256Hex(normalizedUrl).take(16) }
        if (!isSafeRemoteHostId(resolvedId)) {
            return@withLock Result.failure(IllegalArgumentException("Invalid or reserved remote host id"))
        }
        val clean = record.copy(
            id = resolvedId,
            name = record.name.trim(),
            baseUrl = normalizedUrl,
            tlsFingerprint = canonicalFp,
            addedAt = record.addedAt.takeIf { it > 0L } ?: System.currentTimeMillis(),
        )
        val existing = _state.value.hosts.firstOrNull { it.id == clean.id }
        val previousToken = if (existing != null) {
            withContext(Dispatchers.IO) { tokenStore.use(existing.tokenVaultRef) { it } }
        } else {
            null
        }
        val savedToken = withContext(Dispatchers.IO) { tokenStore.save(clean.tokenVaultRef, token.trim()) }
        if (!savedToken) {
            if (previousToken != null && !tokenStore.has(clean.tokenVaultRef)) {
                withContext(Dispatchers.IO) { tokenStore.save(clean.tokenVaultRef, previousToken) }
            }
            return@withLock Result.failure(IllegalStateException("Failed to encrypt and store host token in Keystore"))
        }
        val nextHosts = _state.value.hosts.filterNot { it.id == clean.id } + clean
        val next = _state.value.copy(hosts = nextHosts)
        val persisted = withContext(Dispatchers.IO) { writeSnapshot(next) }
        if (!persisted) {
            withContext(Dispatchers.IO) {
                if (previousToken != null) {
                    tokenStore.save(clean.tokenVaultRef, previousToken)
                } else {
                    tokenStore.delete(clean.tokenVaultRef)
                }
            }
            return@withLock Result.failure(IllegalStateException("Failed to persist remote host metadata"))
        }
        _state.value = next
        Result.success(clean)
    }

    suspend fun addSsh(record: RemoteHostRecord): Result<RemoteHostRecord> = mutex.withLock {
        ensureLoadedLocked()
        if (isCorrupted) return@withLock Result.failure(IllegalStateException("Remote host registry is corrupted"))
        val validationError = validateSsh(record)
        if (validationError != null) return@withLock Result.failure(IllegalArgumentException(validationError))

        val resolvedId = record.id.trim().ifBlank {
            "ssh_" + sha256Hex("${record.sshHost.trim()}:${record.sshWorkspace.trim()}").take(16)
        }
        if (!isSafeRemoteHostId(resolvedId)) {
            return@withLock Result.failure(IllegalArgumentException("Invalid or reserved remote host id"))
        }
        val clean = record.copy(
            id = resolvedId,
            name = record.name.trim(),
            transport = RemoteHostTransport.SSH,
            baseUrl = "",
            tlsFingerprint = null,
            sshHost = record.sshHost.trim(),
            sshWorkspace = record.sshWorkspace.trim(),
            sshHelperPath = record.sshHelperPath.trim(),
            sshHelperHash = record.sshHelperHash.trim().lowercase(),
            sshLaunchKind = record.sshLaunchKind.trim().ifBlank { "node-script" },
            sshNodePath = record.sshNodePath.trim().ifBlank { "/usr/bin/node" },
            addedAt = record.addedAt.takeIf { it > 0L } ?: System.currentTimeMillis(),
        )
        val nextHosts = _state.value.hosts.filterNot { it.id == clean.id } + clean
        val next = _state.value.copy(hosts = nextHosts)
        val persisted = withContext(Dispatchers.IO) { writeSnapshot(next) }
        if (!persisted) {
            return@withLock Result.failure(IllegalStateException("Failed to persist SSH host metadata"))
        }
        _state.value = next
        Result.success(clean)
    }

    suspend fun remove(hostId: String): Boolean = mutex.withLock {
        ensureLoadedLocked()
        if (isCorrupted) return@withLock false
        if (!isSafeRemoteHostId(hostId)) return@withLock false
        val target = _state.value.hosts.firstOrNull { it.id == hostId }
        val remaining = _state.value.hosts.filterNot { it.id == hostId }
        val nextActive = if (_state.value.activeHostId == hostId) HostDescriptor.Local().id else _state.value.activeHostId
        val next = RemoteHostRegistrySnapshot(activeHostId = nextActive, hosts = remaining)
        val persisted = withContext(Dispatchers.IO) { writeSnapshot(next) }
        if (!persisted) return@withLock false
        withContext(Dispatchers.IO) {
            tokenStore.delete(target?.tokenVaultRef ?: "remote_host_$hostId")
        }
        _state.value = next
        true
    }

    suspend fun replaceToken(hostId: String, token: String): Boolean = mutex.withLock {
        ensureLoadedLocked()
        if (isCorrupted) return@withLock false
        if (!isSafeRemoteHostId(hostId)) return@withLock false
        val target = _state.value.hosts.firstOrNull { it.id == hostId } ?: return@withLock false
        val trimmed = token.trim()
        if (trimmed.length !in 16..4096 || trimmed.any { it.isWhitespace() || it.isISOControl() }) return@withLock false
        val previousToken = withContext(Dispatchers.IO) { tokenStore.use(target.tokenVaultRef) { it } }
        val saved = withContext(Dispatchers.IO) { tokenStore.save(target.tokenVaultRef, trimmed) }
        if (!saved && previousToken != null && !tokenStore.has(target.tokenVaultRef)) {
            withContext(Dispatchers.IO) { tokenStore.save(target.tokenVaultRef, previousToken) }
        }
        saved
    }

    suspend fun <T> withToken(hostId: String, block: suspend (String) -> T): T? {
        val target = _state.value.hosts.firstOrNull { it.id == hostId } ?: return null
        return tokenStore.use(target.tokenVaultRef, block)
    }

    fun tokenLast4(hostId: String): String? = tokenStore.last4("remote_host_$hostId")

    fun tokenLost(hostId: String): Boolean = tokenStore.lost("remote_host_$hostId")

    fun hasToken(hostId: String): Boolean = tokenStore.has("remote_host_$hostId")

    suspend fun setActiveHost(hostId: String): Boolean = mutex.withLock {
        ensureLoadedLocked()
        if (isCorrupted) return@withLock false
        val validTarget = hostId == HostDescriptor.Local().id || _state.value.hosts.any { it.id == hostId }
        val nextId = if (validTarget) hostId else HostDescriptor.Local().id
        val now = System.currentTimeMillis()
        val updatedHosts = _state.value.hosts.map {
            if (it.id == nextId) it.copy(lastConnectedAt = now) else it
        }
        val next = RemoteHostRegistrySnapshot(activeHostId = nextId, hosts = updatedHosts)
        val persisted = withContext(Dispatchers.IO) { writeSnapshot(next) }
        if (!persisted) return@withLock false
        _state.value = next
        true
    }

    fun find(hostId: String): RemoteHostRecord? = _state.value.hosts.firstOrNull { it.id == hostId }

    private suspend fun ensureLoadedLocked() {
        if (!loaded) {
            _state.value = withContext(Dispatchers.IO) { readSnapshot() }
            loaded = true
        }
    }

    private fun readSnapshot(): RemoteHostRegistrySnapshot {
        if (!file.exists()) {
            isCorrupted = false
            return RemoteHostRegistrySnapshot()
        }
        if (!file.isFile || WorkspacePathGuard.isSymlink(file)) {
            isCorrupted = true
            return RemoteHostRegistrySnapshot()
        }
        return runCatching {
            val raw = file.readText(Charsets.UTF_8)
            val el = json.parseBoundedJson(raw)
            val decoded = json.decodeFromJsonElement(RemoteHostRegistrySnapshot.serializer(), el)
            val safeHosts = decoded.hosts.filter { isSafeRemoteHostId(it.id) }
            val safeActive = if (
                decoded.activeHostId == HostDescriptor.Local().id ||
                safeHosts.any { it.id == decoded.activeHostId }
            ) {
                decoded.activeHostId
            } else {
                HostDescriptor.Local().id
            }
            isCorrupted = false
            RemoteHostRegistrySnapshot(activeHostId = safeActive, hosts = safeHosts)
        }.getOrElse {
            isCorrupted = true
            backupCorruptFile()
            RemoteHostRegistrySnapshot()
        }
    }

    private fun backupCorruptFile() {
        val parent = file.parentFile ?: return
        val backup = File(parent, "${file.name}.corrupt-${System.currentTimeMillis()}")
        runCatching {
            file.copyTo(backup, overwrite = true)
            lastCorruptBackup = backup
        }
    }

    private fun writeSnapshot(snapshot: RemoteHostRegistrySnapshot): Boolean = runCatching {
        if (isCorrupted) return false
        if (WorkspacePathGuard.isSymlink(file)) return false
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, ".${file.name}.tmp-${System.nanoTime()}")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(json.encodeToString(RemoteHostRegistrySnapshot.serializer(), snapshot).toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            if (!tmp.renameTo(file)) error("cannot replace ${file.name}")
            true
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }.getOrDefault(false)

    companion object {
        private val SAFE_HOST_ID_REGEX = Regex("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}$")
        private val SSH_HOST_REGEX = Regex("^[a-zA-Z0-9][a-zA-Z0-9_.@-]*$")
        private val SHA256_HEX_REGEX = Regex("^[0-9a-fA-F]{64}$")

        fun isSafeRemoteHostId(id: String): Boolean {
            if (id.isBlank() || id != id.trim()) return false
            if (id.equals(HostDescriptor.Local().id, ignoreCase = true)) return false
            if (id.contains("..")) return false
            return SAFE_HOST_ID_REGEX.matches(id)
        }

        private fun validateOptionalHostId(rawId: String): String? {
            if (rawId.isEmpty()) return null
            if (rawId.trim().equals(HostDescriptor.Local().id, ignoreCase = true)) {
                return "Host id '${HostDescriptor.Local().id}' is reserved for the local host"
            }
            if (!isSafeRemoteHostId(rawId)) return "Invalid remote host id"
            return null
        }

        fun validateGateway(record: RemoteHostRecord, token: String): String? {
            validateOptionalHostId(record.id)?.let { return it }
            if (record.name.isBlank()) return "Host name is required"
            if (record.transport == RemoteHostTransport.SSH) return "Use addSsh for SSH transport"
            val url = record.baseUrl.trim().toHttpUrlOrNull() ?: return "Invalid host URL"
            val loopback = HostTransportFactory.isLoopbackHost(url.host)
            if (!loopback && !url.isHttps) return "Remote hosts require HTTPS"
            val fp = runCatching { TlsFingerprint.parse(record.tlsFingerprint) }
                .getOrElse { return it.message ?: "Invalid TLS fingerprint" }
            if (!loopback && fp == null) return "SHA-256 TLS fingerprint is required for remote hosts"
            val t = token.trim()
            if (t.length !in 16..4096 || t.any { it.isWhitespace() || it.isISOControl() }) {
                return "Device token must be 16–4096 printable characters"
            }
            return null
        }

        fun validateSsh(record: RemoteHostRecord): String? {
            validateOptionalHostId(record.id)?.let { return it }
            if (record.name.isBlank()) return "SSH host name is required"
            val host = record.sshHost.trim()
            if (!SSH_HOST_REGEX.matches(host)) return "Invalid SSH host alias"
            val ws = record.sshWorkspace.trim()
            if (!ws.startsWith("/") || ws.contains('\n') || ws.contains('\r')) return "Remote workspace must be an absolute path"
            val helper = record.sshHelperPath.trim()
            if (!helper.startsWith("/") || helper.contains('\n') || helper.contains('\r')) return "SSH helper path must be absolute"
            if (!SHA256_HEX_REGEX.matches(record.sshHelperHash.trim())) return "SSH helper SHA-256 hash must be 64 hex characters"
            val launch = record.sshLaunchKind.trim().ifBlank { "node-script" }
            if (launch != "node-script" && launch != "executable") return "Launch kind must be node-script or executable"
            if (launch == "node-script") {
                val node = record.sshNodePath.trim().ifBlank { "/usr/bin/node" }
                if (!node.startsWith("/") || node.contains('\n') || node.contains('\r')) return "Remote Node path must be absolute"
            }
            return null
        }

        private fun sha256Hex(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}
