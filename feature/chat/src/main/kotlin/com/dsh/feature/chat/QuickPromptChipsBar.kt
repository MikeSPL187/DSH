package com.dsh.feature.chat

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshHeadlessModal
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.DshSwitch
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.model.QuickPromptChip
import com.dsh.core.model.Wave6CardCodec
import java.util.UUID

const val MAX_QUICK_PROMPT_CHIPS = 12

/** Локализованный набор из 5 быстрых чип-промптов по умолчанию. */
fun defaultQuickPromptChips(context: Context): List<QuickPromptChip> = listOf(
    QuickPromptChip(
        id = "explain",
        label = context.getString(R.string.qp_def_explain_label),
        prompt = context.getString(R.string.qp_def_explain_prompt) + " ",
        enabled = true,
    ),
    QuickPromptChip(
        id = "fix",
        label = context.getString(R.string.qp_def_fix_label),
        prompt = context.getString(R.string.qp_def_fix_prompt) + " ",
        enabled = true,
    ),
    QuickPromptChip(
        id = "diff",
        label = context.getString(R.string.qp_def_diff_label),
        prompt = context.getString(R.string.qp_def_diff_prompt),
        enabled = true,
    ),
    QuickPromptChip(
        id = "tests",
        label = context.getString(R.string.qp_def_tests_label),
        prompt = context.getString(R.string.qp_def_tests_prompt) + " ",
        enabled = true,
    ),
    QuickPromptChip(
        id = "summary",
        label = context.getString(R.string.qp_def_summary_label),
        prompt = context.getString(R.string.qp_def_summary_prompt) + " ",
        enabled = true,
    ),
)

/** Декодирует пользовательский JSON чипов или возвращает локализованный набор по умолчанию. */
fun resolveQuickPromptChips(context: Context, rawJson: String?): List<QuickPromptChip> =
    Wave6CardCodec.decodeQuickPrompts(rawJson) ?: defaultQuickPromptChips(context)

/** Валидация и нормализация списка чипов перед сохранением (не более [MAX_QUICK_PROMPT_CHIPS], непустые поля). */
internal fun sanitizeQuickPromptChips(chips: List<QuickPromptChip>): List<QuickPromptChip> =
    chips.mapNotNull { chip ->
        val cleanLabel = chip.label.trim()
        val cleanPrompt = chip.prompt.trimStart()
        if (cleanLabel.isEmpty() || cleanPrompt.isBlank()) null
        else chip.copy(
            id = chip.id.ifBlank { UUID.randomUUID().toString() },
            label = cleanLabel,
            prompt = cleanPrompt,
        )
    }.take(MAX_QUICK_PROMPT_CHIPS)

/**
 * Горизонтальная лента настраиваемых быстрых промптов над полем ввода чата.
 * Когда [enabled] = false, оставляет компактную кнопку настройки (40 dp), чтобы панель можно было вернуть в 1 касание.
 */
@Composable
fun QuickPromptChipsBar(
    enabled: Boolean,
    chips: List<QuickPromptChip>,
    onInsertPrompt: (String) -> Unit,
    onOpenCustomize: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Dsh.colors
    val customizeDesc = stringResource(R.string.qp_customize)
    val activeChips = remember(chips) {
        chips.filter { it.enabled && it.label.isNotBlank() && it.prompt.isNotBlank() }
    }
    val pillShape = RoundedCornerShape(13.dp)

    if (!enabled) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(pillShape)
                    .background(c.low)
                    .border(1.dp, c.line, pillShape)
                    .clickable(role = Role.Button, onClick = onOpenCustomize)
                    .semantics { contentDescription = customizeDesc },
                contentAlignment = Alignment.Center,
            ) {
                Icon(DshGlyphs.Sliders, contentDescription = null, tint = c.soft, modifier = Modifier.size(17.dp))
            }
        }
        return
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 4.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        activeChips.forEach { chip ->
            Row(
                modifier = Modifier
                    .heightIn(min = 40.dp)
                    .clip(pillShape)
                    .background(c.low)
                    .border(1.dp, c.line, pillShape)
                    .clickable(role = Role.Button) { onInsertPrompt(chip.prompt) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(DshGlyphs.Bolt, contentDescription = null, tint = c.accent, modifier = Modifier.size(14.dp))
                Text(
                    text = chip.label,
                    style = ckBody(13.sp, 17.sp, FontWeight.Medium),
                    color = c.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(pillShape)
                .background(c.low)
                .border(1.dp, c.line, pillShape)
                .clickable(role = Role.Button, onClick = onOpenCustomize)
                .semantics { contentDescription = customizeDesc },
            contentAlignment = Alignment.Center,
        ) {
            Icon(DshGlyphs.Sliders, contentDescription = null, tint = c.soft, modifier = Modifier.size(17.dp))
        }
    }
}

/** Модальный лист настройки быстрых промптов: вкл/выкл панели, редактирование, добавление (до 12), удаление и сброс. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QuickPromptChipsDialog(
    enabled: Boolean,
    chips: List<QuickPromptChip>,
    defaultChips: List<QuickPromptChip>,
    onDismiss: () -> Unit,
    onSave: (Boolean, List<QuickPromptChip>) -> Unit,
) {
    val c = Dsh.colors
    var barEnabled by remember(enabled) { mutableStateOf(enabled) }
    val draftChips = remember(chips, defaultChips) {
        mutableStateListOf<QuickPromptChip>().apply {
            addAll((chips.ifEmpty { defaultChips }).take(MAX_QUICK_PROMPT_CHIPS))
        }
    }
    val allRowsValid = draftChips.all { it.label.isNotBlank() && it.prompt.isNotBlank() }

    DshHeadlessModal(onDismiss = onDismiss) {
        DshSheetTitle(stringResource(R.string.qp_customize))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(c.low)
                .border(1.dp, c.line, RoundedCornerShape(16.dp))
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.qp_enable_bar),
                style = ckBody(14.5.sp, 19.sp, FontWeight.Medium),
                color = c.ink,
                modifier = Modifier.weight(1f),
            )
            DshSwitch(
                checked = barEnabled,
                onCheckedChange = { barEnabled = it },
                contentDescription = stringResource(R.string.qp_enable_bar),
            )
        }

        Spacer(Modifier.height(10.dp))

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            draftChips.forEachIndexed { index, item ->
                QuickPromptEditCard(
                    chip = item,
                    onUpdate = { updated -> draftChips[index] = updated },
                    onDelete = { draftChips.removeAt(index) },
                )
            }
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            KBtn(
                text = stringResource(R.string.qp_add),
                onClick = {
                    if (draftChips.size < MAX_QUICK_PROMPT_CHIPS) {
                        draftChips.add(
                            QuickPromptChip(
                                id = UUID.randomUUID().toString(),
                                label = "",
                                prompt = "",
                                enabled = true,
                            ),
                        )
                    }
                },
                kind = BtnKind.Surface,
                icon = DshGlyphs.Plus,
                height = 40.dp,
                radius = 12.dp,
                fontSize = 13.sp,
                horizontal = 12.dp,
                enabled = draftChips.size < MAX_QUICK_PROMPT_CHIPS,
            )
            KBtn(
                text = stringResource(R.string.qp_reset),
                onClick = {
                    barEnabled = true
                    draftChips.clear()
                    draftChips.addAll(defaultChips.take(MAX_QUICK_PROMPT_CHIPS))
                },
                kind = BtnKind.Ghost,
                icon = DshGlyphs.Redo,
                height = 40.dp,
                radius = 12.dp,
                fontSize = 13.sp,
                horizontal = 12.dp,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DshButton(
                text = stringResource(R.string.action_cancel),
                onClick = onDismiss,
                kind = DshButtonKind.Ghost,
                modifier = Modifier.weight(1f),
            )
            DshButton(
                text = stringResource(R.string.qp_save),
                onClick = {
                    val cleaned = sanitizeQuickPromptChips(draftChips.toList())
                    onSave(barEnabled, cleaned)
                    onDismiss()
                },
                kind = DshButtonKind.Primary,
                enabled = allRowsValid,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun QuickPromptEditCard(
    chip: QuickPromptChip,
    onUpdate: (QuickPromptChip) -> Unit,
    onDelete: () -> Unit,
) {
    val c = Dsh.colors
    val cardShape = RoundedCornerShape(16.dp)
    val fieldShape = RoundedCornerShape(12.dp)
    val labelHint = stringResource(R.string.qp_label_hint)
    val promptHint = stringResource(R.string.qp_prompt_hint)
    val deleteDesc = stringResource(R.string.qp_delete)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(c.low)
            .border(1.dp, c.line, cardShape)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DshSwitch(
                checked = chip.enabled,
                onCheckedChange = { onUpdate(chip.copy(enabled = it)) },
                contentDescription = chip.label.ifBlank { labelHint },
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 40.dp)
                    .clip(fieldShape)
                    .background(c.bg)
                    .border(1.dp, c.line, fieldShape)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (chip.label.isEmpty()) {
                    Text(labelHint, style = ckBody(14.sp, 18.sp), color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                BasicTextField(
                    value = chip.label,
                    onValueChange = { next -> onUpdate(chip.copy(label = next.take(40))) },
                    singleLine = true,
                    cursorBrush = SolidColor(c.accent),
                    textStyle = ckBody(14.sp, 18.sp, FontWeight.Medium).copy(color = c.ink),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = labelHint },
                )
            }
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(fieldShape)
                    .clickable(role = Role.Button, onClick = onDelete)
                    .semantics { contentDescription = deleteDesc },
                contentAlignment = Alignment.Center,
            ) {
                Icon(DshGlyphs.Trash, contentDescription = null, tint = c.danger, modifier = Modifier.size(18.dp))
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .clip(fieldShape)
                .background(c.bg)
                .border(1.dp, c.line, fieldShape)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (chip.prompt.isEmpty()) {
                Text(promptHint, style = ckBody(13.5.sp, 18.sp), color = c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            BasicTextField(
                value = chip.prompt,
                onValueChange = { next -> onUpdate(chip.copy(prompt = next.take(500))) },
                maxLines = 3,
                cursorBrush = SolidColor(c.accent),
                textStyle = ckBody(13.5.sp, 18.sp).copy(color = c.ink),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = promptHint },
            )
        }
    }
}
