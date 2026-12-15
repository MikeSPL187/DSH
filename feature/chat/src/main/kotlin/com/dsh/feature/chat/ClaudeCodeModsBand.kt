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
import com.dsh.core.designsystem.DshSpace

/**
 * Нативный интерфейс плагина «Субагенты Claude Code»: полоса модов над полем ввода (DS 2.0).
 */
object ClaudeCodeModsPluginUi {
    /** Bundle, при котором появляется полоса (субагенты Claude Code). */
    const val BUNDLE = "@deepseek-ai/dsh-subagent-claude-code"

    @Composable
    fun BandView(
        snapshot: ClaudeCodeBandSnapshot?,
        pressing: Boolean,
        onPress: (generation: Long, actionId: String) -> Unit,
    ) {
        val root = snapshot?.root ?: return
        val c = Dsh.colors
        val shape = RoundedCornerShape(DshSpace.noteRadius)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp)
                .clip(shape)
                .background(c.low)
                .border(1.dp, c.line, shape)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            NodeView(root, snapshot.generation, pressing, onPress)
        }
    }
}

/** Нарисовать узел (рекурсивно) исключительно в токенах Дизайн-системы 2.0. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NodeView(
    node: BandNode,
    generation: Long,
    pressing: Boolean,
    onPress: (Long, String) -> Unit,
) {
    val c = Dsh.colors
    when (node) {
        is BandNode.Text -> Text(
            text = node.text,
            color = colorOrLabel(node.color),
            style = Dsh.type.footnote.copy(
                fontSize = 12.sp,
                lineHeight = 17.sp,
                fontWeight = if (node.bold) FontWeight.SemiBold else FontWeight.Normal,
                fontStyle = if (node.italic) FontStyle.Italic else FontStyle.Normal,
                textDecoration = if (node.underline) TextDecoration.Underline else TextDecoration.None,
            ),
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
            val shape = RoundedCornerShape(DshSpace.chipRadius)
            Box(
                modifier = Modifier
                    .heightIn(min = 40.dp)
                    .clip(shape)
                    .background(if (enabled) c.primaryBtn else c.low)
                    .border(1.dp, if (enabled) c.primaryBtn else c.line, shape)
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
                        color = if (enabled) Color.White else c.muted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    node.hotkey?.let { hotkey ->
                        Text(
                            text = "[$hotkey]",
                            color = if (enabled) Color.White.copy(alpha = 0.8f) else c.muted,
                            fontSize = 10.5.sp,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/** `data-color` → семантический токен `Dsh.colors` без захардкоженных ANSI hex-цветов. */
@Composable
private fun colorOrLabel(name: String?): Color {
    val c = Dsh.colors
    return when (name?.lowercase()) {
        "yellow" -> c.warn
        "red" -> c.danger
        "green" -> c.ok
        "cyan" -> c.accent2
        "blue", "magenta" -> c.accent
        "gray", "grey" -> c.muted
        "white" -> c.ink
        "black" -> c.soft
        else -> c.ink
    }
}
