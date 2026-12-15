package com.dsh.feature.files

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshSectionLabel
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshSwitch
import com.dsh.core.designsystem.DshTabs
import com.dsh.core.designsystem.DshTag
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.launch

/** Почта похожа на настоящую: что-то@что-то, без пробелов (git сам её не проверяет). */
internal fun plausibleEmail(text: String): Boolean = Regex("""^[^@\s]+@[^@\s]+$""").matches(text.trim())

/** Лист «Коммит в <ветка>» (`21-1`) в Дизайн-системе 2.0. */
@Composable
internal fun ColumnScope.CommitSheetBody(
    info: GitInfo,
    git: FilesGit,
    writeMessage: (suspend (GitInfo) -> Result<String>)?,
    onCancel: () -> Unit,
    onCommitted: (hash: String, subject: String) -> Unit,
    onToast: (String) -> Unit,
) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf("") }
    var writing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var known by remember { mutableStateOf<Pair<String, String>?>(null) }
    var editWho by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val stagedFiles = remember(info.changes) { info.changes.filter { it.staged } }
    val conflictCount = remember(info.changes) { info.changes.count { it.conflicted } }
    var stagedOnly by remember(info.changes) { mutableStateOf(stagedFiles.isNotEmpty()) }
    LaunchedEffect(git) {
        known = runSuspendCatching { git.identity() }.getOrNull()
        known?.let { (n, e) -> name = n; email = e }
    }
    val whoFailed = stringResource(R.string.fs_cm_who_failed)
    val aiFailedMsg = stringResource(R.string.fs_cm_ai_failed)
    val commitFailedMsg = stringResource(R.string.fs_cm_failed)
    val askWho = known == null || editWho
    val activeFiles = if (stagedOnly) stagedFiles else info.changes
    val ready = message.isNotBlank() && name.isNotBlank() && plausibleEmail(email) && activeFiles.isNotEmpty() && conflictCount == 0 && !busy

    DshSheetTitle(if (info.branch.isNotEmpty()) stringResource(R.string.fs_cm_title, info.branch) else stringResource(R.string.fs_cm_title_plain))
    if (conflictCount > 0) {
        DshNote(
            text = stringResource(R.string.fs_mc_banner, conflictCount),
            kind = DshNoteKind.Danger,
            icon = DshGlyphs.GitMerge,
            modifier = Modifier.padding(bottom = 12.dp),
        )
    }
    if (stagedFiles.isNotEmpty()) {
        DshTabs(
            tabs = listOf(
                "${stringResource(R.string.fs_cm_scope_staged)} (${stagedFiles.size})",
                "${stringResource(R.string.fs_cm_scope_all)} (${info.changes.size})",
            ),
            selectedIndex = if (stagedOnly) 0 else 1,
            onSelect = { idx -> stagedOnly = idx == 0; error = null },
            scrollable = false,
            modifier = Modifier.padding(bottom = 12.dp),
        )
    }
    CmField(
        message,
        { if (!writing) { message = it; error = null } },
        stringResource(R.string.fs_cm_ph),
        minHeight = 96.dp,
        singleLine = false,
        description = stringResource(R.string.fs_cm_msg_label),
        capitalize = true,
        enabled = !writing,
    )
    if (writeMessage != null) {
        AiButton(
            label = stringResource(if (writing) R.string.fs_commit_writing else R.string.fs_cm_ai),
            enabled = !writing,
        ) {
            val beforeGenerate = message
            writing = true
            scope.launch {
                val scopeInfo = if (stagedOnly) info.copy(changes = stagedFiles) else info
                runSuspendCatching { writeMessage(scopeInfo) }
                    .getOrElse { Result.failure(it) }
                    .onSuccess { generated ->
                        // Не перезаписываем текст, изменённый пользователем вручную (DSH-163).
                        if (message == beforeGenerate) {
                            message = generated.trim()
                            error = null
                        }
                    }
                    .onFailure { onToast(it.message?.ifBlank { null } ?: aiFailedMsg) }
                writing = false
            }
        }
    }
    val files = activeFiles
    val plus = files.sumOf { it.added.coerceAtLeast(0) }
    val minus = files.sumOf { it.deleted.coerceAtLeast(0) }
    Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(DshGlyphs.File, null, tint = c.soft, modifier = Modifier.size(18.dp))
        Text(
            buildAnnotatedString {
                append(pluralStringResource(R.plurals.fs_files_n, files.size, files.size))
                append(" · ")
                if (plus > 0 || minus > 0) {
                    append(diffStat(plus, minus, c.ok, c.danger))
                    append(" · ")
                }
                append(stringResource(if (stagedOnly) R.string.fs_cm_staged else R.string.fs_cm_all))
            },
            style = Dsh.type.callout,
            color = c.soft,
        )
    }
    DshSectionLabel(stringResource(R.string.fs_cm_author))
    if (!askWho) {
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                buildAnnotatedString {
                    append(stringResource(R.string.fs_cm_as))
                    append(" ")
                    withStyle(SpanStyle(color = c.ink, fontWeight = FontWeight.Medium)) { append(name) }
                    append(" · $email")
                },
                style = Dsh.type.callout,
                color = c.soft,
                modifier = Modifier.weight(1f),
            )
            Text(
                stringResource(R.string.fs_cm_change),
                style = Dsh.type.callout.copy(fontWeight = FontWeight.Medium),
                color = c.accent,
                modifier = Modifier
                    .heightIn(min = 40.dp)
                    .clip(RoundedCornerShape(DshSpace.chipRadius))
                    .clickable(role = Role.Button) { editWho = true }
                    .padding(horizontal = 10.dp, vertical = 10.dp),
            )
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CmField(name, { name = it }, stringResource(R.string.fs_cm_name), description = stringResource(R.string.fs_cm_name), capitalize = true)
            CmField(email, { email = it }, stringResource(R.string.fs_cm_email), description = stringResource(R.string.fs_cm_email), keyboard = KeyboardType.Email)
        }
    }
    error?.let {
        DshNote(text = it, kind = DshNoteKind.Danger, modifier = Modifier.padding(top = 10.dp))
    }
    Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        DshButton(stringResource(R.string.fs_cancel), onCancel, Modifier.weight(1f), kind = DshButtonKind.Ghost)
        DshButton(
            stringResource(if (busy) R.string.fs_cm_committing else R.string.fs_cm_go),
            {
                busy = true
                scope.launch {
                    val who = name.trim() to email.trim()
                    val identityOk = who == known || runSuspendCatching { git.setIdentity(who.first, who.second) }.getOrDefault(false)
                    if (!identityOk) { busy = false; error = whoFailed; return@launch }
                    val trimmed = message.trim()
                    val subject = trimmed.lineSequence().first()
                    val res = runSuspendCatching {
                        if (stagedOnly) git.commitStaged(trimmed) else git.commit(trimmed)
                    }.getOrElse { Result.failure(it) }
                    res.onSuccess { onCommitted(it, subject) }.onFailure { error = it.message?.ifBlank { null } ?: commitFailedMsg }
                    busy = false
                }
            },
            Modifier.weight(1.35f),
            kind = DshButtonKind.Primary,
            enabled = ready,
            busy = busy,
        )
    }
}

/** Поле ввода 2.0 (`low`, `13dp` радиус, `1.5dp accent` в фокусе). */
@Composable
private fun CmField(
    value: String,
    onValue: (String) -> Unit,
    placeholder: String,
    description: String,
    minHeight: Dp = 48.dp,
    singleLine: Boolean = true,
    capitalize: Boolean = false,
    keyboard: KeyboardType = KeyboardType.Text,
    mono: Boolean = false,
    enabled: Boolean = true,
) {
    val c = Dsh.colors
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(DshSpace.inputRadius)
    val style = if (mono) TextStyle(fontFamily = DshFonts.mono, fontSize = 14.sp, lineHeight = 21.sp, color = c.ink)
    else Dsh.type.body.copy(color = c.ink)
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = minHeight)
            .clip(shape)
            .background(c.low)
            .border(if (focused) 1.5.dp else 1.dp, if (focused) c.accent else c.line, shape)
            .padding(horizontal = 14.dp, vertical = if (singleLine) 0.dp else 12.dp),
        contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart,
    ) {
        if (value.isEmpty()) Text(placeholder, style = style.copy(color = c.muted))
        BasicTextField(
            value,
            onValue,
            enabled = enabled,
            singleLine = singleLine,
            textStyle = style,
            cursorBrush = SolidColor(c.accent),
            keyboardOptions = KeyboardOptions(
                capitalization = if (capitalize) KeyboardCapitalization.Sentences else KeyboardCapitalization.None,
                autoCorrectEnabled = capitalize,
                keyboardType = keyboard,
                imeAction = if (singleLine) ImeAction.Next else ImeAction.Default,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = description }
                .then(if (singleLine) Modifier.height(minHeight) else Modifier),
            decorationBox = { inner -> Box(Modifier.fillMaxWidth(), contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart) { inner() } },
        )
    }
}

/**
 * Карточка синхронизации (`21-2`): неотправленные коммиты, отправка в `origin/<ветка>`,
 * опциональные FF pull и перенос в новую ветку + PR.
 */
@Composable
internal fun UnpushedCard(
    count: Int,
    subject: String,
    target: String?,
    pushing: Boolean,
    signedIn: Boolean,
    onPush: () -> Unit,
    onNewBranch: (() -> Unit)? = null,
    onPull: (() -> Unit)? = null,
    pulling: Boolean = false,
) {
    val c = Dsh.colors
    DshBox(Modifier.padding(top = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DshCircleBadge(size = 36.dp, bg = c.blueSoft, ink = c.accent) {
                Icon(DshGlyphs.Git, null, modifier = Modifier.size(18.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(pluralStringResource(R.plurals.fs_unpushed, count, count), style = Dsh.type.rowTitle, color = c.ink)
                if (subject.isNotEmpty()) Text(subject, style = Dsh.type.footnote, color = c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (target != null) {
            DshButton(
                text = if (pushing) stringResource(R.string.fs_pushing) else stringResource(R.string.fs_push, target),
                onClick = onPush,
                modifier = Modifier.fillMaxWidth(),
                kind = DshButtonKind.Primary,
                icon = if (pushing) null else DshGlyphs.Up,
                enabled = !pushing && !pulling,
                busy = pushing,
            )
            if (onPull != null && !pushing) {
                DshButton(
                    text = stringResource(R.string.fs_pull_btn),
                    onClick = onPull,
                    modifier = Modifier.fillMaxWidth(),
                    kind = DshButtonKind.Ghost,
                    icon = if (pulling) null else DshGlyphs.Down,
                    enabled = !pulling,
                    busy = pulling,
                )
            }
            if (onNewBranch != null && !pushing) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 42.dp)
                        .clip(RoundedCornerShape(DshSpace.chipRadius))
                        .clickable(role = Role.Button, onClick = onNewBranch)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                ) {
                    Icon(DshGlyphs.GitPullRequest, null, tint = c.accent, modifier = Modifier.size(17.dp))
                    Text(
                        stringResource(R.string.fs_new_branch_pr),
                        style = Dsh.type.callout.copy(fontWeight = FontWeight.Medium),
                        color = c.accent,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!signedIn) Text(
                stringResource(R.string.fs_push_hint),
                style = Dsh.type.footnote,
                color = c.muted,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** Карточка ветки и PR на GitHub (`21-4`) в Дизайн-системе 2.0. */
@Composable
internal fun PullCard(state: BranchState, onCreate: () -> Unit, onOpen: (String) -> Unit) {
    val c = Dsh.colors
    val pull = state.pull
    DshBox(Modifier.padding(top = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DshCircleBadge(
                size = 36.dp,
                bg = if (pull != null) c.greenSoft else c.blueSoft,
                ink = if (pull != null) c.ok else c.accent,
            ) {
                Icon(DshGlyphs.GitPullRequest, null, modifier = Modifier.size(18.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (pull != null) {
                    Text(stringResource(R.string.fs_pr_n, pull.number), style = Dsh.type.rowTitle, color = c.ink)
                    val st = stringResource(if (pull.draft) R.string.fs_pr_state_draft else R.string.fs_pr_state_open)
                    Text("${pull.title} · $st", style = Dsh.type.footnote, color = c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                } else {
                    Text(stringResource(R.string.fs_pr_card), style = Dsh.type.rowTitle, color = c.ink)
                    Text("${state.branch} → ${state.base}", style = Mono.copy(fontSize = 12.sp), color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (pull != null) {
            DshButton(stringResource(R.string.fs_pr_open), { onOpen(pull.url) }, Modifier.fillMaxWidth(), kind = DshButtonKind.Ghost, icon = DshGlyphs.Link)
        } else {
            DshButton(stringResource(R.string.fs_pr_create), onCreate, Modifier.fillMaxWidth(), kind = DshButtonKind.Primary, icon = DshGlyphs.Up)
        }
    }
}

/** Лист «Новая ветка» (`20-4`) в Дизайн-системе 2.0. */
@Composable
internal fun ColumnScope.BranchSheetBody(suggested: String, base: String, git: FilesGit, onCancel: () -> Unit, onMoved: () -> Unit) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(suggested) }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val n = name.trim()
    val problem = when (branchNameProblem(n, base)) {
        BranchNameProblem.CHARS -> stringResource(R.string.fs_br_chars)
        BranchNameProblem.FORM -> stringResource(R.string.fs_br_form)
        BranchNameProblem.IS_BASE -> stringResource(R.string.fs_br_is_base, base)
        null -> null
    }
    val res = LocalContext.current.resources
    val exists = stringResource(R.string.fs_br_exists)
    DshSheetTitle(stringResource(R.string.fs_br_title))
    Text(
        stringResource(R.string.fs_br_hint, base),
        style = Dsh.type.callout,
        color = c.soft,
        modifier = Modifier.padding(bottom = 12.dp),
    )
    CmField(name, { name = it.replace(" ", "-"); failure = null }, "dsh/…", description = stringResource(R.string.fs_br_label), mono = true)
    val errMsg = problem ?: failure
    if (!errMsg.isNullOrBlank()) {
        DshNote(text = errMsg, kind = DshNoteKind.Danger, modifier = Modifier.padding(top = 10.dp))
    }
    Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        DshButton(stringResource(R.string.fs_cancel), onCancel, Modifier.weight(1f), kind = DshButtonKind.Ghost)
        DshButton(
            stringResource(R.string.fs_br_go),
            {
                busy = true
                scope.launch {
                    runSuspendCatching { git.moveToBranch(n) }
                        .getOrElse { Result.failure(it) }
                        .onSuccess { onMoved() }
                        .onFailure {
                            failure = when {
                                it is BranchExistsException -> exists
                                !it.message.isNullOrBlank() -> res.getString(R.string.fs_br_failed, it.message!!)
                                else -> res.getString(R.string.fs_br_failed_generic)
                            }
                        }
                    busy = false
                }
            },
            Modifier.weight(1.35f),
            kind = DshButtonKind.Primary,
            enabled = n.isNotEmpty() && problem == null && !busy,
            busy = busy,
        )
    }
}

/** Лист «Запрос на слияние» (`21-3`) в Дизайн-системе 2.0. */
@Composable
internal fun ColumnScope.PullSheetBody(
    state: BranchState,
    git: FilesGit,
    writeText: (suspend (List<String>) -> Result<String>)?,
    initialDraft: PullDraft? = null,
    onDraftChange: (PullDraft?) -> Unit = {},
    onCancel: () -> Unit,
    onCreated: (PullInfo) -> Unit,
    onNeedLogin: (auth: Boolean) -> Unit,
    onExists: () -> Unit,
    onToast: (String) -> Unit,
) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    var title by remember(state.branch, state.base) { mutableStateOf(initialDraft?.title.orEmpty()) }
    var body by remember(state.branch, state.base) { mutableStateOf(initialDraft?.body.orEmpty()) }
    var draft by remember(state.branch, state.base) { mutableStateOf(initialDraft?.draft ?: false) }
    var writing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var commits by remember { mutableStateOf<List<String>>(emptyList()) }
    var commitsLoaded by remember(git, state.branch) { mutableStateOf(false) }
    val res = LocalContext.current.resources
    val prAiFailedMsg = stringResource(R.string.fs_pr_ai_failed)
    fun persistDraft(t: String = title, b: String = body, d: Boolean = draft) {
        onDraftChange(PullDraft(state.branch, state.base, t, b, d))
    }
    LaunchedEffect(git, state.branch) {
        commitsLoaded = false
        commits = runSuspendCatching { git.branchCommits() }.getOrDefault(emptyList())
        commitsLoaded = true
        if (title.isEmpty()) {
            title = commits.firstOrNull()?.lineSequence()?.first()?.trim()
                ?: state.branch.removePrefix("dsh/").replace('-', ' ').replaceFirstChar { it.uppercase() }
            persistDraft(t = title)
        }
    }
    val texts = mapOf(
        PullProblem.NO_ACCESS to stringResource(R.string.fs_pr_no_access),
        PullProblem.NO_COMMITS to stringResource(R.string.fs_pr_no_commits, state.base),
        PullProblem.DRAFT_UNSUPPORTED to stringResource(R.string.fs_pr_draft_unsupported),
        PullProblem.NOT_GITHUB to stringResource(R.string.fs_pr_not_github),
        PullProblem.BRANCH_CHANGED to stringResource(R.string.fs_pr_branch_changed),
    )

    DshSheetTitle(stringResource(R.string.fs_pr_title))
    Row(Modifier.padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DshTag(text = state.branch, bg = c.low, ink = c.ink, modifier = Modifier.weight(1f, fill = false))
        Icon(DshGlyphs.Arrow, null, tint = c.muted, modifier = Modifier.size(16.dp))
        DshTag(text = state.base, bg = c.blueSoft, ink = c.accent)
    }
    CmField(title, { title = it; error = null; persistDraft(t = it) }, stringResource(R.string.fs_pr_name_ph), description = stringResource(R.string.fs_pr_name_ph), capitalize = true)
    Box(Modifier.padding(top = 8.dp)) {
        CmField(
            body,
            { if (!writing) { body = it; persistDraft(b = it) } },
            stringResource(R.string.fs_pr_body_ph),
            minHeight = 88.dp,
            singleLine = false,
            description = stringResource(R.string.fs_pr_body_label),
            capitalize = true,
            enabled = !writing,
        )
    }
    if (writeText != null) AiButton(stringResource(if (writing) R.string.fs_pr_writing else R.string.fs_pr_ai), enabled = !writing && commitsLoaded && commits.isNotEmpty()) {
        val beforeGenerate = body
        writing = true
        scope.launch {
            runSuspendCatching { writeText(commits) }
                .getOrElse { Result.failure(it) }
                .onSuccess { generated ->
                    if (body == beforeGenerate) {
                        body = generated.trim()
                        persistDraft(b = body)
                    }
                }
                .onFailure { onToast(it.message?.ifBlank { null } ?: prAiFailedMsg) }
            writing = false
        }
    }
    Row(
        Modifier
            .padding(top = 8.dp)
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(DshSpace.chipRadius))
            .toggleable(value = draft, role = Role.Switch) { next -> draft = next; error = null; persistDraft(d = next) }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(R.string.fs_pr_draft), style = Dsh.type.rowTitle, color = c.ink)
            Text(stringResource(R.string.fs_pr_draft_hint), style = Dsh.type.footnote, color = c.muted)
        }
        Box(Modifier.clearAndSetSemantics { }.focusProperties { canFocus = false }) {
            DshSwitch(draft, { draft = it; error = null; persistDraft(d = it) }, contentDescription = null)
        }
    }
    error?.let {
        DshNote(text = it, kind = DshNoteKind.Danger, modifier = Modifier.padding(top = 6.dp))
    }
    Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        DshButton(stringResource(R.string.fs_cancel), onCancel, Modifier.weight(1f), kind = DshButtonKind.Ghost)
        DshButton(
            stringResource(if (busy) R.string.fs_pr_creating else R.string.fs_pr_go),
            {
                busy = true
                scope.launch {
                    runSuspendCatching {
                        git.createPull(
                            title = title.trim(),
                            body = body.trim(),
                            draft = draft,
                            expectedHead = state.branch,
                            expectedBase = state.base,
                        )
                    }
                        .getOrElse { Result.failure(it) }
                        .onSuccess(onCreated)
                        .onFailure { e ->
                            when (val p = (e as? PullException)?.problem ?: PullProblem.OTHER) {
                                PullProblem.NEED_LOGIN, PullProblem.AUTH -> {
                                    persistDraft()
                                    onNeedLogin(p == PullProblem.AUTH)
                                }
                                PullProblem.EXISTS -> onExists()
                                else -> error = texts[p] ?: e.message?.ifBlank { null }?.let { res.getString(R.string.fs_pr_failed, it) } ?: res.getString(R.string.fs_pr_failed_generic)
                            }
                        }
                    busy = false
                }
            },
            Modifier.weight(1.35f),
            kind = DshButtonKind.Primary,
            enabled = title.isNotBlank() && !busy,
            busy = busy,
        )
    }
}

/** Кнопка генерации ИИ на `blueSoft`. */
@Composable
private fun AiButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    val c = Dsh.colors
    val ink = if (enabled) c.accent else c.muted
    Row(
        Modifier
            .padding(top = 8.dp)
            .height(40.dp)
            .clip(RoundedCornerShape(DshSpace.chipRadius))
            .background(if (enabled) c.blueSoft else c.low)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(DshGlyphs.Spark, null, tint = ink, modifier = Modifier.size(17.dp))
        Text(label, style = Dsh.type.callout.copy(fontWeight = FontWeight.Medium), color = ink)
    }
}

/** Тексты итогов отправки: успех и объяснение каждой причины отказа (без двухпроходного `.format`). */
internal class PushMessages(
    private val resources: android.content.res.Resources,
    private val texts: Map<PushProblem, String>,
) {
    fun pushed(target: String): String = resources.getString(R.string.fs_pushed, target)
    fun of(problem: PushProblem, detail: String): String = texts[problem] ?: resources.getString(R.string.fs_push_failed, detail)

    companion object {
        @Composable
        fun load() = PushMessages(
            resources = LocalContext.current.resources,
            texts = mapOf(
                PushProblem.NOT_GITHUB to stringResource(R.string.fs_push_not_github),
                PushProblem.UNSAFE_CONFIG to stringResource(R.string.fs_push_unsafe),
                PushProblem.DETACHED to stringResource(R.string.fs_push_detached),
                PushProblem.REJECTED to stringResource(R.string.fs_push_rejected),
                PushProblem.AUTH to stringResource(R.string.fs_push_auth),
                PushProblem.NEED_LOGIN to stringResource(R.string.fs_push_hint),
            ),
        )
    }
}
