package com.dsh.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Элемент навигации 2.0 (нижняя панель `.nav` и боковая рейка `.rail`). */
@Immutable
data class DshNavItem(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val badgeCount: Int = 0,
)

/**
 * Нижняя 5-вкладочная панель `.nav` (`DSH2.html`):
 * высота `64dp` + системный отступ, верхняя `1dp line`, активная вкладка — `accent` (SemiBold),
 * неактивная — `muted` (Medium), Lucide `21dp`, подпись `11sp`, мин. касаемая зона `48dp`.
 */
@Composable
fun DshBottomNav(
    items: List<DshNavItem>,
    selectedId: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Dsh.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(c.bg)
            .navigationBarsPadding(),
    ) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            items.forEach { item ->
                val isSelected = item.id == selectedId
                val tint = if (isSelected) c.accent else c.muted
                val interaction = remember { MutableInteractionSource() }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .sizeIn(minWidth = DshSpace.touch, minHeight = DshSpace.touch)
                        .pressScale(interaction)
                        .clickable(
                            interactionSource = interaction,
                            indication = ripple(bounded = false, radius = 32.dp),
                            role = Role.Tab,
                            onClick = { onSelect(item.id) },
                        )
                        .semantics {
                            selected = isSelected
                            contentDescription = item.label
                        }
                        .padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                ) {
                    Box(contentAlignment = Alignment.TopEnd) {
                        Icon(
                            imageVector = item.icon,
                            contentDescription = null,
                            tint = tint,
                            modifier = Modifier.size(21.dp),
                        )
                        if (item.badgeCount > 0) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(c.accent),
                            )
                        }
                    }
                    Text(
                        text = item.label,
                        style = TextStyle(
                            fontFamily = DshFonts.body,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            fontSize = 11.sp,
                            lineHeight = 13.sp,
                        ),
                        color = tint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

/**
 * Боковая рейка `.rail` для экранов `≥ 600dp` (`DSH2.html`, `51-1..54-1`):
 * ширина `68dp`, фон `low`, правая `1dp line`, круглые `42dp` слоты (`blueSoft`/`accent` для активного),
 * внизу — 7-лепестковый знак DSH.
 */
@Composable
fun DshNavRail(
    items: List<DshNavItem>,
    selectedId: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    header: (@Composable () -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
) {
    val c = Dsh.colors
    Row(modifier = modifier.fillMaxHeight().width(DshSpace.railWidth).background(c.low)) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            header?.invoke()
            items.forEach { item ->
                val isSelected = item.id == selectedId
                val interaction = remember { MutableInteractionSource() }
                Box(
                    modifier = Modifier
                        .size(DshSpace.touch)
                        .pressScale(interaction)
                        .clickable(
                            interactionSource = interaction,
                            indication = ripple(bounded = false, radius = 24.dp),
                            role = Role.Tab,
                            onClick = { onSelect(item.id) },
                        )
                        .semantics {
                            selected = isSelected
                            contentDescription = item.label
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(if (isSelected) c.blueSoft else Color.Transparent),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = item.icon,
                            contentDescription = null,
                            tint = if (isSelected) c.accent else c.soft,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    if (item.badgeCount > 0) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 6.dp, end = 6.dp)
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(c.accent),
                        )
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            if (footer != null) {
                footer()
            } else {
                DshLogoMark(size = 26.dp, tint = c.accent)
            }
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(c.line))
    }
}

/**
 * Верхняя панель `.top` Дизайн-системы 2.0 (`height 57dp`, горизонтальные поля `14dp`):
 * 3 слота — левое действие/лого, центрированный заголовок (`16sp SemiBold`) + подпись (`13sp muted`),
 * правые действия (`48×48dp`).
 */
@Composable
fun DshTopBar2(
    title: String? = null,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    center: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    showBottomLine: Boolean = false,
) {
    val c = Dsh.colors
    Column(modifier = modifier.fillMaxWidth().background(c.bg).statusBarsPadding()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(57.dp)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (leading != null) {
                leading()
            } else {
                Spacer(Modifier.width(4.dp))
            }
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = if (leading != null) Alignment.Center else Alignment.CenterStart,
            ) {
                if (center != null) {
                    center()
                } else if (title != null) {
                    Column(
                        horizontalAlignment = if (leading != null) Alignment.CenterHorizontally else Alignment.Start,
                    ) {
                        Text(
                            text = title,
                            style = TextStyle(
                                fontFamily = DshFonts.display,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 16.sp,
                                lineHeight = 20.sp,
                            ),
                            color = c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.semantics { heading() },
                        )
                        if (!subtitle.isNullOrEmpty()) {
                            Text(
                                text = subtitle,
                                style = Dsh.type.footnote,
                                color = c.muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                content = actions,
            )
        }
        if (showBottomLine) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        }
    }
}
