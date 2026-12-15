package com.dsh.feature.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshFlatRows
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshHeroHeading
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.DshRibbonArt
import com.dsh.core.designsystem.DshRow2
import com.dsh.core.designsystem.DshSectionLabel
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshSpinner
import com.dsh.core.designsystem.pressScale
import com.dsh.core.designsystem.rememberAnimationsReduced
import kotlinx.coroutines.delay

/** Карточка «продолжить» `.resume`: сессия, в которой агент сейчас работает. */
data class ChatResume(val sessionId: String, val title: String, val step: Int? = null, val steps: Int? = null)

/** Пустое состояние чата: экран приветствия новой сессии (`01-1`/`06-1`/`06-3`) или индикатор создания сессии. */
@Composable
internal fun ChatEmptyState(
    isSending: Boolean,
    homeScroll: ScrollState,
    threadTop: Dp,
    threadBottom: Dp,
    userName: String?,
    resume: ChatResume?,
    onResume: (ChatResume) -> Unit,
    onCardPrompt: (String) -> Unit,
    isCodingMode: Boolean = true,
    isIncognito: Boolean = false,
) {
    if (!isSending) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(homeScroll)
                .padding(start = DshSpace.screenMargin, end = DshSpace.screenMargin, top = threadTop, bottom = threadBottom),
        ) {
            ChatHome(
                name = userName,
                resume = resume,
                onResume = onResume,
                onCard = onCardPrompt,
                isCodingMode = isCodingMode,
                isIncognito = isIncognito,
            )
        }
    } else {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                DshSpinner(Dsh.colors.accent, 22.dp)
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    stringResource(R.string.chat_creating_session),
                    style = Dsh.type.callout,
                    color = Dsh.colors.muted,
                )
            }
        }
    }
}

/** Появление снизу с задержкой — каскад элементов главного экрана с уважением `rememberAnimationsReduced()`. */
@Composable
private fun rememberRiseModifier(index: Int): Modifier {
    if (rememberAnimationsReduced()) return Modifier
    val p = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(index * 24L)
        p.animateTo(1f, DshMotion.swapSpec(false))
    }
    return Modifier.graphicsLayer {
        alpha = p.value
        translationY = (1f - p.value) * 6.dp.toPx()
    }
}

/**
 * Главный экран новой сессии DS 2.0 (`01-1`, `06-1`, `06-3`):
 * лента бренда `DshRibbonArt`, типографика `DshHeroHeading`, опциональная карточка работающей сессии
 * и плоские строки `.rows.dense` быстрых сценариев (гарантирует однострочный рендер «Автозадачи»).
 */
@Composable
fun ChatHome(
    name: String?,
    resume: ChatResume?,
    onResume: (ChatResume) -> Unit,
    onCard: (String) -> Unit,
    modifier: Modifier = Modifier,
    hour: Int = remember { java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY) },
    isCodingMode: Boolean = true,
    isIncognito: Boolean = false,
) {
    val c = Dsh.colors
    val greet = stringResource(
        when {
            hour < 5 -> R.string.chat_greet_night
            hour < 12 -> R.string.chat_greet_morning
            hour < 18 -> R.string.chat_greet_day
            else -> R.string.chat_greet_evening
        },
    )
    val subRes = when {
        isIncognito -> R.string.chat_greet_sub_incognito
        !isCodingMode -> R.string.chat_greet_sub_direct
        else -> R.string.chat_greet_sub
    }
    val headingPrimary = if (name.isNullOrBlank()) greet else stringResource(R.string.ck_greet_name, greet, name)
    val cards = when {
        isCodingMode -> listOf(
            Triple(DshGlyphs.Book, R.string.chat_card_explore, R.string.chat_card_explore_sub) to R.string.chat_card_explore_prompt,
            Triple(DshGlyphs.Bug, R.string.chat_card_fix, R.string.chat_card_fix_sub) to R.string.chat_card_fix_prompt,
            Triple(DshGlyphs.Code, R.string.chat_card_script, R.string.chat_card_script_sub) to R.string.chat_card_script_prompt,
            Triple(DshGlyphs.Flow, R.string.chat_card_auto, R.string.chat_card_auto_sub) to R.string.chat_card_auto_prompt,
        )
        isIncognito -> listOf(
            Triple(DshGlyphs.Book, R.string.chat_card_direct_explain, R.string.chat_card_direct_explain_sub) to R.string.chat_card_direct_explain_prompt,
            Triple(DshGlyphs.Pencil, R.string.chat_card_direct_write, R.string.chat_card_direct_write_sub) to R.string.chat_card_direct_write_prompt,
            Triple(DshGlyphs.Spark, R.string.chat_card_direct_plan, R.string.chat_card_direct_plan_sub) to R.string.chat_card_direct_plan_prompt,
            Triple(DshGlyphs.Text, R.string.chat_card_incognito_summarize, R.string.chat_card_incognito_summarize_sub) to R.string.chat_card_incognito_summarize_prompt,
        )
        else -> listOf(
            Triple(DshGlyphs.Book, R.string.chat_card_direct_explain, R.string.chat_card_direct_explain_sub) to R.string.chat_card_direct_explain_prompt,
            Triple(DshGlyphs.Pencil, R.string.chat_card_direct_write, R.string.chat_card_direct_write_sub) to R.string.chat_card_direct_write_prompt,
            Triple(DshGlyphs.Spark, R.string.chat_card_direct_plan, R.string.chat_card_direct_plan_sub) to R.string.chat_card_direct_plan_prompt,
            Triple(DshGlyphs.Flow, R.string.chat_card_auto, R.string.chat_card_direct_auto_sub) to R.string.chat_card_direct_auto_prompt,
        )
    }
    val resolvedCards = cards.map { (info, promptRes) ->
        Triple(info.first, stringResource(info.second), stringResource(info.third)) to stringResource(promptRes)
    }

    var idx = 0
    Column(
        modifier = modifier.fillMaxWidth().padding(top = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (resume == null) {
            DshRibbonArt(
                size = 68.dp,
                modifier = rememberRiseModifier(idx++),
            )
            Spacer(Modifier.height(4.dp))
        }
        DshHeroHeading(
            primaryLine = headingPrimary,
            fontSize = 28.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().then(rememberRiseModifier(idx++)),
        )
        Text(
            text = stringResource(subRes),
            style = Dsh.type.callout,
            color = c.muted,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp).then(rememberRiseModifier(idx++)),
        )
        if (resume != null) {
            Spacer(Modifier.height(10.dp))
            val ia = remember { MutableInteractionSource() }
            DshBox(
                padding = 14.dp,
                modifier = Modifier
                    .then(rememberRiseModifier(idx++))
                    .pressScale(ia, 0.98f)
                    .clip(RoundedCornerShape(DshSpace.boxRadius))
                    .clickable(ia, ripple(), role = Role.Button) { onResume(resume) },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Pulse()
                    Column(Modifier.weight(1f)) {
                        Text(
                            resume.title,
                            style = Dsh.type.rowTitle,
                            color = c.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            if (resume.step != null && resume.steps != null) {
                                stringResource(R.string.ck_resume_step, resume.step, resume.steps)
                            } else {
                                stringResource(R.string.ck_resume_working)
                            },
                            style = Dsh.type.footnote,
                            color = c.muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(DshGlyphs.Right, null, tint = c.muted, modifier = Modifier.size(18.dp))
                }
            }
        }
        DshSectionLabel(
            text = stringResource(R.string.chat_start_label),
            modifier = Modifier.fillMaxWidth().then(rememberRiseModifier(idx++)),
        )
        DshFlatRows(modifier = rememberRiseModifier(idx++), topRule = true, bottomRule = true) {
            resolvedCards.forEach { (info, prompt) ->
                row {
                    DshRow2(
                        title = info.second,
                        subtitle = info.third,
                        icon = info.first,
                        chevron = true,
                        dense = true,
                        onClick = { onCard(prompt) },
                    )
                }
            }
        }
    }
}

/** `.pulse`: точка 10 dp с расходящимся кольцом (статична при включённом «Уменьшить движение»). */
@Composable
internal fun Pulse(color: Color = Dsh.colors.accent) {
    val reduced = rememberAnimationsReduced()
    if (reduced) {
        Box(Modifier.size(10.dp).drawBehind { drawCircle(color) })
        return
    }
    val t = rememberInfiniteTransition(label = "pulse")
    val p by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1800, easing = LinearEasing), RepeatMode.Restart), label = "ring")
    Box(Modifier.size(10.dp).drawBehind {
        val s = 0.5f + 1.1f * p
        val r = (size.minDimension / 2 + 5.dp.toPx()) * s
        drawCircle(color.copy(alpha = 0.7f * (1f - p)), radius = r - 1.dp.toPx(), style = Stroke(2.dp.toPx()))
        drawCircle(color)
    })
}
