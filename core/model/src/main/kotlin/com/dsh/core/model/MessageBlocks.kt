package com.dsh.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * Типизированный блок содержимого сообщения в чате и кэше Room.
 * Заменяет устаревшие разделители `\u0001` (рассуждение/ответ) и `\u0002` (поля инструмента).
 */
@Serializable
sealed interface MessageBlock {
    @Serializable
    @SerialName("thinking")
    data class Thinking(val text: String) : MessageBlock

    @Serializable
    @SerialName("text")
    data class Text(val text: String) : MessageBlock

    @Serializable
    @SerialName("tool_call")
    data class ToolCall(
        val callId: String,
        val name: String,
        val arguments: String,
        val status: String = "running",
    ) : MessageBlock

    @Serializable
    @SerialName("tool_result")
    data class ToolResult(
        val callId: String,
        val name: String,
        val output: String,
        val isError: Boolean = false,
        val arguments: String = "",
        val status: String = if (isError) "error" else "ok",
    ) : MessageBlock

    @Serializable
    @SerialName("artifact")
    data class Artifact(
        val path: String,
        val description: String? = null,
        val mediaType: String? = null,
    ) : MessageBlock

    @Serializable
    @SerialName("card")
    data class Card(
        val kind: String,
        val json: String,
    ) : MessageBlock
}

@Serializable
data class MessageContentEnvelope(
    val v: Int = 1,
    val blocks: List<MessageBlock>,
)

/**
 * Сериализация/десериализация [MessageBlock] в колонку `messages.contentJson`
 * с жёстким ограничением размера (< 512 КБ UTF-8) и обратной совместимостью со старыми записями.
 */
object MessageBlocksCodec {
    const val MAX_FIELD_BYTES: Int = 500 * 1024
    const val MAX_TOOL_OUTPUT_CHARS: Int = 64 * 1024
    const val MAX_BLOCKS: Int = 256
    const val MAX_META_CHARS: Int = 256
    const val MAX_PATH_CHARS: Int = 1024
    const val MAX_CARD_JSON_CHARS: Int = 256 * 1024

    private val codecJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        classDiscriminator = "type"
    }

    /** Подсчитать точный размер строки в UTF-8 байтах без выделения `ByteArray` (`OPT-17`). */
    fun utf8ByteLength(text: CharSequence): Int {
        var bytes = 0
        var i = 0
        val len = text.length
        while (i < len) {
            val ch = text[i]
            when {
                ch.code < 0x80 -> {
                    bytes += 1
                    i++
                }
                ch.code < 0x800 -> {
                    bytes += 2
                    i++
                }
                Character.isHighSurrogate(ch) && i + 1 < len && Character.isLowSurrogate(text[i + 1]) -> {
                    bytes += 4
                    i += 2
                }
                else -> {
                    bytes += 3
                    i++
                }
            }
        }
        return bytes
    }

    private fun fitsUtf8Budget(encoded: String, safeMax: Int): Boolean =
        encoded.length * 3 <= safeMax || utf8ByteLength(encoded) <= safeMax

    /**
     * Закодировать блоки в валидный JSON [MessageContentEnvelope] размером строго `<= maxBytes` UTF-8.
     * Обрезка выполняется на уровне полей, метаданных и числа блоков ДО сериализации, чтобы JSON всегда оставался валидным.
     */
    fun encode(blocks: List<MessageBlock>, maxBytes: Int = MAX_FIELD_BYTES): String {
        val safeMax = maxBytes.coerceAtLeast(1024)
        val suffix = "\n… " + Tr.t("output truncated", "вывод обрезан")
        var current = blocks.take(MAX_BLOCKS).map { block ->
            val sanitized = clampMetadata(block, MAX_META_CHARS, MAX_PATH_CHARS)
            when {
                sanitized is MessageBlock.ToolResult && sanitized.output.length > MAX_TOOL_OUTPUT_CHARS ->
                    sanitized.copy(output = sanitized.output.take(MAX_TOOL_OUTPUT_CHARS) + suffix)
                sanitized is MessageBlock.Card && sanitized.json.length > MAX_CARD_JSON_CHARS ->
                    sanitized.copy(json = "{}")
                else -> sanitized
            }
        }
        var encoded = codecJson.encodeToString(MessageContentEnvelope(v = 1, blocks = current))
        if (fitsUtf8Budget(encoded, safeMax)) return encoded

        // Пошагово ужимаем текстовые поля, метаданные и при необходимости число блоков.
        var budget = (safeMax * 3) / 4
        repeat(10) {
            if (current.size > 1 && (current.size * 128 > safeMax || budget <= 128)) {
                current = current.take((current.size / 2).coerceAtLeast(1))
            }
            current = shrinkBlocks(current, budget, suffix)
            encoded = codecJson.encodeToString(MessageContentEnvelope(v = 1, blocks = current))
            if (fitsUtf8Budget(encoded, safeMax)) return encoded
            budget = (budget / 2).coerceAtLeast(64)
        }
        // Гарантированный fallback: обрезаем ВСЕ поля (включая callId/name/status/path/description/mediaType) и число блоков.
        val fallbackSteps = listOf(4 to 64, 4 to 16, 2 to 16, 1 to 16, 1 to 4, 1 to 0)
        for ((takeCount, charLimit) in fallbackSteps) {
            val minimal = current.take(takeCount).map { block -> hardClampBlock(block, charLimit) }
            encoded = codecJson.encodeToString(MessageContentEnvelope(v = 1, blocks = minimal))
            if (fitsUtf8Budget(encoded, safeMax)) return encoded
        }
        return codecJson.encodeToString(MessageContentEnvelope(v = 1, blocks = emptyList()))
    }

    private fun clampMetadata(block: MessageBlock, metaLimit: Int, pathLimit: Int): MessageBlock = when (block) {
        is MessageBlock.Thinking -> block
        is MessageBlock.Text -> block
        is MessageBlock.ToolCall -> {
            if (block.callId.length <= metaLimit && block.name.length <= metaLimit && block.status.length <= metaLimit) {
                block
            } else {
                block.copy(
                    callId = block.callId.take(metaLimit),
                    name = block.name.take(metaLimit),
                    status = block.status.take(metaLimit),
                )
            }
        }
        is MessageBlock.ToolResult -> {
            if (block.callId.length <= metaLimit && block.name.length <= metaLimit && block.status.length <= metaLimit) {
                block
            } else {
                block.copy(
                    callId = block.callId.take(metaLimit),
                    name = block.name.take(metaLimit),
                    status = block.status.take(metaLimit),
                )
            }
        }
        is MessageBlock.Artifact -> {
            val descLen = block.description?.length ?: 0
            val mediaLen = block.mediaType?.length ?: 0
            if (block.path.length <= pathLimit && descLen <= pathLimit && mediaLen <= metaLimit) {
                block
            } else {
                block.copy(
                    path = block.path.take(pathLimit),
                    description = block.description?.take(pathLimit),
                    mediaType = block.mediaType?.take(metaLimit),
                )
            }
        }
        is MessageBlock.Card -> {
            if (block.kind.length <= metaLimit) {
                block
            } else {
                block.copy(kind = block.kind.take(metaLimit))
            }
        }
    }

    private fun hardClampBlock(block: MessageBlock, limit: Int): MessageBlock = when (block) {
        is MessageBlock.Thinking -> block.copy(text = block.text.take(limit))
        is MessageBlock.Text -> block.copy(text = block.text.take(limit))
        is MessageBlock.ToolCall -> block.copy(
            callId = block.callId.take(limit),
            name = block.name.take(limit),
            arguments = block.arguments.take(limit),
            status = block.status.take(limit),
        )
        is MessageBlock.ToolResult -> block.copy(
            callId = block.callId.take(limit),
            name = block.name.take(limit),
            output = block.output.take(limit),
            arguments = block.arguments.take(limit),
            status = block.status.take(limit),
        )
        is MessageBlock.Artifact -> block.copy(
            path = block.path.take(limit),
            description = block.description?.take(limit),
            mediaType = block.mediaType?.take(limit),
        )
        is MessageBlock.Card -> block.copy(
            kind = block.kind.take(limit),
            json = if (block.json.length > limit) "{}" else block.json,
        )
    }

    private fun shrinkBlocks(blocks: List<MessageBlock>, maxFieldChars: Int, suffix: String): List<MessageBlock> {
        val perBlock = (maxFieldChars / blocks.size.coerceAtLeast(1)).coerceAtLeast(32)
        val metaLimit = (perBlock / 4).coerceIn(16, MAX_META_CHARS)
        val pathLimit = perBlock.coerceIn(32, MAX_PATH_CHARS)
        return blocks.map { raw ->
            val block = clampMetadata(raw, metaLimit, pathLimit)
            when (block) {
                is MessageBlock.ToolResult -> {
                    val out = if (block.output.length > perBlock) {
                        block.output.take((perBlock - suffix.length).coerceAtLeast(16)) + suffix
                    } else {
                        block.output
                    }
                    // Аргументы инструмента обрезаем только если они сами огромные (> maxFieldChars / 2).
                    val argLimit = (maxFieldChars / 2).coerceAtLeast(256)
                    val args = if (block.arguments.length > argLimit) {
                        block.arguments.take((argLimit - suffix.length).coerceAtLeast(16)) + suffix
                    } else {
                        block.arguments
                    }
                    block.copy(output = out, arguments = args)
                }
                is MessageBlock.ToolCall -> {
                    val args = if (block.arguments.length > perBlock) {
                        block.arguments.take((perBlock - suffix.length).coerceAtLeast(16)) + suffix
                    } else {
                        block.arguments
                    }
                    block.copy(arguments = args)
                }
                is MessageBlock.Thinking -> {
                    val text = if (block.text.length > perBlock) {
                        block.text.take((perBlock - suffix.length).coerceAtLeast(16)) + suffix
                    } else {
                        block.text
                    }
                    block.copy(text = text)
                }
                is MessageBlock.Text -> {
                    val text = if (block.text.length > perBlock) {
                        block.text.take((perBlock - suffix.length).coerceAtLeast(16)) + suffix
                    } else {
                        block.text
                    }
                    block.copy(text = text)
                }
                is MessageBlock.Artifact -> block
                is MessageBlock.Card -> {
                    val cardLimit = perBlock.coerceAtMost(MAX_CARD_JSON_CHARS)
                    if (block.json.length > cardLimit) block.copy(json = "{}") else block
                }
            }
        }
    }

    /**
     * Разобрать сохранённое содержимое сообщения в список типизированных [MessageBlock].
     * Поддерживает JSON-формат v1 и чтение устаревших строк с `\u0001`/`\u0002` из старой БД.
     */
    fun decode(raw: String?, role: MessageRole): List<MessageBlock> {
        if (raw.isNullOrEmpty()) return emptyList()
        val trimmed = raw.trimStart()
        if (trimmed.startsWith("{") && trimmed.contains("\"blocks\"") && trimmed.contains("\"v\"")) {
            val decoded = runCatching {
                val element = codecJson.parseBoundedJson(raw)
                val obj = element as? JsonObject ?: return@runCatching null
                val version = obj["v"] as? JsonPrimitive ?: return@runCatching null
                if (obj.size != 2 || !obj.containsKey("v") || !obj.containsKey("blocks") || version.isString || version.content != "1" || obj["blocks"] !is JsonArray) {
                    return@runCatching null
                }
                codecJson.decodeFromJsonElement<MessageContentEnvelope>(obj)
            }.getOrNull()
            if (decoded != null && decoded.v == 1) {
                return decoded.blocks
            }
        }
        return decodeLegacy(raw, role)
    }

    private fun decodeLegacy(raw: String, role: MessageRole): List<MessageBlock> {
        if (role == MessageRole.TOOL && raw.contains('\u0002')) {
            val parts = raw.split('\u0002')
            if (parts.size >= 6) {
                val callId = parts[2]
                val name = parts[3]
                val status = parts[4]
                val body = parts[5]
                val args = parts.getOrNull(6).orEmpty()
                return listOf(
                    if (status == "running") {
                        MessageBlock.ToolCall(
                            callId = callId,
                            name = name,
                            arguments = args.ifEmpty { body },
                            status = "running",
                        )
                    } else {
                        MessageBlock.ToolResult(
                            callId = callId,
                            name = name,
                            output = body,
                            isError = status == "error",
                            arguments = args,
                            status = status,
                        )
                    },
                )
            }
            if (parts.size == 5) {
                val name = parts[2]
                val status = parts[3]
                val body = parts[4]
                return listOf(
                    if (status == "running") {
                        MessageBlock.ToolCall(
                            callId = "",
                            name = name,
                            arguments = body,
                            status = "running",
                        )
                    } else {
                        MessageBlock.ToolResult(
                            callId = "",
                            name = name,
                            output = body,
                            isError = status == "error",
                            arguments = "",
                            status = status,
                        )
                    },
                )
            }
        }
        if (role == MessageRole.ASSISTANT && raw.contains('\u0001')) {
            val reasoning = raw.substringBefore('\u0001')
            val answer = raw.substringAfter('\u0001')
            return buildList {
                if (reasoning.isNotEmpty()) add(MessageBlock.Thinking(reasoning))
                if (answer.isNotEmpty()) add(MessageBlock.Text(answer))
            }
        }
        return listOf(MessageBlock.Text(raw))
    }

    /** Только видимый пользователю текст ответа (`MessageBlock.Text`), без рассуждений и вызовов инструментов. */
    fun visibleText(blocks: List<MessageBlock>): String =
        blocks.filterIsInstance<MessageBlock.Text>()
            .map { it.text }
            .filter { it.isNotEmpty() }
            .joinToString("\n")

    /** Только текст рассуждений (`MessageBlock.Thinking`). */
    fun thinkingText(blocks: List<MessageBlock>): String =
        blocks.filterIsInstance<MessageBlock.Thinking>()
            .map { it.text }
            .filter { it.isNotEmpty() }
            .joinToString("\n")

    /** Видимый текст напрямую из сырой колонки `messages.contentJson` (для превью в списке сессий). */
    fun visibleTextFromRaw(raw: String?, role: MessageRole): String =
        visibleText(decode(raw, role))
}
