package com.dsh

import com.dsh.feature.settings.logic.AutoRun
import com.dsh.feature.settings.logic.Automation
import com.dsh.feature.settings.logic.AutomationStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Регрессионные тесты Wave 6.5.6 Pass 6A (DSH-063, DSH-065). */
class AutomationWave65Test {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `updateIfPresent does not resurrect deleted automation and preserves fresh history (DSH-063)`() {
        val id = "auto_wave65_test"
        AutomationStore.delete(id)
        assertNull(AutomationStore.updateIfPresent(id) { it.copy(model = "m2") })
        assertNull(AutomationStore.get(id))

        val initial = Automation(id = id, name = "Nightly", model = "m1")
        AutomationStore.upsert(initial)
        AutomationStore.addRun(id, AutoRun(1000L, "run", null, "Working"))
        AutomationStore.updateIfPresent(id) { it.copy(model = "m2", modelId = "m2") }

        val updated = AutomationStore.get(id)
        assertEquals("m2", updated?.model)
        assertEquals(1, updated?.history?.size)
        AutomationStore.delete(id)
    }

    @Test
    fun `snapshotProjectFingerprint detects real file edits regardless of tool name (DSH-065)`() {
        val dir = File(tmp.root, "proj").apply { mkdirs() }
        val file = File(dir, "main.kt").apply { writeText("fun main() {}") }
        val before = AutomationRunner.snapshotProjectFingerprint(dir)
        val same = AutomationRunner.snapshotProjectFingerprint(dir)
        assertEquals(before, same)

        file.writeText("fun main() { println(1) }")
        val after = AutomationRunner.snapshotProjectFingerprint(dir)
        assertNotEquals(before, after)

        // DSH-065: пустые директории тоже входят в отпечаток проекта
        val emptyDir = File(dir, "new_empty_dir").apply { mkdirs() }
        val afterDir = AutomationRunner.snapshotProjectFingerprint(dir)
        assertNotEquals(after, afterDir)
        emptyDir.delete()
    }

    @Test
    fun `SubagentsStore refuses ambiguous delete without explicitFile (DSH-076)`() {
        val dshHome = File(tmp.root, "dsh_home").apply { mkdirs() }
        val agentsDir = File(dshHome, "agents").apply { mkdirs() }
        File(agentsDir, "one.md").writeText("---\nid: two\ndescription: first\n---\nprompt 1\n")
        File(agentsDir, "two.md").writeText("---\nid: two\ndescription: second\n---\nprompt 2\n")

        val deletedAmbiguous = com.dsh.feature.settings.logic.SubagentsStore.delete(
            dshHome = dshHome,
            projectDir = null,
            id = "two",
            scope = com.dsh.feature.settings.logic.ConfigScope.GLOBAL,
        )
        org.junit.Assert.assertFalse("Ambiguous delete without fileName must return false", deletedAmbiguous)
        org.junit.Assert.assertTrue(File(agentsDir, "one.md").isFile)
        org.junit.Assert.assertTrue(File(agentsDir, "two.md").isFile)

        // Запрос удаления id="one" не должен по имени файла удалить one.md (у него id="two")
        val deletedWrongId = com.dsh.feature.settings.logic.SubagentsStore.delete(
            dshHome = dshHome,
            projectDir = null,
            id = "one",
            scope = com.dsh.feature.settings.logic.ConfigScope.GLOBAL,
        )
        org.junit.Assert.assertFalse("Filename fallback must not delete file with different frontmatter id", deletedWrongId)
        org.junit.Assert.assertTrue(File(agentsDir, "one.md").isFile)
    }

    @Test
    fun `TurnCompleted fromSnapshot flag distinguishes historical replay from live completion (DSH-186)`() {
        val state = com.dsh.core.model.RunState(com.dsh.core.model.RunStatus.SUCCEEDED, seq = 10L, at = 1_000L)
        val live = com.dsh.core.protocol.RemoteEvent.TurnCompleted("s1", state)
        val replay = com.dsh.core.protocol.RemoteEvent.TurnCompleted("s1", state, fromSnapshot = true)
        org.junit.Assert.assertFalse(live.fromSnapshot)
        org.junit.Assert.assertTrue(replay.fromSnapshot)
    }
}
