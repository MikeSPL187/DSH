package com.dsh.feature.sessions

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshCard
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshCobaltPanel
import com.dsh.core.designsystem.DshFlatRows
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshIconButton
import com.dsh.core.designsystem.DshLogoWordmark
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshRow2
import com.dsh.core.designsystem.DshScreenTitle
import com.dsh.core.designsystem.DshSectionLabel
import com.dsh.core.designsystem.DshSheetTitle
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTag
import com.dsh.core.designsystem.DshTopBar2

/**
 * Экран «С возвращением / Недавние проекты» (`70-1` Дизайн-системы 2.0):
 * шапка с логотипом DSH, главная карточка приоритетного действия,
 * список недавних проектов `.rows.dense` и Ghost-кнопка «Начать новый чат».
 */
@Composable
fun ContinueWorkScreen(
    featured: ContinueWorkCardState?,
    recentProjects: List<WorkspaceFolder>,
    displayProjectName: (String) -> String,
    projectTimeLabel: (WorkspaceFolder) -> String,
    onFeaturedAction: (ContinueWorkCardState) -> Unit,
    onOpenProject: (WorkspaceFolder) -> Unit,
    onNewChat: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Dsh.colors
    Column(modifier = modifier.fillMaxSize().background(c.bg)) {
        DshTopBar2(
            leading = { DshLogoWordmark() },
            actions = {
                DshIconButton(
                    icon = DshGlyphs.Search,
                    contentDescription = stringResource(R.string.dw_search),
                    onClick = onOpenSearch,
                )
                DshIconButton(
                    icon = DshGlyphs.Gear,
                    contentDescription = stringResource(R.string.dw_settings),
                    onClick = onOpenSettings,
                )
            },
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DshSpace.screenMargin, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(DshSpace.gap),
        ) {
            DshScreenTitle(
                title = stringResource(R.string.dw2_cw_title),
                subtitle = stringResource(R.string.dw2_cw_sub),
            )

            if (featured != null) {
                val ctaLabel = when (featured.kind) {
                    ContinueWorkCardKind.REVIEW_CHANGES, ContinueWorkCardKind.WAITING_APPROVAL ->
                        stringResource(R.string.dw2_cw_review_cta)
                    ContinueWorkCardKind.INTERRUPTED ->
                        stringResource(R.string.dw2_cw_resume_cta)
                    ContinueWorkCardKind.LATEST_CHAT ->
                        stringResource(R.string.dw2_cw_open_cta)
                }
                val ctaIcon = when (featured.kind) {
                    ContinueWorkCardKind.REVIEW_CHANGES, ContinueWorkCardKind.WAITING_APPROVAL -> DshGlyphs.FileDiff
                    ContinueWorkCardKind.INTERRUPTED -> DshGlyphs.History
                    ContinueWorkCardKind.LATEST_CHAT -> DshGlyphs.MsgSquare
                }
                DshCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        DshTag(text = featured.projectName)
                        if (featured.timeText.isNotBlank()) {
                            Text(
                                text = featured.timeText,
                                style = Dsh.type.sectionLabel,
                                color = c.muted,
                            )
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = featured.title,
                        style = Dsh.type.title,
                        color = c.ink,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = featured.subtitle,
                        style = Dsh.type.body,
                        color = c.soft,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(16.dp))
                    DshButton(
                        text = ctaLabel,
                        onClick = { onFeaturedAction(featured) },
                        kind = DshButtonKind.Primary,
                        icon = ctaIcon,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            if (recentProjects.isNotEmpty()) {
                DshSectionLabel(stringResource(R.string.dw2_cw_recent_projects))
                val recentRows = recentProjects.map { folder ->
                    val label = displayProjectName(folder.name)
                    val firstPart = folder.branch?.takeIf { it.isNotBlank() }
                        ?: pluralStringResource(R.plurals.dw2_chats_count, folder.sessions.size, folder.sessions.size)
                    val timePart = projectTimeLabel(folder)
                    val sub = listOfNotNull(firstPart, timePart.takeIf { it.isNotBlank() }).joinToString(" · ")
                    Triple(folder, label, sub)
                }
                DshFlatRows {
                    recentRows.forEach { (folder, label, sub) ->
                        row {
                            DshRow2(
                                title = label,
                                subtitle = sub,
                                icon = DshGlyphs.Layers,
                                dense = true,
                                chevron = true,
                                onClick = { onOpenProject(folder) },
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            DshButton(
                text = stringResource(R.string.dw2_cw_new_chat),
                onClick = onNewChat,
                kind = DshButtonKind.Ghost,
                icon = DshGlyphs.New,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * Лист «Продолжить сессию?» (`70-3` Дизайн-системы 2.0):
 * проверяет статус прерванной команды без повторного запуска промпта.
 */
@Composable
fun ColumnScope.ResumeSessionSheetBody(
    state: ResumeSessionState,
    onLater: () -> Unit,
    onCheck: () -> Unit,
) {
    val c = Dsh.colors
    DshSheetTitle(stringResource(R.string.dw2_resume_title), onClose = onLater)
    DshBox {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            DshCircleBadge(size = 42.dp, bg = c.blueSoft, ink = c.accent) {
                Icon(DshGlyphs.History, contentDescription = null, tint = c.accent, modifier = Modifier.size(20.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(state.title, style = Dsh.type.itemTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    text = stringResource(R.string.dw2_resume_last_step, state.lastStep),
                    style = Dsh.type.footnote,
                    color = c.muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    DshNote(
        text = stringResource(R.string.dw2_resume_note),
        kind = DshNoteKind.Info,
        icon = DshGlyphs.Refresh,
    )
    Spacer(Modifier.height(16.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        DshButton(
            text = stringResource(R.string.dw2_resume_later),
            onClick = onLater,
            kind = DshButtonKind.Ghost,
            modifier = Modifier.weight(1f),
        )
        DshButton(
            text = stringResource(R.string.dw2_resume_check),
            onClick = onCheck,
            kind = DshButtonKind.Primary,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * Экран «Правки приняты / Результат ревью» (`70-4` Дизайн-системы 2.0):
 * кобальтовая hero-панель со статистикой `+A −D`, список принятых файлов, зелёное уведомление
 * и переходы «Создать коммит» / «Вернуться в чат».
 */
@Composable
fun ReviewResultScreen(
    summary: ReviewResultSummary,
    onBack: () -> Unit,
    onOpenFile: (ReviewResultFile) -> Unit,
    onCreateCommit: () -> Unit,
    onBackToChat: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Dsh.colors
    val headerLabel = listOfNotNull(
        summary.projectName.takeIf { it.isNotBlank() },
        summary.branch.takeIf { it.isNotBlank() },
    ).joinToString("   /   ")
    val filesCountTitle = pluralStringResource(R.plurals.dw2_files_count, summary.files.size, summary.files.size)

    Column(modifier = modifier.fillMaxSize().background(c.bg)) {
        DshTopBar2(
            title = stringResource(R.string.dw2_review_bar),
            leading = {
                DshIconButton(
                    icon = DshGlyphs.Left,
                    contentDescription = stringResource(com.dsh.core.designsystem.R.string.ds_back),
                    onClick = onBack,
                )
            },
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DshSpace.screenMargin, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(DshSpace.gap),
        ) {
            DshScreenTitle(title = stringResource(R.string.dw2_review_accepted))

            DshCobaltPanel {
                if (headerLabel.isNotEmpty()) {
                    Text(
                        text = headerLabel.uppercase(),
                        style = Dsh.type.sectionLabel,
                        color = Color.White.copy(alpha = 0.85f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = filesCountTitle,
                    style = Dsh.type.bigNumber,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "+${summary.totalAdded}   −${summary.totalDeleted}",
                    style = Dsh.type.footnote,
                    color = Color.White.copy(alpha = 0.85f),
                    maxLines = 1,
                )
            }

            if (summary.files.isNotEmpty()) {
                DshFlatRows {
                    summary.files.forEach { file ->
                        row {
                            DshRow2(
                                title = file.name,
                                subtitle = file.dir.takeIf { it.isNotBlank() },
                                icon = DshGlyphs.FileDiff,
                                trailingText = "+${file.added} −${file.deleted}",
                                chevron = true,
                                onClick = { onOpenFile(file) },
                            )
                        }
                    }
                }
            }

            DshNote(
                text = stringResource(R.string.dw2_review_note),
                kind = DshNoteKind.Success,
                icon = DshGlyphs.Check,
            )

            Spacer(Modifier.height(8.dp))
            DshButton(
                text = stringResource(R.string.dw2_review_commit),
                onClick = onCreateCommit,
                kind = DshButtonKind.Primary,
                icon = DshGlyphs.GitCommit,
                modifier = Modifier.fillMaxWidth(),
            )
            DshButton(
                text = stringResource(R.string.dw2_review_back_chat),
                onClick = onBackToChat,
                kind = DshButtonKind.Ghost,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
