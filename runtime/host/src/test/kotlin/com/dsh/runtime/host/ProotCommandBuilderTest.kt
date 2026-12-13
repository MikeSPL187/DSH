package com.dsh.runtime.host

import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ProotCommandBuilderTest {
    private val layout = RuntimeLayout(
        baseDir = File("/tmp/dsh-test-base"),
        nativeLibraryDir = File("/tmp/dsh-test-native"),
    )

    @Test
    fun `build and buildExec never emit danger-full-access`() {
        val launchCmd = ProotCommandBuilder.build(
            ProotCommandBuilder.LaunchConfig(
                layout = layout,
                userWorkspacePath = "/tmp",
                port = 18080,
            ),
        )
        assertTrue(launchCmd.contains("DSH_PERMISSION_MODE=workspace-write"))
        assertTrue(launchCmd.contains("DSH_ANDROID_CONSENT_ENFORCED=1"))
        assertFalse(launchCmd.any { it.contains("danger-full-access") })
        assertTrue(launchCmd.contains("-L"))
        assertTrue(launchCmd.contains("--kill-on-exit"))
        assertTrue(launchCmd.contains("/root/.dsh/patches/android-os-shim.cjs"))
        assertTrue(launchCmd.contains("/root/.dsh/patches/fs-link-fallback.cjs"))
        assertTrue(launchCmd.contains("--max-old-space-size=512"))
        assertTrue(launchCmd.contains("--max-semi-space-size=16"))

        val execCmd = ProotCommandBuilder.buildExec(
            layout = layout,
            argv = listOf("/bin/sh", "-c", "true"),
            customEnv = mapOf("HTTP_PROXY" to "http://127.0.0.1:9999"),
        ).command
        assertTrue(execCmd.contains("DSH_PERMISSION_MODE=workspace-write"))
        assertTrue(execCmd.contains("DSH_ANDROID_CONSENT_ENFORCED=1"))
        assertTrue(execCmd.contains("NODE_COMPILE_CACHE=/root/.dsh/node-compile-cache"))
        assertFalse(execCmd.any { it.contains("danger-full-access") })
        assertTrue(execCmd.contains("-L"))
        assertTrue(execCmd.contains("--kill-on-exit"))
        assertTrue(execCmd.contains("HTTP_PROXY=http://127.0.0.1:9999"))
    }

    @Test
    fun `buildExec rejects empty argv and invalid env keys`() {
        assertThrows(IllegalArgumentException::class.java) {
            ProotCommandBuilder.buildExec(layout = layout, argv = emptyList())
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProotCommandBuilder.buildExec(
                layout = layout,
                argv = listOf("/bin/true"),
                customEnv = mapOf("BAD=KEY" to "1"),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProotCommandBuilder.buildExec(
                layout = layout,
                argv = listOf("/bin/true"),
                customEnv = mapOf("DSH_ANDROID_CONSENT_ENFORCED" to "0"),
            )
        }
    }

    @Test
    fun `ensureNodePatches writes android-os-shim with networkInterfaces and cpus guards`() {
        val base = java.nio.file.Files.createTempDirectory("dsh-layout-test").toFile()
        try {
            val tmpLayout = RuntimeLayout(baseDir = base, nativeLibraryDir = File(base, "lib"))
            tmpLayout.ensureNodePatches()
            assertTrue(tmpLayout.osShimPatch.isFile)
            val content = tmpLayout.osShimPatch.readText()
            assertTrue(content.contains("os.networkInterfaces"))
            assertTrue(content.contains("os.cpus"))
            assertTrue(content.contains("syncBuiltinESMExports"))
            val trace = tmpLayout.startupTracePatch.readText()
            assertFalse(trace.contains("setInterval"))
            assertTrue(trace.contains("setTimeout(flush, 3000).unref()"))
            assertTrue(trace.contains("setTimeout(flush, 15000).unref()"))
            assertTrue(trace.contains("process.once('SIGTERM', () => { flush(); if (process.listenerCount('SIGTERM') === 0) process.kill(process.pid, 'SIGTERM') })"))
        } finally {
            base.deleteRecursively()
        }
    }
}
