package com.dsh.runtime.host

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Подготовка окружения запуска Host: очистка устаревших процессов proot/Node,
 * параллельное разрешение `/etc/hosts` с таймаутом и git-база рабочих папок.
 */
internal class RuntimeEnvironmentSetup(private val layout: RuntimeLayout) {

    /** Завершить зависшие процессы предыдущего запуска (`libproot.so` / `dsh/lib/bin.js`). */
    fun killStaleHostProcesses() {
        val procRoot = File("/proc")
        procRoot.listFiles()?.forEach { dir ->
            val pid = dir.name.toIntOrNull() ?: return@forEach
            if (pid == android.os.Process.myPid()) return@forEach
            val cmdline = runCatching { File(dir, "cmdline").readText() }.getOrNull() ?: return@forEach
            if (isStaleHostProcessCmdline(cmdline)) {
                runCatching { android.os.Process.sendSignal(pid, 9) }
            }
        }
        Thread.sleep(50)
    }

    /** Разобрать домены параллельно с жёстким таймаутом и записать в `/etc/hosts`. */
    fun writeHostsFile(hosts: List<String>) {
        val unique = hosts.distinct().take(160)
        if (unique.isEmpty()) return
        val pool = Executors.newFixedThreadPool(minOf(8, unique.size))
        try {
            val futures = unique.map { host ->
                host to pool.submit<String?> {
                    runCatching { java.net.InetAddress.getByName(host).hostAddress }.getOrNull()
                }
            }
            val deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(3L)
            val entries = mutableListOf<String>()
            for ((host, future) in futures) {
                val remainingNs = deadlineNs - System.nanoTime()
                if (remainingNs <= 0L) {
                    future.cancel(true)
                    continue
                }
                val ip = runCatching { future.get(remainingNs, TimeUnit.NANOSECONDS) }.getOrNull()
                if (!ip.isNullOrBlank()) {
                    entries += "$ip $host"
                }
            }
            if (entries.isNotEmpty()) {
                runCatching {
                    File(layout.rootfsDir, "etc/hosts").writeText(entries.joinToString("\n", postfix = "\n"))
                }
            }
        } finally {
            pool.shutdownNow()
        }
    }

    /** Создать репозиторий git в каждой папке проекта, созданной DSH (повтор безопасен). */
    suspend fun ensureWorkspaceGitBaseline(userWorkspacePath: String) = withContext(Dispatchers.IO) {
        com.dsh.core.model.runSuspendCatching {
            val root = File(userWorkspacePath)
            val created = CreatedProjects.names(layout)
            val directories = root.listFiles()
                ?.filter { it.isDirectory && it.name != ".git" && it.name in created }
                .orEmpty()
            if (directories.isEmpty()) return@runSuspendCatching
            directories.forEach { directory ->
                // Никогда не удаляем существующий `.git` (файл `gitdir:` у worktree/submodule или повреждённый репозиторий):
                // выполняем `git init` только при полном отсутствии `.git` (DSH-087).
                if (!shouldInitializeWorkspaceGit(directory)) return@forEach
                val hostPath = "/workspace/" + directory.name
                val exec = ProotCommandBuilder.buildExec(
                    layout,
                    listOf("/usr/bin/git", "-C", hostPath, "init", "-q"),
                    workspacePath = userWorkspacePath,
                )
                val builder = ProcessBuilder(exec.command)
                builder.environment().putAll(exec.environment)
                builder.redirectErrorStream(true)
                val process = builder.start()
                process.inputStream.close()
                process.waitFor()
            }
        }
    }
}

/** `git init` допустим только при полном отсутствии `.git` (включая файлы `gitdir:` и симлинки) (DSH-087). */
internal fun shouldInitializeWorkspaceGit(directory: File): Boolean =
    !java.nio.file.Files.exists(File(directory, ".git").toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)

/**
 * Строка для `sh -c`: каждый аргумент — в одинарных кавычках, кавычка внутри — `'\''`.
 */
internal fun shellCommand(argv: List<String>): String =
    argv.joinToString(" ") { arg -> "'" + arg.replace("'", "'\\''") + "'" }

/** Совпадение cmdline устаревшего фонового процесса Host (`libproot.so` из [RuntimeLayout] или `dsh/lib/bin.js`). */
internal fun isStaleHostProcessCmdline(cmdline: String): Boolean =
    cmdline.contains("libproot.so") || cmdline.contains("dsh/lib/bin.js")
