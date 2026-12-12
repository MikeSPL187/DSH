package com.dsh.runtime.host

import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

/**
 * Вспомогательные операции установки rootfs: загрузка архива с уникальным `.part`-файлом,
 * потоковая распаковка tar.gz с проверкой лимитов и симлинков, вычисление SHA-256 и
 * безопасная миграция пользовательских данных (`root/.dsh`, `root/.agents`, scoped `@scope/<pkg>` в `node_modules`).
 */
internal object RootfsArchiveSupport {

    fun downloadArchive(
        httpClient: OkHttpClient,
        manifest: RootfsManifest,
        target: File,
        maxDownloadBytes: Long,
        onProgress: (Float) -> Unit,
    ): Result<Unit> {
        target.parentFile?.mkdirs()
        // Уникальный .part-файл исключает перезапись при параллельных вызовах (DSH-003).
        val part = File(target.parentFile, "${target.name}.${UUID.randomUUID()}.part")
        return try {
            val request = Request.Builder().url(manifest.downloadUrl).build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return Result.failure(
                        IllegalStateException(
                            HostStrings.get(R.string.rt_http_failed, "rootfs download failed: HTTP %1\$d", response.code)
                        )
                    )
                }
                val body = response.body ?: return Result.failure(
                    IllegalStateException(com.dsh.core.model.Tr.t("rootfs download response is empty", "Пустой ответ при загрузке rootfs"))
                )
                val total = body.contentLength()
                if (total > maxDownloadBytes) {
                    return Result.failure(
                        IllegalStateException(
                            com.dsh.core.model.Tr.t(
                                "Rootfs download exceeds maximum allowed size ($maxDownloadBytes bytes)",
                                "Размер загрузки rootfs превышает допустимый лимит ($maxDownloadBytes байт)",
                            )
                        )
                    )
                }
                body.byteStream().use { input ->
                    FileOutputStream(part).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var written = 0L
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            written += read
                            if (written > maxDownloadBytes) {
                                throw IllegalStateException(
                                    com.dsh.core.model.Tr.t(
                                        "Rootfs download exceeded maximum allowed size ($maxDownloadBytes bytes)",
                                        "Загрузка rootfs превысила допустимый лимит ($maxDownloadBytes байт)",
                                    )
                                )
                            }
                            output.write(buffer, 0, read)
                            if (total > 0) onProgress((written.toFloat() / total).coerceIn(0f, 1f))
                        }
                        output.fd.sync()
                    }
                }
            }
            if (part.renameTo(target)) {
                Result.success(Unit)
            } else {
                Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                Result.success(Unit)
            }
        } catch (e: Exception) {
            part.delete()
            Result.failure(e)
        }
    }

    /**
     * Перенести пользовательские данные из прежнего образа (`previous`) в новый [layout]:
     * - `root/.dsh` (кроме `profiles/web/node_modules`, которые объединяются по отдельным пакетам и `@scope/<pkg>`) (DSH-005);
     * - `root/.agents` (ручные инструкции в `AGENTS.md` вне блока памяти и прочие пользовательские файлы) (DSH-004).
     */
    fun migrateUserHomeAndModules(previous: File, layout: RuntimeLayout) {
        val previousHome = File(previous, "root/.dsh")
        if (previousHome.isDirectory) {
            val nodeModulesRel = "profiles/web/node_modules"
            SafeFiles.copyTree(previousHome, layout.dshHomeDir, overwrite = true) { rel ->
                rel == nodeModulesRel || rel.startsWith("$nodeModulesRel/")
            }
            mergeNodeModules(
                oldModules = File(previousHome, nodeModulesRel),
                newModules = File(layout.dshHomeDir, nodeModulesRel),
                previousRoot = previous,
                newRoot = layout.rootfsDir,
            )
        }
        val previousAgents = File(previous, "root/.agents")
        if (previousAgents.isDirectory) {
            layout.agentsHomeDir.mkdirs()
            SafeFiles.copyTree(previousAgents, layout.agentsHomeDir, overwrite = true)
        }
        // pnpm-lock старого профиля может зафиксировать старый DSH; удаляем, новый разберёт заново.
        runCatching {
            File(layout.dshHomeDir, "profiles/web/pnpm-lock.yaml").delete()
        }
    }

    /**
     * Объединить пакеты `node_modules` из старого образа в новый без перезаписи базовых пакетов нового образа.
     * Для каталогов `@scope` объединение выполняется рекурсивно по отдельным пакетам `@scope/<pkg>` (DSH-005).
     */
    internal fun mergeNodeModules(
        oldModules: File,
        newModules: File,
        previousRoot: File? = null,
        newRoot: File? = null,
    ) {
        if (!oldModules.isDirectory) return
        val prevCanonicalPrefix = previousRoot?.let { runCatching { it.canonicalPath + File.separator }.getOrNull() }
        val newCanonicalPrefix = newRoot?.let { runCatching { it.canonicalPath + File.separator }.getOrNull() }
        oldModules.listFiles()?.filter { !it.name.startsWith(".") }?.forEach { entry ->
            val entryPath = entry.toPath()
            if (entry.name.startsWith("@")) {
                val isSym = Files.isSymbolicLink(entryPath)
                val resolvedOldScope = if (isSym) {
                    val canonical = runCatching { entry.canonicalFile }.getOrNull()
                    if (canonical != null && canonical.isDirectory &&
                        prevCanonicalPrefix != null && canonical.path.startsWith(prevCanonicalPrefix)
                    ) canonical else null
                } else if (entry.isDirectory) {
                    entry
                } else {
                    null
                }
                if (resolvedOldScope != null) {
                    val newScopeEntry = File(newModules, entry.name)
                    val targetScopeDir = resolveTargetScopeDir(
                        scopeName = entry.name,
                        newScopeEntry = newScopeEntry,
                        newRoot = newRoot,
                        newCanonicalPrefix = newCanonicalPrefix,
                    )
                    resolvedOldScope.listFiles()?.filter { !it.name.startsWith(".") }?.forEach { scopedPkg ->
                        copyPackageIfAbsent(scopedPkg, File(targetScopeDir, scopedPkg.name), targetScopeDir)
                    }
                    if (isSym && !Files.exists(newScopeEntry.toPath(), LinkOption.NOFOLLOW_LINKS) && targetScopeDir != newScopeEntry) {
                        copyPackageIfAbsent(entry, newScopeEntry, newModules)
                    }
                    return@forEach
                }
            }
            copyPackageIfAbsent(entry, File(newModules, entry.name), newModules)
        }
    }

    private fun resolveTargetScopeDir(
        scopeName: String,
        newScopeEntry: File,
        newRoot: File?,
        newCanonicalPrefix: String?,
    ): File {
        if (Files.isSymbolicLink(newScopeEntry.toPath())) {
            val resolved = runCatching { newScopeEntry.canonicalFile }.getOrNull()
            if (resolved != null && resolved.isDirectory &&
                (newCanonicalPrefix == null || resolved.path.startsWith(newCanonicalPrefix))
            ) {
                return resolved
            }
        }
        if (scopeName == "@deepseek-ai" && newRoot != null) {
            val bundledScope = File(newRoot, "usr/local/lib/node_modules/@deepseek-ai/dsh/node_modules/@deepseek-ai")
            if (bundledScope.isDirectory) return bundledScope
        }
        return newScopeEntry
    }

    private fun copyPackageIfAbsent(source: File, target: File, parentDir: File) {
        if (Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) return
        parentDir.mkdirs()
        val srcPath = source.toPath()
        when {
            Files.isSymbolicLink(srcPath) -> {
                Files.createSymbolicLink(target.toPath(), Files.readSymbolicLink(srcPath))
            }
            source.isDirectory -> {
                SafeFiles.copyTree(source, target, overwrite = false)
            }
            source.isFile -> {
                Files.copy(srcPath, target.toPath(), StandardCopyOption.COPY_ATTRIBUTES, LinkOption.NOFOLLOW_LINKS)
            }
        }
    }

    fun estimatedUnpackedBytes(archive: File): Long =
        maxOf(gzipUncompressedSize(archive), archive.length() * 3)

    /** gzip ISIZE: несжатый размер mod 2^32 (для rootfs < 4 ГБ — точный). */
    fun gzipUncompressedSize(archive: File): Long =
        runCatching {
            java.io.RandomAccessFile(archive, "r").use { raf ->
                if (raf.length() < 4) return@use 0L
                raf.seek(raf.length() - 4)
                val b = ByteArray(4)
                raf.readFully(b)
                (b[0].toLong() and 0xff) or
                    ((b[1].toLong() and 0xff) shl 8) or
                    ((b[2].toLong() and 0xff) shl 16) or
                    ((b[3].toLong() and 0xff) shl 24)
            }
        }.getOrDefault(0L)

    fun extractTarGz(
        archive: File,
        destination: File,
        limits: RootfsInstaller.Limits,
        onProgress: (Float) -> Unit,
    ) {
        val totalBytes = maxOf(gzipUncompressedSize(archive), archive.length()).coerceAtLeast(1)
        val canonicalDest = destination.canonicalPath + File.separator
        FileInputStream(archive).use { fileIn ->
            GzipCompressorInputStream(fileIn).use { gzipIn ->
                TarArchiveInputStream(gzipIn).use { tar ->
                    var processed = 0L
                    var entryCount = 0
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val entry = tar.nextEntry ?: break
                        entryCount++
                        if (entryCount > limits.maxTarEntries) {
                            throw IllegalStateException(
                                com.dsh.core.model.Tr.t(
                                    "Rootfs archive exceeds maximum entry count (${limits.maxTarEntries})",
                                    "Архив rootfs превышает лимит числа записей (${limits.maxTarEntries})",
                                )
                            )
                        }
                        val name = entry.name.replace('\\', '/')
                            .split('/')
                            .filter { it.isNotEmpty() && it != "." }
                            .joinToString("/")
                        if (name.isEmpty()) continue
                        val target = File(destination, name)
                        if (!target.canonicalPath.startsWith(canonicalDest)) {
                            throw IllegalStateException(
                                com.dsh.core.model.Tr.t(
                                    "rootfs archive contains an invalid path: $name",
                                    "Архив rootfs содержит недопустимый путь: $name",
                                )
                            )
                        }
                        ensureNoSymlinkParents(destination, target)
                        when {
                            entry.isDirectory -> target.mkdirs()
                            entry.isSymbolicLink -> {
                                if (!isSafeSymlinkTarget(name, entry.linkName)) {
                                    throw IllegalStateException(
                                        com.dsh.core.model.Tr.t(
                                            "rootfs archive contains an escaping symlink: $name -> ${entry.linkName}",
                                            "Архив rootfs содержит выходящую наружу ссылку: $name -> ${entry.linkName}",
                                        )
                                    )
                                }
                                target.parentFile?.mkdirs()
                                Files.deleteIfExists(target.toPath())
                                Files.createSymbolicLink(target.toPath(), Paths.get(entry.linkName))
                            }
                            entry.isLink -> {
                                val linkName = entry.linkName.replace('\\', '/')
                                    .split('/')
                                    .filter { it.isNotEmpty() && it != "." }
                                    .joinToString("/")
                                val linkSource = File(destination, linkName)
                                if (!linkSource.canonicalPath.startsWith(canonicalDest) || Files.isSymbolicLink(linkSource.toPath())) {
                                    throw IllegalStateException(
                                        com.dsh.core.model.Tr.t(
                                            "rootfs archive contains an escaping hard link: $name -> ${entry.linkName}",
                                            "Архив rootfs содержит выходящую наружу жёсткую ссылку: $name -> ${entry.linkName}",
                                        )
                                    )
                                }
                                if (linkSource.isFile) {
                                    val srcLen = linkSource.length()
                                    if (srcLen > limits.maxTarEntryBytes || processed + srcLen > limits.maxTarTotalBytes) {
                                        throw IllegalStateException(
                                            com.dsh.core.model.Tr.t(
                                                "Rootfs archive exceeds extraction size limit",
                                                "Распаковка архива rootfs превысила лимит размера",
                                            )
                                        )
                                    }
                                    target.parentFile?.mkdirs()
                                    linkSource.copyTo(target, overwrite = true)
                                    processed += srcLen
                                    applyMode(target, entry.mode)
                                }
                            }
                            else -> {
                                if (entry.size > limits.maxTarEntryBytes) {
                                    throw IllegalStateException(
                                        com.dsh.core.model.Tr.t(
                                            "Rootfs archive entry exceeds maximum size: $name",
                                            "Файл в архиве rootfs превышает максимальный размер: $name",
                                        )
                                    )
                                }
                                target.parentFile?.mkdirs()
                                var entryBytes = 0L
                                FileOutputStream(target).use { output ->
                                    var read: Int
                                    while (tar.read(buffer).also { read = it } != -1) {
                                        entryBytes += read
                                        processed += read
                                        if (entryBytes > limits.maxTarEntryBytes) {
                                            throw IllegalStateException(
                                                com.dsh.core.model.Tr.t(
                                                    "Rootfs archive entry exceeds maximum size: $name",
                                                    "Файл в архиве rootfs превышает максимальный размер: $name",
                                                )
                                            )
                                        }
                                        if (processed > limits.maxTarTotalBytes) {
                                            throw IllegalStateException(
                                                com.dsh.core.model.Tr.t(
                                                    "Rootfs archive exceeds total unpacked size limit (${limits.maxTarTotalBytes} bytes)",
                                                    "Общий размер распаковки rootfs превысил лимит (${limits.maxTarTotalBytes} байт)",
                                                )
                                            )
                                        }
                                        output.write(buffer, 0, read)
                                    }
                                }
                                applyMode(target, entry.mode)
                            }
                        }
                        onProgress((processed.toFloat() / totalBytes).coerceIn(0f, 1f))
                    }
                }
            }
        }
    }

    private fun ensureNoSymlinkParents(destination: File, target: File) {
        val rootPath = destination.toPath().normalize()
        var current = target.parentFile?.toPath()?.normalize()
        while (current != null && current != rootPath && current.startsWith(rootPath)) {
            if (Files.isSymbolicLink(current)) {
                throw IllegalStateException(
                    com.dsh.core.model.Tr.t(
                        "Rootfs archive traverses symlinked parent directory: $current",
                        "Архив rootfs проходит через симлинк в родительской директории: $current",
                    )
                )
            }
            current = current.parent
        }
    }

    fun isSafeSymlinkTarget(entryName: String, linkName: String): Boolean {
        if (linkName.isEmpty() || linkName.contains('\u0000')) return false
        if (linkName.startsWith("/")) return true
        val stack = ArrayDeque(entryName.split('/').filter { it.isNotEmpty() }.dropLast(1))
        for (segment in linkName.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (stack.isEmpty()) return false else stack.removeLast()
                else -> stack.addLast(segment)
            }
        }
        return true
    }

    fun applyMode(file: File, mode: Int) {
        if (!file.isFile) return
        val executable = (mode and 0b001_001_001) != 0
        file.setExecutable(executable, false)
        file.setReadable(true, false)
        file.setWritable((mode and 0b010_000_000) != 0, true)
    }

    fun unwrapSingleRoot(staging: File): File {
        val children = staging.listFiles().orEmpty().filterNot { it.name == "." || it.name == ".." }
        return if (children.size == 1 && children[0].isDirectory) children[0] else staging
    }

    fun digestMatches(file: File, expected: String): Boolean {
        if (expected.isBlank()) return false
        return calculateSha256(file).equals(expected.removePrefix("sha256:"), ignoreCase = true)
    }

    fun calculateSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buffer = ByteArray(64 * 1024)
            var bytesRead: Int
            while (fis.read(buffer).also { bytesRead = it } != -1) {
                digest.update(buffer, 0, bytesRead)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
