package com.dsh.feature.runtime

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.DshSwitch
import com.dsh.core.designsystem.rememberAnimationsReduced

/** Шаг 3: ход установки Linux, этапы и уведомление о готовности. */
@Composable
internal fun LinuxStep(install: LinuxInstall, notify: Boolean, onNotifyChange: (Boolean) -> Unit, dir: Int, onCopyReport: (() -> Unit)? = null) {
    val title = when {
        install.hostFailed -> R.string.ob_env_host_failed
        install.error != null -> R.string.ob_env_failed
        install.done -> R.string.ob_env_done
        else -> R.string.ob_env_title
    }
    StepHead(3, stringResource(title), stringResource(installLead(install)), dir)
    InstallCard(install, Modifier.enter(3, dir), onCopyReport)
    NotifyRow(notify, onNotifyChange, Modifier.enter(4, dir))
}

/**
 * Отдельный экран установки Linux вне первого запуска (переустановка при обновлении):
 * тот же заголовок и блок хода установки, кнопка «Повторить» при ошибке.
 */
@Composable
fun LinuxSetupScreen(
    install: LinuxInstall,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    onCopyReport: (() -> Unit)? = null,
    onCancel: (() -> Unit)? = null,
    cancelLabel: String? = null,
) {
    if (onCancel != null) {
        androidx.activity.compose.BackHandler(onBack = onCancel)
    }
    val c = Dsh.colors
    Column(modifier.fillMaxSize().background(c.bg).statusBarsPadding()) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 22.dp, end = 22.dp, top = 66.dp, bottom = 20.dp),
        ) {
            val title = when {
                install.hostFailed -> R.string.ob_env_host_failed
                install.error != null -> R.string.ob_env_failed
                install.done -> R.string.ob_env_done
                else -> R.string.ob_env_title
            }
            Text(stringResource(title), style = H2, color = c.t1, modifier = Modifier.semantics { heading() })
            Spacer(Modifier.height(8.dp))
            Text(stringResource(installLead(install)), style = Lead, color = c.t2)
            Spacer(Modifier.height(22.dp))
            InstallCard(install, Modifier, onCopyReport)
        }
        Bottom(
            primaryText = stringResource(if (install.error != null) R.string.ob_retry else R.string.ob_installing),
            primaryEnabled = install.error != null,
            onPrimary = onRetry,
            altText = onCancel?.let { cancelLabel ?: stringResource(R.string.ob_skip_linux) },
            onAlt = { onCancel?.invoke() },
        )
    }
}

/** `.ob-inst`: процент, полоса и три этапа. */
@Composable
private fun InstallCard(install: LinuxInstall, modifier: Modifier, onCopyReport: (() -> Unit)? = null) {
    val c = Dsh.colors
    val pct = (install.progress.coerceIn(0f, 1f) * 100).toInt()
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(c.s1)
            .border(1.dp, c.line, RoundedCornerShape(22.dp))
            .padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 8.dp),
    ) {
        val pop = remember { Animatable(1f) }
        LaunchedEffect(install.done) {
            if (install.done) {
                pop.animateTo(1.08f, tween(140))
                pop.animateTo(1f, DshMotion.lively())
            }
        }
        if (install.error != null) {
            InstallError(install, onCopyReport)
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                Text(
                    "$pct%",
                    style = TextStyle(fontFamily = DshFonts.display, fontWeight = FontWeight.SemiBold, fontSize = 40.sp, lineHeight = 44.sp, letterSpacing = (-0.03).em, fontFeatureSettings = "tnum"),
                    color = c.t1,
                    modifier = Modifier.weight(1f).graphicsLayer { scaleX = pop.value; scaleY = pop.value; transformOrigin = TransformOrigin(0f, 0.5f) },
                )
                val eta = when {
                    install.done -> stringResource(R.string.ob_ready)
                    install.etaSeconds == null -> ""
                    install.etaSeconds >= 90 -> stringResource(R.string.ob_eta_min, (install.etaSeconds + 30) / 60)
                    else -> stringResource(R.string.ob_eta_s, maxOf(5, install.etaSeconds))
                }
                Text(eta, style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.5.sp, fontFeatureSettings = "tnum"), color = c.t3, modifier = Modifier.padding(bottom = 8.dp))
            }
            val width by animateFloatAsState(install.progress.coerceIn(0f, 1f), DshMotion.smooth(), label = "ob-bar")
            Box(Modifier.padding(top = 10.dp, bottom = 8.dp).fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(c.s3)) {
                val fill = if (install.done) {
                    Brush.horizontalGradient(listOf(c.ok, c.ok))
                } else {
                    Brush.horizontalGradient(listOf(c.accent, c.accent2))
                }
                Box(Modifier.fillMaxWidth(width.coerceIn(0f, 1f)).height(8.dp).clip(RoundedCornerShape(4.dp)).background(fill))
            }
        }
        Stage(
            label = stringResource(R.string.ob_stage_download),
            state = stageState(0, install),
            note = sizeNote(install),
            first = true,
        )
        Stage(
            label = stringResource(R.string.ob_stage_unpack),
            state = stageState(1, install),
            note = if (install.stage == 1 && !install.done && install.error == null) "${install.unpackPercent}%" else "",
        )
        Stage(
            label = stringResource(R.string.ob_stage_check),
            state = stageState(2, install),
            note = stringResource(R.string.ob_stage_check_note),
        )
    }
}

/** `.ob-err`: значок, «Не удалось …» по этапу, причина простыми словами и «Подробности» с технической причиной. */
@Composable
private fun InstallError(install: LinuxInstall, onCopyReport: (() -> Unit)?) {
    val c = Dsh.colors
    var more by remember { mutableStateOf(false) }
    BackHandler(enabled = more) { more = false }
    Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(34.dp).clip(RoundedCornerShape(11.dp)).background(c.dangerSoft), contentAlignment = Alignment.Center) {
            Icon(DshGlyphs.Alert, null, tint = c.danger, modifier = Modifier.size(18.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(when (install.stage) { 0 -> R.string.ob_err_download; 1 -> R.string.ob_err_unpack; else -> R.string.ob_err_check }),
                style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.SemiBold, fontSize = 15.5.sp, lineHeight = 20.sp),
                color = c.t1,
            )
            Text(install.error.orEmpty(), style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.5.sp, lineHeight = 19.5.sp), color = c.t2, modifier = Modifier.padding(top = 3.dp))
            if (!install.errorDetail.isNullOrBlank()) {
                Text(
                    stringResource(if (more) R.string.ob_less else R.string.ob_more),
                    style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.Medium, fontSize = 13.5.sp),
                    color = c.accent,
                    modifier = Modifier.offset(x = (-10).dp).heightIn(min = 40.dp).clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button) { more = !more }
                        .padding(horizontal = 10.dp).wrapContentHeight(Alignment.CenterVertically),
                )
                if (more) Text(
                    install.errorDetail,
                    style = TextStyle(fontFamily = DshFonts.mono, fontSize = 11.5.sp, lineHeight = 17.sp),
                    color = c.t2,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 170.dp).verticalScroll(rememberScrollState()),
                )
            }
            if (onCopyReport != null) {
                Text(
                    stringResource(R.string.ob_copy_report),
                    style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.Medium, fontSize = 13.5.sp),
                    color = c.accent,
                    modifier = Modifier.offset(x = (-10).dp).heightIn(min = 40.dp).clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button, onClick = onCopyReport)
                        .padding(horizontal = 10.dp).wrapContentHeight(Alignment.CenterVertically),
                )
            }
        }
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
}

private fun installLead(install: LinuxInstall): Int = when {
    install.hostFailed -> R.string.ob_env_host_failed_lead
    install.error != null -> R.string.ob_env_lead_failed
    else -> R.string.ob_env_lead
}

/** `.ob-notif`: строка группы с переключателем. */
@Composable
private fun NotifyRow(notify: Boolean, onNotifyChange: (Boolean) -> Unit, modifier: Modifier) {
    val c = Dsh.colors
    Row(
        modifier
            .padding(top = 12.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(c.s1)
            .border(1.dp, c.line, RoundedCornerShape(18.dp))
            .toggleable(value = notify, role = Role.Switch, onValueChange = onNotifyChange)
            .heightIn(min = 52.dp)
            .padding(start = 14.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(c.s2), contentAlignment = Alignment.Center) {
            Icon(DshGlyphs.Bell, null, tint = c.t2, modifier = Modifier.size(18.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.ob_notify), style = TextStyle(fontFamily = DshFonts.body, fontSize = 15.sp, lineHeight = 19.5.sp), color = c.t1)
            Text(stringResource(R.string.ob_notify_sub), style = TextStyle(fontFamily = DshFonts.body, fontSize = 12.5.sp, lineHeight = 16.sp), color = c.t3)
        }
        DshSwitch(
            checked = notify,
            onCheckedChange = onNotifyChange,
            modifier = Modifier.clearAndSetSemantics {}.focusProperties { canFocus = false },
        )
    }
}

private enum class StageState { WAIT, ACTIVE, DONE, FAILED }

private fun stageState(i: Int, s: LinuxInstall): StageState = when {
    s.done || i < s.stage -> StageState.DONE
    i == s.stage && s.error != null -> StageState.FAILED
    i == s.stage -> StageState.ACTIVE
    else -> StageState.WAIT
}

@Composable
private fun sizeNote(s: LinuxInstall): String {
    val context = LocalContext.current
    if (s.totalBytes <= 0) return if (s.stage == 0 && !s.done && s.error == null) "${s.downloadPercent.coerceIn(0, 100)}%" else ""
    val total = android.text.format.Formatter.formatShortFileSize(context, s.totalBytes)
    return if (s.stage == 0 && !s.done) {
        stringResource(R.string.ob_of, android.text.format.Formatter.formatShortFileSize(context, s.downloadedBytes), total)
    } else total
}

/** `.ob-st`: кружок этапа, название, мелкая подпись справа. */
@Composable
private fun Stage(label: String, state: StageState, note: String, first: Boolean = false) {
    val c = Dsh.colors
    Column {
        if (!first) Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        Row(
            Modifier.fillMaxWidth().padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                when (state) {
                    StageState.WAIT -> Box(Modifier.size(18.dp).border(1.75.dp, c.s3, CircleShape))
                    StageState.ACTIVE -> Spinner(18.dp, 1.75.dp, c.accent)
                    StageState.FAILED -> Box(Modifier.size(18.dp).clip(CircleShape).background(c.dangerFill), contentAlignment = Alignment.Center) {
                        Icon(DshGlyphs.get("x", 3f), null, tint = Color.White, modifier = Modifier.size(11.dp))
                    }
                    StageState.DONE -> Box(Modifier.size(18.dp).clip(CircleShape).background(c.ok), contentAlignment = Alignment.Center) {
                        Icon(DshGlyphs.get("check", 3f), null, tint = if (c.isDark) c.bg else Color.White, modifier = Modifier.size(12.dp))
                    }
                }
            }
            Text(
                label,
                style = TextStyle(fontFamily = DshFonts.body, fontSize = 14.5.sp, lineHeight = 19.sp),
                color = if (state == StageState.WAIT) c.t3 else c.t1,
                modifier = Modifier.weight(1f),
            )
            Text(note, style = TextStyle(fontFamily = DshFonts.body, fontSize = 12.5.sp, fontFeatureSettings = "tnum"), color = c.t3)
        }
    }
}

/** Знак DSH, как `.ob-mark`: плитка 84 с градиентом индиго. */
@Composable
private fun Mark(modifier: Modifier = Modifier) {
    val c = Dsh.colors
    Box(
        modifier
            .shadow(28.dp, RoundedCornerShape(26.dp), ambientColor = c.accent.copy(alpha = 0.4f), spotColor = c.accent.copy(alpha = 0.4f))
            .size(84.dp)
            .clip(RoundedCornerShape(26.dp))
            .background(Brush.linearGradient(listOf(c.accent2, c.accent), start = Offset(0f, 0f), end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)))
            .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.35f), Color.Transparent), endY = 6f), RoundedCornerShape(26.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(DshGlyphs.Dsh, contentDescription = null, tint = c.onAccent, modifier = Modifier.size(40.dp))
    }
}

/**
 * Запуск Host при открытии приложения: знак, «DSH» и строка состояния с кольцом.
 */
@Composable
fun HostStartScreen(
    status: String,
    failed: Boolean = false,
    detail: String? = null,
    logTail: List<String> = emptyList(),
    onRetry: () -> Unit = {},
    onCopyReport: (() -> Unit)? = null,
    onContinue: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val c = Dsh.colors
    if (!failed) {
        val reduced = rememberAnimationsReduced()
        val p = remember(reduced) { Animatable(if (reduced) 1f else 0f) }
        LaunchedEffect(reduced) { if (!reduced) p.animateTo(1f, DshMotion.smooth()) }
        Column(
            modifier.fillMaxSize().background(c.bg).statusBarsPadding().navigationBarsPadding().padding(horizontal = 22.dp)
                .graphicsLayer { alpha = p.value; scaleX = 0.96f + 0.04f * p.value; scaleY = 0.96f + 0.04f * p.value },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Mark()
            Spacer(Modifier.height(22.dp))
            Text("DSH", style = H1, color = c.t1, modifier = Modifier.semantics { heading() })
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Spinner(15.dp, 2.dp, c.accent)
                Text(status, style = TextStyle(fontFamily = DshFonts.body, fontSize = 15.sp, lineHeight = 20.sp), color = c.t2, textAlign = TextAlign.Center)
            }
        }
        return
    }
    Column(modifier.fillMaxSize().background(c.bg).statusBarsPadding()) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 22.dp, end = 22.dp, top = 66.dp, bottom = 20.dp),
        ) {
            Text(stringResource(R.string.st_failed_title), style = H2, color = c.t1, modifier = Modifier.semantics { heading() })
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.st_failed_lead), style = Lead, color = c.t2)
            if (!detail.isNullOrBlank()) {
                Spacer(Modifier.height(14.dp))
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.dangerSoft).padding(horizontal = 13.dp, vertical = 11.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(DshGlyphs.Alert, null, tint = c.danger, modifier = Modifier.padding(top = 2.dp).size(15.dp))
                    Text(detail, style = Small, color = c.danger)
                }
            }
            val lines = logTail.takeLast(12)
            if (lines.isNotEmpty() || onCopyReport != null) {
                Spacer(Modifier.height(18.dp))
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(c.s1).border(1.dp, c.line, RoundedCornerShape(22.dp))
                        .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 14.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.st_log), style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.Medium, fontSize = 13.5.sp), color = c.t2, modifier = Modifier.weight(1f))
                        if (onCopyReport != null) {
                            val desc = stringResource(R.string.st_copy)
                            Box(
                                Modifier.size(40.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onCopyReport).semantics { contentDescription = desc },
                                contentAlignment = Alignment.Center,
                            ) { Icon(DshGlyphs.Copy, null, tint = c.t2, modifier = Modifier.size(18.dp)) }
                        }
                    }
                    lines.forEach { line ->
                        Text(
                            line,
                            style = TextStyle(fontFamily = DshFonts.mono, fontSize = 11.5.sp, lineHeight = 17.sp),
                            color = c.t2,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(end = 10.dp),
                        )
                    }
                }
            }
        }
        Bottom(
            primaryText = stringResource(R.string.ob_retry),
            primaryEnabled = true,
            onPrimary = onRetry,
            altText = onContinue?.let { stringResource(R.string.st_open_anyway) },
            onAlt = { onContinue?.invoke() },
        )
    }
}

/**
 * Доступ ко всем файлам пропал (выключен в системе): тот же выбор, что на шаге
 * «Где хранить проекты» — снова дать доступ или перейти в приватную папку DSH.
 */
@Composable
fun StorageAccessScreen(
    onAllow: () -> Unit,
    onPrivate: () -> Unit,
    modifier: Modifier = Modifier,
    onCancel: (() -> Unit)? = null,
    cancelLabel: String? = null,
) {
    if (onCancel != null) {
        androidx.activity.compose.BackHandler(onBack = onCancel)
    }
    val c = Dsh.colors
    var shared by rememberSaveable { mutableStateOf(true) }
    Column(modifier.fillMaxSize().background(c.bg).statusBarsPadding()) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 22.dp, end = 22.dp, top = 66.dp, bottom = 20.dp),
        ) {
            Text(stringResource(R.string.ob_ws_title), style = H2, color = c.t1, modifier = Modifier.semantics { heading() })
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.st_access_lead), style = Lead, color = c.t2)
            Spacer(Modifier.height(22.dp))
            WorkspaceOptions(shared, { shared = it }, granted = false, dir = 1)
        }
        Bottom(
            primaryText = stringResource(if (shared) R.string.ob_allow else R.string.ob_continue),
            primaryEnabled = true,
            onPrimary = { if (shared) onAllow() else onPrivate() },
            altText = onCancel?.let { cancelLabel ?: stringResource(R.string.ob_skip_linux) },
            onAlt = { onCancel?.invoke() },
        )
    }
}
