package com.dsh

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dsh.core.data.DshRepository
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshBox
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshDialog
import com.dsh.core.designsystem.DshDialogButton
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.model.HostDescriptor
import com.dsh.runtime.host.HostProcessRunner
import com.dsh.runtime.host.HostRuntimeHolder
import com.dsh.runtime.host.HostRuntimeManager
import com.dsh.runtime.host.RuntimePhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * Экспериментальные bundle, включённые пользователем через приложение.
 */
internal class BundleSelection(context: Context) {
    private val prefs = context.getSharedPreferences(PLUGIN_SELECTION_PREFS, Context.MODE_PRIVATE)
    init {
        if (!prefs.contains(PLUGIN_SELECTION_KEY)) prefs.edit().putStringSet(
            PLUGIN_SELECTION_KEY,
            setOf("@deepseek-ai/dsh-experimental-terminal-bundle"),
        ).apply()
    }

    fun set(name: String, enabled: Boolean) {
        val current = enabled().toMutableSet()
        if (enabled) current.add(name) else current.remove(name)
        prefs.edit().putStringSet(PLUGIN_SELECTION_KEY, current).apply()
    }

    fun enabled(): Set<String> = prefs.getStringSet(PLUGIN_SELECTION_KEY, emptySet())?.toSet().orEmpty()
}

/**
 * Включить или выключить bundle Host и дождаться ответа.
 */
internal class BundleToggle(
    private val context: Context,
    private val repository: DshRepository,
    private val runner: HostProcessRunner,
    private val ui: AppUiState,
    private val selection: BundleSelection,
) {
    suspend fun toggle(packageName: String, enabled: Boolean): Boolean {
        val result = repository.plugins.setBundleEnabled(ui.activeHostId, packageName, enabled)
        result.fold(
            onSuccess = { outcome ->
                selection.set(packageName, enabled)
                if (outcome.restartRequired) {
                    toast(context.getString(R.string.plugin_toggle_restarting))
                    ui.pluginChangeTitle = pluginDisplayName(null, packageName)
                    ui.pluginChangeNotice = if (restartHost()) {
                        ui.pluginChangeTitle = null
                        null
                    } else {
                        listOf(context.getString(R.string.restart_dsh_hint), restartReasonText(outcome.restartReason))
                    }
                } else if (outcome.warnings.isNotEmpty()) {
                    toast(outcome.warnings.first().take(120), long = true)
                }
            },
            onFailure = {
                val action = context.getString(if (enabled) R.string.plugin_enable else R.string.plugin_disable)
                toast(context.getString(R.string.plugin_toggle_failed, action))
            },
        )
        repository.plugins.refreshAll(ui.activeHostId)
        return result.isSuccess
    }

    private suspend fun restartHost(): Boolean {
        val restart = HostRuntimeHolder.restartHost?.invoke() ?: return false
        if (restart.isFailure) return false
        val finished = withTimeoutOrNull(90_000) {
            runner.statusFlow.first { it.phase == RuntimePhase.RUNNING || it.phase == RuntimePhase.ERROR }
            if (runner.statusFlow.value.phase == RuntimePhase.ERROR) return@withTimeoutOrNull false
            true
        } ?: false
        repository.plugins.refreshAll(ui.activeHostId)
        return finished
    }

    private fun restartReasonText(reason: String?): String = context.getString(
        when (reason) {
            "package-moved" -> R.string.restart_reason_package_moved
            "no-hmr" -> R.string.restart_reason_no_hmr
            "host-module" -> R.string.restart_reason_host_module
            "unmanaged-plugin" -> R.string.restart_reason_unmanaged_plugin
            "module-comparison" -> R.string.restart_reason_module_comparison
            else -> R.string.restart_reason_generic
        },
    )

    private fun toast(text: String, long: Boolean = false) =
        Toast.makeText(context, text, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
}

/**
 * Лист «Нужен перезапуск» (`72-3`) и состояние ошибки перезапуска (`72-4`) в Дизайн-системе 2.0.
 */
@Composable
internal fun PluginChangeNoticeDialog(ui: AppUiState, scope: CoroutineScope) {
    val lines = ui.pluginChangeNotice ?: return
    val context = LocalContext.current
    val c = Dsh.colors
    val hasError = !ui.pluginRestartError.isNullOrBlank()
    val close = {
        if (!ui.pluginRestartRunning) {
            ui.pluginChangeNotice = null
            ui.pluginChangeTitle = null
            ui.pluginRestartError = null
        }
    }
    val triggerRestart = {
        if (!ui.pluginRestartRunning) {
            ui.pluginRestartRunning = true
            ui.pluginRestartError = null
            scope.launch {
                val restart = try {
                    HostRuntimeHolder.restartHost?.invoke()
                        ?: Result.failure(IllegalStateException(context.getString(R.string.host_not_ready)))
                } catch (e: Throwable) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Result.failure(e)
                } finally {
                    ui.pluginRestartRunning = false
                }
                if (restart.isSuccess) {
                    ui.pluginChangeNotice = null
                    ui.pluginChangeTitle = null
                } else {
                    ui.pluginRestartError = restart.exceptionOrNull()?.message ?: context.getString(R.string.restart_failed)
                }
            }
        }
    }

    DshDialog(
        onDismiss = close,
        title = stringResource(if (hasError) R.string.restart_failed_title else R.string.restart_needed_title),
        closeLabel = stringResource(R.string.action_close),
        description = if (hasError) null else stringResource(R.string.restart_needed_desc),
        content = {
            if (hasError) {
                DshNote(
                    text = ui.pluginRestartError.orEmpty(),
                    kind = DshNoteKind.Danger,
                )
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val headline = ui.pluginChangeTitle?.takeIf { it.isNotBlank() }
                        ?: lines.firstOrNull().orEmpty()
                    val detailLines = if (ui.pluginChangeTitle.isNullOrBlank()) lines.drop(1) else lines
                    DshBox(padding = 14.dp) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            DshCircleBadge(size = 42.dp, bg = c.blueSoft, ink = c.accent) {
                                Icon(DshGlyphs.Puzzle, contentDescription = null, modifier = Modifier.size(20.dp))
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                if (headline.isNotBlank()) {
                                    Text(
                                        text = headline,
                                        style = Dsh.type.itemTitle,
                                        color = c.ink,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                detailLines.firstOrNull()?.let { sub ->
                                    Text(
                                        text = sub,
                                        style = Dsh.type.footnote,
                                        color = c.muted,
                                    )
                                }
                            }
                        }
                    }
                    detailLines.drop(1).forEach { line ->
                        Text(text = line, style = Dsh.type.callout, color = c.soft)
                    }
                }
            }
        },
        footer = {
            DshDialogButton(
                text = stringResource(R.string.restart_later),
                primary = false,
                enabled = !ui.pluginRestartRunning,
                onClick = close,
            )
            DshDialogButton(
                text = stringResource(
                    when {
                        ui.pluginRestartRunning -> R.string.restarting
                        hasError -> R.string.restart_retry
                        else -> R.string.restart_now
                    },
                ),
                primary = true,
                enabled = !ui.pluginRestartRunning,
                onClick = { triggerRestart() },
            )
        },
    )
}

/**
 * Связка Host для runtime: работающая версия bridge-плагина и перезапуск Host.
 */
@Composable
internal fun HostRestartBridgeEffect(hostId: String, repository: DshRepository, runtimeManager: HostRuntimeManager, workspace: File) {
    DisposableEffect(hostId, workspace.absolutePath) {
        HostRuntimeHolder.runningBridgeVersionProvider = {
            runCatching { repository.plugins.bridgePluginVersion(forceRefresh = true) }.getOrNull()
        }
        HostRuntimeHolder.restartHost = {
            val stopped = runtimeManager.stop()
            if (stopped.isFailure) stopped else runtimeManager.start(workspace.absolutePath).map { }
        }
        onDispose {
            HostRuntimeHolder.runningBridgeVersionProvider = null
            HostRuntimeHolder.restartHost = null
        }
    }
}

/**
 * Периодическая работа с плагинами, пока приложение на экране и Host запущен (раз в 4 с).
 */
@Composable
internal fun PluginPollingEffect(ui: AppUiState, repository: DshRepository, runner: HostProcessRunner, selection: BundleSelection) {
    val context = LocalContext.current
    val sessionId by rememberUpdatedState(ui.selectedSessionId)
    val hostId by rememberUpdatedState(ui.activeHostId)
    val localStatus by runner.statusFlow.collectAsState()
    val plugins = repository.plugins
    LaunchedEffect(hostId, localStatus.pid, localStatus.phase == RuntimePhase.RUNNING) {
        val restored = mutableSetOf<String>()
        var ticks = 0
        while (true) {
            delay(4_000)
            if (!UserActivity.isForeground) continue
            val isLocal = hostId == HostDescriptor.Local().id
            if (isLocal && runner.statusFlow.value.phase != RuntimePhase.RUNNING) continue
            ticks += 1
            com.dsh.core.model.runSuspendCatching {
                if (ticks % 4 == 1) {
                    plugins.refreshBridgePluginCatalog()
                    val catalog = plugins.bridgePluginCatalogFlow.value
                    if (isLocal) {
                        val missing = selection.enabled().filter { name ->
                            name !in restored && catalog.bundles.none { it.name == name && it.enabled }
                        }
                        if (missing.isNotEmpty()) {
                            restored += missing
                            missing.forEach { plugins.setBundleEnabled(hostId, it, true) }
                            plugins.refreshBridgePluginCatalog()
                            plugins.refreshPluginInventory(hostId)
                        }
                    }
                    if (catalog.bundles.any { it.name == AgentTeamPluginUi.BUNDLE && it.enabled }) {
                        repository.tasks.refreshAgentTeam(hostId, sessionId)
                    }
                }
                if (ticks % (if (plugins.pluginSlotEntriesFlow.value.isEmpty()) 2 else 8) == 0) {
                    plugins.refreshPluginSettingsPages()
                }
                val events = plugins.pendingPluginEvents()
                plugins.dispatchPluginEvents(events)
                events.filter { it.kind == "toast" && it.text.isNotBlank() }
                    .forEach { Toast.makeText(context, it.text, Toast.LENGTH_SHORT).show() }
            }
        }
    }
}
