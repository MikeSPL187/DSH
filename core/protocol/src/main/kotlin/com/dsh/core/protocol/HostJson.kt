package com.dsh.core.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** Глубже ответ Host не разбирается; настоящие ответы — единицы и десятки уровней. */
const val MAX_HOST_JSON_DEPTH = 256

/**
 * Разобрать JSON от Host с пределом вложенности.
 *
 * kotlinx.serialization разбирает массивы рекурсивно: `[[[[…` в несколько тысяч уровней (десяток КБ
 * от плагина Host, MCP или аргументов инструмента) переполняет стек потока. StackOverflowError — не
 * Exception: `catch (e: Exception)` в клиентах его не ловил, и процесс падал (в потоке OkHttp — сразу).
 * Теперь слишком глубокий ответ — обычная ошибка разбора ([IllegalArgumentException]).
 */
fun Json.parseHostJson(text: String): JsonElement {
    require(jsonDepthExceeds(text, MAX_HOST_JSON_DEPTH).not()) { "Host JSON is nested deeper than $MAX_HOST_JSON_DEPTH" }
    return parseToJsonElement(text)
}

/** Вложенность скобок вне строк больше [limit] (см. [com.dsh.core.model.jsonTooDeep]). */
internal fun jsonDepthExceeds(text: String, limit: Int): Boolean = com.dsh.core.model.jsonTooDeep(text, limit)

/** Безопасное чтение строкового поля JSON: `JsonNull` -> `null`, экранированные символы корректно декодируются. */
fun JsonObject.optString(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

/** Безопасное чтение примитива как строки (`JsonNull` -> `null`, числа/булевы -> текст). */
fun JsonObject.optPrimitiveString(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull

/** Безопасное чтение `Long` из поля JSON. */
fun JsonObject.optLong(key: String): Long? =
    (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.longOrNull

/** Безопасное чтение `Int` из поля JSON. */
fun JsonObject.optInt(key: String): Int? =
    (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.intOrNull

/** Безопасное чтение `Boolean` из поля JSON. */
fun JsonObject.optBoolean(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.booleanOrNull

/** Безопасное чтение булева `true` без преобразования строки `"true"`. */
fun JsonObject.isStrictTrue(key: String): Boolean {
    val prim = this[key] as? JsonPrimitive ?: return false
    return !prim.isString && prim.booleanOrNull == true
}
