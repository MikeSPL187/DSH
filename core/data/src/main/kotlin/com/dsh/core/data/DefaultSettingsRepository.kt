package com.dsh.core.data

import com.dsh.core.model.AppSettings
import com.dsh.core.model.SettingsRepository
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * @param secretCipher шифрование токена удалённого Host (аудит F-04/N-14); null — хранить открыто,
 *   только для тестов.
 */
class DefaultSettingsRepository(
    private val dao: DshDao,
    private val scope: CoroutineScope,
    private val secretCipher: SecretCipher? = null,
) : SettingsRepository {

    private val mutex = Mutex()

    /** Прочитать токен: шифр расшифровывается, старый открытый текст — как есть; не расшифровать (ключ утерян) — токена нет. */
    private fun revealToken(stored: String): String =
        secretCipher?.decrypt(stored) ?: if (secretCipher == null) stored else ""

    /** Записать токен: если шифрование не удалось, открытый текст не сохраняется — пусть пользователь введёт снова. */
    private fun sealToken(plain: String): String {
        val cipher = secretCipher ?: return plain
        return runCatching { cipher.encrypt(plain) }.getOrDefault("")
    }

    private fun AppSettingsEntity.toModel(): AppSettings = AppSettings(
        defaultModel = defaultModel,
        defaultReasoningLevel = defaultReasoningLevel,
        idleStopMinutes = idleStopMinutes,
        keepAliveOnTask = keepAliveOnTask,
        autoBootRecovery = autoBootRecovery,
        highRiskConfirm = highRiskConfirm,
        showCodingView = showCodingView,
        transcriptView = transcriptView,
        enableSoundNotice = enableSoundNotice,
        notificationsEnabled = notificationsEnabled,
        notifyOnTurnComplete = notifyOnTurnComplete,
        notifyOnError = notifyOnError,
        remoteHostUrl = remoteHostUrl,
        remoteHostToken = revealToken(remoteHostToken),
        workspacePath = workspacePath,
    )

    private fun AppSettings.toEntity(sealedToken: String): AppSettingsEntity = AppSettingsEntity(
        id = "default",
        defaultModel = defaultModel,
        defaultReasoningLevel = defaultReasoningLevel,
        idleStopMinutes = idleStopMinutes,
        keepAliveOnTask = keepAliveOnTask,
        autoBootRecovery = autoBootRecovery,
        highRiskConfirm = highRiskConfirm,
        showCodingView = showCodingView,
        transcriptView = transcriptView,
        enableSoundNotice = enableSoundNotice,
        notificationsEnabled = notificationsEnabled,
        notifyOnTurnComplete = notifyOnTurnComplete,
        notifyOnError = notifyOnError,
        remoteHostUrl = remoteHostUrl,
        remoteHostToken = sealedToken,
        workspacePath = workspacePath,
    )

    /**
     * Читает актуальное состояние напрямую из Room под [mutex] (не из потенциально непрогретого [settingsFlow.value]).
     * Если найден незашифрованный токен при включённом [secretCipher], сразу выполняет атомарную миграцию под тем же [mutex].
     */
    private suspend fun readCurrentLocked(): AppSettings {
        val entity = dao.getAppSettingsOnce() ?: return AppSettings()
        if (secretCipher != null) {
            val stored = entity.remoteHostToken
            if (stored.isNotEmpty() && !secretCipher.isEncrypted(stored)) {
                dao.saveAppSettings(entity.copy(remoteHostToken = sealToken(stored)))
            }
        }
        return entity.toModel()
    }

    init {
        // Разовая миграция старого открытого токена — сериализована через тот же mutex, что и updateSettings.
        if (secretCipher != null) {
            scope.launch(Dispatchers.IO) {
                runSuspendCatching {
                    mutex.withLock { readCurrentLocked() }
                }
            }
        }
    }

    val settingsFlow: StateFlow<AppSettings> = dao.getAppSettings()
        .map { entity -> entity?.toModel() ?: AppSettings() }
        .flowOn(Dispatchers.IO)
        .stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = AppSettings(),
        )

    override suspend fun getSettings(): AppSettings = withContext(Dispatchers.IO) {
        mutex.withLock { readCurrentLocked() }
    }

    override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = readCurrentLocked()
            val updated = transform(current)
            dao.saveAppSettings(updated.toEntity(sealToken(updated.remoteHostToken)))
        }
    }
}

