package com.dsh.feature.sessions

import androidx.compose.runtime.Immutable
import com.dsh.core.model.BookmarkInfo
import com.dsh.core.model.ChatFolderInfo
import com.dsh.core.model.FtsSearchHit
import com.dsh.core.model.RemoteHostTransport

/** Строка сессии в меню: название, состояние, метаданные проекта и время. */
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
    val projectName: String = "",
    val messageCount: Int = 0,
    val branchCount: Int = 0,
    val interrupted: Boolean = false,
    val lastStep: String? = null,
)

/** Папка проекта в меню и её сессии. */
data class WorkspaceFolder(
    val id: String,
    val name: String,
    val path: String = "",
    val sessions: List<SessionDisplayItem> = emptyList(),
    val isExpanded: Boolean = true,
    val branch: String? = null,
    val updatedAt: Long = 0L,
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

/** Файл рабочей папки проекта для прикрепления к чату (`46-4`). */
@Immutable
data class AttachableWorkspaceFile(
    val name: String,
    val relativePath: String,
    val directoryDisplay: String,
    val sizeBytes: Long,
    val localPath: String,
    val isCode: Boolean = false,
)

/** Тип приоритетной карточки продолжения работы (`70-1`). */
enum class ContinueWorkCardKind {
    REVIEW_CHANGES,
    WAITING_APPROVAL,
    INTERRUPTED,
    LATEST_CHAT,
}

/** Данные главной карточки на экране «С возвращением» (`70-1`). */
@Immutable
data class ContinueWorkCardState(
    val kind: ContinueWorkCardKind,
    val projectName: String,
    val title: String,
    val subtitle: String,
    val timeText: String,
    val sessionId: String? = null,
    val hostId: String? = null,
    val lastStep: String? = null,
    val changedFilesCount: Int = 0,
)

/** Цель листа проверки статуса прерванной сессии (`70-3`). */
@Immutable
data class ResumeSessionState(
    val hostId: String,
    val sessionId: String,
    val title: String,
    val lastStep: String,
    val projectName: String = "",
)

/** Один принятый файл на экране результата ревью (`70-4`). */
@Immutable
data class ReviewResultFile(
    val path: String,
    val name: String,
    val dir: String,
    val added: Int,
    val deleted: Int,
)

/** Сводка принятых правок для экрана результата ревью (`70-4`). */
@Immutable
data class ReviewResultSummary(
    val projectName: String,
    val branch: String,
    val files: List<ReviewResultFile>,
    val totalAdded: Int,
    val totalDeleted: Int,
)

/**
 * Набор параметров папок, закладок, FTS4-поиска, инкогнито и маршрутов Wave 2 для [DshDrawerContent].
 * Все поля имеют значения по умолчанию для обратной совместимости.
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
    val onOpenFolderDetail: ((ChatFolderInfo) -> Unit)? = null,
    val onContinueWork: (() -> Unit)? = null,
    val onProjectSettings: (() -> Unit)? = null,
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

/** Мгновенная фильтрация файлов проекта для листа `46-4` (снимает ведущий `@`). */
fun filterAttachableFiles(
    files: List<AttachableWorkspaceFile>,
    rawQuery: String,
): List<AttachableWorkspaceFile> {
    val q = rawQuery.trim().removePrefix("@").trim().lowercase()
    if (q.isEmpty()) return files
    return files.filter { file ->
        file.name.lowercase().contains(q) || file.relativePath.lowercase().contains(q)
    }
}

/** Фильтрует закладки (`05-3`) по поисковой строке и необязательному фильтру проекта. */
fun filterBookmarks(
    bookmarks: List<BookmarkInfo>,
    query: String,
    projectFilter: String?,
    projectBySessionId: Map<String, String> = emptyMap(),
): List<BookmarkInfo> {
    val q = query.trim().lowercase()
    return bookmarks.filter { bm ->
        val projectOk = projectFilter.isNullOrBlank() ||
            projectBySessionId[bm.sessionId].equals(projectFilter, ignoreCase = true)
        val queryOk = q.isEmpty() ||
            bm.sessionTitle.lowercase().contains(q) ||
            bm.excerpt.lowercase().contains(q)
        projectOk && queryOk
    }
}

/** Эвристика для показа кода в тёмном блоке `.code` внутри карточки закладки (`05-3`). */
fun isCodeLikeExcerpt(text: String): Boolean {
    val t = text.trim()
    if (t.isEmpty()) return false
    if (t.startsWith("```") || t.startsWith("$ ") || t.startsWith("❯ ")) return true
    val codeSignals = listOf("&&", "pnpm ", "npm ", "git ", "./gradlew", "fun ", "class ", "const ", "import ", "def ", "SELECT ", "=>")
    return codeSignals.any { t.contains(it) }
}

/**
 * Чистый выбор главной карточки на экране «С возвращением» (`70-1`):
 * 1. Незакоммиченные изменения Git или ожидающее одобрение;
 * 2. Прерванная сессия из журнала запусков (`70-3`);
 * 3. Последний активный чат.
 */
fun selectContinueWorkCard(
    activeProjectName: String,
    dirtyFileCount: Int,
    waitingSession: DrawerSession?,
    interruptedTarget: ResumeSessionState?,
    latestSession: DrawerSession?,
    waitingSubtitle: String,
    reviewSubtitle: String,
    interruptedSubtitle: String,
    latestFallbackSubtitle: String,
): ContinueWorkCardState? {
    if (dirtyFileCount > 0) {
        val refSession = waitingSession ?: latestSession
        return ContinueWorkCardState(
            kind = ContinueWorkCardKind.REVIEW_CHANGES,
            projectName = activeProjectName,
            title = refSession?.title?.ifBlank { activeProjectName } ?: activeProjectName,
            subtitle = reviewSubtitle,
            timeText = refSession?.time.orEmpty(),
            sessionId = refSession?.id,
            changedFilesCount = dirtyFileCount,
        )
    }
    if (waitingSession != null) {
        return ContinueWorkCardState(
            kind = ContinueWorkCardKind.WAITING_APPROVAL,
            projectName = waitingSession.projectName.ifBlank { activeProjectName },
            title = waitingSession.title,
            subtitle = waitingSubtitle,
            timeText = waitingSession.time,
            sessionId = waitingSession.id,
        )
    }
    if (interruptedTarget != null) {
        return ContinueWorkCardState(
            kind = ContinueWorkCardKind.INTERRUPTED,
            projectName = interruptedTarget.projectName.ifBlank { activeProjectName },
            title = interruptedTarget.title,
            subtitle = interruptedSubtitle,
            timeText = "",
            sessionId = interruptedTarget.sessionId,
            hostId = interruptedTarget.hostId,
            lastStep = interruptedTarget.lastStep,
        )
    }
    if (latestSession != null) {
        return ContinueWorkCardState(
            kind = ContinueWorkCardKind.LATEST_CHAT,
            projectName = latestSession.projectName.ifBlank { activeProjectName },
            title = latestSession.title,
            subtitle = latestSession.preview?.takeIf { it.isNotBlank() } ?: latestFallbackSubtitle,
            timeText = latestSession.time,
            sessionId = latestSession.id,
        )
    }
    return null
}
