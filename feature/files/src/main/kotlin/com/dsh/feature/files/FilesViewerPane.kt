package com.dsh.feature.files

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.DiffHighlight
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.designsystem.pressScale
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Вычисляет ширину колонки номеров строк с учётом числа разрядов и `fontScale`, чтобы номера не переносились. */
@Composable
internal fun rememberLineNumberGutterWidth(
    maxLineNumber: Int,
    style: TextStyle,
    endPadding: Dp,
    startPadding: Dp = 8.dp,
    minWidth: Dp = 38.dp,
): Dp {
    val digits = maxLineNumber.coerceAtLeast(1).toString().length.coerceAtLeast(2)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(digits, style, density, endPadding, startPadding, minWidth) {
        val sampleWidth = with(density) {
            measurer.measure("9".repeat(digits), style = style).size.width.toDp()
        }
        (sampleWidth + startPadding + endPadding).coerceAtLeast(minWidth)
    }
}

private sealed interface ImageLoadState {
    data object Loading : ImageLoadState
    data class Ready(val bitmap: android.graphics.Bitmap) : ImageLoadState
    data object Failed : ImageLoadState
}

/** Просмотр файла: плашка изменений, «Спросить / В чат / Ещё», код с подсветкой. */
@Composable
internal fun DocView(
    f: File,
    root: File,
    path: String,
    change: GitChange?,
    onDiff: () -> Unit,
    onAsk: () -> Unit,
    onAttach: () -> Unit,
    onMore: () -> Unit,
    markdown: (@Composable (String) -> Unit)?,
    onOpenInBrowser: ((File) -> Unit)?,
    version: Int = 0,
) {
    val c = Dsh.colors
    val ext = f.name.substringAfterLast('.', "").lowercase()
    val kind = previewKindOf(f.name)
    if (kind == PreviewKind.PDF) {
        PdfView(f, version = version) { DocHeader(change, onDiff, onAsk, onAttach, onMore) }
        return
    }
    val content by produceState<Pair<ViewText, Boolean>?>(null, f, root, version) {
        value = withContext(Dispatchers.IO) {
            when {
                ext in ImageExt -> null
                !looksText(f) -> ViewText(emptyList(), false) to (f.length() > 0)
                else -> runCatching { readViewText(f, root = root) }
                    .getOrDefault(ViewText(emptyList(), false)) to (f.length() > 0)
            }
        }
    }
    var showCode by remember(path) { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(c.bg).verticalScroll(rememberScrollState()).padding(ViewPadding)) {
        Spacer(Modifier.height(4.dp))
        DocHeader(change, onDiff, onAsk, onAttach, onMore)
        val data = content?.first
        val nonEmptyFile = content?.second == true
        val previewable = data != null && data.lines.isNotEmpty() &&
            ((kind == PreviewKind.MARKDOWN && markdown != null) || kind == PreviewKind.HTML)
        if (previewable) PreviewSeg(
            stringResource(if (kind == PreviewKind.HTML) R.string.fs_view_page else R.string.fs_view_doc),
            stringResource(R.string.fs_view_code),
            showCode,
        ) { showCode = it }
        when {
            ext in ImageExt -> ImagePreview(f, version = version)
            data == null -> Unit
            data.lines.isEmpty() && !data.truncated && nonEmptyFile -> Empty(stringResource(R.string.fs_binary))
            previewable && !showCode && kind == PreviewKind.MARKDOWN -> Box(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.s1).border(1.dp, c.line, RoundedCornerShape(20.dp)).padding(16.dp),
            ) { markdown!!(data.lines.joinToString("\n")) }
            previewable && !showCode && kind == PreviewKind.HTML -> {
                HtmlStaticPreview(data.lines.joinToString("\n"))
                if (onOpenInBrowser != null) Row(
                    Modifier.padding(top = 10.dp).fillMaxWidth().height(48.dp).clip(RoundedCornerShape(14.dp)).background(c.s2)
                        .clickable(role = Role.Button) { onOpenInBrowser(f) },
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(DshGlyphs.Globe, null, tint = c.t1, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.fs_open_browser), style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.Medium, fontSize = 14.5.sp), color = c.t1)
                }
            }
            else -> CodeBlock(data.lines.ifEmpty { listOf("") }, ext)
        }
        if (data != null && data.truncated) Text(
            stringResource(R.string.fs_too_big, data.lines.size),
            style = TextStyle(fontFamily = DshFonts.body, fontSize = 12.5.sp),
            color = c.t3,
            modifier = Modifier.padding(top = 8.dp, start = 4.dp),
        )
        Spacer(Modifier.navigationBarsPadding())
    }
}

/** `.fv-banner` (файл изменён) и `.fv-acts` — «Спросить», «В чат», «Ещё». */
@Composable
private fun DocHeader(change: GitChange?, onDiff: () -> Unit, onAsk: () -> Unit, onAttach: () -> Unit, onMore: () -> Unit) {
    val c = Dsh.colors
    if (change != null) {
        Row(
            Modifier
                .padding(bottom = 10.dp)
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(c.warnSoft)
                .clickable(role = Role.Button, onClick = onDiff)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(DshGlyphs.Pencil, null, tint = c.warn, modifier = Modifier.size(18.dp))
            Text(
                buildAnnotatedString {
                    append(stringResource(if (change.kind == ChangeKind.ADDED) R.string.fs_banner_new else R.string.fs_banner_mod))
                    val summary = stat(change)
                    if (summary.isNotEmpty()) {
                        append(" · ")
                        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(summary) }
                    }
                },
                style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.5.sp),
                color = c.warn,
                modifier = Modifier.weight(1f),
            )
            Text(stringResource(R.string.fs_banner_open), style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.5.sp), color = c.warn)
            Icon(DshGlyphs.xs("right"), null, tint = c.warn, modifier = Modifier.size(15.dp))
        }
    }
    Row(Modifier.padding(bottom = 12.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ActBtn(DshGlyphs.xs("spark"), stringResource(R.string.fs_ask), primary = true, onClick = onAsk)
        ActBtn(DshGlyphs.xs("at"), stringResource(R.string.fs_to_chat), onClick = onAttach)
        ActBtn(DshGlyphs.xs("more"), stringResource(R.string.fs_more_btn), onClick = onMore)
    }
}

/** PDF: шапка, строка «N страниц» (и «Сбросить», когда увеличено), страницы по требованию со сведением пальцев. */
@Composable
private fun PdfView(f: File, version: Int = 0, header: @Composable () -> Unit) {
    val c = Dsh.colors
    val doc by produceState<Result<PdfDoc>?>(null, f, version) {
        val opened = withContext(Dispatchers.IO) { PdfDoc.open(f) }
        value = opened?.let { Result.success(it) } ?: Result.failure(IllegalStateException("pdf"))
        awaitDispose { opened?.close() }
    }
    var scale by remember(f) { mutableStateOf(1f) }
    var shift by remember(f) { mutableStateOf(0f) }
    Column(Modifier.fillMaxSize().background(c.bg)) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
            header()
            val d = doc?.getOrNull()
            if (d != null) Row(
                Modifier.padding(start = 2.dp, end = 2.dp, bottom = 8.dp).fillMaxWidth().heightIn(min = 40.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    pluralStringResource(R.plurals.fs_pdf_pages, d.pages, d.pages),
                    style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.sp),
                    color = c.t3,
                    maxLines = 1,
                )
                if (scale > 1.01f) {
                    Spacer(Modifier.weight(1f))
                    Box(
                        Modifier.height(40.dp).clip(RoundedCornerShape(12.dp)).background(c.s2).clickable(role = Role.Button) { scale = 1f; shift = 0f }.padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            stringResource(R.string.fs_pdf_reset, (scale * 100).toInt()),
                            style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.Medium, fontSize = 13.sp),
                            color = c.t1,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else {
                    Text(
                        stringResource(R.string.fs_pdf_hint),
                        style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.sp),
                        color = c.t3,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        when (val r = doc) {
            null -> Unit
            else -> r.fold(
                onSuccess = { d ->
                    LazyColumn(
                        Modifier.weight(1f).fillMaxWidth().clipToBounds()
                            .pdfZoom({ scale }, { shift }) { s, o -> scale = s; shift = o }
                            .graphicsLayer { scaleX = scale; scaleY = scale; translationX = shift },
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(d.pages, key = { it }) { PdfPage(d, it) }
                        item { Spacer(Modifier.navigationBarsPadding()) }
                    }
                },
                onFailure = { Box(Modifier.padding(16.dp)) { Empty(stringResource(R.string.fs_pdf_failed)) } },
            )
        }
    }
}

/** Кнопка `.fv-acts`: 44 dp, s1 с обводкой; главная — акцент. */
@Composable
private fun RowScope.ActBtn(icon: ImageVector, label: String, primary: Boolean = false, onClick: () -> Unit) {
    val c = Dsh.colors
    val interaction = remember { MutableInteractionSource() }
    Row(
        Modifier
            .weight(1f)
            .height(44.dp)
            .pressScale(interaction)
            .clip(RoundedCornerShape(13.dp))
            .background(if (primary) c.accent else c.s1)
            .then(if (primary) Modifier else Modifier.border(1.dp, c.line, RoundedCornerShape(13.dp)))
            .clickable(interaction, ripple(), role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val ink = if (primary) c.onAccent else c.t1
        Icon(icon, null, tint = ink, modifier = Modifier.size(15.dp))
        Text(label, style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.Medium, fontSize = 13.5.sp), color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** «+1 −1»; нулевая сторона не пишется. */
private fun stat(ch: GitChange): String = buildString {
    if (ch.added > 0) append("+").append(ch.added)
    if (ch.added > 0 && ch.deleted > 0) append(" ")
    if (ch.deleted > 0) append("−").append(ch.deleted)
}

/** `.code`: номера строк и текст с подсветкой, общий горизонтальный сдвиг. */
@Composable
private fun CodeBlock(lines: List<String>, ext: String) {
    val c = Dsh.colors
    val style = Mono.copy(fontSize = 12.5.sp, lineHeight = 21.25.sp)
    val gutterWidth = rememberLineNumberGutterWidth(lines.size, style, endPadding = 12.dp, startPadding = 8.dp, minWidth = 38.dp)
    val numbers = remember(lines) { (1..lines.size).joinToString("\n") }
    val text by produceState(AnnotatedString(lines.joinToString("\n")), lines, ext, c) {
        value = withContext(Dispatchers.Default) { highlight(lines, ext, c) }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(c.termBg)
            .border(1.dp, c.line, RoundedCornerShape(16.dp))
            .padding(vertical = 8.dp),
    ) {
        Text(
            numbers,
            style = style.copy(textAlign = TextAlign.End),
            color = c.t3.copy(alpha = 0.8f),
            softWrap = false,
            modifier = Modifier.width(gutterWidth).padding(start = 8.dp, end = 12.dp),
        )
        Box(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
            Text(text, style = style, color = c.termText, softWrap = false, modifier = Modifier.padding(end = 14.dp))
        }
    }
}

@Composable
private fun ImagePreview(f: File, version: Int = 0) {
    val c = Dsh.colors
    val state by produceState<ImageLoadState>(ImageLoadState.Loading, f, version) {
        value = ImageLoadState.Loading
        val decoded = withContext(Dispatchers.IO) {
            runCatching {
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(f.absolutePath, bounds)
                val opts = android.graphics.BitmapFactory.Options().apply {
                    inSampleSize = previewSampleSize(bounds.outWidth, bounds.outHeight, PREVIEW_MAX_SIDE)
                }
                android.graphics.BitmapFactory.decodeFile(f.absolutePath, opts)
            }.getOrNull()
        }
        value = if (decoded != null) ImageLoadState.Ready(decoded) else ImageLoadState.Failed
    }
    when (val s = state) {
        ImageLoadState.Loading -> Unit
        ImageLoadState.Failed -> Empty(stringResource(R.string.fe_unreadable))
        is ImageLoadState.Ready -> Image(
            s.bitmap.asImageBitmap(),
            null,
            contentScale = ContentScale.FillWidth,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).border(1.dp, c.line, RoundedCornerShape(16.dp)),
        )
    }
}

/** Дифф файла и «Отменить изменение». */
@Composable
internal fun DiffView(
    path: String,
    change: GitChange?,
    git: FilesGit?,
    version: Int,
    root: File,
    onRevert: (GitChange) -> Unit,
    file: File? = null,
    reverting: Boolean = false,
    onHunk: (Boolean) -> Unit = {},
    onEmpty: () -> Unit = {},
    history: (suspend () -> List<DiffRow>)? = null,
) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    val rows by produceState<List<DiffRow>?>(null, path, version) {
        value = runSuspendCatching { if (history != null) history() else git?.diff(path) }.getOrNull().orEmpty()
    }
    var reverted by remember(path) { mutableStateOf(false) }
    var busy by remember(path) { mutableStateOf(false) }
    var pendingRevertHunkIdx by remember(path, version) { mutableStateOf<Int?>(null) }
    var pendingRevertFile by remember(path, version) { mutableStateOf(false) }
    val actionsBusy = busy || reverting
    LaunchedEffect(rows) { if (reverted && rows?.isEmpty() == true) onEmpty() }
    val name = path.substringAfterLast('/')
    Column(Modifier.fillMaxSize().background(c.bg).verticalScroll(rememberScrollState()).padding(ViewPadding)) {
        Row(Modifier.padding(top = 4.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FileTile(name, false)
            Column(Modifier.weight(1f)) {
                Text(name, style = Mono.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium), color = c.t1, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    buildAnnotatedString {
                        append(path)
                        if (change != null && change.added >= 0 && (change.added > 0 || change.deleted > 0)) {
                            append(" · ")
                            append(diffStat(change.added, change.deleted, c.ok, c.danger))
                        }
                    },
                    style = TextStyle(fontFamily = DshFonts.body, fontSize = 12.5.sp),
                    color = c.t3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val list = rows
        val hunks = remember(list) { list?.let { hunksOf(it).filter { h -> h.any { r -> r is DiffRow.Line } } }.orEmpty() }
        if (list != null && hunks.isEmpty() && history == null && change != null && change.added == 0 && change.deleted == 0) {
            Empty(stringResource(R.string.fs_empty_file))
        }
        if (hunks.isNotEmpty()) {
            val style = Mono.copy(fontSize = 12.5.sp, lineHeight = 21.25.sp)
            val maxLineNumber = remember(hunks) {
                var max = 99
                for (h in hunks) {
                    for (r in h) {
                        val ln = (r as? DiffRow.Line)?.number ?: continue
                        if (ln > max) max = ln
                    }
                }
                max
            }
            val gutterWidth = rememberLineNumberGutterWidth(maxLineNumber, style, endPadding = 12.dp, startPadding = 8.dp, minWidth = 38.dp)
            hunks.forEachIndexed { hi, hunk ->
                val header = (hunk.first() as DiffRow.Hunk).text
                val confirmingHunk = pendingRevertHunkIdx == hi
                Row(
                    Modifier.padding(top = if (hi > 0) 14.dp else 0.dp, bottom = 6.dp).fillMaxWidth().heightIn(min = 44.dp).padding(start = 4.dp, end = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val range = hunkNewRange(header)
                    Text(
                        when {
                            range == null -> header
                            range.second == 0 -> stringResource(R.string.fs_hunk_del, range.first)
                            range.second == 1 -> stringResource(R.string.fs_hunk_line, range.first)
                            else -> stringResource(R.string.fs_hunk_lines, range.first, range.first + range.second - 1)
                        },
                        style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.sp),
                        color = c.t2,
                        modifier = Modifier.weight(1f),
                    )
                    if (change?.kind == ChangeKind.MODIFIED && !change.staged && file != null) {
                        KBtn(
                            stringResource(R.string.fs_hunk_revert),
                            { pendingRevertHunkIdx = if (confirmingHunk) null else hi },
                            kind = BtnKind.Ghost,
                            icon = DshGlyphs.Undo,
                            height = 40.dp,
                            radius = 12.dp,
                            fontSize = 13.5.sp,
                            horizontal = 12.dp,
                            enabled = !actionsBusy,
                        )
                    }
                }
                if (confirmingHunk && change?.kind == ChangeKind.MODIFIED && !change.staged && file != null) {
                    HunkRevertConfirmBanner(
                        enabled = !actionsBusy,
                        onCancel = { pendingRevertHunkIdx = null },
                        onConfirm = {
                            if (actionsBusy) return@HunkRevertConfirmBanner
                            pendingRevertHunkIdx = null
                            busy = true
                            scope.launch {
                                val ok = try {
                                    runSuspendCatching {
                                        withContext(Dispatchers.IO) {
                                            val doc = openForEdit(file, root).getOrNull() ?: return@withContext false
                                            val next = revertHunk(doc.text, hunk) ?: return@withContext false
                                            saveEdit(file, next, doc.crlf, doc.stamp, root = root, originalRaw = doc.originalRaw).getOrNull() is SaveResult.Saved
                                        }
                                    }.getOrDefault(false)
                                } finally {
                                    busy = false
                                }
                                if (ok) reverted = true
                                onHunk(ok)
                            }
                        },
                    )
                    Spacer(Modifier.height(6.dp))
                }
                val bodyRows = hunk.drop(1)
                val pairedRanges by produceState<Map<Int, List<IntRange>>>(emptyMap(), bodyRows) {
                    value = withContext(Dispatchers.Default) {
                        val pairs = bodyRows.map { r -> if (r is DiffRow.Line) r.sign to r.text else ' ' to "" }
                        DiffHighlight.pairAdjacentLines(pairs)
                    }
                }
                BoxWithConstraints(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.termBg).border(1.dp, c.line, RoundedCornerShape(16.dp)),
                ) {
                    Column(Modifier.horizontalScroll(rememberScrollState()).widthIn(min = maxWidth).padding(vertical = 8.dp)) {
                        bodyRows.forEachIndexed { idx, r ->
                            when (r) {
                                is DiffRow.Line -> {
                                    val (bg, ink, hlBg, prefix) = when (r.sign) {
                                        '+' -> QuadColor(c.okSoft, c.ok, c.ok.copy(alpha = 0.24f), "+ ")
                                        '-' -> QuadColor(c.dangerSoft, c.danger, c.danger.copy(alpha = 0.24f), "- ")
                                        else -> QuadColor(Color.Transparent, c.termText, Color.Transparent, "  ")
                                    }
                                    val annotated = remember(r.text, pairedRanges[idx], ink, hlBg, prefix) {
                                        DiffHighlight.renderLine(
                                            line = r.text,
                                            changedRanges = pairedRanges[idx].orEmpty(),
                                            baseColor = ink,
                                            highlightBg = hlBg,
                                            prefix = prefix,
                                        )
                                    }
                                    Row(Modifier.fillMaxWidth().background(bg).padding(end = 14.dp)) {
                                        Text("${r.number}", style = style.copy(textAlign = TextAlign.End), color = c.t3.copy(alpha = 0.8f), softWrap = false, maxLines = 1, modifier = Modifier.width(gutterWidth).padding(start = 8.dp, end = 12.dp))
                                        Text(annotated, style = style, softWrap = false)
                                    }
                                }
                                is DiffRow.NoNewline -> Row(Modifier.fillMaxWidth().padding(end = 14.dp)) {
                                    Text("", style = style.copy(textAlign = TextAlign.End), color = c.t3.copy(alpha = 0.8f), softWrap = false, maxLines = 1, modifier = Modifier.width(gutterWidth).padding(start = 8.dp, end = 12.dp))
                                    Text("\\ No newline at end of file", style = style, color = c.t3, softWrap = false)
                                }
                                is DiffRow.Hunk -> Row(Modifier.fillMaxWidth().padding(end = 14.dp)) {
                                    Text("", style = style.copy(textAlign = TextAlign.End), color = c.t3.copy(alpha = 0.8f), softWrap = false, maxLines = 1, modifier = Modifier.width(gutterWidth).padding(start = 8.dp, end = 12.dp))
                                    Text(r.text, style = style, color = c.t3, softWrap = false)
                                }
                            }
                        }
                    }
                }
            }
        }
        if (history != null && list?.isEmpty() == true) {
            Empty(stringResource(R.string.fs_commit_nodiff))
        }
        if (change != null && history == null) {
            DshButton(
                stringResource(R.string.fs_revert),
                { pendingRevertFile = !pendingRevertFile },
                Modifier.padding(top = 14.dp).fillMaxWidth().height(48.dp),
                kind = DshButtonKind.Ghost,
                enabled = !actionsBusy,
                icon = DshGlyphs.Undo,
            )
            if (pendingRevertFile) {
                Spacer(Modifier.height(6.dp))
                FileRevertConfirmBanner(
                    fileName = name,
                    enabled = !actionsBusy,
                    onCancel = { pendingRevertFile = false },
                    onConfirm = {
                        if (actionsBusy) return@FileRevertConfirmBanner
                        pendingRevertFile = false
                        onRevert(change)
                    },
                )
            }
        }
        Spacer(Modifier.navigationBarsPadding())
    }
}

private data class QuadColor(val bg: Color, val ink: Color, val hlBg: Color, val prefix: String)
