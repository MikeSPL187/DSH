package com.dsh.feature.chat

import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dsh.core.data.AgentMemory
import com.dsh.core.data.MemoryIssue
import com.dsh.core.data.MemoryProposal
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshGlyphs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal fun memoryIssueMessage(ctx: Context, issue: MemoryIssue): String = when (issue) {
    MemoryIssue.SECRET -> ctx.getString(com.dsh.core.designsystem.R.string.ds_mem_err_secret)
    MemoryIssue.DUPLICATE -> ctx.getString(com.dsh.core.designsystem.R.string.ds_mem_err_dup)
    MemoryIssue.TOO_LONG -> if (AgentMemory.state.value.facts.size >= AgentMemory.MAX_FACTS) {
        ctx.getString(com.dsh.core.designsystem.R.string.ds_mem_err_full)
    } else {
        ctx.getString(R.string.mem_err_too_long)
    }
    MemoryIssue.EMPTY, MemoryIssue.IO_ERROR -> ctx.getString(R.string.mem_err_save_failed)
}

/**
 * Карточка предложения запомнить факт (`<dsh-memory>`) в Дизайн-системе 2.0 (`DshBox`, плоская иконка Lucide `21dp`).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MemoryProposalCard(messageId: String, p: MemoryProposal, project: String?, onOpenMemory: () -> Unit) {
    val c = Dsh.colors
    val ctx = LocalContext.current
    val canonicalId = hostMessageIdOf(messageId)
    val state by AgentMemory.state.collectAsState()
    val where = if (p.project) project else null
    val saved = state.facts.any { it.project == where && it.text.equals(p.text, ignoreCase = true) }
    val handled = canonicalId in state.handled || messageId in state.handled
    val projectName = where?.let { File(it).name }
    AnimatedVisibility(saved || !handled, exit = fadeOut() + shrinkVertically()) {
        DshBox(
            padding = 14.dp,
            modifier = Modifier.padding(bottom = 16.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                Icon(DshGlyphs.Mem, null, tint = c.soft, modifier = Modifier.padding(top = 2.dp).size(21.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    val label = when {
                        saved && projectName != null -> stringResource(R.string.mem_card_label_project_saved, projectName)
                        saved -> stringResource(R.string.mem_card_label_saved)
                        projectName != null -> stringResource(R.string.mem_card_label_project, projectName)
                        else -> stringResource(R.string.mem_card_label)
                    }
                    Text(label, style = Dsh.type.footnote, color = c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(p.text, style = Dsh.type.body, color = c.ink)
                }
            }
            val memScope = rememberCoroutineScope()
            AnimatedContent(saved, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "mem") { done ->
                if (done) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.align(Alignment.CenterVertically).padding(end = 4.dp),
                        ) {
                            Icon(DshGlyphs.CircleCheck, null, tint = c.ok, modifier = Modifier.size(18.dp))
                            Text(
                                stringResource(if (state.auto) R.string.mem_card_auto_done else R.string.mem_card_done),
                                style = Dsh.type.callout,
                                color = c.ok,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Row(
                            modifier = Modifier.align(Alignment.CenterVertically),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            LinkBtn(stringResource(R.string.mem_card_open), onOpenMemory)
                            LinkBtn(stringResource(R.string.mem_card_undo)) {
                                memScope.launch(Dispatchers.IO) {
                                    AgentMemory.forget(p.text, where)
                                    AgentMemory.markHandled(canonicalId)
                                }
                            }
                        }
                    }
                } else {
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                        DshButton(
                            text = stringResource(R.string.mem_card_no),
                            onClick = { memScope.launch(Dispatchers.IO) { AgentMemory.markHandled(canonicalId) } },
                            kind = DshButtonKind.Ghost,
                            modifier = Modifier.height(42.dp),
                        )
                        DshButton(
                            text = stringResource(R.string.mem_card_yes),
                            onClick = {
                                memScope.launch {
                                    val err = withContext(Dispatchers.IO) {
                                        val res = AgentMemory.add(p.text, fromChat = true, project = where)
                                        if (res == null) AgentMemory.markHandled(canonicalId)
                                        res
                                    }
                                    if (err != null) {
                                        Toast.makeText(ctx, memoryIssueMessage(ctx, err), Toast.LENGTH_LONG).show()
                                    }
                                }
                            },
                            kind = DshButtonKind.Primary,
                            modifier = Modifier.height(42.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LinkBtn(text: String, onClick: () -> Unit) {
    Box(
        Modifier.height(40.dp).clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = Dsh.type.callout, color = Dsh.colors.accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
