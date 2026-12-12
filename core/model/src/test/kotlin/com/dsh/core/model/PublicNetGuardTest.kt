package com.dsh.core.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class PublicNetGuardTest {
    @Test
    fun `blocks private, loopback, metadata, CGNAT, benchmark, ULA, NAT64, Teredo, and obscured IP literals`() {
        val blockedHosts = listOf(
            "localhost",
            "sub.localhost",
            "printer.local",
            "metadata.google.internal",
            "0.0.0.0",
            "127.0.0.1",
            "127.1",
            "2130706433",
            "0x7f000001",
            "0177.0.0.1",
            "0177.0000.0000.0001",
            "10.0.0.1",
            "172.16.0.5",
            "172.31.255.254",
            "192.168.1.1",
            "169.254.169.254",
            "100.64.0.1",
            "100.127.255.254",
            "198.18.0.1",
            "198.19.255.254",
            "::1",
            "[::1]",
            "::",
            "fc00::1",
            "fd12:3456:789a::1",
            "fe80::1",
            "fe80::1%eth0",
            "::ffff:127.0.0.1",
            "::ffff:7f00:1",
            "::ffff:169.254.169.254",
            "64:ff9b::127.0.0.1",
            "64:ff9b::93.184.216.34",
            "2001:0:4136:e378:8000:63bf:3fff:fdd2",
            "singlelabel",
        )
        for (host in blockedHosts) {
            assertTrue("Expected literal host to be blocked: $host", PublicNetGuard.isBlockedLiteralHost(host))
            assertNull("Expected https://$host to be rejected", PublicNetGuard.validateRemoteHttpUrl("https://$host/test"))
        }
    }

    @Test
    fun `allows public domains, public IPv4 and IPv6, and explicit Ollama loopback only when enabled`() {
        assertFalse(PublicNetGuard.isBlockedLiteralHost("api.deepseek.com"))
        assertFalse(PublicNetGuard.isBlockedLiteralHost("93.184.216.34"))
        assertFalse(PublicNetGuard.isBlockedLiteralHost("2606:2800:220:1:248:1893:25c8:1946"))

        assertNotNull(PublicNetGuard.validateRemoteHttpUrl("https://api.deepseek.com/v1/chat/completions"))
        assertNotNull(PublicNetGuard.validateRemoteHttpUrl("https://93.184.216.34/doc"))
        assertNotNull(PublicNetGuard.validateRemoteHttpUrl("https://[2606:2800:220:1:248:1893:25c8:1946]/doc"))

        // Remote cleartext http is always blocked even if allowLoopback=true:
        assertNull(PublicNetGuard.validateRemoteHttpUrl("http://api.deepseek.com/v1", allowLoopback = false))
        assertNull(PublicNetGuard.validateRemoteHttpUrl("http://api.deepseek.com/v1", allowLoopback = true))

        // Loopback is blocked by default, allowed only with allowLoopback=true:
        assertNull(PublicNetGuard.validateRemoteHttpUrl("http://127.0.0.1:11434/v1/chat/completions", allowLoopback = false))
        assertNull(PublicNetGuard.validateRemoteHttpUrl("http://localhost:11434/v1/chat/completions", allowLoopback = false))
        assertNotNull(PublicNetGuard.validateRemoteHttpUrl("http://127.0.0.1:11434/v1/chat/completions", allowLoopback = true))
        assertNotNull(PublicNetGuard.validateRemoteHttpUrl("http://localhost:11434/v1/chat/completions", allowLoopback = true))
        assertNotNull(PublicNetGuard.validateRemoteHttpUrl("http://[::1]:11434/v1/chat/completions", allowLoopback = true))

        // Non-loopback private IP stays blocked even with allowLoopback=true:
        assertNull(PublicNetGuard.validateRemoteHttpUrl("http://192.168.1.50:11434/", allowLoopback = true))
        assertNull(PublicNetGuard.validateRemoteHttpUrl("https://user:pass@api.deepseek.com/", allowLoopback = true))
    }

    @Test
    fun `checks resolved InetAddress ranges accurately`() {
        val restrictedIps = listOf(
            byteArrayOf(127, 0, 0, 1),
            byteArrayOf(10, 1, 2, 3),
            byteArrayOf(172.toByte(), 16, 0, 1),
            byteArrayOf(192.toByte(), 168.toByte(), 0, 1),
            byteArrayOf(169.toByte(), 254.toByte(), 169.toByte(), 254.toByte()),
            byteArrayOf(100, 64, 0, 1),
            byteArrayOf(198.toByte(), 18, 0, 1),
            byteArrayOf(0, 0, 0, 0),
        )
        for (bytes in restrictedIps) {
            val addr = InetAddress.getByAddress(bytes)
            assertTrue("Expected restricted IP: ${addr.hostAddress}", PublicNetGuard.isPrivateOrRestrictedAddress(addr))
        }
        val publicV4 = InetAddress.getByAddress(byteArrayOf(93, 184.toByte(), 216.toByte(), 34))
        assertFalse(PublicNetGuard.isPrivateOrRestrictedAddress(publicV4))

        val ulaV6 = InetAddress.getByAddress(
            byteArrayOf(0xfd.toByte(), 0x12, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1),
        )
        assertTrue(PublicNetGuard.isPrivateOrRestrictedAddress(ulaV6))

        val nat64V6 = InetAddress.getByAddress(
            byteArrayOf(0x00, 0x64, 0xff.toByte(), 0x9b.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 127, 0, 0, 1),
        )
        assertTrue(PublicNetGuard.isPrivateOrRestrictedAddress(nat64V6))

        val teredoV6 = InetAddress.getByAddress(
            byteArrayOf(0x20, 0x01, 0x00, 0x00, 0x41, 0x36, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1),
        )
        assertTrue(PublicNetGuard.isPrivateOrRestrictedAddress(teredoV6))

        val publicV6 = InetAddress.getByAddress(
            byteArrayOf(0x26, 0x06, 0x28, 0x00, 0x02, 0x20, 0, 1, 0x02, 0x48, 0x18, 0x93.toByte(), 0x25, 0xc8.toByte(), 0x19, 0x46),
        )
        assertFalse(PublicNetGuard.isPrivateOrRestrictedAddress(publicV6))
    }

    @Test
    fun `validateLanOrRemoteHttpUrl allows opt-in RFC1918 LAN while keeping cloud metadata and link-local blocked`() {
        assertNull(PublicNetGuard.validateLanOrRemoteHttpUrl("http://192.168.1.42:11434/v1", allowLoopback = true, allowLan = false))
        assertNull(PublicNetGuard.validateLanOrRemoteHttpUrl("http://10.0.0.8:1234/v1", allowLoopback = true, allowLan = false))
        assertNull(PublicNetGuard.validateLanOrRemoteHttpUrl("http://172.16.5.9:11434/v1", allowLoopback = true, allowLan = false))

        assertNotNull(PublicNetGuard.validateLanOrRemoteHttpUrl("http://192.168.1.42:11434/v1", allowLoopback = true, allowLan = true))
        assertNotNull(PublicNetGuard.validateLanOrRemoteHttpUrl("http://10.0.0.8:1234/v1", allowLoopback = true, allowLan = true))
        assertNotNull(PublicNetGuard.validateLanOrRemoteHttpUrl("http://172.31.255.250:1234/v1", allowLoopback = true, allowLan = true))

        // Cloud metadata, link-local, CGNAT, 172.32.*, obscured octal/hex, and WAN cleartext MUST stay blocked even when allowLan=true
        assertNull(PublicNetGuard.validateLanOrRemoteHttpUrl("http://169.254.169.254/latest/meta-data", allowLoopback = true, allowLan = true))
        assertNull(PublicNetGuard.validateLanOrRemoteHttpUrl("http://[fe80::1]:11434/v1", allowLoopback = true, allowLan = true))
        assertNull(PublicNetGuard.validateLanOrRemoteHttpUrl("http://100.64.0.1:11434/v1", allowLoopback = true, allowLan = true))
        assertNull(PublicNetGuard.validateLanOrRemoteHttpUrl("http://172.32.0.1:11434/v1", allowLoopback = true, allowLan = true))
        assertNull(PublicNetGuard.validateLanOrRemoteHttpUrl("http://0xc0a80101:11434/v1", allowLoopback = true, allowLan = true))
        assertNull(PublicNetGuard.validateLanOrRemoteHttpUrl("http://api.openai.com/v1", allowLoopback = true, allowLan = true))

        // QuickPromptChip round-trip codec
        val chips = listOf(QuickPromptChip("c1", "Review @diff", "Review @diff thoroughly", enabled = true))
        val encoded = Wave6CardCodec.encodeQuickPrompts(chips)
        assertNotNull(encoded)
        assertTrue(Wave6CardCodec.decodeQuickPrompts(encoded) == chips)
    }
}
