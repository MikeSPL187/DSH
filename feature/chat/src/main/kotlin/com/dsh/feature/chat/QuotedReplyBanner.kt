package com.dsh.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.model.QuotedReply

/**
 * Полоса активного цитируемого фрагмента над строкой ввода в композере («Уточнить это»).
 */
@Composable
fun QuotedReplyBanner(
    quote: QuotedReply,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Dsh.colors
    val shape = RoundedCornerShape(16.dp)
    val accentInk = lerp(c.ink, c.accent, 0.82f)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 6.dp)
            .height(IntrinsicSize.Min)
            .clip(shape)
            .background(c.low)
            .border(1.dp, c.line, shape)
            .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier
                .width(3.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(2.dp))
                .background(c.accent),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = stringResource(R.string.w6_quote_reply_to, quote.authorLabel),
                style = ckBody(12.sp, 15.sp, FontWeight.SemiBold),
                color = accentInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = quote.excerpt,
                style = ckBody(13.sp, 17.sp),
                color = c.soft,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        ChatIconBtn(
            icon = DshGlyphs.X,
            description = stringResource(R.string.w6_quote_clear),
            tint = c.soft,
            iconSize = 18.dp,
            onClick = onClear,
        )
    }
}

/**
 * Компактная плашка цитаты внутри или над пузырём сообщения в ленте.
 */
@Composable
fun QuotedBubbleBlock(
    quote: QuotedReply,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val c = Dsh.colors
    val shape = RoundedCornerShape(12.dp)
    val accentInk = lerp(c.ink, c.accent, 0.82f)
    val base = modifier
        .height(IntrinsicSize.Min)
        .clip(shape)
        .background(c.bg)
        .border(1.dp, c.line, shape)
        .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
        .padding(horizontal = 10.dp, vertical = 7.dp)
    Row(
        modifier = base,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(2.5.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(2.dp))
                .background(c.accent),
        )
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            if (quote.authorLabel.isNotBlank()) {
                Text(
                    text = quote.authorLabel,
                    style = ckBody(11.5.sp, 14.sp, FontWeight.SemiBold),
                    color = accentInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = quote.excerpt,
                style = ckBody(12.5.sp, 16.sp),
                color = c.soft,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
