package com.dsh.core.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Таблицы локального кэша Room.
 */

@Entity(
    tableName = "sessions",
    primaryKeys = ["hostId", "sessionId"],
    indices = [
        Index(name = "index_sessions_hostId_pinned_updatedAt", value = ["hostId", "pinned", "updatedAt"]),
        Index(name = "index_sessions_hostId_folderId_updatedAt", value = ["hostId", "folderId", "updatedAt"]),
    ],
)
data class SessionEntity(
    val hostId: String,
    val sessionId: String,
    val title: String?,
    val workspacePath: String?,
    val status: String?,
    val updatedAt: Long?,
    val lastSeq: Long?,
    val archived: Int = 0,
    val pinned: Int = 0,
    val model: String? = null,
    val permissionPreset: String? = null,
    val folderId: String? = null,
    val tagsJson: String = "[]",
    val isDirectChat: Int = 0,
)

@Entity(tableName = "app_settings")
data class AppSettingsEntity(
    @PrimaryKey val id: String = "default",
    val defaultModel: String,
    val defaultReasoningLevel: String,
    val idleStopMinutes: Int,
    val keepAliveOnTask: Boolean,
    val autoBootRecovery: Boolean,
    val highRiskConfirm: Boolean,
    val showCodingView: Boolean,
    val transcriptView: String,
    val enableSoundNotice: Boolean,
    val notificationsEnabled: Boolean = true,
    val notifyOnTurnComplete: Boolean = true,
    val notifyOnError: Boolean = true,
    val remoteHostUrl: String = "",
    val remoteHostToken: String = "",
    val workspacePath: String
)

@Entity(
    tableName = "messages",
    primaryKeys = ["hostId", "sessionId", "messageId"],
    indices = [
        Index(name = "index_messages_hostId_sessionId_createdAt_seq", value = ["hostId", "sessionId", "createdAt", "seq", "messageId"]),
        Index(name = "index_messages_hostId_role_sessionId_createdAt_seq", value = ["hostId", "role", "sessionId", "createdAt", "seq", "messageId"]),
        Index(name = "index_messages_hostId_sessionId_parentMessageId_branchIndex", value = ["hostId", "sessionId", "parentMessageId", "branchIndex"]),
    ],
)
data class MessageEntity(
    val hostId: String,
    val sessionId: String,
    val messageId: String,
    val role: String?,
    val seq: Long?,
    val contentJson: String?,
    val createdAt: Long?,
    val status: String?,
    val parentMessageId: String? = null,
    val branchIndex: Int = 0,
    val isActiveBranch: Int = 1,
    val quoteJson: String? = null,
)
