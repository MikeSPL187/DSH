package com.dsh.runtime.host

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

/** Пределы распаковки архивов одной установки плагина (защита от zip/tar-бомб). */
internal object PluginArchiveLimits {
    const val MAX_TOTAL_UNCOMPRESSED_BYTES = 512L * 1024 * 1024
    const val MAX_ENTRY_BYTES = 128L * 1024 * 1024
    const val MAX_ENTRIES = 60_000
}

/** Общий бюджет распаковки одной установки (со всеми зависимостями). */
internal class InstallBudget {
    var bytes = 0L
    var entries = 0
    var packages = 0

    fun addEntry() {
        if (++entries > PluginArchiveLimits.MAX_ENTRIES) {
            throw IllegalStateException(
                HostStrings.get(R.string.pi_too_many_entries, "The archive has more than %1\$d entries", PluginArchiveLimits.MAX_ENTRIES),
            )
        }
    }

    fun addBytes(count: Long) {
        bytes += count
        if (bytes > PluginArchiveLimits.MAX_TOTAL_UNCOMPRESSED_BYTES) {
            throw IllegalStateException(
                HostStrings.get(
                    R.string.pi_too_large,
                    "Extracted size exceeds %1\$d MB",
                    PluginArchiveLimits.MAX_TOTAL_UNCOMPRESSED_BYTES / (1024 * 1024),
                ),
            )
        }
    }
}

/** Временная папка пакета одной установки; удаляется в конце. */
internal class StagedPackage(val dir: File) : AutoCloseable {
    override fun close() {
        SafeFiles.deleteTree(dir)
    }
}

/** Вспомогательные операции безопасной распаковки и копирования для [PluginBundleInstaller]. */
internal object PluginArchiveExtractor {
    fun copyLimited(input: InputStream, target: File, budget: InstallBudget?) {
        target.outputStream().use { output ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var written = 0L
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                written += read
                if (written > PluginArchiveLimits.MAX_ENTRY_BYTES) {
                    throw IllegalStateException(
                        HostStrings.get(
                            R.string.pi_entry_too_large,
                            "A file in the archive exceeds %1\$d MB",
                            PluginArchiveLimits.MAX_ENTRY_BYTES / (1024 * 1024),
                        ),
                    )
                }
                budget?.addBytes(read.toLong())
                output.write(buffer, 0, read)
            }
        }
    }

    fun copyTreeLimited(source: File, target: File, budget: InstallBudget?) {
        val sourcePath = source.toPath()
        java.nio.file.Files.walk(sourcePath).use { stream ->
            stream.forEach { path ->
                if (java.nio.file.Files.isSymbolicLink(path)) return@forEach
                val relative = sourcePath.relativize(path).toString()
                val destination = if (relative.isEmpty()) target else File(target, relative)
                if (java.nio.file.Files.isDirectory(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    destination.mkdirs()
                } else if (java.nio.file.Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    budget?.addEntry()
                    destination.parentFile?.mkdirs()
                    java.nio.file.Files.newInputStream(path).use { input -> copyLimited(input, destination, budget) }
                }
            }
        }
    }

    fun extractZipToStaging(bytes: ByteArray, stagingDir: File, budget: InstallBudget): StagedPackage {
        val staging = StagedPackage(stagingDir)
        try {
            ZipInputStream(bytes.inputStream()).use { zip ->
                var rootPrefix: String? = null
                while (true) {
                    val entry = zip.nextEntry ?: break
                    budget.addEntry()
                    val name = entry.name
                    rootPrefix = rootPrefix ?: name.substringBefore('/', "") + "/"
                    val relative = name.removePrefix(rootPrefix).trimEnd('/')
                    if (relative.isNotBlank()) {
                        val target = safeChild(staging.dir, relative)
                        if (entry.isDirectory) {
                            target.mkdirs()
                        } else {
                            target.parentFile?.mkdirs()
                            copyLimited(zip, target, budget)
                        }
                    }
                    zip.closeEntry()
                }
            }
        } catch (error: Throwable) {
            staging.close()
            throw error
        }
        return staging
    }

    fun extractTarGzToStaging(bytes: ByteArray, stagingDir: File, budget: InstallBudget): StagedPackage {
        val staging = StagedPackage(stagingDir)
        try {
            GzipCompressorInputStream(bytes.inputStream()).use { gzip ->
                TarArchiveInputStream(gzip).use { tar ->
                    while (true) {
                        val entry = tar.nextEntry ?: break
                        budget.addEntry()
                        if (!entry.isFile) continue
                        val name = entry.name.removePrefix("package/")
                        if (name.isBlank()) continue
                        val target = safeChild(staging.dir, name)
                        target.parentFile?.mkdirs()
                        copyLimited(tar, target, budget)
                    }
                }
            }
        } catch (error: Throwable) {
            staging.close()
            throw error
        }
        return staging
    }

    fun safeChild(root: File, relative: String): File {
        val normalized = relative.replace('\\', '/')
        if (normalized.startsWith("/") || normalized.split('/').any { it == ".." } || normalized.contains('\u0000')) {
            throw IllegalStateException(
                com.dsh.core.model.Tr.t("Archive path escapes the root: $relative", "Путь в архиве выходит за пределы папки: $relative"),
            )
        }
        val file = File(root, normalized)
        if (!file.canonicalFile.toPath().startsWith(root.canonicalFile.toPath())) {
            throw IllegalStateException(
                com.dsh.core.model.Tr.t("Archive path escapes the target directory: $relative", "Путь в архиве выходит за целевую папку: $relative"),
            )
        }
        return file
    }
}
