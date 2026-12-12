package com.dsh.core.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChameleonPolicyTest {
    @Test
    fun `direct and incognito never enter coding mode`() {
        assertFalse(ChameleonPolicy.isCodingMode(showCodingView = true, chatMode = ChatMode.DIRECT, isCodingWorkspace = true))
        assertFalse(ChameleonPolicy.isCodingMode(showCodingView = true, chatMode = ChatMode.INCOGNITO, isCodingWorkspace = true))
    }

    @Test
    fun `agent mode follows showCodingView or detected coding workspace`() {
        assertFalse(ChameleonPolicy.isCodingMode(showCodingView = false, chatMode = ChatMode.AGENT, isCodingWorkspace = false))
        assertTrue(ChameleonPolicy.isCodingMode(showCodingView = true, chatMode = ChatMode.AGENT, isCodingWorkspace = false))
        assertTrue(ChameleonPolicy.isCodingMode(showCodingView = false, chatMode = ChatMode.AGENT, isCodingWorkspace = true))
        assertTrue(".git" in ChameleonPolicy.CODING_MARKERS)
        assertTrue("build.gradle.kts" in ChameleonPolicy.CODING_MARKERS)
    }
}
