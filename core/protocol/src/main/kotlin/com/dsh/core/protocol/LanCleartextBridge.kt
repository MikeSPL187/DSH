package com.dsh.core.protocol

import com.dsh.core.model.PublicNetGuard
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Локальный эфемерный TCP-мост `127.0.0.1:<ephemeral> -> <pinned RFC1918 IPv4>:<port>` для `http://` LAN-моделей
 * (`Ollama` / `LM Studio` в локальной сети при включённом `allowLan`).
 *
 * Позволяет сохранить глобальную политику Android `cleartextTrafficPermitted="false"` для всего приложения
 * (OkHttp ходит только на разрешённый `127.0.0.1`) и исключает гонку DNS-rebinding (TOCTOU): адрес валидируется
 * один раз через [SafePublicDns] (`requireLocalOrLan = true`) и закрепляется по сырым 4 байтам IPv4.
 */
object LanCleartextBridge {

    class RelaySession internal constructor(
        val originalUrl: String,
        val effectiveUrl: String,
        val hostHeader: String?,
        val relayed: Boolean,
        val pinnedAddress: InetAddress?,
        private val onClose: () -> Unit,
    ) : Closeable {
        private val closed = AtomicBoolean(false)

        /** Применить переписанный `127.0.0.1` URL и исходный заголовок `Host` к запросу OkHttp. */
        fun applyTo(requestBuilder: Request.Builder): Request.Builder {
            requestBuilder.url(effectiveUrl)
            if (relayed && !hostHeader.isNullOrBlank()) {
                requestBuilder.header("Host", hostHeader)
            }
            return requestBuilder
        }

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                onClose()
            }
        }
    }

    fun needsRelay(url: String, allowLan: Boolean): Boolean {
        if (!allowLan) return false
        val parsed = url.trim().toHttpUrlOrNull() ?: return false
        return parsed.scheme == "http" && !PublicNetGuard.isExplicitLoopbackHost(parsed.host)
    }

    fun openIfNeeded(
        url: String,
        allowLan: Boolean,
        dns: Dns = Dns.SYSTEM,
        connectTimeoutMs: Int = 15_000,
    ): RelaySession {
        if (!needsRelay(url, allowLan)) {
            return RelaySession(
                originalUrl = url,
                effectiveUrl = url,
                hostHeader = null,
                relayed = false,
                pinnedAddress = null,
                onClose = {},
            )
        }
        val safeUrl = PublicNetGuard.validateLanOrRemoteHttpUrl(
            url = url,
            allowLoopback = true,
            allowLan = true,
        ) ?: throw IOException("Blocked LAN HTTP URL")
        val parsed = safeUrl.toHttpUrlOrNull() ?: throw IOException("Invalid LAN HTTP URL")

        val resolved = SafePublicDns(
            allowLoopback = false,
            delegate = dns,
            allowLan = true,
            requireLocalOrLan = true,
        ).lookup(parsed.host)
        val validatedLan = resolved.firstOrNull { PublicNetGuard.isRfc1918Address(it) }
            ?: throw UnknownHostException("No RFC1918 LAN IPv4 address for ${parsed.host}")
        val pinnedIp = InetAddress.getByAddress(validatedLan.address)
        val remotePort = parsed.port

        val loopbackAddr = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val serverSocket = ServerSocket(0, 16, loopbackAddr)
        val activeSockets = CopyOnWriteArrayList<Socket>()
        val stopping = AtomicBoolean(false)

        val closeAll = {
            if (stopping.compareAndSet(false, true)) {
                runCatching { serverSocket.close() }
                for (sock in activeSockets) {
                    runCatching { sock.close() }
                }
                activeSockets.clear()
            }
        }

        val acceptThread = Thread(
            {
                while (!stopping.get() && !serverSocket.isClosed) {
                    val client = try {
                        serverSocket.accept()
                    } catch (_: Throwable) {
                        break
                    }
                    if (stopping.get()) {
                        runCatching { client.close() }
                        break
                    }
                    activeSockets.add(client)
                    Thread(
                        {
                            handleConnection(
                                client = client,
                                pinnedIp = pinnedIp,
                                remotePort = remotePort,
                                connectTimeoutMs = connectTimeoutMs,
                                activeSockets = activeSockets,
                                stopping = stopping,
                            )
                        },
                        "dsh-lan-relay-conn",
                    ).apply {
                        isDaemon = true
                        start()
                    }
                }
            },
            "dsh-lan-relay-accept",
        ).apply {
            isDaemon = true
            start()
        }

        val localPort = serverSocket.localPort
        val relayedUrl = parsed.newBuilder()
            .host("127.0.0.1")
            .port(localPort)
            .build()
            .toString()
        val hostHeader = if (remotePort == 80) parsed.host else "${parsed.host}:$remotePort"

        return RelaySession(
            originalUrl = safeUrl,
            effectiveUrl = relayedUrl,
            hostHeader = hostHeader,
            relayed = true,
            pinnedAddress = pinnedIp,
            onClose = {
                closeAll()
                acceptThread.interrupt()
            },
        )
    }

    inline fun <T> withLanHttpRelayIfNeeded(
        url: String,
        allowLan: Boolean,
        dns: Dns = Dns.SYSTEM,
        connectTimeoutMs: Int = 15_000,
        block: (RelaySession) -> T,
    ): T = openIfNeeded(url, allowLan, dns, connectTimeoutMs).use(block)

    /** Собрать защищённый [OkHttpClient.Builder], согласованный с [RelaySession] и [SafePublicDns]. */
    fun configureClientBuilder(
        baseClient: OkHttpClient,
        relay: RelaySession,
        allowLoopback: Boolean,
        allowLan: Boolean,
        isHttp: Boolean,
    ): OkHttpClient.Builder {
        val builder = baseClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .dns(
                SafePublicDns(
                    allowLoopback = allowLoopback || relay.relayed,
                    delegate = baseClient.dns,
                    allowLan = allowLan,
                    requireLocalOrLan = isHttp || relay.relayed,
                ),
            )
        if (relay.relayed) {
            builder.proxy(Proxy.NO_PROXY)
        }
        return builder
    }

    private fun handleConnection(
        client: Socket,
        pinnedIp: InetAddress,
        remotePort: Int,
        connectTimeoutMs: Int,
        activeSockets: CopyOnWriteArrayList<Socket>,
        stopping: AtomicBoolean,
    ) {
        val upstream = Socket()
        activeSockets.add(upstream)
        try {
            runCatching { client.tcpNoDelay = true }
            runCatching { upstream.tcpNoDelay = true }
            upstream.connect(InetSocketAddress(pinnedIp, remotePort), connectTimeoutMs)
            if (stopping.get()) return

            val upToClient = Thread(
                { pump(upstream, client) },
                "dsh-lan-relay-down",
            ).apply {
                isDaemon = true
                start()
            }
            pump(client, upstream)
            upToClient.join(5_000L)
        } catch (_: Throwable) {
            // Соединение закрыто или недоступно — закрываем оба сокета в finally.
        } finally {
            runCatching { client.close() }
            runCatching { upstream.close() }
            activeSockets.remove(client)
            activeSockets.remove(upstream)
        }
    }

    private fun pump(src: Socket, dst: Socket) {
        try {
            val input = src.getInputStream()
            val output = dst.getOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (n > 0) {
                    output.write(buf, 0, n)
                    output.flush()
                }
            }
            runCatching { dst.shutdownOutput() }
        } catch (_: Throwable) {
            runCatching { dst.close() }
        }
    }
}
