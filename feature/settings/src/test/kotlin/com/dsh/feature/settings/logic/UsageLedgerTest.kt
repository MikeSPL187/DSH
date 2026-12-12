package com.dsh.feature.settings.logic

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneOffset

class UsageLedgerTest {
    private val data = Json.parseToJsonElement("""{"turn":1,"step":2,"usage":{"inputTokens":10,"outputTokens":20,"cacheReadTokens":30,"cacheWriteTokens":0}}""").jsonObject

    @Test fun providerUsageIncludesCacheTokensAndReplayDoesNotDoubleCount() {
        val entry = UsageLedger.parse("h", "s", 100, data)!!
        assertEquals(60L, entry.tokens)
        assertEquals(60L, UsageLedger.summarize(listOf(entry, entry), 200, ZoneOffset.UTC).today)
        assertEquals(120L, UsageLedger.summarize(listOf(entry, entry.copy(key = "different-attempt")), 200, ZoneOffset.UTC).today)
    }
    @Test fun unknownUsageIsNotRecordedAsFreeAndHostsStaySeparate() {
        assertNull(UsageLedger.parse("h", "s", 100, buildJsonObject { put("turn", 1); put("step", 2) }))
        assertNotEquals(UsageLedger.parse("h1", "s", 100, data)?.key, UsageLedger.parse("h2", "s", 100, data)?.key)
    }
    @Test fun periodsUseRequestTimeAndLocalTimezone() {
        val old = UsageLedger.Entry("old", 100, 500)
        val now = 40L * 86_400_000
        val current = UsageLedger.Entry("new", now - 10, 60)
        val summary = UsageLedger.summarize(listOf(old, current), now + 10, ZoneOffset.UTC)
        assertEquals(0L, summary.today)
        assertEquals(60L, summary.month)
    }

    @Test fun compactRollsUpOldDailyRecordsWithoutLosingTotals() {
        val zone = ZoneOffset.UTC
        val dayMs = 86_400_000L
        val now = 20L * dayMs + 10_000L // 1970-01-21
        val oldDay = 10L * dayMs + 5_000L // 1970-01-11 (same month, >1 day before now)
        val usd = ModelTariffs.Estimate("USD", java.math.BigDecimal("0.01"), java.math.BigDecimal("0.02"), "t")
        val entries = (1..10).map { i ->
            UsageLedger.Entry("h/s/1/$i/0", oldDay + i * 1000L, 100L, estimate = usd)
        } + UsageLedger.Entry("h/s/2/1/0", now - 1000L, 50L, estimate = usd)

        val compacted = UsageLedger.compact(entries, now = now, zone = zone)
        // 10 entries from oldDay collapse into 1 daily rollup + 1 recent entry = 2 entries total.
        assertEquals(2, compacted.size)
        val beforeSummary = UsageLedger.summarize(entries, now, zone)
        val afterSummary = UsageLedger.summarize(compacted, now, zone)
        assertEquals(beforeSummary.today, afterSummary.today)
        assertEquals(beforeSummary.month, afterSummary.month)
        assertEquals(beforeSummary.monthCost.currencies["USD"], afterSummary.monthCost.currencies["USD"])
    }
}
