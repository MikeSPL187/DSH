package com.dsh.ai

/**
 * Короткий потоковый запрос от имени приложения («Объяснить» в терминале, коммит-сообщения, PR).
 *
 * Обратно совместимая обёртка над модельно-независимым [QuickLlm] (DeepSeek / Anthropic / OpenAI / Gemini
 * с автоматической очисткой секретов через `SecretScrubber`).
 */
object DeepSeekQuick {

    /** Итог запроса: текст или причина, почему его нет. */
    sealed interface Outcome {
        data class Ok(val text: String) : Outcome
        data object NoKey : Outcome
        data object BadKey : Outcome
        data object NoBalance : Outcome
        data object Offline : Outcome
    }

    /**
     * Потоковый ответ: [onText] получает накопленный текст после каждого куска.
     */
    suspend fun ask(
        system: String,
        user: String,
        maxTokens: Int,
        preferredProviderId: String? = null,
        preferredModelId: String? = null,
        onText: (String) -> Unit = {},
    ): Outcome = QuickLlm.ask(
        system = system,
        user = user,
        maxTokens = maxTokens,
        preferredProviderId = preferredProviderId,
        preferredModelId = preferredModelId,
        onText = onText,
    )
}
