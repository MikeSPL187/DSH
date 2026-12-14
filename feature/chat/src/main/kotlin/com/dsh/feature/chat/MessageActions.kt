package com.dsh.feature.chat

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSheetItem
import com.dsh.core.designsystem.DshSheetList
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.MessageRole
import com.dsh.core.model.QuotedReply
import com.dsh.core.model.visibleText


/**
 * Лист действий с сообщением (`#sheet-msg`, долгое нажатие): копировать текст, уточнить цитатой,
 * добавить в избранное, начать новую сессию, у своего сообщения — «Вернуться сюда» ([onRewind]).
 */
@Composable
fun androidx.compose.foundation.layout.ColumnScope.MessageActionsBody(
    message: ChatMessage,
    onCopy: (String) -> Unit,
    onFork: ((Int) -> Unit)? = null,
    onDismiss: () -> Unit,
    onRewind: (() -> Unit)? = null,
    onUndo: (() -> Unit)? = null,
    /** Своё сообщение: новая ветка до него, текст — в поле ввода. */
    onEdit: (() -> Unit)? = null,
    onSelect: (() -> Unit)? = null,
    /** Ответ агента: прочитать вслух или остановить ([speaking]). */
    onSpeak: (() -> Unit)? = null,
    speaking: Boolean = false,
    /** «Запомнить»: лист факта памяти с текстом сообщения; null — память выключена. */
    onRemember: (() -> Unit)? = null,
    /** «Уточнить это»: перенести фрагмент сообщения в полосу цитаты композера. */
    onQuote: ((QuotedReply) -> Unit)? = null,
    /** Закладка в «Избранное». */
    isBookmarked: Boolean = false,
    onToggleBookmark: (() -> Unit)? = null,
) {
    val visible = message.visibleText()
    val authorLabel = stringResource(
        if (message.role == MessageRole.USER) R.string.w6_author_you else R.string.w6_author_assistant,
    )
    DshSheetTitle(stringResource(R.string.message_actions_title))
    DshSheetList {
        DshSheetItem(DshGlyphs.Copy, stringResource(R.string.message_action_copy), { onCopy(visible); onDismiss() }, first = true)
        if (onQuote != null && visible.isNotBlank()) {
            DshSheetItem(
                DshGlyphs.Msg,
                stringResource(R.string.w6_quote_action),
                {
                    onQuote(QuotedReply(sourceMessageId = message.messageId, authorLabel = authorLabel, excerpt = visible.trim().take(280)))
                    onDismiss()
                },
                sub = stringResource(R.string.w6_quote_sub),
            )
        }
        if (onToggleBookmark != null && visible.isNotBlank()) {
            DshSheetItem(
                DshGlyphs.Pin,
                stringResource(if (isBookmarked) R.string.w6_bookmark_remove else R.string.w6_bookmark_add),
                { onToggleBookmark(); onDismiss() },
            )
        }
        if (onEdit != null && message.role == MessageRole.USER) {
            DshSheetItem(DshGlyphs.Pencil, stringResource(R.string.message_action_edit), onEdit, sub = stringResource(R.string.message_action_edit_sub))
        }
        if (onSelect != null) DshSheetItem(DshGlyphs.Text, stringResource(R.string.message_action_select), onSelect)
        if (onSpeak != null && message.role == MessageRole.ASSISTANT) {
            DshSheetItem(
                if (speaking) DshGlyphs.Stop else DshGlyphs.Speaker,
                stringResource(if (speaking) R.string.tts_stop else R.string.message_action_speak), onSpeak,
            )
        }
        if (onFork != null && message.seq > 0L && (message.role == MessageRole.USER || message.role == MessageRole.ASSISTANT)) {
            DshSheetItem(
                DshGlyphs.Flow, stringResource(R.string.message_action_fork), { onFork(message.seq.toInt()); onDismiss() },
                sub = stringResource(R.string.message_action_fork_sub),
            )
        }
        if (onRemember != null && visible.isNotBlank()) {
            DshSheetItem(
                DshGlyphs.Mem, stringResource(R.string.message_action_remember), onRemember,
                sub = stringResource(R.string.message_action_remember_sub),
            )
        }
        if (onRewind != null && message.role == MessageRole.USER) {
            DshSheetItem(DshGlyphs.Undo, stringResource(R.string.rw_here), onRewind, sub = stringResource(R.string.rw_here_sub))
        }
        if (onUndo != null) {
            DshSheetItem(DshGlyphs.Redo, stringResource(R.string.rw_undo), onUndo, sub = stringResource(R.string.rw_undo_sub))
        }
    }
}
