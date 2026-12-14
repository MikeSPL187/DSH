package com.dsh.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.data.BandNode
import com.dsh.core.data.ClaudeCodeBandSnapshot
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.LocalDshPanelColors

/**
 * Нативный интерфейс плагина «Субагенты Claude Code»: полоса модов над полем ввода.
 *
 * `client-ui-claude-code-mods` регистрирует в `conversation.input.dock` живую полосу:
 * Host присылает дерево узлов `Text`/`Box`/`Button`, нажатие кнопки идёт в
 * `claudeCodeMods.pressBand`. Здесь то же дерево рисуется нативно.
 */
object ClaudeCodeModsPluginUi {
    /** Bundle, при котором появляется полоса (субагенты Claude Code). */
    const val BUNDLE = "@deepseek-ai/dsh-subagent-claude-code"

    /**
     * Нарисовать полосу.
     *
     * @param snapshot текущий снимок; при `root == null` ничего не рисуется.
     * @param pressing нажатие обрабатывается (остальные кнопки выключены, видно «Выполняется»).
     * @param onPress нажатие кнопки: generation и actionId.
     */
    @Composable
    fun BandView(
        snapshot: ClaudeCodeBandSnapshot?,
        pressing: Boolean,
        onPress: (generation: Long, actionId: String) -> Unit,
    ) {
        val root = snapshot?.root ?: return
        val colors = LocalDshPanelColors.current
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(colors.bgModulePlatform)
                .border(0.5.dp, colors.borderL2, RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            NodeView(root, snapshot.generation, pressing, onPress)
        }
    }
}

/** Нарисовать узел (рекурсивно). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NodeView(
    node: BandNode,
    generation: Long,
    pressing: Boolean,
    onPress: (Long, String) -> Unit,
) {
    val colors = LocalDshPanelColors.current
    when (node) {
        is BandNode.Text -> Text(
            text = node.text,
            color = colorOrLabel(node.color),
            fontSize = 12.sp,
            lineHeight = 17.sp,
            fontWeight = if (node.bold) FontWeight.SemiBold else FontWeight.Normal,
            fontStyle = if (node.italic) FontStyle.Italic else FontStyle.Normal,
            textDecoration = if (node.underline) TextDecoration.Underline else TextDecoration.None,
            maxLines = Int.MAX_VALUE,
            overflow = TextOverflow.Ellipsis,
        )

        is BandNode.Box -> {
            val gap = if (node.gap > 0) node.gap.dp else 6.dp
            if (node.row) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(gap),
                    verticalArrangement = Arrangement.spacedBy(gap),
                ) {
                    node.children.forEach { child ->
                        Box(Modifier.align(Alignment.CenterVertically)) {
                            NodeView(child, generation, pressing, onPress)
                        }
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                    node.children.forEach { child ->
                        NodeView(child, generation, pressing, onPress)
                    }
                }
            }
        }

        is BandNode.Button -> {
            val actionId = node.actionId
            val enabled = !node.disabled && !pressing && !actionId.isNullOrBlank()
            Box(
                modifier = Modifier
                    .heightIn(min = 40.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(
                        if (enabled) colors.buttonPrimaryFill else colors.bgModulePlatform,
                    )
                    .border(0.5.dp, colors.borderL2, RoundedCornerShape(8.dp))
                    .clickable(enabled = enabled, role = Role.Button) {
                        if (actionId != null) onPress(generation, actionId)
                    }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = node.label,
                        color = if (enabled) colors.labelPrimaryForeground else colors.labelTertiary,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    node.hotkey?.let { hotkey ->
                        Text(
                            text = "[$hotkey]",
                            color = if (enabled) colors.labelPrimaryForeground.copy(alpha = 0.8f) else colors.labelTertiary,
                            fontSize = 10.5.sp,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/** `data-color` → цвет с учётом светлой/тёмной темы; без него — основной цвет текста. */
@Composable
private fun colorOrLabel(name: String?): Color {
    val dsh = Dsh.colors
    return name?.lowercase()?.let { candidate ->
        when (candidate) {
            "yellow" -> dsh.warn
            "red" -> dsh.danger
            "green" -> dsh.ok
            "cyan" -> if (dsh.isDark) Color(0xFF4FD1C5) else Color(0xFF0E7490)
            "blue" -> dsh.accent
            "magenta" -> if (dsh.isDark) Color(0xFFF472B6) else Color(0xFFBE185D)
            "gray", "grey" -> dsh.t3
            "white" -> if (dsh.isDark) Color(0xFFFDF6E3) else dsh.t1
            "black" -> if (dsh.isDark) dsh.t1 else Color(0xFF002B36)
            else -> null
        }
    } ?: LocalDshPanelColors.current.labelPrimary
}
