package com.dsh.feature.settings.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTag
import com.dsh.core.designsystem.kit.FsEmpty
import com.dsh.core.designsystem.kit.FsSearch
import com.dsh.core.designsystem.kit.FsView
import com.dsh.core.designsystem.kit.GLabel
import com.dsh.core.designsystem.kit.Gl
import com.dsh.core.designsystem.kit.StRow
import com.dsh.core.designsystem.kit.actionSemantics
import com.dsh.core.designsystem.kit.body
import com.dsh.core.designsystem.kit.rise
import com.dsh.core.designsystem.kit.rowClick
import com.dsh.feature.settings.R

/** Иконка Lucide для каждой страницы «Настроек» (Дизайн-система 2.0). */
internal fun pageGlyph(p: StPage): ImageVector = when (p) {
    StPage.Root -> DshGlyphs.Gear
    StPage.Models, StPage.ProvAdd, StPage.ProvKey -> DshGlyphs.Key
    StPage.Expenses -> DshGlyphs.Wallet
    StPage.Tools -> DshGlyphs.Wrench
    StPage.Look -> DshGlyphs.Sun
    StPage.Accessibility -> DshGlyphs.Contrast
    StPage.Agent -> DshGlyphs.Spark
    StPage.Host, StPage.HostAdd -> DshGlyphs.Server
    StPage.Storage -> DshGlyphs.Hdd2
    StPage.Security -> DshGlyphs.Shield
    StPage.Notif -> DshGlyphs.Bell
    StPage.About -> DshGlyphs.Info
    StPage.Instructions -> DshGlyphs.FileText
    StPage.GitHub -> DshGlyphs.Git
    StPage.Mcp, StPage.McpAdd -> DshGlyphs.Plug
    StPage.Lsp, StPage.LspAdd -> DshGlyphs.Code
    StPage.Memory -> DshGlyphs.Mem
    StPage.Subagents -> DshGlyphs.Cpu
    StPage.Hooks -> DshGlyphs.Bolt
    StPage.Skills -> DshGlyphs.Book
}

@Composable
internal fun themeLabel(theme: String): String = stringResource(
    when (theme) {
        "light" -> R.string.st_theme_light
        "dark" -> R.string.st_theme_dark
        else -> R.string.st_theme_system
    },
)

@Composable
internal fun accessibilitySummary(ui: SettingsUi): String {
    val parts = buildList {
        if (ui.textScalePercent != 100) add("${ui.textScalePercent}%")
        if (ui.highContrast) add(stringResource(R.string.st_a11y_summary_hc))
        if (ui.reducedMotion) add(stringResource(R.string.st_a11y_summary_rm))
    }
    return if (parts.isEmpty()) stringResource(R.string.st_a11y_summary_default) else parts.joinToString(" · ")
}

@Composable
internal fun toolsSummary(ui: SettingsUi): String {
    val mcpOn = ui.mcp.servers.count { it.liveStatus == "connected" || it.on }
    val lspOn = ui.lsp.servers.count { it.enabled }
    val pluginsOn = ui.pluginsOn ?: 0
    val total = mcpOn + lspOn + pluginsOn
    return if (total > 0) "$total" else "—"
}

/**
 * Корень «Настроек» (`28-1`) и мгновенный поиск по всем разделам (`62-1`).
 */
@Composable
internal fun SettingsRootPage(
    ui: SettingsUi,
    a: SettingsActions,
    go: (StPage) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val resolvedCatalog = SettingsSearchIndex.entries.map { e ->
        ResolvedSettingsSearchEntry(
            id = e.id,
            title = stringResource(e.titleRes),
            subtitle = stringResource(e.subtitleRes),
            keywords = stringResource(e.keywordsRes),
            category = stringResource(e.categoryRes),
            target = e.target,
        )
    }
    val themeName = themeLabel(ui.theme)
    val a11ySummary = accessibilitySummary(ui)
    val toolsCount = toolsSummary(ui)

    FsView {
        FsSearch(
            value = query,
            onValueChange = { query = it },
            placeholder = stringResource(R.string.st_search),
            modifier = Modifier.padding(bottom = 14.dp).rise(0),
        )
        if (query.isNotBlank()) {
            val hits = SettingsSearchIndex.search(query, resolvedCatalog)
            if (hits.isEmpty()) {
                FsEmpty(stringResource(R.string.st_nothing), stringResource(R.string.st_search_hint))
            } else {
                Gl {
                    hits.forEach { hit ->
                        row {
                            val icon = when (val t = hit.target) {
                                is SettingsSearchTarget.Page -> pageGlyph(t.page)
                                SettingsSearchTarget.OpenPlugins -> DshGlyphs.Puzzle
                                SettingsSearchTarget.OpenAutomation -> DshGlyphs.Clock
                                SettingsSearchTarget.OpenTerminal -> DshGlyphs.Term
                            }
                            StRow(
                                title = hit.title,
                                icon = icon,
                                sub = hit.subtitle,
                                value = hit.category,
                                chevron = true,
                                onClick = {
                                    query = ""
                                    when (val t = hit.target) {
                                        is SettingsSearchTarget.Page -> go(t.page)
                                        SettingsSearchTarget.OpenPlugins -> a.openPlugins()
                                        SettingsSearchTarget.OpenAutomation -> a.openAutomation()
                                        SettingsSearchTarget.OpenTerminal -> a.openTerminal()
                                    }
                                },
                            )
                        }
                    }
                }
            }
            return@FsView
        }

        AccountProfileCard(ui, Modifier.rise(1)) { go(StPage.Models) }

        GLabel(stringResource(R.string.st_g_workspace), Modifier.rise(2))
        Gl(Modifier.rise(3)) {
            row {
                StRow(
                    title = stringResource(R.string.st_models),
                    icon = DshGlyphs.Key,
                    value = ui.defaultModel.ifBlank { null },
                    valueBelow = true,
                    chevron = true,
                    onClick = { go(StPage.Models) },
                )
            }
            row {
                StRow(
                    title = stringResource(R.string.st_expenses),
                    icon = DshGlyphs.Wallet,
                    value = ui.monthSpent ?: ui.today,
                    chevron = true,
                    onClick = { go(StPage.Expenses) },
                )
            }
            row {
                StRow(
                    title = stringResource(R.string.st_tools),
                    icon = DshGlyphs.Wrench,
                    value = toolsCount,
                    chevron = true,
                    onClick = { go(StPage.Tools) },
                )
            }
            row {
                StRow(
                    title = stringResource(R.string.st_agent),
                    icon = DshGlyphs.Spark,
                    value = approveLabel(ui.autoApprove),
                    chevron = true,
                    onClick = { go(StPage.Agent) },
                )
            }
            row {
                StRow(
                    title = stringResource(R.string.st_mem),
                    icon = DshGlyphs.Mem,
                    value = memoryValue(ui.memory),
                    chevron = true,
                    onClick = { go(StPage.Memory) },
                )
            }
            row {
                StRow(
                    title = stringResource(R.string.st_subagents),
                    icon = DshGlyphs.Cpu,
                    value = ui.subagents.items.size.takeIf { it > 0 }?.toString(),
                    chevron = true,
                    onClick = { go(StPage.Subagents) },
                )
            }
            row {
                StRow(
                    title = stringResource(R.string.st_skills),
                    icon = DshGlyphs.Book,
                    value = ui.skills.items.size.takeIf { it > 0 }?.toString(),
                    chevron = true,
                    onClick = { go(StPage.Skills) },
                )
            }
            row {
                StRow(
                    title = stringResource(R.string.st_hooks),
                    icon = DshGlyphs.Bolt,
                    value = ui.hooks.rules.size.takeIf { it > 0 }?.toString(),
                    chevron = true,
                    onClick = { go(StPage.Hooks) },
                )
            }
            row {
                StRow(
                    title = stringResource(R.string.st_automation),
                    icon = DshGlyphs.Clock,
                    value = pluralStringResource(R.plurals.st_auto_on, ui.automationsOn, ui.automationsOn),
                    chevron = true,
                    onClick = a::openAutomation,
                )
            }
            row {
                StRow(
                    title = stringResource(R.string.st_host),
                    icon = DshGlyphs.Server,
                    value = stringResource(if (ui.hostRunning) R.string.st_host_running else R.string.st_host_stopped),
                    valueColor = if (ui.hostRunning) Dsh.colors.ok else Dsh.colors.muted,
                    chevron = true,
                    onClick = { go(StPage.Host) },
                )
            }
        }

        GLabel(stringResource(R.string.st_g_app), Modifier.rise(4))
        Gl(Modifier.rise(5)) {
            row {
                StRow(
                    title = stringResource(R.string.st_look),
                    icon = DshGlyphs.Sun,
                    value = themeName,
                    chevron = true,
                    onClick = { go(StPage.Look) },
                )
            }
            row {
                StRow(
                    title = stringResource(R.string.st_accessibility),
                    icon = DshGlyphs.Contrast,
                    value = a11ySummary,
                    chevron = true,
                    onClick = { go(StPage.Accessibility) },
                )
            }
            row {
                StRow(
                    title = stringResource(R.string.st_storage),
                    icon = DshGlyphs.Hdd2,
                    value = ui.storage?.let { bytes(it.total) },
                    chevron = true,
                    onClick = { go(StPage.Storage) },
                )
            }
            row {
                StRow(
                    title = stringResource(R.string.st_security),
                    icon = DshGlyphs.Shield,
                    chevron = true,
                    onClick = { go(StPage.Security) },
                )
            }
            row {
                StRow(
                    title = stringResource(R.string.st_notif),
                    icon = DshGlyphs.Bell,
                    chevron = true,
                    onClick = { go(StPage.Notif) },
                )
            }
            row {
                StRow(
                    title = stringResource(R.string.st_about),
                    icon = DshGlyphs.Info,
                    value = ui.appVersion.ifBlank { null },
                    chevron = true,
                    onClick = { go(StPage.About) },
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        VersionFooter(ui, Modifier.rise(6))
    }
}

@Composable
private fun approveLabel(auto: Boolean?): String? = when (auto) {
    true -> stringResource(R.string.st_appr_auto_short)
    false -> stringResource(R.string.st_appr_ask_short)
    null -> null
}

/** Карточка профиля 2.0 (`28-1`): `42dp` кобальтовый `.circ`, имя, статус ключа и баланс. */
@Composable
private fun AccountProfileCard(ui: SettingsUi, modifier: Modifier, onClick: () -> Unit) {
    val c = Dsh.colors
    val hasAnyProvider = ui.keyState != KeyState.None || ui.customProviders.isNotEmpty()
    val name = ui.accountName?.takeIf { it.isNotBlank() }
        ?: if (ui.keyState == KeyState.None && ui.customProviders.size == 1) ui.customProviders.first().name else ui.provider.ifBlank { "DSH" }
    val sub = when {
        ui.keyState != KeyState.None -> stringResource(R.string.st_prof_key, ui.provider)
        ui.customProviders.size == 1 -> stringResource(R.string.st_prof_provider_one, ui.customProviders.first().name)
        ui.customProviders.size > 1 -> pluralStringResource(R.plurals.st_prof_providers_n, ui.customProviders.size, ui.customProviders.size)
        else -> stringResource(R.string.st_prof_nokey)
    }
    val statusBadge = when (ui.keyState) {
        KeyState.Ok -> Triple(stringResource(R.string.st_key_ok), c.greenSoft, c.ok)
        KeyState.Bad -> Triple(stringResource(R.string.st_key_bad), c.redSoft, c.danger)
        KeyState.Offline -> Triple(stringResource(R.string.st_key_offline), c.amberSoft, c.warn)
        KeyState.Unknown -> Triple(stringResource(R.string.st_key_unknown), c.low, c.muted)
        KeyState.None -> if (hasAnyProvider) Triple(stringResource(R.string.st_key_ok), c.greenSoft, c.ok) else null
    }
    val shape = RoundedCornerShape(DshSpace.boxRadius)
    Column(
        modifier = modifier
            .actionSemantics(name, description = sub, action = onClick)
            .fillMaxWidth()
            .clip(shape)
            .background(c.s1)
            .border(1.dp, c.line, shape)
            .rowClick(onClick = onClick)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            DshCircleBadge(size = 42.dp, bg = c.primaryBtn, ink = Color.White) {
                Text(
                    text = name.trim().take(1).uppercase().ifEmpty { "D" },
                    style = body(17.sp, 20.sp, FontWeight.SemiBold),
                    color = Color.White,
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(name, style = Dsh.type.itemTitle, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(sub, style = Dsh.type.footnote, color = if (!hasAnyProvider) c.warn else c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            statusBadge?.let { (label, bg, fg) -> DshTag(label, bg = bg, ink = fg) }
            Icon(DshGlyphs.Right, null, tint = c.muted, modifier = Modifier.size(18.dp))
        }
        val metaParts = listOfNotNull(
            ui.balance?.let { "${stringResource(R.string.st_bal_balance)}: $it" },
            ui.activeProjectName?.takeIf { it.isNotBlank() },
        )
        if (metaParts.isNotEmpty()) {
            Text(
                text = metaParts.joinToString(" · "),
                style = Dsh.type.footnote,
                color = c.soft,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
