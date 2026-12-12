package com.dsh.runtime.host

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.eclipse.jgit.dircache.DirCacheEntry
import org.eclipse.jgit.internal.storage.file.FileRepository
import org.eclipse.jgit.lib.FileMode
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.treewalk.TreeWalk
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock

/**
 * Хранилище метаданных, межэкземплярные блокировки и транзакционный движок отката для [FileCheckpoints].
 * Закрывает DSH-014, DSH-015, DSH-017, DSH-019, DSH-099, DSH-101, DSH-180.
 */
internal object FileCheckpointsStore {

    /** Ошибка повреждения индекса точек или вариантов; исходный файл сохраняется как `.corrupt-*` (DSH-099, DSH-180). */
    class CorruptIndexException(message: String, cause: Throwable? = null) : IOException(message, cause)

    @Serializable
    data class StoreMeta(val snapshotCounter: Long = 0L)

    @Serializable
    data class StatEntry(val length: Long, val mtimeNanos: Long, val ctimeNanos: Long)

    /** Межэкземплярная блокировка процесса по каноническому пути каталога хранилища (DSH-101). */
    private val locks = ConcurrentHashMap<String, ReentrantLock>()

    fun lockFor(dir: File): ReentrantLock {
        val key = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
        return locks.computeIfAbsent(key) { ReentrantLock() }
    }

    /** Уникальная атомарная запись JSON-файлов индексов с `fsync` (DSH-101). */
    fun writeAtomically(target: File, text: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, ".${target.name}.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            try {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (tmp.exists()) runCatching { tmp.delete() }
        }
    }

    /** Прочитать JSON-индекс строго: отсутствие файла → emptyList, повреждение → копия `.corrupt-*` + исключение (DSH-099, DSH-180). */
    inline fun <reified T> readListStrict(file: File, json: Json): List<T> {
        if (!file.exists()) return emptyList()
        return try {
            json.decodeFromString<List<T>>(file.readText())
        } catch (e: Exception) {
            backupCorruptFile(file)
            throw CorruptIndexException("Corrupt checkpoint index: ${file.name}", e)
        }
    }

    fun backupCorruptFile(file: File) {
        if (!file.isFile) return
        val backup = File(file.parentFile, "${file.name}.corrupt-${System.currentTimeMillis()}")
        runCatching {
            if (!backup.exists()) {
                Files.copy(file.toPath(), backup.toPath(), StandardCopyOption.COPY_ATTRIBUTES)
            }
        }
    }

    fun incrementSnapshotCounter(metaFile: File, json: Json): Long {
        val current = runCatching {
            if (metaFile.isFile) json.decodeFromString<StoreMeta>(metaFile.readText()).snapshotCounter else 0L
        }.getOrDefault(0L)
        val next = current + 1L
        runCatching { writeAtomically(metaFile, json.encodeToString(StoreMeta(next))) }
        return next
    }

    fun readStatCache(statFile: File, json: Json): Map<String, StatEntry> =
        runCatching {
            if (statFile.isFile) json.decodeFromString<Map<String, StatEntry>>(statFile.readText()) else emptyMap()
        }.getOrDefault(emptyMap())

    fun writeStatCache(statFile: File, cache: Map<String, StatEntry>, json: Json) {
        runCatching { writeAtomically(statFile, json.encodeToString(cache)) }
    }

    /** Измерить `(mtimeNanos, ctimeNanos)` для защиты от `racy-git` и подмены `mtime` (DSH-019). */
    fun readFileTimes(path: Path): Pair<Long, Long>? = runCatching {
        val mtime = Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toInstant()
        val mtimeNanos = mtime.epochSecond * 1_000_000_000L + mtime.nano
        val ctimeObj = runCatching { Files.getAttribute(path, "unix:ctime", LinkOption.NOFOLLOW_LINKS) }.getOrNull()
        val ctimeNanos = when (ctimeObj) {
            is FileTime -> {
                val inst = ctimeObj.toInstant()
                inst.epochSecond * 1_000_000_000L + inst.nano
            }
            else -> -1L
        }
        mtimeNanos to ctimeNanos
    }.getOrNull()

    /**
     * Можно ли безопасно переиспользовать blob из `DirCache` без повторного чтения содержимого (DSH-019).
     * Даже при наличии `unix:ctime` применяется racy-git окно относительно записи индекса (грубый тик Linux VFS).
     */
    fun canReuseBlob(
        prev: DirCacheEntry?,
        cachedStat: StatEntry?,
        len: Long,
        modified: Instant,
        currentTimes: Pair<Long, Long>?,
        indexMtimeMs: Long,
        indexCtimeNanos: Long = -1L,
    ): Boolean {
        if (prev == null || prev.length.toLong() != len || prev.lastModifiedInstant != modified) return false
        if (currentTimes == null || cachedStat == null) return false
        val (mtimeNanos, ctimeNanos) = currentTimes
        if (cachedStat.length != len || cachedStat.mtimeNanos != mtimeNanos) return false
        if (indexMtimeMs <= 0L) return false
        val mtimeOutsideRacy = kotlin.math.abs(modified.toEpochMilli() - indexMtimeMs) > RACY_WINDOW_MS
        return if (ctimeNanos >= 0L && cachedStat.ctimeNanos >= 0L) {
            // POSIX ctime обновляется и при записи байтов, и при setLastModified; дополнительно защищаемся от грубого тика VFS.
            if (cachedStat.ctimeNanos != ctimeNanos) return false
            val ctimeMs = ctimeNanos / 1_000_000L
            val ctimeOutsideRacy = kotlin.math.abs(ctimeMs - indexMtimeMs) > RACY_WINDOW_MS &&
                (indexCtimeNanos < 0L || ctimeNanos < indexCtimeNanos)
            ctimeOutsideRacy && mtimeOutsideRacy
        } else {
            mtimeOutsideRacy
        }
    }

    /**
     * Проверить конфликты типов (`файл -> родительский каталог`, `каталог -> файл`) и симлинки ДО любых правок (DSH-014, DSH-015).
     * Если каталог заменяется файлом, внутри него не должно оставаться неотслеживаемых/защищённых файлов вне `removeTargetPaths`.
     */
    fun validateNoTypeConflicts(
        project: File,
        wantTargets: Map<String, File>,
        removeTargetPaths: Set<Path>,
    ) {
        val projectRoot = project.canonicalFile.toPath().normalize()
        for ((rel, out) in wantTargets) {
            val outPath = out.toPath().normalize()
            if (Files.isDirectory(outPath, LinkOption.NOFOLLOW_LINKS)) {
                val hasProtectedChild = directoryContainsNonRemovedEntry(out, removeTargetPaths)
                if (hasProtectedChild) {
                    throw IOException("Cannot replace directory '$rel' with file: contains untracked or protected files")
                }
            }
            var cur = out.parentFile?.toPath()?.normalize()
            while (cur != null && cur != projectRoot && cur.startsWith(projectRoot)) {
                if (Files.isSymbolicLink(cur)) {
                    throw IllegalArgumentException("symlink parent directory: $cur")
                }
                if (Files.exists(cur, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(cur, LinkOption.NOFOLLOW_LINKS)) {
                    if (cur !in removeTargetPaths) {
                        throw IOException("Cannot restore '$rel': parent path is an existing file ($cur)")
                    }
                }
                cur = cur.parent
            }
        }
    }

    private fun directoryContainsNonRemovedEntry(dir: File, removeTargetPaths: Set<Path>): Boolean {
        val stack = ArrayDeque<File>()
        dir.listFiles()?.forEach { stack.addLast(it) }
        while (stack.isNotEmpty()) {
            val item = stack.removeLast()
            val p = item.toPath().normalize()
            if (Files.isSymbolicLink(p)) return true
            if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) {
                val children = item.listFiles() ?: return true
                if (children.isEmpty()) continue
                children.forEach { stack.addLast(it) }
            } else {
                if (p !in removeTargetPaths) return true
            }
        }
        return false
    }

    /**
     * Выполнить транзакционную запись целевого дерева и удаление лишних файлов с полным откатом при сбое (DSH-015)
     * и защитой неотслеживаемых/крупных файлов (DSH-014).
     */
    fun applyRestoreTransactionally(
        project: File,
        storeDir: File,
        repo: FileRepository,
        targetTree: ObjectId,
        wantTargets: Map<String, File>,
        removeTargets: Map<String, File>,
    ) {
        val rollbackDir = File(storeDir, ".restore-rollback-${UUID.randomUUID()}")
        val backedUpPaths = ArrayList<Pair<String, File>>()
        val createdTargets = ArrayList<File>()
        val createdDirs = ArrayList<File>()
        val projectRootPath = project.canonicalFile.toPath().normalize()
        var committed = false

        fun backupBeforeModify(rel: String, target: File) {
            val targetPath = target.toPath()
            if (!Files.exists(targetPath, LinkOption.NOFOLLOW_LINKS)) return
            val aside = File(rollbackDir, rel)
            aside.parentFile?.mkdirs()
            when {
                Files.isSymbolicLink(targetPath) -> {
                    Files.createSymbolicLink(aside.toPath(), Files.readSymbolicLink(targetPath))
                    Files.delete(targetPath)
                }
                Files.isDirectory(targetPath, LinkOption.NOFOLLOW_LINKS) -> {
                    SafeFiles.copyTree(target, aside, overwrite = true)
                    SafeFiles.deleteTree(target)
                }
                else -> {
                    try {
                        Files.move(targetPath, aside.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                    } catch (_: Exception) {
                        Files.copy(targetPath, aside.toPath(), StandardCopyOption.COPY_ATTRIBUTES, StandardCopyOption.REPLACE_EXISTING)
                        Files.delete(targetPath)
                    }
                }
            }
            backedUpPaths += rel to target
        }

        try {
            // Сначала отодвигаем удаляемые файлы (в т.ч. файл `z`, освобождающий место под каталог `z/child`).
            for ((rel, targetFile) in removeTargets) {
                val p = targetFile.toPath()
                if (!Files.isSymbolicLink(p) && Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                    backupBeforeModify(rel, targetFile)
                }
            }
            TreeWalk(repo).use { tw ->
                tw.addTree(targetTree)
                tw.isRecursive = true
                while (tw.next()) {
                    val rel = tw.pathString
                    val out = wantTargets[rel] ?: continue
                    val mode = tw.getFileMode(0)
                    if (mode != FileMode.REGULAR_FILE && mode != FileMode.EXECUTABLE_FILE) continue
                    val parent = out.parentFile
                    if (parent != null && !parent.exists()) {
                        val missingAncestors = ArrayList<File>()
                        var walkDir: File? = parent
                        while (walkDir != null && !walkDir.exists()) {
                            val walkPath = walkDir.toPath().normalize()
                            if (walkPath == projectRootPath || !walkPath.startsWith(projectRootPath)) break
                            missingAncestors += walkDir
                            walkDir = walkDir.parentFile
                        }
                        if (!parent.mkdirs() && !parent.isDirectory) {
                            throw IOException("Cannot create parent directory for $rel")
                        }
                        // Сохраняем от корня к листьям, чтобы при откате удалять в обратном порядке (от листьев к корню).
                        for (dir in missingAncestors.asReversed()) {
                            createdDirs += dir
                        }
                    }
                    val outPath = out.toPath()
                    if (Files.exists(outPath, LinkOption.NOFOLLOW_LINKS)) {
                        backupBeforeModify(rel, out)
                    } else {
                        createdTargets += out
                    }
                    val tmp = File(out.parentFile ?: project, ".${out.name}.cp-tmp-${UUID.randomUUID()}")
                    try {
                        FileOutputStream(tmp).use { fos ->
                            repo.open(tw.getObjectId(0)).copyTo(fos)
                            fos.fd.sync()
                        }
                        val isExec = mode == FileMode.EXECUTABLE_FILE
                        tmp.setReadable(true, false)
                        tmp.setWritable(true, true)
                        tmp.setExecutable(isExec, false)
                        try {
                            Files.move(tmp.toPath(), outPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                            Files.move(tmp.toPath(), outPath, StandardCopyOption.REPLACE_EXISTING)
                        }
                        out.setExecutable(isExec, false)
                    } finally {
                        if (tmp.exists()) runCatching { tmp.delete() }
                    }
                }
            }
            committed = true
        } catch (t: Throwable) {
            // Откат всех частичных изменений, сделанных до сбоя (DSH-015).
            for (created in createdTargets.asReversed()) {
                runCatching { Files.deleteIfExists(created.toPath()) }
            }
            for (createdDir in createdDirs.asReversed()) {
                runCatching { Files.deleteIfExists(createdDir.toPath()) }
            }
            for ((rel, orig) in backedUpPaths.asReversed()) {
                val aside = File(rollbackDir, rel)
                runCatching {
                    val origPath = orig.toPath()
                    if (Files.exists(origPath, LinkOption.NOFOLLOW_LINKS)) {
                        if (Files.isDirectory(origPath, LinkOption.NOFOLLOW_LINKS)) SafeFiles.deleteTree(orig)
                        else Files.deleteIfExists(origPath)
                    }
                    orig.parentFile?.mkdirs()
                    val asidePath = aside.toPath()
                    when {
                        Files.isSymbolicLink(asidePath) -> Files.createSymbolicLink(origPath, Files.readSymbolicLink(asidePath))
                        Files.isDirectory(asidePath, LinkOption.NOFOLLOW_LINKS) -> SafeFiles.copyTree(aside, orig, overwrite = true)
                        else -> Files.move(asidePath, origPath, StandardCopyOption.REPLACE_EXISTING)
                    }
                }
            }
            throw t
        } finally {
            if (committed || rollbackDir.exists()) {
                runCatching { SafeFiles.deleteTree(rollbackDir) }
            }
        }
    }

    fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private const val RACY_WINDOW_MS = 2_000L
}
