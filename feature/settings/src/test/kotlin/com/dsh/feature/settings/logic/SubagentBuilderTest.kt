package com.dsh.feature.settings.logic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class SubagentBuilderTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `round-trips YAML frontmatter with tools, disallowedTools and prompt`() {
        val dshHome = tmp.newFolder("dsh-home")
        val project = tmp.newFolder("proj")
        val spec = SubagentSpec(
            id = "sec-reviewer",
            scope = ConfigScope.PROJECT,
            name = "Security Reviewer",
            description = "Checks diffs for P0 issues",
            tools = listOf("fs", "search"),
            disallowedTools = listOf("bash"),
            prompt = "Audit every patch strictly.",
        )

        assertTrue(SubagentsStore.save(dshHome, project, spec))
        val file = File(project, ".dsh/agents/sec-reviewer.md")
        assertTrue(file.isFile)

        val loaded = SubagentsStore.list(dshHome, project)
        assertEquals(1, loaded.size)
        assertEquals(spec, loaded.single())
    }

    @Test
    fun `parses inline YAML lists and rejects unsafe ids`() {
        val raw = """
            ---
            id: fast-qa
            name: Fast QA
            description: Runs checks
            tools: [fs, search, bash]
            disallowed_tools: web
            ---

            Verify everything.
        """.trimIndent()

        val parsed = SubagentsStore.parseMarkdown(raw, "fallback", ConfigScope.GLOBAL)
        assertEquals("fast-qa", parsed.id)
        assertEquals("Fast QA", parsed.name)
        assertEquals(listOf("fs", "search", "bash"), parsed.tools)
        assertEquals(listOf("web"), parsed.disallowedTools)
        assertEquals("Verify everything.", parsed.prompt)

        assertFalse(SubagentsStore.validId("../escape"))
        assertFalse(SubagentsStore.validId("Bad Upper"))
        assertFalse(SubagentsStore.validId(""))
        assertTrue(SubagentsStore.validId("qa_agent-2"))
    }

    @Test
    fun `saves and deletes Skills SKILL_md cleanly across project and global scopes`() {
        val dshHome = tmp.newFolder("dsh-home-skills")
        val project = tmp.newFolder("proj-skills")
        val skill = SkillSpec(
            id = "ship-check",
            scope = ConfigScope.PROJECT,
            name = "Ship Check",
            description = "Pre-PR checklist",
            whenToUse = "Before opening a PR",
            modelInvocable = false,
            body = "1. Check git diff\n2. Run tests",
        )
        assertTrue(SkillsStore.save(dshHome, project, skill))
        val listed = SkillsStore.list(dshHome, project)
        assertEquals(listOf(skill), listed)
        assertTrue(SkillsStore.delete(dshHome, project, "ship-check", ConfigScope.PROJECT))
        assertTrue(SkillsStore.list(dshHome, project).isEmpty())
    }

    @Test
    fun `rejects symlinked dot-dsh directory escape in SubagentsStore and SkillsStore`() {
        val dshHome = tmp.newFolder("dsh-home-escape")
        val project = tmp.newFolder("proj-escape")
        val outside = tmp.newFolder("outside-escape")
        Files.createSymbolicLink(File(project, ".dsh").toPath(), outside.toPath())

        val agent = SubagentSpec(id = "evil", scope = ConfigScope.PROJECT, name = "Evil", prompt = "nope")
        assertFalse(SubagentsStore.save(dshHome, project, agent))
        assertFalse(File(outside, "agents/evil.md").exists())

        val skill = SkillSpec(id = "evil-skill", scope = ConfigScope.PROJECT, name = "Evil", body = "nope")
        assertFalse(SkillsStore.save(dshHome, project, skill))
        assertFalse(File(outside, "skills/evil-skill/SKILL.md").exists())
    }
}
