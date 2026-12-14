package com.dsh.feature.settings.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.kit.body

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
