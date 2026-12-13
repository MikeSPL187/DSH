package com.dsh.core.protocol

import com.dsh.core.model.PublicNetGuard
import com.dsh.core.model.SecretScrubber
import com.dsh.core.model.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit

data class FetchedWebPage(
    val finalUrl: String,
    val domain: String,
    val title: String,
    val text: String,
)

/**
 * Защищённый HTTP GET фетчер веб-страниц:
 * - [SafePublicDns] против DNS-rebinding и приватных адресов;
 * - ручная обработка до [MAX_REDIRECTS] (3) редиректов с повторной проверкой `Location`;
 * - лимит чтения [MAX_BODY_BYTES] (512 KiB), фильтрация Content-Type, очистка HTML и [SecretScrubber].
 */
class SafeWebFetcher internal constructor(
    private val baseClient: OkHttpClient,
    private val allowLoopbackForTest: Boolean,
) {
    constructor(baseClient: OkHttpClient = OkHttpClient()) : this(baseClient, false)

    private val safeClient: OkHttpClient by lazy {
        baseClient.newBuilder()
            .cookieJar(okhttp3.CookieJar.NO_COOKIES)
            .followRedirects(false)
            .followSslRedirects(false)
            .dns(SafePublicDns(allowLoopback = allowLoopbackForTest, delegate = baseClient.dns))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    suspend fun fetch(url: String): Result<FetchedWebPage> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            val client = safeClient

            var currentUrl = PublicNetGuard.validateRemoteHttpUrl(url, allowLoopback = allowLoopbackForTest)
                ?: throw IOException("Blocked or invalid URL")

            for (hop in 0..MAX_REDIRECTS) {
                val request = Request.Builder()
                    .url(currentUrl)
                    .header("User-Agent", "Mozilla/5.0 (compatible; DSH/1.0)")
                    .header("Accept", "text/html,application/xhtml+xml,text/plain,application/json")
                    .get()
                    .build()

                client.newCall(request).await().use { response ->
                    if (response.code in REDIRECT_CODES) {
                        if (hop >= MAX_REDIRECTS) {
                            throw IOException("Too many redirects (> $MAX_REDIRECTS)")
                        }
                        val location = response.header("Location")?.trim()?.takeIf { it.isNotEmpty() }
                            ?: throw IOException("Redirect without Location header")
                        val resolved = currentUrl.toHttpUrlOrNull()?.resolve(location)?.toString()
                            ?: throw IOException("Invalid redirect Location")
                        currentUrl = PublicNetGuard.validateRemoteHttpUrl(resolved, allowLoopback = allowLoopbackForTest)
                            ?: throw IOException("Blocked redirect target")
                        return@use
                    }

                    if (!response.isSuccessful) {
                        throw IOException("HTTP ${response.code}")
                    }

                    val contentType = response.header("Content-Type").orEmpty()
                    val mime = contentType.substringBefore(';').trim().lowercase()
                    if (mime.isNotEmpty() && mime !in ALLOWED_CONTENT_TYPES) {
                        throw IOException("Unsupported content type: $mime")
                    }

                    val body = response.body ?: throw IOException("Empty response body")
                    val bytes = readBoundedBytes(body.byteStream(), MAX_BODY_BYTES)
                    val charset = resolveCharset(contentType)
                    val rawText = String(bytes, charset)

                    val isHtml = mime.isEmpty() || mime == "text/html" || mime == "application/xhtml+xml"
                    val title = if (isHtml) extractHtmlTitle(rawText) else ""
                    val extracted = if (isHtml) stripHtmlToText(rawText) else rawText
                    val cleanText = SecretScrubber.scrub(extracted).trim().take(MAX_TEXT_CHARS)
                    val cleanTitle = SecretScrubber.scrub(title).trim().take(240)
                    val domain = runCatching { URI(currentUrl).host?.lowercase()?.removePrefix("www.") }.getOrNull().orEmpty()

                    return@runSuspendCatching FetchedWebPage(
                        finalUrl = currentUrl,
                        domain = domain,
                        title = cleanTitle.ifEmpty { domain },
                        text = cleanText,
                    )
                }
            }
            throw IOException("Too many redirects (> $MAX_REDIRECTS)")
        }
    }

    private fun readBoundedBytes(stream: java.io.InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream(minOf(16_384, maxBytes))
        val buf = ByteArray(8192)
        var total = 0
        while (total < maxBytes) {
            val toRead = minOf(buf.size, maxBytes - total)
            val read = stream.read(buf, 0, toRead)
            if (read <= 0) break
            out.write(buf, 0, read)
            total += read
        }
        return out.toByteArray()
    }

    private fun resolveCharset(contentType: String): Charset {
        val match = CHARSET_REGEX.find(contentType) ?: return Charsets.UTF_8
        val name = match.groupValues[1].trim().trim('"', '\'')
        return runCatching { Charset.forName(name) }.getOrDefault(Charsets.UTF_8)
    }

    internal companion object {
        const val MAX_REDIRECTS = 3
        const val MAX_BODY_BYTES = 512 * 1024
        const val MAX_TEXT_CHARS = 12_000

        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val ALLOWED_CONTENT_TYPES = setOf(
            "text/html",
            "text/plain",
            "application/xhtml+xml",
            "application/json",
        )
        private val CHARSET_REGEX = Regex("""(?i)charset\s*=\s*([^\s;]+)""")
        private val TITLE_REGEX = Regex("""(?is)<title\b[^>]*>(.*?)</title>""")
        private val BLOCK_BREAK_REGEX = Regex("""(?is)</?(?:p|div|br|li|tr|h[1-6]|section|article|blockquote)\b[^>]*>""")
        private val INLINE_TAG_REGEX = Regex("""(?is)</?(?:b|i|u|s|em|strong|span|code|a|sub|sup|mark|small|abbr|cite|q|kbd|samp|var)\b[^>]*>""")
        private val TAG_REGEX = Regex("""<[^>]{0,2048}>""")
        private val MULTI_SPACE_REGEX = Regex("""[ \t\u000B\f]+""")
        private val MULTI_NEWLINE_REGEX = Regex("""\n{3,}""")
        private val NUMERIC_ENTITY_REGEX = Regex("""&#(x?[0-9a-fA-F]+);""")
        private val IGNORED_HTML_TAGS = listOf("script", "style", "noscript", "svg")

        private fun stripHtmlCommentsLinear(html: String): String {
            var idx = html.indexOf("<!--")
            if (idx < 0) return html
            val sb = StringBuilder(html.length)
            var pos = 0
            while (idx >= 0) {
                sb.append(html, pos, idx).append(' ')
                val end = html.indexOf("-->", idx + 4)
                if (end < 0) {
                    return sb.toString()
                }
                pos = end + 3
                idx = html.indexOf("<!--", pos)
            }
            sb.append(html, pos, html.length)
            return sb.toString()
        }

        private fun stripIgnoredTagBlocksLinear(html: String): String {
            var current = html
            for (tag in IGNORED_HTML_TAGS) {
                val openToken = "<$tag"
                val closeToken = "</$tag>"
                var search = current.indexOf(openToken, ignoreCase = true)
                if (search < 0) continue
                val sb = StringBuilder(current.length)
                var pos = 0
                while (search >= 0) {
                    val afterNameIdx = search + openToken.length
                    val nextChar = current.getOrNull(afterNameIdx)
                    val isTagMatch = nextChar == null || nextChar.isWhitespace() || nextChar == '>' || nextChar == '/'
                    if (!isTagMatch) {
                        sb.append(current, pos, afterNameIdx)
                        pos = afterNameIdx
                        search = current.indexOf(openToken, pos, ignoreCase = true)
                        continue
                    }
                    sb.append(current, pos, search).append(' ')
                    val openEnd = current.indexOf('>', afterNameIdx)
                    if (openEnd < 0) return sb.toString()
                    if (openEnd > afterNameIdx && current[openEnd - 1] == '/') {
                        pos = openEnd + 1
                    } else {
                        val closeStart = current.indexOf(closeToken, openEnd + 1, ignoreCase = true)
                        if (closeStart < 0) return sb.toString()
                        pos = closeStart + closeToken.length
                    }
                    search = current.indexOf(openToken, pos, ignoreCase = true)
                }
                sb.append(current, pos, current.length)
                current = sb.toString()
            }
            return current
        }

        fun extractHtmlTitle(html: String): String {
            val raw = TITLE_REGEX.find(html)?.groupValues?.getOrNull(1) ?: return ""
            return decodeEntities(TAG_REGEX.replace(raw, "")).replace(Regex("""\s+"""), " ").trim()
        }

        fun stripHtmlToText(html: String): String {
            var text = stripHtmlCommentsLinear(html)
            text = stripIgnoredTagBlocksLinear(text)
            text = BLOCK_BREAK_REGEX.replace(text, "\n")
            text = INLINE_TAG_REGEX.replace(text, "")
            text = TAG_REGEX.replace(text, " ")
            text = decodeEntities(text)
            text = text.lines()
                .map { MULTI_SPACE_REGEX.replace(it, " ").trim() }
                .joinToString("\n")
            return MULTI_NEWLINE_REGEX.replace(text, "\n\n").trim()
        }

        private fun decodeEntities(text: String): String {
            val named = text
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'")
            return NUMERIC_ENTITY_REGEX.replace(named) { m ->
                val raw = m.groupValues[1]
                val code = if (raw.startsWith("x", ignoreCase = true)) {
                    raw.substring(1).toIntOrNull(16)
                } else {
                    raw.toIntOrNull(10)
                }
                if (code != null && code in 32..0x10FFFF) {
                    String(Character.toChars(code))
                } else {
                    " "
                }
            }
        }
    }
}
