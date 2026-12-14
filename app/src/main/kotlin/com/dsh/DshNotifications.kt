package com.dsh

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat

object DshNotifications {
    private const val CHANNEL_ID = "dsh_session_events"
    private const val CHANNEL_PROGRESS_ID = "dsh_agent_progress"
    private var nextId = 2000

    /** Отдельное место для «уснёт через минуту» (1900) и Live Progress (1950); служба Host — 1001. */
    private const val IDLE_WARNING_ID = 1900
    internal const val PROGRESS_NOTIFICATION_ID = 1950

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            val localized = AppLanguage.wrap(context)
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    localized.getString(R.string.notify_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = localized.getString(R.string.notify_channel_desc)
                    lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
                },
            )
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_PROGRESS_ID,
                    localized.getString(R.string.notify_progress_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = localized.getString(R.string.notify_progress_channel_desc)
                    lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
                },
            )
        }
    }

    fun notify(context: Context, title: String, text: String) {
        ensureChannel(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setContentIntent(mainLaunchIntent(context))
            .build()
        runCatching {
            context.getSystemService(NotificationManager::class.java)
                ?.notify(nextId++, notification)
        }
    }

    /** «Host уснёт через минуту» с кнопкой «Не усыплять» (G-13). */
    fun idleWarning(context: Context) {
        ensureChannel(context)
        val keep = PendingIntent.getBroadcast(
            context,
            IDLE_WARNING_ID,
            Intent(context, KeepAwakeReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val body = context.getString(R.string.idle_warning_text)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(context.getString(R.string.idle_warning_title))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setContentIntent(mainLaunchIntent(context))
            .setTimeoutAfter(IDLE_WARNING_MS)
            .addAction(0, context.getString(R.string.idle_warning_keep), keep)
            .build()
        runCatching { context.getSystemService(NotificationManager::class.java)?.notify(IDLE_WARNING_ID, notification) }
    }

    fun cancelIdleWarning(context: Context) {
        runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(IDLE_WARNING_ID) }
    }

    @Volatile
    private var progressStartedAtMs: Long = 0L

    /**
     * Live Progress Notification с интерактивными кнопками «Разрешить» (когда ждёт одобрения и UI разблокирован)
     * и «Стоп». Защищено криптографическим токеном [NotificationActionToken].
     */
    fun showLiveProgress(
        context: Context,
        hostId: String,
        sessionId: String?,
        title: String,
        statusText: String,
        approvalEventId: String? = null,
        approvalToolName: String? = null,
        screenLocked: Boolean = false,
        activeRunning: Boolean = approvalEventId == null,
    ) {
        ensureChannel(context)
        if (activeRunning && progressStartedAtMs == 0L) {
            progressStartedAtMs = System.currentTimeMillis()
        }
        val effectiveTitle = if (approvalEventId != null) {
            context.getString(R.string.notify_progress_approval_title)
        } else {
            title.ifBlank { context.getString(R.string.notify_progress_running) }
        }
        val effectiveBody = when {
            approvalEventId != null && screenLocked ->
                context.getString(R.string.notify_progress_locked_body)
            approvalEventId != null && !approvalToolName.isNullOrBlank() ->
                "$approvalToolName · $statusText".trimEnd(' ', '·')
            else -> statusText.ifBlank { context.getString(R.string.notify_progress_running) }
        }

        val trimmedBody = effectiveBody.take(240)
        val builder = NotificationCompat.Builder(context, CHANNEL_PROGRESS_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(effectiveTitle.take(120))
            .setContentText(trimmedBody)
            .setStyle(NotificationCompat.BigTextStyle().bigText(trimmedBody))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(mainLaunchIntent(context))
            .setProgress(0, 0, activeRunning)
            .setUsesChronometer(activeRunning)
            .apply {
                if (activeRunning && progressStartedAtMs > 0L) {
                    setWhen(progressStartedAtMs)
                }
            }

        if (approvalEventId != null && !screenLocked) {
            builder.addAction(
                0,
                context.getString(R.string.notify_action_approve),
                actionBroadcast(
                    context = context,
                    action = NotificationActionReceiver.ACTION_APPROVE,
                    requestCode = PROGRESS_NOTIFICATION_ID + 1,
                    hostId = hostId,
                    sessionId = sessionId,
                    eventId = approvalEventId,
                ),
            )
        }

        if (!screenLocked && (sessionId != null || approvalEventId != null)) {
            builder.addAction(
                0,
                context.getString(R.string.notify_action_stop),
                actionBroadcast(
                    context = context,
                    action = NotificationActionReceiver.ACTION_STOP,
                    requestCode = PROGRESS_NOTIFICATION_ID + 2,
                    hostId = hostId,
                    sessionId = sessionId,
                    eventId = approvalEventId,
                ),
            )
        }

        runCatching {
            context.getSystemService(NotificationManager::class.java)
                ?.notify(PROGRESS_NOTIFICATION_ID, builder.build())
        }
    }

    fun cancelProgress(context: Context) {
        progressStartedAtMs = 0L
        runCatching {
            context.getSystemService(NotificationManager::class.java)?.cancel(PROGRESS_NOTIFICATION_ID)
        }
    }

    private fun actionBroadcast(
        context: Context,
        action: String,
        requestCode: Int,
        hostId: String,
        sessionId: String?,
        eventId: String?,
    ): PendingIntent {
        val intent = Intent(context, NotificationActionReceiver::class.java).apply {
            this.action = action
            setPackage(context.packageName)
            putExtra(NotificationActionReceiver.EXTRA_NONCE, NotificationActionToken.token)
            putExtra(NotificationActionReceiver.EXTRA_HOST_ID, hostId)
            sessionId?.let { putExtra(NotificationActionReceiver.EXTRA_SESSION_ID, it) }
            eventId?.let { putExtra(NotificationActionReceiver.EXTRA_EVENT_ID, it) }
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun mainLaunchIntent(context: Context): PendingIntent? =
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { launch ->
            PendingIntent.getActivity(
                context,
                0,
                launch.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
}
