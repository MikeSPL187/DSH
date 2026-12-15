package com.dsh.feature.chat

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.DiffHighlight
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshSpinner
import com.dsh.core.designsystem.pressScale
import com.dsh.core.designsystem.rememberAnimationsReduced
import com.dsh.core.protocol.parseHostJson
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols

/** Один путь из запроса на удаление: размер, если удалось посчитать; вне ли он проекта. */
data class DangerTarget(val path: String, val bytes: Long?, val outside: Boolean)

/** Что известно о последствиях удаления на этом телефоне. */
data class DangerInfo(val targets: List<DangerTarget>, val freeBytes: Long?)

/** Гранулярный выбор области одобрения (уровень Claude Code / Codex). */
sealed interface ApprovalGrant {
    data object Once : ApprovalGrant
    data object Session : ApprovalGrant
    data class ProjectPrefix(val prefix: String) : ApprovalGrant
}

/**
 * Запрос агента на действие (`approval/request`).
 */
data class ChatApproval(
    val eventId: String,
    val toolName: String,
    val reason: String?,
    val args: String?,
    val callId: String?,
    val onAllow: (always: Boolean) -> Unit = {},
    val onReject: () -> Unit,
    val inspect: (suspend (List<String>) -> DangerInfo)? = null,
    val hostId: String = "local-host",
    val agentId: String? = null,
    val projectKey: String? = null,
    val suggestedPrefix: String? = safeCommandPrefix(toolName, args),
    val onAllowGrant: ((ApprovalGrant) -> Unit)? = null,
) {
    val tier: ApprovalTier get() = approvalTier(toolName, args)

    fun allowWith(grant: ApprovalGrant) {
        val handler = onAllowGrant
        if (handler != null) handler(grant)
        else onAllow(grant !is ApprovalGrant.Once)
    }
}

/** Размер по-человечески: «312 МБ», «1,4 ГБ». */
@Composable
internal fun bytesLabel(bytes: Long): String {
    val kb = 1024.0
    val f = DecimalFormat("0.#", DecimalFormatSymbols.getInstance())
    return when {
        bytes >= kb * kb * kb -> stringResource(R.string.ck_gb, f.format(bytes / (kb * kb * kb)))
        bytes >= kb * kb -> stringResource(R.string.ck_mb, DecimalFormat("0", DecimalFormatSymbols.getInstance()).format(bytes / (kb * kb)))
        bytes >= kb -> stringResource(R.string.ck_kb, DecimalFormat("0").format(bytes / kb))
        else -> stringResource(R.string.ck_b, bytes)
    }
}

/**
 * Одобрение правки / команды `09-1` / `09-2` в Дизайн-системе 2.0.
 */
@Composable
fun ApproveCard(a: ChatApproval, onDecided: (Boolean) -> Unit) {
    val c = Dsh.colors
    var grant by remember(a.eventId) { mutableStateOf<ApprovalGrant>(ApprovalGrant.Once) }
    val shape = RoundedCornerShape(DshSpace.cardRadius)
    Column(
        Modifier.fillMaxWidth()
            .clip(shape).background(c.bg).border(1.dp, c.line, shape).padding(16.dp),
    ) {
        val shell = isShellTool(a.toolName)
        Tier(stringResource(if (shell) R.string.ck_tier_cmd else R.string.ck_tier_file), DshGlyphs.Shield)
        Text(ckToolTitle(a.toolName), style = Dsh.type.topBarTitle, color = c.ink, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
        Text(
            if (a.reason.isNullOrBlank()) stringResource(R.string.chat_approval_no_reason) else a.reason,
            style = Dsh.type.callout, color = c.soft, modifier = Modifier.padding(bottom = 12.dp),
        )
        ApprovalDiff(a.toolName, a.args)
        if (a.tier == ApprovalTier.WRITE) {
            val prefix = a.suggestedPrefix?.takeIf { !a.projectKey.isNullOrBlank() }
            Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                GrantOptionRow(
                    label = stringResource(R.string.ck_grant_once),
                    selected = grant is ApprovalGrant.Once,
                    onClick = { grant = ApprovalGrant.Once },
                )
                if (!shell) {
                    GrantOptionRow(
                        label = stringResource(R.string.ck_grant_session),
                        selected = grant is ApprovalGrant.Session,
                        onClick = { grant = ApprovalGrant.Session },
                    )
                }
                if (prefix != null) {
                    GrantOptionRow(
                        label = stringResource(R.string.ck_grant_project_prefix, prefix),
                        selected = grant is ApprovalGrant.ProjectPrefix,
                        onClick = { grant = ApprovalGrant.ProjectPrefix(prefix) },
                    )
                }
            }
        }
        Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn(stringResource(R.string.chat_approval_reject), BtnStyle.Ghost, Modifier.weight(1f)) { onDecided(false); a.onReject() }
            Btn(stringResource(R.string.chat_approval_allow_once), BtnStyle.Primary, Modifier.weight(1f)) { onDecided(true); a.allowWith(grant) }
        }
    }
}

@Composable
private fun GrantOptionRow(label: String, selected: Boolean, onClick: () -> Unit) {
    val c = Dsh.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 42.dp).clip(RoundedCornerShape(DshSpace.chipRadius))
            .background(if (selected) c.blueSoft else c.low)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .semantics { toggleableState = if (selected) ToggleableState.On else ToggleableState.Off }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier.size(16.dp).clip(CircleShape)
                .border(1.5.dp, if (selected) c.accent else c.muted, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) Box(Modifier.size(8.dp).clip(CircleShape).background(c.accent))
        }
        Text(label, style = Dsh.type.footnote.copy(fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal), color = if (selected) c.ink else c.soft)
    }
}

/** Раскрываемая правка построчно с intra-line LCS подсветкой; команда — в тёмном блоке `.code` 2.0. */
@Composable
private fun ApprovalDiff(toolName: String, args: String?) {
    val c = Dsh.colors
    val obj = remember(args) {
        runCatching { Json.parseHostJson(args.orEmpty()) as? JsonObject }.getOrNull()
    }
    fun str(key: String) = (obj?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    val path = str("file_path")?.ifBlank { null } ?: str("path")?.ifBlank { null }
    val old = str("old_string").orEmpty()
    val new = str("new_string")?.ifBlank { null } ?: str("content").orEmpty()
    val command = str("command")?.ifBlank { null }
        ?: str("cmd")?.ifBlank { null }
        ?: str("script")?.ifBlank { null }
    val patch = str("patch")?.ifBlank { null } ?: str("diff")?.ifBlank { null }
    var expanded by remember(args) { mutableStateOf(false) }
    val shape = RoundedCornerShape(DshSpace.buttonRadius)

    val rawBlock = when {
        command != null -> command
        patch != null -> patch
        old.isEmpty() && new.isEmpty() && !args.isNullOrBlank() -> args.trim()
        else -> null
    }
    if (rawBlock != null) {
        val blockLines = remember(rawBlock) { rawBlock.lines() }
        val canExpandBlock = blockLines.size > 6
        Column(Modifier.fillMaxWidth().clip(shape).background(c.codeBlockBg)) {
            if (path != null || command == null) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(path ?: toolName, style = Dsh.type.sectionLabel, color = c.codeMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Text(
                text = if (expanded) rawBlock else blockLines.take(6).joinToString("\n"),
                style = ckMono(12.5.sp, 20.sp),
                color = c.codeInk,
                maxLines = if (expanded) 120 else 6,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            )
            if (canExpandBlock) {
                val hiddenBlock = (blockLines.size - 6).coerceAtLeast(1)
                val toggleDesc = if (expanded) stringResource(R.string.ck_diff_collapse) else pluralStringResource(R.plurals.ck_diff_expand_more, hiddenBlock, hiddenBlock)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 40.dp)
                        .background(c.codeInk.copy(alpha = 0.06f))
                        .clickable(role = Role.Button) { expanded = !expanded }
                        .semantics { contentDescription = toggleDesc }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = if (expanded) "▲ ${blockLines.size}" else "▼ +$hiddenBlock",
                        style = ckBody(12.5.sp, 16.sp, FontWeight.Medium),
                        color = c.codeKeyword,
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
            }
        }
        return
    }

    val allDels = remember(old) { if (old.isEmpty()) emptyList() else old.lines() }
    val allAdds = remember(new) { if (new.isEmpty()) emptyList() else new.lines() }
    val delLimit = if (expanded) 120 else 6
    val addLimit = if (expanded) 120 else if (old.isEmpty()) 8 else 6
    val dels = allDels.take(delLimit)
    val adds = allAdds.take(addLimit)
    val canExpand = allDels.size > 6 || allAdds.size > (if (old.isEmpty()) 8 else 6)
    val pairedRanges = remember(dels, adds) {
        val combined = dels.map { '-' to it } + adds.map { '+' to it }
        DiffHighlight.pairAdjacentLines(combined)
    }
    Column(Modifier.fillMaxWidth().clip(shape).border(1.dp, c.line, shape)) {
        Row(
            Modifier.fillMaxWidth().background(c.low).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(path ?: toolName, style = ckMono(12.sp, 18.sp), color = c.soft, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (allAdds.isNotEmpty() || allDels.isNotEmpty()) {
                Text("+${allAdds.size} −${allDels.size}", style = ckMono(11.5.sp, 16.sp), color = c.muted)
            }
        }
        dels.forEachIndexed { idx, line ->
            val annotated = DiffHighlight.renderLine(
                line = line,
                changedRanges = pairedRanges[idx].orEmpty(),
                baseColor = c.danger,
                highlightBg = c.danger.copy(alpha = 0.22f),
                prefix = "− ",
            )
            Text(
                text = annotated,
                style = ckMono(12.sp, 20.sp),
                maxLines = if (expanded) Int.MAX_VALUE else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().background(c.redSoft).padding(horizontal = 10.dp),
            )
        }
        adds.forEachIndexed { idx, line ->
            val annotated = DiffHighlight.renderLine(
                line = line,
                changedRanges = pairedRanges[dels.size + idx].orEmpty(),
                baseColor = c.ok,
                highlightBg = c.ok.copy(alpha = 0.22f),
                prefix = "+ ",
            )
            Text(
                text = annotated,
                style = ckMono(12.sp, 20.sp),
                maxLines = if (expanded) Int.MAX_VALUE else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().background(c.greenSoft).padding(horizontal = 10.dp),
            )
        }
        if (canExpand) {
            val hidden = (allDels.size - dels.size).coerceAtLeast(0) + (allAdds.size - adds.size).coerceAtLeast(0)
            val toggleDesc = if (expanded) stringResource(R.string.ck_diff_collapse) else pluralStringResource(R.plurals.ck_diff_expand_more, hidden.coerceAtLeast(1), hidden.coerceAtLeast(1))
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 40.dp)
                    .background(c.low)
                    .clickable(role = Role.Button) { expanded = !expanded }
                    .semantics { contentDescription = toggleDesc }
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = if (expanded) "▲" else "▼ +$hidden",
                    style = ckBody(12.5.sp, 16.sp, FontWeight.Medium),
                    color = c.accent,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
        }
    }
}

/** Тумблер `.switch` 2.0 (`42 × 25`, кобальт `#1D4BFA` / `line`) для декоративных строк с кликом на всей строке. */
@Composable
internal fun Toggle(on: Boolean) {
    val c = Dsh.colors
    val reduced = rememberAnimationsReduced()
    val bg by animateColorAsState(if (on) c.primaryBtn else c.line, DshMotion.swapSpec(reduced), label = "tg")
    val x by animateFloatAsState(if (on) 17f else 0f, DshMotion.swapSpec(reduced), label = "tgx")
    Box(Modifier.size(width = 42.dp, height = 25.dp).clip(CircleShape).background(bg)) {
        Box(
            Modifier.offset(x = (3f + x).dp, y = 3.dp).size(19.dp)
                .shadow(1.dp, CircleShape).clip(CircleShape).background(Color.White),
        )
    }
}

internal enum class BtnStyle { Ghost, Primary, Danger }

/** Кнопка `.btn` DS 2.0 (поддерживает 2-tap пульсацию `arm = true` для опасных действий). */
@Composable
internal fun Btn(
    text: String,
    style: BtnStyle,
    modifier: Modifier = Modifier,
    height: Dp = 46.dp,
    radius: Dp = DshSpace.buttonRadius,
    fontSize: Float = 15f,
    ink: Color? = null,
    arm: Boolean = false,
    enabled: Boolean = true,
    busy: Boolean = false,
    onClick: () -> Unit,
) {
    val c = Dsh.colors
    val ia = remember { MutableInteractionSource() }
    val reduced = rememberAnimationsReduced()
    val active = enabled && !busy
    val (bg, fg) = when (style) {
        BtnStyle.Ghost -> c.low to c.ink
        BtnStyle.Primary -> c.primaryBtn to Color.White
        BtnStyle.Danger -> c.dangerBtn to Color.White
    }
    val pulse = if (arm && active && !reduced) {
        val t = rememberInfiniteTransition(label = "arm")
        t.animateFloat(0f, 1f, infiniteRepeatable(tween(500), RepeatMode.Reverse), label = "p").value
    } else 0f
    Box(
        modifier.height(height)
            .then(if (active) Modifier.pressScale(ia, 0.96f) else Modifier)
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .drawBehind {
                if (arm && active && pulse > 0f) {
                    drawRoundRect(
                        c.danger.copy(alpha = 0.22f * pulse),
                        topLeft = Offset(-5.dp.toPx() * pulse, -5.dp.toPx() * pulse),
                        size = Size(size.width + 10.dp.toPx() * pulse, size.height + 10.dp.toPx() * pulse),
                        cornerRadius = CornerRadius((radius + 5.dp * pulse).toPx()),
                    )
                }
            }
            .clip(RoundedCornerShape(radius)).background(bg)
            .clickable(ia, ripple(), enabled = active, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (busy) DshSpinner(ink ?: fg, size = 16.dp, stroke = 2.dp)
            Text(text, style = ckBody(fontSize.sp, (fontSize * 1.25f).sp, FontWeight.Medium), color = ink ?: fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Карточка опасного шага `.ask` DS 2.0: что удаляется, размер и «ждёт вашего решения». */
@Composable
fun DangerAskCard(a: ChatApproval, info: DangerInfo?, onOpen: () -> Unit) {
    val c = Dsh.colors
    val ia = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(DshSpace.cardRadius)
    val total = info?.targets?.mapNotNull { it.bytes }?.takeIf { it.isNotEmpty() }?.sum()
    Row(
        Modifier.fillMaxWidth().pressScale(ia, 0.98f).clip(shape).background(c.redSoft)
            .clickable(ia, ripple(), role = Role.Button, onClick = onOpen).padding(horizontal = 14.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(DshGlyphs.Trash, null, tint = c.danger, modifier = Modifier.size(21.dp))
        Column(Modifier.weight(1f)) {
            Text(dangerTitle(a), style = Dsh.type.rowTitle, color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(total?.let { bytesLabel(it) }, stringResource(R.string.ck_waits_decision)).joinToString(" · "),
                style = Dsh.type.footnote, color = c.danger,
            )
        }
        Icon(DshGlyphs.Right, null, tint = c.danger, modifier = Modifier.size(18.dp))
    }
}

/** «Удалить build/ и ещё 1» — из путей команды; иначе — что делает инструмент. */
@Composable
internal fun dangerTitle(a: ChatApproval): String {
    val targets = remember(a.toolName, a.args) { deletionTargets(a.toolName, a.args) }
    return when {
        targets.size == 1 -> stringResource(R.string.ck_delete_one, targets[0])
        targets.size > 1 -> stringResource(R.string.ck_delete_many, targets[0], targets.size - 1)
        else -> ckToolTitle(a.toolName)
    }
}

/** Итог решения `.result` под шагом. */
@Composable
fun DecisionResult(allowed: Boolean, destructive: Boolean) {
    val c = Dsh.colors
    Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(if (allowed) DshGlyphs.Check else DshGlyphs.X, null, tint = if (allowed) c.ok else c.muted, modifier = Modifier.size(15.dp))
        Text(
            stringResource(
                when {
                    allowed -> R.string.ck_you_allowed
                    destructive -> R.string.ck_you_rejected_delete
                    else -> R.string.ck_you_rejected
                },
            ),
            style = Dsh.type.callout, color = if (allowed) c.ok else c.muted,
        )
    }
}

/**
 * Панель решения `.decide` DS 2.0 вместо поля ввода: «Ждёт вашего решения · удаление · 1,4 ГБ»,
 * «Отклонить» и «Удалить» — второе касание в течение 3 с подтверждает.
 */
@Composable
fun DecidePanel(a: ChatApproval, info: DangerInfo?, onDecided: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val c = Dsh.colors
    val haptics = LocalHapticFeedback.current
    var armed by remember(a.eventId) { mutableStateOf(false) }
    LaunchedEffect(armed) { if (armed) { delay(3_000); armed = false } }
    val shape = RoundedCornerShape(DshSpace.composerRadius)
    val total = info?.targets?.mapNotNull { it.bytes }?.takeIf { it.isNotEmpty() }?.sum()
    Column(
        modifier.fillMaxWidth().floatShadow(shape, c.isDark).clip(shape).background(c.bg)
            .border(1.dp, c.line, shape).padding(horizontal = 12.dp, vertical = 12.dp),
    ) {
        Row(Modifier.padding(start = 4.dp, end = 4.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(8.dp)) { Pulse(c.warn) }
            Text(stringResource(R.string.ck_waits_decision_title), style = Dsh.type.callout.copy(fontWeight = FontWeight.Medium), color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(listOfNotNull(stringResource(R.string.ck_deletion), total?.let { bytesLabel(it) }).joinToString(" · "), style = Dsh.type.footnote, color = c.muted, maxLines = 1, softWrap = false)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn(stringResource(R.string.chat_approval_reject), BtnStyle.Ghost, Modifier.weight(1f), height = 46.dp, radius = DshSpace.buttonRadius, fontSize = 14.5f) { onDecided(false); a.onReject() }
            Btn(
                stringResource(if (armed) R.string.chat_approval_tap_again else R.string.ck_delete),
                BtnStyle.Danger,
                Modifier.weight(1f),
                height = 46.dp,
                radius = DshSpace.buttonRadius,
                fontSize = 14.5f,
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
            stringResource(if (armed) R.string.chat_approval_armed_hint else R.string.ck_two_taps),
            style = Dsh.type.caption, color = c.muted, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 7.dp),
        )
    }
}
