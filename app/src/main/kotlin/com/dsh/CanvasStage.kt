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
    const val MAX_ENVELOPE_BYTES = 1536 * 1024 // 1.5 MiB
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
    ): StagedCanvas? {
        val codeBytes = code.toByteArray(StandardCharsets.UTF_8)
        if (codeBytes.size > MAX_PAYLOAD_BYTES) return null

        val normalizedKind = normalizeKind(kind)
        val safeTitle = title.trim().take(120)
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
        if (payloadBytes.size > MAX_ENVELOPE_BYTES) return null

        val dir = stageDir(cacheDir)
        if (!dir.exists() && !dir.mkdirs()) return null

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
            StagedCanvas(
                id = id,
                kind = normalizedKind,
                code = code,
                title = safeTitle,
                dark = dark,
                createdAt = nowMs,
            )
        } catch (_: Exception) {
            null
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
            "html" -> buildHtmlDocument(artifact.code, forceDark)
            "svg" -> buildSvgDocument(artifact.code, artifact.title, forceDark)
            "mermaid" -> buildMermaidDocument(artifact.code, artifact.title, forceDark)
            "latex" -> buildLatexDocument(artifact.code, artifact.title, forceDark)
            else -> buildHtmlDocument(artifact.code, forceDark)
        }

    private fun themeCss(dark: Boolean): String {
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

    private fun buildHtmlDocument(code: String, dark: Boolean): String {
        val trimmed = code.trim()
        val hasHtmlRoot = trimmed.startsWith("<!DOCTYPE", ignoreCase = true) ||
            trimmed.startsWith("<html", ignoreCase = true)
        val colorSchemeMeta = "<meta name=\"color-scheme\" content=\"${if (dark) "dark light" else "light dark"}\">"
        if (hasHtmlRoot) {
            val headIdx = trimmed.indexOf("<head>", ignoreCase = true)
            return if (headIdx >= 0) {
                trimmed.substring(0, headIdx + 6) + "\n$colorSchemeMeta\n" + trimmed.substring(headIdx + 6)
            } else {
                trimmed
            }
        }
        return """
            <!DOCTYPE html>
            <html>
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width, initial-scale=1">
              $colorSchemeMeta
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

    private fun buildMermaidDocument(rawMermaid: String, title: String, dark: Boolean): String {
        val encoded = jsonJsString(rawMermaid)
        val safeTitle = escapeHtml(title.ifBlank { "Mermaid" })
        return """
            <!DOCTYPE html>
            <html>
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width, initial-scale=1">
              <meta name="color-scheme" content="${if (dark) "dark light" else "light dark"}">
              <title>$safeTitle</title>
              <style>
                ${themeCss(dark)}
                body { display: flex; flex-direction: column; min-height: 100dvh; }
                .bar { display: flex; gap: 8px; align-items: center; padding: 10px 14px; border-bottom: 1px solid var(--line); background: var(--s1); }
                .bar button { min-height: 40px; border: 1px solid var(--line); border-radius: 10px; background: var(--s2); color: var(--t1); font-size: 13px; padding: 0 12px; }
                .stage { flex: 1; overflow: auto; padding: 16px; }
                pre.src { display: none; background: var(--s1); border: 1px solid var(--line); border-radius: 12px; padding: 14px; overflow: auto; font-size: 13px; line-height: 1.5; }
                .show-src pre.src { display: block; }
                .show-src #diagram { display: none; }
                svg { max-width: 100%; height: auto; display: block; margin: 0 auto; }
              </style>
            </head>
            <body>
              <div class="bar">
                <button type="button" id="toggleSrc">Source</button>
              </div>
              <div class="stage">
                <div id="diagram"></div>
                <pre class="src" id="source"></pre>
              </div>
              <script>
                (function() {
                  var src = $encoded;
                  document.getElementById('source').textContent = src;
                  document.getElementById('toggleSrc').onclick = function() {
                    document.body.classList.toggle('show-src');
                  };
                  var lines = src.split(/\r?\n/).map(function(l) { return l.trim(); }).filter(function(l) { return l && l.indexOf('%%') !== 0; });
                  var header = (lines[0] || '').toLowerCase();
                  var ns = 'http://www.w3.org/2000/svg';
                  function el(tag, attrs, text) {
                    var n = document.createElementNS(ns, tag);
                    for (var k in attrs) n.setAttribute(k, String(attrs[k]));
                    if (text !== undefined) n.textContent = text;
                    return n;
                  }
                  var target = document.getElementById('diagram');
                  if (header.indexOf('sequencediagram') === 0) {
                    var actors = [], actorIdx = {}, msgs = [];
                    function ensureActor(a) {
                      if (actorIdx[a] === undefined) { actorIdx[a] = actors.length; actors.push(a); }
                    }
                    for (var i = 1; i < lines.length; i++) {
                      var pm = lines[i].match(/^(?:participant|actor)\s+([A-Za-z0-9_.-]+)(?:\s+as\s+(.+))?$/i);
                      if (pm) { ensureActor(pm[1]); continue; }
                      var mm = lines[i].match(/^([A-Za-z0-9_.-]+)\s*(-+>+|--+>+)\s*([A-Za-z0-9_.-]+)\s*:\s*(.*)$/);
                      if (mm) { ensureActor(mm[1]); ensureActor(mm[3]); msgs.push({ from: mm[1], to: mm[3], dashed: mm[2].indexOf('--') === 0, label: mm[4] }); }
                    }
                    var colW = 150, padX = 40, topY = 24, rowH = 52;
                    var w = Math.max(320, actors.length * colW + padX * 2);
                    var h = topY + 64 + Math.max(1, msgs.length) * rowH + 32;
                    var svg = el('svg', { viewBox: '0 0 ' + w + ' ' + h, width: w, height: h });
                    actors.forEach(function(a, idx) {
                      var x = padX + idx * colW + colW / 2;
                      svg.appendChild(el('line', { x1: x, y1: topY + 36, x2: x, y2: h - 20, stroke: 'var(--line)', 'stroke-width': 1.5, 'stroke-dasharray': '4 4' }));
                      svg.appendChild(el('rect', { x: x - 56, y: topY, width: 112, height: 34, rx: 10, fill: 'var(--s1)', stroke: 'var(--accent)', 'stroke-width': 1.5 }));
                      svg.appendChild(el('text', { x: x, y: topY + 21, 'text-anchor': 'middle', fill: 'var(--t1)', 'font-size': 13 }, a));
                    });
                    msgs.forEach(function(m, idx) {
                      var y = topY + 68 + idx * rowH;
                      var x1 = padX + actorIdx[m.from] * colW + colW / 2;
                      var x2 = padX + actorIdx[m.to] * colW + colW / 2;
                      svg.appendChild(el('line', { x1: x1, y1: y, x2: x2, y2: y, stroke: 'var(--accent)', 'stroke-width': 1.8, 'stroke-dasharray': m.dashed ? '5 4' : '' }));
                      var dir = x2 >= x1 ? -8 : 8;
                      svg.appendChild(el('polygon', { points: x2 + ',' + y + ' ' + (x2 + dir) + ',' + (y - 4) + ' ' + (x2 + dir) + ',' + (y + 4), fill: 'var(--accent)' }));
                      svg.appendChild(el('text', { x: (x1 + x2) / 2, y: y - 8, 'text-anchor': 'middle', fill: 'var(--t2)', 'font-size': 12 }, m.label));
                    });
                    target.appendChild(svg);
                    return;
                  }
                  // Flowchart / Graph / State fallback renderer
                  var nodes = {}, nodeOrder = [], edges = [];
                  var isLR = /\b(lr|rl)\b/.test(header);
                  function parseNode(tok) {
                    tok = tok.trim();
                    var m = tok.match(/^([A-Za-z0-9_.-]+)\s*(?:\[\"?([^\"]+?)\"?\]|\(\"?([^\"]+?)\"?\)|\{\"?([^\"]+?)\"?\})?$/);
                    if (!m) return null;
                    var id = m[1];
                    var lbl = m[2] || m[3] || m[4] || id;
                    if (!nodes[id]) { nodes[id] = { id: id, label: lbl }; nodeOrder.push(id); }
                    else if (m[2] || m[3] || m[4]) { nodes[id].label = lbl; }
                    return id;
                  }
                  for (var j = 1; j < lines.length; j++) {
                    var em = lines[j].match(/^(.+?)\s*(?:-->|==>|-.->|---)\s*(?:\|([^|]+)\|\s*)?(.+)$/);
                    if (em) {
                      var a = parseNode(em[1]), b = parseNode(em[3]);
                      if (a && b) edges.push({ from: a, to: b, label: (em[2] || '').trim() });
                    }
                  }
                  if (nodeOrder.length === 0) {
                    document.body.classList.add('show-src');
                    return;
                  }
                  var boxW = 160, boxH = 44, gapX = 56, gapY = 54, pad = 28;
                  var pos = {};
                  nodeOrder.forEach(function(id, idx) {
                    pos[id] = isLR
                      ? { x: pad + idx * (boxW + gapX), y: pad + (idx % 2) * 32 }
                      : { x: pad + (idx % 2) * 36, y: pad + idx * (boxH + gapY) };
                  });
                  var maxX = 320, maxY = 180;
                  nodeOrder.forEach(function(id) {
                    maxX = Math.max(maxX, pos[id].x + boxW + pad);
                    maxY = Math.max(maxY, pos[id].y + boxH + pad);
                  });
                  var fsvg = el('svg', { viewBox: '0 0 ' + maxX + ' ' + maxY, width: maxX, height: maxY });
                  edges.forEach(function(e) {
                    var p1 = pos[e.from], p2 = pos[e.to];
                    var x1 = isLR ? p1.x + boxW : p1.x + boxW / 2;
                    var y1 = isLR ? p1.y + boxH / 2 : p1.y + boxH;
                    var x2 = isLR ? p2.x : p2.x + boxW / 2;
                    var y2 = isLR ? p2.y + boxH / 2 : p2.y;
                    fsvg.appendChild(el('line', { x1: x1, y1: y1, x2: x2, y2: y2, stroke: 'var(--accent)', 'stroke-width': 1.8 }));
                    if (e.label) {
                      fsvg.appendChild(el('text', { x: (x1 + x2) / 2, y: (y1 + y2) / 2 - 6, 'text-anchor': 'middle', fill: 'var(--t2)', 'font-size': 11.5 }, e.label));
                    }
                  });
                  nodeOrder.forEach(function(id) {
                    var p = pos[id];
                    fsvg.appendChild(el('rect', { x: p.x, y: p.y, width: boxW, height: boxH, rx: 12, fill: 'var(--s1)', stroke: 'var(--accent)', 'stroke-width': 1.5 }));
                    fsvg.appendChild(el('text', { x: p.x + boxW / 2, y: p.y + 26, 'text-anchor': 'middle', fill: 'var(--t1)', 'font-size': 13 }, nodes[id].label.slice(0, 22)));
                  });
                  target.appendChild(fsvg);
                })();
              </script>
            </body>
            </html>
        """.trimIndent()
    }

    private fun buildLatexDocument(rawLatex: String, title: String, dark: Boolean): String {
        val unicode = com.dsh.feature.chat.TexUnicodeFallback.render(rawLatex)
        val safeUnicode = escapeHtml(unicode)
        val safeRaw = escapeHtml(rawLatex)
        val encoded = jsonJsString(com.dsh.feature.chat.TexUnicodeFallback.stripDelimiters(rawLatex))
        val safeTitle = escapeHtml(title.ifBlank { "LaTeX" })
        return """
            <!DOCTYPE html>
            <html>
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width, initial-scale=1">
              <meta name="color-scheme" content="${if (dark) "dark light" else "light dark"}">
              <title>$safeTitle</title>
              <style>
                ${themeCss(dark)}
                body { padding: 20px 16px; display: flex; flex-direction: column; gap: 16px; }
                .card { background: var(--s1); border: 1px solid var(--line); border-radius: 16px; padding: 20px; overflow-x: auto; }
                .math-display { font-size: clamp(1.25rem, 1rem + 2vw, 1.85rem); line-height: 1.6; text-align: center; }
                .unicode-fallback { font-family: ui-serif, Georgia, serif; font-size: 1.25rem; color: var(--t1); text-align: center; }
                details { background: var(--s1); border: 1px solid var(--line); border-radius: 12px; padding: 10px 14px; }
                summary { cursor: pointer; color: var(--t2); font-size: 13px; min-height: 36px; display: flex; align-items: center; }
                pre { margin: 8px 0 0; overflow-x: auto; font-size: 12.5px; color: var(--t2); }
              </style>
            </head>
            <body>
              <div class="card">
                <div id="mathOut" class="math-display"></div>
                <div id="unicodeOut" class="unicode-fallback">$safeUnicode</div>
              </div>
              <details>
                <summary>TeX</summary>
                <pre>$safeRaw</pre>
              </details>
              <script>
                (function() {
                  var src = $encoded;
                  var mathNs = 'http://www.w3.org/1998/Math/MathML';
                  function mEl(tag, text) {
                    var n = document.createElementNS(mathNs, tag);
                    if (text !== undefined) n.textContent = text;
                    return n;
                  }
                  var syms = {
                    alpha:'α',beta:'β',gamma:'γ',delta:'δ',epsilon:'ε',theta:'θ',lambda:'λ',mu:'μ',
                    pi:'π',sigma:'σ',tau:'τ',phi:'φ',omega:'ω',Gamma:'Γ',Delta:'Δ',Theta:'Θ',Lambda:'Λ',
                    Pi:'Π',Sigma:'Σ',Phi:'Φ',Omega:'Ω',times:'×',cdot:'·',pm:'±',le:'≤',leq:'≤',ge:'≥',
                    geq:'≥',ne:'≠',neq:'≠',approx:'≈',infty:'∞',sum:'∑',prod:'∏',int:'∫',partial:'∂',
                    nabla:'∇',to:'→',rightarrow:'→',leftarrow:'←',Rightarrow:'⇒',in:'∈',forall:'∀',exists:'∃'
                  };
                  function readGrp(s, idx) {
                    while (idx < s.length && s[idx] === ' ') idx++;
                    if (idx >= s.length) return ['', idx];
                    if (s[idx] !== '{') return [s[idx], idx + 1];
                    var d = 0, i = idx;
                    while (i < s.length) {
                      if (s[i] === '{') d++;
                      else if (s[i] === '}') { d--; if (d === 0) return [s.slice(idx + 1, i), i + 1]; }
                      i++;
                    }
                    return [s.slice(idx + 1), s.length];
                  }
                  function parse(s, depth) {
                    var row = mEl('mrow');
                    if (depth > 12) { row.appendChild(mEl('mi', s)); return row; }
                    var i = 0;
                    while (i < s.length) {
                      var ch = s[i];
                      if (ch === ' ' || ch === '\n' || ch === '\t') { i++; continue; }
                      if (ch === '\\') {
                        var j = i + 1;
                        while (j < s.length && /[A-Za-z]/.test(s[j])) j++;
                        var cmd = s.slice(i + 1, j);
                        i = j;
                        if (cmd === 'frac' || cmd === 'dfrac') {
                          var g1 = readGrp(s, i); var g2 = readGrp(s, g1[1]); i = g2[1];
                          var mf = mEl('mfrac');
                          mf.appendChild(parse(g1[0], depth + 1));
                          mf.appendChild(parse(g2[0], depth + 1));
                          row.appendChild(mf);
                        } else if (cmd === 'sqrt') {
                          var gs = readGrp(s, i); i = gs[1];
                          var ms = mEl('msqrt');
                          ms.appendChild(parse(gs[0], depth + 1));
                          row.appendChild(ms);
                        } else if (syms[cmd]) {
                          row.appendChild(mEl('mo', syms[cmd]));
                        } else if (cmd === 'text' || cmd === 'mathrm') {
                          var gt = readGrp(s, i); i = gt[1];
                          row.appendChild(mEl('mtext', gt[0]));
                        } else if (cmd && cmd !== 'left' && cmd !== 'right') {
                          row.appendChild(mEl('mi', cmd));
                        }
                      } else if ((ch === '^' || ch === '_') && row.lastChild) {
                        var base = row.removeChild(row.lastChild);
                        var g = readGrp(s, i + 1); i = g[1];
                        var node = mEl(ch === '^' ? 'msup' : 'msub');
                        node.appendChild(base);
                        node.appendChild(parse(g[0], depth + 1));
                        row.appendChild(node);
                      } else if (/[0-9.]/.test(ch)) {
                        var k = i;
                        while (k < s.length && /[0-9.]/.test(s[k])) k++;
                        row.appendChild(mEl('mn', s.slice(i, k)));
                        i = k;
                      } else if (/[+\-*/=<>(),\[\]|]/.test(ch)) {
                        row.appendChild(mEl('mo', ch));
                        i++;
                      } else if (ch === '{' || ch === '}') {
                        i++;
                      } else {
                        row.appendChild(mEl('mi', ch));
                        i++;
                      }
                    }
                    return row;
                  }
                  var math = mEl('math');
                  math.setAttribute('display', 'block');
                  math.appendChild(parse(src, 0));
                  var out = document.getElementById('mathOut');
                  out.appendChild(math);
                  document.getElementById('unicodeOut').style.display = 'none';
                })();
              </script>
            </body>
            </html>
        """.trimIndent()
    }

    private fun escapeHtml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")

    private fun jsonJsString(text: String): String {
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
