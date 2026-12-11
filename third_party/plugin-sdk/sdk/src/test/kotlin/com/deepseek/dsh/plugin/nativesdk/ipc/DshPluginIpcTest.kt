package com.deepseek.dsh.plugin.nativesdk.ipc

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DshPluginIpcTest {

    @Test
    fun `bounded JSON checks nesting depth and payload byte limits`() {
        assertTrue(DshPluginIpc.isBoundedJson("""{"title":"ok","items":[]}"""))
        assertFalse(DshPluginIpc.isBoundedJson(""))
        assertFalse(DshPluginIpc.isBoundedJson(null))

        val tooDeep = "[".repeat(DshPluginIpc.MAX_IPC_JSON_DEPTH + 10) +
            "]".repeat(DshPluginIpc.MAX_IPC_JSON_DEPTH + 10)
        assertTrue(DshPluginIpc.isJsonTooDeep(tooDeep))
        assertFalse(DshPluginIpc.isBoundedJson(tooDeep))

        // Brackets inside JSON string literals must not trip the depth guard.
        val bracketsInString = """{"text":"${"[".repeat(300)}"}"""
        assertFalse(DshPluginIpc.isJsonTooDeep(bracketsInString))
        assertTrue(DshPluginIpc.isBoundedJson(bracketsInString))

        val tooLarge = """{"data":"${"a".repeat(DshPluginIpc.MAX_IPC_JSON_BYTES + 16)}"}"""
        assertFalse(DshPluginIpc.isBoundedJson(tooLarge))
    }
}
