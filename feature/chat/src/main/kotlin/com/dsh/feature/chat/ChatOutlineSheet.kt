package com.dsh.feature.chat

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSheetItem
import com.dsh.core.designsystem.DshSheetList
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.MessageRole
import com.dsh.core.model.visibleText

/** Пункт оглавления: вопрос пользователя в активной ветке диалога. */
data class ChatOutlineItem(
    val messageId: String,
    val number: Int,
    val preview: String,
    val createdAt: Long,
)

/** Извлекает нумерованный список вопросов пользователя для листа оглавления. */
internal fun extractChatOutlineItems(messages: List<ChatMessage>): List<ChatOutlineItem> =
    messages.asSequence()
        .filter { it.role == MessageRole.USER }
        .mapNotNull { m ->
            val raw = m.visibleText().ifBlank { m.content }.replace('\n', ' ').trim()
            if (raw.isEmpty()) null else m to raw
        }
        .mapIndexed { idx, (m, text) ->
            ChatOutlineItem(
                messageId = m.messageId,
                number = idx + 1,
                preview = text.take(140),
                createdAt = m.createdAt,
            )
        }
        .toList()

/**
 * Лист оглавления вопросов пользователя в текущем чате: нажатие перематывает ленту к вопросу.
 */
@Composable
fun ColumnScope.ChatOutlineSheetBody(
    items: List<ChatOutlineItem>,
    onSelect: (ChatOutlineItem) -> Unit,
) {
    DshSheetTitle(stringResource(R.string.w6_outline_title))
    if (items.isEmpty()) {
        Text(
            text = stringResource(R.string.w6_outline_empty),
            style = ckBody(14.sp, 20.sp),
            color = Dsh.colors.muted,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 20.dp),
        )
        return
    }
    DshSheetList {
        items.forEachIndexed { idx, item ->
            DshSheetItem(
                icon = DshGlyphs.Msg,
                text = "${item.number}. ${item.preview}",
                onClick = { onSelect(item) },
                first = idx == 0,
            )
        }
    }
}
