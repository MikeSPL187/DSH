package com.dsh.core.data

import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.FtsOptions
import androidx.room.Index

@Entity(
    tableName = "bookmarks",
    primaryKeys = ["hostId", "sessionId", "messageId"],
    indices = [
        Index(name = "index_bookmarks_createdAt", value = ["createdAt"]),
    ],
)
data class BookmarkEntity(
    val hostId: String,
    val sessionId: String,
    val messageId: String,
    val sessionTitle: String,
    val excerpt: String,
    val role: String,
    val createdAt: Long,
)

@Entity(
    tableName = "chat_folders",
    primaryKeys = ["id"],
)
data class ChatFolderEntity(
    val id: String,
    val name: String,
    val colorHex: String = "",
    val iconName: String = "folder",
    val sortOrder: Int = 0,
    val createdAt: Long,
)

@Fts4(
    tokenizer = FtsOptions.TOKENIZER_UNICODE61,
    notIndexed = ["hostId", "sessionId", "messageId", "role"],
)
@Entity(tableName = "messages_fts")
data class MessageFtsEntity(
    val hostId: String,
    val sessionId: String,
    val messageId: String,
    val role: String,
    val plainText: String,
)
