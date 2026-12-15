package com.dsh.feature.settings.ui

import com.dsh.core.designsystem.kit.*
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.clickable
import androidx.compose.material3.ripple
import com.dsh.core.designsystem.pressScale
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSwitch
import com.dsh.feature.settings.R
import com.dsh.feature.settings.logic.AutoFreq
import com.dsh.feature.settings.logic.Automation
import com.dsh.feature.settings.logic.AutomationStore
import kotlinx.coroutines.delay

/** Действия «Автоматизации». */
interface AutomationActions {
    fun scheduleStatus(id: String): String = ""
    fun save(a: Automation): Boolean = true
    fun updateExisting(a: Automation): Boolean = save(a)
    fun delete(id: String) {}
    fun runNow(id: String) {}
    fun openSession(sessionId: String) {}
    /** Отменить задачу, которую агент сам поставил в расписание Host; возвращает реальный ответ Host (DSH-131). */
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
 * «Автоматизация» по `#screen-automation` прототипа: ближайший запуск с обратным отсчётом,
 * список с переключателями, шаблоны, редактор (когда, условия, права, уведомления,
 * проект и модель), «Запустить сейчас», история, «Дублировать» и «Удалить».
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
                fun decode(raw: String): AuPage = when {
                    raw == "new" -> AuPage.New
                    raw.startsWith("edit:") -> AuPage.Edit(raw.removePrefix("edit:"))
                    else -> AuPage.List
                }
                val pages = encoded.map { decode(it) }.ifEmpty { listOf(AuPage.List) }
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
    LaunchedEffect(initialTemplate) {
        if (initialTemplate != null && draft == null && stack.top == AuPage.List) {
            templates.getOrNull(initialTemplate)?.let { tpl ->
                draft = fromTemplate(tpl, initialTemplate, projects, defaultModel)
                stack.push(AuPage.New)
            }
        }
    }
    // Автоматизацию удалили извне — уходим со страницы редактирования, которой больше нет.
    LaunchedEffect(items.map { it.id }) {
        val top = stack.top
        if (top is AuPage.Edit && items.none { it.id == top.id }) {
            stack.resetTo(AuPage.List)
        }
    }
    var clock by remember { mutableLongStateOf(now ?: System.currentTimeMillis()) }
    LaunchedEffect(now) { if (now == null) while (true) { delay(30_000); clock = System.currentTimeMillis() } }
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    var rise by remember { mutableStateOf(true) }
    var fresh by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { delay(900); rise = false }
    val active = items.count { it.on }
    val savedMsg = stringResource(R.string.au_saved)
    val whenFmt = whenText()

    fun current(): Automation? = when (val t = stack.top) { AuPage.New -> draft; is AuPage.Edit -> items.find { it.id == t.id }; else -> null }
    fun update(a: Automation) { if (stack.top == AuPage.New) draft = a else actions.updateExisting(a) }

    DshStackScreen(
        stack = stack,
        onClose = onClose,
        sheetOpen = sheet != null,
        bar = { p, back ->
            val a = current()
            val (title, sub) = when (p) {
                AuPage.List -> stringResource(R.string.au_title) to (pluralStringResource(R.plurals.au_active, active, active) + " · " + stringResource(R.string.au_without_you))
                AuPage.New -> stringResource(R.string.au_new) to (projects.firstOrNull { it.path == a?.project }?.name ?: projects.firstOrNull()?.name)
                is AuPage.Edit -> (a?.name ?: "") to a?.let { x -> AutomationStore.nextRun(x, clock)?.let { stringResource(R.string.au_next_at, nextLabel(it, clock)) } ?: stringResource(R.string.au_off) }
            }
            SBar(title, sub, back, backDescription = stringResource(R.string.st_back)) {
                when (p) {
                    AuPage.List -> IconBtn(DshGlyphs.Plus, stringResource(R.string.au_new)) { draft = fromTemplate(templates.last(), templates.lastIndex, projects, defaultModel); stack.push(AuPage.New) }
                    AuPage.New -> {
                        val ok = draft?.let { it.name.isNotBlank() && it.prompt.isNotBlank() } == true
                        KBtn(
                            stringResource(R.string.au_done), {
                                val d = draft ?: return@KBtn
                                if (!actions.save(d)) return@KBtn
                                fresh = d.id; draft = null
                                stack.resetTo(AuPage.List)
                                toast.show(savedMsg.format(d.name, whenFmt(d).lowercase()))
                            },
                            Modifier.padding(end = 6.dp), kind = BtnKind.Primary, height = 40.dp, radius = 12.dp, fontSize = 14.5.sp, horizontal = 14.dp, enabled = ok,
                        )
                    }
                    else -> Spacer(Modifier.size(44.dp))
                }
            }
        },
        overlay = {
            ToastHost(toast)
            KSheet(sheet == "model", onDismiss = { sheet = null }) {
                val a = current()
                if (a != null) ModelPickSheet(stringResource(R.string.au_model), models, a.model, reasoningLevels, a.reasoning) { m, r -> update(a.copy(model = m, reasoning = r, modelId = null, providerId = null, reasoningEffort = null)); sheet = null }
            }
            KSheet(sheet == "project", onDismiss = { sheet = null }) {
                val a = current()
                SheetTitle(stringResource(R.string.au_project))
                Gl(Modifier.selectableGroup()) { projects.forEach { pr -> row { Rad(pr.name, pr.path, a?.project == pr.path) { a?.let { update(it.copy(project = pr.path)) }; sheet = null } } } }
            }
        },
    ) { p ->
        CompositionLocalProvider(LocalRise provides (rise && p == AuPage.List)) {
            when (p) {
                AuPage.List -> AutoList(items, agentTasks, clock, templates, actions, toast, fresh,
                    open = { stack.push(AuPage.Edit(it)) },
                    newFrom = { i -> draft = fromTemplate(templates[i], i, projects, defaultModel); stack.push(AuPage.New) })
                AuPage.New -> draft?.let { d -> AutoEdit(d, true, projects, clock, actions, toast, onChange = { draft = it }, onSheet = { sheet = it }, onDuplicate = {}, onDeleted = {}) }
                is AuPage.Edit -> items.find { it.id == p.id }?.let { a ->
                    var editDraft by remember(a.id) { mutableStateOf(a) }
                    var lastPersisted by remember(a.id) { mutableStateOf(a) }
                    var deleted by remember(a.id) { mutableStateOf(false) }
                    LaunchedEffect(a) {
                        // Подтягиваем внешние обновления (история запусков, переключатель on, модель/проект из шита),
                        // сохраняя несохранённый локальный ввод имени/промпта.
                        if (a != lastPersisted) {
                            val nameDirty = editDraft.name != lastPersisted.name
                            val promptDirty = editDraft.prompt != lastPersisted.prompt
                            editDraft = a.copy(
                                name = if (nameDirty) editDraft.name else a.name,
                                prompt = if (promptDirty) editDraft.prompt else a.prompt,
                            )
                            lastPersisted = a
                        }
                    }
                    fun flushPending(target: Automation = editDraft) {
                        if (deleted) return
                        val trimmedName = target.name.trim()
                        if (trimmedName.isEmpty()) return
                        val normalized = target.copy(name = trimmedName)
                        if (normalized != lastPersisted) {
                            if (actions.updateExisting(normalized)) lastPersisted = normalized
                        }
                    }
                    val latestDraft by rememberUpdatedState(editDraft)
                    val latestPersisted by rememberUpdatedState(lastPersisted)
                    val latestDeleted by rememberUpdatedState(deleted)
                    LaunchedEffect(editDraft.name, editDraft.prompt) {
                        if (editDraft.name == lastPersisted.name && editDraft.prompt == lastPersisted.prompt) return@LaunchedEffect
                        delay(500)
                        flushPending(editDraft)
                    }
                    DisposableEffect(a.id) {
                        onDispose {
                            if (latestDeleted) return@onDispose
                            val trimmed = latestDraft.name.trim()
                            if (trimmed.isNotEmpty()) {
                                val normalized = latestDraft.copy(name = trimmed)
                                if (normalized != latestPersisted) actions.updateExisting(normalized)
                            }
                        }
                    }
                    AutoEdit(
                        editDraft,
                        false,
                        projects,
                        clock,
                        actions,
                        toast,
                        onChange = { next ->
                            val textOnly = next.copy(name = editDraft.name, prompt = editDraft.prompt) == editDraft
                            editDraft = next
                            if (!textOnly) {
                                // Мгновенно сохраняем переключатели/расписание (вместе с накопленным текстом),
                                // а ввод символов в текстовые поля уходит с задержкой, не дёргая диск на каждый символ.
                                flushPending(next)
                            }
                        },
                        onSheet = { flushPending(); sheet = it },
                        onDuplicate = { copy -> flushPending(); draft = copy; stack.replaceTop(AuPage.New) },
                        onDeleted = { stack.pop() },
                        onBeforeRun = { flushPending() },
                        onBeforeDelete = { deleted = true },
                    )
                }
            }
        }
    }
}

// ---------- Список ----------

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
    newFrom: (Int) -> Unit,
) {
    val c = Dsh.colors
    val next = items.mapNotNull { x -> AutomationStore.nextRun(x, now)?.let { x to it } }.minByOrNull { it.second }
    FsView {
        if (next != null) {
            val (x, at) = next
            val shape = RoundedCornerShape(22.dp)
            Row(
                Modifier.fillMaxWidth().rise(0).clip(shape).background(accentCardBrush(0.35f)).border(1.dp, mix(c.accent, 0.22f, c.line), shape)
                    .rowClick { open(x.id) }.padding(17.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(Modifier.size(48.dp).clip(RoundedCornerShape(16.dp)).background(c.accent), contentAlignment = Alignment.Center) {
                    Icon(DshGlyphs.Clock, null, tint = c.onAccent, modifier = Modifier.size(22.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.au_next), style = small(12.5.sp, 16.sp), color = c.t2)
                    Text(x.name, style = display(18.sp, 23.sp), color = c.t1, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(vertical = 1.dp))
                    Text(nextLabel(at, now) + " · " + leftLabel(at, now), style = small(13.sp, 17.sp, FontWeight.Medium), color = mix(c.accent, 0.8f, c.t1))
                }
                Icon(DshGlyphs.Right, null, tint = c.t3, modifier = Modifier.size(18.dp))
            }
        }
        IconNote(DshGlyphs.Shield, stringResource(R.string.au_host_note), Modifier.padding(start = 4.dp, end = 4.dp, top = 10.dp).rise(1))
        FsSec(stringResource(R.string.au_mine), Modifier.rise(2), count = items.size.toString())
        if (items.isEmpty()) FsEmpty(stringResource(R.string.au_empty))
        else Gl(Modifier.rise(3)) { items.forEach { x -> row { AutoRow(x, now, x.id == fresh, a, toast) { open(x.id) } } } }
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
                        Gr(t.title.ifBlank { "—" }, sub = t.whenText, leading = { Gic(DshGlyphs.Clock) }, onClick = t.sessionId?.let { sid -> { a.openSession(sid) } }) {
                            KBtn(
                                stringResource(R.string.au_cancel),
                                {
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
                                height = 40.dp, radius = 10.dp, fontSize = 13.5.sp, horizontal = 12.dp, ink = c.danger, enabled = !busy, busy = busy,
                            )
                        }
                    }
                }
            }
            SubNote(stringResource(R.string.au_agent_tasks_note))
        }
        FsSec(stringResource(R.string.au_from_tpl), Modifier.rise(4))
        Column(Modifier.rise(5), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            templates.chunked(2).forEachIndexed { row, pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.height(androidx.compose.foundation.layout.IntrinsicSize.Max)) {
                    pair.forEachIndexed { k, t ->
                        val shape = RoundedCornerShape(18.dp)
                        val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                        Column(
                            Modifier.weight(1f).fillMaxHeight().heightIn(min = 104.dp)
                                .pressScale(interaction, 0.97f)
                                .clip(shape).background(c.s1).border(1.dp, c.line, shape)
                                .clickable(interaction, ripple(), role = Role.Button) { newFrom(row * 2 + k) }.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            AutoIc(t.icon, t.tone)
                            Text(t.name, style = body(14.5.sp, 19.sp, FontWeight.Medium), color = c.t1)
                            Text(t.sub, style = small(12.sp, 16.sp), color = c.t3)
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
    val bg = remember { androidx.compose.animation.Animatable(if (fresh) c.accentSoft else Color.Transparent) }
    LaunchedEffect(fresh) { if (fresh) { bg.snapTo(c.accentSoft); bg.animateTo(Color.Transparent, tween(1_600)) } }
    val onMsg = stringResource(R.string.au_turned_on, x.name)
    val offMsg = stringResource(R.string.au_turned_off, x.name)
    val last = x.history.firstOrNull { it.status != "run" }
    val next = AutomationStore.nextRun(x, now)
    Row(
        Modifier.fillMaxWidth().background(bg.value).heightIn(min = 72.dp).rowClick(onClick = onClick).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AutoIc(x.icon, x.tone, off = !x.on)
        Column(Modifier.weight(1f)) {
            Text(x.name, style = body(15.sp, 19.5.sp, FontWeight.Medium), color = c.t1, maxLines = 1, overflow = TextOverflow.Ellipsis)
            a.scheduleStatus(x.id).takeIf { it.isNotBlank() }?.let { Text(it, style = small(12.5.sp, 16.sp), color = c.t2) }
            val cs = conds(x, short = true)
            Text(whenShort(x) + if (cs.isNotEmpty()) " · $cs" else "", style = small(12.5.sp, 16.sp), color = c.t3)
            val nextText = if (next != null) stringResource(R.string.au_then, nextLabel(next, now, short = true)) else stringResource(R.string.au_off_lc)
            Text(
                buildAnnotatedString {
                    if (last != null) {
                        val (mark, col) = when (last.status) { "ok" -> "✓" to c.ok; "err" -> "✕" to c.danger; else -> "↷" to c.warn }
                        withStyle(SpanStyle(color = col)) { append("$mark " + runDay(last.at, now, false).lowercase()) }
                        append(" · ")
                    }
                    append(nextText)
                },
                style = small(12.5.sp, 16.sp), color = c.t3,
            )
        }
        Tsw(x.on, { on -> if (a.updateExisting(x.copy(on = on))) toast.show(if (on) onMsg else offMsg) }, stringResource(R.string.au_enable, x.name))
    }
}

// ---------- Редактор ----------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AutoEdit(
    x: Automation,
    isNew: Boolean,
    projects: List<AutoProject>,
    now: Long,
    a: AutomationActions,
    toast: ToastState,
    onChange: (Automation) -> Unit,
    onSheet: (String) -> Unit,
    onDuplicate: (Automation) -> Unit,
    onDeleted: () -> Unit,
    onBeforeRun: () -> Unit = {},
    onBeforeDelete: () -> Unit = {},
) {
    val c = Dsh.colors
    val arm = rememberArm()
    val whenFmt = whenText()
    val running = x.history.firstOrNull()?.status == "run"
    val doneMsg = stringResource(R.string.au_deleted, x.name)
    val copySuffix = stringResource(R.string.au_copy_suffix)
    FsView {
        var nameDraft by remember(x.id) { mutableStateOf(x.name) }
        LaunchedEffect(x.name) {
            if (x.name != nameDraft.trim() && x.name.isNotBlank()) nameDraft = x.name
        }
        val shownName = if (isNew) x.name else nameDraft
        if ((isNew && (x.name.isBlank() || x.prompt.isBlank())) || (!isNew && nameDraft.isBlank())) {
            Text(stringResource(R.string.au_required_fields), style = small(), color = c.t2, modifier = Modifier.padding(bottom = 12.dp))
        }
        Input(
            shownName,
            { raw ->
                val clipped = raw.take(40)
                if (isNew) {
                    onChange(x.copy(name = clipped))
                } else {
                    nameDraft = clipped
                    val trimmed = clipped.trim()
                    if (trimmed.isNotEmpty()) onChange(x.copy(name = trimmed))
                }
            },
            stringResource(R.string.au_name_ph),
            single = true,
            Modifier.padding(bottom = 0.dp),
        )
        GLabel(stringResource(R.string.au_what))
        Input(x.prompt, { onChange(x.copy(prompt = it)) }, stringResource(R.string.au_prompt_ph), single = false)
        val hints = stringArrayResource(R.array.au_hints)
        val adds = stringArrayResource(R.array.au_hint_adds)
        FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            hints.forEachIndexed { i, h ->
                Box(
                    Modifier.height(40.dp).clip(RoundedCornerShape(10.dp)).background(c.s2).rowClick { onChange(x.copy(prompt = (x.prompt.trimEnd() + adds[i]).trim())) }.padding(horizontal = 11.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(h, style = body(13.sp, 17.sp), color = c.t2) }
            }
        }
        GLabel(stringResource(R.string.au_when))
        val freqs = listOf(AutoFreq.Daily, AutoFreq.Work, AutoFreq.Week, AutoFreq.Hour)
        val freqLabels = stringArrayResource(R.array.au_freqs).toList()
        val selectFreq: (Int) -> Unit = { i ->
            val f = freqs[i]
            onChange(x.copy(freq = f, days = when (f) { AutoFreq.Work -> listOf(0, 1, 2, 3, 4); AutoFreq.Week -> if (x.days.size == 1) x.days else listOf(0); else -> x.days }))
        }
        if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.2f) {
            FlowRow(
                Modifier.fillMaxWidth().selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                freqLabels.forEachIndexed { i, label ->
                    val on = freqs[i] == x.freq
                    Box(
                        Modifier
                            .heightIn(min = 40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (on) c.s1 else c.s2)
                            .border(1.dp, if (on) c.accent.copy(alpha = 0.45f) else c.line, RoundedCornerShape(12.dp))
                            .selectable(on, role = Role.RadioButton) { selectFreq(i) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(label, style = body(13.5.sp, 18.sp, if (on) FontWeight.Medium else FontWeight.Normal), color = if (on) c.t1 else c.t2)
                    }
                }
            }
        } else {
            Segm(freqLabels, freqs.indexOf(x.freq), selectFreq, fontSize = 12.5.sp)
        }
        if (x.freq == AutoFreq.Week) {
            val days = stringArrayResource(R.array.au_days)
            Row(Modifier.fillMaxWidth().padding(top = 8.dp).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                days.forEachIndexed { i, d ->
                    val on = x.days.firstOrNull() == i
                    val bg by animateColorAsState(if (on) c.accent else c.s2, tween(200), label = "day")
                    Box(
                        Modifier.weight(1f).height(40.dp).clip(RoundedCornerShape(11.dp)).background(bg).selectable(on, role = Role.RadioButton) { onChange(x.copy(days = listOf(i))) },
                        contentAlignment = Alignment.Center,
                    ) { Text(d, style = small(12.5.sp, 16.sp, FontWeight.Medium), color = if (on) c.onAccent else c.t2) }
                }
            }
        }
        if (x.freq != AutoFreq.Hour) {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.au_time), style = body(14.5.sp, 19.sp), color = c.t2, modifier = Modifier.weight(1f))
                TimePill(x.time) { onChange(x.copy(time = it)) }
            }
        }
        if (!isNew) a.scheduleStatus(x.id).takeIf { it.isNotBlank() }?.let { Text(it, style = small(13.sp, 18.sp), color = c.t2) }
        val cs = conds(x, short = false)
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(color = c.t1, fontWeight = FontWeight.Medium)) { append(whenFmt(x)) }
                if (cs.isNotEmpty()) append(", $cs")
            },
            style = small(13.sp, 18.sp), color = c.t2, modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 10.dp),
        )
        Gl(Modifier.padding(top = 12.dp)) {
            row { Gr(stringResource(R.string.au_charge), sub = stringResource(R.string.au_charge_sub), leading = { Gic(DshGlyphs.Bolt) }, onClick = { onChange(x.copy(charge = !x.charge)) }) { DshSwitch(x.charge, { onChange(x.copy(charge = it)) }, Modifier.padding(start = 0.dp), contentDescription = stringResource(R.string.au_charge)) } }
            row { Gr(stringResource(R.string.au_wifi), sub = stringResource(R.string.au_wifi_sub), leading = { Gic(DshGlyphs.Globe) }, onClick = { onChange(x.copy(wifi = !x.wifi)) }) { DshSwitch(x.wifi, { onChange(x.copy(wifi = it)) }, contentDescription = stringResource(R.string.au_wifi)) } }
        }
        GLabel(stringResource(R.string.au_may))
        Gl(Modifier.selectableGroup()) {
            row { Rad(stringResource(R.string.au_p_read), stringResource(R.string.au_p_read_sub), x.perm == "read") { onChange(x.copy(perm = "read")) } }
            row { Rad(stringResource(R.string.au_p_edit), stringResource(R.string.au_p_edit_sub), x.perm == "edit") { onChange(x.copy(perm = "edit")) } }
            row { RadNever(stringResource(R.string.au_p_never), stringResource(R.string.au_p_never_sub)) }
        }
        GLabel(stringResource(R.string.au_notify))
        val notes = listOf("always", "err", "changes")
        Segm(stringArrayResource(R.array.au_notify).toList(), notes.indexOf(x.notify), { onChange(x.copy(notify = notes[it])) })
        GLabel(stringResource(R.string.au_where))
        Gl {
            row { Gr(stringResource(R.string.au_project), leading = { Gic(DshGlyphs.Folder) }, value = projects.firstOrNull { it.path == x.project }?.name ?: x.project.substringAfterLast('/').ifBlank { "—" }, chevron = true, onClick = { onSheet("project") }) }
            row { Gr(stringResource(R.string.au_model), leading = { Gic(DshGlyphs.Cpu) }, value = x.model.ifBlank { stringResource(R.string.au_model_unset) }, chevron = true, onClick = { onSheet("model") }) }
        }
        if (!isNew) {
            KBtn(
                stringResource(if (running) R.string.au_running else R.string.au_run_now), { onBeforeRun(); a.runNow(x.id) },
                Modifier.fillMaxWidth().padding(top = 20.dp), kind = BtnKind.Primary, icon = DshGlyphs.Play, height = 50.dp, radius = 16.dp, busy = running,
            )
            FsSec(stringResource(R.string.au_history), count = x.history.size.toString())
            if (x.history.isEmpty()) {
                Gl { row { Gr(stringResource(R.string.au_history_empty), sub = stringResource(R.string.au_history_empty_sub)) } }
            } else {
                Gl {
                    x.history.forEach { r ->
                        row { HistoryRow(r, now) { r.sessionId?.let(a::openSession) } }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KBtn(stringResource(R.string.au_duplicate), { onDuplicate(x.copy(id = "au" + System.currentTimeMillis(), name = (x.name + copySuffix).take(40), history = emptyList(), createdAt = System.currentTimeMillis())) }, Modifier.weight(1f), kind = BtnKind.Surface, icon = DshGlyphs.Copy, height = 46.dp, fontSize = 14.sp, horizontal = 6.dp)
                KBtn(
                    stringResource(if (arm.armed) R.string.au_delete_arm else R.string.au_delete),
                    { arm.tap { onBeforeDelete(); a.delete(x.id); toast.show(doneMsg); onDeleted() } },
                    Modifier.weight(1f), kind = BtnKind.Surface, icon = DshGlyphs.Trash, height = 46.dp, fontSize = 14.sp, ink = c.danger, horizontal = 6.dp,
                )
            }
        }
    }
}
