package com.dsh.runtime.host

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/**
 * Распаковка zip из недоверенного источника (файл пользователя, резервная копия).
 *
 * Запись не выходит из папки назначения (zip-slip, абсолютные пути, `..`, ссылки внутри папки
 * на внешние каталоги), а размер распакованного и число записей ограничены — zip-бомба
 * не заполнит память телефона. Нарушение — [IOException]; недоделанную папку убирает вызывающий.
 */
object SafeZip {

    const val DEFAULT_MAX_TOTAL_BYTES: Long = 256L * 1024 * 1024
    const val DEFAULT_MAX_ENTRY_BYTES: Long = 128L * 1024 * 1024
    const val DEFAULT_MAX_ENTRIES: Int = 20_000

    /** Пределы распаковки. */
    data class Limits(
        val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
        val maxEntryBytes: Long = DEFAULT_MAX_ENTRY_BYTES,
        val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    )

    /**
     * Распаковать [input] в [destination].
     *
     * @param pathOf путь записи внутри [destination] или null — запись пропускается.
     *   Вызывается для каждой записи по порядку, в том числе для папок.
     * @return число записанных файлов.
     */
    fun extract(
        input: InputStream,
        destination: File,
        limits: Limits = Limits(),
        pathOf: (ZipEntry, index: Int) -> String? = { entry, _ -> entry.name },
    ): Int {
        val destPath = destination.toPath()
        if (Files.isSymbolicLink(destPath)) throw IOException("archive destination must not be a symlink")
        val root = destination.apply { mkdirs() }.canonicalFile
        val rootPath = root.toPath()
        var entries = 0
        var total = 0L
        var files = 0
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (++entries > limits.maxEntries) throw IOException("archive has more than ${limits.maxEntries} entries")
                val relative = pathOf(entry, entries - 1)?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: continue
                val target = targetOf(root, relative)
                if (entry.isDirectory) {
                    ensureNoSymlinkDirs(rootPath, relative)
                    continue
                }
                val parentRel = relative.substringBeforeLast('/', missingDelimiterValue = "")
                val safeParent = if (parentRel.isEmpty()) rootPath else ensureNoSymlinkDirs(rootPath, parentRel)
                val targetPath = safeParent.resolve(relative.substringAfterLast('/'))
                if (Files.isSymbolicLink(targetPath)) {
                    throw IOException("refusing to overwrite symlink in archive target: $relative")
                }
                if (Files.isDirectory(targetPath, LinkOption.NOFOLLOW_LINKS)) {
                    throw IOException("archive file conflicts with existing directory: $relative")
                }
                // Повторная сверка канонического пути непосредственно перед открытием потока (TOCTOU guard).
                val parentCanonical = safeParent.toRealPath()
                if (!parentCanonical.startsWith(rootPath)) {
                    throw IOException("archive path escapes the root: $relative")
                }
                var written = 0L
                Files.newOutputStream(
                    targetPath,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE,
                ).use { out ->
                    while (true) {
                        val read = zip.read(buffer)
                        if (read <= 0) break
                        written += read
                        total += read
                        if (written > limits.maxEntryBytes) throw IOException("archive entry is too large: $relative")
                        if (total > limits.maxTotalBytes) throw IOException("unpacked size exceeds ${limits.maxTotalBytes} bytes")
                        out.write(buffer, 0, read)
                    }
                }
                if (target.canonicalFile.toPath().startsWith(rootPath).not()) {
                    Files.deleteIfExists(targetPath)
                    throw IOException("archive path escaped root during write: $relative")
                }
                files++
            }
        }
        return files
    }

    /**
     * Распаковать `.tgz`/`.tar.gz` из недоверенного источника с теми же гарантиями, что и [extract]:
     * без симлинков/хардлинков/спецфайлов, без path traversal и с ограничением размера и числа записей.
     */
    fun extractTarGz(
        input: InputStream,
        destination: File,
        limits: Limits = Limits(),
    ): Int {
        val destPath = destination.toPath()
        if (Files.isSymbolicLink(destPath)) throw IOException("archive destination must not be a symlink")
        val root = destination.apply { mkdirs() }.canonicalFile
        val rootPath = root.toPath()
        var entries = 0
        var total = 0L
        var files = 0
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        GzipCompressorInputStream(input).use { gzip ->
            TarArchiveInputStream(gzip).use { tar ->
                while (true) {
                    val entry = tar.nextTarEntry ?: break
                    if (++entries > limits.maxEntries) throw IOException("archive has more than ${limits.maxEntries} entries")
                    if (entry.isSymbolicLink || entry.isLink) {
                        throw IOException("refusing symlink/hardlink in tar archive: ${entry.name}")
                    }
                    val relative = entry.name.removePrefix("./").trimEnd('/').takeIf { it.isNotEmpty() } ?: continue
                    val target = targetOf(root, relative)
                    if (entry.isDirectory) {
                        ensureNoSymlinkDirs(rootPath, relative)
                        continue
                    }
                    if (!entry.isFile) continue
                    val parentRel = relative.substringBeforeLast('/', missingDelimiterValue = "")
                    val safeParent = if (parentRel.isEmpty()) rootPath else ensureNoSymlinkDirs(rootPath, parentRel)
                    val targetPath = safeParent.resolve(relative.substringAfterLast('/'))
                    if (Files.isSymbolicLink(targetPath)) {
                        throw IOException("refusing to overwrite symlink in archive target: $relative")
                    }
                    if (Files.isDirectory(targetPath, LinkOption.NOFOLLOW_LINKS)) {
                        throw IOException("archive file conflicts with existing directory: $relative")
                    }
                    val parentCanonical = safeParent.toRealPath()
                    if (!parentCanonical.startsWith(rootPath)) {
                        throw IOException("archive path escapes the root: $relative")
                    }
                    var written = 0L
                    Files.newOutputStream(
                        targetPath,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.WRITE,
                    ).use { out ->
                        while (true) {
                            val read = tar.read(buffer)
                            if (read <= 0) break
                            written += read
                            total += read
                            if (written > limits.maxEntryBytes) throw IOException("archive entry is too large: $relative")
                            if (total > limits.maxTotalBytes) throw IOException("unpacked size exceeds ${limits.maxTotalBytes} bytes")
                            out.write(buffer, 0, read)
                        }
                    }
                    if (!target.canonicalFile.toPath().startsWith(rootPath)) {
                        Files.deleteIfExists(targetPath)
                        throw IOException("archive path escaped root during write: $relative")
                    }
                    files++
                }
            }
        }
        return files
    }

    private fun ensureNoSymlinkDirs(rootPath: Path, relativeDir: String): Path {
        var cursor = rootPath
        for (segment in relativeDir.split('/')) {
            if (segment.isEmpty() || segment == "." || segment == "..") {
                throw IOException("archive path escapes the root: $relativeDir")
            }
            cursor = cursor.resolve(segment)
            if (Files.isSymbolicLink(cursor)) {
                throw IOException("archive path traverses symlink: $relativeDir")
            }
            if (Files.exists(cursor, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isDirectory(cursor, LinkOption.NOFOLLOW_LINKS)) {
                    throw IOException("archive directory conflicts with file: $relativeDir")
                }
            } else {
                Files.createDirectory(cursor)
            }
        }
        return cursor
    }

    /** Файл записи внутри [root]; любой выход за пределы или симлинк по пути — [IOException]. */
    internal fun targetOf(root: File, relative: String): File {
        if (relative.startsWith('/') || relative.contains('\u0000') || relative.contains('\\')) throw IOException("invalid archive path: $relative")
        val segments = relative.split('/')
        if (segments.any { it == ".." || it == "." || it.isEmpty() }) throw IOException("archive path escapes the root: $relative")
        val rootPath = root.canonicalFile.toPath()
        var cursor = rootPath
        for (segment in segments) {
            cursor = cursor.resolve(segment)
            if (Files.isSymbolicLink(cursor)) {
                throw IOException("archive path traverses symlink: $relative")
            }
        }
        val target = cursor.toFile()
        val canonical = target.canonicalFile
        if (!canonical.toPath().startsWith(rootPath) || canonical.toPath() == rootPath) {
            throw IOException("archive path escapes the root: $relative")
        }
        return canonical
    }
}
