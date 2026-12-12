package com.dsh.feature.settings.logic

import com.dsh.core.model.WorkspacePathGuard
import java.io.File

/** Где лежит файл инструкций: общий для всех проектов, проектный или личный (вне git). */
enum class InstructionScope { GLOBAL, PROJECT, LOCAL }

/** Файл инструкций на диске: что редактировать для [scope], сколько он сейчас весит (null — файла нет) и размер скрытого блока памяти. */
data class InstructionFile(
    val scope: InstructionScope,
    val file: File,
    val bytes: Long?,
    val memoryBytes: Long = 0L,
)

/**
 * Файлы, которые читает `dsh-agent-instructions`: `$DSH_HOME/AGENTS.md`, затем в проекте `AGENTS.md`/`CLAUDE.md`
 * и личные `AGENTS.local.md`/`CLAUDE.local.md`. Бюджет Host — 64 КБ на всё вместе; один файл — не больше 1 МБ.
 */
object AgentInstructions {
    /** `maxBytes` строки `dsh-agent-instructions` в `dsh-base`. */
    const val BUDGET = 65_536L

    /** `maxSourceBytes` по умолчанию: больший файл Host не читает — и редактор его не открывает. */
    const val MAX_SOURCE = 1_048_576L

    private val NAMES = mapOf(
        InstructionScope.GLOBAL to listOf("AGENTS.md"),
        InstructionScope.PROJECT to listOf("AGENTS.md", "CLAUDE.md"),
        InstructionScope.LOCAL to listOf("AGENTS.local.md", "CLAUDE.local.md"),
    )

    /**
     * Файлы для трёх строк. Если в проекте уже есть только `CLAUDE.md` (или `CLAUDE.local.md`), правится он —
     * Host читает оба имени; иначе — `AGENTS.md`, его понимают и другие агенты.
     */
    fun files(dshHome: File, workspace: File): List<InstructionFile> = InstructionScope.entries.map { scope ->
        val dir = if (scope == InstructionScope.GLOBAL) dshHome else workspace
        val names = NAMES.getValue(scope)
        val file = names.map { File(dir, it) }.firstOrNull { WorkspacePathGuard.isSafeTarget(it, dir) && it.isFile }
            ?: File(dir, names.first())
        val bytes = file.takeIf { WorkspacePathGuard.isSafeTarget(it, dir) && it.isFile }?.length()
        val memoryBytes = if (bytes != null && bytes <= MAX_SOURCE) {
            existingMemoryBlock(file).let { if (it.isEmpty()) 0L else it.toByteArray(Charsets.UTF_8).size.toLong() + 3L }
        } else {
            0L
        }
        InstructionFile(scope, file, bytes, memoryBytes)
    }

    /** Сумма весов существующих файлов — для «12 КБ из 64 КБ». */
    fun total(files: List<InstructionFile>): Long = files.sumOf { it.bytes ?: 0L }

    /** Текст файла; null — файла нет. Симлинки и слишком большие файлы отклоняются. */
    fun read(file: File, root: File): Result<String?> = runCatching {
        if (!WorkspacePathGuard.isSafeTarget(file, root)) error("unsafe instruction path")
        if (!file.isFile) return@runCatching null
        require(file.length() <= MAX_SOURCE) { "too large" }
        // Блок памяти проекта ведёт приложение («Настройки → Память») — в редакторе его нет.
        com.dsh.core.data.AgentMemory.withoutBlock(file.readText())
    }

    /** Безопасно прочитать существующий блок памяти без OOM и без самоблокировки, если старый файл > MAX_SOURCE. */
    private fun existingMemoryBlock(file: File): String {
        if (!file.isFile || WorkspacePathGuard.isSymlink(file)) return ""
        if (file.length() > MAX_SOURCE) return ""
        val existing = runCatching { file.readText() }.getOrNull() ?: return ""
        return com.dsh.core.data.AgentMemory.blockOf(existing)
    }

    /** Записать целиком через временный файл рядом + fsync: агент не увидит половину файла; симлинки отклоняются. */
    fun write(file: File, text: String, root: File): Boolean = runCatching {
        if (!WorkspacePathGuard.isSafeTarget(file, root)) return@runCatching false
        file.parentFile?.mkdirs()
        // Блок памяти, если он был в файле (в пределах MAX_SOURCE), остаётся на месте.
        val memory = existingMemoryBlock(file)
        @Suppress("NAME_SHADOWING")
        val text = if (memory.isEmpty()) text else com.dsh.core.data.AgentMemory.merge(text, memory).orEmpty()
        val utf8Bytes = text.toByteArray(Charsets.UTF_8)
        // Не сохранять файл больше MAX_SOURCE, иначе read() затем откажется его открыть (DSH-081).
        if (utf8Bytes.size.toLong() > MAX_SOURCE) return@runCatching false
        val tmp = File(file.parentFile, ".${file.name}.dsh-tmp-${System.nanoTime()}")
        try {
            java.io.FileOutputStream(tmp).use { out ->
                out.write(utf8Bytes)
                out.fd.sync()
            }
            if (!tmp.renameTo(file)) error("cannot replace ${file.name}")
        } finally {
            if (tmp.exists()) tmp.delete()
        }
        true
    }.getOrDefault(false)

    /** Удалить файл; блок памяти проекта, если был, остаётся в файле один; симлинки отклоняются. */
    fun delete(file: File, root: File): Boolean {
        if (!WorkspacePathGuard.isSafeTarget(file, root)) return false
        val memory = existingMemoryBlock(file)
        return if (memory.isNotEmpty()) write(file, "", root) else !file.exists() || file.delete()
    }
}
