package com.dsh

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.dsh.plugin.nativehost.InstalledNativePlugin
import com.dsh.plugin.nativehost.NativeHost
import com.dsh.plugin.nativehost.NativePageRegistration
import com.dsh.plugin.nativehost.NativePageRegistry
import com.dsh.plugin.nativehost.NativePluginDiscovery
import com.dsh.plugin.nativehost.NativePluginItem
import com.dsh.plugin.nativehost.NativePluginLoader
import com.dsh.plugin.nativehost.NativePluginPairing
import com.dsh.plugin.nativehost.NativePluginTrustStore
import com.dsh.plugin.nativehost.ScopedPluginStorage
import com.dsh.plugin.nativehost.createScopedPluginHostApi
import com.dsh.runtime.host.PluginBundleInstaller
import com.dsh.runtime.host.RuntimeLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Нативные плагины-компаньоны (APK): поиск в системе, доверие, IPC-привязка (`Bound Service` +
 * `DshUiSpec`) и очередь удаления APK.
 *
 * Безопасность: внешний код НИКОГДА не загружается в процесс DSH (`PathClassLoader` удалён).
 * Каждый одобренный (TOFU SHA-256) компаньон подключается по IPC только если его сервис защищён
 * `${bindPluginPermission}`, получает изолированный [PluginHostApiImpl] со своими capabilities,
 * `urlAllowlist`, хранилищем [ScopedPluginStorage] и журналом [NativePluginAuditLog].
 */
class NativePluginsController internal constructor(
    private val context: Context,
    private val runtimeUi: AppRuntimeUiState,
    private val layout: RuntimeLayout,
    private val installer: PluginBundleInstaller,
    private val scope: CoroutineScope,
    private val themeProvider: () -> com.deepseek.dsh.plugin.nativesdk.theme.PluginTheme,
) {
    val trustStore = NativePluginTrustStore(context)
    private val loader = NativePluginLoader(context)
    private val activeCapabilities = ConcurrentHashMap<String, List<String>>()

    /** Плагины, которые ждут решения «Доверять?». */
    val pendingApprovals = mutableStateListOf<InstalledNativePlugin>()

    /** «Не сейчас» в этом запуске: пакет/отпечаток. После перезапуска DSH спросит снова. */
    private val dismissed = mutableStateListOf<String>()

    /** Удаление APK по одному: системное окно удаления показывает только одно за раз. */
    internal val pendingApkUninstalls = mutableStateListOf<String>()

    /** Ожидаемая очистка ScopedPluginStorage после подтверждённого удаления APK: `packageName -> pluginId` (DSH-197). */
    private val pendingStorageCleanup = ConcurrentHashMap<String, String>()
    /** Постоянная карта известных компаньонов `packageName -> pluginId`, чтобы асинхронный `ACTION_PACKAGE_REMOVED` не терял очистку (DSH-197). */
    private val knownPkgToPluginId = ConcurrentHashMap<String, String>()
    /** Кандидаты в процессе установки парного JS-плагина: скрыты от повторных промптов и IPC до коммита доверия (DSH-199). */
    private val installingTrustIds = ConcurrentHashMap.newKeySet<String>()

    internal var scanTick by mutableIntStateOf(0)
        private set

    /** Пересканировать (после доверия, включения или выключения). */
    fun rescan() { scanTick += 1 }

    fun dispose() {
        loader.unbindAll()
        activeCapabilities.clear()
    }

    fun requestApkUninstall(packageName: String?): Boolean {
        val target = packageName?.takeIf { it.isNotBlank() } ?: return false
        val mappedId = knownPkgToPluginId[target]
            ?: runtimeUi.nativePluginItems.firstOrNull { it.packageName == target }?.pluginId
        if (mappedId != null) {
            pendingStorageCleanup[target] = mappedId
        }
        if (target !in pendingApkUninstalls) pendingApkUninstalls.add(target)
        return true
    }

    /** Поставить в очередь удаления только APK с точным совпадением полного npm-имени со `@scope/` (DSH-196, DSH-197). */
    fun uninstallCompanionsOf(jsPackageName: String) {
        val normalized = canonicalNpmPackageName(jsPackageName)
        if (normalized.isEmpty()) return
        runtimeUi.nativePluginItems
            .filter { it.installed && it.packageName != null && it.jsPackage != null }
            .filter { item -> canonicalNpmPackageName(item.jsPackage!!) == normalized }
            .forEach { item ->
                val pkg = item.packageName!!
                // Не стираем ScopedPluginStorage заранее: чистим только после реального удаления APK (DSH-197).
                pendingStorageCleanup[pkg] = item.pluginId
                requestApkUninstall(pkg)
            }
    }

    /** Вызывается после подтверждённого удаления APK системой или по `ACTION_PACKAGE_REMOVED` (DSH-197, DSH-198). */
    internal fun onApkUninstallConfirmed(packageName: String) {
        val pluginId = pendingStorageCleanup.remove(packageName)
            ?: knownPkgToPluginId.remove(packageName)
            ?: runtimeUi.nativePluginItems.firstOrNull { it.packageName == packageName }?.pluginId
        knownPkgToPluginId.remove(packageName)
        if (pluginId != null) {
            loader.unbind(pluginId)
            activeCapabilities.remove(pluginId)
            ScopedPluginStorage.clear(context, pluginId)
        }
        rescan()
    }

    /** Пользователь отменил диалог удаления APK — сохраняем настройки плагина нетронутыми (DSH-197). */
    internal fun onApkUninstallCancelled(packageName: String) {
        pendingStorageCleanup.remove(packageName)
        rescan()
    }

    private fun candidateId(candidate: InstalledNativePlugin): String =
        "${candidate.pluginId}/${candidate.packageName}/${candidate.signatureFingerprint}"

    fun dismiss(candidate: InstalledNativePlugin) {
        dismissed.add(candidateId(candidate))
        pendingApprovals.remove(candidate)
    }

    /** Отозвать доверие, отвязать IPC-сервис и очистить изолированное хранилище плагина. */
    fun revoke(pluginId: String) {
        trustStore.revoke(pluginId)
        loader.unbind(pluginId)
        activeCapabilities.remove(pluginId)
        ScopedPluginStorage.clear(context, pluginId)
        rescan()
    }

    /** Довериться: сначала поставить парный JS-плагин, и только после успеха сохранить TOFU-подпись (DSH-199). */
    fun trust(candidate: InstalledNativePlugin) {
        val cid = candidateId(candidate)
        if (!installingTrustIds.add(cid)) return
        val jsPackage = NativePluginPairing.resolveJsPackage(candidate, storeLookup = null)
        pendingApprovals.remove(candidate)
        scope.launch(Dispatchers.IO) {
            var installError: String? = null
            var installedNewPackage = false
            try {
                if (jsPackage != null) {
                    try {
                        val pkgName = canonicalNpmPackageName(jsPackage).ifBlank { jsPackage }
                        val inProfile = java.io.File(layout.rootfsDir, "root/.dsh/profiles/web/node_modules/$pkgName/package.json").isFile
                        val managed = runtimeUi.managedPluginPackages.any { canonicalNpmPackageName(it) == pkgName }
                        if (!inProfile && !managed) {
                            val installRes = installer.install(jsPackage) { _, _ -> }
                            if (installRes.isSuccess) {
                                installedNewPackage = true
                            } else {
                                installError = installRes.exceptionOrNull()?.message
                                    ?: com.dsh.core.model.Tr.t("Companion JS package install failed", "Не удалось установить парный JS-плагин")
                            }
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        installError = e.message ?: com.dsh.core.model.Tr.t("Companion JS package install failed", "Не удалось установить парный JS-плагин")
                    }
                }
                if (installError != null) {
                    // Прежний pin в trustStore (в т.ч. SIGNATURE_MISMATCH) не затирался до успеха установки (DSH-199).
                    withContext(Dispatchers.Main) {
                        android.widget.Toast.makeText(
                            context,
                            com.dsh.core.model.Tr.t(
                                "Couldn't install companion plugin ($jsPackage): $installError",
                                "Не удалось установить парный плагин ($jsPackage): $installError",
                            ),
                            android.widget.Toast.LENGTH_LONG,
                        ).show()
                        rescan()
                    }
                } else {
                    trustStore.trust(candidate)
                    com.dsh.feature.settings.logic.NativePluginPrefs.markTrusted(context, candidate.pluginId)
                    val refreshedManaged = if (installedNewPackage) runCatching { installer.managedPackages() }.getOrNull() else null
                    if (installedNewPackage) {
                        com.dsh.runtime.host.HostRuntimeHolder.restartHost?.invoke()
                    }
                    withContext(Dispatchers.Main) {
                        if (refreshedManaged != null) runtimeUi.managedPluginPackages = refreshedManaged
                        rescan()
                    }
                }
            } finally {
                installingTrustIds.remove(cid)
            }
        }
    }

    /** Найти компаньоны, привязать доверенные и включённые по IPC, обновить список «Плагинов». */
    internal suspend fun scan() {
        val result = withContext(Dispatchers.IO) {
            try {
                discoverAndBind()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        } ?: return
        val (discovered, awaiting) = result
        discovered.forEach { d -> knownPkgToPluginId[d.packageName] = d.pluginId }
        pendingApprovals.clear()
        pendingApprovals.addAll(awaiting.filter { candidateId(it) !in dismissed && candidateId(it) !in installingTrustIds })
        runtimeUi.nativeDiscovered = discovered
        runtimeUi.nativePluginItems = discovered.map(::itemOf)
    }

    private fun discoverAndBind(): Pair<List<InstalledNativePlugin>, List<InstalledNativePlugin>> {
        val expectedPermission = BuildConfig.BIND_PLUGIN_PERMISSION
        val appVersionCode = context.packageManager.getPackageInfo(context.packageName, 0)
            .let { androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(it).toInt() }
        val discovered = NativePluginDiscovery(context).scan(
            appVersionCode = appVersionCode,
            supportedApiVersion = com.dsh.plugin.nativehost.NativeAbi.CURRENT,
            pins = trustStore.pins(),
            expectedBindPermission = expectedPermission,
        )
        // Если сторонние плагины запрещены политикой — немедленно отвязываем все компаньоны и не подключаем новые.
        if (!com.dsh.runtime.bridge.BridgePolicy.isThirdPartyPluginsAllowed(context)) {
            loader.unbindAll()
            activeCapabilities.clear()
            NativePageRegistry.replaceAll(emptyList())
            return discovered to emptyList()
        }
        val ready = discovered.filter {
            it.status == InstalledNativePlugin.Status.READY &&
                !com.dsh.feature.settings.logic.NativePluginPrefs.isDisabled(context, it.pluginId)
        }
        val awaiting = discovered.filter {
            it.status == InstalledNativePlugin.Status.UNTRUSTED || it.status == InstalledNativePlugin.Status.SIGNATURE_MISMATCH
        }

        // Отвязываем удалённые, выключенные и переподписанные плагины до новой привязки.
        val readyIds = ready.map { it.pluginId }.toSet()
        loader.activePluginIds().filter { it !in readyIds }.forEach { removedId ->
            loader.unbind(removedId)
            activeCapabilities.remove(removedId)
        }

        val app = context.applicationContext as? DshApplication
        val bound = ready.mapNotNull { installed ->
            loader.bind(
                plugin = installed,
                expectedBindPermission = expectedPermission,
            ) { descriptor, capabilities, allowedHosts ->
                // Изоляция scope строго по подтверждённому installed.pluginId (игнорируем подмены descriptor.id).
                require(descriptor.id == installed.pluginId) {
                    "IPC pluginId mismatch: expected ${installed.pluginId}, got ${descriptor.id}"
                }
                createScopedPluginHostApi(
                    context = context,
                    pluginId = installed.pluginId,
                    declaredCapabilities = capabilities,
                    allowedUrlHosts = allowedHosts,
                    themeProvider = themeProvider,
                    dispatcher = { componentId, event, payload ->
                        app?.dshRepository?.plugins?.bridge()?.dispatchUiEvent(componentId, event, payload)
                    },
                )
            }
        }

        val registrations = bound.map { b ->
            activeCapabilities[b.plugin.pluginId] = b.effectiveCapabilities.sorted()
            NativePageRegistration(
                pluginId = b.plugin.pluginId,
                jsPackage = b.plugin.jsPackage,
                pages = b.pages,
            )
        }
        NativePageRegistry.replaceAll(registrations)
        if (BuildConfig.DEBUG) {
            android.util.Log.i(
                "NativePluginHost",
                "bound IPC companions=" + registrations.joinToString { r ->
                    "${r.pluginId}/${r.jsPackage}=" + r.pages.joinToString { p -> "${p.entry.placement}:${p.entry.id}" }
                },
            )
        }
        return discovered to awaiting
    }

    private fun itemOf(installed: InstalledNativePlugin) = NativePluginItem(
        pluginId = installed.pluginId,
        name = installed.pluginId.substringAfterLast('.'),
        description = context.getString(R.string.plugin_native_description, installed.packageName),
        version = installed.version.toString(),
        capabilities = activeCapabilities[installed.pluginId] ?: installed.declaredCapabilities.sorted(),
        installed = true,
        statusLabel = context.getString(
            when (installed.status) {
                InstalledNativePlugin.Status.READY -> R.string.plugin_status_installed
                InstalledNativePlugin.Status.UNTRUSTED -> R.string.plugin_status_needs_approval
                InstalledNativePlugin.Status.ABI_TOO_NEW -> R.string.plugin_status_update_plugin
                InstalledNativePlugin.Status.APP_TOO_OLD -> R.string.plugin_status_update_app
                InstalledNativePlugin.Status.SIGNATURE_MISMATCH -> R.string.plugin_status_identity_mismatch
                InstalledNativePlugin.Status.DISABLED -> R.string.plugin_status_disabled
            },
        ),
        signatureFingerprint = installed.signatureFingerprint,
        jsPackage = installed.jsPackage,
        packageName = installed.packageName,
        lastUpdateTime = installed.lastUpdateTime,
    )
}

/**
 * Компаньоны, привязанные к экрану: поиск при открытии, при возврате в DSH ([rescanSignal] —
 * после установки или удаления APK) и после [NativePluginsController.rescan]; очередь удаления APK.
 */
@Composable
internal fun rememberNativePlugins(
    runtimeUi: AppRuntimeUiState,
    layout: RuntimeLayout,
    installer: PluginBundleInstaller,
    rescanSignal: StateFlow<Int>,
    scope: CoroutineScope,
): NativePluginsController {
    val context = LocalContext.current
    val fallbackTheme = com.dsh.plugin.nativehost.rememberPluginTheme()
    val currentTheme = NativeHost.LocalTheme.current ?: fallbackTheme
    val themeRef = androidx.compose.runtime.rememberUpdatedState(currentTheme)
    val controller = remember(layout, installer) {
        NativePluginsController(context, runtimeUi, layout, installer, scope) { themeRef.value }
    }
    DisposableEffect(controller) {
        onDispose { controller.dispose() }
    }
    val signal by rescanSignal.collectAsState()
    LaunchedEffect(signal, controller.scanTick) { controller.scan() }
    LaunchedEffect(controller) {
        NativePackageEvents.removed.collect { removedPkg ->
            controller.onApkUninstallConfirmed(removedPkg)
        }
    }
    // Запускаем системные диалоги ACTION_DELETE строго последовательно, дожидаясь результата предыдущего (DSH-197, DSH-198).
    var activeUninstallPkg by remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    val uninstallLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),
    ) {
        val finishedPkg = activeUninstallPkg
        activeUninstallPkg = null
        if (finishedPkg != null) {
            if (!isPackageInstalled(context, finishedPkg)) {
                controller.onApkUninstallConfirmed(finishedPkg)
            } else {
                controller.onApkUninstallCancelled(finishedPkg)
            }
        }
    }
    LaunchedEffect(controller.pendingApkUninstalls.size, activeUninstallPkg) {
        if (activeUninstallPkg != null) return@LaunchedEffect
        val next = controller.pendingApkUninstalls.firstOrNull() ?: return@LaunchedEffect
        controller.pendingApkUninstalls.removeAt(0)
        activeUninstallPkg = next
        val intent = android.content.Intent(android.content.Intent.ACTION_DELETE, android.net.Uri.parse("package:$next"))
            .putExtra(android.content.Intent.EXTRA_RETURN_RESULT, true)
        runCatching { uninstallLauncher.launch(intent) }.onFailure { err ->
            activeUninstallPkg = null
            controller.onApkUninstallCancelled(next)
            android.widget.Toast.makeText(
                context,
                com.dsh.core.model.Tr.t(
                    "Couldn't open uninstall dialog for $next: ${err.message}",
                    "Не удалось открыть окно удаления $next: ${err.message}",
                ),
                android.widget.Toast.LENGTH_LONG,
            ).show()
        }
    }
    return controller
}

/** Извлечь полное имя npm-пакета вместе со `@scope/` (без суффикса `@version`) (DSH-196). */
internal fun canonicalNpmPackageName(spec: String): String {
    val trimmed = spec.trim()
    if (trimmed.isEmpty()) return ""
    return if (trimmed.startsWith("@")) {
        val slash = trimmed.indexOf('/')
        if (slash < 0) return trimmed.lowercase()
        val afterSlash = trimmed.substring(slash + 1)
        val verAt = afterSlash.indexOf('@')
        val pkgName = if (verAt > 0) afterSlash.substring(0, verAt) else afterSlash
        (trimmed.substring(0, slash + 1) + pkgName).lowercase()
    } else {
        val verAt = trimmed.indexOf('@')
        (if (verAt > 0) trimmed.substring(0, verAt) else trimmed).lowercase()
    }
}

private fun isPackageInstalled(context: Context, packageName: String): Boolean = runCatching {
    context.packageManager.getPackageInfo(packageName, 0)
    true
}.getOrDefault(false)

/** Шина событий `ACTION_PACKAGE_REMOVED` для гарантированной очистки ScopedPluginStorage (DSH-197). */
internal object NativePackageEvents {
    private val _removed = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 32)
    val removed: kotlinx.coroutines.flow.SharedFlow<String> = _removed
    fun notifyPackageRemoved(packageName: String) {
        if (packageName.isNotBlank()) _removed.tryEmit(packageName)
    }
}
