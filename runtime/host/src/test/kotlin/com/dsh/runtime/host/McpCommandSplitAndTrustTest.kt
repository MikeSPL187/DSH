package com.dsh.runtime.host

import com.dsh.core.model.SecretTokenStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class McpCommandSplitAndTrustTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `POSIX splitCommand handles single quotes, double quotes, escapes and rejects unclosed quotes`() {
        assertEquals(
            "npx" to listOf("-y", "@mcp/fs", "/workspace/my project", "a b", "say \"hi\""),
            McpServers.splitCommand("""npx -y @mcp/fs "/workspace/my project" 'a b' "say \"hi\"" """),
        )
        assertEquals(
            "python3" to listOf("/workspace/a b/run.py"),
            McpServers.splitCommand("""python3 /workspace/a\ b/run.py"""),
        )
        assertNull(McpServers.splitCommand("""npx -y "unclosed"""))
        assertNull(McpServers.splitCommand("""npx -y 'unclosed"""))
        assertNull(McpServers.splitCommand("""npx -y trailing\"""))
        assertNull(McpServers.splitCommand("   "))
    }

    @Test
    fun `credentialEnv renders only credential refs without raw secrets`() {
        val expectedRef = McpServers.envRefOf("linear", "LINEAR_API_KEY")
        val srv = McpServers.Server(
            name = "linear",
            kind = McpServers.STDIO,
            command = "npx",
            args = listOf("-y", "linear-mcp"),
            credentialEnv = mapOf("LINEAR_API_KEY" to expectedRef),
        )
        val rendered = McpServers.render(srv)
        assertTrue(rendered.contains("credentialEnv:"))
        assertTrue(rendered.contains("LINEAR_API_KEY:"))
        assertTrue(expectedRef.startsWith("MCP_LINEAR_") && expectedRef.endsWith("_ENV_LINEAR_API_KEY"))
        assertTrue(rendered.contains("ref: \"$expectedRef\""))
    }

    @Test
    fun `McpSecretSyncQueue persists only refs and flushes secrets from SecretTokenStore`() = runBlocking {
        val queueFile = File(tmp.newFolder("q"), "queue.json")
        val queue = McpSecretSyncQueue(queueFile)
        val fakeVault = object : SecretTokenStore {
            val map = mutableMapOf<String, String>()
            override fun save(ref: String, key: String): Boolean { map[ref] = key; return true }
            override fun has(ref: String): Boolean = ref in map
            override fun last4(ref: String): String? = map[ref]?.takeLast(4)
            override fun lost(ref: String): Boolean = false
            override suspend fun <T> use(ref: String, block: suspend (String) -> T): T? = map[ref]?.let { block(it) }
            override fun delete(ref: String) { map.remove(ref) }
        }

        val ref = McpServers.envRefOf("github", "GITHUB_TOKEN")
        fakeVault.save(queue.vaultKeyFor(ref), "ghp_super_secret_1234")
        queue.enqueue(ref, McpSecretSyncQueue.Action.SET)

        // На диске не должно быть значения секрета — только ссылка.
        val diskText = queueFile.readText()
        assertTrue(diskText.contains(ref))
        assertFalse(diskText.contains("ghp_super_secret_1234"))

        val pushed = mutableMapOf<String, String>()
        val count = queue.flush(
            vault = fakeVault,
            setCredential = { r, v -> pushed[r] = v; true },
            unsetCredential = { true },
        )
        assertEquals(1, count)
        assertEquals("ghp_super_secret_1234", pushed[ref])
        assertTrue(queue.list().isEmpty())
    }

    @Test
    fun `McpSecretSyncQueue shares a global monitor per canonical queue file path`() {
        val dir = tmp.newFolder("shared-lock")
        val fileA = File(dir, "queue.json")
        val fileB = File(dir, "./queue.json")
        val other = File(dir, "other.json")
        assertTrue(McpSecretSyncQueue.lockForPath(fileA) === McpSecretSyncQueue.lockForPath(fileB))
        assertFalse(McpSecretSyncQueue.lockForPath(fileA) === McpSecretSyncQueue.lockForPath(other))
    }

    @Test
    fun `McpProjectTrust verifies SHA-256 and invalidates trust when dot-mcp-json changes`() {
        val project = tmp.newFolder("project")
        val trust = McpProjectTrust(File(tmp.newFolder("meta"), "trust.json"))
        val mcpFile = File(project, ".mcp.json")
        mcpFile.writeText(
            """
            {
              "mcpServers": {
                "docs": { "command": "npx", "args": ["-y", "docs-mcp"], "env": { "SECRET": "raw" } },
                "api": { "url": "https://example.com/mcp" }
              }
            }
            """.trimIndent(),
        )

        val before = trust.inspectProject(project)
        assertNotNull(before)
        assertFalse(before!!.trusted)
        assertEquals(2, before.servers.size)

        trust.trustProject(project, before.sha256)
        val after = trust.inspectProject(project)
        assertTrue(after!!.trusted)

        // Изменение файла меняет SHA-256 -> доверие автоматически сбрасывается.
        mcpFile.appendText("\n ")
        val modified = trust.inspectProject(project)
        assertFalse(modified!!.trusted)
    }
}
