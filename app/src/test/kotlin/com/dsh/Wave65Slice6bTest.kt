package com.dsh

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dsh.feature.settings.logic.UsageLedger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Регрессионные тесты Wave 6.5 Follow-Up 1 для 6.5.6b (C-29, DSH-123, DSH-136, DSH-137). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Wave65Slice6bTest {
    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        UsageLedger.clearCache()
        app.getSharedPreferences("dsh_usage_ledger_v1", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        UsageLedger.clearCache()
    }

    @Test
    fun `UsageLedger backs up corrupt JSON even after warm cache and refuses overwrite (DSH-123)`() {
        val prefs = app.getSharedPreferences("dsh_usage_ledger_v1", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        // Прогреваем кеш валидной записью и сбрасываем на диск
        assertTrue(UsageLedger.record(app, UsageLedger.Entry("h/s/1/1/0", now, 100L)))
        UsageLedger.flushPending()
        assertEquals(100L, UsageLedger.peek(app, now + 10).today)

        // Внешнее повреждение SharedPreferences (например, битый JSON после восстановления)
        prefs.edit().putString("entries", "[").commit()
        assertEquals(0L, UsageLedger.peek(app, now + 20).today)
        assertEquals("[", prefs.getString("entries_corrupt_backup", null))

        // Запись поверх полностью битого JSON должна отказывать и не затирать исходник
        assertFalse(UsageLedger.record(app, UsageLedger.Entry("h/s/2/1/0", now + 30, 50L)))
        UsageLedger.flushPending()
        assertEquals("[", prefs.getString("entries", null))

        // Второе отличающееся повреждение должно обновить backup
        prefs.edit().putString("entries", "{broken2").commit()
        UsageLedger.peek(app, now + 40)
        assertEquals("{broken2", prefs.getString("entries_corrupt_backup", null))
    }

    @Test
    fun `UsageLedger coalesced flushPending writes valid entries to prefs (C-29)`() {
        val now = System.currentTimeMillis()
        assertTrue(UsageLedger.record(app, UsageLedger.Entry("h/s/1/1/0", now, 42L)))
        assertTrue(UsageLedger.record(app, UsageLedger.Entry("h/s/1/2/0", now + 1, 58L)))
        UsageLedger.flushPending()
        UsageLedger.clearCache()
        assertEquals(100L, UsageLedger.peek(app, now + 100).today)
    }

    @Test
    fun `pendingChatId rotates on new chat so voice activeChatKey stays unique per draft (DSH-137)`() {
        val ui = AppUiState(
            initialSettings = com.dsh.core.model.AppSettings(),
            initialWorkspace = app.filesDir,
            initialAllFilesAccess = true,
        )
        val keyA = "${ui.effectiveChatHostId}|${ui.selectedSessionId ?: "new:${ui.pendingChatId}"}"
        ui.selectedSessionId = null
        val keyB = "${ui.effectiveChatHostId}|${ui.selectedSessionId ?: "new:${ui.pendingChatId}"}"
        assertFalse("New chat must get a fresh pendingChatId key", keyA == keyB)
    }
}
