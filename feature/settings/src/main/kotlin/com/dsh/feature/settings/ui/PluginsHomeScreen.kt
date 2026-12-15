package com.dsh.feature.settings.ui

import com.dsh.core.designsystem.kit.*
import androidx.compose.animation.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.clickable
import com.dsh.core.designsystem.pressScale
import androidx.compose.ui.graphics.Color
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
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.feature.settings.R
import kotlinx.coroutines.launch

/** Режим инструмента: «Сразу», «Спросит», «Выкл.». */
enum class ToolMode { Auto, Ask, Off }

@Immutable
data class PluginTool(val name: String, val description: String?, val mode: ToolMode)

/** Строка «Доступ»: иконка из прототипа (`folder`, `bell`, `globe`, `copy`…), название, значение. */
@Immutable
data class PluginPerm(val icon: String, val name: String, val value: String, val granted: Boolean, val note: String? = null)

/** Настройка плагина с вариантами (enum из Config-схемы) или переключатель ([options] пуст). */
@Immutable
data class PluginSetting(val key: String, val name: String, val options: List<String>, val selected: Int, val toggle: Boolean? = null)

/** Запись журнала вызовов. [status]: `ok`, `err`, `ask`. */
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
    /** Последний вызов: (время, день) — «10:52», «сегодня». */
    val last: Pair<String, String>? = null,
    val log: List<PluginCall> = emptyList(),
    val removable: Boolean = true,
    val error: String? = null,
    /** Можно ли перезапустить/открыть исходники (плагин Host с файлами на устройстве). */
    val hasSource: Boolean = false,
) {
    val asks: Int get() = tools.count { it.mode == ToolMode.Ask }
}

@Immutable
data class CatalogUi(val id: String, val name: String, val letter: String, val hue: Float, val description: String)

/** Кандидат на доверие (нативный плагин, лист `#sheet-trust`). */
@Immutable
data class TrustCandidate(
    val id: String,
    val name: String,
    val letter: String,
    val hue: Float,
    val version: String,
    val pkg: String,
    /** Полный SHA-256 сертификата подписи APK (`AA:BB:…`, 32 байта). «Издателя» нет: самоподписанный сертификат ничего не доказывает (G-06). */
    val cert: String,
    val perms: List<PluginPerm>,
    val changed: Boolean = false,
)

/** Итог запроса удаления плагина (DSH-109). */
enum class UninstallOutcome { REMOVED, PENDING_SYSTEM_DIALOG, FAILED }

/** Действия «Плагинов». */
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
    /** Причина последнего отказа установки, если её надо показать вместо общего «не удалось». */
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
 * «Плагины» по `#screen-plugins` прототипа: поиск, фильтры, «Создать с агентом»,
 * заблокированные, установленные, рекомендуемые; карточка плагина и журнал вызовов;
 * листы «Установить плагин», «По ссылке» и «Доверять плагину?».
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
    /** Собственный раздел встроенного плагина (например, подготовка модели голосового ввода). */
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
                fun decode(raw: String): PlPage = when {
                    raw.startsWith("detail:") -> PlPage.Detail(raw.removePrefix("detail:"))
                    raw.startsWith("log:") -> PlPage.Log(raw.removePrefix("log:"))
                    else -> PlPage.List
                }
                val pages = encoded.map { decode(it) }.ifEmpty { listOf(PlPage.List) }
                PageStack(pages.first()).also { st -> pages.drop(1).forEach(st::push) }
            },
        ),
    ) {
        PageStack<PlPage>(PlPage.List).also {
            if (initialPlugin != null) it.push(PlPage.Detail(initialPlugin))
            if (initialPlugin != null && initialLog) it.push(PlPage.Log(initialPlugin))
        }
    }
    var sheet by rememberSaveable { mutableStateOf(initialSheet) }
    var rise by remember { mutableStateOf(true) }
    var fresh by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(900); rise = false }
    // Плагин удалили — уходим со страницы, которой больше нет.
    LaunchedEffect(plugins.map { it.id }) {
        val top = stack.top
        val id = (top as? PlPage.Detail)?.id ?: (top as? PlPage.Log)?.id
        if (id != null && plugins.none { it.id == id }) stack.resetTo(PlPage.List)
    }
    val enabled = plugins.count { it.on && !it.blocked }
    val updates = plugins.count { it.update != null }
    DshStackScreen(
        stack = stack,
        onClose = onClose,
        sheetOpen = sheet != null || trust != null,
        bar = { p, back ->
            val pl = when (p) { is PlPage.Detail -> plugins.find { it.id == p.id }; is PlPage.Log -> plugins.find { it.id == p.id }; else -> null }
            val (title, sub) = when (p) {
                PlPage.List -> stringResource(R.string.pl_title) to (pluralStringResource(R.plurals.pl_on, enabled, enabled) + if (updates > 0) " · " + pluralStringResource(R.plurals.pl_updates, updates, updates) else "")
                is PlPage.Log -> stringResource(R.string.pl_log_title) to pl?.name
                is PlPage.Detail -> (pl?.name ?: "") to pl?.let { stringResource(if (it.native) R.string.pl_kind_native_full else R.string.pl_kind_host_full) + " · " + it.version }
            }
            SBar(title, sub, back, backDescription = stringResource(R.string.st_back)) {
                if (p == PlPage.List) IconBtn(DshGlyphs.Plus, stringResource(R.string.pl_install)) { sheet = "add" }
                else Spacer(Modifier.size(44.dp))
            }
        },
        overlay = {
            ToastHost(toast)
            KSheet(sheet == "add", onDismiss = { sheet = null }) { AddSheet(onFile = { sheet = null; actions.installFromFile() }, onLink = { sheet = "link" }, onCreate = { sheet = null; actions.createWithAgent() }) }
            KSheet(sheet == "link", onDismiss = { sheet = null }) { LinkSheet(actions, toast) { sheet = null } }
            KSheet(trust != null, onDismiss = { trust?.let { actions.dismissTrust(it.id) } }) {
                trust?.let { t -> PluginTrustSheet(t, onCancel = { actions.dismissTrust(t.id) }, onTrust = { actions.trust(t.id); fresh = t.id }) }
            }
        },
    ) { p ->
        CompositionLocalProvider(LocalRise provides (rise && p == PlPage.List)) {
            when (p) {
                PlPage.List -> PluginList(plugins, catalog, catalogStatus, actions, toast, fresh, onFresh = { fresh = it }, open = { stack.push(PlPage.Detail(it)) }, onAdd = { sheet = "add" })
                is PlPage.Detail -> plugins.find { it.id == p.id }?.let { PluginDetail(it, actions, toast, onLog = { stack.push(PlPage.Log(it.id)) }, onReinstall = { sheet = "add" }, extra = extraSection) }
                is PlPage.Log -> plugins.find { it.id == p.id }?.let { PluginLog(it, actions) }
            }
        }
    }
}

// ---------- Список ----------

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
    onAdd: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf("all") }
    var updatingAll by remember { mutableStateOf(false) }
    val q = query.trim().lowercase()
    fun matches(p: PluginUi): Boolean {
        val f = when (filter) { "on" -> p.on && !p.blocked; "host" -> !p.native; "apk" -> p.native; else -> true }
        return f && (q.isEmpty() || (p.name + " " + p.tools.joinToString(" ") { it.name }).lowercase().contains(q))
    }
    val blocked = plugins.filter { it.blocked }
    val ok = plugins.filter { !it.blocked && matches(it) }
    val upd = plugins.filter { it.update != null }
    val updatedMsg = stringResource(R.string.pl_updated_all)
    val failedMsg = stringResource(R.string.pl_failed)
    FsView {
        if (!catalogStatus.isNullOrBlank()) {
            val c = Dsh.colors
            Row(
                Modifier
                    .padding(bottom = 10.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(c.warnSoft)
                    .border(1.dp, c.warn.copy(alpha = 0.25f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(DshGlyphs.Alert, null, tint = c.warn, modifier = Modifier.padding(top = 1.dp).size(18.dp))
                Text(catalogStatus, style = small(13.sp, 18.5.sp), color = c.warn, modifier = Modifier.weight(1f))
            }
        }
        FsSearch(query, { query = it }, stringResource(R.string.pl_search), Modifier.padding(bottom = 10.dp).rise(0))
        Filters(
            listOf(
                Triple("all", stringResource(R.string.pl_f_all), plugins.size),
                Triple("on", stringResource(R.string.pl_f_on), plugins.count { it.on && !it.blocked }),
                Triple("host", "Host", plugins.count { !it.native }),
                Triple("apk", stringResource(R.string.pl_f_native), plugins.count { it.native }),
            ),
            filter, { filter = it }, Modifier.rise(1),
        )
        if (q.isEmpty()) CreateCard(Modifier.padding(top = 10.dp).rise(2), onClick = a::createWithAgent)
        if (blocked.isNotEmpty() && q.isEmpty()) {
            FsSec(stringResource(R.string.pl_attention), Modifier.rise(3))
            Column(Modifier.rise(4), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                blocked.forEach { p ->
                    AlertCard(
                        stringResource(R.string.pl_blocked_title, p.name), stringResource(R.string.pl_blocked_sub),
                        Modifier.rowClickShape(RoundedCornerShape(20.dp)) { open(p.id) },
                    ) { Icon(DshGlyphs.Right, null, tint = Dsh.colors.danger, modifier = Modifier.size(18.dp)) }
                }
            }
        }
        FsSec(
            stringResource(R.string.pl_installed), Modifier.rise(5),
            count = ok.size.toString(),
            trailing = if (upd.isNotEmpty() && q.isEmpty()) ({
                Row(
                    Modifier.touchOverflow().rowClickShape(RoundedCornerShape(10.dp)) {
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
                    }.padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (updatingAll) Spinner(Dsh.colors.accent, 12.dp)
                    Text(
                        if (updatingAll) stringResource(R.string.pl_updating) else stringResource(R.string.pl_update_all, upd.size),
                        style = small(13.sp, 16.sp, FontWeight.Medium), color = Dsh.colors.accent,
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
        val rec = catalog.filter { c -> plugins.none { it.id == c.id } }
        if (rec.isNotEmpty() && q.isEmpty()) {
            FsSec(stringResource(R.string.pl_recommended), Modifier.rise(7))
            Row(
                Modifier.rise(8).padding(horizontal = 0.dp).fillMaxWidth().horizontalScrollEdge().padding(bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) { rec.forEach { c -> CatalogCard(c, a, toast, onInstalled = onFresh) } }
        }
        Text(
            stringResource(R.string.pl_hint),
            style = small(12.5.sp, 18.sp), color = Dsh.colors.t3, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 14.dp, bottom = 2.dp).rise(9),
        )
    }
}

/** Горизонтальная лента на всю ширину экрана (`margin: 0 -16px; padding: 0 16px`). */
@Composable
private fun Modifier.horizontalScrollEdge(): Modifier = this
    .layoutBleed(16.dp)
    .horizontalScroll(rememberScrollState())
    .padding(horizontal = 16.dp)

/** Выйти за поля страницы на [bleed] с каждой стороны. */
private fun Modifier.layoutBleed(bleed: androidx.compose.ui.unit.Dp): Modifier = this.then(
    Modifier.layout { measurable, constraints ->
        val extra = bleed.roundToPx() * 2
        val p = measurable.measure(constraints.copy(minWidth = constraints.maxWidth + extra, maxWidth = constraints.maxWidth + extra))
        layout(constraints.maxWidth, p.height) { p.place(-extra / 2, 0) }
    },
)

@Composable
private fun Modifier.rowClickShape(shape: androidx.compose.ui.graphics.Shape, onClick: () -> Unit): Modifier = clip(shape).rowClick(onClick = onClick)

@Composable
private fun Filters(items: List<Triple<String, String, Int>>, selected: String, onSelect: (String) -> Unit, modifier: Modifier) {
    Row(modifier.fillMaxWidth().horizontalScrollEdge().padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items.forEach { (k, n, count) ->
            val on = k == selected
            val c = Dsh.colors
            Row(
                Modifier.height(40.dp).clip(CircleShape).background(if (on) c.t1 else c.s1)
                    .then(if (on) Modifier else Modifier.border(1.dp, c.line, CircleShape))
                    .selectable(on, role = Role.Tab) { onSelect(k) }.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(n, style = body(13.5.sp, 17.sp), color = if (on) c.bg else c.t2)
                Text(count.toString(), style = small(12.sp, 15.sp), color = if (on) c.bg.copy(alpha = 0.7f) else c.t3)
            }
        }
    }
}

/** «Создать плагин с агентом» `.pl-create`. */
@Composable
private fun CreateCard(modifier: Modifier, onClick: () -> Unit) {
    val c = Dsh.colors
    val shape = RoundedCornerShape(22.dp)
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Row(
        modifier.fillMaxWidth().pressScale(interaction, 0.98f).clip(shape).background(accentCardBrush(0.4f))
            .border(1.dp, mix(c.accent, 0.25f, c.line), shape)
            .clickable(interaction, androidx.compose.material3.ripple(), role = Role.Button, onClick = onClick).padding(17.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.size(44.dp).shadow(10.dp, RoundedCornerShape(14.dp), ambientColor = c.accent, spotColor = c.accent).clip(RoundedCornerShape(14.dp)).background(c.accent), contentAlignment = Alignment.Center) {
            Icon(DshGlyphs.Spark, null, tint = c.onAccent, modifier = Modifier.size(22.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.pl_create), style = body(15.5.sp, 20.sp, FontWeight.SemiBold), color = c.t1)
            Text(stringResource(R.string.pl_create_sub), style = small(13.sp, 18.sp), color = c.t2, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

/** Метка вида `.kind`: HOST или APK. */
@Composable
private fun KindTag(native: Boolean) {
    val c = Dsh.colors
    Text(
        if (native) "APK" else "HOST",
        style = small(10.5.sp, 13.sp, FontWeight.SemiBold).copy(letterSpacing = 0.02.sp * 10.5f),
        color = if (native) mix(c.accent, 0.8f, c.t1) else c.t2,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(if (native) c.accentSoft else c.s2).padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/** Строка плагина `.plr`: иконка, имя с меткой, подпись и переключатель. */
@Composable
private fun PluginRow(p: PluginUi, fresh: Boolean, a: PluginsActions, toast: ToastState, onClick: () -> Unit) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    var toggling by remember(p.id) { mutableStateOf(false) }
    val bg = remember { Animatable(if (fresh) c.accentSoft else Color.Transparent) }
    LaunchedEffect(fresh) { if (fresh) { bg.snapTo(c.accentSoft); bg.animateTo(Color.Transparent, tween(1_600)) } }
    val onMsg = stringResource(R.string.pl_turned_on, p.name)
    val offMsg = stringResource(R.string.pl_turned_off, p.name)
    val failedMsg = stringResource(R.string.pl_failed)
    Row(
        Modifier.fillMaxWidth().background(bg.value).heightIn(min = 64.dp).rowClick(onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PlIc(p.letter, p.hue, off = !p.on || p.blocked)
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(p.name, style = body(15.sp, 19.5.sp, FontWeight.Medium), color = c.t1, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                KindTag(p.native)
            }
            RowSub(p)
        }
        if (p.blocked) Icon(DshGlyphs.Right, null, tint = c.t3, modifier = Modifier.size(18.dp))
        else Tsw(
            p.on,
            { on ->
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
            stringResource(R.string.pl_enable, p.name),
            enabled = !toggling,
        )
    }
}

@Composable
private fun RowSub(p: PluginUi) {
    val c = Dsh.colors
    val style = small(12.5.sp, 16.sp)
    when {
        p.blocked -> Text(stringResource(R.string.pl_sub_blocked), style = style, color = c.danger, maxLines = 1, overflow = TextOverflow.Ellipsis)
        p.update != null -> Text(stringResource(R.string.pl_sub_update, p.update), style = style, color = c.accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
        p.error != null -> Text(p.error, style = style, color = c.danger, maxLines = 1, overflow = TextOverflow.Ellipsis)
        !p.on -> Text(stringResource(R.string.pl_sub_off, p.version), style = style, color = c.t3, maxLines = 1, overflow = TextOverflow.Ellipsis)
        else -> {
            val tools = if (p.tools.isEmpty()) stringResource(R.string.pl_sub_ready) else pluralStringResource(R.plurals.pl_tools, p.tools.size, p.tools.size)
            val asks = if (p.asks > 0) " · " + stringResource(R.string.pl_sub_asks, p.asks) else ""
            val errs = if (p.errors > 0) pluralStringResource(R.plurals.pl_errors, p.errors, p.errors) else null
            Text(
                buildAnnotatedString {
                    append(tools + asks)
                    if (errs != null) { append(" · "); withStyle(SpanStyle(color = c.danger)) { append(errs) } }
                },
                style = style, color = c.t3, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun EmptyInstalled(onAdd: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(56.dp).clip(RoundedCornerShape(17.dp)).background(Dsh.colors.s2), contentAlignment = Alignment.Center) {
            Icon(DshGlyphs.Puzzle, null, tint = Dsh.colors.t3, modifier = Modifier.size(26.dp))
        }
        Text(stringResource(R.string.pl_empty), style = body(15.sp, 20.sp, FontWeight.Medium), color = Dsh.colors.t1, modifier = Modifier.padding(top = 12.dp))
        Text(stringResource(R.string.pl_empty_sub), style = small(13.sp, 18.sp), color = Dsh.colors.t3, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
        KBtn(stringResource(R.string.pl_install), onAdd, Modifier.padding(top = 14.dp), kind = BtnKind.Ghost, icon = DshGlyphs.Plus, height = 40.dp, radius = 12.dp, fontSize = 14.sp, ink = Dsh.colors.accent)
    }
}

/** Карточка каталога `.cat-card` 168 dp. */
@Composable
private fun CatalogCard(c: CatalogUi, a: PluginsActions, toast: ToastState, onInstalled: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    val done = stringResource(R.string.pl_installed_toast, c.name)
    val failed = stringResource(R.string.pl_install_failed, c.name)
    val shape = RoundedCornerShape(20.dp)
    Column(
        Modifier.width(168.dp).clip(shape).background(Dsh.colors.s1).border(1.dp, Dsh.colors.line, shape).padding(15.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        PlIc(c.letter, c.hue)
        Spacer(Modifier.height(4.dp))
        Text(c.name, style = body(15.sp, 19.5.sp, FontWeight.Medium), color = Dsh.colors.t1, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(c.description, style = small(12.5.sp, 17.5.sp), color = Dsh.colors.t2, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.heightIn(min = 52.dp))
        KBtn(
            if (busy) "" else stringResource(R.string.pl_install_short),
            { busy = true; scope.launch { val ok = a.install(c.id); busy = false; if (ok) { onInstalled(c.id); toast.show(done) } else toast.show(a.installFailure() ?: failed) } },
            Modifier.fillMaxWidth().padding(top = 10.dp), height = 40.dp, radius = 12.dp, fontSize = 14.sp, ink = Dsh.colors.accent, horizontal = 8.dp, busy = busy,
        )
    }
}

