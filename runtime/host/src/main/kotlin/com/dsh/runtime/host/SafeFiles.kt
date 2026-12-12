package com.dsh.runtime.host

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes

/**
 * Операции с деревом папок без перехода по символическим ссылкам.
 *
 * `File.deleteRecursively()` / `copyRecursively()` / `walkTopDown()` в Kotlin определяют папку через
 * `File.isDirectory()` и **идут** по ссылкам на папки: в rootfs и node_modules
 * ссылок полно (из образа, созданные агентом в proot, от pnpm), и при удалении старого rootfs можно было
 * по ссылке на `/storage/emulated/0` удалить файлы общей памяти (у приложения есть
 * MANAGE_EXTERNAL_STORAGE). Здесь удаляется и копируется только сама ссылка, в её цель не заходим никогда.
 */
object SafeFiles {

    /**
     * Удалить всё дерево; символическая ссылка удаляется как ссылка.
     * @return true, если после удаления пути нет.
     */
    fun deleteTree(file: File): Boolean {
        val root = file.toPath()
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return true
        return runCatching {
            if (Files.isSymbolicLink(root) || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
                Files.deleteIfExists(root)
            } else {
                // walkFileTree по умолчанию по ссылкам не ходит: ссылка приходит в visitFile как обычный файл.
                Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
                    override fun visitFile(path: Path, attrs: BasicFileAttributes): FileVisitResult {
                        Files.deleteIfExists(path)
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFileFailed(path: Path, exc: IOException): FileVisitResult {
                        Files.deleteIfExists(path)
                        return FileVisitResult.CONTINUE
                    }

                    override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                        Files.deleteIfExists(dir)
                        return FileVisitResult.CONTINUE
                    }
                })
            }
            !Files.exists(root, LinkOption.NOFOLLOW_LINKS)
        }.getOrDefault(false)
    }

    /**
     * Скопировать всё дерево: символические ссылки воссоздаются как есть (без копии цели), атрибуты и бит исполнения сохраняются.
     *
     * @param skip для относительных путей (через `/`), где вернул true, путь и его поддерево пропускаются.
     * @param overwrite перезаписывать ли существующие файлы цели.
     * @throws IOException если не скопировалась любая запись (вызывающий откатывается, а не глотает ошибку).
     */
    fun copyTree(
        source: File,
        target: File,
        overwrite: Boolean = true,
        skip: (String) -> Boolean = { false },
    ) {
        val sourceRoot = source.toPath()
        val targetRoot = target.toPath()
        if (Files.isSymbolicLink(targetRoot)) {
            throw IOException("Refusing to copy into symlink target: $targetRoot")
        }
        if (Files.exists(targetRoot, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(targetRoot, LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Copy target is not a directory: $targetRoot")
        }
        Files.createDirectories(targetRoot)

        fun ensureSafeTargetDir(relPath: String): Path {
            if (relPath.isEmpty()) return targetRoot
            var cursor = targetRoot
            for (segment in relPath.split('/')) {
                if (segment.isEmpty() || segment == "." || segment == "..") {
                    throw IOException("Unsafe relative copy path: $relPath")
                }
                cursor = cursor.resolve(segment)
                if (Files.isSymbolicLink(cursor)) {
                    throw IOException("Refusing to traverse symlink in copy target: $cursor")
                }
                if (Files.exists(cursor, LinkOption.NOFOLLOW_LINKS)) {
                    if (!Files.isDirectory(cursor, LinkOption.NOFOLLOW_LINKS)) {
                        throw IOException("Copy target segment is not a directory: $cursor")
                    }
                } else {
                    Files.createDirectory(cursor)
                }
            }
            return cursor
        }

        Files.walkFileTree(sourceRoot, object : SimpleFileVisitor<Path>() {
            private fun relative(path: Path): String =
                sourceRoot.relativize(path).toString().replace(File.separatorChar, '/')

            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                val rel = relative(dir)
                if (rel.isNotEmpty() && skip(rel)) return FileVisitResult.SKIP_SUBTREE
                ensureSafeTargetDir(rel)
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(path: Path, attrs: BasicFileAttributes): FileVisitResult {
                val rel = relative(path)
                if (skip(rel)) return FileVisitResult.CONTINUE
                val parentRel = rel.substringBeforeLast('/', missingDelimiterValue = "")
                val fileName = rel.substringAfterLast('/')
                if (fileName.isEmpty() || fileName == "." || fileName == "..") {
                    throw IOException("Unsafe copy entry name: $rel")
                }
                val safeParent = ensureSafeTargetDir(parentRel)
                val destination = safeParent.resolve(fileName)
                if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
                    if (!overwrite) return FileVisitResult.CONTINUE
                    if (Files.isSymbolicLink(destination) || !Files.isDirectory(destination, LinkOption.NOFOLLOW_LINKS)) {
                        Files.delete(destination)
                    } else {
                        deleteTree(destination.toFile())
                    }
                }
                if (attrs.isSymbolicLink) {
                    Files.createSymbolicLink(destination, Files.readSymbolicLink(path))
                } else if (attrs.isRegularFile) {
                    Files.copy(path, destination, StandardCopyOption.COPY_ATTRIBUTES, LinkOption.NOFOLLOW_LINKS)
                }
                return FileVisitResult.CONTINUE
            }
        })
    }

    /** Сначала временный файл в той же папке и fsync, затем rename поверх: при падении не останется половины файла. */
    fun writeAtomically(file: File, text: String) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, ".${file.name}.tmp-${System.nanoTime()}")
        try {
            java.io.FileOutputStream(tmp).use { output ->
                output.write(text.toByteArray())
                output.fd.sync()
            }
            if (!tmp.renameTo(file)) throw IOException(com.dsh.core.model.Tr.t("Cannot write ${file.absolutePath}", "Не удалось записать ${file.absolutePath}"))
        } finally {
            tmp.delete()
        }
    }
}
