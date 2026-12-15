package com.dsh.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSegmented
import com.dsh.core.designsystem.DshSpinner
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.DshStagePill
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.model.ArenaComparisonState
import com.dsh.core.model.ArenaSlotState

/**
 * Адаптивное сравнение 2 моделей (Arena):
 * - при `maxWidth >= 600.dp` — две колонки side-by-side (`weight(1f)`),
 * - на телефоне (`360/390/412 dp`) — переключаемые таб-карточки `Модель A | Модель B`.
 */
@Composable
fun ArenaComparisonView(
    state: ArenaComparisonState,
    onSelectWinner: (slotId: String) -> Unit,
    modifier: Modifier = Modifier,
    onPickSecondModel: (() -> Unit)? = null,
) {
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { 2 })
    val scope = rememberCoroutineScope()
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DshStagePill(
                text = stringResource(R.string.w6_arena_title),
                icon = DshGlyphs.Spark,
                active = true,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (onPickSecondModel != null) {
                KBtn(
                    text = stringResource(R.string.w6_arena_change_model),
                    onClick = onPickSecondModel,
                    kind = BtnKind.Ghost,
                    height = 40.dp,
                    radius = 12.dp,
                    fontSize = 12.5.sp,
                    horizontal = 10.dp,
                )
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth >= 600.dp) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ArenaSlotCard(
                        slot = state.slotA,
                        chosen = state.selectedSlot == state.slotA.slotId,
                        onSelectWinner = { onSelectWinner(state.slotA.slotId) },
                        modifier = Modifier.weight(1f),
                    )
                    ArenaSlotCard(
                        slot = state.slotB,
                        chosen = state.selectedSlot == state.slotB.slotId,
                        onSelectWinner = { onSelectWinner(state.slotB.slotId) },
                        modifier = Modifier.weight(1f),
                    )
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    DshSegmented(
                        options = listOf(
                            slotTabLabel(state.slotA),
                            slotTabLabel(state.slotB),
                        ),
                        selected = pagerState.currentPage,
                        onSelect = { page ->
                            scope.launch { pagerState.animateScrollToPage(page) }
                        },
                    )
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier.fillMaxWidth(),
                        pageSpacing = 12.dp,
                        verticalAlignment = Alignment.Top,
                    ) { page ->
                        val activeSlot = if (page == 0) state.slotA else state.slotB
                        ArenaSlotCard(
                            slot = activeSlot,
                            chosen = state.selectedSlot == activeSlot.slotId,
                            onSelectWinner = { onSelectWinner(activeSlot.slotId) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

private fun slotTabLabel(slot: ArenaSlotState): String {
    val dot = if (slot.streaming) " ●" else ""
    return slot.modelLabel + dot
}

@Composable
private fun ArenaSlotCard(
    slot: ArenaSlotState,
    chosen: Boolean,
    onSelectWinner: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Dsh.colors
    val shape = RoundedCornerShape(18.dp)
    val borderColor = if (chosen) c.accent else c.line
    Column(
        modifier = modifier
            .clip(shape)
            .background(c.bg)
            .border(if (chosen) 1.5.dp else 1.dp, borderColor, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            slot.error != null -> c.danger
                            slot.streaming -> c.accent
                            slot.finished -> c.ok
                            else -> c.muted
                        },
                    ),
            )
            Text(
                text = slot.modelLabel,
                style = ckBody(14.sp, 18.sp, FontWeight.SemiBold),
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (slot.streaming) {
                DshSpinner(c.accent, size = 14.dp, stroke = 1.75.dp)
            }
            if (slot.elapsedMs > 0L) {
                val formatted = String.format(java.util.Locale.getDefault(), "%.1f", slot.elapsedMs / 1000.0)
                Text(stringResource(R.string.w6_arena_elapsed_s, formatted), style = ckMono(12.sp, 15.sp), color = c.muted)
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        if (slot.error != null && slot.text.isBlank()) {
            val errShape = RoundedCornerShape(12.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(errShape)
                    .background(c.dangerSoft)
                    .border(1.dp, c.danger.copy(alpha = 0.35f), errShape)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(DshGlyphs.Alert, contentDescription = null, tint = c.danger, modifier = Modifier.padding(top = 2.dp).size(16.dp))
                Text(
                    text = slot.error.orEmpty(),
                    style = ckBody(13.sp, 18.sp),
                    color = c.danger,
                    softWrap = true,
                    modifier = Modifier.weight(1f),
                )
            }
        } else if (slot.text.isBlank() && slot.reasoning.isNotBlank()) {
            ReasoningStep(text = slot.reasoning, translate = null)
        } else if (slot.text.isBlank()) {
            Text(
                text = stringResource(R.string.w6_arena_waiting),
                style = ckBody(14.sp, 20.sp),
                color = c.muted,
            )
        } else {
            if (slot.reasoning.isNotBlank()) {
                ReasoningStep(text = slot.reasoning, translate = null)
            }
            MarkdownMessageText(text = slot.text, color = c.ink, isStreaming = slot.streaming)
        }
        if (slot.error != null && slot.text.isNotBlank()) {
            Text(slot.error.orEmpty(), style = ckBody(12.5.sp, 17.sp), color = c.danger)
        }
        Spacer(Modifier.height(2.dp))
        DshButton(
            text = stringResource(if (chosen) R.string.w6_arena_selected else R.string.w6_arena_choose_best),
            onClick = onSelectWinner,
            kind = if (chosen) DshButtonKind.Primary else DshButtonKind.Ghost,
            icon = if (chosen) DshGlyphs.Check else DshGlyphs.Spark,
            enabled = slot.text.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
