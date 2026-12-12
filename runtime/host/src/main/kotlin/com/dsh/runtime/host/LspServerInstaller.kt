package com.dsh.runtime.host

import android.os.Build
import com.dsh.core.model.PublicNetGuard
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream

/**
 * Безопасный установщик встроенных языковых серверов (LSP) внутрь Linux `rootfs` через `proot -0`:
 * - строго по белому списку [INSTALLABLE_IDS] (`typescript`, `python`, `cpp`, `go`, `rust`);
 * - прямые argv-массивы через [ProotCommandBuilder.buildExec] (`fakeRoot = true`, НИКАКОГО `/bin/sh -c`);
 * - сериализация установок через [installMutex], чтобы два параллельных `apt-get` / `npm` не сломали `dpkg`/`node_modules`;
 * - для `rust-analyzer` при отсутствии пакета в `apt` — проверенная через [PublicNetGuard] загрузка `.gz` релиза.
 */
class LspServerInstaller(
    private val layout: RuntimeLayout,
    private val httpClient: OkHttpClient = OkHttpClient(),
) {
    private val installMutex = Mutex()
    private val _installingIds = MutableStateFlow<Set<String>>(emptySet())
    val installingIdsFlow: StateFlow<Set<String>> = _installingIds.asStateFlow()

    suspend fun install(serverId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val cleanId = serverId.trim()
        if (cleanId !in INSTALLABLE_IDS) {
            return@withContext Result.failure(IllegalArgumentException("LSP server '$cleanId' is not in the install allowlist"))
        }
        val preset = LspServers.PRESETS.firstOrNull { it.id == cleanId }
            ?: return@withContext Result.failure(IllegalArgumentException("Unknown LSP preset: $cleanId"))

        if (!isRootfsReady()) {
            return@withContext Result.failure(IllegalStateException("Linux rootfs is not installed yet"))
        }

        _installingIds.update { it + cleanId }
        try {
            runSuspendCatching {
                installMutex.withLock {
                    val lspServers = LspServers(layout)
                    if (!lspServers.isCommandInstalled(preset.command)) {
                        prepareGuestEnvironment()
                        when (cleanId) {
                            "typescript" -> runNpmGlobalInstall(listOf("typescript", "typescript-language-server"))
                            "python" -> runNpmGlobalInstall(listOf("pyright"))
                            "cpp" -> runAptInstall("clangd")
                            "go" -> runAptInstall("gopls")
                            "rust" -> installRustAnalyzer(lspServers)
                            else -> error("Unsupported LSP installer id: $cleanId")
                        }
                    }
                    check(lspServers.isCommandInstalled(preset.command)) {
                        "Installation completed, but '${preset.command}' was not found in rootfs"
                    }
                    if (lspServers.hasLspPackages()) {
                        lspServers.applyToProfile()
                    }
                }
            }
        } finally {
            _installingIds.update { it - cleanId }
        }
    }

    fun isRootfsReady(): Boolean =
        layout.prootBinary.isFile &&
            (File(layout.rootfsDir, "etc/os-release").isFile || File(layout.rootfsDir, "usr/bin/env").isFile)

    private fun prepareGuestEnvironment() {
        runCatching { layout.ensureDirectories() }
        runCatching { layout.ensureIdentityOverlays() }
        File(layout.rootfsDir, "root/.dsh/tmp").mkdirs()
        val resolv = File(layout.rootfsDir, "etc/resolv.conf")
        if (!resolv.isFile || resolv.length() == 0L) {
            resolv.parentFile?.mkdirs()
            runCatching { resolv.writeText("nameserver 8.8.8.8\nnameserver 1.1.1.1\n") }
        }
    }

    private suspend fun runNpmGlobalInstall(packages: List<String>) {
        val argv = buildNpmInstallArgv(layout, packages)
        val res = runProotCommand(
            argv = argv,
            customEnv = mapOf("NPM_CONFIG_UPDATE_NOTIFIER" to "false"),
        )
        if (res.exitCode != 0) {
            error("npm install failed (exit ${res.exitCode}): ${res.tailMessage()}")
        }
    }

    private suspend fun runAptInstall(debPackage: String) {
        val aptEnv = mapOf("DEBIAN_FRONTEND" to "noninteractive")
        val updateRes = runProotCommand(
            argv = buildAptUpdateArgv(),
            customEnv = aptEnv,
        )
        if (updateRes.exitCode != 0) {
            error("apt-get update failed (exit ${updateRes.exitCode}): ${updateRes.tailMessage()}")
        }
        val installRes = runProotCommand(
            argv = buildAptInstallArgv(debPackage),
            customEnv = aptEnv,
        )
        if (installRes.exitCode != 0) {
            error("apt-get install $debPackage failed (exit ${installRes.exitCode}): ${installRes.tailMessage()}")
        }
    }

    private suspend fun installRustAnalyzer(lspServers: LspServers) {
        val aptTried = runSuspendCatching { runAptInstall("rust-analyzer") }
        if (aptTried.isSuccess && lspServers.isCommandInstalled("rust-analyzer")) {
            return
        }
        downloadRustAnalyzerRelease()
    }

    private fun downloadRustAnalyzerRelease() {
        val archAsset = resolveRustAnalyzerAssetName()
            ?: error("Unsupported device ABI for rust-analyzer release download")
        val initialUrl = "https://github.com/rust-lang/rust-analyzer/releases/latest/download/$archAsset"
        val client = httpClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .dns(PublicOnlyDns(httpClient.dns))
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .build()

        var currentUrl = PublicNetGuard.validateRemoteHttpUrl(initialUrl, allowLoopback = false)
            ?: error("Blocked rust-analyzer release URL")

        val destDir = File(layout.rootfsDir, "usr/local/bin").apply { mkdirs() }
        val tmpFile = File(destDir, ".rust-analyzer.tmp-${System.nanoTime()}")
        val finalFile = File(destDir, "rust-analyzer")

        try {
            var hops = 0
            while (true) {
                val req = Request.Builder()
                    .url(currentUrl)
                    .header("Accept", "application/octet-stream")
                    .get()
                    .build()
                val redirectNext: String? = client.newCall(req).execute().use { resp ->
                    if (resp.code in 300..399) {
                        if (++hops > MAX_REDIRECT_HOPS) error("Too many redirects downloading rust-analyzer")
                        val location = resp.header("Location")?.trim()?.takeIf { it.isNotEmpty() }
                            ?: error("Redirect missing Location header")
                        val resolved = currentUrl.toHttpUrlOrNull()?.resolve(location)?.toString() ?: location
                        PublicNetGuard.validateRemoteHttpUrl(resolved, allowLoopback = false)
                            ?: error("Blocked redirect target for rust-analyzer download")
                    } else {
                        if (!resp.isSuccessful) {
                            error("rust-analyzer download failed: HTTP ${resp.code}")
                        }
                        val body = resp.body ?: error("Empty rust-analyzer release body")
                        GZIPInputStream(body.byteStream(), 32 * 1024).use { gz ->
                            FileOutputStream(tmpFile).use { out ->
                                val buf = ByteArray(32 * 1024)
                                var total = 0L
                                while (true) {
                                    val n = gz.read(buf)
                                    if (n < 0) break
                                    total += n
                                    if (total > MAX_BINARY_BYTES) {
                                        error("rust-analyzer binary exceeds safety size cap")
                                    }
                                    out.write(buf, 0, n)
                                }
                                out.fd.sync()
                            }
                        }
                        null
                    }
                }
                if (redirectNext == null) break
                currentUrl = redirectNext
            }
            tmpFile.setReadable(true, false)
            tmpFile.setExecutable(true, false)
            if (!tmpFile.renameTo(finalFile)) {
                error("Could not move rust-analyzer into /usr/local/bin")
            }
            finalFile.setReadable(true, false)
            finalFile.setExecutable(true, false)
        } finally {
            if (tmpFile.exists()) tmpFile.delete()
        }
    }

    private data class ExecOutcome(
        val exitCode: Int,
        val output: String,
    ) {
        fun tailMessage(): String {
            val clean = SecretScrubber.scrub(output.trim())
            if (clean.isEmpty()) return "no output"
            return clean.lines().takeLast(6).joinToString(" | ").take(360)
        }
    }

    private suspend fun runProotCommand(
        argv: List<String>,
        customEnv: Map<String, String> = emptyMap(),
    ): ExecOutcome = coroutineScope {
        val exec = ProotCommandBuilder.buildExec(
            layout = layout,
            argv = argv,
            customEnv = customEnv,
            fakeRoot = true,
        )
        val pb = ProcessBuilder(exec.command)
        pb.directory(layout.baseDir)
        pb.environment().putAll(exec.environment)
        pb.redirectErrorStream(true)
        val proc = pb.start()
        val timedOut = AtomicBoolean(false)
        val watchdog = launch {
            delay(INSTALL_TIMEOUT_SECONDS * 1_000L)
            timedOut.set(true)
            proc.destroyForcibly()
        }
        try {
            val out = ByteArrayOutputStream()
            proc.inputStream.use { stream ->
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = stream.read(buf)
                    if (n < 0) break
                    val keep = minOf(n, MAX_INSTALL_LOG_BYTES - total)
                    if (keep > 0) {
                        out.write(buf, 0, keep)
                        total += keep
                    }
                }
            }
            val finished = proc.waitFor(if (timedOut.get()) 2L else INSTALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            if (!finished || timedOut.get()) {
                proc.destroyForcibly()
                error("LSP installer timed out after ${INSTALL_TIMEOUT_SECONDS}s")
            }
            ExecOutcome(
                exitCode = proc.exitValue(),
                output = out.toString(Charsets.UTF_8.name()),
            )
        } catch (ce: CancellationException) {
            proc.destroyForcibly()
            throw ce
        } finally {
            watchdog.cancel()
            if (proc.isAlive) proc.destroyForcibly()
        }
    }

    private class PublicOnlyDns(private val delegate: Dns) : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val clean = hostname.trim()
            if (clean.isEmpty() || PublicNetGuard.isBlockedLiteralHost(clean)) {
                throw UnknownHostException("Blocked non-public host: $hostname")
            }
            val list = delegate.lookup(hostname)
            if (list.isEmpty() || list.any { PublicNetGuard.isPrivateOrRestrictedAddress(it) }) {
                throw UnknownHostException("Blocked private/restricted IP for $hostname")
            }
            return list
        }
    }

    companion object {
        val INSTALLABLE_IDS: Set<String> = linkedSetOf("typescript", "python", "cpp", "go", "rust")
        private const val INSTALL_TIMEOUT_SECONDS = 300L
        private const val MAX_INSTALL_LOG_BYTES = 256 * 1024
        private const val MAX_REDIRECT_HOPS = 5
        private const val MAX_BINARY_BYTES = 180L * 1024L * 1024L

        fun isInstallable(serverId: String): Boolean = serverId.trim() in INSTALLABLE_IDS

        internal fun buildNpmInstallArgv(layout: RuntimeLayout, packages: List<String>): List<String> {
            require(packages.isNotEmpty() && packages.all { it.matches(SAFE_PKG_REGEX) }) { "Invalid npm package name" }
            val nodeFile = File(layout.rootfsDir, "usr/local/bin/node")
            val npmCli = File(layout.rootfsDir, "usr/local/lib/node_modules/npm/bin/npm-cli.js")
            val base = if (nodeFile.isFile && npmCli.isFile) {
                listOf("/usr/local/bin/node", "/usr/local/lib/node_modules/npm/bin/npm-cli.js")
            } else if (File(layout.rootfsDir, "usr/local/bin/npm").exists()) {
                listOf("/usr/local/bin/npm")
            } else {
                listOf("/usr/bin/npm")
            }
            return base + listOf("install", "-g", "--no-fund", "--no-audit", "--") + packages
        }

        internal fun buildAptUpdateArgv(): List<String> =
            listOf("/usr/bin/apt-get", "update", "-q")

        internal fun buildAptInstallArgv(debPackage: String): List<String> {
            require(debPackage.matches(SAFE_PKG_REGEX)) { "Invalid apt package name" }
            return listOf("/usr/bin/apt-get", "install", "-y", "--no-install-recommends", "--", debPackage)
        }

        private fun resolveRustAnalyzerAssetName(): String? {
            val abis = runCatching { Build.SUPPORTED_ABIS?.toList().orEmpty() }.getOrDefault(emptyList())
            val primary = abis.firstOrNull().orEmpty()
            return when {
                primary == "arm64-v8a" || "arm64-v8a" in abis -> "rust-analyzer-aarch64-unknown-linux-gnu.gz"
                primary == "x86_64" || "x86_64" in abis -> "rust-analyzer-x86_64-unknown-linux-gnu.gz"
                System.getProperty("os.arch").orEmpty().contains("aarch64", ignoreCase = true) ->
                    "rust-analyzer-aarch64-unknown-linux-gnu.gz"
                System.getProperty("os.arch").orEmpty().contains("64") ->
                    "rust-analyzer-x86_64-unknown-linux-gnu.gz"
                else -> null
            }
        }

        private val SAFE_PKG_REGEX = Regex("^[a-z0-9][a-z0-9._+-]{0,63}$")
    }
}
