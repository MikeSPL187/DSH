package com.dsh

import android.content.Context
import com.dsh.core.data.DshRepository
import com.dsh.core.data.StreamingTextBuffer
import com.dsh.core.data.getAllSessionMessagesOnce
import com.dsh.core.data.getDirectHistorySnapshotOnce
import com.dsh.core.data.getResolvedBranchMessages
import com.dsh.core.data.observeActiveBranchByParent
import com.dsh.core.data.saveDirectMessages
import com.dsh.core.data.upsertDirectSession
import com.dsh.core.model.BranchTreeResolver
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.ChatMode
import com.dsh.core.model.CitationSource
import com.dsh.core.model.DIRECT_HOST_ID
import com.dsh.core.model.DataTablePayload
import com.dsh.core.model.DeepResearchProgress
import com.dsh.core.model.MessageBlock
import com.dsh.core.model.MessageBlocksCodec
import com.dsh.core.model.MessageRole
import com.dsh.core.model.QuotedReply
import com.dsh.core.model.SecretScrubber
import com.dsh.core.model.SessionInfo
import com.dsh.core.model.Wave6CardCodec
import com.dsh.core.model.runSuspendCatching
import com.dsh.core.model.visibleText
import com.dsh.core.protocol.DeepResearchOrchestrator
import com.dsh.core.protocol.DirectChatClient
import com.dsh.core.protocol.DirectChatDefaults
import com.dsh.core.protocol.DirectLlmProfile
import com.dsh.core.protocol.DirectStreamEvent
import com.dsh.core.protocol.DirectTurnMessage
import com.dsh.core.protocol.ImageGenClient
import com.dsh.core.protocol.ImageGenProviderKind
import com.dsh.core.protocol.PromptImagePart
import com.dsh.core.protocol.SafeWebFetcher
import com.dsh.core.protocol.WebSearchClient
import com.dsh.core.protocol.WebSearchProviderKind
import com.dsh.feature.chat.ChatAttachment
import com.dsh.runtime.host.RuntimeLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** Доступ к API-ключу из хранилища строго на время выполнения запроса (без кэширования секрета). */
interface VaultKeyAccessor {
    suspend fun <T> withFirstKey(refs: List<String>, block: suspend (String) -> T): T?
}

internal object DefaultVaultKeyAccessor : VaultKeyAccessor {
    override suspend fun <T> withFirstKey(refs: List<String>, block: suspend (String) -> T): T? =
        DirectProfileResolver.withFirstKey(refs, block)
}

/**
 * Координатор 0ms Direct Chat и изолированного Инкогнито-режима:
 * - потоковый SSE через [DirectChatClient] (Room под [DIRECT_HOST_ID] или RAM [IncognitoStore]);
 * - переключение и создание веток сообщений без запуска Linux/`proot`;
 * - мультимодальные расширения (Data Interpreter, Генерация изображений, Deep Research) в `DirectChatMultimodal.kt`.
 */
class DirectChatCoordinator(
    internal val context: Context,
    internal val repository: DshRepository,
    internal val layout: RuntimeLayout,
    internal val ui: AppUiState,
    internal val scope: CoroutineScope,
    private val chatClient: DirectChatClient,
    internal val searchClient: WebSearchClient,
    internal val deepResearchOrchestrator: DeepResearchOrchestrator,
    internal val imageGenClient: ImageGenClient,
    internal val keyAccessor: VaultKeyAccessor = DefaultVaultKeyAccessor,
    internal val profileResolver: (providerId: String?, modelId: String?) -> Pair<DirectLlmProfile, List<String>>? =
        { prov, model -> DirectProfileResolver.resolveProfile(prov, model) },
    internal val searchVaultRefsResolver: (WebSearchProviderKind) -> List<String> =
        DirectProfileResolver::searchVaultRefs,
    internal val imageTargetResolver: (String?) -> Triple<ImageGenProviderKind, String, List<String>>? =
        DirectProfileResolver::resolveImageGenTarget,
) {
    private val textBuffer = StreamingTextBuffer(scope)
    private val reasoningBuffer = StreamingTextBuffer(scope)
    val webSearchEnabledFlow = MutableStateFlow(false)
    val deepResearchEnabledFlow = MutableStateFlow(false)
    val deepResearchProgressFlow = MutableStateFlow<DeepResearchProgress?>(null)
    val deepResearchSessionIdFlow = MutableStateFlow<String?>(null)
    val streamingTextFlow: StateFlow<String> = textBuffer.snapshots
    val streamingReasoningFlow: StateFlow<String> = reasoningBuffer.snapshots
    val isStreamingFlow = MutableStateFlow(false)
    val pendingImageGenFlow = MutableStateFlow(false)
    val analyzingAttachmentFlow = MutableStateFlow(false)
    val needsLinuxDataInterpreterFlow = MutableStateFlow(false)
    val needsLinuxSessionIdFlow = MutableStateFlow<String?>(null)
    val dataTablesFlow = MutableStateFlow<Map<String, DataTablePayload>>(emptyMap())
    val statusNoticeFlow = MutableStateFlow<String?>(null)

    @Volatile
    internal var activeJob: Job? = null
    internal val activeJobGen = java.util.concurrent.atomic.AtomicLong(0L)

    internal fun clearStreamingIfCurrent(gen: Long, isIncognito: Boolean) {
        if (activeJobGen.get() == gen) {
            clearStreaming(isIncognito)
        }
    }

    fun consumeStatusNotice(): String? {
        val current = statusNoticeFlow.value
        statusNoticeFlow.value = null
        return current
    }

    fun toggleWebSearch() {
        val next = !webSearchEnabledFlow.value
        webSearchEnabledFlow.value = next
        if (next) deepResearchEnabledFlow.value = false
    }

    fun toggleDeepResearch() {
        val next = !deepResearchEnabledFlow.value
        deepResearchEnabledFlow.value = next
        if (next) webSearchEnabledFlow.value = false
    }

    internal fun clearDeepResearchProgress() {
        deepResearchProgressFlow.value = null
        deepResearchSessionIdFlow.value = null
    }

    fun cancelDeepResearch() {
        activeJob?.cancel()
        activeJob = null
        clearDeepResearchProgress()
        clearStreaming(ui.chatMode == ChatMode.INCOGNITO)
    }

    fun stopStreaming() {
        activeJobGen.incrementAndGet()
        activeJob?.cancel()
        activeJob = null
        clearDeepResearchProgress()
        clearStreaming(ui.chatMode == ChatMode.INCOGNITO)
    }

    fun send(
        text: String,
        preferredProviderId: String?,
        preferredModelId: String?,
        attachments: List<ChatAttachment>,
        workspaceDir: File,
        quote: QuotedReply? = null,
    ) {
        val prev = activeJob
        val gen = activeJobGen.incrementAndGet()
        clearDeepResearchProgress()
        val snapshot = attachments.toList()
        activeJob = scope.launch {
            if (prev != null && prev.isActive) {
                prev.cancel()
                runSuspendCatching { prev.join() }
            }
            sendSuspend(text, preferredProviderId, preferredModelId, snapshot, workspaceDir, quote, gen)
        }
    }

    suspend fun sendSuspend(
        text: String,
        preferredProviderId: String?,
        preferredModelId: String?,
        attachments: List<ChatAttachment>,
        workspaceDir: File,
        quote: QuotedReply? = null,
        jobGen: Long = activeJobGen.incrementAndGet(),
    ) {
        val trimmed = text.trim()
        if (trimmed.isEmpty() && attachments.isEmpty()) return

        val isIncognito = ui.chatMode == ChatMode.INCOGNITO
        val isDeepResearch = deepResearchEnabledFlow.value
        val useWebSearch = webSearchEnabledFlow.value && !isDeepResearch
        val resolvedProfile = profileResolver(preferredProviderId, preferredModelId)

        val (existingAll, resolvedTree) = loadHistoryAndAllOnce(isIncognito)
        val historyMessages = resolvedTree.map { it.message }
        val parentBeforeSend = historyMessages.lastOrNull()?.messageId

        val displaySeed = trimmed.ifEmpty { attachments.joinToString(", ") { it.displayName } }
        val takenRamAttachments = if (isIncognito) IncognitoStore.takeAndClearAttachments() else emptyList()
        val takenRamById = takenRamAttachments.associate { it.id to it.bytes }
        try {
            beginStreaming(isIncognito)
            val (encodedImages, hadTooLargeImage) = encodeAttachmentsForDirect(attachments, workspaceDir, isIncognito, takenRamById)
            if (hadTooLargeImage) {
                withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(context, context.getString(R.string.send_image_too_large), android.widget.Toast.LENGTH_LONG).show()
                }
                if (trimmed.isEmpty() && encodedImages.isEmpty()) return
            }
            val nonImageSummary = buildNonImagePromptContext(attachments, workspaceDir, isIncognito, takenRamById)
            val effectiveUserPrompt = listOfNotNull(trimmed.takeIf { it.isNotEmpty() }, nonImageSummary)
                .joinToString("\n\n")
                .ifBlank { trimmed }

            val sessionId = ensureTargetSessionId(isIncognito, displaySeed)
            val userMsg = persistUserMessage(
                isIncognito = isIncognito,
                sessionId = sessionId,
                displayText = displaySeed,
                parentMessageId = parentBeforeSend,
                quote = quote,
                nextSeq = nextSequenceFor(isIncognito, existingAll),
            )

            if (resolvedProfile == null) {
                val noKeyMsg = "⚠️ ${context.getString(R.string.direct_no_key)}"
                persistAssistantMessage(
                    isIncognito = isIncognito,
                    sessionId = sessionId,
                    parentMessageId = userMsg.messageId,
                    blocks = listOf(MessageBlock.Text(noKeyMsg)),
                    seq = userMsg.seq + 1L,
                )
                return
            }

            val (profile, refs) = resolvedProfile
            if (isDeepResearch) {
                runDeepResearchTurn(
                    question = effectiveUserPrompt,
                    profile = profile,
                    llmRefs = refs,
                    isIncognito = isIncognito,
                    sessionId = sessionId,
                    userMsg = userMsg,
                )
            } else {
                runDirectStreamTurn(
                    profile = profile,
                    llmRefs = refs,
                    history = historyMessages,
                    currentPrompt = effectiveUserPrompt,
                    quote = quote,
                    images = encodedImages,
                    useWebSearch = useWebSearch,
                    isIncognito = isIncognito,
                    sessionId = sessionId,
                    userMsg = userMsg,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } finally {
            takenRamAttachments.forEach { it.bytes.fill(0) }
            if (isIncognito) attachments.forEach { it.inMemoryBytes?.fill(0) }
            clearStreamingIfCurrent(jobGen, isIncognito)
        }
    }

    internal suspend fun runDirectStreamTurn(
        profile: DirectLlmProfile,
        llmRefs: List<String>,
        history: List<ChatMessage>,
        currentPrompt: String,
        quote: QuotedReply?,
        images: List<PromptImagePart>,
        useWebSearch: Boolean,
        isIncognito: Boolean,
        sessionId: String,
        userMsg: ChatMessage,
        persistAssistant: (suspend (List<MessageBlock>) -> Unit)? = null,
    ) {
        var citations: List<CitationSource> = emptyList()
        var systemPrompt = DirectChatDefaults.MINIMAL_SYSTEM_PROMPT
        var effectivePrompt = currentPrompt

        if (useWebSearch) {
            val (searchProvider, customUrl) = currentSearchSettings()
            val searchRefs = searchVaultRefsResolver(searchProvider)
            val searchKey = keyAccessor.withFirstKey(searchRefs) { it }.orEmpty()
            if (searchKey.isBlank() && searchProvider != WebSearchProviderKind.SEARXNG) {
                statusNoticeFlow.value = context.getString(R.string.direct_search_no_key)
            } else {
                val searchRes = searchClient.search(
                    provider = searchProvider,
                    query = currentPrompt,
                    apiKey = searchKey,
                    count = 6,
                    customUrl = customUrl,
                )
                searchRes.onFailure { err ->
                    val reason = SecretScrubber.scrub(err.message.orEmpty()).take(160)
                    statusNoticeFlow.value = reason.ifBlank { context.getString(R.string.direct_offline) }
                }
                val hits = searchRes.getOrNull().orEmpty()
                if (hits.isNotEmpty()) {
                    citations = hits.mapIndexed { idx, r -> r.toCitation(idx + 1) }
                    systemPrompt = SEARCH_CITED_SYSTEM_PROMPT
                    effectivePrompt = buildSearchAugmentedPrompt(currentPrompt, hits)
                }
            }
        }

        val turns = toDirectTurns(history) + DirectTurnMessage(
            role = "user",
            text = effectivePrompt,
            quote = quote,
            imageParts = images,
        )
        val outcome = executeStream(profile, refs = llmRefs, turns = turns, systemPrompt = systemPrompt, isIncognito = isIncognito, onCancelledPartial = { partialText, partialThinking ->
            if (partialText.isNotBlank() || partialThinking.isNotBlank()) {
                val blocks = buildAssistantBlocks(partialThinking, partialText, null, citations)
                withContext(kotlinx.coroutines.NonCancellable) {
                    if (persistAssistant != null) persistAssistant(blocks)
                    else persistAssistantMessage(isIncognito, sessionId, userMsg.messageId, blocks, userMsg.seq + 1L)
                }
            }
        })
        val blocks = buildAssistantBlocks(outcome.thinking, outcome.text, outcome.errorMessage, citations)
        if (persistAssistant != null) persistAssistant(blocks)
        else persistAssistantMessage(isIncognito, sessionId, userMsg.messageId, blocks, userMsg.seq + 1L)
    }

    internal data class StreamOutcome(
        val text: String,
        val thinking: String,
        val errorMessage: String?,
    )

    internal suspend fun executeStream(
        profile: DirectLlmProfile,
        refs: List<String>,
        turns: List<DirectTurnMessage>,
        systemPrompt: String,
        isIncognito: Boolean,
        onCancelledPartial: (suspend (text: String, thinking: String) -> Unit)? = null,
    ): StreamOutcome {
        val accText = StringBuilder()
        val accThinking = StringBuilder()
        var failure: DirectStreamEvent.Failed? = null

        suspend fun collectWithKey(apiKey: String) {
            beginStreaming(isIncognito)
            chatClient.streamChat(
                profile = profile,
                apiKey = apiKey,
                messages = turns,
                systemPrompt = systemPrompt,
            ).collect { ev ->
                when (ev) {
                    is DirectStreamEvent.ThinkingDelta -> {
                        accThinking.append(ev.text)
                        appendStreamingReasoning(isIncognito, ev.text)
                    }
                    is DirectStreamEvent.TextDelta -> {
                        accText.append(ev.text)
                        appendStreamingText(isIncognito, ev.text)
                    }
                    is DirectStreamEvent.Completed -> flushStreaming(isIncognito)
                    is DirectStreamEvent.Failed -> failure = ev
                }
            }
            flushStreaming(isIncognito)
        }

        val ran = runSuspendCatching {
            val handled = keyAccessor.withFirstKey(refs) { key ->
                collectWithKey(key)
                true
            }
            if (handled == null) {
                if (profile.isLocalOllama) {
                    collectWithKey("")
                } else {
                    return StreamOutcome("", "", context.getString(R.string.direct_no_key))
                }
            }
        }
        if (ran.isFailure) {
            val err = ran.exceptionOrNull()
            if (err is CancellationException) {
                onCancelledPartial?.invoke(accText.toString(), accThinking.toString())
                throw err
            }
            return StreamOutcome(
                accText.toString(),
                accThinking.toString(),
                SecretScrubber.scrub(err?.message ?: context.getString(R.string.direct_offline)),
            )
        }
        val errMsg = failure?.let { friendlyFailureMessage(it) }
        return StreamOutcome(accText.toString(), accThinking.toString(), errMsg)
    }

    private fun friendlyFailureMessage(ev: DirectStreamEvent.Failed): String = when (ev.httpCode) {
        401, 403 -> context.getString(R.string.direct_bad_key)
        402 -> context.getString(R.string.direct_no_balance)
        0 -> SecretScrubber.scrub(ev.message.ifBlank { context.getString(R.string.direct_offline) })
        else -> SecretScrubber.scrub(ev.message.ifBlank { "HTTP ${ev.httpCode}" })
    }

    internal fun buildAssistantBlocks(
        thinking: String,
        text: String,
        errorMessage: String?,
        citations: List<CitationSource>,
    ): List<MessageBlock> = buildList {
        if (thinking.isNotBlank()) {
            add(MessageBlock.Thinking(SecretScrubber.scrub(thinking)))
        }
        val bodyText = when {
            text.isNotBlank() && errorMessage.isNullOrBlank() -> SecretScrubber.scrub(text)
            text.isNotBlank() && !errorMessage.isNullOrBlank() -> "${SecretScrubber.scrub(text)}\n\n⚠️ $errorMessage"
            !errorMessage.isNullOrBlank() -> "⚠️ $errorMessage"
            thinking.isBlank() -> "⚠️ ${context.getString(R.string.direct_offline)}"
            else -> ""
        }
        add(MessageBlock.Text(bodyText))
        if (citations.isNotEmpty()) {
            add(MessageBlock.Card(Wave6CardCodec.CARD_CITATIONS, Wave6CardCodec.encodeCitations(citations)))
        }
    }

    internal fun currentSearchSettings(): Pair<WebSearchProviderKind, String?> {
        val rawProvider = ui.currentAppSettings.directSearchProvider.trim().uppercase()
        val kind = when (rawProvider) {
            "CUSTOM_SEARXNG", "SEARXNG" -> WebSearchProviderKind.SEARXNG
            "PERPLEXITY" -> WebSearchProviderKind.PERPLEXITY
            "EXA" -> WebSearchProviderKind.EXA
            "TAVILY" -> WebSearchProviderKind.TAVILY
            else -> WebSearchProviderKind.DEEPSEEK_SEARCH
        }
        val customUrl = ui.currentAppSettings.directSearchCustomUrl.trim().takeIf { it.isNotBlank() }
        return kind to customUrl
    }

    internal suspend fun loadHistoryAndAllOnce(
        isIncognito: Boolean,
        sessionIdOverride: String? = null,
    ): Pair<List<ChatMessage>, List<com.dsh.core.model.BranchResolvedMessage>> {
        if (isIncognito) {
            val st = IncognitoStore.state.value
            return st.messages to BranchTreeResolver.resolve(st.messages, st.activeBranchByParent)
        }
        val sid = sessionIdOverride ?: ui.selectedSessionId ?: return emptyList<ChatMessage>() to emptyList()
        return repository.getDirectHistorySnapshotOnce(DIRECT_HOST_ID, sid)
    }

    internal suspend fun loadActiveBranchHistory(isIncognito: Boolean, sessionIdOverride: String? = null): List<ChatMessage> =
        loadHistoryAndAllOnce(isIncognito, sessionIdOverride).second.map { it.message }

    internal suspend fun loadAllMessages(isIncognito: Boolean, sessionId: String): List<ChatMessage> =
        if (isIncognito) IncognitoStore.state.value.messages
        else repository.getAllSessionMessagesOnce(DIRECT_HOST_ID, sessionId)

    internal suspend fun resolveActiveTree(isIncognito: Boolean, sessionId: String, all: List<ChatMessage>) =
        if (isIncognito) {
            val st = IncognitoStore.state.value
            BranchTreeResolver.resolve(st.messages, st.activeBranchByParent)
        } else {
            val active = repository.observeActiveBranchByParent(DIRECT_HOST_ID, sessionId).first()
            repository.getResolvedBranchMessages(DIRECT_HOST_ID, sessionId, active)
        }

    internal suspend fun ensureTargetSessionId(
        isIncognito: Boolean,
        seedTitle: String,
        expectedMode: ChatMode? = null,
        expectedSessionId: String? = null,
    ): String {
        if (isIncognito) return IncognitoStore.SESSION_ID
        val existingSid = (expectedSessionId ?: ui.selectedSessionId)?.takeIf { it.startsWith("direct-") }
        val cleanTitle = sessionTitle(seedTitle)
        if (existingSid != null) {
            // Если чат начался с 1–2 символов (например «a»), обновляем заголовок на первом осмысленном сообщении.
            if (cleanTitle.length >= 3) {
                runSuspendCatching {
                    val existing = repository.getSessions(DIRECT_HOST_ID).first().firstOrNull { it.sessionId == existingSid }
                    if (existing != null && existing.title.trim().length <= 2) {
                        repository.upsertDirectSession(existing.copy(title = cleanTitle, updatedAt = System.currentTimeMillis()))
                    }
                }
            }
            return existingSid
        }
        val newId = "direct-${UUID.randomUUID()}"
        repository.upsertDirectSession(
            SessionInfo(
                hostId = DIRECT_HOST_ID,
                sessionId = newId,
                title = cleanTitle.ifBlank { context.getString(R.string.app_name) },
                workspacePath = "",
                status = "idle",
                updatedAt = System.currentTimeMillis(),
                isDirectChat = true,
            ),
        )
        withContext(Dispatchers.Main.immediate) {
            val modeMatches = expectedMode == null || ui.chatMode == expectedMode
            if (modeMatches && ui.selectedSessionId == null) {
                ui.selectedSessionId = newId
            }
        }
        return newId
    }

    internal suspend fun persistUserMessage(
        isIncognito: Boolean,
        sessionId: String,
        displayText: String,
        parentMessageId: String?,
        quote: QuotedReply?,
        nextSeq: Long,
    ): ChatMessage {
        if (isIncognito) {
            return IncognitoStore.appendMessage(
                role = MessageRole.USER,
                text = displayText,
                parentMessageId = parentMessageId,
                quote = quote,
            )
        }
        val msg = ChatMessage(
            hostId = DIRECT_HOST_ID,
            sessionId = sessionId,
            messageId = newMessageId(false, "u"),
            role = MessageRole.USER,
            content = MessageBlocksCodec.encode(listOf(MessageBlock.Text(displayText))),
            seq = nextSeq,
            createdAt = System.currentTimeMillis(),
            blocks = listOf(MessageBlock.Text(displayText)),
            parentMessageId = parentMessageId,
            quoteJson = quote?.let { Wave6CardCodec.encodeQuote(it) },
        )
        repository.saveDirectMessages(listOf(msg))
        return msg
    }

    internal suspend fun persistAssistantMessage(
        isIncognito: Boolean,
        sessionId: String,
        parentMessageId: String?,
        blocks: List<MessageBlock>,
        seq: Long,
        messageId: String = newMessageId(isIncognito, "a"),
    ): ChatMessage {
        if (isIncognito) {
            return IncognitoStore.appendMessage(
                role = MessageRole.ASSISTANT,
                text = MessageBlocksCodec.visibleText(blocks),
                blocks = blocks,
                parentMessageId = parentMessageId,
                messageId = messageId,
            )
        }
        val msg = ChatMessage(
            hostId = DIRECT_HOST_ID,
            sessionId = sessionId,
            messageId = messageId,
            role = MessageRole.ASSISTANT,
            content = MessageBlocksCodec.encode(blocks),
            seq = seq,
            createdAt = System.currentTimeMillis(),
            blocks = blocks,
            parentMessageId = parentMessageId,
        )
        repository.saveDirectMessages(listOf(msg))
        return msg
    }

    internal fun beginStreaming(isIncognito: Boolean) {
        if (isIncognito) {
            IncognitoStore.beginStreaming()
        } else {
            textBuffer.clear()
            reasoningBuffer.clear()
            isStreamingFlow.value = true
        }
    }

    internal fun appendStreamingText(isIncognito: Boolean, delta: String) {
        if (delta.isEmpty()) return
        if (isIncognito) {
            IncognitoStore.appendStreamingText(delta)
        } else {
            isStreamingFlow.value = true
            textBuffer.append(delta, baseline = false)
        }
    }

    internal fun appendStreamingReasoning(isIncognito: Boolean, delta: String) {
        if (delta.isEmpty()) return
        if (isIncognito) {
            IncognitoStore.appendStreamingReasoning(delta)
        } else {
            isStreamingFlow.value = true
            reasoningBuffer.append(delta, baseline = false)
        }
    }

    internal fun flushStreaming(isIncognito: Boolean) {
        if (isIncognito) {
            IncognitoStore.flushStreaming()
        } else {
            textBuffer.flushNow()
            reasoningBuffer.flushNow()
        }
    }

    internal fun publishStreaming(isIncognito: Boolean, text: String, reasoning: String) {
        if (isIncognito) {
            IncognitoStore.setStreaming(streaming = true, text = text, reasoning = reasoning)
        } else {
            isStreamingFlow.value = true
            textBuffer.restore(text)
            reasoningBuffer.restore(reasoning)
        }
    }

    internal fun clearStreaming(isIncognito: Boolean) {
        if (isIncognito) {
            IncognitoStore.setStreaming(streaming = false, text = "", reasoning = "")
        }
        isStreamingFlow.value = false
        textBuffer.clear()
        reasoningBuffer.clear()
    }

    internal fun nextSequenceFor(isIncognito: Boolean, allMessages: List<ChatMessage>): Long =
        if (isIncognito) (IncognitoStore.state.value.messages.maxOfOrNull { it.seq } ?: 0L) + 1L
        else (allMessages.maxOfOrNull { it.seq } ?: 0L) + 1L

    internal fun newMessageId(isIncognito: Boolean, prefix: String): String =
        if (isIncognito) "inc_${prefix}_${UUID.randomUUID()}" else "dir_${prefix}_${UUID.randomUUID()}"

    internal fun toDirectTurns(history: List<ChatMessage>): List<DirectTurnMessage> =
        history.takeLast(MAX_DIRECT_HISTORY_TURNS)
            .filter { it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT }
            .mapNotNull { msg ->
                val text = msg.visibleText().trim()
                val quote = msg.quoteJson?.let { Wave6CardCodec.decodeQuote(it) }
                if (text.isEmpty() && quote == null) return@mapNotNull null
                DirectTurnMessage(
                    role = if (msg.role == MessageRole.USER) "user" else "assistant",
                    text = text,
                    quote = quote,
                )
            }

    companion object {
        private const val MAX_DIRECT_HISTORY_TURNS = 20
        private const val SEARCH_CITED_SYSTEM_PROMPT =
            "You are DSH, a fast, accurate AI assistant. Use the provided web search results to answer clearly " +
                "in the user's language and cite claims inline with [1], [2], etc."

        fun create(
            context: Context,
            repository: DshRepository,
            layout: RuntimeLayout,
            ui: AppUiState,
            scope: CoroutineScope,
            okHttpClient: okhttp3.OkHttpClient,
        ): DirectChatCoordinator {
            val chat = DirectChatClient(okHttpClient)
            val search = WebSearchClient(okHttpClient)
            val fetcher = SafeWebFetcher(okHttpClient)
            return DirectChatCoordinator(
                context = context,
                repository = repository,
                layout = layout,
                ui = ui,
                scope = scope,
                chatClient = chat,
                searchClient = search,
                deepResearchOrchestrator = DeepResearchOrchestrator(chat, search, fetcher),
                imageGenClient = ImageGenClient(okHttpClient),
            )
        }
    }
}
