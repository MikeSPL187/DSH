package com.dsh

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsh.core.designsystem.Dsh
import com.dsh.core.designsystem.DshFonts
import com.dsh.core.designsystem.DshGlyphs
import com.dsh.core.designsystem.DshSpace
import com.dsh.core.designsystem.kit.BtnKind
import com.dsh.core.designsystem.kit.KBtn
import com.dsh.core.model.parseBoundedJson
import com.dsh.core.protocol.optString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.SecureRandom

enum class DevToolsLevel { ERROR, WARN, NETWORK }

data class DevToolsEntry(
    val level: DevToolsLevel,
    val message: String,
    val source: String = "",
    val line: Int = 0,
    val timestamp: Long = System.currentTimeMillis(),
)

data class InspectedElement(
    val selector: String,
    val tag: String,
    val outerHtml: String,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val viewportWidth: Float,
    val viewportHeight: Float,
)

@Stable
class DevToolsState {
    private val _entries = mutableStateListOf<DevToolsEntry>()
    val entries: List<DevToolsEntry> get() = _entries

    var inspectedElement by mutableStateOf<InspectedElement?>(null)
    var inspectMode by mutableStateOf(false)
    var panelOpen by mutableStateOf(false)

    val badgeCount: Int get() = _entries.size

    fun record(
        level: DevToolsLevel,
        message: String,
        source: String = "",
        line: Int = 0,
        timestamp: Long = System.currentTimeMillis(),
    ) {
        val cleanMsg = message.trim().take(BrowserDevTools.MAX_MESSAGE_CHARS)
        if (cleanMsg.isEmpty()) return
        val cleanSrc = source.trim().take(256)
        val cleanLine = line.coerceAtLeast(0)
        val normMsg = normalizeDedupMessage(cleanMsg)
        for (i in _entries.lastIndex downTo maxOf(0, _entries.size - 8)) {
            val prev = _entries[i]
            if (kotlin.math.abs(timestamp - prev.timestamp) > DEDUP_WINDOW_MS) break
            if (prev.level == level &&
                normalizeDedupMessage(prev.message) == normMsg &&
                (cleanSrc.isEmpty() || prev.source.isEmpty() || prev.source == cleanSrc) &&
                (cleanLine == 0 || prev.line == 0 || prev.line == cleanLine)
            ) {
                return
            }
        }
        while (_entries.size >= BrowserDevTools.MAX_ENTRIES) {
            _entries.removeAt(0)
        }
        _entries.add(DevToolsEntry(level, cleanMsg, cleanSrc, cleanLine, timestamp))
    }

    private fun normalizeDedupMessage(msg: String): String =
        msg.removePrefix("Uncaught ").removePrefix("uncaught ").trim().lowercase()

    companion object {
        private const val DEDUP_WINDOW_MS = 1_000L
    }

    fun clear() {
        _entries.clear()
        inspectedElement = null
    }

    fun resetForNavigation() {
        inspectMode = false
        inspectedElement = null
    }
}

/**
 * Мобильный `DevTools Mini` для встроенного браузера (`BrowserScreen` / `:browser`):
 * - без `addJavascriptInterface` и без утечки `MessagePort` на `window`;
 * - строгая верификация целевого origin (`https://` с непустым хостом либо `http://` на loopback);
 * - кольцевой буфер ошибок консоли/сети (`MAX_ENTRIES = 100`, `<= 512` символов) и touch-инспектор DOM (`outerHTML <= 2048` байт).
 */
object BrowserDevTools {
    const val MAX_ENTRIES = 100
    const val MAX_MESSAGE_CHARS = 512
    const val MAX_OUTER_HTML_BYTES = 2048
    private const val INIT_PREFIX = "dsh-devtools-init:"

    private val json = Json { ignoreUnknownKeys = true }
    private val rng = SecureRandom()

    fun generateNonce(): String {
        val bytes = ByteArray(16).also { rng.nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /**
     * Строковая сериализация доверенного Web Origin (`scheme://authority`) для `postWebMessage`:
     * разрешены только `https://` с непустым хостом или `http://` на `BrowserUrls.isLoopback(host)`.
     * Для `about:blank`, `data:`, `blob:`, `javascript:`, `file:` и `"null"` возвращает `null`.
     */
    fun trustedTargetOriginString(pageUrl: String): String? {
        val raw = pageUrl.trim()
        if (raw.isEmpty() || raw.equals("null", ignoreCase = true)) return null
        val parsed = runCatching { URI(raw) }.getOrNull() ?: return null
        val scheme = parsed.scheme?.lowercase() ?: return null
        if (scheme != "https" && scheme != "http") return null
        if (!parsed.rawUserInfo.isNullOrEmpty()) return null
        val host = parsed.host?.takeIf { it.isNotBlank() } ?: return null
        if (scheme == "http" && !BrowserUrls.isLoopback(host)) return null
        val port = parsed.port
        if (port != -1 && port !in 1..65535) return null
        val defaultPort = if (scheme == "https") 443 else 80
        val portPart = if (port != -1 && port != defaultPort) ":$port" else ""
        return "$scheme://${host.lowercase()}$portPart"
    }

    /** Доверенный `Uri` (`scheme://authority`) для `WebView.postWebMessage`, либо `null` для opaque/недоверенных схем. */
    fun trustedTargetOrigin(pageUrl: String): Uri? {
        val originStr = trustedTargetOriginString(pageUrl) ?: return null
        return Uri.parse(originStr)
    }

    /** Обрезать строку строго до [maxBytes] UTF-8 байт без разрыва суррогатных пар и многобайтных символов. */
    fun truncateUtf8(text: String, maxBytes: Int = MAX_OUTER_HTML_BYTES): String {
        if (maxBytes <= 0 || text.isEmpty()) return ""
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        if (bytes.size <= maxBytes) return text
        var used = 0
        var idx = 0
        while (idx < text.length) {
            val cp = text.codePointAt(idx)
            val charCount = Character.charCount(cp)
            val cpBytes = when {
                cp <= 0x7F -> 1
                cp <= 0x7FF -> 2
                cp <= 0xFFFF -> 3
                else -> 4
            }
            if (used + cpBytes > maxBytes) break
            used += cpBytes
            idx += charCount
        }
        return text.substring(0, idx)
    }

    /**
     * Замыкающий JS-бутстрап: получает `MessagePort` однократно по секретному токену `dsh-devtools-init:<nonce>`,
     * хранит порт строго внутри лексического замыкания (никогда не записывает на `window`) и перехватывает
     * `error`, `unhandledrejection`, `fetch`, `XMLHttpRequest` и tap-инспекцию DOM в capture-фазе.
     */
    fun bootstrapScript(nonce: String): String {
        val safeNonce = nonce.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
        val expectedToken = "$INIT_PREFIX$safeNonce"
        return """
            (function(expectedToken) {
              var port = null;
              var inspectOn = false;
              var active = true;
              function clipChars(s, max) {
                var str = String(s == null ? '' : s);
                return str.length > max ? str.slice(0, max) : str;
              }
              function clipUtf8(s, maxBytes) {
                var str = String(s == null ? '' : s);
                if (typeof TextEncoder === 'undefined') return str.slice(0, Math.floor(maxBytes / 3));
                var enc = new TextEncoder();
                if (enc.encode(str).length <= maxBytes) return str;
                var lo = 0, hi = str.length;
                while (lo < hi) {
                  var mid = (lo + hi + 1) >> 1;
                  if (enc.encode(str.slice(0, mid)).length <= maxBytes) lo = mid;
                  else hi = mid - 1;
                }
                var out = str.slice(0, lo);
                if (out.length > 0) {
                  var last = out.charCodeAt(out.length - 1);
                  if (last >= 0xD800 && last <= 0xDBFF) out = out.slice(0, -1);
                }
                return out;
              }
              function post(obj) {
                if (!active || !port) return;
                try { port.postMessage(JSON.stringify(obj)); } catch (_) {}
              }
              function sendEntry(level, msg, src, line) {
                post({
                  type: 'entry',
                  level: level,
                  message: clipChars(msg, $MAX_MESSAGE_CHARS),
                  source: clipChars(src || '', 256),
                  line: Number(line || 0)
                });
              }
              function cssSelectorOf(el) {
                if (!el || !el.tagName) return 'unknown';
                var parts = [];
                var cur = el;
                var depth = 0;
                while (cur && cur.nodeType === 1 && depth < 4) {
                  var seg = cur.tagName.toLowerCase();
                  if (cur.id) {
                    seg += '#' + clipChars(cur.id, 48);
                    parts.unshift(seg);
                    break;
                  }
                  if (cur.classList && cur.classList.length > 0) {
                    var cls = [];
                    for (var i = 0; i < Math.min(2, cur.classList.length); i++) {
                      if (cur.classList[i]) cls.push(clipChars(cur.classList[i], 32));
                    }
                    if (cls.length) seg += '.' + cls.join('.');
                  }
                  parts.unshift(seg);
                  cur = cur.parentElement;
                  depth++;
                }
                return clipChars(parts.join(' > '), 180);
              }
              function installHooks() {
                window.addEventListener('error', function(e) {
                  if (!active) return;
                  var msg = e && e.message ? e.message : 'Script error';
                  sendEntry('ERROR', msg, e && e.filename || '', e && e.lineno || 0);
                }, true);
                window.addEventListener('unhandledrejection', function(e) {
                  if (!active) return;
                  var r = e && e.reason;
                  var txt = r && (r.stack || r.message) ? (r.stack || r.message) : String(r);
                  sendEntry('ERROR', 'Unhandled rejection: ' + txt, '', 0);
                });
                if (typeof window.fetch === 'function') {
                  var origFetch = window.fetch;
                  window.fetch = function(input, init) {
                    var method = (init && init.method) || (input && input.method) || 'GET';
                    var u = typeof input === 'string' ? input : (input && input.url ? input.url : '');
                    return origFetch.apply(this, arguments).then(function(res) {
                      return res;
                    }, function(err) {
                      sendEntry('NETWORK', method + ' ' + u + ' -> ' + (err && err.message || String(err)), u, 0);
                      throw err;
                    });
                  };
                }
                if (typeof XMLHttpRequest !== 'undefined' && typeof WeakMap !== 'undefined') {
                  var meta = new WeakMap();
                  var origOpen = XMLHttpRequest.prototype.open;
                  var origSend = XMLHttpRequest.prototype.send;
                  XMLHttpRequest.prototype.open = function(method, url) {
                    try { meta.set(this, { m: String(method || 'GET'), u: String(url || '') }); } catch (_) {}
                    return origOpen.apply(this, arguments);
                  };
                  XMLHttpRequest.prototype.send = function() {
                    var xhr = this;
                    var info = meta.get(xhr) || { m: 'XHR', u: '' };
                    xhr.addEventListener('error', function() {
                      if (!xhr.status) {
                        sendEntry('NETWORK', info.m + ' ' + info.u + ' -> XHR network error', info.u, 0);
                      }
                    });
                    return origSend.apply(this, arguments);
                  };
                }
                document.addEventListener('click', function(e) {
                  if (!active || !inspectOn) return;
                  var target = e.target && e.target.nodeType === 1 ? e.target : (e.target && e.target.parentElement);
                  if (!target) return;
                  e.preventDefault();
                  e.stopPropagation();
                  if (typeof e.stopImmediatePropagation === 'function') e.stopImmediatePropagation();
                  inspectOn = false;
                  var r = target.getBoundingClientRect();
                  var vw = Math.max(1, window.innerWidth || document.documentElement.clientWidth || 1);
                  var vh = Math.max(1, window.innerHeight || document.documentElement.clientHeight || 1);
                  post({
                    type: 'inspect',
                    selector: cssSelectorOf(target),
                    tag: String(target.tagName || '').toLowerCase(),
                    outerHtml: clipUtf8(target.outerHTML || '', $MAX_OUTER_HTML_BYTES),
                    x: r.left, y: r.top, w: r.width, h: r.height, vw: vw, vh: vh
                  });
                }, true);
              }
              function onInit(ev) {
                if (!ev || ev.data !== expectedToken || !ev.ports || !ev.ports[0]) return;
                if (typeof ev.stopImmediatePropagation === 'function') ev.stopImmediatePropagation();
                window.removeEventListener('message', onInit, true);
                port = ev.ports[0];
                port.onmessage = function(msg) {
                  try {
                    var cmd = JSON.parse(String(msg && msg.data || '{}'));
                    if (cmd.cmd === 'inspect') inspectOn = Boolean(cmd.on);
                    else if (cmd.cmd === 'teardown') { inspectOn = false; active = false; port = null; }
                  } catch (_) {}
                };
                installHooks();
              }
              window.addEventListener('message', onInit, true);
            })('$expectedToken');
        """.trimIndent()
    }

    /** Безопасный разбор сообщения от `WebMessagePort` через [parseBoundedJson]. */
    fun handlePortMessage(raw: String, state: DevToolsState) {
        if (raw.isBlank() || raw.length > 16_384) return
        val obj = runCatching { json.parseBoundedJson(raw) as? JsonObject }.getOrNull() ?: return
        when (obj.optString("type")) {
            "entry" -> {
                val level = when (obj.optString("level")?.uppercase()) {
                    "WARN", "WARNING" -> DevToolsLevel.WARN
                    "NETWORK" -> DevToolsLevel.NETWORK
                    else -> DevToolsLevel.ERROR
                }
                val msg = obj.optString("message").orEmpty()
                val src = obj.optString("source").orEmpty()
                val line = (obj["line"] as? JsonPrimitive)?.intOrNull ?: 0
                state.record(level, msg, src, line)
            }
            "inspect" -> {
                val selector = obj.optString("selector").orEmpty().take(180).ifBlank { "element" }
                val tag = obj.optString("tag").orEmpty().take(48).ifBlank { "div" }
                val outerHtml = truncateUtf8(obj.optString("outerHtml").orEmpty(), MAX_OUTER_HTML_BYTES)
                val x = ((obj["x"] as? JsonPrimitive)?.doubleOrNull ?: 0.0).toFloat()
                val y = ((obj["y"] as? JsonPrimitive)?.doubleOrNull ?: 0.0).toFloat()
                val w = ((obj["w"] as? JsonPrimitive)?.doubleOrNull ?: 0.0).toFloat().coerceAtLeast(0f)
                val h = ((obj["h"] as? JsonPrimitive)?.doubleOrNull ?: 0.0).toFloat().coerceAtLeast(0f)
                val vw = ((obj["vw"] as? JsonPrimitive)?.doubleOrNull ?: 1.0).toFloat().coerceAtLeast(1f)
                val vh = ((obj["vh"] as? JsonPrimitive)?.doubleOrNull ?: 1.0).toFloat().coerceAtLeast(1f)
                state.inspectedElement = InspectedElement(selector, tag, outerHtml, x, y, w, h, vw, vh)
                state.inspectMode = false
                state.panelOpen = true
            }
        }
    }

    /** Сформировать структурированный Markdown-отчёт для отправки в чат агенту или LLM. */
    fun formatMarkdownReport(
        pageUrl: String,
        inspected: InspectedElement?,
        entries: List<DevToolsEntry>,
    ): String {
        val sb = StringBuilder()
        sb.append("### DevTools Mini · `").append(pageUrl.trim().take(512)).append("`\n")
        if (inspected != null) {
            sb.append("\n**Selected Element**: `").append(inspected.selector).append("`")
            sb.append(" (").append(inspected.width.toInt()).append('×').append(inspected.height.toInt()).append(")\n")
            val html = truncateUtf8(inspected.outerHtml.trim(), MAX_OUTER_HTML_BYTES)
            if (html.isNotEmpty()) {
                sb.append("```html\n").append(html).append("\n```\n")
            }
        }
        if (entries.isNotEmpty()) {
            sb.append("\n**Console & Network (").append(entries.size).append(")**:\n")
            entries.takeLast(MAX_ENTRIES).forEach { entry ->
                val loc = if (entry.source.isNotBlank()) {
                    " (${entry.source}${if (entry.line > 0) ":${entry.line}" else ""})"
                } else ""
                sb.append("- `[").append(entry.level.name).append("]` ")
                    .append(entry.message.replace('\n', ' ').take(MAX_MESSAGE_CHARS))
                    .append(loc)
                    .append('\n')
            }
        }
        if (inspected == null && entries.isEmpty()) {
            sb.append("\n_No console or network errors captured._\n")
        }
        return sb.toString().trim().take(IncomingShare.MAX_INCOMING_TEXT_CHARS)
    }

    /** Передать собранный Markdown-контекст из `:browser` в `MainActivity` с проверкой `EXTRA_INTERNAL_TOKEN`. */
    fun sendToMainActivity(context: Context, markdown: String) {
        val intent = Intent(context, MainActivity::class.java)
            .setAction(IncomingShare.ACTION_DEVTOOLS_CONTEXT)
            .putExtra(Intent.EXTRA_TEXT, markdown.take(IncomingShare.MAX_INCOMING_TEXT_CHARS))
            .putExtra(IncomingShare.EXTRA_INTERNAL_TOKEN, IncomingShare.internalToken(context))
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (context !is Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}

/** Compose-оверлей подсветки выбранного DOM-элемента поверх WebView (не перехватывает касания). */
@Composable
internal fun BrowserInspectHighlightOverlay(element: InspectedElement, modifier: Modifier = Modifier) {
    val accent = Dsh.colors.accent
    Canvas(modifier = modifier.fillMaxSize()) {
        val scale = size.width / element.viewportWidth.coerceAtLeast(1f)
        val rawLeft = element.x * scale
        val rawTop = element.y * scale
        val rawRight = (element.x + element.width) * scale
        val rawBottom = (element.y + element.height) * scale
        if (rawRight <= 0f || rawBottom <= 0f || rawLeft >= size.width || rawTop >= size.height) return@Canvas
        val left = rawLeft.coerceIn(0f, size.width)
        val top = rawTop.coerceIn(0f, size.height)
        val minDim = 4.dp.toPx()
        val w = (rawRight.coerceIn(left, size.width) - left).coerceAtLeast(minDim).coerceAtMost((size.width - left).coerceAtLeast(0f))
        val h = (rawBottom.coerceIn(top, size.height) - top).coerceAtLeast(minDim).coerceAtMost((size.height - top).coerceAtLeast(0f))
        if (w <= 0f || h <= 0f) return@Canvas
        val corner = CornerRadius(4.dp.toPx())
        drawRoundRect(color = accent.copy(alpha = 0.18f), topLeft = Offset(left, top), size = Size(w, h), cornerRadius = corner)
        drawRoundRect(color = accent, topLeft = Offset(left, top), size = Size(w, h), cornerRadius = corner, style = Stroke(width = 2.dp.toPx()))
    }
}

/** Кнопка открытия `DevTools Mini` в тулбаре браузера (>= 44 dp) со счётчиком ошибок. */
@Composable
internal fun DevToolsToolbarButton(active: Boolean, errorCount: Int, onClick: () -> Unit) {
    val c = Dsh.colors
    val desc = stringResource(R.string.dt_title)
    Box(
        modifier = Modifier
            .size(DshSpace.touch)
            .clip(CircleShape)
            .background(if (active) c.accentSoft else androidx.compose.ui.graphics.Color.Transparent)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = desc },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = DshGlyphs.Bug,
            contentDescription = null,
            tint = if (active) c.accent else if (errorCount > 0) c.danger else c.t2,
            modifier = Modifier.size(22.dp),
        )
        if (errorCount > 0) {
            Box(
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 4.dp, end = 3.dp)
                    .clip(CircleShape).background(c.dangerFill).padding(horizontal = 5.dp, vertical = 1.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (errorCount > 99) "99+" else errorCount.toString(),
                    style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.SemiBold, fontSize = 10.sp, lineHeight = 12.sp),
                    color = androidx.compose.ui.graphics.Color.White,
                    maxLines = 1,
                )
            }
        }
    }
}

/** Компактная панель `DevTools Mini` в нижней части экрана браузера. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DevToolsMiniPanel(
    pageUrl: String,
    state: DevToolsState,
    onSendToChat: ((String) -> Unit)?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Dsh.colors
    val inspected = state.inspectedElement
    val entries = state.entries
    val panelShape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)
    Column(
        modifier = modifier.fillMaxWidth().heightIn(max = 260.dp)
            .clip(panelShape).background(c.s1).border(1.dp, c.line, panelShape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(DshGlyphs.Bug, contentDescription = null, tint = c.accent, modifier = Modifier.size(18.dp))
            Text(
                text = stringResource(R.string.dt_title),
                style = TextStyle(fontFamily = DshFonts.display, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp, lineHeight = 18.sp),
                color = c.t1,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Box(Modifier.size(40.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClose), contentAlignment = Alignment.Center) {
                Icon(DshGlyphs.X, contentDescription = stringResource(R.string.dt_close), tint = c.t2, modifier = Modifier.size(18.dp))
            }
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            KBtn(
                text = stringResource(R.string.dt_clear),
                onClick = { state.clear() },
                kind = BtnKind.Ghost,
                height = 40.dp,
                radius = 12.dp,
                fontSize = 12.5.sp,
                horizontal = 10.dp,
                enabled = inspected != null || entries.isNotEmpty(),
            )
            if (onSendToChat != null) {
                KBtn(
                    text = stringResource(R.string.dt_send_to_chat),
                    onClick = { onSendToChat(BrowserDevTools.formatMarkdownReport(pageUrl, inspected, entries)) },
                    kind = BtnKind.Primary,
                    icon = DshGlyphs.Share,
                    height = 40.dp,
                    radius = 12.dp,
                    fontSize = 12.5.sp,
                    horizontal = 12.dp,
                )
            }
        }

        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (inspected != null) {
                Column(
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.s2)
                        .border(1.dp, c.accent.copy(alpha = 0.35f), RoundedCornerShape(12.dp)).padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(R.string.dt_selected_element, inspected.width.toInt(), inspected.height.toInt()),
                        style = TextStyle(fontFamily = DshFonts.body, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, lineHeight = 16.sp),
                        color = c.accent,
                    )
                    Text(
                        text = inspected.selector,
                        style = TextStyle(fontFamily = DshFonts.mono, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp),
                        color = c.t1,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (inspected.outerHtml.isNotBlank()) {
                        Text(
                            text = inspected.outerHtml,
                            style = TextStyle(fontFamily = DshFonts.mono, fontSize = 11.5.sp, lineHeight = 15.sp),
                            color = c.t2,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            if (inspected == null && entries.isEmpty()) {
                Text(
                    text = stringResource(R.string.dt_empty),
                    style = TextStyle(fontFamily = DshFonts.body, fontSize = 13.sp, lineHeight = 18.sp),
                    color = c.t3,
                    modifier = Modifier.padding(vertical = 10.dp),
                )
            } else {
                entries.asReversed().forEach { entry ->
                    val (badgeBg, badgeInk) = when (entry.level) {
                        DevToolsLevel.ERROR -> c.dangerSoft to c.danger
                        DevToolsLevel.WARN -> c.warnSoft to c.warn
                        DevToolsLevel.NETWORK -> c.accentSoft to c.accent
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(c.s2).padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = entry.level.name,
                            style = TextStyle(fontFamily = DshFonts.mono, fontWeight = FontWeight.SemiBold, fontSize = 10.5.sp, lineHeight = 14.sp),
                            color = badgeInk,
                            modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(badgeBg).padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = entry.message,
                                style = TextStyle(fontFamily = DshFonts.mono, fontSize = 12.sp, lineHeight = 16.sp),
                                color = c.t1,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (entry.source.isNotBlank()) {
                                val loc = if (entry.line > 0) "${entry.source}:${entry.line}" else entry.source
                                Text(loc, style = TextStyle(fontFamily = DshFonts.mono, fontSize = 11.sp, lineHeight = 14.sp), color = c.t3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
}
