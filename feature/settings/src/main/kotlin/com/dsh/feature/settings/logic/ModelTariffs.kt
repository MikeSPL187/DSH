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

    /** Только точные ID и явные датированные/ревизионные суффиксы (`-YYYY-MM-DD`, `-YYYYMMDD`, `-preview-MM-DD`, `-001`) (DSH-122). */
    private val DATED_SUFFIX_REGEX = Regex("""^(?:-\d{4}-\d{2}-\d{2}|-\d{8}|-preview-\d{2}-\d{2}|-\d{3})$""")

    private fun matchesModel(model: String, vararg exactBases: String): Boolean = exactBases.any { base ->
        model == base || (model.startsWith(base) && DATED_SUFFIX_REGEX.matches(model.removePrefix(base)))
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
            matchesModel(model, "claude-opus-4", "claude-opus-4-0", "claude-opus-4-1", "claude-opus-4-5", "claude-opus-4-6") ->
                usd("15", "75", "1.5", "18.75")
            matchesModel(
                model,
                "claude-sonnet-4", "claude-sonnet-4-0", "claude-sonnet-4-5", "claude-sonnet-4-6",
                "claude-3-7-sonnet", "claude-3-7-sonnet-latest", "claude-3-5-sonnet", "claude-3-5-sonnet-latest",
            ) -> usd("3", "15", "0.3", "3.75")
            matchesModel(model, "claude-haiku-4", "claude-haiku-4-5", "claude-3-5-haiku", "claude-3-5-haiku-latest") ->
                usd("0.8", "4", "0.08", "1")
            else -> null
        }

        "openai", "openai-official" -> when {
            matchesModel(model, "gpt-5") -> usd("1.25", "10", "0.125")
            matchesModel(model, "gpt-5-mini") -> usd("0.25", "2", "0.025")
            matchesModel(model, "gpt-4.1") -> usd("2", "8", "0.5")
            matchesModel(model, "gpt-4.1-mini") -> usd("0.4", "1.6", "0.1")
            matchesModel(model, "gpt-4o") -> usd("2.5", "10", "1.25")
            matchesModel(model, "gpt-4o-mini") -> usd("0.15", "0.6", "0.075")
            matchesModel(model, "o3") -> usd("2", "8", "0.5")
            matchesModel(model, "o4-mini") -> usd("1.1", "4.4", "0.275")
            else -> null
        }

        "google", "google-official", "gemini" -> when {
            matchesModel(model, "gemini-2.5-pro", "gemini-2.5-pro-preview") -> usd("1.25", "10", "0.3125")
            matchesModel(model, "gemini-2.5-flash", "gemini-2.5-flash-preview") -> usd("0.3", "2.5", "0.075")
            matchesModel(model, "gemini-2.0-flash") -> usd("0.1", "0.4", "0.025")
            else -> null
        }

        "kimi", "moonshot", "moonshot-official" -> when {
            matchesModel(model, "kimi-k2", "kimi-k2-0711-preview", "kimi-k2-0905-preview", "kimi-k2-turbo-preview", "kimi-k2-thinking") ->
                usd("0.6", "2.5", "0.15")
            matchesModel(model, "moonshot-v1-8k", "moonshot-v1-32k", "moonshot-v1-128k") -> usd("0.8", "2.4", "0.2")
            else -> null
        }

        "qwen", "dashscope", "qwen-official" -> when {
            matchesModel(model, "qwen3-coder", "qwen3-coder-plus", "qwen3-coder-flash") -> usd("1", "5", "0.2")
            matchesModel(model, "qwen-max", "qwen-max-latest") -> usd("1.6", "6.4", "0.4")
            matchesModel(model, "qwen-plus", "qwen-plus-latest") -> usd("0.4", "1.2", "0.1")
            matchesModel(model, "qwen-turbo", "qwen-turbo-latest") -> usd("0.05", "0.2", "0.01")
            else -> null
        }

        "minimax", "minimax-official" -> when {
            matchesModel(model, "minimax-m2", "minimax-m2.5", "minimax-m1") -> usd("0.4", "2.2", "0.1")
            matchesModel(model, "minimax-text-01") -> usd("0.2", "1.1", "0.05")
            else -> null
        }

        else -> null
    }
}
