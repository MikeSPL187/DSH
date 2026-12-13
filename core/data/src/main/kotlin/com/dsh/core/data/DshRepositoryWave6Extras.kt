package com.dsh.core.data

import com.dsh.core.model.BookmarkInfo
import com.dsh.core.model.BranchResolvedMessage
import com.dsh.core.model.BranchTreeResolver
import com.dsh.core.model.ChatFolderInfo
import com.dsh.core.model.ChatMessage
import com.dsh.core.model.DIRECT_HOST_ID
import com.dsh.core.model.FtsQuerySanitizer
import com.dsh.core.model.FtsSearchHit
import com.dsh.core.model.INCOGNITO_HOST_ID
import com.dsh.core.model.MessageBlocksCodec
import com.dsh.core.model.MessageRole
import com.dsh.core.model.SessionInfo
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Операции Wave 6 на [DshRepository]: Direct-сессии (`direct-local`), ветвление сообщений,
 * закладки («Избранное»), папки/теги и оффлайн FTS4-поиск с фоновым backfill.
 * Режим Инкогнито ([INCOGNITO_HOST_ID]) строго исключён из любой записи в БД и FTS4.
 */
fun DshRepository.getDirectSessions(): Flow<List<SessionInfo>> =
    getSessions(DIRECT_HOST_ID)

suspend fun DshRepository.upsertDirectSession(session: SessionInfo) = withContext(Dispatchers.IO) {
    if (session.hostId == INCOGNITO_HOST_ID) return@withContext
    val normalized = session.copy(
        hostId = DIRECT_HOST_ID,
        isDirectChat = true,
    )
    dao.insertSessions(listOf(normalized.toEntity()))
}

suspend fun DshRepository.deleteDirectSession(sessionId: String) = withContext(Dispatchers.IO) {
    dao.deleteSessionCascade(DIRECT_HOST_ID, sessionId)
}

suspend fun DshRepository.renameDirectSession(sessionId: String, title: String) = withContext(Dispatchers.IO) {
    val clean = title.trim().take(200)
    if (clean.isNotEmpty()) dao.updateSessionTitle(DIRECT_HOST_ID, sessionId, clean)
}

suspend fun DshRepository.setDirectSessionPinned(sessionId: String, pinned: Boolean) = withContext(Dispatchers.IO) {
    dao.updateSessionPinned(DIRECT_HOST_ID, sessionId, if (pinned) 1 else 0)
}

suspend fun DshRepository.setDirectSessionArchived(sessionId: String, archived: Boolean) = withContext(Dispatchers.IO) {
    dao.updateSessionArchived(DIRECT_HOST_ID, sessionId, if (archived) 1 else 0)
}

suspend fun DshRepository.saveDirectMessages(messages: List<ChatMessage>) = withContext(Dispatchers.IO) {
    val safe = messages.filter { it.hostId != INCOGNITO_HOST_ID }
    if (safe.isEmpty()) return@withContext
    val entities = safe.map { it.toEntity(isActiveBranch = 1) }
    val ftsRows = entities.mapNotNull { it.toFtsEntityOrNull() }
    val last = safe.last()
    dao.upsertMessagesWithFtsAndTouch(entities, ftsRows, last.hostId, last.sessionId, System.currentTimeMillis())
}

/**
 * Единый однопроходный поток разрешённой ветки DIRECT-сессии на `Dispatchers.Default` (`OPT-28`, `AG-OPT-06`):
 * заменяет 3 наблюдателя и 3 повторных чтения Room в `ChatRouteWave6`.
 */
fun DshRepository.observeResolvedBranchMessages(
    hostId: String,
    sessionId: String,
): Flow<List<BranchResolvedMessage>> =
    dao.observeAllSessionMessages(hostId, sessionId).map { entities ->
        resolveBranchEntitiesImpl(entities)
    }.flowOn(Dispatchers.Default)

/** Однопроходный снимок всех сообщений и активной ветки для отправки/регенерации в DIRECT (`OPT-28`). */
suspend fun DshRepository.getDirectHistorySnapshotOnce(
    hostId: String,
    sessionId: String,
): Pair<List<ChatMessage>, List<BranchResolvedMessage>> = withContext(Dispatchers.IO) {
    val entities = dao.getAllSessionMessagesOnce(hostId, sessionId)
    val messages = entities.map { entity ->
        val reqId = messageRequestIds.get(Triple(entity.hostId, entity.sessionId, entity.messageId))
        decodeEntityCached(entity, reqId)
    }
    val resolved = resolveBranchFromDecoded(entities, messages)
    messages to resolved
}

internal fun DshRepository.resolveBranchEntitiesImpl(entities: List<MessageEntity>): List<BranchResolvedMessage> {
    if (entities.isEmpty()) return emptyList()
    val messages = entities.map { entity ->
        val reqId = messageRequestIds.get(Triple(entity.hostId, entity.sessionId, entity.messageId))
        decodeEntityCached(entity, reqId)
    }
    return resolveBranchFromDecoded(entities, messages)
}

private fun resolveBranchFromDecoded(
    entities: List<MessageEntity>,
    messages: List<ChatMessage>,
): List<BranchResolvedMessage> {
    val parentById = BranchTreeResolver.effectiveParentMap(messages)
    val activeByParent = LinkedHashMap<String, String>()
    val activeIds = HashSet<String>(entities.size * 2)
    for (entity in entities) {
        if (entity.isActiveBranch != 0) {
            activeIds.add(entity.messageId)
            val parentKey = BranchTreeResolver.parentKeyFor(parentById[entity.messageId] ?: entity.parentMessageId)
            activeByParent[parentKey] = entity.messageId
        }
    }
    return BranchTreeResolver.resolve(
        messages = messages,
        activeBranchByParent = activeByParent,
        activeIds = activeIds,
    )
}

fun DshRepository.observeActiveBranchByParent(
    hostId: String,
    sessionId: String,
): Flow<Map<String, String>> =
    dao.observeAllSessionMessages(hostId, sessionId).map { entities ->
        val chatMessages = entities.map { decodeEntityCached(it, retryId = null) }
        val parentById = BranchTreeResolver.effectiveParentMap(chatMessages)
        val map = LinkedHashMap<String, String>()
        for (entity in entities) {
            if (entity.isActiveBranch != 0) {
                val parentKey = BranchTreeResolver.parentKeyFor(parentById[entity.messageId] ?: entity.parentMessageId)
                map[parentKey] = entity.messageId
            }
        }
        map
    }.flowOn(Dispatchers.Default)

/** Все сообщения сессии без фильтрации по активной ветке (для ветвления и вычисления seq). */
suspend fun DshRepository.getAllSessionMessagesOnce(
    hostId: String,
    sessionId: String,
): List<ChatMessage> = withContext(Dispatchers.IO) {
    dao.getAllSessionMessagesOnce(hostId, sessionId).map { entity ->
        val reqId = messageRequestIds.get(Triple(entity.hostId, entity.sessionId, entity.messageId))
        decodeEntityCached(entity, reqId)
    }
}

suspend fun DshRepository.getResolvedBranchMessages(
    hostId: String,
    sessionId: String,
    activeBranchByParent: Map<String, String> = emptyMap(),
): List<BranchResolvedMessage> = withContext(Dispatchers.IO) {
    val entities = dao.getAllSessionMessagesOnce(hostId, sessionId)
    val messages = entities.map { entity ->
        val reqId = messageRequestIds.get(Triple(entity.hostId, entity.sessionId, entity.messageId))
        decodeEntityCached(entity, reqId)
    }
    val activeIds = entities.asSequence()
        .filter { it.isActiveBranch != 0 }
        .map { it.messageId }
        .toHashSet()
    BranchTreeResolver.resolve(
        messages = messages,
        activeBranchByParent = activeBranchByParent,
        activeIds = activeIds,
    )
}

suspend fun DshRepository.switchMessageBranch(
    hostId: String,
    sessionId: String,
    siblingIds: List<String>,
    activeMessageId: String,
) = withContext(Dispatchers.IO) {
    if (hostId == INCOGNITO_HOST_ID || siblingIds.isEmpty()) return@withContext
    dao.switchBranch(hostId, sessionId, siblingIds, activeMessageId)
}

suspend fun DshRepository.createBranchMessage(
    message: ChatMessage,
    previousSiblingIds: List<String> = emptyList(),
) = withContext(Dispatchers.IO) {
    if (message.hostId == INCOGNITO_HOST_ID) return@withContext
    val entity = message.toEntity(isActiveBranch = 1)
    val fts = entity.toFtsEntityOrNull()
    dao.upsertMessagesWithFts(listOf(entity), listOfNotNull(fts))
    val others = previousSiblingIds.filter { it != message.messageId }
    if (others.isNotEmpty()) {
        dao.switchBranch(message.hostId, message.sessionId, others + message.messageId, message.messageId)
    }
    dao.touchSession(message.hostId, message.sessionId, System.currentTimeMillis())
}

fun DshRepository.getBookmarks(): Flow<List<BookmarkInfo>> =
    dao.getBookmarks().map { rows ->
        rows.map { row ->
            BookmarkInfo(
                hostId = row.hostId,
                sessionId = row.sessionId,
                messageId = row.messageId,
                sessionTitle = row.sessionTitle,
                excerpt = row.excerpt,
                role = row.role,
                createdAt = row.createdAt,
            )
        }
    }

fun DshRepository.observeSessionBookmarkIds(hostId: String, sessionId: String): Flow<Set<String>> =
    dao.getBookmarkKeysForSession(hostId, sessionId).map { it.toHashSet() }

suspend fun DshRepository.toggleBookmark(
    hostId: String,
    sessionId: String,
    messageId: String,
    sessionTitle: String,
    excerpt: String,
    role: String,
): Boolean = withContext(Dispatchers.IO) {
    if (hostId == INCOGNITO_HOST_ID) return@withContext false
    if (dao.isBookmarked(hostId, sessionId, messageId)) {
        dao.deleteBookmark(hostId, sessionId, messageId)
        false
    } else {
        dao.upsertBookmark(
            BookmarkEntity(
                hostId = hostId,
                sessionId = sessionId,
                messageId = messageId,
                sessionTitle = sessionTitle.take(200),
                excerpt = excerpt.trim().take(360),
                role = role,
                createdAt = System.currentTimeMillis(),
            ),
        )
        true
    }
}

suspend fun DshRepository.removeBookmark(hostId: String, sessionId: String, messageId: String) =
    withContext(Dispatchers.IO) {
        dao.deleteBookmark(hostId, sessionId, messageId)
    }

fun DshRepository.getFolders(): Flow<List<ChatFolderInfo>> =
    dao.getFolders().map { rows ->
        rows.map { row ->
            ChatFolderInfo(
                id = row.id,
                name = row.name,
                colorHex = row.colorHex,
                iconName = row.iconName,
                sortOrder = row.sortOrder,
                createdAt = row.createdAt,
            )
        }
    }

suspend fun DshRepository.upsertFolder(folder: ChatFolderInfo) = withContext(Dispatchers.IO) {
    val cleanName = folder.name.trim().take(80)
    if (cleanName.isEmpty()) return@withContext
    dao.upsertFolder(
        ChatFolderEntity(
            id = folder.id,
            name = cleanName,
            colorHex = folder.colorHex.take(16),
            iconName = folder.iconName.take(32),
            sortOrder = folder.sortOrder,
            createdAt = if (folder.createdAt > 0L) folder.createdAt else System.currentTimeMillis(),
        ),
    )
}

suspend fun DshRepository.deleteFolder(folderId: String) = withContext(Dispatchers.IO) {
    dao.deleteFolder(folderId)
}

suspend fun DshRepository.setSessionFolder(hostId: String, sessionId: String, folderId: String?) =
    withContext(Dispatchers.IO) {
        if (hostId == INCOGNITO_HOST_ID) return@withContext
        dao.setSessionFolder(hostId, sessionId, folderId)
    }

suspend fun DshRepository.setSessionTags(hostId: String, sessionId: String, tags: List<String>) =
    withContext(Dispatchers.IO) {
        if (hostId == INCOGNITO_HOST_ID) return@withContext
        dao.setSessionTags(hostId, sessionId, encodeTagsJson(tags))
    }

suspend fun DshRepository.searchOfflineMessages(rawQuery: String, limit: Int = 50): List<FtsSearchHit> =
    withContext(Dispatchers.IO) {
        val sanitized = FtsQuerySanitizer.sanitize(rawQuery) ?: return@withContext emptyList()
        runSuspendCatching {
            dao.searchMessagesFts(sanitized, limit.coerceIn(1, 200))
                .filter { it.hostId != INCOGNITO_HOST_ID }
        }.getOrDefault(emptyList())
    }

suspend fun DshRepository.backfillFtsIfNeeded(): Int = withContext(Dispatchers.IO) {
    var totalIndexed = 0
    var offset = 0
    repeat(MAX_BACKFILL_BATCHES) {
        val batch = dao.listMessagesWithoutFts(limit = BACKFILL_BATCH_SIZE, offset = offset)
        if (batch.isEmpty()) return@withContext totalIndexed
        val ftsRows = ArrayList<MessageFtsEntity>(batch.size)
        var skipped = 0
        for (entity in batch) {
            val fts = entity.toFtsEntityOrNull()
            if (fts != null) {
                ftsRows.add(fts)
            } else {
                skipped++
            }
        }
        if (ftsRows.isNotEmpty()) {
            dao.insertFts(ftsRows)
            totalIndexed += ftsRows.size
        }
        offset += skipped
    }
    totalIndexed
}

internal suspend fun indexFtsBestEffort(dao: DshDao, entities: List<MessageEntity>) {
    val nonIncognito = entities.filter { it.hostId != INCOGNITO_HOST_ID }
    if (nonIncognito.isEmpty()) return
    runSuspendCatching {
        nonIncognito.groupBy { it.hostId to it.sessionId }.forEach { (key, group) ->
            dao.deleteFtsBatch(key.first, key.second, group.map { it.messageId })
        }
        val ftsRows = nonIncognito.mapNotNull { it.toFtsEntityOrNull() }
        if (ftsRows.isNotEmpty()) {
            ftsRows.chunked(200).forEach { dao.insertFts(it) }
        }
    }
}

internal fun ChatMessage.toEntity(isActiveBranch: Int = 1): MessageEntity = MessageEntity(
    hostId = hostId,
    sessionId = sessionId,
    messageId = messageId,
    role = role.name,
    seq = seq,
    contentJson = storedContent(this),
    createdAt = createdAt,
    status = if (failed) "failed" else "done",
    parentMessageId = parentMessageId,
    branchIndex = branchIndex,
    isActiveBranch = isActiveBranch,
    quoteJson = quoteJson,
)

internal fun MessageEntity.toChatMessage(retryId: String?): ChatMessage {
    val parsedRole = runCatching { MessageRole.valueOf(role ?: "USER") }.getOrDefault(MessageRole.USER)
    val blocks = MessageBlocksCodec.decode(contentJson, parsedRole)
    val visible = MessageBlocksCodec.visibleText(blocks)
    return ChatMessage(
        hostId = hostId,
        sessionId = sessionId,
        messageId = messageId,
        role = parsedRole,
        content = visible,
        seq = seq ?: 0L,
        createdAt = createdAt ?: System.currentTimeMillis(),
        retryMessageId = retryId,
        blocks = blocks,
        parentMessageId = parentMessageId,
        branchIndex = branchIndex,
        quoteJson = quoteJson,
    )
}

internal fun MessageEntity.toFtsEntityOrNull(): MessageFtsEntity? {
    if (hostId == INCOGNITO_HOST_ID) return null
    val parsedRole = runCatching { MessageRole.valueOf(role ?: return null) }.getOrNull() ?: return null
    if (parsedRole != MessageRole.USER && parsedRole != MessageRole.ASSISTANT) return null
    val visible = MessageBlocksCodec.visibleTextFromRaw(contentJson, parsedRole).trim()
    if (visible.isEmpty()) return null
    return MessageFtsEntity(
        hostId = hostId,
        sessionId = sessionId,
        messageId = messageId,
        role = parsedRole.name,
        plainText = visible.take(MAX_FTS_TEXT_CHARS),
    )
}

private const val MAX_FTS_TEXT_CHARS = 64 * 1024
private const val BACKFILL_BATCH_SIZE = 250
private const val MAX_BACKFILL_BATCHES = 200
