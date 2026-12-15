package com.dsh

import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dsh.core.bridge.BridgePluginBundleSummary
import com.dsh.core.bridge.BridgePluginCatalogSource
import com.dsh.core.bridge.BridgeRegistry
import com.dsh.core.data.MarketEntry
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshIconButton
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTopBar
import com.dsh.core.designsystem.kit.rememberToast
import com.dsh.core.model.PluginSettingsDocument
import com.dsh.core.model.PluginSettingsPage
import com.dsh.core.model.PluginSlotEntry
import com.dsh.feature.settings.PluginComponentPane
import com.dsh.feature.settings.logic.NativePluginPrefs
import com.dsh.feature.settings.logic.StorageScanner
import com.dsh.feature.settings.logic.ToolCallLog
import com.dsh.feature.settings.logic.ToolPolicy
import com.dsh.feature.settings.ui.CatalogUi
import com.dsh.feature.settings.ui.PluginCall
import com.dsh.feature.settings.ui.PluginPerm
import com.dsh.feature.settings.ui.PluginSetting
import com.dsh.feature.settings.ui.PluginTool
import com.dsh.feature.settings.ui.PluginUi
import com.dsh.feature.settings.ui.PluginsActions
import com.dsh.feature.settings.ui.PluginsHomeScreen
import com.dsh.feature.settings.ui.ToolMode
import com.dsh.feature.settings.ui.TrustCandidate
import com.dsh.feature.settings.ui.UninstallOutcome
import com.dsh.plugin.nativehost.InstalledNativePlugin
import com.dsh.plugin.nativehost.NativePageRegistry
import com.dsh.plugin.nativehost.NativePluginComponentPane
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.text.DateFormat
import java.util.Date

/** Что «Плагинам» нужно от [MainAppHost]: данные и действия над Host и APK. */
internal class PluginDeps(
    val bundles: List<BridgePluginBundleSummary>,
    val natives: List<InstalledNativePlugin>,
    val slotEntries: List<PluginSlotEntry>,
    val settingsPages: List<PluginSettingsPage>,
    val rootfsDir: File,
    /** Папка, которую установщик видит как `/cache`. */
    val installCacheDir: File,
    val hostLive: Boolean = true,
    val pins: () -> Map<String, com.dsh.plugin.nativehost.NativePluginPin>,
    val loadSettings: suspend (String) -> PluginSettingsDocument?,
    val saveSettings: suspend (String, JsonObject, Int) -> Boolean,
    val marketIndexes: suspend () -> Result<List<com.dsh.core.data.MarketIndexSummary>>,
    val marketSearch: suspend (String, String) -> Result<com.dsh.core.data.MarketListing?>,
    val toggleBundle: suspend (String, Boolean) -> Boolean,
    val install: suspend (String) -> Result<String>,
    val uninstallBundle: suspend (String) -> Boolean,
    val uninstallApk: (String) -> Boolean,
    val onNativeChanged: () -> Unit,
    val trustCandidate: InstalledNativePlugin?,
    val onTrust: (InstalledNativePlugin) -> Unit,
    val onDismissTrust: (InstalledNativePlugin) -> Unit,
    val onAsk: (String) -> Unit,
    val onCreateWithAgent: () -> Unit,
    val onOpenSource: (File) -> Unit,
    val onOpenPluginUi: (String) -> Unit,
    val speech: SpeechHooks?,
    val onClose: () -> Unit,
)

private data class NativePluginMeta(
    val label: String,
    val versionName: String?,
    val apkSize: Long?,
    val perms: List<PluginPerm>,
    val disabled: Boolean,
    val trustedAt: String?,
)

/**
 * «Плагины» поверх Host и нативных APK: включение, удаление, обновления и рекомендации
 * из маркета, настройки по Config-схеме, журнал вызовов и режимы инструментов, доверие APK.
 */
@Composable
internal fun DshPluginsRoute(d: PluginDeps) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val toast = rememberToast()
    val pluginRepo = (context.applicationContext as DshApplication).dshRepository.plugins
    val catalogState by pluginRepo.bridgePluginCatalogFlow.collectAsState()
    val catalogWarnings by pluginRepo.bridgeWarningsFlow.collectAsState()
    val catalogStatus = when {
        !d.hostLive -> stringResource(R.string.plr_status_host_stopped)
        catalogWarnings.isNotEmpty() -> stringResource(R.string.plr_status_catalog_retrying)
        catalogState.source == BridgePluginCatalogSource.NONE -> stringResource(R.string.plr_status_catalog_loading)
        else -> null
    }
    var tick by remember { mutableIntStateOf(0) }

    var market by remember { mutableStateOf<List<MarketEntry>>(emptyList()) }
    var marketLoadFailed by remember { mutableStateOf(false) }
    LaunchedEffect(tick, d.hostLive) {
        if (!d.hostLive) {
            marketLoadFailed = false
            return@LaunchedEffect
        }
        marketLoadFailed = false
        val indexesResult = d.marketIndexes()
        if (indexesResult.isFailure) {
            marketLoadFailed = true
            return@LaunchedEffect
        }
        val allIndexes = indexesResult.getOrNull().orEmpty()
        if (allIndexes.any { it.error != null }) {
            marketLoadFailed = true
        }
        val urls = allIndexes.filter { it.error == null }.map { it.url }
        val collected = ArrayList<MarketEntry>()
        for (url in urls) {
            var offset: Int? = 0
            var pages = 0
            while (offset != null && pages < 50) {
                pages++
                val res = d.marketSearch(url, """{"sort":{"kind":"index"},"offset":$offset,"limit":40}""")
                if (res.isFailure) {
                    marketLoadFailed = true
                    break
                }
                val listing = res.getOrNull()
                if (listing == null) {
                    marketLoadFailed = true
                    break
                }
                collected.addAll(listing.entries)
                val next = listing.nextOffset
                offset = if (next != null && next > offset) next else null
            }
            if (offset != null) marketLoadFailed = true
        }
        market = collected.distinctBy { it.name }
    }
    val effectiveCatalogStatus = catalogStatus ?: if (marketLoadFailed) {
        stringResource(R.string.plr_status_market_partial)
    } else null

    val docs = remember { mutableStateMapOf<String, PluginSettingsDocument>() }
    LaunchedEffect(d.settingsPages, tick) {
        d.settingsPages.forEach { page -> d.loadSettings(page.id)?.let { docs[page.id] = it } }
    }

    var bundleDisk by remember { mutableStateOf<Map<String, Pair<Long, Boolean>>>(emptyMap()) }
    LaunchedEffect(d.bundles.map { it.name }) {
        bundleDisk = withContext(Dispatchers.IO) {
            d.bundles.associate { b ->
                val dir = bundleDir(d.rootfsDir, b.name)
                val isDir = dir != null && dir.isDirectory
                val sz = if (dir != null && dir.isDirectory) StorageScanner.size(dir) else 0L
                b.name to (sz to isDir)
            }
        }
    }

    var nativeMeta by remember { mutableStateOf<Map<String, NativePluginMeta>>(emptyMap()) }
    LaunchedEffect(d.natives, tick) {
        nativeMeta = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            d.natives.associate { n ->
                val info = runCatching { pm.getPackageInfo(n.packageName, PackageManager.GET_PERMISSIONS) }.getOrNull()
                val label = info?.applicationInfo?.loadLabel(pm)?.toString() ?: n.pluginId.substringAfterLast('.')
                val apkSize = info?.applicationInfo?.sourceDir?.let { File(it).length() }
                n.pluginId to NativePluginMeta(
                    label = label,
                    versionName = info?.versionName,
                    apkSize = apkSize,
                    perms = permsOf(context, info),
                    disabled = NativePluginPrefs.isDisabled(context, n.pluginId),
                    trustedAt = NativePluginPrefs.trustedAt(context, n.pluginId)?.let(::shortDay),
                )
            }
        }
    }
    val nativeRegistrations by NativePageRegistry.registrations.collectAsState()
    val trustCandidateUi by produceState<TrustCandidate?>(null, d.trustCandidate) {
        value = d.trustCandidate?.let { candidate -> withContext(Dispatchers.IO) { trustOf(context, candidate) } }
    }

    val log = ToolCallLog.entries
    val policy = ToolPolicy.modes
    val units = context.resources.getStringArray(com.dsh.feature.settings.R.array.st_units)
    val pins = remember(d.natives) { d.pins() }

    fun toolsAndLog(pkg: String, title: String): Triple<List<PluginTool>, List<PluginCall>, List<ToolCallLog.Entry>> {
        val mine = log.filter { ToolCallLog.belongs(it.tool, pkg, title) }
        val tools = mine.map { it.tool }.distinct().sorted().map { name ->
            val asked = mine.any { it.tool == name && (it.status == "ask" || it.status == "deny") }
            val mode = when (policy[name]) { "auto" -> ToolMode.Auto; "off" -> ToolMode.Off; "ask" -> ToolMode.Ask; else -> if (asked) ToolMode.Ask else ToolMode.Auto }
            PluginTool(name, null, mode)
        }
        val calls = mine.take(50).map { e ->
            PluginCall(e.tool, callTime(context, e.at), e.durationMs?.let { durationLabel(context, it) } ?: "—", if (e.status == "deny") "ask" else e.status, callResult(context, e))
        }
        return Triple(tools, calls, mine)
    }

    fun stats(mine: List<ToolCallLog.Entry>): Triple<Int, Int, Pair<String, String>?> {
        val week = System.currentTimeMillis() - 7 * 86_400_000L
        val recent = mine.filter { it.at >= week && (it.status == "ok" || it.status == "err") }
        val last = mine.firstOrNull { it.status == "ok" || it.status == "err" }?.let { e ->
            DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(e.at)) to dayLabel(context, e.at)
        }
        return Triple(recent.size, recent.count { it.status == "err" }, last)
    }

    fun settingsFor(module: String): List<PluginSetting> = d.settingsPages.filter { it.module == module || it.id == module }.flatMap { page ->
        val doc = docs[page.id] ?: return@flatMap emptyList()
        val form = parseSettingsForm(doc.schema) ?: return@flatMap emptyList()
        form.dict.mapNotNull { (key, node) -> settingOf(page.id, key, node, doc.value[key]) }
    }

    val hosts = d.bundles.filter { !it.hidden }.map { b ->
        val (tools, calls, mine) = toolsAndLog(b.name, b.title)
        val (callsWeek, errs, last) = stats(mine)
        val m = market.firstOrNull { it.name == b.name }
        val update = m?.takeIf { it.installationStatus == "update-available" }?.presentedVersion
        val disk = bundleDisk[b.name]
        val display = pluginDisplayName(b.title, b.name)
        PluginUi(
            id = b.name, name = display, letter = pluginLetter(display),
            hue = pluginHue(b.name), native = false, version = b.version ?: "—", on = b.enabled,
            update = update?.version, changelog = null,
            by = if (b.official) "DSH Team" else (m?.author ?: b.name.substringBefore('/').removePrefix("@").takeIf { b.name.startsWith("@") }),
            size = disk?.first?.takeIf { it > 0 }?.let { com.dsh.feature.settings.ui.formatBytes(it, units) },
            description = b.description.orEmpty().ifBlank { m?.description.orEmpty() },
            compat = update?.requirement ?: m?.presentedVersion?.requirement,
            compatible = update?.compatible ?: true,
            tools = tools, settings = settingsFor(b.name),
            hasUi = d.slotEntries.any { it.module == b.name && it.slot == "settings.section" },
            calls = callsWeek, errors = errs, last = last, log = calls,
            removable = b.removable && !b.locked,
            error = b.errorCode?.let { context.getString(R.string.plr_error_code, it) },
            hasSource = disk?.second == true,
        )
    }

    val natives = d.natives.map { n ->
        val meta = nativeMeta[n.pluginId]
        val label = meta?.label ?: n.pluginId.substringAfterLast('.')
        val (tools, calls, mine) = toolsAndLog(n.pluginId, label)
        val (callsWeek, errs, last) = stats(mine)
        val blocked = n.status == InstalledNativePlugin.Status.SIGNATURE_MISMATCH
        val pin = pins[n.pluginId]
        PluginUi(
            id = "apk:" + n.pluginId, name = label, letter = pluginLetter(label), hue = pluginHue(n.pluginId), native = true,
            version = meta?.versionName ?: n.version.toString(),
            on = n.status == InstalledNativePlugin.Status.READY && meta?.disabled != true,
            blocked = blocked,
            by = null, size = meta?.apkSize?.let { com.dsh.feature.settings.ui.formatBytes(it, units) },
            description = context.getString(R.string.plugin_native_description, n.packageName),
            compat = when (n.status) {
                InstalledNativePlugin.Status.ABI_TOO_NEW -> context.getString(R.string.plugin_status_update_plugin)
                InstalledNativePlugin.Status.APP_TOO_OLD -> context.getString(R.string.plugin_status_update_app)
                else -> "SDK ${n.apiVersion}"
            },
            compatible = n.status != InstalledNativePlugin.Status.ABI_TOO_NEW && n.status != InstalledNativePlugin.Status.APP_TOO_OLD,
            tools = tools, perms = meta?.perms.orEmpty(),
            pkg = n.packageName, cert = shortCert(n.signatureFingerprint), certWas = pin?.fingerprint?.let(::shortCert),
            trustedAt = meta?.trustedAt,
            hasUi = nativeRegistrations.any { it.pluginId == n.pluginId && it.pages.isNotEmpty() },
            calls = callsWeek, errors = errs, last = last, log = calls,
        )
    }
    val plugins = (hosts + natives).sortedBy { it.blocked }

    val catalog = market.filter { e -> e.installationStatus == "not-installed" && d.bundles.none { it.name == e.name } }.take(6).map { e ->
        val display = pluginDisplayName(e.title, e.name)
        CatalogUi(e.name, display, pluginLetter(display), pluginHue(e.name), e.description.orEmpty())
    }

    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch { installFromFile(context, uri, d, toast) }
    }

    val actions = object : PluginsActions {
        override suspend fun toggle(id: String, on: Boolean): Boolean {
            if (id.startsWith("apk:")) {
                val pluginId = id.removePrefix("apk:")
                NativePluginPrefs.setDisabled(context, pluginId, !on)
                nativeMeta[pluginId]?.let { prev -> nativeMeta = nativeMeta + (pluginId to prev.copy(disabled = !on)) }
                d.onNativeChanged()
                return true
            }
            return d.toggleBundle(id, on)
        }

        override fun setToolMode(id: String, tool: String, mode: ToolMode) {
            ToolPolicy.set(tool, when (mode) { ToolMode.Auto -> "auto"; ToolMode.Ask -> "ask"; ToolMode.Off -> "off" })
        }

        override fun setSetting(id: String, key: String, value: Int) {
            val (ns, field) = key.split('|', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
            val doc = docs[ns] ?: return
            val node = parseSettingsForm(doc.schema)?.dict?.firstOrNull { it.first == field }?.second ?: return
            val v = node.list.getOrNull(value)?.constValue ?: return
            scope.launch {
                if (d.saveSettings(ns, JsonObject(mapOf(field to v)), doc.revision)) {
                    d.loadSettings(ns)?.let { docs[ns] = it }
                } else {
                    toast.show(context.getString(R.string.plr_setting_save_failed))
                }
            }
        }

        override fun setSettingToggle(id: String, key: String, on: Boolean) {
            val (ns, field) = key.split('|', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
            val doc = docs[ns] ?: return
            scope.launch {
                if (d.saveSettings(ns, JsonObject(mapOf(field to JsonPrimitive(on))), doc.revision)) {
                    d.loadSettings(ns)?.let { docs[ns] = it }
                } else {
                    toast.show(context.getString(R.string.plr_setting_save_failed))
                }
            }
        }

        override fun open(id: String) = d.onOpenPluginUi(id)
        override fun ask(id: String) { plugins.find { it.id == id }?.let { d.onAsk(context.getString(R.string.plr_ask_prefill, it.name)) } }

        override fun fixWithAgent(id: String, call: PluginCall?) {
            val p = plugins.find { it.id == id } ?: return
            d.onAsk(if (call != null) context.getString(R.string.plr_fix_prefill, call.tool, call.result) else context.getString(R.string.plr_ask_prefill, p.name))
        }

        override fun openSource(id: String) { bundleDir(d.rootfsDir, id)?.let(d.onOpenSource) }
        override suspend fun restart(id: String): Boolean = d.toggleBundle(id, false) && d.toggleBundle(id, true)

        override suspend fun update(id: String): Boolean {
            val spec = market.firstOrNull { it.name == id }?.presentedVersion?.spec ?: return false
            return d.install(spec).isSuccess.also { tick++ }
        }

        override suspend fun updateAll(): List<String> = plugins.filter { it.update != null }.filter { update(it.id) }.map { it.name }

        override suspend fun uninstall(id: String): Boolean = uninstallOutcome(id) == UninstallOutcome.REMOVED

        override suspend fun uninstallOutcome(id: String): UninstallOutcome {
            if (id.startsWith("apk:")) {
                val target = d.natives.firstOrNull { it.pluginId == id.removePrefix("apk:") }
                    ?: return UninstallOutcome.FAILED
                return if (d.uninstallApk(target.packageName)) UninstallOutcome.PENDING_SYSTEM_DIALOG else UninstallOutcome.FAILED
            }
            return if (d.uninstallBundle(id)) {
                tick++
                UninstallOutcome.REMOVED
            } else {
                UninstallOutcome.FAILED
            }
        }

        override suspend fun install(catalogId: String): Boolean {
            val spec = market.firstOrNull { it.name == catalogId }?.presentedVersion?.spec ?: catalogId
            return installReporting(spec)
        }

        override suspend fun installFromLink(link: String): Boolean {
            failure = null
            val spec = normalizeSpec(link) ?: return false
            return installReporting(spec)
        }

        private var failure: String? = null
        override fun installFailure(): String? = failure

        private suspend fun installReporting(spec: String): Boolean {
            failure = null
            val result = d.install(spec).also { tick++ }
            failure = (result.exceptionOrNull() as? ThirdPartyPluginsDisabled)?.message
            return result.isSuccess
        }

        override fun installFromFile() = fileLauncher.launch(
            arrayOf("application/zip", "application/gzip", "application/x-gzip", "application/vnd.android.package-archive", "application/octet-stream"),
        )
        override fun createWithAgent() = d.onCreateWithAgent()
        override fun trust(candidateId: String) { d.trustCandidate?.let(d.onTrust) }
        override fun dismissTrust(candidateId: String) { d.trustCandidate?.let(d.onDismissTrust) }
    }

    val hooks = remember(d) { PluginUiHooks(d.loadSettings, d.saveSettings, d.speech) }
    PluginsHomeScreen(
        plugins, catalog, onClose = d.onClose, actions = actions, trust = trustCandidateUi, toast = toast,
        catalogStatus = effectiveCatalogStatus,
        extraSection = { id -> PluginUis.forBundle(id)?.Section(hooks) },
    )
}

/**
 * Экран мини-приложения плагина (`49-2` «Открыть») в Дизайн-системе 2.0:
 * `DshTopBar` с обновлением, нативная страница APK либо `PluginComponentPane` Host.
 */
@Composable
internal fun PluginUiPage(
    id: String,
    title: String,
    slotEntries: List<PluginSlotEntry>,
    registry: BridgeRegistry?,
    refresh: SharedFlow<String>?,
    hostPort: Int,
    hostToken: String?,
    hostPortProvider: () -> Int,
    pluginRpc: suspend (String, JsonObject) -> Result<String>,
    onBack: () -> Unit,
) {
    val c = Dsh.colors
    var manualReloadTick by remember(id) { mutableIntStateOf(0) }
    val isNative = id.startsWith("apk:")
    BackHandler(onBack = onBack)
    Column(
        Modifier
            .fillMaxSize()
            .background(c.bg)
            .navigationBarsPadding()
            .imePadding()
            .pointerInput(Unit) {},
    ) {
        DshTopBar(
            title = title,
            onBack = onBack,
            backDescription = stringResource(com.dsh.feature.settings.R.string.st_back),
        ) {
            if (!isNative) {
                DshIconButton(
                    icon = DshGlyphs.Redo,
                    contentDescription = stringResource(com.dsh.feature.settings.R.string.pcp_refresh),
                    tint = c.soft,
                    onClick = { manualReloadTick += 1 },
                )
            }
        }
        Box(Modifier.weight(1f).fillMaxSize()) {
            if (isNative) {
                val pluginId = id.removePrefix("apk:")
                val registrations by NativePageRegistry.registrations.collectAsState()
                val page = registrations.firstOrNull { it.pluginId == pluginId }?.pages?.firstOrNull()
                if (page != null) {
                    NativePluginComponentPane(
                        page = page,
                        componentId = "$pluginId#${page.entry.id}",
                        spec = JsonObject(emptyMap()),
                        onBack = onBack,
                        pluginRpc = pluginRpc,
                        dispatchEvent = { cid, event, payload -> registry?.dispatchUiEvent(cid, event, payload) },
                        refreshEvents = refresh,
                        showHeader = false,
                    )
                } else {
                    PluginUnavailableEmpty()
                }
            } else {
                val entry = slotEntries.firstOrNull { it.module == id && it.slot == "settings.section" }
                val componentId = entry?.resolvedComponentId() ?: entry?.let { "${it.module}#${it.slot}" }
                if (componentId != null && entry != null) {
                    PluginComponentPane(
                        componentId = componentId,
                        title = entry.title ?: title,
                        registry = registry,
                        onBack = onBack,
                        refreshEvents = refresh,
                        hostPort = hostPort,
                        hostToken = hostToken,
                        hostPortProvider = hostPortProvider,
                        nativeFallbackReason = null,
                        showHeader = false,
                        reloadTrigger = manualReloadTick,
                    )
                } else {
                    PluginUnavailableEmpty()
                }
            }
        }
    }
}

@Composable
private fun PluginUnavailableEmpty() {
    val c = Dsh.colors
    Column(
        modifier = Modifier.fillMaxSize().padding(DshSpace.screenMargin),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        DshCircleBadge(size = 42.dp, bg = c.blueSoft, ink = c.accent) {
            Icon(DshGlyphs.Puzzle, contentDescription = null, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = stringResource(R.string.plr_ui_unavailable),
            style = Dsh.type.body,
            color = c.soft,
            textAlign = TextAlign.Center,
        )
    }
}
