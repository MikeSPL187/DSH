package com.dsh.runtime.host

import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Единое потокобезопасное хранилище блоков приложения в `cordis.patch.yml` (`dsh-web-app`).
 *
 * Все компоненты (`PluginBundleInstaller`, `McpServers`, `DefaultHostRuntimeManager`) работают с файлом
 * под одним процессом-замком [lock] и используют парные маркеры:
 * ```yaml
 * # begin-android-<kind>: <id>
 * ...
 * # end-android-<kind>: <id>
 * ```
 *
 * - Патчи сторонних плагинов, содержащие внутри строки `# android-`, `# begin-android-` или `# end-android-`,
 *   отклоняются ([validateBody]), чтобы плагин не мог стереть или подменить чужие блоки (например, `consent` или `mcp`).
 * - Устаревшие непарные маркеры `# android-<kind>: <id>` (от предыдущих версий DSH) прозрачно распознаются и
 *   вычищаются при обновлении/удалении.
 */
object WebAppPatchStore {
    const val KIND_INSTALLED = "installed"
    const val KIND_MCP = "mcp"
    const val KIND_CONSENT = "consent"
    const val KIND_BRIDGE = "bridge"
    const val KIND_SSH = "ssh"
    const val KIND_LSP = "lsp"

    private val lock = ReentrantLock()

    fun beginMarker(kind: String, id: String): String = "# begin-android-$kind: $id"
    fun endMarker(kind: String, id: String): String = "# end-android-$kind: $id"
    internal fun legacyMarker(kind: String, id: String): String = "# android-$kind: $id"

    private fun isAnyBoundaryLine(trimmed: String): Boolean =
        trimmed.startsWith("# begin-android-") ||
            trimmed.startsWith("# end-android-") ||
            trimmed.startsWith("# android-")

    /** Запрещает инъекцию наших служебных маркеров внутрь тела подключаемого блока. */
    fun validateBody(body: String) {
        val offending = body.lines().any { line ->
            val t = line.trimStart()
            isAnyBoundaryLine(t)
        }
        require(!offending) { "patch body must not contain reserved '# android-' markers" }
    }

    /** Сформировать парный блок для [kind] и [id] с проверкой содержимого. */
    fun formatBlock(kind: String, id: String, body: String): String {
        require(kind.isNotBlank() && '\n' !in kind && '\r' !in kind) { "bad marker kind" }
        require(id.isNotBlank() && '\n' !in id && '\r' !in id) { "bad marker id" }
        validateBody(body)
        val trimmed = body.trimEnd()
        return buildString {
            append(beginMarker(kind, id)).append('\n')
            if (trimmed.isNotEmpty()) append(trimmed).append('\n')
            append(endMarker(kind, id)).append('\n')
        }
    }

    /** Выполнить произвольную операцию с файлом патча под общим замком. */
    fun <T> withPatchLock(block: () -> T): T = lock.withLock(block)

    /** Все id блоков заданного [kind] (поддерживаются новые парные и старые непарные маркеры). */
    fun managedIds(patchFile: File, kind: String): Set<String> = lock.withLock {
        if (!patchFile.isFile) return emptySet()
        managedIdsInText(patchFile.readText(), kind)
    }

    fun managedIdsInText(text: String, kind: String): Set<String> {
        val beginPrefix = "# begin-android-$kind: "
        val legacyPrefix = "# android-$kind: "
        val out = LinkedHashSet<String>()
        for (raw in text.lines()) {
            val trimmed = raw.trim()
            val id = when {
                trimmed.startsWith(beginPrefix) -> trimmed.removePrefix(beginPrefix).trim()
                trimmed.startsWith(legacyPrefix) -> trimmed.removePrefix(legacyPrefix).trim()
                else -> null
            }
            if (!id.isNullOrEmpty()) out += id
        }
        return out
    }

    /** Добавить или заменить один блок `(kind, id)` в файле [patchFile]. */
    fun upsertBlock(patchFile: File, kind: String, id: String, body: String) = lock.withLock {
        require(patchFile.isFile) { "dsh-web-app patch layer is missing" }
        val block = formatBlock(kind, id, body)
        val current = patchFile.readText()
        val stripped = removeBlockFromText(current, kind, id)
        val next = appendBlocks(stripped, listOf(block))
        atomicWrite(patchFile, next)
    }

    /** Удалить блок `(kind, id)` из [patchFile]. Возвращает `true`, если содержимое изменилось. */
    fun removeBlock(patchFile: File, kind: String, id: String): Boolean = lock.withLock {
        if (!patchFile.isFile) return false
        val current = patchFile.readText()
        val next = removeBlockFromText(current, kind, id)
        if (next == current) return false
        atomicWrite(patchFile, next)
        true
    }

    /** Заменить все блоки вида [kind] новым набором `(id, body)`. */
    fun replaceKind(patchFile: File, kind: String, entries: List<Pair<String, String>>) = lock.withLock {
        require(patchFile.isFile) { "dsh-web-app patch layer is missing" }
        val current = patchFile.readText()
        val next = replaceKindInText(current, kind, entries)
        if (next != current) atomicWrite(patchFile, next)
    }

    /** Чистая функция: заменить все блоки вида [kind] в тексте [text]. */
    fun replaceKindInText(text: String, kind: String, entries: List<Pair<String, String>>): String {
        val formatted = entries.map { (id, body) -> formatBlock(kind, id, body) }
        val stripped = removeAllOfKindFromText(text, kind)
        return appendBlocks(stripped, formatted)
    }

    /** Чистая функция: убрать конкретный блок `(kind, id)` (парный или legacy). */
    fun removeBlockFromText(text: String, kind: String, id: String): String {
        val targetBegin = beginMarker(kind, id)
        val targetEnd = endMarker(kind, id)
        val targetLegacy = legacyMarker(kind, id)
        return filterLines(
            text = text,
            matchesPairedStart = { trimmed -> if (trimmed == targetBegin) targetEnd else null },
            matchesLegacyStart = { trimmed -> trimmed == targetLegacy },
        )
    }

    /** Чистая функция: убрать все блоки вида [kind] (парные и legacy). */
    fun removeAllOfKindFromText(text: String, kind: String): String {
        val beginPrefix = "# begin-android-$kind: "
        val legacyPrefix = "# android-$kind: "
        val legacyBare = "# android-$kind"
        return filterLines(
            text = text,
            matchesPairedStart = { trimmed ->
                if (trimmed.startsWith(beginPrefix)) {
                    val id = trimmed.removePrefix(beginPrefix).trim()
                    endMarker(kind, id)
                } else {
                    null
                }
            },
            matchesLegacyStart = { trimmed -> trimmed.startsWith(legacyPrefix) || trimmed == legacyBare },
        )
    }

    private fun filterLines(
        text: String,
        matchesPairedStart: (String) -> String?,
        matchesLegacyStart: (String) -> Boolean,
    ): String {
        val lines = text.lines()
        val kept = ArrayList<String>(lines.size)
        var awaitingEnd: String? = null
        var skippingLegacy = false

        for (line in lines) {
            val trimmed = line.trim()
            if (awaitingEnd != null) {
                if (trimmed == awaitingEnd) {
                    awaitingEnd = null
                }
                continue
            }
            if (skippingLegacy) {
                if (isAnyBoundaryLine(trimmed)) {
                    skippingLegacy = false
                    // Повторно оцениваем текущую строку как новую границу.
                } else {
                    continue
                }
            }
            val pairedEnd = matchesPairedStart(trimmed)
            if (pairedEnd != null) {
                awaitingEnd = pairedEnd
                continue
            }
            if (matchesLegacyStart(trimmed)) {
                skippingLegacy = true
                continue
            }
            kept += line
        }

        // Сжимаем висящие пустые строки по краям.
        while (kept.isNotEmpty() && kept.last().isBlank()) kept.removeAt(kept.lastIndex)
        while (kept.isNotEmpty() && kept.first().isBlank()) kept.removeAt(0)
        return if (kept.isEmpty()) "[]\n" else kept.joinToString("\n") + "\n"
    }

    private fun appendBlocks(baseText: String, blocks: List<String>): String {
        val base = baseText.trimEnd().let { if (it.trim() == "[]" || it.isBlank()) "" else it }
        val joined = blocks.joinToString("\n") { it.trimEnd() }
        return when {
            base.isEmpty() && joined.isEmpty() -> "[]\n"
            base.isEmpty() -> joined + "\n"
            joined.isEmpty() -> base + "\n"
            else -> base + "\n\n" + joined + "\n"
        }
    }

    /** Атомарная запись через временный файл + `fd.sync()` + `renameTo`. */
    fun atomicWrite(file: File, text: String) {
        val parent = file.parentFile ?: error("missing parent directory for ${file.name}")
        parent.mkdirs()
        val tmp = File(parent, ".${file.name}.tmp-${System.nanoTime()}-${Thread.currentThread().id}")
        try {
            FileOutputStream(tmp).use { output ->
                output.write(text.toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            if (!tmp.renameTo(file)) {
                error("Cannot replace ${file.name}")
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }
}
