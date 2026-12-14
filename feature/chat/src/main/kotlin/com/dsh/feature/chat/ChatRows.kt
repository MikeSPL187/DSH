package com.dsh.feature.chat

import com.dsh.core.protocol.parseHostJson
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.MessageBlock
import com.dsh.core.model.MessageRole
import com.dsh.core.model.resolvedBlocks
import com.dsh.core.model.thinkingText
import com.dsh.core.model.visibleText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

private const val REASONING_SUFFIX = "_r"
private const val ANSWER_SUFFIX = "_a"

/**
 * Id сообщения у Host для строки ленты: итоговый ответ с рассуждением показывается отдельной строкой
 * с суффиксом. Оценка 👍/👎 по id с суффиксом молча не сохранялась — у Host такого сообщения нет.
 */
internal fun hostMessageIdOf(rowMessageId: String): String = rowMessageId.removeSuffix(ANSWER_SUFFIX)

/** Строка ленты чата. */
internal sealed interface ChatRow {
    data class Single(val message: ChatMessage) : ChatRow

    /** Ход работы одного запроса: шаги, готово ли, сколько длилось. */
    data class Work(val key: String, val items: List<ChatMessage>, val done: Boolean, val durationMs: Long) : ChatRow
}

/**
 * Лента чата по ходам. Ход — сообщение пользователя и следующие за ним сообщения агента
 * и инструментов. После вопроса идёт ход работы (инструменты, рассуждения, промежуточные ответы),
 * затем итоговый ответ — последнее сообщение ассистента с содержимым. Блоки рассуждений
 * ([MessageBlock.Thinking]) итогового ответа уходят в ход работы.
 *
 * Промежуточный текст и рассуждения не завершают активный запрос. Ход закрыт,
 * если после него есть следующий вопрос либо агент уже не работает и есть ответ
 * или нет идущих инструментов.
 * У идущего запроса ход работы есть всегда — там «Думаю».
 */
internal fun buildChatRows(messages: List<ChatMessage>, isThinking: Boolean): List<ChatRow> {
    val rows = mutableListOf<ChatRow>()

    fun appendTurn(user: ChatMessage?, turn: List<ChatMessage>, closed: Boolean) {
        if (user != null) rows.add(ChatRow.Single(user))
        val workAt = rows.size
        val process = mutableListOf<ChatMessage>()
        val singles = mutableListOf<ChatMessage>()
        val hasTool = turn.any { it.role == MessageRole.TOOL }
        val finalIndex = turn.indexOfLast {
            it.role == MessageRole.ASSISTANT && (
                it.visibleText().isNotBlank() ||
                    it.thinkingText().isNotBlank() ||
                    it.resolvedBlocks().any { b -> b is MessageBlock.Card }
                )
        }
        turn.forEachIndexed { index, message ->
            when {
                message.role == MessageRole.TOOL -> process.add(message)
                message.role == MessageRole.ASSISTANT -> {
                    val blocks = message.resolvedBlocks()
                    val reasoning = message.thinkingText()
                    val answer = message.visibleText()
                    val nonThinking = blocks.filterNot { it is MessageBlock.Thinking }
                    val hasCards = nonThinking.any { it is MessageBlock.Card }
                    val hasVisibleContent = answer.isNotBlank() || hasCards
                    val standalone = index == finalIndex || hasCards || (!hasTool && answer.isNotBlank())
                    if (standalone) {
                        if (reasoning.isBlank()) {
                            if (hasVisibleContent) {
                                singles.add(message.copy(content = answer, blocks = nonThinking))
                            }
                        } else {
                            process.add(
                                message.copy(
                                    messageId = message.messageId + REASONING_SUFFIX,
                                    content = "",
                                    blocks = listOf(MessageBlock.Thinking(reasoning)),
                                ),
                            )
                            if (hasVisibleContent) {
                                singles.add(
                                    message.copy(
                                        messageId = message.messageId + ANSWER_SUFFIX,
                                        content = answer,
                                        blocks = nonThinking,
                                    ),
                                )
                            }
                        }
                    } else {
                        process.add(message)
                    }
                }
                else -> singles.add(message)
            }
        }
        if (process.isNotEmpty() || (user != null && !closed)) {
            val start = user?.createdAt ?: process.first().createdAt
            val lastCreated = turn.maxOfOrNull { it.createdAt } ?: start
            rows.add(
                workAt,
                ChatRow.Work(
                    key = user?.messageId ?: process.first().messageId,
                    items = process.toList(),
                    done = closed || user == null,
                    durationMs = (lastCreated - start).coerceAtLeast(0L),
                ),
            )
        }
        singles.forEach { rows.add(ChatRow.Single(it)) }
    }

    var index = 0
    while (index < messages.size) {
        val user = messages[index].takeIf { it.role == MessageRole.USER }
        val turnStart = if (user != null) index + 1 else index
        var end = turnStart
        while (end < messages.size && messages[end].role != MessageRole.USER) end++
        val turn = messages.subList(turnStart, end)
        val running = turn.any { parseTool(it)?.status == "running" }
        val answered = turn.any {
            it.role == MessageRole.ASSISTANT && (
                it.visibleText().isNotBlank() || it.resolvedBlocks().any { b -> b is MessageBlock.Card }
                )
        }
        val closed = user != null && (end < messages.size || (!isThinking && (answered || !running)))
        appendTurn(user, turn, closed)
        index = end
    }
    return rows
}

/** Подробности вызова инструмента для листа «Подробнее». */
data class ToolDetailData(
    val callId: String,
    val name: String,
    val status: String,
    val args: String,
    val body: String,
)

/** Строка-описание шага: команда, файл, шаблон поиска…; нет — первая строка ответа готового инструмента. */
internal fun toolSummary(name: String, args: String, body: String, status: String): String {
    val obj = runCatching { lenientJson.parseHostJson(args) as? JsonObject }.getOrNull()
    fun pick(vararg keys: String): String =
        keys.firstNotNullOfOrNull { key -> obj?.string(key)?.takeIf { it.isNotBlank() } }.orEmpty()
    val lowerName = name.lowercase()
    val summary = when {
        lowerName.contains("bash") || lowerName.contains("shell") -> pick("command", "description")
        lowerName.contains("read") || lowerName.contains("write") || lowerName.contains("edit") -> pick("file_path", "path")
        lowerName.contains("grep") || lowerName.contains("glob") -> pick("pattern", "query", "path")
        lowerName.contains("ask_user_question") -> pick("question", "header")
        lowerName.contains("goal") -> pick("objective", "title")
        lowerName.contains("subagent") -> pick("description", "prompt")
        else -> pick("description", "command", "path", "pattern", "query")
    }
    if (summary.isNotBlank()) return summary
    if (status != "running" && body.isNotBlank()) return body.lineSequence().firstOrNull()?.take(120).orEmpty()
    return ""
}

internal data class AskOption(val label: String, val description: String)
internal data class AskQuestion(val id: String, val question: String, val header: String, val options: List<AskOption>)

/** Вопросы агента из аргументов `ask_user_question`; без id или текста вопрос пропускается. */
internal fun parseAskQuestions(raw: String): List<AskQuestion> {
    val root = runCatching { lenientJson.parseHostJson(raw) as? JsonObject }.getOrNull() ?: return emptyList()
    val questions = root["questions"] as? JsonArray ?: return emptyList()
    return questions.mapNotNull { item ->
        val obj = item as? JsonObject ?: return@mapNotNull null
        val id = obj.string("id").orEmpty()
        val question = obj.string("question").orEmpty()
        if (id.isBlank() || question.isBlank()) return@mapNotNull null
        val options = (obj["options"] as? JsonArray).orEmpty().mapNotNull { option ->
            (option as? JsonObject)?.let { AskOption(it.string("label").orEmpty(), it.string("description").orEmpty()) }
        }
        AskQuestion(id, question, obj.string("header").orEmpty(), options)
    }
}

private val lenientJson = Json { ignoreUnknownKeys = true; isLenient = true }

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
