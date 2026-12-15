package com.dsh.feature.runtime

import android.os.StatFs
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshFlatRows
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshHeroHeading
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshProgressBar
import com.dsh.core.designsystem.DshRow2
import com.dsh.core.designsystem.DshScreenTitle
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshSwitch
import com.dsh.core.designsystem.DshTopBar2
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Шаг 3 (`02-4` Установка, `44-4` Готовность, `03-2`/`03-3` Ошибка). */
@Composable
internal fun LinuxStep(
    install: LinuxInstall,
    notify: Boolean,
    onNotifyChange: (Boolean) -> Unit,
    @Suppress("UNUSED_PARAMETER") dir: Int,
    onCopyReport: (() -> Unit)? = null,
) {
    val c = Dsh.colors
    if (install.done && install.error == null) {
        Spacer(Modifier.height(16.dp))
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            OrbitalProgressArt(size = 180.dp, tint = c.ok)
            DshCircleBadge(size = 52.dp, bg = c.greenSoft, ink = c.ok) {
                Icon(DshGlyphs.CircleCheck, contentDescription = null, modifier = Modifier.size(26.dp))
            }
        }
        DshHeroHeading(
            primaryLine = stringResource(R.string.ob_env_done),
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = stringResource(R.string.ob_ready_lead),
            style = Dsh.type.body,
            color = c.soft,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        return
    }

    InstallBody(install = install, onCopyReport = onCopyReport)
    NotifyRow(notify = notify, onNotifyChange = onNotifyChange)
}

/** Отдельный экран установки Linux вне первого запуска (`02-4` / `03-2` / `03-3`). */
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
        BackHandler(onBack = onCancel)
    }
    val c = Dsh.colors
    Column(modifier = modifier.fillMaxSize().background(c.bg)) {
        DshTopBar2(title = stringResource(R.string.st_setup_bar))
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DshSpace.screenMargin, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            InstallBody(install = install, onCopyReport = onCopyReport)
        }
        Bottom(
            primaryText = stringResource(if (install.error != null) R.string.ob_retry else R.string.ob_installing),
            primaryEnabled = install.error != null,
            onPrimary = onRetry,
            altText = onCancel?.let { cancelLabel ?: stringResource(R.string.ob_skip_linux) },
            onAlt = { onCancel?.invoke() },
            primaryIcon = if (install.error != null) DshGlyphs.Refresh else null,
        )
    }
}

@Composable
private fun InstallBody(install: LinuxInstall, onCopyReport: (() -> Unit)?) {
    val c = Dsh.colors
    val titleRes = when {
        install.hostFailed -> R.string.ob_env_host_failed
        install.error != null -> R.string.ob_env_failed
        install.done -> R.string.ob_env_done
        else -> R.string.ob_env_title
    }
    DshScreenTitle(
        title = stringResource(titleRes),
        subtitle = stringResource(installLead(install)),
    )
    if (install.error != null) {
        InstallError(install = install, onCopyReport = onCopyReport)
    } else {
        val pct = (install.progress.coerceIn(0f, 1f) * 100).toInt()
        val eta = when {
            install.done -> stringResource(R.string.ob_ready)
            install.etaSeconds == null -> ""
            install.etaSeconds >= 90 -> stringResource(R.string.ob_eta_min, (install.etaSeconds + 30) / 60)
            else -> stringResource(R.string.ob_eta_s, maxOf(5, install.etaSeconds))
        }
        Box(
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            OrbitalProgressArt(size = 176.dp, tint = c.accent)
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "$pct%",
                    style = Dsh.type.bigNumber.copy(fontFeatureSettings = "tnum"),
                    color = c.ink,
                )
                if (eta.isNotEmpty()) {
                    Text(
                        text = eta,
                        style = Dsh.type.footnote.copy(fontFeatureSettings = "tnum"),
                        color = c.muted,
                    )
                }
            }
        }
    }

    DshFlatRows {
        row {
            StageRow(
                label = stringResource(R.string.ob_stage_download),
                state = stageState(0, install),
                note = sizeNote(install),
            )
        }
        row {
            StageRow(
                label = stringResource(R.string.ob_stage_unpack),
                state = stageState(1, install),
                note = if (install.stage == 1 && !install.done && install.error == null) "${install.unpackPercent}%" else "",
            )
        }
        row {
            StageRow(
                label = stringResource(R.string.ob_stage_check),
                state = stageState(2, install),
                note = stringResource(R.string.ob_stage_check_note),
            )
        }
    }
}

@Composable
private fun InstallError(install: LinuxInstall, onCopyReport: (() -> Unit)?) {
    val c = Dsh.colors
    val context = LocalContext.current
    var more by remember { mutableStateOf(false) }
    BackHandler(enabled = more) { more = false }

    val errText = install.error.orEmpty()
    val isSpaceError = errText.contains("space", ignoreCase = true) ||
        errText.contains("места", ignoreCase = true)
    if (isSpaceError) {
        val storagePair by produceState<Pair<Long, Long>?>(null, context) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    val fs = StatFs(context.filesDir.absolutePath)
                    fs.availableBytes to fs.totalBytes
                }.getOrNull()
            }
        }
        storagePair?.let { (avail, total) ->
            val usedFraction = if (total > 0L) ((total - avail).toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0.95f
            val usedPct = (usedFraction * 100).toInt()
            DshBox {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.ob_storage_used_title), style = Dsh.type.rowTitle, color = c.ink)
                    Text("$usedPct%", style = Dsh.type.footnote, color = c.muted)
                }
                DshProgressBar(progress = usedFraction, color = c.danger)
                Text(
                    text = stringResource(
                        R.string.ob_storage_free_of,
                        Formatter.formatShortFileSize(context, avail),
                        Formatter.formatShortFileSize(context, total),
                    ),
                    style = Dsh.type.footnote,
                    color = c.muted,
                )
            }
        }
    }

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        DshNote(text = errText, kind = DshNoteKind.Danger)

        if (!install.errorDetail.isNullOrBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = DshSpace.touch)
                    .clip(RoundedCornerShape(DshSpace.chipRadius))
                    .clickable(role = Role.Button) { more = !more }
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = stringResource(if (more) R.string.ob_less else R.string.ob_more),
                    style = Dsh.type.callout.copy(fontWeight = FontWeight.Medium),
                    color = c.accent,
                )
                Icon(
                    imageVector = if (more) DshGlyphs.ChevronUp else DshGlyphs.Chev,
                    contentDescription = null,
                    tint = c.accent,
                    modifier = Modifier.size(16.dp),
                )
            }
            if (more) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(DshSpace.buttonRadius))
                        .background(c.codeBlockBg)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = install.errorDetail,
                        style = Dsh.type.code.copy(fontSize = 11.5.sp, lineHeight = 16.sp),
                        color = c.codeInk,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 128.dp)
                            .verticalScroll(rememberScrollState()),
                    )
                }
            }
        }

        if (onCopyReport != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = DshSpace.touch)
                    .clip(RoundedCornerShape(DshSpace.chipRadius))
                    .clickable(role = Role.Button, onClick = onCopyReport)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(DshGlyphs.Copy, contentDescription = null, tint = c.accent, modifier = Modifier.size(17.dp))
                Text(
                    text = stringResource(R.string.ob_copy_report),
                    style = Dsh.type.callout.copy(fontWeight = FontWeight.Medium),
                    color = c.accent,
                )
            }
        }
    }
}

private fun installLead(install: LinuxInstall): Int = when {
    install.hostFailed -> R.string.ob_env_host_failed_lead
    install.error != null -> R.string.ob_env_lead_failed
    else -> R.string.ob_env_lead
}

@Composable
private fun NotifyRow(notify: Boolean, onNotifyChange: (Boolean) -> Unit) {
    DshFlatRows(topRule = true) {
        row {
            DshRow2(
                title = stringResource(R.string.ob_notify),
                subtitle = stringResource(R.string.ob_notify_sub),
                icon = DshGlyphs.Bell,
                modifier = Modifier.toggleable(value = notify, role = Role.Switch, onValueChange = onNotifyChange),
                trailing = {
                    DshSwitch(
                        checked = notify,
                        onCheckedChange = onNotifyChange,
                        modifier = Modifier.clearAndSetSemantics {}.focusProperties { canFocus = false },
                    )
                },
            )
        }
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
    val total = Formatter.formatShortFileSize(context, s.totalBytes)
    return if (s.stage == 0 && !s.done) {
        stringResource(R.string.ob_of, Formatter.formatShortFileSize(context, s.downloadedBytes), total)
    } else total
}

@Composable
private fun StageRow(label: String, state: StageState, note: String) {
    val c = Dsh.colors
    val trailingLabel = note.ifBlank {
        when (state) {
            StageState.DONE -> stringResource(R.string.ob_stage_done)
            StageState.FAILED -> stringResource(R.string.ob_stage_error)
            StageState.WAIT -> stringResource(R.string.ob_stage_waiting)
            StageState.ACTIVE -> ""
        }
    }
    DshRow2(
        title = label,
        dense = true,
        leading = {
            when (state) {
                StageState.WAIT -> Icon(DshGlyphs.Clock, contentDescription = null, tint = c.muted, modifier = Modifier.size(19.dp))
                StageState.ACTIVE -> Spinner(19.dp, 2.dp, c.accent)
                StageState.FAILED -> Icon(DshGlyphs.CircleX, contentDescription = null, tint = c.danger, modifier = Modifier.size(19.dp))
                StageState.DONE -> Icon(DshGlyphs.CircleCheck, contentDescription = null, tint = c.ok, modifier = Modifier.size(19.dp))
            }
        },
        trailingText = trailingLabel.ifBlank { null },
        trailingColor = when (state) {
            StageState.FAILED -> c.danger
            StageState.DONE -> c.ok
            else -> c.muted
        },
    )
}
