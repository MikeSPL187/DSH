package com.dsh.plugin.nativehost

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.deepseek.dsh.plugin.nativesdk.contract.PluginCapabilities
import com.deepseek.dsh.plugin.nativesdk.host.PluginHostApi
import com.deepseek.dsh.plugin.nativesdk.ipc.DshPluginIpcClient
import com.deepseek.dsh.plugin.nativesdk.ipc.PluginIpcDescriptor
import com.deepseek.dsh.plugin.nativesdk.ipc.PluginIpcSurfaceDecl
import com.deepseek.dsh.plugin.nativesdk.pages.PageContent
import com.deepseek.dsh.plugin.nativesdk.pages.PageEntry
import com.deepseek.dsh.plugin.nativesdk.render.DshUiSpec
import com.deepseek.dsh.plugin.nativesdk.render.SpecRenderer
import com.deepseek.dsh.plugin.nativesdk.slots.NativeSlot
import com.deepseek.dsh.plugin.nativesdk.slots.SlotContribution
import com.deepseek.dsh.plugin.nativesdk.slots.SlotRegistry
import com.deepseek.dsh.plugin.nativesdk.theme.PluginTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Результат успешной IPC-привязки внешнего нативного плагина (`Bound Service` + `DshUiSpec`).
 */
data class BoundNativePlugin(
    val plugin: InstalledNativePlugin,
    val descriptor: PluginIpcDescriptor,
    val effectiveCapabilities: Set<String>,
    val allowedUrlHosts: Set<String>,
    val pages: List<PageContent>,
    val slotContributions: List<SlotContribution>,
)

/**
 * Загрузчик сторонних нативных APK-плагинов строго через IPC (`Bound Service` + `DshUiSpec`).
 *
 * Внешний код НИКОГДА не загружается в процесс DSH: `createPackageContext(..., CONTEXT_INCLUDE_CODE)`
 * и `PathClassLoader` полностью удалены. Плагин работает исключительно в своём процессе, защищён
 * `${bindPluginPermission}` и TOFU SHA-256 подписью, все Binder-транзакции ограничены таймаутом,
 * а UI рендерится силами DSH через [SpecRenderer] из декларативного `DshUiSpec` JSON.
 */
class NativePluginLoader(private val context: Context) {

    private class ActiveBinding(
        val packageName: String,
        val fingerprint: String,
        val connection: ServiceConnection,
        val client: DshPluginIpcClient,
        val scopedHost: PluginHostApi,
        val bound: BoundNativePlugin,
    )

    private val appContext = context.applicationContext
    private val bindingLock = Any()
    private val bindings = ConcurrentHashMap<String, ActiveBinding>()

    /**
     * Привязаться к READY-плагину по явному `Intent` с повторной проверкой подписи (TOFU SHA-256)
     * и permission сервиса (защита от TOCTOU). Должен вызываться вне главного потока (`Dispatchers.IO`).
     */
    fun bind(
        plugin: InstalledNativePlugin,
        expectedBindPermission: String,
        hostApiFactory: (descriptor: PluginIpcDescriptor, capabilities: Set<String>, urlHosts: Set<String>) -> PluginHostApi,
    ): BoundNativePlugin? {
        if (plugin.status != InstalledNativePlugin.Status.READY) return null
        if (!NativePluginDiscovery.isValidPluginId(plugin.pluginId)) return null
        if (expectedBindPermission.isBlank()) return null

        // TOCTOU: повторная проверка подписи и permission сервиса прямо перед bindService.
        if (!verifyPackageBeforeBind(plugin, expectedBindPermission)) return null

        synchronized(bindingLock) {
            val existing = bindings[plugin.pluginId]
            if (existing != null &&
                existing.packageName == plugin.packageName &&
                MessageDigest.isEqual(
                    existing.fingerprint.lowercase().toByteArray(),
                    plugin.signatureFingerprint.lowercase().toByteArray(),
                ) &&
                existing.client.isAlive
            ) {
                return existing.bound
            }
            unbindLocked(plugin.pluginId)

            val latch = CountDownLatch(1)
            val binderRef = AtomicReference<IBinder?>(null)
            val disconnected = AtomicBoolean(false)
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    binderRef.set(service)
                    latch.countDown()
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    disconnected.set(true)
                    unbindIfCurrent(plugin.pluginId, this)
                }

                override fun onBindingDied(name: ComponentName?) {
                    disconnected.set(true)
                    unbindIfCurrent(plugin.pluginId, this)
                }

                override fun onNullBinding(name: ComponentName?) {
                    disconnected.set(true)
                    latch.countDown()
                }
            }

            val intent = Intent(NativePluginDiscovery.ACTION_PLUGIN_UI).setComponent(plugin.serviceComponent)
            val started = runCatching {
                appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            }.getOrDefault(false)
            if (!started) {
                runCatching { appContext.unbindService(connection) }
                return null
            }

            val connected = runCatching { latch.await(BIND_TIMEOUT_MS, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            val remote = if (connected && !disconnected.get()) binderRef.get() else null
            if (remote == null) {
                runCatching { appContext.unbindService(connection) }
                return null
            }

            val client = DshPluginIpcClient(remote)
            val descriptor = runBoundedIpc { client.getDescriptor() }
            if (descriptor == null || descriptor.id != plugin.pluginId || disconnected.get() || !client.isAlive) {
                android.util.Log.w("NativePluginLoader", "IPC descriptor mismatch or timeout for ${plugin.pluginId}")
                runCatching { appContext.unbindService(connection) }
                return null
            }

            val effectiveCapabilities = resolveCapabilities(plugin, descriptor)
            val effectiveHosts = resolveAllowedHosts(plugin, descriptor)
            val scopedHost = hostApiFactory(descriptor, effectiveCapabilities, effectiveHosts)

            val pages = mutableListOf<PageContent>()
            val slots = mutableListOf<SlotContribution>()
            for (surface in descriptor.surfaces.take(MAX_SURFACES)) {
                if (surface.id.isBlank()) continue
                when (surface.kind) {
                    PluginIpcSurfaceDecl.KIND_SETTINGS_PAGE,
                    PluginIpcSurfaceDecl.KIND_PLUGINS_PAGE,
                    -> {
                        if (PluginCapabilities.PAGE_ENTRY in effectiveCapabilities) {
                            pages.add(IpcSpecPageContent(plugin.pluginId, surface, client, scopedHost))
                        }
                    }

                    PluginIpcSurfaceDecl.KIND_SLOT -> {
                        val slot = surface.slot?.let { runCatching { NativeSlot.valueOf(it) }.getOrNull() }
                        if (slot != null) {
                            slots.add(IpcSpecSlotContribution(plugin.pluginId, slot, surface, client, scopedHost))
                        }
                    }
                }
            }

            if (disconnected.get() || !client.isAlive) {
                (scopedHost as? PluginHostApiImpl)?.close()
                runCatching { appContext.unbindService(connection) }
                return null
            }

            val bound = BoundNativePlugin(
                plugin = plugin,
                descriptor = descriptor,
                effectiveCapabilities = effectiveCapabilities,
                allowedUrlHosts = effectiveHosts,
                pages = pages,
                slotContributions = slots,
            )
            slots.forEach { SlotRegistry.register(it) }
            val displaced = bindings.put(
                plugin.pluginId,
                ActiveBinding(
                    packageName = plugin.packageName,
                    fingerprint = plugin.signatureFingerprint.lowercase(),
                    connection = connection,
                    client = client,
                    scopedHost = scopedHost,
                    bound = bound,
                ),
            )
            if (displaced != null) {
                (displaced.scopedHost as? PluginHostApiImpl)?.close()
                runCatching { appContext.unbindService(displaced.connection) }
            }
            return bound
        }
    }

    /** Отвязать конкретный плагин и удалить его IPC-вклады из [SlotRegistry]. */
    fun unbind(pluginId: String) {
        synchronized(bindingLock) {
            unbindLocked(pluginId)
        }
    }

    /** Отвязать плагин, только если активное соединение совпадает с [connection] (защита от запоздалых колбэков). */
    private fun unbindIfCurrent(pluginId: String, connection: ServiceConnection) {
        synchronized(bindingLock) {
            val active = bindings[pluginId] ?: return
            if (active.connection !== connection) return
            unbindLocked(pluginId)
        }
    }

    private fun unbindLocked(pluginId: String) {
        SlotRegistry.unregisterAll { it is IpcSpecSlotContribution && it.ownerPluginId == pluginId }
        val active = bindings.remove(pluginId) ?: return
        (active.scopedHost as? PluginHostApiImpl)?.close()
        runCatching { appContext.unbindService(active.connection) }
    }

    /** Отвязать все активные IPC-плагины. */
    fun unbindAll() {
        synchronized(bindingLock) {
            val ids = bindings.keys.toList()
            ids.forEach(::unbindLocked)
        }
    }

    fun activePluginIds(): Set<String> = bindings.keys.toSet()

    private fun verifyPackageBeforeBind(plugin: InstalledNativePlugin, expectedBindPermission: String): Boolean {
        val pm = appContext.packageManager
        val currentFingerprint = NativePluginDiscovery.signingFingerprint(pm, plugin.packageName)
        if (currentFingerprint == null ||
            !MessageDigest.isEqual(
                currentFingerprint.lowercase().toByteArray(),
                plugin.signatureFingerprint.lowercase().toByteArray(),
            )
        ) {
            android.util.Log.w("NativePluginLoader", "signature changed before bind: ${plugin.packageName}")
            return false
        }
        val servicePermission = runCatching {
            pm.getServiceInfo(plugin.serviceComponent, 0).permission
        }.getOrNull()
        if (servicePermission != expectedBindPermission) {
            android.util.Log.w("NativePluginLoader", "service permission mismatch before bind: ${plugin.serviceComponent}")
            return false
        }
        return true
    }

    internal companion object {
        private const val BIND_TIMEOUT_MS = 3_000L
        private const val IPC_TIMEOUT_MS = 2_500L
        private const val MAX_SURFACES = 32

        private val ipcExecutor: ExecutorService = Executors.newFixedThreadPool(2) { runnable ->
            Thread(runnable, "dsh-plugin-ipc").apply { isDaemon = true }
        }

        fun <T> runBoundedIpc(block: () -> T?): T? {
            val future = runCatching { ipcExecutor.submit<T?> { block() } }.getOrNull() ?: return null
            return try {
                future.get(IPC_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            } catch (_: Throwable) {
                future.cancel(true)
                null
            }
        }

        /**
         * Fail-closed: выдаются строго те capabilities, которые одновременно объявлены в статическом
         * `AndroidManifest.xml` (зафиксированном TOFU) И запрошены в IPC descriptor И входят в [PluginCapabilities.ALL].
         */
        fun resolveCapabilities(plugin: InstalledNativePlugin, descriptor: PluginIpcDescriptor): Set<String> =
            resolveCapabilities(plugin.declaredCapabilities, descriptor)

        fun resolveCapabilities(declaredCapabilities: Set<String>, descriptor: PluginIpcDescriptor): Set<String> {
            val fromDesc = descriptor.capabilities.filter { it in PluginCapabilities.ALL }.toSet()
            return fromDesc.intersect(declaredCapabilities)
        }

        /**
         * Fail-closed: разрешаются строго те URL-хосты, которые одновременно объявлены в манифесте
         * (`dsh.plugin.urlHosts`) И запрошены в IPC descriptor.
         */
        fun resolveAllowedHosts(plugin: InstalledNativePlugin, descriptor: PluginIpcDescriptor): Set<String> =
            resolveAllowedHosts(plugin.allowedUrlHosts, descriptor)

        fun resolveAllowedHosts(declaredHosts: Set<String>, descriptor: PluginIpcDescriptor): Set<String> {
            val fromDesc = NativePluginDiscovery.parseUrlHosts(descriptor.allowedUrlHosts.joinToString(","))
            return fromDesc.intersect(declaredHosts)
        }
    }
}

private fun encodeThemeSnapshot(theme: PluginTheme): String = buildJsonObject {
    put("isDark", theme.isDark)
}.toString()

/**
 * Страница настроек/плагинов, отрисовываемая силами DSH ([SpecRenderer]) из `DshUiSpec`,
 * полученного от внешнего APK-плагина по IPC (`TX_RENDER_SURFACE`).
 */
private class IpcSpecPageContent(
    private val pluginId: String,
    private val surface: PluginIpcSurfaceDecl,
    private val client: DshPluginIpcClient,
    private val scopedHost: PluginHostApi,
) : PageContent {
    override val entry: PageEntry = PageEntry(
        id = surface.id,
        title = surface.title,
        subtitle = surface.subtitle,
        placement = if (surface.kind == PluginIpcSurfaceDecl.KIND_PLUGINS_PAGE) {
            PageEntry.Placement.PLUGINS
        } else {
            PageEntry.Placement.SETTINGS
        },
        order = surface.order,
    )

    @Composable
    override fun Content(spec: JsonObject, theme: PluginTheme, host: PluginHostApi) {
        Content(spec = spec, theme = theme, host = host, refreshEvents = null)
    }

    @Composable
    override fun Content(
        spec: JsonObject,
        theme: PluginTheme,
        host: PluginHostApi,
        refreshEvents: SharedFlow<String>?,
    ) {
        var renderedSpec by remember(pluginId, surface.id) { mutableStateOf<DshUiSpec?>(null) }
        var refreshTick by remember(pluginId, surface.id) { mutableStateOf(0) }

        LaunchedEffect(refreshEvents) {
            refreshEvents?.collect { refreshTick += 1 }
        }
        LaunchedEffect(surface.id, spec, theme.isDark, refreshTick) {
            val loaded = withContext(Dispatchers.IO) {
                NativePluginLoader.runBoundedIpc {
                    client.renderSurface(surface.id, spec.toString(), encodeThemeSnapshot(theme))
                }
            }
            if (loaded != null) renderedSpec = loaded
        }
        renderedSpec?.let { uiSpec ->
            SpecRenderer.Render(spec = uiSpec, theme = theme, host = scopedHost)
        }
    }
}

/**
 * Вклад в слот интерфейса, отрисовываемый силами DSH ([SpecRenderer]) из `DshUiSpec`,
 * полученного по IPC (`TX_RENDER_SURFACE`).
 */
private class IpcSpecSlotContribution(
    val ownerPluginId: String,
    override val slot: NativeSlot,
    private val surface: PluginIpcSurfaceDecl,
    private val client: DshPluginIpcClient,
    private val scopedHost: PluginHostApi,
) : SlotContribution() {
    override val supportedTypes: Set<String> = setOf("dsh-ui", "$ownerPluginId:${surface.id}")
    override val order: Int = surface.order
    override val tabTitle: String? = if (slot == NativeSlot.RIGHT_PANEL) surface.title else null
    override val guideTitle: String? = if (slot == NativeSlot.RIGHT_PANEL_GUIDE_ENTRY) surface.title else null
    override val guideDescription: String? = surface.subtitle

    @Composable
    override fun Render(spec: JsonObject, theme: PluginTheme, host: PluginHostApi) {
        var renderedSpec by remember(ownerPluginId, surface.id) { mutableStateOf<DshUiSpec?>(null) }
        LaunchedEffect(surface.id, spec, theme.isDark) {
            val loaded = withContext(Dispatchers.IO) {
                NativePluginLoader.runBoundedIpc {
                    client.renderSurface(surface.id, spec.toString(), encodeThemeSnapshot(theme))
                }
            }
            if (loaded != null) renderedSpec = loaded
        }
        renderedSpec?.let { uiSpec ->
            SpecRenderer.Render(spec = uiSpec, theme = theme, host = scopedHost)
        }
    }
}
