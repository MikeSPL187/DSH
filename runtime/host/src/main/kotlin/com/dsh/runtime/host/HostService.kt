package com.dsh.runtime.host

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class HostService : Service() {

    companion object {
        private const val TAG = "HostService"
        const val CHANNEL_ID = "dsh_host_runtime_channel"
        const val NOTIFICATION_ID = 1001
        const val ACTION_START = "com.dsh.runtime.host.START"
        const val ACTION_STOP = "com.dsh.runtime.host.STOP"
        /** Кнопка «Остановить» в уведомлении: остановить Host (затем manager пошлёт [ACTION_STOP]). */
        const val ACTION_USER_STOP = "com.dsh.runtime.host.USER_STOP"

        private const val PREFS = "dsh_host_service"
        private const val KEY_KEEP_ALIVE = "keep_alive_on_task_removed"

        /**
         * Синхронизировать настройку «Работать в фоне, пока есть задачи» (аудит F-10/N-18). Систему может пересоздать службу,
         * когда интерфейса приложения нет, поэтому значение хранится в SharedPreferences, а не только в памяти.
         */
        fun setKeepAliveOnTaskRemoved(context: Context, keepAlive: Boolean) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_KEEP_ALIVE, keepAlive).apply()
        }

        private fun keepAliveOnTaskRemoved(context: Context): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_KEEP_ALIVE, true)

        /** Держит Host после ухода из приложения, пока идёт задача; затем сервис его остановит. */
        const val ACTION_KEEP_WHILE_TASKS = "com.dsh.runtime.host.KEEP_WHILE_TASKS"

        private const val IDLE_CHECK_MS = 30_000L
        private const val WAKE_LOCK_TIMEOUT_MS = 2 * 60_000L
        private const val WAKE_LOCK_RENEW_MIN_MS = 25_000L

        /**
         * Оставлять ли Host работать, когда пользователь ушёл из приложения: только если
         * включена «защита долгих задач» И задача агента действительно выполняется.
         * Раньше выход кнопкой «Назад» обрывал идущую задачу, а смахивание из «Недавних»
         * при включённой настройке оставляло Host в фоне навсегда даже без задач.
         */
        fun shouldKeepHostInBackground(context: Context): Boolean =
            keepAliveOnTaskRemoved(context) && HostRuntimeHolder.hasRunningTasks?.invoke() == true

        @androidx.annotation.VisibleForTesting
        @Volatile
        var startForegroundOverride: ((Service, Int, Notification, Int) -> Unit)? = null
    }

    private val idleHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var latestStartId: Int = -1
    private val stopWhenTasksDone = object : Runnable {
        override fun run() {
            if (HostRuntimeHolder.isUiVisible?.invoke() == true) return
            if (HostRuntimeHolder.hasRunningTasks?.invoke() == true) {
                idleHandler.postDelayed(this, IDLE_CHECK_MS)
            } else {
                stopHostAndSelf(reason = HostStopReason.TASKS_FINISHED)
            }
        }
    }

    private fun watchUntilTasksDone() {
        idleHandler.removeCallbacks(stopWhenTasksDone)
        idleHandler.postDelayed(stopWhenTasksDone, IDLE_CHECK_MS)
        syncWakeLockOnMain()
    }

    /**
     * Настройка обещала «системную блокировку сна на время задач», но WAKE_LOCK не
     * брался ни разу: с выключенным экраном CPU засыпал и долгая задача агента вставала.
     * Держим PARTIAL_WAKE_LOCK, только пока задача реально идёт; при отсутствии задач
     * таймер полностью останавливается и пробуждается только через [HostRuntimeHolder.onTaskActivityChanged].
     */
    private var wakeLock: android.os.PowerManager.WakeLock? = null
    private var wakeLockTickScheduled: Boolean = false
    private var lastWakeLockAcquireElapsedMs: Long = 0L
    private val wakeLockSyncPosted = java.util.concurrent.atomic.AtomicBoolean(false)

    @androidx.annotation.VisibleForTesting
    fun isWakeLockTickScheduledForTest(): Boolean = wakeLockTickScheduled

    private val wakeLockTick = object : Runnable {
        override fun run() {
            wakeLockTickScheduled = false
            syncWakeLockOnMain()
        }
    }
    private val wakeLockSyncRunnable = Runnable {
        wakeLockSyncPosted.set(false)
        syncWakeLockOnMain()
    }
    private val taskActivityListener: () -> Unit = {
        if (wakeLockSyncPosted.compareAndSet(false, true)) {
            idleHandler.post(wakeLockSyncRunnable)
        }
    }

    private fun syncWakeLockOnMain() {
        val needed = keepAliveOnTaskRemoved(this@HostService) &&
            HostRuntimeHolder.hasRunningTasks?.invoke() == true
        if (needed) {
            val lock = wakeLock ?: (getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)
                ?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "dsh:agent-task")
                ?.apply { setReferenceCounted(false) }
                .also { wakeLock = it }
            val now = android.os.SystemClock.elapsedRealtime()
            val shouldAcquire = lock != null && (!lock.isHeld || now - lastWakeLockAcquireElapsedMs >= WAKE_LOCK_RENEW_MIN_MS)
            if (shouldAcquire) {
                runCatching {
                    lock?.acquire(WAKE_LOCK_TIMEOUT_MS)
                    lastWakeLockAcquireElapsedMs = now
                }
            }
            if (!wakeLockTickScheduled) {
                wakeLockTickScheduled = true
                idleHandler.postDelayed(wakeLockTick, IDLE_CHECK_MS)
            }
        } else {
            releaseWakeLock()
            idleHandler.removeCallbacks(wakeLockTick)
            wakeLockTickScheduled = false
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { lock -> if (lock.isHeld) runCatching { lock.release() } }
        lastWakeLockAcquireElapsedMs = 0L
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private object Api31 {
        fun isForegroundStartNotAllowed(e: Throwable): Boolean =
            e is android.app.ForegroundServiceStartNotAllowedException
    }

    private fun promoteToForeground(notification: Notification): Boolean {
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        return try {
            val override = startForegroundOverride
            if (override != null) {
                override(this, NOTIFICATION_ID, notification, fgsType)
            } else {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
            }
            true
        } catch (e: RuntimeException) {
            val blocked = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && Api31.isForegroundStartNotAllowed(e)) ||
                e is SecurityException ||
                e is IllegalStateException
            if (blocked) {
                android.util.Log.w(TAG, "Foreground service start not allowed", e)
                false
            } else {
                throw e
            }
        }
    }

    override fun onDestroy() {
        if (HostRuntimeHolder.onTaskActivityChanged === taskActivityListener) {
            HostRuntimeHolder.onTaskActivityChanged = null
        }
        serviceScope.cancel()
        idleHandler.removeCallbacks(stopWhenTasksDone)
        idleHandler.removeCallbacks(wakeLockTick)
        idleHandler.removeCallbacks(wakeLockSyncRunnable)
        wakeLockSyncPosted.set(false)
        wakeLockTickScheduled = false
        releaseWakeLock()
        super.onDestroy()
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        HostRuntimeHolder.onTaskActivityChanged = taskActivityListener
        // Обязательство startForegroundService выполняем сразу при создании: на медленном
        // устройстве onStartCommand может прийти позже лимита в 5–10 секунд.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // Android 12+ может запретить foreground из фона: не роняем процесс,
            // onStartCommand корректно остановит сервис при отказе.
            promoteToForeground(buildForegroundNotification(getString(R.string.host_service_running)))
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        when (intent?.action) {
            ACTION_STOP -> {
                // stopSelfResult(startId), а не stopSelf(): если за STOP уже стоит новый
                // startForegroundService (быстрый перезапуск Host), безусловная остановка
                // убивала сервис до его startForeground — система роняла процесс
                // RemoteServiceException (воспроизведено на эмуляторе Android 8).
                if (stopSelfResult(startId)) {
                    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                }
                return START_NOT_STICKY
            }
            ACTION_USER_STOP -> {
                stopHostAndSelf(startId, HostStopReason.USER)
                return START_NOT_STICKY
            }
            ACTION_KEEP_WHILE_TASKS -> {
                if (!promoteToForeground(buildForegroundNotification(getString(R.string.host_service_running)))) {
                    stopSelfResult(startId)
                    return START_NOT_STICKY
                }
                watchUntilTasksDone()
                return START_NOT_STICKY
            }
            else -> {
                idleHandler.removeCallbacks(stopWhenTasksDone)
                val notification = buildForegroundNotification(getString(R.string.host_service_running))
                if (!promoteToForeground(notification)) {
                    stopSelfResult(startId)
                    return START_NOT_STICKY
                }
                syncWakeLockOnMain()
                return START_NOT_STICKY
            }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Пользователь включил «Работать в фоне, пока есть задачи»: смахнули интерфейс — Host не останавливается, уведомление
        // остаётся, «Остановить» доступно всегда. Если выключено — как раньше: остановить вместе с Host и не оставлять в фоне
        // процессов proot/Node. (В manifest stopWithTask=false, иначе этот колбэк не вызывается вовсе.)
        if (shouldKeepHostInBackground(this)) {
            watchUntilTasksDone()
        } else {
            stopHostAndSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    private fun stopHostAndSelf(startId: Int? = null, reason: HostStopReason = HostStopReason.UI_CLOSED) {
        val manager = HostRuntimeHolder.manager
        val requestedStartId = startId ?: latestStartId
        serviceScope.launch {
            if (reason != HostStopReason.USER && HostRuntimeHolder.isUiVisible?.invoke() == true) return@launch
            if (reason == HostStopReason.TASKS_FINISHED && HostRuntimeHolder.hasRunningTasks?.invoke() == true) {
                idleHandler.post { watchUntilTasksDone() }
                return@launch
            }
            if (manager != null) {
                runSuspendCatching { manager.stop(reason) }
            }
            idleHandler.post {
                if (reason != HostStopReason.USER && HostRuntimeHolder.isUiVisible?.invoke() == true) return@post
                if (reason == HostStopReason.TASKS_FINISHED && HostRuntimeHolder.hasRunningTasks?.invoke() == true) {
                    watchUntilTasksDone()
                    return@post
                }
                if (requestedStartId > 0 && latestStartId != requestedStartId) return@post
                val target = if (requestedStartId > 0) requestedStartId else latestStartId
                if (target > 0) {
                    if (stopSelfResult(target)) {
                        ServiceCompat.stopForeground(this@HostService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    }
                } else {
                    ServiceCompat.stopForeground(this@HostService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.host_service_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.host_service_channel_desc)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun buildForegroundNotification(content: String): Notification {
        val openApp = packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
            PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, HostService::class.java).setAction(ACTION_USER_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.host_service_title))
            .setContentText(content)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .setContentIntent(openApp)
            .addAction(0, getString(R.string.host_service_stop), stop)
            .build()
    }
}


