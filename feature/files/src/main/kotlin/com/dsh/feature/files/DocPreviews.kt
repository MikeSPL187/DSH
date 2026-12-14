package com.dsh.feature.files

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshFonts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File

/** Что умеет показывать просмотр файла кроме кода: оформленный Markdown, страницу HTML, страницы PDF. */
internal enum class PreviewKind { MARKDOWN, HTML, PDF, NONE }

internal fun previewKindOf(name: String): PreviewKind = when (name.substringAfterLast('.', "").lowercase()) {
    "md", "markdown" -> PreviewKind.MARKDOWN
    "html", "htm" -> PreviewKind.HTML
    "pdf" -> PreviewKind.PDF
    else -> PreviewKind.NONE
}

/** `.fv-seg`: «Вид | Код» (для HTML — «Страница | Код»), 40 dp, выбранный — карточка на s2. */
@Composable
internal fun PreviewSeg(viewLabel: String, codeLabel: String, showCode: Boolean, onChange: (Boolean) -> Unit) {
    val c = Dsh.colors
    Row(
        Modifier.padding(bottom = 10.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.s2).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        listOf(false to viewLabel, true to codeLabel).forEach { (code, label) ->
            val on = showCode == code
            Box(
                Modifier.weight(1f).height(40.dp).clip(RoundedCornerShape(10.dp))
                    .then(if (on) Modifier.shadow(1.dp, RoundedCornerShape(10.dp)).background(c.s1) else Modifier)
                    .clickable(role = Role.Tab) { onChange(code) }
                    .semantics { selected = on; role = Role.Tab },
                contentAlignment = Alignment.Center,
            ) {
                Text(label, style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.Medium, fontSize = 13.5.sp), color = if (on) c.t1 else c.t2)
            }
        }
    }
}

/**
 * Страница HTML как картинка: без JavaScript, без сети, без навигации и без доступа к файлам —
 * превью не может ни выполнить код из рабочей папки, ни сходить в интернет. Живую страницу открывает «Открыть в браузере».
 */
@Composable
internal fun HtmlStaticPreview(html: String) {
    val c = Dsh.colors
    var renderGeneration by remember { mutableIntStateOf(0) }
    var crashCount by remember { mutableIntStateOf(0) }
    var renderFailed by remember { mutableStateOf(false) }
    val boxModifier = Modifier
        .fillMaxWidth()
        .height(320.dp)
        .clip(RoundedCornerShape(20.dp))
        .border(1.dp, c.line, RoundedCornerShape(20.dp))

    if (renderFailed) {
        Box(
            modifier = boxModifier
                .background(c.s2)
                .clickable(role = Role.Button) {
                    crashCount = 0
                    renderFailed = false
                    renderGeneration += 1
                },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = stringResource(R.string.fs_html_preview_unavailable),
                style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.sp),
                color = c.t2,
            )
        }
        return
    }

    key(renderGeneration) {
        AndroidView(
            factory = { ctx ->
                android.webkit.WebView(ctx).apply {
                    settings.javaScriptEnabled = false
                    settings.blockNetworkLoads = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    @Suppress("DEPRECATION")
                    settings.allowFileAccessFromFileURLs = false
                    @Suppress("DEPRECATION")
                    settings.allowUniversalAccessFromFileURLs = false
                    settings.setGeolocationEnabled(false)
                    settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    if (android.os.Build.VERSION.SDK_INT >= 26) settings.safeBrowsingEnabled = true
                    setDownloadListener { _, _, _, _, _ -> }
                    webViewClient = object : android.webkit.WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: android.webkit.WebView?,
                            request: android.webkit.WebResourceRequest?,
                        ): Boolean = true

                        override fun shouldInterceptRequest(
                            view: android.webkit.WebView?,
                            request: android.webkit.WebResourceRequest?,
                        ): android.webkit.WebResourceResponse? {
                            if (request?.url?.toString() == "about:blank") return null
                            return android.webkit.WebResourceResponse(
                                "text/plain",
                                "utf-8",
                                403,
                                "Forbidden",
                                mapOf("X-Content-Type-Options" to "nosniff"),
                                java.io.ByteArrayInputStream(ByteArray(0)),
                            )
                        }

                        override fun onRenderProcessGone(
                            view: android.webkit.WebView?,
                            detail: android.webkit.RenderProcessGoneDetail?,
                        ): Boolean {
                            runCatching { (view?.parent as? android.view.ViewGroup)?.removeView(view) }
                            runCatching { view?.destroy() }
                            crashCount += 1
                            if (crashCount <= 2) {
                                renderGeneration += 1
                            } else {
                                renderFailed = true
                            }
                            return true
                        }
                    }
                    setBackgroundColor(AndroidColor.WHITE)
                }
            },
            update = { view ->
                if (view.tag != html) {
                    view.tag = html
                    view.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
                }
            },
            onRelease = { view ->
                runCatching {
                    view.stopLoading()
                    view.loadUrl("about:blank")
                    view.destroy()
                }
            },
            modifier = boxModifier,
        )
    }
}

/** Открытый PDF: `PdfRenderer` не потокобезопасен — страницы рисуются и закрываются под единым замком. */
internal class PdfDoc private constructor(private val pfd: ParcelFileDescriptor, private val renderer: PdfRenderer) : Closeable {
    private val lock = Any()
    @Volatile
    private var closed = false
    val pages: Int = renderer.pageCount

    /** Страница [index] шириной [widthPx] на белом фоне (у PDF прозрачный фон — бумага белая). */
    suspend fun render(index: Int, widthPx: Int): Bitmap? = withContext(Dispatchers.IO) {
        synchronized(lock) {
            if (closed) return@withContext null
            runCatching {
                renderer.openPage(index).use { page ->
                    val w = widthPx.coerceIn(1, MAX_PAGE_PX)
                    val h = (w.toLong() * page.height / page.width.coerceAtLeast(1)).toInt().coerceIn(1, MAX_PAGE_PX * 2)
                    Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bmp ->
                        bmp.eraseColor(AndroidColor.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    }
                }
            }.getOrNull()
        }
    }

    /** Соотношение сторон страницы (ширина / высота) — место под неё до того, как она нарисована. */
    suspend fun ratio(index: Int): Float = withContext(Dispatchers.IO) {
        synchronized(lock) {
            if (closed) return@withContext A4
            runCatching { renderer.openPage(index).use { it.width.toFloat() / it.height.coerceAtLeast(1) } }.getOrDefault(A4)
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            runCatching { renderer.close() }
            runCatching { pfd.close() }
        }
    }

    companion object {
        /** Ширина страницы в пикселях не больше этой: 1440 × 2036 × 4 байта ≈ 12 МБ на видимую страницу. */
        const val MAX_PAGE_PX = 1440
        const val A4 = 1f / 1.414f

        /**
         * null — файл не PDF, повреждён или зашифрован (PdfRenderer бросает SecurityException).
         * Явно испорченный файл до PdfRenderer не доходит: на Android 8 одна неудачная попытка ломает PdfRenderer
         * в процессе и для всех следующих, целых файлов (issuetracker.google.com/issues/118866570).
         */
        fun open(file: File): PdfDoc? = if (!looksLikePdf(file)) null else runCatching {
            val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            try { PdfDoc(pfd, PdfRenderer(pfd)) } catch (e: Exception) { pfd.close(); throw e }
        }.getOrNull()

        /** Заголовок `%PDF-` в первом килобайте и `startxref` с `%%EOF` в последних 2 КБ — как у любого целого PDF. */
        internal fun looksLikePdf(file: File): Boolean = runCatching {
            java.io.RandomAccessFile(file, "r").use { f ->
                val len = f.length()
                if (len < 32) return@use false
                val head = ByteArray(minOf(1024L, len).toInt()).also { f.readFully(it) }
                val tailSize = minOf(2048L, len).toInt()
                f.seek(len - tailSize)
                val tail = ByteArray(tailSize).also { f.readFully(it) }
                val latin = Charsets.ISO_8859_1
                String(head, latin).contains("%PDF-") && String(tail, latin).let { "startxref" in it && "%%EOF" in it }
            }
        }.getOrDefault(false)
    }
}

/** Одна страница PDF: место по её пропорциям, затем картинка; номер в углу. */
@Composable
internal fun PdfPage(doc: PdfDoc, index: Int) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val widthPx = with(LocalDensity.current) { maxWidth.roundToPx() }
        val ratio by produceState(PdfDoc.A4, doc, index) { value = doc.ratio(index) }
        val bitmap by produceState<Bitmap?>(null, doc, index, widthPx) { value = doc.render(index, widthPx) }
        Box(
            Modifier.fillMaxWidth().aspectRatio(ratio).shadow(4.dp, RoundedCornerShape(10.dp)).clip(RoundedCornerShape(10.dp)).background(Color.White),
        ) {
            bitmap?.let { Image(it.asImageBitmap(), null, contentScale = ContentScale.FillWidth, modifier = Modifier.fillMaxWidth()) }
            Text(
                "${index + 1}", style = TextStyle(fontFamily = DshFonts.body, fontSize = 11.sp), color = Color(0xFF5B5D68),
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 10.dp, bottom = 8.dp),
            )
        }
    }
}

/**
 * Масштаб PDF сведением пальцев (1–4×) и сдвиг по горизонтали; прокрутку одним пальцем по вертикали
 * оставляет списку — жест забирается, только когда пальцев два или страница увеличена и ведут вбок.
 */
internal fun Modifier.pdfZoom(scale: () -> Float, offset: () -> Float, onChange: (scale: Float, offset: Float) -> Unit): Modifier =
    pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            do {
                val event = awaitPointerEvent()
                val pressed = event.changes.filter { it.pressed }
                val maxShift = size.width * (scale() - 1f) / 2f
                if (pressed.size >= 2) {
                    val s = (scale() * event.calculateZoom()).coerceIn(1f, 4f)
                    val limit = size.width * (s - 1f) / 2f
                    onChange(s, (offset() + event.calculatePan().x).coerceIn(-limit, limit))
                    event.changes.forEach { it.consume() }
                } else if (pressed.size == 1 && scale() > 1f) {
                    val d = pressed[0].positionChange()
                    if (kotlin.math.abs(d.x) > kotlin.math.abs(d.y)) {
                        onChange(scale(), (offset() + d.x).coerceIn(-maxShift, maxShift))
                        pressed[0].consume()
                    }
                }
            } while (event.changes.any { it.pressed })
        }
    }
