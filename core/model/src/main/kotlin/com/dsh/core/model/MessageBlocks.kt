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

    private val codecJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        classDiscriminator = "type"
    }

    /**
     * Закодировать блоки в валидный JSON [MessageContentEnvelope] размером строго `<= maxBytes` UTF-8.
     * Обрезка выполняется на уровне полей ДО сериализации, чтобы JSON всегда оставался валидным.
     */
    fun encode(blocks: List<MessageBlock>, maxBytes: Int = MAX_FIELD_BYTES): String {
        val safeMax = maxBytes.coerceAtLeast(1024)
        val suffix = "\n… " + Tr.t("output truncated", "вывод обрезан")
        var current = blocks.map { block ->
            if (block is MessageBlock.ToolResult && block.output.length > MAX_TOOL_OUTPUT_CHARS) {
                block.copy(output = block.output.take(MAX_TOOL_OUTPUT_CHARS) + suffix)
            } else {
                block
            }
        }
        var encoded = codecJson.encodeToString(MessageContentEnvelope(v = 1, blocks = current))
        if (encoded.toByteArray(Charsets.UTF_8).size <= safeMax) return encoded

        // Пошагово ужимаем самые объёмные текстовые поля (сначала output/thinking/text, аргументы — в последнюю очередь).
        var budget = (safeMax * 3) / 4
        repeat(8) {
            current = shrinkBlocks(current, budget, suffix)
            encoded = codecJson.encodeToString(MessageContentEnvelope(v = 1, blocks = current))
            if (encoded.toByteArray(Charsets.UTF_8).size <= safeMax) return encoded
            budget = (budget / 2).coerceAtLeast(128)
        }
        // Гарантированный fallback: минимальный срез блоков, умещающийся в лимит.
        val minimal = current.take(4).map { block ->
            when (block) {
                is MessageBlock.Thinking -> block.copy(text = block.text.take(64))
                is MessageBlock.Text -> block.copy(text = block.text.take(64))
                is MessageBlock.ToolCall -> block.copy(arguments = block.arguments.take(64))
                is MessageBlock.ToolResult -> block.copy(output = block.output.take(64), arguments = block.arguments.take(64))
                is MessageBlock.Artifact -> block.copy(path = block.path.take(128), description = block.description?.take(64))
            }
        }
        return codecJson.encodeToString(MessageContentEnvelope(v = 1, blocks = minimal))
    }

    private fun shrinkBlocks(blocks: List<MessageBlock>, maxFieldChars: Int, suffix: String): List<MessageBlock> {
        val perBlock = (maxFieldChars / blocks.size.coerceAtLeast(1)).coerceAtLeast(64)
        return blocks.map { block ->
            when (block) {
                is MessageBlock.ToolResult -> {
                    val out = if (block.output.length > perBlock) {
                        block.output.take((perBlock - suffix.length).coerceAtLeast(32)) + suffix
                    } else {
                        block.output
                    }
                    // Аргументы инструмента обрезаем только если они сами огромные (> maxFieldChars / 2).
                    val argLimit = (maxFieldChars / 2).coerceAtLeast(256)
                    val args = if (block.arguments.length > argLimit) {
                        block.arguments.take((argLimit - suffix.length).coerceAtLeast(32)) + suffix
                    } else {
                        block.arguments
                    }
                    block.copy(output = out, arguments = args)
                }
                is MessageBlock.ToolCall -> {
                    val args = if (block.arguments.length > perBlock) {
                        block.arguments.take((perBlock - suffix.length).coerceAtLeast(32)) + suffix
                    } else {
                        block.arguments
                    }
                    block.copy(arguments = args)
                }
                is MessageBlock.Thinking -> {
                    val text = if (block.text.length > perBlock) {
                        block.text.take((perBlock - suffix.length).coerceAtLeast(32)) + suffix
                    } else {
                        block.text
                    }
                    block.copy(text = text)
                }
                is MessageBlock.Text -> {
                    val text = if (block.text.length > perBlock) {
                        block.text.take((perBlock - suffix.length).coerceAtLeast(32)) + suffix
                    } else {
                        block.text
                    }
                    block.copy(text = text)
                }
                is MessageBlock.Artifact -> block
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
                if (obj.keys != setOf("v", "blocks") || version.isString || version.content != "1" || obj["blocks"] !is JsonArray) {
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
