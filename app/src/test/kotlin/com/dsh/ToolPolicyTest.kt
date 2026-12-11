package com.dsh

import com.dsh.core.protocol.ForwardedWaterfall
import com.dsh.feature.chat.ApprovalTier
import com.dsh.feature.chat.approvalTier
import com.dsh.feature.settings.logic.SessionApprovalGrants
import com.dsh.feature.settings.logic.ToolPolicy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ToolPolicyTest {
    @After
    fun tearDown() {
        ToolPolicy.clearForTests()
        SessionApprovalGrants.clearAll()
    }

    @Test
    fun `arguments sent as an object or as a string are both recognized`() {
        val asObject = Json.parseToJsonElement("""{"command":"rm notes.txt"}""")
        val asString = JsonPrimitive("""{"command":"rm notes.txt"}""")
        assertEquals(ApprovalTier.DESTRUCTIVE, approvalTier("bash", toolArgsText(asObject)))
        assertEquals(ApprovalTier.DESTRUCTIVE, approvalTier("bash", toolArgsText(asString)))
        assertNull(toolArgsText(null))
    }

    @Test
    fun `toolApprovalPolicy pulls args by callId and rejects global bash auto`() {
        ToolPolicy.set("bash", "auto")
        val wf = ForwardedWaterfall(
            hostId = "local-host",
            eventId = "ev1",
            event = "approval/request",
            agentId = "sess-1",
            request = buildJsonObject {
                put("toolName", "bash")
                put("callId", "call-1")
            },
        )
        // Even with global bash=auto, shell requires explicit project-prefix rule; null args fail closed.
        assertNull(toolApprovalPolicy(wf))
        assertNull(toolApprovalPolicy(wf, lookupArgs = { _, _, _ -> """{"command":"./gradlew test"}""" }))

        // Project-prefix rule allows matching safe command ONLY for that project.
        ToolPolicy.allowProjectPrefix("/workspace/app", "bash", "./gradlew test")
        assertEquals(
            true,
            toolApprovalPolicy(
                wf,
                lookupArgs = { _, _, _ -> """{"command":"./gradlew test :app:test"}""" },
                lookupProjectKey = { _, _ -> "/workspace/app" },
            ),
        )
        // Different project does not match.
        assertNull(
            toolApprovalPolicy(
                wf,
                lookupArgs = { _, _, _ -> """{"command":"./gradlew test"}""" },
                lookupProjectKey = { _, _ -> "/workspace/other" },
            ),
        )
        // Chained destructive command never matches prefix rule.
        assertNull(
            toolApprovalPolicy(
                wf,
                lookupArgs = { _, _, _ -> """{"command":"./gradlew test && rm -rf /"}""" },
                lookupProjectKey = { _, _ -> "/workspace/app" },
            ),
        )
    }

    @Test
    fun `session approval grants are scoped to hostId and agentId`() {
        SessionApprovalGrants.grant("local-host", "sess-1", "edit")
        val same = ForwardedWaterfall(
            hostId = "local-host",
            event = "approval/request",
            eventId = "e1",
            agentId = "sess-1",
            request = buildJsonObject { put("toolName", "edit") },
        )
        val otherSession = ForwardedWaterfall(
            hostId = "local-host",
            event = "approval/request",
            eventId = "e2",
            agentId = "sess-2",
            request = buildJsonObject { put("toolName", "edit") },
        )
        val otherHost = ForwardedWaterfall(
            hostId = "remote-1",
            event = "approval/request",
            eventId = "e3",
            agentId = "sess-1",
            request = buildJsonObject { put("toolName", "edit") },
        )
        assertEquals(true, toolApprovalPolicy(same))
        assertNull(toolApprovalPolicy(otherSession))
        assertNull(toolApprovalPolicy(otherHost))
    }
}
