package com.dsh.feature.settings

import com.dsh.feature.settings.logic.ModelTariffs
import com.dsh.feature.settings.logic.UsageLedger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneOffset

class UsageLedgerBreakdownTest {
    private val zone = ZoneOffset.UTC
    private val baseDay = LocalDate.of(2026, 6, 15)
    private val now = baseDay.atTime(15, 0).toInstant(zone).toEpochMilli()

    private fun est(usd: String) = ModelTariffs.Estimate("USD", BigDecimal(usd), BigDecimal(usd), "test")

    @Test
    fun `breakdown computes Today Week Month windows and provider shares accurately`() {
        val todayT1 = baseDay.atTime(10, 0).toInstant(zone).toEpochMilli()
        val todayT2 = baseDay.atTime(12, 30).toInstant(zone).toEpochMilli()
        val threeDaysAgo = baseDay.minusDays(3).atTime(9, 0).toInstant(zone).toEpochMilli()
        val tenDaysAgo = baseDay.minusDays(10).atTime(9, 0).toInstant(zone).toEpochMilli()

        val entries = listOf(
            UsageLedger.Entry("local/sessA/1/1/0", todayT1, 1000L, provider = "deepseek", estimate = est("0.30")),
            UsageLedger.Entry("local/sessB/1/1/0", todayT2, 2000L, provider = "anthropic", estimate = est("0.70")),
            UsageLedger.Entry("local/sessC/1/1/0", threeDaysAgo, 3000L, provider = "deepseek", estimate = est("1.00")),
            UsageLedger.Entry("local/sessD/1/1/0", tenDaysAgo, 4000L, provider = "openai", estimate = est("2.00")),
        )

        val today = UsageLedger.breakdown(entries, UsageLedger.Period.TODAY, now, zone)
        assertEquals(3000L, today.totalTokens)
        assertEquals(2, today.requests)
        assertEquals(2, today.providers.size)
        assertEquals("anthropic", today.providers[0].provider)
        assertEquals(0.70f, today.providers[0].shareFraction, 0.001f)
        assertEquals("deepseek", today.providers[1].provider)
        assertEquals(0.30f, today.providers[1].shareFraction, 0.001f)
        assertEquals(1.0f, today.providers.sumOf { it.shareFraction.toDouble() }.toFloat(), 0.001f)
        assertEquals(listOf("sessB", "sessA"), today.todaySessions.map { it.sessionId })

        val week = UsageLedger.breakdown(entries, UsageLedger.Period.WEEK, now, zone)
        assertEquals(6000L, week.totalTokens)
        assertEquals(3, week.requests)
        assertEquals("deepseek", week.providers[0].provider)

        val month = UsageLedger.breakdown(entries, UsageLedger.Period.MONTH, now, zone)
        assertEquals(10000L, month.totalTokens)
        assertEquals(4, month.requests)
        assertEquals(3, month.providers.size)
    }

    @Test
    fun `compact preserves provider and request counts across daily rollups and supports legacy null-provider rollups`() {
        val oldDay = baseDay.minusDays(5).atTime(8, 0).toInstant(zone).toEpochMilli()
        val entries = listOf(
            UsageLedger.Entry("local/s1/1/1/0", oldDay, 500L, provider = "deepseek", estimate = est("0.10")),
            UsageLedger.Entry("local/s1/1/2/0", oldDay + 1000L, 500L, provider = "deepseek", estimate = est("0.20")),
            UsageLedger.Entry("local/s2/1/1/0", oldDay + 2000L, 800L, provider = "anthropic", estimate = est("0.50")),
            // Legacy v1 rollup with null provider:
            UsageLedger.Entry("rollup:2026-06-02:USD", baseDay.minusDays(13).atStartOfDay(zone).toInstant().toEpochMilli(), 1200L, provider = null, estimate = est("0.40")),
        )
        val compacted = UsageLedger.compact(entries, now = now, zone = zone)
        val encoded = UsageLedger.encode(compacted)
        val decoded = UsageLedger.decode(encoded)

        val month = UsageLedger.breakdown(decoded, UsageLedger.Period.MONTH, now, zone)
        assertEquals(3000L, month.totalTokens)
        assertEquals(4, month.requests)
        val byProvider = month.providers.associateBy { it.provider }
        assertTrue(byProvider.containsKey("deepseek"))
        assertTrue(byProvider.containsKey("anthropic"))
        assertTrue(byProvider.containsKey("other"))
        assertEquals(1000L, byProvider["deepseek"]!!.tokens)
        assertEquals(2, byProvider["deepseek"]!!.requests)
        assertEquals(1200L, byProvider["other"]!!.tokens)
    }
}
