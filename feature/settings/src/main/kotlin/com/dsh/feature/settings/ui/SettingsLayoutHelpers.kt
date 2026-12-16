package com.dsh.feature.settings.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.ProtectedTextField
import com.dsh.core.designsystem.kit.body
import com.dsh.core.designsystem.kit.mono
import com.dsh.core.designsystem.rememberAnimationsReduced

/**
 * Пара кнопок: помещаются в один ряд — идут горизонтально с заданными весами,
 * иначе (узкий экран 360 dp или крупный шрифт 1.3x в русском) складываются в столбец
 * во всю ширину, чтобы подписи никогда не обрезались троеточием на полуслове.
 */
@Composable
internal fun AdaptiveButtonPair(
    firstLabel: String,
    secondLabel: String,
    modifier: Modifier = Modifier,
    firstWeight: Float = 1f,
    secondWeight: Float = 1f,
    fontSize: TextUnit = 14.sp,
    horizontalPadding: Dp = 10.dp,
    firstHasIcon: Boolean = false,
    secondHasIcon: Boolean = false,
    spacing: Dp = 8.dp,
    first: @Composable (Modifier) -> Unit,
    second: @Composable (Modifier) -> Unit,
) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = body(fontSize, fontSize * 1.3f, FontWeight.Medium)
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val totalWeight = (firstWeight + secondWeight).coerceAtLeast(0.01f)
        val availPx = with(density) { (maxWidth - spacing).coerceAtLeast(0.dp).toPx() }
        val firstSlotPx = availPx * (firstWeight / totalWeight)
        val secondSlotPx = availPx * (secondWeight / totalWeight)
        val padPx = with(density) { (horizontalPadding * 2 + 2.dp).toPx() }
        val iconExtraPx = with(density) { 24.dp.toPx() }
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

/** Тонкий разделитель `1dp line` Дизайн-системы 2.0. */
@Composable
internal fun Line() = Box(Modifier.fillMaxWidth().height(1.dp).background(Dsh.colors.line))

/** Строка «подпись / значение» (`48dp` мин. высота, перенос при крупном шрифте). */
@Composable
internal fun KvRow(label: String, value: String, error: Boolean = false) {
    val c = Dsh.colors
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val labelMax = maxWidth * 0.52f
        Row(
            Modifier.fillMaxWidth().heightIn(min = DshSpace.touch).padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(label, style = Dsh.type.footnote, color = c.soft, modifier = Modifier.widthIn(max = labelMax))
            Text(
                value,
                style = Dsh.type.footnote.copy(fontWeight = if (error) FontWeight.Normal else FontWeight.Medium),
                color = if (error) c.danger else c.ink,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** Крупное число `.big` с пояснением в одной строке. */
@Composable
internal fun BigWithNote(big: String, note: String?) {
    val c = Dsh.colors
    Text(
        buildAnnotatedString {
            append(big)
            if (note != null) {
                withStyle(Dsh.type.footnote.copy(color = c.muted).toSpanStyle()) {
                    append(" " + note.replace(' ', '\u00A0'))
                }
            }
        },
        style = Dsh.type.title,
        color = c.ink,
    )
}

/** Компактное поле ввода 2.0 (`51dp`, радиус `13dp`, фон `low`, кобальт при фокусе, `ProtectedTextField`). */
@Composable
internal fun Field(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    secret: Boolean = false,
    keyboard: KeyboardType = KeyboardType.Text,
    trailing: (@Composable () -> Unit)? = null,
    onCommit: (() -> Unit)? = null,
) {
    val c = Dsh.colors
    val reduced = rememberAnimationsReduced()
    var focused by remember { mutableStateOf(false) }
    val edge by animateColorAsState(if (focused) c.accent else c.line, DshMotion.swapSpec(reduced), label = "field-edge")
    val shape = RoundedCornerShape(DshSpace.inputRadius)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = DshSpace.inputHeight)
            .clip(shape)
            .background(c.low)
            .border(if (focused) 1.5.dp else 1.dp, edge, shape)
            .padding(start = 15.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text(placeholder, style = Dsh.type.body, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            ProtectedTextField(
                value,
                onChange,
                singleLine = true,
                textStyle = (if (secret || keyboard == KeyboardType.Password) mono(14.sp, FontWeight.Normal) else Dsh.type.body).copy(color = c.ink),
                cursorBrush = SolidColor(c.accent),
                secret = secret || keyboard == KeyboardType.Password,
                revealed = !secret && keyboard == KeyboardType.Password,
                label = placeholder,
                keyboardOptions = KeyboardOptions(
                    keyboardType = keyboard,
                    autoCorrectEnabled = false,
                    imeAction = if (onCommit != null) ImeAction.Done else ImeAction.Default,
                ),
                keyboardActions = KeyboardActions(onDone = { onCommit?.invoke(); defaultKeyboardAction(ImeAction.Done) }),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = placeholder }
                    .onFocusChanged {
                        if (focused && !it.isFocused) onCommit?.invoke()
                        focused = it.isFocused
                    },
            )
        }
        trailing?.invoke()
    }
}

/** Поле формы с подписью 2.0 (`51dp`, радиус `13dp`, фон `low`, обводка `line` / `accent` / статус, `ProtectedTextField`). */
@Composable
internal fun ObField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    mono: Boolean = false,
    icon: ImageVector? = null,
    secret: Boolean = false,
    keyboard: KeyboardType = KeyboardType.Text,
    verdict: Boolean? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = Dsh.colors
    val reduced = rememberAnimationsReduced()
    var focused by remember { mutableStateOf(false) }
    val rest = when (verdict) {
        true -> lerp(c.line, c.ok, 0.7f)
        false -> lerp(c.line, c.danger, 0.7f)
        null -> c.line
    }
    val edge by animateColorAsState(if (focused) c.accent else rest, DshMotion.swapSpec(reduced), label = "ob-edge")
    val shape = RoundedCornerShape(DshSpace.inputRadius)
    Column {
        Text(label, style = Dsh.type.footnote, color = c.soft, modifier = Modifier.padding(start = 2.dp, end = 2.dp, bottom = 6.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = DshSpace.inputHeight)
                .clip(shape)
                .background(c.low)
                .border(if (focused) 1.5.dp else 1.dp, edge, shape)
                .padding(start = 15.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (icon != null) Icon(icon, null, tint = c.muted, modifier = Modifier.size(18.dp))
            Box(Modifier.weight(1f).padding(end = if (trailing == null) 8.dp else 0.dp), contentAlignment = Alignment.CenterStart) {
                val style = if (mono) TextStyle(fontFamily = DshFonts.mono, fontSize = 14.sp, color = c.ink) else Dsh.type.body.copy(color = c.ink)
                if (value.isEmpty()) Text(placeholder, style = style.copy(color = c.muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
                ProtectedTextField(
                    value,
                    onChange,
                    singleLine = true,
                    textStyle = style,
                    cursorBrush = SolidColor(c.accent),
                    secret = secret || keyboard == KeyboardType.Password,
                    revealed = !secret && keyboard == KeyboardType.Password,
                    label = label,
                    keyboardOptions = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = false),
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = label }
                        .onFocusChanged { focused = it.isFocused },
                )
            }
            trailing?.invoke()
        }
    }
}
