package com.dsh.core.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.dsh.core.model.FtsSearchHit
import com.dsh.core.model.INCOGNITO_HOST_ID
import kotlinx.coroutines.flow.Flow

@Dao
interface DshDao {

    @Query("SELECT * FROM sessions WHERE hostId = :hostId ORDER BY pinned DESC, updatedAt DESC")
    fun getSessionsForHost(hostId: String): Flow<List<SessionEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSessions(sessions: List<SessionEntity>)

    @Query("UPDATE sessions SET model = :model WHERE hostId = :hostId AND sessionId = :sessionId")
    suspend fun updateSessionModel(hostId: String, sessionId: String, model: String)

    @Query("UPDATE sessions SET archived = :archived WHERE hostId = :hostId AND sessionId = :sessionId")
    suspend fun updateSessionArchived(hostId: String, sessionId: String, archived: Int)

    @Query("UPDATE sessions SET pinned = 0 WHERE hostId = :hostId")
    suspend fun clearSessionsPinned(hostId: String)

    @Query("UPDATE sessions SET pinned = 1 WHERE hostId = :hostId AND sessionId IN (:ids)")
    suspend fun markSessionsPinnedChunk(hostId: String, ids: List<String>)

    /** Отметки «закреплено» по полному набору Host: чанки по [SQL_IN_CHUNK_SIZE] (лимит SQLite 999 переменных на API 26–30). */
    @Transaction
    suspend fun syncSessionsPinned(hostId: String, ids: List<String>) {
        clearSessionsPinned(hostId)
        ids.chunked(SQL_IN_CHUNK_SIZE).forEach { chunk ->
            if (chunk.isNotEmpty()) markSessionsPinnedChunk(hostId, chunk)
        }
    }

    @Query("UPDATE sessions SET archived = 0 WHERE hostId = :hostId")
    suspend fun clearSessionsArchived(hostId: String)

    @Query("UPDATE sessions SET archived = 1 WHERE hostId = :hostId AND sessionId IN (:ids)")
    suspend fun markSessionsArchivedChunk(hostId: String, ids: List<String>)

    /** Отметки «в архиве» по полному набору Host: чанки по [SQL_IN_CHUNK_SIZE] (лимит SQLite 999 переменных на API 26–30). */
    @Transaction
    suspend fun syncSessionsArchived(hostId: String, ids: List<String>) {
        clearSessionsArchived(hostId)
        ids.chunked(SQL_IN_CHUNK_SIZE).forEach { chunk ->
            if (chunk.isNotEmpty()) markSessionsArchivedChunk(hostId, chunk)
        }
    }

    @Query("UPDATE sessions SET updatedAt = :updatedAt WHERE hostId = :hostId AND sessionId = :sessionId")
    suspend fun touchSession(hostId: String, sessionId: String, updatedAt: Long)

    @Query("UPDATE sessions SET permissionPreset = :preset WHERE hostId = :hostId AND sessionId = :sessionId")
    suspend fun updateSessionPermission(hostId: String, sessionId: String, preset: String)

    @Query("UPDATE sessions SET workspacePath = :newPath WHERE hostId = :hostId AND workspacePath = :oldPath")
    suspend fun updateSessionsWorkspacePath(hostId: String, oldPath: String, newPath: String)

    @Query("SELECT * FROM app_settings WHERE id = 'default'")
    fun getAppSettings(): Flow<AppSettingsEntity?>

    @Query("SELECT * FROM app_settings WHERE id = 'default'")
    suspend fun getAppSettingsOnce(): AppSettingsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveAppSettings(settings: AppSettingsEntity)

    // Порядок — по времени: у сообщений, записанных приложением, seq=0, у ответов —
    // seq события Host; сортировка по seq поставила бы все сообщения пользователя перед ответами.
    // createdAt — общая шкала, seq лишь упорядочивает записи одной миллисекунды.
    // Запрос совместим с SQLite 3.19 (minSdk = 26, без ROW_NUMBER()) и покрыт индексом
    // index_messages_hostId_role_sessionId_createdAt_seq.
    /** Последний ответ агента в каждой сессии Host — подпись строки в меню. */
    @Query(
        "SELECT m.sessionId AS sessionId, m.contentJson AS content FROM messages m " +
            "INNER JOIN (" +
            "SELECT sessionId, MAX(createdAt) AS maxCreatedAt FROM messages " +
            "WHERE hostId = :hostId AND role = 'ASSISTANT' GROUP BY sessionId" +
            ") latest ON m.hostId = :hostId AND m.role = 'ASSISTANT' " +
            "AND m.sessionId = latest.sessionId AND m.createdAt = latest.maxCreatedAt " +
            "WHERE IFNULL(m.seq, -1) = (" +
            "SELECT MAX(IFNULL(x.seq, -1)) FROM messages x " +
            "WHERE x.hostId = :hostId AND x.role = 'ASSISTANT' " +
            "AND x.sessionId = m.sessionId AND x.createdAt = m.createdAt" +
            ") AND m.messageId = (" +
            "SELECT MAX(y.messageId) FROM messages y " +
            "WHERE y.hostId = :hostId AND y.role = 'ASSISTANT' " +
            "AND y.sessionId = m.sessionId AND y.createdAt = m.createdAt " +
            "AND IFNULL(y.seq, -1) = IFNULL(m.seq, -1)" +
            ") GROUP BY m.sessionId",
    )
    fun lastAssistantMessages(hostId: String): Flow<List<SessionPreviewRow>>

    /**
     * Последние [limit] сообщений сессии по времени (G-17): каждый кадр перечитывает список, и долгие сессии
     * перечитывали всю историю. Более раннее Host отдаёт по прокрутке (`loadOlderHistory`).
     */
    @Query(
        "SELECT * FROM (SELECT * FROM messages WHERE hostId = :hostId AND sessionId = :sessionId " +
            "ORDER BY createdAt DESC, seq DESC, messageId DESC LIMIT :limit) ORDER BY createdAt ASC, seq ASC, messageId ASC",
    )
    fun getMessages(hostId: String, sessionId: String, limit: Int = MESSAGE_WINDOW): Flow<List<MessageEntity>>

    /** Сообщения сессий, которых в кэше больше нет (сессия удалена). */
    @Query("DELETE FROM messages WHERE NOT EXISTS (SELECT 1 FROM sessions s WHERE s.hostId = messages.hostId AND s.sessionId = messages.sessionId)")
    suspend fun deleteOrphanMessages(): Int

    /** Всё, кроме последних [keep] сообщений сессии: локальный кэш, история остаётся у Host (DSH-130: tie-breaker messageId DESC). */
    @Query(
        "DELETE FROM messages WHERE hostId = :hostId AND sessionId = :sessionId AND messageId NOT IN " +
            "(SELECT messageId FROM messages WHERE hostId = :hostId AND sessionId = :sessionId ORDER BY createdAt DESC, seq DESC, messageId DESC LIMIT :keep)",
    )
    suspend fun trimSessionMessages(hostId: String, sessionId: String, keep: Int): Int

    /** Сессии, где сообщений больше [keep]. */
    @Query("SELECT hostId, sessionId FROM messages GROUP BY hostId, sessionId HAVING COUNT(*) > :keep")
    suspend fun sessionsWithMoreMessagesThan(keep: Int): List<SessionKey>

    @Query("SELECT COUNT(*) FROM messages WHERE hostId = :hostId AND sessionId = :sessionId")
    suspend fun countSessionMessages(hostId: String, sessionId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessages(messages: List<MessageEntity>)

    /** Единая транзакция вставки сообщения(й) и обновления времени сессии (OPT-27). */
    @Transaction
    suspend fun insertMessagesAndTouch(
        messages: List<MessageEntity>,
        hostId: String,
        sessionId: String,
        updatedAt: Long,
    ) {
        touchSession(hostId, sessionId, updatedAt)
        if (messages.isNotEmpty()) insertMessages(messages)
    }

    /** Пакетная вставка исторических сообщений в одной транзакции без `touchSession`. */
    @Transaction
    suspend fun insertHistoryBatch(messages: List<MessageEntity>) {
        if (messages.isEmpty()) return
        messages.chunked(200).forEach { insertMessages(it) }
    }

    // ── Папки и теги сессий (Wave 6) ─────────────────────────────────────────

    @Query("SELECT * FROM chat_folders ORDER BY sortOrder ASC, createdAt ASC")
    fun getFolders(): Flow<List<ChatFolderEntity>>

    @Query("SELECT * FROM chat_folders ORDER BY sortOrder ASC, createdAt ASC")
    suspend fun getFoldersOnce(): List<ChatFolderEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFolder(folder: ChatFolderEntity)

    @Query("DELETE FROM chat_folders WHERE id = :folderId")
    suspend fun deleteFolderById(folderId: String)

    @Query("UPDATE sessions SET folderId = NULL WHERE folderId = :folderId")
    suspend fun clearFolderFromSessions(folderId: String)

    @Transaction
    suspend fun deleteFolder(folderId: String) {
        clearFolderFromSessions(folderId)
        deleteFolderById(folderId)
    }

    @Query("UPDATE sessions SET folderId = :folderId WHERE hostId = :hostId AND sessionId = :sessionId")
    suspend fun setSessionFolder(hostId: String, sessionId: String, folderId: String?)

    @Query("UPDATE sessions SET tagsJson = :tagsJson WHERE hostId = :hostId AND sessionId = :sessionId")
    suspend fun setSessionTags(hostId: String, sessionId: String, tagsJson: String)

    @Query("UPDATE sessions SET title = :title WHERE hostId = :hostId AND sessionId = :sessionId")
    suspend fun updateSessionTitle(hostId: String, sessionId: String, title: String)

    @Query("UPDATE sessions SET pinned = :pinned WHERE hostId = :hostId AND sessionId = :sessionId")
    suspend fun updateSessionPinned(hostId: String, sessionId: String, pinned: Int)

    @Query("DELETE FROM sessions WHERE hostId = :hostId AND sessionId = :sessionId")
    suspend fun deleteSession(hostId: String, sessionId: String)

    @Query("DELETE FROM messages WHERE hostId = :hostId AND sessionId = :sessionId")
    suspend fun deleteMessagesForSession(hostId: String, sessionId: String)

    @Query("DELETE FROM bookmarks WHERE hostId = :hostId AND sessionId = :sessionId")
    suspend fun deleteBookmarksForSession(hostId: String, sessionId: String)

    @Query("DELETE FROM messages_fts WHERE hostId = :hostId AND sessionId = :sessionId")
    suspend fun deleteFtsForSession(hostId: String, sessionId: String)

    @Transaction
    suspend fun deleteSessionCascade(hostId: String, sessionId: String) {
        deleteFtsForSession(hostId, sessionId)
        deleteMessagesForSession(hostId, sessionId)
        deleteBookmarksForSession(hostId, sessionId)
        deleteSession(hostId, sessionId)
    }

    // ── Закладки (Wave 6) ────────────────────────────────────────────────────

    @Query("SELECT * FROM bookmarks ORDER BY createdAt DESC")
    fun getBookmarks(): Flow<List<BookmarkEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBookmark(bookmark: BookmarkEntity)

    @Query("DELETE FROM bookmarks WHERE hostId = :hostId AND sessionId = :sessionId AND messageId = :messageId")
    suspend fun deleteBookmark(hostId: String, sessionId: String, messageId: String)

    @Query("SELECT messageId FROM bookmarks WHERE hostId = :hostId AND sessionId = :sessionId")
    fun getBookmarkKeysForSession(hostId: String, sessionId: String): Flow<List<String>>

    @Query("SELECT EXISTS(SELECT 1 FROM bookmarks WHERE hostId = :hostId AND sessionId = :sessionId AND messageId = :messageId)")
    suspend fun isBookmarked(hostId: String, sessionId: String, messageId: String): Boolean

    // ── Ветвление сообщений (Wave 6) ─────────────────────────────────────────

    @Query("SELECT * FROM messages WHERE hostId = :hostId AND sessionId = :sessionId ORDER BY createdAt ASC, seq ASC, messageId ASC")
    suspend fun getAllSessionMessagesOnce(hostId: String, sessionId: String): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE hostId = :hostId AND sessionId = :sessionId ORDER BY createdAt ASC, seq ASC, messageId ASC")
    fun observeAllSessionMessages(hostId: String, sessionId: String): Flow<List<MessageEntity>>

    @Query("UPDATE messages SET isActiveBranch = :active WHERE hostId = :hostId AND sessionId = :sessionId AND messageId = :messageId")
    suspend fun setMessageActiveBranch(hostId: String, sessionId: String, messageId: String, active: Int)

    @Query("UPDATE messages SET isActiveBranch = 0 WHERE hostId = :hostId AND sessionId = :sessionId AND messageId IN (:siblingIds)")
    suspend fun deactivateSiblingBranchesChunk(hostId: String, sessionId: String, siblingIds: List<String>)

    @Transaction
    suspend fun switchBranch(
        hostId: String,
        sessionId: String,
        siblingIds: List<String>,
        activeMessageId: String,
    ) {
        siblingIds.chunked(SQL_IN_CHUNK_SIZE).forEach { chunk ->
            if (chunk.isNotEmpty()) deactivateSiblingBranchesChunk(hostId, sessionId, chunk)
        }
        setMessageActiveBranch(hostId, sessionId, activeMessageId, 1)
    }

    // ── FTS4 оффлайн-поиск (Wave 6) ─────────────────────────────────────────

    @Insert
    suspend fun insertFts(rows: List<MessageFtsEntity>)

    @Query("DELETE FROM messages_fts WHERE hostId = :hostId AND sessionId = :sessionId AND messageId = :messageId")
    suspend fun deleteFtsForMessage(hostId: String, sessionId: String, messageId: String)

    @Query("DELETE FROM messages_fts WHERE hostId = :hostId AND sessionId = :sessionId AND messageId IN (:messageIds)")
    suspend fun deleteFtsBatchChunk(hostId: String, sessionId: String, messageIds: List<String>)

    suspend fun deleteFtsBatch(hostId: String, sessionId: String, messageIds: List<String>) {
        messageIds.chunked(SQL_IN_CHUNK_SIZE).forEach { chunk ->
            if (chunk.isNotEmpty()) deleteFtsBatchChunk(hostId, sessionId, chunk)
        }
    }

    @Query(
        "SELECT hostId, sessionId, messageId, role, " +
            "snippet(messages_fts, '\uE000', '\uE001', '…', 4, 24) AS snippet " +
            "FROM messages_fts WHERE messages_fts MATCH :query LIMIT :limit",
    )
    suspend fun searchMessagesFts(query: String, limit: Int = 50): List<FtsSearchHit>

    @Query("SELECT COUNT(*) FROM messages_fts")
    suspend fun countFtsRows(): Int

    @Query(
        "SELECT m.* FROM messages m WHERE m.hostId != :incognitoHostId " +
            "AND m.role IN ('USER', 'ASSISTANT') " +
            "AND NOT EXISTS (SELECT 1 FROM messages_fts f WHERE f.hostId = m.hostId AND f.sessionId = m.sessionId AND f.messageId = m.messageId) " +
            "ORDER BY m.createdAt ASC, m.seq ASC, m.messageId ASC LIMIT :limit OFFSET :offset",
    )
    suspend fun listMessagesWithoutFts(
        limit: Int = 250,
        offset: Int = 0,
        incognitoHostId: String = INCOGNITO_HOST_ID,
    ): List<MessageEntity>

    /**
     * Атомарная запись сообщений и их видимого текста в FTS4.
     * Всегда удаляет старые FTS-строки до вставки (т. к. REPLACE в SQLite не вызывает AFTER DELETE триггер при recursive_triggers=OFF)
     * и строго исключает [INCOGNITO_HOST_ID].
     */
    @Transaction
    suspend fun upsertMessagesWithFts(
        messages: List<MessageEntity>,
        ftsRows: List<MessageFtsEntity>,
    ) {
        val safeMessages = messages.filter { it.hostId != INCOGNITO_HOST_ID }
        if (safeMessages.isEmpty()) return
        safeMessages.chunked(200).forEach { insertMessages(it) }
        safeMessages.groupBy { it.hostId to it.sessionId }.forEach { (key, group) ->
            deleteFtsBatch(key.first, key.second, group.map { it.messageId })
        }
        val safeFts = ftsRows.filter { it.hostId != INCOGNITO_HOST_ID && it.plainText.isNotBlank() }
        safeFts.chunked(200).forEach { insertFts(it) }
    }
    @Transaction
    suspend fun upsertMessagesWithFtsAndTouch(
        messages: List<MessageEntity>,
        ftsRows: List<MessageFtsEntity>,
        hostId: String,
        sessionId: String,
        updatedAt: Long,
    ) {
        upsertMessagesWithFts(messages, ftsRows)
        touchSession(hostId, sessionId, updatedAt)
    }
}

/** Максимум переменных в одном SQL `IN (:ids)` чанке (ниже лимита SQLite 999 на API 26–30). */
const val SQL_IN_CHUNK_SIZE = 900

/** Сессия Host. */
data class SessionKey(val hostId: String, val sessionId: String)

/** Стартовое окно сообщений сессии при открытии чата (`OPT-26`). */
const val INITIAL_MESSAGE_WINDOW = 120

/** Шаг локального расширения окна Room при прокрутке вверх (`OPT-26`). */
const val MESSAGE_WINDOW_STEP = 200

/** Сколько последних сообщений сессии читается по умолчанию в прямых запросах DAO. */
const val MESSAGE_WINDOW = 1500

/** Сколько сообщений сессии хранится локально. */
const val MESSAGE_KEEP = 3000

/** Сессия и текст её последнего ответа. */
data class SessionPreviewRow(val sessionId: String, val content: String?)
