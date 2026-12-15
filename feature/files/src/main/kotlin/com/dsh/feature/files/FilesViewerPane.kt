package com.dsh.feature.files

import androidx.compose.foundation.Image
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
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
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshButton
import com.dsh.core.designsystem.DshButtonKind
import com.dsh.core.designsystem.DshCircleBadge
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshNote
import com.dsh.core.designsystem.DshNoteKind
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.DshTag
import com.dsh.core.designsystem.LocalCodeFontSize
import com.dsh.core.designsystem.highlightCodeDark
import com.dsh.core.designsystem.pressScale
import kotlinx.coroutines.Dispatchers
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

/** Просмотр файла (`15-1`, `18-3`, `40-3`): плашка изменений/конфликтов, действия, тёмный блок кода с [LocalCodeFontSize]. */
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
    onResolveConflict: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    onDownload: (() -> Unit)? = null,
) {
    val c = Dsh.colors
    val ext = f.name.substringAfterLast('.', "").lowercase()
    val kind = previewKindOf(f.name)
    if (kind == PreviewKind.PDF) {
        PdfView(f, version = version) { DocHeader(change, onDiff, onResolveConflict, onAsk, onAttach, onMore) }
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
        DocHeader(change, onDiff, onResolveConflict, onAsk, onAttach, onMore)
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
            data.lines.isEmpty() && !data.truncated && nonEmptyFile -> BinaryFileView(f, onShare, onDownload)
            previewable && !showCode && kind == PreviewKind.MARKDOWN -> Box(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(DshSpace.cardRadius)).background(c.bg).border(1.dp, c.line, RoundedCornerShape(DshSpace.cardRadius)).padding(16.dp),
            ) { markdown!!(data.lines.joinToString("\n")) }
            previewable && !showCode && kind == PreviewKind.HTML -> {
                HtmlStaticPreview(data.lines.joinToString("\n"))
                if (onOpenInBrowser != null) {
                    DshButton(
                        text = stringResource(R.string.fs_open_browser),
                        onClick = { onOpenInBrowser(f) },
                        kind = DshButtonKind.Ghost,
                        icon = DshGlyphs.Globe,
                        modifier = Modifier.padding(top = 10.dp).fillMaxWidth(),
                    )
                }
            }
            else -> CodeBlock(data.lines.ifEmpty { listOf("") }, ext)
        }
        if (data != null && data.truncated) Text(
            stringResource(R.string.fs_too_big, data.lines.size),
            style = Dsh.type.footnote,
            color = c.muted,
            modifier = Modifier.padding(top = 8.dp, start = 4.dp),
        )
        Spacer(Modifier.navigationBarsPadding())
    }
}

/** Экран двоичного файла `18-3` с действиями «Открыть в приложении» и «Скачать». */
@Composable
private fun BinaryFileView(f: File, onShare: (() -> Unit)?, onDownload: (() -> Unit)?) {
    val c = Dsh.colors
    if (onShare == null && onDownload == null) {
        Empty(stringResource(R.string.fs_binary))
        return
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(DshSpace.boxRadius))
            .background(c.low)
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        DshCircleBadge(size = 42.dp, bg = c.blueSoft, ink = c.accent) {
            Icon(DshGlyphs.File, null, modifier = Modifier.size(21.dp))
        }
        Text(stringResource(R.string.fs_binary_title), style = Dsh.type.itemTitle, color = c.ink)
        val fileStat by produceState<Pair<Long, Long>?>(null, f) {
            value = withContext(Dispatchers.IO) { runCatching { f.length() to f.lastModified() }.getOrNull() }
        }
        val meta = fileStat?.let { (len, mod) -> formatFileMeta(len, mod) }.orEmpty()
        if (meta.isNotEmpty()) Text(meta, style = Dsh.type.footnote, color = c.muted)
        Text(stringResource(R.string.fs_binary), style = Dsh.type.callout, color = c.soft, textAlign = TextAlign.Center)
        Spacer(Modifier.height(4.dp))
        if (onShare != null) {
            DshButton(
                text = stringResource(R.string.fs_binary_open_app),
                onClick = onShare,
                kind = DshButtonKind.Primary,
                icon = DshGlyphs.Share,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (onDownload != null) {
            DshButton(
                text = stringResource(R.string.fs_fa_download),
                onClick = onDownload,
                kind = DshButtonKind.Ghost,
                icon = DshGlyphs.Down,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** Плашка изменений/конфликта и кнопки «Спросить», «В чат», «Ещё». */
@Composable
private fun DocHeader(
    change: GitChange?,
    onDiff: () -> Unit,
    onResolveConflict: (() -> Unit)?,
    onAsk: () -> Unit,
    onAttach: () -> Unit,
    onMore: () -> Unit,
) {
    val c = Dsh.colors
    if (change != null) {
        if (change.conflicted) {
            DshNote(
                text = stringResource(R.string.fs_mc_banner, 1),
                kind = DshNoteKind.Danger,
                icon = DshGlyphs.GitMerge,
                trailing = { Icon(DshGlyphs.Right, null, tint = c.danger, modifier = Modifier.size(16.dp)) },
                modifier = Modifier
                    .padding(bottom = 10.dp)
                    .clickable(role = Role.Button, onClick = onResolveConflict ?: onDiff),
            )
        } else {
            Row(
                Modifier
                    .padding(bottom = 10.dp)
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(DshSpace.noteRadius))
                    .background(c.amberSoft)
                    .clickable(role = Role.Button, onClick = onDiff)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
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
                    style = Dsh.type.callout,
                    color = c.warn,
                    modifier = Modifier.weight(1f),
                )
                Text(stringResource(R.string.fs_banner_open), style = Dsh.type.callout.copy(fontWeight = FontWeight.Medium), color = c.warn)
                Icon(DshGlyphs.Right, null, tint = c.warn, modifier = Modifier.size(15.dp))
            }
        }
    }
    Row(Modifier.padding(bottom = 12.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ActBtn(DshGlyphs.Spark, stringResource(R.string.fs_ask), primary = true, onClick = onAsk)
        ActBtn(DshGlyphs.At, stringResource(R.string.fs_to_chat), onClick = onAttach)
        ActBtn(DshGlyphs.More, stringResource(R.string.fs_more_btn), onClick = onMore)
    }
}

/** PDF (`40-3`): шапка, чип числа страниц, сброс масштаба, ленивые страницы со сведением пальцев. */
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
        Column(Modifier.padding(start = DshSpace.screenMargin, end = DshSpace.screenMargin, top = 8.dp)) {
            header()
            val d = doc?.getOrNull()
            if (d != null) Row(
                Modifier.padding(start = 2.dp, end = 2.dp, bottom = 8.dp).fillMaxWidth().heightIn(min = 40.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DshTag(text = pluralStringResource(R.plurals.fs_pdf_pages, d.pages, d.pages), bg = c.low, ink = c.soft)
                if (scale > 1.01f) {
                    Spacer(Modifier.weight(1f))
                    Box(
                        Modifier
                            .heightIn(min = 40.dp)
                            .clip(RoundedCornerShape(DshSpace.chipRadius))
                            .clickable(role = Role.Button) { scale = 1f; shift = 0f }
                            .padding(horizontal = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        DshTag(
                            text = stringResource(R.string.fs_pdf_reset, (scale * 100).toInt()),
                            bg = c.blueSoft,
                            ink = c.accent,
                        )
                    }
                } else {
                    Text(
                        stringResource(R.string.fs_pdf_hint),
                        style = Dsh.type.footnote,
                        color = c.muted,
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
                        contentPadding = PaddingValues(start = DshSpace.screenMargin, end = DshSpace.screenMargin, top = 4.dp, bottom = 28.dp),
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

/** Кнопка действий файла 2.0: 44 dp, `low` / `primaryBtn`. */
@Composable
private fun RowScope.ActBtn(icon: ImageVector, label: String, primary: Boolean = false, onClick: () -> Unit) {
    val c = Dsh.colors
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(DshSpace.inputRadius)
    Row(
        Modifier
            .weight(1f)
            .height(44.dp)
            .pressScale(interaction)
            .clip(shape)
            .background(if (primary) c.primaryBtn else c.low)
            .clickable(interaction, ripple(), role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val ink = if (primary) androidx.compose.ui.graphics.Color.White else c.ink
        Icon(icon, null, tint = ink, modifier = Modifier.size(16.dp))
        Text(label, style = Dsh.type.callout.copy(fontWeight = FontWeight.Medium), color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** «+1 −1»; нулевая сторона не пишется. */
private fun stat(ch: GitChange): String = buildString {
    if (ch.added > 0) append("+").append(ch.added)
    if (ch.added > 0 && ch.deleted > 0) append(" ")
    if (ch.deleted > 0) append("−").append(ch.deleted)
}

/** Фиксированно-тёмный блок кода `.code` (`#161925`, [LocalCodeFontSize], [highlightCodeDark]). */
@Composable
private fun CodeBlock(lines: List<String>, ext: String) {
    val c = Dsh.colors
    val codeSp = LocalCodeFontSize.current
    val style = Mono.copy(fontSize = codeSp.sp, lineHeight = (codeSp * 1.65f).sp)
    val gutterWidth = rememberLineNumberGutterWidth(lines.size, style, endPadding = 12.dp, startPadding = 8.dp, minWidth = 38.dp)
    val numbers = remember(lines) { (1..lines.size).joinToString("\n") }
    val text by produceState(AnnotatedString(lines.joinToString("\n")), lines, ext, c) {
        value = withContext(Dispatchers.Default) { highlightCodeDark(lines, ext, c) }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(DshSpace.buttonRadius))
            .background(c.codeBlockBg)
            .padding(vertical = 10.dp),
    ) {
        Text(
            numbers,
            style = style.copy(textAlign = TextAlign.End),
            color = c.codeMuted,
            softWrap = false,
            modifier = Modifier.width(gutterWidth).padding(start = 8.dp, end = 12.dp),
        )
        Box(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
            Text(text, style = style, color = c.codeInk, softWrap = false, modifier = Modifier.padding(end = 14.dp))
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
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(DshSpace.buttonRadius)).border(1.dp, c.line, RoundedCornerShape(DshSpace.buttonRadius)),
        )
    }
}
