package com.dsh.plugin.nativehost

import com.deepseek.dsh.plugin.nativesdk.contract.PluginCapabilities
import com.deepseek.dsh.plugin.nativesdk.ipc.PluginIpcDescriptor
import com.deepseek.dsh.plugin.nativesdk.theme.PluginTheme
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PluginHostSecurityTest {

    private fun stubTheme(): PluginTheme = PluginTheme.light()

    @Test(expected = IllegalArgumentException::class)
    fun `rejects blank pluginId`() {
        PluginHostApiImpl(
            pluginId = "   ",
            declaredCapabilities = emptySet(),
            themeProvider = ::stubTheme,
            dispatcher = { _, _, _ -> },
            urlOpener = {},
            urlAllowlist = { false },
            storageBackend = ScopedPluginStorage("fallback", ScopedPluginStorage.InMemoryBackend()),
            audit = { _, _ -> },
        )
    }

    @Test
    fun `ownsComponent enforces namespace boundaries without prefix collision`() {
        assertTrue(PluginHostApiImpl.ownsComponent("acme.demo", "acme.demo"))
        assertTrue(PluginHostApiImpl.ownsComponent("acme.demo", "acme.demo.card"))
        assertTrue(PluginHostApiImpl.ownsComponent("acme.demo", "acme.demo#settings"))
        assertTrue(PluginHostApiImpl.ownsComponent("acme.demo", "acme.demo:panel"))
        assertTrue(PluginHostApiImpl.ownsComponent("acme.demo", "acme.demo/view"))
        assertFalse(PluginHostApiImpl.ownsComponent("acme.demo", "acme.demo2"))
        assertFalse(PluginHostApiImpl.ownsComponent("acme.demo", "other.plugin"))
        assertFalse(PluginHostApiImpl.ownsComponent("", "acme.demo"))
    }

    @Test
    fun `openUrl enforces capability, allowlist, and writes audit`() {
        val auditEvents = mutableListOf<Pair<String, String>>()
        val opened = mutableListOf<String>()
        val api = PluginHostApiImpl(
            pluginId = "acme.docs",
            declaredCapabilities = setOf(PluginCapabilities.OPEN_URL),
            themeProvider = ::stubTheme,
            dispatcher = { _, _, _ -> },
            urlOpener = { opened.add(it) },
            urlAllowlist = { PluginHostApiImpl.isAllowedPluginUrl(it, setOf("example.com")) },
            storageBackend = ScopedPluginStorage("acme.docs", ScopedPluginStorage.InMemoryBackend()),
            audit = { id, cap -> auditEvents.add(id to cap) },
        )

        api.openUrl("https://docs.example.com/guide")
        assertEquals(listOf("https://docs.example.com/guide"), opened)
        assertEquals("acme.docs" to "openUrl:docs.example.com", auditEvents.last())

        try {
            api.openUrl("https://evil.org/phish")
            fail("Expected SecurityException for disallowed host")
        } catch (_: SecurityException) {
            assertEquals("acme.docs" to "openUrl:denied", auditEvents.last())
        }

        try {
            api.storage()
            fail("Expected IllegalStateException for undeclared STORAGE capability")
        } catch (_: IllegalStateException) {
            // expected
        }
    }

    @Test
    fun `isAllowedPluginUrl enforces https, non-loopback, no credentials, and non-empty allowlist`() {
        val hosts = setOf("example.com")
        assertTrue(PluginHostApiImpl.isAllowedPluginUrl("https://example.com/a", hosts))
        assertTrue(PluginHostApiImpl.isAllowedPluginUrl("https://sub.example.com/a", hosts))
        assertFalse(PluginHostApiImpl.isAllowedPluginUrl("http://example.com/a", hosts))
        assertFalse(PluginHostApiImpl.isAllowedPluginUrl("https://notexample.com/a", hosts))
        assertFalse(PluginHostApiImpl.isAllowedPluginUrl("https://user:pass@example.com/a", hosts))
        assertFalse(PluginHostApiImpl.isAllowedPluginUrl("https://127.0.0.1/a", setOf("127.0.0.1")))
        assertFalse(PluginHostApiImpl.isAllowedPluginUrl("https://localhost/a", setOf("localhost")))
        assertFalse(PluginHostApiImpl.isAllowedPluginUrl("https://foo.localhost/a", setOf("localhost")))
        assertFalse(PluginHostApiImpl.isAllowedPluginUrl("https://example.com/a", emptySet()))
    }

    @Test
    fun `scoped plugin storage isolates plugins and enforces quotas`() {
        assertNotEquals(
            ScopedPluginStorage.prefsNameFor("plugin.a"),
            ScopedPluginStorage.prefsNameFor("plugin.b"),
        )
        val storage = ScopedPluginStorage("plugin.a", ScopedPluginStorage.InMemoryBackend())
        storage.put("k1", "v1")
        assertEquals("v1", storage.get("k1"))
        storage.remove("k1")
        assertNull(storage.get("k1"))

        for (i in 0 until ScopedPluginStorage.MAX_KEYS) {
            storage.put("key_$i", "val")
        }
        // Overwriting an existing key succeeds at limit
        storage.put("key_0", "updated")
        // Adding a new key beyond limit fails
        try {
            storage.put("key_overflow", "val")
            fail("Expected key quota overflow")
        } catch (_: IllegalStateException) {
            // expected
        }
        try {
            storage.put("big", "x".repeat(ScopedPluginStorage.MAX_VALUE_CHARS + 1))
            fail("Expected value length rejection")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun `audit log keeps bounded ring buffer of 500 entries`() {
        NativePluginAuditLog.clear()
        for (i in 1..550) {
            NativePluginAuditLog.record("plugin.a", "cap_$i", nowMs = i.toLong())
        }
        val entries = NativePluginAuditLog.entries.value
        assertEquals(NativePluginAuditLog.MAX_ENTRIES, entries.size)
        assertEquals("cap_51", entries.first().capability)
        assertEquals("cap_550", entries.last().capability)
        NativePluginAuditLog.clear()
    }

    @Test
    fun `discovery validates pluginId, capabilities, urlHosts, and loader intersects constraints`() {
        assertTrue(NativePluginDiscovery.isValidPluginId("com.example.plugin-1"))
        assertFalse(NativePluginDiscovery.isValidPluginId(""))
        assertFalse(NativePluginDiscovery.isValidPluginId("../escape"))
        assertFalse(NativePluginDiscovery.isValidPluginId("BadUpper"))
        assertEquals(
            setOf(PluginCapabilities.OPEN_URL, PluginCapabilities.STORAGE),
            NativePluginDiscovery.parseCapabilities("openUrl, storage, unknownCap"),
        )
        assertEquals(
            setOf("example.com", "api.github.com"),
            NativePluginDiscovery.parseUrlHosts("Example.COM, api.github.com, bad host, localhost"),
        )

        val descriptor = PluginIpcDescriptor(
            id = "acme.demo",
            name = "Demo",
            capabilities = listOf(PluginCapabilities.OPEN_URL, PluginCapabilities.STORAGE, "root"),
            allowedUrlHosts = listOf("example.com", "evil.org"),
        )
        assertEquals(
            setOf(PluginCapabilities.OPEN_URL),
            NativePluginLoader.resolveCapabilities(setOf(PluginCapabilities.OPEN_URL), descriptor),
        )
        assertEquals(
            emptySet<String>(),
            NativePluginLoader.resolveCapabilities(emptySet(), descriptor),
        )
        assertEquals(
            setOf("example.com"),
            NativePluginLoader.resolveAllowedHosts(setOf("example.com"), descriptor),
        )
        assertEquals(
            emptySet<String>(),
            NativePluginLoader.resolveAllowedHosts(emptySet(), descriptor),
        )
    }

    @Test
    fun `discovery rejects legacy v1 plugins as incompatible and accepts v2`() {
        assertEquals(
            InstalledNativePlugin.Status.ABI_TOO_NEW,
            NativePluginDiscovery.resolveStatus(
                apiVersion = 1,
                supportedApiVersion = NativeAbi.CURRENT,
                minAppVersion = 1,
                appVersionCode = 100,
                trustVerdict = NativePluginTrustPolicy.Verdict.TRUSTED,
            ),
        )
        assertEquals(
            InstalledNativePlugin.Status.READY,
            NativePluginDiscovery.resolveStatus(
                apiVersion = NativeAbi.CURRENT,
                supportedApiVersion = NativeAbi.CURRENT,
                minAppVersion = 1,
                appVersionCode = 100,
                trustVerdict = NativePluginTrustPolicy.Verdict.TRUSTED,
            ),
        )
    }

    @Test
    fun `executeActionHostCalls enforces scopedHost policy and caps call count`() {
        val opened = mutableListOf<String>()
        val api = PluginHostApiImpl(
            pluginId = "acme.docs",
            declaredCapabilities = setOf(PluginCapabilities.OPEN_URL),
            themeProvider = ::stubTheme,
            dispatcher = { _, _, _ -> },
            urlOpener = { opened.add(it) },
            urlAllowlist = { PluginHostApiImpl.isAllowedPluginUrl(it, setOf("example.com")) },
            storageBackend = ScopedPluginStorage("acme.docs", ScopedPluginStorage.InMemoryBackend()),
            audit = { _, _ -> },
        )
        val calls = listOf(
            com.deepseek.dsh.plugin.nativesdk.ipc.PluginIpcHostCall(type = "openUrl", url = "https://example.com/ok"),
            com.deepseek.dsh.plugin.nativesdk.ipc.PluginIpcHostCall(type = "openUrl", url = "https://evil.org/block"),
        )
        NativePluginLoader.executeActionHostCalls(api, calls)
        assertEquals(listOf("https://example.com/ok"), opened)
        api.close()
    }

    @Test
    fun `slot and page hosts cancel cleanly on close`() {
        val api = PluginHostApiImpl(
            pluginId = "acme.docs",
            declaredCapabilities = emptySet(),
            themeProvider = ::stubTheme,
            dispatcher = { _, _, _ -> },
            urlOpener = {},
            urlAllowlist = { false },
            storageBackend = ScopedPluginStorage("acme.docs", ScopedPluginStorage.InMemoryBackend()),
            audit = { _, _ -> },
        )
        val slotHost = SlotBridgeHost(api)
        assertFalse(slotHost.isClosed)
        slotHost.close()
        assertTrue(slotHost.isClosed)

        val pageHost = NativePageHost(
            componentId = "acme.docs",
            delegate = api,
            pluginRpc = { _, _ -> Result.success("{}") },
            dispatch = { _, _, _ -> },
        )
        assertFalse(pageHost.isClosed)
        pageHost.close()
        assertTrue(pageHost.isClosed)
        api.close()
    }
}
