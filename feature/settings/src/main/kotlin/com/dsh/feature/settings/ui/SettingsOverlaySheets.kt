package com.dsh.feature.settings.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTag
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.FsEmpty
import com.dsh.core.designsystem.kit.GLabel
import com.dsh.core.designsystem.kit.Gl
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.designsystem.kit.SheetTitle
import com.dsh.core.designsystem.kit.StRow
import com.dsh.core.designsystem.kit.ToastState
import com.dsh.core.designsystem.kit.mono
import com.dsh.core.model.runSuspendCatching
import com.dsh.feature.settings.R
import kotlinx.coroutines.launch

internal const val HOST_STOP_SHEET = "host_stop"
internal const val A11Y_SHORTCUTS_SHEET = "a11y_shortcuts"
internal const val TOOL_LOG_SHEET = "tool_log"

/**
 * Лист подтверждения остановки Host (`50-4`):
 * предупреждает о паузе инструментов/автоматизаций, перечисляет активные `runningHostJobs`,
 * кнопка «Остановить» (`DshButtonKind.Danger`) вызывает `actions.setHostRunning(false)`.
 */
@Composable
internal fun HostStopConfirmSheet(
    ui: SettingsUi,
    a: SettingsActions,
    toast: ToastState,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var stopping by remember { mutableStateOf(false) }
    val msgStopped = stringResource(R.string.st_host_stopped_toast)
    val msgFailed = stringResource(R.string.st_host_failed)

    SheetTitle(stringResource(R.string.st_host_stop_title))
    DshNote(
        text = stringResource(R.string.st_host_stop_desc),
        kind = DshNoteKind.Danger,
    )
    if (ui.runningHostJobs.isNotEmpty()) {
        GLabel(stringResource(R.string.st_host_stop_jobs_label), top = 12.dp)
        DshBox(padding = 12.dp) {
            ui.runningHostJobs.forEach { job ->
                StRow(
                    title = job.title,
                    icon = DshGlyphs.Activity,
                    sub = job.subtitle.ifBlank { null },
                )
            }
        }
    }
    if (ui.automationsOn > 0) {
        Spacer(Modifier.height(10.dp))
        DshNote(
            text = stringResource(R.string.st_host_stop_auto_warn, ui.automationsOn),
            kind = DshNoteKind.Warn,
        )
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        KBtn(
            text = stringResource(R.string.st_cancel),
            onClick = onClose,
            modifier = Modifier.weight(1f),
            enabled = !stopping,
        )
        DshButton(
            text = stringResource(R.string.st_host_stop_confirm),
            onClick = {
                if (stopping) return@DshButton
                stopping = true
                scope.launch {
                    val ok = try {
                        runSuspendCatching { a.setHostRunning(false) }.getOrDefault(false)
                    } finally {
                        stopping = false
                    }
                    toast.show(if (ok) msgStopped else msgFailed)
                    if (ok) onClose()
                }
            },
            modifier = Modifier.weight(1f),
            kind = DshButtonKind.Danger,
            enabled = !stopping,
            busy = stopping,
        )
    }
}

/** Шпаргалка навигации с физической клавиатуры (`69-4`). */
@Composable
internal fun KeyboardShortcutsSheet(onClose: () -> Unit) {
    val c = Dsh.colors
    val rows = listOf(
        "Tab / Shift+Tab" to R.string.st_a11y_kb_tab,
        "Enter" to R.string.st_a11y_kb_enter,
        "Esc" to R.string.st_a11y_kb_esc,
        "Ctrl + K" to R.string.st_a11y_kb_palette,
        "Ctrl + N" to R.string.st_a11y_kb_new_chat,
        "Ctrl + ," to R.string.st_a11y_kb_settings,
    )
    SheetTitle(stringResource(R.string.st_a11y_kb_title))
    Text(
        text = stringResource(R.string.st_a11y_kb_desc),
        style = Dsh.type.callout,
        color = c.soft,
        modifier = Modifier.padding(bottom = 12.dp),
    )
    Gl {
        rows.forEach { (keys, labelRes) ->
            row {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(DshSpace.chipRadius))
                            .background(c.low)
                            .border(1.dp, c.line, RoundedCornerShape(DshSpace.chipRadius))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text(keys, style = mono(12.sp), color = c.ink)
                    }
                    Text(
                        text = stringResource(labelRes),
                        style = Dsh.type.body,
                        color = c.soft,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
    KBtn(
        text = stringResource(R.string.st_done),
        onClick = onClose,
        modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
        kind = BtnKind.Primary,
    )
}

/** Журнал последних очищенных вызовов инструментов (`35-1` диагностика). */
@Composable
internal fun ToolLogSheet(
    calls: List<ToolCallUi>,
    onClose: () -> Unit,
) {
    val c = Dsh.colors
    SheetTitle(stringResource(R.string.st_tools_log))
    if (calls.isEmpty()) {
        FsEmpty(
            text = stringResource(R.string.st_tools_log_empty),
            hint = stringResource(R.string.st_tools_log_empty_hint),
        )
    } else {
        Gl {
            calls.take(25).forEach { entry ->
                row {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = entry.toolName,
                                style = mono(13.5.sp),
                                color = c.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val sub = listOfNotNull(
                                entry.source.takeIf { it.isNotBlank() },
                                "${entry.durationMs} ms",
                                entry.timeLabel.takeIf { it.isNotBlank() },
                                entry.summary.takeIf { it.isNotBlank() },
                            ).joinToString(" · ")
                            Text(
                                text = sub,
                                style = Dsh.type.footnote,
                                color = c.muted,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        DshTag(
                            text = if (entry.ok) "OK" else "ERR",
                            bg = if (entry.ok) c.greenSoft else c.redSoft,
                            ink = if (entry.ok) c.ok else c.danger,
                        )
                    }
                }
            }
        }
    }
    KBtn(
        text = stringResource(R.string.st_done),
        onClick = onClose,
        modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
        kind = BtnKind.Primary,
    )
}
