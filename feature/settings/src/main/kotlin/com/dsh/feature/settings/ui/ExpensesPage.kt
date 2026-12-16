package com.dsh.feature.settings.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshProgressBar
import com.dsh.core.designsystem.DshTabs
import com.dsh.core.designsystem.kit.FsEmpty
import com.dsh.core.designsystem.kit.FsView
import com.dsh.core.designsystem.kit.GLabel
import com.dsh.core.designsystem.kit.Gl
import com.dsh.core.designsystem.kit.StRow
import com.dsh.core.designsystem.kit.mono
import com.dsh.feature.settings.R

/**
 * Страница «Расходы» (`50-1`) на базе реального `UsageLedger`:
 * вкладки `Сегодня / Неделя / Месяц`, крупное число `45sp`, разбивка по провайдерам
 * с полосами `.bar` и список расходов по сессиям.
 */
@Composable
internal fun ExpensesPage(ui: SettingsUi) {
    val c = Dsh.colors
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf(
        stringResource(R.string.st_exp_today),
        stringResource(R.string.st_exp_week),
        stringResource(R.string.st_exp_month),
    )
    val period = when (selectedTab) {
        0 -> ui.expenses.today
        1 -> ui.expenses.week
        else -> ui.expenses.month
    }
    val barPalette = listOf(c.accent, c.ok, c.warn, c.soft)

    FsView {
        DshTabs(
            tabs = tabs,
            selectedIndex = selectedTab,
            onSelect = { selectedTab = it },
            scrollable = false,
        )
        Spacer(Modifier.height(16.dp))

        Column(
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = period.totalLabel,
                style = Dsh.type.bigNumber,
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.st_exp_requests_tokens, period.requests, period.tokensLabel),
                style = mono(12.5.sp),
                color = c.muted,
            )
        }

        if (period.incomplete) {
            Spacer(Modifier.height(6.dp))
            DshNote(text = stringResource(R.string.st_usage_incomplete), kind = DshNoteKind.Neutral)
        }

        if (period.requests == 0 && period.providers.isEmpty() && period.sessions.isEmpty()) {
            Spacer(Modifier.height(12.dp))
            FsEmpty(
                text = stringResource(R.string.st_exp_empty),
                hint = stringResource(R.string.st_exp_empty_hint),
            )
            return@FsView
        }

        if (period.providers.isNotEmpty()) {
            GLabel(stringResource(R.string.st_exp_by_provider))
            DshBox {
                period.providers.forEachIndexed { idx, row ->
                    val label = if (row.provider == "other") {
                        stringResource(R.string.st_exp_other_provider)
                    } else {
                        row.provider
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = label,
                                style = Dsh.type.bodyMedium,
                                color = c.ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = row.costLabel.ifBlank { row.tokensLabel },
                                style = mono(13.sp),
                                color = c.soft,
                            )
                        }
                        DshProgressBar(
                            progress = row.shareFraction,
                            color = barPalette[idx % barPalette.size],
                        )
                    }
                }
            }
        }

        GLabel(stringResource(R.string.st_exp_by_session))
        if (period.sessions.isEmpty()) {
            FsEmpty(stringResource(R.string.st_exp_no_sessions))
        } else {
            Gl {
                period.sessions.forEach { s ->
                    row {
                        StRow(
                            title = s.title,
                            icon = DshGlyphs.MsgSquare,
                            sub = s.subtitle,
                            value = s.costLabel.ifBlank { s.tokensLabel },
                        )
                    }
                }
            }
        }
    }
}
