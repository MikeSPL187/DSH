package com.dsh.feature.settings.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.res.stringArrayResource
import com.dsh.feature.settings.R

/** Страницы «Настроек» (Дизайн-система 2.0). */
enum class StPage {
    Root, Models, Look, Agent, Host, HostAdd, Storage, Security, Notif, About,
    Instructions, GitHub, Mcp, McpAdd, Lsp, LspAdd, ProvAdd, ProvKey, Memory,
    Subagents, Hooks, Skills, Accessibility, Tools, Expenses,
}

/** Состояние ключа провайдера. */
enum class KeyState { Ok, Bad, Offline, Unknown, None }

@Immutable
data class ProviderRow(
    val id: String,
    val name: String,
    val sub: String,
    val ok: Boolean?,
    /** Последние 4 символа ключа; null — ключа нет. */
    val last4: String? = null,
    /** Сколько моделей у провайдера; null — не известно. */
    val models: Int? = null,
    /** Провайдер из [com.dsh.feature.settings.logic.ProviderCatalog] (Claude, OpenAI…), а не свой адрес. */
    val catalog: Boolean = false,
)

@Immutable
data class ProjectHooksTrustUi(
    val sha256: String,
    val trusted: Boolean,
    val commandCount: Int,
    val previewCommands: List<String> = emptyList(),
)

@Immutable
data class SshKeyUi(
    val publicKey: String,
    val fingerprintSha256: String,
    val comment: String = "",
    val createdAt: Long = 0L,
)

@Immutable
data class SshTunnelUi(
    val id: String,
    val hostId: String,
    val localPort: Int,
    val remotePort: Int,
)

@Immutable
data class RemoteHostRow(
    val id: String,
    val name: String,
    val fingerprint: String,
    val online: Boolean,
    val transport: com.dsh.core.model.RemoteHostTransport = com.dsh.core.model.RemoteHostTransport.GATEWAY_HTTPS,
    val active: Boolean = false,
    val authRequired: Boolean = false,
    val tokenLast4: String? = null,
    val subtitle: String = "",
    val sshHost: String = "",
    val sshWorkspace: String = "",
    val sshKey: SshKeyUi? = null,
    val sshTunnels: List<SshTunnelUi> = emptyList(),
)

@Immutable
data class TrustedPluginRow(val id: String, val name: String, val letter: String, val hue: Float, val cert: String, val blocked: Boolean)

/** Активная фоновая задача на Host (показывается в подтверждении остановки `50-4`). */
@Immutable
data class HostRunningJobUi(
    val id: String,
    val title: String,
    val subtitle: String = "",
)

/** Доля провайдера в расходах за период (`50-1`). */
@Immutable
data class ExpensesProviderUi(
    val provider: String,
    val costLabel: String,
    val tokensLabel: String,
    val shareFraction: Float,
)

/** Строка расхода по сессии за период (`50-1`). */
@Immutable
data class ExpensesSessionUi(
    val sessionId: String,
    val title: String,
    val subtitle: String,
    val costLabel: String,
    val tokensLabel: String,
)

/** Сводка расходов за один период (`Сегодня` / `Неделя` / `Месяц`, `50-1`). */
@Immutable
data class ExpensesPeriodUi(
    val totalLabel: String = "—",
    val tokensLabel: String = "0",
    val requests: Int = 0,
    val incomplete: Boolean = false,
    val providers: List<ExpensesProviderUi> = emptyList(),
    val sessions: List<ExpensesSessionUi> = emptyList(),
)

/** Все три предвычисленных периода расходов для мгновенного переключения вкладок (`50-1`). */
@Immutable
data class ExpensesUi(
    val today: ExpensesPeriodUi = ExpensesPeriodUi(),
    val week: ExpensesPeriodUi = ExpensesPeriodUi(),
    val month: ExpensesPeriodUi = ExpensesPeriodUi(),
)

/** Запись журнала вызовов инструментов для диагностики (`35-1`). */
@Immutable
data class ToolCallUi(
    val toolName: String,
    val source: String,
    val durationMs: Long,
    val ok: Boolean,
    val timeLabel: String,
    val summary: String = "",
)

/** Место на телефоне, байты; null — ещё считается. */
@Immutable
data class StorageUsage(
    val linux: Long = 0,
    val projects: Long = 0,
    val cache: Long = 0,
    val other: Long = 0,
    val logs: Long = 0,
    val device: Long = 0,
    /** Точки возврата файлов (часть «Прочего»): очистка — и вернуться к старым сообщениям будет нельзя. */
    val checkpoints: Long = 0,
) {
    val total: Long get() = linux + projects + cache + other
}

/** Всё, что показывают «Настройки». Значения уже отформатированы там, где это зависит от данных приложения. */
@Immutable
data class SettingsUi(
    val exportBusy: Boolean = false,
    val restoreBusy: Boolean = false,
    val appVersion: String = "",
    val appBuild: Long = 0,
    val hostVersion: String? = null,
    val sdkVersion: String? = null,
    val distro: String? = null,
    val sourceRevision: String? = null,
    val androidVersion: String = "",
    // Профиль и ключ
    val accountName: String? = null,
    val provider: String = "DeepSeek",
    val keyState: KeyState = KeyState.None,
    val keyLast4: String? = null,
    val keyAdded: String? = null,
    val balance: String? = null,
    val today: String? = null,
    val monthSpent: String? = null,
    val usageTokens: String? = null,
    val usageIncomplete: Boolean = false,
    val monthSpentFraction: Float = 0f,
    val balanceDays: Int? = null,
    val customProviders: List<ProviderRow> = emptyList(),
    val defaultModel: String = "",
    val reasoning: String = "",
    val automationModel: String = "",
    val models: List<String> = emptyList(),
    val reasoningLevels: List<String> = emptyList(),
    val reasoningIndex: Int = 0,
    val autoModelName: String = "",
    val autoReasoningIndex: Int = 0,
    // Работа
    val pluginsOn: Int? = null,
    val automationsOn: Int = 0,
    val autoApprove: Boolean? = false,
    val clipboard: Boolean = false,
    val thirdPartyPlugins: Boolean = false,
    val networkFull: Boolean = false,
    val networkBlocked: List<String> = emptyList(),
    val networkAllowed: List<String> = emptyList(),
    val workspaceShared: Boolean = false,
    val limits: List<com.dsh.core.data.AgentLimitValue> = emptyList(),
    val webSearch: com.dsh.core.data.WebSearchState? = null,
    val instructions: List<InstructionRow> = emptyList(),
    val github: GitHubUi = GitHubUi(),
    val memory: MemoryUi = MemoryUi(),
    val mcp: McpUi = McpUi(),
    val lsp: LspUi = LspUi(),
    val subagents: SubagentsUi = SubagentsUi(),
    val hooks: HooksUi = HooksUi(),
    val skills: SkillsUi = SkillsUi(),
    // Оформление и доступность
    val theme: String = "system",
    val language: String = "ru",
    val codeSize: Int = 13,
    val haptics: Boolean = true,
    val showCodingView: Boolean = true,
    val textScalePercent: Int = 100,
    val highContrast: Boolean = false,
    val reducedMotion: Boolean = false,
    val announceSummaries: Boolean = true,
    val developerMode: Boolean = false,
    val directSearchProvider: String = "DEEPSEEK_SEARCH",
    val directSearchCustomUrl: String = "",
    val imageGenProvider: String = "OPENAI",
    // Расходы, активный проект и диагностика инструментов
    val expenses: ExpensesUi = ExpensesUi(),
    val activeProjectName: String? = null,
    val toolLogCount: Int = 0,
    val recentToolCalls: List<ToolCallUi> = emptyList(),
    // Host
    val hostRunning: Boolean = false,
    val hostStopReason: String? = null,
    val hostUptime: String? = null,
    val hostMemory: String? = null,
    val hostMemoryFraction: Float = 0f,
    val hostCpu: Int? = null,
    val sleepMinutes: Int = 15,
    val keepBg: Boolean = true,
    val activeHostId: String = com.dsh.core.model.HostDescriptor.Local().id,
    val remotes: List<RemoteHostRow> = emptyList(),
    val remoteHostsSupported: Boolean = true,
    val rootfsUpdated: String? = null,
    val runningHostJobs: List<HostRunningJobUi> = emptyList(),
    // Хранилище
    val storage: StorageUsage? = null,
    // Безопасность
    val biometricAvailable: Boolean = false,
    val biometric: Boolean = false,
    val trusted: List<TrustedPluginRow> = emptyList(),
    // Уведомления
    val notifDone: Boolean = true,
    val notifAsk: Boolean = true,
    val notifAuto: String = "err",
    // О приложении
    val updateAvailable: String? = null,
    val allowLanLocalModels: Boolean = false,
)

/** Действия «Настроек». Пустые реализации — для снимков и предпросмотра. */
interface SettingsActions {
    fun openPlugins() {}
    fun openPlugin(id: String) { openPlugins() }
    fun openAutomation() {}
    fun setDefaultModel(model: String, reasoning: Int) {}
    fun setAutomationModel(model: String, reasoning: Int) {}
    suspend fun checkKey(baseUrl: String?, key: String): KeyState = KeyState.Unknown
    suspend fun saveKey(key: String): Boolean = false
    suspend fun addProvider(name: String, baseUrl: String, key: String): Boolean = false
    suspend fun checkProviderKey(id: String, key: String): Pair<KeyState, Int?> = KeyState.Unknown to null
    suspend fun addCatalogProvider(id: String, key: String): Boolean = false
    suspend fun removeProvider(id: String): Boolean = false
    fun openProviderSite(id: String) {}
    suspend fun setMemoryOn(on: Boolean): Boolean = false
    suspend fun setMemoryAuto(on: Boolean): Boolean = false
    suspend fun saveMemory(id: Long?, text: String, target: MemoryTarget): Boolean = false
    suspend fun removeMemory(id: Long): Boolean = false
    suspend fun clearMemory(): Boolean = false
    fun manageKeysOnSite() {}
    suspend fun deleteKey(): Boolean = false
    fun setTheme(value: String) {}
    fun setLanguage(tag: String) {}
    fun setCodeSize(size: Int) {}
    fun setHaptics(on: Boolean) {}
    fun setTextScalePercent(percent: Int) {}
    fun setHighContrast(on: Boolean) {}
    fun setReducedMotion(on: Boolean) {}
    fun setAnnounceSummaries(on: Boolean) {}
    fun setDeveloperMode(on: Boolean) {}
    suspend fun setShowCodingView(on: Boolean): Boolean = false
    fun setDirectWebSearch(provider: String, customUrl: String) {}
    fun setImageGenProvider(provider: String) {}
    fun setAutoApprove(auto: Boolean) {}
    fun setClipboard(on: Boolean) {}
    fun setThirdPartyPlugins(on: Boolean) {}
    fun setNetworkFull(on: Boolean) {}
    fun allowNetworkHost(host: String) {}
    fun removeNetworkHost(host: String) {}
    fun setWorkspaceShared(shared: Boolean) {}
    suspend fun setAgentLimit(current: com.dsh.core.data.AgentLimitValue, value: Long?): Boolean = false
    suspend fun setWebSearchApi(on: Boolean): Boolean = false
    suspend fun setWebSendQuestion(on: Boolean): Boolean = false
    suspend fun readInstruction(scope: com.dsh.feature.settings.logic.InstructionScope): Result<String?> = Result.success(null)
    suspend fun saveInstruction(scope: com.dsh.feature.settings.logic.InstructionScope, text: String): Boolean = false
    suspend fun deleteInstruction(scope: com.dsh.feature.settings.logic.InstructionScope): Boolean = false
    suspend fun gitHubBegin(): Result<com.dsh.core.designsystem.kit.DeviceCodeView> = Result.failure(UnsupportedOperationException())
    suspend fun gitHubAwait(): Result<String> = Result.failure(UnsupportedOperationException())
    fun gitHubErrorOf(t: Throwable): com.dsh.core.designsystem.kit.DeviceSignInError = com.dsh.core.designsystem.kit.DeviceSignInError.NotConfigured
    fun gitHubSignOut() {}
    suspend fun mcpAdd(http: Boolean, name: String, where: String, token: String?): Boolean = false
    suspend fun mcpSave(
        http: Boolean,
        name: String,
        where: String,
        token: String?,
        envSecrets: Map<String, String> = emptyMap(),
        editing: Boolean = false,
    ): Boolean = mcpAdd(http, name, where, token)
    suspend fun mcpRemove(name: String): Boolean = false
    suspend fun mcpInspect(name: String): com.dsh.core.model.McpLiveInspection? = null
    suspend fun mcpReconnect(name: String): com.dsh.core.model.McpLiveSummary? = null
    suspend fun mcpTrustProject(sha256: String): Boolean = false
    suspend fun mcpRevokeProject(): Boolean = false
    suspend fun saveSubagent(spec: com.dsh.feature.settings.logic.SubagentSpec): Boolean = false
    suspend fun deleteSubagent(id: String, scope: com.dsh.feature.settings.logic.ConfigScope, fileName: String? = null): Boolean = false
    suspend fun saveHook(
        editIndex: Int?,
        rule: com.dsh.feature.settings.logic.HookRule,
        expectedFingerprint: String? = null,
        expectedOccurrence: Int = 0,
        expectedRevision: String? = null,
    ): Boolean = false
    suspend fun deleteHook(
        index: Int,
        scope: com.dsh.feature.settings.logic.ConfigScope,
        expectedFingerprint: String? = null,
        expectedOccurrence: Int = 0,
        expectedRevision: String? = null,
    ): Boolean = false
    suspend fun hooksTrustProject(sha256: String): Boolean = false
    suspend fun hooksRevokeProject(): Boolean = false
    suspend fun saveSkill(spec: com.dsh.feature.settings.logic.SkillSpec): Boolean = false
    suspend fun deleteSkill(id: String, scope: com.dsh.feature.settings.logic.ConfigScope, fileName: String? = null): Boolean = false
    suspend fun lspSetEnabled(id: String, enabled: Boolean): Boolean = false
    suspend fun lspAdd(id: String, name: String, command: String, args: List<String>, extensionToLanguage: Map<String, String>): Boolean = false
    suspend fun lspRemove(id: String): Boolean = false
    fun setLspAutoFeedErrors(on: Boolean) {}
    suspend fun lspInstall(id: String): Result<Unit> = Result.success(Unit)
    fun setAllowLanLocalModels(on: Boolean) {}
    suspend fun sshGenerateKey(hostId: String, comment: String = ""): Result<SshKeyUi> = Result.failure(UnsupportedOperationException())
    suspend fun sshImportKey(hostId: String, privateKeyPem: String): Result<SshKeyUi> = Result.failure(UnsupportedOperationException())
    suspend fun sshDeleteKey(hostId: String): Boolean = false
    suspend fun sshAddKnownHost(entry: String): Boolean = false
    suspend fun sshStartForward(hostId: String, localPort: Int, remotePort: Int): Result<SshTunnelUi> = Result.failure(UnsupportedOperationException())
    suspend fun sshStopForward(tunnelId: String): Boolean = false
    fun openLocalPortInBrowser(localPort: Int) {}
    suspend fun restartHost(): Boolean = true
    suspend fun setHostRunning(run: Boolean): Boolean = true
    fun setSleep(minutes: Int) {}
    fun setKeepBg(on: Boolean) {}
    fun pairRemote() {}
    suspend fun selectHost(hostId: String): String? = null
    suspend fun addGatewayHost(
        name: String,
        baseUrl: String,
        tlsFingerprint: String,
        token: String,
        transport: com.dsh.core.model.RemoteHostTransport = com.dsh.core.model.RemoteHostTransport.GATEWAY_HTTPS,
    ): String? = null
    suspend fun pairRemoteQr(
        qrJson: String,
        transport: com.dsh.core.model.RemoteHostTransport = com.dsh.core.model.RemoteHostTransport.GATEWAY_HTTPS,
    ): String? = null
    suspend fun addSshHost(record: com.dsh.core.model.RemoteHostRecord): String? = null
    suspend fun replaceHostToken(hostId: String, token: String): Boolean = false
    suspend fun removeHost(hostId: String) {}
    fun openTerminal() {}
    fun shareHostLog() {}
    suspend fun clean(kind: String): Long = 0
    fun exportSessions() {}
    fun restoreBackup() {}
    fun setBiometric(on: Boolean) {}
    suspend fun wipeAll() {}
    fun setNotifDone(on: Boolean) {}
    fun setNotifAsk(on: Boolean) {}
    fun setNotifAuto(value: String) {}
    fun openSystemNotifications() {}
    suspend fun checkUpdates(): String? = null
    fun reportProblem() {}
    fun whatsNew() {}
    fun licenses() {}
}

internal object NoActions : SettingsActions

/** Байты по-человечески: «3,1 ГБ», «410 МБ». */
@Composable
fun bytes(b: Long): String = formatBytes(b, stringArrayResource(R.array.st_units))

fun formatBytes(b: Long, units: Array<String>): String {
    var v = b.toDouble()
    var u = 0
    while (v >= 1000 && u < units.lastIndex) { v /= 1024; u++ }
    val s = if (v < 10 && u > 0) String.format(java.util.Locale.getDefault(), "%.1f", v) else String.format(java.util.Locale.getDefault(), "%.0f", v)
    return "$s ${units[u]}"
}
