package com.dsh

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshFlatRows
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshHeadlessModal
import com.dsh.core.designsystem.DshRow2
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.DshSpace
import com.dsh.plugin.nativehost.NativeGuideEntry
import com.dsh.plugin.nativehost.NativeRightPaneTab

private data class PluginPaneItem(
    val title: String,
    val subtitle: String?,
    val render: @Composable () -> Unit,
)

/**
 * Лист панелей нативных плагинов (`49-1` «Панели») в Дизайн-системе 2.0:
 * плоские строки `DshFlatRows` / `DshRow2` с активной галочкой, контейнер выбранной панели
 * и кнопка «Управлять расширениями». Защищён от экрана блокировки внутри [DshHeadlessModal].
 */
@Composable
internal fun PluginPanesSheet(
    tabs: List<NativeRightPaneTab>,
    entries: List<NativeGuideEntry>,
    onDismiss: () -> Unit,
    onManagePlugins: (() -> Unit)? = null,
) {
    val c = Dsh.colors
    val panes: List<PluginPaneItem> = tabs.map { PluginPaneItem(it.title, null, it.render) } +
        entries.map { PluginPaneItem(it.title, it.description?.takeIf { d -> d.isNotBlank() }, it.render) }
    if (panes.isEmpty()) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    var selected by rememberSaveable { mutableIntStateOf(0) }
    val activeIndex = selected.coerceIn(0, panes.lastIndex)
    val activePane = panes[activeIndex]
    DshHeadlessModal(onDismiss = onDismiss) {
        DshSheetTitle(stringResource(R.string.plugin_panes_title))
        if (panes.size > 1) {
            DshFlatRows(bottomRule = true) {
                panes.forEachIndexed { i, pane ->
                    row {
                        val isSelected = i == activeIndex
                        DshRow2(
                            title = pane.title,
                            subtitle = pane.subtitle,
                            icon = DshGlyphs.Puzzle,
                            selected = isSelected,
                            dense = true,
                            trailing = {
                                if (isSelected) {
                                    Icon(
                                        imageVector = DshGlyphs.Check,
                                        contentDescription = null,
                                        tint = c.accent,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            },
                            onClick = { selected = i },
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        } else if (!activePane.subtitle.isNullOrBlank()) {
            Text(
                text = activePane.subtitle,
                style = Dsh.type.callout,
                color = c.soft,
                modifier = Modifier.padding(bottom = 10.dp),
            )
        }
        val paneShape = RoundedCornerShape(DshSpace.cardRadius)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 160.dp)
                .clip(paneShape)
                .background(c.low)
                .border(1.dp, c.line, paneShape),
        ) {
            activePane.render()
        }
        if (onManagePlugins != null) {
            Spacer(Modifier.height(14.dp))
            DshButton(
                text = stringResource(R.string.plugin_panes_manage),
                onClick = {
                    onDismiss()
                    onManagePlugins()
                },
                kind = DshButtonKind.Ghost,
                icon = DshGlyphs.Puzzle,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
