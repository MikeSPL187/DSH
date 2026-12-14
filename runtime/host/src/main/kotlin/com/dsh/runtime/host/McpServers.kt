package com.dsh.runtime.host

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import java.io.File

/**
 * MCP-серверы, добавленные в приложении: записи `@deepseek-ai/dsh-mcp-client` в слое патчей `dsh-web-app` (тот же,
 * что у плагинов из приложения), каждая — в блоке с меткой `# android-mcp: <имя>`. Реестр (без секретов) — в
 * личных файлах приложения; токен лежит в хранилище ключей Host, в записи — только ссылка ([tokenRef]).
 * Изменения вступают в силу после перезапуска Host.
 */
class McpServers(private val layout: RuntimeLayout, private val registryFile: File = File(layout.runtimeMetaDir, "mcp-servers.json")) {

    @Serializable
    data class Server(
        val name: String,
        /** `http` (Streamable HTTP) или `stdio` (команда в Linux на телефоне). */
        val kind: String,
        val url: String = "",
        val command: String = "",
        val args: List<String> = emptyList(),
        /** Есть ли токен: заголовок `Authorization: Bearer` из ссылки [tokenRef]. */
        val hasToken: Boolean = false,
        /** Секретные переменные окружения для stdio: имя переменной -> `credentialRef` в хранилище Host. */
        val credentialEnv: Map<String, String> = emptyMap(),
    ) {
        /** Id записи профиля: по нему Host сообщает состояние. */
        val entryId: String get() = "mcp-$name"
        val tokenRef: String get() = tokenRefOf(name)
    }

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    private fun backupCorruptRegistry(raw: String) {
        runCatching {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(raw.toByteArray(Charsets.UTF_8))
                .take(4)
                .joinToString("") { "%02x".format(it) }
            val corruptFile = File(registryFile.parentFile, "${registryFile.name}.corrupt-$digest")
            if (!corruptFile.exists()) {
                atomicWrite(corruptFile, raw)
            }
        }
    }

    /** Строгое чтение реестра: при повреждённом JSON сохраняет `.corrupt`-копию и бросает ошибку (DSH-085). */
    private fun readRegistryStrict(): List<Server> {
        if (!registryFile.isFile) return emptyList()
        val raw = registryFile.readText()
        val servers = try {
            json.decodeFromString<List<Server>>(raw)
        } catch (t: Exception) {
            backupCorruptRegistry(raw)
            throw IllegalStateException("Corrupted MCP registry: ${registryFile.name}", t)
        }
        if ("\"tokenTail\"" in raw) runCatching { atomicWrite(registryFile, json.encodeToString(servers)) }
        return servers
    }

    fun list(): List<Server> = runCatching { readRegistryStrict() }.getOrDefault(emptyList())

    fun fingerprint(): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(json.encodeToString(list()).toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    fun restartNeeded(): Boolean {
        val applied = File(layout.runtimeMetaDir, "mcp-applied.sha256")
        if (!applied.isFile && list().isEmpty()) return false
        return runCatching { applied.readText() }.getOrNull() != fingerprint()
    }

    fun markApplied(fingerprint: String) {
        val applied = File(layout.runtimeMetaDir, "mcp-applied.sha256")
        applied.parentFile?.mkdirs()
        atomicWrite(applied, fingerprint)
    }

    /** Reinstalling rootfs must remount the user's registered servers too. */
    fun applyToProfile(): String {
        val servers = list()
        val patch = webAppPatchFile(layout)
        if (!patch.isFile && servers.isEmpty()) return fingerprint()
        require(patch.isFile) { "dsh-web-app patch layer is missing" }
        WebAppPatchStore.replaceKind(patch, WebAppPatchStore.KIND_MCP, servers.map { it.name to renderBody(it) })
        return fingerprint()
    }

    /** Добавить или заменить сервер; блок в слое патчей пишется сразу. */
    fun put(server: Server) {
        require(validName(server.name)) { "bad name" }
        when (server.kind) {
            HTTP -> require(validUrl(server.url)) { "bad url" }
            STDIO -> {
                require(server.command.isNotBlank() && server.command.none { it.isWhitespace() }) { "bad command" }
                require(server.credentialEnv.keys.all(::validEnvKey)) { "bad env key" }
                require(server.credentialEnv.values.all(::validCredentialRef)) { "bad env ref" }
            }
            else -> error("bad kind")
        }
        val others = readRegistryStrict().filter { it.name != server.name }
        // Ссылка на токен не различает регистр и «-»/«_»: «a-b» и «A_B» делили бы один токен.
        require(others.none { it.tokenRef == server.tokenRef }) { "name taken" }
        val next = others + server
        save(next)
    }

    fun remove(name: String) = save(readRegistryStrict().filter { it.name != name })

    private fun save(servers: List<Server>) {
        // Проверяем наличие патч-слоя и применяем патч ДО фиксации реестра; при ошибке откатываем патч (DSH-084).
        // Если Linux rootfs ещё не установлен, сохраняем реестр — он применится в applyToProfile() при первом старте Host.
        val patch = webAppPatchFile(layout)
        if (!patch.isFile) {
            if (layout.rootfsDir.isDirectory) error("dsh-web-app patch layer is missing")
            registryFile.parentFile?.mkdirs()
            atomicWrite(registryFile, json.encodeToString(servers))
            return
        }
        val prevPatch = patch.readText()
        WebAppPatchStore.replaceKind(patch, WebAppPatchStore.KIND_MCP, servers.map { it.name to renderBody(it) })
        try {
            registryFile.parentFile?.mkdirs()
            atomicWrite(registryFile, json.encodeToString(servers))
        } catch (t: Throwable) {
            runCatching { atomicWrite(patch, prevPatch) }
            throw t
        }
    }

    companion object {
        const val HTTP = "http"
        const val STDIO = "stdio"
        private val NAME = Regex("^[A-Za-z0-9_-]{1,32}$")
        private val ENV_KEY = Regex("^[A-Z_][A-Z0-9_]{0,63}$")
        private val CRED_REF = Regex("^[A-Z0-9_]{1,128}$")

        /** Имя сервера `dsh-mcp-client`: `[A-Za-z0-9_-]{1,32}`. */
        fun validName(name: String): Boolean = NAME.matches(name)

        /** Допустимое имя переменной окружения (`API_KEY`, `GITHUB_TOKEN`). */
        fun validEnvKey(key: String): Boolean = ENV_KEY.matches(key)

        /** Допустимая ссылка на секрет в хранилище Host. */
        fun validCredentialRef(ref: String): Boolean = CRED_REF.matches(ref)

        private fun shortNameHash(name: String): String =
            java.security.MessageDigest.getInstance("SHA-256")
                .digest(name.toByteArray(Charsets.UTF_8))
                .take(4)
                .joinToString("") { "%02X".format(it) }

        /** Ссылка на секретную переменную окружения: `MCP_<ИМЯ>_<ХЭШ>_ENV_<КЛЮЧ>` (без коллизий `-`/`_` и регистра). */
        fun envRefOf(serverName: String, envKey: String): String =
            "MCP_" + serverName.uppercase(java.util.Locale.ROOT).replace('-', '_') +
                "_" + shortNameHash(serverName) + "_ENV_" + envKey.uppercase(java.util.Locale.ROOT)

        /** https-адрес или http только на этот телефон (`localhost`) — как политика сети приложения. */
        fun validUrl(url: String): Boolean = runCatching {
            val parsed = java.net.URI(url)
            val host = parsed.host ?: return@runCatching false
            parsed.userInfo == null && parsed.fragment == null && parsed.port in -1..65535 && parsed.port != 0 &&
                !url.any { it.isWhitespace() } && (parsed.scheme == "https" || parsed.scheme == "http" && host in setOf("localhost", "127.0.0.1"))
        }.getOrDefault(false)

        /** Ссылка на токен в хранилище ключей Host: `MCP_<ИМЯ>_<ХЭШ>_TOKEN`, допустимая `credentialRef`. */
        fun tokenRefOf(name: String): String =
            "MCP_" + name.uppercase(java.util.Locale.ROOT).replace('-', '_') +
                "_" + shortNameHash(name) + "_TOKEN"

        /**
         * POSIX-совместимый разбор строки команды с поддержкой одиночных `'...'`, двойных `"..."`
         * кавычек и экранирования `\`. Незакрытые кавычки или висящий `\` отклоняются (`null`).
         */
        fun splitCommand(line: String): Pair<String, List<String>>? {
            val s = line.trim()
            if (s.isEmpty()) return null
            val tokens = mutableListOf<String>()
            val cur = StringBuilder()
            var inToken = false
            var quote: Char? = null
            var i = 0
            while (i < s.length) {
                val ch = s[i]
                when {
                    quote == '\'' -> {
                        if (ch == '\'') {
                            quote = null
                        } else {
                            cur.append(ch)
                        }
                        i++
                    }
                    quote == '"' -> {
                        if (ch == '"') {
                            quote = null
                            i++
                        } else if (ch == '\\') {
                            if (i + 1 >= s.length) return null
                            val next = s[i + 1]
                            if (next == '"' || next == '\\' || next == '$' || next == '`') {
                                cur.append(next)
                            } else {
                                cur.append('\\').append(next)
                            }
                            i += 2
                        } else {
                            cur.append(ch)
                            i++
                        }
                    }
                    ch == '\'' || ch == '"' -> {
                        quote = ch
                        inToken = true
                        i++
                    }
                    ch == '\\' -> {
                        if (i + 1 >= s.length) return null
                        cur.append(s[i + 1])
                        inToken = true
                        i += 2
                    }
                    ch.isWhitespace() -> {
                        if (inToken) {
                            tokens += cur.toString()
                            cur.setLength(0)
                            inToken = false
                        }
                        i++
                    }
                    else -> {
                        cur.append(ch)
                        inToken = true
                        i++
                    }
                }
            }
            if (quote != null) return null
            if (inToken) tokens += cur.toString()
            val cmd = tokens.firstOrNull()?.takeIf { it.isNotBlank() && it.none { c -> c.isWhitespace() } } ?: return null
            return cmd to tokens.drop(1)
        }

        /** Собрать командную строку с POSIX-кавычками для показа и редактирования. */
        fun formatCommand(command: String, args: List<String>): String =
            (listOf(command) + args).joinToString(" ") { arg ->
                if (arg.isEmpty() || arg.any { it.isWhitespace() || it == '"' || it == '\'' || it == '\\' }) {
                    "\"" + arg.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
                } else {
                    arg
                }
            }

        /** Строка YAML в двойных кавычках: экранирование как в JSON (YAML 1.2 его принимает). */
        private fun q(s: String) = JsonPrimitive(s).toString()

        /** Тело YAML-записи для одного сервера (без обрамляющих маркеров). */
        internal fun renderBody(s: Server): String = buildString {
            append("- insert:\n")
            append("    - id: ").append(q(s.entryId)).append('\n')
            append("      name: '@deepseek-ai/dsh-mcp-client'\n")
            append("      config:\n")
            append("        serverName: ").append(q(s.name)).append('\n')
            if (s.kind == HTTP) {
                append("        transport: streamable-http\n")
                append("        url: ").append(q(s.url)).append('\n')
                if (s.hasToken) {
                    append("        credentialHeaders:\n")
                    append("          Authorization:\n")
                    append("            ref: ").append(q(s.tokenRef)).append('\n')
                    append("            prefix: \"Bearer \"\n")
                }
            } else {
                append("        transport: stdio\n")
                append("        command: ").append(q(s.command)).append('\n')
                append("        args: [").append(s.args.joinToString(", ") { q(it) }).append("]\n")
                append("        cwd: \"/workspace\"\n")
                if (s.credentialEnv.isNotEmpty()) {
                    append("        credentialEnv:\n")
                    s.credentialEnv.toSortedMap().forEach { (envKey, ref) ->
                        append("          ").append(envKey).append(":\n")
                        append("            ref: ").append(q(ref)).append('\n')
                    }
                }
            }
        }

        /** Полный парный блок записи для одного сервера. */
        fun render(s: Server): String =
            WebAppPatchStore.formatBlock(WebAppPatchStore.KIND_MCP, s.name, renderBody(s))

        /**
         * Текст слоя патчей с блоками [servers]: старые блоки MCP (парные и legacy `# android-mcp:`)
         * заменяются новыми парными блоками; чужие блоки (`installed`, `consent`, `bridge`) не трогаются.
         */
        fun mount(text: String, servers: List<Server>): String =
            WebAppPatchStore.replaceKindInText(text, WebAppPatchStore.KIND_MCP, servers.map { it.name to renderBody(it) })

        private fun atomicWrite(file: File, text: String) {
            val tmp = File(file.parentFile, ".${file.name}.tmp-${System.nanoTime()}")
            try {
                java.io.FileOutputStream(tmp).use { it.write(text.toByteArray()); it.fd.sync() }
                if (!tmp.renameTo(file)) error("cannot write ${file.name}")
            } finally {
                tmp.delete()
            }
        }
    }
}

/** Файл патча `dsh-web-app`: слой, к которому приложение подключает свои записи (плагины, MCP-серверы). */
internal fun webAppPatchFile(layout: RuntimeLayout): File = File(
    layout.rootfsDir,
    "usr/local/lib/node_modules/@deepseek-ai/dsh/node_modules/@deepseek-ai/dsh-web-app/cordis.patch.yml",
)
