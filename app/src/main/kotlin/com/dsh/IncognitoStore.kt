package com.dsh

import com.dsh.core.data.StreamingTextBuffer
import com.dsh.core.model.ArenaComparisonState
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.INCOGNITO_HOST_ID
import com.dsh.core.model.MessageBlock
import com.dsh.core.model.MessageBlocksCodec
import com.dsh.core.model.MessageRole
import com.dsh.core.model.QuotedReply
import com.dsh.core.model.Wave6CardCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

/**
 * Хранилище «Инкогнито-чата» строго в RAM.
 *
 * Гарантии изоляции:
 * - НИКОГДА не обращается к Room (`DshDao`), `messages_fts`, `ChatRunJournal`, `AgentMemory`,
 *   `SharedPreferences` или файловой системе (включая `attachments/` и `SessionDraftStore`).
 * - Вложения (фото/разметка) хранятся в RAM-буферах с общим порогом [MAX_RAM_BYTES] и зануляются при очистке.
 * - Потоковый текст хранится исключительно в листовых [StreamingTextBuffer]-потоках, не мутируя [State] на каждый токен (`AG-OPT-01`).
 */
object IncognitoStore {
    const val SESSION_ID = "incognito-session"
    const val MAX_RAM_BYTES = 32L * 1024 * 1024

    data class RamAttachment(
        val id: String,
        val displayName: String,
        val mediaType: String,
        val bytes: ByteArray,
    )

    data class State(
        val messages: List<ChatMessage> = emptyList(),
        val activeBranchByParent: Map<String, String> = emptyMap(),
        val attachments: List<RamAttachment> = emptyList(),
        val isStreaming: Boolean = false,
        val arenaState: ArenaComparisonState? = null,
    )

    private val streamScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val textBuffer = StreamingTextBuffer(streamScope)
    private val reasoningBuffer = StreamingTextBuffer(streamScope)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    val streamingTextFlow: StateFlow<String> = textBuffer.snapshots
    val streamingReasoningFlow: StateFlow<String> = reasoningBuffer.snapshots

    fun isActiveWithData(): Boolean {
        val current = _state.value
        return current.messages.isNotEmpty() || current.attachments.isNotEmpty() || current.isStreaming || current.arenaState != null
    }

    fun appendMessage(
        role: MessageRole,
        text: String,
        blocks: List<MessageBlock> = if (text.isNotEmpty()) listOf(MessageBlock.Text(text)) else emptyList(),
        parentMessageId: String? = null,
        branchIndex: Int = 0,
        quote: QuotedReply? = null,
        messageId: String = "inc_${UUID.randomUUID()}",
    ): ChatMessage {
        val visible = MessageBlocksCodec.visibleText(blocks).ifBlank { text }
        val msg = ChatMessage(
            hostId = INCOGNITO_HOST_ID,
            sessionId = SESSION_ID,
            messageId = messageId,
            role = role,
            content = visible,
            seq = (_state.value.messages.maxOfOrNull { it.seq } ?: 0L) + 1L,
            createdAt = System.currentTimeMillis(),
            blocks = blocks,
            parentMessageId = parentMessageId,
            branchIndex = branchIndex,
            quoteJson = quote?.let { Wave6CardCodec.encodeQuote(it) },
        )
        _state.update { cur ->
            val parentKey = com.dsh.core.model.BranchTreeResolver.parentKeyOf(parentMessageId)
            cur.copy(
                messages = cur.messages + msg,
                activeBranchByParent = cur.activeBranchByParent + (parentKey to msg.messageId),
            )
        }
        return msg
    }

    fun selectBranch(parentKey: String, messageId: String) {
        _state.update { cur ->
            cur.copy(activeBranchByParent = cur.activeBranchByParent + (parentKey to messageId))
        }
    }

    fun addRamAttachment(displayName: String, mediaType: String, bytes: ByteArray): Boolean {
        val totalAfter = _state.value.attachments.sumOf { it.bytes.size.toLong() } + bytes.size.toLong()
        if (bytes.isEmpty() || totalAfter > MAX_RAM_BYTES) return false
        val item = RamAttachment(
            id = "ram_${UUID.randomUUID()}",
            displayName = displayName,
            mediaType = mediaType,
            bytes = bytes.copyOf(),
        )
        _state.update { it.copy(attachments = it.attachments + item) }
        return true
    }

    fun removeRamAttachment(id: String) {
        _state.update { cur ->
            cur.attachments.firstOrNull { it.id == id }?.bytes?.fill(0)
            cur.copy(attachments = cur.attachments.filterNot { it.id == id })
        }
    }

    fun takeAndClearAttachments(): List<RamAttachment> {
        var taken: List<RamAttachment> = emptyList()
        _state.update { cur ->
            taken = cur.attachments
            cur.copy(attachments = emptyList())
        }
        return taken
    }

    fun beginStreaming() {
        textBuffer.clear()
        reasoningBuffer.clear()
        _state.update { if (it.isStreaming) it else it.copy(isStreaming = true) }
    }

    fun appendStreamingText(delta: String) {
        if (delta.isEmpty()) return
        textBuffer.append(delta, baseline = false)
        _state.update { if (it.isStreaming) it else it.copy(isStreaming = true) }
    }

    fun appendStreamingReasoning(delta: String) {
        if (delta.isEmpty()) return
        reasoningBuffer.append(delta, baseline = false)
        _state.update { if (it.isStreaming) it else it.copy(isStreaming = true) }
    }

    fun flushStreaming() {
        textBuffer.flushNow()
        reasoningBuffer.flushNow()
    }

    fun setStreaming(streaming: Boolean, text: String = "", reasoning: String = "") {
        textBuffer.restore(text)
        reasoningBuffer.restore(reasoning)
        _state.update { it.copy(isStreaming = streaming) }
    }

    fun updateArena(arena: ArenaComparisonState?) {
        _state.update { it.copy(arenaState = arena) }
    }

    fun updateArenaAtomic(transform: (ArenaComparisonState?) -> ArenaComparisonState?) {
        _state.update { it.copy(arenaState = transform(it.arenaState)) }
    }

    /** Бесследно стирает всю инкогнито-переписку и зануляет байтовые буферы в RAM. */
    fun clear() {
        textBuffer.clear()
        reasoningBuffer.clear()
        _state.update { cur ->
            cur.attachments.forEach { it.bytes.fill(0) }
            State()
        }
    }
}
