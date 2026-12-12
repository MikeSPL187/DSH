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
    }
}
