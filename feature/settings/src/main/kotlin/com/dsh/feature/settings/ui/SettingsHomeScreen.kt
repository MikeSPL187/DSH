package com.dsh.feature.settings.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.kit.*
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

private val PageIcon = mapOf(
    StPage.Models to ("key" to Si.c1),
    StPage.Look to ("sun" to Si.c8),
    StPage.Agent to ("spark" to Si.c2),
    StPage.Host to ("server" to Si.c3),
    StPage.Storage to ("hdd2" to Si.c6),
    StPage.Security to ("shield" to Si.c5),
    StPage.Notif to ("bell" to Si.c4),
    StPage.About to ("info" to Si.c6),
    StPage.Mcp to ("puzzle" to Si.c7),
    StPage.Lsp to ("code" to Si.c2),
    StPage.Memory to ("mem" to Si.c3),
    StPage.Subagents to ("cpu" to Si.c2),
    StPage.Hooks to ("bolt" to Si.c4),
    StPage.Skills to ("book" to Si.c3),
    StPage.GitHub to ("git" to Si.c6),
)

internal val SearchableSettingsPages = listOf(
    StPage.Models,
    StPage.Look,
    StPage.Agent,
    StPage.Host,
    StPage.Storage,
    StPage.Security,
    StPage.Notif,
    StPage.About,
    StPage.Mcp,
    StPage.Memory,
    StPage.Lsp,
    StPage.Subagents,
    StPage.Hooks,
    StPage.Skills,
    StPage.GitHub,
)

@Composable
private fun pageTitle(p: StPage): String = stringResource(
    when (p) {
        StPage.Root -> R.string.st_title
        StPage.Models -> R.string.st_models
        StPage.Look -> R.string.st_look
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
private fun pageSub(p: StPage, ui: SettingsUi): String? = when (p) {
    StPage.Root -> "DSH ${ui.appVersion}"
    StPage.Models -> stringResource(R.string.st_models_sub)
    StPage.Look -> stringResource(R.string.st_look_sub)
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
 * «Настройки» по `#screen-settings` прототипа: корень с поиском, профилем и балансом,
 * вложенные страницы и листы ключа. [toast] общий с приложением — для итогов действий.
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
            restore = { names -> PageStack(StPage.valueOf(names.first())).also { st -> names.drop(1).forEach { st.push(StPage.valueOf(it)) } } },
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
    val anySheetOpen = sheet in setOf("key", "provider", "ollama", "lmstudio", "model", "automodel", "github", "discard") ||
        limitSheetOpen || mcpSheetOpen || oauthSheetOpen || subagentSheetOpen || hookSheetOpen ||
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
            } else SBar(pageTitle(p), pageSub(p, ui), back, backDescription = stringResource(R.string.st_back))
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
            KSheet(memSheetOpen, onDismiss = { sheet = null }) { MemorySheet(ui.memory, lastMem, memForProject, actions, toast) { sheet = null } }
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
                StPage.Root -> RootPage(ui, actions, stack::push)
                StPage.Models -> ModelsPage(ui, actions, toast, onSheet = { sheet = it }, onDeleted = { stack.pop() }, onAddProvider = { stack.push(StPage.ProvAdd) })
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
                StPage.Look -> LookPage(ui, actions, toast)
                StPage.Agent -> AgentPage(ui, actions, toast, stack::push, onInstruction = { editor.open(it); stack.push(StPage.Instructions) }) { sheet = LIMIT_SHEET + it.name }
                StPage.Host -> HostPage(ui, actions, toast, onOpenHost = { sheet = HOST_SHEET + it }, onAddHost = { stack.push(StPage.HostAdd) })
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
private fun RootPage(ui: SettingsUi, a: SettingsActions, go: (StPage) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val index = stringArrayResource(R.array.st_index)
    val themeName = themeLabel(ui.theme)
    FsView {
        FsSearch(query, { query = it }, stringResource(R.string.st_search), Modifier.padding(bottom = 12.dp).rise(0))
        if (query.isNotBlank()) {
            val pages = SearchableSettingsPages
            val titles = pages.map { pageTitle(it) }
            val needle = query.trim().lowercase()
            val hits = pages.indices.filter { i ->
                (titles[i] + " " + index.getOrElse(i) { "" }).lowercase().contains(needle)
            }
            if (hits.isEmpty()) FsEmpty(stringResource(R.string.st_nothing))
            else Gl { hits.forEach { i -> row { PageRow(pages[i], titles[i], null) { go(pages[i]) } } } }
            return@FsView
        }
        Profile(ui, Modifier.rise(1)) { go(StPage.Models) }
        StatRow(
            listOf(
                Triple(ui.balance ?: "—", stringResource(R.string.st_bal_balance), false),
                Triple(ui.today ?: "—", stringResource(R.string.st_bal_today), false),
                Triple(ui.monthSpent ?: "—", stringResource(R.string.st_bal_tokens), false),
            ),
            Modifier.padding(top = 8.dp).rise(2),
        )
        SubNote(stringResource(if (ui.usageIncomplete) R.string.st_usage_incomplete else R.string.st_usage_estimate))
        GLabel(stringResource(R.string.st_g_work), Modifier.rise(3))
        Gl(Modifier.rise(4)) {
            row { PageRow(StPage.Models, pageTitle(StPage.Models), ui.defaultModel.ifBlank { null }) { go(StPage.Models) } }
            row { PageRow(StPage.Agent, pageTitle(StPage.Agent), approveLabel(ui.autoApprove)) { go(StPage.Agent) } }
            row { StRow(pageTitle(StPage.GitHub), icon = DshGlyphs.get("git"), tile = Si.c6, value = ui.github.login?.let { if (it.isEmpty()) stringResource(R.string.st_gh_on) else "@$it" } ?: stringResource(R.string.st_gh_off), chevron = true, onClick = { go(StPage.GitHub) }) }
            row { PageRow(StPage.Memory, pageTitle(StPage.Memory), memoryValue(ui.memory)) { go(StPage.Memory) } }
            row { PageRow(StPage.Mcp, pageTitle(StPage.Mcp), mcpCount(ui.mcp)) { go(StPage.Mcp) } }
            row { PageRow(StPage.Lsp, pageTitle(StPage.Lsp), lspCount(ui.lsp)) { go(StPage.Lsp) } }
            row { StRow(stringResource(R.string.st_plugins), icon = DshGlyphs.Puzzle, tile = Si.c8, value = ui.pluginsOn?.let { pluralStringResource(R.plurals.st_plugins_on, it, it) } ?: "—", chevron = true, onClick = a::openPlugins) }
            row { StRow(stringResource(R.string.st_automation), icon = DshGlyphs.Clock, tile = Si.c7, value = pluralStringResource(R.plurals.st_auto_on, ui.automationsOn, ui.automationsOn), chevron = true, onClick = a::openAutomation) }
        }
        GLabel(stringResource(R.string.st_g_device), Modifier.rise(5))
        Gl(Modifier.rise(6)) {
            row { PageRow(StPage.Host, pageTitle(StPage.Host), stringResource(if (ui.hostRunning) R.string.st_host_running else R.string.st_host_stopped)) { go(StPage.Host) } }
            row { PageRow(StPage.Storage, pageTitle(StPage.Storage), ui.storage?.let { bytes(it.total) }) { go(StPage.Storage) } }
            row { PageRow(StPage.Notif, pageTitle(StPage.Notif), null) { go(StPage.Notif) } }
        }
        GLabel(stringResource(R.string.st_g_app), Modifier.rise(7))
        Gl(Modifier.rise(8)) {
            row { PageRow(StPage.Look, pageTitle(StPage.Look), themeName) { go(StPage.Look) } }
            row { PageRow(StPage.Security, pageTitle(StPage.Security), null) { go(StPage.Security) } }
            row { PageRow(StPage.About, pageTitle(StPage.About), ui.appVersion) { go(StPage.About) } }
        }
        VersionFooter(ui, Modifier.rise(9))
    }
}

@Composable
private fun PageRow(p: StPage, title: String, value: String?, onClick: () -> Unit) {
    val (ic, tile) = PageIcon.getValue(p)
    StRow(title, icon = DshGlyphs.get(ic), tile = tile, value = value, valueBelow = p == StPage.Models, chevron = true, onClick = onClick)
}

@Composable
private fun themeLabel(theme: String) = stringResource(
    when (theme) { "light" -> R.string.st_theme_light; "dark" -> R.string.st_theme_dark; else -> R.string.st_theme_system },
)

@Composable
private fun approveLabel(auto: Boolean?) = when (auto) {
    true -> stringResource(R.string.st_appr_auto_short)
    false -> stringResource(R.string.st_appr_ask_short)
    null -> null
}

/** Профиль `.st-prof`: аватар 52 с буквой, имя 18/600 и способ подключения. */
@Composable
private fun Profile(ui: SettingsUi, modifier: Modifier, onClick: () -> Unit) {
    val hasAnyProvider = ui.keyState != KeyState.None || ui.customProviders.isNotEmpty()
    val name = ui.accountName?.takeIf { it.isNotBlank() }
        ?: if (ui.keyState == KeyState.None && ui.customProviders.size == 1) ui.customProviders.first().name else ui.provider.ifBlank { "DSH" }
    val sub = when {
        ui.keyState != KeyState.None -> stringResource(R.string.st_prof_key, ui.provider)
        ui.customProviders.size == 1 -> stringResource(R.string.st_prof_provider_one, ui.customProviders.first().name)
        ui.customProviders.size > 1 -> pluralStringResource(R.plurals.st_prof_providers_n, ui.customProviders.size, ui.customProviders.size)
        else -> stringResource(R.string.st_prof_nokey)
    }
    val shape = RoundedCornerShape(22.dp)
    Row(
        modifier.actionSemantics(name, description = sub, action = onClick).fillMaxWidth().clip(shape).background(Dsh.colors.s1).border(1.dp, Dsh.colors.line, shape).rowClick(onClick = onClick).padding(15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            Modifier.size(52.dp).clip(CircleShape).background(Brush.linearGradient(listOf(Color(0xFFB05A1A), Color(0xFFB4384C)))),
            contentAlignment = Alignment.Center,
        ) { Text(name.trim().take(1).uppercase().ifEmpty { "D" }, style = body(20.sp, 24.sp, FontWeight.SemiBold), color = Color.White) }
        Column(Modifier.weight(1f)) {
            Text(name, style = display(18.sp, 23.sp), color = Dsh.colors.t1, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(sub, style = small(13.sp, 17.sp), color = if (!hasAnyProvider) Dsh.colors.warn else Dsh.colors.t2)
        }
        Icon(DshGlyphs.Right, null, tint = Dsh.colors.t3, modifier = Modifier.size(18.dp))
    }
}

@Composable
internal fun VersionFooter(ui: SettingsUi, modifier: Modifier = Modifier, build: Boolean = false, top: Int = 22) {
    Column(modifier.fillMaxWidth().padding(top = top.dp, bottom = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("DSH ${ui.appVersion}" + if (build && ui.appBuild > 0) " (${ui.appBuild})" else "", style = display(15.sp, 20.sp), color = Dsh.colors.t2)
        val parts = if (build) listOfNotNull(ui.hostVersion?.let { "Host $it" }, ui.sdkVersion?.let { "SDK $it" })
        else listOfNotNull(ui.hostVersion?.let { "Host $it" }, ui.distro, ui.androidVersion.ifBlank { null })
        Text(parts.joinToString(" · "), style = small(12.5.sp, 20.sp), color = Dsh.colors.t3, textAlign = TextAlign.Center)
    }
}
