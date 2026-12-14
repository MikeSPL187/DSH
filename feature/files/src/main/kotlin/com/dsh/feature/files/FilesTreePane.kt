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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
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
    LazyColumn(Modifier.fillMaxSize().background(c.bg), contentPadding = ViewPadding) {
        if (path.isNotEmpty()) {
            item(key = "crumbs") { Crumbs(rootLabel, path, onCrumb) }
        } else if (recent.isNotEmpty()) {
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
        if (path.isEmpty()) {
            item(key = "all-h") {
                Section(
                    stringResource(R.string.fs_all),
                    if (dirState is DirLoadState.Loaded) objects(entries.size) else "",
                )
            }
        }
        if (dirState is DirLoadState.Error) {
            item(key = "error") { Empty(stringResource(R.string.fe_unreadable)) }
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
        item(key = "nav") { Spacer(Modifier.navigationBarsPadding()) }
    }
}

/** One lazy row of the continuous directory card; only its outer ends are rounded. */
@Composable
internal fun DirectoryRowFrame(first: Boolean, last: Boolean, content: @Composable () -> Unit) {
    val c = Dsh.colors
    val top = if (first) 18.dp else 0.dp
    val bottom = if (last) 18.dp else 0.dp
    val shape = RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
    Box(Modifier.fillMaxWidth().clip(shape).background(c.s1).drawWithCache {
        val inset = 0.5.dp.toPx()
        val right = size.width - inset
        val end = size.height - inset
        val rt = top.toPx()
        val rb = bottom.toPx()
        val outline = androidx.compose.ui.graphics.Path().apply {
            moveTo(inset, if (first) rt else 0f)
            if (first) {
                quadraticTo(inset, inset, rt, inset)
                lineTo(right - rt, inset)
                quadraticTo(right, inset, right, rt)
            } else moveTo(right, 0f)
            lineTo(right, if (last) end - rb else size.height)
            if (last) {
                quadraticTo(right, end, right - rb, end)
                lineTo(rb, end)
                quadraticTo(inset, end, inset, end - rb)
            } else moveTo(inset, size.height)
            lineTo(inset, if (first) rt else 0f)
        }
        onDrawWithContent {
            drawContent()
            drawPath(outline, c.line, style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
        }
    }) { content() }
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
            if (i > 0) Icon(DshGlyphs.xs("right"), null, tint = c.t3, modifier = Modifier.size(15.dp))
            Box(
                Modifier.height(40.dp).widthIn(min = 40.dp).clip(RoundedCornerShape(10.dp))
                    .clickable(enabled = !last, role = Role.Button) { onCrumb(p) }
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.5.sp, fontWeight = if (last) FontWeight.Medium else FontWeight.Normal),
                    color = if (last) c.t1 else c.t2,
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
            .clip(RoundedCornerShape(18.dp))
            .background(c.s1)
            .border(1.dp, c.line, RoundedCornerShape(18.dp))
            .clickable(interaction, ripple(), role = Role.Button, onClick = onClick)
            .padding(12.dp),
    ) {
        FileTile(name, false)
        Text(
            name,
            style = Mono.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium),
            color = c.t1,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 10.dp),
        )
        Text(
            relativeTime(modified),
            style = TextStyle(fontFamily = DshFonts.body, fontSize = 12.sp),
            color = if (changed) c.accent else c.t3,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}
