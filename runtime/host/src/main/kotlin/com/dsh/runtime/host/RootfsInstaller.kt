package com.dsh.runtime.host

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Ход установки: 0..1 и подпись шага для пользователя. */
data class InstallProgress(
    val step: String,
    val progress: Float
)

/**
 * Контракт `rootfs-manifest.json`: настоящие адреса образа и контрольные суммы пишет конвейер выпуска,
 * приложение только скачивает, проверяет, распаковывает и ставит метку установки.
 */
@Serializable
data class RootfsManifest(
    val runtimeVersion: String = "",
    val rootfsName: String = RootfsNaming.ARCHIVE_PREFIX,
    val releaseTag: String = "",
    val baseDistro: String = "",
    val libc: String = "",
    val pageSize: String = "",
    val bundledPackages: List<String> = emptyList(),
    val archiveFormat: String = "tar.gz",
    /** ABI → путь архива rootfs, встроенного в assets (необязательно, в основном для отладки без сети). */
    val assetArchives: Map<String, String> = emptyMap(),
    /** ABI → SHA-256 архива. */
    val assetSha256: Map<String, String> = emptyMap(),
    /** ABI → адрес первой загрузки (для выпуска; большого rootfs в приложении больше нет). */
    val downloadUrls: Map<String, String> = emptyMap(),
    /** ABI → SHA-256 скачанного архива. */
    val downloadSha256: Map<String, String> = emptyMap(),
    val downloadUrl: String = "",
    val sha256: String = "",
    val archiveSizeBytes: Long = 0L,
    /** ABI → точный размер сжатого архива в байтах. */
    val archiveSizeBytesByAbi: Map<String, Long> = emptyMap(),
    val prootLibrary: String = "libproot.so",
    /**
     * Применены ли патчи окружения Android уже при сборке rootfs.
     *
     * Если да, часть DSH образа не обязана совпадать с целью полнофайловых патчей этого APK: файлы
     * в образе уже «последний DSH + патчи», приложение просто пропускает замену при запуске.
     */
    val androidPatched: Boolean = false,
) {
    /** Точный размер архива для [abi], с откатом на общий [archiveSizeBytes]. */
    fun archiveSizeForAbi(abi: String?): Long =
        abi?.let { archiveSizeBytesByAbi[it] }?.takeIf { it > 0L } ?: archiveSizeBytes
}

/**
 * Транзакционный конвейер установки rootfs:
 * единый мьютекс процесса (`INSTALL_LOCK`) сериализует загрузку (с уникальным `.part`),
 * восстановление прерванной установки, распаковку и замену дерева `rootfsDir` (DSH-001/002/003).
 */
class RootfsInstaller(
    private val layout: RuntimeLayout,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(120, java.util.concurrent.TimeUnit.SECONDS)
        .writeTimeout(120, java.util.concurrent.TimeUnit.SECONDS)
        .build(),
) {
    internal data class Limits(
        val maxDownloadBytes: Long = DEFAULT_MAX_DOWNLOAD_BYTES,
        val maxTarEntries: Int = DEFAULT_MAX_TAR_ENTRIES,
        val maxTarEntryBytes: Long = DEFAULT_MAX_TAR_ENTRY_BYTES,
        val maxTarTotalBytes: Long = DEFAULT_MAX_TAR_TOTAL_BYTES,
    )

    internal var limits: Limits = Limits()
    private val json = Json { ignoreUnknownKeys = true }

    fun installedVersion(): String? = readMarker()?.runtimeVersion

    /**
     * Прочитать метку установки; сначала проверяется встроенная метка внутри `rootfsDir` (переключается атомарно
     * вместе с образом, DSH-001), затем legacy-файл `runtime/rootfs-installed.json`.
     */
    internal fun readMarker(): InstallMarker? {
        val embedded = embeddedMarkerFile()
        if (embedded.isFile) {
            runCatching { json.decodeFromString<InstallMarker>(embedded.readText()) }.getOrNull()?.let { return it }
        }
        val marker = markerFile()
        if (!marker.isFile) return null
        return runCatching { json.decodeFromString<InstallMarker>(marker.readText()) }.getOrNull()
    }

    /** Проверка состояния установленного rootfs под единым замком (DSH-003). */
    internal fun <T> withIdleLock(defaultWhileInstalling: T, block: () -> T): T {
        if (INSTALL_IN_PROGRESS.get()) return defaultWhileInstalling
        return INSTALL_LOCK.withLock {
            if (INSTALL_IN_PROGRESS.get()) defaultWhileInstalling else block()
        }
    }

    internal fun isInstallActive(): Boolean = INSTALL_IN_PROGRESS.get()

    suspend fun verifyAndInstall(
        archiveFile: File,
        expectedSha256: String? = null,
        onProgress: (InstallProgress) -> Unit,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runExclusiveInstall {
            installArchiveUnderLock(
                manifest = RootfsManifest(sha256 = expectedSha256.orEmpty()),
                archive = archiveFile,
                onProgress = onProgress,
            )
        }
    }

    /** Установить переданный архив (из assets или через SAF) по контракту манифеста. */
    suspend fun installFromArchive(
        manifest: RootfsManifest,
        archiveFile: File,
        expectedSha256: String?,
        onProgress: (InstallProgress) -> Unit,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runExclusiveInstall {
            installArchiveUnderLock(
                manifest = manifest.copy(sha256 = expectedSha256 ?: manifest.sha256),
                archive = archiveFile,
                onProgress = onProgress,
            )
        }
    }

    /** Установить по манифесту; `cache/rootfs-local.tar.gz` — в первую очередь для отладки без сети. */
    suspend fun install(
        manifest: RootfsManifest,
        abi: String? = null,
        onProgress: (InstallProgress) -> Unit,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runExclusiveInstall {
            layout.ensureDirectories()
            val archiveUrl = abi
                ?.let { manifest.downloadUrls[it] }
                ?.takeIf { it.isNotBlank() }
                ?: manifest.downloadUrl
            val expectedSha = abi
                ?.let { manifest.downloadSha256[it] }
                ?.takeIf { it.isNotBlank() }
                ?: manifest.sha256
            val effectiveManifest = manifest.copy(downloadUrl = archiveUrl, sha256 = expectedSha)
            val localOverride = File(layout.cacheDir, "rootfs-local.tar.gz")
            val archive = when {
                localOverride.isFile -> localOverride
                archiveUrl.isNotBlank() -> {
                    if (!archiveUrl.startsWith("https://", ignoreCase = true)) {
                        return@runExclusiveInstall Result.failure(
                            IllegalStateException(
                                HostStrings.get(R.string.rt_https_required, "The rootfs download URL must use HTTPS: %1\$s", archiveUrl)
                            )
                        )
                    }
                    if (!SHA256_HEX.matches(expectedSha.removePrefix("sha256:"))) {
                        return@runExclusiveInstall Result.failure(
                            IllegalStateException(
                                HostStrings.get(R.string.rt_sha_missing, "The rootfs manifest has no valid SHA-256; installation refused")
                            )
                        )
                    }
                    val target = RootfsNaming.archiveCacheFile(
                        layout.cacheDir,
                        manifest.runtimeVersion,
                        abi ?: android.os.Build.SUPPORTED_ABIS?.firstOrNull().orEmpty().ifBlank { "unknown" }
                    )
                    if (!(target.isFile && RootfsArchiveSupport.digestMatches(target, expectedSha))) {
                        onProgress(
                            InstallProgress(
                                HostStrings.get(R.string.rt_download, "Downloading rootfs (%1\$s)…", manifest.baseDistro.ifBlank { "Debian" }),
                                0.02f,
                            )
                        )
                        val downloaded = RootfsArchiveSupport.downloadArchive(
                            httpClient = httpClient,
                            manifest = effectiveManifest,
                            target = target,
                            maxDownloadBytes = limits.maxDownloadBytes,
                        ) { fraction ->
                            onProgress(
                                InstallProgress(
                                    HostStrings.get(R.string.rt_download_pct, "Downloading rootfs… %1\$d%%", (fraction * 100).toInt()),
                                    0.02f + fraction * 0.48f,
                                )
                            )
                        }
                        if (downloaded.isFailure) return@runExclusiveInstall downloaded
                    }
                    target
                }
                else -> return@runExclusiveInstall Result.failure(
                    IllegalStateException(
                        HostStrings.get(R.string.rt_no_url, "No rootfs download URL configured")
                    )
                )
            }

            if (!archive.isFile || archive.length() == 0L) {
                return@runExclusiveInstall Result.failure(
                    IllegalStateException(
                        HostStrings.get(R.string.rt_archive_missing, "The rootfs archive is missing or empty")
                    )
                )
            }
            installArchiveUnderLock(effectiveManifest, archive, onProgress)
        }
    }

    private fun runExclusiveInstall(block: () -> Result<Unit>): Result<Unit> {
        if (!INSTALL_IN_PROGRESS.compareAndSet(false, true)) {
            return Result.failure(
                IllegalStateException(HostStrings.get(R.string.rt_busy, "Another rootfs installation is in progress"))
            )
        }
        return try {
            INSTALL_LOCK.withLock {
                block()
            }
        } finally {
            INSTALL_IN_PROGRESS.set(false)
        }
    }

    /** Журнал незавершённой установки (есть файл — установка не закончена). */
    private fun journalFile(): File = File(layout.runtimeMetaDir, "rootfs-install.pending")

    /** Резервная копия прежнего маркера на время замены rootfs (DSH-001). */
    private fun previousMarkerFile(): File = File(layout.runtimeMetaDir, "rootfs-installed.previous.json")

    /** Старый rootfs, сохранённый на время замены. */
    private fun previousRootfsDir(): File = File(layout.baseDir, "${RootfsNaming.INSTALL_DIR}.previous")

    /**
     * Если прошлая установка оборвалась на замене (kill, отключение питания), безопасно вернуть старый rootfs
     * и его метку установки (DSH-001, DSH-002, DSH-003).
     *
     * @return true, если состояние чистое или восстановление прошло успешно; false, если откат не удался
     *         (резервная копия `previous` и журнал при этом сохраняются нетронутыми).
     */
    internal fun recoverInterruptedInstall(): Boolean {
        if (INSTALL_IN_PROGRESS.get()) return true
        return INSTALL_LOCK.withLock {
            if (INSTALL_IN_PROGRESS.get()) true else recoverInterruptedInstallLocked().isSuccess
        }
    }

    internal fun recoverInterruptedInstallLocked(): Result<Unit> {
        layout.cacheDir.listFiles { f -> f.isDirectory && f.name.startsWith(RootfsNaming.STAGING_PREFIX) }
            ?.forEach { SafeFiles.deleteTree(it) }
        val journal = journalFile()
        if (!journal.isFile) {
            previousMarkerFile().delete()
            val previous = previousRootfsDir()
            if (previous.exists()) {
                val committedRootfs = (File(layout.rootfsDir, "etc/os-release").isFile ||
                    File(layout.rootfsDir, "usr/bin/env").isFile) &&
                    (embeddedMarkerFile().isFile || markerFile().isFile)
                if (!committedRootfs) {
                    return Result.failure(
                        IllegalStateException(
                            com.dsh.core.model.Tr.t(
                                "Unrecovered previous rootfs backup is present without a committed rootfs",
                                "Обнаружена незавершённая резервная копия rootfs без подтверждённого образа",
                            )
                        )
                    )
                }
                if (!deleteTreeWithWritableFallback(previous)) {
                    return Result.failure(
                        IllegalStateException(
                            com.dsh.core.model.Tr.t(
                                "Failed to clean up previous rootfs backup after completed install",
                                "Не удалось удалить резервную копию прежнего rootfs после завершённой установки",
                            )
                        )
                    )
                }
            }
            return Result.success(Unit)
        }
        val pendingVersion = runCatching { journal.readText().trim() }.getOrDefault("")
        val previous = previousRootfsDir()
        if (previous.exists()) {
            val restored = restorePreviousRootfsSafely(previous)
            if (restored.isFailure) return restored
            restoreMarkerAfterRollback(pendingVersion)
            journal.delete()
            return Result.success(Unit)
        }
        if (layout.rootfsDir.exists() && !SafeFiles.deleteTree(layout.rootfsDir)) {
            return Result.failure(
                IllegalStateException(
                    com.dsh.core.model.Tr.t(
                        "Failed to remove partial rootfs after interrupted install",
                        "Не удалось удалить неполный rootfs после прерванной установки",
                    )
                )
            )
        }
        restoreMarkerAfterRollback(pendingVersion)
        journal.delete()
        return Result.success(Unit)
    }

    /**
     * Переместить битый `rootfsDir` в сторону, вернуть `previous` (renameTo с fallback на копирование),
     * и только после подтверждённого возврата удалить временный остаток (DSH-002).
     */
    private fun restorePreviousRootfsSafely(previous: File): Result<Unit> {
        val broken = File(layout.baseDir, "${RootfsNaming.INSTALL_DIR}.broken-${System.nanoTime()}")
        var movedBroken = false
        if (layout.rootfsDir.exists()) {
            if (layout.rootfsDir.renameTo(broken)) {
                movedBroken = true
            } else {
                // Не удаляем текущий rootfsDir до гарантированного возврата previous (DSH-002).
                return Result.failure(
                    IllegalStateException(
                        com.dsh.core.model.Tr.t(
                            "Cannot move interrupted rootfs aside before restoring backup",
                            "Не удалось переместить прерванный rootfs перед откатом резервной копии",
                        )
                    )
                )
            }
        }
        val restored = previous.renameTo(layout.rootfsDir) || runCatching {
            SafeFiles.copyTree(previous, layout.rootfsDir, overwrite = true)
            val prevHadRoot = File(previous, "etc/os-release").exists() || File(previous, "usr/bin/env").exists()
            val newHasRoot = File(layout.rootfsDir, "etc/os-release").exists() || File(layout.rootfsDir, "usr/bin/env").exists()
            if (prevHadRoot && !newHasRoot) {
                throw java.io.IOException("Restored rootfs copy is incomplete")
            }
            SafeFiles.deleteTree(previous)
            true
        }.getOrDefault(false)

        if (!restored) {
            // Резервную копию `previous` и журнал не трогаем — нельзя уничтожать единственную рабочую копию.
            if (!layout.rootfsDir.exists() && movedBroken && broken.exists()) {
                broken.renameTo(layout.rootfsDir)
            }
            return Result.failure(
                IllegalStateException(
                    com.dsh.core.model.Tr.t(
                        "Failed to restore previous rootfs; previous backup was preserved",
                        "Не удалось восстановить прежний rootfs; резервная копия сохранена",
                    )
                )
            )
        }
        if (movedBroken && broken.exists()) SafeFiles.deleteTree(broken)
        return Result.success(Unit)
    }

    /** Восстановить или очистить внешний маркер `rootfs-installed.json` при откате (DSH-001). */
    private fun restoreMarkerAfterRollback(pendingVersion: String) {
        val marker = markerFile()
        val prevMarker = previousMarkerFile()
        val embedded = embeddedMarkerFile()
        when {
            prevMarker.isFile -> {
                runCatching {
                    SafeFiles.writeAtomically(marker, prevMarker.readText())
                    prevMarker.delete()
                }
            }
            embedded.isFile -> {
                runCatching { SafeFiles.writeAtomically(marker, embedded.readText()) }
            }
            marker.isFile -> {
                val currentVer = runCatching {
                    json.decodeFromString<InstallMarker>(marker.readText()).runtimeVersion
                }.getOrNull()
                if (!layout.rootfsDir.exists() || (pendingVersion.isNotBlank() && currentVer == pendingVersion)) {
                    marker.delete()
                }
            }
        }
    }

    private fun installArchiveUnderLock(
        manifest: RootfsManifest,
        archive: File,
        onProgress: (InstallProgress) -> Unit,
    ): Result<Unit> {
        val recovery = recoverInterruptedInstallLocked()
        if (recovery.isFailure) return recovery
        return installArchiveLocked(manifest, archive, onProgress)
    }

    private fun installArchiveLocked(
        manifest: RootfsManifest,
        archive: File,
        onProgress: (InstallProgress) -> Unit,
    ): Result<Unit> {
        layout.ensureDirectories()
        val staging = RootfsNaming.stagingDir(layout.cacheDir, manifest.runtimeVersion)
        val previous = previousRootfsDir()
        val journal = journalFile()
        val prevMarker = previousMarkerFile()
        var swapped = false
        try {
            if (journal.isFile || previous.exists()) {
                return Result.failure(
                    IllegalStateException(
                        com.dsh.core.model.Tr.t(
                            "Unrecovered previous rootfs backup is present; refusing to overwrite it",
                            "Обнаружен незавершённый откат прежнего rootfs; перезапись отменена",
                        )
                    )
                )
            }
            if (archive.length() > limits.maxDownloadBytes) {
                return Result.failure(
                    IllegalStateException(
                        com.dsh.core.model.Tr.t(
                            "Rootfs archive exceeds maximum allowed size (${limits.maxDownloadBytes} bytes)",
                            "Архив rootfs превышает максимально допустимый размер (${limits.maxDownloadBytes} байт)",
                        )
                    )
                )
            }
            if (manifest.sha256.isNotBlank()) {
                onProgress(InstallProgress(HostStrings.get(R.string.rt_verify, "Verifying rootfs SHA-256…"), 0.52f))
                val actual = RootfsArchiveSupport.calculateSha256(archive)
                if (!actual.equals(manifest.sha256.removePrefix("sha256:"), ignoreCase = true)) {
                    return Result.failure(
                        IllegalStateException(
                            HostStrings.get(R.string.rt_sha_mismatch, "Rootfs SHA-256 mismatch: expected %1\$s, got %2\$s", manifest.sha256, actual)
                        )
                    )
                }
            }

            val required = RootfsArchiveSupport.estimatedUnpackedBytes(archive) + SPACE_MARGIN_BYTES
            val usable = layout.baseDir.usableSpace
            if (usable in 1 until required) {
                return Result.failure(
                    IllegalStateException(
                        HostStrings.get(
                            R.string.rt_no_space,
                            "Not enough storage: about %1\$d MB needed, %2\$d MB available. The current runtime was left unchanged.",
                            required / MIB,
                            usable / MIB,
                        )
                    )
                )
            }

            onProgress(InstallProgress(HostStrings.get(R.string.rt_extract, "Extracting rootfs…"), 0.55f))
            SafeFiles.deleteTree(staging)
            staging.mkdirs()
            RootfsArchiveSupport.extractTarGz(archive, staging, limits) { fraction ->
                onProgress(
                    InstallProgress(
                        HostStrings.get(R.string.rt_extract_pct, "Extracting rootfs… %1\$d%%", (fraction * 100).toInt()),
                        0.55f + fraction * 0.3f,
                    )
                )
            }

            val source = RootfsArchiveSupport.unwrapSingleRoot(staging)
            if (!File(source, "etc/os-release").isFile && !File(source, "usr/bin/env").isFile) {
                SafeFiles.deleteTree(staging)
                return Result.failure(
                    IllegalStateException(
                        HostStrings.get(R.string.rt_incomplete, "The rootfs is incomplete: etc/os-release / usr/bin/env missing")
                    )
                )
            }

            onProgress(InstallProgress(HostStrings.get(R.string.rt_replace, "Replacing the rootfs directory…"), 0.9f))
            // Сохраняем прежний маркер до записи журнала и переключения дерева (DSH-001).
            val currentMarker = markerFile()
            if (currentMarker.isFile) {
                SafeFiles.writeAtomically(prevMarker, currentMarker.readText())
            } else {
                prevMarker.delete()
            }
            journal.parentFile?.mkdirs()
            SafeFiles.writeAtomically(journal, manifest.runtimeVersion)
            if (layout.rootfsDir.exists() && !layout.rootfsDir.renameTo(previous)) {
                throw IllegalStateException(
                    com.dsh.core.model.Tr.t("Cannot back up the old rootfs", "Не удалось сохранить старый rootfs")
                )
            }
            swapped = true
            if (!source.renameTo(layout.rootfsDir)) {
                SafeFiles.copyTree(source, layout.rootfsDir)
            }
            SafeFiles.deleteTree(staging)
            layout.optDshDir.mkdirs()
            layout.dshHomeDir.mkdirs()

            RootfsArchiveSupport.migrateUserHomeAndModules(previous, layout)

            onProgress(InstallProgress(HostStrings.get(R.string.rt_selfcheck, "Checking the runtime toolchain…"), 0.95f))
            val toolchain = verifyToolchainIntegrity()
            if (toolchain.isFailure) {
                throw toolchain.exceptionOrNull() ?: IllegalStateException(
                    com.dsh.core.model.Tr.t("Toolchain self-check failed", "Самопроверка инструментов не прошла")
                )
            }

            val markerPayload = json.encodeToString(
                InstallMarker.serializer(),
                InstallMarker(
                    runtimeVersion = manifest.runtimeVersion,
                    baseDistro = manifest.baseDistro,
                    installedAt = System.currentTimeMillis(),
                    archiveBytes = archive.length(),
                    abi = android.os.Build.SUPPORTED_ABIS?.firstOrNull().orEmpty(),
                    rootfsName = manifest.rootfsName.ifBlank { RootfsNaming.ARCHIVE_PREFIX },
                    // Реальный тег релиза из манифеста вместо синтетического (DSH-090).
                    releaseTag = manifest.releaseTag.ifBlank { RootfsNaming.releaseTag(manifest.runtimeVersion) },
                    androidPatched = manifest.androidPatched,
                )
            )
            // Пишем встроенную метку внутрь нового дерева rootfsDir и синхронизируем внешний маркер (DSH-001).
            SafeFiles.writeAtomically(embeddedMarkerFile(), markerPayload)
            SafeFiles.writeAtomically(markerFile(), markerPayload)
            // Точка фиксации: метки записаны, журнал, резерв маркера и старый rootfs удаляются.
            journal.delete()
            prevMarker.delete()
            deleteTreeWithWritableFallback(previous)
            onProgress(InstallProgress(HostStrings.get(R.string.rt_done, "Runtime installed"), 1.0f))
            return Result.success(Unit)
        } catch (e: Throwable) {
            SafeFiles.deleteTree(staging)
            if (swapped) {
                val restored = if (previous.exists()) {
                    restorePreviousRootfsSafely(previous).isSuccess
                } else {
                    SafeFiles.deleteTree(layout.rootfsDir)
                }
                if (restored) {
                    restoreMarkerAfterRollback(manifest.runtimeVersion)
                    journal.delete()
                    prevMarker.delete()
                }
            } else {
                prevMarker.delete()
                if (!previous.exists()) journal.delete()
            }
            return Result.failure(if (e is Exception) e else IllegalStateException(e))
        }
    }

    internal fun isSafeSymlinkTarget(entryName: String, linkName: String): Boolean =
        RootfsArchiveSupport.isSafeSymlinkTarget(entryName, linkName)

    /** Удалить дерево каталогов, предварительно сняв read-only права с не-симлинковых директорий при первой неудаче (DSH-002). */
    private fun deleteTreeWithWritableFallback(target: File): Boolean {
        if (!target.exists() && !Files.isSymbolicLink(target.toPath())) return true
        if (SafeFiles.deleteTree(target)) return true
        runCatching { makeDirsWritableNoFollow(target) }
        return SafeFiles.deleteTree(target)
    }

    private fun makeDirsWritableNoFollow(root: File) {
        val stack = ArrayDeque<File>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            val path = current.toPath()
            if (Files.isSymbolicLink(path)) continue
            if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                current.setWritable(true, false)
                current.setExecutable(true, false)
                current.listFiles()?.forEach { stack.addLast(it) }
            }
        }
    }

    private fun verifyToolchainIntegrity(): Result<Unit> {
        val requiredDirs = listOf(
            layout.rootfsDir,
            layout.optDshDir,
            layout.dshHomeDir,
            layout.cacheDir,
            layout.safDir
        )
        for (dir in requiredDirs) {
            if (!dir.exists()) {
                return Result.failure(
                    IllegalStateException(
                        com.dsh.core.model.Tr.t("Missing core runtime directory: ${dir.name}", "Нет основной папки среды: ${dir.name}")
                    )
                )
            }
        }
        for (relBinary in REQUIRED_ROOTFS_BINARIES) {
            val binPath = File(layout.rootfsDir, relBinary).toPath()
            val present = Files.isRegularFile(binPath, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(binPath)
            if (!present) {
                return Result.failure(
                    IllegalStateException(
                        com.dsh.core.model.Tr.t(
                            "Missing required rootfs binary: $relBinary",
                            "В образе rootfs отсутствует обязательный бинарник: $relBinary",
                        )
                    )
                )
            }
        }
        return Result.success(Unit)
    }

    private fun markerFile(): File = RootfsNaming.markerFile(layout.baseDir)

    private fun embeddedMarkerFile(): File = RootfsNaming.embeddedMarkerFile(layout.rootfsDir)

    private companion object {
        /** Единый мьютекс процесса на загрузку, восстановление, проверку и замену rootfs (DSH-003). */
        val INSTALL_LOCK = ReentrantLock()
        val INSTALL_IN_PROGRESS = AtomicBoolean(false)
        val SHA256_HEX = Regex("^[0-9a-fA-F]{64}$")
        const val MIB = 1024L * 1024
        const val SPACE_MARGIN_BYTES = 256L * MIB
        const val DEFAULT_MAX_DOWNLOAD_BYTES = 1536L * MIB
        const val DEFAULT_MAX_TAR_ENTRIES = 250_000
        const val DEFAULT_MAX_TAR_ENTRY_BYTES = 512L * MIB
        const val DEFAULT_MAX_TAR_TOTAL_BYTES = 4096L * MIB
        val REQUIRED_ROOTFS_BINARIES = listOf("usr/bin/env", "usr/local/bin/node", "usr/bin/git")
    }

    @Serializable
    internal data class InstallMarker(
        val runtimeVersion: String,
        val baseDistro: String,
        val installedAt: Long,
        val archiveBytes: Long,
        val schemaVersion: Int = RootfsNaming.SCHEMA_VERSION,
        val abi: String = "",
        val rootfsName: String = RootfsNaming.ARCHIVE_PREFIX,
        val releaseTag: String = "",
        /** Вшиты ли в образ патчи Android; в старой метке поля нет — false. */
        val androidPatched: Boolean = false,
    )
}
