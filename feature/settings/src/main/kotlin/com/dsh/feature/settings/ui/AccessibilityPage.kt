package com.dsh.feature.settings.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTag
import com.dsh.core.designsystem.kit.FsView
import com.dsh.core.designsystem.kit.GLabel
import com.dsh.core.designsystem.kit.Gl
import com.dsh.core.designsystem.kit.KSlider
import com.dsh.core.designsystem.kit.StRow
import com.dsh.core.designsystem.kit.StToggle
import com.dsh.core.designsystem.kit.mono
import com.dsh.feature.settings.R

/**
 * Страница «Доступность» (`69-1`, `69-2`, `69-4`):
 * живое превью текста и контраста, масштаб текста `100%..200%` (шаг 10% + кнопки `-`/`+` `48dp`),
 * Высокий контраст, Уменьшить движение (`0ms`), Тактильный отклик, Озвучивание сводок и шпаргалка клавиатуры.
 */
@Composable
internal fun AccessibilityPage(
    ui: SettingsUi,
    a: SettingsActions,
    onOpenKeyboardShortcuts: () -> Unit,
) {
    val c = Dsh.colors
    var stepIndex by remember { mutableIntStateOf(((ui.textScalePercent.coerceIn(100, 200) - 100) / 10).coerceIn(0, 10)) }
    LaunchedEffect(ui.textScalePercent) {
        stepIndex = ((ui.textScalePercent.coerceIn(100, 200) - 100) / 10).coerceIn(0, 10)
    }
    val currentPercent = 100 + stepIndex * 10

    FsView {
        GLabel(stringResource(R.string.st_a11y_preview_label), top = 4.dp)
        DshBox(
            modifier = Modifier.border(1.dp, c.line, RoundedCornerShape(DshSpace.boxRadius)),
        ) {
            Text(
                text = stringResource(R.string.st_a11y_preview_heading),
                style = Dsh.type.itemTitle,
                color = c.ink,
            )
            Text(
                text = stringResource(R.string.st_a11y_preview_body),
                style = Dsh.type.body,
                color = c.soft,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                DshTag(
                    text = stringResource(R.string.st_a11y_preview_action),
                    bg = c.primaryBtn,
                    ink = Color.White,
                )
                Text(
                    text = "$currentPercent%",
                    style = mono(13.sp),
                    color = c.accent,
                )
            }
        }

        GLabel(stringResource(R.string.st_a11y_text_scale))
        DshBox(padding = 14.dp) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("100%", style = mono(12.sp), color = c.muted)
                Text("$currentPercent%", style = mono(14.sp), color = c.accent)
                Text("200%", style = mono(12.sp), color = c.muted)
            }
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = DshSpace.touch),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ScaleStepButton(
                    icon = DshGlyphs.Minus,
                    description = stringResource(R.string.st_a11y_text_decrease),
                    enabled = stepIndex > 0,
                    onClick = {
                        val next = (stepIndex - 1).coerceIn(0, 10)
                        stepIndex = next
                        a.setTextScalePercent(100 + next * 10)
                    },
                )
                KSlider(
                    value = stepIndex,
                    range = 0..10,
                    onChange = { stepIndex = it },
                    onDone = { a.setTextScalePercent(100 + stepIndex * 10) },
                    description = stringResource(R.string.st_a11y_text_scale),
                    modifier = Modifier.weight(1f),
                )
                ScaleStepButton(
                    icon = DshGlyphs.Plus,
                    description = stringResource(R.string.st_a11y_text_increase),
                    enabled = stepIndex < 10,
                    onClick = {
                        val next = (stepIndex + 1).coerceIn(0, 10)
                        stepIndex = next
                        a.setTextScalePercent(100 + next * 10)
                    },
                )
            }
        }

        Spacer(Modifier.height(6.dp))
        Gl {
            row {
                StToggle(
                    title = stringResource(R.string.st_a11y_high_contrast),
                    checked = ui.highContrast,
                    onChange = a::setHighContrast,
                    icon = DshGlyphs.Contrast,
                    sub = stringResource(R.string.st_a11y_high_contrast_sub),
                )
            }
            row {
                StToggle(
                    title = stringResource(R.string.st_a11y_reduced_motion),
                    checked = ui.reducedMotion,
                    onChange = a::setReducedMotion,
                    icon = DshGlyphs.Move,
                    sub = stringResource(R.string.st_a11y_reduced_motion_sub),
                )
            }
            row {
                StToggle(
                    title = stringResource(R.string.st_haptics),
                    checked = ui.haptics,
                    onChange = a::setHaptics,
                    icon = DshGlyphs.Vibrate,
                )
            }
            row {
                StToggle(
                    title = stringResource(R.string.st_a11y_announce),
                    checked = ui.announceSummaries,
                    onChange = a::setAnnounceSummaries,
                    icon = DshGlyphs.Speaker,
                    sub = stringResource(R.string.st_a11y_announce_sub),
                )
            }
            row {
                StRow(
                    title = stringResource(R.string.st_a11y_keyboard),
                    icon = DshGlyphs.Keyboard,
                    sub = stringResource(R.string.st_a11y_keyboard_sub),
                    chevron = true,
                    onClick = onOpenKeyboardShortcuts,
                )
            }
        }
    }
}

@Composable
private fun ScaleStepButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val c = Dsh.colors
    val shape = RoundedCornerShape(DshSpace.chipRadius)
    Box(
        modifier = Modifier
            .size(DshSpace.touch)
            .clip(shape)
            .background(c.bg)
            .border(1.dp, c.line, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (enabled) c.ink else c.muted,
            modifier = Modifier.size(18.dp),
        )
    }
}
