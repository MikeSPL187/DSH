package com.dsh.feature.settings.logic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class HooksStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `saves and reloads all lifecycle hook events in project and global scopes`() {
        val dshHome = tmp.newFolder("dsh-home")
        val project = tmp.newFolder("proj")
        val projectRules = listOf(
            HookRule(HookEventName.SESSION_START, ConfigScope.PROJECT, "", "echo start", 10),
            HookRule(HookEventName.PRE_TOOL_USE, ConfigScope.PROJECT, "bash", "python3 check.py", 30),
            HookRule(HookEventName.STOP, ConfigScope.PROJECT, "", "echo verify", null),
            HookRule(HookEventName.SUBAGENT_STOP, ConfigScope.PROJECT, "reviewer", "echo done", 15),
        )
        val globalRules = listOf(
            HookRule(HookEventName.USER_PROMPT_SUBMIT, ConfigScope.GLOBAL, "", "echo prompt", 5),
        )

        assertTrue(HooksStore.saveScope(dshHome, project, ConfigScope.PROJECT, projectRules))
        assertTrue(HooksStore.saveScope(dshHome, project, ConfigScope.GLOBAL, globalRules))

        assertTrue(File(project, ".dsh/hooks.json").isFile)
        assertTrue(File(dshHome, "hooks.json").isFile)

        assertEquals(projectRules, HooksStore.readScope(dshHome, project, ConfigScope.PROJECT))
        assertEquals(globalRules, HooksStore.readScope(dshHome, project, ConfigScope.GLOBAL))
        assertEquals(5, HooksStore.list(dshHome, project).size)
    }

    @Test
    fun `parses bare map format without outer hooks wrapper`() {
        val bare = """
            {
              "PostToolUse": [
                {
                  "matcher": "write_file",
                  "hooks": [
                    { "type": "command", "command": "ktlint --check", "timeout": 20 }
                  ]
                }
              ]
            }
        """.trimIndent()
        val parsed = HooksStore.parseJson(bare, ConfigScope.PROJECT)
        assertEquals(1, parsed.size)
        assertEquals(HookEventName.POST_TOOL_USE, parsed.single().event)
        assertEquals("write_file", parsed.single().matcher)
        assertEquals("ktlint --check", parsed.single().command)
        assertEquals(20, parsed.single().timeoutSeconds)
    }

    @Test
    fun `rejects symlinked dot-dsh escape in project scope`() {
        val dshHome = tmp.newFolder("dsh-home-sym")
        val project = tmp.newFolder("proj-sym")
        val outside = tmp.newFolder("outside-dir")
        Files.createSymbolicLink(File(project, ".dsh").toPath(), outside.toPath())

        val rule = HookRule(HookEventName.PRE_TOOL_USE, ConfigScope.PROJECT, "bash", "echo pwn", 10)
        assertFalse(HooksStore.saveScope(dshHome, project, ConfigScope.PROJECT, listOf(rule)))
        assertFalse(File(outside, "hooks.json").exists())
        assertTrue(HooksStore.readScope(dshHome, project, ConfigScope.PROJECT).isEmpty())
    }

    @Test
    fun `refuses to overwrite corrupt hooks json file`() {
        val dshHome = tmp.newFolder("dsh-home-corrupt")
        val project = tmp.newFolder("proj-corrupt")
        val hooksFile = File(project, ".dsh/hooks.json").apply {
            parentFile!!.mkdirs()
            writeText("{ broken json")
        }
        val rule = HookRule(HookEventName.PRE_TOOL_USE, ConfigScope.PROJECT, "bash", "echo hi", 10)
        assertFalse(HooksStore.saveScope(dshHome, project, ConfigScope.PROJECT, listOf(rule)))
        assertEquals("{ broken json", hooksFile.readText())
    }

    @Test
    fun `preserves unknown events, non-command hooks and extra fields across saveScope round-trip`() {
        val dshHome = tmp.newFolder("dsh-home-rt")
        val project = tmp.newFolder("proj-rt")
        val hooksFile = File(project, ".dsh/hooks.json").apply {
            parentFile!!.mkdirs()
            writeText(
                """
                {
                  "schemaVersion": 2,
                  "hooks": {
                    "PreToolUse": [
                      {
                        "matcher": "bash",
                        "customEntryFlag": true,
                        "hooks": [
                          { "type": "command", "command": "echo old", "timeout": 10, "async": true },
                          { "type": "prompt", "prompt": "verify safety" }
                        ]
                      }
                    ],
                    "Notification": [
                      {
                        "matcher": "idle",
                        "hooks": [
                          { "type": "http", "url": "https://example.test/hook" }
                        ]
                      }
                    ]
                  }
                }
                """.trimIndent(),
            )
        }
        val updated = listOf(
            HookRule(HookEventName.PRE_TOOL_USE, ConfigScope.PROJECT, "bash", "echo old", 15),
            HookRule(HookEventName.STOP, ConfigScope.PROJECT, "", "echo done", null),
        )
        assertTrue(HooksStore.saveScope(dshHome, project, ConfigScope.PROJECT, updated))
        val savedText = hooksFile.readText()
        assertTrue(savedText.contains("\"schemaVersion\""))
        assertTrue(savedText.contains("\"Notification\""))
        assertTrue(savedText.contains("\"type\": \"http\""))
        assertTrue(savedText.contains("\"type\": \"prompt\""))
        assertTrue(savedText.contains("\"verify safety\""))
        assertTrue(savedText.contains("\"customEntryFlag\""))
        assertTrue(savedText.contains("\"async\""))
        assertEquals(updated, HooksStore.readScope(dshHome, project, ConfigScope.PROJECT))
    }
}
