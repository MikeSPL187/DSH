package com.dsh.core.model

/**
 * Контракт защищённого хранилища секретов (токены удалённых хостов, API-ключи, токены MCP).
 * Реализуется поверх Android Keystore (AES-GCM) в `ApiKeyVault` и подменяется in-memory реализацией в JVM-тестах.
 */
interface SecretTokenStore {
    fun save(ref: String, key: String): Boolean
    suspend fun <T> use(ref: String, block: suspend (String) -> T): T?
    fun has(ref: String): Boolean
    fun last4(ref: String): String?
    fun lost(ref: String): Boolean
    fun delete(ref: String)
}
