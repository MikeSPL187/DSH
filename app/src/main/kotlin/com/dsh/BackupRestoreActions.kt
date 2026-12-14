package com.dsh

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.dsh.core.model.runSuspendCatching
import com.dsh.runtime.host.HostRuntimeManager
import com.dsh.runtime.host.RestorePlan
import com.dsh.runtime.host.RuntimeBackupAndDiagnostics
import com.dsh.runtime.host.RuntimePhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Общий транзакционный сценарий подтверждения и отмены восстановления резервной копии
 * для Настроек и первого запуска (DSH-010, DSH-011, DSH-013).
 */
internal data class RestoreApplyOutcome(
    val restoredFiles: Int?,
    val stopFailed: Boolean = false,
    val restartFailed: Boolean = false,
)

internal data class BackupRestoreHandle(
    val launch: () -> Unit,
    val busy: Boolean,
)

private val activeBackupRestoreBusy = MutableStateFlow(false)

/** Composable-контроллер выбора, предпросмотра и безопасного применения резервной копии в Настройках. */
@Composable
internal fun rememberSettingsBackupRestoreLauncher(
    context: Context,
    scope: CoroutineScope,
    backup: RuntimeBackupAndDiagnostics,
    runtimeManager: HostRuntimeManager,
    workspace: File,
    showToast: (String) -> Unit,
    onRestored: () -> Unit = {},
): BackupRestoreHandle {
    val appContext = context.applicationContext
    var restorePlan by remember { mutableStateOf<RestorePlan?>(null) }
    var preparing by remember { mutableStateOf(false) }
    val applying by activeBackupRestoreBusy.collectAsState()
    val restoreBusy = preparing || applying
    val inSettings = remember { java.util.concurrent.atomic.AtomicBoolean(true) }
    val latestOnRestored by rememberUpdatedState(onRestored)
    val latestShowToast by rememberUpdatedState(showToast)

    DisposableEffect(Unit) {
        onDispose {
            inSettings.set(false)
            restorePlan?.let { pending ->
                restorePlan = null
                discardRestoreAsync(appContext, scope, backup, pending)
            }
        }
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null || preparing || activeBackupRestoreBusy.value) return@rememberLauncherForActivityResult
        preparing = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    runSuspendCatching { context.contentResolver.openInputStream(uri)!!.use { backup.prepareRestore(it).getOrThrow() } }
                }.onSuccess { nextPlan ->
                    restorePlan?.let { prev -> discardRestoreAsync(appContext, scope, backup, prev) }
                    restorePlan = nextPlan
                }.onFailure { latestShowToast(context.getString(R.string.settings_restore_failed)) }
            } finally {
                preparing = false
            }
        }
    }
    restorePlan?.let { plan ->
        RestoreConfirmDialog(
            plan = plan,
            onCancel = {
                restorePlan = null
                discardRestoreAsync(appContext, scope, backup, plan)
            },
            onConfirm = {
                if (preparing || activeBackupRestoreBusy.value) return@RestoreConfirmDialog
                restorePlan = null
                activeBackupRestoreBusy.value = true
                val appScope = (appContext as? DshApplication)?.applicationScope ?: scope
                appScope.launch(Dispatchers.Main.immediate) {
                    try {
                        val outcome = applyBackupRestoreSafely(runtimeManager, backup, workspace, plan)
                        val msg = when {
                            outcome.stopFailed -> appContext.getString(R.string.settings_restore_stop_failed)
                            outcome.restoredFiles == null && outcome.restartFailed ->
                                appContext.getString(R.string.settings_restore_apply_and_restart_failed)
                            outcome.restoredFiles == null -> appContext.getString(R.string.settings_restore_apply_failed)
                            outcome.restartFailed -> appContext.getString(R.string.settings_restore_restart_failed, outcome.restoredFiles)
                            else -> appContext.getString(R.string.settings_restore_done, outcome.restoredFiles)
                        }
                        if (outcome.restoredFiles != null) {
                            runCatching { latestOnRestored() }
                        }
                        if (inSettings.get()) {
                            latestShowToast(msg)
                        } else {
                            android.widget.Toast.makeText(appContext, msg, android.widget.Toast.LENGTH_LONG).show()
                        }
                    } finally {
                        activeBackupRestoreBusy.value = false
                    }
                }
            },
        )
    }
    return BackupRestoreHandle(
        launch = {
            if (!restoreBusy) launcher.launch(arrayOf("application/zip", "application/octet-stream"))
        },
        busy = restoreBusy,
    )
}

/** Удалить staging восстановления строго в фоне (`Dispatchers.IO`), не блокируя UI (DSH-013). */
internal fun discardRestoreAsync(
    context: Context,
    fallbackScope: CoroutineScope,
    backup: RuntimeBackupAndDiagnostics,
    plan: RestorePlan,
) {
    val scope = (context.applicationContext as? DshApplication)?.applicationScope ?: fallbackScope
    scope.launch(Dispatchers.IO) {
        runCatching { backup.discardRestore(plan) }
    }
}

/**
 * Применить [plan]: запомнить `wasRunning`, проверить фактическую остановку Host до записи,
 * выполнить `applyRestore`, и запустить Host обратно ТОЛЬКО если он был запущен ранее (DSH-011).
 */
internal suspend fun applyBackupRestoreSafely(
    runtimeManager: HostRuntimeManager,
    backup: RuntimeBackupAndDiagnostics,
    workspace: File,
    plan: RestorePlan,
): RestoreApplyOutcome = withContext(Dispatchers.IO) {
    val activePhases = setOf(RuntimePhase.RUNNING, RuntimePhase.STARTING)
    val wasRunning = runSuspendCatching {
        runtimeManager.getStatus().phase in activePhases
    }.getOrDefault(false)
    val stoppedOk = if (!wasRunning) {
        true
    } else {
        val stopResult = runSuspendCatching { runtimeManager.stop() }
        val phase = runSuspendCatching { runtimeManager.getStatus().phase }.getOrNull()
        stopResult.getOrNull()?.isSuccess == true && phase != null && phase !in activePhases
    }
    if (!stoppedOk) {
        runCatching { backup.discardRestore(plan) }
        return@withContext RestoreApplyOutcome(restoredFiles = null, stopFailed = true)
    }
    val applied = backup.applyRestore(plan)
    var restartFailed = false
    if (wasRunning) {
        val startResult = runSuspendCatching { runtimeManager.start(workspace.absolutePath) }
        restartFailed = startResult.isFailure || startResult.getOrNull()?.isFailure == true
    }
    RestoreApplyOutcome(
        restoredFiles = applied.getOrNull(),
        stopFailed = false,
        restartFailed = restartFailed,
    )
}
