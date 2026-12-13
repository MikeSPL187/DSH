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
        var killedAny = false
        procRoot.listFiles()?.forEach { dir ->
            val pid = dir.name.toIntOrNull() ?: return@forEach
            if (pid == android.os.Process.myPid()) return@forEach
            val cmdline = runCatching { File(dir, "cmdline").readText() }.getOrNull() ?: return@forEach
            if (isStaleHostProcessCmdline(cmdline)) {
                runCatching {
                    android.os.Process.sendSignal(pid, 9)
                    killedAny = true
                }
            }
        }
        // Пауза 50 мс нужна только если реально убивали висящий процесс (OPT-36).
        if (killedAny) Thread.sleep(50)
    }

    /** Разобрать домены параллельно с жёстким таймаутом и атомарно записать в `/etc/hosts` (OPT-36). */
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
                    val target = File(layout.rootfsDir, "etc/hosts")
                    target.parentFile?.mkdirs()
                    val payload = "127.0.0.1 localhost\n" + entries.joinToString("\n", postfix = "\n")
                    val tmp = File(target.parentFile, ".hosts.${java.util.UUID.randomUUID()}.tmp")
                    try {
                        tmp.writeText(payload)
                        try {
                            java.nio.file.Files.move(
                                tmp.toPath(),
                                target.toPath(),
                                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                            )
                        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                            java.nio.file.Files.move(
                                tmp.toPath(),
                                target.toPath(),
                                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                            )
                        }
                    } finally {
                        if (tmp.exists()) runCatching { tmp.delete() }
                    }
                }
            }
        } finally {
            pool.shutdownNow()
        }
    }

    /** Создать обязательные каталоги гостя и записать `/etc/resolv.conf` из активной сети Android. */
    fun prepareGuestDirsAndResolvConf(context: android.content.Context, workspacePath: String) {
        File(layout.rootfsDir, "root/.dsh/profiles/web").mkdirs()
        listOf(
            "root/.dsh/sessions/--workspace--",
            "root/.dsh/storages",
            "root/.dsh/storages/session-projection",
            "root/.dsh/genui/.designs",
            "root/.dsh/plugins",
            "root/.dsh/node-compile-cache",
            "root/.dsh/cpu-prof",
            "root/.dsh/tmp/spill",
            "root/.dsh/tmp/launch",
            "root/.dsh/tmp/shell",
            "root/.dsh/tmp/staging",
            "root/.dsh/tmp",
        ).forEach { File(layout.rootfsDir, it).mkdirs() }
        File(workspacePath).mkdirs()
        File(layout.rootfsDir, "workspace").apply {
            mkdirs()
            setReadable(true, false)
            setWritable(true, false)
            setExecutable(true, false)
        }
        val dnsServers = runCatching {
            val manager = context.getSystemService(android.net.ConnectivityManager::class.java)
            manager?.activeNetwork?.let { network ->
                manager.getLinkProperties(network)?.dnsServers?.mapNotNull { it.hostAddress }
            }.orEmpty()
        }.getOrDefault(emptyList())
        val resolvers = (dnsServers + listOf("8.8.8.8", "1.1.1.1"))
            .filter { it.isNotBlank() && !it.contains(':') }
            .distinct()
            .take(3)
        File(layout.rootfsDir, "etc/resolv.conf").apply {
            parentFile?.mkdirs()
            writeText(resolvers.joinToString("") { "nameserver $it\n" })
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
