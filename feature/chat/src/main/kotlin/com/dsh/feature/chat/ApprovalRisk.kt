package com.dsh.feature.chat

import com.dsh.core.protocol.parseHostJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Насколько рискованно действие, о котором спрашивает агент. */
enum class ApprovalTier { WRITE, DESTRUCTIVE }

/**
 * Уровень риска по имени инструмента и его аргументам.
 *
 * DESTRUCTIVE — необратимое: удаление, затирание, сброс истории git, неизвестные аргументы shell.
 * Для shell-инструментов проверка строго fail-closed: при null/пустых/нечитаемых аргументах
 * возвращается [ApprovalTier.DESTRUCTIVE].
 */
fun approvalTier(toolName: String, args: String?): ApprovalTier {
    val name = toolName.trim().lowercase()
    if (name.isEmpty()) return ApprovalTier.DESTRUCTIVE
    val nameTokens = name.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
    val destructive = when {
        DESTRUCTIVE_TOOL_WORDS.any { it in name } || nameTokens.any { it in DESTRUCTIVE_TOOL_TOKENS } -> true
        isShellTool(name) -> {
            val strings = argStrings(args)
            strings == null || strings.isEmpty() || strings.all { it.isBlank() } ||
                strings.any { isDestructiveCommand(it) }
        }
        "patch" in name -> {
            val strings = argStrings(args)
            strings == null || strings.isEmpty() || strings.any { PATCH_DESTRUCTIVE_RE.containsMatchIn(it) }
        }
        name == "fs" || name.endsWith(".fs") || name.endsWith("_fs") -> {
            val obj = args?.let(::parseArgs) as? JsonObject
            val action = (obj?.get("action") ?: obj?.get("operation"))
                ?.let { it as? JsonPrimitive }?.takeIf { it.isString }?.content?.lowercase()
            action == null || action in DESTRUCTIVE_FS_ACTIONS
        }
        args != null && looksJson(args) && parseArgs(args) == null -> true
        else -> false
    }
    return if (destructive) ApprovalTier.DESTRUCTIVE else ApprovalTier.WRITE
}

/** Инструмент запускает команду оболочки или интерпретатор. */
fun isShellTool(name: String): Boolean {
    val n = name.trim().lowercase()
    if (SHELL_TOOL_WORDS.any { it in n }) return true
    if (n in SHELL_EXACT_NAMES) return true
    val tokens = n.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
    return tokens.any { it in SHELL_EXACT_TOKENS }
}

/** Исходная команда или путь из JSON-аргументов БЕЗ склейки переводов строки (для парсинга скрипта и экрана Danger). */
fun rawApprovalTarget(args: String?): String? {
    if (args.isNullOrBlank()) return null
    var root = parseArgs(args) ?: return args.trim().takeIf { it.isNotEmpty() && !looksJson(it) }
    if (root is JsonPrimitive && root.isString && looksJson(root.content)) parseArgs(root.content)?.let { root = it }
    if (root is JsonPrimitive) return if (root.isString) root.content.trim().ifBlank { null } else null
    for (key in TARGET_KEYS) {
        findString(root, key)?.let { return it.trim().ifBlank { null } }
    }
    return null
}

/** Команда или путь из JSON-аргументов вызова в одну строку — для компактных подписей UI. */
fun approvalTarget(args: String?): String? {
    val raw = rawApprovalTarget(args) ?: return null
    val normalized = raw.replace(Regex("[\\r\\n]+"), " ").trim()
    return normalized.takeIf { it.isNotBlank() && (parseArgs(args.orEmpty()) != null || it.length <= 200) }
}

/**
 * Все строки аргументов, раскрытые JSON-парсером. Аргументы бывают строкой JSON внутри строки
 * (`"{\"command\":…}"`) — такая строка разбирается ещё раз. Не JSON — сам текст;
 * похоже на JSON, но не разбирается, — null (риск не оценить).
 */
private fun argStrings(args: String?): List<String>? {
    if (args.isNullOrBlank()) return emptyList()
    val root = parseArgs(args) ?: return if (looksJson(args)) null else listOf(args)
    val out = mutableListOf<String>()
    fun walk(e: JsonElement, depth: Int) {
        when (e) {
            is JsonObject -> e.values.forEach { walk(it, depth) }
            is JsonArray -> e.forEach { walk(it, depth) }
            is JsonPrimitive -> if (e.isString) {
                val nested = if (depth < 3 && looksJson(e.content)) parseArgs(e.content) else null
                if (nested != null && nested !is JsonPrimitive) walk(nested, depth + 1) else out += e.content
            }
        }
    }
    walk(root, 0)
    return out
}

private fun looksJson(text: String): Boolean = text.trimStart().let { it.startsWith("{") || it.startsWith("[") || it.startsWith("\"") }

/** JSON аргументов с пределом вложенности (E-21); null — не JSON. */
private fun parseArgs(args: String): JsonElement? = runCatching { Json.parseHostJson(args) }.getOrNull()

private fun findString(e: JsonElement, key: String): String? = when (e) {
    is JsonObject -> (e[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?: e.values.firstNotNullOfOrNull { findString(it, key) }
    is JsonArray -> e.firstNotNullOfOrNull { findString(it, key) }
    else -> null
}

/**
 * Что именно будет удалено: разбирает многострочный скрипт ДО склейки `\n`, учитывает `cd`,
 * флаги до `--`, перенаправления и все строки аргументов shell-инструмента.
 */
fun deletionTargets(toolName: String, args: String?): List<String> {
    if (!isShellTool(toolName)) return listOfNotNull(approvalTarget(args))
    val scripts = argStrings(args).orEmpty().ifEmpty { listOfNotNull(rawApprovalTarget(args)) }
    val out = mutableListOf<String>()
    for (script in scripts) {
        var cwd: String? = null
        for (words in commandSegments(script)) {
            if (words.isEmpty()) continue
            val firstCmd = commandName(words[0])
            if (firstCmd == "cd") {
                val targetDir = words.drop(1).firstOrNull { !it.startsWith("-") }?.trim('"', '\'')
                cwd = resolveCd(cwd, targetDir)
                continue
            }
            val i = words.indexOfFirst { commandName(it) in DELETE_COMMANDS }
            if (i < 0) continue
            var afterDoubleDash = false
            for (rawWord in words.drop(i + 1)) {
                if (rawWord == "--" && !afterDoubleDash) {
                    afterDoubleDash = true
                    continue
                }
                if (isRedirectionToken(rawWord)) break
                if (!afterDoubleDash && rawWord.startsWith("-")) continue
                val clean = rawWord.trim('"', '\'')
                if (clean.isBlank()) continue
                out += joinWithCwd(cwd, clean)
            }
        }
    }
    return out.distinct()
}

private fun resolveCd(current: String?, next: String?): String? {
    if (next.isNullOrBlank() || next == "~" || next.startsWith("~/")) return next
    if (next.startsWith("/")) return next.trimEnd('/').ifEmpty { "/" }
    if (current.isNullOrBlank() || current == ".") return next.trimEnd('/')
    return "${current.trimEnd('/')}/${next.trimEnd('/')}"
}

private fun joinWithCwd(cwd: String?, target: String): String {
    if (cwd.isNullOrBlank() || target.startsWith("/") || target.startsWith("~")) return target
    return "${cwd.trimEnd('/')}/$target"
}

private fun isRedirectionToken(word: String): Boolean =
    word.startsWith(">") || word.startsWith("<") || Regex("^\\d+>[>&]?").containsMatchIn(word)

/**
 * Безопасный префикс команды для гранулярного правила `allow-project-prefix`
 * (например, `./gradlew test`, `git status`, `npm test`), либо null, если команду нельзя
 * обобщать до префикса (строгий белый список read/test/build команд, без однословных
 * `curl`/`wget`/`npx`/`timeout`/`rg`/`find`, без пользовательских `env` и небезопасного `cwd`).
 */
fun safeCommandPrefix(toolName: String, args: String?): String? {
    if (!isShellTool(toolName)) return null
    if (approvalTier(toolName, args) != ApprovalTier.WRITE) return null
    if (hasUnsafeEnvOrCwd(args)) return null
    val raw = rawApprovalTarget(args)?.trim() ?: return null
    if (raw.isEmpty() || UNSAFE_PREFIX_META.containsMatchIn(raw)) return null
    val tokens = raw.split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (tokens.isEmpty()) return null
    val rawHead = tokens[0]
    if (!rawHead.matches(SAFE_TOKEN_RE)) return null
    val head = commandName(rawHead).lowercase()
    if (head in INTERPRETER_OR_INDIRECTION) return null
    val allowedSubs = SAFE_PREFIX_SUBCOMMANDS[head]
    if (allowedSubs != null) {
        val sub = tokens.getOrNull(1)?.takeIf { !it.startsWith("-") && it.matches(SAFE_TOKEN_RE) } ?: return null
        if (sub.lowercase() !in allowedSubs) return null
        return "$rawHead $sub"
    }
    if (head in SAFE_PREFIX_SINGLE_COMMANDS) {
        return rawHead
    }
    return null
}

/** Проверяет, подходит ли вызов под разрешённый префикс проекта (строго один безопасный сегмент, не DESTRUCTIVE). */
fun matchesCommandPrefix(toolName: String, args: String?, allowedPrefix: String): Boolean {
    if (allowedPrefix.isBlank() || !isShellTool(toolName)) return false
    if (approvalTier(toolName, args) != ApprovalTier.WRITE) return false
    if (hasUnsafeEnvOrCwd(args)) return false
    val raw = rawApprovalTarget(args)?.trim() ?: return false
    if (raw.isEmpty() || UNSAFE_PREFIX_META.containsMatchIn(raw)) return false
    val cmdTokens = raw.split(Regex("\\s+")).filter { it.isNotEmpty() }
    val prefixTokens = allowedPrefix.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (prefixTokens.isEmpty() || cmdTokens.size < prefixTokens.size) return false
    val derived = safeCommandPrefix(toolName, args) ?: return false
    val derivedTokens = derived.split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (prefixTokens != derivedTokens) return false
    return cmdTokens.take(prefixTokens.size) == prefixTokens
}

private fun hasUnsafeEnvOrCwd(args: String?): Boolean {
    if (args.isNullOrBlank()) return false
    val obj = parseArgs(args) as? JsonObject ?: return false
    val envEl = obj["env"] ?: obj["environment"]
    if (envEl != null && envEl !is kotlinx.serialization.json.JsonNull) {
        when (envEl) {
            is JsonObject -> if (envEl.isNotEmpty()) return true
            is JsonArray -> if (envEl.isNotEmpty()) return true
            is JsonPrimitive -> if (envEl.content.isNotBlank()) return true
        }
    }
    val cwdEl = (obj["cwd"] ?: obj["workdir"] ?: obj["workingDirectory"]) as? JsonPrimitive
    val cwd = cwdEl?.takeIf { it.isString }?.content?.trim()
    if (!cwd.isNullOrEmpty()) {
        if (cwd.contains('\u0000') || cwd.split('/').any { it == ".." }) return true
        if (cwd.startsWith("/") && cwd != "/workspace" && !cwd.startsWith("/workspace/")) return true
    }
    return false
}

/** Необратима ли команда оболочки. */
internal fun isDestructiveCommand(command: String): Boolean {
    val text = command.lowercase()
    if (DESTRUCTIVE_PHRASES.any { it in text }) return true
    if (DESTRUCTIVE_REGEXES.any { it.containsMatchIn(command) }) return true
    return commandSegments(command).any { rawWords ->
        val words = rawWords.map { it.lowercase() }
        val names = words.map(::commandName)
        names.any { it in DELETE_COMMANDS || it.startsWith("mkfs") } ||
            ("find" in names && words.any { it == "-delete" || it.startsWith("-exec") || it.startsWith("-ok") || it.startsWith("-fprint") || it == "-fls" }) ||
            ("dd" in names && words.any { it.startsWith("of=") }) ||
            ("rsync" in names && words.any { it.startsWith("--delete") }) ||
            isDestructiveGit(rawWords)
    }
}

private fun isDestructiveGit(rawWords: List<String>): Boolean {
    val gitIdx = rawWords.indexOfFirst { commandName(it).lowercase() == "git" }
    if (gitIdx < 0) return false
    // Пропускаем глобальные опции git (-C <dir>, -c k=v, -P/--no-pager, --git-dir=..., --work-tree=...).
    var i = gitIdx + 1
    while (i < rawWords.size) {
        val w = rawWords[i]
        val wl = w.lowercase()
        when {
            wl == "-c" || wl == "--git-dir" || wl == "--work-tree" || wl == "--namespace" -> i += 2
            w == "-P" || w == "-p" || wl == "--paginate" || wl == "--no-pager" || wl == "--bare" ||
                wl == "--no-replace-objects" || wl == "--literal-pathspecs" ||
                wl.startsWith("-c") || wl.startsWith("--") -> i += 1
            else -> break
        }
    }
    val sub = rawWords.getOrNull(i)?.lowercase() ?: return false
    val restRaw = rawWords.drop(i + 1)
    val rest = restRaw.map { it.lowercase() }
    return when (sub) {
        "reset" -> rest.any { it == "--hard" || it == "--merge" }
        "clean" -> true
        "restore" -> true
        "checkout", "switch" -> restRaw.any { raw ->
            val tok = raw.lowercase()
            tok == "--" || tok == "." || tok == "-f" || tok == "--force" ||
                raw == "-B" ||
                COMBINED_FORCE_FLAG_RE.matches(tok) ||
                COMBINED_CHECKOUT_UPPER_B_RE.matches(raw)
        }
        "rebase", "filter-branch" -> true
        "branch" -> restRaw.any { raw ->
            val tok = raw.lowercase()
            tok == "-d" || tok == "--delete" || tok == "--move" ||
                COMBINED_BRANCH_MUTATE_RE.matches(tok)
        }
        "stash" -> rest.any { it == "drop" || it == "clear" }
        "push" -> rest.any { tok ->
            tok == "-f" || tok == "--force" || tok.startsWith("--force-with-lease") ||
                tok == "--delete" || tok == "--mirror" || tok == "--prune" ||
                COMBINED_FORCE_FLAG_RE.matches(tok) ||
                tok.startsWith("+") || tok.startsWith(":")
        }
        else -> false
    }
}

/** Части команды между `&&`, `||`, `;`, `|` и переводами строки — каждая как список слов. */
private fun commandSegments(command: String): List<List<String>> =
    command.split(SEGMENT_SEPARATORS)
        .map { part -> part.trim().split(Regex("\\s+")).filter { it.isNotBlank() } }
        .filter { it.isNotEmpty() }

/**
 * Имя программы без пути, кавычек и экранирования: `/bin/rm` → `rm`, `"rm"` → `rm`, `\\rm` → `rm`,
 * `r'm'` → `rm` — оболочка понимает их одинаково, и обойти проверку такой записью нельзя.
 */
private fun commandName(word: String): String = word.filterNot { it in QUOTING_CHARS }.substringAfterLast('/')

private const val QUOTING_CHARS = "\"'\\()`{}"

private val SEGMENT_SEPARATORS = Regex("&&|\\|\\||;|\\||\\r?\\n|\\$\\(|`")
private val UNSAFE_PREFIX_META = Regex("[\\r\\n;|&`<>]|\\$\\(|\\$\\{")
private val SAFE_TOKEN_RE = Regex("^[A-Za-z0-9._:/+-]+$")
private val TARGET_KEYS = listOf("command", "cmd", "script", "path", "file_path", "filePath", "target", "url")
private val SHELL_TOOL_WORDS = listOf("bash", "shell", "exec", "command", "run_code", "powershell", "pwsh")
private val SHELL_EXACT_NAMES = setOf("terminal_open", "terminal_send", "terminal_exec", "terminal_run")
private val SHELL_EXACT_TOKENS = setOf("sh", "zsh", "python", "python3", "node", "js")
private val DESTRUCTIVE_TOOL_WORDS = listOf("delete", "remove", "unlink", "truncate", "rmdir", "erase", "wipe", "purge", "destroy")
private val DESTRUCTIVE_TOOL_TOKENS = setOf("rm", "del", "rmrf")
private val DESTRUCTIVE_FS_ACTIONS = setOf("delete", "remove", "unlink", "rename", "move", "rmdir", "truncate")
private val DELETE_COMMANDS = setOf("rm", "rmdir", "unlink", "shred", "truncate", "mv")
private val COMBINED_FORCE_FLAG_RE = Regex("^-[a-z]*f[a-z]*$")
private val COMBINED_CHECKOUT_UPPER_B_RE = Regex("^-[A-Za-z]*B[A-Za-z]*$")
private val COMBINED_BRANCH_MUTATE_RE = Regex("^-[a-z]*[dm][a-z]*$")
private val INTERPRETER_OR_INDIRECTION = setOf(
    "sh", "bash", "zsh", "dash", "eval", "exec", "env", "sudo", "su", "xargs", "find",
    "python", "python3", "node", "perl", "ruby", "php", "awk", "sed",
    "curl", "wget", "npx", "timeout", "rg", "ripgrep",
)
private val SAFE_PREFIX_SINGLE_COMMANDS = setOf(
    "pwd", "ls", "cat", "head", "tail", "wc", "stat", "file", "which", "uname", "date", "echo", "pytest",
)
private val SAFE_PREFIX_SUBCOMMANDS = mapOf(
    "git" to setOf("status", "log", "diff", "show", "rev-parse", "ls-files", "branch"),
    "gradlew" to setOf("test", "check", "lint", "lintdebug", "assembledebug", "compiledebugkotlin", "tasks", "help"),
    "gradle" to setOf("test", "check", "lint", "lintdebug", "assembledebug", "compiledebugkotlin", "tasks", "help"),
    "npm" to setOf("test", "lint", "typecheck", "build", "check"),
    "pnpm" to setOf("test", "lint", "typecheck", "build", "check"),
    "yarn" to setOf("test", "lint", "typecheck", "build", "check"),
    "cargo" to setOf("test", "check", "build", "clippy", "fmt", "doc"),
    "go" to setOf("test", "vet", "build", "fmt", "list"),
    "mvn" to setOf("test", "compile", "verify", "check"),
)
private val PATCH_DESTRUCTIVE_RE = Regex("(?im)(?:delete file:|move to:|\\+\\+\\+\\s+/dev/null(?:\\s|$))")
private val DESTRUCTIVE_REGEXES = listOf(
    // Затирание файла пустым выводом: `: > file`, `> file`, `true > file`
    Regex("""(?m)(?:^|[;&|]\s*)(?::|true)?\s*>\s*[^\s>&|;]+"""),
    // `git -C <dir> <destructive>` (в т.ч. верхний регистр `-C`)
    Regex("""(?i)\bgit\s+-c\s+\S+\s+(?:reset\s+--hard|clean|push\s+(?:--force|-f|--delete|\S+\s+[+:]))"""),
    // `git push <remote> +ref` или `git push <remote> :branch`
    Regex("""(?i)\bgit(?:\s+-c\s+\S+)*\s+push\b[^\n;&|]*\s[+:][^\s;&|]+"""),
    // Скачивание и запуск в оболочке: `curl ... | sh` / `wget ... | bash`
    Regex("""(?i)\b(?:curl|wget)\b[^|\n]*\|\s*(?:ba|z|da)?sh\b"""),
    // Python pathlib / Node fs.promises удаление
    Regex("""(?i)\bpath\([^)]*\)\.unlink\s*\(|\bfs\.promises\.rm(?:dir)?\s*\(|\bfs\.promises\.unlink\s*\("""),
)
private val DESTRUCTIVE_PHRASES = listOf(
    "git reset --hard", "git clean", "git checkout --", "git restore", "git push --force", "git push -f",
    "git branch -d", "git stash drop", "git stash clear", "git push --delete", "git filter-branch",
    "drop table", "drop database", "drop schema",
    // Удаление из однострочника интерпретатора: python -c, node -e, perl -e.
    "rmtree", "rmsync", "rmdirsync", "unlinksync", "os.remove(", "os.unlink(", "os.rmdir(",
    "path.unlink(", ".unlink(", "fs.rm(", "fs.unlink(", "fs.promises.rm(", "fs.promises.unlink(",
    "rimraf", "deleterecursively", "xargs rm", "chmod -r", "chown -r",
)
