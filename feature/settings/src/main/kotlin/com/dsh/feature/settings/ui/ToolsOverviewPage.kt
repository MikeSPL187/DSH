package com.dsh.feature.settings.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshTag
import com.dsh.core.designsystem.kit.FsView
import com.dsh.core.designsystem.kit.GLabel
import com.dsh.core.designsystem.kit.Gl
import com.dsh.core.designsystem.kit.LiveDot
import com.dsh.core.designsystem.kit.StRow
import com.dsh.feature.settings.R

/**
 * Единый центр инструментов и диагностики (`35-1`):
 * `ПОДКЛЮЧЕНИЯ` (MCP, LSP, Расширения, GitHub, Терминал) +
 * `ДИАГНОСТИКА` (живое состояние сервисов и журнал вызовов `ToolCallLog`).
 */
@Composable
internal fun ToolsOverviewPage(
    ui: SettingsUi,
    a: SettingsActions,
    go: (StPage) -> Unit,
    onOpenToolLog: () -> Unit,
) {
    val c = Dsh.colors
    val mcpTotal = ui.mcp.servers.size
    val mcpActive = ui.mcp.servers.count { it.liveStatus == "connected" || it.on }
    val lspEnabled = ui.lsp.servers.count { it.enabled }

    FsView {
        GLabel(stringResource(R.string.st_tools_connections), top = 4.dp)
        Gl {
            row {
                StRow(
                    title = stringResource(R.string.st_mcp),
                    icon = DshGlyphs.Plug,
                    sub = stringResource(R.string.st_mcp_sub),
                    chevron = true,
                    onClick = { go(StPage.Mcp) },
                    trailing = {
                        DshTag(
                            text = stringResource(R.string.st_tools_mcp_summary, mcpActive, mcpTotal),
                            bg = if (mcpActive > 0) c.greenSoft else c.low,
                            ink = if (mcpActive > 0) c.ok else c.muted,
                        )
                    },
                )
            }
            row {
                StRow(
                    title = stringResource(R.string.st_lsp),
                    icon = DshGlyphs.Code,
                    sub = stringResource(R.string.st_lsp_sub),
                    value = stringResource(R.string.st_tools_lsp_summary, lspEnabled),
                    chevron = true,
                    onClick = { go(StPage.Lsp) },
                )
            }
            row {
                StRow(
                    title = stringResource(R.string.st_plugins),
                    icon = DshGlyphs.Puzzle,
                    value = ui.pluginsOn?.let { pluralStringResource(R.plurals.st_plugins_on, it, it) } ?: "—",
                    chevron = true,
                    onClick = a::openPlugins,
                )
            }
            row {
                val ghVal = ui.github.login?.let { if (it.isEmpty()) stringResource(R.string.st_gh_on) else "@$it" }
                    ?: stringResource(R.string.st_gh_off)
                StRow(
                    title = stringResource(R.string.st_gh),
                    icon = DshGlyphs.Git,
                    sub = stringResource(R.string.st_gh_sub),
                    value = ghVal,
                    chevron = true,
                    onClick = { go(StPage.GitHub) },
                )
            }
            row {
                StRow(
                    title = stringResource(R.string.st_host_term),
                    icon = DshGlyphs.Term,
                    sub = stringResource(R.string.st_tools_terminal_sub),
                    chevron = true,
                    onClick = a::openTerminal,
                )
            }
        }

        GLabel(stringResource(R.string.st_tools_diagnostics))
        DshBox(padding = 14.dp) {
            ServiceHealthRow("Host", ui.hostRunning)
            ServiceHealthRow("MCP", mcpActive > 0)
            ServiceHealthRow("LSP", lspEnabled > 0)
            ServiceHealthRow("GitHub", ui.github.login != null)
        }
        Gl {
            row {
                StRow(
                    title = stringResource(R.string.st_tools_health),
                    icon = DshGlyphs.Activity,
                    sub = stringResource(if (ui.hostRunning) R.string.st_tools_health_ok else R.string.st_tools_health_host_off),
                    chevron = true,
                    onClick = { go(StPage.Host) },
                )
            }
            row {
                StRow(
                    title = stringResource(R.string.st_tools_log),
                    icon = DshGlyphs.List,
                    sub = stringResource(R.string.st_tools_log_sub),
                    value = ui.toolLogCount.toString(),
                    chevron = true,
                    onClick = onOpenToolLog,
                )
            }
        }
    }
}

@Composable
private fun ServiceHealthRow(label: String, ok: Boolean) {
    val c = Dsh.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LiveDot(ok)
            Text(label, style = Dsh.type.bodyMedium, color = c.ink)
        }
        Text(
            text = stringResource(if (ok) R.string.st_host_running else R.string.st_host_stopped),
            style = Dsh.type.footnote,
            color = if (ok) c.ok else c.muted,
        )
    }
}
