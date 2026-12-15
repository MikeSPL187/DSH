package com.dsh

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.dsh.core.data.DshRepository
import com.dsh.core.data.HostWorkspaceInfo
import com.dsh.core.data.deleteDirectSession
import com.dsh.core.data.getBookmarks
import com.dsh.core.data.getDirectSessions
import com.dsh.core.data.getFolders
import com.dsh.core.data.removeBookmark
import com.dsh.core.data.searchOfflineMessages
import com.dsh.core.data.setDirectSessionArchived
import com.dsh.core.data.setDirectSessionPinned
import com.dsh.core.data.setSessionFolder
import com.dsh.core.data.setSessionTags
import com.dsh.core.data.upsertFolder
import com.dsh.core.data.deleteFolder
import com.dsh.core.model.ChatFolderInfo
import com.dsh.core.model.ChatMode
import com.dsh.core.model.DIRECT_HOST_ID
import com.dsh.core.model.FtsSearchHit
import com.dsh.core.model.INCOGNITO_HOST_ID
import com.dsh.core.model.SessionInfo
import com.dsh.feature.sessions.DrawerSearchHit
import com.dsh.feature.sessions.DrawerSession
import com.dsh.feature.sessions.DrawerWave6Props
import com.dsh.feature.sessions.DshDrawerState
import com.dsh.feature.sessions.HostSwitcherSheetBody
import com.dsh.feature.sessions.ProjectSheetBody
import com.dsh.feature.sessions.R as SessionsR
import com.dsh.feature.sessions.SessionDisplayItem
import com.dsh.feature.sessions.SessionSheetBody
import com.dsh.feature.sessions.WorkspaceFolder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

/** Меню: открыто ли оно, открытый лист («Проект», действия с сессией), поиск и архив. */
@Stable
class AppDrawerState {
    val drawer = DshDrawerState()
    var sheet by mutableStateOf<(@Composable ColumnScope.() -> Unit)?>(null)
    var query by mutableStateOf("")
    var showArchived by mutableStateOf(false)
}

/**
 * Меню (`#drawer`) с данными приложения: Direct-сессии и сессии текущего проекта,
 * папки, избранные закладки, оффлайн FTS4-поиск, кнопка Инкогнито и «Хамелеон».
 */
@Composable
internal fun AppDrawer(
    state: AppDrawerState,
    ui: AppUiState,
    runtimeUi: AppRuntimeUiState,
    repository: DshRepository,
    scope: CoroutineScope,
    folders: List<WorkspaceFolder>,
    hostWorkspaces: List<HostWorkspaceInfo>,
    workspaceRoot: java.io.File,
    sessions: List<SessionInfo>,
    runningIds: Set<String> = emptySet(),
    waitingIds: Set<String>,
    previews: Map<String, String>,
    hostLive: Boolean,
    defaultWorkspaceLabel: String,
    pluginsOn: Int,
    pluginsAwaitingTrust: Int,
    userName: String?,
    updateVersion: String?,
    hosts: List<com.dsh.feature.sessions.DrawerHostItem> = emptyList(),
    onSwitchHost: (String) -> Unit = {},
    onSwitchHostThen: (String, () -> Unit) -> Unit = { id, _ -> onSwitchHost(id) },
    onManageHosts: () -> Unit = {},
    onOpenHostSettings: () -> Unit = onManageHosts,
    onStopDirect: () -> Unit = {},
    accountSignedIn: Boolean = false,
    accountHasApiKey: Boolean = false,
) {
    val context = LocalContext.current
    val codingMode = ui.effectiveCodingMode

    val directSessions by remember(repository) { repository.getDirectSessions() }.collectAsState(initial = emptyList())
    val directPreviews by remember(repository) { repository.sessionPreviews(DIRECT_HOST_ID) }.collectAsState(initial = emptyMap())
    val chatFolders by remember(repository) { repository.getFolders() }.collectAsState(initial = emptyList())
    val bookmarks by remember(repository) { repository.getBookmarks() }.collectAsState(initial = emptyList())

    val currentFolder = folders.firstOrNull { it.name == runtimeUi.activeWorkspaceName } ?: folders.firstOrNull()
    val hostMetaById = remember(sessions) { sessions.associateBy { it.sessionId } }
    val directIds = remember(directSessions) { directSessions.mapTo(HashSet()) { it.sessionId } }
    val currentHostMeta by rememberUpdatedState(hostMetaById)

    var ftsHits by remember { mutableStateOf<List<FtsSearchHit>>(emptyList()) }
    var ftsLoading by remember { mutableStateOf(false) }
    LaunchedEffect(state.query) {
        val q = state.query.trim()
        if (q.isEmpty()) {
            ftsHits = emptyList()
            ftsLoading = false
            return@LaunchedEffect
        }
        ftsHits = emptyList()
        ftsLoading = true
        try {
            delay(120)
            ftsHits = repository.searchOfflineMessages(q, limit = 40)
            ftsLoading = false
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            ftsHits = emptyList()
            ftsLoading = false
        }
    }

    var remoteHits by remember { mutableStateOf<List<DrawerSearchHit>>(emptyList()) }
    var remoteLoading by remember { mutableStateOf(false) }
    LaunchedEffect(state.query, ui.activeHostId, hostLive) {
        val q = state.query.trim()
        val activeHost = ui.activeHostId
        if (q.isEmpty() || !hostLive) {
            remoteHits = emptyList()
            runtimeUi.remoteSearchResults = emptyList()
            remoteLoading = false
            return@LaunchedEffect
        }
        remoteHits = emptyList()
        runtimeUi.remoteSearchResults = emptyList()
        remoteLoading = true
        try {
            delay(180)
            val hits = repository.searchSessions(activeHost, q)
            if (ui.activeHostId != activeHost) return@LaunchedEffect
            val meta = currentHostMeta
            remoteHits = hits.map { hit ->
                DrawerSearchHit(
                    sessionId = hit.sessionId,
                    title = meta[hit.sessionId]?.title.orEmpty(),
                    snippet = hit.snippet,
                )
            }
            runtimeUi.remoteSearchResults = remoteHits.map { h ->
                h.sessionId to if (h.title.isBlank()) h.snippet else "${h.title} · ${h.snippet}"
            }
            remoteLoading = false
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            remoteHits = emptyList()
            runtimeUi.remoteSearchResults = emptyList()
            remoteLoading = false
        }
    }

    val directDrawerSessions = remember(directSessions, directPreviews, context) {
        directSessions.map { s ->
            DrawerSession(
                id = s.sessionId,
                title = s.title.ifBlank { context.getString(R.string.drawer_untitled_session) },
                time = com.dsh.feature.sessions.drawerTime(s.updatedAt),
                preview = directPreviews[s.sessionId],
                updatedAt = s.updatedAt,
                running = false,
                waiting = false,
                pinned = s.pinned,
                archived = s.archived,
                folderId = s.folderId,
                tags = s.tags,
                isDirectChat = true,
            )
        }
    }

    val hostDrawerSessions = remember(currentFolder, sessions, codingMode, hostMetaById, previews, runningIds, waitingIds, context) {
        if (codingMode && currentFolder != null) {
            val activeLabel = if (currentFolder.name == DEFAULT_WORKSPACE_DIR_NAME) defaultWorkspaceLabel else currentFolder.name
            currentFolder.sessions.map { s ->
                val full = hostMetaById[s.sessionId]
                DrawerSession(
                    id = s.sessionId,
                    title = s.title.ifBlank { context.getString(R.string.drawer_untitled_session) },
                    time = if (s.isRunning) context.getString(R.string.drawer_now) else com.dsh.feature.sessions.drawerTime(s.updatedAt),
                    preview = previews[s.sessionId],
                    updatedAt = s.updatedAt,
                    running = s.isRunning,
                    waiting = s.sessionId in waitingIds,
                    pinned = s.pinned,
                    archived = s.archived,
                    folderId = full?.folderId,
                    tags = full?.tags.orEmpty(),
                    isDirectChat = false,
                    projectName = activeLabel,
                )
            }
        } else {
            sessions.map { s ->
                val isRunning = s.sessionId in runningIds
                val wsName = projectFolderOf(s.workspacePath, workspaceRoot)
                    ?.let { if (it == DEFAULT_WORKSPACE_DIR_NAME) defaultWorkspaceLabel else it }
                    .orEmpty()
                DrawerSession(
                    id = s.sessionId,
                    title = s.title.ifBlank { context.getString(R.string.drawer_untitled_session) },
                    time = if (isRunning) context.getString(R.string.drawer_now) else com.dsh.feature.sessions.drawerTime(s.updatedAt),
                    preview = previews[s.sessionId],
                    updatedAt = s.updatedAt,
                    running = isRunning,
                    waiting = s.sessionId in waitingIds,
                    pinned = s.pinned,
                    archived = s.archived,
                    folderId = s.folderId,
                    tags = s.tags,
                    isDirectChat = false,
                    projectName = wsName,
                )
            }
        }
    }

    val drawerSessions = remember(codingMode, directDrawerSessions, hostDrawerSessions) {
        if (codingMode) {
            (hostDrawerSessions + directDrawerSessions).distinctBy { it.id }
        } else {
            (directDrawerSessions + hostDrawerSessions).distinctBy { it.id }
        }
    }

    fun go(page: ActivePage) {
        state.drawer.close()
        ui.activePage = page
    }

    fun openSessionById(sessionId: String, knownDirect: Boolean? = null) {
        onStopDirect()
        if (ui.chatMode == ChatMode.INCOGNITO) IncognitoStore.clear()
        val isDirect = knownDirect ?: (sessionId in directIds || sessionId.startsWith("direct-"))
        ui.chatMode = if (isDirect) ChatMode.DIRECT else ChatMode.AGENT
        ui.escalatedToAgent = !isDirect
        ui.selectedSessionId = sessionId
        ui.activeDirectQuote = null
        go(ActivePage.CHAT)
    }

    val projectName = currentFolder?.name?.let { if (it == DEFAULT_WORKSPACE_DIR_NAME) defaultWorkspaceLabel else it }
        ?: runtimeUi.activeWorkspaceName.ifBlank { defaultWorkspaceLabel }

    val moveWorkspaceAction: (WorkspaceFolder, Int) -> Unit = { folder, delta ->
        val index = hostWorkspaces.indexOf(hostWorkspaces.forFolder(folder.path, workspaceRoot))
        val targetIndex = index + delta
        if (hostLive && index >= 0 && delta != 0 && targetIndex in hostWorkspaces.indices) {
            val beforeId = hostWorkspaces.getOrNull(if (delta > 0) targetIndex + 1 else targetIndex)?.id
            scope.launch {
                val ok = repository.moveWorkspace(ui.activeHostId, hostWorkspaces[index].id, beforeId)
                if (!ok) {
                    android.widget.Toast.makeText(
                        context,
                        context.getString(SessionsR.string.dw_project_move_failed),
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        } else {
            android.widget.Toast.makeText(
                context,
                context.getString(SessionsR.string.dw_project_move_failed),
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
        state.sheet = null
    }
    val openProjectSettings: (WorkspaceFolder) -> Unit = { folder ->
        val title = if (folder.name == DEFAULT_WORKSPACE_DIR_NAME) defaultWorkspaceLabel else folder.name
        openProjectSettingsSheet(
            context = context, state = state, ui = ui, runtimeUi = runtimeUi, repository = repository,
            scope = scope, folder = folder, displayTitle = title, hostWorkspaces = hostWorkspaces,
            workspaceRoot = workspaceRoot, hostLive = hostLive, onMoveWorkspace = moveWorkspaceAction,
        )
    }

    val wave6Props = DrawerWave6Props(
        isCodingMode = codingMode,
        folders = chatFolders,
        selectedFolderId = ui.selectedFolderId,
        onSelectFolder = { fid ->
            ui.selectedFolderId = fid
            ui.showBookmarksInDrawer = false
        },
        onCreateFolder = { name ->
            scope.launch {
                repository.upsertFolder(
                    ChatFolderInfo(
                        id = "fld_${UUID.randomUUID().toString().take(8)}",
                        name = name,
                        sortOrder = chatFolders.size,
                    ),
                )
            }
        },
        onRenameFolder = { id, name ->
            scope.launch {
                chatFolders.firstOrNull { it.id == id }?.let { existing ->
                    repository.upsertFolder(existing.copy(name = name))
                }
            }
        },
        onDeleteFolder = { id ->
            scope.launch {
                repository.deleteFolder(id)
                if (ui.selectedFolderId == id) ui.selectedFolderId = null
            }
        },
        bookmarks = bookmarks,
        showBookmarks = ui.showBookmarksInDrawer,
        onOpenBookmarks = {
            val opening = !ui.showBookmarksInDrawer
            ui.showBookmarksInDrawer = opening
            if (opening && state.query.isNotEmpty()) {
                state.query = ""
                runtimeUi.remoteSearchResults = emptyList()
            }
        },
        onOpenBookmark = { bm ->
            val isDirect = bm.hostId == DIRECT_HOST_ID
            ui.showBookmarksInDrawer = false
            if (!isDirect && bm.hostId != ui.activeHostId && bm.hostId.isNotBlank()) {
                onSwitchHostThen(bm.hostId) {
                    ui.pendingScrollToMessageId = bm.messageId
                    openSessionById(bm.sessionId, knownDirect = false)
                }
            } else {
                ui.pendingScrollToMessageId = bm.messageId
                openSessionById(bm.sessionId, knownDirect = isDirect)
            }
        },
        onRemoveBookmark = { bm ->
            scope.launch { repository.removeBookmark(bm.hostId, bm.sessionId, bm.messageId) }
        },
        ftsHits = ftsHits,
        ftsLoading = ftsLoading || remoteLoading,
        onOpenFtsHit = { hit ->
            val isDirect = hit.hostId == DIRECT_HOST_ID
            val searchQuery = state.query.trim()
            if (!isDirect && hit.hostId != ui.activeHostId && hit.hostId.isNotBlank()) {
                onSwitchHostThen(hit.hostId) {
                    ui.chatSearchOpen = true
                    ui.chatSearchQuery = searchQuery
                    ui.pendingScrollToMessageId = hit.messageId
                    openSessionById(hit.sessionId, knownDirect = false)
                }
            } else {
                ui.chatSearchOpen = true
                ui.chatSearchQuery = searchQuery
                ui.pendingScrollToMessageId = hit.messageId
                openSessionById(hit.sessionId, knownDirect = isDirect)
            }
        },
        onNewIncognito = {
            onStopDirect()
            IncognitoStore.clear()
            ui.chatMode = ChatMode.INCOGNITO
            ui.escalatedToAgent = false
            ui.selectedSessionId = null
            ui.activeDirectQuote = null
            go(ActivePage.CHAT)
        },
        incognitoActive = ui.chatMode == ChatMode.INCOGNITO,
        onOpenFolderDetail = { folder ->
            openFolderDetailSheet(
                state = state,
                folder = folder,
                sessions = drawerSessions,
                onSelectSession = { sid -> openSessionById(sid) },
                onNewChatInFolder = {
                    onStopDirect()
                    if (ui.chatMode == ChatMode.INCOGNITO) {
                        IncognitoStore.clear()
                        ui.chatMode = ChatMode.DIRECT
                        ui.escalatedToAgent = false
                    }
                    ui.selectedFolderId = folder.id
                    ui.selectedSessionId = null
                    ui.activeDirectQuote = null
                    go(ActivePage.CHAT)
                },
                onRenameFolder = { id, name ->
                    scope.launch {
                        chatFolders.firstOrNull { it.id == id }?.let { existing ->
                            repository.upsertFolder(existing.copy(name = name))
                        }
                    }
                },
                onDeleteFolder = { id ->
                    scope.launch {
                        repository.deleteFolder(id)
                        if (ui.selectedFolderId == id) ui.selectedFolderId = null
                    }
                },
            )
        },
        onContinueWork = { go(ActivePage.CONTINUE_WORK) },
        onProjectSettings = currentFolder?.let { folder -> { openProjectSettings(folder) } },
    )

    val footerSubRes = remember(
        state.drawer.isOpen,
        ui.activePage,
        accountSignedIn,
        accountHasApiKey,
        com.dsh.feature.settings.logic.DshUserPrefs.ollamaEnabled,
        com.dsh.feature.settings.logic.DshUserPrefs.lmStudioEnabled,
        com.dsh.feature.settings.logic.DshUserPrefs.customDirectBaseUrl,
    ) {
        val hasDeepSeekVaultKey = com.dsh.feature.settings.logic.ApiKeyVault.has(DEEPSEEK_VAULT_REF)
        when {
            hasDeepSeekVaultKey || accountHasApiKey -> R.string.drawer_foot_key
            DirectProfileResolver.availableDirectModels().isNotEmpty() -> SessionsR.string.dw_foot_provider
            accountSignedIn -> SessionsR.string.dw_foot_account
            else -> R.string.drawer_foot_nokey
        }
    }

    com.dsh.feature.sessions.DshDrawerContent(
        hostLive = hostLive,
        project = projectName,
        projectLetter = projectName.take(1).uppercase(),
        onProject = {
            val selectedHostIdx = currentFolder?.let { folder ->
                hostWorkspaces.indexOf(hostWorkspaces.forFolder(folder.path, workspaceRoot))
            } ?: -1
            val isDefaultWorkspace = currentFolder?.name == DEFAULT_WORKSPACE_DIR_NAME
            state.sheet = {
                ProjectSheetBody(
                    projects = folders,
                    selectedName = currentFolder?.name.orEmpty(),
                    displayName = { name -> if (name == DEFAULT_WORKSPACE_DIR_NAME) defaultWorkspaceLabel else name },
                    onSelect = { folder -> runtimeUi.activeWorkspaceName = folder.name; state.sheet = null },
                    onAdd = {
                        state.sheet = null
                        runtimeUi.newWorkspaceName = ""
                        runtimeUi.showAddWorkspaceDialog = true
                    },
                    onRename = { folder ->
                        state.sheet = null
                        runtimeUi.renameWorkspaceFolder = folder
                        runtimeUi.renameWorkspaceName = folder.name
                    },
                    onMove = moveWorkspaceAction,
                    onDelete = { folder ->
                        state.sheet = null
                        runtimeUi.deleteWorkspaceFolder = folder
                    },
                    canRename = !isDefaultWorkspace,
                    canDelete = !isDefaultWorkspace,
                    canMoveUp = hostLive && selectedHostIdx > 0,
                    canMoveDown = hostLive && selectedHostIdx in 0 until hostWorkspaces.lastIndex,
                    onCloneRepo = if (hostLive) ({
                        state.sheet = null
                        state.drawer.close()
                        ui.filesOpenCloneTick += 1
                        ui.activePage = ActivePage.FILES
                    }) else null,
                    onProjectSettings = openProjectSettings,
                )
            }
        },
        sessions = drawerSessions,
        selectedId = ui.selectedSessionId,
        onSelect = { sessionId -> openSessionById(sessionId) },
        onSessionMenu = { item ->
            val display = currentFolder?.sessions?.firstOrNull { it.sessionId == item.id }
                ?: SessionDisplayItem(
                    sessionId = item.id,
                    title = item.title,
                    timeAgo = item.time,
                    updatedAt = item.updatedAt,
                    archived = item.archived,
                    pinned = item.pinned,
                )
            val targetHost = if (item.isDirectChat) DIRECT_HOST_ID else ui.activeHostId
            val allowFoldersAndTags = targetHost != INCOGNITO_HOST_ID
            state.sheet = {
                SessionSheetBody(
                    session = item,
                    onRename = {
                        state.sheet = null
                        runtimeUi.renameSessionTarget = display
                        runtimeUi.renameSessionTitle = display.title
                    },
                    onPin = {
                        state.sheet = null
                        scope.launch {
                            val ok = if (item.isDirectChat) {
                                repository.setDirectSessionPinned(item.id, !item.pinned)
                                true
                            } else {
                                repository.setSessionPinned(ui.activeHostId, item.id, !item.pinned)
                            }
                            if (!ok) {
                                android.widget.Toast.makeText(
                                    context,
                                    context.getString(SessionsR.string.dw_session_action_failed),
                                    android.widget.Toast.LENGTH_SHORT,
                                ).show()
                            }
                        }
                    },
                    onFork = if (!item.isDirectChat) ({
                        state.sheet = null
                        scope.launch {
                            val forked = repository.forkSession(ui.activeHostId, item.id)
                            if (forked != null) {
                                openSessionById(forked, knownDirect = false)
                            } else {
                                android.widget.Toast.makeText(context, context.getString(R.string.session_fork_failed), android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                    }) else null,
                    onArchive = {
                        state.sheet = null
                        scope.launch {
                            val ok = if (item.isDirectChat) {
                                repository.setDirectSessionArchived(item.id, !item.archived)
                                true
                            } else {
                                repository.setSessionArchived(ui.activeHostId, item.id, !item.archived)
                            }
                            if (!ok) {
                                android.widget.Toast.makeText(
                                    context,
                                    context.getString(SessionsR.string.dw_session_action_failed),
                                    android.widget.Toast.LENGTH_SHORT,
                                ).show()
                            }
                        }
                    },
                    onShare = {
                        val title = display.title.takeIf { it.isNotBlank() } ?: item.title
                        val shareHost = if (item.isDirectChat) DIRECT_HOST_ID else ui.activeHostId
                        state.sheet = { ShareSessionSheet(context, repository, shareHost, item.id, title, projectName) { state.sheet = null } }
                    },
                    folders = if (allowFoldersAndTags) chatFolders else emptyList(),
                    onAssignFolder = if (allowFoldersAndTags) ({ folderId ->
                        state.sheet = null
                        scope.launch { repository.setSessionFolder(targetHost, item.id, folderId) }
                    }) else null,
                    onEditTags = if (allowFoldersAndTags) ({ tags ->
                        state.sheet = null
                        scope.launch { repository.setSessionTags(targetHost, item.id, tags) }
                    }) else null,
                    onMoveToFolder = if (allowFoldersAndTags) ({
                        openMoveChatToFolderSheet(
                            state = state, repository = repository, scope = scope,
                            targetHost = targetHost, session = item, projectName = projectName, folders = chatFolders,
                        )
                    }) else null,
                    onDelete = if (item.isDirectChat) ({
                        state.sheet = null
                        if (ui.selectedSessionId == item.id) {
                            onStopDirect()
                            ui.selectedSessionId = null
                            ui.activeDirectQuote = null
                        }
                        scope.launch { repository.deleteDirectSession(item.id) }
                    }) else null,
                )
            }
        },
        onNew = {
            onStopDirect()
            if (ui.chatMode == ChatMode.INCOGNITO) {
                IncognitoStore.clear()
                ui.chatMode = ChatMode.DIRECT
                ui.escalatedToAgent = false
            }
            ui.selectedSessionId = null
            ui.activeDirectQuote = null
            go(ActivePage.CHAT)
        },
        query = state.query,
        onQuery = { query -> state.query = query },
        searchHits = runtimeUi.remoteSearchResults,
        pluginsOn = pluginsOn,
        pluginsAwaitingTrust = pluginsAwaitingTrust,
        automationsOn = com.dsh.feature.settings.logic.AutomationStore.items.count { it.on },
        onPlugins = { go(ActivePage.PLUGINS) },
        onAutomation = { go(ActivePage.AUTOMATION) },
        userName = userName ?: stringResource(R.string.drawer_default_user),
        footerSub = stringResource(footerSubRes),
        onSettings = { go(ActivePage.SETTINGS) },
        updateVersion = updateVersion,
        onUpdate = {
            ui.settingsInitialSection = com.dsh.feature.settings.ui.StPage.About
            go(ActivePage.SETTINGS)
        },
        archivedCount = drawerSessions.count { s ->
            s.archived && (ui.selectedFolderId == null || s.folderId == ui.selectedFolderId)
        },
        showArchived = state.showArchived,
        onToggleArchived = { state.showArchived = !state.showArchived },
        activeHost = hosts.firstOrNull { it.id == ui.activeHostId } ?: hosts.firstOrNull(),
        onHostSwitch = if (hosts.isNotEmpty()) ({
            state.sheet = {
                HostSwitcherSheetBody(
                    hosts = hosts,
                    selectedId = ui.activeHostId,
                    onSelect = { h ->
                        state.sheet = null
                        state.drawer.close()
                        if (h.id != ui.activeHostId || h.authRequired) onSwitchHost(h.id)
                    },
                    onManageHosts = {
                        state.sheet = null
                        state.drawer.close()
                        onManageHosts()
                    },
                    onOpenHostSettings = {
                        state.sheet = null
                        state.drawer.close()
                        onOpenHostSettings()
                    },
                )
            }
        }) else null,
        wave6 = wave6Props,
        remoteSearchHits = remoteHits,
    ) {
        if (ui.effectiveCodingMode) {
            // sidebar.*: место нативных плагинов внизу меню.
            com.dsh.plugin.nativehost.NativeSlot(
                slot = com.deepseek.dsh.plugin.nativesdk.slots.NativeSlot.SIDEBAR_PANEL,
                spec = kotlinx.serialization.json.JsonObject(emptyMap()),
            )
        }
    }
}
