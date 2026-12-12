package com.dsh.runtime.host

import com.dsh.core.model.SecretTokenStore
import com.dsh.core.model.WorkspacePathGuard
import com.dsh.core.model.parseBoundedJson
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.PosixFilePermissions
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Управление клиентскими SSH-ключами `Ed25519` для удалённых SSH-хостов:
 * - закрытый ключ (`OPENSSH PRIVATE KEY`) хранится ТОЛЬКО в [SecretTokenStore] (`ApiKeyVault`, AES-GCM)
 *   под ключом `"ssh_key_<hostId>"` и никогда не показывается и не копируется наружу;
 * - публичная метаинформация (`ssh-ed25519 AAAA...` и `SHA256:...`) лежит в `ssh-keys.json`;
 * - на время активной SSH-сессии / туннеля ключ материализуется с правами `0600` в
 *   `root/.dsh/tmp/ssh-id/<hostId>.key`, а при отключении затирается нулями (`0x00` + `fd.sync()`) и удаляется.
 */
class SshKeyManager(
    private val layout: RuntimeLayout,
    private val tokenStore: SecretTokenStore,
    private val metaFile: File = File(layout.runtimeMetaDir, "ssh-keys.json"),
) {
    @Serializable
    data class KeyMetadata(
        val hostId: String,
        val publicKey: String,
        val fingerprintSha256: String,
        val comment: String = "",
        val createdAt: Long = 0L,
    )

    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    fun keyVaultRef(hostId: String): String {
        val clean = requireValidHostId(hostId)
        return "ssh_key_$clean"
    }

    fun hasKey(hostId: String): Boolean {
        val clean = hostId.trim()
        if (!HOST_ID_REGEX.matches(clean)) return false
        return tokenStore.has("ssh_key_$clean")
    }

    fun getKeyMetadata(hostId: String): KeyMetadata? = synchronized(lock) {
        val clean = hostId.trim()
        if (!HOST_ID_REGEX.matches(clean)) return null
        readAllMetaLocked().firstOrNull { it.hostId == clean }
            ?.takeIf { tokenStore.has("ssh_key_$clean") }
    }

    fun listKeys(): List<KeyMetadata> = synchronized(lock) {
        readAllMetaLocked().filter { tokenStore.has("ssh_key_${it.hostId}") }
    }

    suspend fun generateEd25519(hostId: String, comment: String = ""): Result<KeyMetadata> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            val cleanHostId = requireValidHostId(hostId)
            val cleanComment = sanitizeComment(comment).ifEmpty { "dsh-$cleanHostId" }
            val generatedPem = generateViaProotSshKeygenOrNull(cleanComment)
                ?: generateViaJcaEd25519(cleanComment)
            persistValidatedKey(cleanHostId, generatedPem, overrideComment = cleanComment)
        }
    }

    fun importPrivateKey(hostId: String, rawPem: String): Result<KeyMetadata> = runCatching {
        val cleanHostId = requireValidHostId(hostId)
        persistValidatedKey(cleanHostId, rawPem, overrideComment = null)
    }

    suspend fun materializeForSession(hostId: String, sshHost: String): Result<File> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            val cleanHostId = requireValidHostId(hostId)
            val cleanSshHost = sshHost.trim()
            require(HOST_USER_HOST_REGEX.matches(cleanSshHost) && ".." !in cleanSshHost && !cleanSshHost.endsWith("-")) {
                "Invalid SSH host alias"
            }
            val ref = keyVaultRef(cleanHostId)
            val keyFile = tokenStore.use(ref) { rawPem ->
                val parsed = parseOpenSshEd25519PrivateKey(rawPem)
                val idDir = File(layout.rootfsDir, "root/.dsh/tmp/ssh-id")
                ensurePrivateDir(idDir)
                val target = File(idDir, "$cleanHostId.key")
                check(!WorkspacePathGuard.isSymlink(target)) { "Refusing symlinked SSH identity target" }
                writePrivateFileAtomically(target, parsed.normalizedPem.toByteArray(Charsets.US_ASCII))
                target
            } ?: error("SSH private key is missing in secure vault for $cleanHostId")

            synchronized(lock) {
                upsertSshConfigBlockLocked(cleanHostId, cleanSshHost)
            }
            keyFile
        }
    }

    fun wipeMaterializedKey(hostId: String) {
        val cleanHostId = hostId.trim()
        if (!HOST_ID_REGEX.matches(cleanHostId)) return
        synchronized(lock) {
            val idFile = File(layout.rootfsDir, "root/.dsh/tmp/ssh-id/$cleanHostId.key")
            zeroWipeAndDelete(idFile)
            removeSshConfigBlockLocked(cleanHostId)
        }
    }

    fun wipeAllMaterializedKeys() {
        synchronized(lock) {
            val idDir = File(layout.rootfsDir, "root/.dsh/tmp/ssh-id")
            if (idDir.isDirectory && !WorkspacePathGuard.isSymlink(idDir)) {
                idDir.listFiles()?.forEach { zeroWipeAndDelete(it) }
            }
            stripAllManagedSshConfigBlocksLocked()
        }
    }

    fun deleteKey(hostId: String): Boolean {
        val clean = hostId.trim()
        if (!HOST_ID_REGEX.matches(clean)) return false
        wipeMaterializedKey(clean)
        tokenStore.delete("ssh_key_$clean")
        synchronized(lock) {
            val before = readAllMetaLocked()
            val after = before.filterNot { it.hostId == clean }
            if (after.size != before.size) {
                writeAllMetaLocked(after)
            }
        }
        return true
    }

    fun addKnownHostEntry(entry: String): Boolean {
        val lines = entry.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
        if (lines.isEmpty()) return false
        for (line in lines) {
            if (!isValidKnownHostLine(line)) return false
        }
        synchronized(lock) {
            val sshDir = File(layout.rootfsDir, "root/.ssh")
            ensurePrivateDir(sshDir)
            val knownHosts = File(sshDir, "known_hosts")
            if (knownHosts.exists() && WorkspacePathGuard.isSymlink(knownHosts)) return false
            val existing = if (knownHosts.isFile) {
                runCatching { knownHosts.readLines(Charsets.UTF_8) }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            val merged = LinkedHashSet<String>()
            existing.map { it.trim() }.filter { it.isNotEmpty() }.forEach { merged += it }
            lines.forEach { merged += it }
            val text = merged.joinToString("\n") + "\n"
            writePrivateFileAtomically(knownHosts, text.toByteArray(Charsets.UTF_8))
        }
        return true
    }

    private fun persistValidatedKey(
        cleanHostId: String,
        rawPem: String,
        overrideComment: String?,
    ): KeyMetadata {
        val parsed = parseOpenSshEd25519PrivateKey(rawPem)
        val effectiveComment = sanitizeComment(overrideComment ?: parsed.comment)
        val pubB64 = Base64.getEncoder().encodeToString(parsed.publicKeyBlob)
        val pubLine = if (effectiveComment.isEmpty()) {
            "ssh-ed25519 $pubB64"
        } else {
            "ssh-ed25519 $pubB64 $effectiveComment"
        }
        check(tokenStore.save("ssh_key_$cleanHostId", parsed.normalizedPem)) {
            "Failed to encrypt SSH key in Android Keystore"
        }
        val meta = KeyMetadata(
            hostId = cleanHostId,
            publicKey = pubLine,
            fingerprintSha256 = parsed.fingerprintSha256,
            comment = effectiveComment,
            createdAt = System.currentTimeMillis(),
        )
        synchronized(lock) {
            val updated = readAllMetaLocked().filterNot { it.hostId == cleanHostId } + meta
            writeAllMetaLocked(updated)
        }
        return meta
    }

    private suspend fun generateViaProotSshKeygenOrNull(comment: String): String? {
        if (!layout.prootBinary.isFile) return null
        val keygenPath = File(layout.rootfsDir, "usr/bin/ssh-keygen").toPath()
        val hasKeygen = Files.isRegularFile(keygenPath, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(keygenPath)
        if (!hasKeygen) return null

        val runId = UUID.randomUUID().toString()
        val hostTempDir = File(layout.rootfsDir, "root/.dsh/tmp/ssh-gen-$runId")
        val guestKeyPath = "/root/.dsh/tmp/ssh-gen-$runId/id_ed25519"
        val hostPrivFile = File(hostTempDir, "id_ed25519")
        val hostPubFile = File(hostTempDir, "id_ed25519.pub")
        ensurePrivateDir(hostTempDir)
        try {
            runCatching { layout.ensureIdentityOverlays() }
            val exec = ProotCommandBuilder.buildExec(
                layout = layout,
                argv = listOf(
                    "/usr/bin/ssh-keygen",
                    "-q",
                    "-t",
                    "ed25519",
                    "-a",
                    "64",
                    "-N",
                    "",
                    "-C",
                    comment,
                    "-f",
                    guestKeyPath,
                ),
            )
            return coroutineScope {
                val pb = ProcessBuilder(exec.command)
                pb.directory(layout.baseDir)
                pb.environment().putAll(exec.environment)
                pb.redirectErrorStream(true)
                val proc = runCatching { pb.start() }.getOrNull() ?: return@coroutineScope null
                val timedOut = AtomicBoolean(false)
                val watchdog = launch {
                    delay(15_000L)
                    timedOut.set(true)
                    proc.destroyForcibly()
                }
                try {
                    proc.inputStream.use { it.readBytes() }
                    val done = proc.waitFor(15L, TimeUnit.SECONDS)
                    if (!done || timedOut.get() || proc.exitValue() != 0 || !hostPrivFile.isFile) {
                        null
                    } else {
                        hostPrivFile.readText(Charsets.UTF_8)
                    }
                } catch (ce: CancellationException) {
                    proc.destroyForcibly()
                    throw ce
                } catch (_: Throwable) {
                    null
                } finally {
                    watchdog.cancel()
                    if (proc.isAlive) proc.destroyForcibly()
                }
            }
        } finally {
            zeroWipeAndDelete(hostPrivFile)
            zeroWipeAndDelete(hostPubFile)
            hostTempDir.listFiles()?.forEach { zeroWipeAndDelete(it) }
            runCatching { hostTempDir.delete() }
        }
    }

    private fun upsertSshConfigBlockLocked(hostId: String, sshHost: String) {
        val sshDir = File(layout.rootfsDir, "root/.ssh")
        ensurePrivateDir(sshDir)
        val configFile = File(sshDir, "config")
        check(!configFile.exists() || !WorkspacePathGuard.isSymlink(configFile)) { "Refusing symlinked .ssh/config" }
        val hostPattern = sshHost.substringAfter('@').trim()
        require(HOST_ONLY_REGEX.matches(hostPattern) && ".." !in hostPattern && !hostPattern.endsWith("-")) {
            "Invalid SSH hostname pattern"
        }
        val current = if (configFile.isFile) configFile.readText(Charsets.UTF_8) else ""
        val stripped = removeConfigBlockFromText(current, hostId).trimEnd()
        val block = buildString {
            appendLine("# begin-dsh-ssh-host: $hostId")
            appendLine("Host $hostPattern")
            appendLine("    IdentityFile /root/.dsh/tmp/ssh-id/$hostId.key")
            appendLine("    IdentitiesOnly yes")
            appendLine("    StrictHostKeyChecking accept-new")
            appendLine("    UserKnownHostsFile /root/.ssh/known_hosts")
            append("# end-dsh-ssh-host: $hostId")
        }
        val next = if (stripped.isEmpty()) "$block\n" else "$stripped\n\n$block\n"
        writePrivateFileAtomically(configFile, next.toByteArray(Charsets.UTF_8))
    }

    private fun removeSshConfigBlockLocked(hostId: String) {
        val configFile = File(layout.rootfsDir, "root/.ssh/config")
        if (!configFile.isFile || WorkspacePathGuard.isSymlink(configFile)) return
        val current = runCatching { configFile.readText(Charsets.UTF_8) }.getOrNull() ?: return
        val next = removeConfigBlockFromText(current, hostId)
        if (next != current) {
            writePrivateFileAtomically(configFile, next.toByteArray(Charsets.UTF_8))
        }
    }

    private fun stripAllManagedSshConfigBlocksLocked() {
        val configFile = File(layout.rootfsDir, "root/.ssh/config")
        if (!configFile.isFile || WorkspacePathGuard.isSymlink(configFile)) return
        val current = runCatching { configFile.readText(Charsets.UTF_8) }.getOrNull() ?: return
        val kept = ArrayList<String>()
        var skipping = false
        for (line in current.lines()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("# begin-dsh-ssh-host:")) {
                skipping = true
                continue
            }
            if (skipping) {
                if (trimmed.startsWith("# end-dsh-ssh-host:")) {
                    skipping = false
                }
                continue
            }
            kept += line
        }
        while (kept.isNotEmpty() && kept.last().isBlank()) kept.removeAt(kept.lastIndex)
        val next = if (kept.isEmpty()) "" else kept.joinToString("\n") + "\n"
        if (next != current) {
            writePrivateFileAtomically(configFile, next.toByteArray(Charsets.UTF_8))
        }
    }

    private fun readAllMetaLocked(): List<KeyMetadata> {
        if (!metaFile.isFile || WorkspacePathGuard.isSymlink(metaFile)) return emptyList()
        val raw = runCatching { metaFile.readText(Charsets.UTF_8) }.getOrNull() ?: return emptyList()
        return runCatching {
            val el = json.parseBoundedJson(raw)
            json.decodeFromJsonElement<List<KeyMetadata>>(el)
        }.getOrDefault(emptyList())
    }

    private fun writeAllMetaLocked(items: List<KeyMetadata>) {
        metaFile.parentFile?.mkdirs()
        val tmp = File(metaFile.parentFile, ".${metaFile.name}.tmp-${System.nanoTime()}")
        try {
            FileOutputStream(tmp).use {
                it.write(json.encodeToString(items).toByteArray(Charsets.UTF_8))
                it.fd.sync()
            }
            if (!tmp.renameTo(metaFile)) error("cannot write ${metaFile.name}")
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    companion object {
        private val HOST_ID_REGEX = Regex("^[A-Za-z0-9._-]{1,64}$")
        private val HOST_USER_HOST_REGEX = Regex("^(?:[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}@)?[A-Za-z0-9][A-Za-z0-9._-]{0,253}$")
        private val HOST_ONLY_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,253}$")
        private val BASE64_TOKEN_REGEX = Regex("^[A-Za-z0-9+/]+={0,2}$")
        private val ALLOWED_KNOWN_HOST_KEY_TYPES = setOf(
            "ssh-ed25519",
            "sk-ssh-ed25519@openssh.com",
            "ecdsa-sha2-nistp256",
            "ecdsa-sha2-nistp384",
            "ecdsa-sha2-nistp521",
            "sk-ecdsa-sha2-nistp256@openssh.com",
            "ssh-rsa",
            "rsa-sha2-256",
            "rsa-sha2-512",
        )

        internal fun requireValidHostId(hostId: String): String {
            val clean = hostId.trim()
            require(HOST_ID_REGEX.matches(clean) && clean != "." && clean != "..") { "Invalid SSH hostId" }
            return clean
        }

        internal fun sanitizeComment(comment: String): String =
            comment.trim().filter { !it.isISOControl() && it != '\n' && it != '\r' }.take(128)

        internal fun isValidKnownHostLine(line: String): Boolean {
            if (line.length > 8192 || line.any { it.isISOControl() }) return false
            if (line.startsWith("@")) return false
            val parts = line.split(Regex("\\s+"))
            if (parts.size < 3) return false
            val hostsField = parts[0]
            val keyType = parts[1]
            val keyB64 = parts[2]
            if (hostsField.isEmpty() || keyType !in ALLOWED_KNOWN_HOST_KEY_TYPES) return false
            if (keyB64.length < 32 || !BASE64_TOKEN_REGEX.matches(keyB64)) return false
            return runCatching { Base64.getDecoder().decode(keyB64) }.isSuccess
        }

        internal fun generateViaJcaEd25519(comment: String): String =
            OpenSshEd25519Codec.generateViaJcaEd25519(comment)

        internal fun parseOpenSshEd25519PrivateKey(rawPem: String): OpenSshEd25519Codec.ParsedEd25519Key =
            OpenSshEd25519Codec.parsePrivateKey(rawPem)

        internal fun removeConfigBlockFromText(text: String, hostId: String): String {
            val begin = "# begin-dsh-ssh-host: $hostId"
            val end = "# end-dsh-ssh-host: $hostId"
            val kept = ArrayList<String>()
            var skipping = false
            for (line in text.lines()) {
                val trimmed = line.trim()
                if (trimmed == begin) {
                    skipping = true
                    continue
                }
                if (skipping) {
                    if (trimmed == end) {
                        skipping = false
                    }
                    continue
                }
                kept += line
            }
            while (kept.isNotEmpty() && kept.last().isBlank()) kept.removeAt(kept.lastIndex)
            return if (kept.isEmpty()) "" else kept.joinToString("\n") + "\n"
        }

        private fun ensurePrivateDir(dir: File) {
            if (!dir.exists()) dir.mkdirs()
            check(dir.isDirectory && !WorkspacePathGuard.isSymlink(dir)) { "Invalid private SSH directory: ${dir.name}" }
            runCatching {
                Files.setPosixFilePermissions(dir.toPath(), PosixFilePermissions.fromString("rwx------"))
            }
            dir.setReadable(false, false)
            dir.setWritable(false, false)
            dir.setExecutable(false, false)
            dir.setReadable(true, true)
            dir.setWritable(true, true)
            dir.setExecutable(true, true)
        }

        private fun applyMode0600(file: File) {
            runCatching {
                Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rw-------"))
            }
            file.setExecutable(false, false)
            file.setReadable(false, false)
            file.setWritable(false, false)
            file.setReadable(true, true)
            file.setWritable(true, true)
        }

        private fun writePrivateFileAtomically(target: File, bytes: ByteArray) {
            val parent = target.parentFile ?: error("Missing parent directory")
            ensurePrivateDir(parent)
            val tmp = File(parent, ".${target.name}.tmp-${System.nanoTime()}")
            try {
                FileOutputStream(tmp).use { out ->
                    applyMode0600(tmp)
                    out.write(bytes)
                    out.fd.sync()
                }
                applyMode0600(tmp)
                if (!tmp.renameTo(target)) {
                    error("Cannot atomically replace ${target.name}")
                }
                applyMode0600(target)
            } finally {
                if (tmp.exists()) zeroWipeAndDelete(tmp)
            }
        }

        private fun zeroWipeAndDelete(file: File) {
            if (!file.exists()) return
            if (!WorkspacePathGuard.isSymlink(file) && file.isFile) {
                val len = file.length().coerceIn(0L, 128L * 1024L).toInt()
                if (len > 0) {
                    runCatching {
                        FileOutputStream(file).use { out ->
                            out.write(ByteArray(len))
                            out.fd.sync()
                        }
                    }
                }
            }
            runCatching { file.delete() }
        }
    }
}
