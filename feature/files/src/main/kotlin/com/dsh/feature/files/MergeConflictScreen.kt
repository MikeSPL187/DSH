package com.dsh.feature.files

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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshCodeBlock
import com.dsh.core.designsystem.DshDivider
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshScreenTitle
import com.dsh.core.designsystem.DshSectionLabel
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTag
import com.dsh.core.designsystem.LocalCodeFontSize
import com.dsh.core.model.WorkspacePathGuard
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private data class LoadedConflictDoc(
    val doc: EditDoc,
    val parsed: ParsedConflictFile,
)

/**
 * Экран разрешения конфликтов слияния `58-3` в Дизайн-системе 2.0:
 * загрузка через [openForEdit], разбор ханков через [parseMergeConflicts], выбор стратегии на каждый блок,
 * ручное редактирование результата, атомарная запись [saveEdit] (с проверкой [FileStamp]) и `git add`.
 */
@Composable
internal fun MergeConflictScreen(
    file: File,
    root: File,
    path: String,
    git: FilesGit?,
    version: Int,
    onClose: () -> Unit,
    onOpenEditor: () -> Unit,
    onResolved: () -> Unit,
    onToast: (String) -> Unit,
) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    val codeSp = LocalCodeFontSize.current
    val ext = remember(path) { path.substringAfterLast('.', "").lowercase() }
    val fileName = remember(path) { path.substringAfterLast('/') }

    var reloadTick by remember(path) { mutableIntStateOf(0) }
    val loaded by produceState<Result<LoadedConflictDoc>?>(null, file, root, path, version, reloadTick) {
        value = null
        val opened = withContext(Dispatchers.IO) { openForEdit(file, root) }
        value = opened.map { doc ->
            val parsed = withContext(Dispatchers.Default) { parseMergeConflicts(doc.text) }
            LoadedConflictDoc(doc, parsed)
        }
    }

    val choices = remember(file, path, version, reloadTick) { mutableStateMapOf<Int, ConflictChoice>() }
    val manualTexts = remember(file, path, version, reloadTick) { mutableStateMapOf<Int, String>() }
    var activeIdx by remember(file, path, version, reloadTick) { mutableIntStateOf(0) }
    var saving by remember(file, path) { mutableStateOf(false) }

    val markersRemainMsg = stringResource(R.string.fs_mc_markers_remain)
    val resolvedMsg = stringResource(R.string.fs_mc_resolved)
    val stageFailedMsg = stringResource(R.string.fs_mc_stage_failed)
    val conflictDiskMsg = stringResource(R.string.fe_conflict_hint)

    Column(Modifier.fillMaxSize().background(c.bg).imePadding()) {
        val state = loaded
        if (state == null) {
            Box(Modifier.weight(1f).fillMaxWidth())
            return@Column
        }
        val docAndParsed = state.getOrNull()
        if (docAndParsed == null) {
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(ViewPadding),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                DshScreenTitle(title = stringResource(R.string.fs_mc_title))
                DshNote(text = stringResource(R.string.fe_unreadable), kind = DshNoteKind.Danger)
                DshButton(text = stringResource(R.string.fs_mc_later), onClick = onClose, kind = DshButtonKind.Ghost, modifier = Modifier.fillMaxWidth())
            }
            return@Column
        }

        val doc = docAndParsed.doc
        val parsed = docAndParsed.parsed
        val hunks = parsed.hunks
        val safeIdx = if (hunks.isEmpty()) 0 else activeIdx.coerceIn(0, hunks.lastIndex)

        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DshSpace.screenMargin, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            DshScreenTitle(title = stringResource(R.string.fs_mc_title))

            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(DshSpace.chipRadius))
                        .background(c.low)
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(DshGlyphs.GitMerge, contentDescription = null, tint = c.danger, modifier = Modifier.size(16.dp))
                    Text(fileName, style = Dsh.type.callout.copy(fontWeight = FontWeight.Medium), color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (hunks.isNotEmpty()) {
                    DshTag(text = "${safeIdx + 1} / ${hunks.size}", bg = c.blueSoft, ink = c.accent)
                }
                if (hunks.size > 1) {
                    IconBtn(DshGlyphs.Left, stringResource(R.string.fs_mc_prev), size = 44.dp, tint = if (safeIdx > 0) c.ink else c.muted) {
                        if (safeIdx > 0) activeIdx = safeIdx - 1
                    }
                    IconBtn(DshGlyphs.Right, stringResource(R.string.fs_mc_next), size = 44.dp, tint = if (safeIdx < hunks.lastIndex) c.ink else c.muted) {
                        if (safeIdx < hunks.lastIndex) activeIdx = safeIdx + 1
                    }
                }
            }

            if (parsed.malformed || hunks.isEmpty()) {
                DshNote(
                    text = if (parsed.malformed) stringResource(R.string.fs_mc_malformed) else stringResource(R.string.fs_mc_no_markers),
                    kind = if (parsed.malformed) DshNoteKind.Warn else DshNoteKind.Info,
                )
                DshButton(
                    text = stringResource(R.string.fs_mc_open_editor),
                    onClick = onOpenEditor,
                    kind = DshButtonKind.Ghost,
                    icon = DshGlyphs.Pencil,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!parsed.malformed && !hasConflictMarkers(doc.text) && git != null) {
                    DshButton(
                        text = stringResource(R.string.fs_mc_mark_resolved),
                        onClick = {
                            if (saving) return@DshButton
                            saving = true
                            scope.launch {
                                val outcome = try {
                                    val verifiedClean = withContext(Dispatchers.IO) {
                                        if (!WorkspacePathGuard.isSafeTarget(file, root)) return@withContext -1
                                        if (stampOf(file) != doc.stamp) return@withContext 0
                                        val latest = openForEdit(file, root).getOrNull()?.text ?: return@withContext -1
                                        if (hasConflictMarkers(latest)) 0 else 1
                                    }
                                    when {
                                        verifiedClean == 0 -> 0
                                        verifiedClean < 0 -> -1
                                        runSuspendCatching { git.resolveConflict(path) }.getOrDefault(false) -> 1
                                        else -> -1
                                    }
                                } finally {
                                    saving = false
                                }
                                when (outcome) {
                                    1 -> {
                                        onToast(resolvedMsg)
                                        onResolved()
                                    }
                                    0 -> {
                                        onToast(conflictDiskMsg)
                                        reloadTick++
                                    }
                                    else -> onToast(stageFailedMsg)
                                }
                            }
                        },
                        kind = DshButtonKind.Primary,
                        busy = saving,
                        enabled = !saving,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            } else {
                val hunk = hunks[safeIdx]
                val choice = choices[hunk.id] ?: ConflictChoice.CURRENT
                val currentCode = remember(hunk) { hunk.currentLines.joinToString("\n") }
                val incomingCode = remember(hunk) { hunk.incomingLines.joinToString("\n") }
                val resultLines = remember(hunk, choice, manualTexts[hunk.id]) {
                    resolveHunkLines(hunk, choice, manualTexts[hunk.id])
                }

                DshSectionLabel(text = stringResource(R.string.fs_mc_current, hunk.currentLabel))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(DshSpace.buttonRadius))
                        .then(
                            if (choice == ConflictChoice.CURRENT) {
                                Modifier.border(1.5.dp, c.accent, RoundedCornerShape(DshSpace.buttonRadius))
                            } else Modifier,
                        )
                        .clickable(role = Role.Button) { choices[hunk.id] = ConflictChoice.CURRENT },
                ) {
                    DshCodeBlock(code = currentCode.ifEmpty { " " }, language = ext)
                }

                DshSectionLabel(text = stringResource(R.string.fs_mc_incoming, hunk.incomingLabel))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(DshSpace.buttonRadius))
                        .then(
                            if (choice == ConflictChoice.INCOMING) {
                                Modifier.border(1.5.dp, c.accent, RoundedCornerShape(DshSpace.buttonRadius))
                            } else Modifier,
                        )
                        .clickable(role = Role.Button) { choices[hunk.id] = ConflictChoice.INCOMING },
                ) {
                    DshCodeBlock(code = incomingCode.ifEmpty { " " }, language = ext)
                }

                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ConflictChoiceChip(stringResource(R.string.fs_mc_pick_current), choice == ConflictChoice.CURRENT) {
                        choices[hunk.id] = ConflictChoice.CURRENT
                    }
                    ConflictChoiceChip(stringResource(R.string.fs_mc_pick_incoming), choice == ConflictChoice.INCOMING) {
                        choices[hunk.id] = ConflictChoice.INCOMING
                    }
                    ConflictChoiceChip(stringResource(R.string.fs_mc_pick_both), choice == ConflictChoice.BOTH_CURRENT_FIRST) {
                        choices[hunk.id] = ConflictChoice.BOTH_CURRENT_FIRST
                    }
                    ConflictChoiceChip(stringResource(R.string.fs_mc_pick_manual), choice == ConflictChoice.MANUAL) {
                        if (hunk.id !in manualTexts) {
                            manualTexts[hunk.id] = resultLines.joinToString("\n")
                        }
                        choices[hunk.id] = ConflictChoice.MANUAL
                    }
                }

                DshDivider()
                DshSectionLabel(text = stringResource(R.string.fs_mc_result))

                if (choice == ConflictChoice.MANUAL) {
                    val manualText = manualTexts[hunk.id] ?: resultLines.joinToString("\n")
                    val manualStyle = Dsh.type.code.copy(
                        fontSize = codeSp.sp,
                        lineHeight = (codeSp * 1.6f).sp,
                        color = c.codeInk,
                    )
                    BasicTextField(
                        value = manualText,
                        onValueChange = { manualTexts[hunk.id] = it },
                        textStyle = manualStyle,
                        cursorBrush = SolidColor(c.accent),
                        minLines = 3,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(DshSpace.buttonRadius))
                            .background(c.codeBlockBg)
                            .border(1.5.dp, c.accent, RoundedCornerShape(DshSpace.buttonRadius))
                            .padding(14.dp),
                    )
                } else {
                    DshCodeBlock(code = resultLines.joinToString("\n").ifEmpty { " " }, language = ext)
                }

                DshButton(
                    text = stringResource(if (choice == ConflictChoice.MANUAL) R.string.fs_mc_pick_current else R.string.fs_mc_edit_manual),
                    onClick = {
                        if (choice == ConflictChoice.MANUAL) {
                            choices[hunk.id] = ConflictChoice.CURRENT
                        } else {
                            if (hunk.id !in manualTexts) {
                                manualTexts[hunk.id] = resultLines.joinToString("\n")
                            }
                            choices[hunk.id] = ConflictChoice.MANUAL
                        }
                    },
                    kind = DshButtonKind.Ghost,
                    icon = if (choice == ConflictChoice.MANUAL) DshGlyphs.Undo else DshGlyphs.Pencil,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(8.dp))
        }

        Column(
            Modifier
                .fillMaxWidth()
                .background(c.bg)
                .navigationBarsPadding(),
        ) {
            DshDivider()
            Row(
                Modifier.fillMaxWidth().padding(horizontal = DshSpace.screenMargin, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                DshButton(
                    text = stringResource(R.string.fs_mc_later),
                    onClick = onClose,
                    kind = DshButtonKind.Ghost,
                    enabled = !saving,
                    modifier = Modifier.weight(1f),
                )
                if (!parsed.malformed && hunks.isNotEmpty()) {
                    DshButton(
                        text = stringResource(R.string.fs_mc_confirm),
                        onClick = {
                            if (saving) return@DshButton
                            val resolvedText = applyConflictResolutions(parsed, choices.toMap(), manualTexts.toMap())
                            if (hasConflictMarkers(resolvedText)) {
                                onToast(markersRemainMsg)
                                return@DshButton
                            }
                            saving = true
                            scope.launch {
                                try {
                                    val saveRes = withContext(Dispatchers.IO) {
                                        saveEdit(file, resolvedText, doc.crlf, doc.stamp, root = root, originalRaw = doc.originalRaw)
                                    }
                                    saveRes.onSuccess { outcome ->
                                        when (outcome) {
                                            SaveResult.Conflict -> {
                                                onToast(conflictDiskMsg)
                                                reloadTick++
                                            }
                                            is SaveResult.Saved -> {
                                                val staged = if (git != null) {
                                                    runSuspendCatching { git.resolveConflict(path) }.getOrDefault(false)
                                                } else true
                                                if (staged) {
                                                    onToast(resolvedMsg)
                                                    onResolved()
                                                } else {
                                                    onToast(stageFailedMsg)
                                                    reloadTick++
                                                }
                                            }
                                        }
                                    }.onFailure { err ->
                                        onToast(err.message ?: stageFailedMsg)
                                    }
                                } finally {
                                    saving = false
                                }
                            }
                        },
                        kind = DshButtonKind.Primary,
                        busy = saving,
                        enabled = !saving,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun ConflictChoiceChip(label: String, active: Boolean, onClick: () -> Unit) {
    val c = Dsh.colors
    val shape = RoundedCornerShape(DshSpace.chipRadius)
    Box(
        modifier = Modifier
            .heightIn(min = 40.dp)
            .clip(shape)
            .background(if (active) c.blueSoft else c.low)
            .border(1.dp, if (active) c.accent else c.line, shape)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .semantics { selected = active }
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = Dsh.type.callout.copy(fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium),
            color = if (active) c.accent else c.soft,
            maxLines = 1,
        )
    }
}
