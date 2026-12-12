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

    @Test
    fun `preserves mixed-case filenames, extra YAML frontmatter and detects conflicts`() {
        val dshHome = tmp.newFolder("dsh-home-case")
        val project = tmp.newFolder("proj-case")

        val agentFile = File(project, ".dsh/agents/CodeReviewer.md").apply {
            parentFile!!.mkdirs()
            writeText(
                """
                ---
                id: code-reviewer
                name: Code Reviewer
                model: deepseek-reasoner
                maxTurns: 25
                metadata:
                  owner: qa
                ---

                Review strictly.
                """.trimIndent(),
            )
        }
        val listedAgents = SubagentsStore.list(dshHome, project)
        assertEquals(1, listedAgents.size)
        val loaded = listedAgents.single()
        assertEquals("code-reviewer", loaded.id)
        assertEquals("CodeReviewer.md", loaded.fileName)
        assertEquals("deepseek-reasoner", loaded.model)
        assertFalse(loaded.extraFrontmatter.any { it.trimStart().startsWith("model:") })
        assertTrue(SubagentsStore.hasConflict(dshHome, project, "code-reviewer", ConfigScope.PROJECT))

        // Saving updated spec preserves filename case, model and extra frontmatter even if caller omits extraFrontmatter.
        val edited = loaded.copy(description = "Updated desc", extraFrontmatter = emptyList())
        assertTrue(SubagentsStore.save(dshHome, project, edited))
        assertTrue(agentFile.isFile)
        assertFalse(File(project, ".dsh/agents/code-reviewer.md").exists())
        val savedAgentText = agentFile.readText()
        assertTrue(savedAgentText.contains("model: \"deepseek-reasoner\""))
        assertTrue(savedAgentText.contains("maxTurns: 25"))
        assertTrue(savedAgentText.contains("owner: qa"))

        // allowOverwrite = false rejects creating a conflicting item.
        assertFalse(
            SubagentsStore.save(
                dshHome,
                project,
                SubagentSpec(id = "code-reviewer", scope = ConfigScope.PROJECT, name = "Dup"),
                allowOverwrite = false,
            ),
        )
        assertTrue(SubagentsStore.delete(dshHome, project, "code-reviewer", ConfigScope.PROJECT))
        assertFalse(agentFile.exists())

        // Mixed-case skill directory + extra frontmatter preservation:
        val skillFile = File(project, ".dsh/skills/ReleaseCheck/SKILL.md").apply {
            parentFile!!.mkdirs()
            writeText(
                """
                ---
                name: Release Check
                license: MIT
                allowed-tools:
                  - bash
                ---

                Run checks.
                """.trimIndent(),
            )
        }
        val loadedSkill = SkillsStore.list(dshHome, project).single()
        assertEquals("releasecheck", loadedSkill.id)
        assertEquals("ReleaseCheck", loadedSkill.fileName)
        assertTrue(SkillsStore.hasConflict(dshHome, project, "releasecheck", ConfigScope.PROJECT))
        assertTrue(SkillsStore.save(dshHome, project, loadedSkill.copy(description = "V2", extraFrontmatter = emptyList())))
        assertTrue(skillFile.readText().contains("license: MIT"))
        assertTrue(skillFile.readText().contains("allowed-tools:"))
        assertTrue(SkillsStore.delete(dshHome, project, "releasecheck", ConfigScope.PROJECT))
        assertFalse(skillFile.exists())
    }

    @Test
    fun `SubagentsStore normalizes inherit model and deduplicates legacy extraFrontmatter model lines`() {
        val parsedInherit = SubagentsStore.parseMarkdown(
            """
            ---
            id: helper
            name: Helper
            model: "inherit"
            ---

            Help out.
            """.trimIndent(),
            fallbackId = "helper",
            scope = ConfigScope.PROJECT,
        )
        assertEquals("", parsedInherit.model)
        assertFalse(SubagentsStore.renderMarkdown(parsedInherit).contains("model:"))

        val withLegacyExtra = SubagentSpec(
            id = "planner",
            scope = ConfigScope.GLOBAL,
            name = "Planner",
            extraFrontmatter = listOf("model: old-model", "maxTurns: 12"),
            model = "claude-sonnet-4-5",
        )
        val rendered = SubagentsStore.renderMarkdown(withLegacyExtra)
        assertEquals(1, rendered.lines().count { it.trimStart().startsWith("model:") })
        assertTrue(rendered.contains("model: \"claude-sonnet-4-5\""))
        assertTrue(rendered.contains("maxTurns: 12"))
    }
}
