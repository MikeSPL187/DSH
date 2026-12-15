package com.dsh

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshFlatRows
import com.dsh.core.designsystem.DshSectionLabel
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.kit.SubNote
import com.dsh.core.model.PluginSettingsDocument
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/** Вид элемента управления поля в нативном интерфейсе плагина. */
internal enum class PluginFieldKind {
    TEXT,
    NUMBER,
    CHOICE,
}

internal data class PluginField(
    val key: String,
    val label: String,
    val hint: String? = null,
    val kind: PluginFieldKind = PluginFieldKind.TEXT,
    val choices: List<Pair<String, String>> = emptyList(),
    val group: String? = null,
)

/**
 * Форма одного пространства настроек Host в Дизайн-системе 2.0:
 * плоские строки `DshFlatRows`, чипы `10dp` (`blueSoft`/`accent`), поля `51dp / 13dp` и кнопка `52dp`.
 */
@Composable
internal fun PluginSettingsSection(
    namespace: String,
    hooks: PluginUiHooks,
    fields: List<PluginField>,
    notices: List<String> = emptyList(),
    emptyHint: String = "",
) {
    var document by remember(namespace) { mutableStateOf<PluginSettingsDocument?>(null) }
    var loaded by remember(namespace) { mutableStateOf(false) }
    val edits = remember(namespace) { mutableStateMapOf<String, String>() }
    var saving by remember(namespace) { mutableStateOf(false) }
    var status by remember(namespace) { mutableStateOf<String?>(null) }
    var reload by remember(namespace) { mutableIntStateOf(0) }
    val numberRequiredLabel = stringResource(R.string.settings_number_required, "")
    val savedLabel = stringResource(R.string.settings_saved)
    val rejectedLabel = stringResource(R.string.settings_deployment_rejected)

    LaunchedEffect(namespace, reload) {
        if (document == null) loaded = false
        repeat(20) {
            val fetched = runSuspendCatching { hooks.loadDocument(namespace) }.getOrNull()
            if (fetched != null) {
                document = fetched
                loaded = true
                return@LaunchedEffect
            }
            delay(700)
        }
        loaded = true
    }

    fun valueOf(field: PluginField): String {
        edits[field.key]?.let { return it }
        return primitiveText(document?.value?.get(field.key))
    }

    val doc = document
    when {
        !loaded -> SubNote(stringResource(R.string.settings_loading), top = 0.dp)
        doc == null -> SubNote(emptyHint, top = 0.dp)
        else -> {
            fields.groupBy { it.group }.forEach { (group, items) ->
                if (group != null) DshSectionLabel(group)
                DshFlatRows {
                    items.forEach { field ->
                        row {
                            Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
                                Text(field.label, style = Dsh.type.rowTitle, color = Dsh.colors.ink)
                                if (!field.hint.isNullOrBlank()) {
                                    Text(field.hint, style = Dsh.type.footnote, color = Dsh.colors.muted)
                                }
                                Spacer(Modifier.height(8.dp))
                                when (field.kind) {
                                    PluginFieldKind.CHOICE -> ChoiceChipFlow(field.choices, valueOf(field)) {
                                        edits[field.key] = it
                                        status = null
                                    }
                                    else -> InputField(
                                        value = valueOf(field),
                                        numeric = field.kind == PluginFieldKind.NUMBER,
                                        label = field.label,
                                    ) {
                                        edits[field.key] = it
                                        status = null
                                    }
                                }
                            }
                        }
                    }
                }
            }
            notices.forEach { SubNote(it) }
            Row(
                Modifier.fillMaxWidth().padding(top = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                DshButton(
                    text = stringResource(if (saving) R.string.settings_saving else R.string.settings_save),
                    onClick = { saving = true },
                    kind = DshButtonKind.Primary,
                    enabled = edits.isNotEmpty(),
                    busy = saving,
                )
                Text(
                    text = status ?: if (edits.isEmpty()) savedLabel else stringResource(R.string.settings_unsaved_changes),
                    style = Dsh.type.footnote,
                    color = Dsh.colors.muted,
                )
            }
            LaunchedEffect(saving) {
                if (!saving) return@LaunchedEffect
                val patch = mutableMapOf<String, JsonElement>()
                fields.forEach { field ->
                    val text = edits[field.key] ?: return@forEach
                    patch[field.key] = when (field.kind) {
                        PluginFieldKind.NUMBER -> {
                            val number = text.trim().toDoubleOrNull()
                            if (number == null || !number.isFinite()) {
                                status = numberRequiredLabel + field.label
                                saving = false
                                return@LaunchedEffect
                            }
                            JsonPrimitive(if (number == number.toLong().toDouble()) number.toLong() else number)
                        }
                        PluginFieldKind.TEXT, PluginFieldKind.CHOICE -> JsonPrimitive(text)
                    }
                }
                val ok = runSuspendCatching { hooks.saveDocument(namespace, JsonObject(patch), doc.revision) }.getOrDefault(false)
                saving = false
                status = if (ok) { edits.clear(); reload += 1; savedLabel } else rejectedLabel
            }
        }
    }
}

/** Варианты-чипы `.chip` Дизайн-системы 2.0 (`10dp` радиус, `blueSoft`/`accent` активный, `48dp` касание). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChoiceChipFlow(
    options: List<Pair<String, String>>,
    selected: String,
    enabled: Boolean = true,
    onSelect: (String) -> Unit,
) {
    val c = Dsh.colors
    val shape = RoundedCornerShape(DshSpace.chipRadius)
    FlowRow(
        modifier = Modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        options.forEach { (value, label) ->
            val active = value == selected
            Box(
                modifier = Modifier
                    .heightIn(min = DshSpace.touch)
                    .graphicsLayer { alpha = if (enabled) 1f else 0.5f }
                    .selectable(active, enabled = enabled, role = Role.RadioButton) { onSelect(value) },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .heightIn(min = 38.dp)
                        .clip(shape)
                        .background(if (active) c.blueSoft else c.low)
                        .then(if (active) Modifier else Modifier.border(1.dp, c.line, shape))
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        style = Dsh.type.callout.copy(
                            fontSize = 13.5.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = if (active) c.accent else c.soft,
                    )
                }
            }
        }
    }
}

/** Поле `.field` 2.0: высота `51dp`, радиус `13dp`, фон `low` + `1dp line` (`1.5dp accent` при фокусе). */
@Composable
private fun InputField(value: String, numeric: Boolean, label: String, onChange: (String) -> Unit) {
    val c = Dsh.colors
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(DshSpace.inputRadius)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = DshSpace.inputHeight)
            .clip(shape)
            .background(c.low)
            .border(if (focused) 1.5.dp else 1.dp, if (focused) c.accent else c.line, shape)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = (if (numeric) Dsh.type.code else Dsh.type.body).copy(color = c.ink),
            cursorBrush = SolidColor(c.accent),
            keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text),
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = label },
        )
    }
}

private fun primitiveText(value: JsonElement?): String = when (value) {
    null -> ""
    is JsonPrimitive -> value.booleanOrNull?.toString() ?: value.contentOrNull.orEmpty()
    else -> value.toString()
}
