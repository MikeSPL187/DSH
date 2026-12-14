package com.dsh.feature.sessions

import androidx.compose.runtime.Immutable
import com.dsh.core.model.BookmarkInfo
import com.dsh.core.model.ChatFolderInfo
import com.dsh.core.model.FtsSearchHit
import com.dsh.core.model.RemoteHostTransport

/** Строка сессии в меню: название, состояние и время. */
data class DrawerSession(
    val id: String,
    val title: String,
    val time: String,
    val updatedAt: Long,
    val running: Boolean = false,
    val waiting: Boolean = false,
    val pinned: Boolean = false,
    val archived: Boolean = false,
    /** Первая строка последнего ответа агента. */
    val preview: String? = null,
    val folderId: String? = null,
    val tags: List<String> = emptyList(),
    val isDirectChat: Boolean = false,
)

/** Папка проекта в меню и её сессии. */
data class WorkspaceFolder(
    val id: String,
    val name: String,
    val path: String = "",
    val sessions: List<SessionDisplayItem> = emptyList(),
    val isExpanded: Boolean = true,
)

/** Сессия Host в списке проекта. */
data class SessionDisplayItem(
    val sessionId: String,
    val title: String,
    val timeAgo: String,
    val isActiveDot: Boolean = false,
    val isRunning: Boolean = false,
    val hasUnread: Boolean = false,
    val updatedAt: Long = 0L,
    val archived: Boolean = false,
    val pinned: Boolean = false,
)

/** Описание хоста для переключателя «Телефон ⇄ Удалённый ПК / Облако / SSH» в меню. */
data class DrawerHostItem(
    val id: String,
    val name: String,
    val transport: RemoteHostTransport? = null,
    val subtitle: String = "",
    val online: Boolean = false,
    val authRequired: Boolean = false,
)

/** Структурированный результат удалённого поиска по сессиям (`session/search`). */
@Immutable
data class DrawerSearchHit(
    val sessionId: String,
    val title: String,
    val snippet: String,
)

/**
 * Набор Wave 6 параметров для [DshDrawerContent] (папки чатов, избранное, оффлайн FTS4-поиск,
 * инкогнито и режим «Хамелеон» [isCodingMode]). Все поля имеют значения по умолчанию.
 */
@Immutable
data class DrawerWave6Props(
    val isCodingMode: Boolean = true,
    val folders: List<ChatFolderInfo> = emptyList(),
    val selectedFolderId: String? = null,
    val onSelectFolder: (String?) -> Unit = {},
    val onCreateFolder: (String) -> Unit = {},
    val onRenameFolder: (id: String, name: String) -> Unit = { _, _ -> },
    val onDeleteFolder: (id: String) -> Unit = {},
    val bookmarks: List<BookmarkInfo> = emptyList(),
    val showBookmarks: Boolean = false,
    val onOpenBookmarks: () -> Unit = {},
    val onOpenBookmark: (BookmarkInfo) -> Unit = {},
    val onRemoveBookmark: (BookmarkInfo) -> Unit = {},
    val ftsHits: List<FtsSearchHit> = emptyList(),
    val ftsLoading: Boolean = false,
    val onOpenFtsHit: (FtsSearchHit) -> Unit = {},
    val onNewIncognito: (() -> Unit)? = null,
    val incognitoActive: Boolean = false,
)

/** Фильтрует список сессий дровера по выбранной папке [folderId]. */
internal fun filterDrawerSessionsByFolder(
    sessions: List<DrawerSession>,
    folderId: String?,
): List<DrawerSession> {
    if (folderId.isNullOrBlank()) return sessions
    return sessions.filter { it.folderId == folderId }
}

/** Локальный поиск по названию и тегам сессии (поддерживает префикс `#`). */
internal fun matchesDrawerSearchQuery(
    session: DrawerSession,
    query: String,
): Boolean {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return true
    if (session.title.lowercase().contains(q)) return true
    val tagQuery = q.removePrefix("#")
    return tagQuery.isNotEmpty() && session.tags.any { tag ->
        tag.trimStart('#').lowercase().contains(tagQuery)
    }
}

/** Разбирает и нормализует список тегов через запятую, удаляя ведущие `#` и дубли. */
internal fun normalizeSessionTags(raw: String): List<String> =
    raw.split(',')
        .map { it.trim().trimStart('#').trim() }
        .filter { it.isNotEmpty() }
        .distinct()
