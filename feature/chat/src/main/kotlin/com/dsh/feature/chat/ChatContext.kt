package com.dsh.feature.chat

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshFlatRows
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshRow2
import com.dsh.core.designsystem.DshSectionLabel
import com.dsh.core.designsystem.DshSheetHint
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.model.ComposerStats
import kotlin.math.roundToLong

/** Заполненность контекста в подзаголовке шапки; нажатие на заголовок открывает лист «Контекст и расход». */
data class ChatContextChip(val percent: Int, val onClick: () -> Unit)

/** Уровень заполненности: от 80 % — жёлтый, от 95 % — красный (как `.ctx.warn` / `.ctx.danger`). */
internal enum class ContextLevel { OK, WARN, DANGER }

internal fun contextLevel(percent: Int): ContextLevel = when {
    percent >= 95 -> ContextLevel.DANGER
    percent >= 80 -> ContextLevel.WARN
    else -> ContextLevel.OK
}

@Composable
private fun levelColor(level: ContextLevel): Color = when (level) {
    ContextLevel.OK -> Dsh.colors.accent
    ContextLevel.WARN -> Dsh.colors.warn
    ContextLevel.DANGER -> Dsh.colors.danger
}

/** Кольцо `.ring`: дорожка muted на 32 %, дуга по проценту с круглым концом. */
@Composable
internal fun ContextRing(percent: Int, color: Color, size: Dp = 12.dp) {
    val track = Dsh.colors.muted.copy(alpha = 0.32f)
    val sweep by animateFloatAsState(percent.coerceIn(2, 100) / 100f * 360f, DshMotion.smooth(), label = "ring")
    Canvas(Modifier.size(size)) {
        val stroke = 2.4.dp.toPx() * size.value / 12f
        val inset = stroke / 2
        val arc = Size(this.size.width - stroke, this.size.height - stroke)
        val tl = Offset(inset, inset)
        drawArc(track, 0f, 360f, false, tl, arc, style = Stroke(stroke))
        drawArc(color, -90f, sweep, false, tl, arc, style = Stroke(stroke, cap = StrokeCap.Round))
    }
}

/** Подпись в подзаголовке шапки: кольцо и «41%» в цвете уровня. */
@Composable
internal fun ContextMini(percent: Int) {
    val level = contextLevel(percent)
    val color = if (level == ContextLevel.OK) Dsh.colors.muted else levelColor(level)
    Row(Modifier.padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        ContextRing(percent, levelColor(level))
        Text("$percent%", style = Dsh.type.caption, color = color, maxLines = 1)
    }
}

/** «412 тыс.», «1 млн», «640» — компактное число токенов по-русски и по-английски. */
@Composable
internal fun tokens(n: Long): String {
    fun one(v: Double): String = if (v >= 100) v.roundToLong().toString() else java.text.DecimalFormat("0.#").format(v)
    return when {
        n >= 1_000_000 -> stringResource(R.string.ck_tokens_m, one(n / 1_000_000.0))
        n >= 1_000 -> stringResource(R.string.ck_tokens_k, (n / 1000.0).roundToLong().toString())
        else -> n.toString()
    }
}

/** Цвета состава контекста DS 2.0 (без legacy Si.*): инструкции, инструменты, разговор. */
@Composable
private fun partColors(): List<Color> {
    val c = Dsh.colors
    return listOf(c.soft, c.warn, c.accent)
}

/**
 * Лист «Контекст и расход» (`10-3` / `10-4`) в Дизайн-системе 2.0.
 */
@Composable
internal fun ColumnScope.ContextSheetBody(stats: ComposerStats, spentToday: String?, onMoney: () -> Unit, onCompact: () -> Unit) {
    val c = Dsh.colors
    val level = contextLevel(stats.contextPercent)
    DshSheetTitle(stringResource(R.string.ctx_title))
    Row(
        Modifier.padding(bottom = 10.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            "${stats.contextPercent}%",
            style = ckDisplay(32.sp, 35.sp),
            color = if (level == ContextLevel.OK) c.ink else levelColor(level),
        )
        Text(
            stringResource(R.string.ctx_of, tokens(stats.contextUsed), tokens(stats.contextWindow)),
            style = Dsh.type.callout,
            color = c.muted,
            modifier = Modifier.padding(bottom = 4.dp),
        )
    }
    val parts = listOf(stats.systemTokens, stats.toolsTokens, stats.messageTokens)
    val sum = parts.sum()
    val shares = if (sum > 0) parts.map { it.toFloat() / sum } else listOf(0f, 0f, 1f)
    val colors = partColors()
    val barDesc = stringResource(R.string.ctx_bar, stats.contextPercent)
    Row(
        Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(6.dp)).background(c.low)
            .semantics { contentDescription = barDesc },
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        val total = stats.contextPercent / 100f
        shares.forEachIndexed { i, share ->
            if (share > 0f) Box(Modifier.weight((total * share).coerceAtLeast(0.008f)).fillMaxHeight().background(colors[i]))
        }
        if (total < 0.999f) Spacer(Modifier.weight(1f - total))
    }
    Column(Modifier.padding(top = 12.dp, bottom = 6.dp)) {
        listOf(R.string.ctx_part_system, R.string.ctx_part_tools, R.string.ctx_part_messages).forEachIndexed { i, label ->
            Row(Modifier.fillMaxWidth().heightIn(min = 30.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(colors[i]))
                Text(stringResource(label), style = Dsh.type.callout, color = c.soft, modifier = Modifier.weight(1f))
                Text(
                    "≈ " + tokens((stats.contextUsed * shares[i]).roundToLong()),
                    style = Dsh.type.callout.copy(fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum"),
                    color = c.ink,
                )
            }
        }
    }
    if (level != ContextLevel.OK) {
        val isDanger = level == ContextLevel.DANGER
        DshNote(
            text = stringResource(if (isDanger) R.string.ctx_note_danger else R.string.ctx_note_warn),
            kind = if (isDanger) DshNoteKind.Danger else DshNoteKind.Warn,
            modifier = Modifier.padding(top = 8.dp),
        )
    }

    val input = stats.uncachedInputTokens + stats.cacheReadTokens + stats.cacheWriteTokens
    val hit = if (input > 0) kotlin.math.round(stats.cacheReadTokens * 100.0 / input).toInt() else 0
    val inNewTitle = stringResource(R.string.ctx_in_new)
    val inNewVal = tokens(stats.uncachedInputTokens + stats.cacheWriteTokens)
    val inCacheTitle = stringResource(R.string.ctx_in_cache)
    val inCacheSub = stringResource(R.string.ctx_in_cache_sub)
    val inCacheVal = "${tokens(stats.cacheReadTokens)} · $hit%"
    val outTitle = stringResource(R.string.ctx_out)
    val outVal = tokens(stats.outputTokens)
    val totalTitle = stringResource(R.string.ctx_total)
    val totalVal = tokens(stats.totalTokens)
    val moneyTitle = stringResource(if (spentToday != null) R.string.ctx_money else R.string.ctx_money_none)
    val moneySub = stringResource(R.string.ctx_money_sub)

    DshSectionLabel(stringResource(R.string.ctx_usage), modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
    DshFlatRows(topRule = true, bottomRule = true) {
        row { DshRow2(title = inNewTitle, trailingText = inNewVal, dense = true) }
        row { DshRow2(title = inCacheTitle, subtitle = inCacheSub, trailingText = inCacheVal, dense = true) }
        row { DshRow2(title = outTitle, trailingText = outVal, dense = true) }
        row { DshRow2(title = totalTitle, trailingText = totalVal, dense = true) }
        row {
            DshRow2(
                title = moneyTitle,
                subtitle = moneySub,
                icon = DshGlyphs.Wallet,
                trailingText = spentToday,
                chevron = true,
                onClick = onMoney,
            )
        }
    }
    DshButton(
        text = stringResource(R.string.ctx_compact),
        onClick = onCompact,
        kind = DshButtonKind.Primary,
        icon = DshGlyphs.Box,
        enabled = stats.contextPercent >= 5,
        modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
    )
    DshSheetHint(stringResource(R.string.ctx_compact_hint))
}
