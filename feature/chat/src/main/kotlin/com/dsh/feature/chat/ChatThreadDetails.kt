package com.dsh.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshCodeBlock
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshHeadlessModal
import com.dsh.core.designsystem.DshSectionLabel
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.model.MessageFeedbackInfo
import com.dsh.core.protocol.parseHostJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** Лист деталей шага: что за инструмент, его аргументы и полный вывод. */
@Composable
internal fun ColumnScope.ToolDetailBody(detail: ToolDetailData) {
    val c = Dsh.colors
    Row(
        Modifier.padding(top = 2.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        DshCircleBadge(size = 38.dp, bg = if (detail.status == "error") c.redSoft else c.low, ink = if (detail.status == "error") c.danger else c.soft) {
            Icon(toolGlyph(detail.name), null, modifier = Modifier.size(19.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(ckToolTitle(detail.name), style = Dsh.type.title, color = c.ink)
            Text(
                stringResource(
                    when (detail.status) {
                        "running" -> R.string.tool_detail_running
                        "error" -> R.string.tool_detail_error
                        else -> R.string.tool_detail_done
                    },
                ),
                style = Dsh.type.footnote,
                color = if (detail.status == "error") c.danger else c.muted,
            )
        }
    }
    val args = remember(detail.args) {
        if (detail.args.length > MAX_DETAIL_CHARS) return@remember detail.args
        runCatching {
            PrettyArgsJson.encodeToString(JsonElement.serializer(), Json.parseHostJson(detail.args))
        }.getOrElse { detail.args }
    }
    if (args.isNotBlank()) CodeSection(stringResource(R.string.tool_detail_args), args)
    if (detail.body.isNotBlank()) {
        CodeSection(
            stringResource(if (detail.status == "error") R.string.tool_detail_error_output else R.string.tool_detail_output),
            detail.body,
        )
    }
}

/** Сколько символов аргументов и вывода показывает лист деталей (H-4): дальше — пометка, что текст длиннее. */
internal const val MAX_DETAIL_CHARS = 64 * 1024

/** Текст для листа деталей: не длиннее [MAX_DETAIL_CHARS]; null вторым — показан целиком. */
internal fun detailText(text: String): Pair<String, Int?> =
    if (text.length <= MAX_DETAIL_CHARS) text to null
    else text.take(MAX_DETAIL_CHARS) to text.length

@Composable
private fun CodeSection(label: String, full: String) {
    val (text, totalChars) = remember(full) { detailText(full) }
    val c = Dsh.colors
    DshSectionLabel(
        text = label,
        modifier = Modifier.padding(top = 10.dp, bottom = 6.dp),
    )
    SelectionContainer {
        DshCodeBlock(code = text)
    }
    if (totalChars != null) {
        Text(
            stringResource(R.string.tool_detail_truncated, MAX_DETAIL_CHARS / 1024, (totalChars + 1023) / 1024),
            style = Dsh.type.footnote,
            color = c.muted,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

/**
 * Оценка ответа (плагин message-feedback): «полезно / не полезно» такими же кнопками,
 * как «Копировать»; после оценки — заметка в небольшом поле под ответом.
 */
@Composable
internal fun MessageFeedbackActions(
    current: MessageFeedbackInfo?,
    onRating: (String) -> Unit,
    onNote: (String) -> Unit,
) {
    val c = Dsh.colors
    var noteOpen by remember { mutableStateOf(false) }
    ChatIconBtn(DshGlyphs.ThumbsUp, stringResource(R.string.feedback_helpful), tint = if (current?.rating == "positive") c.accent else c.muted, iconSize = 18.dp) {
        onRating("positive")
    }
    ChatIconBtn(DshGlyphs.ThumbsDown, stringResource(R.string.feedback_not_helpful), tint = if (current?.rating == "negative") c.danger else c.muted, iconSize = 18.dp) {
        onRating("negative")
    }
    if (current != null) {
        ChatIconBtn(
            DshGlyphs.Pencil,
            stringResource(if (current.note.isNullOrBlank()) R.string.feedback_add_note else R.string.feedback_edit_note),
            tint = c.muted,
            iconSize = 18.dp,
        ) { noteOpen = !noteOpen }
    }
    if (noteOpen) {
        var draft by remember(current?.note) { mutableStateOf(current?.note.orEmpty()) }
        val noteHint = stringResource(R.string.feedback_note_hint)
        DshHeadlessModal(onDismiss = { noteOpen = false }) {
            DshSheetTitle(stringResource(R.string.feedback_note_title))
            BasicTextField(
                draft,
                { draft = it },
                textStyle = Dsh.type.body.copy(color = c.ink),
                cursorBrush = SolidColor(c.accent),
                minLines = 2,
                maxLines = 5,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(DshSpace.inputRadius))
                    .background(c.low)
                    .border(1.dp, c.line, RoundedCornerShape(DshSpace.inputRadius))
                    .padding(12.dp)
                    .semantics { contentDescription = noteHint },
                decorationBox = { inner ->
                    if (draft.isEmpty()) Text(noteHint, style = Dsh.type.body, color = c.muted)
                    inner()
                },
            )
            Row(
                Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                SmallAction(stringResource(R.string.queue_cancel)) { noteOpen = false }
                SmallAction(stringResource(R.string.queue_save), accent = true) { noteOpen = false; onNote(draft.trim()) }
            }
        }
    }
}

/** Аргументы инструмента в листе деталей — с отступами; разбор с пределом глубины (`parseHostJson`). */
private val PrettyArgsJson = Json { prettyPrint = true }
