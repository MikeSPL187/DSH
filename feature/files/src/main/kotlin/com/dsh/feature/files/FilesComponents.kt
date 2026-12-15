package com.dsh.feature.files

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshColors
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTabs
import com.dsh.core.designsystem.dshHideBehindOverlay
import com.dsh.core.designsystem.highlightCode
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.designsystem.pressScale
import com.dsh.core.model.WorkspacePathGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

internal val Mono = TextStyle(fontFamily = DshFonts.mono)

internal val ViewPadding = PaddingValues(start = DshSpace.screenMargin, end = DshSpace.screenMargin, top = 4.dp, bottom = 28.dp)

@Composable
internal fun objects(n: Int) = pluralStringResource(R.plurals.fs_objects, n, n)

/** «3,2 КБ · вчера» без I/O в композиции. */
@Composable
internal fun formatFileMeta(sizeBytes: Long, lastModifiedMs: Long): String {
    val context = LocalContext.current
    val size = android.text.format.Formatter.formatShortFileSize(context, sizeBytes)
    return "$size · ${relativeTime(lastModifiedMs)}"
}

/** «3,2 КБ · вчера». */
@Composable
internal fun fileMeta(f: File): String = formatFileMeta(f.length(), f.lastModified())

/** «только что», «5 мин назад», «сегодня, 09:30», «вчера», «3 дня назад», «неделю назад»… */
@Composable
internal fun relativeTime(ms: Long): String {
    if (ms <= 0) return ""
    val now = System.currentTimeMillis()
    val diff = (now - ms).coerceAtLeast(0)
    val min = diff / 60_000
    val cal = java.util.Calendar.getInstance()
    val today = cal.apply {
        timeInMillis = now
        set(java.util.Calendar.HOUR_OF_DAY, 0)
        set(java.util.Calendar.MINUTE, 0)
        set(java.util.Calendar.SECOND, 0)
        set(java.util.Calendar.MILLISECOND, 0)
    }.timeInMillis
    val days = ((today - ms) / 86_400_000 + 1).toInt()
    return when {
        min < 1 -> stringResource(R.string.fs_now)
        min < 60 -> pluralStringResource(R.plurals.fs_min_ago, min.toInt(), min.toInt())
        ms >= today -> stringResource(R.string.fs_today, java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(ms)))
        days <= 1 -> stringResource(R.string.fs_yesterday)
        days < 7 -> pluralStringResource(R.plurals.fs_days_ago, days, days)
        days < 14 -> stringResource(R.string.fs_week)
        days < 30 -> pluralStringResource(R.plurals.fs_weeks_ago, days / 7, days / 7)
        days < 60 -> stringResource(R.string.fs_month)
        else -> java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(ms))
    }
}

/** Круглая кнопка-иконка 44–48 dp; невидимая кнопка держит место, как `visibility: hidden`. */
@Composable
internal fun IconBtn(icon: ImageVector, label: String, visible: Boolean = true, size: Dp = 44.dp, tint: Color = Dsh.colors.ink, onClick: () -> Unit) {
    if (!visible) {
        Box(Modifier.size(size).dshHideBehindOverlay(true))
        return
    }
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier
            .size(size)
            .pressScale(interaction, 0.9f)
            .clip(CircleShape)
            .clickable(interaction, ripple(), enabled = true, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(if (size < 44.dp) 18.dp else 21.dp))
    }
}

/** Верхняя панель экрана «Файлы» (Дизайн-система 2.0). */
@Composable
internal fun FilesTopBar(
    top: Entry,
    title: String,
    sub: String,
    showBack: Boolean,
    editorProblem: EditProblem?,
    editorDirty: Boolean,
    editorSaving: Boolean,
    onBack: () -> Unit,
    onSave: () -> Unit,
    onSearch: () -> Unit,
    onEdit: (String) -> Unit,
    onAdd: () -> Unit,
) {
    val c = Dsh.colors
    Row(
        Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (showBack) {
            IconBtn(DshGlyphs.Left, stringResource(R.string.fs_back), onClick = onBack)
        } else {
            Spacer(Modifier.width(8.dp))
        }
        Column(Modifier.weight(1f).padding(start = 2.dp)) {
            Text(title, style = Dsh.type.itemTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sub.isNotEmpty()) Text(sub, style = Dsh.type.caption, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (top is Entry.Edit) {
            if (editorProblem == null) {
                KBtn(
                    stringResource(R.string.fe_save),
                    onSave,
                    Modifier.padding(end = 4.dp),
                    kind = BtnKind.Primary,
                    height = 40.dp,
                    radius = 12.dp,
                    fontSize = 14.5.sp,
                    horizontal = 14.dp,
                    enabled = editorDirty && !editorSaving,
                    busy = editorSaving,
                )
            }
        } else {
            val canFind = top is Entry.Dir || top == Entry.Changes || top == Entry.Log
            IconBtn(DshGlyphs.Search, stringResource(R.string.fs_find), visible = canFind, onClick = onSearch)
            if (top is Entry.Doc && editable(top.path)) {
                IconBtn(DshGlyphs.Pencil, stringResource(R.string.fe_edit)) { onEdit(top.path) }
            } else {
                IconBtn(DshGlyphs.Plus, stringResource(R.string.fs_add), visible = top is Entry.Dir, onClick = onAdd)
            }
        }
    }
}

/** Плоские вкладки `01-3` («Файлы», «Изменения N», «История») поверх [DshTabs]. */
@Composable
internal fun Tabs(tab: Int, count: Int, onTab: (Int) -> Unit) {
    val filesLabel = stringResource(R.string.fs_tab_files)
    val changesBase = stringResource(R.string.fs_tab_changes)
    val changesLabel = if (count > 0) "$changesBase $count" else changesBase
    val historyLabel = stringResource(R.string.fs_tab_history)
    DshTabs(
        tabs = listOf(filesLabel, changesLabel, historyLabel),
        selectedIndex = tab.coerceIn(0, 2),
        onSelect = { idx -> if (idx != tab) onTab(idx) },
        scrollable = false,
    )
}

/** Поле поиска 2.0 (`low`, `13dp` радиус); очищает `\n`/`\r` на вводе. */
@Composable
internal fun SearchField(query: String, onQuery: (String) -> Unit, onClose: () -> Unit) {
    val c = Dsh.colors
    val focus = remember { FocusRequester() }
    val placeholder = stringResource(R.string.fs_search_ph)
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Row(
        Modifier
            .padding(top = 2.dp)
            .fillMaxWidth()
            .height(44.dp)
            .clip(RoundedCornerShape(DshSpace.inputRadius))
            .background(c.low)
            .border(1.dp, c.line, RoundedCornerShape(DshSpace.inputRadius))
            .padding(start = 12.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(DshGlyphs.Search, null, tint = c.muted, modifier = Modifier.size(18.dp))
        Box(Modifier.weight(1f)) {
            val style = Dsh.type.body.copy(color = c.ink)
            if (query.isEmpty()) Text(placeholder, style = Dsh.type.body, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            BasicTextField(
                value = query,
                onValueChange = { onQuery(it.replace("\r", "").replace("\n", "")) },
                singleLine = true,
                textStyle = style,
                cursorBrush = SolidColor(c.accent),
                modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = placeholder },
            )
        }
        IconBtn(DshGlyphs.X, stringResource(R.string.fs_search_close), size = 40.dp, tint = c.muted, onClick = onClose)
    }
}

private val CODE_EXTS = setOf(
    "kt", "kts", "java", "py", "js", "jsx", "ts", "tsx", "go", "rs", "c", "cc", "cpp", "h", "hpp",
    "cs", "swift", "rb", "php", "sh", "bash", "zsh", "sql", "xml", "json", "yaml", "yml", "toml",
    "gradle", "html", "htm", "css", "scss", "dart", "lua",
)
private val DOC_EXTS = setOf("md", "markdown", "txt", "rst", "csv", "log", "pdf", "properties", "env", "ini")

/** Монохромный Lucide-значок файла или папки в стиле Дизайн-системы 2.0 (`01-3`). */
@Composable
internal fun FileTile(name: String, dir: Boolean, size: Dp = 24.dp) {
    val c = Dsh.colors
    val ext = if (name.lastIndexOf('.') > 0) name.substringAfterLast('.').lowercase() else ""
    val icon = when {
        dir -> DshGlyphs.Folder
        ext in ImageExt -> DshGlyphs.Image
        ext in CODE_EXTS -> DshGlyphs.FileCode
        ext in DOC_EXTS -> DshGlyphs.FileText
        else -> DshGlyphs.File
    }
    val tint = if (dir) c.accent else c.soft
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(21.dp))
    }
}

/** Плоский контейнер строк 2.0 на `bg` с верхним и нижним `1dp line` разделителями. */
@Composable
internal fun Group(content: @Composable ColumnScope.() -> Unit) {
    val c = Dsh.colors
    Column(Modifier.fillMaxWidth().background(c.bg)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        content()
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
    }
}

/** Плоская строка файла или папки `.rows.dense` (Дизайн-система 2.0). */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun FileRow(
    name: String,
    meta: String,
    dir: Boolean,
    first: Boolean,
    change: GitChange?,
    onClick: () -> Unit,
    onMore: (() -> Unit)?,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = Dsh.colors
    Column {
        if (!first) Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = DshSpace.rowMin)
                .combinedClickable(role = Role.Button, onLongClick = onMore, onClick = onClick)
                .padding(start = 2.dp, end = 0.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FileTile(name, dir)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(name, style = Dsh.type.rowTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (meta.isNotEmpty()) Text(meta, style = Dsh.type.footnote, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (change != null && !dir && trailing == null) {
                val (badgeText, badgeFg, badgeBg) = when {
                    change.conflicted -> Triple(stringResource(R.string.fs_mc_badge), c.danger, c.redSoft)
                    change.kind == ChangeKind.ADDED -> Triple(stringResource(R.string.fs_badge_new), c.ok, c.greenSoft)
                    else -> Triple(stringResource(R.string.fs_badge_mod), c.warn, c.amberSoft)
                }
                Text(
                    badgeText,
                    style = Dsh.type.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = badgeFg,
                    modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(badgeBg).padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            trailing?.invoke()
            when {
                onMore == null -> Icon(DshGlyphs.Right, null, tint = c.muted, modifier = Modifier.padding(end = 4.dp).size(18.dp))
                else -> IconBtn(DshGlyphs.More, stringResource(R.string.fs_more), size = 40.dp, tint = c.muted, onClick = onMore)
            }
        }
    }
}

/** Подпись раздела `.label` (11sp Mono uppercase) с числом справа. */
@Composable
internal fun Section(label: String, trailing: String? = null) {
    val c = Dsh.colors
    Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            label.uppercase(),
            style = Dsh.type.sectionLabel,
            color = c.muted,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        if (trailing != null) Text(trailing, style = Dsh.type.footnote, color = c.muted)
    }
}

/** Пустое состояние по центру (Дизайн-система 2.0). */
@Composable
internal fun Empty(text: String, hint: String? = null, icon: ImageVector? = null, iconTint: Color = Dsh.colors.ok) {
    val c = Dsh.colors
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (icon != null) {
            Icon(icon, null, tint = iconTint, modifier = Modifier.padding(bottom = 10.dp).size(30.dp))
        }
        Text(text, style = Dsh.type.body, color = c.soft, textAlign = TextAlign.Center)
        if (hint != null) Text(hint, style = Dsh.type.footnote, color = c.muted, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
    }
}

/** «+n −m» цветами: нулевая сторона не пишется, ноль и ноль — пусто. */
internal fun diffStat(added: Int, deleted: Int, ok: Color, danger: Color, gap: String = " "): AnnotatedString =
    buildAnnotatedString {
        if (added > 0) withStyle(SpanStyle(color = ok)) { append("+$added") }
        if (added > 0 && deleted > 0) append(gap)
        if (deleted > 0) withStyle(SpanStyle(color = danger)) { append("−$deleted") }
    }

/** Подсветка для светлых/адаптивных поверхностей — общая с чатом ([highlightCode]). */
internal fun highlight(lines: List<String>, ext: String, c: DshColors): AnnotatedString =
    highlightCode(lines, ext, c)

private data class DocTitleStats(val size: Long, val modified: Long)

@Composable
internal fun titles(
    top: Entry,
    root: File,
    rootName: String,
    git: GitInfo?,
    version: Int,
    dirty: Boolean = false,
    dirCount: Int? = null,
): Pair<String, String> {
    val docStats by produceState<DocTitleStats?>(null, top, root, version) {
        value = if (top is Entry.Doc) {
            withContext(Dispatchers.IO) {
                val target = WorkspacePathGuard.resolveInside(root, top.path, allowRoot = false)
                if (target != null && target.isFile) DocTitleStats(target.length(), target.lastModified()) else null
            }
        } else null
    }
    return when (top) {
        is Entry.Dir -> {
            val countLabel = dirCount?.let { objects(it) }
            if (top.path.isEmpty()) {
                stringResource(R.string.fs_title) to if (countLabel != null) "$rootName · $countLabel" else rootName
            } else {
                File(top.path).name to countLabel.orEmpty()
            }
        }
        is Entry.Doc -> {
            val dir = if (top.path.contains('/')) top.path.substringBeforeLast('/') + "/" else rootName
            File(top.path).name to if (docStats != null) "$dir · ${formatFileMeta(docStats!!.size, docStats!!.modified)}" else dir
        }
        is Entry.Diff -> stringResource(R.string.fs_diff_title) to top.path
        is Entry.Edit -> File(top.path).name to stringResource(if (dirty) R.string.fe_sub_dirty else R.string.fe_sub)
        is Entry.MergeConflict -> stringResource(R.string.fs_mc_title) to top.path
        Entry.Changes -> stringResource(R.string.fs_changes_title) to (git?.branch?.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.fs_changes_sub, rootName, it) } ?: rootName)
        Entry.DiffReview -> stringResource(R.string.fs_diff_review_title) to (git?.branch?.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.fs_changes_sub, rootName, it) } ?: rootName)
        Entry.Search -> stringResource(R.string.fs_search_title) to stringResource(R.string.fs_search_sub)
        Entry.Log -> stringResource(R.string.fs_history) to (git?.branch?.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.fs_history_branch, it) } ?: rootName)
        is Entry.Commit -> stringResource(R.string.fs_commit_title) to top.info.short
        is Entry.CommitDiff -> top.file.path.substringAfterLast('/') to stringResource(R.string.fs_commit_in, top.info.short)
    }
}
