package com.dsh.core.data

import android.content.Context
import com.dsh.core.model.AppSettings
import com.dsh.core.model.SettingsRepository
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * @param secretCipher шифрование токена удалённого Host (аудит F-04/N-14); null — хранить открыто,
 *   только для тестов.
 * @param context опциональный контекст приложения для хранения настроек Wave 6 (`directSearchProvider`,
 *   `directSearchCustomUrl`, `imageGenProvider`) в `SharedPreferences` без изменения схемы Room v6.
 */
class DefaultSettingsRepository(
    private val dao: DshDao,
    private val scope: CoroutineScope,
    private val secretCipher: SecretCipher? = null,
    private val context: Context? = null,
) : SettingsRepository {

    private data class Wave6ExtraSettings(
        val directSearchProvider: String = "DEEPSEEK_SEARCH",
        val directSearchCustomUrl: String = "",
        val imageGenProvider: String = "OPENAI",
    )

    private val mutex = Mutex()
    private val extraFlow = MutableStateFlow(Wave6ExtraSettings())
    @Volatile
    private var extraLoaded = context == null
    @Volatile
    private var legacyMigrationCompleted = secretCipher == null

    private fun ensureExtraLoadedLocked(): Wave6ExtraSettings {
        if (!extraLoaded && context != null) {
            val prefs = context.getSharedPreferences(WAVE6_PREFS_NAME, Context.MODE_PRIVATE)
            val loaded = Wave6ExtraSettings(
                directSearchProvider = prefs.getString(KEY_DIRECT_SEARCH_PROVIDER, null)
                    ?.takeIf { it.isNotBlank() } ?: "DEEPSEEK_SEARCH",
                directSearchCustomUrl = prefs.getString(KEY_DIRECT_SEARCH_CUSTOM_URL, null).orEmpty(),
                imageGenProvider = prefs.getString(KEY_IMAGE_GEN_PROVIDER, null)
                    ?.takeIf { it.isNotBlank() } ?: "OPENAI",
            )
            extraFlow.value = loaded
            extraLoaded = true
        }
        return extraFlow.value
    }

    private fun saveExtraLocked(extra: Wave6ExtraSettings) {
        extraLoaded = true
        extraFlow.value = extra
        context?.getSharedPreferences(WAVE6_PREFS_NAME, Context.MODE_PRIVATE)
            ?.edit()
            ?.putString(KEY_DIRECT_SEARCH_PROVIDER, extra.directSearchProvider)
            ?.putString(KEY_DIRECT_SEARCH_CUSTOM_URL, extra.directSearchCustomUrl)
            ?.putString(KEY_IMAGE_GEN_PROVIDER, extra.imageGenProvider)
            ?.apply()
    }

    /**
     * Прочитать токен с привязкой AAD ([TOKEN_AAD]). После завершения разовой миграции legacy-записей
     * постоянный plaintext-fallback отключён (`allowLegacyPlaintext = false`).
     */
    private fun revealToken(stored: String, allowLegacyPlaintext: Boolean = !legacyMigrationCompleted): String =
        secretCipher?.decrypt(stored, aad = TOKEN_AAD, allowLegacyPlaintext = allowLegacyPlaintext)
            ?: if (secretCipher == null) stored else ""

    /** Записать токен под AES-256-GCM с AAD ([TOKEN_AAD]); при ошибке шифрования открытый текст не сохраняется. */
    private fun sealToken(plain: String): String {
        val cipher = secretCipher ?: return plain
        return runCatching { cipher.encrypt(plain, aad = TOKEN_AAD) }.getOrDefault("")
    }

    private fun AppSettingsEntity.toModel(extra: Wave6ExtraSettings): AppSettings = AppSettings(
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
        directSearchProvider = extra.directSearchProvider,
        directSearchCustomUrl = extra.directSearchCustomUrl,
        imageGenProvider = extra.imageGenProvider,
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
        val extra = ensureExtraLoadedLocked()
        val entity = dao.getAppSettingsOnce() ?: return AppSettings(
            directSearchProvider = extra.directSearchProvider,
            directSearchCustomUrl = extra.directSearchCustomUrl,
            imageGenProvider = extra.imageGenProvider,
        )
        if (secretCipher != null) {
            val stored = entity.remoteHostToken
            if (stored.isNotEmpty() && !secretCipher.isV2Encrypted(stored)) {
                val migratedPlain = secretCipher.decrypt(
                    stored = stored,
                    aad = TOKEN_AAD,
                    allowLegacyPlaintext = !legacyMigrationCompleted,
                )
                if (!migratedPlain.isNullOrEmpty()) {
                    val resealed = sealToken(migratedPlain)
                    if (resealed.isNotEmpty()) {
                        dao.saveAppSettings(entity.copy(remoteHostToken = resealed))
                        legacyMigrationCompleted = true
                        return entity.copy(remoteHostToken = resealed).toModel(extra)
                    }
                }
            }
            legacyMigrationCompleted = true
        }
        return entity.toModel(extra)
    }

    init {
        // Разовая миграция старого открытого токена и загрузка Wave 6 prefs на Dispatchers.IO под mutex.
        if (secretCipher != null || context != null) {
            scope.launch(Dispatchers.IO) {
                runSuspendCatching {
                    mutex.withLock { readCurrentLocked() }
                }
            }
        }
    }

    val settingsFlow: StateFlow<AppSettings> = combine(dao.getAppSettings(), extraFlow) { entity, extra ->
        entity?.toModel(extra) ?: AppSettings(
            directSearchProvider = extra.directSearchProvider,
            directSearchCustomUrl = extra.directSearchCustomUrl,
            imageGenProvider = extra.imageGenProvider,
        )
    }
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
            legacyMigrationCompleted = true
            dao.saveAppSettings(updated.toEntity(sealToken(updated.remoteHostToken)))
            saveExtraLocked(
                Wave6ExtraSettings(
                    directSearchProvider = updated.directSearchProvider,
                    directSearchCustomUrl = updated.directSearchCustomUrl,
                    imageGenProvider = updated.imageGenProvider,
                ),
            )
        }
    }

    internal companion object {
        const val TOKEN_AAD = "app_settings:remote_host_token"
        private const val WAVE6_PREFS_NAME = "dsh_wave6_settings"
        const val KEY_DIRECT_SEARCH_PROVIDER = "direct_search_provider"
        const val KEY_DIRECT_SEARCH_CUSTOM_URL = "direct_search_custom_url"
        const val KEY_IMAGE_GEN_PROVIDER = "image_gen_provider"
    }
}

