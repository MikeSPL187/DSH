package com.dsh.feature.runtime

/**
 * Временный RAM-буфер API-ключа на время онбординга.
 *
 * Позволяет не терять введённый ключ при смене языка (пересоздании Activity),
 * при этом ключ никогда не сериализуется в Bundle/SharedPreferences/диск
 * и немедленно очищается после завершения или выхода из онбординга.
 */
object OnboardingKeyDraft {
    @Volatile
    private var value: String = ""

    fun get(): String = value

    fun set(key: String) {
        value = key
    }

    fun clear() {
        value = ""
    }
}
