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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private data class RecentEntry(
    val file: File,
    val relativePath: String,
    val modified: Long,
)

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
) {
    val c = Dsh.colors
    val dir = if (path.isEmpty()) root else File(root, path)
    val entries by produceState(emptyList<DirectoryEntry>(), dir, version) {
        value = withContext(Dispatchers.IO) { directoryEntries(root, dir) }
    }
    val recent by produceState(emptyList<RecentEntry>(), root, version, path) {
        value = if (path.isEmpty()) {
            withContext(Dispatchers.IO) {
                walkFiles(root)
                    .map { f -> RecentEntry(f, relPath(root, f), f.lastModified()) }
                    .sortedByDescending { it.modified }
                    .take(4)
            }
        } else emptyList()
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
        if (path.isEmpty()) item(key = "all-h") { Section(stringResource(R.string.fs_all), objects(entries.size)) }
        if (entries.isEmpty()) {
            item(key = "empty") { Empty(stringResource(R.string.fs_empty_dir), stringResource(R.string.fs_empty_dir_hint)) }
        } else {
            itemsIndexed(entries, key = { _, entry -> entry.file.absolutePath }, contentType = { _, _ -> "file-row" }) { index, entry ->
                val childCount by produceState<Int?>(null, entry, version) {
                    if (entry.directory) value = withContext(Dispatchers.IO) { listDir(entry.file, root).size }
                }
                val changedCount = remember(changed, entry.relativePath) {
                    val prefix = entry.relativePath + "/"
                    changed.keys.count { it.startsWith(prefix) }
                }
                val meta = if (entry.directory) {
                    childCount?.let { objects(it) }.orEmpty() +
                        if (changedCount > 0) " · " + stringResource(R.string.fs_changed_in, changedCount) else ""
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
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}
