package com.dsh.runtime.host

import com.dsh.core.model.RemoteHostRecord
import com.dsh.core.model.RemoteHostTransport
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

class SshWorkspacesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun validSsh() = RemoteHostRecord(
        id = "ssh_1",
        name = "Dev Server",
        transport = RemoteHostTransport.SSH,
        sshHost = "alice@dev.internal",
        sshWorkspace = "/home/alice/project",
        sshHelperPath = "/opt/dsh/ssh-helper.mjs",
        sshHelperHash = "a".repeat(64),
        sshLaunchKind = "node-script",
        sshNodePath = "/usr/bin/node",
    )

    @Test
    fun `validates strict dsh-ssh fields and rejects injection or relative paths`() {
        assertNull(SshWorkspaces.validate(validSsh()))
        assertNotNull(SshWorkspaces.validate(validSsh().copy(sshHost = "bad host;id")))
        assertNotNull(SshWorkspaces.validate(validSsh().copy(sshWorkspace = "relative/dir")))
        assertNotNull(SshWorkspaces.validate(validSsh().copy(sshHelperPath = "helper.mjs")))
        assertNotNull(SshWorkspaces.validate(validSsh().copy(sshHelperHash = "deadbeef")))
        assertNotNull(SshWorkspaces.validate(validSsh().copy(sshLaunchKind = "shell")))
        assertNull(SshWorkspaces.validate(validSsh().copy(sshLaunchKind = "executable", sshNodePath = "")))
        // Wave 5.6 strict host/path validation:
        assertNotNull(SshWorkspaces.validate(validSsh().copy(sshHost = "a@b@c")))
        assertNotNull(SshWorkspaces.validate(validSsh().copy(sshHost = "bad..host")))
        assertNotNull(SshWorkspaces.validate(validSsh().copy(sshHost = "trailing-")))
        assertNotNull(SshWorkspaces.validate(validSsh().copy(sshWorkspace = "/home/alice/../etc")))
        assertNotNull(SshWorkspaces.validate(validSsh().copy(sshWorkspace = "/home/alice\u0000bad")))
        assertNotNull(SshWorkspaces.validate(validSsh().copy(sshHelperPath = "/opt/dsh/")))
        assertNotNull(SshWorkspaces.validate(validSsh().copy(sshNodePath = "/usr/bin/../node")))
    }

    @Test
    fun `writes and removes KIND_SSH block in cordis patch without touching other blocks`() = runBlocking {
        val layout = RuntimeLayout(tmp.root, File(tmp.root, "lib"))
        val patch = webAppPatchFile(layout).apply {
            parentFile?.mkdirs()
            writeText("# base\n- id: base\n  name: test\n")
        }
        WebAppPatchStore.upsertBlock(patch, WebAppPatchStore.KIND_MCP, "demo", "- id: mcp-demo\n  name: demo")

        val ssh = SshWorkspaces(layout)
        val fp = ssh.applyActiveSsh(validSsh())
        val withSsh = patch.readText()
        assertTrue(withSsh.contains("# begin-android-ssh: active"))
        assertTrue(withSsh.contains("- insert:"))
        assertTrue(withSsh.contains("@deepseek-ai/dsh-ssh"))
        assertTrue(withSsh.contains("@deepseek-ai/dsh-fs-ssh"))
        assertTrue(withSsh.contains("helperHash: \"${"a".repeat(64)}\""))
        assertTrue(withSsh.contains("# begin-android-mcp: demo"))
        assertTrue(ssh.restartNeeded(validSsh()))
        ssh.markApplied(fp)
        assertFalse(ssh.restartNeeded(validSsh()))

        // Switching back to local phone clears KIND_SSH cleanly:
        ssh.applyActiveSsh(null)
        val cleared = patch.readText()
        assertFalse(cleared.contains("@deepseek-ai/dsh-ssh"))
        assertTrue(cleared.contains("# begin-android-mcp: demo"))
        assertEquals(emptySet<String>(), WebAppPatchStore.managedIds(patch, WebAppPatchStore.KIND_SSH))
    }
}
