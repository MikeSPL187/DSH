package com.dsh.feature.chat

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.model.CitationSource
import java.net.URI

/**
 * Один проход по строке (G-16): раньше на каждый фрагмент — 4 поиска по остатку строки (O(n²)), без `remember`,
 * и при потоке ответа весь текст разбирался заново на каждый токен. При совпадении в одной позиции приоритет —
 * формула, жирный, код, ссылка, курсив, автоссылка.
 */
private val inlineRegex = Regex(
    "(\\$\\$[^$]*\\$\\$|\\\\\\([^\\n]*?\\\\\\)|\\\\\\[[^\\n]*?\\\\\\]|(?<![\\\\${'$'}A-Za-z0-9_])\\$(?!\\s)(?:[^$\\n]*[^$\\n\\s\\\\]|[^$\\n\\s\\\\])\\$(?![A-Za-z0-9_\\\\]))" +
        "|\\*\\*([^*]+)\\*\\*" +
        "|`([^`]+)`" +
        "|\\[([^\\]]+)]\\(((?:[^()\\s]|\\([^()\\s]*\\))+)\\)" +
        "|(?<!\\*)\\*([^*]+)\\*(?!\\*)" +
        "|(https?://(?:[^\\s<>\"'`\\]\\(\\)\\[]|\\([^\\s<>\"'`\\(\\)]*\\)|\\[[^\\s<>\"'`\\]\\[]*\\])+)",
)

private val currencyProsePrefixRegex = Regex("""^\d+(?:[.,]\d+)?(?:\s+[A-Za-zА-Яа-яЁё]|/[A-Za-z])""")
private val envVarPrefixRegex = Regex("""^[A-Z_][A-Z0-9_]{1,}(?:[\s/]|$)""")

internal fun isLikelyInlineDollarMath(inner: String): Boolean {
    if (inner.isBlank()) return false
    if (currencyProsePrefixRegex.containsMatchIn(inner)) return false
    if (envVarPrefixRegex.containsMatchIn(inner)) return false
    return true
}

private fun trimTrailingUrlPunctuation(raw: String): Pair<String, String> {
    var end = raw.length
    while (end > 0 && raw[end - 1] in charArrayOf('.', ',', ';', ':', '!', '?')) {
        end--
    }
    return raw.substring(0, end) to raw.substring(end)
}

/** Строчные стили: жирный, код, ссылка, курсив и сноски `[1]`. Разбор запоминается по тексту и цветам. */
@Composable
internal fun inlineMarkdown(
    source: String,
    color: Color,
    citations: List<CitationSource> = emptyList(),
    onCitationClick: ((CitationSource) -> Unit)? = null,
): AnnotatedString {
    val c = Dsh.colors
    val ctx = LocalContext.current
    val openWebUrl = LocalOpenWebUrl.current
    val highlightQuery = LocalSearchHighlightQuery.current
    val citationInk = lerp(c.ink, c.accent, 0.82f)
    return remember(source, c.accent, c.muted, c.codeBg, c.accentSoft, citationInk, citations, onCitationClick, openWebUrl, highlightQuery) {
        inlineMarkdownOf(
            source = source,
            accent = c.accent,
            muted = c.muted,
            codeBg = c.codeBg,
            onLink = { url -> if (openWebUrl != null) openWebUrl(url) else openHttpLink(ctx, url) },
            citations = citations,
            accentSoft = c.accentSoft,
            citationInk = citationInk,
            onCitationClick = onCitationClick,
            highlightQuery = highlightQuery,
        )
    }
}

/**
 * Разбор строчной разметки. Ссылка `[текст](url)` и автоссылка `https://…` (G-31) нажимаются, только если это http(s);
 * другие схемы (`javascript:`, `intent:`, `file:`) — просто текст.
 * Сноски `[1]`/`[1, 2]` выделяются только вне формул, инлайн-кода и URL.
 */
internal fun inlineMarkdownOf(
    source: String,
    accent: Color,
    muted: Color,
    codeBg: Color,
    onLink: (String) -> Unit = {},
    citations: List<CitationSource> = emptyList(),
    accentSoft: Color = Color.Transparent,
    citationInk: Color = accent,
    onCitationClick: ((CitationSource) -> Unit)? = null,
    highlightQuery: String = "",
): AnnotatedString = buildAnnotatedString {
    val citationMap = if (citations.isEmpty()) emptyMap() else citations.associateBy { it.index }
    var last = 0
    for (m in inlineRegex.findAll(source)) {
        if (m.range.first > last) {
            appendTextWithCitations(
                text = source.substring(last, m.range.first),
                citationMap = citationMap,
                citationInk = citationInk,
                accentSoft = accentSoft,
                onCitationClick = onCitationClick,
                highlightQuery = highlightQuery,
            )
        }
        val g = m.groups
        when {
            g[1] != null -> {
                val rawMath = g[1]!!.value
                val isDisplay = rawMath.startsWith("$$") || rawMath.startsWith("\\[")
                val isSingleDollar = rawMath.startsWith("$") && !rawMath.startsWith("$$")
                val inner = TexUnicodeFallback.stripDelimiters(rawMath)
                val validInline = !isSingleDollar || isLikelyInlineDollarMath(inner)
                if (isDisplay || (validInline && TexUnicodeFallback.hasTexConstructs(inner))) {
                    withStyle(
                        SpanStyle(
                            fontFamily = DshFonts.mono,
                            fontSize = 13.5.sp,
                            background = codeBg,
                        ),
                    ) { append("\u2009" + TexUnicodeFallback.render(inner) + "\u2009") }
                } else {
                    append(rawMath)
                }
            }
            g[2] != null -> appendTextWithCitations(
                text = g[2]!!.value,
                citationMap = citationMap,
                citationInk = citationInk,
                accentSoft = accentSoft,
                baseStyle = SpanStyle(fontWeight = FontWeight.SemiBold),
                onCitationClick = onCitationClick,
                highlightQuery = highlightQuery,
            )
            // `.msg-ai code`: моноширинный 13,5 на фоне кода — сноски внутри кода не парсятся.
            g[3] != null -> withStyle(
                SpanStyle(fontFamily = DshFonts.mono, fontSize = 13.5.sp, background = codeBg),
            ) { append("\u2009" + g[3]!!.value + "\u2009") }
            g[4] != null -> {
                val label = g[4]!!.value
                val url = g[5]!!.value
                val host = webLinkHost(url)
                if (host == null) {
                    withStyle(SpanStyle(color = accent)) { append(label) }
                } else {
                    withLink(
                        LinkAnnotation.Clickable(
                            tag = url,
                            styles = TextLinkStyles(SpanStyle(color = accent)),
                            linkInteractionListener = { onLink(url) },
                        ),
                    ) { append(label) }
                    if (!label.contains(host, ignoreCase = true)) withStyle(SpanStyle(color = muted)) { append(" ($host)") }
                }
            }
            g[6] != null -> appendTextWithCitations(
                text = g[6]!!.value,
                citationMap = citationMap,
                citationInk = citationInk,
                accentSoft = accentSoft,
                baseStyle = SpanStyle(fontStyle = FontStyle.Italic),
                onCitationClick = onCitationClick,
                highlightQuery = highlightQuery,
            )
            g[7] != null -> {
                val (cleanUrl, trailing) = trimTrailingUrlPunctuation(g[7]!!.value)
                val host = webLinkHost(cleanUrl)
                if (host == null) {
                    append(g[7]!!.value)
                } else {
                    withLink(
                        LinkAnnotation.Clickable(
                            tag = cleanUrl,
                            styles = TextLinkStyles(SpanStyle(color = accent)),
                            linkInteractionListener = { onLink(cleanUrl) },
                        ),
                    ) { append(cleanUrl) }
                    append(trailing)
                }
            }
        }
        last = m.range.last + 1
    }
    if (last < source.length) {
        appendTextWithCitations(
            text = source.substring(last),
            citationMap = citationMap,
            citationInk = citationInk,
            accentSoft = accentSoft,
            onCitationClick = onCitationClick,
            highlightQuery = highlightQuery,
        )
    }
}

/** Домен http(s)-ссылки; другая схема или битый адрес — null (ссылка не нажимается). */
internal fun webLinkHost(url: String): String? = runCatching {
    val uri = URI(url)
    uri.host?.takeIf { uri.scheme?.lowercase() in setOf("http", "https") && it.isNotBlank() }?.removePrefix("www.")
}.getOrNull()

private fun openHttpLink(context: Context, url: String) {
    if (webLinkHost(url) == null) return
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}
