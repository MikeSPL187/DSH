package com.dsh.core.protocol

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Безопасная сборка URL для запросов к Host через [HttpUrl.Builder] (без склейки строк).
 * Сохраняет префикс пути удалённого шлюза (например `https://gw.example/dsh`),
 * экранирует каждый сегмент и отклоняет path traversal (`..`), query/fragment-инъекции и управляющие символы.
 */
object HostUrls {
    /** URL маршрута `<baseUrl>/api/<segments...>` (поддерживает составные сегменты вида `"session/list"`). */
    fun apiUrl(baseUrl: String, vararg segments: String): HttpUrl? =
        pathUrl(baseUrl, "api", *segments)

    /** URL произвольного маршрута `<baseUrl>/<segments...>` с сохранением префикса пути `baseUrl`. */
    fun pathUrl(baseUrl: String, vararg segments: String): HttpUrl? {
        val base = baseUrl.trim().toHttpUrlOrNull() ?: return null
        val builder = base.newBuilder().query(null).fragment(null)
        for (raw in segments) {
            if (raw.contains('?') || raw.contains('#') || raw.contains('\\')) return null
            if (raw.any { it.isISOControl() }) return null
            val parts = raw.trim('/').split('/')
            if (parts.isEmpty() || parts.any { it.isEmpty() || it == "." || it == ".." }) return null
            for (part in parts) {
                builder.addPathSegment(part)
            }
        }
        return builder.build()
    }

    /** Безопасный loopback URL `http://127.0.0.1:<port>`. */
    fun loopbackUrl(port: Int): HttpUrl {
        require(port in 1..65535) { "Invalid loopback port: $port" }
        return HttpUrl.Builder()
            .scheme("http")
            .host("127.0.0.1")
            .port(port)
            .build()
    }
}
