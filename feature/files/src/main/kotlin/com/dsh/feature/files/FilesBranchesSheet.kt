package com.dsh.feature.files

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.DshSpinner
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.launch

private enum class BranchSheetOp { PULL, CHECKOUT, CREATE_BRANCH, CREATE_WORKTREE, REMOVE_WORKTREE }

private sealed interface BranchesLoadState {
    data object Loading : BranchesLoadState
    data class Ready(val info: BranchesInfo) : BranchesLoadState
    data object Empty : BranchesLoadState
}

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
    val branchesState by produceState<BranchesLoadState>(BranchesLoadState.Loading, git, reloadTick) {
        val loaded = runSuspendCatching { git.branches() }.getOrNull()
        value = if (loaded != null && loaded.branches.isNotEmpty()) BranchesLoadState.Ready(loaded) else BranchesLoadState.Empty
    }
    val worktrees by produceState<List<WorktreeRow>?>(null, git, reloadTick) {
        value = runSuspendCatching { git.listWorktrees() }.getOrDefault(emptyList())
    }
    var newBranchName by remember { mutableStateOf("") }
    var newWorktreeName by remember { mutableStateOf("") }
    var activeOp by remember { mutableStateOf<BranchSheetOp?>(null) }
    var pendingRemoveWorktreePath by remember { mutableStateOf<String?>(null) }
    val busy = activeOp != null

    val pulledMsg = stringResource(R.string.fs_pull_updated)
    val upToDateMsg = stringResource(R.string.fs_pull_uptodate)
    val pullFailedMsg = stringResource(R.string.fs_pull_failed)
    val checkoutFailedMsg = stringResource(R.string.fs_checkout_failed)
    val branchCreateFailedMsg = stringResource(R.string.fs_branch_create_failed)
    val wtCreatedMsg = stringResource(R.string.fs_wt_created)
    val wtRemovedMsg = stringResource(R.string.fs_wt_removed)
    val wtRemoveFailedMsg = stringResource(R.string.fs_wt_remove_failed)
    val wtCreateFailedMsg = stringResource(R.string.fs_wt_create_failed)
    val branchHint = stringResource(R.string.fs_branch_new_hint)
    val wtHint = stringResource(R.string.fs_wt_new_hint)

    Column(
        Modifier.fillMaxWidth().imePadding(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        DshSheetTitle(stringResource(R.string.fs_branches_worktrees_title))

        KBtn(
            stringResource(R.string.fs_pull_btn),
            {
                activeOp = BranchSheetOp.PULL
                scope.launch {
                    val res = try {
                        runSuspendCatching { git.pull() }.getOrElse { Result.failure(it) }
                    } finally {
                        activeOp = null
                    }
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
            busy = activeOp == BranchSheetOp.PULL,
        )

        Text(
            stringResource(R.string.fs_branches_section),
            style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.SemiBold, fontSize = 13.sp),
            color = c.t2,
        )
        when (val bs = branchesState) {
            BranchesLoadState.Loading -> Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DshSpinner(color = c.accent, size = 14.dp, stroke = 2.dp)
                Text(stringResource(R.string.fs_branches_loading), style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.sp), color = c.t3)
            }
            BranchesLoadState.Empty -> Text(
                stringResource(R.string.fs_branches_empty),
                style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.sp),
                color = c.t3,
            )
            is BranchesLoadState.Ready -> bs.info.branches.forEach { br ->
                val current = br == bs.info.current
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (current) c.accentSoft else c.s2)
                        .clickable(enabled = !current && !busy, role = Role.Button) {
                            activeOp = BranchSheetOp.CHECKOUT
                            scope.launch {
                                val res = try {
                                    runSuspendCatching { git.checkout(br) }.getOrElse { Result.failure(it) }
                                } finally {
                                    activeOp = null
                                }
                                if (res.isSuccess) {
                                    onToast(resources.getString(R.string.fs_branch_switched, br))
                                    reloadTick++
                                    onChanged()
                                } else {
                                    onToast(res.exceptionOrNull()?.message?.ifBlank { null } ?: checkoutFailedMsg)
                                }
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(DshGlyphs.Git, null, tint = if (current) c.accent else c.t2, modifier = Modifier.size(16.dp))
                    Text(
                        br,
                        style = TextStyle(fontFamily = DshFonts.mono, fontSize = 13.5.sp),
                        color = if (current) c.accent else c.t1,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (current) Icon(DshGlyphs.Check, null, tint = c.accent, modifier = Modifier.size(16.dp))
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
                if (newBranchName.isEmpty()) {
                    Text(
                        branchHint,
                        style = TextStyle(fontFamily = DshFonts.mono, fontSize = 13.sp),
                        color = c.t3,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = newBranchName,
                    onValueChange = { newBranchName = it.trim().take(64) },
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = DshFonts.mono, fontSize = 13.sp, color = c.t1),
                    cursorBrush = SolidColor(c.accent),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = branchHint },
                )
            }
            KBtn(
                stringResource(R.string.fs_branch_create),
                {
                    val name = newBranchName.trim()
                    if (name.isEmpty()) return@KBtn
                    activeOp = BranchSheetOp.CREATE_BRANCH
                    scope.launch {
                        val res = try {
                            runSuspendCatching { git.createBranch(name) }.getOrElse { Result.failure(it) }
                        } finally {
                            activeOp = null
                        }
                        if (res.isSuccess) {
                            newBranchName = ""
                            onToast(resources.getString(R.string.fs_branch_switched, name))
                            reloadTick++
                            onChanged()
                        } else {
                            onToast(res.exceptionOrNull()?.message?.ifBlank { null } ?: branchCreateFailedMsg)
                        }
                    }
                },
                kind = BtnKind.Ghost,
                height = 44.dp,
                radius = 12.dp,
                enabled = newBranchName.isNotBlank() && !busy,
                busy = activeOp == BranchSheetOp.CREATE_BRANCH,
            )
        }

        Text(
            stringResource(R.string.fs_wt_section),
            style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.SemiBold, fontSize = 13.sp),
            color = c.t2,
            modifier = Modifier.padding(top = 4.dp),
        )
        val loadedWorktrees = worktrees
        if (loadedWorktrees == null) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DshSpinner(color = c.accent, size = 14.dp, stroke = 2.dp)
                Text(stringResource(R.string.fs_wt_loading), style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.sp), color = c.t3)
            }
        } else {
            loadedWorktrees.forEach { wt ->
                val wtLabel = wt.branch.ifBlank { wt.head.take(7) }
                val confirmingRemove = pendingRemoveWorktreePath == wt.path
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
                                if (wt.main) stringResource(R.string.fs_wt_main_badge, wtLabel) else wtLabel,
                                style = TextStyle(fontFamily = DshFonts.mono, fontWeight = FontWeight.Medium, fontSize = 13.sp),
                                color = c.t1,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(wt.path, style = TextStyle(fontFamily = DshFonts.mono, fontSize = 11.5.sp), color = c.t3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (!wt.main) {
                            Box(
                                Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(enabled = !busy, role = Role.Button) {
                                        pendingRemoveWorktreePath = if (confirmingRemove) null else wt.path
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(DshGlyphs.Trash, stringResource(R.string.fs_wt_remove), tint = c.danger, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                    if (!wt.main && confirmingRemove) {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(c.dangerSoft)
                                .border(1.dp, c.danger.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                stringResource(R.string.fs_wt_remove_confirm, wtLabel),
                                style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.sp, lineHeight = 18.sp),
                                color = c.danger,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                KBtn(
                                    stringResource(R.string.fs_cancel),
                                    { pendingRemoveWorktreePath = null },
                                    Modifier.weight(1f),
                                    kind = BtnKind.Ghost,
                                    height = 40.dp,
                                    radius = 10.dp,
                                    fontSize = 13.sp,
                                    enabled = !busy,
                                )
                                DshButton(
                                    stringResource(R.string.fs_delete),
                                    {
                                        if (busy) return@DshButton
                                        pendingRemoveWorktreePath = null
                                        activeOp = BranchSheetOp.REMOVE_WORKTREE
                                        scope.launch {
                                            val res = try {
                                                runSuspendCatching { git.removeWorktree(wt.path) }.getOrElse { Result.failure(it) }
                                            } finally {
                                                activeOp = null
                                            }
                                            if (res.isSuccess) {
                                                onToast(wtRemovedMsg)
                                                reloadTick++
                                                onChanged()
                                            } else {
                                                onToast(res.exceptionOrNull()?.message?.ifBlank { null } ?: wtRemoveFailedMsg)
                                            }
                                        }
                                    },
                                    Modifier.weight(1.2f),
                                    kind = DshButtonKind.Danger,
                                    enabled = !busy,
                                )
                            }
                        }
                    }
                }
            }
            if (loadedWorktrees.none { !it.main }) {
                Text(stringResource(R.string.fs_wt_empty), style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.sp), color = c.t3)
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
                    Text(
                        wtHint,
                        style = TextStyle(fontFamily = DshFonts.mono, fontSize = 13.sp),
                        color = c.t3,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = newWorktreeName,
                    onValueChange = { newWorktreeName = it.trim().take(48) },
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = DshFonts.mono, fontSize = 13.sp, color = c.t1),
                    cursorBrush = SolidColor(c.accent),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = wtHint },
                )
            }
            KBtn(
                stringResource(R.string.fs_wt_create),
                {
                    val name = newWorktreeName.trim()
                    if (name.isEmpty()) return@KBtn
                    activeOp = BranchSheetOp.CREATE_WORKTREE
                    scope.launch {
                        val res = try {
                            runSuspendCatching { git.createWorktree(name) }.getOrElse { Result.failure(it) }
                        } finally {
                            activeOp = null
                        }
                        if (res.isSuccess) {
                            newWorktreeName = ""
                            onToast(wtCreatedMsg)
                            reloadTick++
                            onChanged()
                        } else {
                            onToast(res.exceptionOrNull()?.message?.ifBlank { null } ?: wtCreateFailedMsg)
                        }
                    }
                },
                kind = BtnKind.Ghost,
                height = 44.dp,
                radius = 12.dp,
                enabled = newWorktreeName.isNotBlank() && !busy,
                busy = activeOp == BranchSheetOp.CREATE_WORKTREE,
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
