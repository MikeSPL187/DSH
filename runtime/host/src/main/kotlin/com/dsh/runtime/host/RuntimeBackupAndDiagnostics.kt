package com.dsh.runtime.host

import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Подпись резервной копии ключом этого телефона (HMAC-SHA256 в Android Keystore, ключ не покидает устройство).
 * null — подписать нельзя (Keystore недоступен).
 */
fun interface BackupSigner {
    fun sign(data: ByteArray): ByteArray?
}

/**
 * Что будет восстановлено: копия уже распакована во временную папку рядом с данными Host, файлы ещё не тронуты.
 * @param files пути файлов копии (от `DSH_HOME`), которые будут записаны.
 * @param replaced из них — те, что уже есть и будут заменены.
 * @param trusted копия подписана ключом этого телефона и не изменена.
 */
class RestorePlan(
    internal val staging: File,
    val files: List<String>,
    val replaced: List<String>,
    val trusted: Boolean,
)

/**
 * Резервная копия данных пользователя и выгрузка диагностики без секретов.
 *
 * Копия подписывается [signer] (G-05): при восстановлении копия с этого телефона узнаётся, а чужая или
 * изменённая (в ней могут быть включённые плагины, пресет прав, конфиги MCP — всё, что Host выполнит после
 * запуска) показывается с предупреждением. Восстановление — в два шага: [prepareRestore] распаковывает во
 * временную папку и показывает, что будет заменено; [applyRestore] переносит файлы с откатом при сбое.
 */
class RuntimeBackupAndDiagnostics(
    private val layout: RuntimeLayout,
    private val signer: BackupSigner? = null,
) {
    private fun timestampNow(): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    suspend fun createUserDataBackup(): Result<File> = withContext(Dispatchers.IO) {
        layout.ensureDirectories()
        val timestamp = timestampNow()
        val backupZip = File(layout.backupsDir, "dsh_backup_$timestamp.zip")

        try {
            val rows = ArrayList<Pair<String, String>>()
            val budget = BackupBudget()
            ZipOutputStream(FileOutputStream(backupZip)).use { zos ->
                // Хотя бы одна корневая запись снимка.
                val markerEntry = ZipEntry(BACKUP_MARKER)
                zos.putNextEntry(markerEntry)
                zos.write("DSH User Data Snapshot $timestamp\n".toByteArray(Charsets.UTF_8))
                zos.closeEntry()

                if (layout.dshHomeDir.exists() && !Files.isSymbolicLink(layout.dshHomeDir.toPath())) {
                    zipDirectory(layout.dshHomeDir, "dsh_home", zos, rows, budget)
                }
                // Подпись — последней записью: HMAC ключом телефона от хэша содержимого (пути и файлы).
                signer?.let { runCatching { it.sign(ContentDigest.ofRows(rows).toByteArray()) }.getOrNull() }?.let { mac ->
                    zos.putNextEntry(ZipEntry(BACKUP_SIGNATURE))
                    zos.write((SIGNATURE_PREFIX + ContentDigest.hex(mac)).toByteArray(Charsets.US_ASCII))
                    zos.closeEntry()
                }
            }
            Result.success(backupZip)
        } catch (ce: CancellationException) {
            runCatching { backupZip.delete() }
            throw ce
        } catch (e: Exception) {
            runCatching { backupZip.delete() }
            Result.failure(e)
        }
    }

    suspend fun exportDiagnosticsZip(): Result<File> = withContext(Dispatchers.IO) {
        layout.ensureDirectories()
        val timestamp = timestampNow()
        // Прошлые архивы диагностики больше не нужны (их уже отдали через «Поделиться») — не копим.
        HostLog.rotate(layout.logsDir, "dsh_diagnostics_", ".zip", HostLog.KEEP_DIAGNOSTICS)
        val diagZip = File(layout.logsDir, "dsh_diagnostics_$timestamp.zip")

        try {
            ZipOutputStream(FileOutputStream(diagZip)).use { zos ->
                // 1. Журналы окружения (секреты вычищаются, симлинки пропускаются).
                if (layout.logsDir.exists() && !Files.isSymbolicLink(layout.logsDir.toPath())) {
                    layout.logsDir.listFiles()?.forEach { logFile ->
                        val p = logFile.toPath()
                        if (!Files.isSymbolicLink(p) && Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) && logFile.name.endsWith(".log")) {
                            zos.putNextEntry(ZipEntry("logs/${logFile.name}"))
                            writeLogTail(logFile, zos)
                            zos.closeEntry()
                        }
                    }
                }

                // 2. Описание окружения.
                val envSummary = """
                    OS: Android ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT})
                    Brand: ${android.os.Build.BRAND}
                    Model: ${android.os.Build.MODEL}
                    ABI: ${android.os.Build.SUPPORTED_ABIS?.joinToString().orEmpty()}
                    Created: ${Date()}
                """.trimIndent()
                val envEntry = ZipEntry("env_summary.txt")
                zos.putNextEntry(envEntry)
                zos.write(envSummary.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            Result.success(diagZip)
        } catch (ce: CancellationException) {
            runCatching { diagZip.delete() }
            throw ce
        } catch (e: Exception) {
            runCatching { diagZip.delete() }
            Result.failure(e)
        }
    }

    /**
     * Хвост журнала (не больше [DIAGNOSTICS_LOG_BYTES]) построчно через [SecretScrubber] прямо в архив (G-09):
     * журнал не читается в память целиком — старые журналы без предела размера давали OOM.
     */
    private fun writeLogTail(file: File, out: java.io.OutputStream) {
        java.io.RandomAccessFile(file, "r").use { raf ->
            val skip = (raf.length() - DIAGNOSTICS_LOG_BYTES).coerceAtLeast(0)
            raf.seek(skip)
            var skippedPartial = skip == 0L
            if (skip > 0) {
                out.write("[…] ${skip / 1024} KB earlier output omitted\n".toByteArray(Charsets.UTF_8))
            }
            val input = java.nio.channels.Channels.newInputStream(raf.channel)
            HostProcessRunner.readBoundedLines(input, HostProcessRunner.MAX_LINE_BYTES) { line ->
                if (!skippedPartial) {
                    skippedPartial = true
                    return@readBoundedLines
                }
                out.write((SecretScrubber.scrub(line.take(HostLog.MAX_LINE)) + "\n").toByteArray(Charsets.UTF_8))
            }
        }
    }

    internal fun scrubSensitiveInfo(rawText: String): String {
        return SecretScrubber.scrub(rawText)
    }

    private class BackupBudget(var files: Int = 0, var bytes: Long = 0L)

    /** Подсчёт фактически записанных в ZIP байтов с контролем лимитов одного файла и всего архива (DSH-007). */
    private class BoundedCountingOutputStream(
        private val delegate: java.io.OutputStream,
        private val budget: BackupBudget,
        private val entryName: String,
    ) : java.io.OutputStream() {
        private var entryBytes = 0L

        override fun write(b: Int) {
            record(1)
            delegate.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len <= 0) return
            record(len.toLong())
            delegate.write(b, off, len)
        }

        override fun flush() = delegate.flush()

        private fun record(delta: Long) {
            entryBytes += delta
            budget.bytes += delta
            if (entryBytes > MAX_BACKUP_ENTRY_BYTES) {
                throw IllegalStateException("Backup entry exceeds maximum size ($MAX_BACKUP_ENTRY_BYTES bytes): $entryName")
            }
            if (budget.bytes > MAX_BACKUP_BYTES) {
                throw IllegalStateException("Backup exceeds maximum size ($MAX_BACKUP_BYTES bytes)")
            }
        }
    }

    /** Рекурсивно упаковать папку: по символическим ссылкам не ходим (ссылки в node_modules ведут на весь rootfs или образуют цикл). */
    private fun zipDirectory(
        folder: File,
        parentFolder: String,
        zos: ZipOutputStream,
        rows: MutableList<Pair<String, String>>,
        budget: BackupBudget,
    ) {
        // Нечитаемый каталог не должен молча пропадать из подписанной копии (DSH-012).
        val children = folder.listFiles()
            ?: throw IOException("Cannot read directory during backup: ${folder.absolutePath}")
        for (file in children) {
            val path = file.toPath()
            if (Files.isSymbolicLink(path)) continue
            // Копия «без API-ключей»: файлы с секретами в архив не попадают, в остальных ключи вычищаются (BackupSecrets).
            if (SECRET_FILE.containsMatchIn(file.name)) continue
            if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                zipDirectory(file, "$parentFolder/${file.name}", zos, rows, budget)
            } else if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                budget.files++
                if (budget.files > MAX_BACKUP_FILES) {
                    throw IllegalStateException("Backup exceeds maximum file count ($MAX_BACKUP_FILES)")
                }
                val fileLen = file.length()
                if (fileLen > MAX_BACKUP_ENTRY_BYTES) {
                    throw IllegalStateException("Backup entry exceeds maximum size ($MAX_BACKUP_ENTRY_BYTES bytes): ${file.name}")
                }
                if (budget.bytes + fileLen > MAX_BACKUP_BYTES) {
                    throw IllegalStateException("Backup exceeds maximum size ($MAX_BACKUP_BYTES bytes)")
                }
                val entryName = "$parentFolder/${file.name}"
                zos.putNextEntry(ZipEntry(entryName))
                // Хэш — от того, что записано в копию (после очистки секретов): по нему проверяется подпись.
                val digest = java.security.MessageDigest.getInstance("SHA-256")
                val sink = BoundedCountingOutputStream(java.security.DigestOutputStream(zos, digest), budget, entryName)
                BackupSecrets.copyScrubbed(file, sink)
                sink.flush()
                zos.closeEntry()
                rows += entryName.removePrefix("dsh_home/") to ContentDigest.hex(digest.digest())
            }
        }
    }

    /**
     * Восстановить копию из [createUserDataBackup] сразу, без предпросмотра ([prepareRestore] + [applyRestore]).
     * Host на время восстановления должен быть остановлен. Возвращает число восстановленных файлов.
     */
    suspend fun restoreUserDataBackup(input: java.io.InputStream): Result<Int> =
        prepareRestore(input).mapCatching { plan -> applyRestore(plan).getOrThrow() }

    /**
     * Шаг 1: распаковать копию в уникальный временный каталог внутри `.dsh-restore/` (DSH-010),
     * проверить подпись и конфликты типов с `DSH_HOME` (DSH-009).
     */
    suspend fun prepareRestore(input: java.io.InputStream): Result<RestorePlan> = withContext(Dispatchers.IO) {
        val restoreRoot = File(layout.dshHomeDir.parentFile, RESTORE_STAGING).apply { mkdirs() }
        val staging = File(restoreRoot, "run-${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(8)}")
        runSuspendCatching {
            var marked = false
            SafeZip.extract(input, staging, limits = RESTORE_LIMITS) { entry, index ->
                if (index == 0) {
                    require(entry.name == BACKUP_MARKER) { "not a DSH backup" }
                    marked = true
                    return@extract null
                }
                if (entry.name == BACKUP_SIGNATURE) return@extract SIGNATURE_FILE
                val rel = entry.name.takeIf { it.startsWith("dsh_home/") }?.removePrefix("dsh_home/")
                rel?.takeIf { it.isNotBlank() && it != SIGNATURE_FILE && !SECRET_FILE.containsMatchIn(it.substringAfterLast('/')) }
                    ?.let { "$HOME_DIR/$it" }
            }
            require(marked) { "not a DSH backup" }
            val home = File(staging, HOME_DIR).apply { mkdirs() }
            val sigFile = File(staging, SIGNATURE_FILE)
            val signature = sigFile.takeIf {
                !Files.isSymbolicLink(it.toPath()) && it.isFile && it.length() <= MAX_SIGNATURE_BYTES
            }?.readText()?.trim()
            val trusted = signature != null && signature.startsWith(SIGNATURE_PREFIX) && signer != null &&
                runCatching { signer.sign(ContentDigest.ofTree(home).toByteArray()) }.getOrNull()?.let { mac ->
                    java.security.MessageDigest.isEqual(
                        ContentDigest.hex(mac).toByteArray(),
                        signature.removePrefix(SIGNATURE_PREFIX).lowercase().toByteArray(),
                    )
                } == true
            val files = Files.walk(home.toPath()).use { paths ->
                paths.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }
                    .map { home.toPath().relativize(it).joinToString("/") }
                    .collect(java.util.stream.Collectors.toList())
            }.sorted()
            val dshHome = layout.dshHomeDir
            if (dshHome.exists() && !Files.isSymbolicLink(dshHome.toPath())) {
                validateRestoreTargets(dshHome.canonicalFile, files)
            }
            RestorePlan(
                staging = staging,
                files = files,
                replaced = files.filter { Files.exists(File(layout.dshHomeDir, it).toPath(), LinkOption.NOFOLLOW_LINKS) },
                trusted = trusted,
            )
        }.onFailure {
            SafeFiles.deleteTree(staging)
            cleanupEmptyStagingParent(staging)
        }
    }

    /**
     * Шаг 2: перенести файлы копии в `DSH_HOME`. Сначала валидируем конфликты типов (файл вместо каталога
     * и наоборот, DSH-009). При ошибке откатываем все изменения и сохраняем `rollback`/`staging`, если хотя бы
     * один оригинал не удалось вернуть на место (DSH-008).
     */
    suspend fun applyRestore(plan: RestorePlan): Result<Int> = withContext(Dispatchers.IO) {
        val home = File(plan.staging, HOME_DIR)
        val rollback = File(plan.staging, ROLLBACK_DIR)
        val moved = ArrayList<String>()
        val created = ArrayList<String>()
        val result = runSuspendCatching {
            val dshHome = layout.dshHomeDir
            require(!Files.isSymbolicLink(dshHome.toPath())) { "DSH_HOME cannot be a symlink" }
            val canonicalHome = dshHome.apply { mkdirs() }.canonicalFile
            validateRestoreTargets(canonicalHome, plan.files)
            for (rel in plan.files) {
                val source = File(home, rel)
                val target = SafeZip.targetOf(canonicalHome, rel)
                ensureNoSymlinkParents(canonicalHome, target)
                if (Files.isDirectory(target.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    throw IOException("Refusing to replace directory with backup file: $rel")
                }
                if (Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    val aside = File(rollback, rel).apply { parentFile?.mkdirs() }
                    move(target, aside)
                    moved += rel
                }
                target.parentFile?.mkdirs()
                move(source, target)
                created += rel
            }
            plan.files.size
        }
        var rollbackComplete = true
        if (result.isFailure) {
            for (rel in created.asReversed()) {
                val targetPath = File(layout.dshHomeDir, rel).toPath()
                val removed = runCatching { Files.deleteIfExists(targetPath); !Files.exists(targetPath, LinkOption.NOFOLLOW_LINKS) }
                    .getOrDefault(false)
                if (!removed) rollbackComplete = false
            }
            for (rel in moved.asReversed()) {
                val original = File(layout.dshHomeDir, rel)
                val aside = File(rollback, rel)
                val restored = runCatching {
                    original.parentFile?.mkdirs()
                    move(aside, original)
                    Files.exists(original.toPath(), LinkOption.NOFOLLOW_LINKS)
                }.getOrDefault(false)
                if (!restored) rollbackComplete = false
            }
        }
        if (result.isSuccess || rollbackComplete) {
            SafeFiles.deleteTree(plan.staging)
            cleanupEmptyStagingParent(plan.staging)
            result
        } else {
            // Не удаляем staging/rollback, чтобы сохранить оригиналы для ручного/повторного восстановления (DSH-008).
            val cause = result.exceptionOrNull()
            Result.failure(
                IOException(
                    "Restore rollback was incomplete; unrecovered originals preserved in ${rollback.absolutePath}",
                    cause,
                )
            )
        }
    }

    /** Проверить, что ни один файл из копии не перезаписывает каталог и не проходит через существующий файл (DSH-009). */
    private fun validateRestoreTargets(canonicalHome: File, files: List<String>) {
        val homePath = canonicalHome.toPath().normalize()
        for (rel in files) {
            val target = SafeZip.targetOf(canonicalHome, rel)
            ensureNoSymlinkParents(canonicalHome, target)
            val targetPath = target.toPath().normalize()
            if (Files.isDirectory(targetPath, LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("Refusing to replace directory with backup file: $rel")
            }
            var cur = targetPath.parent
            while (cur != null && cur != homePath && cur.startsWith(homePath)) {
                if (Files.exists(cur, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(cur, LinkOption.NOFOLLOW_LINKS)) {
                    throw IOException("Backup target parent conflicts with existing file: $rel")
                }
                cur = cur.parent
            }
        }
    }

    /** Отказаться от восстановления: убрать временную папку. */
    fun discardRestore(plan: RestorePlan) {
        SafeFiles.deleteTree(plan.staging)
        cleanupEmptyStagingParent(plan.staging)
    }

    private fun cleanupEmptyStagingParent(staging: File) {
        val parent = staging.parentFile ?: return
        if (parent.name == RESTORE_STAGING && parent.list()?.isEmpty() == true) {
            runCatching { parent.delete() }
        }
    }

    private fun ensureNoSymlinkParents(root: File, target: File) {
        val rootPath = root.toPath().normalize()
        var cur = target.parentFile?.toPath()?.normalize()
        while (cur != null && cur != rootPath && cur.startsWith(rootPath)) {
            if (Files.isSymbolicLink(cur)) {
                throw IllegalStateException("Refusing to restore through symlinked directory: $cur")
            }
            cur = cur.parent
        }
    }

    private fun move(from: File, to: File) {
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private companion object {
        /** Сколько последних байтов каждого журнала идёт в диагностику. */
        const val DIAGNOSTICS_LOG_BYTES = 2L * 1024 * 1024
        const val MAX_SIGNATURE_BYTES = 1024L
        /** Симметричные лимиты экспорта и импорта: любая созданная копия читается `SafeZip.extract` (DSH-007). */
        const val MAX_BACKUP_FILES = SafeZip.DEFAULT_MAX_ENTRIES - 2
        const val MAX_BACKUP_ENTRY_BYTES = SafeZip.DEFAULT_MAX_ENTRY_BYTES
        const val MAX_BACKUP_BYTES = SafeZip.DEFAULT_MAX_TOTAL_BYTES - 4096L
        val RESTORE_LIMITS = SafeZip.Limits(
            maxTotalBytes = SafeZip.DEFAULT_MAX_TOTAL_BYTES,
            maxEntryBytes = MAX_BACKUP_ENTRY_BYTES,
            maxEntries = SafeZip.DEFAULT_MAX_ENTRIES,
        )

        /** Первая запись каждой резервной копии DSH. */
        const val BACKUP_MARKER = "snapshot_meta.txt"

        /** Последняя запись: HMAC ключом телефона от [ContentDigest] файлов `dsh_home/`. */
        const val BACKUP_SIGNATURE = "snapshot_sig.txt"
        const val SIGNATURE_PREFIX = "hmac-sha256:"

        /** Временная папка восстановления — рядом с `DSH_HOME`, на том же диске (переносы — rename). */
        const val RESTORE_STAGING = ".dsh-restore"
        const val HOME_DIR = "home"
        const val ROLLBACK_DIR = "rollback"
        const val SIGNATURE_FILE = "signature"

        /** Имена файлов с ключами и токенами — их не архивируем и не восстанавливаем. */
        val SECRET_FILE = Regex(
            """(?i)(credential|secret|token|auth\.json$|\.env(?:\..+)?$|\.npmrc$|\.netrc$|\.pypirc$|^id_(?:ed25519|rsa|ecdsa|dsa)$|\.(?:key|pem|p12|jks|pfx|keystore|kdbx)$|^keystore\.properties$)""",
        )
    }
}
