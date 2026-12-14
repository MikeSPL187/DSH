package com.dsh

import com.dsh.core.model.WorkspacePathGuard
import com.dsh.core.model.parseBoundedJson
import com.dsh.core.protocol.optString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * Атомарное хранилище артефактов Live Canvas в `cacheDir/canvas-stage/<uuid>.json`.
 *
 * Основной процесс записывает артефакт в `cacheDir/canvas-stage/` и передаёт в `:browser`
 * только идентификатор UUID (без передачи больших payload через `Intent` Binder).
 * Процесс `:browser` читает файл, проверяет UUID и путь через [WorkspacePathGuard], и
 * отдаёт HTML-документ из виртуального origin `https://dsh.canvas/` со строгим CSP.
 */
object CanvasStage {
    const val STAGE_DIR = "canvas-stage"
    const val MAX_PAYLOAD_BYTES = 1024 * 1024 // 1 MiB
    // В худшем случае JSON-экранирование управляющих символов увеличивает 1 байт до 6 (\u00xx);
    // лимит конверта не должен отклонять валидный payload <= MAX_PAYLOAD_BYTES (DSH-207).
    const val MAX_ENVELOPE_BYTES = MAX_PAYLOAD_BYTES * 6 + 65_536
    const val MAX_STAGED_FILES = 24
    const val MAX_STAGE_AGE_MS = 24L * 60 * 60 * 1000

    /**
     * Строгая CSP для Live Canvas: без внешних сетевых запросов (`connect-src 'none'`),
     * без плагинов/фреймов/форм, разрешены только inline-скрипты и стили самого артефакта
     * и встроенные `data:`/`blob:` изображения.
     */
    const val CANVAS_CSP =
        "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data: blob:; connect-src 'none'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'"

    /**
     * Сверхстрогая CSP для изолированного рендера SVG без выполнения любых скриптов:
     * SVG рендерится как `data:image/svg+xml;base64,...` внутри `<img>`.
     */
    const val SVG_CANVAS_CSP =
        "default-src 'none'; img-src data:; style-src 'unsafe-inline'; script-src 'none'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'"

    fun cspFor(kind: String): String =
        if (normalizeKind(kind) == "svg") SVG_CANVAS_CSP else CANVAS_CSP

    private val uuidRegex = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    private val json = Json { ignoreUnknownKeys = true }

    data class StagedCanvas(
        val id: String,
        val kind: String,
        val code: String,
        val title: String,
        val dark: Boolean,
        val createdAt: Long,
    )

    /** Типизированный итог подготовки артефакта Canvas: отличает превышение лимита от сбоя диска (DSH-207). */
    sealed interface StageResult {
        data class Success(val artifact: StagedCanvas) : StageResult
        data object TooLarge : StageResult
        data class IoError(val reason: String) : StageResult
    }

    /** Безопасная обрезка строки без разреза суррогатной пары UTF-16 на границе [maxChars] (DSH-209). */
    internal fun truncateSafeUtf16(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        var end = maxChars
        if (end > 0 && Character.isHighSurrogate(text[end - 1])) {
            end--
        }
        return text.substring(0, end)
    }

    fun isValidId(id: String): Boolean = uuidRegex.matches(id)

    fun stageDir(cacheDir: File): File = File(cacheDir, STAGE_DIR)

    /**
     * Сохранить артефакт атомарно в `cacheDir/canvas-stage/<uuid>.json`.
     * Возвращает `null`, если payload превышает [MAX_PAYLOAD_BYTES] или запись не удалась.
     */
    fun stage(
        cacheDir: File,
        kind: String,
        code: String,
        title: String = "",
        dark: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ): StagedCanvas? = (stageResult(cacheDir, kind, code, title, dark, nowMs) as? StageResult.Success)?.artifact

    /**
     * Сохранить артефакт атомарно с точным различением [StageResult.TooLarge] и [StageResult.IoError] (DSH-207).
     */
    fun stageResult(
        cacheDir: File,
        kind: String,
        code: String,
        title: String = "",
        dark: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ): StageResult {
        val codeBytes = code.toByteArray(StandardCharsets.UTF_8)
        if (codeBytes.size > MAX_PAYLOAD_BYTES) return StageResult.TooLarge

        val normalizedKind = normalizeKind(kind)
        val safeTitle = truncateSafeUtf16(title.trim(), 120)
        val id = UUID.randomUUID().toString()
        val payloadObj = buildJsonObject {
            put("id", JsonPrimitive(id))
            put("kind", JsonPrimitive(normalizedKind))
            put("title", JsonPrimitive(safeTitle))
            put("code", JsonPrimitive(code))
            put("dark", JsonPrimitive(dark))
            put("createdAt", JsonPrimitive(nowMs))
        }
        val payloadBytes = payloadObj.toString().toByteArray(StandardCharsets.UTF_8)
        if (payloadBytes.size > MAX_ENVELOPE_BYTES) return StageResult.TooLarge

        val dir = stageDir(cacheDir)
        if (!dir.exists() && !dir.mkdirs()) return StageResult.IoError("cannot create canvas-stage directory")

        val target = File(dir, "$id.json")
        val tmp = File(dir, ".$id.tmp")
        return try {
            tmp.writeBytes(payloadBytes)
            try {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: Exception) {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
            if (nowMs > 0L) runCatching { target.setLastModified(nowMs) }
            pruneInternal(dir, nowMs, keepLimit = MAX_STAGED_FILES, protectedName = target.name)
            StageResult.Success(
                StagedCanvas(
                    id = id,
                    kind = normalizedKind,
                    code = code,
                    title = safeTitle,
                    dark = dark,
                    createdAt = nowMs,
                ),
            )
        } catch (e: Exception) {
            StageResult.IoError(e.message ?: "I/O error")
        } finally {
            if (tmp.exists()) runCatching { tmp.delete() }
        }
    }

    /** Загрузить staged-артефакт по строго проверенному UUID без выхода за пределы `canvas-stage/`. */
    fun load(cacheDir: File, id: String): StagedCanvas? {
        if (!isValidId(id)) return null
        val dir = stageDir(cacheDir)
        val file = WorkspacePathGuard.resolveInside(dir, "$id.json", allowRoot = false) ?: return null
        if (!file.isFile || WorkspacePathGuard.isSymlink(file)) return null
        if (file.length() > MAX_ENVELOPE_BYTES.toLong()) return null
        val rawBytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        if (rawBytes.size > MAX_ENVELOPE_BYTES) return null
        val raw = String(rawBytes, StandardCharsets.UTF_8)
        val obj = runCatching { json.parseBoundedJson(raw).jsonObject }.getOrNull() ?: return null
        return parseStagedObject(obj, expectedId = id)
    }

    /** Удалить устаревшие (`> MAX_STAGE_AGE_MS`) и лишние (`> keepLimit`) staged-файлы. */
    fun prune(
        dir: File,
        nowMs: Long = System.currentTimeMillis(),
        keepLimit: Int = MAX_STAGED_FILES,
    ) {
        pruneInternal(dir, nowMs, keepLimit, protectedName = null)
    }

    private fun pruneInternal(
        dir: File,
        nowMs: Long,
        keepLimit: Int,
        protectedName: String?,
    ) {
        if (!dir.isDirectory) return
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        val active = mutableListOf<File>()
        for (f in files) {
            val isProtected = protectedName != null && f.name == protectedName
            val isStaleTmp = f.name.endsWith(".tmp") && (nowMs - f.lastModified() > 60_000L)
            val isExpired = !isProtected && f.name.endsWith(".json") && (nowMs - f.lastModified() > MAX_STAGE_AGE_MS)
            if (isStaleTmp || isExpired) {
                runCatching { f.delete() }
            } else if (f.name.endsWith(".json")) {
                active += f
            }
        }
        val cap = keepLimit.coerceAtLeast(0)
        if (active.size > cap) {
            active.sortWith(
                compareByDescending<File> { protectedName != null && it.name == protectedName }
                    .thenByDescending { it.lastModified() },
            )
            for (extra in active.drop(cap)) {
                runCatching { extra.delete() }
            }
        }
    }

    private fun parseStagedObject(obj: JsonObject, expectedId: String): StagedCanvas? {
        val id = obj.optString("id")?.takeIf { it == expectedId } ?: return null
        val kind = normalizeKind(obj.optString("kind").orEmpty())
        val code = obj.optString("code") ?: return null
        val title = obj.optString("title").orEmpty()
        val dark = (obj["dark"] as? JsonPrimitive)?.booleanOrNull ?: false
        val createdAt = (obj["createdAt"] as? JsonPrimitive)?.longOrNull ?: 0L
        return StagedCanvas(id, kind, code, title, dark, createdAt)
    }

    fun normalizeKind(kind: String): String = when (kind.trim().lowercase()) {
        "htm", "html" -> "html"
        "svg" -> "svg"
        "mermaid", "mmd" -> "mermaid"
        "latex", "tex", "math", "katex" -> "latex"
        else -> "html"
    }
}

/**
 * Сборщик автономного HTML-документа для `:browser` Live Canvas (`https://dsh.canvas/`).
 *
 * Все режимы (`html`, `svg`, `mermaid`, `latex`) работают полностью офлайн при
 * `connect-src 'none'`, адаптируются под «Фарфор»/«Графит» (`color-scheme: light dark`),
 * используют `100dvh` и безопасную вставку DOM.
 */
object CanvasHtmlBuilder {

    fun buildDocument(artifact: CanvasStage.StagedCanvas, forceDark: Boolean = artifact.dark): String =
        when (CanvasStage.normalizeKind(artifact.kind)) {
            "html" -> buildHtmlDocument(artifact.code, artifact.title, forceDark)
            "svg" -> buildSvgDocument(artifact.code, artifact.title, forceDark)
            "mermaid" -> CanvasStageZoomAndTex.buildMermaidDocument(artifact.code, artifact.title, forceDark)
            "latex" -> CanvasStageZoomAndTex.buildLatexDocument(artifact.code, artifact.title, forceDark)
            else -> buildHtmlDocument(artifact.code, artifact.title, forceDark)
        }

    internal fun themeCss(dark: Boolean): String {
        val scheme = if (dark) "dark" else "light"
        return """
            :root {
              color-scheme: $scheme;
              --bg-light: #F6F6F9; --s1-light: #FFFFFF; --s2-light: #EFEFF4;
              --t1-light: #14141B; --t2-light: #4A4B58; --line-light: rgba(24,24,48,0.12); --accent-light: #5A4CF0;
              --bg-dark: #0E0F12; --s1-dark: #16171B; --s2-dark: #1E1F24;
              --t1-dark: #EDEDF2; --t2-dark: #A9AAB6; --line-dark: rgba(255,255,255,0.10); --accent-dark: #8B80FF;
              --bg: var(--bg-$scheme);
              --s1: var(--s1-$scheme);
              --s2: var(--s2-$scheme);
              --t1: var(--t1-$scheme);
              --t2: var(--t2-$scheme);
              --line: var(--line-$scheme);
              --accent: var(--accent-$scheme);
            }
            * { box-sizing: border-box; }
            html, body {
              margin: 0; padding: 0; min-height: 100dvh;
              background: var(--bg); color: var(--t1);
              font-family: system-ui, -apple-system, sans-serif;
              -webkit-text-size-adjust: 100%;
            }
        """.trimIndent()
    }

    private val HEAD_OPEN_REGEX = Regex("""<head\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val HTML_OPEN_REGEX = Regex("""<html\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val DOCTYPE_OPEN_REGEX = Regex("""<!DOCTYPE\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val TITLE_OPEN_REGEX = Regex("""<title\b""", RegexOption.IGNORE_CASE)

    private fun buildHtmlDocument(code: String, title: String, dark: Boolean): String {
        val trimmed = code.trim()
        val hasHtmlRoot = trimmed.startsWith("<!DOCTYPE", ignoreCase = true) ||
            trimmed.startsWith("<html", ignoreCase = true)
        val colorSchemeMeta = "<meta name=\"color-scheme\" content=\"${if (dark) "dark light" else "light dark"}\">"
        val safeTitleTag = title.trim().takeIf { it.isNotEmpty() }?.let { "<title>${escapeHtml(it)}</title>" }
        if (hasHtmlRoot) {
            val headInjection = if (safeTitleTag != null && !TITLE_OPEN_REGEX.containsMatchIn(trimmed)) {
                "$colorSchemeMeta\n$safeTitleTag"
            } else {
                colorSchemeMeta
            }
            // Вставляем <meta name="color-scheme"> (и <title>, если его нет) по <head\b[^>]*>, а при его отсутствии — после <html...> / <!DOCTYPE> (DSH-210).
            val headMatch = HEAD_OPEN_REGEX.find(trimmed)
            if (headMatch != null) {
                val at = headMatch.range.last + 1
                return trimmed.substring(0, at) + "\n$headInjection\n" + trimmed.substring(at)
            }
            val htmlMatch = HTML_OPEN_REGEX.find(trimmed)
            if (htmlMatch != null) {
                val at = htmlMatch.range.last + 1
                return trimmed.substring(0, at) + "\n<head>$headInjection</head>\n" + trimmed.substring(at)
            }
            val docMatch = DOCTYPE_OPEN_REGEX.find(trimmed)
            if (docMatch != null) {
                val at = docMatch.range.last + 1
                return trimmed.substring(0, at) + "\n<head>$headInjection</head>\n" + trimmed.substring(at)
            }
            return "<head>$headInjection</head>\n$trimmed"
        }
        val titleLine = if (safeTitleTag != null) "\n              $safeTitleTag" else ""
        return """
            <!DOCTYPE html>
            <html>
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width, initial-scale=1">
              $colorSchemeMeta$titleLine
              <style>
                ${themeCss(dark)}
                body { padding: 16px; }
              </style>
            </head>
            <body>
            $code
            </body>
            </html>
        """.trimIndent()
    }

    private val SVG_DOCTYPE_REGEX = Regex(
        """<!DOCTYPE\b[^>\[]*(?:\[[^\]]*\])?\s*>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val SVG_ENTITY_REGEX = Regex(
        """<!ENTITY\b[^>]*>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val SVG_FORBIDDEN_PAIRED_REGEX = Regex(
        """<(?:[a-zA-Z0-9_-]+:)?(script|foreignObject|iframe|object|embed|applet|handler)\b[^>]*>.*?</(?:[a-zA-Z0-9_-]+:)?\1\s*>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val SVG_FORBIDDEN_TAG_REGEX = Regex(
        """</?(?:[a-zA-Z0-9_-]+:)?(script|foreignObject|iframe|object|embed|applet|handler|base|meta|link)\b[^>]*>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val SVG_EVENT_ATTR_REGEX = Regex(
        """\s+on[a-zA-Z0-9_:-]+\s*=\s*(?:"[^"]*"|'[^']*'|[^\s/>]+)""",
        RegexOption.IGNORE_CASE,
    )
    private val SVG_URI_ATTR_REGEX = Regex(
        """\s+(?:[a-zA-Z0-9_-]+:)?(?:href|src|action|formaction|from|to|values)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s/>]+))""",
        RegexOption.IGNORE_CASE,
    )
    private val SVG_JS_URI_REGEX = Regex(
        """(?:javascript|vbscript)\s*:|data\s*:\s*text/html|expression\s*\(|@import""",
        RegexOption.IGNORE_CASE,
    )
    private val SVG_OPEN_TAG_REGEX = Regex(
        """<svg\b([^>]*)>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    internal fun sanitizeSvg(rawSvg: String): String? {
        val trimmed = rawSvg.trim()
        if (!SVG_OPEN_TAG_REGEX.containsMatchIn(trimmed)) return null
        var cleaned = SVG_DOCTYPE_REGEX.replace(trimmed, "")
        cleaned = SVG_ENTITY_REGEX.replace(cleaned, "")
        repeat(4) {
            val before = cleaned
            cleaned = SVG_FORBIDDEN_PAIRED_REGEX.replace(cleaned, "")
            cleaned = SVG_FORBIDDEN_TAG_REGEX.replace(cleaned, "")
            cleaned = SVG_EVENT_ATTR_REGEX.replace(cleaned, "")
            if (cleaned == before) return@repeat
        }
        cleaned = SVG_URI_ATTR_REGEX.replace(cleaned) { match ->
            val rawVal = match.groupValues[1].ifEmpty { match.groupValues[2] }.ifEmpty { match.groupValues[3] }
            val compact = rawVal.filterNot { it.isWhitespace() || it.code < 32 }.lowercase()
            val dangerous = compact.startsWith("javascript:") ||
                compact.startsWith("vbscript:") ||
                compact.startsWith("data:text/html") ||
                compact.startsWith("data:application/") ||
                compact.startsWith("http:") ||
                compact.startsWith("https:") ||
                compact.startsWith("file:") ||
                compact.contains("javascript:") ||
                compact.contains("&#")
            if (dangerous) "" else match.value
        }
        cleaned = SVG_JS_URI_REGEX.replace(cleaned, "")
        val openMatch = SVG_OPEN_TAG_REGEX.find(cleaned) ?: return null
        val attrs = openMatch.groupValues[1]
        if (!attrs.contains("xmlns=", ignoreCase = true)) {
            cleaned = cleaned.replaceRange(
                openMatch.range,
                "<svg xmlns=\"http://www.w3.org/2000/svg\"$attrs>",
            )
        }
        return cleaned
    }

    private fun buildSvgDocument(rawSvg: String, title: String, dark: Boolean): String {
        val safeTitle = escapeHtml(title.ifBlank { "SVG" })
        val sanitized = sanitizeSvg(rawSvg)
        val stageBody = if (sanitized != null) {
            val b64 = java.util.Base64.getEncoder().encodeToString(sanitized.toByteArray(StandardCharsets.UTF_8))
            """<img class="svg-img" src="data:image/svg+xml;base64,$b64" alt="$safeTitle">"""
        } else {
            """<pre class="fallback">${escapeHtml(rawSvg)}</pre>"""
        }
        return """
            <!DOCTYPE html>
            <html>
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width, initial-scale=1">
              <meta http-equiv="Content-Security-Policy" content="${CanvasStage.SVG_CANVAS_CSP}">
              <meta name="color-scheme" content="${if (dark) "dark light" else "light dark"}">
              <title>$safeTitle</title>
              <style>
                ${themeCss(dark)}
                body { display: flex; flex-direction: column; min-height: 100dvh; }
                .stage { flex: 1; overflow: auto; display: flex; align-items: center; justify-content: center; padding: 16px; }
                .svg-img { max-width: 100%; height: auto; display: block; }
                .fallback { max-width: 100%; overflow: auto; background: var(--s1); border: 1px solid var(--line); border-radius: 12px; padding: 14px; font-size: 13px; }
              </style>
            </head>
            <body>
              <div class="stage">$stageBody</div>
            </body>
            </html>
        """.trimIndent()
    }

    internal fun escapeHtml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")

    internal fun jsonJsString(text: String): String {
        val sb = StringBuilder(text.length + 16)
        sb.append('"')
        for (ch in text) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '<' -> sb.append("\\u003C")
                '>' -> sb.append("\\u003E")
                '&' -> sb.append("\\u0026")
                '\u2028' -> sb.append("\\u2028")
                '\u2029' -> sb.append("\\u2029")
                else -> sb.append(ch)
            }
        }
        sb.append('"')
        return sb.toString()
    }
}
