package com.dsh.feature.settings.ui

import androidx.compose.animation.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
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
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.DshStackScreen
import com.dsh.core.designsystem.kit.FsEmpty
import com.dsh.core.designsystem.kit.FsSec
import com.dsh.core.designsystem.kit.FsView
import com.dsh.core.designsystem.kit.Gic
import com.dsh.core.designsystem.kit.Gl
import com.dsh.core.designsystem.kit.Gr
import com.dsh.core.designsystem.kit.IconBtn
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.designsystem.kit.KSheet
import com.dsh.core.designsystem.kit.LocalRise
import com.dsh.core.designsystem.kit.PageStack
import com.dsh.core.designsystem.kit.SBar
import com.dsh.core.designsystem.kit.SubNote
import com.dsh.core.designsystem.kit.ToastHost
import com.dsh.core.designsystem.kit.ToastState
import com.dsh.core.designsystem.kit.Tsw
import com.dsh.core.designsystem.kit.body
import com.dsh.core.designsystem.kit.rememberToast
import com.dsh.core.designsystem.kit.rise
import com.dsh.core.designsystem.kit.rowClick
import com.dsh.core.designsystem.kit.small
import com.dsh.core.designsystem.pressScale
import com.dsh.feature.settings.R
import com.dsh.feature.settings.logic.AutoRun
import com.dsh.feature.settings.logic.Automation
import com.dsh.feature.settings.logic.AutomationStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Действия «Автоматизации». */
interface AutomationActions {
    fun scheduleStatus(id: String): String = ""
    fun save(a: Automation): Boolean = true
    fun updateExisting(a: Automation): Boolean = save(a)
    fun delete(id: String) {}
    fun runNow(id: String) {}
    fun openSession(sessionId: String) {}
    suspend fun cancelAgentTask(id: String): Boolean = false
}

/** Задача из расписания Host (`schedule/catalog`): её создаёт агент в чате. */
data class AgentTask(val id: String, val title: String, val whenText: String, val sessionId: String?)

private object NoAutoActions : AutomationActions

private sealed interface AuPage {
    data object List : AuPage
    data object New : AuPage
    data class Edit(val id: String) : AuPage
}

/** Проект, в котором можно запускать автоматизацию. */
data class AutoProject(val name: String, val path: String)

/**
 * «Автоматизация» Дизайн-системы 2.0 (`24-1..25-4`, `63-1`, `63-2`, `73-4`):
 * вкладки «Расписание / История», кобальтовая hero-панель ближайшего запуска,
 * единый поднятый `activeEditDraft` для сохранения проекта/модели при смене расписания и времени.
 */
@Composable
fun AutomationHomeScreen(
    items: List<Automation>,
    onClose: () -> Unit,
    actions: AutomationActions = NoAutoActions,
    agentTasks: List<AgentTask> = emptyList(),
    projects: List<AutoProject> = emptyList(),
    models: List<String> = emptyList(),
    reasoningLevels: List<String> = emptyList(),
    defaultModel: Pair<String, Int> = "" to 0,
    now: Long? = null,
    initialEdit: String? = null,
    initialTemplate: Int? = null,
    toast: ToastState = rememberToast(),
) {
    val templates = templates()
    val stack = rememberSaveable(
        saver = listSaver<PageStack<AuPage>, String>(
            save = { st ->
                st.entries.map { page ->
                    when (page) {
                        AuPage.List -> "list"
                        AuPage.New -> "new"
                        is AuPage.Edit -> "edit:${page.id}"
                    }
                }
            },
            restore = { encoded ->
                val pages = encoded.map { raw ->
                    when {
                        raw == "new" -> AuPage.New
                        raw.startsWith("edit:") -> AuPage.Edit(raw.removePrefix("edit:"))
                        else -> AuPage.List
                    }
                }.ifEmpty { listOf(AuPage.List) }
                PageStack(pages.first()).also { st -> pages.drop(1).forEach(st::push) }
            },
        ),
    ) { PageStack<AuPage>(AuPage.List).also { if (initialEdit != null) it.push(AuPage.Edit(initialEdit)) } }

    val draftSaver = remember {
        Saver<MutableState<Automation?>, String>(
            save = { st -> st.value?.let { item -> AutomationStore.encode(listOf(item)).toString() } ?: "" },
            restore = { raw ->
                mutableStateOf(
                    if (raw.isEmpty()) null
                    else runCatching { AutomationStore.decode(org.json.JSONArray(raw)).firstOrNull() }.getOrNull(),
                )
            },
        )
    }
    var draft by rememberSaveable(saver = draftSaver) { mutableStateOf<Automation?>(null) }
    var activeEditDraft by rememberSaveable(saver = draftSaver) {
        mutableStateOf(initialEdit?.let { id -> items.find { it.id == id } })
    }
    var activeEditPersisted by remember { mutableStateOf(activeEditDraft) }
    var activeEditDeleted by remember { mutableStateOf(false) }

    LaunchedEffect(initialTemplate) {
        if (initialTemplate != null && draft == null && stack.top == AuPage.List) {
            templates.getOrNull(initialTemplate)?.let { tpl ->
                draft = fromTemplate(tpl, initialTemplate, projects, defaultModel)
                stack.push(AuPage.New)
            }
        }
    }

    // Синхронизируем поднятый черновик с открытой страницей редактирования и внешними обновлениями (history/on).
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    val editTop = stack.top as? AuPage.Edit
    LaunchedEffect(editTop?.id, items) {
        if (editTop == null) return@LaunchedEffect
        val external = items.find { it.id == editTop.id }
        if (external == null) {
            activeEditDraft = null
            activeEditPersisted = null
            sheet = null
            stack.resetTo(AuPage.List)
            return@LaunchedEffect
        }
        val cur = activeEditDraft
        if (cur == null || cur.id != external.id) {
            activeEditDraft = external
            activeEditPersisted = external
            activeEditDeleted = false
        } else if (external != activeEditPersisted) {
            // Подтягиваем только внешние history/on, не затирая редактируемые name/prompt/project/model/freq/time.
            activeEditDraft = cur.copy(history = external.history, on = external.on)
            activeEditPersisted = external
        }
    }

    fun flushEdit(target: Automation? = activeEditDraft) {
        val t = target ?: return
        if (activeEditDeleted) return
        val trimmedName = t.name.trim()
        if (trimmedName.isEmpty()) return
        val normalized = t.copy(name = trimmedName)
        if (normalized != activeEditPersisted) {
            if (actions.updateExisting(normalized)) {
                activeEditPersisted = normalized
            }
        }
    }

    LaunchedEffect(activeEditDraft?.id, activeEditDraft?.name, activeEditDraft?.prompt) {
        val cur = activeEditDraft ?: return@LaunchedEffect
        val persisted = activeEditPersisted ?: return@LaunchedEffect
        if (cur.id != persisted.id || (cur.name == persisted.name && cur.prompt == persisted.prompt)) return@LaunchedEffect
        delay(500)
        flushEdit(activeEditDraft)
    }

    val latestEditDraft by rememberUpdatedState(activeEditDraft)
    val latestEditPersisted by rememberUpdatedState(activeEditPersisted)
    val latestEditDeleted by rememberUpdatedState(activeEditDeleted)
    DisposableEffect(editTop?.id) {
        onDispose {
            if (editTop == null || latestEditDeleted) return@onDispose
            val cur = latestEditDraft ?: return@onDispose
            if (cur.id != editTop.id) return@onDispose
            val trimmed = cur.name.trim()
            if (trimmed.isNotEmpty()) {
                val normalized = cur.copy(name = trimmed)
                if (normalized != latestEditPersisted) actions.updateExisting(normalized)
            }
        }
    }

    var clock by remember { mutableLongStateOf(now ?: System.currentTimeMillis()) }
    LaunchedEffect(now) { if (now == null) while (true) { delay(30_000); clock = System.currentTimeMillis() } }
    var inspectedRun by remember { mutableStateOf<Pair<String, AutoRun>?>(null) }
    var inspectedAutoId by remember { mutableStateOf<String?>(null) }
    var rise by remember { mutableStateOf(true) }
    var fresh by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { delay(900); rise = false }

    val active = items.count { it.on }
    val savedMsg = stringResource(R.string.au_saved)
    val whenFmt = whenText()

    fun current(): Automation? = when (stack.top) {
        AuPage.New -> draft
        is AuPage.Edit -> activeEditDraft
        else -> null
    }

    fun applyChange(transform: (Automation) -> Automation, immediate: Boolean) {
        when (stack.top) {
            AuPage.New -> draft = draft?.let(transform)
            is AuPage.Edit -> {
                val cur = activeEditDraft ?: return
                val next = transform(cur)
                activeEditDraft = next
                if (immediate) flushEdit(next)
            }
            else -> Unit
        }
    }

    DshStackScreen(
        stack = stack,
        onClose = onClose,
        sheetOpen = (sheet in setOf("schedule", "time", "model", "project") && current() != null) || inspectedRun != null,
        bar = { p, back ->
            val a = current()
            val (title, sub) = when (p) {
                AuPage.List -> stringResource(R.string.au_title) to (pluralStringResource(R.plurals.au_active, active, active) + " · " + stringResource(R.string.au_without_you))
                AuPage.New -> stringResource(R.string.au_new) to (projects.firstOrNull { it.path == a?.project }?.name ?: projects.firstOrNull()?.name)
                is AuPage.Edit -> (a?.name ?: "") to a?.let { x ->
                    AutomationStore.nextRun(x, clock)?.let { stringResource(R.string.au_next_at, nextLabel(it, clock)) } ?: stringResource(R.string.au_off)
                }
            }
            SBar(title, sub, back, backDescription = stringResource(R.string.st_back)) {
                when (p) {
                    AuPage.List -> IconBtn(DshGlyphs.Plus, stringResource(R.string.au_new)) {
                        draft = fromTemplate(templates.last(), templates.lastIndex, projects, defaultModel)
                        stack.push(AuPage.New)
                    }
                    AuPage.New -> {
                        val ok = draft?.let { it.name.isNotBlank() && it.prompt.isNotBlank() } == true
                        KBtn(
                            text = stringResource(R.string.au_done),
                            onClick = {
                                val d = draft ?: return@KBtn
                                if (!actions.save(d)) return@KBtn
                                fresh = d.id
                                draft = null
                                stack.resetTo(AuPage.List)
                                toast.show(savedMsg.format(d.name, whenFmt(d).lowercase()))
                            },
                            modifier = Modifier.padding(end = 6.dp),
                            kind = BtnKind.Primary,
                            height = 40.dp,
                            radius = 12.dp,
                            fontSize = 14.5.sp,
                            horizontal = 14.dp,
                            enabled = ok,
                        )
                    }
                    else -> Spacer(Modifier.size(44.dp))
                }
            }
        },
        overlay = {
            ToastHost(toast)
            KSheet(sheet == "schedule", onDismiss = { sheet = null }) {
                val a = current()
                if (a != null) {
                    AutoScheduleSheet(a.freq, a.days) { freq, days ->
                        applyChange({ it.copy(freq = freq, days = days) }, immediate = true)
                        sheet = null
                    }
                }
            }
            KSheet(sheet == "time", onDismiss = { sheet = null }) {
                val a = current()
                if (a != null) {
                    AutoTimePickerSheet(a.time) { picked ->
                        applyChange({ it.copy(time = picked) }, immediate = true)
                        sheet = null
                    }
                }
            }
            KSheet(sheet == "model", onDismiss = { sheet = null }) {
                val a = current()
                if (a != null) {
                    ModelPickSheet(stringResource(R.string.au_model), models, a.model, reasoningLevels, a.reasoning) { m, r ->
                        applyChange({ it.copy(model = m, reasoning = r, modelId = null, providerId = null, reasoningEffort = null) }, immediate = true)
                        sheet = null
                    }
                }
            }
            KSheet(sheet == "project", onDismiss = { sheet = null }) {
                val a = current()
                if (a != null) {
                    AutoProjectSheet(projects, a.project) { path ->
                        applyChange({ it.copy(project = path) }, immediate = true)
                        sheet = null
                    }
                }
            }
            KSheet(inspectedRun != null, onDismiss = { inspectedRun = null }) {
                inspectedRun?.let { (autoName, run) ->
                    AutoRunDetailSheet(
                        automationName = autoName,
                        run = run,
                        now = clock,
                        onOpenSession = { sid -> actions.openSession(sid) },
                        onRetry = inspectedAutoId?.let { id -> { actions.runNow(id) } },
                        onClose = { inspectedRun = null },
                    )
                }
            }
        },
    ) { p ->
        CompositionLocalProvider(LocalRise provides (rise && p == AuPage.List)) {
            when (p) {
                AuPage.List -> AutoList(
                    items = items,
                    agentTasks = agentTasks,
                    now = clock,
                    templates = templates,
                    a = actions,
                    toast = toast,
                    fresh = fresh,
                    open = { id ->
                        val found = items.find { it.id == id }
                        activeEditDraft = found
                        activeEditPersisted = found
                        activeEditDeleted = false
                        stack.push(AuPage.Edit(id))
                    },
                    openRun = { autoId, name, run ->
                        inspectedAutoId = autoId
                        inspectedRun = name to run
                    },
                    newFrom = { i ->
                        draft = fromTemplate(templates[i], i, projects, defaultModel)
                        stack.push(AuPage.New)
                    },
                )
                AuPage.New -> draft?.let { d ->
                    AutoEdit(
                        x = d,
                        isNew = true,
                        projects = projects,
                        now = clock,
                        a = actions,
                        toast = toast,
                        onTextChange = { tf -> applyChange(tf, immediate = false) },
                        onImmediateChange = { tf -> applyChange(tf, immediate = true) },
                        onSheet = { sheet = it },
                        onOpenRun = {},
                        onDuplicate = {},
                        onDeleted = {},
                    )
                }
                is AuPage.Edit -> activeEditDraft?.takeIf { it.id == p.id }?.let { editItem ->
                    AutoEdit(
                        x = editItem,
                        isNew = false,
                        projects = projects,
                        now = clock,
                        a = actions,
                        toast = toast,
                        onTextChange = { tf -> applyChange(tf, immediate = false) },
                        onImmediateChange = { tf -> applyChange(tf, immediate = true) },
                        onSheet = { flushEdit(); sheet = it },
                        onOpenRun = { run ->
                            inspectedAutoId = editItem.id
                            inspectedRun = editItem.name to run
                        },
                        onDuplicate = { copy ->
                            flushEdit()
                            draft = copy
                            stack.replaceTop(AuPage.New)
                        },
                        onDeleted = { stack.pop() },
                        onBeforeRun = { flushEdit() },
                        onBeforeDelete = { activeEditDeleted = true },
                    )
                }
            }
        }
    }
}

@Composable
private fun AutoList(
    items: List<Automation>,
    agentTasks: List<AgentTask>,
    now: Long,
    templates: List<Tpl>,
    a: AutomationActions,
    toast: ToastState,
    fresh: String?,
    open: (String) -> Unit,
    openRun: (String, String, AutoRun) -> Unit,
    newFrom: (Int) -> Unit,
) {
    val c = Dsh.colors
    var listTab by rememberSaveable { mutableIntStateOf(0) }
    val next = items.mapNotNull { x -> AutomationStore.nextRun(x, now)?.let { x to it } }.minByOrNull { it.second }
    val allHistory = remember(items) {
        items.flatMap { auto -> auto.history.map { Triple(auto.id, auto.name, it) } }
            .sortedByDescending { it.third.at }
    }

    FsView {
        DshTabs(
            tabs = listOf(stringResource(R.string.au_tab_schedule), stringResource(R.string.au_tab_history)),
            selectedIndex = listTab,
            onSelect = { listTab = it },
            scrollable = false,
        )
        Spacer(Modifier.height(14.dp))

        if (listTab == 1) {
            if (allHistory.isEmpty()) {
                FsEmpty(stringResource(R.string.au_history_all_empty), stringResource(R.string.au_history_all_empty_hint))
            } else {
                Gl {
                    allHistory.forEach { (autoId, autoName, run) ->
                        row { HistoryRow(run, now, titlePrefix = autoName) { openRun(autoId, autoName, run) } }
                    }
                }
            }
            return@FsView
        }

        if (next != null) {
            val (x, at) = next
            DshCobaltPanel(
                modifier = Modifier.rise(0).rowClick { open(x.id) },
            ) {
                Text(
                    text = stringResource(R.string.au_next).uppercase(),
                    style = Dsh.type.sectionLabel,
                    color = Color.White.copy(alpha = 0.78f),
                )
                Text(
                    text = x.name,
                    style = Dsh.type.title,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = nextLabel(at, now) + " · " + leftLabel(at, now),
                    style = Dsh.type.footnote,
                    color = Color.White.copy(alpha = 0.88f),
                )
            }
            Spacer(Modifier.height(10.dp))
        }
        DshNote(
            text = stringResource(R.string.au_host_note),
            kind = DshNoteKind.Neutral,
            icon = DshGlyphs.Shield,
            modifier = Modifier.rise(1),
        )
        FsSec(stringResource(R.string.au_mine), Modifier.rise(2), count = items.size.toString())
        if (items.isEmpty()) {
            FsEmpty(stringResource(R.string.au_empty))
        } else {
            Gl(Modifier.rise(3)) {
                items.forEach { x -> row { AutoRow(x, now, x.id == fresh, a, toast) { open(x.id) } } }
            }
        }
        if (agentTasks.isNotEmpty()) {
            FsSec(stringResource(R.string.au_agent_tasks), count = agentTasks.size.toString())
            val cancelled = stringResource(R.string.au_cancelled)
            val cancelFailed = stringResource(R.string.au_cancel_failed)
            val cancelScope = rememberCoroutineScope()
            var cancellingIds by remember { mutableStateOf(emptySet<String>()) }
            Gl {
                agentTasks.forEach { t ->
                    val busy = t.id in cancellingIds
                    row {
                        Gr(
                            title = t.title.ifBlank { "—" },
                            sub = t.whenText,
                            leading = { Gic(DshGlyphs.Clock) },
                            onClick = t.sessionId?.let { sid -> { a.openSession(sid) } },
                        ) {
                            KBtn(
                                text = stringResource(R.string.au_cancel),
                                onClick = {
                                    if (busy) return@KBtn
                                    cancellingIds = cancellingIds + t.id
                                    cancelScope.launch {
                                        val ok = try {
                                            a.cancelAgentTask(t.id)
                                        } finally {
                                            cancellingIds = cancellingIds - t.id
                                        }
                                        toast.show(if (ok) cancelled else cancelFailed)
                                    }
                                },
                                height = 40.dp,
                                radius = 10.dp,
                                fontSize = 13.5.sp,
                                horizontal = 12.dp,
                                ink = c.danger,
                                enabled = !busy,
                                busy = busy,
                            )
                        }
                    }
                }
            }
            SubNote(stringResource(R.string.au_agent_tasks_note))
        }
        FsSec(stringResource(R.string.au_from_tpl), Modifier.rise(4))
        Column(Modifier.rise(5), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            templates.chunked(2).forEachIndexed { row, pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.height(IntrinsicSize.Max)) {
                    pair.forEachIndexed { k, t ->
                        val shape = RoundedCornerShape(DshSpace.cardRadius)
                        val interaction = remember { MutableInteractionSource() }
                        Column(
                            Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .heightIn(min = 104.dp)
                                .pressScale(interaction, 0.97f)
                                .clip(shape)
                                .background(c.s1)
                                .border(1.dp, c.line, shape)
                                .clickable(interaction, ripple(), role = Role.Button) { newFrom(row * 2 + k) }
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            AutoIc(t.icon, t.tone)
                            Text(t.name, style = body(14.5.sp, 19.sp, FontWeight.Medium), color = c.ink)
                            Text(t.sub, style = small(12.sp, 16.sp), color = c.muted)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AutoRow(x: Automation, now: Long, fresh: Boolean, a: AutomationActions, toast: ToastState, onClick: () -> Unit) {
    val c = Dsh.colors
    val bg = remember { Animatable(if (fresh) c.blueSoft else Color.Transparent) }
    LaunchedEffect(fresh) { if (fresh) { bg.snapTo(c.blueSoft); bg.animateTo(Color.Transparent, tween(1_600)) } }
    val onMsg = stringResource(R.string.au_turned_on, x.name)
    val offMsg = stringResource(R.string.au_turned_off, x.name)
    val last = x.history.firstOrNull { it.status != "run" }
    val next = AutomationStore.nextRun(x, now)
    Row(
        Modifier.fillMaxWidth().background(bg.value).heightIn(min = 72.dp).rowClick(onClick = onClick).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AutoIc(x.icon, x.tone, off = !x.on)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(x.name, style = Dsh.type.rowTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            a.scheduleStatus(x.id).takeIf { it.isNotBlank() }?.let { Text(it, style = Dsh.type.footnote, color = c.soft) }
            val cs = conds(x, short = true)
            Text(whenShort(x) + if (cs.isNotEmpty()) " · $cs" else "", style = Dsh.type.footnote, color = c.muted)
            val nextText = if (next != null) stringResource(R.string.au_then, nextLabel(next, now, short = true)) else stringResource(R.string.au_off_lc)
            Text(
                buildAnnotatedString {
                    if (last != null) {
                        val (mark, col) = when (last.status) {
                            "ok" -> "✓" to c.ok
                            "err" -> "✕" to c.danger
                            else -> "↷" to c.warn
                        }
                        withStyle(SpanStyle(color = col)) { append("$mark " + runDay(last.at, now, false).lowercase()) }
                        append(" · ")
                    }
                    append(nextText)
                },
                style = Dsh.type.footnote,
                color = c.muted,
            )
        }
        Tsw(x.on, { on -> if (a.updateExisting(x.copy(on = on))) toast.show(if (on) onMsg else offMsg) }, stringResource(R.string.au_enable, x.name))
    }
}
