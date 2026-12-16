package com.dsh.feature.settings.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshCodeBlock
import com.dsh.core.designsystem.DshDark
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshLight
import com.dsh.core.designsystem.DshMotion
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.LocalCodeFontSize
import com.dsh.core.designsystem.kit.FsView
import com.dsh.core.designsystem.kit.GLabel
import com.dsh.core.designsystem.kit.Gl
import com.dsh.core.designsystem.kit.KSlider
import com.dsh.core.designsystem.kit.StChips
import com.dsh.core.designsystem.kit.StRow
import com.dsh.core.designsystem.kit.StToggle
import com.dsh.core.designsystem.kit.SubNote
import com.dsh.core.designsystem.kit.ToastState
import com.dsh.core.designsystem.kit.actionSemantics
import com.dsh.core.designsystem.rememberAnimationsReduced
import com.dsh.core.model.runSuspendCatching
import com.dsh.feature.settings.R
import kotlinx.coroutines.launch

/**
 * Страница «Оформление» (`28-2`):
 * СТРОГО 3 темы («Светлая», «Тёмная», «Системная»),
 * живое превью типографики (`Liberation Serif` + `Noto Sans` + `DshCodeBlock`),
 * масштаб кода, язык, тактильный отклик, режим разработчика и переход в «Доступность».
 */
@Composable
internal fun SettingsLookPage(
    ui: SettingsUi,
    a: SettingsActions,
    toast: ToastState,
    onOpenAccessibility: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var codeSize by remember { mutableIntStateOf(ui.codeSize) }
    LaunchedEffect(ui.codeSize) { codeSize = ui.codeSize }
    var codingView by remember(ui.showCodingView) { mutableStateOf(ui.showCodingView) }
    val modeSaved = stringResource(R.string.w6_st_coding_saved)

    FsView {
        GLabel(stringResource(R.string.st_theme), top = 4.dp)
        Row(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            listOf(
                "light" to R.string.st_theme_light,
                "dark" to R.string.st_theme_dark,
                "system" to R.string.st_theme_system,
            ).forEach { (kind, labelRes) ->
                ThemePreviewCard(
                    kind = kind,
                    label = stringResource(labelRes),
                    selected = ui.theme == kind,
                    modifier = Modifier.weight(1f),
                    onClick = { a.setTheme(kind) },
                )
            }
        }

        GLabel(stringResource(R.string.st_look_preview_title))
        DshBox {
            Text(
                text = stringResource(R.string.st_look_preview_serif),
                style = TextStyle(
                    fontFamily = DshFonts.serif,
                    fontWeight = FontWeight.Normal,
                    fontSize = 22.sp,
                    lineHeight = 27.sp,
                ),
                color = Dsh.colors.ink,
            )
            Text(
                text = stringResource(R.string.st_look_preview_body),
                style = Dsh.type.body,
                color = Dsh.colors.soft,
            )
            CompositionLocalProvider(LocalCodeFontSize provides codeSize) {
                DshCodeBlock(
                    code = "val theme = DshTheme.current // $codeSize sp",
                    language = "kotlin",
                )
            }
        }

        GLabel(stringResource(R.string.st_code_size))
        Gl {
            row {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = DshSpace.rowMin).padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("A", style = Dsh.type.footnote, color = Dsh.colors.muted)
                    KSlider(
                        value = codeSize,
                        range = 11..16,
                        onChange = { codeSize = it },
                        onDone = { a.setCodeSize(codeSize) },
                        description = stringResource(R.string.st_code_size),
                        modifier = Modifier.weight(1f),
                    )
                    Text("A", style = Dsh.type.itemTitle, color = Dsh.colors.soft)
                }
            }
            row {
                StRow(
                    title = stringResource(R.string.st_accessibility),
                    icon = DshGlyphs.Contrast,
                    sub = stringResource(R.string.st_accessibility_sub),
                    value = accessibilitySummary(ui),
                    chevron = true,
                    onClick = onOpenAccessibility,
                )
            }
        }
        SubNote(stringResource(R.string.st_chat_size_note))

        GLabel(stringResource(R.string.st_language))
        val langs = listOf("ru" to "Русский", "en" to "English")
        val instant = stringResource(R.string.st_lang_instant)
        StChips(
            options = langs.map { it.second },
            selected = langs.indexOfFirst { it.first == ui.language },
            onSelect = { i ->
                a.setLanguage(langs[i].first)
                if (langs[i].first != ui.language) toast.show(instant)
            },
        )

        GLabel(stringResource(R.string.w6_st_coding_group))
        Gl {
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
                    title = stringResource(R.string.st_look_dev_mode),
                    checked = ui.developerMode,
                    onChange = a::setDeveloperMode,
                    icon = DshGlyphs.TerminalPrompt,
                    sub = stringResource(R.string.st_look_dev_mode_sub),
                )
            }
            row {
                StToggle(
                    title = stringResource(R.string.w6_st_coding_view),
                    checked = codingView,
                    onChange = { on ->
                        codingView = on
                        scope.launch {
                            val ok = runSuspendCatching { a.setShowCodingView(on) }.getOrDefault(false)
                            if (ok) toast.show(modeSaved) else codingView = ui.showCodingView
                        }
                    },
                    icon = DshGlyphs.Code,
                    sub = stringResource(R.string.w6_st_coding_view_sub),
                )
            }
        }
    }
}

/** Карточка темы 2.0 (`28-2`): цвета исключительно из `DshLight` / `DshDark`. */
@Composable
private fun ThemePreviewCard(
    kind: String,
    label: String,
    selected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val c = Dsh.colors
    val reduced = rememberAnimationsReduced()
    val borderColor by animateColorAsState(if (selected) c.accent else c.line, DshMotion.swapSpec(reduced), label = "th-border")
    val shape = RoundedCornerShape(DshSpace.cardRadius)
    Column(
        modifier = modifier
            .actionSemantics(label, role = Role.RadioButton, selected = selected, action = onClick)
            .clip(shape)
            .background(c.s1)
            .border(if (selected) 2.dp else 1.dp, borderColor, shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(start = 8.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val swatchShape = RoundedCornerShape(11.dp)
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(62.dp)
                .clip(swatchShape)
                .border(1.dp, c.line, swatchShape),
        ) {
            val w = maxWidth
            when (kind) {
                "light" -> Box(Modifier.fillMaxWidth().fillMaxHeight().background(DshLight.bg))
                "dark" -> Box(Modifier.fillMaxWidth().fillMaxHeight().background(DshDark.bg))
                else -> Row(Modifier.fillMaxWidth().fillMaxHeight()) {
                    Box(Modifier.weight(1f).fillMaxHeight().background(DshLight.bg))
                    Box(Modifier.weight(1f).fillMaxHeight().background(DshDark.bg))
                }
            }
            val bar1 = if (kind == "dark") DshDark.s1 else DshLight.s1
            val bar2 = if (kind == "dark") DshDark.line else DshLight.line
            val accent = if (kind == "dark") DshDark.accent else DshLight.accent
            Box(Modifier.offset(8.dp, 10.dp).width(w * 0.65f).height(7.dp).clip(CircleShape).background(bar1))
            Box(Modifier.offset(8.dp, 23.dp).width(w * 0.48f).height(6.dp).clip(CircleShape).background(bar2))
            Box(Modifier.offset(8.dp, 38.dp).width(w * 0.38f).height(8.dp).clip(CircleShape).background(accent))
            if (selected) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp)
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(c.primaryBtn),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(DshGlyphs.Check, null, tint = Color.White, modifier = Modifier.size(12.dp))
                }
            }
        }
        Text(
            text = label,
            style = Dsh.type.footnote.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
            color = if (selected) c.accent else c.ink,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
