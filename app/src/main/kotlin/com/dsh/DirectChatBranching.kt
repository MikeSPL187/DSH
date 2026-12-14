package com.dsh

import com.dsh.core.data.createBranchMessage
import com.dsh.core.data.getResolvedBranchMessages
import com.dsh.core.data.observeActiveBranchByParent
import com.dsh.core.data.switchMessageBranch
import com.dsh.core.model.BranchTreeResolver
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.ChatMode
import com.dsh.core.model.DIRECT_HOST_ID
import com.dsh.core.model.INCOGNITO_HOST_ID
import com.dsh.core.model.MessageBlock
import com.dsh.core.model.MessageBlocksCodec
import com.dsh.core.model.MessageRole
import com.dsh.core.model.Wave6CardCodec
import com.dsh.core.model.visibleText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File

/**
 * Операции ветвления сообщений (`< 1 / N >`) для [DirectChatCoordinator] в Direct и Инкогнито:
 * - [regenerateAssistantReply]: создаёт соседнюю ветку ответа ассистента для того же вопроса;
 * - [editUserMessageAsBranch]: создаёт соседнюю ветку вопроса пользователя с тем же родителем и запускает генерацию ответа ИИ;
 * - [switchBranch]: переключает активную ветку (как для ответов ИИ, так и для вопросов пользователя, включая корневые).
 */
fun DirectChatCoordinator.launchRegenerateAssistantReply(
    assistantMessage: ChatMessage,
    preferredProviderId: String?,
    preferredModelId: String?,
    workspaceDir: File,
) {
    val prev = activeJob
    val gen = activeJobGen.incrementAndGet()
    clearDeepResearchProgress()
    activeJob = scope.launch {
        if (prev != null && prev.isActive) {
            prev.cancel()
            com.dsh.core.model.runSuspendCatching { prev.join() }
        }
        regenerateAssistantReply(
            assistantMessage = assistantMessage,
            preferredProviderId = preferredProviderId,
            preferredModelId = preferredModelId,
            workspaceDir = workspaceDir,
            jobGen = gen,
        )
    }
}

fun DirectChatCoordinator.launchEditUserMessageAsBranch(
    userMessage: ChatMessage,
    newText: String,
    preferredProviderId: String?,
    preferredModelId: String?,
    workspaceDir: File,
) {
    val clean = newText.trim()
    if (clean.isEmpty()) return
    val prev = activeJob
    val gen = activeJobGen.incrementAndGet()
    clearDeepResearchProgress()
    activeJob = scope.launch {
        if (prev != null && prev.isActive) {
            prev.cancel()
            com.dsh.core.model.runSuspendCatching { prev.join() }
        }
        editUserMessageAsBranch(
            userMessage = userMessage,
            newText = clean,
            preferredProviderId = preferredProviderId,
            preferredModelId = preferredModelId,
            workspaceDir = workspaceDir,
            jobGen = gen,
        )
    }
}

suspend fun DirectChatCoordinator.regenerateAssistantReply(
    assistantMessage: ChatMessage,
    preferredProviderId: String?,
    preferredModelId: String?,
    workspaceDir: File,
    jobGen: Long = activeJobGen.incrementAndGet(),
) {
    val isIncognito = ui.chatMode == ChatMode.INCOGNITO || assistantMessage.hostId == INCOGNITO_HOST_ID
    val targetMessageId = assistantMessage.messageId.removeSuffix("_a")
    val resolvedProfile = profileResolver(preferredProviderId, preferredModelId)
    if (resolvedProfile == null) {
        statusNoticeFlow.value = context.getString(R.string.direct_no_key)
        return
    }
    try {
        val allMessages = loadAllMessages(isIncognito, assistantMessage.sessionId)
        val effectiveParents = BranchTreeResolver.effectiveParentMap(allMessages)
        val resolvedBranch = resolveActiveTree(isIncognito, assistantMessage.sessionId, allMessages)
        val targetIdx = resolvedBranch.indexOfFirst { it.message.messageId == targetMessageId }
        val userAnchor = if (targetIdx > 0) {
            resolvedBranch.subList(0, targetIdx).lastOrNull { it.message.role == MessageRole.USER }?.message
        } else {
            val anchorId = effectiveParents[targetMessageId] ?: assistantMessage.parentMessageId
            allMessages.lastOrNull { it.messageId == anchorId }
        } ?: return

        val priorHistory = resolvedBranch
            .takeWhile { it.message.messageId != userAnchor.messageId }
            .map { it.message }
        val parentId = userAnchor.messageId
        val existingSiblings = allMessages.filter { msg ->
            msg.role == MessageRole.ASSISTANT &&
                (effectiveParents[msg.messageId] ?: msg.parentMessageId) == parentId
        }
        val nextBranchIndex = (existingSiblings.maxOfOrNull { it.branchIndex } ?: -1) + 1
        val nextSeq = (allMessages.maxOfOrNull { it.seq } ?: 0L) + 1L

        val (profile, refs) = resolvedProfile
        val userPromptText = userAnchor.visibleText()
        val userQuote = userAnchor.quoteJson?.let { Wave6CardCodec.decodeQuote(it) }
        suspend fun persistBranch(blocks: List<MessageBlock>) {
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
        }
        val isDeepResearch = deepResearchEnabledFlow.value
        val useWebSearch = webSearchEnabledFlow.value && !isDeepResearch
        if (isDeepResearch) {
            runDeepResearchTurn(
                question = userPromptText,
                profile = profile,
                llmRefs = refs,
                isIncognito = isIncognito,
                sessionId = assistantMessage.sessionId,
                userMsg = userAnchor,
                persistAssistant = { blocks -> persistBranch(blocks) },
            )
        } else {
            runDirectStreamTurn(
                profile = profile,
                llmRefs = refs,
                history = priorHistory,
                currentPrompt = userPromptText,
                quote = userQuote,
                images = emptyList(),
                useWebSearch = useWebSearch,
                isIncognito = isIncognito,
                sessionId = assistantMessage.sessionId,
                userMsg = userAnchor,
                persistAssistant = { blocks -> persistBranch(blocks) },
            )
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } finally {
        clearStreamingIfCurrent(jobGen, isIncognito)
    }
}

/**
 * Редактирует вопрос пользователя как новую ветку (`< 1 / N >`) с тем же `parentMessageId`
 * и сразу генерирует новый ответ ИИ для отредактированного вопроса.
 */
suspend fun DirectChatCoordinator.editUserMessageAsBranch(
    userMessage: ChatMessage,
    newText: String,
    preferredProviderId: String?,
    preferredModelId: String?,
    workspaceDir: File,
    jobGen: Long = activeJobGen.incrementAndGet(),
) {
    val clean = newText.trim()
    if (clean.isEmpty()) return
    val isIncognito = ui.chatMode == ChatMode.INCOGNITO || userMessage.hostId == INCOGNITO_HOST_ID
    val sessionId = if (isIncognito) IncognitoStore.SESSION_ID else userMessage.sessionId
    val resolvedProfile = profileResolver(preferredProviderId, preferredModelId)
    val quote = userMessage.quoteJson?.let { Wave6CardCodec.decodeQuote(it) }

    try {
        val allMessages = loadAllMessages(isIncognito, sessionId)
        val effectiveParents = BranchTreeResolver.effectiveParentMap(allMessages)
        val resolvedBranch = resolveActiveTree(isIncognito, sessionId, allMessages)
        val parentId = effectiveParents[userMessage.messageId] ?: userMessage.parentMessageId
        val existingSiblings = allMessages.filter { msg ->
            msg.role == MessageRole.USER && effectiveParents[msg.messageId] == parentId
        }
        val nextBranchIndex = (existingSiblings.maxOfOrNull { it.branchIndex } ?: -1) + 1
        val nextSeq = (allMessages.maxOfOrNull { it.seq } ?: 0L) + 1L
        val priorHistory = resolvedBranch
            .takeWhile { it.message.messageId != userMessage.messageId }
            .map { it.message }

        val userBlocks = listOf(MessageBlock.Text(clean))
        val newUserMsg = ChatMessage(
            hostId = if (isIncognito) INCOGNITO_HOST_ID else DIRECT_HOST_ID,
            sessionId = sessionId,
            messageId = newMessageId(isIncognito, "u"),
            role = MessageRole.USER,
            content = MessageBlocksCodec.encode(userBlocks),
            seq = nextSeq,
            createdAt = System.currentTimeMillis(),
            blocks = userBlocks,
            parentMessageId = parentId,
            branchIndex = nextBranchIndex,
            quoteJson = userMessage.quoteJson,
        )
        if (isIncognito) {
            IncognitoStore.appendMessage(
                role = MessageRole.USER,
                text = clean,
                blocks = userBlocks,
                parentMessageId = parentId,
                branchIndex = nextBranchIndex,
                quote = quote,
                messageId = newUserMsg.messageId,
            )
        } else {
            repository.createBranchMessage(
                message = newUserMsg,
                previousSiblingIds = existingSiblings.map { it.messageId },
            )
        }

        if (resolvedProfile == null) {
            val noKeyMsg = "⚠️ ${context.getString(R.string.direct_no_key)}"
            persistAssistantMessage(
                isIncognito = isIncognito,
                sessionId = sessionId,
                parentMessageId = newUserMsg.messageId,
                blocks = listOf(MessageBlock.Text(noKeyMsg)),
                seq = nextSeq + 1L,
            )
            return
        }

        val (profile, refs) = resolvedProfile
        val isDeepResearch = deepResearchEnabledFlow.value
        val useWebSearch = webSearchEnabledFlow.value && !isDeepResearch
        if (isDeepResearch) {
            runDeepResearchTurn(
                question = clean,
                profile = profile,
                llmRefs = refs,
                isIncognito = isIncognito,
                sessionId = sessionId,
                userMsg = newUserMsg,
            )
        } else {
            runDirectStreamTurn(
                profile = profile,
                llmRefs = refs,
                history = priorHistory,
                currentPrompt = clean,
                quote = quote,
                images = emptyList(),
                useWebSearch = useWebSearch,
                isIncognito = isIncognito,
                sessionId = sessionId,
                userMsg = newUserMsg,
            )
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } finally {
        clearStreamingIfCurrent(jobGen, isIncognito)
    }
}

suspend fun DirectChatCoordinator.switchBranch(messageId: String, targetBranchIndex: Int) {
    val cleanId = messageId.removeSuffix("_a")
    val isIncognito = ui.chatMode == ChatMode.INCOGNITO
    if (isIncognito) {
        val state = IncognitoStore.state.value
        val resolved = BranchTreeResolver.resolve(state.messages, state.activeBranchByParent)
        val entry = resolved.firstOrNull { it.message.messageId == cleanId } ?: return
        val targetId = entry.siblingMessageIds.getOrNull(targetBranchIndex) ?: return
        IncognitoStore.selectBranch(entry.parentKey, targetId)
        return
    }
    val sid = ui.selectedSessionId ?: return
    val activeMap = repository.observeActiveBranchByParent(DIRECT_HOST_ID, sid).first()
    val resolved = repository.getResolvedBranchMessages(DIRECT_HOST_ID, sid, activeMap)
    val entry = resolved.firstOrNull { it.message.messageId == cleanId } ?: return
    val targetId = entry.siblingMessageIds.getOrNull(targetBranchIndex) ?: return
    repository.switchMessageBranch(DIRECT_HOST_ID, sid, entry.siblingMessageIds, targetId)
}
