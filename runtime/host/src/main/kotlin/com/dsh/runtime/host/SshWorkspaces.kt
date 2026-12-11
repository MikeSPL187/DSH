package com.dsh.runtime.host

import com.dsh.core.model.RemoteHostRecord
import com.dsh.core.model.RemoteHostTransport
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.security.MessageDigest

/**
 * Монтирование SSH-воркспейсов (`@deepseek-ai/dsh-ssh`, `dsh-fs-ssh`, `dsh-subprocess-ssh`, `dsh-sandbox-ssh`)
 * в `cordis.patch.yml` (`WebAppPatchStore.KIND_SSH`).
 *
 * Когда выбран локальный телефон или HTTPS-шлюз, блок `KIND_SSH` полностью очищается.
 * Когда выбран SSH-хост, Host запускается локально на телефоне, но все файловые/процессные операции
 * маршрутизируются поверх OpenSSH ControlMaster + SHA-256 верифицированного удалённого хелпера.
 */
class SshWorkspaces(private val layout: RuntimeLayout) {

    fun sshBinaryAvailable(): Boolean = File(layout.rootfsDir, "usr/bin/ssh").exists()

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
        if (!applied.isFile && record == null) return false
        return runCatching { applied.readText().trim() }.getOrNull() != target
    }

    fun markApplied(fp: String) {
        val applied = File(layout.runtimeMetaDir, "ssh-applied.sha256")
        applied.parentFile?.mkdirs()
        WebAppPatchStore.atomicWrite(applied, fp)
    }

    /** Применить (или снять при `record == null`) блок `KIND_SSH` в `cordis.patch.yml`. */
    fun applyActiveSsh(record: RemoteHostRecord?): String {
        val patch = webAppPatchFile(layout)
        val fp = fingerprint(record)
        if (record == null || record.transport != RemoteHostTransport.SSH) {
            if (patch.isFile) {
                WebAppPatchStore.replaceKind(patch, WebAppPatchStore.KIND_SSH, emptyList())
            }
            return fp
        }
        val error = validate(record)
        require(error == null) { error ?: "invalid SSH workspace config" }
        require(patch.isFile) { "dsh-web-app patch layer is missing" }
        WebAppPatchStore.replaceKind(
            patch,
            WebAppPatchStore.KIND_SSH,
            listOf("active" to renderBody(record)),
        )
        return fp
    }

    companion object {
        private val HOST_REGEX = Regex("^[a-zA-Z0-9][a-zA-Z0-9_.@-]*$")
        private val HASH_REGEX = Regex("^[0-9a-fA-F]{64}$")

        fun validate(record: RemoteHostRecord): String? {
            if (record.transport != RemoteHostTransport.SSH) return "not an SSH record"
            if (!HOST_REGEX.matches(record.sshHost.trim())) return "invalid SSH host alias"
            val ws = record.sshWorkspace.trim()
            if (!ws.startsWith("/") || '\n' in ws || '\r' in ws) return "workspace must be an absolute path"
            val helper = record.sshHelperPath.trim()
            if (!helper.startsWith("/") || '\n' in helper || '\r' in helper) return "helper path must be absolute"
            if (!HASH_REGEX.matches(record.sshHelperHash.trim())) return "helperHash must be 64 hex characters"
            val kind = record.sshLaunchKind.trim().ifBlank { "node-script" }
            if (kind != "node-script" && kind != "executable") return "launch kind must be node-script or executable"
            if (kind == "node-script") {
                val node = record.sshNodePath.trim().ifBlank { "/usr/bin/node" }
                if (!node.startsWith("/") || '\n' in node || '\r' in node) return "node path must be absolute"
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
