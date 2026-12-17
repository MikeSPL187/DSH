package com.dsh.core.designsystem

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Отклик нажатия Дизайн-системы 2.0 (`motionMs.press = 90ms`, opacity `0.75`, `0ms` при reduced motion).
 */
@Composable
fun Modifier.pressScale(interaction: MutableInteractionSource, pressed: Float = 0.75f): Modifier {
    val isPressed by interaction.collectIsPressedAsState()
    val reduced = rememberAnimationsReduced()
    val targetAlpha = if (isPressed) pressed.coerceIn(0.62f, 0.85f) else 1f
    val alpha by animateFloatAsState(
        targetValue = targetAlpha,
        animationSpec = DshMotion.pressSpec(reduced),
        label = "press-alpha",
    )
    return this.graphicsLayer { this.alpha = alpha }
}

/**
 * Шапка вложенного экрана (обёртывает `SBar`).
 */
@Composable
fun DshTopBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    backDescription: String = stringResource(R.string.ds_back),
    actions: @Composable RowScope.() -> Unit = {},
) = com.dsh.core.designsystem.kit.SBar(title, subtitle, onBack, modifier, backDescription, actions = actions)

/** Круглая кнопка-иконка 48×48 dp (мин. касаемая зона 2.0) с иконкой Lucide 21 dp. */
@Composable
fun DshIconButton(
    icon: ImageVector,
    contentDescription: String,
    modifier: Modifier = Modifier,
    tint: Color = Dsh.colors.ink,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val focusRing = if (focused) Modifier.border(3.dp, Dsh.colors.accent, CircleShape) else Modifier
    Box(
        modifier = modifier
            .size(DshSpace.touch)
            .pressScale(interaction)
            .then(focusRing)
            .clip(CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = androidx.compose.material3.ripple(bounded = true),
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (enabled) tint else tint.copy(alpha = 0.4f),
            modifier = Modifier.size(21.dp),
        )
    }
}

/** Подпись раздела `.label`: `11sp` Mono uppercase `+1sp` tracking. */
@Composable
fun DshSectionLabel(text: String, modifier: Modifier = Modifier, trailing: String? = null) {
    Row(
        modifier = modifier.fillMaxWidth().padding(top = 18.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text.uppercase(),
            style = Dsh.type.sectionLabel,
            color = Dsh.colors.muted,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        if (trailing != null) Text(trailing, style = Dsh.type.footnote, color = Dsh.colors.muted)
    }
}

/** Тонкий `1dp line` разделитель между строками. */
@Composable
fun DshDivider(inset: Dp = 0.dp) {
    Box(Modifier.fillMaxWidth().padding(start = inset).height(1.dp).background(Dsh.colors.line))
}

/**
 * Плоская строка 2.0 (`.row`, мин. высота 55 dp, Lucide-иконка, стрелка `DshGlyphs.Right`).
 */
@Composable
fun DshRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    value: String? = null,
    valueColor: Color = Dsh.colors.muted,
    titleColor: Color = Dsh.colors.ink,
    subtitleColor: Color = Dsh.colors.muted,
    chevron: Boolean = false,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val base = modifier.fillMaxWidth().heightIn(min = DshSpace.rowMin)
    val clickableModifier = if (onClick != null) {
        base.pressScale(interaction).clickable(
            interactionSource = interaction,
            indication = androidx.compose.material3.ripple(color = Dsh.colors.ink),
            role = Role.Button,
            onClick = onClick,
        )
    } else {
        base
    }
    Row(
        modifier = clickableModifier.padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        leading?.invoke()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = Dsh.type.rowTitle, color = titleColor)
            if (!subtitle.isNullOrEmpty()) Text(subtitle, style = Dsh.type.footnote, color = subtitleColor)
        }
        if (value != null) {
            Text(
                text = value,
                style = Dsh.type.footnote,
                color = valueColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 180.dp),
            )
        }
        trailing?.invoke()
        if (chevron) {
            Icon(DshGlyphs.Right, contentDescription = null, tint = Dsh.colors.muted, modifier = Modifier.size(18.dp))
        }
    }
}

/**
 * Переключатель `.switch` Дизайн-системы 2.0: дорожка `42×25dp` (`#1D4BFA` при вкл., `line` при выкл.)
 * внутри касаемой зоны `48×48dp`.
 */
@Composable
fun DshSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentDescription: String? = null,
) {
    val haptics = LocalHapticFeedback.current
    val reduced = rememberAnimationsReduced()
    val c = Dsh.colors
    val track by animateColorAsState(
        targetValue = if (checked) c.primaryBtn else c.line,
        animationSpec = DshMotion.swapSpec(reduced),
        label = "track",
    )
    val offset by animateDpAsState(
        targetValue = if (checked) 17.dp else 0.dp,
        animationSpec = DshMotion.swapSpec(reduced),
        label = "thumb",
    )
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val focusRing = if (focused) Modifier.border(3.dp, c.accent, CircleShape) else Modifier
    Box(
        modifier = modifier
            .size(DshSpace.touch)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                interactionSource = interaction,
                indication = null,
            ) {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange(it)
            }
            .then(if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .then(focusRing)
                .size(width = 42.dp, height = 25.dp)
                .graphicsLayer { alpha = if (enabled) 1f else 0.48f }
                .clip(CircleShape)
                .background(track)
                .padding(3.dp),
        ) {
            Box(
                Modifier
                    .offset(x = offset)
                    .size(19.dp)
                    .shadow(1.dp, CircleShape)
                    .clip(CircleShape)
                    .background(Color.White),
            )
        }
    }
}

/**
 * Сегменты Дизайн-системы 2.0 (`low` контейнер `13dp`, активная пилюля `bg` с `1dp line` обводкой).
 */
@Composable
fun DshSegmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    if (options.isEmpty()) return
    val count = options.size.coerceAtLeast(1)
    val clampedSelected = selected.coerceIn(0, count - 1)
    val reduced = rememberAnimationsReduced()
    val c = Dsh.colors
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(DshSpace.inputRadius))
            .background(c.low)
            .padding(3.dp),
    ) {
        val w = maxWidth / count
        val x by animateDpAsState(w * clampedSelected, DshMotion.swapSpec(reduced), label = "segment")
        var rowHeightPx by remember { mutableIntStateOf(0) }
        val indicatorHeight = if (rowHeightPx > 0) with(LocalDensity.current) { rowHeightPx.toDp() } else 42.dp
        Box(
            Modifier
                .offset(x = x)
                .width(w)
                .height(indicatorHeight)
                .clip(RoundedCornerShape(DshSpace.chipRadius))
                .background(c.bg)
                .border(1.dp, c.line, RoundedCornerShape(DshSpace.chipRadius)),
        )
        Row(Modifier.fillMaxWidth().selectableGroup().onSizeChanged { rowHeightPx = it.height }) {
            options.forEachIndexed { i, label ->
                val on = i == clampedSelected
                Box(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 42.dp)
                        .clip(RoundedCornerShape(DshSpace.chipRadius))
                        .selectable(selected = on, role = Role.RadioButton, onClick = { onSelect(i) })
                        .padding(horizontal = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        style = if (on) Dsh.type.callout.copy(fontWeight = FontWeight.SemiBold) else Dsh.type.callout.copy(fontWeight = FontWeight.Medium),
                        color = if (on) c.ink else c.soft,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

enum class DshButtonKind { Primary, Ghost, Danger, Ink, Text }

/**
 * Кнопка `.btn` Дизайн-системы 2.0 (`DSH2-Tokens.json`):
 * - высота `52dp` (для `Text`/Link — `44dp`), радиус `15dp`;
 * - `Primary` — `#1D4BFA` + белый текст (в обеих темах!);
 * - `Danger` — `#C33230` + белый текст;
 * - `Ghost` — `low` + `ink`;
 * - `Ink` — `ink` + `bg`;
 * - `Text` — прозрачный + `accent`;
 * - нажатие `90ms` opacity `0.75`, фокус-контур `3dp`, стабильная ширина при `busy`.
 */
@Composable
fun DshButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: DshButtonKind = DshButtonKind.Primary,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp),
    @Suppress("UNUSED_PARAMETER") big: Boolean = true,
    busy: Boolean = false,
) {
    val c = Dsh.colors
    val (fill, ink) = when {
        !enabled -> c.line to c.muted
        kind == DshButtonKind.Primary -> c.primaryBtn to Color.White
        kind == DshButtonKind.Danger -> c.dangerBtn to Color.White
        kind == DshButtonKind.Ghost -> c.low to c.ink
        kind == DshButtonKind.Ink -> c.ink to c.bg
        else -> Color.Transparent to c.accent
    }
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(DshSpace.buttonRadius)
    val minH = if (kind == DshButtonKind.Text) DshSpace.touch else DshSpace.buttonHeight
    val focusColor = if (fill == c.accent) c.ink else c.accent
    val focusRing = if (focused) Modifier.border(3.dp, focusColor, shape) else Modifier
    Box(
        modifier = modifier
            .heightIn(min = minH)
            .pressScale(interaction)
            .then(focusRing)
            .clip(shape)
            .background(fill)
            .clickable(
                interactionSource = interaction,
                indication = androidx.compose.material3.ripple(),
                enabled = enabled && !busy,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(contentPadding),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier.graphicsLayer { alpha = if (busy) 0f else 1f },
            horizontalArrangement = Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(19.dp))
            Text(
                text = text,
                style = Dsh.type.bodyMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 15.sp),
                color = ink,
                maxLines = if (kind == DshButtonKind.Text) 2 else 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
        if (busy) {
            DshSpinner(color = ink, size = 18.dp, stroke = 2.dp)
        }
    }
}

/** Карточка `.card` Дизайн-системы 2.0: фон `bg`, обводка `1dp line`, радиус `18dp`, padding `16dp`. */
@Composable
fun DshCard(modifier: Modifier = Modifier, padding: Dp = 16.dp, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(DshSpace.cardRadius)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Dsh.colors.bg)
            .border(BorderStroke(1.dp, Dsh.colors.line), shape)
            .padding(padding),
        content = content,
    )
}

/**
 * Адаптивная пара кнопок Дизайн-системы 2.0:
 * если обе подписи помещаются в один ряд с заданными весами — идут горизонтально,
 * иначе (320–360dp или увеличенный шрифт) складываются в столбец на полную ширину без усечения.
 */
@Composable
fun DshAdaptiveButtonPair(
    firstLabel: String,
    secondLabel: String,
    modifier: Modifier = Modifier,
    firstWeight: Float = 1f,
    secondWeight: Float = 1f,
    fontSize: TextUnit = 15.sp,
    horizontalPadding: Dp = 16.dp,
    firstHasIcon: Boolean = false,
    secondHasIcon: Boolean = false,
    spacing: Dp = 10.dp,
    first: @Composable (Modifier) -> Unit,
    second: @Composable (Modifier) -> Unit,
) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = Dsh.type.bodyMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = fontSize)
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val totalWeight = (firstWeight + secondWeight).coerceAtLeast(0.01f)
        val availPx = with(density) { (maxWidth - spacing).coerceAtLeast(0.dp).toPx() }
        val firstSlotPx = availPx * (firstWeight / totalWeight)
        val secondSlotPx = availPx * (secondWeight / totalWeight)
        val padPx = with(density) { (horizontalPadding * 2 + 4.dp).toPx() }
        val iconExtraPx = with(density) { 28.dp.toPx() }
        val firstNeedPx = measurer.measure(firstLabel, style, softWrap = false).size.width + padPx + if (firstHasIcon) iconExtraPx else 0f
        val secondNeedPx = measurer.measure(secondLabel, style, softWrap = false).size.width + padPx + if (secondHasIcon) iconExtraPx else 0f
        if (firstNeedPx > firstSlotPx || secondNeedPx > secondSlotPx) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(spacing)) {
                first(Modifier.fillMaxWidth())
                second(Modifier.fillMaxWidth())
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing)) {
                first(Modifier.weight(firstWeight))
                second(Modifier.weight(secondWeight))
            }
        }
    }
}
