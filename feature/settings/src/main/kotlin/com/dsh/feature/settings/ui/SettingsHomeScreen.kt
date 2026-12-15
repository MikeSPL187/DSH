package com.dsh.feature.settings.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.kit.DeviceSignInSheetBody
import com.dsh.core.designsystem.kit.DshStackScreen
import com.dsh.core.designsystem.kit.KSheet
import com.dsh.core.designsystem.kit.LocalRise
import com.dsh.core.designsystem.kit.PageStack
import com.dsh.core.designsystem.kit.SBar
import com.dsh.core.designsystem.kit.ToastHost
import com.dsh.core.designsystem.kit.ToastState
import com.dsh.core.designsystem.kit.display
import com.dsh.core.designsystem.kit.rememberToast
import com.dsh.core.designsystem.kit.small
import com.dsh.feature.settings.R
import com.dsh.feature.settings.logic.InstructionScope
import com.dsh.feature.settings.logic.ProviderCatalog
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal const val LIMIT_SHEET = "limit:"
internal const val MCP_SHEET = "mcp:"
internal const val LSP_SHEET = "lsp:"
internal const val HOST_SHEET = "host:"
internal const val PROV_SHEET = "prov:"
internal const val MEM_SHEET = "mem:"
internal const val SUBAGENT_SHEET = "subagent_edit"
internal const val HOOK_SHEET = "hook_edit"
internal const val SKILL_SHEET = "skill_edit"
internal const val MCP_OAUTH_SHEET = "mcp_oauth"

@Composable
internal fun pageTitle(p: StPage): String = stringResource(
    when (p) {
        StPage.Root -> R.string.st_title
        StPage.Models -> R.string.st_models
        StPage.Expenses -> R.string.st_expenses
        StPage.Tools -> R.string.st_tools
        StPage.Look -> R.string.st_look
        StPage.Accessibility -> R.string.st_accessibility
        StPage.Agent -> R.string.st_agent
        StPage.Host -> R.string.st_host
        StPage.HostAdd -> R.string.st_host_add_title
        StPage.Storage -> R.string.st_storage
        StPage.Security -> R.string.st_security
        StPage.Notif -> R.string.st_notif
        StPage.About -> R.string.st_about
        StPage.Instructions -> R.string.st_inst
        StPage.GitHub -> R.string.st_gh
        StPage.Mcp -> R.string.st_mcp
        StPage.McpAdd -> R.string.st_mcp_new
        StPage.Lsp -> R.string.st_lsp
        StPage.LspAdd -> R.string.st_lsp_new
        StPage.ProvAdd -> R.string.st_pv_add
        StPage.ProvKey -> R.string.st_models
        StPage.Memory -> R.string.st_mem
        StPage.Subagents -> R.string.st_subagents
        StPage.Hooks -> R.string.st_hooks
        StPage.Skills -> R.string.st_skills
    },
)

@Composable
internal fun pageSub(p: StPage, ui: SettingsUi): String? = when (p) {
    StPage.Root -> "DSH ${ui.appVersion}"
    StPage.Models -> stringResource(R.string.st_models_sub)
    StPage.Expenses -> stringResource(R.string.st_expenses_sub)
    StPage.Tools -> stringResource(R.string.st_tools_sub)
    StPage.Look -> stringResource(R.string.st_look_sub)
    StPage.Accessibility -> stringResource(R.string.st_accessibility_sub)
    StPage.Agent -> stringResource(R.string.st_agent_sub)
    StPage.Host -> stringResource(R.string.st_host_sub)
    StPage.Storage -> stringResource(R.string.st_storage_sub)
    StPage.Security -> stringResource(R.string.st_security_sub)
    StPage.GitHub -> stringResource(R.string.st_gh_sub)
    StPage.Mcp -> stringResource(R.string.st_mcp_sub)
    StPage.Lsp -> stringResource(R.string.st_lsp_sub)
    StPage.ProvAdd -> stringResource(R.string.st_pv_add_page_sub)
    StPage.Memory -> stringResource(R.string.st_mem_sub)
    StPage.Subagents -> stringResource(R.string.st_subagents_sub)
    StPage.Hooks -> stringResource(R.string.st_hooks_sub)
    StPage.Skills -> stringResource(R.string.st_skills_sub)
    else -> null
}

/**
 * «Настройки» Дизайн-системы 2.0: корень с профилем и мгновенным поиском (`28-1`, `62-1`),
 * вложенные страницы (включая `Accessibility`, `Tools`, `Expenses`) и модальные листы.
 */
@Composable
fun SettingsHomeScreen(
    ui: SettingsUi,
    onClose: () -> Unit,
    actions: SettingsActions = NoActions,
    initialPage: StPage = StPage.Root,
    toast: ToastState = rememberToast(),
    initialSheet: String? = null,
    initialProvider: String = "anthropic",
    initialProviderKey: String = "",
    markdown: (@Composable (String) -> Unit)? = null,
    onPageChanged: (StPage) -> Unit = {},
    initialInstructionScope: InstructionScope? = null,
) {
    val stack = rememberSaveable(
        saver = listSaver<PageStack<StPage>, String>(
            save = { it.entries.map { page -> page.name } },
            restore = { names ->
                PageStack(StPage.valueOf(names.first())).also { st ->
                    names.drop(1).forEach { st.push(StPage.valueOf(it)) }
                }
            },
        ),
    ) { PageStack(StPage.Root).also { if (initialPage != StPage.Root) it.push(initialPage) } }
    LaunchedEffect(initialPage) {
        if (initialPage != StPage.Root && stack.top != initialPage) {
            stack.resetTo(StPage.Root)
            stack.push(initialPage)
        }
    }
    LaunchedEffect(stack.top) { onPageChanged(stack.top) }
    val editor = rememberSaveable(
        saver = listSaver<InstructionEditor, String>(
            save = {
                val totalChars = (it.saved?.length ?: 0) + (it.draft?.length ?: 0)
                if (totalChars <= 100_000) {
                    listOf(
                        it.scope.name,
                        it.saved?.let { s -> "1:$s" } ?: "0",
                        it.draft?.let { d -> "1:$d" } ?: "0",
                        if (it.loaded) "1" else "0",
                        if (it.failed) "1" else "0",
                        if (it.preview) "1" else "0",
                    )
                } else {
                    listOf(it.scope.name, "0", "0", "0", "0", if (it.preview) "1" else "0")
                }
            },
            restore = { vals ->
                val targetScope = runCatching { InstructionScope.valueOf(vals[0]) }.getOrDefault(InstructionScope.GLOBAL)
                InstructionEditor().apply {
                    open(targetScope)
                    saved = vals.getOrNull(1)?.takeIf { it.startsWith("1:") }?.drop(2)
                    draft = vals.getOrNull(2)?.takeIf { it.startsWith("1:") }?.drop(2)
                    loaded = vals.getOrNull(3) == "1"
                    failed = vals.getOrNull(4) == "1"
                    preview = vals.getOrNull(5) == "1"
                }
            },
        ),
    ) { InstructionEditor().apply { if (initialInstructionScope != null) open(initialInstructionScope) } }
    LaunchedEffect(initialPage, initialInstructionScope) {
        if (initialPage == StPage.Instructions && initialInstructionScope != null) {
            editor.open(initialInstructionScope)
        }
    }
    val scope = rememberCoroutineScope()
    val resources = LocalContext.current.resources
    val savedMsg = stringResource(R.string.st_inst_saved)
    val failedMsg = stringResource(R.string.st_inst_failed)
    val signedOutMsg = stringResource(R.string.st_gh_signed_out)

    var sheet by rememberSaveable { mutableStateOf(initialSheet) }
    var editingMcpName by rememberSaveable { mutableStateOf<String?>(null) }
    var oauthMcpName by rememberSaveable { mutableStateOf<String?>(null) }
    var oauthMcpUrl by rememberSaveable { mutableStateOf("") }
    var oauthMcpEdit by rememberSaveable { mutableStateOf(false) }
    val oauthMcpTarget = oauthMcpName?.let { Triple(it, oauthMcpUrl, oauthMcpEdit) }
    var editingSubagentKey by rememberSaveable { mutableStateOf<String?>(null) }
    var editingHookKey by rememberSaveable { mutableStateOf<String?>(null) }
    var editingSkillKey by rememberSaveable { mutableStateOf<String?>(null) }
    var provSel by rememberSaveable { mutableStateOf(initialProvider) }
    var rise by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) { delay(900); rise = false }

    val editingMcp = editingMcpName?.let { name -> ui.mcp.servers.firstOrNull { it.name == name } }
    val editingSubagent = editingSubagentKey?.let { key -> ui.subagents.items.firstOrNull { "${it.scope.name}|${it.id}|${it.fileName.orEmpty()}" == key } }
    val editingHook = editingHookKey?.let { key -> ui.hooks.rules.firstOrNull { "${it.scope.name}|${it.fingerprint}|${it.occurrence}" == key } }
    val editingSkill = editingSkillKey?.let { key -> ui.skills.items.firstOrNull { "${it.scope.name}|${it.id}|${it.fileName.orEmpty()}" == key } }

    val limitName = sheet?.removePrefix(LIMIT_SHEET)?.takeIf { sheet?.startsWith(LIMIT_SHEET) == true }
    var lastLimit by remember { mutableStateOf<com.dsh.core.data.AgentLimitValue?>(null) }
    ui.limits.firstOrNull { it.limit.name == limitName }?.let { lastLimit = it }

    val mcpName = sheet?.removePrefix(MCP_SHEET)?.takeIf { sheet?.startsWith(MCP_SHEET) == true }
    var lastMcp by remember { mutableStateOf<McpRow?>(null) }
    ui.mcp.servers.firstOrNull { it.name == mcpName }?.let { lastMcp = it }

    val lspId = sheet?.removePrefix(LSP_SHEET)?.takeIf { sheet?.startsWith(LSP_SHEET) == true }
    var lastLsp by remember { mutableStateOf<LspRow?>(null) }
    ui.lsp.servers.firstOrNull { it.id == lspId }?.let { lastLsp = it }

    val provId = sheet?.removePrefix(PROV_SHEET)?.takeIf { sheet?.startsWith(PROV_SHEET) == true }
    var lastProv by remember { mutableStateOf<ProviderRow?>(null) }
    ui.customProviders.firstOrNull { it.id == provId }?.let { lastProv = it }

    val memKey = sheet?.removePrefix(MEM_SHEET)?.takeIf { sheet?.startsWith(MEM_SHEET) == true }
    var lastMem by remember { mutableStateOf<MemoryRow?>(null) }
    if (memKey != null) lastMem = ui.memory.rows.firstOrNull { it.id.toString() == memKey }
    var memForProject by remember { mutableStateOf(false) }
    if (memKey != null) memForProject = memKey == "newp"

    val hostKey = sheet?.removePrefix(HOST_SHEET)?.takeIf { sheet?.startsWith(HOST_SHEET) == true }
    var lastHost by remember { mutableStateOf<RemoteHostRow?>(null) }
    ui.remotes.firstOrNull { it.id == hostKey }?.let { lastHost = it }

    val limitSheetOpen = limitName != null && lastLimit != null
    val mcpSheetOpen = mcpName != null && lastMcp != null
    val oauthSheetOpen = sheet == MCP_OAUTH_SHEET && oauthMcpTarget != null
    val subagentSheetOpen = sheet == SUBAGENT_SHEET && (editingSubagentKey == null || editingSubagent != null)
    val hookSheetOpen = sheet == HOOK_SHEET && (editingHookKey == null || editingHook != null)
    val skillSheetOpen = sheet == SKILL_SHEET && (editingSkillKey == null || editingSkill != null)
    val lspSheetOpen = lspId != null && lastLsp != null
    val provSheetOpen = provId != null && lastProv != null
    val memSheetOpen = memKey != null && (memKey == "new" || memKey == "newp" || lastMem != null)
    val hostSheetOpen = hostKey != null && lastHost != null
    val anySheetOpen = sheet in setOf(
        "key", "provider", "ollama", "lmstudio", "model", "automodel", "github", "discard",
        HOST_STOP_SHEET, A11Y_SHORTCUTS_SHEET, TOOL_LOG_SHEET,
    ) || limitSheetOpen || mcpSheetOpen || oauthSheetOpen || subagentSheetOpen || hookSheetOpen ||
        skillSheetOpen || lspSheetOpen || provSheetOpen || memSheetOpen || hostSheetOpen

    DshStackScreen(
        stack = stack,
        onClose = onClose,
        sheetOpen = anySheetOpen,
        bar = { p, back ->
            if (p == StPage.Instructions) {
                val r = ui.instructions.firstOrNull { it.scope == editor.scope }
                SBar(r?.name ?: pageTitle(p), r?.let { stringResource(instructionScopeTitle(it.scope)) }, { if (editor.dirty) sheet = "discard" else back() }, backDescription = stringResource(R.string.st_back))
            } else if (p == StPage.ProvKey) {
                val spec = ProviderCatalog.spec(provSel)
                SBar(spec?.name.orEmpty(), spec?.let { stringResource(R.string.st_pv_key_sub, it.by) }, back, backDescription = stringResource(R.string.st_back))
            } else {
                SBar(pageTitle(p), pageSub(p, ui), back, backDescription = stringResource(R.string.st_back))
            }
        },
        overlay = {
            val effectiveAllowLan = ui.allowLanLocalModels
            KSheet(sheet == "key", onDismiss = { sheet = null }) {
                KeySheet(custom = false, actions, toast, hasExistingKey = ui.keyLast4 != null) { sheet = null }
            }
            KSheet(sheet == "provider", onDismiss = { sheet = null }) {
                KeySheet(custom = true, actions, toast, allowLan = effectiveAllowLan) { sheet = null }
            }
            KSheet(sheet == "ollama", onDismiss = { sheet = null }) {
                KeySheet(custom = true, actions, toast, initialName = "Ollama", initialUrl = "http://127.0.0.1:11434", allowLan = effectiveAllowLan) { sheet = null }
            }
            KSheet(sheet == "lmstudio", onDismiss = { sheet = null }) {
                KeySheet(custom = true, actions, toast, initialName = "LM Studio", initialUrl = "http://127.0.0.1:1234/v1", allowLan = effectiveAllowLan) { sheet = null }
            }
            KSheet(sheet == "model", onDismiss = { sheet = null }) {
                ModelSheet(stringResource(R.string.st_model_default), ui.models, ui.defaultModel, ui.reasoningLevels, ui.reasoningIndex) { m, r -> actions.setDefaultModel(m, r); sheet = null }
            }
            KSheet(sheet == "automodel", onDismiss = { sheet = null }) {
                ModelSheet(stringResource(R.string.st_for_auto), ui.models, ui.autoModelName, ui.reasoningLevels, ui.autoReasoningIndex) { m, r -> actions.setAutomationModel(m, r); sheet = null }
            }
            KSheet(sheet == HOST_STOP_SHEET, onDismiss = { sheet = null }) {
                HostStopConfirmSheet(ui, actions, toast) { sheet = null }
            }
            KSheet(sheet == A11Y_SHORTCUTS_SHEET, onDismiss = { sheet = null }) {
                KeyboardShortcutsSheet { sheet = null }
            }
            KSheet(sheet == TOOL_LOG_SHEET, onDismiss = { sheet = null }) {
                ToolLogSheet(ui.recentToolCalls) { sheet = null }
            }
            KSheet(limitSheetOpen, onDismiss = { sheet = null }) {
                lastLimit?.let { v -> AgentLimitSheet(v, actions::setAgentLimit, toast) { sheet = null } }
            }
            KSheet(sheet == "github", onDismiss = { sheet = null }) {
                DeviceSignInSheetBody(
                    begin = actions::gitHubBegin,
                    await = actions::gitHubAwait,
                    errorOf = actions::gitHubErrorOf,
                    onSignedIn = { login ->
                        sheet = null
                        val clean = login.trim()
                        val msg = if (clean.isEmpty()) resources.getString(R.string.st_gh_signed_unknown) else resources.getString(R.string.st_gh_signed, clean)
                        toast.show(msg)
                    },
                    onToast = { toast.show(it) },
                )
            }
            KSheet(mcpSheetOpen, onDismiss = { sheet = null }) {
                lastMcp?.let { r ->
                    McpSheet(
                        row = r,
                        a = actions,
                        toast = toast,
                        onEdit = { target -> editingMcpName = target.name; stack.push(StPage.McpAdd) },
                        onOAuth = { target ->
                            oauthMcpName = target.name
                            oauthMcpUrl = target.where
                            oauthMcpEdit = true
                            sheet = MCP_OAUTH_SHEET
                        },
                    ) { sheet = null }
                }
            }
            KSheet(oauthSheetOpen, onDismiss = { sheet = null }) {
                oauthMcpTarget?.let { (oName, oUrl, oEdit) ->
                    McpOAuthSheet(
                        initialServerName = oName,
                        initialServerUrl = oUrl,
                        existingEditing = oEdit,
                        existingNames = ui.mcp.servers.map { it.name },
                        a = actions,
                        toast = toast,
                        onSignedIn = {
                            if (stack.top == StPage.McpAdd) {
                                editingMcpName = null
                                stack.pop()
                            }
                        },
                    ) { sheet = null }
                }
            }
            KSheet(subagentSheetOpen, onDismiss = { sheet = null }) {
                SubagentEditorSheet(
                    editing = editingSubagent,
                    a = actions,
                    toast = toast,
                    existingItems = ui.subagents.items,
                    availableModels = ui.subagents.availableModels.ifEmpty { ui.models },
                ) { sheet = null }
            }
            KSheet(hookSheetOpen, onDismiss = { sheet = null }) {
                HookEditorSheet(editingHook, actions, toast) { sheet = null }
            }
            KSheet(skillSheetOpen, onDismiss = { sheet = null }) {
                SkillEditorSheet(editingSkill, actions, toast, ui.skills.items) { sheet = null }
            }
            KSheet(lspSheetOpen, onDismiss = { sheet = null }) {
                lastLsp?.let { r -> LspSheet(r, actions, toast, rootfsReady = ui.lsp.rootfsReady) { sheet = null } }
            }
            KSheet(provSheetOpen, onDismiss = { sheet = null }) {
                lastProv?.let { r ->
                    ProviderSheet(r, actions, toast, onReplace = if (isCatalogProviderRow(r)) ({ sheet = null; provSel = r.id; stack.push(StPage.ProvKey) }) else null) { sheet = null }
                }
            }
            KSheet(memSheetOpen, onDismiss = { sheet = null }) {
                MemorySheet(ui.memory, lastMem, memForProject, actions, toast) { sheet = null }
            }
            KSheet(hostSheetOpen, onDismiss = { sheet = null }) {
                lastHost?.let { r -> HostDetailSheet(r, actions, toast) { sheet = null } }
            }
            KSheet(sheet == "discard", onDismiss = { sheet = null }) {
                DiscardSheet(
                    onDrop = { sheet = null; editor.draft = editor.saved; stack.pop() },
                    onKeep = {
                        val text = editor.draft.orEmpty()
                        sheet = null
                        scope.launch {
                            if (actions.saveInstruction(editor.scope, text)) { editor.saved = text; toast.show(savedMsg); stack.pop() } else toast.show(failedMsg)
                        }
                    },
                )
            }
            ToastHost(toast)
        },
    ) { p ->
        CompositionLocalProvider(LocalRise provides (rise && p == StPage.Root)) {
            when (p) {
                StPage.Root -> SettingsRootPage(ui, actions, stack::push)
                StPage.Models -> ModelsPage(
                    ui = ui,
                    a = actions,
                    toast = toast,
                    onSheet = { sheet = it },
                    onDeleted = { stack.pop() },
                    onAddProvider = { stack.push(StPage.ProvAdd) },
                    onOpenExpenses = { stack.push(StPage.Expenses) },
                )
                StPage.Expenses -> ExpensesPage(ui)
                StPage.Tools -> ToolsOverviewPage(ui, actions, stack::push) { sheet = TOOL_LOG_SHEET }
                StPage.ProvAdd -> ProviderAddPage(
                    ui = ui,
                    toast = toast,
                    onPick = { provSel = it; stack.push(StPage.ProvKey) },
                    onCustom = { sheet = "provider" },
                    onOllama = { sheet = "ollama" },
                    onLmStudio = { sheet = "lmstudio" },
                    onToggleAllowLan = { actions.setAllowLanLocalModels(it) },
                )
                StPage.ProvKey -> ProviderKeyPage(provSel, actions, toast, initialProviderKey) { while (stack.top != StPage.Models && stack.top != StPage.Root) stack.pop() }
                StPage.Look -> SettingsLookPage(ui, actions, toast) { stack.push(StPage.Accessibility) }
                StPage.Accessibility -> AccessibilityPage(ui, actions) { sheet = A11Y_SHORTCUTS_SHEET }
                StPage.Agent -> AgentPage(ui, actions, toast, stack::push, onInstruction = { editor.open(it); stack.push(StPage.Instructions) }) { sheet = LIMIT_SHEET + it.name }
                StPage.Host -> HostPage(
                    ui = ui,
                    a = actions,
                    toast = toast,
                    onOpenHost = { sheet = HOST_SHEET + it },
                    onAddHost = { stack.push(StPage.HostAdd) },
                    onRequestStopHost = { sheet = HOST_STOP_SHEET },
                )
                StPage.HostAdd -> HostAddPage(actions, toast) { stack.pop() }
                StPage.Storage -> StoragePage(ui, actions, toast)
                StPage.Security -> SecurityPage(ui, actions, toast, stack::push)
                StPage.Notif -> NotifPage(ui, actions)
                StPage.About -> AboutPage(ui, actions, toast)
                StPage.Mcp -> McpPage(ui.mcp, actions, toast, onOpen = { sheet = MCP_SHEET + it }) { editingMcpName = null; stack.push(StPage.McpAdd) }
                StPage.McpAdd -> McpAddPage(
                    ui = ui.mcp,
                    a = actions,
                    toast = toast,
                    editing = editingMcp,
                    onOpenOAuth = { oName, oUrl, oEdit ->
                        oauthMcpName = oName
                        oauthMcpUrl = oUrl
                        oauthMcpEdit = oEdit
                        sheet = MCP_OAUTH_SHEET
                    },
                ) { editingMcpName = null; stack.pop() }
                StPage.Subagents -> SubagentsPage(
                    ui = ui.subagents,
                    onEdit = { editingSubagentKey = "${it.scope.name}|${it.id}|${it.fileName.orEmpty()}"; sheet = SUBAGENT_SHEET },
                    onAdd = { editingSubagentKey = null; sheet = SUBAGENT_SHEET },
                )
                StPage.Hooks -> HooksPage(
                    ui = ui.hooks,
                    onEdit = { editingHookKey = "${it.scope.name}|${it.fingerprint}|${it.occurrence}"; sheet = HOOK_SHEET },
                    onAdd = { editingHookKey = null; sheet = HOOK_SHEET },
                    a = actions,
                    toast = toast,
                )
                StPage.Skills -> SkillsPage(
                    ui = ui.skills,
                    onEdit = { editingSkillKey = "${it.scope.name}|${it.id}|${it.fileName.orEmpty()}"; sheet = SKILL_SHEET },
                    onAdd = { editingSkillKey = null; sheet = SKILL_SHEET },
                )
                StPage.Lsp -> LspPage(ui.lsp, actions, toast, onOpen = { sheet = LSP_SHEET + it }) { stack.push(StPage.LspAdd) }
                StPage.LspAdd -> LspAddPage(ui.lsp, actions, toast) { stack.pop() }
                StPage.Memory -> MemoryPage(ui.memory, actions, toast) { id, here -> sheet = MEM_SHEET + (id?.toString() ?: if (here) "newp" else "new") }
                StPage.GitHub -> GitHubPage(ui.github, onSignIn = { sheet = "github" }) { actions.gitHubSignOut(); toast.show(signedOutMsg) }
                StPage.Instructions -> {
                    BackHandler(enabled = editor.dirty && sheet == null) { sheet = "discard" }
                    InstructionsPage(ui.instructions, editor, actions, toast, markdown, onDeleted = { stack.pop() })
                }
            }
        }
    }
}

@Composable
internal fun VersionFooter(ui: SettingsUi, modifier: Modifier = Modifier, build: Boolean = false, top: Int = 22) {
    Column(modifier.fillMaxWidth().padding(top = top.dp, bottom = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("DSH ${ui.appVersion}" + if (build && ui.appBuild > 0) " (${ui.appBuild})" else "", style = display(15.sp, 20.sp), color = Dsh.colors.soft)
        val parts = if (build) {
            listOfNotNull(ui.hostVersion?.let { "Host $it" }, ui.sdkVersion?.let { "SDK $it" })
        } else {
            listOfNotNull(ui.hostVersion?.let { "Host $it" }, ui.distro, ui.androidVersion.ifBlank { null })
        }
        Text(parts.joinToString(" · "), style = small(12.5.sp, 20.sp), color = Dsh.colors.muted, textAlign = TextAlign.Center)
    }
}
