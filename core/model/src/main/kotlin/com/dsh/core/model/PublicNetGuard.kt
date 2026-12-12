package com.dsh.core.model

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI

/**
 * Защита от SSRF и DNS-rebinding для прямых HTTP-клиентов и веб-фетчера.
 * Блокирует локальные, приватные, link-local, CGNAT, NAT64, Teredo, ULA и обфусцированные IP-адреса.
 */
object PublicNetGuard {
    private const val MAX_URL_CHARS = 4096

    /**
     * Проверить и нормализовать URL для удалённого запроса.
     * Разрешён только `https://` для публичных хостов; `http://` разрешён исключительно для явного loopback
     * (`127.0.0.1`, `localhost`, `::1`), когда [allowLoopback] == true (локальный Ollama).
     */
    fun validateRemoteHttpUrl(url: String, allowLoopback: Boolean = false): String? {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_URL_CHARS) return null
        if (trimmed.any { it.isISOControl() || it.isWhitespace() }) return null

        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "https" && scheme != "http") return null

        val rawAuthority = uri.rawAuthority?.takeIf { it.isNotBlank() } ?: return null
        if ('@' in rawAuthority || uri.rawUserInfo != null) return null

        val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
        val port = uri.port
        if (port != -1 && port !in 1..65535) return null

        val isLoopbackHost = isExplicitLoopbackHost(host)
        if (scheme == "http") {
            if (!allowLoopback || !isLoopbackHost) return null
        }

        if (isBlockedLiteralHost(host)) {
            if (!(allowLoopback && isLoopbackHost)) return null
        }

        return trimmed
    }

    /**
     * Проверить и нормализовать URL с опциональным разрешением явных LAN IPv4-адресов (RFC1918:
     * `10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`) для локальных серверов Ollama / LM Studio в домашней сети.
     *
     * Даже при `allowLan = true` жёстко блокируются:
     * - link-local / cloud metadata (`169.254.0.0/16`, `fe80::/10`),
     * - CGNAT (`100.64.0.0/10`), `0.0.0.0/8`, multicast (`224.0.0.0/4`, `ff00::/8`),
     * - IPv6 ULA (`fc00::/7`), IPv4-mapped IPv6 (`::ffff:*`), NAT64, Teredo, zone-id (`%`),
     * - обфусцированные IPv4 (octal/hex/integer/abbreviated/leading-zero),
     * - `userInfo` (`@`) и открытый `http://` на публичные WAN-домены/IP.
     */
    fun validateLanOrRemoteHttpUrl(
        url: String,
        allowLoopback: Boolean = false,
        allowLan: Boolean = false,
    ): String? {
        if (!allowLan) return validateRemoteHttpUrl(url, allowLoopback = allowLoopback)

        val trimmed = url.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_URL_CHARS) return null
        if (trimmed.any { it.isISOControl() || it.isWhitespace() }) return null

        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "https" && scheme != "http") return null

        val rawAuthority = uri.rawAuthority?.takeIf { it.isNotBlank() } ?: return null
        if ('@' in rawAuthority || uri.rawUserInfo != null) return null

        val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
        if ('%' in host) return null
        val port = uri.port
        if (port != -1 && port !in 1..65535) return null

        val isLoopbackHost = isExplicitLoopbackHost(host)
        val isLanHost = isExplicitLanIpv4Host(host)
        val allowedLocalOrLan = (allowLoopback && isLoopbackHost) || isLanHost

        if (scheme == "http" && !allowedLocalOrLan) return null
        if (isBlockedLiteralHost(host) && !allowedLocalOrLan) return null

        return trimmed
    }

    /** Принадлежат ли 4 байта IPv4 диапазонам RFC1918 (`10/8`, `172.16/12`, `192.168/16`). */
    fun isRfc1918Ipv4Bytes(bytes: ByteArray): Boolean {
        if (bytes.size != 4) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        return b0 == 10 ||
            (b0 == 172 && b1 in 16..31) ||
            (b0 == 192 && b1 == 168)
    }

    /**
     * Явный канонический 4-октетный десятичный LAN IPv4-хост (RFC1918).
     * Отклоняет octal (`012.0.0.1`), hex (`0xc0a80101`), integer (`3232235777`),
     * сокращённые (`192.168.1`), ведущие нули (`192.168.01.1`), скобки, точки на конце и IPv6.
     */
    fun isExplicitLanIpv4Host(host: String): Boolean {
        val bytes = parseCanonicalDecimalIpv4(host) ?: return false
        return isRfc1918Ipv4Bytes(bytes)
    }

    /** Является ли резолвленный [InetAddress] чистым IPv4-адресом RFC1918 (не `::ffff:*`, не link-local/multicast). */
    fun isRfc1918Address(address: InetAddress): Boolean =
        address is Inet4Address &&
            !address.isAnyLocalAddress &&
            !address.isLoopbackAddress &&
            !address.isLinkLocalAddress &&
            !address.isMulticastAddress &&
            isRfc1918Ipv4Bytes(address.address)

    private fun parseCanonicalDecimalIpv4(host: String): ByteArray? {
        val trimmed = host.trim()
        if (trimmed.isEmpty() || '[' in trimmed || ']' in trimmed || '%' in trimmed || ':' in trimmed) return null
        val parts = trimmed.split('.')
        if (parts.size != 4) return null
        val out = ByteArray(4)
        for (i in 0 until 4) {
            val p = parts[i]
            if (p.isEmpty() || p.length > 3 || (p.length > 1 && p[0] == '0') || p.any { it !in '0'..'9' }) {
                return null
            }
            val v = p.toIntOrNull() ?: return null
            if (v !in 0..255) return null
            out[i] = v.toByte()
        }
        return out
    }

    /** Явный loopback-хост (`127.0.0.1`, `localhost`, `::1`). */
    fun isExplicitLoopbackHost(host: String): Boolean {
        val clean = normalizeHost(host) ?: return false
        return clean == "localhost" || clean == "127.0.0.1" || clean == "::1" || clean == "0:0:0:0:0:0:0:1"
    }

    /**
     * Проверить хост синтаксически без обращения к DNS:
     * блокирует `localhost`, `.local`, `.internal`, одиночные метки без точки,
     * обфусцированные IPv4 (decimal integer `2130706433`, hex `0x7f000001`, octal `0177.0.0.1`,
     * сокращённый `127.1`), `0.0.0.0`, `::1`, `fc00::/7`, `fe80::/10`, `::ffff:...`, `64:ff9b::/96`.
     */
    fun isBlockedLiteralHost(host: String): Boolean {
        val clean = normalizeHost(host) ?: return true
        if (clean.isEmpty()) return true

        if (clean == "localhost" ||
            clean.endsWith(".localhost") ||
            clean.endsWith(".local") ||
            clean.endsWith(".internal") ||
            clean.endsWith(".localdomain") ||
            clean.endsWith(".home.arpa")
        ) {
            return true
        }

        if (':' in clean) {
            val bytes = parseIpv6Literal(clean) ?: return true
            return isRestrictedIpv6Bytes(bytes)
        }

        parseObscuredIpv4(clean)?.let { ipv4 ->
            return isRestrictedIpv4Bytes(ipv4)
        }

        if ('.' !in clean) return true

        val labels = clean.split('.')
        if (labels.any { it.isEmpty() || it.length > 63 || !DNS_LABEL_REGEX.matches(it) }) {
            return true
        }
        return false
    }

    /** Проверить резолвленный IP-адрес на приватность/ограниченность (RFC1918, loopback, CGNAT, ULA и т.д.). */
    fun isPrivateOrRestrictedAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress ||
            address.isLoopbackAddress ||
            address.isLinkLocalAddress ||
            address.isSiteLocalAddress ||
            address.isMulticastAddress
        ) {
            return true
        }
        return when (address) {
            is Inet4Address -> isRestrictedIpv4Bytes(address.address)
            is Inet6Address -> isRestrictedIpv6Bytes(address.address)
            else -> true
        }
    }

    private fun normalizeHost(host: String): String? {
        val trimmed = host.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() || it.isISOControl() }) return null
        if (trimmed.startsWith("[") && !trimmed.endsWith("]")) return null
        if (!trimmed.startsWith("[") && trimmed.endsWith("]")) return null
        val unbracketed = trimmed.removePrefix("[").removeSuffix("]")
        if ('[' in unbracketed || ']' in unbracketed) return null
        return unbracketed.substringBefore('%').trimEnd('.').lowercase()
    }

    private fun isRestrictedIpv4Bytes(bytes: ByteArray): Boolean {
        if (bytes.size != 4) return true
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        return when {
            b0 == 0 -> true // 0.0.0.0/8 ("this" network)
            b0 == 10 -> true // RFC1918 10.0.0.0/8
            b0 == 100 && b1 in 64..127 -> true // CGNAT 100.64.0.0/10
            b0 == 127 -> true // Loopback 127.0.0.0/8
            b0 == 169 && b1 == 254 -> true // Link-local / cloud metadata 169.254.0.0/16
            b0 == 172 && b1 in 16..31 -> true // RFC1918 172.16.0.0/12
            b0 == 192 && b1 == 0 && b2 == 0 -> true // IETF protocol 192.0.0.0/24
            b0 == 192 && b1 == 168 -> true // RFC1918 192.168.0.0/16
            b0 == 198 && (b1 == 18 || b1 == 19) -> true // Benchmark 198.18.0.0/15
            b0 >= 224 -> true // Multicast (224.0.0.0/4) + Reserved/Broadcast (240.0.0.0/4)
            else -> false
        }
    }

    private fun isRestrictedIpv6Bytes(bytes: ByteArray): Boolean {
        if (bytes.size != 16) return true
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        val b3 = bytes[3].toInt() and 0xFF

        if (bytes.all { it.toInt() == 0 }) return true // :: unspecified
        if ((0 until 15).all { bytes[it].toInt() == 0 } && (bytes[15].toInt() and 0xFF) == 1) return true // ::1 loopback

        // ::ffff:0:0/96 (IPv4-mapped IPv6) and ::/96 (IPv4-compatible IPv6)
        if ((0 until 10).all { bytes[it].toInt() == 0 }) {
            val w10 = bytes[10].toInt() and 0xFF
            val w11 = bytes[11].toInt() and 0xFF
            if ((w10 == 0xFF && w11 == 0xFF) || (w10 == 0x00 && w11 == 0x00)) {
                return true
            }
        }

        // NAT64 64:ff9b::/96 and local-use 64:ff9b:1::/48
        if (b0 == 0x00 && b1 == 0x64 && b2 == 0xFF && b3 == 0x9B) {
            if ((4 until 12).all { bytes[it].toInt() == 0 }) return true
            if ((bytes[4].toInt() and 0xFF) == 0x00 && (bytes[5].toInt() and 0xFF) == 0x01) return true
        }

        // Teredo 2001::/32
        if (b0 == 0x20 && b1 == 0x01 && b2 == 0x00 && b3 == 0x00) return true

        // 6to4 2002::/16 with embedded restricted IPv4
        if (b0 == 0x20 && b1 == 0x02) {
            val embedded = byteArrayOf(bytes[2], bytes[3], bytes[4], bytes[5])
            if (isRestrictedIpv4Bytes(embedded)) return true
        }

        if ((b0 and 0xFE) == 0xFC) return true // ULA fc00::/7
        if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return true // Link-local fe80::/10
        if (b0 == 0xFE && (b1 and 0xC0) == 0xC0) return true // Site-local fec0::/10
        if (b0 == 0xFF) return true // Multicast ff00::/8

        return false
    }

    /** Разбор стандартных и обфусцированных IPv4-литералов (decimal/octal/hex/abbreviated). */
    private fun parseObscuredIpv4(host: String): ByteArray? {
        val parts = host.split('.')
        if (parts.isEmpty() || parts.size > 4) return null
        val values = LongArray(parts.size)
        for (i in parts.indices) {
            val part = parts[i]
            if (part.isEmpty()) return null
            val parsed = parseNumericPart(part) ?: return null
            if (parsed < 0L) return null
            values[i] = parsed
        }
        val ipLong = when (values.size) {
            1 -> {
                if (values[0] > 0xFFFFFFFFL) return null
                values[0]
            }
            2 -> {
                if (values[0] > 0xFFL || values[1] > 0xFFFFFFL) return null
                (values[0] shl 24) or values[1]
            }
            3 -> {
                if (values[0] > 0xFFL || values[1] > 0xFFL || values[2] > 0xFFFFL) return null
                (values[0] shl 24) or (values[1] shl 16) or values[2]
            }
            4 -> {
                if (values.any { it > 0xFFL }) return null
                (values[0] shl 24) or (values[1] shl 16) or (values[2] shl 8) or values[3]
            }
            else -> return null
        }
        return byteArrayOf(
            ((ipLong shr 24) and 0xFFL).toByte(),
            ((ipLong shr 16) and 0xFFL).toByte(),
            ((ipLong shr 8) and 0xFFL).toByte(),
            (ipLong and 0xFFL).toByte(),
        )
    }

    private fun parseNumericPart(part: String): Long? {
        if (part.startsWith("0x") || part.startsWith("0X")) {
            val hex = part.substring(2)
            if (hex.isEmpty() || hex.length > 8 || hex.any { !isHexDigit(it) }) return null
            return hex.toLongOrNull(16)
        }
        if (part.length > 1 && part.startsWith('0')) {
            if (part.any { it !in '0'..'7' }) return null
            return part.toLongOrNull(8)
        }
        if (part.any { it !in '0'..'9' }) return null
        return part.toLongOrNull(10)
    }

    /** Чистый синтаксический разбор IPv6-литерала в 16 байт без DNS-запросов. */
    private fun parseIpv6Literal(host: String): ByteArray? {
        val compressionParts = host.split("::", limit = 3)
        if (compressionParts.size > 2) return null

        val leftGroups = parseHextetGroups(compressionParts[0]) ?: return null
        val rightGroups = if (compressionParts.size == 2) {
            parseHextetGroups(compressionParts[1]) ?: return null
        } else {
            emptyList()
        }

        val totalGroups = leftGroups.size + rightGroups.size
        if (compressionParts.size == 1 && totalGroups != 8) return null
        if (compressionParts.size == 2 && totalGroups >= 8) return null

        val missing = 8 - totalGroups
        val full = IntArray(8)
        var idx = 0
        for (g in leftGroups) full[idx++] = g
        repeat(missing) { full[idx++] = 0 }
        for (g in rightGroups) full[idx++] = g

        val out = ByteArray(16)
        for (i in 0 until 8) {
            out[i * 2] = ((full[i] shr 8) and 0xFF).toByte()
            out[i * 2 + 1] = (full[i] and 0xFF).toByte()
        }
        return out
    }

    private fun parseHextetGroups(segment: String): List<Int>? {
        if (segment.isEmpty()) return emptyList()
        val parts = segment.split(':')
        val groups = ArrayList<Int>(parts.size + 1)
        for (i in parts.indices) {
            val part = parts[i]
            if (part.isEmpty()) return null
            if ('.' in part) {
                if (i != parts.lastIndex) return null
                val ipv4 = parseStrictDecimalIpv4(part) ?: return null
                groups.add(((ipv4[0].toInt() and 0xFF) shl 8) or (ipv4[1].toInt() and 0xFF))
                groups.add(((ipv4[2].toInt() and 0xFF) shl 8) or (ipv4[3].toInt() and 0xFF))
            } else {
                if (part.length > 4 || part.any { !isHexDigit(it) }) return null
                val v = part.toIntOrNull(16) ?: return null
                groups.add(v)
            }
        }
        return groups
    }

    private fun parseStrictDecimalIpv4(text: String): ByteArray? {
        val parts = text.split('.')
        if (parts.size != 4) return null
        val out = ByteArray(4)
        for (i in 0 until 4) {
            val p = parts[i]
            if (p.isEmpty() || p.length > 3 || p.any { it !in '0'..'9' }) return null
            val v = p.toIntOrNull() ?: return null
            if (v !in 0..255) return null
            out[i] = v.toByte()
        }
        return out
    }

    private fun isHexDigit(ch: Char): Boolean = ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F'

    private val DNS_LABEL_REGEX = Regex("""^[a-z0-9](?:[a-z0-9\-]{0,61}[a-z0-9])?$""")
}
