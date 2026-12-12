package com.dsh.runtime.host

import android.content.Context
import android.content.Intent
import com.dsh.core.model.runSuspendCatching
import com.dsh.runtime.bridge.BridgeServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * Менеджер локального рабочего окружения (вместе с мостом возможностей устройства BridgeServer).
 */
class DefaultHostRuntimeManager(
    private val context: Context,
    private val layout: RuntimeLayout,
    private val runner: HostProcessRunner = HostProcessRunner(),
) : HostRuntimeManager {

    private var bridgeServer: BridgeServer? = null

    /**
     * Прокси сети агента (G-50, гигиена): запускается при старте Host и останавливается при stop()/сбое старта.
     * Что пропускать, решает [AgentNetworkPolicy].
     */
    @Volatile
    private var activeNetworkProxy: AgentNetworkProxy? = null
    private val proxyLock = Any()

    private fun ensureNetworkProxy(): AgentNetworkProxy = synchronized(proxyLock) {
        activeNetworkProxy ?: run {
            AgentNetworkPolicy.init(context)
            AgentNetworkProxy(
                decide = { host -> AgentNetworkPolicy.isAllowed(host) },
                onBlocked = { host -> AgentNetworkPolicy.noteBlocked(host) },
            ).also {
                it.start()
                activeNetworkProxy = it
            }
        }
    }

    private fun stopNetworkProxy() = synchronized(proxyLock) {
        runCatching { activeNetworkProxy?.stop() }
        activeNetworkProxy = null
    }

    private fun stopHostService() {
        val serviceIntent = Intent(context, HostService::class.java).apply {
            action = HostService.ACTION_STOP
        }
        // В фоне (например, после смахивания из недавних) startService может выбросить IllegalStateException;
        // процесс Host уже завершён, и остановка службы не должна ронять вызывающего.
        runCatching { context.startService(serviceIntent) }
    }

    private suspend fun cleanupStartFailure(bridge: BridgeServer?) {
        runCatching { bridge?.stop() }
        if (bridgeServer === bridge) bridgeServer = null
        stopNetworkProxy()
        HostRuntimeHolder.onAfterHostStop?.let { runSuspendCatching { it() } }
        stopHostService()
    }
    private val lifecycle = HostLifecycleLock()
    private val patchCoordinator = RuntimePatchCoordinator(context, layout)
    private val envSetup = RuntimeEnvironmentSetup(layout)

    /** Источник манифеста: свежая загрузка, при ошибке — кэш, в крайнем случае — из APK. */
    private val manifestSourceCache by lazy { RootfsManifestSource(context, layout) }

    private fun manifestSource(): RootfsManifestSource = manifestSourceCache

    override suspend fun getStatus(): RuntimeStatus {
        return runner.statusFlow.value
    }

    override suspend fun isRootfsInstalled(): Boolean = withContext(Dispatchers.IO) {
        // Только локальные файлы и метка установки: вопрос «установлено ли» не зависит от сети.
        runCatching {
            val installer = RootfsInstaller(layout)
            // Единая сериализация с активной установкой и восстановлением прерванного свапа (DSH-003).
            installer.withIdleLock(defaultWhileInstalling = false) {
                if (installer.recoverInterruptedInstallLocked().isFailure) return@withIdleLock false
                val installed = installer.installedVersion() ?: return@withIdleLock false
                val marker = installer.readMarker()
                val currentAbi = android.os.Build.SUPPORTED_ABIS.firstOrNull().orEmpty()
                if (!marker?.abi.isNullOrBlank() && currentAbi.isNotBlank() && marker.abi != currentAbi) {
                    return@withIdleLock false
                }
                File(layout.rootfsDir, "etc/os-release").isFile ||
                    File(layout.rootfsDir, "usr/bin/env").isFile
            }
        }.getOrDefault(false)
    }

    override suspend fun installedRootfsVersion(): String? = withContext(Dispatchers.IO) {
        RootfsInstaller(layout).installedVersion()
    }

    override suspend fun availableRootfsVersion(): String? = withContext(Dispatchers.IO) {
        // Доступный образ — тот, что закреплён в этом APK (G-41).
        runSuspendCatching { manifestSource().resolve()?.runtimeVersion }.getOrNull()
    }

    override suspend fun isRootfsUpdateAvailable(): Boolean = withContext(Dispatchers.IO) {
        val installed = installedRootfsVersion()
        val available = availableRootfsVersion()
        installed != null && available != null && installed != available
    }

    override suspend fun rootfsUpdateKind(): RootfsUpdateKind = withContext(Dispatchers.IO) {
        val available = runSuspendCatching { manifestSource().resolve() }.getOrNull()
        decideRootfsUpdateKind(
            installed = installedRootfsVersion(),
            available = available?.runtimeVersion,
            installedPatched = installedAndroidPatched(),
            availablePatched = available?.androidPatched == true,
        )
    }

    /** Вшиты ли в установленный образ патчи Android на этапе сборки. */
    private fun installedAndroidPatched(): Boolean =
        runCatching { RootfsInstaller(layout).readMarker()?.androidPatched == true }.getOrDefault(false)

    override suspend fun installedBridgeVersion(): String? = withContext(Dispatchers.IO) {
        runningBridgeVersion() ?: BridgePluginInstaller(context, layout).installedVersion()
    }

    /**
     * Версия плагина, которая **сейчас работает** в Host.
     *
     * `package.json` на диске может расходиться с работающим кодом (поставили, но не перезапустили),
     * а для обновления важно «какая версия работает». Host не запущен, мост недоступен или плагин не загружен — null,
     * тогда вызывающий берёт версию с диска.
     */
    private suspend fun runningBridgeVersion(): String? = runSuspendCatching {
        HostRuntimeHolder.runningBridgeVersionProvider?.invoke()
    }.getOrNull()?.takeIf { it.isNotBlank() }

    override suspend fun assessUpdates(): UpdateAssessment = withContext(Dispatchers.IO) {
        // Каждый шаг терпит ошибки отдельно: ни один сбой не должен превращать все версии на странице в «неизвестно».
        // Цель плагина — версия, закреплённая в APK, без запросов к чужому репозиторию (G-42).
        val manifest = runCatching { BridgePluginManifest.load(context) }.getOrNull()
        val latest = manifest?.version?.takeIf { it.isNotBlank() }
        val installedRootfs = runSuspendCatching { installedRootfsVersion() }.getOrNull()
        val availableManifest = runSuspendCatching { manifestSource().resolve() }.getOrNull()
        val installedPlugin = runSuspendCatching {
            runningBridgeVersion() ?: BridgePluginInstaller(context, layout).installedVersion()
        }.getOrNull()
        assessUpdate(
            installed = installedRootfs,
            available = availableManifest?.runtimeVersion,
            latestPlugin = latest,
            installedPlugin = installedPlugin,
            installedPatched = installedAndroidPatched(),
            availablePatched = availableManifest?.androidPatched == true,
        )
    }

    override suspend fun updateBridgePlugin(
        version: String,
        onProgress: (Float, String) -> Unit,
    ): Result<String> = withContext(Dispatchers.IO) {
        lastStartResult = null
        val manifest = BridgePluginManifest.load(context)
            ?: return@withContext Result.failure(
                IllegalStateException(com.dsh.core.model.Tr.t("The APK has no bundled plugin manifest (assets/${BridgePluginManifest.ASSET})", "В APK нет встроенного манифеста плагинов (assets/${BridgePluginManifest.ASSET})"))
            )
        if (manifest.repository.isBlank()) {
            return@withContext Result.failure(IllegalStateException(com.dsh.core.model.Tr.t("Plugin manifest has no install source", "В манифесте плагинов не указан источник")))
        }
        // Ставится только версия, закреплённая в APK, и только с её SHA-256 (G-42).
        if (version != manifest.version) {
            return@withContext Result.failure(IllegalStateException(com.dsh.core.model.Tr.t("Only plugin ${manifest.version} pinned in this APK can be installed", "Можно установить только плагин ${manifest.version}, закреплённый в этом APK")))
        }
        BridgePluginInstaller(context, layout).installFromRelease(
            repository = manifest.repository,
            version = version,
            contentSha256 = manifest.contentSha256,
            onProgress = onProgress,
        )
    }

    override suspend fun installRootfs(onProgress: (Float, String) -> Unit): Result<Unit> = withContext(Dispatchers.IO) {
        // Новый rootfs — новая попытка: прошлая ошибка запуска не должна блокировать прогрев.
        lastStartResult = null
        val installer = RootfsInstaller(layout)
        if (installer.isInstallActive()) {
            return@withContext Result.failure(
                IllegalStateException(HostStrings.get(R.string.rt_busy, "Another rootfs installation is in progress"))
            )
        }
        layout.cacheDir.mkdirs()
        // Манифест — только встроенный в APK: адреса и SHA-256 образа закреплены нашей сборкой (G-41).
        val manifest = try {
            manifestSource().resolve()
        } catch (e: Exception) {
            return@withContext Result.failure(
                IllegalStateException(HostStrings.get(R.string.rt_manifest_failed, "Could not read the rootfs manifest: %1\$s", e.message))
            )
        } ?: return@withContext Result.failure(
            IllegalStateException(HostStrings.get(R.string.rt_manifest_missing, "The APK has no valid rootfs manifest with pinned SHA-256"))
        )
        onProgress(0f, HostStrings.get(R.string.rt_prepare, "Preparing to install %1\$s…", manifest.baseDistro.ifBlank { "rootfs" }))

        // Сначала rootfs из APK; иначе архив для первого запуска по ABI.
        val abi = android.os.Build.SUPPORTED_ABIS.firstOrNull {
            manifest.assetArchives.containsKey(it) || manifest.downloadUrls.containsKey(it)
        }
        val assetPath = abi?.let { manifest.assetArchives[it] }
        val result = if (abi != null && !assetPath.isNullOrBlank()) {
            val cacheArchive = File(layout.cacheDir, "rootfs-$abi.tar.gz")
            val expectedSha = manifest.assetSha256[abi]
            if (!cacheArchive.isFile || cacheArchive.length() == 0L) {
                onProgress(0.02f, HostStrings.get(R.string.rt_bundled_extract, "Extracting the bundled rootfs (%1\$s)…", abi))
                val part = File(layout.cacheDir, "rootfs-$abi.${java.util.UUID.randomUUID()}.part")
                try {
                    context.assets.open(assetPath).use { input ->
                        part.outputStream().use { output ->
                            input.copyTo(output, bufferSize = 1 shl 20)
                        }
                    }
                    if (!part.renameTo(cacheArchive)) {
                        java.nio.file.Files.move(part.toPath(), cacheArchive.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                    }
                } catch (e: Exception) {
                    part.delete()
                    return@withContext Result.failure(
                        IllegalStateException(HostStrings.get(R.string.rt_bundled_failed, "Could not extract the bundled rootfs: %1\$s", e.message))
                    )
                }
            }
            installer.installFromArchive(manifest, cacheArchive, expectedSha) { progress ->
                onProgress(progress.progress, progress.step)
            }
        } else {
            installer.install(manifest, abi = abi) { progress ->
                onProgress(progress.progress, progress.step)
            }
        }
        if (result.isSuccess) {
            // Новый образ заменил файлы движка в usr/local, а метки патчей и shim лежат в
            // /root/.dsh (данные пользователя, переживают смену образа). Если не сбросить старые метки,
            // applyBundledRuntimePatches решит, что патчи уже стоят, и выйдет —
            // новый образ запустится с непропатченным движком (под proot снова ENOSYS).
            File(layout.rootfsDir, "root/.dsh/.runtime-patch-revision").delete()
            File(layout.rootfsDir, "root/.dsh/.addon-shim-revision").delete()
            applyBundledRuntimePatches()
            RuntimeAddonShim.ensure(layout)
            runner.markInstalled()
            if (!layout.prootBinary.isFile) {
                onProgress(1f, com.dsh.core.model.Tr.t("rootfs installed; ${manifest.prootLibrary} is missing (must be packaged per ABI in jniLibs)", "rootfs установлен; нет ${manifest.prootLibrary} (нужно упаковать в jniLibs под ABI)"))
            }
        }
        result
    }

    /**
     * Убрать процессы proot/node, оставшиеся от прошлого сбоя: несколько proot над одним rootfs вызывают
     * в glibc «double free or corruption».
     */
    private fun killStaleHostProcesses() = envSetup.killStaleHostProcesses()

    private fun applyBundledRuntimePatches() = patchCoordinator.applyBundledRuntimePatches()

    private fun applyInstalledPluginRows() = patchCoordinator.applyInstalledPluginRows()

    internal fun rowMounted(patchText: String, packageName: String): Boolean =
        patchCoordinator.rowMounted(patchText, packageName)

    private fun sanitizeWebAppPatchRows() = patchCoordinator.sanitizeWebAppPatchRows()

    private fun applyBridgeBundleRow() = patchCoordinator.applyBridgeBundleRow()

    private companion object {
        /** Тег Logcat. */
        const val TAG = "DshHostRuntime"

        /** Сколько автоматический прогрев не повторяет неудачный запуск Host. */
        const val AUTO_START_COOLDOWN_MS = 5 * 60_000L

        /** Сколько ждать URL `dsh web:` при запуске; дольше — ошибка запуска, а не вечный STARTING. */
        const val ENDPOINT_TIMEOUT_MS = 90_000L

        /** Интервал опроса состояния, пока ждём порт: при сбое процесса — сразу выход, а не ожидание до таймаута. */
        const val ENDPOINT_POLL_INTERVAL_MS = 200L

        /** Сколько последних строк вывода приложить к тексту ошибки таймаута (как в настройках). */
        const val LOG_TAIL_ON_ERROR = 8
    }

    /** Некритичные задачи запуска (дописать hosts и т. п.) — продолжаются после возврата start. */
    private val backgroundScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
    )

    private fun writeHostsFile(hosts: List<String>) = envSetup.writeHostsFile(hosts)

    override val bridgePort: Int get() = bridgeServer?.localPort ?: 0
    override val proxyPort: Int get() = activeNetworkProxy?.port ?: 0

    /** Номер последней завершённой попытки запуска, смонтированный workspace и результат (см. [start]). */
    private val startAttempts = java.util.concurrent.atomic.AtomicLong(0)
    @Volatile
    private var lastStartResult: Result<RuntimeStatus>? = null
    @Volatile
    private var lastStartFailedAt = 0L
    @Volatile
    private var activeWorkspacePath: String? = null

    private fun normalizeWorkspacePath(path: String): String =
        runCatching { File(path).canonicalPath }.getOrElse { File(path).absolutePath }

    override suspend fun warmUp(workspacePath: String): Result<RuntimeStatus> {
        val failure = lastStartResult?.takeIf { it.isFailure }
        if (failure != null && !runner.isRunning() &&
            System.currentTimeMillis() - lastStartFailedAt < AUTO_START_COOLDOWN_MS
        ) {
            return failure
        }
        return start(workspacePath)
    }

    /**
     * При открытии приложения Host запрашивают сразу несколько мест (Application,
     * экран запуска, проверка rootfs). Если Host уже работает с другой папкой хранилища,
     * останавливаем прежний proot и монтируем новый путь (DSH-147).
     */
    override suspend fun start(workspacePath: String): Result<RuntimeStatus> {
        val targetWorkspace = normalizeWorkspacePath(workspacePath)
        val observedAttempt = startAttempts.get()
        return lifecycle.starting {
            if (runner.isRunning()) {
                if (activeWorkspacePath == targetWorkspace) {
                    return@starting Result.success(runner.statusFlow.value)
                }
                stopLocked(HostStopReason.USER)
            }
            val finishedMeanwhile = lastStartResult
            if (startAttempts.get() != observedAttempt && finishedMeanwhile != null && activeWorkspacePath == targetWorkspace) {
                return@starting finishedMeanwhile
            }
            startLocked(workspacePath, targetWorkspace).also {
                lastStartResult = it
                // Запуск, отменённый остановкой, — не сбой: автопрогрев после него не должен ждать 5 минут.
                if (it.isFailure && !lifecycle.stopRequested) lastStartFailedAt = System.currentTimeMillis()
                startAttempts.incrementAndGet()
            }
        }
    }

    private suspend fun startLocked(workspacePath: String, normalizedWorkspacePath: String): Result<RuntimeStatus> {
        // Отказ до запуска процесса тоже виден экрану: иначе он ждёт таймаут в STOPPED.
        fun fail(e: Throwable): Result<RuntimeStatus> {
            runner.markError(e.message ?: HostStrings.get(R.string.rt_host_exited, "The Host process exited during startup"))
            return Result.failure(e)
        }
        // NonCancellable: если область вызывающего отменят (смена страницы, перекомпоновка, «Назад»), runner
        // не должен застрять в STARTING. Запуск либо доходит до конца, либо — до явной ERROR; страхуют сторож и таймаут.
        val result = withContext(Dispatchers.IO + NonCancellable) {
        // Прогрев из Application идёт сюда напрямую: откатываем прерванную замену rootfs под единым замком (DSH-003).
        val installer = RootfsInstaller(layout)
        if (installer.isInstallActive()) {
            return@withContext fail(
                IllegalStateException(HostStrings.get(R.string.rt_busy, "Another rootfs installation is in progress"))
            )
        }
        val recoveryOk = installer.withIdleLock(defaultWhileInstalling = false) {
            val ok = installer.recoverInterruptedInstallLocked().isSuccess
            if (ok) layout.ensureDirectories()
            ok
        }
        if (!recoveryOk) {
            return@withContext fail(
                IllegalStateException(HostStrings.get(R.string.rt_busy, "Another rootfs installation is in progress"))
            )
        }

        val hasRootfs = File(layout.rootfsDir, "etc/os-release").isFile ||
            File(layout.rootfsDir, "usr/bin/env").isFile
        if (!hasRootfs) {
            return@withContext fail(
                IllegalStateException(HostStrings.get(R.string.rt_not_installed, "The rootfs is not installed: install it from the runtime page first"))
            )
        }
        // Патчи rootfs из APK заменяют файлы целиком по версии DSH из встроенного манифеста; если установленный образ —
        // другой версии DSH (например, репозиторий rootfs уже выпустил rc.3), патчи rc.2 смешали бы
        // версии в рабочем дереве. Образа со вшитыми патчами это не касается: внутри уже
        // «последний DSH + патчи», при запуске замена файлов просто пропускается.
        val expectedDsh = manifestSource().bundledDshVersion()
        val installedMarker = runCatching { RootfsInstaller(layout).readMarker() }.getOrNull()
        val installedRootfsVersion = installedMarker?.runtimeVersion
        if (installedMarker?.androidPatched != true &&
            installedRootfsVersion != null &&
            !RootfsNaming.isDshCompatible(installedRootfsVersion, expectedDsh)
        ) {
            return@withContext fail(
                IllegalStateException(
                    HostStrings.get(R.string.rt_incompatible, "The rootfs is incompatible with this APK: installed %1\$s, this APK targets dsh%2\$s. Reinstall a matching rootfs in Settings → Runtime.", installedRootfsVersion, expectedDsh)
                )
            )
        }
        applyBundledRuntimePatches()
        // В образе может не быть двоичного файла платформы для node-addon-require-builtin; тогда подставляем
        // чистый JS (с --expose-internals), иначе Host завершится при загрузке Loader.
        RuntimeAddonShim.ensure(layout)
        // Сначала убрать висящие строки после удаления или неполной установки, потом добавлять: наоборот — удалились бы только что добавленные.
        // Одной строки Loader без import хватает, чтобы весь веб-клиент застрял на странице ошибки запуска.
        sanitizeWebAppPatchRows()
        // Слой подключения плагинов сверяется при каждом запуске: строка Loader «id есть, пакета нет» после удаления
        // оставляет весь веб-клиент на странице ошибки запуска (хватает одной сбойной записи), а файл патча
        // постоянный — без починки так и останется сломанным. Сверка безопасна при повторе и стоит одного чтения.
        applyBridgeBundleRow()
        val consentPatch = webAppPatchFile()
        if (consentPatch.isFile) {
            WebAppPatchStore.upsertBlock(
                consentPatch,
                WebAppPatchStore.KIND_CONSENT,
                "android-consent-policy",
                "- insert:\n    - id: android-consent-policy\n      name: /root/.dsh/android-consent-policy.mjs",
            )
        }
        val mcpConfiguration = McpServers(layout).applyToProfile()
        val lspConfiguration = if (
            pluginPackageInstalled("@deepseek-ai/dsh-lsp") &&
            pluginPackageInstalled("@deepseek-ai/dsh-lsp-stdio")
        ) {
            LspServers(layout).applyToProfile()
        } else {
            LspServers(layout).clearFromProfile()
        }
        val hooksRuntime = HooksRuntime(layout)
        val activeProj = HostRuntimeHolder.activeProjectDirProvider?.let { runCatching { it() }.getOrNull() } ?: File(workspacePath)
        val hooksConfiguration = hooksRuntime.applyOrClear(activeProj)
        HostRuntimeHolder.onBeforeHostStart?.let { runSuspendCatching { it() } }
        applyInstalledPluginRows()
        // Bridge-плагин — из rootfs или установкой с GitHub; кода в APK больше нет.
        runCatching {
            val installer = BridgePluginInstaller(context, layout)
            installer.ensureProfileEntry()
        }
        killStaleHostProcesses()
        if (!layout.prootBinary.isFile) {
            return@withContext fail(
                IllegalStateException(com.dsh.core.model.Tr.t("${layout.prootBinary.name} is missing: proot for this ABI must be packaged in jniLibs", "Нет ${layout.prootBinary.name}: proot для этого ABI должен быть в jniLibs"))
            )
        }
        // Цели привязок proot должны существовать; папка настроек DSH создаётся заранее, чтобы первый mkdir не упал.
        File(layout.rootfsDir, "root/.dsh/profiles/web").mkdirs()
        // Профилю нужно разбирать bundle @deepseek-ai/* из своей папки — ссылка на общий node_modules rootfs.
        ensureProfilePresetLink(File(layout.rootfsDir, "root/.dsh/profiles/web"))
        File(layout.rootfsDir, "root/.dsh/sessions/--workspace--").mkdirs()
        File(layout.rootfsDir, "root/.dsh/storages").mkdirs()
        File(layout.rootfsDir, "root/.dsh/storages/session-projection").mkdirs()
        // GenUI initializes ArtifactRegistry and DesignStore whenever a profile reload
        // activates it. Create their parent directories on Android first so the loader
        // never depends on proot's recursive-mkdir behavior for a fresh storage root.
        File(layout.rootfsDir, "root/.dsh/genui/.designs").mkdirs()
        // Общий корень хранилища плагинов: подпапки плагины создают сами. Только корень, без привязки к именам плагинов.
        File(layout.rootfsDir, "root/.dsh/plugins").mkdirs()
        File(layout.rootfsDir, "root/.dsh/node-compile-cache").mkdirs()
        File(layout.rootfsDir, "root/.dsh/cpu-prof").mkdirs()
        File(workspacePath).mkdirs()
        // proot должен войти в цель привязки: /workspace в rootfs — папка, в которую можно войти.
        File(layout.rootfsDir, "workspace").apply {
            mkdirs()
            setReadable(true, false)
            setWritable(true, false)
            setExecutable(true, false)
        }
        listOf("spill", "launch", "shell", "staging").forEach {
            File(layout.rootfsDir, "root/.dsh/tmp/$it").mkdirs()
        }
        File(layout.rootfsDir, "root/.dsh/tmp").mkdirs()
        // Общий DNS: сначала DNS-серверы текущей сети Android — разрешается любой домен;
        // публичные DNS — запасной вариант, отдельных записей под каждый плагин или домен больше нет.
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
        // Домены разрешаются заранее и пишутся в hosts — в обход EAI_AGAIN у glibc DNS внутри proot.
        //
        // Кроме постоянных доменов установки плагинов и самой платформы, просматриваются https-домены,
        // объявленные в пакетах установленных плагинов. Так любому плагину (OAuth, API, CDN) не нужна своя настройка hosts.
        // На критическом пути запуска — только несколько доменов самой платформы; обход node_modules
        // с доменами плагинов и разбор каждого DNS может занять от сотен миллисекунд до секунд, поэтому
        // это делается в фоне после старта процесса (glibc перечитывает /etc/hosts при каждом lookup, поздняя запись тоже работает).
        val infraHosts = listOf(
            "platform.deepseek.com",
            "api.deepseek.com",
            "github.com",
            "codeload.github.com",
            "api.github.com",
            "raw.githubusercontent.com",
            "registry.npmjs.org",
            "registry.npmmirror.com",
        )
        // Адреса MCP-серверов, добавленных в настройках: к ним ходит сам Host.
        val mcpHosts = McpServers(layout).list().filter { it.kind == McpServers.HTTP }.mapNotNull { hostOf(it.url) }
        val allowedHosts = (infraHosts + mcpHosts + AgentNetworkPolicy.userHosts()).distinct().take(160)
        writeHostsFile(allowedHosts)
        AgentNetworkPolicy.replaceDynamic((infraHosts + mcpHosts).toSet())
        // После аварийного выхода может остаться блокировка записи credentials — убрать до запуска.
        File(layout.rootfsDir, "root/.dsh").listFiles()
            ?.filter { it.name.startsWith(".credentials.yaml.lock") }
            ?.forEach { it.delete() }

        // 1. Запустить локальный BridgeServer и прокси сетевой политики; токен пишется в DSH_HOME гостя,
        // патчи Host передают его в запросах (см. BridgeAuth).
        val proxy = ensureNetworkProxy()
        val bridge = BridgeServer(
            context = context,
            tokenFile = layout.bridgeTokenFile,
            workspacePath = workspacePath,
            proxyEnv = { agentProxyEnv(proxy.url) },
            isUiUnlockedAndForeground = { HostRuntimeHolder.isUiInteractive?.invoke() == true },
        )
        val bridgePort = try {
            bridge.start()
        } catch (t: Throwable) {
            stopNetworkProxy()
            throw t
        }
        bridgeServer = bridge

        // 2. Запустить фоновую службу Android, чтобы процесс жил.
        val serviceIntent = Intent(context, HostService::class.java).apply {
            action = HostService.ACTION_START
        }
        // Когда приложение на переднем плане, обычный startService разрешён и не
        // требует вызвать startForeground за 5 секунд. С startForegroundService
        // медленный главный поток (холодный старт Compose) не успевал создать сервис,
        // и система убивала процесс RemoteServiceException — воспроизведено на
        // эмуляторе Android 8. Из фона startService бросает IllegalStateException,
        // тогда остаётся startForegroundService; сервис сам переходит в foreground.
        val started = runCatching { context.startService(serviceIntent) }.isSuccess
        if (!started && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            runCatching { context.startForegroundService(serviceIntent) }
                .onFailure { android.util.Log.w(TAG, "HostService не запущен", it) }
        }

        // 3. Передать переменную DSH_ANDROID_BRIDGE_PORT в контейнер proot.
        // Терминалу и подпроцессам нужно разбирать uid в proot — заранее перезаписать passwd/group.
        layout.ensureIdentityOverlays()
        layout.repairProfilePatch()
        layout.ensureNodePatches()
        // Базовая точка git для workspace/changes ставится в фоне после запуска Host: для каждой
        // рабочей папки нужен отдельный proot+git, на критическом пути это заметно замедлило бы запуск.
        // Сделанное после первого хода записывающий тоже использует.
        val launchConfig = ProotCommandBuilder.LaunchConfig(
            layout = layout,
            userWorkspacePath = workspacePath,
            customEnv = mapOf(
                "DSH_ANDROID_BRIDGE_PORT" to bridgePort.toString(),
                // Агент из MikeSPL187/DSH-agent включает Android-обходы proot только по этому флагу.
                "DSH_ANDROID" to "1",
            ) + agentProxyEnv(proxy.url)
        )
        val cmd = ProotCommandBuilder.build(launchConfig)
        // Запуск через shell: прямой exec proot унаследовал бы окружение компоновщика процесса приложения,
        // и разбор модулей Node в proot отличался бы от ручного запуска.
        val launchCmd = listOf("/system/bin/sh", "-c", shellCommand(cmd))

        HostLog.rotate(layout.logsDir, "host_", ".log", HostLog.KEEP_LOGS)
        val log = HostLog(File(layout.logsDir, "host_${System.currentTimeMillis()}.log"))
        log.append("[CMD]", cmd.joinToString(" ").replace(proxy.token, "****"))
        val endpointDeferred = CompletableDeferred<ProcessOutputParser.ParsedEndpoint>()

        // Пока готовились, пришла остановка (восстановление копии, авто-сон, «Стоп»): процесс не поднимаем.
        if (lifecycle.stopRequested) {
            cleanupStartFailure(bridge)
            return@withContext fail(IllegalStateException(com.dsh.core.model.Tr.t("Host start was cancelled by a stop request", "Запуск Host отменён: пришла остановка")))
        }
        val launchResult = runner.launchProcess(
            command = launchCmd,
            workingDir = layout.baseDir,
            log = log,
            environment = mapOf(
                // Новый proot несёт свой loader: он тоже распаковывается из jniLibs в nativeLibraryDir.
                "PROOT_LOADER" to "${layout.nativeLibraryDir.absolutePath}/libproot-loader.so",
                "PROOT_TMP_DIR" to layout.cacheDir.absolutePath,
                // proot динамически зависит от libtalloc/libandroid-shmem — они распаковываются в nativeLibraryDir вместе с ним.
                "LD_LIBRARY_PATH" to layout.nativeLibraryDir.absolutePath,
            ),
            onEndpointFound = { endpoint ->
                        if (!endpointDeferred.isCompleted) {
                    endpointDeferred.complete(endpoint)
                }
            }
        )

        if (launchResult.isFailure) {
            cleanupStartFailure(bridge)
            return@withContext Result.failure(launchResult.exceptionOrNull()!!)
        }
        backgroundScope.launch {
            runSuspendCatching { ensureWorkspaceGitBaseline(workspacePath) }
        }

        // Пока ждём порт, следим за процессом: сбой запуска DSH (плагин не импортируется) обычно
        // завершает его за секунды, ждать все 90 секунд таймаута незачем; состояние от сторожа уже
        // содержит код выхода и последний вывод — берём его. STOPPED — пользователь сам остановил запуск
        // (смахнул задачу или система забрала фоновую службу): это нормальный конец, не «таймаут запуска».
        val endpoint: ProcessOutputParser.ParsedEndpoint? = withTimeoutOrNull(ENDPOINT_TIMEOUT_MS) {
            while (!endpointDeferred.isCompleted) {
                if (lifecycle.stopRequested) {
                    runner.terminate()
                    return@withTimeoutOrNull null
                }
                when (runner.statusFlow.value.phase) {
                    RuntimePhase.ERROR, RuntimePhase.STOPPED -> return@withTimeoutOrNull null
                    else -> kotlinx.coroutines.delay(ENDPOINT_POLL_INTERVAL_MS)
                }
            }
            endpointDeferred.await()
        }

        if (endpoint == null) {
            val failed = runner.statusFlow.value
            if (failed.phase == RuntimePhase.ERROR) {
                // Процесс уже вышел во время запуска: оставить ошибку от сторожа (с кодом выхода и хвостом журнала),
                // а не затирать настоящую причину «таймаутом».
                cleanupStartFailure(bridge)
                return@withContext Result.failure(
                    IllegalStateException(failed.lastError ?: HostStrings.get(R.string.rt_host_exited, "The Host process exited during startup"))
                )
            }
            if (failed.phase == RuntimePhase.STOPPED) {
                // Остановлено пользователем: STOPPED, процесс не убиваем, ERROR не пишем и мост не оставляем полузапущенным.
                cleanupStartFailure(bridge)
                return@withContext Result.success(failed)
            }
            // Порт так и не появился: убить процесс и записать в состояние последний вывод. Пользователю нужна не
            // фраза «не удалось получить порт», а то, что Host напечатал последним.
            runner.terminate()
            val tail = runner.statusFlow.value.logTail.takeLast(LOG_TAIL_ON_ERROR)
            val detail = if (tail.isEmpty()) HostStrings.get(R.string.rt_no_output, "no output") else tail.joinToString("\n")
            val message = HostStrings.get(R.string.rt_host_timeout, "Host startup timed out (no port or token within %1\$d s):\n%2\$s", ENDPOINT_TIMEOUT_MS / 1000, detail)
            runner.markError(message)
            cleanupStartFailure(bridge)
            return@withContext Result.failure(IllegalStateException(message))
        }

        // Напечатан Web URL — сервис уже слушает; дополнительные проверки HTTP/WS под Android
        // может сорвать сетевая политика, поэтому сразу переходим в RUNNING.
        McpServers(layout).markApplied(mcpConfiguration)
        LspServers(layout).markApplied(lspConfiguration)
        hooksRuntime.markApplied(hooksConfiguration)
        activeWorkspacePath = normalizedWorkspacePath
        runner.markReady()
        Result.success(runner.statusFlow.value)
        }
        return result
    }

    override suspend fun stop(): Result<Unit> = lifecycle.stopping { stopLocked() }

    override suspend fun stop(reason: HostStopReason): Result<Unit> =
        lifecycle.stopping(interruptStarting = reason !in setOf(HostStopReason.TASKS_FINISHED, HostStopReason.UI_CLOSED)) {
            stopLocked(reason)
        }

    private suspend fun stopLocked(reason: HostStopReason = HostStopReason.USER): Result<Unit> = withContext(Dispatchers.IO) {
        if (reason in setOf(HostStopReason.UI_CLOSED, HostStopReason.TASKS_FINISHED) &&
            HostRuntimeHolder.isUiVisible?.invoke() == true) return@withContext Result.success(Unit)
        // Перепроверяем наличие активных задач внутри lifecycleLock непосредственно перед остановкой (DSH-066).
        if (reason == HostStopReason.TASKS_FINISHED && HostRuntimeHolder.hasRunningTasks?.invoke() == true) {
            return@withContext Result.success(Unit)
        }
        bridgeServer?.stop()
        bridgeServer = null
        stopNetworkProxy()
        HostRuntimeHolder.onAfterHostStop?.let { runSuspendCatching { it() } }

        val result = runner.terminate(reason)
        activeWorkspacePath = null
        stopHostService()
        result
    }

    private suspend fun ensureWorkspaceGitBaseline(userWorkspacePath: String) =
        envSetup.ensureWorkspaceGitBaseline(userWorkspacePath)
}
