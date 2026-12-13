package com.dsh

import android.app.Application
import android.content.Context
import androidx.lifecycle.Lifecycle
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
import java.time.LocalDate
import java.time.ZoneId

/** Регрессионные тесты Wave 6.5 Follow-Up 1/2 для 6.5.6b (C-29, DSH-123, DSH-136, DSH-137, DSH-153). */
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

    @Test
    fun `UsageLedger detects external corrupt JSON during 250ms pendingFlushPrefs window and preserves backup (DSH-123)`() {
        val prefs = app.getSharedPreferences("dsh_usage_ledger_v1", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()

        // 1. Сценарий: record() без flushPending(), затем внешняя порча -> peek/record/flushPending не затирают "[".
        assertTrue(UsageLedger.record(app, UsageLedger.Entry("h/s/1/1/0", now, 50L)))
        prefs.edit().putString("entries", "[").commit()

        assertEquals(0L, UsageLedger.peek(app, now + 10).today)
        assertEquals("[", prefs.getString("entries_corrupt_backup", null))
        assertFalse(UsageLedger.record(app, UsageLedger.Entry("h/s/1/2/0", now + 20, 25L)))
        UsageLedger.flushPending()
        assertEquals("[", prefs.getString("entries", null))

        // 2. Сценарий: record() без flushPending(), затем внешняя порча -> сразу flushPending() делает backup и не затирает.
        UsageLedger.clearCache()
        prefs.edit().clear().commit()
        assertTrue(UsageLedger.record(app, UsageLedger.Entry("h/s/2/1/0", now, 75L)))
        prefs.edit().putString("entries", "{corrupt-window").commit()
        UsageLedger.flushPending()
        assertEquals("{corrupt-window", prefs.getString("entries", null))
        assertEquals("{corrupt-window", prefs.getString("entries_corrupt_backup", null))
    }

    @Test
    fun `VoiceInput computeEffectiveVoiceLimits enforces strict min of byte and duration limits without inflating (C-29, DSH-136)`() {
        // Жёсткий байтовый лимит провайдера (меньше временного): не завышается никаким coerceAtLeast/coerceIn.
        val tightBytes = computeEffectiveVoiceLimits(catalogMaxSeconds = 120, catalogMaxAudioBytes = 10_044L)
        assertEquals(120, tightBytes.maxSeconds)
        assertEquals(10_044L, tightBytes.maxAudioBytes)
        assertEquals(10_000L, tightBytes.effectivePcmBytes)

        // Жёсткий временной лимит провайдера (меньше байтового): 5s * 32_000 B/s = 160_000 B.
        val tightDuration = computeEffectiveVoiceLimits(catalogMaxSeconds = 5, catalogMaxAudioBytes = 10_000_000L)
        assertEquals(5, tightDuration.maxSeconds)
        assertEquals(160_000L, tightDuration.effectivePcmBytes)

        // Невалидные (<=0 / <=44) значения падают на безопасные дефолты 120s и 4 MiB.
        val defaults = computeEffectiveVoiceLimits(catalogMaxSeconds = 0, catalogMaxAudioBytes = 44L)
        assertEquals(120, defaults.maxSeconds)
        assertEquals(4L * 1024 * 1024, defaults.maxAudioBytes)
        assertEquals(120L * 32_000L, defaults.effectivePcmBytes)

        // Верхняя граница длительности 600s.
        val capped = computeEffectiveVoiceLimits(catalogMaxSeconds = 999, catalogMaxAudioBytes = 100_000_000L)
        assertEquals(600, capped.maxSeconds)
        assertEquals(600L * 32_000L, capped.effectivePcmBytes)
    }

    @Test
    fun `DayBoundaryEffect increments tick and updates dayStamp on ON_RESUME even within same day (C-29, DSH-153)`() {
        val stampDay1 = currentDayStamp(LocalDate.of(2026, 12, 13), ZoneId.of("UTC"))
        val stampDay2 = currentDayStamp(LocalDate.of(2026, 12, 14), ZoneId.of("Asia/Tokyo"))
        assertEquals("2026-12-13|UTC", stampDay1)
        assertEquals("2026-12-14|Asia/Tokyo", stampDay2)

        val initial = DayBoundaryResumeState(dayStamp = stampDay1, tick = 0)
        // Не-ON_RESUME события не трогают тик и штамп.
        assertEquals(initial, nextDayBoundaryOnLifecycleEvent(initial, Lifecycle.Event.ON_START, stampDay2))
        assertEquals(initial, nextDayBoundaryOnLifecycleEvent(initial, Lifecycle.Event.ON_PAUSE, stampDay2))
        assertEquals(initial, nextDayBoundaryOnLifecycleEvent(initial, Lifecycle.Event.ON_STOP, stampDay2))

        // Возврат из deep sleep в тот же день всё равно инкрементирует тик для пересчёта таймера до полуночи.
        val resumedSameDay = nextDayBoundaryOnLifecycleEvent(initial, Lifecycle.Event.ON_RESUME, stampDay1)
        assertEquals(1, resumedSameDay.tick)
        assertEquals(stampDay1, resumedSameDay.dayStamp)

        // Возврат после смены даты/часового пояса обновляет штамп и инкрементирует тик.
        val resumedNextDay = nextDayBoundaryOnLifecycleEvent(resumedSameDay, Lifecycle.Event.ON_RESUME, stampDay2)
        assertEquals(2, resumedNextDay.tick)
        assertEquals(stampDay2, resumedNextDay.dayStamp)
    }
}
