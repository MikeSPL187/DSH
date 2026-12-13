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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.deepseek.dsh.plugin.nativesdk.contract.PluginCapabilities
import com.deepseek.dsh.plugin.nativesdk.host.PluginHostApi
import com.deepseek.dsh.plugin.nativesdk.host.PluginStorage
import com.deepseek.dsh.plugin.nativesdk.ipc.DshPluginIpcClient
import com.deepseek.dsh.plugin.nativesdk.ipc.PluginIpcActionResult
import com.deepseek.dsh.plugin.nativesdk.ipc.PluginIpcDescriptor
import com.deepseek.dsh.plugin.nativesdk.ipc.PluginIpcHostCall
import com.deepseek.dsh.plugin.nativesdk.ipc.PluginIpcSurfaceDecl
import com.deepseek.dsh.plugin.nativesdk.pages.PageContent
import com.deepseek.dsh.plugin.nativesdk.pages.PageEntry
import com.deepseek.dsh.plugin.nativesdk.render.DshUiSpec
import com.deepseek.dsh.plugin.nativesdk.render.DshUiSpecParser
import com.deepseek.dsh.plugin.nativesdk.render.SpecRenderer
import com.deepseek.dsh.plugin.nativesdk.slots.NativeSlot
import com.deepseek.dsh.plugin.nativesdk.slots.SlotContribution
import com.deepseek.dsh.plugin.nativesdk.slots.SlotRegistry
import com.deepseek.dsh.plugin.nativesdk.theme.PluginTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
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

    private data class InFlightBind(
        val packageName: String,
        val fingerprint: String,
        val future: CompletableFuture<BoundNativePlugin?>,
    )

    private val appContext = context.applicationContext
    private val bindingLock = Any()
    private val bindings = ConcurrentHashMap<String, ActiveBinding>()
    private val inFlightBinds = ConcurrentHashMap<String, InFlightBind>()
    private val generationCounter = AtomicLong(0L)
    private val pluginGenerations = HashMap<String, Long>()

    /**
     * Привязаться к READY-плагину по явному `Intent` с повторной проверкой подписи (TOFU SHA-256)
     * и permission сервиса (защита от TOCTOU). Должен вызываться вне главного потока (`Dispatchers.IO`).
     *
     * Блокирующие IPC-вызовы (`bindService`, `latch.await`, `getDescriptor`) выполняются СТРОГО вне
     * [bindingLock], чтобы исключить deadlock с `ServiceConnection` на главном потоке и не тормозить
     * остальные плагины.
     */
    fun bind(
        plugin: InstalledNativePlugin,
        expectedBindPermission: String,
        hostApiFactory: (descriptor: PluginIpcDescriptor, capabilities: Set<String>, urlHosts: Set<String>) -> PluginHostApi,
    ): BoundNativePlugin? {
        if (plugin.isIncompatibleV1) {
            android.util.Log.w(
                "NativePluginLoader",
                "INCOMPATIBLE_V1 plugin rejected: ${plugin.pluginId} (apiVersion=${plugin.apiVersion})",
            )
            return null
        }
        if (plugin.status != InstalledNativePlugin.Status.READY) return null
        if (!NativePluginDiscovery.isValidPluginId(plugin.pluginId)) return null
        if (expectedBindPermission.isBlank()) return null

        // TOCTOU: повторная проверка подписи и permission сервиса прямо перед bindService.
        if (!verifyPackageBeforeBind(plugin, expectedBindPermission)) return null

        val normalizedFp = plugin.signatureFingerprint.lowercase()
        val bindGeneration: Long
        val displacedBeforeBind: ActiveBinding?
        val ownFuture = CompletableFuture<BoundNativePlugin?>()
        var existingInFlight: CompletableFuture<BoundNativePlugin?>? = null
        synchronized(bindingLock) {
            val existing = bindings[plugin.pluginId]
            if (existing != null &&
                existing.packageName == plugin.packageName &&
                MessageDigest.isEqual(
                    existing.fingerprint.lowercase().toByteArray(),
                    normalizedFp.toByteArray(),
                ) &&
                existing.client.isAlive
            ) {
                return existing.bound
            }
            val currentFlight = inFlightBinds[plugin.pluginId]
            if (currentFlight != null &&
                currentFlight.packageName == plugin.packageName &&
                MessageDigest.isEqual(
                    currentFlight.fingerprint.toByteArray(),
                    normalizedFp.toByteArray(),
                )
            ) {
                existingInFlight = currentFlight.future
                bindGeneration = -1L
                displacedBeforeBind = null
            } else {
                bindGeneration = generationCounter.incrementAndGet()
                pluginGenerations[plugin.pluginId] = bindGeneration
                inFlightBinds[plugin.pluginId] = InFlightBind(plugin.packageName, normalizedFp, ownFuture)
                displacedBeforeBind = detachLocked(plugin.pluginId)
            }
        }
        if (existingInFlight != null) {
            return runCatching {
                existingInFlight!!.get(BIND_TIMEOUT_MS + IPC_TIMEOUT_MS + 1_000L, TimeUnit.MILLISECONDS)
            }.getOrNull()
        }
        var resultToPublish: BoundNativePlugin? = null
        try {
            disposeDetachedBinding(displacedBeforeBind)
            resultToPublish = bindInternal(plugin, normalizedFp, bindGeneration, hostApiFactory)
            return resultToPublish
        } finally {
            synchronized(bindingLock) {
                val cur = inFlightBinds[plugin.pluginId]
                if (cur != null && cur.future === ownFuture) {
                    inFlightBinds.remove(plugin.pluginId)
                }
            }
            ownFuture.complete(resultToPublish)
        }
    }

    private fun bindInternal(
        plugin: InstalledNativePlugin,
        normalizedFp: String,
        bindGeneration: Long,
        hostApiFactory: (descriptor: PluginIpcDescriptor, capabilities: Set<String>, urlHosts: Set<String>) -> PluginHostApi,
    ): BoundNativePlugin? {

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
                latch.countDown()
                unbindIfCurrent(plugin.pluginId, this)
            }

            override fun onBindingDied(name: ComponentName?) {
                disconnected.set(true)
                latch.countDown()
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

        val bound = BoundNativePlugin(
            plugin = plugin,
            descriptor = descriptor,
            effectiveCapabilities = effectiveCapabilities,
            allowedUrlHosts = effectiveHosts,
            pages = pages,
            slotContributions = slots,
        )

        var superseded = false
        var displacedOnCommit: ActiveBinding? = null
        synchronized(bindingLock) {
            val stillCurrent = pluginGenerations[plugin.pluginId] == bindGeneration
            if (!stillCurrent || disconnected.get() || !client.isAlive) {
                superseded = true
            } else {
                SlotRegistry.unregisterAll { it is IpcSpecSlotContribution && it.ownerPluginId == plugin.pluginId }
                slots.forEach { SlotRegistry.register(it) }
                displacedOnCommit = bindings.put(
                    plugin.pluginId,
                    ActiveBinding(
                        packageName = plugin.packageName,
                        fingerprint = normalizedFp,
                        connection = connection,
                        client = client,
                        scopedHost = scopedHost,
                        bound = bound,
                    ),
                )
            }
        }

        if (superseded) {
            (scopedHost as? PluginHostApiImpl)?.close()
            runCatching { appContext.unbindService(connection) }
            return null
        }
        disposeDetachedBinding(displacedOnCommit)
        return bound
    }

    /**
     * Отправить действие пользователя активному IPC-плагину (`TX_DISPATCH_ACTION`)
     * и безопасно выполнить возвращённые `hostCalls` через [ActiveBinding.scopedHost].
     */
    fun dispatchAction(
        pluginId: String,
        surfaceId: String,
        actionId: String,
        payload: JsonObject = JsonObject(emptyMap()),
    ): PluginIpcActionResult? {
        val active = bindings[pluginId] ?: return null
        if (!active.client.isAlive) return null
        val result = runBoundedIpc {
            active.client.dispatchAction(surfaceId, actionId, payload.toString())
        } ?: return null
        executeActionHostCalls(active.scopedHost, result.hostCalls)
        return result
    }

    /** Отвязать конкретный плагин и удалить его IPC-вклады из [SlotRegistry]. */
    fun unbind(pluginId: String) {
        val detached = synchronized(bindingLock) {
            pluginGenerations[pluginId] = generationCounter.incrementAndGet()
            inFlightBinds.remove(pluginId)
            detachLocked(pluginId)
        }
        disposeDetachedBinding(detached)
    }

    /** Отвязать плагин, только если активное соединение совпадает с [connection] (защита от запоздалых колбэков). */
    private fun unbindIfCurrent(pluginId: String, connection: ServiceConnection) {
        val detached = synchronized(bindingLock) {
            val active = bindings[pluginId] ?: return
            if (active.connection !== connection) return
            pluginGenerations[pluginId] = generationCounter.incrementAndGet()
            detachLocked(pluginId)
        }
        disposeDetachedBinding(detached)
    }

    private fun detachLocked(pluginId: String): ActiveBinding? {
        SlotRegistry.unregisterAll { it is IpcSpecSlotContribution && it.ownerPluginId == pluginId }
        return bindings.remove(pluginId)
    }

    private fun disposeDetachedBinding(active: ActiveBinding?) {
        active ?: return
        (active.scopedHost as? PluginHostApiImpl)?.close()
        runCatching { appContext.unbindService(active.connection) }
    }

    /** Отвязать все активные IPC-плагины. */
    fun unbindAll() {
        val detached = synchronized(bindingLock) {
            val ids = (bindings.keys + pluginGenerations.keys + inFlightBinds.keys).toSet()
            inFlightBinds.clear()
            ids.mapNotNull { id ->
                pluginGenerations[id] = generationCounter.incrementAndGet()
                detachLocked(id)
            }
        }
        detached.forEach(::disposeDetachedBinding)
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
        internal const val MAX_ACTION_HOST_CALLS = 16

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

        /** Выполнить `hostCalls` из ответа `TX_DISPATCH_ACTION` строго через [scopedHost] с проверкой capabilities и allowlist. */
        fun executeActionHostCalls(scopedHost: PluginHostApi, calls: List<PluginIpcHostCall>) {
            for (call in calls.take(MAX_ACTION_HOST_CALLS)) {
                when (call.type) {
                    "openUrl" -> {
                        val url = call.url?.trim().orEmpty()
                        if (url.isNotEmpty()) runCatching { scopedHost.openUrl(url) }
                    }
                    "dispatchEvent" -> {
                        val componentId = call.componentId?.trim().orEmpty()
                        val event = call.event?.trim().orEmpty()
                        if (componentId.isNotEmpty() && event.isNotEmpty()) {
                            runCatching { scopedHost.dispatchEvent(componentId, event, call.payload) }
                        }
                    }
                }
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
 * Обёртка [PluginHostApi] для IPC-поверхности: перенаправляет UI-события в компаньон через
 * `TX_DISPATCH_ACTION`, обновляет `DshUiSpec` при получении свежего spec и проксирует `hostCalls`
 * строго через [scopedHost].
 */
private class IpcSurfaceHostApi(
    private val pluginId: String,
    private val surfaceId: String,
    private val client: DshPluginIpcClient,
    private val scopedHost: PluginHostApi,
    private val scope: CoroutineScope,
    private val onSpecUpdated: (DshUiSpec) -> Unit,
) : PluginHostApi {
    override fun dispatchEvent(componentId: String, event: String, payload: JsonObject) {
        if (!PluginHostApiImpl.ownsComponent(pluginId, componentId)) return
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                NativePluginLoader.runBoundedIpc {
                    client.dispatchAction(surfaceId, event, payload.toString())
                }
            } ?: return@launch
            result.spec?.let { updated ->
                DshUiSpecParser.fromRaw(updated.toString())?.let(onSpecUpdated)
            }
            if (result.hostCalls.isNotEmpty()) {
                NativePluginLoader.executeActionHostCalls(scopedHost, result.hostCalls)
            }
        }
    }

    override fun openUrl(url: String) = scopedHost.openUrl(url)
    override fun currentTheme(): PluginTheme = scopedHost.currentTheme()
    override fun requestCapability(capability: String): Boolean = scopedHost.requestCapability(capability)
    override fun storage(): PluginStorage = scopedHost.storage()
}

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
        val actionScope = rememberCoroutineScope()
        val surfaceHost = remember(pluginId, surface.id, client, scopedHost, actionScope) {
            IpcSurfaceHostApi(pluginId, surface.id, client, scopedHost, actionScope) { renderedSpec = it }
        }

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
            SpecRenderer.Render(spec = uiSpec, theme = theme, host = surfaceHost)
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
        val actionScope = rememberCoroutineScope()
        val surfaceHost = remember(ownerPluginId, surface.id, client, scopedHost, actionScope) {
            IpcSurfaceHostApi(ownerPluginId, surface.id, client, scopedHost, actionScope) { renderedSpec = it }
        }
        LaunchedEffect(surface.id, spec, theme.isDark) {
            val loaded = withContext(Dispatchers.IO) {
                NativePluginLoader.runBoundedIpc {
                    client.renderSurface(surface.id, spec.toString(), encodeThemeSnapshot(theme))
                }
            }
            if (loaded != null) renderedSpec = loaded
        }
        renderedSpec?.let { uiSpec ->
            SpecRenderer.Render(spec = uiSpec, theme = theme, host = surfaceHost)
        }
    }
}
