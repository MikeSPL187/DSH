package com.dsh.feature.settings.logic

import com.dsh.core.designsystem.kit.*
import android.content.Context
import android.os.StatFs
import com.dsh.feature.settings.ui.StorageUsage
import com.dsh.runtime.host.SafeFiles
import java.io.File

/**
 * Сколько места занимает DSH: Linux (rootfs), проекты (рабочая папка), кэш и прочее.
 * Журналы — файлы папки журналов приложения старше 7 дней, их и кэш можно очистить (G-10: только известные
 * папки, без перехода по ссылкам, без временной папки proot, которой пользуется работающий Host).
 */
object StorageScanner {
    private const val WEEK = 7 * 86_400_000L

    fun scan(context: Context, rootfs: File?, workspace: File?, logsDir: File, checkpointsDir: File? = null): StorageUsage {
        val appDataRoot = context.filesDir.parentFile ?: context.filesDir
        val device = runCatching { StatFs(context.filesDir.absolutePath).totalBytes }.getOrDefault(0L)
        return scanRoots(
            appDataRoot = appDataRoot,
            rootfs = rootfs,
            workspace = workspace,
            cacheDir = context.cacheDir,
            externalCacheDir = context.externalCacheDir,
            logsDir = logsDir,
            checkpointsDir = checkpointsDir,
            deviceTotalBytes = device,
        )
    }

    /**
     * Однопроходный подсчёт хранилища: дерево [appDataRoot] обходится ровно один раз, раскладывая каждый
     * файл сразу по корзинам (`linux`, `projects`, `cache`, `other`, `checkpoints`, `logs`).
     * Внешние папки за пределами [appDataRoot] обходятся по одному разу отдельно.
     */
    internal fun scanRoots(
        appDataRoot: File,
        rootfs: File?,
        workspace: File?,
        cacheDir: File?,
        externalCacheDir: File?,
        logsDir: File,
        checkpointsDir: File? = null,
        deviceTotalBytes: Long = 0L,
        nowMillis: Long = System.currentTimeMillis(),
    ): StorageUsage {
        val rootPath = normalizeDirPath(appDataRoot)
        val rootfsPath = rootfs?.let(::normalizeDirPath)
        val workspacePath = workspace?.let(::normalizeDirPath)
        val cachePath = cacheDir?.let(::normalizeDirPath)
        val extCachePath = externalCacheDir?.let(::normalizeDirPath)
        val logsPath = normalizeDirPath(logsDir)
        val checkpointsPath = checkpointsDir?.let(::normalizeDirPath)

        fun isInside(parentNorm: String, childNorm: String?): Boolean =
            childNorm != null && (childNorm == parentNorm || childNorm.startsWith("$parentNorm/"))

        var linux = 0L
        var projects = 0L
        var internalCache = 0L
        var externalCache = 0L
        var other = 0L
        var checkpoints = 0L
        var logs = 0L
        val logCut = nowMillis - WEEK

        val rootfsInside = isInside(rootPath, rootfsPath)
        val workspaceInside = isInside(rootPath, workspacePath)
        val cacheInside = isInside(rootPath, cachePath)
        val extCacheInside = isInside(rootPath, extCachePath)
        val checkpointsInside = isInside(rootPath, checkpointsPath)
        val logsInside = isInside(rootPath, logsPath)

        // Единственный обход всего дерева appDataRoot.
        if (appDataRoot.exists()) {
            val stack = ArrayDeque<File>().apply { add(appDataRoot) }
            while (stack.isNotEmpty()) {
                val cur = stack.removeLast()
                val isLink = runCatching { java.nio.file.Files.isSymbolicLink(cur.toPath()) }.getOrDefault(false)
                if (isLink) continue
                if (cur.isDirectory) {
                    cur.listFiles()?.let { stack.addAll(it) }
                    continue
                }
                val len = cur.length()
                val path = cur.absolutePath.trimEnd('/')
                val inRootfs = rootfsInside && isInside(rootfsPath!!, path)
                val inWorkspace = workspaceInside && isInside(workspacePath!!, path)
                val inCache = cacheInside && isInside(cachePath!!, path)
                val inExtCache = extCacheInside && isInside(extCachePath!!, path)
                val inCheckpoints = checkpointsInside && isInside(checkpointsPath!!, path)
                if (inRootfs) linux += len
                if (inWorkspace) projects += len
                if (inCache) internalCache += len
                if (inExtCache) externalCache += len
                if (inCheckpoints) checkpoints += len
                if (!inRootfs && !inWorkspace && !inCache) other += len
                if (logsInside && cur.parentFile?.absolutePath?.trimEnd('/') == logsPath && cur.lastModified() < logCut) {
                    logs += len
                }
            }
        }

        if (!rootfsInside && rootfs != null && rootfs.exists()) linux += size(rootfs)
        if (!workspaceInside && workspace != null && workspace.exists()) projects += size(workspace)
        if (!cacheInside && cacheDir != null && cacheDir.exists()) internalCache += size(cacheDir)
        if (!extCacheInside && externalCacheDir != null && externalCacheDir.exists()) externalCache += size(externalCacheDir)
        if (!checkpointsInside && checkpointsDir != null && checkpointsDir.exists()) checkpoints += size(checkpointsDir)
        if (!logsInside) logs = oldLogs(logsDir, nowMillis).sumOf { it.length() }

        return StorageUsage(
            linux = linux,
            projects = projects,
            cache = internalCache + externalCache,
            other = other.coerceAtLeast(0L),
            logs = logs,
            device = deviceTotalBytes,
            checkpoints = checkpoints,
        )
    }

    private fun normalizeDirPath(file: File): String = file.absolutePath.trimEnd('/')

    /** Очистить: `cache` — кэш приложения, `logs` — старые журналы. Возвращает освобождённые байты. */
    fun clean(context: Context, kind: String, logsDir: File, checkpointsDir: File? = null): Long = when (kind) {
        "cache" -> cleanCache(listOfNotNull(context.cacheDir, context.externalCacheDir))
        "checkpoints" -> checkpointsDir?.let { cleanCache(listOf(it)) } ?: 0L
        "logs" -> oldLogs(logsDir).sumOf { f -> val l = f.length(); if (f.delete()) l else 0L }
        else -> 0L
    }

    /**
     * Удалить содержимое папок кэша: [SafeFiles.deleteTree] не идёт по ссылкам (раньше `deleteRecursively`
     * через ссылку мог стереть чужое — D-01), временные папки работающего Host ([KEEP_IN_CACHE]) не трогаются.
     */
    internal fun cleanCache(dirs: List<File>): Long = dirs.sumOf { dir ->
        val before = size(dir)
        dir.listFiles()?.filter { it.name !in KEEP_IN_CACHE }?.forEach { SafeFiles.deleteTree(it) }
        before - size(dir)
    }

    /** Журналы и архивы диагностики приложения старше недели — только в его папке журналов, без вложенных папок. */
    internal fun oldLogs(logsDir: File, nowMillis: Long = System.currentTimeMillis()): List<File> {
        val cut = nowMillis - WEEK
        return logsDir.listFiles()?.filter {
            java.nio.file.Files.isRegularFile(it.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) && it.lastModified() < cut
        }.orEmpty()
    }

    /** Временные папки proot и моста: их держит работающий Host. */
    private val KEEP_IN_CACHE = setOf("proot-tmp")

    /** Размер папки без перехода по символьным ссылкам (rootfs полон ими). */
    fun size(f: File): Long {
        if (!f.exists()) return 0
        var total = 0L
        val stack = ArrayDeque<File>().apply { add(f) }
        while (stack.isNotEmpty()) {
            val cur = stack.removeLast()
            val isLink = runCatching { java.nio.file.Files.isSymbolicLink(cur.toPath()) }.getOrDefault(false)
            if (isLink) continue
            if (cur.isDirectory) cur.listFiles()?.let { stack.addAll(it) } else total += cur.length()
        }
        return total
    }
}
