package com.dsh.feature.chat

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshCodeBlock
import com.dsh.core.designsystem.DshFlatRows
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshRow2
import com.dsh.core.designsystem.DshScreenTitle
import com.dsh.core.designsystem.DshSectionLabel
import com.dsh.core.designsystem.DshSpace
import kotlinx.coroutines.delay
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols

/**
 * Экран опасного подтверждения `09-3` / `09-4` в Дизайн-системе 2.0:
 * что удаляется и сколько, что изменится, команда целиком; внизу «Отклонить» и «Удалить N» (два касания).
 */
@Composable
fun DangerScreen(a: ChatApproval, info: DangerInfo?, session: String?, onBack: () -> Unit, onDecided: (Boolean) -> Unit) {
    val c = Dsh.colors
    val ctx = LocalContext.current
    val haptics = LocalHapticFeedback.current
    BackHandler(onBack = onBack)
    var armed by remember(a.eventId) { mutableStateOf(false) }
    LaunchedEffect(armed) { if (armed) { delay(3_000); armed = false } }
    val targets = remember(a.toolName, a.args) { deletionTargets(a.toolName, a.args) }
    val known = info?.targets.orEmpty()
    val total = known.mapNotNull { it.bytes }.takeIf { it.isNotEmpty() }?.sum()

    // Выносим строки до DshFlatRows (builder не является @Composable)
    val targetEntries = targets.map { p ->
        val t = known.firstOrNull { it.path == p }
        val scope = stringResource(if (t?.outside == true) R.string.ck_outside_project else R.string.ck_in_project)
        val sizeStr = t?.bytes?.let { bytesLabel(it) } ?: "—"
        Triple(p, scope to (t?.outside == true), sizeStr)
    }
    val willDeleteLabel = stringResource(R.string.ck_will_delete)
    val totalStr = total?.let { bytesLabel(it) }
    val freeSpaceLabel = stringResource(R.string.ck_free_space)
    val undoLabel = stringResource(R.string.ck_undo)
    val undoNoLabel = stringResource(R.string.ck_undo_no)
    val freeSpaceAfter = if (info?.freeBytes != null && total != null) {
        val after = info.freeBytes + total
        val gb = 1024.0 * 1024 * 1024
        val before = if (after >= gb) DecimalFormat("0.#", DecimalFormatSymbols.getInstance()).format(info.freeBytes / gb) else bytesLabel(info.freeBytes)
        before to bytesLabel(after)
    } else null

    Column(Modifier.fillMaxSize().background(c.bg)) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(start = 8.dp, end = 12.dp, top = 8.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            ChatIconBtn(DshGlyphs.Left, stringResource(R.string.ck_back), onClick = onBack)
            Column(Modifier.weight(1f).padding(start = 2.dp)) {
                Text(stringResource(R.string.ck_agent_request), style = Dsh.type.topBarTitle, color = c.ink)
                if (!session.isNullOrBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Box(Modifier.size(6.dp).clip(CircleShape).background(c.warn))
                        Text(session, style = Dsh.type.caption, color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState())
                .padding(horizontal = DshSpace.screenMargin, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            DshScreenTitle(title = dangerTitle(a))
            DshNote(
                text = if (a.reason.isNullOrBlank()) stringResource(R.string.chat_approval_no_reason) else a.reason,
                kind = DshNoteKind.Danger,
                icon = DshGlyphs.Trash,
            )
            if (targetEntries.isNotEmpty()) {
                Column {
                    DshSectionLabel(
                        text = stringResource(R.string.ck_what_delete),
                        trailing = if (targetEntries.size > 1) stringResource(R.string.ck_n_paths, targetEntries.size) else null,
                    )
                    Spacer(Modifier.height(4.dp))
                    DshFlatRows(topRule = true, bottomRule = true) {
                        targetEntries.forEach { (path, scopePair, sizeText) ->
                            val (scopeLabel, outside) = scopePair
                            row {
                                DshRow2(
                                    title = path,
                                    subtitle = scopeLabel,
                                    icon = if (outside) DshGlyphs.ShieldAlert else DshGlyphs.Folder,
                                    iconTint = if (outside) c.warn else c.soft,
                                    trailingText = sizeText,
                                    dense = true,
                                )
                            }
                        }
                        if (totalStr != null) {
                            row {
                                DshRow2(
                                    title = willDeleteLabel,
                                    trailingText = totalStr,
                                    trailingColor = c.danger,
                                    dense = true,
                                )
                            }
                        }
                    }
                }
            }
            Column {
                DshSectionLabel(text = stringResource(R.string.ck_what_changes))
                Spacer(Modifier.height(4.dp))
                DshFlatRows(topRule = true, bottomRule = true) {
                    if (freeSpaceAfter != null) {
                        row {
                            DshRow2(
                                title = freeSpaceLabel,
                                icon = DshGlyphs.CircleCheck,
                                iconTint = c.ok,
                                trailing = {
                                    Text(
                                        buildAnnotatedString {
                                            append("${freeSpaceAfter.first} → ")
                                            withStyle(SpanStyle(color = c.ok, fontWeight = FontWeight.SemiBold)) {
                                                append(freeSpaceAfter.second)
                                            }
                                        },
                                        style = Dsh.type.callout,
                                        color = c.soft,
                                    )
                                },
                                dense = true,
                            )
                        }
                    }
                    row {
                        DshRow2(
                            title = undoLabel,
                            icon = DshGlyphs.Redo,
                            iconTint = c.danger,
                            trailingText = undoNoLabel,
                            trailingColor = c.danger,
                            dense = true,
                        )
                    }
                }
            }
            rawApprovalTarget(a.args)?.let { cmd ->
                Column {
                    DshSectionLabel(text = stringResource(R.string.ck_command))
                    Spacer(Modifier.height(6.dp))
                    DshCodeBlock(
                        code = cmd,
                        title = stringResource(R.string.ck_command),
                        language = "sh",
                        onCopy = {
                            val cm = ctx.getSystemService(ClipboardManager::class.java)
                            cm?.setPrimaryClip(ClipData.newPlainText("command", cmd))
                        },
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        Column(
            Modifier.fillMaxWidth().background(c.bg).drawBehind { drawRect(c.line, size = Size(size.width, 1.dp.toPx())) }
                .navigationBarsPadding().padding(horizontal = DshSpace.screenMargin, vertical = 12.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Btn(
                    text = stringResource(R.string.chat_approval_reject),
                    style = BtnStyle.Ghost,
                    modifier = Modifier.weight(1f),
                    height = DshSpace.buttonHeight,
                    radius = DshSpace.buttonRadius,
                    fontSize = 15.5f,
                ) {
                    onDecided(false)
                    a.onReject()
                }
                Btn(
                    text = when {
                        armed -> stringResource(R.string.chat_approval_tap_again)
                        totalStr != null -> stringResource(R.string.ck_delete_size, totalStr)
                        else -> stringResource(R.string.ck_delete)
                    },
                    style = BtnStyle.Danger,
                    modifier = Modifier.weight(1.35f),
                    height = DshSpace.buttonHeight,
                    radius = DshSpace.buttonRadius,
                    fontSize = 15.5f,
                    arm = armed,
                ) {
                    if (!armed) {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        armed = true
                    } else {
                        onDecided(true)
                        a.allowWith(ApprovalGrant.Once)
                    }
                }
            }
            Text(
                stringResource(if (armed) R.string.chat_approval_armed_hint else R.string.ck_no_trash),
                style = Dsh.type.caption,
                color = c.muted,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
        }
    }
}
