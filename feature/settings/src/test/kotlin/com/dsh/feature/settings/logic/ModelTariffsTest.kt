package com.dsh.feature.settings.logic

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId

class ModelTariffsTest {
    private val at = Instant.parse("2026-12-11T12:00:00Z").toEpochMilli()

    @Test
    fun `prices Anthropic models with explicit cacheWrite bucket`() {
        // claude-sonnet-4-5: input=3, output=15, cacheRead=0.3, cacheWrite=3.75 USD / 1M
        val est = ModelTariffs.estimate(
            provider = "anthropic",
            model = "claude-sonnet-4-5",
            at = at,
            input = 1_000_000,
            output = 1_000_000,
            cacheRead = 1_000_000,
            cacheWrite = 1_000_000,
        )
        assertNotNull(est)
        assertEquals("USD", est!!.currency)
        // 3 + 15 + 0.3 + 3.75 = 22.05
        assertEquals(0, BigDecimal("22.05").compareTo(est.minimum))
        assertEquals(0, BigDecimal("22.05").compareTo(est.maximum))
    }

    @Test
    fun `prices OpenAI, Google, Kimi, Qwen and MiniMax across full catalog`() {
        val openai = ModelTariffs.estimate("openai", "gpt-5", at, 1_000_000, 1_000_000, 0, 0)
        assertEquals("USD", openai!!.currency)
        assertEquals(0, BigDecimal("11.25").compareTo(openai.minimum))

        val google = ModelTariffs.estimate("google", "gemini-2.5-flash", at, 1_000_000, 1_000_000, 0, 0)
        assertEquals("USD", google!!.currency)
        assertEquals(0, BigDecimal("2.80").compareTo(google.minimum))

        val kimi = ModelTariffs.estimate("kimi", "kimi-k2-thinking", at, 1_000_000, 1_000_000, 0, 0)
        assertEquals("USD", kimi!!.currency)
        assertEquals(0, BigDecimal("3.10").compareTo(kimi.minimum))

        val qwen = ModelTariffs.estimate("qwen", "qwen3-coder-plus", at, 1_000_000, 1_000_000, 0, 0)
        assertEquals("USD", qwen!!.currency)
        assertEquals(0, BigDecimal("6.00").compareTo(qwen.minimum))

        val minimax = ModelTariffs.estimate("minimax", "MiniMax-M2.5", at, 1_000_000, 1_000_000, 0, 0)
        assertEquals("USD", minimax!!.currency)
        assertEquals(0, BigDecimal("2.60").compareTo(minimax.minimum))

        // Кастомный провайдер остаётся неоценённым.
        assertNull(ModelTariffs.estimate("openai-compatible", "gpt-5", at, 1000, 1000, 0, 0))
    }

    @Test
    fun `UsageLedger parses Anthropic cacheWrite usage and summarizes multi-currency costs`() {
        val claudeEvent = Json.parseToJsonElement(
            """
            {"turn":1,"step":1,"_attempt":0,
             "message":{"source":{"provider":"anthropic","model":"claude-sonnet-4-5"}},
             "usage":{"inputTokens":100000,"outputTokens":100000,"cacheReadTokens":100000,"cacheWriteTokens":200000,"totalTokens":500000}}
            """.trimIndent(),
        ).jsonObject
        val dsEvent = Json.parseToJsonElement(
            """
            {"turn":2,"step":1,"_attempt":0,
             "message":{"source":{"provider":"deepseek-official","model":"deepseek-flash"}},
             "usage":{"inputTokens":1000000,"outputTokens":1000000,"cacheReadTokens":0,"cacheWriteTokens":0,"totalTokens":2000000}}
            """.trimIndent(),
        ).jsonObject

        val e1 = UsageLedger.parse("h", "s", at, claudeEvent)!!
        val e2 = UsageLedger.parse("h", "s", at, dsEvent)!!
        assertNotNull(e1.estimate)
        assertNotNull(e2.estimate)
        // Claude: 0.3 + 1.5 + 0.03 + 0.75 = 2.58 USD
        assertEquals(0, BigDecimal("2.58").compareTo(e1.estimate!!.minimum))
        val summary = UsageLedger.summarize(listOf(e1, e2), at, ZoneId.of("UTC"))
        assertEquals("≈ 5–10 CNY · ≈ 2.58 USD", summary.todayCost.display())
    }
}
