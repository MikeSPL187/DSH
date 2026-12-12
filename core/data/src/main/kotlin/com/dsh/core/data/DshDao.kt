package com.dsh.core.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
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

    /** Всё, кроме последних [keep] сообщений сессии: локальный кэш, история остаётся у Host. */
    @Query(
        "DELETE FROM messages WHERE hostId = :hostId AND sessionId = :sessionId AND messageId NOT IN " +
            "(SELECT messageId FROM messages WHERE hostId = :hostId AND sessionId = :sessionId ORDER BY createdAt DESC, seq DESC LIMIT :keep)",
    )
    suspend fun trimSessionMessages(hostId: String, sessionId: String, keep: Int): Int

    /** Сессии, где сообщений больше [keep]. */
    @Query("SELECT hostId, sessionId FROM messages GROUP BY hostId, sessionId HAVING COUNT(*) > :keep")
    suspend fun sessionsWithMoreMessagesThan(keep: Int): List<SessionKey>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessages(messages: List<MessageEntity>)

    /** Пакетная вставка исторических сообщений в одной транзакции без `touchSession`. */
    @Transaction
    suspend fun insertHistoryBatch(messages: List<MessageEntity>) {
        if (messages.isEmpty()) return
        messages.chunked(200).forEach { insertMessages(it) }
    }
}

/** Максимум переменных в одном SQL `IN (:ids)` чанке (ниже лимита SQLite 999 на API 26–30). */
const val SQL_IN_CHUNK_SIZE = 900

/** Сессия Host. */
data class SessionKey(val hostId: String, val sessionId: String)

/** Сколько последних сообщений сессии читается в чат. */
const val MESSAGE_WINDOW = 1500

/** Сколько сообщений сессии хранится локально. */
const val MESSAGE_KEEP = 3000

/** Сессия и текст её последнего ответа. */
data class SessionPreviewRow(val sessionId: String, val content: String?)
