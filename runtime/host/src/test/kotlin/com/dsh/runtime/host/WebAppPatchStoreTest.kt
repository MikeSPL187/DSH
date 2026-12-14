package com.dsh.runtime.host

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WebAppPatchStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun rejectsInjectedAndroidMarkersInsidePluginPatchBody() {
        val payloads = listOf(
            "- insert:\n    - id: x\n# android-mcp: fake\n",
            "- insert:\n    - id: x\n  # end-android-installed: evil\n",
            "# begin-android-consent: hijack\n- insert:\n",
        )
        for (payload in payloads) {
            try {
                WebAppPatchStore.formatBlock(WebAppPatchStore.KIND_INSTALLED, "evil-pkg", payload)
                fail("Expected IllegalArgumentException for payload: $payload")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun pairedMarkersKeepUnrelatedBlocksIntactAndMigrateLegacyMarkers() {
        val patch = File(tmp.root, "cordis.patch.yml").apply {
            writeText(
                """
                # android-installed: legacy-plugin
                - insert:
                    - id: legacy
                      name: legacy-plugin

                # android-mcp: old-mcp
                - insert:
                    - id: mcp-old
                      name: '@deepseek-ai/dsh-mcp-client'
                """.trimIndent() + "\n",
            )
        }

        // Legacy ids видны до миграции.
        assertEquals(setOf("legacy-plugin"), WebAppPatchStore.managedIds(patch, WebAppPatchStore.KIND_INSTALLED))

        // Обновление MCP удаляет legacy MCP, но сохраняет legacy-plugin.
        WebAppPatchStore.replaceKind(
            patch,
            WebAppPatchStore.KIND_MCP,
            listOf("github" to "- insert:\n    - id: mcp-github\n"),
        )
        val afterMcp = patch.readText()
        assertFalse(afterMcp.contains("old-mcp"))
        assertTrue(afterMcp.contains("# android-installed: legacy-plugin"))
        assertTrue(afterMcp.contains("# begin-android-mcp: github"))
        assertTrue(afterMcp.contains("# end-android-mcp: github"))

        // Переустановка плагина заменяет legacy-блок парным и не трогает MCP.
        WebAppPatchStore.upsertBlock(
            patch,
            WebAppPatchStore.KIND_INSTALLED,
            "legacy-plugin",
            "- insert:\n    - id: legacy-v2\n      name: legacy-plugin",
        )
        val afterPlugin = patch.readText()
        assertFalse(afterPlugin.contains("# android-installed: legacy-plugin"))
        assertTrue(afterPlugin.contains("# begin-android-installed: legacy-plugin"))
        assertTrue(afterPlugin.contains("# end-android-installed: legacy-plugin"))
        assertTrue(afterPlugin.contains("# begin-android-mcp: github"))

        // Удаление плагина оставляет MCP.
        assertTrue(WebAppPatchStore.removeBlock(patch, WebAppPatchStore.KIND_INSTALLED, "legacy-plugin"))
        val afterRemove = patch.readText()
        assertFalse(afterRemove.contains("legacy-plugin"))
        assertTrue(afterRemove.contains("# begin-android-mcp: github"))
    }

    @Test
    fun managedConsentPolicyBlockSurvivesPruneAndDanglingSanitize() {
        val patch = File(tmp.root, "cordis.patch.yml").apply { writeText("[]\n") }
        WebAppPatchStore.upsertBlock(
            patch,
            WebAppPatchStore.KIND_CONSENT,
            "android-consent-policy",
            "- insert:\n    - id: android-consent-policy\n      name: /root/.dsh/android-consent-policy.mjs",
        )
        val withStale = patch.readText() + "\n- insert:\n    - id: stale-plugin\n      name: stale-plugin\n"
        val (pruned, removed) = RuntimePatchCoordinator.pruneUnmanagedPluginRows(withStale, emptyList())
        assertTrue("android-consent-policy must survive prune", pruned.contains("/root/.dsh/android-consent-policy.mjs"))
        assertTrue("stale unmanaged plugin should be pruned", "stale-plugin" in removed)

        val (sanitized, dropped) = RuntimePatchCoordinator.dropUnmanagedDanglingRows(
            text = withStale,
            protectedPatches = emptyList(),
            dropBridgeRow = false,
            isInstalled = { false },
        )
        assertTrue("android-consent-policy must survive sanitize", sanitized.contains("/root/.dsh/android-consent-policy.mjs"))
        assertTrue("stale unmanaged plugin should be dropped", "stale-plugin" in dropped)
    }
}
