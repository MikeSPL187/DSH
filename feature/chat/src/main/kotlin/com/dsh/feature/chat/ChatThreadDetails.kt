package com.dsh.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.model.MessageFeedbackInfo
import com.dsh.core.protocol.parseHostJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** Лист деталей шага: что за инструмент, его аргументы и полный вывод. */
@Composable
internal fun ColumnScope.ToolDetailBody(detail: ToolDetailData) {
    val c = Dsh.colors
    Row(
        Modifier.padding(start = 4.dp, end = 4.dp, top = 2.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(c.s2), contentAlignment = Alignment.Center) {
            Icon(toolGlyph(detail.name), null, tint = c.t2, modifier = Modifier.size(18.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(ckToolTitle(detail.name), style = ckDisplay(19.sp, 24.sp), color = c.t1)
            Text(
                stringResource(
                    when (detail.status) {
                        "running" -> R.string.tool_detail_running
                        "error" -> R.string.tool_detail_error
                        else -> R.string.tool_detail_done
                    },
                ),
                style = ckBody(12.5.sp, 16.sp),
                color = if (detail.status == "error") c.danger else c.t3,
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
    Text(
        label.uppercase(),
        style = ckBody(12.sp, 15.sp).copy(letterSpacing = TextUnit(0.06f, TextUnitType.Em)),
        color = c.t3,
        modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 6.dp),
    )
    SelectionContainer {
        Text(
            text,
            style = ckMono(12.sp, 18.sp),
            color = c.t2,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(c.codeBg)
                .border(1.dp, c.line, RoundedCornerShape(14.dp))
                .padding(12.dp),
        )
    }
    if (totalChars != null) {
        Text(
            stringResource(R.string.tool_detail_truncated, MAX_DETAIL_CHARS / 1024, (totalChars + 1023) / 1024),
            style = ckBody(12.sp, 16.sp),
            color = c.t3,
            modifier = Modifier.padding(start = 4.dp, top = 6.dp),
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
    ChatIconBtn(DshGlyphs.Check, stringResource(R.string.feedback_helpful), tint = if (current?.rating == "positive") c.accent else c.t3, iconSize = 18.dp) {
        onRating("positive")
    }
    ChatIconBtn(DshGlyphs.X, stringResource(R.string.feedback_not_helpful), tint = if (current?.rating == "negative") c.danger else c.t3, iconSize = 18.dp) {
        onRating("negative")
    }
    if (current != null) {
        ChatIconBtn(
            DshGlyphs.Pencil,
            stringResource(if (current.note.isNullOrBlank()) R.string.feedback_add_note else R.string.feedback_edit_note),
            tint = c.t3,
            iconSize = 18.dp,
        ) { noteOpen = !noteOpen }
    }
    if (noteOpen) {
        var draft by remember(current?.note) { mutableStateOf(current?.note.orEmpty()) }
        Popup(onDismissRequest = { noteOpen = false }, properties = PopupProperties(focusable = true)) {
            Column(
                Modifier
                    .widthIn(max = 320.dp)
                    .floatShadow(RoundedCornerShape(18.dp), c.isDark)
                    .clip(RoundedCornerShape(18.dp))
                    .background(c.s1)
                    .border(1.dp, c.line, RoundedCornerShape(18.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    stringResource(R.string.feedback_note_title),
                    style = ckBody(14.5.sp, 18.sp, androidx.compose.ui.text.font.FontWeight.Medium),
                    color = c.t1,
                )
                BasicTextField(
                    draft,
                    { draft = it },
                    textStyle = ckBody(15.sp, 20.sp).copy(color = c.t1),
                    cursorBrush = SolidColor(c.accent),
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.s2).padding(10.dp),
                    decorationBox = { inner ->
                        if (draft.isEmpty()) Text(stringResource(R.string.feedback_note_hint), style = ckBody(15.sp, 20.sp), color = c.t3)
                        inner()
                    },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallAction(stringResource(R.string.queue_cancel)) { noteOpen = false }
                    SmallAction(stringResource(R.string.queue_save), accent = true) { noteOpen = false; onNote(draft.trim()) }
                }
            }
        }
    }
}

/** Аргументы инструмента в листе деталей — с отступами; разбор с пределом глубины (`parseHostJson`). */
private val PrettyArgsJson = Json { prettyPrint = true }
