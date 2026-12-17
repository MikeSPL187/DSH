package com.dsh.feature.files

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshFlatRows
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshRow2
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.DshSpinner
import com.dsh.core.designsystem.DshTabs
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.launch

private enum class BranchSheetOp { PULL, CHECKOUT, CREATE_BRANCH, CREATE_WORKTREE, REMOVE_WORKTREE }

private sealed interface BranchSheetStep {
    data object List : BranchSheetStep
    data object CreateBranch : BranchSheetStep
    data object CreateWorktree : BranchSheetStep
    data class DirtySwitchGuard(val targetBranch: String, val isRemote: Boolean) : BranchSheetStep
    data class ConfirmRemoveWorktree(val row: WorktreeRow, val forceRequiredFromError: Boolean = false) : BranchSheetStep
}

private sealed interface BranchesLoadState {
    data object Loading : BranchesLoadState
    data class Ready(val info: BranchesInfo) : BranchesLoadState
    data object Empty : BranchesLoadState
}

/**
 * Лист «Ветки и Worktrees» (`20-3`, `20-4`, `48-1..48-4`) в Дизайн-системе 2.0:
 * вкладки `Локальные | Удалённые | Worktrees`, защита от переключения ветки с правками (`48-3`),
 * создание worktree с выбором базовой ветки (`48-2`) и безопасное удаление (`48-4`).
 */
@Composable
fun ColumnScope.BranchesAndWorktreesSheet(
    git: FilesGit,
    onChanged: () -> Unit,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit,
    currentChanges: List<GitChange> = emptyList(),
    onReviewChanges: (() -> Unit)? = null,
    onOpenWorktree: ((WorktreeRow) -> Unit)? = null,
) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    val resources = LocalContext.current.resources
    var reloadTick by remember { mutableIntStateOf(0) }
    var activeTab by remember { mutableIntStateOf(0) }
    var step by remember { mutableStateOf<BranchSheetStep>(BranchSheetStep.List) }
    var activeOp by remember { mutableStateOf<BranchSheetOp?>(null) }
    val busy = activeOp != null

    val branchesState by produceState<BranchesLoadState>(BranchesLoadState.Loading, git, reloadTick) {
        val loaded = runSuspendCatching { git.branches() }.getOrNull()
        value = if (loaded != null && (loaded.branches.isNotEmpty() || loaded.remoteBranches.isNotEmpty())) {
            BranchesLoadState.Ready(loaded)
        } else {
            BranchesLoadState.Empty
        }
    }
    val worktrees by produceState<List<WorktreeRow>?>(null, git, reloadTick) {
        value = runSuspendCatching { git.listWorktrees() }.getOrDefault(emptyList())
    }
    val loadedInfo = (branchesState as? BranchesLoadState.Ready)?.info

    val pulledMsg = stringResource(R.string.fs_pull_updated)
    val upToDateMsg = stringResource(R.string.fs_pull_uptodate)
    val pullFailedMsg = stringResource(R.string.fs_pull_failed)
    val checkoutFailedMsg = stringResource(R.string.fs_checkout_failed)
    val branchCreateFailedMsg = stringResource(R.string.fs_branch_create_failed)
    val wtCreatedMsg = stringResource(R.string.fs_wt_created)
    val wtRemovedMsg = stringResource(R.string.fs_wt_removed)
    val wtRemoveFailedMsg = stringResource(R.string.fs_wt_remove_failed)
    val wtCreateFailedMsg = stringResource(R.string.fs_wt_create_failed)

    fun performCheckout(target: String) {
        if (busy) return
        activeOp = BranchSheetOp.CHECKOUT
        scope.launch {
            val res = try {
                runSuspendCatching { git.checkout(target) }.getOrElse { Result.failure(it) }
            } finally {
                activeOp = null
            }
            if (res.isSuccess) {
                onToast(resources.getString(R.string.fs_branch_switched, target))
                step = BranchSheetStep.List
                reloadTick++
                onChanged()
            } else {
                onToast(res.exceptionOrNull()?.message?.ifBlank { null } ?: checkoutFailedMsg)
            }
        }
    }

    Column(Modifier.fillMaxWidth().imePadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when (val currentStep = step) {
            BranchSheetStep.CreateBranch -> CreateLocalBranchStep(
                busy = activeOp == BranchSheetOp.CREATE_BRANCH,
                onBack = { step = BranchSheetStep.List },
                onCreate = { name ->
                    if (busy) return@CreateLocalBranchStep
                    activeOp = BranchSheetOp.CREATE_BRANCH
                    scope.launch {
                        val res = try {
                            runSuspendCatching { git.createBranch(name) }.getOrElse { Result.failure(it) }
                        } finally {
                            activeOp = null
                        }
                        if (res.isSuccess) {
                            onToast(resources.getString(R.string.fs_branch_switched, name))
                            step = BranchSheetStep.List
                            reloadTick++
                            onChanged()
                        } else {
                            onToast(res.exceptionOrNull()?.message?.ifBlank { null } ?: branchCreateFailedMsg)
                        }
                    }
                },
            )

            BranchSheetStep.CreateWorktree -> CreateWorktreeStep(
                localBranches = loadedInfo?.branches.orEmpty(),
                currentBranch = loadedInfo?.current.orEmpty(),
                busy = activeOp == BranchSheetOp.CREATE_WORKTREE,
                onBack = { step = BranchSheetStep.List },
                onCreate = { name, from ->
                    if (busy) return@CreateWorktreeStep
                    activeOp = BranchSheetOp.CREATE_WORKTREE
                    scope.launch {
                        val res = try {
                            runSuspendCatching { git.createWorktreeFrom(name, from) }.getOrElse { Result.failure(it) }
                        } finally {
                            activeOp = null
                        }
                        if (res.isSuccess) {
                            onToast(wtCreatedMsg)
                            step = BranchSheetStep.List
                            activeTab = 2
                            reloadTick++
                            onChanged()
                        } else {
                            onToast(res.exceptionOrNull()?.message?.ifBlank { null } ?: wtCreateFailedMsg)
                        }
                    }
                },
            )

            is BranchSheetStep.DirtySwitchGuard -> DirtySwitchGuardStep(
                currentBranch = loadedInfo?.current.orEmpty(),
                targetBranch = currentStep.targetBranch,
                changes = currentChanges,
                busy = activeOp == BranchSheetOp.CHECKOUT,
                onReviewChanges = onReviewChanges,
                onSwitchAnyway = { performCheckout(currentStep.targetBranch) },
                onStay = { step = BranchSheetStep.List },
            )

            is BranchSheetStep.ConfirmRemoveWorktree -> RemoveWorktreeStep(
                row = currentStep.row,
                busy = activeOp == BranchSheetOp.REMOVE_WORKTREE,
                forceRequiredFromError = currentStep.forceRequiredFromError,
                onCancel = { step = BranchSheetStep.List },
                onConfirm = { force ->
                    if (busy) return@RemoveWorktreeStep
                    activeOp = BranchSheetOp.REMOVE_WORKTREE
                    scope.launch {
                        val res = try {
                            runSuspendCatching { git.removeWorktree(currentStep.row.path, force = force) }.getOrElse { Result.failure(it) }
                        } finally {
                            activeOp = null
                        }
                        if (res.isSuccess) {
                            onToast(wtRemovedMsg)
                            step = BranchSheetStep.List
                            reloadTick++
                            onChanged()
                        } else {
                            val msg = res.exceptionOrNull()?.message?.ifBlank { null } ?: wtRemoveFailedMsg
                            val looksDirty = !force && (
                                msg.contains("modified", ignoreCase = true) ||
                                    msg.contains("untracked", ignoreCase = true) ||
                                    msg.contains("--force", ignoreCase = true)
                                )
                            if (looksDirty) {
                                step = currentStep.copy(forceRequiredFromError = true)
                            }
                            onToast(msg)
                        }
                    }
                },
            )

            BranchSheetStep.List -> {
                DshSheetTitle(stringResource(R.string.fs_branches_worktrees_title), onClose = onDismiss)
                DshTabs(
                    tabs = listOf(
                        stringResource(R.string.fs_branches_tab_local),
                        stringResource(R.string.fs_branches_tab_remote),
                        stringResource(R.string.fs_branches_tab_wt),
                    ),
                    selectedIndex = activeTab,
                    onSelect = { activeTab = it },
                    scrollable = false,
                )

                when (activeTab) {
                    0 -> LocalBranchesTab(
                        branchesState = branchesState,
                        busy = busy,
                        pulling = activeOp == BranchSheetOp.PULL,
                        onPull = {
                            if (busy) return@LocalBranchesTab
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
                        onSelectBranch = { br ->
                            if (currentChanges.isNotEmpty()) {
                                step = BranchSheetStep.DirtySwitchGuard(br, isRemote = false)
                            } else {
                                performCheckout(br)
                            }
                        },
                        onNewBranch = { step = BranchSheetStep.CreateBranch },
                        onAddWorktree = { step = BranchSheetStep.CreateWorktree },
                    )

                    1 -> RemoteBranchesTab(
                        branchesState = branchesState,
                        busy = busy,
                        onSelectRemote = { remoteBranch ->
                            if (currentChanges.isNotEmpty()) {
                                step = BranchSheetStep.DirtySwitchGuard(remoteBranch, isRemote = true)
                            } else {
                                performCheckout(remoteBranch)
                            }
                        },
                    )

                    else -> WorktreesTab(
                        worktrees = worktrees,
                        busy = busy,
                        onOpen = { wt -> onOpenWorktree?.invoke(wt) },
                        onRequestRemove = { wt -> step = BranchSheetStep.ConfirmRemoveWorktree(wt) },
                        onAddWorktree = { step = BranchSheetStep.CreateWorktree },
                    )
                }
            }
        }
    }
}

@Composable
private fun LocalBranchesTab(
    branchesState: BranchesLoadState,
    busy: Boolean,
    pulling: Boolean,
    onPull: () -> Unit,
    onSelectBranch: (String) -> Unit,
    onNewBranch: () -> Unit,
    onAddWorktree: () -> Unit,
) {
    val c = Dsh.colors
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when (branchesState) {
            BranchesLoadState.Loading -> LoadingInline(stringResource(R.string.fs_branches_loading))
            BranchesLoadState.Empty -> Text(stringResource(R.string.fs_branches_empty), style = Dsh.type.callout, color = c.muted)
            is BranchesLoadState.Ready -> {
                val branches = branchesState.info.branches
                if (branches.isEmpty()) {
                    Text(stringResource(R.string.fs_branches_empty), style = Dsh.type.callout, color = c.muted)
                } else {
                    DshFlatRows(topRule = false, bottomRule = true) {
                        branches.forEach { br ->
                            val current = br == branchesState.info.current
                            row {
                                DshRow2(
                                    title = br,
                                    icon = DshGlyphs.Git,
                                    selected = current,
                                    dense = true,
                                    trailing = if (current) {
                                        { Icon(DshGlyphs.Check, null, tint = c.accent, modifier = Modifier.size(18.dp)) }
                                    } else null,
                                    onClick = if (!current && !busy) ({ onSelectBranch(br) }) else null,
                                )
                            }
                        }
                    }
                }
            }
        }
        DshButton(stringResource(R.string.fs_br_title), onNewBranch, Modifier.fillMaxWidth(), kind = DshButtonKind.Primary, icon = DshGlyphs.Plus, enabled = !busy)
        val pullLabel = stringResource(R.string.fs_pull_btn)
        val wtAddLabel = stringResource(R.string.fs_wt_add_btn)
        com.dsh.core.designsystem.DshAdaptiveButtonPair(
            firstLabel = pullLabel,
            secondLabel = wtAddLabel,
            firstHasIcon = true,
            secondHasIcon = true,
            spacing = 8.dp,
            first = { mod -> DshButton(pullLabel, onPull, mod, kind = DshButtonKind.Ghost, icon = DshGlyphs.Down, enabled = !busy, busy = pulling) },
            second = { mod -> DshButton(wtAddLabel, onAddWorktree, mod, kind = DshButtonKind.Ghost, icon = DshGlyphs.FolderGit, enabled = !busy) },
        )
    }
}

@Composable
private fun RemoteBranchesTab(
    branchesState: BranchesLoadState,
    busy: Boolean,
    onSelectRemote: (String) -> Unit,
) {
    val c = Dsh.colors
    when (branchesState) {
        BranchesLoadState.Loading -> LoadingInline(stringResource(R.string.fs_branches_loading))
        BranchesLoadState.Empty -> Text(stringResource(R.string.fs_branches_remote_empty), style = Dsh.type.callout, color = c.muted, modifier = Modifier.padding(vertical = 8.dp))
        is BranchesLoadState.Ready -> {
            val remotes = branchesState.info.remoteBranches
            if (remotes.isEmpty()) {
                Text(stringResource(R.string.fs_branches_remote_empty), style = Dsh.type.callout, color = c.muted, modifier = Modifier.padding(vertical = 8.dp))
            } else {
                DshFlatRows(topRule = false, bottomRule = true) {
                    remotes.forEach { br ->
                        row {
                            DshRow2(
                                title = br,
                                icon = DshGlyphs.Globe,
                                chevron = true,
                                dense = true,
                                onClick = if (!busy) ({ onSelectRemote(br) }) else null,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WorktreesTab(
    worktrees: List<WorktreeRow>?,
    busy: Boolean,
    onOpen: (WorktreeRow) -> Unit,
    onRequestRemove: (WorktreeRow) -> Unit,
    onAddWorktree: () -> Unit,
) {
    val c = Dsh.colors
    val activeLabel = stringResource(R.string.fs_wt_active)
    val cleanLabel = stringResource(R.string.fs_wt_clean)
    val removeLabel = stringResource(R.string.fs_wt_remove)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (worktrees == null) {
            LoadingInline(stringResource(R.string.fs_wt_loading))
        } else {
            val entries = worktrees.map { wt ->
                val folder = wt.path.trimEnd('/').substringAfterLast('/').ifBlank { wt.branch }
                val branchLabel = wt.branch.ifBlank { wt.head.take(7) }
                val statusLabel = when {
                    wt.main -> activeLabel
                    wt.dirtyCount == 0 -> cleanLabel
                    wt.dirtyCount > 0 -> stringResource(R.string.fs_wt_dirty_n, wt.dirtyCount)
                    else -> null
                }
                val subtitle = listOfNotNull(branchLabel, statusLabel).joinToString(" · ")
                Triple(wt, if (wt.main) stringResource(R.string.fs_wt_main_badge, folder) else folder, subtitle)
            }
            DshFlatRows(topRule = false, bottomRule = true) {
                entries.forEach { (wt, title, subtitle) ->
                    row {
                        DshRow2(
                            title = title,
                            subtitle = subtitle,
                            icon = DshGlyphs.FolderGit,
                            selected = wt.main,
                            dense = true,
                            onClick = { onOpen(wt) },
                            trailing = if (!wt.main) {
                                {
                                    IconBtn(DshGlyphs.Trash, removeLabel, size = 40.dp, tint = c.danger) {
                                        if (!busy) onRequestRemove(wt)
                                    }
                                }
                            } else null,
                        )
                    }
                }
            }
            if (worktrees.none { !it.main }) {
                Text(stringResource(R.string.fs_wt_empty), style = Dsh.type.footnote, color = c.muted)
            }
        }
        DshButton(stringResource(R.string.fs_wt_add_btn), onAddWorktree, Modifier.fillMaxWidth(), kind = DshButtonKind.Primary, icon = DshGlyphs.Plus, enabled = !busy)
    }
}

@Composable
private fun LoadingInline(label: String) {
    val c = Dsh.colors
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        DshSpinner(color = c.accent, size = 15.dp, stroke = 2.dp)
        Text(label, style = Dsh.type.callout, color = c.muted)
    }
}
