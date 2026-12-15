package com.dsh.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSpinner
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.DshFilterChip
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.model.ChatMode

private val DATA_INTERP_EXTENSIONS = setOf("csv", "tsv", "xlsx", "docx", "pdf")

internal fun ChatAttachment.isDataInterpretable(): Boolean =
    displayName.substringAfterLast('.', "").lowercase() in DATA_INTERP_EXTENSIONS

/**
 * Компактная лента режимов Wave 6 над композером:
 * - «Общение» / «Инкогнито» / «Агент»
 * - «Поиск», «Deep Research», «Arena», «Картинка»
 * - при активном Инкогнито: плашка памяти и кнопка «Очистить и закрыть»
 * - при Direct/Incognito: кнопка эскалации «Продолжить с Агентом / Открыть в Linux»
 */
@Composable
fun ChatWave6ComposerStrip(
    state: ChatWave6State,
    hasMessages: Boolean,
    actions: ChatWave6Actions,
    onOpenArenaPicker: () -> Unit,
    onOpenImageGen: () -> Unit,
    modifier: Modifier = Modifier,
    voiceEnabled: Boolean = false,
) {
    val c = Dsh.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (state.isCodingMode && state.lspErrorCount > 0) {
            val pillShape = RoundedCornerShape(14.dp)
            Row(
                modifier = Modifier
                    .heightIn(min = 40.dp)
                    .clip(pillShape)
                    .background(c.dangerSoft)
                    .border(1.dp, c.danger.copy(alpha = 0.35f), pillShape)
                    .clickable(role = Role.Button, onClick = actions.onSendLspErrors)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(DshGlyphs.Alert, contentDescription = null, tint = c.danger, modifier = Modifier.size(16.dp))
                Text(
                    text = stringResource(R.string.w6_lsp_send_errors, state.lspErrorCount),
                    style = ckBody(13.sp, 17.sp, FontWeight.SemiBold),
                    color = c.danger,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (state.escalatingToAgent) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(c.accentSoft)
                    .border(1.dp, c.accent.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DshSpinner(c.accent, size = 14.dp, stroke = 2.dp)
                Text(
                    text = stringResource(R.string.w6_escalating_agent),
                    style = ckBody(13.sp, 17.sp, FontWeight.Medium),
                    color = c.accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (state.isIncognito) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(c.low)
                    .border(1.dp, c.line, RoundedCornerShape(16.dp))
                    .padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(DshGlyphs.Lock, contentDescription = null, tint = c.accent, modifier = Modifier.size(16.dp))
                Text(
                    text = stringResource(R.string.w6_incognito_banner),
                    style = ckBody(12.5.sp, 16.sp, FontWeight.Medium),
                    color = c.soft,
                    modifier = Modifier.weight(1f),
                )
                if (hasMessages || state.incognitoHasData || state.arenaState != null) {
                    KBtn(
                        text = stringResource(R.string.w6_incognito_clear),
                        onClick = actions.onClearIncognito,
                        kind = BtnKind.Ghost,
                        height = 40.dp,
                        radius = 12.dp,
                        fontSize = 12.5.sp,
                        ink = c.danger,
                        horizontal = 10.dp,
                    )
                }
            }
        }

        val modeScroll = rememberScrollState()
        LaunchedEffect(state.chatMode) {
            if (state.chatMode == ChatMode.AGENT && modeScroll.maxValue > 0) {
                modeScroll.scrollTo(modeScroll.maxValue)
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(modeScroll)
                .padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DshFilterChip(
                label = stringResource(R.string.w6_mode_direct),
                selected = state.chatMode == ChatMode.DIRECT,
                onClick = { actions.onSelectChatMode(ChatMode.DIRECT) },
                icon = DshGlyphs.Msg,
                horizontalPadding = 10.dp,
            )
            DshFilterChip(
                label = stringResource(R.string.w6_mode_incognito),
                selected = state.chatMode == ChatMode.INCOGNITO,
                onClick = {
                    if (state.chatMode == ChatMode.INCOGNITO) actions.onToggleIncognito()
                    else actions.onSelectChatMode(ChatMode.INCOGNITO)
                },
                icon = DshGlyphs.Lock,
                horizontalPadding = 10.dp,
            )
            DshFilterChip(
                label = stringResource(R.string.w6_mode_agent),
                selected = state.chatMode == ChatMode.AGENT || state.escalatingToAgent,
                onClick = { actions.onSelectChatMode(ChatMode.AGENT) },
                icon = DshGlyphs.Cpu,
                horizontalPadding = 10.dp,
            )
            if (state.chatMode != ChatMode.AGENT) {
                DshFilterChip(
                    label = stringResource(R.string.w6_pill_search),
                    selected = state.webSearchEnabled,
                    onClick = actions.onToggleWebSearch,
                    icon = DshGlyphs.Globe,
                )
                DshFilterChip(
                    label = stringResource(R.string.w6_pill_deep_research),
                    selected = state.deepResearchEnabled,
                    onClick = actions.onToggleDeepResearch,
                    icon = DshGlyphs.Search,
                )
                DshFilterChip(
                    label = stringResource(R.string.w6_pill_arena),
                    selected = state.arenaState != null,
                    onClick = onOpenArenaPicker,
                    icon = DshGlyphs.Spark,
                )
                DshFilterChip(
                    label = stringResource(R.string.w6_pill_image),
                    selected = state.pendingImageGen,
                    onClick = onOpenImageGen,
                    icon = DshGlyphs.Image,
                )
            }
            if (voiceEnabled && (state.voiceDuplexAvailable || state.voiceDuplexActive)) {
                DshFilterChip(
                    label = stringResource(R.string.w6_live_voice),
                    selected = state.voiceDuplexActive,
                    onClick = actions.onToggleVoiceDuplex,
                    icon = DshGlyphs.Speaker,
                )
            }
        }
    }
}

/** Полоса живого дуплексного голосового режима над композером: 8 полос уровня, статус и кнопка «Завершить» (40 dp). */
@Composable
fun DuplexVoiceBar(
    state: ChatWave6State,
    fallbackLevel: Float = 0f,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Dsh.colors
    val activeLevel = (if (state.voiceLevel > 0f) state.voiceLevel else fallbackLevel).coerceIn(0f, 1f)
    val statusRes = when {
        state.voiceDuplexSpeaking -> R.string.w6_live_voice_speaking
        state.voiceTranscribing -> R.string.w6_live_voice_transcribing
        else -> R.string.w6_live_voice_listening
    }
    val shape = RoundedCornerShape(22.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 10.dp, end = 10.dp, bottom = 8.dp)
            .floatShadow(shape, c.isDark)
            .clip(shape)
            .background(c.glass.compositeOn(c.bg))
            .border(1.dp, c.glassLine, shape)
            .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            repeat(8) { index ->
                val on = activeLevel >= (index + 1) / 8f
                val barColor = when {
                    !on -> c.line
                    state.voiceDuplexSpeaking -> c.ok
                    else -> c.accent
                }
                Box(
                    Modifier
                        .width(3.dp)
                        .height(if (on) 16.dp else 8.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(barColor),
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(statusRes),
                style = ckBody(13.sp, 17.sp, FontWeight.Medium),
                color = if (state.voiceDuplexSpeaking) c.ok else c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            modifier = Modifier
                .heightIn(min = 40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(c.dangerFill)
                .clickable(role = Role.Button, onClick = onStop)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = stringResource(R.string.w6_live_voice_end),
                style = ckBody(13.5.sp, 17.sp, FontWeight.SemiBold),
                color = androidx.compose.ui.graphics.Color.White,
                maxLines = 1,
            )
        }
    }
}

/**
 * Кнопки Wave 6 для прикреплённых файлов и фото («Разметить» для изображений, «Анализ» для таблиц/PDF).
 */
@Composable
fun Wave6AttachmentActionsRow(
    attachments: List<ChatAttachment>,
    onMarkupAttachment: (ChatAttachment) -> Unit,
    onAnalyzeAttachment: (ChatAttachment) -> Unit,
    modifier: Modifier = Modifier,
) {
    val images = attachments.filter { it.isImageAttachment() && (!it.localPath.isNullOrBlank() || it.inMemoryBytes != null) }
    val dataFiles = attachments.filter { it.isDataInterpretable() }
    if (images.isEmpty() && dataFiles.isEmpty()) return
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(start = 4.dp, end = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        images.forEach { img ->
            val label = if (images.size == 1) {
                stringResource(R.string.w6_att_markup)
            } else {
                stringResource(R.string.w6_att_markup_named, img.displayName.take(16))
            }
            KBtn(
                text = label,
                onClick = { onMarkupAttachment(img) },
                kind = BtnKind.Ghost,
                icon = DshGlyphs.Pencil,
                height = 40.dp,
                radius = 12.dp,
                fontSize = 13.sp,
                horizontal = 12.dp,
            )
        }
        dataFiles.forEach { data ->
            val label = if (dataFiles.size == 1) {
                stringResource(R.string.w6_att_analyze)
            } else {
                stringResource(R.string.w6_att_analyze_named, data.displayName.take(16))
            }
            KBtn(
                text = label,
                onClick = { onAnalyzeAttachment(data) },
                kind = BtnKind.Ghost,
                icon = DshGlyphs.Tasks,
                height = 40.dp,
                radius = 12.dp,
                fontSize = 13.sp,
                horizontal = 12.dp,
            )
        }
    }
}
