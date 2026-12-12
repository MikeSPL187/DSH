package com.dsh.runtime.host

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import kotlin.concurrent.thread

/** G-50 (гигиена): прокси сети агента пускает только разрешённые адреса и только с паролем. */
class AgentNetworkProxyTest {
    /** Сервер «назначения»: отвечает строкой с первой строкой запроса, который получил. */
    private fun upstream(): ServerSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).also { server ->
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    s.use {
                        val first = it.getInputStream().bufferedReader().readLine().orEmpty()
                        it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${first.length}\r\nConnection: close\r\n\r\n$first".toByteArray())
                    }
                }
            }
        }
    }

    private fun exchange(proxy: AgentNetworkProxy, request: String): String =
        Socket("127.0.0.1", proxy.port).use { s ->
            s.soTimeout = 5_000
            s.getOutputStream().write(request.toByteArray())
            s.getInputStream().readBytes().toString(Charsets.ISO_8859_1)
        }

    private fun auth(proxy: AgentNetworkProxy) =
        "Proxy-Authorization: Basic " + Base64.getEncoder().encodeToString("dsh:${proxy.token}".toByteArray())

    @Test
    fun allowedHostIsTunnelledAndOthersAreRefused() {
        val target = upstream()
        val blocked = mutableListOf<String>()
        val proxy = AgentNetworkProxy(
            decide = { hostMatches(it, setOf("github.com")) },
            onBlocked = { blocked += it },
            connect = { _, _ -> Socket("127.0.0.1", target.localPort) },
        )
        proxy.start()
        try {
            val ok = exchange(proxy, "CONNECT api.github.com:443 HTTP/1.1\r\nHost: api.github.com\r\n${auth(proxy)}\r\n\r\nGET /x HTTP/1.1\r\n\r\n")
            assertTrue(ok, ok.startsWith("HTTP/1.1 200 Connection Established"))
            assertTrue(ok, ok.contains("GET /x HTTP/1.1"))

            val denied = exchange(proxy, "CONNECT evil.example:443 HTTP/1.1\r\n${auth(proxy)}\r\n\r\n")
            assertTrue(denied, denied.startsWith("HTTP/1.1 403"))
            assertEquals(listOf("evil.example"), blocked)
        } finally {
            proxy.stop()
            target.close()
        }
    }

    @Test
    fun plainHttpIsForwardedInOriginForm() {
        val target = upstream()
        val proxy = AgentNetworkProxy(decide = { true }, connect = { _, _ -> Socket("127.0.0.1", target.localPort) })
        proxy.start()
        try {
            val reply = exchange(proxy, "GET http://deb.debian.org/debian/dists?x=1 HTTP/1.1\r\nHost: deb.debian.org\r\n${auth(proxy)}\r\n\r\n")
            assertTrue(reply, reply.endsWith("GET /debian/dists?x=1 HTTP/1.1"))
        } finally {
            proxy.stop()
            target.close()
        }
    }

    @Test
    fun withoutPasswordNothingPasses() {
        var connected = false
        val proxy = AgentNetworkProxy(decide = { true }, connect = { _, _ -> connected = true; Socket() })
        proxy.start()
        try {
            val reply = exchange(proxy, "CONNECT github.com:443 HTTP/1.1\r\n\r\n")
            assertTrue(reply, reply.startsWith("HTTP/1.1 407"))
            val wrong = exchange(proxy, "CONNECT github.com:443 HTTP/1.1\r\nProxy-Authorization: Basic " +
                Base64.getEncoder().encodeToString("dsh:nope".toByteArray()) + "\r\n\r\n")
            assertTrue(wrong, wrong.startsWith("HTTP/1.1 407"))
            assertFalse(connected)
        } finally {
            proxy.stop()
        }
    }

    @Test
    fun hostRulesMatchSubdomainsOnly() {
        assertTrue(hostMatches("api.github.com", setOf("github.com")))
        assertTrue(hostMatches("GitHub.com.", setOf("github.com")))
        assertFalse(hostMatches("evilgithub.com", setOf("github.com")))
        assertFalse(hostMatches("github.com.evil.io", setOf("github.com")))
        assertEquals("api.moonshot.cn", hostOf("https://api.moonshot.cn/v1"))
        assertEquals(null, hostOf("not a host"))
    }

    @Test
    fun dnsRebindingAndPrivateAddressesAreBlocked() {
        val blockedIps = listOf(
            "127.0.0.1", "::1", "10.0.0.1", "169.254.169.254", "172.16.0.1", "192.168.1.1",
            "100.64.0.1", "fc00::1", "64:ff9b::127.0.0.1", "::127.0.0.1", "2002:7f00:0001::1",
        )
        for (ip in blockedIps) {
            val addr = InetAddress.getByName(ip)
            assertTrue("Expected $ip to be blocked", AgentNetworkProxy.isBlockedAddress(addr))
            val proxy = AgentNetworkProxy(
                decide = { true },
                resolve = { arrayOf(addr) },
                connectAddress = { _, _ -> throw AssertionError("Must not connect to blocked IP $ip") },
            )
            proxy.start()
            try {
                val reply = exchange(proxy, "CONNECT rebind.example:443 HTTP/1.1\r\n${auth(proxy)}\r\n\r\n")
                assertTrue("Expected 403 for $ip, got: $reply", reply.startsWith("HTTP/1.1 403"))
            } finally {
                proxy.stop()
            }
        }
        assertFalse(AgentNetworkProxy.isBlockedAddress(InetAddress.getByName("93.184.216.34")))
    }

    @Test
    fun invalidPortsAreRejectedAndHostHeaderIsRewritten() {
        val captured = StringBuilder()
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    s.use {
                        val reader = it.getInputStream().bufferedReader()
                        val lines = mutableListOf<String>()
                        while (true) {
                            val l = reader.readLine() ?: break
                            if (l.isEmpty()) break
                            lines += l
                        }
                        synchronized(captured) { captured.append(lines.joinToString("\n")) }
                        it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nOK".toByteArray())
                    }
                }
            }
        }
        val proxy = AgentNetworkProxy(
            decide = { true },
            connect = { _, _ -> Socket("127.0.0.1", server.localPort) },
        )
        proxy.start()
        try {
            val zeroPort = exchange(proxy, "CONNECT example.com:0 HTTP/1.1\r\n${auth(proxy)}\r\n\r\n")
            assertTrue(zeroPort, zeroPort.startsWith("HTTP/1.1 400"))
            val highPort = exchange(proxy, "CONNECT example.com:70000 HTTP/1.1\r\n${auth(proxy)}\r\n\r\n")
            assertTrue(highPort, highPort.startsWith("HTTP/1.1 400"))

            val reply = exchange(
                proxy,
                "GET http://deb.debian.org/debian/dists HTTP/1.1\r\nHost: evil-fronting.example\r\n${auth(proxy)}\r\n\r\n",
            )
            assertTrue(reply, reply.startsWith("HTTP/1.1 200"))
            val headers = synchronized(captured) { captured.toString() }
            assertTrue(headers, headers.contains("Host: deb.debian.org"))
            assertFalse(headers, headers.contains("evil-fronting.example"))
        } finally {
            proxy.stop()
            server.close()
        }
    }
}
