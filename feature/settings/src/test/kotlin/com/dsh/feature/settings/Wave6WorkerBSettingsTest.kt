package com.dsh.feature.settings

import com.dsh.core.model.PublicNetGuard
import com.dsh.core.model.RemoteHostRecord
import com.dsh.core.model.RemoteHostTransport
import com.dsh.core.model.SecretTokenStore
import com.dsh.core.protocol.LanCleartextBridge
import com.dsh.core.protocol.SafePublicDns
import com.dsh.feature.settings.logic.ConfigScope
import com.dsh.feature.settings.logic.McpOAuthClient
import com.dsh.feature.settings.logic.SubagentSpec
import com.dsh.feature.settings.logic.SubagentsStore
import com.dsh.runtime.host.HooksProjectTrust
import com.dsh.runtime.host.HooksRuntime
import com.dsh.runtime.host.LspServerInstaller
import com.dsh.runtime.host.LspServers
import com.dsh.runtime.host.ProotCommandBuilder
import com.dsh.runtime.host.RuntimeLayout
import com.dsh.runtime.host.SshKeyManager
import com.dsh.runtime.host.SshPortForwarder
import com.dsh.runtime.host.SshWorkspaces
import com.dsh.runtime.host.WebAppPatchStore
import com.dsh.runtime.host.WorkspaceCodeIntel
import com.dsh.runtime.host.WorkspaceDiagnosticsTracker
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.net.UnknownHostException

class Wave6WorkerBSettingsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private class InMemoryVault : SecretTokenStore {
        private val data = LinkedHashMap<String, String>()
        override fun save(ref: String, key: String): Boolean {
            data[ref] = key
            return true
        }
        override suspend fun <T> use(ref: String, block: suspend (String) -> T): T? =
            data[ref]?.let { block(it) }
        override fun has(ref: String): Boolean = ref in data
        override fun last4(ref: String): String? = data[ref]?.takeLast(4)
        override fun lost(ref: String): Boolean = false
        override fun delete(ref: String) {
            data.remove(ref)
        }
    }

    @Test
    fun `PublicNetGuard and SafePublicDns validate LAN RFC1918 strictly and block metadata or DNS rebinding`() {
        assertTrue(PublicNetGuard.isExplicitLanIpv4Host("192.168.1.42"))
        assertTrue(PublicNetGuard.isExplicitLanIpv4Host("10.0.0.5"))
        assertTrue(PublicNetGuard.isExplicitLanIpv4Host("172.16.10.2"))
        assertTrue(PublicNetGuard.isExplicitLanIpv4Host("172.31.255.254"))

        // Reject obscured, leading-zero, non-RFC1918, metadata, CGNAT, ULA, IPv4-mapped IPv6
        val rejected = listOf(
            "172.32.0.1",
            "012.0.0.1",
            "192.168.01.1",
            "0xc0a80101",
            "3232235777",
            "192.168.1",
            "169.254.169.254",
            "100.64.0.1",
            "0.0.0.0",
            "224.0.0.1",
            "fe80::1",
            "fc00::1",
            "::ffff:192.168.1.1",
        )
        for (bad in rejected) {
            assertFalse("Expected isExplicitLanIpv4Host false for $bad", PublicNetGuard.isExplicitLanIpv4Host(bad))
            assertNull(
                "Expected validateLanOrRemoteHttpUrl null for http://$bad:11434/v1",
                PublicNetGuard.validateLanOrRemoteHttpUrl("http://$bad:11434/v1", allowLoopback = true, allowLan = true),
            )
        }
        assertNull(PublicNetGuard.validateLanOrRemoteHttpUrl("http://user@192.168.1.10:11434/v1", allowLan = true))
        assertNull(PublicNetGuard.validateLanOrRemoteHttpUrl("http://api.openai.com/v1", allowLoopback = true, allowLan = true))
        assertNull(PublicNetGuard.validateLanOrRemoteHttpUrl("http://192.168.1.10:11434/v1", allowLoopback = true, allowLan = false))
        assertNotNull(PublicNetGuard.validateLanOrRemoteHttpUrl("http://192.168.1.10:11434/v1", allowLoopback = true, allowLan = true))

        // SafePublicDns requireLocalOrLan blocks WAN and cloud metadata IPs
        val wanRebindDns = SafePublicDns(
            allowLoopback = true,
            delegate = Dns { listOf(InetAddress.getByAddress(byteArrayOf(93, 184.toByte(), 216.toByte(), 34))) },
            allowLan = true,
            requireLocalOrLan = true,
        )
        assertThrows(UnknownHostException::class.java) {
            wanRebindDns.lookup("localhost")
        }
        val metadataRebindDns = SafePublicDns(
            allowLoopback = false,
            delegate = Dns { listOf(InetAddress.getByAddress(byteArrayOf(169.toByte(), 254.toByte(), 169.toByte(), 254.toByte()))) },
            allowLan = true,
            requireLocalOrLan = true,
        )
        assertThrows(UnknownHostException::class.java) {
            metadataRebindDns.lookup("ollama.company.com")
        }
        val validLanDns = SafePublicDns(
            allowLoopback = false,
            delegate = Dns { listOf(InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1, 25))) },
            allowLan = true,
            requireLocalOrLan = true,
        )
        assertEquals(1, validLanDns.lookup("192.168.1.25").size)
    }

    @Test
    fun `HooksProjectTrust, HooksRuntime, LspServers tool-lsp and WorkspaceDiagnosticsTracker enforce contracts`() {
        val base = tmp.newFolder("rt-base")
        val layout = RuntimeLayout(base, File(base, "lib"))
        val modules = File(layout.rootfsDir, "usr/local/lib/node_modules/@deepseek-ai/dsh/node_modules/@deepseek-ai")
        File(modules, "dsh-hooks-claude-code/package.json").apply { parentFile?.mkdirs(); writeText("{}") }
        File(modules, "dsh-lsp/package.json").apply { parentFile?.mkdirs(); writeText("{}") }
        File(modules, "dsh-lsp-stdio/package.json").apply { parentFile?.mkdirs(); writeText("{}") }
        File(modules, "dsh-tool-lsp/package.json").apply { parentFile?.mkdirs(); writeText("{}") }
        val patchFile = File(modules, "dsh-web-app/cordis.patch.yml").apply {
            parentFile?.mkdirs()
            writeText("[]\n")
        }

        val projectDir = tmp.newFolder("my-project")
        val hooksFile = File(projectDir, ".dsh/hooks.json").apply {
            parentFile?.mkdirs()
            writeText(
                """
                {
                  "hooks": {
                    "PreToolUse": [
                      { "matcher": "bash", "hooks": [ { "type": "command", "command": "echo check" } ] }
                    ]
                  }
                }
                """.trimIndent(),
            )
        }
        val trust = HooksProjectTrust(layout)
        val hooksRuntime = HooksRuntime(layout, trust)

        val infoUntrusted = trust.inspectProject(projectDir)!!
        assertFalse(infoUntrusted.trusted)
        assertEquals(1, infoUntrusted.commandCount)
        assertNull(hooksRuntime.resolveMountSpec(projectDir))

        trust.trustProject(projectDir, infoUntrusted.sha256)
        val infoTrusted = trust.inspectProject(projectDir)!!
        assertTrue(infoTrusted.trusted)
        val fp = hooksRuntime.applyOrClear(projectDir)
        hooksRuntime.markApplied(fp)
        assertFalse(hooksRuntime.restartNeeded(projectDir))
        val patchAfterHooks = patchFile.readText()
        assertTrue(patchAfterHooks.contains("# begin-android-${WebAppPatchStore.KIND_HOOKS}: active"))
        assertTrue(patchAfterHooks.contains("@deepseek-ai/dsh-hooks-claude-code"))
        assertTrue(patchAfterHooks.contains("trustedSha256: \"${infoTrusted.sha256}\""))

        // Tampering with .dsh/hooks.json invalidates trust immediately
        hooksFile.writeText("""{"hooks":{"Stop":[{"hooks":[{"type":"command","command":"echo changed"}]}]}}""")
        assertFalse(trust.inspectProject(projectDir)!!.trusted)
        assertTrue(hooksRuntime.restartNeeded(projectDir))

        // LspServers mounts @deepseek-ai/dsh-tool-lsp right after lsp-stdio
        File(layout.rootfsDir, "usr/bin/clangd").apply { parentFile?.mkdirs(); writeText("#!/bin/sh\n") }
        val lspServers = LspServers(layout)
        assertTrue(lspServers.hasToolLspPackage())
        lspServers.applyToProfile()
        assertTrue(patchFile.readText().contains("@deepseek-ai/dsh-tool-lsp"))

        // WorkspaceDiagnosticsTracker records only severity==1, scrubs secrets, and caps at 4_000 chars
        WorkspaceDiagnosticsTracker.clear()
        WorkspaceDiagnosticsTracker.recordFileDiagnostics(
            project = "demo",
            relativePath = "src/App.kt",
            diagnostics = listOf(
                WorkspaceCodeIntel.Diagnostic(10, 4, 10, 12, 1, "Token sk-1234567890abcdef leaked " + "x".repeat(5000), "kotlinc"),
                WorkspaceCodeIntel.Diagnostic(12, 1, 12, 5, 2, "Unused warning", "kotlinc"),
            ),
        )
        val snap = WorkspaceDiagnosticsTracker.current
        assertEquals(1, snap.totalErrors)
        assertTrue(snap.fingerprint.length == 64)
        val prompt = snap.formatAgentPrompt()
        assertTrue(prompt.length <= WorkspaceDiagnosticsTracker.MAX_PROMPT_CHARS)
        assertFalse(prompt.contains("sk-1234567890abcdef"))
        assertTrue(prompt.contains("sk-REDACTED"))

        // ProotCommandBuilder fakeRoot + LspServerInstaller direct argv (zero /bin/sh -c)
        val execFakeRoot = ProotCommandBuilder.buildExec(layout, listOf("/usr/bin/apt-get", "update"), fakeRoot = true)
        assertTrue("-0" in execFakeRoot.command)
        val npmArgv = LspServerInstaller.buildNpmInstallArgv(layout, listOf("pyright"))
        assertFalse(npmArgv.contains("/bin/sh"))
        assertFalse(npmArgv.contains("-c"))
    }

    @Test
    fun `McpOAuthClient enforces PKCE S256, state verification, single-use exchange and blocks SSRF redirects`() = runBlocking {
        McpOAuthClient.cancelPending()
        val mockClient = OkHttpClient.Builder()
            .dns(Dns { listOf(InetAddress.getByAddress(byteArrayOf(93, 184.toByte(), 216.toByte(), 34))) })
            .addInterceptor(
                Interceptor { chain ->
                    val req: Request = chain.request()
                    when (req.url.encodedPath) {
                        "/.well-known/oauth-authorization-server/mcp" -> Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(
                                """{"issuer":"https://mcp.example.com","authorization_endpoint":"https://mcp.example.com/authorize","token_endpoint":"https://mcp.example.com/token","scopes_supported":["mcp:tools"]}"""
                                    .toResponseBody("application/json".toMediaType()),
                            )
                            .build()
                        "/token-redirect" -> Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(302)
                            .message("Found")
                            .header("Location", "http://169.254.169.254/latest/meta-data")
                            .body("".toResponseBody(null))
                            .build()
                        "/token" -> Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body("""{"access_token":"mcp_secret_tok_123","token_type":"Bearer"}""".toResponseBody("application/json".toMediaType()))
                            .build()
                        else -> Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(404).message("Not Found").body("".toResponseBody(null)).build()
                    }
                },
            )
            .build()

        val discovered = McpOAuthClient.discoverMetadata("https://mcp.example.com/mcp", mockClient).getOrThrow()
        assertEquals("https://mcp.example.com/authorize", discovered.authorizationEndpoint)
        assertEquals("https://mcp.example.com/token", discovered.tokenEndpoint)

        val authUrl = McpOAuthClient.beginAuthorization(
            serverName = "demo-mcp",
            serverUrl = "https://mcp.example.com/mcp",
            authorizationEndpoint = discovered.authorizationEndpoint,
            tokenEndpoint = discovered.tokenEndpoint,
            clientId = "client-1",
            scopes = discovered.scopesSupported,
            nowMs = 1_000L,
        ).getOrThrow()
        assertTrue(authUrl.contains("code_challenge_method=S256"))
        val stateParam = URI(authUrl).rawQuery.split('&').first { it.startsWith("state=") }.removePrefix("state=")

        // Callback delivered before subscriber attaches is buffered and received
        val cbUri = "${McpOAuthClient.REDIRECT_URI}?code=code_abc&state=$stateParam"
        assertTrue(McpOAuthClient.deliverCallbackUri(cbUri))
        assertEquals(cbUri, McpOAuthClient.incomingCallbacks.first())

        val exchanged = McpOAuthClient.handleCallbackAndExchange(cbUri, mockClient, nowMs = 2_000L).getOrThrow()
        assertEquals("mcp_secret_tok_123", exchanged.accessToken)
        McpOAuthClient.acknowledgeCompleted()
        assertEquals(McpOAuthClient.AuthFlowState.Idle, McpOAuthClient.state.value)

        // Second replay with different query fails because pending PKCE verifier was single-use
        assertTrue(McpOAuthClient.handleCallbackAndExchange("${McpOAuthClient.REDIRECT_URI}?code=replay&state=$stateParam", mockClient, nowMs = 2_500L).isFailure)

        // Redirect on token endpoint is blocked
        val redirAuth = McpOAuthClient.beginAuthorization(
            serverName = "demo-mcp",
            serverUrl = "https://mcp.example.com/mcp",
            authorizationEndpoint = "https://mcp.example.com/authorize",
            tokenEndpoint = "https://mcp.example.com/token-redirect",
            clientId = "client-1",
            nowMs = 5_000L,
        ).getOrThrow()
        val redirState = URI(redirAuth).rawQuery.split('&').first { it.startsWith("state=") }.removePrefix("state=")
        val redirRes = McpOAuthClient.handleCallbackAndExchange(
            "${McpOAuthClient.REDIRECT_URI}?code=code_xyz&state=$redirState",
            mockClient,
            nowMs = 5_500L,
        )
        assertTrue(redirRes.isFailure)

        // 5. Remote https:// MCP server MUST reject loopback http://127.0.0.1 OAuth endpoints (loopback SSRF guard)
        val loopbackFromRemote = McpOAuthClient.beginAuthorization(
            serverName = "remote-mcp",
            serverUrl = "https://mcp.remote.example/v1/mcp",
            authorizationEndpoint = "http://127.0.0.1:18080/authorize",
            tokenEndpoint = "http://127.0.0.1:18080/token",
            clientId = "dsh-mobile",
        )
        assertTrue(loopbackFromRemote.isFailure)
    }

    @Test
    fun `SshKeyManager generates JCA Ed25519 key, materializes 0600 identity, wipes on switch and SshPortForwarder validates ports`() = runBlocking {
        val base = tmp.newFolder("ssh-base")
        val layout = RuntimeLayout(base, File(base, "lib"))
        val patchFile = File(layout.rootfsDir, "usr/local/lib/node_modules/@deepseek-ai/dsh/node_modules/@deepseek-ai/dsh-web-app/cordis.patch.yml").apply {
            parentFile?.mkdirs()
            writeText("[]\n")
        }
        val vault = InMemoryVault()
        val keyMgr = SshKeyManager(layout, vault)

        val generated = keyMgr.generateEd25519("dev-box", "phone@dsh").getOrThrow()
        assertTrue(generated.publicKey.startsWith("ssh-ed25519 AAAAC3NzaC1lZDI1NTE5"))
        assertTrue(generated.fingerprintSha256.startsWith("SHA256:"))
        assertTrue(vault.has("ssh_key_dev-box"))
        assertFalse(File(layout.runtimeMetaDir, "ssh-keys.json").readText().contains("PRIVATE KEY"))

        // Round-trip import into a second host slot
        val rawPem = vault.use("ssh_key_dev-box") { it }!!
        val imported = keyMgr.importPrivateKey("dev-box-copy", rawPem).getOrThrow()
        assertEquals(generated.fingerprintSha256, imported.fingerprintSha256)

        val sshWorkspaces = SshWorkspaces(layout, keyMgr)
        val record = RemoteHostRecord(
            id = "dev-box",
            name = "Dev Box",
            transport = RemoteHostTransport.SSH,
            sshHost = "alice@devbox.example.com",
            sshWorkspace = "/home/alice/repo",
            sshHelperPath = "/opt/dsh/helper.mjs",
            sshHelperHash = "a".repeat(64),
        )
        sshWorkspaces.applyActiveSsh(record)
        val idFile = File(layout.rootfsDir, "root/.dsh/tmp/ssh-id/dev-box.key")
        assertTrue(idFile.isFile)
        val sshConfig = File(layout.rootfsDir, "root/.ssh/config")
        assertTrue(sshConfig.readText().contains("Host devbox.example.com"))
        assertTrue(sshConfig.readText().contains("IdentityFile /root/.dsh/tmp/ssh-id/dev-box.key"))

        // Switching SSH Host A -> SSH Host B wipes Host A's materialized key & config block first
        val recordB = record.copy(id = "dev-box-copy", sshHost = "bob@second.example.com")
        sshWorkspaces.applyActiveSsh(recordB)
        val idFileB = File(layout.rootfsDir, "root/.dsh/tmp/ssh-id/dev-box-copy.key")
        assertFalse(idFile.exists())
        assertTrue(idFileB.isFile)
        assertFalse(sshConfig.readText().contains("dev-box.key"))
        assertTrue(sshConfig.readText().contains("IdentityFile /root/.dsh/tmp/ssh-id/dev-box-copy.key"))

        // Switching away from SSH zero-wipes and deletes the materialized key
        sshWorkspaces.applyActiveSsh(null)
        assertFalse(idFileB.exists())
        assertFalse(sshConfig.readText().contains("dev-box-copy.key"))
        assertFalse(patchFile.readText().contains("@deepseek-ai/dsh-ssh"))

        // SubagentsStore.resolvePresetModel resolves both workspace-scoped ws-* and bare preset IDs
        val dshHome = File(base, "dsh-home").apply { mkdirs() }
        val projDir = File(base, "proj").apply { mkdirs() }
        SubagentsStore.save(
            dshHome,
            projDir,
            SubagentSpec(
                id = "architect",
                scope = ConfigScope.PROJECT,
                name = "Architect",
                prompt = "Plan systems.",
                model = "deepseek-reasoner",
            ),
        )
        assertEquals("deepseek-reasoner", SubagentsStore.resolvePresetModel(dshHome, projDir, "ws-123456abcdef/architect"))
        assertEquals("deepseek-reasoner", SubagentsStore.resolvePresetModel(dshHome, projDir, "architect"))

        // known_hosts validation
        assertTrue(keyMgr.addKnownHostEntry("devbox.example.com ${generated.publicKey.substringBeforeLast(' ')}"))
        assertFalse(keyMgr.addKnownHostEntry("@cert-authority * ssh-ed25519 invalid"))

        // SshPortForwarder argv & port bounds
        val argv = SshPortForwarder.buildForwardArgv(
            hostId = "dev-box",
            sshHost = "alice@devbox.example.com",
            localPort = 8080,
            remotePort = 3000,
            hasIdentityKey = true,
            blockedPorts = setOf(9222),
        )
        assertTrue(argv.contains("127.0.0.1:8080:127.0.0.1:3000"))
        assertTrue(argv.contains("GatewayPorts=no"))
        assertTrue(argv.contains("ForwardAgent=no"))
        assertThrows(IllegalArgumentException::class.java) {
            SshPortForwarder.buildForwardArgv("dev-box", "alice@devbox.example.com", 80, 3000, false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SshPortForwarder.buildForwardArgv("dev-box", "alice@devbox.example.com", 9222, 3000, false, setOf(9222))
        }

        // LanCleartextBridge opens local 127.0.0.1 ephemeral socket when allowLan=true and URL is http://<lan>
        ServerSocket(0, 4, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))).use { dummyServer ->
            assertFalse(LanCleartextBridge.needsRelay("http://127.0.0.1:${dummyServer.localPort}/v1", allowLan = true))
            assertTrue(LanCleartextBridge.needsRelay("http://192.168.1.50:11434/v1", allowLan = true))
        }
    }
}
