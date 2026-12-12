package com.dsh.core.model

import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * Единая защита путей внутри рабочей папки и корней приложения.
 *
 * Закрывает обходы через `..`, абсолютные пути, NUL-байты и символические ссылки
 * (как в конечном файле, так и в промежуточных папках пути).
 */
object WorkspacePathGuard {

    /**
     * Одно безопасное имя файла или папки: непустое, без разделителей пути,
     * не `.` / `..`, без NUL и управляющих символов.
     */
    fun isSafeSegment(name: String): Boolean {
        if (name.isEmpty() || name == "." || name == "..") return false
        if (name.length > 255) return false
        for (ch in name) {
            if (ch == '/' || ch == '\\' || ch == '\u0000' || ch.code < 0x20) return false
        }
        return true
    }

    /** Является ли сам файл или папка символической ссылкой (без следования по ней). */
    fun isSymlink(file: File): Boolean = runCatching {
        Files.isSymbolicLink(file.toPath())
    }.getOrDefault(true)

    /**
     * Лежит ли [target] строго внутри [root] (или равен [root] при [allowRoot] = true),
     * и нет ли символических ссылок ни в [target], ни в промежуточных папках между [root] и [target].
     */
    fun contains(root: File, target: File, allowRoot: Boolean = false): Boolean = runCatching {
        val rootCanonical = root.canonicalFile.toPath()
        val targetCanonical = target.canonicalFile.toPath()
        if (!targetCanonical.startsWith(rootCanonical)) return@runCatching false
        if (!allowRoot && targetCanonical == rootCanonical) return@runCatching false

        // Проверяем отсутствие симлинков ДО канонизации на каждом шаге от root к нераскрытому target.
        val rootAbs = root.absoluteFile.toPath().normalize()
        val targetAbs = target.absoluteFile.toPath().normalize()
        when {
            targetAbs.startsWith(rootAbs) -> {
                if (hasSymlinkSegment(rootAbs, targetAbs)) return@runCatching false
            }
            targetAbs.startsWith(rootCanonical) -> {
                if (hasSymlinkSegment(rootCanonical, targetAbs)) return@runCatching false
            }
            else -> {
                // Target передан через другой алиас корня (например, /sdcard vs /storage/emulated/0):
                // поднимаемся вверх по нераскрытым сегментам targetAbs до совпадения с rootCanonical
                // и отклоняем любой симлинк по пути.
                var cursor: Path? = targetAbs
                var matchedRoot = false
                var steps = 0
                while (cursor != null && steps++ < 256) {
                    val cursorCanonical = runCatching { cursor.toFile().canonicalFile.toPath() }.getOrNull()
                    if (cursorCanonical == rootCanonical) {
                        matchedRoot = true
                        break
                    }
                    if (Files.isSymbolicLink(cursor)) return@runCatching false
                    cursor = cursor.parent
                }
                if (!matchedRoot) return@runCatching false
            }
        }
        true
    }.getOrDefault(false)

    /**
     * Разрешить относительный путь [relativePath] внутри [root].
     * Возвращает `null`, если путь абсолютный, содержит `..`, `\`, NUL, симлинк или выходит за [root].
     */
    fun resolveInside(root: File, relativePath: String, allowRoot: Boolean = false): File? {
        if (relativePath.contains('\u0000') || relativePath.contains('\\')) return null
        if (relativePath.startsWith('/')) return null
        val trimmed = relativePath.trim('/')
        if (trimmed.isEmpty()) {
            return if (allowRoot) root.canonicalFile else null
        }
        val segments = trimmed.split('/')
        var current = root.absoluteFile
        for (segment in segments) {
            if (!isSafeSegment(segment)) return null
            current = File(current, segment)
            if (isSymlink(current)) return null
        }
        return current.takeIf { contains(root, it, allowRoot = allowRoot) }
    }

    /**
     * Проверить, что сам [file] не является симлинком, и если задан [root], лежит внутри [root]
     * без промежуточных симлинков.
     */
    fun isSafeTarget(file: File, root: File? = null): Boolean {
        if (isSymlink(file)) return false
        return root == null || contains(root, file, allowRoot = false)
    }

    private fun hasSymlinkSegment(base: Path, target: Path): Boolean {
        if (base == target) return false
        val rel = base.relativize(target)
        var cursor = base
        for (i in 0 until rel.nameCount) {
            cursor = cursor.resolve(rel.getName(i))
            if (Files.isSymbolicLink(cursor)) return true
        }
        return false
    }
}
