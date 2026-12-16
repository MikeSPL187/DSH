package com.dsh.feature.settings.ui

import androidx.compose.animation.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshCobaltPanel
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTabs
import com.dsh.core.designsystem.DshTag
import com.dsh.core.designsystem.kit.DshStackScreen
import com.dsh.core.designsystem.kit.FsEmpty
import com.dsh.core.designsystem.kit.FsSearch
import com.dsh.core.designsystem.kit.FsSec
import com.dsh.core.designsystem.kit.FsView
import com.dsh.core.designsystem.kit.Gic
import com.dsh.core.designsystem.kit.Gl
import com.dsh.core.designsystem.kit.Gr
import com.dsh.core.designsystem.kit.IconBtn
import com.dsh.core.designsystem.kit.KSheet
import com.dsh.core.designsystem.kit.LocalRise
import com.dsh.core.designsystem.kit.PageStack
import com.dsh.core.designsystem.kit.PlIc
import com.dsh.core.designsystem.kit.SBar
import com.dsh.core.designsystem.kit.Spinner
import com.dsh.core.designsystem.kit.ToastHost
import com.dsh.core.designsystem.kit.ToastState
import com.dsh.core.designsystem.kit.Tone
import com.dsh.core.designsystem.kit.Tsw
import com.dsh.core.designsystem.kit.body
import com.dsh.core.designsystem.kit.mono
import com.dsh.core.designsystem.kit.rememberToast
import com.dsh.core.designsystem.kit.rise
import com.dsh.core.designsystem.kit.rowClick
import com.dsh.core.designsystem.kit.small
import com.dsh.core.designsystem.kit.touchOverflow
import com.dsh.feature.settings.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Режим инструмента: «Сразу», «Спросит», «Выкл.». */
enum class ToolMode { Auto, Ask, Off }

@Immutable
data class PluginTool(val name: String, val description: String?, val mode: ToolMode)

@Immutable
data class PluginPerm(val icon: String, val name: String, val value: String, val granted: Boolean, val note: String? = null)

@Immutable
data class PluginSetting(val key: String, val name: String, val options: List<String>, val selected: Int, val toggle: Boolean? = null)

@Immutable
data class PluginCall(val tool: String, val time: String, val duration: String, val status: String, val result: String)

@Immutable
data class PluginUi(
    val id: String,
    val name: String,
    val letter: String,
    val hue: Float,
    val native: Boolean,
    val version: String,
    val on: Boolean,
    val blocked: Boolean = false,
    val update: String? = null,
    val changelog: String? = null,
    val by: String? = null,
    val size: String? = null,
    val description: String = "",
    val compat: String? = null,
    val compatible: Boolean = true,
    val tools: List<PluginTool> = emptyList(),
    val perms: List<PluginPerm> = emptyList(),
    val settings: List<PluginSetting> = emptyList(),
    val pkg: String? = null,
    val cert: String? = null,
    val certWas: String? = null,
    val trustedAt: String? = null,
    val hasUi: Boolean = false,
    val calls: Int = 0,
    val errors: Int = 0,
    val last: Pair<String, String>? = null,
    val log: List<PluginCall> = emptyList(),
    val removable: Boolean = true,
    val error: String? = null,
    val hasSource: Boolean = false,
) {
    val asks: Int get() = tools.count { it.mode == ToolMode.Ask }
}

@Immutable
data class CatalogUi(val id: String, val name: String, val letter: String, val hue: Float, val description: String)

@Immutable
data class TrustCandidate(
    val id: String,
    val name: String,
    val letter: String,
    val hue: Float,
    val version: String,
    val pkg: String,
    val cert: String,
    val perms: List<PluginPerm>,
    val changed: Boolean = false,
)

enum class UninstallOutcome { REMOVED, PENDING_SYSTEM_DIALOG, FAILED }

interface PluginsActions {
    suspend fun toggle(id: String, on: Boolean): Boolean = true
    fun setToolMode(id: String, tool: String, mode: ToolMode) {}
    fun setSetting(id: String, key: String, value: Int) {}
    fun setSettingToggle(id: String, key: String, on: Boolean) {}
    fun open(id: String) {}
    fun ask(id: String) {}
    fun fixWithAgent(id: String, call: PluginCall?) {}
    fun openSource(id: String) {}
    suspend fun restart(id: String): Boolean = true
    suspend fun update(id: String): Boolean = true
    suspend fun updateAll(): List<String> = emptyList()
    suspend fun uninstall(id: String): Boolean = true
    suspend fun uninstallOutcome(id: String): UninstallOutcome =
        if (uninstall(id)) UninstallOutcome.REMOVED else UninstallOutcome.FAILED
    suspend fun install(catalogId: String): Boolean = true
    fun installFailure(): String? = null
    suspend fun installFromLink(link: String): Boolean = true
    fun installFromFile() {}
    fun createWithAgent() {}
    fun trust(candidateId: String) {}
    fun dismissTrust(candidateId: String) {}
}

private object NoPluginActions : PluginsActions

private sealed interface PlPage {
    data object List : PlPage
    data class Detail(val id: String) : PlPage
    data class Log(val id: String) : PlPage
}

/**
 * «Расширения» Дизайн-системы 2.0 (`26-1..27-4`, `42-2`, `49-3`, `63-3`):
 * вкладки `Установлены / Каталог / Журнал`, кобальтовая hero-панель, плоские списки,
 * листы подтверждения обновления (`49-3`), подробностей вызова (`27-3`) и блокировки (`27-4`).
 */
@Composable
fun PluginsHomeScreen(
    plugins: List<PluginUi>,
    catalog: List<CatalogUi>,
    onClose: () -> Unit,
    actions: PluginsActions = NoPluginActions,
    trust: TrustCandidate? = null,
    initialPlugin: String? = null,
    initialLog: Boolean = false,
    initialSheet: String? = null,
    catalogStatus: String? = null,
    toast: ToastState = rememberToast(),
    extraSection: (@Composable (pluginId: String) -> Unit)? = null,
) {
    val stack = rememberSaveable(
        saver = listSaver<PageStack<PlPage>, String>(
            save = { st ->
                st.entries.map { page ->
                    when (page) {
                        PlPage.List -> "list"
                        is PlPage.Detail -> "detail:${page.id}"
                        is PlPage.Log -> "log:${page.id}"
                    }
                }
            },
            restore = { encoded ->
                val pages = encoded.map { raw ->
                    when {
                        raw.startsWith("detail:") -> PlPage.Detail(raw.removePrefix("detail:"))
                        raw.startsWith("log:") -> PlPage.Log(raw.removePrefix("log:"))
                        else -> PlPage.List
                    }
                }.ifEmpty { listOf(PlPage.List) }
                PageStack(pages.first()).also { st -> pages.drop(1).forEach(st::push) }
            },
        ),
    ) {
        PageStack<PlPage>(PlPage.List).also {
            if (initialPlugin != null) it.push(PlPage.Detail(initialPlugin))
            if (initialPlugin != null && initialLog) it.push(PlPage.Log(initialPlugin))
        }
    }

    val scope = rememberCoroutineScope()
    var sheet by rememberSaveable { mutableStateOf(initialSheet) }
    var inspectedCall by remember { mutableStateOf<Triple<String, String, PluginCall>?>(null) }
    var rise by remember { mutableStateOf(true) }
    var fresh by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { delay(900); rise = false }
    LaunchedEffect(plugins.map { it.id }) {
        val top = stack.top
        val id = (top as? PlPage.Detail)?.id ?: (top as? PlPage.Log)?.id
        if (id != null && plugins.none { it.id == id }) stack.resetTo(PlPage.List)
    }

    val updateTargetId = sheet?.removePrefix("update:")?.takeIf { sheet?.startsWith("update:") == true }
    val updateTarget = updateTargetId?.let { id -> plugins.firstOrNull { it.id == id } }
    val blockedTargetId = sheet?.removePrefix("blocked:")?.takeIf { sheet?.startsWith("blocked:") == true }
    val blockedTarget = blockedTargetId?.let { id -> plugins.firstOrNull { it.id == id } }

    val enabled = plugins.count { it.on && !it.blocked }
    val updates = plugins.count { it.update != null }
    val pendingDialogMsg = stringResource(R.string.pl_uninstall_confirm_android)
    val failedMsg = stringResource(R.string.pl_failed)

    DshStackScreen(
        stack = stack,
        onClose = onClose,
        sheetOpen = sheet in setOf("add", "link") || updateTarget != null || blockedTarget != null || trust != null || inspectedCall != null,
        bar = { p, back ->
            val pl = when (p) {
                is PlPage.Detail -> plugins.find { it.id == p.id }
                is PlPage.Log -> plugins.find { it.id == p.id }
                else -> null
            }
            val (title, sub) = when (p) {
                PlPage.List -> stringResource(R.string.pl_title) to (
                    pluralStringResource(R.plurals.pl_on, enabled, enabled) +
                        if (updates > 0) " · " + pluralStringResource(R.plurals.pl_updates, updates, updates) else ""
                    )
                is PlPage.Log -> stringResource(R.string.pl_log_title) to pl?.name
                is PlPage.Detail -> (pl?.name ?: "") to pl?.let {
                    stringResource(if (it.native) R.string.pl_kind_native_full else R.string.pl_kind_host_full) + " · " + it.version
                }
            }
            SBar(title, sub, back, backDescription = stringResource(R.string.st_back)) {
                if (p == PlPage.List) IconBtn(DshGlyphs.Plus, stringResource(R.string.pl_install)) { sheet = "add" }
                else Spacer(Modifier.size(44.dp))
            }
        },
        overlay = {
            ToastHost(toast)
            KSheet(sheet == "add", onDismiss = { sheet = null }) {
                AddSheet(
                    onFile = { sheet = null; actions.installFromFile() },
                    onLink = { sheet = "link" },
                    onCreate = { sheet = null; actions.createWithAgent() },
                )
            }
            KSheet(sheet == "link", onDismiss = { sheet = null }) { LinkSheet(actions, toast) { sheet = null } }
            KSheet(updateTarget != null, onDismiss = { sheet = null }) {
                updateTarget?.let { target -> PluginUpdateConfirmSheet(target, actions, toast) { sheet = null } }
            }
            KSheet(blockedTarget != null, onDismiss = { sheet = null }) {
                blockedTarget?.let { target ->
                    val removedMsg = stringResource(R.string.pl_removed, target.name)
                    PluginBlockedSheet(
                        plugin = target,
                        onUninstall = {
                            scope.launch {
                                toast.show(
                                    when (actions.uninstallOutcome(target.id)) {
                                        UninstallOutcome.REMOVED -> removedMsg
                                        UninstallOutcome.PENDING_SYSTEM_DIALOG -> pendingDialogMsg
                                        UninstallOutcome.FAILED -> failedMsg
                                    },
                                )
                            }
                        },
                        onReinstall = { sheet = "add" },
                        onClose = { sheet = null },
                    )
                }
            }
            KSheet(inspectedCall != null, onDismiss = { inspectedCall = null }) {
                inspectedCall?.let { (plId, plName, call) ->
                    PluginCallDetailSheet(plName, plId, call, actions) { inspectedCall = null }
                }
            }
            KSheet(trust != null, onDismiss = { trust?.let { actions.dismissTrust(it.id) } }) {
                trust?.let { t ->
                    PluginTrustSheet(
                        t = t,
                        onCancel = { actions.dismissTrust(t.id) },
                        onTrust = { actions.trust(t.id); fresh = t.id },
                    )
                }
            }
        },
    ) { p ->
        CompositionLocalProvider(LocalRise provides (rise && p == PlPage.List)) {
            when (p) {
                PlPage.List -> PluginList(
                    plugins = plugins,
                    catalog = catalog,
                    catalogStatus = catalogStatus,
                    a = actions,
                    toast = toast,
                    fresh = fresh,
                    onFresh = { fresh = it },
                    open = { stack.push(PlPage.Detail(it)) },
                    onOpenCall = { plId, plName, call -> inspectedCall = Triple(plId, plName, call) },
                    onAdd = { sheet = "add" },
                )
                is PlPage.Detail -> plugins.find { it.id == p.id }?.let { item ->
                    PluginDetail(
                        p = item,
                        a = actions,
                        toast = toast,
                        onLog = { stack.push(PlPage.Log(item.id)) },
                        onReinstall = { sheet = "add" },
                        onRequestUpdate = { sheet = "update:${item.id}" },
                        onOpenBlocked = { sheet = "blocked:${item.id}" },
                        extra = extraSection,
                    )
                }
                is PlPage.Log -> plugins.find { it.id == p.id }?.let { item ->
                    PluginLog(item, actions) { call -> inspectedCall = Triple(item.id, item.name, call) }
                }
            }
        }
    }
}

@Composable
private fun PluginList(
    plugins: List<PluginUi>,
    catalog: List<CatalogUi>,
    catalogStatus: String?,
    a: PluginsActions,
    toast: ToastState,
    fresh: String?,
    onFresh: (String) -> Unit,
    open: (String) -> Unit,
    onOpenCall: (String, String, PluginCall) -> Unit,
    onAdd: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var activeTab by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf("all") }
    var updatingAll by remember { mutableStateOf(false) }

    val q = query.trim().lowercase()
    fun matches(p: PluginUi): Boolean {
        val f = when (filter) {
            "on" -> p.on && !p.blocked
            "host" -> !p.native
            "apk" -> p.native
            else -> true
        }
        return f && (q.isEmpty() || (p.name + " " + p.tools.joinToString(" ") { it.name }).lowercase().contains(q))
    }

    val blocked = plugins.filter { it.blocked }
    val ok = plugins.filter { !it.blocked && matches(it) }
    val upd = plugins.filter { it.update != null }
    val rec = catalog.filter { c -> plugins.none { it.id == c.id } }
    val allLogs = remember(plugins) { plugins.flatMap { p -> p.log.map { Triple(p.id, p.name, it) } } }
    val updatedMsg = stringResource(R.string.pl_updated_all)
    val failedMsg = stringResource(R.string.pl_failed)

    FsView {
        DshTabs(
            tabs = listOf(
                stringResource(R.string.pl_tab_installed),
                stringResource(R.string.pl_tab_catalog),
                stringResource(R.string.pl_tab_log),
            ),
            selectedIndex = activeTab,
            onSelect = { activeTab = it },
            scrollable = false,
        )
        Spacer(Modifier.height(12.dp))

        if (!catalogStatus.isNullOrBlank()) {
            DshNote(text = catalogStatus, kind = DshNoteKind.Warn, modifier = Modifier.padding(bottom = 10.dp))
        }

        when (activeTab) {
            1 -> {
                CreateCard(Modifier.padding(bottom = 12.dp).rise(0), onClick = a::createWithAgent)
                if (rec.isEmpty()) {
                    FsEmpty(stringResource(R.string.pl_catalog_empty), stringResource(R.string.pl_catalog_empty_hint))
                } else {
                    Gl {
                        rec.forEach { item -> row { CatalogRow(item, a, toast, onInstalled = onFresh) } }
                    }
                }
            }
            2 -> {
                if (allLogs.isEmpty()) {
                    FsEmpty(stringResource(R.string.pl_log_empty))
                } else {
                    Gl {
                        allLogs.forEach { (plId, plName, call) ->
                            row {
                                val (ic, tone) = when (call.status) {
                                    "err" -> DshGlyphs.X to Tone.Red
                                    "ask" -> DshGlyphs.Shield to Tone.Warn
                                    else -> DshGlyphs.Check to Tone.Ok
                                }
                                Gr(
                                    leading = { Gic(ic, tone) },
                                    onClick = { onOpenCall(plId, plName, call) },
                                    center = {
                                        Text("$plName · ${call.tool}", style = mono(13.sp), color = Dsh.colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(call.result, style = Dsh.type.footnote, color = if (call.status == "err") Dsh.colors.danger else Dsh.colors.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    },
                                ) {
                                    Column(horizontalAlignment = Alignment.End) {
                                        Text(call.time, style = Dsh.type.footnote, color = Dsh.colors.soft)
                                        Text(call.duration, style = mono(11.5.sp), color = Dsh.colors.muted)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            else -> {
                FsSearch(query, { query = it }, stringResource(R.string.pl_search), Modifier.padding(bottom = 10.dp).rise(0))
                Filters(
                    items = listOf(
                        Triple("all", stringResource(R.string.pl_f_all), plugins.size),
                        Triple("on", stringResource(R.string.pl_f_on), plugins.count { it.on && !it.blocked }),
                        Triple("host", "Host", plugins.count { !it.native }),
                        Triple("apk", stringResource(R.string.pl_f_native), plugins.count { it.native }),
                    ),
                    selected = filter,
                    onSelect = { filter = it },
                    modifier = Modifier.rise(1),
                )
                if (q.isEmpty()) CreateCard(Modifier.padding(top = 10.dp).rise(2), onClick = a::createWithAgent)
                if (blocked.isNotEmpty() && q.isEmpty()) {
                    FsSec(stringResource(R.string.pl_attention), Modifier.rise(3))
                    Column(Modifier.rise(4), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        blocked.forEach { p ->
                            AlertCard(
                                stringResource(R.string.pl_blocked_title, p.name),
                                stringResource(R.string.pl_blocked_sub),
                                Modifier.clip(RoundedCornerShape(DshSpace.cardRadius)).rowClick { open(p.id) },
                            ) { Icon(DshGlyphs.Right, null, tint = Dsh.colors.danger, modifier = Modifier.size(18.dp)) }
                        }
                    }
                }
                FsSec(
                    text = stringResource(R.string.pl_installed),
                    modifier = Modifier.rise(5),
                    count = ok.size.toString(),
                    trailing = if (upd.isNotEmpty() && q.isEmpty()) ({
                        Row(
                            Modifier
                                .touchOverflow()
                                .clip(RoundedCornerShape(10.dp))
                                .rowClick {
                                    if (!updatingAll) {
                                        updatingAll = true
                                        scope.launch {
                                            val names = try {
                                                a.updateAll()
                                            } finally {
                                                updatingAll = false
                                            }
                                            toast.show(if (names.isNotEmpty()) updatedMsg.format(names.joinToString(", ")) else failedMsg)
                                        }
                                    }
                                }
                                .padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (updatingAll) Spinner(Dsh.colors.accent, 12.dp)
                            Text(
                                if (updatingAll) stringResource(R.string.pl_updating) else stringResource(R.string.pl_update_all, upd.size),
                                style = small(13.sp, 16.sp, FontWeight.Medium),
                                color = Dsh.colors.accent,
                            )
                        }
                    }) else null,
                )
                if (ok.isNotEmpty()) {
                    Gl(Modifier.rise(6)) { ok.forEach { p -> row { PluginRow(p, p.id == fresh, a, toast) { open(p.id) } } } }
                } else if (plugins.isEmpty() && q.isEmpty()) {
                    EmptyInstalled(onAdd)
                } else {
                    FsEmpty(
                        if (q.isNotEmpty()) stringResource(R.string.pl_nothing_q, query.trim()) else stringResource(R.string.pl_nothing),
                        stringResource(R.string.pl_nothing_hint),
                    )
                }
                Text(
                    text = stringResource(R.string.pl_hint),
                    style = Dsh.type.footnote,
                    color = Dsh.colors.muted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 14.dp, bottom = 2.dp).rise(7),
                )
            }
        }
    }
}

private fun Modifier.layoutBleed(bleed: androidx.compose.ui.unit.Dp): Modifier = this.then(
    Modifier.layout { measurable, constraints ->
        val extra = bleed.roundToPx() * 2
        val p = measurable.measure(constraints.copy(minWidth = constraints.maxWidth + extra, maxWidth = constraints.maxWidth + extra))
        layout(constraints.maxWidth, p.height) { p.place(-extra / 2, 0) }
    },
)

@Composable
private fun Filters(items: List<Triple<String, String, Int>>, selected: String, onSelect: (String) -> Unit, modifier: Modifier) {
    val c = Dsh.colors
    Row(
        modifier.fillMaxWidth().layoutBleed(16.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items.forEach { (k, n, count) ->
            val on = k == selected
            Row(
                Modifier
                    .height(40.dp)
                    .clip(CircleShape)
                    .background(if (on) c.ink else c.low)
                    .then(if (on) Modifier else Modifier.border(1.dp, c.line, CircleShape))
                    .selectable(on, role = Role.Tab) { onSelect(k) }
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(n, style = body(13.5.sp, 17.sp), color = if (on) c.bg else c.soft)
                Text(count.toString(), style = small(12.sp, 15.sp), color = if (on) c.bg.copy(alpha = 0.72f) else c.muted)
            }
        }
    }
}

/** Фирменная кобальтовая CTA-панель «Создать плагин с агентом» (`26-1`/`26-2`). */
@Composable
private fun CreateCard(modifier: Modifier, onClick: () -> Unit) {
    DshCobaltPanel(modifier = modifier.rowClick(onClick = onClick), contentPadding = 16.dp) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(DshGlyphs.Spark, null, tint = Color.White, modifier = Modifier.size(22.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.pl_create), style = Dsh.type.itemTitle, color = Color.White)
                Text(stringResource(R.string.pl_create_sub), style = Dsh.type.footnote, color = Color.White.copy(alpha = 0.85f))
            }
            Icon(DshGlyphs.Right, null, tint = Color.White.copy(alpha = 0.85f), modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun PluginRow(p: PluginUi, fresh: Boolean, a: PluginsActions, toast: ToastState, onClick: () -> Unit) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    var toggling by remember(p.id) { mutableStateOf(false) }
    val bg = remember { Animatable(if (fresh) c.blueSoft else Color.Transparent) }
    LaunchedEffect(fresh) { if (fresh) { bg.snapTo(c.blueSoft); bg.animateTo(Color.Transparent, tween(1_600)) } }
    val onMsg = stringResource(R.string.pl_turned_on, p.name)
    val offMsg = stringResource(R.string.pl_turned_off, p.name)
    val failedMsg = stringResource(R.string.pl_failed)

    Row(
        Modifier.fillMaxWidth().background(bg.value).heightIn(min = 64.dp).rowClick(onClick = onClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PlIc(p.letter, p.hue, off = !p.on || p.blocked)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(p.name, style = Dsh.type.rowTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                DshTag(
                    text = if (p.native) "APK" else "HOST",
                    bg = if (p.native) c.blueSoft else c.low,
                    ink = if (p.native) c.accent else c.soft,
                )
            }
            RowSub(p)
        }
        if (p.blocked) {
            Icon(DshGlyphs.Right, null, tint = c.muted, modifier = Modifier.size(18.dp))
        } else {
            Tsw(
                checked = p.on,
                onChange = { on ->
                    if (toggling) return@Tsw
                    toggling = true
                    scope.launch {
                        val ok = try {
                            a.toggle(p.id, on)
                        } finally {
                            toggling = false
                        }
                        toast.show(if (!ok) failedMsg else if (on) onMsg else offMsg)
                    }
                },
                description = stringResource(R.string.pl_enable, p.name),
                enabled = !toggling,
            )
        }
    }
}

@Composable
private fun RowSub(p: PluginUi) {
    val c = Dsh.colors
    val style = Dsh.type.footnote
    when {
        p.blocked -> Text(stringResource(R.string.pl_sub_blocked), style = style, color = c.danger, maxLines = 1, overflow = TextOverflow.Ellipsis)
        p.update != null -> Text(stringResource(R.string.pl_sub_update, p.update), style = style, color = c.accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
        p.error != null -> Text(p.error, style = style, color = c.danger, maxLines = 1, overflow = TextOverflow.Ellipsis)
        !p.on -> Text(stringResource(R.string.pl_sub_off, p.version), style = style, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        else -> {
            val tools = if (p.tools.isEmpty()) stringResource(R.string.pl_sub_ready) else pluralStringResource(R.plurals.pl_tools, p.tools.size, p.tools.size)
            val asks = if (p.asks > 0) " · " + stringResource(R.string.pl_sub_asks, p.asks) else ""
            val errs = if (p.errors > 0) pluralStringResource(R.plurals.pl_errors, p.errors, p.errors) else null
            Text(
                buildAnnotatedString {
                    append(tools + asks)
                    if (errs != null) { append(" · "); withStyle(SpanStyle(color = c.danger)) { append(errs) } }
                },
                style = style,
                color = c.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
