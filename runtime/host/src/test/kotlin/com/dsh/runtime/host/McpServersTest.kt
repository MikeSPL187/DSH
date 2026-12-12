package com.dsh.runtime.host

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class McpServersTest {
    private val http = McpServers.Server("github", McpServers.HTTP, url = "https://api.githubcopilot.com/mcp/", hasToken = true)
    private val stdio = McpServers.Server("docs", McpServers.STDIO, command = "npx", args = listOf("-y", "@modelcontextprotocol/server-filesystem", "/workspace/docs"))

    @Test
    fun `names, addresses and token refs`() {
        assertTrue(McpServers.validName("git-hub_2"))
        assertFalse(McpServers.validName("git hub"))
        assertFalse(McpServers.validName("a".repeat(33)))
        assertTrue(McpServers.validUrl("https://mcp.linear.app/mcp"))
        assertTrue(McpServers.validUrl("http://localhost:3000/mcp"))
        assertFalse(McpServers.validUrl("http://example.com/mcp"))
        assertFalse(McpServers.validUrl("https://"))
        assertFalse(McpServers.validUrl("https://a b"))
        val gitHubTokenRef = McpServers.tokenRefOf("git-hub")
        assertTrue(gitHubTokenRef.startsWith("MCP_GIT_HUB_") && gitHubTokenRef.endsWith("_TOKEN"))
        assertTrue(McpServers.validCredentialRef(gitHubTokenRef))
        assertNotEquals(McpServers.tokenRefOf("my-srv"), McpServers.tokenRefOf("my_srv"))
        assertNotEquals(McpServers.tokenRefOf("my-srv"), McpServers.tokenRefOf("MY-SRV"))
        assertNotEquals(McpServers.envRefOf("my-srv", "API_KEY"), McpServers.envRefOf("my_srv", "API_KEY"))
        assertNotEquals(McpServers.envRefOf("a_env", "B"), McpServers.envRefOf("a", "ENV_B"))
        assertEquals("npx" to listOf("-y", "pkg"), McpServers.splitCommand("  npx   -y  pkg "))
    }

    @Test
    fun `http block holds only the credential reference, strings are quoted`() {
        val block = McpServers.render(http.copy(url = "https://x.test/mcp?q=\"a\"#b"))
        assertTrue(block.startsWith("# begin-android-mcp: github\n- insert:\n"))
        assertTrue(block.trimEnd().endsWith("# end-android-mcp: github"))
        assertTrue(block.contains("url: \"https://x.test/mcp?q=\\\"a\\\"#b\""))
        assertTrue(block.contains("ref: \"${McpServers.tokenRefOf("github")}\""))
        assertTrue(block.contains("prefix: \"Bearer \""))
        assertFalse(McpServers.render(http.copy(hasToken = false)).contains("credentialHeaders"))
        val s = McpServers.render(stdio)
        assertTrue(s.contains("command: \"npx\""))
        assertTrue(s.contains("args: [\"-y\", \"@modelcontextprotocol/server-filesystem\", \"/workspace/docs\"]"))
    }

    @Test
    fun `mount replaces only our blocks and keeps plugin blocks`() {
        val plugin = "# begin-android-installed: dsh-x\n- insert:\n    - id: x\n      name: dsh-x\n# end-android-installed: dsh-x\n"
        val once = McpServers.mount("[]\n", listOf(http))
        assertTrue(once.startsWith("# begin-android-mcp: github"))
        val withPlugin = once.trimEnd() + "\n\n" + plugin
        val twice = McpServers.mount(withPlugin, listOf(stdio))
        assertFalse(twice.contains("github"))
        assertTrue(twice.contains("# begin-android-installed: dsh-x"))
        assertTrue(twice.contains("# begin-android-mcp: docs"))
        assertEquals("[]\n", McpServers.mount(McpServers.mount("[]\n", listOf(http)), emptyList()))
        assertEquals(plugin, McpServers.mount(plugin.trimEnd() + "\n\n" + McpServers.render(http), emptyList()))
    }

    @Test
    fun `put writes registry and patch, allows distinct names without tokenRef collision`() {
        val root = kotlin.io.path.createTempDirectory("mcp").toFile()
        try {
            val layout = RuntimeLayout(baseDir = root, nativeLibraryDir = java.io.File(root, "lib"))
            val patch = webAppPatchFile(layout).apply { parentFile.mkdirs(); writeText("[]\n") }
            val servers = McpServers(layout, java.io.File(root, "mcp.json"))
            servers.put(http.copy(name = "git-hub"))
            assertEquals(listOf("git-hub"), servers.list().map { it.name })
            assertFalse(java.io.File(root, "mcp.json").readText().contains("tokenTail"))
            assertTrue(patch.readText().contains("# begin-android-mcp: git-hub"))
            // Distinct names that previously collided on MCP_GIT_HUB_TOKEN now have unique token refs.
            servers.put(stdio.copy(name = "git_hub"))
            assertEquals(setOf("git-hub", "git_hub"), servers.list().map { it.name }.toSet())
            servers.remove("git_hub")
            servers.put(stdio)
            servers.remove("git-hub")
            assertEquals(listOf("docs"), servers.list().map { it.name })
            assertFalse(patch.readText().contains("git-hub"))
        } finally {
            root.deleteRecursively()
        }
    }
    @Test
    fun `legacy token suffix is erased and applied configuration is tracked`() {
        val root = kotlin.io.path.createTempDirectory("mcp-legacy").toFile()
        try {
            val layout = RuntimeLayout(baseDir = root, nativeLibraryDir = java.io.File(root, "lib"))
            webAppPatchFile(layout).apply { parentFile!!.mkdirs(); writeText("[]\n") }
            val registry = java.io.File(root, "mcp.json").apply {
                writeText("""[{"name":"docs","kind":"http","url":"https://example.com/mcp","hasToken":true,"tokenTail":"WXYZ"}]""")
            }
            val servers = McpServers(layout, registry)
            assertTrue(servers.list().single().hasToken)
            assertFalse(registry.readText().contains("WXYZ"))
            assertTrue(servers.restartNeeded())
            servers.markApplied(servers.applyToProfile())
            assertFalse(servers.restartNeeded())
            servers.put(servers.list().single().copy(url = "https://example.com/v2"))
            assertTrue(servers.restartNeeded())
        } finally { root.deleteRecursively() }
    }

}
