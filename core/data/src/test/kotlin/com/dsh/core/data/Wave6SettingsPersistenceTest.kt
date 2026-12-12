package com.dsh.core.data

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Wave6SettingsPersistenceTest {

    @Test
    fun `wave6 search and image gen settings persist across repository instances`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("dsh_wave6_settings", Context.MODE_PRIVATE).edit().clear().commit()
        val db = Room.inMemoryDatabaseBuilder(ctx, DshDatabase::class.java).build()
        val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val repo1 = DefaultSettingsRepository(db.dshDao(), scope1, context = ctx)
            runBlocking {
                repo1.updateSettings {
                    it.copy(
                        showCodingView = true,
                        directSearchProvider = "SEARXNG",
                        directSearchCustomUrl = "https://search.example.org/search",
                        imageGenProvider = "GEMINI_IMAGEN",
                    )
                }
            }

            val repo2 = DefaultSettingsRepository(db.dshDao(), scope2, context = ctx)
            val restored = runBlocking { repo2.getSettings() }
            assertEquals(true, restored.showCodingView)
            assertEquals("SEARXNG", restored.directSearchProvider)
            assertEquals("https://search.example.org/search", restored.directSearchCustomUrl)
            assertEquals("GEMINI_IMAGEN", restored.imageGenProvider)
        } finally {
            scope1.cancel()
            scope2.cancel()
            db.close()
        }
    }
}
