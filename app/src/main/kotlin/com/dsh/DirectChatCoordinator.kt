package com.dsh

import android.content.Context
import com.dsh.core.data.DshRepository
import com.dsh.core.data.createBranchMessage
import com.dsh.core.data.getAllSessionMessagesOnce
import com.dsh.core.data.getResolvedBranchMessages
import com.dsh.core.data.observeActiveBranchByParent
import com.dsh.core.data.saveDirectMessages
import com.dsh.core.data.switchMessageBranch
import com.dsh.core.data.upsertDirectSession
import com.dsh.core.model.BranchTreeResolver
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.ChatMode
import com.dsh.core.model.CitationSource
import com.dsh.core.model.DIRECT_HOST_ID
import com.dsh.core.model.DataTablePayload
import com.dsh.core.model.DeepResearchProgress
import com.dsh.core.model.INCOGNITO_HOST_ID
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

/** Доступ к API-ключу из хранилища строго на время выполнения запроса (без кэширования секрета). */
fun interface VaultKeyAccessor {
    suspend fun <T> withFirstKey(refs: List<String>, block: suspend (String) -> T): T?
}

/**
 * Координатор 0ms Direct Chat и изолированного Инкогнито-режима:
 * - потоковый SSE через [DirectChatClient] (Room под [DIRECT_HOST_ID] или RAM [IncognitoStore]);
 * - переключение и создание веток сообщений без запуска Linux/`proot`;
 * - мультимодальные расширения (Data Interpreter, Генерация изображений, Deep Research) в `DirectChatMultimodal.kt`.
 */
class DirectChatCoordinator(
    internal val context: Context,
    private val repository: DshRepository,
    internal val layout: RuntimeLayout,
    internal val ui: AppUiState,
    private val scope: CoroutineScope,
    private val chatClient: DirectChatClient,
    internal val searchClient: WebSearchClient,
    internal val deepResearchOrchestrator: DeepResearchOrchestrator,
    internal val imageGenClient: ImageGenClient,
    internal val keyAccessor: VaultKeyAccessor = VaultKeyAccessor { refs, block ->
        DirectProfileResolver.withFirstKey(refs, block)
    },
    private val profileResolver: (providerId: String?, modelId: String?) -> Pair<DirectLlmProfile, List<String>>? =
        { prov, model -> DirectProfileResolver.resolveProfile(prov, model) },
    internal val searchVaultRefsResolver: (WebSearchProviderKind) -> List<String> =
        DirectProfileResolver::searchVaultRefs,
    internal val imageTargetResolver: (String?) -> Triple<ImageGenProviderKind, String, List<String>>? =
        DirectProfileResolver::resolveImageGenTarget,
) {
    val webSearchEnabledFlow = MutableStateFlow(false)
    val deepResearchEnabledFlow = MutableStateFlow(false)
    val deepResearchProgressFlow = MutableStateFlow<DeepResearchProgress?>(null)
    val streamingTextFlow = MutableStateFlow("")
    val streamingReasoningFlow = MutableStateFlow("")
    val isStreamingFlow = MutableStateFlow(false)
    val pendingImageGenFlow = MutableStateFlow(false)
    val needsLinuxDataInterpreterFlow = MutableStateFlow(false)
    val dataTablesFlow = MutableStateFlow<Map<String, DataTablePayload>>(emptyMap())
    val statusNoticeFlow = MutableStateFlow<String?>(null)

    @Volatile
    private var activeJob: Job? = null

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

    fun cancelDeepResearch() {
        activeJob?.cancel()
        activeJob = null
        deepResearchProgressFlow.value = null
        clearStreaming(ui.chatMode == ChatMode.INCOGNITO)
    }

    fun stopStreaming() {
        activeJob?.cancel()
        activeJob = null
        deepResearchProgressFlow.value = null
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
        activeJob?.cancel()
        val snapshot = attachments.toList()
        activeJob = scope.launch {
            sendSuspend(
                text = text,
                preferredProviderId = preferredProviderId,
                preferredModelId = preferredModelId,
                attachments = snapshot,
                workspaceDir = workspaceDir,
                quote = quote,
            )
        }
    }

    suspend fun sendSuspend(
        text: String,
        preferredProviderId: String?,
        preferredModelId: String?,
        attachments: List<ChatAttachment>,
        workspaceDir: File,
        quote: QuotedReply? = null,
    ) {
        val trimmed = text.trim()
        if (trimmed.isEmpty() && attachments.isEmpty()) return

        val isIncognito = ui.chatMode == ChatMode.INCOGNITO
        val isDeepResearch = deepResearchEnabledFlow.value
        val useWebSearch = webSearchEnabledFlow.value && !isDeepResearch
        val resolvedProfile = profileResolver(preferredProviderId, preferredModelId)

        val historyMessages = loadActiveBranchHistory(isIncognito)
        val existingAll = if (!isIncognito && !ui.selectedSessionId.isNullOrBlank()) {
            loadAllMessages(false, ui.selectedSessionId!!)
        } else {
            historyMessages
        }
        val parentBeforeSend = historyMessages.lastOrNull()?.messageId

        val encodedImages = encodeAttachmentsForDirect(attachments, workspaceDir, isIncognito)
        val nonImageSummary = buildNonImagePromptContext(attachments, workspaceDir, isIncognito)
        val effectiveUserPrompt = listOfNotNull(trimmed.takeIf { it.isNotEmpty() }, nonImageSummary)
            .joinToString("\n\n")
            .ifBlank { trimmed }

        val takenRamAttachments = if (isIncognito) {
            IncognitoStore.takeAndClearAttachments()
        } else {
            emptyList()
        }
        try {
            val sessionId = ensureTargetSessionId(isIncognito, trimmed)
            val userMsg = persistUserMessage(
                isIncognito = isIncognito,
                sessionId = sessionId,
                displayText = trimmed.ifEmpty { attachments.joinToString(", ") { it.displayName } },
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
            clearStreaming(isIncognito)
        }
    }

    suspend fun regenerateAssistantReply(
        assistantMessage: ChatMessage,
        preferredProviderId: String?,
        preferredModelId: String?,
        workspaceDir: File,
    ) {
        val isIncognito = ui.chatMode == ChatMode.INCOGNITO || assistantMessage.hostId == INCOGNITO_HOST_ID
        val resolvedProfile = profileResolver(preferredProviderId, preferredModelId)
        if (resolvedProfile == null) {
            statusNoticeFlow.value = context.getString(R.string.direct_no_key)
            return
        }
        val allMessages = loadAllMessages(isIncognito, assistantMessage.sessionId)
        val resolvedBranch = resolveActiveTree(isIncognito, assistantMessage.sessionId, allMessages)
        val targetIdx = resolvedBranch.indexOfFirst { it.message.messageId == assistantMessage.messageId }
        val userAnchor = if (targetIdx > 0) {
            resolvedBranch.subList(0, targetIdx).lastOrNull { it.message.role == MessageRole.USER }?.message
        } else {
            allMessages.lastOrNull { it.messageId == assistantMessage.parentMessageId }
        } ?: return

        val priorHistory = resolvedBranch
            .takeWhile { it.message.messageId != userAnchor.messageId }
            .map { it.message }
        val parentId = userAnchor.messageId
        val existingSiblings = allMessages.filter { it.parentMessageId == parentId && it.role == MessageRole.ASSISTANT }
        val nextBranchIndex = (existingSiblings.maxOfOrNull { it.branchIndex } ?: -1) + 1
        val nextSeq = (allMessages.maxOfOrNull { it.seq } ?: 0L) + 1L

        val (profile, refs) = resolvedProfile
        val turns = toDirectTurns(priorHistory) + DirectTurnMessage(
            role = "user",
            text = userAnchor.visibleText(),
            quote = userAnchor.quoteJson?.let { Wave6CardCodec.decodeQuote(it) },
        )
        val result = executeStream(profile, refs, turns, DirectChatDefaults.MINIMAL_SYSTEM_PROMPT, isIncognito)
        val blocks = buildAssistantBlocks(result.thinking, result.text, result.errorMessage, emptyList())
        val newMsg = ChatMessage(
            hostId = if (isIncognito) INCOGNITO_HOST_ID else DIRECT_HOST_ID,
            sessionId = assistantMessage.sessionId,
            messageId = newMessageId(isIncognito, "a"),
            role = MessageRole.ASSISTANT,
            content = MessageBlocksCodec.encode(blocks),
            seq = nextSeq,
            createdAt = System.currentTimeMillis(),
            blocks = blocks,
            parentMessageId = parentId,
            branchIndex = nextBranchIndex,
        )
        if (isIncognito) {
            IncognitoStore.appendMessage(
                role = MessageRole.ASSISTANT,
                text = newMsg.visibleText(),
                blocks = blocks,
                parentMessageId = parentId,
                branchIndex = nextBranchIndex,
                messageId = newMsg.messageId,
            )
        } else {
            repository.createBranchMessage(newMsg, previousSiblingIds = existingSiblings.map { it.messageId })
        }
        clearStreaming(isIncognito)
    }

    suspend fun switchBranch(messageId: String, targetBranchIndex: Int) {
        val isIncognito = ui.chatMode == ChatMode.INCOGNITO
        if (isIncognito) {
            val state = IncognitoStore.state.value
            val resolved = BranchTreeResolver.resolve(state.messages, state.activeBranchByParent)
            val entry = resolved.firstOrNull { it.message.messageId == messageId } ?: return
            val targetId = entry.siblingMessageIds.getOrNull(targetBranchIndex) ?: return
            IncognitoStore.selectBranch(entry.parentKey, targetId)
            return
        }
        val sid = ui.selectedSessionId ?: return
        val activeMap = repository.observeActiveBranchByParent(DIRECT_HOST_ID, sid).first()
        val resolved = repository.getResolvedBranchMessages(DIRECT_HOST_ID, sid, activeMap)
        val entry = resolved.firstOrNull { it.message.messageId == messageId } ?: return
        val targetId = entry.siblingMessageIds.getOrNull(targetBranchIndex) ?: return
        repository.switchMessageBranch(DIRECT_HOST_ID, sid, entry.siblingMessageIds, targetId)
    }

    private suspend fun runDirectStreamTurn(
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
        val outcome = executeStream(profile, llmRefs, turns, systemPrompt, isIncognito)
        val blocks = buildAssistantBlocks(outcome.thinking, outcome.text, outcome.errorMessage, citations)
        persistAssistantMessage(isIncognito, sessionId, userMsg.messageId, blocks, userMsg.seq + 1L)
    }

    private data class StreamOutcome(
        val text: String,
        val thinking: String,
        val errorMessage: String?,
    )

    private suspend fun executeStream(
        profile: DirectLlmProfile,
        llmRefs: List<String>,
        turns: List<DirectTurnMessage>,
        systemPrompt: String,
        isIncognito: Boolean,
    ): StreamOutcome {
        val accText = StringBuilder()
        val accThinking = StringBuilder()
        var failure: DirectStreamEvent.Failed? = null

        suspend fun collectWithKey(apiKey: String) {
            publishStreaming(isIncognito, "", "")
            chatClient.streamChat(
                profile = profile,
                apiKey = apiKey,
                messages = turns,
                systemPrompt = systemPrompt,
            ).collect { ev ->
                when (ev) {
                    is DirectStreamEvent.ThinkingDelta -> {
                        accThinking.append(ev.text)
                        publishStreaming(isIncognito, accText.toString(), accThinking.toString())
                    }
                    is DirectStreamEvent.TextDelta -> {
                        accText.append(ev.text)
                        publishStreaming(isIncognito, accText.toString(), accThinking.toString())
                    }
                    is DirectStreamEvent.Completed -> Unit
                    is DirectStreamEvent.Failed -> failure = ev
                }
            }
        }

        val ran = runSuspendCatching {
            val handled = keyAccessor.withFirstKey(llmRefs) { key ->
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
            if (err is CancellationException) throw err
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

    internal suspend fun loadActiveBranchHistory(isIncognito: Boolean): List<ChatMessage> {
        if (isIncognito) {
            val st = IncognitoStore.state.value
            return BranchTreeResolver.resolve(st.messages, st.activeBranchByParent).map { it.message }
        }
        val sid = ui.selectedSessionId ?: return emptyList()
        val active = repository.observeActiveBranchByParent(DIRECT_HOST_ID, sid).first()
        return repository.getResolvedBranchMessages(DIRECT_HOST_ID, sid, active).map { it.message }
    }

    internal suspend fun loadAllMessages(isIncognito: Boolean, sessionId: String): List<ChatMessage> =
        if (isIncognito) IncognitoStore.state.value.messages
        else repository.getAllSessionMessagesOnce(DIRECT_HOST_ID, sessionId)

    private suspend fun resolveActiveTree(isIncognito: Boolean, sessionId: String, all: List<ChatMessage>) =
        if (isIncognito) {
            val st = IncognitoStore.state.value
            BranchTreeResolver.resolve(st.messages, st.activeBranchByParent)
        } else {
            val active = repository.observeActiveBranchByParent(DIRECT_HOST_ID, sessionId).first()
            repository.getResolvedBranchMessages(DIRECT_HOST_ID, sessionId, active)
        }

    internal suspend fun ensureTargetSessionId(isIncognito: Boolean, seedTitle: String): String {
        if (isIncognito) return IncognitoStore.SESSION_ID
        ui.selectedSessionId?.takeIf { it.isNotBlank() }?.let { return it }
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
        ui.selectedSessionId = newId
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

    internal fun publishStreaming(isIncognito: Boolean, text: String, reasoning: String) {
        if (isIncognito) {
            IncognitoStore.setStreaming(streaming = true, text = text, reasoning = reasoning)
        } else {
            isStreamingFlow.value = true
            streamingTextFlow.value = text
            streamingReasoningFlow.value = reasoning
        }
    }

    internal fun clearStreaming(isIncognito: Boolean) {
        if (isIncognito) {
            IncognitoStore.setStreaming(streaming = false, text = "", reasoning = "")
        }
        isStreamingFlow.value = false
        streamingTextFlow.value = ""
        streamingReasoningFlow.value = ""
    }

    internal fun nextSequenceFor(isIncognito: Boolean, allMessages: List<ChatMessage>): Long =
        if (isIncognito) (IncognitoStore.state.value.messages.maxOfOrNull { it.seq } ?: 0L) + 1L
        else (allMessages.maxOfOrNull { it.seq } ?: 0L) + 1L

    internal fun newMessageId(isIncognito: Boolean, prefix: String): String =
        if (isIncognito) "inc_${prefix}_${UUID.randomUUID()}" else "dir_${prefix}_${UUID.randomUUID()}"

    private fun toDirectTurns(history: List<ChatMessage>): List<DirectTurnMessage> =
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
