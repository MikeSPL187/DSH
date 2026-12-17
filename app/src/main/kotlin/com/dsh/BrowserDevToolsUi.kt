package com.dsh

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshCodeBlock
import com.dsh.core.designsystem.DshFlatRows
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshIconButton
import com.dsh.core.designsystem.DshRow2
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTabs
import com.dsh.core.designsystem.DshTag
import com.dsh.core.designsystem.kit.DshFilterChip

/** Compose-оверлей подсветки выбранного DOM-элемента поверх WebView (не перехватывает касания). */
@Composable
internal fun BrowserInspectHighlightOverlay(element: InspectedElement, modifier: Modifier = Modifier) {
    val accent = Dsh.colors.accent
    Canvas(modifier = modifier.fillMaxSize()) {
        val scale = size.width / element.viewportWidth.coerceAtLeast(1f)
        val rawLeft = element.x * scale
        val rawTop = element.y * scale
        val rawRight = (element.x + element.width) * scale
        val rawBottom = (element.y + element.height) * scale
        if (rawRight <= 0f || rawBottom <= 0f || rawLeft >= size.width || rawTop >= size.height) return@Canvas
        val left = rawLeft.coerceIn(0f, size.width)
        val top = rawTop.coerceIn(0f, size.height)
        val minDim = 4.dp.toPx()
        val w = (rawRight.coerceIn(left, size.width) - left).coerceAtLeast(minDim).coerceAtMost((size.width - left).coerceAtLeast(0f))
        val h = (rawBottom.coerceIn(top, size.height) - top).coerceAtLeast(minDim).coerceAtMost((size.height - top).coerceAtLeast(0f))
        if (w <= 0f || h <= 0f) return@Canvas
        val corner = CornerRadius(4.dp.toPx())
        drawRoundRect(color = accent.copy(alpha = 0.18f), topLeft = Offset(left, top), size = Size(w, h), cornerRadius = corner)
        drawRoundRect(color = accent, topLeft = Offset(left, top), size = Size(w, h), cornerRadius = corner, style = Stroke(width = 2.dp.toPx()))
    }
}

/** Кнопка открытия `DevTools Mini` в тулбаре браузера (`48×48dp`) со счётчиком ошибок. */
@Composable
internal fun DevToolsToolbarButton(active: Boolean, errorCount: Int, onClick: () -> Unit) {
    val c = Dsh.colors
    val desc = stringResource(R.string.dt_title)
    Box(
        modifier = Modifier
            .size(DshSpace.touch)
            .clip(CircleShape)
            .background(if (active) c.blueSoft else Color.Transparent)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = desc },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = DshGlyphs.Bug,
            contentDescription = null,
            tint = if (active) c.accent else if (errorCount > 0) c.danger else c.soft,
            modifier = Modifier.size(21.dp),
        )
        if (errorCount > 0) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 4.dp, end = 3.dp)
                    .clip(CircleShape)
                    .background(c.dangerBtn)
                    .padding(horizontal = 5.dp, vertical = 1.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (errorCount > 99) "99+" else errorCount.toString(),
                    style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.SemiBold, fontSize = 10.sp, lineHeight = 12.sp),
                    color = Color.White,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Панель инспектора браузера 2.0 (`41-2` внизу на телефоне и `54-1` боковая колонка `338dp` в широком IDE):
 * вкладки «Элемент / Стили / Консоль», блок HTML `#161925`, вычисленные стили и фильтры консоли.
 */
@Composable
internal fun DevToolsMiniPanel(
    pageUrl: String,
    state: DevToolsState,
    onSendToChat: ((String) -> Unit)?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    sideDocked: Boolean = false,
    applyNavBarPadding: Boolean = true,
) {
    val c = Dsh.colors
    val inspected = state.inspectedElement
    val entries = state.entries
    var selectedTab by remember { mutableIntStateOf(if (inspected == null && entries.isNotEmpty()) 2 else 0) }
    var consoleFilter by remember { mutableIntStateOf(0) } // 0 = All, 1 = Errors/Warn, 2 = Network

    val consoleBase = stringResource(R.string.dt_tab_console)
    val consoleLabel = if (entries.isNotEmpty()) "$consoleBase · ${entries.size}" else consoleBase
    val tabs = listOf(
        stringResource(R.string.dt_tab_element),
        stringResource(R.string.dt_tab_styles),
        consoleLabel,
    )

    val containerMod = if (sideDocked) {
        modifier
            .background(c.low)
            .padding(horizontal = 16.dp, vertical = 12.dp)
    } else {
        val panelShape = RoundedCornerShape(topStart = DshSpace.cardRadius, topEnd = DshSpace.cardRadius)
        modifier
            .fillMaxWidth()
            .heightIn(max = 360.dp)
            .clip(panelShape)
            .background(c.bg)
            .border(1.dp, c.line, panelShape)
            .then(if (applyNavBarPadding) Modifier.navigationBarsPadding() else Modifier)
            .padding(horizontal = 16.dp, vertical = 10.dp)
    }

    Column(
        modifier = containerMod,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.dt_title),
                style = Dsh.type.title,
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            DshIconButton(
                icon = DshGlyphs.X,
                contentDescription = stringResource(R.string.dt_close),
                tint = c.soft,
                onClick = onClose,
            )
        }
        DshTabs(
            tabs = tabs,
            selectedIndex = selectedTab,
            onSelect = { selectedTab = it },
            scrollable = true,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = sideDocked)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when (selectedTab) {
                0 -> DevToolsElementTab(inspected)
                1 -> DevToolsStylesTab(inspected)
                else -> DevToolsConsoleTab(
                    entries = entries,
                    filter = consoleFilter,
                    onFilterChange = { consoleFilter = it },
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DshButton(
                text = stringResource(R.string.dt_clear),
                onClick = { state.clear() },
                kind = DshButtonKind.Ghost,
                enabled = inspected != null || entries.isNotEmpty(),
                modifier = Modifier.weight(1f),
            )
            if (onSendToChat != null) {
                DshButton(
                    text = stringResource(R.string.dt_send_to_chat),
                    onClick = { onSendToChat(BrowserDevTools.formatMarkdownReport(pageUrl, inspected, entries)) },
                    kind = DshButtonKind.Primary,
                    icon = DshGlyphs.Share,
                    modifier = Modifier.weight(1.4f),
                )
            }
        }
    }
}

@Composable
private fun DevToolsElementTab(inspected: InspectedElement?) {
    val c = Dsh.colors
    if (inspected == null) {
        Text(
            text = stringResource(R.string.dt_inspect_hint),
            style = Dsh.type.callout,
            color = c.muted,
            modifier = Modifier.padding(vertical = 8.dp),
        )
        return
    }
    val htmlPreview = inspected.outerHtml.ifBlank { "<${inspected.tag}>" }
    DshCodeBlock(code = htmlPreview, language = "html")
    val selectorLabel = stringResource(R.string.dt_prop_selector)
    val sizeLabel = stringResource(R.string.dt_prop_size)
    val dimText = "${inspected.width.toInt()} × ${inspected.height.toInt()}"
    DshFlatRows(topRule = true) {
        row {
            DshRow2(
                title = selectorLabel,
                trailingText = inspected.selector,
                dense = true,
            )
        }
        row {
            DshRow2(
                title = sizeLabel,
                trailingText = dimText,
                dense = true,
            )
        }
    }
}

@Composable
private fun DevToolsStylesTab(inspected: InspectedElement?) {
    val c = Dsh.colors
    if (inspected == null) {
        Text(
            text = stringResource(R.string.dt_inspect_hint),
            style = Dsh.type.callout,
            color = c.muted,
            modifier = Modifier.padding(vertical = 8.dp),
        )
        return
    }
    val fontLabel = stringResource(R.string.dt_prop_font)
    val sizeLabel = stringResource(R.string.dt_prop_size)
    val colorLabel = stringResource(R.string.dt_prop_color)
    val fontValue = inspected.fontSize.ifBlank { "—" }
    val dimValue = "${inspected.width.toInt()} × ${inspected.height.toInt()}"
    val colorValue = inspected.color.ifBlank { "—" }
    val swatch = remember(inspected.color) { parseCssColorOrNull(inspected.color) }
    DshFlatRows {
        row {
            DshRow2(
                title = fontLabel,
                icon = DshGlyphs.Text,
                trailingText = fontValue,
                dense = true,
            )
        }
        row {
            DshRow2(
                title = sizeLabel,
                icon = DshGlyphs.Move,
                trailingText = dimValue,
                dense = true,
            )
        }
        row {
            DshRow2(
                title = colorLabel,
                icon = DshGlyphs.Palette,
                trailingText = colorValue,
                trailing = swatch?.let { sw ->
                    {
                        Box(
                            Modifier
                                .size(14.dp)
                                .clip(CircleShape)
                                .background(sw)
                                .border(1.dp, c.line, CircleShape),
                        )
                    }
                },
                dense = true,
            )
        }
    }
}

@Composable
private fun DevToolsConsoleTab(
    entries: List<DevToolsEntry>,
    filter: Int,
    onFilterChange: (Int) -> Unit,
) {
    val c = Dsh.colors
    val filtered = when (filter) {
        1 -> entries.filter { it.level == DevToolsLevel.ERROR || it.level == DevToolsLevel.WARN }
        2 -> entries.filter { it.level == DevToolsLevel.NETWORK }
        else -> entries.toList()
    }.asReversed()
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        DshFilterChip(
            label = stringResource(R.string.dt_filter_all),
            count = entries.size,
            selected = filter == 0,
            onClick = { onFilterChange(0) },
        )
        DshFilterChip(
            label = stringResource(R.string.dt_filter_errors),
            count = entries.count { it.level == DevToolsLevel.ERROR || it.level == DevToolsLevel.WARN },
            selected = filter == 1,
            onClick = { onFilterChange(1) },
        )
        DshFilterChip(
            label = stringResource(R.string.dt_filter_network),
            count = entries.count { it.level == DevToolsLevel.NETWORK },
            selected = filter == 2,
            onClick = { onFilterChange(2) },
        )
    }
    if (filtered.isEmpty()) {
        Text(
            text = stringResource(R.string.dt_empty),
            style = Dsh.type.callout,
            color = c.muted,
            modifier = Modifier.padding(vertical = 8.dp),
        )
        return
    }
    Column(Modifier.fillMaxWidth()) {
        filtered.forEachIndexed { idx, entry ->
            if (idx > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
            val (badgeBg, badgeInk) = when (entry.level) {
                DevToolsLevel.ERROR -> c.redSoft to c.danger
                DevToolsLevel.WARN -> c.amberSoft to c.warn
                DevToolsLevel.NETWORK -> c.blueSoft to c.accent
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                DshTag(text = entry.level.name, bg = badgeBg, ink = badgeInk)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = entry.message,
                        style = Dsh.type.code.copy(fontSize = 12.sp, lineHeight = 16.sp),
                        color = c.ink,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (entry.source.isNotBlank()) {
                        val loc = if (entry.line > 0) "${entry.source}:${entry.line}" else entry.source
                        Text(
                            text = loc,
                            style = Dsh.type.code.copy(fontSize = 11.sp, lineHeight = 14.sp),
                            color = c.muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
    Spacer(Modifier.height(2.dp))
}

private val RGB_CSS_REGEX = Regex("""rgba?\(\s*(\d{1,3})\s*,\s*(\d{1,3})\s*,\s*(\d{1,3})(?:\s*,\s*([0-9.]+))?\s*\)""", RegexOption.IGNORE_CASE)

internal fun parseCssColorOrNull(raw: String): Color? {
    val s = raw.trim()
    if (s.startsWith("#")) {
        val hex = s.removePrefix("#")
        return when (hex.length) {
            3 -> {
                val r = hex[0].digitToIntOrNull(16) ?: return null
                val g = hex[1].digitToIntOrNull(16) ?: return null
                val b = hex[2].digitToIntOrNull(16) ?: return null
                Color(r * 17, g * 17, b * 17)
            }
            6 -> hex.toLongOrNull(16)?.let { Color((0xFF000000L or it).toInt()) }
            else -> null
        }
    }
    val m = RGB_CSS_REGEX.matchEntire(s) ?: return null
    val r = m.groupValues[1].toIntOrNull()?.takeIf { it in 0..255 } ?: return null
    val g = m.groupValues[2].toIntOrNull()?.takeIf { it in 0..255 } ?: return null
    val b = m.groupValues[3].toIntOrNull()?.takeIf { it in 0..255 } ?: return null
    val a = m.groupValues[4].takeIf { it.isNotEmpty() }?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 1f
    return Color(r / 255f, g / 255f, b / 255f, a)
}
