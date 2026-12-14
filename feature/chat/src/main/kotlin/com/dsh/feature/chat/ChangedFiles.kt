package com.dsh.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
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
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.protocol.ChangedFileInfo
import com.dsh.core.protocol.ChangesDiffInfo
import com.dsh.core.protocol.ChangesSummaryInfo

/** Сколько файлов видно до «Все N». */
private const val CHANGED_COLLAPSED_ROWS = 4

/**
 * Итог запроса `.changes`: «Изменения» и +n −m, ниже файлы моноширинным с их счётом.
 * Нажатие на файл открывает его diff.
 */
@Composable
fun ChangedFilesCard(
    summary: ChangesSummaryInfo,
    onOpenDiff: (index: Int) -> Unit,
    modifier: Modifier = Modifier,
    onOpenDiffReview: (() -> Unit)? = null,
) {
    if (summary.files.isEmpty()) return
    val c = Dsh.colors
    var expanded by remember(summary.seq) { mutableStateOf(false) }
    val foldable = summary.files.size > CHANGED_COLLAPSED_ROWS
    val rows = if (foldable && !expanded) summary.files.take(CHANGED_COLLAPSED_ROWS) else summary.files
    val shape = RoundedCornerShape(18.dp)
    Column(modifier.padding(top = 4.dp, bottom = 16.dp).fillMaxWidth().clip(shape).background(c.s1).border(1.dp, c.line, shape)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = if (onOpenDiffReview != null) 8.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(R.string.ck_changes),
                style = ckBody(14.5.sp, 18.sp, FontWeight.Medium),
                color = c.t1,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Stat(summary.added, summary.deleted)
            if (onOpenDiffReview != null) {
                Row(
                    Modifier
                        .heightIn(min = 40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(c.accentSoft)
                        .clickable(role = Role.Button, onClick = onOpenDiffReview)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(DshGlyphs.Eye, contentDescription = null, tint = c.accent, modifier = Modifier.size(15.dp))
                    Text(
                        text = stringResource(R.string.w6_open_diff_review),
                        style = ckBody(12.5.sp, 16.sp, FontWeight.Medium),
                        color = c.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        rows.forEachIndexed { i, file ->
            val index = summary.files.indexOf(file).takeIf { it >= 0 } ?: i
            Row(
                Modifier.fillMaxWidth().heightIn(min = 44.dp).topLine().clickable(role = Role.Button) { onOpenDiff(index) }.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(DshGlyphs.File, null, tint = c.t3, modifier = Modifier.size(18.dp))
                Text(file.display, style = ckMono(13.sp, 17.sp), color = c.t1, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                FileStat(file)
            }
        }
        if (foldable) {
            Box(
                Modifier.fillMaxWidth().topLine().clickable(role = Role.Button) { expanded = !expanded }.padding(vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (expanded) stringResource(R.string.changes_collapse) else stringResource(R.string.changes_all, summary.files.size),
                    style = ckBody(13.5.sp, 17.sp), color = c.accent,
                )
            }
        }
    }
}

@Composable
private fun Modifier.topLine(): Modifier {
    val line = Dsh.colors.line
    return drawBehind { drawRect(line, size = Size(size.width, 1.dp.toPx())) }
}

/** `.stat`: «+n −m» моноширинным, плюс зелёным, минус красным. */
@Composable
private fun Stat(added: Int, deleted: Int) {
    val c = Dsh.colors
    Text(
        buildAnnotatedString {
            if (added > 0) withStyle(SpanStyle(color = c.ok)) { append("+$added") }
            if (added > 0 && deleted > 0) append(" ")
            if (deleted > 0) withStyle(SpanStyle(color = c.danger)) { append("−$deleted") }
        },
        style = ckMono(12.5.sp, 16.sp),
    )
}

@Composable
private fun FileStat(file: ChangedFileInfo) {
    val c = Dsh.colors
    when {
        file.binary -> Text(stringResource(R.string.changes_binary), style = ckBody(12.sp), color = c.t3)
        file.oversized -> Text(stringResource(R.string.changes_oversized), style = ckBody(12.sp), color = c.t3)
        else -> Stat(file.added, file.deleted)
    }
}

/**
 * Лист с изменениями одного файла: шапка `.diff .f` и строки — удалённые на danger-soft,
 * добавленные на ok-soft; длинные строки прокручиваются вбок.
 *
 * @param diff null — загружается или не удалось.
 */
@Composable
fun ColumnScope.ChangeDiffBody(title: String, diff: ChangesDiffInfo?, loading: Boolean) {
    val c = Dsh.colors
    DshSheetTitle(title.substringAfterLast('/'))
    val note = when {
        loading -> stringResource(R.string.ck_loading)
        diff == null -> stringResource(R.string.changes_diff_failed)
        diff.kind == "binary" -> stringResource(R.string.changes_binary)
        diff.kind == "oversized" -> stringResource(R.string.changes_oversized)
        else -> null
    }
    if (note != null || diff == null) {
        Text(note.orEmpty(), style = ckBody(14.sp, 19.sp), color = c.t3, modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp))
        return
    }
    val renderRows = remember(diff) {
        buildList<DiffRenderRow> {
            diff.hunks.forEach { h ->
                add(DiffRenderRow.Header("@@ −${h.oldStart},${h.oldLines} +${h.newStart},${h.newLines} @@"))
                h.lines.forEach { line ->
                    val sign = line.firstOrNull()
                    val clipped = if (line.length > MAX_DIFF_LINE_CHARS) line.take(MAX_DIFF_LINE_CHARS) + "…" else line
                    add(DiffRenderRow.Line(sign, if (sign == '-') "−" + clipped.drop(1) else clipped))
                }
            }
        }
    }
    val longestLineChars = remember(renderRows) {
        renderRows.maxOfOrNull { row ->
            when (row) {
                is DiffRenderRow.Header -> row.text.length
                is DiffRenderRow.Line -> row.text.length
            }
        } ?: 0
    }
    val shape = RoundedCornerShape(12.dp)
    Column(Modifier.fillMaxWidth().clip(shape).border(1.dp, c.line, shape)) {
        Row(Modifier.fillMaxWidth().background(c.s2).padding(horizontal = 10.dp, vertical = 7.dp)) {
            Text(title, style = ckMono(12.sp, 20.4.sp), color = c.t2, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        }
        BoxWithConstraints(Modifier.fillMaxWidth().heightIn(max = 460.dp)) {
            val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
            val contentWidth = maxOf(maxWidth, (longestLineChars * 7.6f * fontScale + 24f).dp.coerceAtMost(5000.dp))
            Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                LazyColumn(Modifier.width(contentWidth).heightIn(max = 460.dp)) {
                    itemsIndexed(renderRows, key = { index, _ -> index }) { _, row ->
                        when (row) {
                            is DiffRenderRow.Header -> Text(
                                row.text,
                                style = ckMono(12.sp, 20.4.sp), color = c.t3, softWrap = false, maxLines = 1,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 2.dp),
                            )
                            is DiffRenderRow.Line -> {
                                val (bg, fg) = when (row.sign) {
                                    '+' -> c.okSoft to c.ok
                                    '-' -> c.dangerSoft to c.danger
                                    else -> androidx.compose.ui.graphics.Color.Transparent to c.t1
                                }
                                Text(
                                    row.text,
                                    style = ckMono(12.sp, 20.4.sp), color = fg, softWrap = false, maxLines = 1,
                                    modifier = Modifier.fillMaxWidth().background(bg).padding(horizontal = 10.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private const val MAX_DIFF_LINE_CHARS = 500

private sealed interface DiffRenderRow {
    data class Header(val text: String) : DiffRenderRow
    data class Line(val sign: Char?, val text: String) : DiffRenderRow
}

