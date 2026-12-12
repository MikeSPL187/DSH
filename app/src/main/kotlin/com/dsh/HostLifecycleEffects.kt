package com.dsh

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.dsh.runtime.host.HostProcessRunner
import com.dsh.runtime.host.HostRuntimeManager
import com.dsh.runtime.host.RuntimePhase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

// Эффекты жизненного цикла Host вынесены из MainAppHost (аудит F-13): основной метод
// и так близок к лимиту размера, а эти блоки независимы от остального UI.

/**
 * Android 13+: без runtime-разрешения POST_NOTIFICATIONS система молча блокирует все
 * уведомления DSH (готово, ошибка, запрос одобрения). Спрашиваем один раз, пока
 * уведомления включены в настройках.
 */
@Composable
internal fun NotificationPermissionEffect(notificationsEnabled: Boolean) {
    val context = LocalContext.current
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { _ -> }
    LaunchedEffect(notificationsEnabled) {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) return@LaunchedEffect
        if (!notificationsEnabled) return@LaunchedEffect
        val prefs = context.getSharedPreferences("dsh_permissions", android.content.Context.MODE_PRIVATE)
        val granted = context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!granted && !prefs.getBoolean("notifications_asked", false)) {
            prefs.edit().putBoolean("notifications_asked", true).apply()
            runCatching { launcher.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
        }
    }
}

/**
 * «Авто-сон при простое»: останавливает локальный Host после [idleMinutes] минут без
 * действий, если ничего не занято ([busy]), и снова запускает его при следующем касании.
 * За минуту до сна — уведомление с «Не усыплять» (G-13).
 */
@Composable
internal fun IdleHostStopEffect(
    runtimeManager: HostRuntimeManager,
    runner: HostProcessRunner,
    idleMinutes: Int,
    busy: Boolean,
    workspace: File,
    notificationsEnabled: Boolean,
    isLocalHost: Boolean = true,
) {
    val context = LocalContext.current
    val minutes by rememberUpdatedState(idleMinutes)
    val isBusy by rememberUpdatedState(busy)
    val notify by rememberUpdatedState(notificationsEnabled)
    val currentWorkspace by rememberUpdatedState(workspace)
    val localHost by rememberUpdatedState(isLocalHost)
    LaunchedEffect(Unit) {
        var warnedFor = -1L
        while (true) {
            delay(30_000)
            if (!localHost) continue
            val last = UserActivity.lastInteraction.value
            val now = android.os.SystemClock.elapsedRealtime()
            val phase = runner.statusFlow.value.phase
            val effectiveBusy = isBusy || AutomationRunner.hasActiveRuns()
            if (notify && warnedFor != last && idleWarningDue(minutes, phase, effectiveBusy, last, now)) {
                warnedFor = last
                DshNotifications.idleWarning(context)
            }
            if (shouldIdleStopHost(minutes, phase, effectiveBusy, last, now)) {
                DshNotifications.cancelIdleWarning(context)
                UserActivity.stoppedForIdle = true
                withContext(Dispatchers.IO) {
                    com.dsh.core.model.runSuspendCatching {
                        runtimeManager.stop(com.dsh.runtime.host.HostStopReason.IDLE)
                    }
                }
                if (UserActivity.lastInteraction.value != last) UserActivity.touch()
            }
        }
    }
    LaunchedEffect(Unit) {
        UserActivity.lastInteraction.collect {
            DshNotifications.cancelIdleWarning(context)
            if (!localHost) return@collect
            val status = runner.statusFlow.value
            if (UserActivity.stoppedForIdle && status.phase == RuntimePhase.STOPPED) {
                UserActivity.stoppedForIdle = false
                if (status.stopReason == com.dsh.runtime.host.HostStopReason.IDLE) {
                    withContext(Dispatchers.IO) {
                        com.dsh.core.model.runSuspendCatching { runtimeManager.start(currentWorkspace.absolutePath) }
                    }
                }
            }
        }
    }
}

/**
 * Агент ждёт решения, а приложение свёрнуто: без уведомления запрос молча истекал,
 * и задача завершалась отказом.
 */
@Composable
internal fun AgentWaitingNotificationsEffect(
    approvalIds: List<String>,
    questionIds: List<String>,
    notificationsEnabled: Boolean,
    notifAskEnabled: Boolean = com.dsh.feature.settings.logic.DshUserPrefs.notifAsk,
) {
    val context = LocalContext.current
    val notified = remember { mutableSetOf<String>() }
    val isForeground by UserActivity.isForegroundFlow.collectAsState()
    LaunchedEffect(approvalIds, questionIds, isForeground, notificationsEnabled, notifAskEnabled) {
        val activeIds = (approvalIds + questionIds).toSet()
        notified.retainAll(activeIds)
        // Проверяем DshUserPrefs.notifAsk (DSH-185) и не сжигаем eventId на переднем плане (DSH-189).
        if (isForeground || !notificationsEnabled || !notifAskEnabled) return@LaunchedEffect
        val waiting = approvalIds.map { it to true } + questionIds.map { it to false }
        waiting.forEach { (eventId, isApproval) ->
            if (eventId !in notified) {
                notified.add(eventId)
                DshNotifications.notify(
                    context,
                    context.getString(if (isApproval) R.string.approval_request_title else R.string.question_request_title),
                    context.getString(R.string.notify_agent_waiting_body),
                )
            }
        }
    }
}
