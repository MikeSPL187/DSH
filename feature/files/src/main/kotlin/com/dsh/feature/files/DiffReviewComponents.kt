package com.dsh.feature.files

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.DiffHighlight
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.model.WorkspacePathGuard
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File


@Composable
internal fun CommentsSummaryCard(
    comments: List<DiffLineComment>,
    onRemove: (Int) -> Unit,
    onSend: () -> Unit,
) {
    val c = Dsh.colors
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(c.accentSoft)
            .border(1.dp, c.accent.copy(alpha = 0.3f), RoundedCornerShape(16.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            stringResource(R.string.fs_review_comments_ready, comments.size),
            style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.SemiBold, fontSize = 14.sp),
            color = c.accent,
        )
        comments.forEachIndexed { idx, item ->
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "${item.path}:${item.lineNumber} — ${item.note}",
                    style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.sp),
                    color = c.t1,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(role = Role.Button) { onRemove(idx) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(DshGlyphs.X, stringResource(R.string.fs_cancel), tint = c.t2, modifier = Modifier.size(16.dp))
                }
            }
        }
        KBtn(
            stringResource(R.string.fs_review_send_comments),
            onSend,
            Modifier.fillMaxWidth(),
            kind = BtnKind.Primary,
            icon = DshGlyphs.Spark,
            height = 44.dp,
            radius = 12.dp,
        )
    }
}

@Composable
internal fun FileDiffHeaderCard(
    change: GitChange,
    stagedTab: Boolean,
    git: FilesGit?,
    busyPath: String?,
    confirmingRevert: Boolean,
    onToggleStage: () -> Unit,
    onRequestRevert: () -> Unit,
    onCancelRevert: () -> Unit,
    onConfirmRevert: () -> Unit,
) {
    val c = Dsh.colors
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(c.s1)
            .border(1.dp, c.line, RoundedCornerShape(16.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                change.path,
                style = TextStyle(fontFamily = DshFonts.mono, fontWeight = FontWeight.SemiBold, fontSize = 13.sp),
                color = c.t1,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "+${change.added.coerceAtLeast(0)} −${change.deleted.coerceAtLeast(0)}" +
                    if (change.staged) " · ${stringResource(R.string.fs_staged_badge)}" else "",
                style = TextStyle(fontFamily = DshFonts.mono, fontSize = 11.5.sp),
                color = if (change.staged) c.ok else c.t3,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (git != null) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                KBtn(
                    stringResource(if (stagedTab) R.string.fs_unstage else R.string.fs_stage),
                    onToggleStage,
                    Modifier.weight(1f),
                    kind = if (stagedTab) BtnKind.Ghost else BtnKind.Primary,
                    height = 40.dp,
                    radius = 12.dp,
                    fontSize = 13.sp,
                    horizontal = 12.dp,
                    enabled = busyPath == null,
                    busy = busyPath == change.path,
                )
                KBtn(
                    stringResource(R.string.fs_hunk_revert),
                    onRequestRevert,
                    Modifier.weight(1f),
                    kind = BtnKind.Ghost,
                    ink = c.danger,
                    height = 40.dp,
                    radius = 12.dp,
                    fontSize = 13.sp,
                    horizontal = 10.dp,
                    enabled = busyPath == null,
                )
            }
            if (confirmingRevert) {
                FileRevertConfirmBanner(
                    fileName = change.path.substringAfterLast('/'),
                    enabled = busyPath == null,
                    onCancel = onCancelRevert,
                    onConfirm = onConfirmRevert,
                )
            }
        }
    }
}

@Composable
internal fun FileRevertConfirmBanner(
    fileName: String,
    enabled: Boolean,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    val c = Dsh.colors
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(c.dangerSoft)
            .border(1.dp, c.danger.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            stringResource(R.string.fs_file_revert_confirm, fileName),
            style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.sp, lineHeight = 18.sp),
            color = c.danger,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KBtn(
                stringResource(R.string.fs_cancel),
                onCancel,
                Modifier.weight(1f),
                kind = BtnKind.Ghost,
                height = 40.dp,
                radius = 10.dp,
                fontSize = 13.sp,
                enabled = enabled,
            )
            DshButton(
                stringResource(R.string.fs_file_revert_go),
                onConfirm,
                Modifier.weight(1.2f),
                kind = DshButtonKind.Danger,
                enabled = enabled,
            )
        }
    }
}

@Composable
internal fun HunkRevertConfirmBanner(
    enabled: Boolean,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    val c = Dsh.colors
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(c.dangerSoft)
            .border(1.dp, c.danger.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            stringResource(R.string.fs_hunk_revert_confirm),
            style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.sp, lineHeight = 18.sp),
            color = c.danger,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KBtn(
                stringResource(R.string.fs_cancel),
                onCancel,
                Modifier.weight(1f),
                kind = BtnKind.Ghost,
                height = 40.dp,
                radius = 10.dp,
                fontSize = 13.sp,
                enabled = enabled,
            )
            DshButton(
                stringResource(R.string.fs_hunk_revert_go),
                onConfirm,
                Modifier.weight(1.2f),
                kind = DshButtonKind.Danger,
                enabled = enabled,
            )
        }
    }
}

@Composable
internal fun InlineDiffCommentEditor(
    path: String,
    lineNumber: Int,
    draft: String,
    onDraftChange: (String) -> Unit,
    onCancel: () -> Unit,
    onAdd: () -> Unit,
) {
    val c = Dsh.colors
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(c.s1)
            .border(1.dp, c.accent.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            stringResource(R.string.fs_review_comment_for, path, lineNumber),
            style = TextStyle(fontFamily = DshFonts.mono, fontWeight = FontWeight.Medium, fontSize = 12.5.sp),
            color = c.accent,
        )
        val hint = stringResource(R.string.fs_review_comment_hint)
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(c.s2)
                .padding(12.dp),
        ) {
            if (draft.isEmpty()) {
                Text(
                    hint,
                    style = TextStyle(fontFamily = DshFonts.body, fontSize = 14.sp),
                    color = c.t3,
                )
            }
            BasicTextField(
                value = draft,
                onValueChange = onDraftChange,
                textStyle = TextStyle(fontFamily = DshFonts.body, fontSize = 14.sp, color = c.t1),
                cursorBrush = SolidColor(c.accent),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = hint },
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KBtn(
                stringResource(R.string.fs_cancel),
                onCancel,
                Modifier.weight(1f),
                kind = BtnKind.Ghost,
                height = 40.dp,
                radius = 12.dp,
            )
            KBtn(
                stringResource(R.string.fs_review_comment_add),
                onAdd,
                Modifier.weight(1.2f),
                kind = BtnKind.Primary,
                height = 40.dp,
                radius = 12.dp,
                enabled = draft.isNotBlank(),
            )
        }
    }
}
