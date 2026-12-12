package com.dsh

import com.dsh.core.model.WorkspacePathGuard
import java.io.File
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI

/**
 * Адреса встроенного браузера. Политика та же, что в `network_security_config`: открытый HTTP — только
 * для сервера на телефоне (`localhost`, `127.0.0.1`, `[::1]`), остальное — HTTPS. Внутренние порты DSH
 * (`blockedPorts`: Host, Bridge, Proxy) заблокированы и для HTTP, и для HTTPS на всех формах loopback/wildcard
 * адресов (`localhost`, `*.localhost`, `127.0.0.0/8`, `0.0.0.0/8`, `::1`, `::`, `::ffff:127.0.0.1`,
 * integer/hex/octal IPv4). Файлы рабочей папки открываются по виртуальному адресу [WORKSPACE_ORIGIN]
 * и отдаются только изнутри неё через [WorkspacePathGuard].
 */
object BrowserUrls {
    const val WORKSPACE_HOST = "dsh.workspace"
    const val WORKSPACE_ORIGIN = "https://$WORKSPACE_HOST/"
    const val CANVAS_HOST = "dsh.canvas"
    const val CANVAS_ORIGIN = "https://$CANVAS_HOST/"

    private val LOOPBACK = setOf("localhost", "127.0.0.1", "[::1]", "::1")
    private val CANVAS_UUID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    private val IPV4_INPUT = Regex("""^(\d{1,3}(?:\.\d{1,3}){3})(?::\d+)?(?:/.*)?$""")
    private val LOCALHOST_INPUT = Regex("""^localhost(?::\d+)?(?:/.*)?$""", RegexOption.IGNORE_CASE)

    /** Виртуальный адрес staged-артефакта Live Canvas. */
    fun canvasUrl(id: String): String {
        require(CANVAS_UUID.matches(id)) { "Invalid canvas id" }
        return "${CANVAS_ORIGIN}artifact/$id"
    }

    /** Извлечь UUID из пути `/artifact/<uuid>` виртуального origin [CANVAS_ORIGIN]. */
    fun parseCanvasId(path: String?): String? {
        val clean = path?.trim()?.removePrefix("/") ?: return null
        if (!clean.startsWith("artifact/")) return null
        val id = clean.removePrefix("artifact/")
        return id.takeIf { CANVAS_UUID.matches(it) }
    }

    /** Проверить, что URL относится к виртуальному origin [CANVAS_ORIGIN] с валидным UUID. */
    fun isCanvasUrl(url: String): Boolean {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        return uri.scheme?.equals("https", ignoreCase = true) == true &&
            uri.host?.equals(CANVAS_HOST, ignoreCase = true) == true &&
            parseCanvasId(uri.rawPath) != null
    }

    /** Сервер на этом телефоне (в Linux DSH): ему можно открытый HTTP. */
    fun isLoopback(host: String?): Boolean = host != null && host.lowercase() in LOOPBACK

    private fun normalizeHost(host: String?): String? =
        host?.trim()?.lowercase()?.removePrefix("[")?.removeSuffix("]")?.trimEnd('.')?.takeIf { it.isNotEmpty() }

    /**
     * Разобрать синтаксический IPv4-литерал (включая `127.1`, `2130706433`, `0x7f000001`, `0177.0.0.1`, `0`)
     * без DNS-запросов. Возвращает 32-битный IPv4 или `null`, если строка не IPv4-литерал.
     */
    private fun parseIpv4Literal(host: String): Long? {
        val parts = host.split('.')
        if (parts.isEmpty() || parts.size > 4 || parts.any { it.isEmpty() }) return null
        val nums = LongArray(parts.size)
        for (i in parts.indices) {
            val part = parts[i]
            val value = when {
                part.startsWith("0x") && part.length > 2 -> part.substring(2).toLongOrNull(16)
                part.startsWith("0") && part.length > 1 && part.all { it in '0'..'7' } -> part.substring(1).toLongOrNull(8)
                part.all { it in '0'..'9' } -> part.toLongOrNull(10)
                else -> null
            } ?: return null
            if (value < 0L) return null
            nums[i] = value
        }
        return when (nums.size) {
            1 -> if (nums[0] <= 0xFFFF_FFFFL) nums[0] else null
            2 -> if (nums[0] <= 0xFFL && nums[1] <= 0xFF_FFFFL) (nums[0] shl 24) or nums[1] else null
            3 -> if (nums[0] <= 0xFFL && nums[1] <= 0xFFL && nums[2] <= 0xFFFFL) (nums[0] shl 24) or (nums[1] shl 16) or nums[2] else null
            4 -> if (nums.all { it <= 0xFFL }) (nums[0] shl 24) or (nums[1] shl 16) or (nums[2] shl 8) or nums[3] else null
            else -> null
        }
    }

    /** Проверить синтаксический IPv6-литерал (только если содержит `:`, без DNS). */
    private fun parseIpv6Literal(host: String): InetAddress? {
        if (!host.contains(':')) return null
        if (!host.all { it in '0'..'9' || it in 'a'..'f' || it == ':' || it == '.' }) return null
        return runCatching { InetAddress.getByName("[$host]") }.getOrNull()
    }

    private fun isWildcardHost(host: String?): Boolean {
        val norm = normalizeHost(host) ?: return false
        parseIpv4Literal(norm)?.let { ip ->
            return ((ip ushr 24) and 0xFFL) == 0L
        }
        parseIpv6Literal(norm)?.let { addr ->
            if (addr.isAnyLocalAddress) return true
            if (addr is Inet4Address) {
                return (addr.address[0].toInt() and 0xFF) == 0
            }
            if (addr is Inet6Address) {
                val b = addr.address
                val isMapped = (0..9).all { b[it].toInt() == 0 } && b[10] == 0xFF.toByte() && b[11] == 0xFF.toByte()
                if (isMapped && (b[12].toInt() and 0xFF) == 0) return true
            }
        }
        return false
    }

    private fun isLocalOrWildcard(host: String?): Boolean {
        val norm = normalizeHost(host) ?: return false
        if (norm == "localhost" || norm.endsWith(".localhost")) return true
        parseIpv4Literal(norm)?.let { ip ->
            val firstOctet = (ip ushr 24) and 0xFFL
            return firstOctet == 127L || firstOctet == 0L
        }
        parseIpv6Literal(norm)?.let { addr ->
            if (addr.isLoopbackAddress || addr.isAnyLocalAddress) return true
            if (addr is Inet4Address) {
                val first = addr.address[0].toInt() and 0xFF
                return first == 127 || first == 0
            }
            if (addr is Inet6Address) {
                val b = addr.address
                val isMapped = (0..9).all { b[it].toInt() == 0 } && b[10] == 0xFF.toByte() && b[11] == 0xFF.toByte()
                if (isMapped) {
                    val first = b[12].toInt() and 0xFF
                    return first == 127 || first == 0
                }
            }
        }
        return false
    }

    /** Эффективный TCP-порт для URI (`80` для http, `443` для https). */
    fun effectivePort(uri: URI): Int = when {
        uri.port in 1..65535 -> uri.port
        uri.port != -1 -> -1
        uri.scheme?.equals("https", ignoreCase = true) == true -> 443
        uri.scheme?.equals("http", ignoreCase = true) == true -> 80
        else -> -1
    }

    private fun isBlockedInternalPort(uri: URI, blockedPorts: Set<Int>): Boolean {
        if (blockedPorts.isEmpty()) return false
        if (!isLocalOrWildcard(uri.host)) return false
        val port = effectivePort(uri)
        return port <= 0 || port in blockedPorts
    }

    private fun isPrivateOrLoopbackIpv4(ip: Long): Boolean {
        val a = (ip ushr 24) and 0xFFL
        val b = (ip ushr 16) and 0xFFL
        return a == 127L ||
            a == 10L ||
            (a == 192L && b == 168L) ||
            (a == 172L && b in 16L..31L) ||
            (a == 169L && b == 254L)
    }

    /**
     * Адрес из строки ввода: без схемы — `http://` для localhost/loopback и частных IPv4, `https://` для
     * доменов и публичных IPv4. null — пусто, не http(s) (`file:`, `intent:`, `javascript:`…),
     * открытый HTTP не на localhost, wildcard-адрес или обращение к заблокированному внутреннему порту DSH.
     */
    fun normalize(input: String, blockedPorts: Set<Int> = emptySet()): String? {
        val raw = input.trim()
        if (raw.isEmpty() || raw.any { it.isWhitespace() }) return null
        val ipv4Match = if (raw.contains("://")) null else IPV4_INPUT.matchEntire(raw)
        val withScheme = when {
            raw.contains("://") -> raw
            LOCALHOST_INPUT.matches(raw) || raw.startsWith("[::1]") -> "http://$raw"
            ipv4Match != null -> {
                val parsedIp = parseIpv4Literal(ipv4Match.groupValues[1]) ?: return null
                if (isPrivateOrLoopbackIpv4(parsedIp)) "http://$raw" else "https://$raw"
            }
            else -> "https://$raw"
        }
        val uri = runCatching { URI(withScheme) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host ?: return null
        if (host.equals(WORKSPACE_HOST, ignoreCase = true) || host.equals(CANVAS_HOST, ignoreCase = true)) return null
        if (isWildcardHost(host)) return null
        if (isBlockedInternalPort(uri, blockedPorts)) return null
        return when {
            scheme == "https" -> uri.toString()
            scheme == "http" && isLoopback(host) -> uri.toString()
            else -> null
        }
    }

    /** Можно ли открыть [url] внутри: https, http на localhost (кроме [blockedPorts]) или файл рабочей папки. */
    fun allowed(url: String, blockedPorts: Set<Int> = emptySet()): Boolean {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        val host = uri.host ?: return false
        if (host.equals(WORKSPACE_HOST, ignoreCase = true) || host.equals(CANVAS_HOST, ignoreCase = true)) return false
        if (isWildcardHost(host)) return false
        if (isBlockedInternalPort(uri, blockedPorts)) return false
        return when (uri.scheme?.lowercase()) {
            "https" -> true
            "http" -> isLoopback(host)
            else -> false
        }
    }

    /** Адрес файла рабочей папки: путь от корня, каждая часть закодирована. */
    fun workspaceUrl(root: File, file: File): String? {
        if (!WorkspacePathGuard.contains(root, file, allowRoot = false)) return null
        val base = runCatching { root.canonicalFile }.getOrNull() ?: return null
        val target = runCatching { file.canonicalFile }.getOrNull() ?: return null
        if (!target.path.startsWith(base.path + File.separator)) return null
        val rel = target.path.removePrefix(base.path + File.separator).split(File.separatorChar)
        return WORKSPACE_ORIGIN + rel.joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
    }

    /**
     * Файл для запроса к [WORKSPACE_ORIGIN]: только существующий обычный файл внутри [root]
     * без симлинков (`..`, ссылки и папки — null). Путь `/` → `index.html`.
     */
    fun resolveWorkspace(root: File, path: String): File? {
        val decoded = runCatching { java.net.URLDecoder.decode(path.replace("+", "%2B"), "UTF-8") }.getOrNull() ?: return null
        val rel = decoded.trimStart('/').ifEmpty { "index.html" }
        val target = WorkspacePathGuard.resolveInside(root, rel, allowRoot = false) ?: return null
        val file = if (target.isDirectory) {
            WorkspacePathGuard.resolveInside(root, "${rel.trimEnd('/')}/index.html", allowRoot = false)
        } else {
            target
        }
        return file?.takeIf { it.isFile && !WorkspacePathGuard.isSymlink(it) }
    }

    /** MIME по расширению для ответов рабочей папки; неизвестное — как двоичные данные. */
    fun mime(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "html", "htm" -> "text/html"
        "css" -> "text/css"
        "js", "mjs" -> "text/javascript"
        "json", "map" -> "application/json"
        "svg" -> "image/svg+xml"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "ico" -> "image/x-icon"
        "woff2" -> "font/woff2"
        "woff" -> "font/woff"
        "wasm" -> "application/wasm"
        "txt", "md" -> "text/plain"
        else -> "application/octet-stream"
    }
}
