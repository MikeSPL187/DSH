package com.dsh.core.designsystem.kit

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.R
import com.dsh.core.designsystem.pressScale
import com.dsh.core.designsystem.rememberAnimationsReduced

/**
 * Компактная метка-чип статуса 2.0 (`.chip` радиус `10dp`, тонированный фон).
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
    val reduced = rememberAnimationsReduced()
    val targetBg = when {
        active -> c.blueSoft
        tone == Tone.Ok -> c.greenSoft
        tone == Tone.Warn -> c.amberSoft
        tone == Tone.Red -> c.redSoft
        else -> c.low
    }
    val targetInk = when {
        active -> c.accent
        tone == Tone.Ok -> c.ok
        tone == Tone.Warn -> c.warn
        tone == Tone.Red -> c.danger
        else -> c.soft
    }
    val bg by animateColorAsState(targetBg, DshMotion.swapSpec(reduced), label = "stageBg")
    val ink by animateColorAsState(targetInk, DshMotion.swapSpec(reduced), label = "stageInk")
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(DshSpace.chipRadius))
            .background(bg)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(14.dp))
        }
        Text(
            text = text,
            style = small(12.5.sp, 16.sp, FontWeight.Medium),
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Интерактивный чип `.chip` / `.chip.active` Дизайн-системы 2.0:
 * радиус `10dp`, фон `low` (активный `blueSoft` / `accent`), касаемая зона `48dp`.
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
    horizontalPadding: Dp = 12.dp,
) {
    val c = Dsh.colors
    val reduced = rememberAnimationsReduced()
    val ia = remember { MutableInteractionSource() }
    val bg by animateColorAsState(if (selected) c.blueSoft else c.low, DshMotion.swapSpec(reduced), label = "filterBg")
    val ink = if (selected) c.accent else c.soft
    val shape = RoundedCornerShape(DshSpace.chipRadius)
    val clickMod = if (onLongClick != null) {
        Modifier.combinedClickable(
            interactionSource = ia,
            indication = ripple(bounded = false),
            role = Role.Button,
            onClick = onClick,
            onLongClick = onLongClick,
        )
    } else {
        Modifier.clickable(
            interactionSource = ia,
            indication = ripple(bounded = false),
            role = Role.Button,
            onClick = onClick,
        )
    }
    Box(
        modifier = modifier
            .heightIn(min = DshSpace.touch)
            .pressScale(ia)
            .then(clickMod)
            .semantics { this.selected = selected },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 36.dp)
                .clip(shape)
                .background(bg)
                .padding(horizontal = horizontalPadding, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(16.dp))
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
                        .background(if (selected) c.accent.copy(alpha = 0.16f) else c.line)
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
}

/**
 * Компактный бейдж сноски `[1]` в стиле `blueSoft`/`accent`, касаемая зона `48dp` при нажатии.
 */
@Composable
fun DshCitationBadge(
    index: Int,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val c = Dsh.colors
    val badgeShape = RoundedCornerShape(DshSpace.chipRadius)
    val badge: @Composable (Modifier) -> Unit = { badgeModifier ->
        Box(
            modifier = badgeModifier
                .clip(badgeShape)
                .background(c.blueSoft)
                .padding(horizontal = 7.dp, vertical = 2.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "[$index]",
                style = small(12.sp, 15.sp, FontWeight.SemiBold),
                color = c.accent,
                maxLines = 1,
            )
        }
    }
    if (onClick != null) {
        val label = stringResource(R.string.ds_citation, index)
        Box(
            modifier = modifier
                .sizeIn(minWidth = DshSpace.touch, minHeight = DshSpace.touch)
                .clip(badgeShape)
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
