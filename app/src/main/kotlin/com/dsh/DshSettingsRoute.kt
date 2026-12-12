package com.dsh

import com.dsh.runtime.host.AgentNetworkPolicy
import android.content.Context
import android.content.Intent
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
import com.dsh.core.model.HostDescriptor
import com.dsh.core.model.runSuspendCatching
import com.dsh.feature.runtime.KeyCheck
import com.dsh.feature.runtime.OnboardingProvider
import com.dsh.feature.settings.ModelProviderUi
import com.dsh.feature.settings.HostPermissionPreset
import com.dsh.feature.settings.HostTheme
import com.dsh.feature.settings.UpdateCenter
import com.dsh.feature.settings.logic.ApiKeyVault
import com.dsh.feature.settings.logic.DshUserPrefs
import com.dsh.feature.settings.logic.HostStats
import com.dsh.feature.settings.logic.StorageScanner
import com.dsh.feature.settings.logic.ProviderCatalog
import com.dsh.feature.settings.ui.KeyState
import com.dsh.feature.settings.ui.ProviderRow
import com.dsh.feature.settings.ui.RemoteHostRow
import com.dsh.feature.settings.ui.SettingsActions

import com.dsh.feature.settings.ui.SettingsHomeScreen
import com.dsh.feature.settings.ui.SettingsUi
import com.dsh.feature.settings.ui.StPage
import com.dsh.feature.settings.ui.StorageUsage
import com.dsh.feature.settings.ui.TrustedPluginRow
import com.dsh.core.designsystem.kit.rememberToast
import com.dsh.runtime.bridge.BridgePolicy
import com.dsh.runtime.host.RuntimePhase
import com.dsh.runtime.host.RuntimeStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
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
    val custom = providers.filter { it.configured && !isDeepSeek(it) }
    val memory by com.dsh.core.data.AgentMemory.state.collectAsState()
    val memProject by com.dsh.core.data.AgentMemory.project.collectAsState()

    // Пределы агента: перечитываются при смене Host, его запуске и после каждой записи.
    var limits by remember { mutableStateOf<List<com.dsh.core.data.AgentLimitValue>>(emptyList()) }
    var webSearch by remember { mutableStateOf<com.dsh.core.data.WebSearchState?>(null) }

    // Инструкции агента: ~/.dsh/AGENTS.md в Linux и файлы рабочей папки; перечитываются после каждой записи.
    var instTick by remember { mutableIntStateOf(0) }
    // Аккаунт GitHub: перечитывается после входа и выхода (на Dispatchers.IO, без I/O в remember).
    var ghTick by remember { mutableIntStateOf(0) }
    val ghInfo by androidx.compose.runtime.produceState<Pair<String?, Long?>>(null to null, ghTick) {
        value = withContext(Dispatchers.IO) { GitHubAccount.login(context) to GitHubAccount.signedAt(context) }
    }
    val ghLogin = ghInfo.first
    var instFiles by remember { mutableStateOf<List<com.dsh.feature.settings.logic.InstructionFile>>(emptyList()) }
    LaunchedEffect(instTick, d.activeProjectDir) {
        instFiles = withContext(Dispatchers.IO) { com.dsh.feature.settings.logic.AgentInstructions.files(d.layout.dshHomeDir, d.activeProjectDir) }
    }
    val instFile = { scope: com.dsh.feature.settings.logic.InstructionScope -> instFiles.firstOrNull { it.scope == scope }?.file }
    var limitsTick by remember { mutableIntStateOf(0) }
    // MCP-серверы: реестр приложения, проектный `.mcp.json` (SHA-256 trust) и очередь отложенных секретов.
    val mcpServers = remember { com.dsh.runtime.host.McpServers(d.layout) }
    val mcpSyncQueue = remember { com.dsh.runtime.host.McpSecretSyncQueue(d.layout) }
    val mcpProjectTrust = remember { com.dsh.runtime.host.McpProjectTrust(d.layout) }
    var mcpTick by remember { mutableIntStateOf(0) }
    val mcpList by androidx.compose.runtime.produceState<List<com.dsh.runtime.host.McpServers.Server>>(emptyList(), mcpTick) {
        value = withContext(Dispatchers.IO) { mcpServers.list() }
    }
    val mcpRestartNeeded by androidx.compose.runtime.produceState(false, mcpTick, status?.phase, status?.pid) {
        value = withContext(Dispatchers.IO) { mcpServers.restartNeeded() }
    }
    val projectMcp by androidx.compose.runtime.produceState<com.dsh.core.model.McpProjectReloadInfo?>(null, mcpTick, d.activeProjectDir) {
        value = withContext(Dispatchers.IO) { mcpProjectTrust.inspectProject(d.activeProjectDir) }
    }
    val pendingSecretSyncs by androidx.compose.runtime.produceState(0, mcpTick, status?.phase, status?.pid) {
        value = withContext(Dispatchers.IO) { mcpSyncQueue.list().size }
    }
    // Субагенты (`.dsh/agents/*.md`), Lifecycle Hooks (`.dsh/hooks.json`) и Навыки (`.dsh/skills/*/SKILL.md`).
    var subagentsTick by remember { mutableIntStateOf(0) }
    val subagentsUi by androidx.compose.runtime.produceState(com.dsh.feature.settings.ui.SubagentsUi(projectName = d.activeProjectDir.name), subagentsTick, d.activeProjectDir) {
        value = withContext(Dispatchers.IO) {
            val rows = com.dsh.feature.settings.logic.SubagentsStore.list(d.layout.dshHomeDir, d.activeProjectDir).map {
                com.dsh.feature.settings.ui.SubagentRow(it.id, it.scope, it.name, it.description, it.tools, it.disallowedTools, it.prompt)
            }
            com.dsh.feature.settings.ui.SubagentsUi(projectName = d.activeProjectDir.name, items = rows)
        }
    }
    var hooksTick by remember { mutableIntStateOf(0) }
    val hooksUi by androidx.compose.runtime.produceState(com.dsh.feature.settings.ui.HooksUi(projectName = d.activeProjectDir.name), hooksTick, d.activeProjectDir) {
        value = withContext(Dispatchers.IO) {
            val globalRules = com.dsh.feature.settings.logic.HooksStore.readScope(d.layout.dshHomeDir, d.activeProjectDir, com.dsh.feature.settings.logic.ConfigScope.GLOBAL)
            val projRules = com.dsh.feature.settings.logic.HooksStore.readScope(d.layout.dshHomeDir, d.activeProjectDir, com.dsh.feature.settings.logic.ConfigScope.PROJECT)
            val rows = projRules.mapIndexed { idx, r ->
                com.dsh.feature.settings.ui.HookRow(idx, r.event, r.scope, r.matcher, r.command, r.timeoutSeconds)
            } + globalRules.mapIndexed { idx, r ->
                com.dsh.feature.settings.ui.HookRow(idx, r.event, r.scope, r.matcher, r.command, r.timeoutSeconds)
            }
            com.dsh.feature.settings.ui.HooksUi(projectName = d.activeProjectDir.name, rules = rows)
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
    var lspTick by remember { mutableIntStateOf(0) }
    val lspUi by androidx.compose.runtime.produceState(com.dsh.feature.settings.ui.LspUi(), lspTick, status?.phase, status?.pid) {
        value = withContext(Dispatchers.IO) {
            val rows = lspServers.list().map { s ->
                com.dsh.feature.settings.ui.LspRow(
                    id = s.id,
                    name = s.name,
                    command = s.command,
                    args = s.args,
                    extensions = s.extensions,
                    enabled = s.enabled,
                    installed = lspServers.isCommandInstalled(s.command),
                    builtin = s.builtin,
                )
            }
            com.dsh.feature.settings.ui.LspUi(
                servers = rows,
                restartNeeded = lspServers.restartNeeded(),
            )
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
    LaunchedEffect(hostId, status?.phase == RuntimePhase.RUNNING, runningSince, mcpTick) {
        mcpChecksCompleted = false
        if (status?.phase != RuntimePhase.RUNNING) return@LaunchedEffect
        // Плагины Host поднимаются после запуска не сразу: перечитать состояние несколько раз.
        repeat(12) { runSuspendCatching { d.repository.plugins.refreshPluginInventory(hostId) }; kotlinx.coroutines.delay(2500) }
        mcpChecksCompleted = true
    }
    LaunchedEffect(running) { runningSince = if (running) (status?.updatedAtMillis?.takeIf { it > 0 } ?: System.currentTimeMillis()) else 0L }
    val stats = remember { HostStats() }
    var mem by remember { mutableStateOf<Long?>(null) }
    var cpu by remember { mutableStateOf<Int?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    // Опрос /proc только когда пользователь открыл подстраницу «Host» (экономия CPU/батареи).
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

    // Место на телефоне: ленивый скан только при открытии подстраницы «Место на телефоне».
    var storage by remember { mutableStateOf<StorageUsage?>(null) }
    LaunchedEffect(tick, currentPage == StPage.Storage) {
        if (currentPage != StPage.Storage) return@LaunchedEffect
        storage = withContext(Dispatchers.IO) { StorageScanner.scan(context, d.layout.rootfsDir, d.workspace, d.layout.logsDir, java.io.File(d.layout.runtimeMetaDir, "checkpoints")) }
    }

    // Рабочая папка и тема — живые значения, без перезапуска экрана и без I/O в remember.
    var sharedWs by remember { mutableStateOf(false) }
    var awaitingSharedAccess by remember { mutableStateOf(false) }
    // Вернулись из системных настроек доступа: выдан — переключить на общую папку, нет — сказать, что папка осталась приватной.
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
            Triple(
                !StorageAccess.usesPrivateWorkspace(context),
                BridgePolicy.isClipboardReadAllowed(context),
                BridgePolicy.isThirdPartyPluginsAllowed(context),
            )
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
    val currentVersion = appMeta.first
    val appBuild = appMeta.second

    val reasoningLevels = com.dsh.feature.chat.ReasoningLevel.entries
    val reasoningLabels = reasoningLevels.map { context.getString(it.labelResId) }
    val reasoningIndex = reasoningLevels.indexOfFirst { it.name == settings.defaultReasoningLevel }.coerceAtLeast(0)

    // Восстановление в два шага (G-05): распаковать и показать, что заменится (и чья копия), затем перенести.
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
            onCancel = {
                restorePlan = null
                d.backup.discardRestore(plan)
            },
            onConfirm = {
                restorePlan = null
                scope.launch {
                    runSuspendCatching { d.runtimeManager.stop() }
                    val r = d.backup.applyRestore(plan)
                    runSuspendCatching { d.runtimeManager.start(d.workspace.absolutePath) }
                    toast.show(
                        r.fold(
                            { context.getString(R.string.settings_restore_done, it) },
                            { context.getString(R.string.settings_restore_apply_failed) },
                        ),
                    )
                }
            },
        )
    }

    val rootfs = remember(d.runtimeUi.installedRootfsVersion) { com.dsh.runtime.host.RootfsVersion.parse(d.runtimeUi.installedRootfsVersion) }
    val rootfsUpdated by androidx.compose.runtime.produceState<String?>(null, tick) {
        value = withContext(Dispatchers.IO) { d.layout.rootfsDir.resolve("etc/os-release").takeIf { it.exists() }?.lastModified() }?.let { shortDate(it) }
    }
    // Файл rootfs — не в composition на главном потоке (G-33).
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
        appVersion = currentVersion,
        appBuild = appBuild,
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
        customProviders = custom.map { p ->
            val last4 = ApiKeyVault.last4(p.keyRef)
            ProviderRow(
                p.id, p.name, last4?.let { context.getString(R.string.settings_key_dots, it) } ?: p.baseUrl.removePrefix("https://"), if (p.keyConfigured) true else null,
                last4 = last4, models = p.models.size.takeIf { it > 0 }, catalog = ProviderCatalog.spec(p.id) != null,
            )
        },
        defaultModel = settings.defaultModel.ifBlank { d.availableModels.firstOrNull().orEmpty() },
        reasoning = reasoningLabels.getOrElse(reasoningIndex) { "" },
        automationModel = d.automationModel.let { (m, r) -> listOf(m.ifBlank { d.availableModels.firstOrNull().orEmpty() }, reasoningLabels.getOrElse(r) { "" }).filter { it.isNotBlank() }.joinToString(" · ") },
        models = d.availableModels,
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
        mcp = mcpUi(
            mcpList,
            pluginRows,
            hostUp = status?.phase == RuntimePhase.RUNNING,
            restartNeeded = mcpRestartNeeded,
            settled = mcpChecksCompleted,
            projectMcp = projectMcp,
            pendingSecretSyncs = pendingSecretSyncs,
        ),
        lsp = lspUi,
        subagents = subagentsUi,
        hooks = hooksUi,
        skills = skillsUi,
        memory = com.dsh.feature.settings.ui.MemoryUi(
            on = memory.on, auto = memory.auto, projectName = memProject?.let { java.io.File(it).name },
            rows = memory.facts.map {
                com.dsh.feature.settings.ui.MemoryRow(it.id, it.text, shortDate(it.addedAt), it.fromChat, it.project?.let { p -> java.io.File(p).name }, here = it.project != null && it.project == memProject)
            },
        ),
        github = com.dsh.feature.settings.ui.GitHubUi(
            login = ghLogin,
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
            val fpText = rec.tlsFingerprint?.let(::shortFingerprint)
                ?: rec.baseUrl.removePrefix("https://").ifBlank { rec.sshHost }
            RemoteHostRow(
                id = rec.id,
                name = rec.name,
                fingerprint = fpText,
                online = active && !d.runtimeUi.hostAuthFailed,
                transport = rec.transport,
                active = active,
                authRequired = active && d.runtimeUi.hostAuthFailed,
                tokenLast4 = app.remoteHostRegistry.tokenLast4(rec.id),
                subtitle = when (rec.transport) {
                    com.dsh.core.model.RemoteHostTransport.SSH -> "SSH · ${rec.sshHost} · ${rec.sshWorkspace}"
                    com.dsh.core.model.RemoteHostTransport.CLOUD -> "Cloud · $fpText"
                    com.dsh.core.model.RemoteHostTransport.GATEWAY_HTTPS -> "HTTPS · $fpText"
                },
                sshHost = rec.sshHost,
                sshWorkspace = rec.sshWorkspace,
            )
        },
        remoteHostsSupported = true,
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

    val actions = object : SettingsActions {
        override fun openPlugins() { d.onOpenPlugins(null) }
        override fun openPlugin(id: String) { d.onOpenPlugins(id) }
        override fun openAutomation() { d.onOpenAutomation() }
        override fun setDefaultModel(model: String, reasoning: Int) = saveSettings {
            it.copy(defaultModel = model, defaultReasoningLevel = reasoningLevels.getOrElse(reasoning) { reasoningLevels.first() }.name)
        }
        override fun setAutomationModel(model: String, reasoning: Int) { d.onAutomationModel(model, reasoning) }

        override suspend fun checkKey(baseUrl: String?, key: String): KeyState = when (
            checkApiKey(if (baseUrl == null) OnboardingProvider.DEEPSEEK else OnboardingProvider.CUSTOM, baseUrl.orEmpty(), key)
        ) {
            is KeyCheck.Ok -> KeyState.Ok
            KeyCheck.Bad, KeyCheck.Subscription -> KeyState.Bad
            KeyCheck.Offline -> KeyState.Offline
        }

        override suspend fun saveKey(key: String): Boolean {
            val provider = d.modelProviders.deepSeek(d.officialNamespaces) ?: run {
                d.modelProviders.refresh(hostId)
                d.modelProviders.deepSeek(d.officialNamespaces)
            } ?: return false
            if (!d.modelProviders.save(hostId, provider, key)) return false
            d.oauthManager.signInWithApiKey(key)
            tick++
            return true
        }

        override suspend fun addProvider(name: String, baseUrl: String, key: String): Boolean {
            val id = customProviderId(name, providers.map { it.id }.toSet())
            val models = (checkApiKey(OnboardingProvider.CUSTOM, baseUrl, key) as? KeyCheck.Ok)?.models.orEmpty()
            val provider = ModelProviderUi(
                id = id, name = name, models = models, keyRef = id.uppercase(Locale.ROOT).replace('-', '_') + "_API_KEY",
                keyConfigured = false, settingsNs = "llm-pi-ai", settingsPath = listOf("providers", id),
                baseUrl = baseUrl, declared = false, configured = false,
            )
            return d.modelProviders.save(hostId, provider, key, baseUrl, models)
        }

        override suspend fun checkProviderKey(id: String, key: String): Pair<KeyState, Int?> {
            if (ProviderCatalog.issue(id, key) != null) return KeyState.Bad to null
            return when (val r = checkCatalogKey(id, key)) {
                is KeyCheck.Ok -> KeyState.Ok to r.models.size.takeIf { it > 0 }
                KeyCheck.Bad, KeyCheck.Subscription -> KeyState.Bad to null
                KeyCheck.Offline -> KeyState.Offline to null
            }
        }

        override suspend fun addCatalogProvider(id: String, key: String): Boolean {
            if (ProviderCatalog.blocked(id) || ProviderCatalog.spec(id) == null || ProviderCatalog.issue(id, key) != null) return false
            fun find() = d.modelProviders.list(d.officialNamespaces).firstOrNull { it.id == id }
            val provider = find() ?: run { d.modelProviders.refresh(hostId); find() } ?: return false
            if (!d.modelProviders.save(hostId, provider, key.trim())) return false
            tick++
            return true
        }

        override suspend fun removeProvider(id: String): Boolean {
            val provider = d.modelProviders.list(d.officialNamespaces).firstOrNull { it.id == id } ?: return false
            val ok = d.modelProviders.remove(hostId, provider)
            if (ok) tick++
            return ok
        }

        override fun setMemoryOn(on: Boolean) { com.dsh.core.data.AgentMemory.setOn(on) }
        override fun setMemoryAuto(on: Boolean) { com.dsh.core.data.AgentMemory.setAuto(on) }
        override fun saveMemory(id: Long?, text: String, target: com.dsh.feature.settings.ui.MemoryTarget): Boolean {
            val project = when (target) {
                com.dsh.feature.settings.ui.MemoryTarget.ALL -> null
                com.dsh.feature.settings.ui.MemoryTarget.HERE -> memProject
                com.dsh.feature.settings.ui.MemoryTarget.KEEP -> memory.facts.firstOrNull { it.id == id }?.project
            }
            return (if (id == null) com.dsh.core.data.AgentMemory.add(text, fromChat = false, project = project) else com.dsh.core.data.AgentMemory.edit(id, text, project)) == null
        }
        override fun removeMemory(id: Long) { com.dsh.core.data.AgentMemory.remove(id) }
        override fun clearMemory() { com.dsh.core.data.AgentMemory.clear() }

        override fun openProviderSite(id: String) { ProviderCatalog.spec(id)?.let { openWebLink(context, it.siteUrl) } }

        override fun manageKeysOnSite() { openWebLink(context, "https://platform.deepseek.com/api_keys") }

        override suspend fun deleteKey(): Boolean {
            if (!d.modelProviders.deleteKey(hostId, providers.firstOrNull(::isDeepSeek))) {
                toast.show(context.getString(R.string.st_key_delete_failed))
                return false
            }
            d.oauthManager.signInWithApiKey("")
            balance = null; usage = com.dsh.feature.settings.logic.UsageLedger.Summary(0, 0); keyState = KeyState.None
            return true
        }

        override fun setTheme(value: String) { HostTheme.setPreference(value) }
        override fun setLanguage(tag: String) { setLanguage(tag) }
        override fun setCodeSize(size: Int) { DshUserPrefs.codeSize = size }
        override fun setHaptics(on: Boolean) { DshUserPrefs.haptics = on }

        override fun setAutoApprove(auto: Boolean) {
            val options = HostPermissionPreset.options.map { it.value }
            val pick = if (auto) options.firstOrNull { "workspace" in it || ("write" in it && "danger" !in it) }
            else options.firstOrNull { "read" in it || "ask" in it || "default" in it || "untrusted" in it }
            if (pick != null) HostPermissionPreset.set(pick)
        }

        override suspend fun setAgentLimit(current: com.dsh.core.data.AgentLimitValue, value: Long?): Boolean {
            val ok = runSuspendCatching { d.repository.hostSettings.setAgentLimit(hostId, current, value) }.getOrDefault(false)
            limitsTick++
            return ok
        }

        override suspend fun gitHubBegin() = GitHubAccount.begin()
        override suspend fun gitHubAwait() = GitHubAccount.await(context).also { ghTick++ }
        override fun gitHubErrorOf(t: Throwable) = GitHubAccount.errorOf(t)
        override fun gitHubSignOut() { GitHubAccount.signOut(context); ghTick++ }

        private fun instRoot(scope: com.dsh.feature.settings.logic.InstructionScope): java.io.File =
            if (scope == com.dsh.feature.settings.logic.InstructionScope.GLOBAL) d.layout.dshHomeDir else d.activeProjectDir

        override suspend fun readInstruction(scope: com.dsh.feature.settings.logic.InstructionScope): Result<String?> {
            val file = instFile(scope) ?: return Result.success(null)
            return withContext(Dispatchers.IO) { com.dsh.feature.settings.logic.AgentInstructions.read(file, instRoot(scope)) }
        }

        override suspend fun saveInstruction(scope: com.dsh.feature.settings.logic.InstructionScope, text: String): Boolean {
            val file = instFile(scope) ?: return false
            val ok = withContext(Dispatchers.IO) { com.dsh.feature.settings.logic.AgentInstructions.write(file, text, instRoot(scope)) }
            instTick++
            return ok
        }

        override suspend fun deleteInstruction(scope: com.dsh.feature.settings.logic.InstructionScope): Boolean {
            val file = instFile(scope) ?: return false
            val ok = withContext(Dispatchers.IO) { com.dsh.feature.settings.logic.AgentInstructions.delete(file, instRoot(scope)) }
            instTick++
            return ok
        }

        override suspend fun setWebSearchApi(on: Boolean): Boolean {
            val state = webSearch ?: return false
            val ok = runSuspendCatching { d.repository.hostSettings.setWebSearchApi(hostId, state, on) }.getOrDefault(false)
            limitsTick++
            return ok
        }

        override suspend fun setWebSendQuestion(on: Boolean): Boolean {
            val state = webSearch ?: return false
            val ok = runSuspendCatching { d.repository.hostSettings.setWebSendQuestion(hostId, state, on) }.getOrDefault(false)
            limitsTick++
            return ok
        }

        override fun setClipboard(on: Boolean) { BridgePolicy.setClipboardReadAllowed(context, on); clipboard = on }
        override fun setThirdPartyPlugins(on: Boolean) { BridgePolicy.setThirdPartyPluginsAllowed(context, on); thirdPartyPlugins = on }
        override fun setNetworkFull(on: Boolean) = AgentNetworkPolicy.setFullAccess(on)
        override fun allowNetworkHost(host: String) = AgentNetworkPolicy.allowHost(host)
        override fun removeNetworkHost(host: String) = AgentNetworkPolicy.removeHost(host)

        override fun setWorkspaceShared(shared: Boolean) {
            // Общая папка — только когда доступ уже выдан (G-32): раньше переключатель показывал «общая»,
            // а доступа не было. Иначе — запросить доступ и переключить, когда пользователь вернётся с ним.
            if (shared && !StorageAccess.sharedAccessGranted(context)) {
                awaitingSharedAccess = true
                d.openAllFilesSettings()
                return
            }
            if (shared) StorageAccess.chooseSharedWorkspace(context) else StorageAccess.choosePrivateWorkspace(context)
            sharedWs = shared
            d.onWorkspaceChanged()
        }

        override suspend fun mcpAdd(http: Boolean, name: String, where: String, token: String?): Boolean =
            mcpSave(http = http, name = name, where = where, token = token, envSecrets = emptyMap(), editing = false)

        override suspend fun mcpSave(
            http: Boolean,
            name: String,
            where: String,
            token: String?,
            envSecrets: Map<String, String>,
            editing: Boolean,
        ): Boolean {
            val prev = if (editing) mcpList.firstOrNull { it.name == name } else null
            val mergedEnvRefs = LinkedHashMap<String, String>().apply {
                prev?.credentialEnv?.let(::putAll)
                envSecrets.keys.forEach { key ->
                    if (com.dsh.runtime.host.McpServers.validEnvKey(key)) {
                        put(key, com.dsh.runtime.host.McpServers.envRefOf(name, key))
                    }
                }
            }
            val server = if (http) {
                com.dsh.runtime.host.McpServers.Server(
                    name = name,
                    kind = com.dsh.runtime.host.McpServers.HTTP,
                    url = where,
                    hasToken = (token != null) || (prev?.hasToken == true),
                )
            } else {
                val (command, args) = com.dsh.runtime.host.McpServers.splitCommand(where) ?: return false
                com.dsh.runtime.host.McpServers.Server(
                    name = name,
                    kind = com.dsh.runtime.host.McpServers.STDIO,
                    command = command,
                    args = args,
                    credentialEnv = mergedEnvRefs,
                )
            }
            // Сначала валидируем и сохраняем конфигурацию сервера, чтобы не оставлять «осиротевшие» секреты
            // в ApiKeyVault / очереди синхронизации при невалидном имени, URL, команде или сбое патч-слоя.
            val ok = withContext(Dispatchers.IO) { runSuspendCatching { mcpServers.put(server) }.isSuccess }
            if (!ok) return false
            // Секреты (HTTP-токен и credentialEnv) сохраняются в ApiKeyVault; если Host не запущен,
            // ставятся в McpSecretSyncQueue для отложенной синхронизации при следующем старте Host.
            val pendingSecrets = LinkedHashMap<String, String>()
            if (http && token != null) pendingSecrets[server.tokenRef] = token
            if (!http) {
                envSecrets.forEach { (key, value) ->
                    val ref = mergedEnvRefs[key] ?: return@forEach
                    pendingSecrets[ref] = value
                }
            }
            val isLocalHost = hostId == com.dsh.core.model.HostDescriptor.Local().id
            for ((ref, secretValue) in pendingSecrets) {
                if (!ApiKeyVault.save(mcpSyncQueue.vaultKeyFor(ref), secretValue)) {
                    // Откатываем запись сервера при ошибке Keystore, если это было создание нового сервера.
                    if (!editing) {
                        withContext(Dispatchers.IO) { runSuspendCatching { mcpServers.remove(name) } }
                    }
                    mcpTick++
                    return false
                }
                // Локальные секреты MCP телефона никогда не отправляются на удалённый Host:
                // если сейчас активен удалённый хост, ставим запись в очередь синхронизации для локального Host.
                val syncedNow = if (isLocalHost) {
                    runSuspendCatching {
                        d.repository.plugins.setCredential(hostId, ref, secretValue)
                    }.getOrDefault(false)
                } else {
                    false
                }
                withContext(Dispatchers.IO) {
                    if (syncedNow) mcpSyncQueue.markSynced(ref)
                    else mcpSyncQueue.enqueue(ref, com.dsh.runtime.host.McpSecretSyncQueue.Action.SET)
                }
            }
            mcpTick++
            return true
        }

        override suspend fun mcpRemove(name: String): Boolean {
            val server = mcpList.firstOrNull { it.name == name } ?: return false
            val ok = withContext(Dispatchers.IO) { runSuspendCatching { mcpServers.remove(name) }.isSuccess }
            if (ok) {
                val refs = buildList {
                    if (server.hasToken) add(server.tokenRef)
                    addAll(server.credentialEnv.values)
                }
                val isLocalHost = hostId == com.dsh.core.model.HostDescriptor.Local().id
                for (ref in refs) {
                    ApiKeyVault.delete(mcpSyncQueue.vaultKeyFor(ref))
                    val removedNow = if (isLocalHost) {
                        runSuspendCatching { d.repository.plugins.unsetCredential(hostId, ref) }.getOrDefault(false)
                    } else {
                        false
                    }
                    withContext(Dispatchers.IO) {
                        if (removedNow) mcpSyncQueue.markSynced(ref)
                        else mcpSyncQueue.enqueue(ref, com.dsh.runtime.host.McpSecretSyncQueue.Action.UNSET)
                    }
                }
            }
            mcpTick++
            return ok
        }

        override suspend fun mcpInspect(name: String): com.dsh.core.model.McpLiveInspection? =
            runSuspendCatching { d.repository.plugins.mcpInspect(hostId, name) }.getOrNull()

        override suspend fun mcpReconnect(name: String): com.dsh.core.model.McpLiveSummary? {
            val res = runSuspendCatching { d.repository.plugins.mcpReconnect(hostId, name) }.getOrNull()
            mcpTick++
            return res
        }

        override suspend fun mcpTrustProject(sha256: String): Boolean {
            val saved = withContext(Dispatchers.IO) {
                runSuspendCatching { mcpProjectTrust.trustProject(d.activeProjectDir, sha256) }.isSuccess
            }
            if (!saved) return false
            runSuspendCatching {
                d.repository.plugins.mcpReloadProject(hostId, "/workspace/${d.activeProjectDir.name}", sha256)
            }
            mcpTick++
            return true
        }

        override suspend fun mcpRevokeProject(): Boolean {
            val revoked = withContext(Dispatchers.IO) {
                runSuspendCatching { mcpProjectTrust.revokeProject(d.activeProjectDir) }.isSuccess
            }
            mcpTick++
            return revoked
        }

        override suspend fun saveSubagent(spec: com.dsh.feature.settings.logic.SubagentSpec): Boolean {
            val ok = withContext(Dispatchers.IO) {
                com.dsh.feature.settings.logic.SubagentsStore.save(d.layout.dshHomeDir, d.activeProjectDir, spec)
            }
            if (ok) {
                runSuspendCatching {
                    d.repository.plugins.syncAgentPresets(hostId, "/workspace/${d.activeProjectDir.name}")
                }
            }
            subagentsTick++
            return ok
        }

        override suspend fun deleteSubagent(id: String, scope: com.dsh.feature.settings.logic.ConfigScope): Boolean {
            val ok = withContext(Dispatchers.IO) {
                com.dsh.feature.settings.logic.SubagentsStore.delete(d.layout.dshHomeDir, d.activeProjectDir, id, scope)
            }
            if (ok) {
                runSuspendCatching {
                    d.repository.plugins.syncAgentPresets(hostId, "/workspace/${d.activeProjectDir.name}")
                }
            }
            subagentsTick++
            return ok
        }

        override suspend fun saveHook(editIndex: Int?, rule: com.dsh.feature.settings.logic.HookRule): Boolean {
            val ok = withContext(Dispatchers.IO) {
                val existing = com.dsh.feature.settings.logic.HooksStore.readScope(d.layout.dshHomeDir, d.activeProjectDir, rule.scope).toMutableList()
                if (editIndex != null && editIndex in existing.indices) {
                    existing[editIndex] = rule
                } else {
                    existing += rule
                }
                com.dsh.feature.settings.logic.HooksStore.saveScope(d.layout.dshHomeDir, d.activeProjectDir, rule.scope, existing)
            }
            hooksTick++
            return ok
        }

        override suspend fun deleteHook(index: Int, scope: com.dsh.feature.settings.logic.ConfigScope): Boolean {
            val ok = withContext(Dispatchers.IO) {
                val existing = com.dsh.feature.settings.logic.HooksStore.readScope(d.layout.dshHomeDir, d.activeProjectDir, scope).toMutableList()
                if (index !in existing.indices) return@withContext false
                existing.removeAt(index)
                com.dsh.feature.settings.logic.HooksStore.saveScope(d.layout.dshHomeDir, d.activeProjectDir, scope, existing)
            }
            hooksTick++
            return ok
        }

        override suspend fun saveSkill(spec: com.dsh.feature.settings.logic.SkillSpec): Boolean {
            val ok = withContext(Dispatchers.IO) {
                com.dsh.feature.settings.logic.SkillsStore.save(d.layout.dshHomeDir, d.activeProjectDir, spec)
            }
            if (ok) {
                d.ui.selectedSessionId?.let { sid ->
                    runSuspendCatching { d.repository.commands.refreshHostSkills(hostId, sid) }
                }
            }
            skillsTick++
            return ok
        }

        override suspend fun deleteSkill(id: String, scope: com.dsh.feature.settings.logic.ConfigScope): Boolean {
            val ok = withContext(Dispatchers.IO) {
                com.dsh.feature.settings.logic.SkillsStore.delete(d.layout.dshHomeDir, d.activeProjectDir, id, scope)
            }
            if (ok) {
                d.ui.selectedSessionId?.let { sid ->
                    runSuspendCatching { d.repository.commands.refreshHostSkills(hostId, sid) }
                }
            }
            skillsTick++
            return ok
        }

        override suspend fun lspSetEnabled(id: String, enabled: Boolean): Boolean {
            val ok = withContext(Dispatchers.IO) { runSuspendCatching { lspServers.setEnabled(id, enabled) }.getOrDefault(false) }
            lspTick++
            return ok
        }

        override suspend fun lspAdd(
            id: String,
            name: String,
            command: String,
            args: List<String>,
            extensionToLanguage: Map<String, String>,
        ): Boolean {
            val ok = withContext(Dispatchers.IO) {
                runSuspendCatching {
                    lspServers.put(
                        com.dsh.runtime.host.LspServers.Server(
                            id = id,
                            name = name,
                            command = command,
                            args = args,
                            extensionToLanguage = extensionToLanguage,
                            enabled = true,
                            builtin = false,
                        ),
                    )
                }.isSuccess
            }
            lspTick++
            return ok
        }

        override suspend fun lspRemove(id: String): Boolean {
            val ok = withContext(Dispatchers.IO) { runSuspendCatching { lspServers.remove(id) }.getOrDefault(false) }
            lspTick++
            return ok
        }

        override suspend fun restartHost(): Boolean {
            val restart = com.dsh.runtime.host.HostRuntimeHolder.restartHost
            val ok = if (restart != null) restart().isSuccess else {
                runSuspendCatching { d.runtimeManager.stop() }
                d.runtimeManager.start(d.workspace.absolutePath).isSuccess
            }
            runningSince = System.currentTimeMillis()
            return ok
        }

        override suspend fun setHostRunning(run: Boolean): Boolean = withContext(Dispatchers.IO) {
            if (run) d.runtimeManager.start(d.workspace.absolutePath).isSuccess else d.runtimeManager.stop().isSuccess
        }

        override fun setSleep(minutes: Int) { saveSettings { it.copy(idleStopMinutes = minutes) } }
        override fun setKeepBg(on: Boolean) { saveSettings { it.copy(keepAliveOnTask = on) } }

        override suspend fun selectHost(hostId: String): String? {
            d.ui.activeHostId = hostId
            d.ui.selectedSessionId = null
            val res = app.switchToHost(hostId, d.workspace.absolutePath)
            d.runtimeUi.hostAuthFailed = res.isFailure
            return res.exceptionOrNull()?.message
        }

        override suspend fun addGatewayHost(
            name: String,
            baseUrl: String,
            tlsFingerprint: String,
            token: String,
            transport: com.dsh.core.model.RemoteHostTransport,
        ): String? {
            val rec = com.dsh.core.model.RemoteHostRecord(
                id = "",
                name = name,
                transport = transport,
                baseUrl = baseUrl,
                tlsFingerprint = tlsFingerprint,
            )
            return app.remoteHostRegistry.addGateway(rec, token).exceptionOrNull()?.message
        }

        override suspend fun pairRemoteQr(
            qrJson: String,
            transport: com.dsh.core.model.RemoteHostTransport,
        ): String? {
            val pairing = com.dsh.feature.hosts.RemotePairingManager(app.okHttpClient)
            val payload = pairing.parseQrCodePayload(qrJson).getOrElse { return it.message ?: "Invalid QR payload" }
            val paired = pairing.executePairing(payload, android.os.Build.MODEL ?: "Android").getOrElse {
                return it.message ?: "Pairing failed"
            }
            val rec = com.dsh.core.model.RemoteHostRecord(
                id = paired.id,
                name = paired.name,
                transport = transport,
                baseUrl = paired.baseUrl,
                tlsFingerprint = paired.tlsFingerprint,
            )
            return app.remoteHostRegistry.addGateway(rec, paired.deviceToken).exceptionOrNull()?.message
        }

        override suspend fun addSshHost(record: com.dsh.core.model.RemoteHostRecord): String? =
            app.remoteHostRegistry.addSsh(record).exceptionOrNull()?.message

        override suspend fun replaceHostToken(hostId: String, token: String): Boolean {
            val ok = app.remoteHostRegistry.replaceToken(hostId, token)
            if (ok && d.ui.activeHostId == hostId) {
                app.remoteHostRegistry.find(hostId)?.let { rec ->
                    val bound = app.bindRemoteHost(rec, force = true).isSuccess
                    d.runtimeUi.hostAuthFailed = !bound
                }
            }
            return ok
        }

        override suspend fun removeHost(hostId: String) {
            val wasActive = d.ui.activeHostId == hostId
            app.remoteHostRegistry.remove(hostId)
            if (wasActive) {
                val localId = HostDescriptor.Local().id
                d.ui.activeHostId = localId
                d.ui.selectedSessionId = null
                app.switchToHost(localId, d.workspace.absolutePath)
            }
        }

        override fun openTerminal() { d.onOpenTerminal() }

        override fun shareHostLog() {
            scope.launch {
                shareArchive(context, d.backup.exportDiagnosticsZip(), context.getString(R.string.share_diagnostics_title), context.getString(R.string.diagnostics_failed))
            }
        }

        override suspend fun clean(kind: String): Long {
            val freed = withContext(Dispatchers.IO) { StorageScanner.clean(context, kind, d.layout.logsDir, java.io.File(d.layout.runtimeMetaDir, "checkpoints")) }
            tick++
            return freed
        }

        override fun exportSessions() {
            exportController.start { d.backup.createUserDataBackup() }
        }

        override fun restoreBackup() { restoreLauncher.launch(arrayOf("application/zip", "application/octet-stream")) }
        override fun setBiometric(on: Boolean) { BiometricLock.locked = false; DshUserPrefs.biometric = on }

        override suspend fun wipeAll() {
            runSuspendCatching { d.runtimeManager.stop() }
            ApiKeyVault.clearAll()
            // Системная очистка данных приложения: сессии, ключи, Linux. Приложение закроется.
            (context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).clearApplicationUserData()
        }

        override fun setNotifDone(on: Boolean) { saveSettings { it.copy(notifyOnTurnComplete = on) } }
        override fun setNotifAsk(on: Boolean) { DshUserPrefs.notifAsk = on }
        override fun setNotifAuto(value: String) { DshUserPrefs.notifAuto = value }

        override fun openSystemNotifications() {
            runCatching {
                context.startActivity(
                    Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }

        override suspend fun checkUpdates(): String? {
            UpdateCenter.check(context)
            return UpdateCenter.update.value?.tag?.takeIf { UpdateCenter.hasUpdate(context) }
        }

        override fun reportProblem() {
            scope.launch {
                shareArchive(context, d.backup.exportDiagnosticsZip(), context.getString(R.string.share_diagnostics_title), context.getString(R.string.diagnostics_failed))
            }
        }

        override fun whatsNew() { openWebLink(context, update?.htmlUrl ?: com.dsh.feature.settings.DSH_RELEASES_PAGE) }
        override fun licenses() { openWebLink(context, com.dsh.feature.settings.DSH_LICENSES_PAGE) }
    }

    SettingsHomeScreen(
        ui, onClose = d.onClose, actions = actions, initialPage = initialPage ?: StPage.Root, toast = toast,
        markdown = { text -> com.dsh.feature.chat.MarkdownMessageText(text) },
        onPageChanged = { currentPage = it },
    )
}


/** Правило одобрения из пресетов Host: true — правки в папке без вопросов. */
private fun approveState(): Boolean? {
    val current = HostPermissionPreset.current ?: return null
    if (HostPermissionPreset.options.isEmpty()) return null
    return "workspace" in current || ("write" in current && "danger" !in current)
}

private fun shortDate(millis: Long): String {
    val d = java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
    val pattern = if (d.year == LocalDate.now().year) "d MMM" else "d MMM yyyy"
    return DateTimeFormatter.ofPattern(pattern, Locale.getDefault()).format(d).trimEnd('.')
}

private fun uptime(context: Context, ms: Long): String {
    val m = (ms / 60_000).coerceAtLeast(0)
    return if (m >= 60) context.getString(R.string.settings_uptime_hm, m / 60, m % 60) else context.getString(R.string.settings_uptime_m, m.coerceAtLeast(1))
}

private fun shortFingerprint(fp: String): String {
    val parts = fp.uppercase(Locale.ROOT).split(':').filter { it.isNotBlank() }
    return if (parts.size > 4) parts.take(2).joinToString(":") + "…" + parts.last() else fp
}


/** Отпечаток: есть ли на телефоне биометрия (Android 11+, как у экрана блокировки). */
/** Баланс DeepSeek: `GET /user/balance`. Возвращает состояние ключа и (сумма, знак валюты). */
private suspend fun fetchDeepSeekBalance(key: String): Pair<KeyState, Pair<Double, String>?> = withContext(Dispatchers.IO) {
    runSuspendCatching {
        val c = (java.net.URL("https://api.deepseek.com/user/balance").openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 10_000; readTimeout = 15_000
            setRequestProperty("Authorization", "Bearer $key")
        }
        try {
            when (c.responseCode) {
                401, 403 -> KeyState.Bad to null
                in 200..299 -> {
                    val amount = com.dsh.core.model.parseDeepSeekBalance(c.inputStream.bufferedReader().use { it.readText() })
                    KeyState.Ok to amount?.let { it.amount.toDouble() to it.currency }
                }
                else -> KeyState.Offline to null
            }
        } finally { c.disconnect() }
    }.getOrElse { KeyState.Offline to null }
}

/**
 * Строки «MCP-серверов»: запись `mcp-<имя>` в Host активна — «работает», упала — «ошибка», ещё нет — «после
 * перезапуска». Перезапуск нужен, когда есть сервер без записи или запись без сервера (удалён после запуска).
 */
internal fun mcpUi(
    servers: List<com.dsh.runtime.host.McpServers.Server>,
    rows: List<com.dsh.core.model.PluginRowInfo>,
    hostUp: Boolean,
    restartNeeded: Boolean = false,
    settled: Boolean = true,
    projectMcp: com.dsh.core.model.McpProjectReloadInfo? = null,
    pendingSecretSyncs: Int = 0,
): com.dsh.feature.settings.ui.McpUi {
    val phases = rows.mapNotNull { r -> r.entryId?.substringAfterLast(':')?.takeIf { it.startsWith("mcp-") }?.let { it to r.phase } }.toMap()
    val list = servers.map { s ->
        val status = when {
            !hostUp -> com.dsh.feature.settings.ui.McpStatus.STOPPED
            phases[s.entryId] == "active" -> com.dsh.feature.settings.ui.McpStatus.OK
            phases[s.entryId] == "failed" -> com.dsh.feature.settings.ui.McpStatus.ERROR
            restartNeeded -> com.dsh.feature.settings.ui.McpStatus.PENDING
            !settled -> com.dsh.feature.settings.ui.McpStatus.STARTING
            else -> com.dsh.feature.settings.ui.McpStatus.ERROR
        }
        com.dsh.feature.settings.ui.McpRow(
            name = s.name,
            http = s.kind == com.dsh.runtime.host.McpServers.HTTP,
            where = if (s.kind == com.dsh.runtime.host.McpServers.HTTP) s.url else com.dsh.runtime.host.McpServers.formatCommand(s.command, s.args),
            hasToken = s.hasToken,
            status = status,
            credentialEnvKeys = s.credentialEnv.keys.sorted(),
        )
    }
    return com.dsh.feature.settings.ui.McpUi(
        servers = list,
        restartNeeded = restartNeeded,
        projectMcp = projectMcp,
        pendingSecretSyncs = pendingSecretSyncs,
    )
}
