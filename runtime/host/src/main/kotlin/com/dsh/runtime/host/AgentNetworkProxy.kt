package com.dsh.runtime.host

import com.dsh.runtime.bridge.BridgeAuth
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.Semaphore
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Сеть агента (G-50): HTTP(S)-прокси в процессе приложения на 127.0.0.1.
 *
 * Защита от DNS rebinding и SSRF: резолвит DNS один раз через [resolve], блокирует loopback,
 * link-local, RFC1918, CGNAT, IPv6 ULA и IPv4-mapped IPv6, подключается напрямую к проверенному IP,
 * перезаписывает заголовок `Host:` по `uri.host`, ограничивает время чтения заголовка и простоя `pipe()`,
 * использует ограниченный пул потоков и закрывает все активные сокеты при [stop].
 */
class AgentNetworkProxy(
    private val decide: (host: String) -> Boolean,
    private val onBlocked: (host: String) -> Unit = {},
    private val connect: ((host: String, port: Int) -> Socket)? = null,
    private val resolve: (String) -> Array<InetAddress> = DEFAULT_RESOLVER,
    private val connectAddress: (InetAddress, Int) -> Socket = { address, port ->
        Socket().apply {
            tcpNoDelay = true
            connect(InetSocketAddress(address, port), CONNECT_TIMEOUT_MS)
        }
    },
    private val headerTimeoutMs: Int = HEADER_TIMEOUT_MS,
) {
    /** Пароль прокси: другие приложения на телефоне через этот порт не ходят. */
    val token: String = BridgeAuth.newToken()

    private data class CachedDnsEntry(
        val addresses: Array<InetAddress>,
        val expiresAtNanos: Long,
    )

    private data class ParsedHead(
        val head: String,
        val leftover: ByteArray,
        val leftoverOffset: Int,
        val leftoverLength: Int,
    )

    private val useDnsCache: Boolean = (resolve === DEFAULT_RESOLVER)
    private val dnsCache = ConcurrentHashMap<String, CachedDnsEntry>()
    private var server: ServerSocket? = null
    private val permits = Semaphore(MAX_CLIENTS)
    private val activeSockets = ConcurrentHashMap.newKeySet<Socket>()
    private var clientExecutor: ThreadPoolExecutor? = null
    private var pipeExecutor: ThreadPoolExecutor? = null

    @Volatile
    private var running = false

    val port: Int get() = server?.localPort ?: 0

    /** Адрес для переменных окружения Host: `http://dsh:<token>@127.0.0.1:<port>`. */
    val url: String get() = "http://$USER:$token@127.0.0.1:$port"

    @Synchronized
    fun start(): Int {
        server?.let { return it.localPort }
        val socket = ServerSocket()
        socket.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        server = socket
        running = true
        val clients = ThreadPoolExecutor(
            0, MAX_CLIENTS, 30, TimeUnit.SECONDS, SynchronousQueue(),
        ) { r -> Thread(r, "dsh-agent-proxy").apply { isDaemon = true } }
        val pipes = ThreadPoolExecutor(
            0, MAX_CLIENTS, 30, TimeUnit.SECONDS, SynchronousQueue(),
        ) { r -> Thread(r, "dsh-agent-proxy-down").apply { isDaemon = true } }
        clientExecutor = clients
        pipeExecutor = pipes
        Thread({
            while (running && !socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: IOException) {
                    break
                }
                if (!permits.tryAcquire()) {
                    runCatching { client.close() }
                    continue
                }
                try {
                    clients.execute {
                        activeSockets.add(client)
                        try {
                            handle(client)
                        } catch (_: Exception) {
                        } finally {
                            activeSockets.remove(client)
                            runCatching { client.close() }
                            permits.release()
                        }
                    }
                } catch (_: RejectedExecutionException) {
                    permits.release()
                    runCatching { client.close() }
                }
            }
        }, "dsh-agent-proxy-accept").apply { isDaemon = true }.start()
        return socket.localPort
    }

    @Synchronized
    fun stop() {
        running = false
        runCatching { server?.close() }
        server = null
        activeSockets.forEach { runCatching { it.close() } }
        activeSockets.clear()
        dnsCache.clear()
        clientExecutor?.shutdownNow()
        pipeExecutor?.shutdownNow()
        clientExecutor = null
        pipeExecutor = null
    }

    private fun handle(client: Socket) {
        runCatching { client.tcpNoDelay = true }
        val input = client.getInputStream()
        val output = client.getOutputStream()
        val parsedHead = readHead(client, input) ?: return
        val head = parsedHead.head
        val lines = head.split("\r\n")
        val parts = lines.first().split(' ')
        if (parts.size != 3) return reply(output, 400, "Bad Request")
        val (method, target, version) = parts
        if (!METHOD_RE.matches(method) || (version != "HTTP/1.1" && version != "HTTP/1.0")) {
            return reply(output, 400, "Bad Request")
        }
        val headers = lines.drop(1).filter { ':' in it }
        val auth = headers.firstOrNull { it.startsWith("Proxy-Authorization:", ignoreCase = true) }
            ?.substringAfter(':')?.trim()
        if (!authorized(auth)) {
            return reply(output, 407, "Proxy Authentication Required", "Proxy-Authenticate: Basic realm=\"dsh\"\r\n")
        }
        if (method.equals("CONNECT", ignoreCase = true)) {
            if (':' !in target) return reply(output, 400, "Bad Request")
            val host = target.substringBeforeLast(':').removePrefix("[").removeSuffix("]")
            val port = target.substringAfterLast(':').toIntOrNull()?.takeIf { it in 1..65535 }
                ?: return reply(output, 400, "Bad Request")
            if (host.isBlank()) return reply(output, 400, "Bad Request")
            if (!allowed(host)) return blocked(output, host)
            val upstream = openUpstream(host, port)
                ?: return reply(output, 502, "Bad Gateway")
            if (upstream === BLOCKED_SENTINEL) return blocked(output, host)
            activeSockets.add(upstream)
            try {
                upstream.use {
                    runCatching { it.tcpNoDelay = true }
                    output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                    output.flush()
                    if (parsedHead.leftoverLength > 0) {
                        it.getOutputStream().write(parsedHead.leftover, parsedHead.leftoverOffset, parsedHead.leftoverLength)
                        it.getOutputStream().flush()
                    }
                    pipe(client, upstream)
                }
            } finally {
                activeSockets.remove(upstream)
            }
            return
        }
        val uri = runCatching { URI(target) }.getOrNull()
        if (uri == null || !uri.scheme.equals("http", ignoreCase = true) || uri.host.isNullOrBlank()) {
            return reply(output, 400, "Bad Request")
        }
        val port = when {
            uri.port == -1 -> 80
            uri.port in 1..65535 -> uri.port
            else -> return reply(output, 400, "Bad Request")
        }
        val host = uri.host
        val path = (uri.rawPath?.ifEmpty { "/" } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
        if ('\r' in path || '\n' in path || ' ' in path) return reply(output, 400, "Bad Request")
        if (!allowed(host)) return blocked(output, host)
        val upstream = openUpstream(host, port)
            ?: return reply(output, 502, "Bad Gateway")
        if (upstream === BLOCKED_SENTINEL) return blocked(output, host)
        activeSockets.add(upstream)
        try {
            upstream.use {
                runCatching { it.tcpNoDelay = true }
                val canonicalHost = if (port == 80) host else "$host:$port"
                val forwarded = buildString {
                    append("$method $path $version\r\n")
                    append("Host: $canonicalHost\r\n")
                    headers.filterNot {
                        it.startsWith("Host:", ignoreCase = true) ||
                            it.startsWith("Proxy-", ignoreCase = true) ||
                            it.startsWith("Connection:", ignoreCase = true)
                    }.forEach { append(it).append("\r\n") }
                    append("Connection: close\r\n\r\n")
                }
                val upstreamOut = upstream.getOutputStream()
                upstreamOut.write(forwarded.toByteArray(Charsets.ISO_8859_1))
                if (parsedHead.leftoverLength > 0) {
                    upstreamOut.write(parsedHead.leftover, parsedHead.leftoverOffset, parsedHead.leftoverLength)
                }
                upstreamOut.flush()
                pipe(client, upstream)
            }
        } finally {
            activeSockets.remove(upstream)
        }
    }

    /**
     * Открыть сокет назначения. При штатном подключении ([connect] == null) резолвит DNS один раз,
     * проверяет все адреса через [isBlockedAddress] (защита от DNS rebinding) и подключается к проверенному IP.
     */
    private fun openUpstream(host: String, port: Int): Socket? {
        if (isBlockedLiteralHost(host)) return BLOCKED_SENTINEL
        val custom = connect
        if (custom != null) return runCatching { custom(host, port) }.getOrNull()
        val addresses = resolveValidated(host) ?: return null
        if (addresses === BLOCKED_ADDRESSES) return BLOCKED_SENTINEL
        for (addr in addresses) {
            val socket = runCatching { connectAddress(addr, port) }.getOrNull()
            if (socket != null) return socket
        }
        return null
    }

    private fun resolveValidated(host: String): Array<InetAddress>? {
        val cacheKey = host.lowercase().trimEnd('.')
        val now = System.nanoTime()
        if (useDnsCache) {
            val cached = dnsCache[cacheKey]
            if (cached != null && now < cached.expiresAtNanos) {
                return cached.addresses
            }
        }
        val addresses = runCatching { resolve(host) }.getOrNull() ?: return null
        if (addresses.isEmpty()) return null
        if (addresses.any { isBlockedAddress(it) }) return BLOCKED_ADDRESSES
        if (useDnsCache) {
            if (dnsCache.size >= DNS_CACHE_MAX_ENTRIES) {
                dnsCache.entries.removeIf { now >= it.value.expiresAtNanos }
                if (dnsCache.size >= DNS_CACHE_MAX_ENTRIES) dnsCache.clear()
            }
            dnsCache[cacheKey] = CachedDnsEntry(addresses, now + TimeUnit.MILLISECONDS.toNanos(DNS_CACHE_TTL_MS))
        }
        return addresses
    }

    private fun allowed(host: String): Boolean = runCatching { decide(host.lowercase().trimEnd('.')) }.getOrDefault(false)

    private fun blocked(output: OutputStream, host: String) {
        runCatching { onBlocked(host.lowercase().trimEnd('.')) }
        reply(output, 403, "Forbidden", body = "DSH: network access to $host is not allowed for the agent (Settings → Agent → Agent network)\n")
    }

    private fun authorized(header: String?): Boolean {
        if (header == null || !header.startsWith("Basic ", ignoreCase = true)) return false
        val decoded = runCatching { String(Base64.getDecoder().decode(header.substring(6).trim())) }.getOrNull() ?: return false
        return decoded.substringBefore(':') == USER && BridgeAuth.verify(token, decoded.substringAfter(':'))
    }

    /**
     * Заголовок запроса до `\r\n\r\n` буферизованно блоками 4 КиБ (один `setsockopt(SO_RCVTIMEO)` на блокирующее чтение,
     * а не на каждый байт, OPT-33/AG-OPT-08). Возвращает также остаток байт после `\r\n\r\n` для проброса в upstream.
     */
    private fun readHead(client: Socket, input: InputStream): ParsedHead? {
        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(headerTimeoutMs.coerceAtLeast(1).toLong())
        val buffer = ByteArrayOutputStream(HEAD_READ_CHUNK_BYTES)
        val chunk = ByteArray(HEAD_READ_CHUNK_BYTES)
        var tail = 0
        while (true) {
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime())
            if (remainingMs <= 0L) return null
            client.soTimeout = remainingMs.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
            val n = try {
                input.read(chunk, 0, chunk.size)
            } catch (_: IOException) {
                return null
            }
            if (n < 0) return null
            for (i in 0 until n) {
                val b = chunk[i].toInt() and 0xFF
                tail = (tail shl 8) or b
                if (tail == 0x0D0A0D0A) {
                    val headerPartInChunk = i + 1
                    buffer.write(chunk, 0, headerPartInChunk)
                    if (buffer.size() > MAX_HEAD_BYTES + 4) return null
                    val head = buffer.toString(Charsets.ISO_8859_1.name()).removeSuffix("\r\n\r\n")
                    val leftoverOffset = headerPartInChunk
                    val leftoverLength = n - leftoverOffset
                    return ParsedHead(head, chunk, leftoverOffset, leftoverLength)
                }
            }
            if (buffer.size() + n > MAX_HEAD_BYTES) return null
            buffer.write(chunk, 0, n)
        }
    }

    private fun reply(output: OutputStream, code: Int, reason: String, extra: String = "", body: String = "") {
        val bytes = body.toByteArray()
        runCatching {
            output.write("HTTP/1.1 $code $reason\r\n${extra}Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
            output.write(bytes)
            output.flush()
        }
    }

    /** Перекачка в обе стороны с конечным таймаутом простоя, 32 КиБ буфером и ограниченным пулом потоков. */
    private fun pipe(client: Socket, upstream: Socket) {
        client.soTimeout = PIPE_IDLE_TIMEOUT_MS
        upstream.soTimeout = PIPE_IDLE_TIMEOUT_MS
        val pool = pipeExecutor ?: return
        val back = try {
            pool.submit {
                runCatching { upstream.getInputStream().copyTo(client.getOutputStream(), PIPE_BUFFER_BYTES) }
                runCatching { client.shutdownOutput() }
            }
        } catch (_: RejectedExecutionException) {
            return
        }
        try {
            runCatching { client.getInputStream().copyTo(upstream.getOutputStream(), PIPE_BUFFER_BYTES) }
            runCatching { upstream.shutdownOutput() }
            runCatching { back.get(PIPE_IDLE_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS) }
        } finally {
            back.cancel(true)
            runCatching { client.close() }
            runCatching { upstream.close() }
        }
    }

    companion object {
        const val USER = "dsh"
        private const val MAX_CLIENTS = 64
        private const val MAX_HEAD_BYTES = 32 * 1024
        private const val HEAD_READ_CHUNK_BYTES = 4 * 1024
        private const val PIPE_BUFFER_BYTES = 32 * 1024
        private const val DNS_CACHE_TTL_MS = 10_000L
        private const val DNS_CACHE_MAX_ENTRIES = 256
        private const val HEADER_TIMEOUT_MS = 15_000
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val PIPE_IDLE_TIMEOUT_MS = 5 * 60 * 1000
        private val METHOD_RE = Regex("^[A-Z]+$")
        private val BLOCKED_SENTINEL = Socket()
        private val BLOCKED_ADDRESSES = emptyArray<InetAddress>()
        private val DEFAULT_RESOLVER: (String) -> Array<InetAddress> = { InetAddress.getAllByName(it) }

        /** Блокирует loopback, link-local, RFC1918, CGNAT, multicast, IPv6 ULA и IPv4-mapped IPv6 адреса. */
        internal fun isBlockedAddress(address: InetAddress): Boolean {
            if (address.isLoopbackAddress || address.isAnyLocalAddress ||
                address.isLinkLocalAddress || address.isSiteLocalAddress || address.isMulticastAddress
            ) return true
            val raw = address.address
            if (address is Inet4Address || raw.size == 4) {
                return isBlockedIpv4Bytes(raw)
            }
            if (address is Inet6Address && raw.size == 16) {
                val b0 = raw[0].toInt() and 0xFF
                val b1 = raw[1].toInt() and 0xFF
                val b2 = raw[2].toInt() and 0xFF
                val b3 = raw[3].toInt() and 0xFF
                // IPv6 Unique Local Address fc00::/7
                if ((b0 and 0xFE) == 0xFC) return true
                // 6to4 2002::/16 (embeds IPv4 in bytes 2..5)
                if (b0 == 0x20 && b1 == 0x02) return true
                // NAT64 well-known 64:ff9b::/96 and local-use 64:ff9b:1::/48
                if (b0 == 0x00 && b1 == 0x64 && b2 == 0xFF && b3 == 0x9B) return true
                // Discard-only 100::/64
                if (b0 == 0x01 && b1 == 0x00 && (2..7).all { raw[it].toInt() == 0 }) return true
                // IPv4-compatible IPv6 ::/96 (first 12 bytes zero)
                if ((0..11).all { raw[it].toInt() == 0 }) return true
                // IPv4-translated ::ffff:0:0:0/96
                if ((0..7).all { raw[it].toInt() == 0 } &&
                    (raw[8].toInt() and 0xFF) == 0xFF &&
                    (raw[9].toInt() and 0xFF) == 0xFF &&
                    raw[10].toInt() == 0 && raw[11].toInt() == 0
                ) return true
                // IPv4-mapped IPv6 ::ffff:0:0/96
                val mapped = (0..9).all { raw[it].toInt() == 0 } &&
                    (raw[10].toInt() and 0xFF) == 0xFF &&
                    (raw[11].toInt() and 0xFF) == 0xFF
                if (mapped) {
                    val v4 = raw.copyOfRange(12, 16)
                    val v4Addr = runCatching { InetAddress.getByAddress(v4) }.getOrNull()
                    if (v4Addr != null && (v4Addr.isLoopbackAddress || v4Addr.isAnyLocalAddress ||
                            v4Addr.isLinkLocalAddress || v4Addr.isSiteLocalAddress || v4Addr.isMulticastAddress)
                    ) return true
                    return isBlockedIpv4Bytes(v4)
                }
            }
            return false
        }

        private fun isBlockedIpv4Bytes(b: ByteArray): Boolean {
            if (b.size != 4) return true
            val b0 = b[0].toInt() and 0xFF
            val b1 = b[1].toInt() and 0xFF
            val b2 = b[2].toInt() and 0xFF
            return when {
                b0 == 0 -> true // 0.0.0.0/8
                b0 == 10 -> true // 10.0.0.0/8
                b0 == 100 && b1 in 64..127 -> true // 100.64.0.0/10 CGNAT
                b0 == 127 -> true // 127.0.0.0/8
                b0 == 169 && b1 == 254 -> true // 169.254.0.0/16 link-local / metadata
                b0 == 172 && b1 in 16..31 -> true // 172.16.0.0/12
                b0 == 192 && b1 == 0 && b2 == 0 -> true // 192.0.0.0/24
                b0 == 192 && b1 == 168 -> true // 192.168.0.0/16
                b0 == 198 && (b1 == 18 || b1 == 19) -> true // 198.18.0.0/15
                b0 >= 224 -> true // multicast / reserved
                else -> false
            }
        }

        private fun isBlockedLiteralHost(host: String): Boolean {
            val h = host.lowercase().trim().removePrefix("[").removeSuffix("]").trimEnd('.')
            if (h == "localhost" || h.endsWith(".localhost")) return true
            val isIpLiteral = h.all { it.isDigit() || it == '.' } || ':' in h
            if (!isIpLiteral) return false
            val parsed = runCatching { InetAddress.getByName(h) }.getOrNull() ?: return true
            return isBlockedAddress(parsed)
        }
    }
}

/**
 * Окружение Host для прокси [url]: Node (`NODE_USE_ENV_PROXY`), npm/pnpm, git, pip и curl берут `*_PROXY`;
 * loopback (мост, сам Host) — напрямую.
 */
fun agentProxyEnv(url: String): Map<String, String> {
    val direct = "127.0.0.1,localhost,::1"
    return mapOf(
        "HTTPS_PROXY" to url, "HTTP_PROXY" to url, "https_proxy" to url, "http_proxy" to url,
        "NO_PROXY" to direct, "no_proxy" to direct,
        "NODE_USE_ENV_PROXY" to "1",
    )
}

/** [host] — это [entry] или его поддомен (`api.github.com` для `github.com`); без учёта регистра. */
fun hostMatches(host: String, entries: Collection<String>): Boolean {
    val h = host.lowercase().trimEnd('.')
    return entries.any { raw ->
        val e = raw.lowercase().trim().trimEnd('.').removePrefix("*.")
        e.isNotEmpty() && (h == e || h.endsWith(".$e"))
    }
}
