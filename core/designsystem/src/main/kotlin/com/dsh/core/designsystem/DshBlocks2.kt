package com.dsh.core.designsystem

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Заголовок экрана `.title` (`32sp h1` SemiBold + опциональная Mono-метка `.label` и пояснение `p`).
 */
@Composable
fun DshScreenTitle(
    title: String,
    modifier: Modifier = Modifier,
    label: String? = null,
    subtitle: String? = null,
) {
    val c = Dsh.colors
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!label.isNullOrBlank()) {
            Text(
                text = label.uppercase(),
                style = Dsh.type.sectionLabel,
                color = c.accent,
            )
        }
        Text(
            text = title,
            style = Dsh.type.largeTitle,
            color = c.ink,
            modifier = Modifier.semantics { heading() },
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                style = Dsh.type.body,
                color = c.soft,
            )
        }
    }
}

/** Сборщик плоских строк `.rows` с `1dp line` разделителями прямо на холсте `bg`. */
class DshFlatRowsScope {
    internal val items = mutableListOf<@Composable () -> Unit>()
    fun row(content: @Composable () -> Unit) { items += content }
}

/**
 * Плоский список `.rows` / `.rows.dense` прямо на фоне `bg` без карточной обёртки.
 */
@Composable
fun DshFlatRows(
    modifier: Modifier = Modifier,
    topRule: Boolean = false,
    bottomRule: Boolean = false,
    build: DshFlatRowsScope.() -> Unit,
) {
    val scope = DshFlatRowsScope().apply(build)
    val c = Dsh.colors
    Column(modifier = modifier.fillMaxWidth()) {
        if (topRule && scope.items.isNotEmpty()) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        }
        scope.items.forEachIndexed { index, item ->
            if (index > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
            item()
        }
        if (bottomRule && scope.items.isNotEmpty()) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        }
    }
}

/**
 * Плоская строка `.row` (`minHeight = 55dp`, плотная `.dense` = `48dp`):
 * монохромная контурная иконка Lucide `21dp` без цветной плитки, `15.5sp Medium` заголовок,
 * `13sp muted` подпись, `.trail` и опциональная стрелка. При [selected] подсвечивается в `accent`.
 */
@Composable
fun DshRow2(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    iconTint: Color? = null,
    leading: (@Composable () -> Unit)? = null,
    trailingText: String? = null,
    trailingColor: Color? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    chevron: Boolean = false,
    selected: Boolean = false,
    danger: Boolean = false,
    dense: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val c = Dsh.colors
    val titleInk = when {
        danger -> c.danger
        selected -> c.accent
        else -> c.ink
    }
    val resolvedIconTint = iconTint ?: when {
        danger -> c.danger
        selected -> c.accent
        else -> c.soft
    }
    val minH = if (dense) DshSpace.denseRowMin else DshSpace.rowMin
    val padV = if (dense) 9.dp else 12.dp
    val interaction = remember { MutableInteractionSource() }
    val clickMod = if (onClick != null) {
        Modifier
            .pressScale(interaction)
            .clickable(
                interactionSource = interaction,
                indication = ripple(color = c.ink),
                role = Role.Button,
                onClick = onClick,
            )
    } else {
        Modifier
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = minH)
            .then(clickMod)
            .padding(vertical = padV),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (leading != null) {
            leading()
        } else if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = resolvedIconTint,
                modifier = Modifier.size(21.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = Dsh.type.rowTitle,
                color = titleInk,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrEmpty()) {
                Text(
                    text = subtitle,
                    style = Dsh.type.footnote,
                    color = c.muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (trailingText != null || trailing != null || chevron) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (trailingText != null) {
                    Text(
                        text = trailingText,
                        style = Dsh.type.footnote,
                        color = trailingColor ?: if (selected) c.accent else c.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 156.dp),
                    )
                }
                trailing?.invoke(this)
                if (chevron) {
                    Icon(
                        imageVector = DshGlyphs.Right,
                        contentDescription = null,
                        tint = c.muted,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

enum class DshNoteKind { Info, Neutral, Warn, Danger, Success }

/**
 * Уведомление-баннер `.note` / `.note.w` / `.note.r` / `.note.g` (`14dp` радиус, `14dp` padding).
 */
@Composable
fun DshNote(
    text: String,
    modifier: Modifier = Modifier,
    kind: DshNoteKind = DshNoteKind.Info,
    icon: ImageVector? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = Dsh.colors
    val (bg, fg, defIcon) = when (kind) {
        DshNoteKind.Info -> Triple(c.blueSoft, c.accent, DshGlyphs.Info)
        DshNoteKind.Neutral -> Triple(c.low, c.soft, DshGlyphs.Info)
        DshNoteKind.Warn -> Triple(c.amberSoft, c.warn, DshGlyphs.Alert)
        DshNoteKind.Danger -> Triple(c.redSoft, c.danger, DshGlyphs.Alert)
        DshNoteKind.Success -> Triple(c.greenSoft, c.ok, DshGlyphs.CircleCheck)
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(DshSpace.noteRadius))
            .background(bg)
            .padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = icon ?: defIcon,
            contentDescription = null,
            tint = fg,
            modifier = Modifier.padding(top = 1.dp).size(18.dp),
        )
        Text(
            text = text,
            style = Dsh.type.callout.copy(lineHeight = 20.sp),
            color = fg,
            modifier = Modifier.weight(1f),
        )
        trailing?.invoke()
    }
}

/**
 * Мягкий контейнер `.box` (`low`, радиус `19dp`, отступы `17dp`).
 */
@Composable
fun DshBox(
    modifier: Modifier = Modifier,
    padding: Dp = 17.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(DshSpace.boxRadius))
            .background(Dsh.colors.low)
            .padding(padding),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

/**
 * Фиксированно-тёмный блок кода `.code` (`#161925`, радиус `15dp`, `#E3E7F2` текст) с шапкой и копированием.
 */
@Composable
fun DshCodeBlock(
    code: String,
    modifier: Modifier = Modifier,
    title: String? = null,
    language: String = "",
    onCopy: (() -> Unit)? = null,
) {
    val c = Dsh.colors
    val codeSize = LocalCodeFontSize.current
    val clipboard = LocalClipboardManager.current
    val highlighted = remember(code, language) {
        val ext = codeLangExt(language)
        if (ext.isEmpty()) AnnotatedString(code) else highlightCodeDark(code.lines(), ext, c)
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(DshSpace.buttonRadius))
            .background(c.codeBlockBg)
            .padding(15.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (!title.isNullOrBlank() || onCopy != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = title.orEmpty(),
                    style = Dsh.type.sectionLabel,
                    color = c.codeMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .sizeIn(minWidth = DshSpace.touch, minHeight = DshSpace.touch)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button) {
                            clipboard.setText(AnnotatedString(code))
                            onCopy?.invoke()
                        }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(DshGlyphs.Copy, contentDescription = stringResource(R.string.ds_copy), tint = c.codeMuted, modifier = Modifier.size(15.dp))
                        Text(stringResource(R.string.ds_copy), style = Dsh.type.caption, color = c.codeMuted)
                    }
                }
            }
        }
        Text(
            text = highlighted,
            style = Dsh.type.code.copy(fontSize = codeSize.sp, lineHeight = (codeSize * 1.6f).sp),
            color = c.codeInk,
        )
    }
}

/**
 * Плоские вкладки `.tab` с нижней `1dp line` и `2dp` кобальтовым подчёркиванием активной вкладки.
 */
@Composable
fun DshTabs(
    tabs: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    scrollable: Boolean = true,
) {
    val c = Dsh.colors
    val rowMod = if (scrollable) Modifier.horizontalScroll(rememberScrollState()) else Modifier
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().then(rowMod),
            horizontalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            tabs.forEachIndexed { idx, label ->
                val isSelected = idx == selectedIndex
                val interaction = remember { MutableInteractionSource() }
                Column(
                    modifier = Modifier
                        .width(IntrinsicSize.Max)
                        .heightIn(min = DshSpace.denseRowMin)
                        .clickable(
                            interactionSource = interaction,
                            indication = null,
                            role = Role.Tab,
                            onClick = { onSelect(idx) },
                        )
                        .semantics { selected = isSelected },
                    verticalArrangement = Arrangement.SpaceBetween,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = label,
                        style = TextStyle(
                            fontFamily = DshFonts.body,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                        ),
                        color = if (isSelected) c.ink else c.muted,
                        maxLines = 1,
                        modifier = Modifier.padding(top = 10.dp, bottom = 10.dp),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp)
                            .background(if (isSelected) c.accent else Color.Transparent),
                    )
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
    }
}

/** Тег `.tag` / чип-метка (`blueSoft` фон, `accent` текст, радиус `10dp`). */
@Composable
fun DshTag(
    text: String,
    modifier: Modifier = Modifier,
    bg: Color = Dsh.colors.blueSoft,
    ink: Color = Dsh.colors.accent,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(DshSpace.chipRadius))
            .background(bg)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = Dsh.type.footnote.copy(fontWeight = FontWeight.Medium),
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Круглый значок `.circ` (`27/34/36/42dp`). */
@Composable
fun DshCircleBadge(
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    bg: Color = Dsh.colors.blueSoft,
    ink: Color = Dsh.colors.accent,
    border: Color? = null,
    content: @Composable () -> Unit,
) {
    val borderMod = if (border != null) Modifier.border(1.dp, border, CircleShape) else Modifier
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(bg)
            .then(borderMod),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides ink, content = content)
    }
}

/** Полоса прогресса `.bar` (`6dp` трек `line`, заполнение `accent`). */
@Composable
fun DshProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
    height: Dp = 6.dp,
    color: Color = Dsh.colors.accent,
    trackColor: Color = Dsh.colors.line,
) {
    val reduced = rememberAnimationsReduced()
    val animated by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = DshMotion.swapSpec(reduced),
        label = "dsh-progress",
    )
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(CircleShape)
            .background(trackColor),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(animated)
                .height(height)
                .clip(CircleShape)
                .background(color),
        )
    }
}
