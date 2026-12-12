package com.dsh

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import com.dsh.feature.settings.ui.KeyState
import com.dsh.feature.settings.ui.ProviderRow
import com.dsh.feature.settings.ui.RemoteHostRow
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
internal fun DshSettingsRoute(d: SettingsDeps, status: RuntimeStatus?, initialPage: StPage?) {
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

    // Ключ, баланс и расход.
    var keyState by remember { mutableStateOf(if (ApiKeyVault.has(DEEPSEEK_VAULT_REF)) KeyState.Unknown else KeyState.None) }
    var balance by remember { mutableStateOf<Pair<Double, String>?>(null) }
    var usage by remember { mutableStateOf(com.dsh.feature.settings.logic.UsageLedger.Summary(0, 0)) }
    LaunchedEffect(tick) {
        val result = ApiKeyVault.use(DEEPSEEK_VAULT_REF) { key -> fetchDeepSeekBalance(key) }
        keyState = when {
            !ApiKeyVault.has(DEEPSEEK_VAULT_REF) -> if (d.oauthManager.accountFlow.value.hasApiKey) KeyState.Unknown else KeyState.None
            result == null -> KeyState.Unknown
            else -> result.first
        }
        if (ApiKeyVault.lost(DEEPSEEK_VAULT_REF)) toast.show(context.getString(R.string.key_lost_reenter))
        balance = result?.second
    }
    LaunchedEffect(Unit) {
        com.dsh.feature.settings.logic.UsageLedger.changes.collect {
            usage = withContext(Dispatchers.IO) { com.dsh.feature.settings.logic.UsageLedger.peek(context) }
        }
    }
    val money = { v: Double -> balance?.let { String.format(Locale.getDefault(), "%.2f %s", v, it.second) } }

    // Провайдеры Host: свой ключ DeepSeek и OpenAI-совместимые.
    val providers = d.modelProviders.list(d.officialNamespaces)
    LaunchedEffect(hostId) {
        d.modelProviders.refresh(hostId)
        HostPermissionPreset.refresh()
        HostTheme.refresh()
    }
    val directModelNames = remember(tick) { DirectProfileResolver.availableDirectModels().map { it.displayName } }
    val effectiveAvailableModels = remember(d.availableModels, directModelNames) {
        if (d.availableModels.isNotEmpty()) d.availableModels else directModelNames
    }
    val modelCatalog by d.repository.hostSettings.modelCatalogFlow.collectAsState()
    val subagentModelIds = remember(modelCatalog, providers, tick) {
        (modelCatalog.groups.flatMap { grp -> grp.models.map { it.id } } +
            providers.flatMap { it.models } +
            DirectProfileResolver.availableDirectModels().map { it.modelId })
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }
    val custom = providers.filter { it.configured && !isDeepSeek(it) }
    val vaultFallbackProviders = remember(tick, custom) {
        buildDirectOnlyProviderRows(context, custom)
    }
    val effectiveCustomProviders = remember(custom, vaultFallbackProviders) {
        val mapped = custom.map { p ->
            val last4 = ApiKeyVault.last4(p.keyRef)
            ProviderRow(
                p.id, p.name, last4?.let { context.getString(R.string.settings_key_dots, it) } ?: p.baseUrl.removePrefix("https://"),
                if (p.keyConfigured) true else null, last4 = last4, models = p.models.size.takeIf { it > 0 }, catalog = ProviderCatalog.spec(p.id) != null,
            )
        }
        val existingIds = mapped.mapTo(HashSet()) { it.id }
        mapped + vaultFallbackProviders.filter { it.id !in existingIds }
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
        value = withContext(Dispatchers.IO) {
            val rows = com.dsh.feature.settings.logic.SubagentsStore.list(d.layout.dshHomeDir, d.activeProjectDir).map {
                com.dsh.feature.settings.ui.SubagentRow(
                    id = it.id,
                    scope = it.scope,
                    name = it.name,
                    description = it.description,
                    tools = it.tools,
                    disallowedTools = it.disallowedTools,
                    prompt = it.prompt,
                    fileName = it.fileName,
                    extraFrontmatter = it.extraFrontmatter,
                    model = it.model,
                )
            }
            com.dsh.feature.settings.ui.SubagentsUi(
                projectName = d.activeProjectDir.name,
                items = rows,
                availableModels = subagentModelIds,
            )
        }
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
        value = withContext(Dispatchers.IO) {
            val globalRules = com.dsh.feature.settings.logic.HooksStore.readScope(d.layout.dshHomeDir, d.activeProjectDir, com.dsh.feature.settings.logic.ConfigScope.GLOBAL)
            val projRules = com.dsh.feature.settings.logic.HooksStore.readScope(d.layout.dshHomeDir, d.activeProjectDir, com.dsh.feature.settings.logic.ConfigScope.PROJECT)
            val rows = projRules.mapIndexed { idx, r -> com.dsh.feature.settings.ui.HookRow(idx, r.event, r.scope, r.matcher, r.command, r.timeoutSeconds) } +
                globalRules.mapIndexed { idx, r -> com.dsh.feature.settings.ui.HookRow(idx, r.event, r.scope, r.matcher, r.command, r.timeoutSeconds) }
            val projTrust = hooksProjectTrust.inspectProject(d.activeProjectDir)
                ?.takeIf { it.commandCount > 0 }
                ?.let {
                    com.dsh.feature.settings.ui.ProjectHooksTrustUi(
                        sha256 = it.sha256,
                        trusted = it.trusted,
                        commandCount = it.commandCount,
                        previewCommands = it.previewCommands,
                    )
                }
            com.dsh.feature.settings.ui.HooksUi(
                projectName = d.activeProjectDir.name,
                rules = rows,
                projectTrust = projTrust,
                restartNeeded = hooksRuntime.restartNeeded(d.activeProjectDir),
            )
        }
    }
    var skillsTick by remember { mutableIntStateOf(0) }
    val skillsUi by androidx.compose.runtime.produceState(com.dsh.feature.settings.ui.SkillsUi(projectName = d.activeProjectDir.name), skillsTick, d.activeProjectDir) {
        value = withContext(Dispatchers.IO) {
            val rows = com.dsh.feature.settings.logic.SkillsStore.list(d.layout.dshHomeDir, d.activeProjectDir).map {
                com.dsh.feature.settings.ui.SkillRow(it.id, it.scope, it.name, it.description, it.whenToUse, it.modelInvocable, it.body)
            }
            com.dsh.feature.settings.ui.SkillsUi(projectName = d.activeProjectDir.name, items = rows)
        }
    }
    val lspServers = remember { com.dsh.runtime.host.LspServers(d.layout) }
    val installingLspIds by app.lspServerInstaller.installingIdsFlow.collectAsState()
    var lspTick by remember { mutableIntStateOf(0) }
    val lspBaseUi by androidx.compose.runtime.produceState(com.dsh.feature.settings.ui.LspUi(), lspTick, status?.phase, status?.pid) {
        value = withContext(Dispatchers.IO) {
            val rows = lspServers.list().map { s ->
                com.dsh.feature.settings.ui.LspRow(
                    id = s.id, name = s.name, command = s.command, args = s.args,
                    extensions = s.extensions, enabled = s.enabled,
                    installed = lspServers.isCommandInstalled(s.command), builtin = s.builtin,
                    installable = com.dsh.runtime.host.LspServerInstaller.isInstallable(s.id),
                )
            }
            com.dsh.feature.settings.ui.LspUi(
                servers = rows,
                restartNeeded = lspServers.restartNeeded(),
                rootfsReady = app.lspServerInstaller.isRootfsReady(),
            )
        }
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
    val pluginRows by d.repository.plugins.pluginRowsFlow.collectAsState()
    val hostUp = status?.phase == RuntimePhase.RUNNING
    LaunchedEffect(hostId, hostUp, limitsTick) {
        val read = if (hostUp) runSuspendCatching { d.repository.hostSettings.agentSettings(hostId) }.getOrNull() else null
        limits = read?.first.orEmpty()
        webSearch = read?.second
    }

    // Host: время работы, память и процессор.
    val running = status?.phase == RuntimePhase.RUNNING
    var runningSince by remember { mutableLongStateOf(0L) }
    var mcpChecksCompleted by remember { mutableStateOf(false) }
    LaunchedEffect(hostId, running, runningSince, mcpTick) {
        mcpChecksCompleted = false
        if (!running) return@LaunchedEffect
        repeat(12) { runSuspendCatching { d.repository.plugins.refreshPluginInventory(hostId) }; delay(2500) }
        mcpChecksCompleted = true
    }
    LaunchedEffect(running) { runningSince = if (running) (status?.updatedAtMillis?.takeIf { it > 0 } ?: System.currentTimeMillis()) else 0L }
    val stats = remember { HostStats() }
    var mem by remember { mutableStateOf<Long?>(null) }
    var cpu by remember { mutableStateOf<Int?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(status?.pid, running, currentPage == StPage.Host) {
        if (currentPage != StPage.Host) return@LaunchedEffect
        val pid = status?.pid ?: return@LaunchedEffect
        while (running) {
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

    var restorePlan by remember { mutableStateOf<com.dsh.runtime.host.RestorePlan?>(null) }
    val restoreLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            withContext(Dispatchers.IO) {
                runSuspendCatching { context.contentResolver.openInputStream(uri)!!.use { d.backup.prepareRestore(it).getOrThrow() } }
            }.onSuccess { restorePlan = it }.onFailure { toast.show(context.getString(R.string.settings_restore_failed)) }
        }
    }
    restorePlan?.let { plan ->
        RestoreConfirmDialog(
            plan = plan,
            onCancel = { restorePlan = null; d.backup.discardRestore(plan) },
            onConfirm = {
                restorePlan = null
                scope.launch {
                    runSuspendCatching { d.runtimeManager.stop() }
                    val r = d.backup.applyRestore(plan)
                    runSuspendCatching { d.runtimeManager.start(d.workspace.absolutePath) }
                    toast.show(r.fold({ context.getString(R.string.settings_restore_done, it) }, { context.getString(R.string.settings_restore_apply_failed) }))
                }
            },
        )
    }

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

    val ui = SettingsUi(
        exportBusy = exportState.busy,
        appVersion = appMeta.first,
        appBuild = appMeta.second,
        hostVersion = rootfs?.dsh,
        sdkVersion = rootfs?.bridge?.let { "bridge $it" },
        distro = distro,
        androidVersion = "Android ${android.os.Build.VERSION.RELEASE}",
        sourceRevision = BuildConfig.SOURCE_REVISION,
        accountName = d.oauthManager.accountFlow.collectAsState().value.profile?.name,
        keyState = keyState,
        keyLast4 = ApiKeyVault.last4(DEEPSEEK_VAULT_REF),
        keyAdded = ApiKeyVault.addedAt(DEEPSEEK_VAULT_REF)?.let { shortDate(it) },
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
        automationModel = d.automationModel.let { (m, r) -> listOf(m.ifBlank { effectiveAvailableModels.firstOrNull().orEmpty() }, reasoningLabels.getOrElse(r) { "" }).filter { it.isNotBlank() }.joinToString(" · ") },
        models = effectiveAvailableModels,
        reasoningLevels = reasoningLabels,
        reasoningIndex = reasoningIndex,
        autoModelName = automationDefault(d.automationModel, settings, d.repository.hostSettings.modelCatalogFlow.collectAsState().value).first,
        autoReasoningIndex = d.automationModel.second,
        pluginsOn = d.pluginsOn,
        automationsOn = d.automationsOn,
        autoApprove = approveState(),
        clipboard = clipboard,
        thirdPartyPlugins = thirdPartyPlugins,
        networkFull = networkFull,
        networkBlocked = networkBlocked,
        networkAllowed = networkAllowed,
        workspaceShared = sharedWs,
        limits = limits,
        webSearch = webSearch,
        mcp = mcpUi(mcpList, pluginRows, hostUp = hostUp, restartNeeded = mcpRestartNeeded, settled = mcpChecksCompleted, projectMcp = projectMcp, pendingSecretSyncs = pendingSecretSyncs),
        lsp = lspUi,
        subagents = subagentsUi,
        hooks = hooksUi,
        skills = skillsUi,
        memory = com.dsh.feature.settings.ui.MemoryUi(
            on = memory.on, auto = memory.auto, projectName = memProject?.let { java.io.File(it).name },
            rows = memory.facts.map { com.dsh.feature.settings.ui.MemoryRow(it.id, it.text, shortDate(it.addedAt), it.fromChat, it.project?.let { p -> java.io.File(p).name }, here = it.project != null && it.project == memProject) },
        ),
        github = com.dsh.feature.settings.ui.GitHubUi(
            login = ghInfo.first,
            signedAt = ghInfo.second?.let { java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).toLocalDate().format(DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())) },
        ),
        instructions = instFiles.map { f ->
            com.dsh.feature.settings.ui.InstructionRow(
                f.scope, f.file.name,
                when (f.scope) {
                    com.dsh.feature.settings.logic.InstructionScope.GLOBAL -> "~/.dsh/${f.file.name}"
                    com.dsh.feature.settings.logic.InstructionScope.PROJECT -> "${d.activeProjectDir.name}/${f.file.name}"
                    com.dsh.feature.settings.logic.InstructionScope.LOCAL -> context.getString(com.dsh.feature.settings.R.string.st_inst_local_path, f.file.name)
                },
                f.bytes,
            )
        },
        theme = HostTheme.preference,
        language = language.takeIf { it in setOf("ru", "en") } ?: Locale.getDefault().language,
        codeSize = DshUserPrefs.codeSize,
        haptics = DshUserPrefs.haptics,
        showCodingView = settings.showCodingView,
        directSearchProvider = settings.directSearchProvider,
        directSearchCustomUrl = settings.directSearchCustomUrl,
        imageGenProvider = settings.imageGenProvider,
        hostRunning = running,
        hostStopReason = when (status?.stopReason) {
            com.dsh.runtime.host.HostStopReason.IDLE -> com.dsh.core.model.Tr.t("Sleeping after inactivity", "Спит после простоя")
            com.dsh.runtime.host.HostStopReason.UI_CLOSED -> com.dsh.core.model.Tr.t("Stopped after closing the app", "Остановлен после закрытия приложения")
            com.dsh.runtime.host.HostStopReason.TASKS_FINISHED -> com.dsh.core.model.Tr.t("Background tasks finished", "Фоновые задачи завершены")
            com.dsh.runtime.host.HostStopReason.USER -> com.dsh.core.model.Tr.t("Stopped by you", "Остановлен вами")
            else -> null
        },
        hostUptime = if (running && runningSince > 0) uptime(context, now - runningSince) else null,
        hostMemory = mem?.let { com.dsh.feature.settings.ui.formatBytes(it, context.resources.getStringArray(com.dsh.feature.settings.R.array.st_units)) },
        hostMemoryFraction = mem?.let { (it.toDouble() / totalRam).toFloat() } ?: 0f,
        hostCpu = cpu,
        sleepMinutes = settings.idleStopMinutes,
        keepBg = settings.keepAliveOnTask,
        activeHostId = hostId,
        remotes = hostRegistryState.hosts.map { rec ->
            val active = rec.id == hostId
            val fpText = rec.tlsFingerprint?.let(::shortFingerprint) ?: rec.baseUrl.removePrefix("https://").ifBlank { rec.sshHost }
            val hostTunnels = sshTunnels.filter { it.hostId == rec.id }.map {
                com.dsh.feature.settings.ui.SshTunnelUi(id = it.id, hostId = it.hostId, localPort = it.localPort, remotePort = it.remotePort)
            }
            RemoteHostRow(
                id = rec.id, name = rec.name, fingerprint = fpText, online = active && !d.runtimeUi.hostAuthFailed,
                transport = rec.transport, active = active, authRequired = active && d.runtimeUi.hostAuthFailed,
                tokenLast4 = app.remoteHostRegistry.tokenLast4(rec.id),
                subtitle = when (rec.transport) {
                    com.dsh.core.model.RemoteHostTransport.SSH -> "SSH · ${rec.sshHost} · ${rec.sshWorkspace}"
                    com.dsh.core.model.RemoteHostTransport.CLOUD -> "Cloud · $fpText"
                    com.dsh.core.model.RemoteHostTransport.GATEWAY_HTTPS -> "HTTPS · $fpText"
                },
                sshHost = rec.sshHost, sshWorkspace = rec.sshWorkspace,
                sshKey = sshKeysByHost[rec.id],
                sshTunnels = hostTunnels,
            )
        },
        remoteHostsSupported = true,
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
        val next = transform(d.ui.currentAppSettings)
        d.ui.currentAppSettings = next
        scope.launch { d.settingsRepository.updateSettings { next } }
    }

    val actions = buildSettingsActions(
        context = context,
        d = d,
        reasoningLevels = reasoningLevels,
        saveSettings = ::saveSettings,
        setLanguageTag = setLanguage,
        agent = SettingsAgentActions(
            context = context, d = d, hostId = hostId, toast = toast,
            providers = { providers }, currentMemory = { memory }, currentMemProject = { memProject },
            currentWebSearch = { webSearch }, currentInstFiles = { instFiles },
            onKeyTick = { tick++ },
            onKeyDeleted = { balance = null; usage = com.dsh.feature.settings.logic.UsageLedger.Summary(0, 0); keyState = KeyState.None },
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
            saveSettings = ::saveSettings, onRunningSinceUpdated = { runningSince = it },
            onStorageCleaned = { tick++ },
            onRestoreRequested = { restoreLauncher.launch(arrayOf("application/zip", "application/octet-stream")) },
            onAwaitingSharedAccess = { awaitingSharedAccess = true },
            onSharedWorkspaceChanged = { sharedWs = it },
            onClipboardChanged = { clipboard = it },
            onThirdPartyPluginsChanged = { thirdPartyPlugins = it },
            currentUpdateUrl = { update?.htmlUrl },
            onSshChanged = { sshTick++ },
        ),
    )

    SettingsHomeScreen(
        ui, onClose = d.onClose, actions = actions, initialPage = initialPage ?: StPage.Root, toast = toast,
        markdown = { text -> com.dsh.feature.chat.MarkdownMessageText(text) },
        onPageChanged = { currentPage = it },
    )
}

private fun buildDirectOnlyProviderRows(
    context: Context,
    hostCustom: List<com.dsh.feature.settings.ModelProviderUi>,
): List<ProviderRow> = buildList {
    for (spec in ProviderCatalog.all) {
        val ref = catalogVaultRefFor(spec.id)
        if (ApiKeyVault.has(ref)) {
            val last4 = ApiKeyVault.last4(ref)
            add(
                ProviderRow(
                    id = spec.id,
                    name = spec.name,
                    sub = last4?.let { context.getString(R.string.settings_key_dots, it) } ?: spec.site,
                    ok = true,
                    last4 = last4,
                    catalog = true,
                ),
            )
        }
    }
    if (DshUserPrefs.ollamaEnabled || ApiKeyVault.has("OLLAMA_API_KEY")) {
        add(
            ProviderRow(
                id = "ollama-local",
                name = "Ollama",
                sub = DshUserPrefs.ollamaBaseUrl.removePrefix("http://"),
                ok = true,
                last4 = null,
                catalog = false,
            ),
        )
    }
    if (DshUserPrefs.lmStudioEnabled || ApiKeyVault.has("LMSTUDIO_API_KEY")) {
        add(
            ProviderRow(
                id = "lmstudio-local",
                name = "LM Studio",
                sub = DshUserPrefs.lmStudioBaseUrl.removePrefix("http://"),
                ok = true,
                last4 = null,
                catalog = false,
            ),
        )
    }
    if (DshUserPrefs.customDirectBaseUrl.isNotBlank() && ApiKeyVault.has("CUSTOM_API_API_KEY") &&
        hostCustom.none { it.id == "custom-api" }
    ) {
        val last4 = ApiKeyVault.last4("CUSTOM_API_API_KEY")
        add(
            ProviderRow(
                id = "custom-api",
                name = "Custom API",
                sub = last4?.let { context.getString(R.string.settings_key_dots, it) }
                    ?: DshUserPrefs.customDirectBaseUrl.removePrefix("https://"),
                ok = true,
                last4 = last4,
                catalog = false,
            ),
        )
    }
}
