package com.dsh

import android.content.Context
import com.dsh.core.data.DshRepository
import com.dsh.core.data.StreamingTextBuffer
import com.dsh.core.data.createBranchMessage
import com.dsh.core.data.getAllSessionMessagesOnce
import com.dsh.core.data.getResolvedBranchMessages
import com.dsh.core.data.observeActiveBranchByParent
import com.dsh.core.data.saveDirectMessages
import com.dsh.core.data.upsertDirectSession
import com.dsh.core.model.ArenaComparisonState
import com.dsh.core.model.ArenaSlotState
import com.dsh.core.model.BranchTreeResolver
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.ChatMode
import com.dsh.core.model.DIRECT_HOST_ID
import com.dsh.core.model.INCOGNITO_HOST_ID
import com.dsh.core.model.MessageBlock
import com.dsh.core.model.MessageBlocksCodec
import com.dsh.core.model.MessageRole
import com.dsh.core.model.SecretScrubber
import com.dsh.core.model.SessionInfo
import com.dsh.core.model.runSuspendCatching
import com.dsh.core.model.visibleText
import com.dsh.core.protocol.DirectChatClient
import com.dsh.core.protocol.DirectChatDefaults
import com.dsh.core.protocol.DirectLlmProfile
import com.dsh.core.protocol.DirectStreamEvent
import com.dsh.core.protocol.DirectTurnMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import java.util.UUID

/**
 * Координатор параллельного сравнения двух моделей (Arena):
 * - запускает 2 потока [DirectChatClient.streamChat] параллельно внутри `supervisorScope`;
 * - поддерживает как постоянный Direct-чат (Room под [DIRECT_HOST_ID]), так и Инкогнито ([IncognitoStore] RAM);
 * - по «Выбрать лучший» фиксирует победителя активной веткой (и сохраняет второй вариант в `< 1 / 2 >`).
 */
class ArenaCoordinator(
    private val context: Context,
    private val repository: DshRepository,
    private val ui: AppUiState,
    private val scope: CoroutineScope,
    private val chatClient: DirectChatClient,
    private val keyAccessor: VaultKeyAccessor = DefaultVaultKeyAccessor,
    private val profileResolver: (providerId: String?, modelId: String?) -> Pair<DirectLlmProfile, List<String>>? =
        { prov, model -> DirectProfileResolver.resolveProfile(prov, model) },
) {
    val directArenaStateFlow = MutableStateFlow<ArenaComparisonState?>(null)
    val directArenaSessionIdFlow = MutableStateFlow<String?>(null)

    @Volatile
    private var arenaJob: Job? = null
    @Volatile
    private var activeUserAnchorId: String? = null
    @Volatile
    private var activeSessionId: String? = null
    @Volatile
    private var activeIsIncognito: Boolean = false

    fun cancel() {
        arenaJob?.cancel()
        arenaJob = null
        activeUserAnchorId = null
        activeSessionId = null
        publishArenaState(activeIsIncognito, null)
        IncognitoStore.updateArena(null)
        directArenaStateFlow.value = null
        directArenaSessionIdFlow.value = null
    }

    fun startComparison(
        prompt: String,
        primaryProviderId: String?,
        primaryModelId: String?,
        primaryLabel: String?,
        secondaryProviderId: String,
        secondaryModelId: String,
        secondaryLabel: String,
        reuseExistingAnchor: Boolean = false,
    ) {
        arenaJob?.cancel()
        arenaJob = scope.launch {
            startComparisonSuspend(
                prompt = prompt,
                primaryProviderId = primaryProviderId,
                primaryModelId = primaryModelId,
                primaryLabel = primaryLabel,
                secondaryProviderId = secondaryProviderId,
                secondaryModelId = secondaryModelId,
                secondaryLabel = secondaryLabel,
                reuseExistingAnchor = reuseExistingAnchor,
            )
        }
    }

    suspend fun startComparisonSuspend(
        prompt: String,
        primaryProviderId: String?,
        primaryModelId: String?,
        primaryLabel: String?,
        secondaryProviderId: String,
        secondaryModelId: String,
        secondaryLabel: String,
        reuseExistingAnchor: Boolean = false,
    ) {
        val cleanPrompt = prompt.trim()
        if (cleanPrompt.isEmpty()) return

        val isIncognito = ui.chatMode == ChatMode.INCOGNITO
        activeIsIncognito = isIncognito

        val resolvedA = profileResolver(primaryProviderId, primaryModelId)
        val resolvedB = profileResolver(secondaryProviderId, secondaryModelId)

        val history = loadHistory(isIncognito)
        val sessionId = ensureSessionId(isIncognito, cleanPrompt)
        activeSessionId = sessionId
        if (!isIncognito) directArenaSessionIdFlow.value = sessionId

        val existingAnchor = run {
            val activeId = activeUserAnchorId
            when {
                activeId != null -> history.lastOrNull {
                    it.messageId == activeId && it.role == MessageRole.USER && it.visibleText().trim() == cleanPrompt
                }
                reuseExistingAnchor -> history.lastOrNull {
                    it.role == MessageRole.USER && it.visibleText().trim() == cleanPrompt
                }
                else -> null
            }
        }
        val userMsg = existingAnchor ?: saveUserAnchor(
            isIncognito = isIncognito,
            sessionId = sessionId,
            text = cleanPrompt,
            parentId = history.lastOrNull()?.messageId,
            history = history,
        )
        activeUserAnchorId = userMsg.messageId

        val slotA = ArenaSlotState(
            slotId = "A",
            modelLabel = primaryLabel?.takeIf { it.isNotBlank() }
                ?: resolvedA?.first?.displayName
                ?: primaryModelId.orEmpty().ifBlank { context.getString(R.string.direct_arena_model_a) },
            providerId = resolvedA?.first?.providerId ?: primaryProviderId.orEmpty(),
            modelId = resolvedA?.first?.modelId ?: primaryModelId.orEmpty(),
            streaming = resolvedA != null,
            error = if (resolvedA == null) context.getString(R.string.direct_no_key) else null,
            finished = resolvedA == null,
        )
        val slotB = ArenaSlotState(
            slotId = "B",
            modelLabel = secondaryLabel.ifBlank { resolvedB?.first?.displayName ?: secondaryModelId },
            providerId = resolvedB?.first?.providerId ?: secondaryProviderId,
            modelId = resolvedB?.first?.modelId ?: secondaryModelId,
            streaming = resolvedB != null,
            error = if (resolvedB == null) context.getString(R.string.direct_no_key) else null,
            finished = resolvedB == null,
        )

        publishArenaState(isIncognito, ArenaComparisonState(prompt = cleanPrompt, slotA = slotA, slotB = slotB))

        val priorHistory = if (existingAnchor != null) {
            history.takeWhile { it.messageId != existingAnchor.messageId }
        } else {
            history
        }
        val turns = priorHistory.takeLast(12).mapNotNull { m ->
            val t = m.visibleText().trim()
            if (t.isEmpty()) null else DirectTurnMessage(role = if (m.role == MessageRole.USER) "user" else "assistant", text = t)
        } + DirectTurnMessage(role = "user", text = cleanPrompt)

        supervisorScope {
            if (resolvedA != null) {
                launch(Dispatchers.IO) {
                    streamSlot(isIncognito, slotId = "A", resolved = resolvedA, turns = turns)
                }
            }
            if (resolvedB != null) {
                launch(Dispatchers.IO) {
                    streamSlot(isIncognito, slotId = "B", resolved = resolvedB, turns = turns)
                }
            }
        }
    }

    suspend fun selectWinner(slotId: String) {
        val isIncognito = activeIsIncognito || ui.chatMode == ChatMode.INCOGNITO
        val current = if (isIncognito) IncognitoStore.state.value.arenaState else directArenaStateFlow.value
        val state = current ?: return

        val winner = if (slotId == "B") state.slotB else state.slotA
        val other = if (slotId == "B") state.slotA else state.slotB
        val sid = activeSessionId ?: ui.selectedSessionId ?: ensureSessionId(isIncognito, state.prompt)
        val parentId = activeUserAnchorId

        arenaJob?.cancel()
        arenaJob = null

        val winnerBlocks = buildSlotBlocks(winner)
        val otherHasContent = other.text.isNotBlank() || other.error != null

        if (isIncognito) {
            val incAll = IncognitoStore.state.value.messages
            val effectiveParents = BranchTreeResolver.effectiveParentMap(incAll)
            val priorSiblings = incAll.filter { msg ->
                msg.role == MessageRole.ASSISTANT && (effectiveParents[msg.messageId] ?: msg.parentMessageId) == parentId
            }
            val baseBranchIdx = (priorSiblings.maxOfOrNull { it.branchIndex } ?: -1) + 1
            if (otherHasContent) {
                val otherBlocks = buildSlotBlocks(other)
                IncognitoStore.appendMessage(
                    role = MessageRole.ASSISTANT,
                    text = MessageBlocksCodec.visibleText(otherBlocks),
                    blocks = otherBlocks,
                    parentMessageId = parentId,
                    branchIndex = baseBranchIdx,
                )
            }
            IncognitoStore.appendMessage(
                role = MessageRole.ASSISTANT,
                text = MessageBlocksCodec.visibleText(winnerBlocks),
                blocks = winnerBlocks,
                parentMessageId = parentId,
                branchIndex = if (otherHasContent) baseBranchIdx + 1 else baseBranchIdx,
            )
            IncognitoStore.updateArena(null)
        } else {
            val existingAll = repository.getAllSessionMessagesOnce(DIRECT_HOST_ID, sid)
            val effectiveParents = BranchTreeResolver.effectiveParentMap(existingAll)
            val priorSiblings = existingAll.filter { msg ->
                msg.role == MessageRole.ASSISTANT && (effectiveParents[msg.messageId] ?: msg.parentMessageId) == parentId
            }
            val baseBranchIdx = (priorSiblings.maxOfOrNull { it.branchIndex } ?: -1) + 1
            val baseSeq = (existingAll.maxOfOrNull { it.seq } ?: 0L) + 1L
            val nowMs = System.currentTimeMillis()
            val otherId = "arena_other_${UUID.randomUUID()}"
            if (otherHasContent) {
                val otherBlocks = buildSlotBlocks(other)
                val otherMsg = ChatMessage(
                    hostId = DIRECT_HOST_ID,
                    sessionId = sid,
                    messageId = otherId,
                    role = MessageRole.ASSISTANT,
                    content = MessageBlocksCodec.encode(otherBlocks),
                    seq = baseSeq,
                    createdAt = nowMs,
                    blocks = otherBlocks,
                    parentMessageId = parentId,
                    branchIndex = baseBranchIdx,
                )
                repository.saveDirectMessages(listOf(otherMsg))
            }
            val winnerMsg = ChatMessage(
                hostId = DIRECT_HOST_ID,
                sessionId = sid,
                messageId = "arena_win_${UUID.randomUUID()}",
                role = MessageRole.ASSISTANT,
                content = MessageBlocksCodec.encode(winnerBlocks),
                seq = baseSeq + 1L,
                createdAt = nowMs + 1L,
                blocks = winnerBlocks,
                parentMessageId = parentId,
                branchIndex = if (otherHasContent) baseBranchIdx + 1 else baseBranchIdx,
            )
            val previousSiblingIds = priorSiblings.map { it.messageId } + if (otherHasContent) listOf(otherId) else emptyList()
            repository.createBranchMessage(
                message = winnerMsg,
                previousSiblingIds = previousSiblingIds,
            )
            directArenaStateFlow.value = null
            directArenaSessionIdFlow.value = null
        }
        activeUserAnchorId = null
        activeSessionId = null
    }

    private suspend fun streamSlot(
        isIncognito: Boolean,
        slotId: String,
        resolved: Pair<DirectLlmProfile, List<String>>,
        turns: List<DirectTurnMessage>,
    ) {
        val (profile, refs) = resolved
        val startMs = System.currentTimeMillis()
        val textAcc = StringBuilder()
        val reasonAcc = StringBuilder()
        var failure: String? = null

        suspend fun runWithKey(apiKey: String) = coroutineScope {
            val textBuffer = StreamingTextBuffer(this)
            val reasonBuffer = StreamingTextBuffer(this)
            val textPublisher = launch {
                textBuffer.snapshots.collect { snapshot ->
                    if (snapshot.isEmpty()) return@collect
                    updateSlot(isIncognito, slotId) { slot ->
                        slot.copy(
                            text = snapshot,
                            elapsedMs = System.currentTimeMillis() - startMs,
                        )
                    }
                }
            }
            val reasonPublisher = launch {
                reasonBuffer.snapshots.collect { snapshot ->
                    if (snapshot.isEmpty()) return@collect
                    updateSlot(isIncognito, slotId) { slot ->
                        slot.copy(
                            reasoning = snapshot,
                            elapsedMs = System.currentTimeMillis() - startMs,
                        )
                    }
                }
            }
            try {
                chatClient.streamChat(
                    profile = profile,
                    apiKey = apiKey,
                    messages = turns,
                    systemPrompt = DirectChatDefaults.MINIMAL_SYSTEM_PROMPT,
                ).collect { ev ->
                    when (ev) {
                        is DirectStreamEvent.ThinkingDelta -> {
                            reasonAcc.append(ev.text)
                            reasonBuffer.append(ev.text, baseline = false)
                        }
                        is DirectStreamEvent.TextDelta -> {
                            textAcc.append(ev.text)
                            textBuffer.append(ev.text, baseline = false)
                        }
                        is DirectStreamEvent.Completed -> Unit
                        is DirectStreamEvent.Failed -> {
                            failure = friendlyFailureMessage(ev)
                        }
                    }
                }
                textBuffer.flushNow()
                reasonBuffer.flushNow()
            } finally {
                textPublisher.cancel()
                reasonPublisher.cancel()
            }
        }

        val outcome = runSuspendCatching {
            val used = keyAccessor.withFirstKey(refs) { key ->
                runWithKey(key)
                true
            }
            if (used == null) {
                if (profile.isLocalOllama) runWithKey("")
                else failure = context.getString(R.string.direct_no_key)
            }
        }
        if (outcome.isFailure) {
            val err = outcome.exceptionOrNull()
            if (err is CancellationException) throw err
            failure = SecretScrubber.scrub(err?.message ?: context.getString(R.string.direct_offline))
        }
        val finalText = textAcc.toString()
        val finalReasoning = reasonAcc.toString()
        updateSlot(isIncognito, slotId) { slot ->
            slot.copy(
                text = finalText,
                reasoning = finalReasoning,
                streaming = false,
                finished = true,
                error = failure,
                elapsedMs = System.currentTimeMillis() - startMs,
            )
        }
    }

    private fun friendlyFailureMessage(ev: DirectStreamEvent.Failed): String = when (ev.httpCode) {
        401, 403 -> context.getString(R.string.direct_bad_key)
        402 -> context.getString(R.string.direct_no_balance)
        0 -> SecretScrubber.scrub(ev.message.ifBlank { context.getString(R.string.direct_offline) })
        else -> SecretScrubber.scrub(ev.message.ifBlank { context.getString(R.string.direct_http_error, ev.httpCode) })
    }

    private fun updateSlot(
        isIncognito: Boolean,
        slotId: String,
        transform: (ArenaSlotState) -> ArenaSlotState,
    ) {
        if (isIncognito) {
            IncognitoStore.updateArenaAtomic { cur ->
                cur ?: return@updateArenaAtomic null
                if (slotId == "A") cur.copy(slotA = transform(cur.slotA)) else cur.copy(slotB = transform(cur.slotB))
            }
        } else {
            directArenaStateFlow.update { cur ->
                cur ?: return@update null
                if (slotId == "A") cur.copy(slotA = transform(cur.slotA)) else cur.copy(slotB = transform(cur.slotB))
            }
        }
    }

    private fun publishArenaState(isIncognito: Boolean, state: ArenaComparisonState?) {
        if (isIncognito) IncognitoStore.updateArena(state)
        else directArenaStateFlow.value = state
    }

    private fun buildSlotBlocks(slot: ArenaSlotState): List<MessageBlock> = buildList {
        if (slot.reasoning.isNotBlank()) add(MessageBlock.Thinking(SecretScrubber.scrub(slot.reasoning)))
        val body = when {
            slot.text.isNotBlank() && slot.error.isNullOrBlank() -> SecretScrubber.scrub(slot.text)
            slot.text.isNotBlank() && !slot.error.isNullOrBlank() -> "${SecretScrubber.scrub(slot.text)}\n\n⚠️ ${slot.error}"
            !slot.error.isNullOrBlank() -> "⚠️ ${slot.error}"
            else -> ""
        }
        add(MessageBlock.Text(body))
    }

    private suspend fun loadHistory(isIncognito: Boolean): List<ChatMessage> {
        if (isIncognito) {
            val st = IncognitoStore.state.value
            return BranchTreeResolver.resolve(st.messages, st.activeBranchByParent).map { it.message }
        }
        val sid = ui.selectedSessionId ?: return emptyList()
        val active = repository.observeActiveBranchByParent(DIRECT_HOST_ID, sid).first()
        return repository.getResolvedBranchMessages(DIRECT_HOST_ID, sid, active).map { it.message }
    }

    private suspend fun ensureSessionId(isIncognito: Boolean, seedTitle: String): String {
        if (isIncognito) return IncognitoStore.SESSION_ID
        ui.selectedSessionId?.takeIf { it.startsWith("direct-") }?.let { return it }
        val newId = "direct-${UUID.randomUUID()}"
        repository.upsertDirectSession(
            SessionInfo(
                hostId = DIRECT_HOST_ID,
                sessionId = newId,
                title = sessionTitle(seedTitle).ifBlank { context.getString(R.string.app_name) },
                workspacePath = "",
                status = "idle",
                updatedAt = System.currentTimeMillis(),
                isDirectChat = true,
            ),
        )
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
            ui.selectedSessionId = newId
        }
        return newId
    }

    private suspend fun saveUserAnchor(
        isIncognito: Boolean,
        sessionId: String,
        text: String,
        parentId: String?,
        history: List<ChatMessage>,
    ): ChatMessage {
        if (isIncognito) {
            return IncognitoStore.appendMessage(role = MessageRole.USER, text = text, parentMessageId = parentId)
        }
        val all = repository.getAllSessionMessagesOnce(DIRECT_HOST_ID, sessionId)
        val nextSeq = (all.maxOfOrNull { it.seq } ?: history.maxOfOrNull { it.seq } ?: 0L) + 1L
        val msg = ChatMessage(
            hostId = DIRECT_HOST_ID,
            sessionId = sessionId,
            messageId = "arena_u_${UUID.randomUUID()}",
            role = MessageRole.USER,
            content = MessageBlocksCodec.encode(listOf(MessageBlock.Text(text))),
            seq = nextSeq,
            createdAt = System.currentTimeMillis(),
            blocks = listOf(MessageBlock.Text(text)),
            parentMessageId = parentId,
        )
        repository.saveDirectMessages(listOf(msg))
        return msg
    }
}
