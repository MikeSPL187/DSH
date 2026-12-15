package com.dsh.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.DshStagePill
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.designsystem.kit.MeterBar
import com.dsh.core.designsystem.kit.Tone
import com.dsh.core.model.DeepResearchPhase
import com.dsh.core.model.DeepResearchProgress

/**
 * Карточка живого прогресса Deep Research по этапам (Декомпозиция / Поиск / Изучение N/M / Синтез).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeepResearchCard(
    progress: DeepResearchProgress,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (progress.phase == DeepResearchPhase.IDLE) return
    val c = Dsh.colors
    val shape = RoundedCornerShape(18.dp)
    val isActive = progress.phase in setOf(
        DeepResearchPhase.DECOMPOSING,
        DeepResearchPhase.SEARCHING,
        DeepResearchPhase.READING,
        DeepResearchPhase.SYNTHESIZING,
    )
    val (label, tone) = when (progress.phase) {
        DeepResearchPhase.DECOMPOSING -> stringResource(R.string.w6_dr_phase_decomposing) to Tone.Plain
        DeepResearchPhase.SEARCHING -> stringResource(R.string.w6_dr_phase_searching) to Tone.Plain
        DeepResearchPhase.READING -> stringResource(
            R.string.w6_dr_phase_reading,
            progress.completedSources,
            progress.totalSources.coerceAtLeast(progress.completedSources),
        ) to Tone.Plain
        DeepResearchPhase.SYNTHESIZING -> stringResource(R.string.w6_dr_phase_synthesizing) to Tone.Plain
        DeepResearchPhase.DONE -> stringResource(R.string.w6_dr_phase_done, progress.completedSources) to Tone.Ok
        DeepResearchPhase.FAILED -> stringResource(R.string.w6_dr_phase_failed) to Tone.Red
        DeepResearchPhase.CANCELLED -> stringResource(R.string.w6_dr_phase_cancelled) to Tone.Warn
        DeepResearchPhase.IDLE -> "" to Tone.Plain
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .clip(shape)
            .background(c.bg)
            .border(1.dp, c.line, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DshStagePill(
                text = label,
                icon = DshGlyphs.Globe,
                active = isActive,
                tone = tone,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (isActive) {
                KBtn(
                    text = stringResource(R.string.w6_dr_stop),
                    onClick = onCancel,
                    kind = BtnKind.Ghost,
                    icon = DshGlyphs.Stop,
                    height = 40.dp,
                    radius = 12.dp,
                    fontSize = 13.sp,
                    horizontal = 12.dp,
                )
            }
        }
        if (progress.totalSources > 0 && (isActive || progress.phase == DeepResearchPhase.DONE)) {
            val fraction = (progress.completedSources.toFloat() / progress.totalSources.toFloat()).coerceIn(0f, 1f)
            MeterBar(
                fraction = fraction,
                color = if (progress.phase == DeepResearchPhase.DONE) c.ok else c.accent,
            )
        }
        if (progress.message.isNotBlank()) {
            Text(
                text = progress.message,
                style = ckBody(13.sp, 18.sp),
                color = c.soft,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (progress.activeDomains.isNotEmpty()) {
            val shown = progress.activeDomains.take(6)
            val rest = progress.activeDomains.size - shown.size
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                shown.forEach { domain ->
                    DshStagePill(text = domain)
                }
                if (rest > 0) {
                    DshStagePill(text = "+$rest")
                }
            }
        }
    }
}
