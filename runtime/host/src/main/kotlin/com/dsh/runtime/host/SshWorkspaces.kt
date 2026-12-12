package com.dsh.runtime.host

import com.dsh.core.model.RemoteHostRecord
import com.dsh.core.model.RemoteHostTransport
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest

/**
 * Монтирование SSH-воркспейсов (`@deepseek-ai/dsh-ssh`, `dsh-fs-ssh`, `dsh-subprocess-ssh`, `dsh-sandbox-ssh`)
 * в `cordis.patch.yml` (`WebAppPatchStore.KIND_SSH`).
 *
 * Когда выбран локальный телефон или HTTPS-шлюз, блок `KIND_SSH` полностью очищается.
 * Когда выбран SSH-хост, Host запускается локально на телефоне, но все файловые/процессные операции
 * маршрутизируются поверх OpenSSH ControlMaster + SHA-256 верифицированного удалённого хелпера.
 */
class SshWorkspaces(
    private val layout: RuntimeLayout,
    private val keyManager: SshKeyManager? = null,
) {

    fun sshBinaryAvailable(): Boolean {
        val sshPath = File(layout.rootfsDir, "usr/bin/ssh").toPath()
        return Files.isRegularFile(sshPath, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(sshPath)
    }

    fun fingerprint(record: RemoteHostRecord?): String {
        val raw = if (record == null || record.transport != RemoteHostTransport.SSH) {
            "none"
        } else {
            listOf(
                record.id,
                record.sshHost.trim(),
                record.sshWorkspace.trim(),
                record.sshHelperPath.trim(),
                record.sshHelperHash.trim().lowercase(),
                record.sshLaunchKind.trim(),
                record.sshNodePath.trim(),
            ).joinToString("|")
        }
        return MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    fun restartNeeded(record: RemoteHostRecord?): Boolean {
        val applied = File(layout.runtimeMetaDir, "ssh-applied.sha256")
        val target = fingerprint(record)
        val isSsh = record != null && record.transport == RemoteHostTransport.SSH
        if (!applied.isFile && !isSsh) return false
        return runCatching { applied.readText().trim() }.getOrNull() != target
    }

    fun markApplied(fp: String) {
        val applied = File(layout.runtimeMetaDir, "ssh-applied.sha256")
        applied.parentFile?.mkdirs()
        WebAppPatchStore.atomicWrite(applied, fp)
    }

    /** Подготовить или затереть временный `0600` SSH-ключ сессии при переключении транспорта. */
    suspend fun prepareIdentityIfPresent(record: RemoteHostRecord?) {
        val mgr = keyManager ?: return
        // Сначала всегда затираем временные ключи и блоки .ssh/config любых других SSH-хостов,
        // чтобы при переключении SSH A -> SSH B на диске оставался ключ только активного хоста.
        mgr.wipeAllMaterializedKeys()
        if (record == null || record.transport != RemoteHostTransport.SSH) {
            return
        }
        if (mgr.hasKey(record.id)) {
            mgr.materializeForSession(record.id, record.sshHost.trim()).getOrThrow()
        }
    }

    /** Применить (или снять при `record == null`) блок `KIND_SSH` в `cordis.patch.yml`. */
    suspend fun applyActiveSsh(record: RemoteHostRecord?): String {
        val patch = webAppPatchFile(layout)
        val fp = fingerprint(record)
        if (record == null || record.transport != RemoteHostTransport.SSH) {
            keyManager?.wipeAllMaterializedKeys()
            if (patch.isFile) {
                WebAppPatchStore.replaceKind(patch, WebAppPatchStore.KIND_SSH, emptyList())
            }
            return fp
        }
        val error = validate(record)
        require(error == null) { error ?: "invalid SSH workspace config" }
        require(patch.isFile) { "dsh-web-app patch layer is missing" }
        if (keyManager != null) {
            prepareIdentityIfPresent(record)
        }
        WebAppPatchStore.replaceKind(
            patch,
            WebAppPatchStore.KIND_SSH,
            listOf("active" to renderBody(record)),
        )
        return fp
    }

    companion object {
        private const val MAX_HOST_LEN = 255
        private const val MAX_PATH_LEN = 4096
        private val HOST_USER_HOST_REGEX = Regex("^(?:[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}@)?[A-Za-z0-9][A-Za-z0-9._-]{0,253}$")
        private val HASH_REGEX = Regex("^[0-9a-fA-F]{64}$")

        private fun isSafeRemoteAbsPath(path: String, allowTrailingSlash: Boolean = true): Boolean {
            if (path.length !in 1..MAX_PATH_LEN) return false
            if (!path.startsWith("/")) return false
            if (!allowTrailingSlash && path.length > 1 && path.endsWith("/")) return false
            if (path.any { it == '\u0000' || it.isISOControl() }) return false
            val segments = path.split('/')
            if (segments.any { it == ".." }) return false
            return true
        }

        fun validate(record: RemoteHostRecord): String? {
            if (record.transport != RemoteHostTransport.SSH) return "not an SSH record"
            val host = record.sshHost.trim()
            if (host.length !in 1..MAX_HOST_LEN || !HOST_USER_HOST_REGEX.matches(host) || ".." in host || host.endsWith("-")) {
                return "invalid SSH host alias"
            }
            val ws = record.sshWorkspace.trim()
            if (!isSafeRemoteAbsPath(ws, allowTrailingSlash = true)) return "workspace must be an absolute path"
            val helper = record.sshHelperPath.trim()
            if (!isSafeRemoteAbsPath(helper, allowTrailingSlash = false) || helper == "/") return "helper path must be absolute"
            if (!HASH_REGEX.matches(record.sshHelperHash.trim())) return "helperHash must be 64 hex characters"
            val kind = record.sshLaunchKind.trim().ifBlank { "node-script" }
            if (kind != "node-script" && kind != "executable") return "launch kind must be node-script or executable"
            if (kind == "node-script") {
                val node = record.sshNodePath.trim().ifBlank { "/usr/bin/node" }
                if (!isSafeRemoteAbsPath(node, allowTrailingSlash = false) || node == "/") return "node path must be absolute"
            }
            return null
        }

        private fun q(s: String): String = JsonPrimitive(s).toString()

        internal fun renderBody(record: RemoteHostRecord): String {
            val kind = record.sshLaunchKind.trim().ifBlank { "node-script" }
            val node = record.sshNodePath.trim().ifBlank { "/usr/bin/node" }
            val launchYaml = if (kind == "executable") {
                "          kind: \"executable\""
            } else {
                "          kind: \"node-script\"\n          node: ${q(node)}"
            }
            return buildString {
                appendLine("- insert:")
                appendLine("    - id: ssh-connection")
                appendLine("      name: \"@deepseek-ai/dsh-ssh\"")
                appendLine("      config:")
                appendLine("        host: ${q(record.sshHost.trim())}")
                appendLine("        helper: ${q(record.sshHelperPath.trim())}")
                appendLine("        helperHash: ${q(record.sshHelperHash.trim().lowercase())}")
                appendLine("        workspace: ${q(record.sshWorkspace.trim())}")
                appendLine("        launch:")
                appendLine(launchYaml)
                appendLine("    - id: ssh-fs")
                appendLine("      name: \"@deepseek-ai/dsh-fs-ssh\"")
                appendLine("    - id: ssh-subprocess")
                appendLine("      name: \"@deepseek-ai/dsh-subprocess-ssh\"")
                appendLine("    - id: ssh-sandbox")
                appendLine("      name: \"@deepseek-ai/dsh-sandbox-ssh\"")
            }.trimEnd()
        }
    }
}
