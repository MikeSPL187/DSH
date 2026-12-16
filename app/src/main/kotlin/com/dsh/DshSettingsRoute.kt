package com.dsh

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.dsh.core.designsystem.kit.rememberToast
import com.dsh.core.model.HostDescriptor
import com.dsh.core.model.runSuspendCatching
import com.dsh.feature.settings.HostPermissionPreset
import com.dsh.feature.settings.HostTheme
import com.dsh.feature.settings.UpdateCenter
import com.dsh.feature.settings.logic.ApiKeyVault
import com.dsh.feature.settings.logic.DshUserPrefs
import com.dsh.feature.settings.logic.HostStats
import com.dsh.feature.settings.logic.ProviderCatalog
import com.dsh.feature.settings.logic.StorageScanner
import com.dsh.feature.settings.logic.ToolCallLog
import com.dsh.feature.settings.logic.UsageLedger
import com.dsh.feature.settings.ui.KeyState
import com.dsh.feature.settings.ui.ProviderRow
import com.dsh.feature.settings.ui.SettingsHomeScreen
import com.dsh.feature.settings.ui.SettingsUi
import com.dsh.feature.settings.ui.StPage
import com.dsh.feature.settings.ui.StorageUsage
import com.dsh.feature.settings.ui.TrustedPluginRow
import com.dsh.runtime.bridge.BridgePolicy
import com.dsh.runtime.host.AgentNetworkPolicy
import com.dsh.runtime.host.RuntimePhase
import com.dsh.runtime.host.RuntimeStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Ссылка на ключ DeepSeek в [ApiKeyVault]. */
internal const val DEEPSEEK_VAULT_REF = "deepseek"

/** Всё, что «Настройкам» нужно от [MainAppHost]. */
internal class SettingsDeps(
    val ui: AppUiState,
    val runtimeUi: AppRuntimeUiState,
    val repository: com.dsh.core.data.DshRepository,
    val settingsRepository: com.dsh.core.data.DefaultSettingsRepository,
    val runtimeManager: com.dsh.runtime.host.HostRuntimeManager,
    val layout: com.dsh.runtime.host.RuntimeLayout,
    val backup: com.dsh.runtime.host.RuntimeBackupAndDiagnostics,
    val oauthManager: com.dsh.core.protocol.DeepSeekOAuthManager,
    val officialNamespaces: Set<String>,
    val modelProviders: ModelProviders,
    val workspace: java.io.File,
    val activeProjectDir: java.io.File = workspace,
    val availableModels: List<String>,
    val remotes: List<HostDescriptor>,
    val pluginsOn: Int?,
    val trustedNative: List<TrustedPluginRow>,
    val openAllFilesSettings: () -> Unit,
    val onWorkspaceChanged: () -> Unit,
    val onOpenTerminal: () -> Unit,
    val onOpenPlugins: (String?) -> Unit,
    val onOpenAutomation: () -> Unit,
    val automationsOn: Int,
    val automationModel: Pair<String, Int>,
    val onAutomationModel: (String, Int) -> Unit,
    val onClose: () -> Unit,
)

/**
 * «Настройки» по прототипу поверх настоящей логики: ключ и баланс провайдера, тема и язык,
 * правила одобрения Host, буфер обмена моста, Host (старт/стоп, сон, фон), место на телефоне,
 * резервная копия, вход по отпечатку, уведомления и обновления.
 */
@Composable
internal fun DshSettingsRoute(
    d: SettingsDeps,
    status: RuntimeStatus?,
    initialPage: StPage?,
    initialInstructionScope: com.dsh.feature.settings.logic.InstructionScope? = null,
) {
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val toast = rememberToast()
    LaunchedEffect(Unit) {
        HostTheme.syncErrors.collect { toast.show(context.getString(R.string.theme_sync_pending)) }
    }
    val settings = d.ui.currentAppSettings
    val hostId = d.ui.activeHostId
    var tick by remember { mutableIntStateOf(0) }
    var currentPage by remember { mutableStateOf(initialPage ?: StPage.Root) }

    val app = context.applicationContext as DshApplication
    val exportController = app.backupExport
    val exportState by exportController.state.collectAsState()
    val hostRegistryState by app.remoteHostRegistry.state.collectAsState()
    LaunchedEffect(Unit) { app.remoteHostRegistry.load() }
    val exportLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val exportLifecycleState by exportLifecycle.currentStateFlow.collectAsState()
    LaunchedEffect(exportState, exportLifecycleState) {
        if (exportLifecycleState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
            exportController.consume()?.let { result ->
                shareArchive(context, result, context.getString(R.string.share_backup_title), context.getString(R.string.backup_failed))
            }
        }
    }
    LaunchedEffect(exportState.busy) {
        if (exportState.busy) toast.show(context.getString(com.dsh.feature.settings.R.string.st_export_preparing))
    }

    // Ключ, баланс и расход (Keystore / SharedPreferences читаются на Dispatchers.IO).
    var keyState by remember { mutableStateOf(KeyState.None) }
    var keyLast4 by remember { mutableStateOf<String?>(null) }
    var keyAdded by remember { mutableStateOf<String?>(null) }
    var balance by remember { mutableStateOf<Pair<Double, String>?>(null) }
    var usage by remember { mutableStateOf(com.dsh.feature.settings.logic.UsageLedger.Summary(0, 0)) }
    LaunchedEffect(tick) {
        val initial = withContext(Dispatchers.IO) {
            DeepSeekVaultSnap(
                hasKey = ApiKeyVault.has(DEEPSEEK_VAULT_REF),
                lost = ApiKeyVault.lost(DEEPSEEK_VAULT_REF),
                last4 = ApiKeyVault.last4(DEEPSEEK_VAULT_REF),
                added = ApiKeyVault.addedAt(DEEPSEEK_VAULT_REF)?.let { shortDate(it) },
                balanceResult = null,
            )
        }
        keyLast4 = initial.last4
        keyAdded = initial.added
        if (!initial.hasKey) {
            keyState = if (d.oauthManager.accountFlow.value.hasApiKey) KeyState.Unknown else KeyState.None
            balance = null
            if (initial.lost) toast.show(context.getString(R.string.key_lost_reenter))
            return@LaunchedEffect
        }
        if (keyState == KeyState.None) keyState = KeyState.Unknown
        val snap = withContext(Dispatchers.IO) {
            val res = ApiKeyVault.use(DEEPSEEK_VAULT_REF) { key -> fetchDeepSeekBalance(key) }
            DeepSeekVaultSnap(
                hasKey = ApiKeyVault.has(DEEPSEEK_VAULT_REF),
                lost = ApiKeyVault.lost(DEEPSEEK_VAULT_REF),
                last4 = ApiKeyVault.last4(DEEPSEEK_VAULT_REF),
                added = ApiKeyVault.addedAt(DEEPSEEK_VAULT_REF)?.let { shortDate(it) },
                balanceResult = res,
            )
        }
        keyLast4 = snap.last4
        keyAdded = snap.added
        keyState = when {
            !snap.hasKey -> if (d.oauthManager.accountFlow.value.hasApiKey) KeyState.Unknown else KeyState.None
            snap.balanceResult == null -> KeyState.Unknown
            else -> snap.balanceResult.first
        }
        if (snap.lost) toast.show(context.getString(R.string.key_lost_reenter))
        balance = snap.balanceResult?.second
    }
    val usageDayTick = rememberDayBoundaryTick()
    var usageBreakdowns by remember { mutableStateOf<Map<UsageLedger.Period, UsageLedger.Breakdown>>(emptyMap()) }
    LaunchedEffect(usageDayTick) {
        UsageLedger.changes.collect {
            val (snap, allPeriods) = withContext(Dispatchers.IO) {
                UsageLedger.peek(context) to UsageLedger.peekAllBreakdowns(context)
            }
            usage = snap
            usageBreakdowns = allPeriods
        }
    }
    val hostJobs by d.repository.tasks.jobsFlow.collectAsState()
    val hostSessions by d.repository.getSessions(hostId).collectAsState(initial = emptyList())
    val expensesUi = remember(usageBreakdowns, hostSessions) {
        buildExpensesUi(context, usageBreakdowns, hostSessions)
    }
    val runningHostJobs = remember(hostJobs) { buildRunningHostJobs(hostJobs) }
    val toolEntries = ToolCallLog.entries
    val recentToolCalls = remember(toolEntries) { buildRecentToolCalls(toolEntries) }
    val money = { v: Double -> balance?.let { String.format(Locale.getDefault(), "%.2f %s", v, it.second) } }

    // Провайдеры Host: свой ключ DeepSeek и OpenAI-совместимые.
    val providers = d.modelProviders.list(d.officialNamespaces)
    LaunchedEffect(hostId) {
        d.modelProviders.refresh(hostId)
        HostPermissionPreset.refresh()
        HostTheme.refresh()
    }
    val directModels by androidx.compose.runtime.produceState(emptyList<com.dsh.core.protocol.DirectLlmProfile>(), tick) {
        value = withContext(Dispatchers.IO) { DirectProfileResolver.availableDirectModels() }
    }
    val directModelNames = remember(directModels) { directModels.map { it.displayName } }
    val effectiveAvailableModels = remember(d.availableModels, directModelNames) {
        if (d.availableModels.isNotEmpty()) d.availableModels else directModelNames
    }
    val modelCatalog by d.repository.hostSettings.modelCatalogFlow.collectAsState()
    val subagentModelIds = remember(modelCatalog, providers, directModels) {
        (modelCatalog.groups.flatMap { grp -> grp.models.map { it.id } } +
            providers.flatMap { it.models } +
            directModels.map { it.modelId })
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }
    val custom = providers.filter { it.configured && !isDeepSeek(it) }
    val effectiveCustomProviders by androidx.compose.runtime.produceState<List<ProviderRow>>(emptyList(), tick, custom) {
        value = withContext(Dispatchers.IO) {
            val mapped = custom.map { p ->
                val rawLast4 = ApiKeyVault.last4(p.keyRef)
                val isPlaceholderLocal = (p.id == "ollama-local" && rawLast4 == "lama") ||
                    (p.id == "lmstudio-local" && rawLast4 == "udio")
                val last4 = rawLast4?.takeUnless { isPlaceholderLocal }
                ProviderRow(
                    p.id, p.name,
                    last4?.let { context.getString(R.string.settings_key_dots, it) }
                        ?: p.baseUrl.removePrefix("https://").removePrefix("http://"),
                    if (p.keyConfigured) true else null, last4 = last4, models = p.models.size.takeIf { it > 0 }, catalog = ProviderCatalog.spec(p.id) != null,
                )
            }
            val existingIds = mapped.mapTo(HashSet()) { it.id }
            mapped + buildDirectOnlyProviderRows(context, custom).filter { it.id !in existingIds }
        }
    }
    val memory by com.dsh.core.data.AgentMemory.state.collectAsState()
    val memProject by com.dsh.core.data.AgentMemory.project.collectAsState()

    // Пределы агента, инструкции, GitHub, MCP, субагенты, хуки, навыки, LSP — все чтения на Dispatchers.IO.
    var limits by remember { mutableStateOf<List<com.dsh.core.data.AgentLimitValue>>(emptyList()) }
    var webSearch by remember { mutableStateOf<com.dsh.core.data.WebSearchState?>(null) }
    var instTick by remember { mutableIntStateOf(0) }
    var ghTick by remember { mutableIntStateOf(0) }
    val ghInfo by androidx.compose.runtime.produceState<Pair<String?, Long?>>(null to null, ghTick) {
        value = withContext(Dispatchers.IO) { GitHubAccount.login(context) to GitHubAccount.signedAt(context) }
    }
    var instFiles by remember { mutableStateOf<List<com.dsh.feature.settings.logic.InstructionFile>>(emptyList()) }
    LaunchedEffect(instTick, d.activeProjectDir) {
        instFiles = withContext(Dispatchers.IO) { com.dsh.feature.settings.logic.AgentInstructions.files(d.layout.dshHomeDir, d.activeProjectDir) }
    }
    var limitsTick by remember { mutableIntStateOf(0) }
    val mcpServers = remember { com.dsh.runtime.host.McpServers(d.layout) }
    val mcpSyncQueue = remember { com.dsh.runtime.host.McpSecretSyncQueue(d.layout) }
    val mcpProjectTrust = remember { com.dsh.runtime.host.McpProjectTrust(d.layout) }
    val oauthSavedTick by app.mcpOAuthSavedTick.collectAsState()
    var mcpTick by remember { mutableIntStateOf(0) }
    val mcpList by androidx.compose.runtime.produceState<List<com.dsh.runtime.host.McpServers.Server>>(emptyList(), mcpTick, oauthSavedTick) {
        value = withContext(Dispatchers.IO) { mcpServers.list() }
    }
    val mcpRestartNeeded by androidx.compose.runtime.produceState(false, mcpTick, oauthSavedTick, status?.phase, status?.pid) {
        value = withContext(Dispatchers.IO) { mcpServers.restartNeeded() }
    }
    val projectMcp by androidx.compose.runtime.produceState<com.dsh.core.model.McpProjectReloadInfo?>(null, mcpTick, d.activeProjectDir) {
        value = withContext(Dispatchers.IO) { mcpProjectTrust.inspectProject(d.activeProjectDir) }
    }
    val pendingSecretSyncs by androidx.compose.runtime.produceState(0, mcpTick, oauthSavedTick, status?.phase, status?.pid) {
        value = withContext(Dispatchers.IO) { mcpSyncQueue.list().size }
    }
    var subagentsTick by remember { mutableIntStateOf(0) }
    val subagentsUi by androidx.compose.runtime.produceState(
        com.dsh.feature.settings.ui.SubagentsUi(projectName = d.activeProjectDir.name, availableModels = subagentModelIds),
        subagentsTick,
        d.activeProjectDir,
        subagentModelIds,
    ) {
        value = withContext(Dispatchers.IO) { loadSubagentsUi(d.layout.dshHomeDir, d.activeProjectDir, subagentModelIds) }
    }
    val hooksProjectTrust = remember { com.dsh.runtime.host.HooksProjectTrust(d.layout) }
    val hooksRuntime = remember { com.dsh.runtime.host.HooksRuntime(d.layout, hooksProjectTrust) }
    var hooksTick by remember { mutableIntStateOf(0) }
    val hooksUi by androidx.compose.runtime.produceState(
        com.dsh.feature.settings.ui.HooksUi(projectName = d.activeProjectDir.name),
        hooksTick,
        d.activeProjectDir,
        status?.phase,
        status?.pid,
    ) {
        value = withContext(Dispatchers.IO) { loadHooksUi(d.layout.dshHomeDir, d.activeProjectDir, hooksProjectTrust, hooksRuntime) }
    }
    var skillsTick by remember { mutableIntStateOf(0) }
    val skillsUi by androidx.compose.runtime.produceState(com.dsh.feature.settings.ui.SkillsUi(projectName = d.activeProjectDir.name), skillsTick, d.activeProjectDir) {
        value = withContext(Dispatchers.IO) { loadSkillsUi(d.layout.dshHomeDir, d.activeProjectDir) }
    }
    val lspServers = remember { com.dsh.runtime.host.LspServers(d.layout) }
    val installingLspIds by app.lspServerInstaller.installingIdsFlow.collectAsState()
    var lspTick by remember { mutableIntStateOf(0) }
    val lspBaseUi by androidx.compose.runtime.produceState(com.dsh.feature.settings.ui.LspUi(), lspTick, status?.phase, status?.pid) {
        value = withContext(Dispatchers.IO) { loadLspBaseUi(lspServers, app.lspServerInstaller.isRootfsReady()) }
    }
    val lspUi = remember(lspBaseUi, installingLspIds, DshUserPrefs.lspAutoFeedErrors) {
        lspBaseUi.copy(
            servers = lspBaseUi.servers.map { it.copy(installing = it.id in installingLspIds) },
            autoFeedErrors = DshUserPrefs.lspAutoFeedErrors,
        )
    }
    var sshTick by remember { mutableIntStateOf(0) }
    val sshTunnels by app.sshPortForwarder.tunnelsFlow.collectAsState()
    val sshKeysByHost by androidx.compose.runtime.produceState<Map<String, com.dsh.feature.settings.ui.SshKeyUi>>(
        emptyMap(),
        sshTick,
        hostRegistryState.hosts,
    ) {
        value = withContext(Dispatchers.IO) {
            app.sshKeyManager.listKeys().associate { meta ->
                meta.hostId to com.dsh.feature.settings.ui.SshKeyUi(
                    publicKey = meta.publicKey,
                    fingerprintSha256 = meta.fingerprintSha256,
                    comment = meta.comment,
                    createdAt = meta.createdAt,
                )
            }
        }
    }
    val remoteTokenLast4 by androidx.compose.runtime.produceState<Map<String, String?>>(emptyMap(), hostRegistryState.hosts, tick) {
        value = withContext(Dispatchers.IO) { hostRegistryState.hosts.associate { it.id to app.remoteHostRegistry.tokenLast4(it.id) } }
    }
    val pluginRows by d.repository.plugins.pluginRowsFlow.collectAsState()
    val isRemoteNonSsh = hostRegistryState.hosts.firstOrNull { it.id == hostId }
        ?.let { it.transport != com.dsh.core.model.RemoteHostTransport.SSH } == true
    val localHostRunning = status?.phase == RuntimePhase.RUNNING
    val activeHostUp = if (isRemoteNonSsh) !d.runtimeUi.hostAuthFailed else localHostRunning
    LaunchedEffect(hostId, activeHostUp, limitsTick) {
        val read = if (activeHostUp) runSuspendCatching { d.repository.hostSettings.agentSettings(hostId) }.getOrNull() else null
        limits = read?.first.orEmpty()
        webSearch = read?.second
    }

    // Локальный Host: время работы, память и процессор (независимо от активного удалённого хоста).
    var runningSince by remember { mutableLongStateOf(0L) }
    var mcpChecksCompleted by remember { mutableStateOf(false) }
    LaunchedEffect(hostId, activeHostUp, runningSince, mcpTick) {
        mcpChecksCompleted = false
        if (!activeHostUp) return@LaunchedEffect
        repeat(12) { runSuspendCatching { d.repository.plugins.refreshPluginInventory(hostId) }; delay(2500) }
        mcpChecksCompleted = true
    }
    LaunchedEffect(localHostRunning) { runningSince = if (localHostRunning) (status?.updatedAtMillis?.takeIf { it > 0 } ?: System.currentTimeMillis()) else 0L }
    val stats = remember { HostStats() }
    var mem by remember { mutableStateOf<Long?>(null) }
    var cpu by remember { mutableStateOf<Int?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(status?.pid, localHostRunning, currentPage == StPage.Host) {
        if (!localHostRunning) { mem = null; cpu = null; return@LaunchedEffect }
        if (currentPage != StPage.Host) return@LaunchedEffect
        val pid = status?.pid ?: return@LaunchedEffect
        while (localHostRunning) {
            withContext(Dispatchers.IO) { stats.sample(pid) }?.let { mem = it.rssBytes; cpu = it.cpuPercent }
            now = System.currentTimeMillis()
            delay(3_000)
        }
    }
    val totalRam by androidx.compose.runtime.produceState(1L) {
        value = withContext(Dispatchers.IO) {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.totalMem.coerceAtLeast(1L)
        }
    }
    var storage by remember { mutableStateOf<StorageUsage?>(null) }
    LaunchedEffect(tick, currentPage == StPage.Storage) {
        if (currentPage != StPage.Storage) return@LaunchedEffect
        storage = withContext(Dispatchers.IO) { StorageScanner.scan(context, d.layout.rootfsDir, d.workspace, d.layout.logsDir, java.io.File(d.layout.runtimeMetaDir, "checkpoints")) }
    }

    var sharedWs by remember { mutableStateOf(false) }
    var awaitingSharedAccess by remember { mutableStateOf(false) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME && awaitingSharedAccess) {
                awaitingSharedAccess = false
                if (StorageAccess.sharedAccessGranted(context)) {
                    StorageAccess.chooseSharedWorkspace(context)
                    sharedWs = true
                    d.onWorkspaceChanged()
                } else {
                    android.widget.Toast.makeText(context, context.getString(R.string.shared_access_missing), android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    var clipboard by remember { mutableStateOf(false) }
    var thirdPartyPlugins by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val (wsShared, clipAllowed, pluginsAllowed) = withContext(Dispatchers.IO) {
            Triple(!StorageAccess.usesPrivateWorkspace(context), BridgePolicy.isClipboardReadAllowed(context), BridgePolicy.isThirdPartyPluginsAllowed(context))
        }
        sharedWs = wsShared
        clipboard = clipAllowed
        thirdPartyPlugins = pluginsAllowed
    }
    val networkChanges by AgentNetworkPolicy.changes.collectAsState()
    val networkBlocked by AgentNetworkPolicy.recentBlocked.collectAsState()
    val networkFull = remember(networkChanges) { AgentNetworkPolicy.isFullAccess() }
    val networkAllowed = remember(networkChanges) { AgentNetworkPolicy.userHosts().sorted() }
    val (language, setLanguage) = rememberAppLanguage(d.repository, hostId, scope)
    val update by UpdateCenter.update.collectAsState()
    val appMeta by androidx.compose.runtime.produceState("" to 0L) {
        value = withContext(Dispatchers.IO) {
            val ver = UpdateCenter.currentVersion(context)
            val build = runCatching { androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(context.packageManager.getPackageInfo(context.packageName, 0)) }.getOrDefault(0L)
            ver to build
        }
    }

    val reasoningLevels = com.dsh.feature.chat.ReasoningLevel.entries
    val reasoningLabels = reasoningLevels.map { context.getString(it.labelResId) }
    val reasoningIndex = reasoningLevels.indexOfFirst { it.name == settings.defaultReasoningLevel }.coerceAtLeast(0)

    val backupRestore = rememberSettingsBackupRestoreLauncher(
        context = context,
        scope = scope,
        backup = d.backup,
        runtimeManager = d.runtimeManager,
        workspace = d.workspace,
        showToast = { toast.show(it) },
        onRestored = {
            tick++; limitsTick++; instTick++; mcpTick++; subagentsTick++; hooksTick++; skillsTick++; lspTick++; sshTick++
            app.applicationScope.launch {
                runSuspendCatching { d.modelProviders.refresh(hostId) }
                runSuspendCatching { d.repository.hostSettings.refreshModelCatalog(hostId) }
            }
        },
    )

    val rootfs = remember(d.runtimeUi.installedRootfsVersion) { com.dsh.runtime.host.RootfsVersion.parse(d.runtimeUi.installedRootfsVersion) }
    val rootfsUpdated by androidx.compose.runtime.produceState<String?>(null, tick) {
        value = withContext(Dispatchers.IO) { d.layout.rootfsDir.resolve("etc/os-release").takeIf { it.exists() }?.lastModified() }?.let { shortDate(it) }
    }
    val distro by androidx.compose.runtime.produceState<String?>(null, tick) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                d.layout.rootfsDir.resolve("etc/os-release").readLines().firstOrNull { it.startsWith("PRETTY_NAME=") }
                    ?.substringAfter('=')?.trim('"')?.substringBefore(" GNU/Linux")?.replace(" (", "|")?.substringBefore('|')
            }.getOrNull()
        }
    }

    val autoDefault = automationDefault(d.automationModel, settings, modelCatalog)
    val autoModelDisplay = autoDefault.first.ifBlank { effectiveAvailableModels.firstOrNull().orEmpty() }
    val ui = SettingsUi(
        exportBusy = exportState.busy,
        restoreBusy = backupRestore.busy,
        appVersion = appMeta.first,
        appBuild = appMeta.second,
        hostVersion = rootfs?.dsh,
        sdkVersion = rootfs?.bridge?.let { "bridge $it" },
        distro = distro,
        androidVersion = "Android ${android.os.Build.VERSION.RELEASE}",
        sourceRevision = BuildConfig.SOURCE_REVISION,
        accountName = d.oauthManager.accountFlow.collectAsState().value.profile?.name,
        keyState = keyState,
        keyLast4 = keyLast4,
        keyAdded = keyAdded,
        balance = balance?.let { money(it.first) },
        today = usage.todayCost.display(),
        monthSpent = usage.monthCost.display(),
        usageTokens = context.getString(R.string.usage_tokens, usage.month),
        usageIncomplete = usage.monthCost.unknown > 0,
        monthSpentFraction = 0f,
        balanceDays = null,
        customProviders = effectiveCustomProviders,
        defaultModel = settings.defaultModel.ifBlank { effectiveAvailableModels.firstOrNull().orEmpty() },
        reasoning = reasoningLabels.getOrElse(reasoningIndex) { "" },
        automationModel = listOf(autoModelDisplay, reasoningLabels.getOrElse(autoDefault.second) { "" }).filter { it.isNotBlank() }.joinToString(" · "),
        models = effectiveAvailableModels,
        reasoningLevels = reasoningLabels,
        reasoningIndex = reasoningIndex,
        autoModelName = autoModelDisplay,
        autoReasoningIndex = autoDefault.second,
        pluginsOn = d.pluginsOn,
        automationsOn = d.automationsOn,
        autoApprove = approveState(hostId),
        clipboard = clipboard,
        thirdPartyPlugins = thirdPartyPlugins,
        networkFull = networkFull,
        networkBlocked = networkBlocked,
        networkAllowed = networkAllowed,
        workspaceShared = sharedWs,
        limits = limits,
        webSearch = webSearch,
        mcp = mcpUi(mcpList, pluginRows, hostUp = activeHostUp, restartNeeded = mcpRestartNeeded, settled = mcpChecksCompleted, projectMcp = projectMcp, pendingSecretSyncs = pendingSecretSyncs),
        lsp = lspUi,
        subagents = subagentsUi,
        hooks = hooksUi,
        skills = skillsUi,
        memory = buildMemoryUi(memory, memProject),
        github = com.dsh.feature.settings.ui.GitHubUi(
            login = ghInfo.first,
            signedAt = ghInfo.second?.let { java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).toLocalDate().format(DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())) },
        ),
        instructions = buildInstructionRows(context, instFiles, d.activeProjectDir.name),
        theme = HostTheme.preference,
        language = language.takeIf { it in setOf("ru", "en") } ?: if (Locale.getDefault().language == "ru") "ru" else "en",
        codeSize = DshUserPrefs.codeSize,
        haptics = DshUserPrefs.haptics,
        showCodingView = settings.showCodingView,
        textScalePercent = DshUserPrefs.textScalePercent,
        highContrast = DshUserPrefs.highContrast,
        reducedMotion = DshUserPrefs.reducedMotion,
        announceSummaries = DshUserPrefs.announceSummaries,
        developerMode = DshUserPrefs.developerMode,
        directSearchProvider = settings.directSearchProvider,
        directSearchCustomUrl = settings.directSearchCustomUrl,
        imageGenProvider = settings.imageGenProvider,
        expenses = expensesUi,
        activeProjectName = d.activeProjectDir.name,
        toolLogCount = toolEntries.size,
        recentToolCalls = recentToolCalls,
        hostRunning = localHostRunning,
        hostStopReason = when (status?.stopReason) {
            com.dsh.runtime.host.HostStopReason.IDLE -> context.getString(R.string.settings_host_stop_idle)
            com.dsh.runtime.host.HostStopReason.UI_CLOSED -> context.getString(R.string.settings_host_stop_ui_closed)
            com.dsh.runtime.host.HostStopReason.TASKS_FINISHED -> context.getString(R.string.settings_host_stop_tasks_finished)
            com.dsh.runtime.host.HostStopReason.USER -> context.getString(R.string.settings_host_stop_user)
            else -> null
        },
        hostUptime = if (localHostRunning && runningSince > 0) uptime(context, now - runningSince) else null,
        hostMemory = mem?.let { com.dsh.feature.settings.ui.formatBytes(it, context.resources.getStringArray(com.dsh.feature.settings.R.array.st_units)) },
        hostMemoryFraction = mem?.let { (it.toDouble() / totalRam).toFloat() } ?: 0f,
        hostCpu = cpu,
        sleepMinutes = settings.idleStopMinutes,
        keepBg = settings.keepAliveOnTask,
        activeHostId = hostId,
        remotes = buildRemoteHostRows(
            context = context,
            hostId = hostId,
            hosts = hostRegistryState.hosts,
            hostAuthFailed = d.runtimeUi.hostAuthFailed,
            remoteTokenLast4 = remoteTokenLast4,
            sshKeysByHost = sshKeysByHost,
            sshTunnels = sshTunnels,
        ),
        remoteHostsSupported = true,
        runningHostJobs = runningHostJobs,
        allowLanLocalModels = DshUserPrefs.allowLanLocalModels,
        rootfsUpdated = rootfsUpdated,
        storage = storage,
        biometricAvailable = BiometricLock.isAvailable,
        biometric = DshUserPrefs.biometric,
        trusted = d.trustedNative,
        notifDone = settings.notifyOnTurnComplete,
        notifAsk = DshUserPrefs.notifAsk,
        notifAuto = DshUserPrefs.notifAuto,
        updateAvailable = update?.tag?.takeIf { UpdateCenter.hasUpdate(context) },
    )

    fun saveSettings(transform: (com.dsh.core.model.AppSettings) -> com.dsh.core.model.AppSettings) {
        d.ui.currentAppSettings = transform(d.ui.currentAppSettings)
        scope.launch { d.settingsRepository.updateSettings(transform) }
    }

    val actions = buildSettingsActions(
        context = context,
        d = d,
        reasoningLevels = reasoningLevels,
        saveSettings = { saveSettings(it) },
        setLanguageTag = setLanguage,
        agent = SettingsAgentActions(
            context = context, d = d, hostId = hostId, toast = toast,
            providers = { providers }, currentMemory = { memory }, currentMemProject = { memProject },
            currentWebSearch = { webSearch }, currentInstFiles = { instFiles },
            onKeyTick = { tick++ },
            onKeyDeleted = { balance = null; keyState = KeyState.None; tick++ },
            onLimitsTick = { limitsTick++ }, onGhTick = { ghTick++ }, onInstTick = { instTick++ },
            onSubagentsTick = { subagentsTick++ }, onHooksTick = { hooksTick++ }, onSkillsTick = { skillsTick++ },
        ),
        mcp = SettingsMcpActions(
            d = d, hostId = hostId, mcpServers = mcpServers, mcpSyncQueue = mcpSyncQueue,
            mcpProjectTrust = mcpProjectTrust, lspServers = lspServers, lspInstaller = app.lspServerInstaller,
            currentMcpList = { mcpList }, onMcpChanged = { mcpTick++ }, onLspChanged = { lspTick++ },
        ),
        host = SettingsHostActions(
            context = context, app = app, d = d, scope = scope, exportController = exportController,
            saveSettings = { saveSettings(it) }, onRunningSinceUpdated = { runningSince = it },
            onStorageCleaned = { tick++ },
            onRestoreRequested = backupRestore.launch,
            onAwaitingSharedAccess = {
                awaitingSharedAccess = true
                toast.show(context.getString(com.dsh.feature.settings.R.string.st_ws_shared_toast))
            },
            onSharedWorkspaceChanged = { sharedWs = it },
            onClipboardChanged = { clipboard = it },
            onThirdPartyPluginsChanged = { thirdPartyPlugins = it },
            currentUpdateUrl = { update?.htmlUrl },
            onSshChanged = { sshTick++ },
        ),
    )

    LaunchedEffect(initialPage, initialInstructionScope) {
        if (initialPage != null) {
            d.ui.settingsInitialSection = null
        }
        if (initialInstructionScope != null) {
            d.ui.settingsInitialInstructionScope = null
        }
    }
    SettingsHomeScreen(
        ui, onClose = d.onClose, actions = actions, initialPage = initialPage ?: StPage.Root, toast = toast,
        markdown = { text -> com.dsh.feature.chat.MarkdownMessageText(text) },
        onPageChanged = { currentPage = it },
        initialInstructionScope = initialInstructionScope,
    )
}

private data class DeepSeekVaultSnap(
    val hasKey: Boolean,
    val lost: Boolean,
    val last4: String?,
    val added: String?,
    val balanceResult: Pair<KeyState, Pair<Double, String>?>?,
)
