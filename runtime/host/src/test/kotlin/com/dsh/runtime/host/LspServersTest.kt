package com.dsh.runtime.host

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class LspServersTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `presets cover main languages and pylsp is disabled by default to avoid py conflict`() {
        val ids = LspServers.PRESETS.map { it.id }
        assertTrue("typescript" in ids)
        assertTrue("python" in ids)
        assertTrue("kotlin" in ids)
        assertTrue("rust" in ids)
        assertTrue("go" in ids)
        assertTrue("cpp" in ids)
        val pylsp = LspServers.PRESETS.first { it.id == "pylsp" }
        assertFalse(pylsp.enabled)
    }

    @Test
    fun `applyToProfile mounts only enabled and installed servers and preserves other patch blocks`() {
        val layout = RuntimeLayout(tmp.root, File(tmp.root, "lib"))
        val modules = File(layout.rootfsDir, "usr/local/lib/node_modules/@deepseek-ai/dsh/node_modules/@deepseek-ai")
        File(modules, "dsh-lsp/package.json").apply { parentFile?.mkdirs(); writeText("{}") }
        File(modules, "dsh-lsp-stdio/package.json").apply { parentFile?.mkdirs(); writeText("{}") }
        val patch = webAppPatchFile(layout).apply {
            parentFile?.mkdirs()
            writeText("# base\n")
        }
        WebAppPatchStore.upsertBlock(patch, WebAppPatchStore.KIND_MCP, "demo", "- id: mcp-demo\n  name: demo")

        val servers = LspServers(layout)
        // Ни одного бинарника ещё нет — KIND_LSP не должен монтироваться!
        val fpEmpty = servers.applyToProfile()
        assertFalse(patch.readText().contains("@deepseek-ai/dsh-lsp-stdio"))
        assertTrue(patch.readText().contains("# begin-android-mcp: demo"))
        assertFalse(servers.restartNeeded())

        // Устанавливаем только clangd и rust-analyzer (внутри rootfs /usr/bin).
        val usrBin = File(layout.rootfsDir, "usr/bin").apply { mkdirs() }
        File(usrBin, "clangd").writeText("#!/bin/sh\n")
        File(usrBin, "rust-analyzer").writeText("#!/bin/sh\n")

        assertTrue(servers.isCommandInstalled("clangd"))
        assertTrue(servers.isCommandInstalled("/usr/bin/clangd"))
        assertFalse(servers.isCommandInstalled("typescript-language-server"))
        assertEquals("/usr/bin/clangd", servers.resolveGuestCommand("clangd"))

        assertTrue(servers.restartNeeded())
        val fpInstalled = servers.applyToProfile()
        val text = patch.readText()
        assertTrue(text.contains("# begin-android-lsp: active"))
        assertTrue(text.contains("@deepseek-ai/dsh-lsp-stdio"))
        assertTrue(text.contains("\"/usr/bin/clangd\""))
        assertTrue(text.contains("\"/usr/bin/rust-analyzer\""))
        assertFalse(text.contains("typescript-language-server"))
        assertFalse(text.contains("kotlin-language-server"))
        assertTrue(text.contains("# begin-android-mcp: demo"))

        servers.markApplied(fpInstalled)
        assertFalse(servers.restartNeeded())

        // Выключаем cpp -> в патче остаётся только rust.
        assertTrue(servers.setEnabled("cpp", false))
        val afterDisable = patch.readText()
        assertFalse(afterDisable.contains("\"/usr/bin/clangd\""))
        assertTrue(afterDisable.contains("\"/usr/bin/rust-analyzer\""))
        assertTrue(servers.restartNeeded())

        // Выключаем последний -> блок KIND_LSP полностью очищается.
        assertTrue(servers.setEnabled("rust", false))
        val cleared = patch.readText()
        assertFalse(cleared.contains("@deepseek-ai/dsh-lsp-stdio"))
        assertTrue(cleared.contains("# begin-android-mcp: demo"))
        assertEquals(emptySet<String>(), WebAppPatchStore.managedIds(patch, WebAppPatchStore.KIND_LSP))
        assertEquals(fpEmpty, servers.fingerprint())
    }

    @Test
    fun `isCommandInstalled resolves internal rootfs symlinks and rejects traversal`() {
        val layout = RuntimeLayout(tmp.root, File(tmp.root, "lib"))
        val usrBin = File(layout.rootfsDir, "usr/bin").apply { mkdirs() }
        val localBin = File(layout.rootfsDir, "usr/local/bin").apply { mkdirs() }
        val realTarget = File(layout.rootfsDir, "usr/local/lib/ts-server.js").apply {
            parentFile?.mkdirs()
            writeText("console.log('ok')\n")
        }
        val outside = File(tmp.root, "outside-bin").apply { writeText("nope") }

        val sym = File(localBin, "ts-ls").toPath()
        Files.createSymbolicLink(sym, sym.parent.relativize(realTarget.toPath()))
        val absSym = File(usrBin, "abs-ls").toPath()
        Files.createSymbolicLink(absSym, java.nio.file.Paths.get("/usr/local/lib/ts-server.js"))
        val escapeSym = File(usrBin, "escape-ls").toPath()
        Files.createSymbolicLink(escapeSym, outside.toPath())

        val servers = LspServers(layout)
        assertTrue(servers.isCommandInstalled("ts-ls"))
        assertTrue(servers.isCommandInstalled("abs-ls"))
        assertFalse(servers.isCommandInstalled("../outside-bin"))
        assertFalse(servers.isCommandInstalled("/usr/bin/../outside-bin"))
        assertFalse(servers.isCommandInstalled("bad cmd;id"))
        // Абсолютный симлинк вне rootfs должен отклоняться.
        assertNull(servers.resolveGuestCommand("escape-ls"))
        assertNotNull(servers.resolveGuestCommand("ts-ls"))
    }

    @Test
    fun `deduplicates conflicting extensions across enabled servers`() {
        val servers = listOf(
            LspServers.Server("pyright", "Pyright", "pyright-langserver", emptyList(), mapOf(".py" to "python"), enabled = true),
            LspServers.Server("pylsp", "Pylsp", "pylsp", emptyList(), mapOf(".py" to "python", ".pyw" to "python"), enabled = true),
        )
        val mountable = LspServers.resolveMountable(servers) { true }
        assertEquals(2, mountable.size)
        assertEquals(setOf(".py"), mountable[0].extensionToLanguage.keys)
        assertEquals(setOf(".pyw"), mountable[1].extensionToLanguage.keys)
    }

    @Test
    fun `custom server put and remove updates registry and validates fields`() {
        val layout = RuntimeLayout(tmp.root, File(tmp.root, "lib"))
        webAppPatchFile(layout).apply { parentFile?.mkdirs(); writeText("[]\n") }
        val usrBin = File(layout.rootfsDir, "usr/bin").apply { mkdirs() }
        File(usrBin, "zls").writeText("")

        val servers = LspServers(layout)
        val custom = LspServers.Server(
            id = "zig",
            name = "Zig",
            command = "zls",
            args = listOf("--stdio"),
            extensionToLanguage = mapOf(".zig" to "zig"),
        )
        servers.put(custom)
        assertTrue(servers.list().any { it.id == "zig" && !it.builtin })
        assertEquals("zig", servers.serverForPath("src/main.zig")?.id)

        assertFalse(servers.remove("typescript"))
        assertTrue(servers.remove("zig"))
        assertFalse(servers.list().any { it.id == "zig" })
    }

    @Test
    fun `resolves binaries in root local, cargo, and go bin directories including tilde paths`() {
        val layout = RuntimeLayout(tmp.root, File(tmp.root, "lib"))
        File(layout.rootfsDir, "root/.local/bin/pylsp").apply { parentFile?.mkdirs(); writeText("#!/bin/sh\n") }
        File(layout.rootfsDir, "root/.cargo/bin/rust-analyzer").apply { parentFile?.mkdirs(); writeText("#!/bin/sh\n") }
        File(layout.rootfsDir, "root/go/bin/gopls").apply { parentFile?.mkdirs(); writeText("#!/bin/sh\n") }

        val servers = LspServers(layout)
        assertEquals("/root/.local/bin/pylsp", servers.resolveGuestCommand("pylsp"))
        assertEquals("/root/.local/bin/pylsp", servers.resolveGuestCommand("~/.local/bin/pylsp"))
        assertEquals("/root/.cargo/bin/rust-analyzer", servers.resolveGuestCommand("rust-analyzer"))
        assertEquals("/root/.cargo/bin/rust-analyzer", servers.resolveGuestCommand("~/.cargo/bin/rust-analyzer"))
        assertEquals("/root/go/bin/gopls", servers.resolveGuestCommand("gopls"))
        assertEquals("/root/go/bin/gopls", servers.resolveGuestCommand("~/go/bin/gopls"))
        assertTrue(LspServers.validCommand("~/.cargo/bin/rust-analyzer"))
        assertFalse(LspServers.validCommand("~/../etc/passwd"))
    }

    @Test
    fun `applyToProfile mounts dsh-tool-lsp when package is present in rootfs`() {
        val layout = RuntimeLayout(tmp.root, File(tmp.root, "lib"))
        val modules = File(layout.rootfsDir, "usr/local/lib/node_modules/@deepseek-ai/dsh/node_modules/@deepseek-ai")
        File(modules, "dsh-lsp/package.json").apply { parentFile?.mkdirs(); writeText("{}") }
        File(modules, "dsh-lsp-stdio/package.json").apply { parentFile?.mkdirs(); writeText("{}") }
        File(modules, "dsh-tool-lsp/package.json").apply { parentFile?.mkdirs(); writeText("{}") }
        File(layout.rootfsDir, "usr/bin/clangd").apply { parentFile?.mkdirs(); writeText("#!/bin/sh\n") }
        val patch = webAppPatchFile(layout).apply { parentFile?.mkdirs(); writeText("# base\n") }

        val servers = LspServers(layout)
        assertTrue(servers.hasToolLspPackage())
        servers.applyToProfile()
        val rendered = patch.readText()
        assertTrue(rendered.contains("@deepseek-ai/dsh-lsp"))
        assertTrue(rendered.contains("@deepseek-ai/dsh-lsp-stdio"))
        assertTrue(rendered.contains("@deepseek-ai/dsh-tool-lsp"))
    }
}
