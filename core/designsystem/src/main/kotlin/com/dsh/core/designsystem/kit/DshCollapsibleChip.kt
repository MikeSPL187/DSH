package com.dsh.core.designsystem.kit

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.R
import com.dsh.core.designsystem.pressScale

/**
 * Компактная пилюля статуса/этапа (например, этапов Deep Research или доменов источников).
 */
@Composable
fun DshStagePill(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    active: Boolean = false,
    tone: Tone = Tone.Plain,
) {
    val c = Dsh.colors
    val targetBg = when {
        active -> c.accentSoft
        tone == Tone.Ok -> c.okSoft
        tone == Tone.Warn -> c.warnSoft
        tone == Tone.Red -> c.dangerSoft
        else -> c.s2
    }
    val targetInk = when {
        active -> lerp(c.t1, c.accent, 0.82f)
        tone == Tone.Ok -> lerp(c.t1, c.ok, 0.85f)
        tone == Tone.Warn -> lerp(c.t1, c.warn, 0.85f)
        tone == Tone.Red -> lerp(c.t1, c.danger, 0.85f)
        else -> c.t2
    }
    val bg by animateColorAsState(targetBg, DshMotion.snappy(), label = "stageBg")
    val ink by animateColorAsState(targetInk, DshMotion.snappy(), label = "stageInk")
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .border(1.dp, if (active) c.accent.copy(alpha = 0.25f) else c.line, RoundedCornerShape(16.dp))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(13.dp))
        }
        Text(
            text = text,
            style = small(12.sp, 15.sp, FontWeight.Medium),
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Интерактивный чип фильтрации (папки чатов, режимы общения, опции).
 * Минимальная зона касания >= 40 dp по сетке DSH.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DshFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    count: Int? = null,
    onLongClick: (() -> Unit)? = null,
    horizontalPadding: androidx.compose.ui.unit.Dp = 12.dp,
) {
    val c = Dsh.colors
    val ia = remember { MutableInteractionSource() }
    val bg by animateColorAsState(if (selected) c.accentSoft else c.s2, DshMotion.snappy(), label = "filterBg")
    val ink = if (selected) lerp(c.t1, c.accent, 0.82f) else c.t2
    val border = if (selected) c.accent.copy(alpha = 0.35f) else Color.Transparent
    val shape = RoundedCornerShape(20.dp)
    val clickMod = if (onLongClick != null) {
        Modifier.combinedClickable(
            interactionSource = ia,
            indication = ripple(),
            role = Role.Button,
            onClick = onClick,
            onLongClick = onLongClick,
        )
    } else {
        Modifier.clickable(
            interactionSource = ia,
            indication = ripple(),
            role = Role.Button,
            onClick = onClick,
        )
    }
    Row(
        modifier = modifier
            .heightIn(min = 40.dp)
            .pressScale(ia, 0.96f)
            .clip(shape)
            .background(bg)
            .border(1.dp, border, shape)
            .then(clickMod)
            .semantics { this.selected = selected }
            .padding(horizontal = horizontalPadding, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(15.dp))
        }
        Text(
            text = label,
            style = small(13.sp, 16.sp, if (selected) FontWeight.SemiBold else FontWeight.Medium),
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (count != null && count > 0) {
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(if (selected) c.accent.copy(alpha = 0.18f) else c.s3)
                    .padding(horizontal = 6.dp, vertical = 1.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = count.toString(),
                    style = small(11.sp, 14.sp, FontWeight.SemiBold),
                    color = ink,
                )
            }
        }
    }
}

/**
 * Компактный бейдж сноски `[1]` в стиле `accentSoft`/`accent` с контрастным текстом.
 */
@Composable
fun DshCitationBadge(
    index: Int,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val c = Dsh.colors
    val ink = lerp(c.t1, c.accent, 0.82f)
    val badgeShape = RoundedCornerShape(8.dp)
    val badge: @Composable (Modifier) -> Unit = { badgeModifier ->
        Box(
            modifier = badgeModifier
                .clip(badgeShape)
                .background(c.accentSoft)
                .border(1.dp, c.accent.copy(alpha = 0.25f), badgeShape)
                .padding(horizontal = 6.dp, vertical = 2.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "[$index]",
                style = small(11.5.sp, 14.sp, FontWeight.SemiBold),
                color = ink,
                maxLines = 1,
            )
        }
    }
    if (onClick != null) {
        val label = stringResource(R.string.ds_citation, index)
        Box(
            modifier = modifier
                .sizeIn(minWidth = 40.dp, minHeight = 40.dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = ripple(),
                    role = Role.Button,
                    onClickLabel = label,
                    onClick = onClick,
                )
                .semantics(mergeDescendants = true) { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) {
            badge(Modifier)
        }
    } else {
        badge(modifier)
    }
}
