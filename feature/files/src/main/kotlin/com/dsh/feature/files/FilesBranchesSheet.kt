package com.dsh.feature.files

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.launch

/**
 * Лист «Ветки и Worktrees»: переключение локальных веток, создание ветки,
 * изолированный fast-forward `git pull` и управление Git Worktrees.
 */
@Composable
fun ColumnScope.BranchesAndWorktreesSheet(
    git: FilesGit,
    onChanged: () -> Unit,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    val resources = LocalContext.current.resources
    var reloadTick by remember { mutableStateOf(0) }
    val branches by produceState<BranchesInfo?>(null, git, reloadTick) {
        value = runSuspendCatching { git.branches() }.getOrNull()
    }
    val worktrees by produceState<List<WorktreeRow>>(emptyList(), git, reloadTick) {
        value = runSuspendCatching { git.listWorktrees() }.getOrDefault(emptyList())
    }
    var newBranchName by remember { mutableStateOf("") }
    var newWorktreeName by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    val pulledMsg = stringResource(R.string.fs_pull_updated)
    val upToDateMsg = stringResource(R.string.fs_pull_uptodate)
    val pullFailedMsg = stringResource(R.string.fs_pull_failed)
    val wtCreatedMsg = stringResource(R.string.fs_wt_created)
    val wtRemovedMsg = stringResource(R.string.fs_wt_removed)

    Column(
        Modifier.fillMaxWidth().imePadding(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        DshSheetTitle(stringResource(R.string.fs_branches_worktrees_title))

        KBtn(
            stringResource(R.string.fs_pull_btn),
            {
                busy = true
                scope.launch {
                    val res = runSuspendCatching { git.pull() }.getOrElse { Result.failure(it) }
                    busy = false
                    res.fold(
                        onSuccess = { updated ->
                            onToast(if (updated) pulledMsg else upToDateMsg)
                            reloadTick++
                            onChanged()
                        },
                        onFailure = { onToast(it.message?.ifBlank { null } ?: pullFailedMsg) },
                    )
                }
            },
            Modifier.fillMaxWidth(),
            kind = BtnKind.Primary,
            icon = DshGlyphs.Down,
            height = 46.dp,
            radius = 14.dp,
            enabled = !busy,
            busy = busy,
        )

        Text(
            stringResource(R.string.fs_branches_section),
            style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.SemiBold, fontSize = 13.sp),
            color = c.t2,
        )
        branches?.branches.orEmpty().forEach { br ->
            val current = br == branches?.current
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (current) c.accentSoft else c.s2)
                    .clickable(enabled = !current && !busy, role = Role.Button) {
                        busy = true
                        scope.launch {
                            val res = runSuspendCatching { git.checkout(br) }.getOrElse { Result.failure(it) }
                            busy = false
                            if (res.isSuccess) {
                                onToast(resources.getString(R.string.fs_branch_switched, br))
                                reloadTick++
                                onChanged()
                            } else {
                                onToast(res.exceptionOrNull()?.message ?: "checkout failed")
                            }
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(DshGlyphs.Git, null, tint = if (current) c.accent else c.t2, modifier = Modifier.size(16.dp))
                Text(br, style = TextStyle(fontFamily = DshFonts.mono, fontSize = 13.5.sp), color = if (current) c.accent else c.t1, modifier = Modifier.weight(1f))
                if (current) Icon(DshGlyphs.Check, null, tint = c.accent, modifier = Modifier.size(16.dp))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.s2)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (newBranchName.isEmpty()) {
                    Text(stringResource(R.string.fs_branch_new_hint), style = TextStyle(fontFamily = DshFonts.mono, fontSize = 13.sp), color = c.t3)
                }
                BasicTextField(
                    value = newBranchName,
                    onValueChange = { newBranchName = it.trim().take(64) },
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = DshFonts.mono, fontSize = 13.sp, color = c.t1),
                    cursorBrush = SolidColor(c.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            KBtn(
                stringResource(R.string.fs_branch_create),
                {
                    val name = newBranchName.trim()
                    if (name.isEmpty()) return@KBtn
                    busy = true
                    scope.launch {
                        val res = runSuspendCatching { git.createBranch(name) }.getOrElse { Result.failure(it) }
                        busy = false
                        if (res.isSuccess) {
                            newBranchName = ""
                            onToast(resources.getString(R.string.fs_branch_switched, name))
                            reloadTick++
                            onChanged()
                        } else {
                            onToast(res.exceptionOrNull()?.message ?: "branch failed")
                        }
                    }
                },
                kind = BtnKind.Ghost,
                height = 44.dp,
                radius = 12.dp,
                enabled = newBranchName.isNotBlank() && !busy,
            )
        }

        Text(
            stringResource(R.string.fs_wt_section),
            style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.SemiBold, fontSize = 13.sp),
            color = c.t2,
            modifier = Modifier.padding(top = 4.dp),
        )
        if (worktrees.isEmpty()) {
            Text(stringResource(R.string.fs_wt_empty), style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.sp), color = c.t3)
        } else {
            worktrees.forEach { wt ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(c.s2)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            wt.branch.ifBlank { wt.head.take(7) } + if (wt.main) " (main)" else "",
                            style = TextStyle(fontFamily = DshFonts.mono, fontWeight = FontWeight.Medium, fontSize = 13.sp),
                            color = c.t1,
                        )
                        Text(wt.path, style = TextStyle(fontFamily = DshFonts.mono, fontSize = 11.5.sp), color = c.t3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (!wt.main) {
                        Box(
                            Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(enabled = !busy, role = Role.Button) {
                                    busy = true
                                    scope.launch {
                                        val res = runSuspendCatching { git.removeWorktree(wt.path) }.getOrElse { Result.failure(it) }
                                        busy = false
                                        if (res.isSuccess) {
                                            onToast(wtRemovedMsg)
                                            reloadTick++
                                            onChanged()
                                        } else {
                                            onToast(res.exceptionOrNull()?.message ?: "remove failed")
                                        }
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(DshGlyphs.Trash, stringResource(R.string.fs_wt_remove), tint = c.danger, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.s2)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (newWorktreeName.isEmpty()) {
                    Text(stringResource(R.string.fs_wt_new_hint), style = TextStyle(fontFamily = DshFonts.mono, fontSize = 13.sp), color = c.t3)
                }
                BasicTextField(
                    value = newWorktreeName,
                    onValueChange = { newWorktreeName = it.trim().take(48) },
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = DshFonts.mono, fontSize = 13.sp, color = c.t1),
                    cursorBrush = SolidColor(c.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            KBtn(
                stringResource(R.string.fs_wt_create),
                {
                    val name = newWorktreeName.trim()
                    if (name.isEmpty()) return@KBtn
                    busy = true
                    scope.launch {
                        val res = runSuspendCatching { git.createWorktree(name) }.getOrElse { Result.failure(it) }
                        busy = false
                        if (res.isSuccess) {
                            newWorktreeName = ""
                            onToast(wtCreatedMsg)
                            reloadTick++
                            onChanged()
                        } else {
                            onToast(res.exceptionOrNull()?.message ?: "worktree failed")
                        }
                    }
                },
                kind = BtnKind.Ghost,
                height = 44.dp,
                radius = 12.dp,
                enabled = newWorktreeName.isNotBlank() && !busy,
            )
        }

        KBtn(
            stringResource(R.string.fs_cancel),
            onDismiss,
            Modifier.fillMaxWidth(),
            kind = BtnKind.Ghost,
            height = 44.dp,
            radius = 14.dp,
        )
    }
}
