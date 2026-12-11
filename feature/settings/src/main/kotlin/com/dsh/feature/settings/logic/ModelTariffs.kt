package com.dsh.feature.settings.logic

import java.math.BigDecimal
import java.time.Instant

/**
 * Каталог тарифов моделей (DeepSeek, Anthropic с `cacheWrite`, OpenAI, Google, Kimi, Qwen, MiniMax).
 *
 * Цены DeepSeek (CNY, 2026-11-06) сохраняют точный диапазон пик/внепик (`min..2*min`).
 * Кастомные OpenAI-совместимые провайдеры (`openai-compatible`) и исторические записи до `verifiedFrom`
 * возвращают `null`, чтобы никогда не подставлять неточные оценки.
 */
object ModelTariffs {
    const val VERSION = "deepseek-cny-2026-11-06"
    const val MULTI_VERSION = "multi-catalog-2026-12-11"
    private val verifiedFrom = Instant.parse("2026-11-06T00:00:00Z").toEpochMilli()

    data class Estimate(val currency: String, val minimum: BigDecimal, val maximum: BigDecimal, val tariff: String)

    private data class Rate(
        val currency: String,
        val input: BigDecimal,
        val output: BigDecimal,
        val cacheRead: BigDecimal,
        val cacheWrite: BigDecimal,
        val peakMultiplier: BigDecimal = BigDecimal.ONE,
        val version: String = MULTI_VERSION,
        val allowCacheWrite: Boolean = true,
    )

    private fun usd(input: String, output: String, cacheRead: String, cacheWrite: String = input) = Rate(
        currency = "USD",
        input = BigDecimal(input),
        output = BigDecimal(output),
        cacheRead = BigDecimal(cacheRead),
        cacheWrite = BigDecimal(cacheWrite),
    )

    private fun cnyDeepSeek(input: String, output: String, cacheRead: String) = Rate(
        currency = "CNY",
        input = BigDecimal(input),
        output = BigDecimal(output),
        cacheRead = BigDecimal(cacheRead),
        cacheWrite = BigDecimal.ZERO,
        peakMultiplier = BigDecimal(2),
        version = VERSION,
        allowCacheWrite = false,
    )

    fun estimate(
        provider: String?,
        model: String?,
        at: Long,
        input: Long,
        output: Long,
        cacheRead: Long?,
        cacheWrite: Long?,
    ): Estimate? {
        if (provider.isNullOrBlank() || model.isNullOrBlank()) return null
        if (at < verifiedFrom || input < 0 || output < 0 || cacheRead == null || cacheRead < 0 || cacheWrite == null || cacheWrite < 0) {
            return null
        }
        val p = provider.trim().lowercase()
        val m = model.trim().lowercase()
        val rate = lookupRate(p, m) ?: return null
        if (!rate.allowCacheWrite && cacheWrite != 0L) return null

        val minimum = (
            input.toBigDecimal() * rate.input +
                output.toBigDecimal() * rate.output +
                cacheRead.toBigDecimal() * rate.cacheRead +
                cacheWrite.toBigDecimal() * rate.cacheWrite
            ).movePointLeft(6)
        val maximum = minimum * rate.peakMultiplier
        return Estimate(rate.currency, minimum, maximum, rate.version)
    }

    private fun lookupRate(provider: String, model: String): Rate? = when (provider) {
        "deepseek-official" -> when (model) {
            "deepseek-flash", "deepseek-v4-flash", "deepseek-v4-flash-vision-exp" -> cnyDeepSeek("1", "4", "0.02")
            "deepseek-v4-pro" -> cnyDeepSeek("4.5", "13.5", "0.15")
            "deepseek-chat", "deepseek-v3" -> cnyDeepSeek("2", "8", "0.5")
            "deepseek-reasoner", "deepseek-r1" -> cnyDeepSeek("4", "16", "1")
            else -> null
        }

        "anthropic", "anthropic-official", "claude" -> when {
            model.startsWith("claude-opus-4") -> usd("15", "75", "1.5", "18.75")
            model.startsWith("claude-sonnet-4") || model.startsWith("claude-3-7-sonnet") || model.startsWith("claude-3-5-sonnet") ->
                usd("3", "15", "0.3", "3.75")
            model.startsWith("claude-haiku-4") || model.startsWith("claude-3-5-haiku") ->
                usd("0.8", "4", "0.08", "1")
            else -> null
        }

        "openai", "openai-official" -> when {
            model == "gpt-5" || model.startsWith("gpt-5-") && !model.contains("mini") && !model.contains("nano") ->
                usd("1.25", "10", "0.125")
            model.startsWith("gpt-5-mini") -> usd("0.25", "2", "0.025")
            model == "gpt-4.1" || model.startsWith("gpt-4.1-20") -> usd("2", "8", "0.5")
            model.startsWith("gpt-4.1-mini") -> usd("0.4", "1.6", "0.1")
            model == "gpt-4o" || model.startsWith("gpt-4o-20") -> usd("2.5", "10", "1.25")
            model.startsWith("gpt-4o-mini") -> usd("0.15", "0.6", "0.075")
            model == "o3" || model.startsWith("o3-20") -> usd("2", "8", "0.5")
            model.startsWith("o4-mini") -> usd("1.1", "4.4", "0.275")
            else -> null
        }

        "google", "google-official", "gemini" -> when {
            model.startsWith("gemini-2.5-pro") -> usd("1.25", "10", "0.3125")
            model.startsWith("gemini-2.5-flash") -> usd("0.3", "2.5", "0.075")
            model.startsWith("gemini-2.0-flash") -> usd("0.1", "0.4", "0.025")
            else -> null
        }

        "kimi", "moonshot", "moonshot-official" -> when {
            model.startsWith("kimi-k2") -> usd("0.6", "2.5", "0.15")
            model.startsWith("moonshot-v1") -> usd("0.8", "2.4", "0.2")
            else -> null
        }

        "qwen", "dashscope", "qwen-official" -> when {
            model.startsWith("qwen3-coder") -> usd("1", "5", "0.2")
            model.startsWith("qwen-max") -> usd("1.6", "6.4", "0.4")
            model.startsWith("qwen-plus") -> usd("0.4", "1.2", "0.1")
            model.startsWith("qwen-turbo") -> usd("0.05", "0.2", "0.01")
            else -> null
        }

        "minimax", "minimax-official" -> when {
            model.startsWith("minimax-m2") || model.startsWith("minimax-m1") -> usd("0.4", "2.2", "0.1")
            model.startsWith("minimax-text") -> usd("0.2", "1.1", "0.05")
            else -> null
        }

        else -> null
    }
}
