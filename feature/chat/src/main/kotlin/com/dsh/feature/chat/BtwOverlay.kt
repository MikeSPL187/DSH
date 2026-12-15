package com.dsh.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSpinner

/** Разобрать эфемерную команду `/btw <вопрос>`; null — обычное сообщение. */
fun parseBtwCommand(input: String): String? {
    val trimmed = input.trim()
    if (!trimmed.startsWith("/btw", ignoreCase = true)) return null
    if (trimmed.length == 4) return null
    val sep = trimmed[4]
    if (!sep.isWhitespace()) return null
    return trimmed.substring(5).trim().takeIf { it.isNotEmpty() }
}

/** Состояние эфемерного `/btw` оверлея (0 записей в Session). */
@Immutable
data class BtwState(
    val prompt: String = "",
    val answer: String = "",
    val streaming: Boolean = false,
    val error: String? = null,
    val source: String = "",
)

/**
 * Эфемерный `/btw` оверлей поверх чата: быстрый боковой вопрос с сохранением кэша сессии
 * (`session/btw` RPC + `QuickLlm` fallback), не попадает в историю сессии и Room.
 */
@Composable
fun BtwOverlayCard(
    state: BtwState,
    onCopy: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Dsh.colors
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.bg)
            .border(1.dp, c.accent.copy(alpha = 0.35f), shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(c.accentSoft)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                Text("/btw", style = ckMono(12.sp, 15.sp), color = c.accent)
            }
            Text(
                text = stringResource(R.string.btw_ephemeral_note),
                style = ckBody(12.sp, 15.sp),
                color = c.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (state.streaming) {
                DshSpinner(size = 16.dp, color = c.accent)
            }
            if (state.answer.isNotBlank()) {
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(role = Role.Button, onClick = onCopy),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(DshGlyphs.Copy, stringResource(R.string.ck_copy), tint = c.soft, modifier = Modifier.size(18.dp))
                }
            }
            Box(
                Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(role = Role.Button, onClick = onDismiss),
                contentAlignment = Alignment.Center,
            ) {
                Icon(DshGlyphs.X, stringResource(R.string.btw_close), tint = c.soft, modifier = Modifier.size(18.dp))
            }
        }
        if (state.prompt.isNotBlank()) {
            Text(
                text = state.prompt,
                style = ckBody(13.5.sp, 18.sp, FontWeight.Medium),
                color = c.soft,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 220.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            when {
                state.error != null && state.answer.isBlank() -> Text(
                    text = state.error,
                    style = ckBody(13.5.sp, 19.sp),
                    color = c.danger,
                )
                state.answer.isBlank() && state.streaming -> Text(
                    text = stringResource(R.string.btw_thinking),
                    style = ckBody(14.sp, 20.sp),
                    color = c.muted,
                )
                else -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    MarkdownMessageText(state.answer, color = c.ink, isStreaming = state.streaming)
                    if (!state.error.isNullOrBlank()) {
                        Text(
                            text = state.error,
                            style = ckBody(13.sp, 18.sp),
                            color = c.danger,
                        )
                    }
                }
            }
        }
    }
}
