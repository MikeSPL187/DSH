package com.dsh.core.data

import com.dsh.core.model.ChatMessage
import com.dsh.core.model.MessageBlocksCodec
import com.dsh.core.model.MessageFeedbackInfo
import com.dsh.core.model.MessageRole
import com.dsh.core.model.SessionInfo
import com.dsh.core.model.Tr
import com.dsh.core.model.parseBoundedJson
import com.dsh.core.model.resolvedBlocks
import com.dsh.core.protocol.ChangesDiffInfo
import com.dsh.core.protocol.RemoteResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Дополнительные операции сессии (`updateQueue`, `loadChangeDiff`, `loadAttachmentImage`,
 * `claudeCodeBand`, `messageFeedback`) и вспомогательные функции сериализации кэша.
 * Выделено из [DshRepository] для модульности (`< 700` строк на файл).
 */
internal suspend fun DshRepository.updateQueueImpl(
    hostId: String,
    sessionId: String,
    itemId: String,
    action: String,
    text: String? = null,
): Boolean {
    val request = buildJsonObject {
        put("sessionId", sessionId)
        put("itemId", itemId)
        put("action", buildJsonObject {
            put("kind", action)
            if (action == "edit") {
                put("content", buildJsonArray {
                    add(buildJsonObject {
                        put("type", "text")
                        put("text", text.orEmpty())
                    })
                })
            }
        })
    }
    return calls.ok(hostId, "session/updateQueue", requestOf(request))
}

internal suspend fun DshRepository.loadChangeDiffImpl(hostId: String, sessionId: String, index: Int): ChangesDiffInfo? {
    val seq = synchronized(viewedSessionLock) {
        transientBySession[SessionKey(hostId, sessionId)]?.changesSeq ?: changesSeq
    }.takeIf { it > 0L } ?: return null
    return (client.fetchChangesDiff(hostId, sessionId, seq, index) as? RemoteResult.Success)?.data
}

internal suspend fun DshRepository.loadAttachmentImageImpl(
    hostId: String,
    sessionId: String,
    attachmentId: String,
): ByteArray? {
    val request = buildJsonObject {
        put("sessionId", sessionId)
        put("attachmentId", attachmentId)
    }
    val value = calls.value(hostId, "session/attachment", requestOf(request)) as? JsonObject ?: return null
    val data = (value.takeIf { it["data"] != null } ?: value["value"] as? JsonObject ?: value).str("data")
        ?: return null
    return withContext(Dispatchers.Default) {
        runCatching { android.util.Base64.decode(data, android.util.Base64.DEFAULT) }.getOrNull()
    }
}

internal fun DshRepository.claudeCodeBandImpl(hostId: String, sessionId: String): Flow<ClaudeCodeBandSnapshot?> = flow {
    keepSubscribed { client.watchClaudeCodeBand(hostId, sessionId).collect { emit(parseBandSnapshot(it)) } }
}.flowOn(Dispatchers.Default)

internal suspend fun DshRepository.pressClaudeCodeBandImpl(
    hostId: String,
    sessionId: String,
    generation: Long,
    actionId: String,
): Result<ClaudeCodeBandSnapshot?> {
    val args = buildJsonObject {
        put("agentId", sessionId)
        put("generation", generation)
        put("actionId", actionId)
    }
    return calls.valueOrThrow(hostId, "claudeCodeMods/pressBand", args).mapCatching(::parseBandSnapshot)
}

internal suspend fun DshRepository.rateMessageImpl(
    hostId: String,
    sessionId: String,
    messageId: String,
    rating: String?,
    note: String?,
): Boolean {
    val version = listMessageFeedbackImpl(hostId, sessionId)[messageId]?.version
    val saved = try {
        if (rating != null) {
            calls.ok(hostId, "messageFeedback/put", requestOf(buildJsonObject {
                put("sessionId", sessionId)
                put("messageId", messageId)
                put("rating", rating)
                if (!note.isNullOrBlank()) put("note", note)
                if (version == null) put("ifVersion", JsonNull) else put("ifVersion", version)
            }))
        } else if (version != null) {
            calls.ok(hostId, "messageFeedback/delete", requestOf(buildJsonObject {
                put("sessionId", sessionId)
                put("messageId", messageId)
                put("ifVersion", version)
            }))
        } else true
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }
    refreshMessageFeedbackImpl(hostId, sessionId)
    return saved
}

internal suspend fun DshRepository.refreshMessageFeedbackImpl(hostId: String, sessionId: String) {
    val feedback = listMessageFeedbackImpl(hostId, sessionId)
    synchronized(viewedSessionLock) {
        stateForLocked(SessionKey(hostId, sessionId)).messageFeedback = feedback
        if (matchesViewedLocked(hostId, sessionId)) {
            _messageFeedbackFlow.value = feedback
        }
    }
}

internal suspend fun DshRepository.listMessageFeedbackImpl(
    hostId: String,
    sessionId: String,
): Map<String, MessageFeedbackInfo> {
    val request = requestOf(buildJsonObject { put("sessionId", sessionId) })
    var value = calls.value(hostId, "messageFeedback/list", request) as? JsonObject ?: return emptyMap()
    if (value["items"] == null) value = value["value"] as? JsonObject ?: value
    val items = value["items"] as? JsonArray ?: return emptyMap()
    return items.mapNotNull { item ->
        val obj = item as? JsonObject ?: return@mapNotNull null
        val messageId = obj.str("messageId") ?: return@mapNotNull null
        messageId to MessageFeedbackInfo(
            messageId = messageId,
            rating = obj.str("rating").orEmpty(),
            note = obj.str("note"),
            version = obj.str("version").orEmpty(),
        )
    }.toMap()
}

/** Большинство вызовов сессий и папок принимают аргументы в виде `{request: {...}}`. */
internal fun requestOf(request: JsonObject) = buildJsonObject { put("request", request) }

/** Служебная вставка Host (контекст для модели), а не ввод пользователя — в чате не показывается. */
internal fun isInjectedContextMessage(text: String): Boolean {
    val trimmed = text.trimStart()
    return trimmed.startsWith("Current runtime context") ||
        trimmed.startsWith("Time sampled while preparing turn") ||
        trimmed.startsWith("Browser time zone for this request:")
}

/** Сессия от Host поверх строки кэша [cached] (см. `upsertSessions`); без строки — как есть. */
internal fun SessionInfo.mergedInto(cached: SessionEntity?): SessionEntity {
    val fresh = toEntity()
    if (cached == null) return fresh.copy(title = title.ifBlank { null }?.take(MAX_SESSION_TITLE_CHARS))
    return fresh.copy(
        title = title.ifBlank { cached.title.orEmpty() }.ifBlank { null }?.take(MAX_SESSION_TITLE_CHARS),
        workspacePath = (cached.workspacePath ?: workspacePath)?.take(MAX_WORKSPACE_PATH_CHARS),
        lastSeq = cached.lastSeq,
        archived = cached.archived,
        pinned = cached.pinned,
        model = model ?: cached.model,
        permissionPreset = permissionPreset ?: cached.permissionPreset,
        folderId = folderId ?: cached.folderId,
        tagsJson = if (tags.isNotEmpty()) encodeTagsJson(tags) else cached.tagsJson,
        isDirectChat = if (isDirectChat) 1 else cached.isDirectChat,
    )
}

internal fun SessionInfo.toEntity(archived: Boolean = this.archived, pinned: Boolean = this.pinned) = SessionEntity(
    hostId = hostId,
    sessionId = sessionId,
    title = title.take(MAX_SESSION_TITLE_CHARS),
    workspacePath = workspacePath?.take(MAX_WORKSPACE_PATH_CHARS),
    status = status,
    updatedAt = updatedAt,
    lastSeq = 0L,
    archived = if (archived) 1 else 0,
    pinned = if (pinned) 1 else 0,
    model = model,
    permissionPreset = permissionPreset,
    folderId = folderId,
    tagsJson = encodeTagsJson(tags),
    isDirectChat = if (isDirectChat) 1 else 0,
)

internal fun SessionEntity.toSessionInfo(): SessionInfo = SessionInfo(
    hostId = hostId,
    sessionId = sessionId,
    title = title ?: Tr.t("Untitled session", "Сессия без названия"),
    workspacePath = workspacePath,
    status = status ?: "idle",
    updatedAt = updatedAt ?: System.currentTimeMillis(),
    archived = archived != 0,
    pinned = pinned != 0,
    model = model,
    permissionPreset = permissionPreset,
    folderId = folderId,
    tags = decodeTagsJson(tagsJson),
    isDirectChat = isDirectChat != 0,
)

internal fun decodeTagsJson(raw: String?): List<String> {
    if (raw.isNullOrBlank() || raw == "[]") return emptyList()
    return runCatching {
        val arr = hostJson.parseBoundedJson(raw) as? JsonArray ?: return@runCatching emptyList()
        arr.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.takeIf { s -> s.isNotBlank() } }
    }.getOrDefault(emptyList())
}

internal fun encodeTagsJson(tags: List<String>): String =
    buildJsonArray {
        tags.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(16)
            .forEach { add(JsonPrimitive(it.take(64))) }
    }.toString()

internal const val MAX_SESSION_TITLE_CHARS = 1024
internal const val MAX_WORKSPACE_PATH_CHARS = 4096

/**
 * Пара «своё оптимистичное сообщение + эхо Host» из кэша старых версий.
 */
internal fun isLegacyEchoPair(prev: MessageEntity, next: MessageEntity): Boolean =
    prev.role == "USER" && next.role == "USER" &&
        MessageBlocksCodec.visibleTextFromRaw(prev.contentJson, MessageRole.USER) ==
        MessageBlocksCodec.visibleTextFromRaw(next.contentJson, MessageRole.USER) &&
        kotlin.math.abs((next.createdAt ?: 0L) - (prev.createdAt ?: 0L)) < 1_500 &&
        (isLocalMessageId(prev.messageId) || isLocalMessageId(next.messageId))

private fun isLocalMessageId(id: String): Boolean = id.startsWith("msg_") || id.startsWith("local_")

/** Вывод инструмента в кэше — не больше [MAX_TOOL_BODY] символов (G-17). */
internal const val MAX_TOOL_BODY = MessageBlocksCodec.MAX_TOOL_OUTPUT_CHARS

/** Содержимое сообщения для кэша Room: типизированный JSON [MessageBlock] строго `< 512 КБ`. */
internal fun storedContent(message: ChatMessage): String =
    MessageBlocksCodec.encode(message.resolvedBlocks())
