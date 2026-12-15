package com.dsh.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.visibleText

/**
 * Возвращает ID сообщений активной ветки, содержащих подстроку [query] (без учёта регистра).
 */
internal fun findChatSearchMatchMessageIds(
    messages: List<ChatMessage>,
    query: String,
): List<String> {
    val needle = query.trim()
    if (needle.isEmpty()) return emptyList()
    return messages.filter { msg ->
        msg.visibleText().contains(needle, ignoreCase = true) ||
            msg.content.contains(needle, ignoreCase = true)
    }.map { it.messageId }
}

/**
 * Плавающая полоса поиска внутри открытого чата: строка запроса, счётчик `idx / total`,
 * стрелки вверх/вниз и кнопка закрытия (>= 40 dp).
 */
@Composable
fun ChatSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    matchIndex: Int,
    totalMatches: Int,
    onPrevMatch: () -> Unit,
    onNextMatch: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Dsh.colors
    val shape = RoundedCornerShape(20.dp)
    val placeholder = stringResource(R.string.w6_search_placeholder)
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .floatShadow(shape, c.isDark)
            .clip(shape)
            .background(c.glass.compositeOn(c.bg))
            .border(1.dp, c.glassLine, shape)
            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(DshGlyphs.Search, contentDescription = null, tint = c.muted, modifier = Modifier.size(18.dp))
        Box(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 40.dp)
                .padding(horizontal = 4.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (query.isEmpty()) {
                Text(placeholder, style = ckBody(14.5.sp, 19.sp), color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = ckBody(14.5.sp, 19.sp).copy(color = c.ink),
                cursorBrush = SolidColor(c.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { if (totalMatches > 0) onNextMatch() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
                    .semantics { contentDescription = placeholder },
            )
        }
        if (query.isNotEmpty()) {
            val counter = if (totalMatches == 0) "0 / 0" else "${(matchIndex.coerceIn(0, totalMatches - 1)) + 1} / $totalMatches"
            Text(
                text = counter,
                style = ckBody(12.sp, 16.sp, FontWeight.Medium),
                color = c.muted,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        val canStep = totalMatches > 0
        SearchNavBtn(DshGlyphs.Up, stringResource(R.string.w6_search_prev), enabled = canStep, onClick = onPrevMatch)
        SearchNavBtn(DshGlyphs.Down, stringResource(R.string.w6_search_next), enabled = canStep, onClick = onNextMatch)
        SearchNavBtn(DshGlyphs.X, stringResource(R.string.w6_search_close), enabled = true, onClick = onClose)
    }
}

@Composable
private fun SearchNavBtn(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val c = Dsh.colors
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .graphicsLayer { alpha = if (enabled) 1f else 0.35f }
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = c.ink, modifier = Modifier.size(18.dp))
    }
}
