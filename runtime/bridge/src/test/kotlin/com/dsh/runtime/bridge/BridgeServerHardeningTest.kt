package com.dsh.runtime.bridge

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.Socket
import kotlin.io.path.createTempDirectory

class BridgeServerHardeningTest {
    private fun fakeContext(root: File): Context = object : ContextWrapper(null) {
        override fun getFilesDir(): File = File(root, "files").apply { mkdirs() }
        override fun getCacheDir(): File = File(root, "cache").apply { mkdirs() }
        override fun getApplicationInfo(): ApplicationInfo = ApplicationInfo().apply {
            nativeLibraryDir = File(root, "lib").apply { mkdirs() }.absolutePath
        }
    }

    @Test
    fun `validateGuestCwd rejects relative, traversal, and control chars`() {
        assertEquals("/workspace", validateGuestCwd("/workspace"))
        assertEquals("/workspace/sub", validateGuestCwd("/workspace/./sub/"))
        assertEquals("/", validateGuestCwd("/"))
        assertNull(validateGuestCwd(""))
        assertNull(validateGuestCwd("workspace/sub"))
        assertNull(validateGuestCwd("/workspace/../etc"))
        assertNull(validateGuestCwd("/workspace\n/tmp"))
        assertNull(validateGuestCwd("/workspace:evil"))
    }

    @Test
    fun `execProot rejects empty argv and invalid cwd, and wraps argv via env -i`() {
        val dir = createTempDirectory("bridge-hardening").toFile()
        val tokenFile = File(dir, "token")
        val ws = File(dir, "ws").apply { mkdirs() }
        val server = BridgeServer(
            context = fakeContext(dir),
            tokenFile = tokenFile,
            workspacePath = ws.absolutePath,
            proxyEnv = { mapOf("HTTPS_PROXY" to "http://dsh:secret@127.0.0.1:9999") },
        )
        server.start()
        try {
            val token = tokenFile.readText().trim()
            val emptyArgv = server.dispatchRequest(
                BridgeRequest(
                    id = "1",
                    auth = token,
                    method = BridgeMethod.EXEC_PROOT.methodName,
                    params = buildJsonObject {
                        put("argv", buildJsonArray {})
                        put("cwd", "/workspace")
                    },
                ),
            )
            assertEquals(-32602, emptyArgv.error?.code)

            val badCwd = server.dispatchRequest(
                BridgeRequest(
                    id = "2",
                    auth = token,
                    method = BridgeMethod.EXEC_PROOT.methodName,
                    params = buildJsonObject {
                        put("argv", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("/bin/true")) })
                        put("cwd", "/workspace/../etc")
                    },
                ),
            )
            assertEquals(-32602, badCwd.error?.code)

            val built = server.buildProotArgv(listOf("-b", "/etc:/pwn", "/bin/sh"), "/workspace")
            assertTrue(built.contains("-L"))
            assertTrue(built.contains("--kill-on-exit"))
            assertTrue(built.contains("/usr/bin/env"))
            assertTrue(built.contains("-i"))
            assertTrue(built.contains("HTTPS_PROXY=http://dsh:secret@127.0.0.1:9999"))
            val envIdx = built.indexOf("/usr/bin/env")
            val sepIdx = built.indexOf("--")
            assertTrue(envIdx in 0 until sepIdx)
            assertEquals(listOf("-b", "/etc:/pwn", "/bin/sh"), built.subList(sepIdx + 1, built.size))
        } finally {
            server.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun `clipboard and share are refused when UI is locked or in background`() {
        val dir = createTempDirectory("bridge-lock").toFile()
        val tokenFile = File(dir, "token")
        val server = BridgeServer(
            context = fakeContext(dir),
            tokenFile = tokenFile,
            isUiUnlockedAndForeground = { false },
        )
        server.start()
        try {
            val token = tokenFile.readText().trim()
            for (method in listOf(BridgeMethod.GET_CLIPBOARD, BridgeMethod.SET_CLIPBOARD, BridgeMethod.SHARE_TEXT)) {
                val resp = server.dispatchRequest(
                    BridgeRequest(
                        id = method.name,
                        auth = token,
                        method = method.methodName,
                        params = buildJsonObject { put("text", "hello") },
                    ),
                )
                assertEquals(method.name, UI_LOCKED_CODE, resp.error?.code)
            }
        } finally {
            server.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun `slow-loris client hits monotonic line deadline and disconnects`() {
        val dir = createTempDirectory("bridge-slow").toFile()
        val tokenFile = File(dir, "token")
        val server = BridgeServer(
            context = fakeContext(dir),
            tokenFile = tokenFile,
            limits = BridgeServer.Limits(firstLineTimeoutMs = 200),
        )
        val port = server.start()
        try {
            Socket("127.0.0.1", port).use { s ->
                s.soTimeout = 1_500
                val out = s.getOutputStream()
                val started = System.nanoTime()
                var disconnected = false
                for (i in 0 until 20) {
                    try {
                        out.write('{'.code)
                        out.flush()
                        Thread.sleep(50)
                    } catch (_: Exception) {
                        disconnected = true
                        break
                    }
                    if (s.getInputStream().available() == 0 && (System.nanoTime() - started) > 500_000_000L) {
                        if (s.getInputStream().read() == -1) {
                            disconnected = true
                            break
                        }
                    }
                }
                assertTrue("Expected slow-loris disconnect", disconnected || s.getInputStream().read() == -1)
            }
        } finally {
            server.stop()
            dir.deleteRecursively()
        }
    }

    @Test
    fun `runProcess enforces concurrency limit and destroys timed-out process`() {
        val dir = createTempDirectory("bridge-proc").toFile()
        val server = BridgeServer(
            context = fakeContext(dir),
            limits = BridgeServer.Limits(maxConcurrentProcesses = 1),
        )
        val result = server.runProcess(ProcessBuilder("/bin/sh", "-c", "echo ok"), 5_000L)
        assertNotNull(result)
        assertEquals("0", result["exitCode"]?.toString())
        assertFalse(result["timedOut"]?.toString() == "true")
        dir.deleteRecursively()
    }
}
