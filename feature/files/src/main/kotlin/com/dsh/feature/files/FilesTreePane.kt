package com.dsh.feature.files

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshDivider
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTag
import com.dsh.core.designsystem.pressScale
import com.dsh.core.model.WorkspacePathGuard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File

internal data class RecentEntry(
    val file: File,
    val relativePath: String,
    val modified: Long,
)

private data class ChildCountKey(
    val rootPath: String,
    val relativePath: String,
    val modified: Long,
    val version: Int,
)

private data class CachedChildCount(val count: Int?)

/** Ограниченный кэш и дедупликатор подсчёта видимых элементов подкаталогов (`Semaphore(2)` с отменой неактуальных запросов). */
internal object DirChildCountLoader {
    private const val MAX_CACHE_ENTRIES = 512
    private val semaphore = Semaphore(permits = 2)
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private class InFlightEntry(val deferred: Deferred<Int?>) {
        val waiters = java.util.concurrent.atomic.AtomicInteger(0)
    }

    private val inFlightLock = Any()
    private val inFlight = HashMap<ChildCountKey, InFlightEntry>()
    private val cache = object : LinkedHashMap<ChildCountKey, CachedChildCount>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ChildCountKey, CachedChildCount>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    suspend fun load(root: File, entry: DirectoryEntry, version: Int): Int? {
        val key = ChildCountKey(root.absolutePath, entry.relativePath, entry.modified, version)
        synchronized(cache) {
            cache[key]?.let { return it.count }
        }
        val active = synchronized(inFlightLock) {
            val existing = inFlight[key]
            if (existing != null && !existing.deferred.isCancelled) {
                existing.waiters.incrementAndGet()
                existing
            } else {
                lateinit var holder: InFlightEntry
                val created = ioScope.async(start = CoroutineStart.LAZY) {
                    try {
                        val result = semaphore.withPermit {
                            countVisibleChildren(entry.file, root)
                        }
                        synchronized(cache) {
                            cache[key] = CachedChildCount(result)
                        }
                        result
                    } finally {
                        synchronized(inFlightLock) {
                            if (inFlight[key] === holder) {
                                inFlight.remove(key)
                            }
                        }
                    }
                }
                holder = InFlightEntry(created)
                holder.waiters.incrementAndGet()
                inFlight[key] = holder
                holder
            }
        }
        active.deferred.start()
        return try {
            active.deferred.await()
        } finally {
            if (active.waiters.decrementAndGet() <= 0) {
                synchronized(inFlightLock) {
                    if (active.waiters.get() <= 0 && !active.deferred.isCompleted) {
                        if (inFlight[key] === active) inFlight.remove(key)
                        active.deferred.cancel()
                    }
                }
            }
        }
    }
}

/** Предварительная карта числа Git-изменений по каждому родительскому каталогу (`O(1)` lookup, строго по `/`). */
internal fun buildDirChangeCounts(changed: Map<String, GitChange>): Map<String, Int> {
    if (changed.isEmpty()) return emptyMap()
    val counts = HashMap<String, Int>(changed.size * 2)
    for (path in changed.keys) {
        var slash = path.indexOf('/')
        while (slash > 0) {
            val dirPrefix = path.substring(0, slash)
            counts[dirPrefix] = (counts[dirPrefix] ?: 0) + 1
            slash = path.indexOf('/', slash + 1)
        }
    }
    return counts
}

/** Выбрать [limit] самых свежих файлов за один проход `O(N)` без сортировки всего дерева. */
internal fun topRecentFiles(root: File, files: List<File>, limit: Int = 4): List<RecentEntry> {
    if (limit <= 0 || files.isEmpty()) return emptyList()
    val top = ArrayList<RecentEntry>(limit + 1)
    for (f in files) {
        val modified = f.lastModified()
        if (top.size >= limit && modified <= top.last().modified) continue
        val candidate = RecentEntry(f, relPath(root, f), modified)
        var pos = top.size
        while (pos > 0 && top[pos - 1].modified < modified) {
            pos--
        }
        top.add(pos, candidate)
        if (top.size > limit) top.removeAt(limit)
    }
    return top
}

private class LoadedDirHolder(var value: DirLoadState.Loaded? = null)

/** Папка: в корне — недавние и «Все файлы», внутри — крошки пути. */
@Composable
internal fun DirView(
    root: File,
    rootLabel: String,
    path: String,
    version: Int,
    changed: Map<String, GitChange>,
    onOpen: (File) -> Unit,
    onCrumb: (String) -> Unit,
    onMore: (String) -> Unit,
    preloadedState: DirLoadState? = null,
    gitInfo: GitInfo? = null,
    onOpenSearch: (() -> Unit)? = null,
    onOpenBranchesWorktrees: (() -> Unit)? = null,
    onOpenChanges: (() -> Unit)? = null,
    onRetry: (() -> Unit)? = null,
) {
    val c = Dsh.colors
    // Удерживаем последний загруженный снимок для (root, path) без мутации MutableState в композиции,
    // чтобы уходящий во время AnimatedContent или обновляемый DirView не мигал в Loading.
    val lastLoaded = remember(root.absolutePath, path) { LoadedDirHolder() }
    if (preloadedState is DirLoadState.Loaded) {
        lastLoaded.value = preloadedState
    }
    val hasExternalState = preloadedState != null || lastLoaded.value != null
    val fallbackState by produceState<DirLoadState>(DirLoadState.Loading, root, path, version, hasExternalState) {
        if (hasExternalState) return@produceState
        value = DirLoadState.Loading
        value = withContext(Dispatchers.IO) {
            val target = WorkspacePathGuard.resolveInside(root, path, allowRoot = path.isEmpty())
            if (target == null || !target.isDirectory) {
                DirLoadState.Error
            } else {
                DirLoadState.Loaded(directoryEntries(root, target))
            }
        }
    }
    val dirState = when {
        preloadedState is DirLoadState.Loaded -> preloadedState
        preloadedState is DirLoadState.Error -> preloadedState
        lastLoaded.value != null -> lastLoaded.value!!
        preloadedState != null -> preloadedState
        else -> fallbackState
    }
    val entries = (dirState as? DirLoadState.Loaded)?.entries.orEmpty()
    val dirChangeCounts = remember(changed) { buildDirChangeCounts(changed) }
    val recent by produceState(emptyList<RecentEntry>(), root, version, path) {
        value = if (path.isEmpty()) {
            withContext(Dispatchers.IO) {
                topRecentFiles(root, walkFiles(root), limit = 4)
            }
        } else emptyList()
    }
    if (dirState is DirLoadState.Loading) {
        Box(Modifier.fillMaxSize().background(c.bg))
        return
    }
    Column(Modifier.fillMaxSize().background(c.bg)) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth().background(c.bg), contentPadding = ViewPadding) {
            if (path.isNotEmpty()) {
                item(key = "crumbs") { Crumbs(rootLabel, path, onCrumb) }
            } else {
                if (onOpenSearch != null) {
                    item(key = "search-bar") {
                        Row(
                            Modifier
                                .padding(top = 6.dp, bottom = 4.dp)
                                .fillMaxWidth()
                                .height(42.dp)
                                .clip(RoundedCornerShape(DshSpace.inputRadius))
                                .background(c.low)
                                .border(1.dp, c.line, RoundedCornerShape(DshSpace.inputRadius))
                                .clickable(role = Role.Button, onClick = onOpenSearch)
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(DshGlyphs.Search, null, tint = c.muted, modifier = Modifier.size(17.dp))
                            Text(
                                stringResource(R.string.fs_search_ph),
                                style = Dsh.type.callout,
                                color = c.muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                if (recent.isNotEmpty()) {
                    item(key = "recent-h") { Section(stringResource(R.string.fs_recent)) }
                    item(key = "recent") {
                        LazyRow(
                            Modifier.padding(bottom = 4.dp).fillMaxWidth().offset(x = 0.dp),
                            contentPadding = PaddingValues(horizontal = 0.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(recent, key = { it.file.absolutePath }) { item ->
                                RecentCard(item.file.name, item.modified, changed[item.relativePath] != null) { onOpen(item.file) }
                            }
                        }
                    }
                }
            }
            if (path.isEmpty()) {
                item(key = "all-h") {
                    Section(
                        stringResource(R.string.fs_all),
                        if (dirState is DirLoadState.Loaded) objects(entries.size) else "",
                    )
                }
            }
            if (dirState is DirLoadState.Error) {
                item(key = "error") {
                    MissingFolderView(
                        canGoRoot = path.isNotEmpty(),
                        onRetry = onRetry,
                        onRoot = { onCrumb("") },
                    )
                }
            } else if (entries.isEmpty()) {
                item(key = "empty") { Empty(stringResource(R.string.fs_empty_dir), stringResource(R.string.fs_empty_dir_hint)) }
            } else {
                itemsIndexed(entries, key = { _, entry -> entry.file.absolutePath }, contentType = { _, _ -> "file-row" }) { index, entry ->
                    val childCount by produceState<Int?>(null, entry, version) {
                        if (entry.directory) value = DirChildCountLoader.load(root, entry, version)
                    }
                    val changedCount = dirChangeCounts[entry.relativePath] ?: 0
                    val meta = if (entry.directory) {
                        listOfNotNull(
                            childCount?.let { objects(it) },
                            changedCount.takeIf { it > 0 }?.let { stringResource(R.string.fs_changed_in, it) },
                        ).joinToString(" · ")
                    } else {
                        val context = LocalContext.current
                        "${android.text.format.Formatter.formatShortFileSize(context, entry.size)} · ${relativeTime(entry.modified)}"
                    }
                    DirectoryRowFrame(first = index == 0, last = index == entries.lastIndex) {
                        FileRow(
                            name = entry.file.name,
                            meta = meta,
                            dir = entry.directory,
                            first = index == 0,
                            change = changed[entry.relativePath],
                            onClick = { onOpen(entry.file) },
                            onMore = { onMore(entry.relativePath) },
                        )
                    }
                }
            }
            if (gitInfo == null || onOpenBranchesWorktrees == null) {
                item(key = "nav") { Spacer(Modifier.navigationBarsPadding()) }
            }
        }
        if (gitInfo != null && onOpenBranchesWorktrees != null) {
            DshDivider()
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(c.bg)
                    .navigationBarsPadding()
                    .padding(horizontal = DshSpace.screenMargin, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    Modifier
                        .weight(1f)
                        .height(40.dp)
                        .clip(RoundedCornerShape(DshSpace.chipRadius))
                        .background(c.low)
                        .clickable(role = Role.Button, onClick = onOpenBranchesWorktrees)
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(DshGlyphs.Git, null, tint = c.accent, modifier = Modifier.size(16.dp))
                    Text(
                        gitInfo.branch.ifEmpty { "HEAD" },
                        style = Dsh.type.callout.copy(fontWeight = FontWeight.Medium),
                        color = c.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Icon(DshGlyphs.Right, null, tint = c.muted, modifier = Modifier.size(15.dp))
                }
                if (gitInfo.changes.isNotEmpty() && onOpenChanges != null) {
                    val hasConflict = gitInfo.changes.any { it.conflicted }
                    val changesLabel = stringResource(R.string.fs_tab_changes)
                    Box(
                        Modifier
                            .heightIn(min = 40.dp)
                            .clip(RoundedCornerShape(DshSpace.chipRadius))
                            .clickable(
                                role = Role.Button,
                                onClickLabel = "$changesLabel (${gitInfo.changes.size})",
                                onClick = onOpenChanges,
                            )
                            .padding(horizontal = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        DshTag(
                            text = "${gitInfo.changes.size}",
                            bg = if (hasConflict) c.redSoft else c.blueSoft,
                            ink = if (hasConflict) c.danger else c.accent,
                        )
                    }
                }
            }
        }
    }
}

/** Экран ошибки недоступной папки `43-4` в Дизайн-системе 2.0. */
@Composable
private fun MissingFolderView(canGoRoot: Boolean, onRetry: (() -> Unit)?, onRoot: () -> Unit) {
    val c = Dsh.colors
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        DshCircleBadge(size = 42.dp, bg = c.blueSoft, ink = c.accent) {
            Icon(DshGlyphs.Folder, null, modifier = Modifier.size(21.dp))
        }
        Text(stringResource(R.string.fs_folder_unavailable), style = Dsh.type.itemTitle, color = c.ink)
        Text(stringResource(R.string.fs_folder_unavailable_hint), style = Dsh.type.callout, color = c.soft)
        Spacer(Modifier.height(4.dp))
        if (onRetry != null) {
            DshButton(text = stringResource(R.string.fs_retry), onClick = onRetry, kind = DshButtonKind.Primary, modifier = Modifier.fillMaxWidth())
        }
        if (canGoRoot) {
            DshButton(text = stringResource(R.string.fs_to_root), onClick = onRoot, kind = DshButtonKind.Ghost, modifier = Modifier.fillMaxWidth())
        }
    }
}

/** Плоская обёртка ленивой строки списка файлов 2.0 (верхний/нижний `1dp line` на краях списка). */
@Composable
internal fun DirectoryRowFrame(first: Boolean, last: Boolean, content: @Composable () -> Unit) {
    val c = Dsh.colors
    Column(Modifier.fillMaxWidth().background(c.bg)) {
        if (first) Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        content()
        if (last) Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
    }
}

/** `.crumbs`: путь от корня, последний — жирнее. */
@Composable
private fun Crumbs(rootName: String, path: String, onCrumb: (String) -> Unit) {
    val c = Dsh.colors
    val parts = path.split('/').filter { it.isNotEmpty() }
    val scroll = rememberScrollState()
    LaunchedEffect(path) { scroll.scrollTo(scroll.maxValue) }
    Row(
        Modifier.padding(bottom = 10.dp).fillMaxWidth().horizontalScroll(scroll),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        val all = listOf("" to rootName) + parts.mapIndexed { i, p -> parts.take(i + 1).joinToString("/") to p }
        all.forEachIndexed { i, (p, label) ->
            val last = i == all.lastIndex
            if (i > 0) Icon(DshGlyphs.Right, null, tint = c.muted, modifier = Modifier.size(15.dp))
            Box(
                Modifier.height(40.dp).widthIn(min = 40.dp).clip(RoundedCornerShape(DshSpace.chipRadius))
                    .clickable(enabled = !last, role = Role.Button) { onCrumb(p) }
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.5.sp, fontWeight = if (last) FontWeight.SemiBold else FontWeight.Normal),
                    color = if (last) c.ink else c.soft,
                    maxLines = 1,
                )
            }
        }
    }
}

/** `.rc`: карточка недавнего файла 168 dp. */
@Composable
private fun RecentCard(name: String, modified: Long, changed: Boolean, onClick: () -> Unit) {
    val c = Dsh.colors
    val interaction = remember { MutableInteractionSource() }
    Column(
        Modifier
            .width(168.dp)
            .pressScale(interaction, 0.97f)
            .clip(RoundedCornerShape(DshSpace.cardRadius))
            .background(c.low)
            .clickable(interaction, ripple(), role = Role.Button, onClick = onClick)
            .padding(12.dp),
    ) {
        FileTile(name, false)
        Text(
            name,
            style = Mono.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium),
            color = c.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 10.dp),
        )
        Text(
            relativeTime(modified),
            style = Dsh.type.caption,
            color = if (changed) c.accent else c.muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}
