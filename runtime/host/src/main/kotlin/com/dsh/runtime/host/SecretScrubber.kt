package com.dsh.runtime.host

/**
 * Вычистка секретов из текста, который уходит из приложения или показывается на экране:
 * тонкий делегат в [com.dsh.core.model.SecretScrubber].
 */
object SecretScrubber {
    /** Текст без секретов. */
    fun scrub(text: String): String = com.dsh.core.model.SecretScrubber.scrub(text)
}
