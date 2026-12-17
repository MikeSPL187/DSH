package com.dsh.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.MessageBlocksCodec

/**
 * Лист «Поделиться разговором» (`#sheet-share`): карточка с названием, числом реплик и шагов и началом текста,
 * «Шаги агента», напоминание, что секреты скрыты, «Скопировать» и «Поделиться». Текст — [SessionTranscript].
 *
 * @param header строка под заголовком: «DSH · дата · папка».
 */
@Composable
fun ColumnScope.ShareSessionSheetBody(
    title: String,
    header: String,
    /** null — переписка ещё загружается. */
    messages: List<ChatMessage>?,
    onCopy: (String) -> Unit,
    onShare: (text: String, fileName: String) -> Unit,
) {
    val c = Dsh.colors
    val haptics = LocalHapticFeedback.current
    var steps by remember { mutableStateOf(true) }
    val labels = SessionTranscript.Labels(stringResource(R.string.sh_you), stringResource(R.string.sh_agent), stringResource(R.string.sh_failed))
    val prepared by produceState<Triple<String, SessionTranscript.Counts, Int>?>(
        initialValue = null,
        keys = arrayOf(messages, steps, title, header),
    ) {
        if (messages == null) {
            value = null
            return@produceState
        }
        value = withContext(Dispatchers.Default) {
            val md = SessionTranscript.markdown(title, header, messages, steps, labels)
            val cCounts = SessionTranscript.counts(messages)
            val kbVal = (MessageBlocksCodec.utf8ByteLength(md) + 1023) / 1024
            Triple(md, cCounts, kbVal)
        }
    }
    val text = prepared?.first.orEmpty()
    val counts = prepared?.second ?: SessionTranscript.Counts(0, 0)
    val kb = prepared?.third ?: 0
    val loading = messages == null || prepared == null

    DshSheetTitle(stringResource(R.string.sh_title))
    // `.sh-pre`: название, «N сообщений · M шагов · K КБ», начало текста с растворением книзу.
    Column(Modifier.padding(bottom = 4.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.low).padding(horizontal = 14.dp, vertical = 12.dp)) {
        Text(
            title,
            style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.Medium, fontSize = 15.sp, lineHeight = 19.5.sp),
            color = c.ink,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        val meta = buildList {
            add(androidx.compose.ui.res.pluralStringResource(R.plurals.sh_messages, counts.messages, counts.messages))
            if (steps && counts.steps > 0) add(androidx.compose.ui.res.pluralStringResource(R.plurals.sh_steps, counts.steps, counts.steps))
            add(stringResource(R.string.sh_kb, kb))
        }.joinToString(" · ")
        if (!loading) {
            Text(meta, style = TextStyle(fontFamily = DshFonts.body, fontSize = 12.5.sp, lineHeight = 17.sp), color = c.muted, modifier = Modifier.padding(top = 2.dp))
        }
        if (loading || counts.messages == 0) Text(
            stringResource(if (loading) R.string.sh_loading else R.string.sh_empty),
            style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.sp, lineHeight = 18.2.sp), color = c.soft, modifier = Modifier.padding(top = 10.dp),
        ) else Text(
            text.lineSequence().take(8).joinToString("\n"), style = TextStyle(fontFamily = DshFonts.mono, fontSize = 12.sp, lineHeight = 18.sp), color = c.soft,
            maxLines = 6,
            // Растворение книзу — градиентом в цвет подложки: без смешивания слоёв, одинаково на всех версиях Android.
            modifier = Modifier.padding(top = 10.dp).heightIn(max = 108.dp)
                .drawWithContent {
                    drawContent()
                    drawRect(Brush.verticalGradient(0.55f to Color.Transparent, 1f to c.low))
                },
        )
    }
    // `.pr-draft`: вся строка — единый Switch для TalkBack и касаний.
    Row(
        Modifier.padding(top = 8.dp).fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(12.dp))
            .toggleable(value = steps, role = Role.Switch) { next ->
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                steps = next
            }
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.sh_steps_title), style = TextStyle(fontFamily = DshFonts.body, fontSize = 15.sp, lineHeight = 19.5.sp), color = c.ink)
            Text(stringResource(R.string.sh_steps_sub), style = TextStyle(fontFamily = DshFonts.body, fontSize = 12.5.sp, lineHeight = 17.5.sp), color = c.muted, modifier = Modifier.padding(top = 2.dp))
        }
        Box(Modifier.size(width = 46.dp, height = 44.dp), contentAlignment = Alignment.Center) {
            Toggle(on = steps)
        }
    }
    Row(Modifier.padding(start = 4.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(DshGlyphs.Lock, null, tint = c.ok, modifier = Modifier.size(18.dp))
        Text(stringResource(R.string.sh_secrets), style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.sp, lineHeight = 18.2.sp), color = c.soft)
    }
    val copyLabel = stringResource(R.string.sh_copy)
    val shareLabel = stringResource(R.string.sh_go)
    com.dsh.core.designsystem.DshAdaptiveButtonPair(
        firstLabel = copyLabel,
        secondLabel = shareLabel,
        modifier = Modifier.padding(top = 16.dp),
        firstWeight = 1f,
        secondWeight = 1.35f,
        fontSize = 16.sp,
        horizontalPadding = 10.dp,
        spacing = 8.dp,
        first = { mod ->
            KBtn(copyLabel, { onCopy(text) }, mod, kind = BtnKind.Ghost, height = 52.dp, radius = 16.dp, fontSize = 16.sp, enabled = counts.messages > 0, horizontal = 10.dp)
        },
        second = { mod ->
            KBtn(
                shareLabel, { onShare(text, fileName(title)) }, mod, kind = BtnKind.Primary, height = 52.dp, radius = 16.dp, fontSize = 16.sp, horizontal = 10.dp,
                enabled = counts.messages > 0,
            )
        },
    )
}

/** Имя файла: буквы и цифры названия (остальное — «-»), `.md`. */
internal fun fileName(title: String): String {
    val base = title.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), "-").trim('-').take(48).trimEnd('-')
    return base.ifEmpty { "dsh-session" } + ".md"
}
