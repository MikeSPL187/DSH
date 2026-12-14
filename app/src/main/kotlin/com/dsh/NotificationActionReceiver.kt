package com.dsh

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.dsh.core.model.runSuspendCatching
import com.dsh.feature.settings.logic.DshUserPrefs
import kotlinx.coroutines.launch
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Одноразовый/сессионный криптографический секрет процесса для верификации
 * интерактивных действий в Live Progress Notification («Разрешить» / «Стоп»).
 */
object NotificationActionToken {
    private val secretBytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
    val token: String = Base64.getUrlEncoder().withoutPadding().encodeToString(secretBytes)

    fun verify(candidate: String?): Boolean {
        if (candidate.isNullOrBlank()) return false
        val actualBytes = token.toByteArray(Charsets.UTF_8)
        val candidateBytes = candidate.toByteArray(Charsets.UTF_8)
        return MessageDigest.isEqual(actualBytes, candidateBytes)
    }
}

/**
 * Внутренний приёмник действий из Live Progress Notification (`android:exported="false"`).
 * Проверяет криптографический nonce [NotificationActionToken] и состояние блокировки экрана.
 */
class NotificationActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val nonce = intent.getStringExtra(EXTRA_NONCE)
        if (!NotificationActionToken.verify(nonce)) return

        val app = context.applicationContext as? DshApplication ?: return
        val hostId = intent.getStringExtra(EXTRA_HOST_ID)?.takeIf { it.isNotBlank() } ?: return
        val sessionId = intent.getStringExtra(EXTRA_SESSION_ID)?.takeIf { it.isNotBlank() }
        val eventId = intent.getStringExtra(EXTRA_EVENT_ID)?.takeIf { it.isNotBlank() }

        val km = context.getSystemService(android.app.KeyguardManager::class.java)
        val screenLocked = (DshUserPrefs.biometric && BiometricLock.isLockedNow()) ||
            (km != null && (km.isKeyguardLocked || km.isDeviceLocked))

        when (action) {
            ACTION_APPROVE -> {
                if (eventId == null) return
                // На заблокированном экране не разрешаем действия вслепую из уведомления —
                // обновляем уведомление с подсказкой разблокировать DSH и убираем кнопки.
                if (screenLocked) {
                    val localized = AppLanguage.wrap(context)
                    DshNotifications.showLiveProgress(
                        context = localized,
                        hostId = hostId,
                        sessionId = sessionId,
                        title = localized.getString(R.string.bio_title),
                        statusText = localized.getString(R.string.notify_progress_locked_body),
                        approvalEventId = eventId,
                        screenLocked = true,
                        activeRunning = false,
                    )
                    return
                }
                val pendingResult = goAsync()
                app.applicationScope.launch {
                    try {
                        runSuspendCatching {
                            app.dshRepository.approvals.respondApprovalWaterfall(hostId, eventId, true)
                        }
                    } finally {
                        pendingResult.finish()
                    }
                }
            }

            ACTION_STOP -> {
                if (screenLocked) {
                    val localized = AppLanguage.wrap(context)
                    DshNotifications.showLiveProgress(
                        context = localized,
                        hostId = hostId,
                        sessionId = sessionId,
                        title = localized.getString(R.string.bio_title),
                        statusText = localized.getString(R.string.notify_progress_locked_body),
                        approvalEventId = eventId,
                        screenLocked = true,
                        activeRunning = eventId == null,
                    )
                    return
                }
                val pendingResult = goAsync()
                app.applicationScope.launch {
                    try {
                        if (sessionId != null) {
                            runSuspendCatching {
                                app.dshRepository.cancelSession(hostId, sessionId, stopJobsSince = null)
                            }
                        }
                        if (eventId != null) {
                            runSuspendCatching {
                                app.dshRepository.approvals.respondApprovalWaterfall(hostId, eventId, false)
                            }
                        }
                        DshNotifications.cancelProgress(context)
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
        }
    }

    companion object {
        const val ACTION_APPROVE = "app.dsh.action.NOTIFY_APPROVE"
        const val ACTION_STOP = "app.dsh.action.NOTIFY_STOP"
        const val EXTRA_NONCE = "dsh.notify.nonce"
        const val EXTRA_HOST_ID = "dsh.notify.hostId"
        const val EXTRA_SESSION_ID = "dsh.notify.sessionId"
        const val EXTRA_EVENT_ID = "dsh.notify.eventId"
    }
}
