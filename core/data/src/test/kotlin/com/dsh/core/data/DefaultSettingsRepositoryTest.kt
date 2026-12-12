package com.dsh.core.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DefaultSettingsRepositoryTest {

    @Test
    fun getSettingsReadsPersistedRowBeforeSettingsFlowWarmsUp() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Application>(),
            DshDatabase::class.java,
        ).allowMainThreadQueries().build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val dao = db.dshDao()
            dao.saveAppSettings(
                AppSettingsEntity(
                    id = "default",
                    defaultModel = "deepseek-reasoner",
                    defaultReasoningLevel = "high",
                    idleStopMinutes = 42,
                    keepAliveOnTask = true,
                    autoBootRecovery = false,
                    highRiskConfirm = true,
                    showCodingView = true,
                    transcriptView = "detailed",
                    enableSoundNotice = false,
                    notificationsEnabled = true,
                    notifyOnTurnComplete = false,
                    notifyOnError = true,
                    remoteHostUrl = "https://remote.example",
                    remoteHostToken = "plain-legacy-token",
                    workspacePath = "/workspace/project",
                ),
            )
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val cipher = SecretCipher { key }
            val repo = DefaultSettingsRepository(dao, scope, cipher)

            // Чтение сразу после создания репозитория (до прогрева settingsFlow) обязано вернуть сохранённую строку из Room.
            val loaded = repo.getSettings()
            assertEquals(42, loaded.idleStopMinutes)
            assertEquals("deepseek-reasoner", loaded.defaultModel)
            assertEquals("plain-legacy-token", loaded.remoteHostToken)
            assertEquals("/workspace/project", loaded.workspacePath)

            // Одновременно миграция под тем же Mutex должна зашифровать открытый токен в БД с AAD (ks2:).
            val storedRow = dao.getAppSettingsOnce()!!
            assertTrue(cipher.isV2Encrypted(storedRow.remoteHostToken))
            assertEquals(
                "plain-legacy-token",
                cipher.decrypt(storedRow.remoteHostToken, aad = DefaultSettingsRepository.TOKEN_AAD, allowLegacyPlaintext = false),
            )
            assertEquals(null, cipher.decrypt(storedRow.remoteHostToken, aad = "wrong:aad", allowLegacyPlaintext = false))
        } finally {
            scope.cancel()
            db.close()
        }
    }

    @Test
    fun twentyConcurrentUpdateSettingsDoNotLoseUpdatesOrRaceWithTokenMigration() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Application>(),
            DshDatabase::class.java,
        ).allowMainThreadQueries().build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val dao = db.dshDao()
            dao.saveAppSettings(
                AppSettingsEntity(
                    id = "default",
                    defaultModel = "deepseek-chat",
                    defaultReasoningLevel = "medium",
                    idleStopMinutes = 0,
                    keepAliveOnTask = true,
                    autoBootRecovery = false,
                    highRiskConfirm = true,
                    showCodingView = false,
                    transcriptView = "compact",
                    enableSoundNotice = false,
                    notificationsEnabled = true,
                    notifyOnTurnComplete = true,
                    notifyOnError = true,
                    remoteHostUrl = "https://host.example",
                    remoteHostToken = "legacy-secret-123",
                    workspacePath = "/w",
                ),
            )
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val cipher = SecretCipher { key }
            val repo = DefaultSettingsRepository(dao, scope, cipher)

            (1..20).map {
                async(Dispatchers.IO) {
                    repo.updateSettings { current ->
                        current.copy(idleStopMinutes = current.idleStopMinutes + 1)
                    }
                }
            }.awaitAll()

            val finalSettings = repo.getSettings()
            assertEquals(20, finalSettings.idleStopMinutes)
            assertEquals("legacy-secret-123", finalSettings.remoteHostToken)
            val rawRow = dao.getAppSettingsOnce()!!
            assertTrue(cipher.isEncrypted(rawRow.remoteHostToken))
        } finally {
            scope.cancel()
            db.close()
        }
    }
}
