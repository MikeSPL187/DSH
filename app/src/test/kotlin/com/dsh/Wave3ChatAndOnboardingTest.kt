package com.dsh

import com.dsh.core.model.RunState
import com.dsh.core.model.RunStatus
import com.dsh.core.protocol.RemoteEvent
import com.dsh.feature.runtime.KeyCheck
import com.dsh.feature.runtime.OnboardingKeyDraft
import com.dsh.feature.runtime.OnboardingProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Регрессионные тесты Wave 3.2: ChatRunJournal requestId/seq, LAN/VPN транспорт, OnboardingKeyDraft и токены подписки. */
class Wave3ChatAndOnboardingTest {
    private fun prompt(id: String, sessionId: String = "s1", createdAt: Long = 10_000L) = SavedPrompt(
        text = "hello",
        prompt = "hello",
        images = emptyList(),
        model = ModelChoice("deepseek-chat", "deepseek"),
        id = id,
        sessionId = sessionId,
        createdAt = createdAt,
    )

    @Test
    fun `journal correlates turn start and end by requestId even with skewed remote clocks`() = JournalTestFixture().use { fixture ->
        val journal = fixture.open()
        journal.put(prompt(id = "req-1", createdAt = 50_000L))
        journal.put(prompt(id = "req-2", createdAt = 50_001L).copy(submissionOrder = 2))

        // Часы удалённого Host сильно отстают (at = 100 < createdAt = 50_000), но requestId совпадает с req-2.
        journal.onEvent("remote-1", RemoteEvent.SessionRunning("s1", true, seq = 4, at = 100L, requestId = "req-2"))
        // Событие для другого хоста не должно трогать local-host.
        assertEquals(RunStatus.QUEUED, journal.records.value.first { it.id == "req-2" }.status)

        journal.onEvent("local-host", RemoteEvent.SessionRunning("s1", true, seq = 4, at = 100L, requestId = "req-2"))
        assertEquals(RunStatus.QUEUED, journal.records.value.first { it.id == "req-1" }.status)
        assertEquals(RunStatus.RUNNING, journal.records.value.first { it.id == "req-2" }.status)

        journal.onEvent(
            "local-host",
            RemoteEvent.TurnCompleted("s1", RunState(RunStatus.SUCCEEDED, seq = 5, at = 101L), requestId = "req-2"),
        )
        assertEquals(listOf("req-1"), journal.records.value.map { it.id })
    }

    @Test
    fun `journal falls back to monotonic seq above baselineSeq when remote clock is behind`() = JournalTestFixture().use { fixture ->
        val journal = fixture.open()
        // Сессия уже имела исторические события до seq = 10.
        journal.onEvent("local-host", RemoteEvent.SessionRunning("s1", false, seq = 10, at = 100L))
        journal.put(prompt(id = "req-skew", createdAt = 999_999L))
        assertEquals(10L, journal.records.value.single().baselineSeq)

        // Старый seq <= 10 игнорируется.
        journal.onEvent("local-host", RemoteEvent.SessionRunning("s1", true, seq = 9, at = 200L))
        assertEquals(RunStatus.QUEUED, journal.records.value.single().status)

        // Новый seq = 11 > baselineSeq(10) принимается несмотря на at = 200 < createdAt = 999_999!
        journal.onEvent("local-host", RemoteEvent.SessionRunning("s1", true, seq = 11, at = 200L))
        assertEquals(RunStatus.RUNNING, journal.records.value.single().status)

        journal.onEvent("local-host", RemoteEvent.TurnCompleted("s1", RunState(RunStatus.SUCCEEDED, seq = 12, at = 205L)))
        assertTrue(journal.records.value.isEmpty())
    }

    @Test
    fun `chat sender allows internet and LAN or VPN transports while blocking full offline`() {
        assertFalse(hasUsableTransport(hasActiveNetwork = false, hasInternet = false, hasLanOrVpn = false))
        assertFalse(hasUsableTransport(hasActiveNetwork = true, hasInternet = false, hasLanOrVpn = false))
        assertTrue(hasUsableTransport(hasActiveNetwork = true, hasInternet = true, hasLanOrVpn = false))
        assertTrue(hasUsableTransport(hasActiveNetwork = true, hasInternet = false, hasLanOrVpn = true))
    }

    @Test
    fun `onboarding key draft survives in memory and clears explicitly`() {
        OnboardingKeyDraft.clear()
        assertEquals("", OnboardingKeyDraft.get())
        OnboardingKeyDraft.set("sk-live-secret-123")
        assertEquals("sk-live-secret-123", OnboardingKeyDraft.get())
        OnboardingKeyDraft.clear()
        assertEquals("", OnboardingKeyDraft.get())
    }

    @Test
    fun `checkApiKey rejects subscription token before touching network`() = runBlocking {
        // sk-ant-oat01-... — OAuth-токен подписки Claude, запрещённый ProviderCatalog.isSubscriptionToken.
        val result = checkApiKey(OnboardingProvider.DEEPSEEK, "", "sk-ant-oat01-example-token")
        assertEquals(KeyCheck.Subscription, result)
    }

    @Test
    fun `model catalog cache state applies IO snapshot only when empty`() {
        val state = ModelCatalogCacheState(emptyCachedModelCatalog())
        assertTrue(state.ids.isEmpty())
        state.applyIfEmpty(CachedModelCatalog(groups = emptyList(), names = listOf("DeepSeek"), ids = listOf("deepseek-chat")))
        assertEquals(listOf("deepseek-chat"), state.ids)
        assertEquals(listOf("DeepSeek"), state.names)
        // Не перезаписывает уже свежий каталог из сети/Host.
        state.applyIfEmpty(CachedModelCatalog(groups = emptyList(), names = listOf("Stale"), ids = listOf("stale-model")))
        assertEquals(listOf("deepseek-chat"), state.ids)
        assertEquals(listOf("DeepSeek"), state.names)
    }
}
