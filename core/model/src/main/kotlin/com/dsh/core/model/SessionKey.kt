package com.dsh.core.model

import kotlinx.serialization.Serializable

/**
 * Составной ключ сессии: строго связывает `sessionId` с его `hostId`,
 * исключая коллизии и утечки состояния между локальным и удалёнными Host.
 */
@Serializable
data class SessionKey(
    val hostId: String,
    val sessionId: String,
)
